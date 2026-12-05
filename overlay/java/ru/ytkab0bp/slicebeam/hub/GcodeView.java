package ru.ytkab0bp.slicebeam.hub;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Draws a {@link GcodeModel}: a flat view of one layer (with the layer below faded underneath),
 * or a 3D view of the print stacked up to the current layer.
 *
 * 2D: one finger pans, two fingers zoom, double-tap fits.
 * 3D: one finger turns the print, two fingers zoom and move, double-tap resets.
 * The 3D picture is drawn off the main thread into a bitmap, using a sample of the lower layers'
 * outer surfaces (walls, top/bottom, supports) so even huge prints stay quick.
 */
public class GcodeView extends View {

    public interface Listener {
        void onBusy(String message); // null = done
    }

    private GcodeModel model;
    private int layer;
    private GcodeModel.Layer cur, prev;
    private int moveLimit = -1; // -1 = whole layer

    public final boolean[] visible = new boolean[GcodeModel.KINDS];
    public boolean showPrevious = true, showSeams = false;
    private boolean threeD;
    private Listener listener;

    // 2D
    private final Matrix view2d = new Matrix();
    private boolean fitted;
    private float[][] batches = new float[GcodeModel.KINDS][];
    private int[] batchLen = new int[GcodeModel.KINDS];
    private float[] prevBatch = new float[0];
    private int prevLen;
    private float[] seams = new float[0];
    private int seamLen;
    private float nozzleX = Float.NaN, nozzleY = Float.NaN;

    // 3D
    private float yaw = -35f, pitch = 32f;
    private float zoom3d = 1f, panX3d, panY3d;
    private Bitmap bitmap3d;
    private final AtomicInteger generation = new AtomicInteger();
    private final ExecutorService renderer = Executors.newSingleThreadExecutor();
    private Shell shell;
    private boolean shellBuilding, shellFailed;
    private boolean dragging3d;

    private final Paint line = new Paint();
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private final Paint bedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;

    public GcodeView(Context ctx) {
        super(ctx);
        for (int k = GcodeModel.FIRST_EXTRUSION; k <= GcodeModel.LAST_EXTRUSION; k++) visible[k] = true;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        dot.setStrokeCap(Paint.Cap.ROUND);
        dot.setStyle(Paint.Style.STROKE);
        grid.setStyle(Paint.Style.STROKE);
        grid.setColor(0x14FFFFFF);
        bedPaint.setStyle(Paint.Style.STROKE);
        bedPaint.setColor(0x33FFFFFF);
        for (int i = 0; i < batches.length; i++) batches[i] = new float[0];

        scaler = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float f = d.getScaleFactor();
                if (threeD) {
                    zoom3d = Math.max(0.3f, Math.min(20f, zoom3d * f));
                    // zoom around the fingers
                    float cx = d.getFocusX() - getWidth() / 2f, cy = d.getFocusY() - getHeight() / 2f;
                    panX3d = cx - (cx - panX3d) * f;
                    panY3d = cy - (cy - panY3d) * f;
                    request3d(true);
                } else {
                    view2d.postScale(f, f, d.getFocusX(), d.getFocusY());
                }
                invalidate();
                return true;
            }
        });
        gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (threeD) {
                    if (e2.getPointerCount() > 1) {
                        panX3d -= dx;
                        panY3d -= dy;
                    } else {
                        yaw += dx * 0.35f;
                        pitch = Math.max(5f, Math.min(89f, pitch - dy * 0.25f));
                    }
                    dragging3d = true;
                    request3d(true);
                } else {
                    view2d.postTranslate(-dx, -dy);
                }
                invalidate();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                resetView();
                return true;
            }
        });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setModel(GcodeModel m) {
        model = m;
        shell = null;
        shellFailed = false;
        fitted = false;
        requestLayout();
        invalidate();
    }

    public boolean is3d() {
        return threeD;
    }

    public void set3d(boolean on) {
        if (threeD == on) return;
        threeD = on;
        if (on) ensureShell(); else invalidate();
        request3d(false);
    }

    public void resetView() {
        if (threeD) {
            yaw = -35f;
            pitch = 32f;
            zoom3d = 1f;
            panX3d = panY3d = 0;
            request3d(false);
        } else {
            fitted = false;
        }
        invalidate();
    }

    /** New layer data (read by the activity off the main thread). */
    public void setLayer(int index, GcodeModel.Layer current, GcodeModel.Layer below) {
        layer = index;
        cur = current;
        prev = below;
        moveLimit = -1;
        rebuild();
        request3d(false);
    }

    public void setMoveLimit(int limit) {
        moveLimit = limit;
        rebuild();
        if (threeD) request3d(true);
    }

    /** After a visibility toggle. */
    public void refresh() {
        rebuild();
        request3d(false);
    }

    // ---------------------------------------------------------------- 2D batches

    private void rebuild() {
        Arrays.fill(batchLen, 0);
        prevLen = 0;
        seamLen = 0;
        nozzleX = nozzleY = Float.NaN;
        if (cur != null) {
            int n = moveLimit < 0 ? cur.count : Math.min(moveLimit, cur.count);
            int[] need = new int[GcodeModel.KINDS];
            for (int i = 0; i < n; i++) need[cur.kind[i]]++;
            for (int k = 0; k < GcodeModel.KINDS; k++) {
                int len = k == GcodeModel.RETRACT ? need[k] * 2 : need[k] * 4;
                if (batches[k].length < len) batches[k] = new float[len];
            }
            int seamCap = 0;
            byte last = -1;
            for (int i = 0; i < n; i++) {
                byte k = cur.kind[i];
                if (k == GcodeModel.OUTER_WALL && last != GcodeModel.OUTER_WALL) seamCap++;
                if (k != GcodeModel.JUMP && k != GcodeModel.RETRACT && k != GcodeModel.TRAVEL && k != GcodeModel.WIPE) last = k;
            }
            if (seams.length < seamCap * 2) seams = new float[seamCap * 2];
            last = -1;
            for (int i = 0; i < n; i++) {
                byte k = cur.kind[i];
                int o = i * 4;
                if (k == GcodeModel.RETRACT) {
                    float[] b = batches[k];
                    b[batchLen[k]++] = cur.xy[o + 2];
                    b[batchLen[k]++] = cur.xy[o + 3];
                } else if (k != GcodeModel.JUMP) {
                    float[] b = batches[k];
                    int l = batchLen[k];
                    b[l] = cur.xy[o];
                    b[l + 1] = cur.xy[o + 1];
                    b[l + 2] = cur.xy[o + 2];
                    b[l + 3] = cur.xy[o + 3];
                    batchLen[k] = l + 4;
                }
                if (k == GcodeModel.OUTER_WALL && last != GcodeModel.OUTER_WALL) {
                    seams[seamLen++] = cur.xy[o];
                    seams[seamLen++] = cur.xy[o + 1];
                }
                if (k != GcodeModel.JUMP && k != GcodeModel.RETRACT && k != GcodeModel.TRAVEL && k != GcodeModel.WIPE) last = k;
            }
            if (moveLimit >= 0 && n > 0) {
                nozzleX = cur.xy[(n - 1) * 4 + 2];
                nozzleY = cur.xy[(n - 1) * 4 + 3];
            }
        }
        if (prev != null && showPrevious) {
            int need = 0;
            for (int i = 0; i < prev.count; i++) if (GcodeModel.isExtrusion(prev.kind[i])) need++;
            if (prevBatch.length < need * 4) prevBatch = new float[need * 4];
            for (int i = 0; i < prev.count; i++) {
                if (!GcodeModel.isExtrusion(prev.kind[i])) continue;
                System.arraycopy(prev.xy, i * 4, prevBatch, prevLen, 4);
                prevLen += 4;
            }
        }
        invalidate();
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        fitted = false;
        request3d(false);
    }

    private void fit2d() {
        if (model == null || getWidth() == 0) return;
        float minX = model.minX, minY = model.minY, maxX = model.maxX, maxY = model.maxY;
        float w = Math.max(1, maxX - minX), h = Math.max(1, maxY - minY);
        float pad = HubUi.dp(getContext(), 18);
        float s = Math.min((getWidth() - 2 * pad) / w, (getHeight() - 2 * pad) / h);
        view2d.reset();
        view2d.postTranslate(-(minX + maxX) / 2f, -(minY + maxY) / 2f);
        view2d.postScale(s, -s); // bed Y points up
        view2d.postTranslate(getWidth() / 2f, getHeight() / 2f);
        fitted = true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (model == null) return;
        if (threeD) {
            if (bitmap3d != null && bitmapVersion == stateVersion) {
                canvas.drawBitmap(bitmap3d, 0, 0, bitmapPaint);
            } else if (shell != null) {
                // While you turn, zoom or scrub, draw a lighter version straight to the screen
                // every frame (GPU-accelerated), so the print never disappears. The full-detail
                // picture replaces it a moment after you stop.
                if (liveBuf == null) liveBuf = new float[4 * 8192];
                drawScene(canvas, snapshot(), getWidth(), getHeight(), LIVE_BUDGET, false, -1, liveBuf);
            } else if (bitmap3d != null) {
                canvas.drawBitmap(bitmap3d, 0, 0, bitmapPaint);
            }
            return;
        }
        if (!fitted) fit2d();
        float[] v = new float[9];
        view2d.getValues(v);
        float scale = (float) Math.hypot(v[Matrix.MSCALE_X], v[Matrix.MSKEW_Y]);
        float px = 1f / Math.max(scale, 1e-4f);

        canvas.save();
        canvas.concat(view2d);

        // bed and 10 mm grid
        if (!Float.isNaN(model.bedMinX)) {
            grid.setStrokeWidth(px);
            for (float gx = (float) Math.ceil(model.bedMinX / 10) * 10; gx <= model.bedMaxX; gx += 10)
                canvas.drawLine(gx, model.bedMinY, gx, model.bedMaxY, grid);
            for (float gy = (float) Math.ceil(model.bedMinY / 10) * 10; gy <= model.bedMaxY; gy += 10)
                canvas.drawLine(model.bedMinX, gy, model.bedMaxX, gy, grid);
            bedPaint.setStrokeWidth(1.5f * px);
            canvas.drawRect(model.bedMinX, model.bedMinY, model.bedMaxX, model.bedMaxY, bedPaint);
        }

        boolean fine = scale > 4f;
        line.setAntiAlias(true);
        float width = Math.max(0.42f, 1.3f * px);

        if (prevLen > 0) {
            line.setColor(0x2EFFFFFF);
            line.setStrokeWidth(width);
            canvas.drawLines(prevBatch, 0, prevLen, line);
        }
        // plastic first, then travel / wipe on top so they're visible
        for (int k = GcodeModel.FIRST_EXTRUSION; k <= GcodeModel.LAST_EXTRUSION; k++) {
            if (!visible[k] || batchLen[k] == 0) continue;
            line.setColor(GcodeModel.COLORS[k]);
            line.setStrokeWidth(width);
            canvas.drawLines(batches[k], 0, batchLen[k], line);
        }
        if (visible[GcodeModel.WIPE] && batchLen[GcodeModel.WIPE] > 0) {
            line.setColor(GcodeModel.COLORS[GcodeModel.WIPE]);
            line.setStrokeWidth(Math.max(0.25f, px));
            canvas.drawLines(batches[GcodeModel.WIPE], 0, batchLen[GcodeModel.WIPE], line);
        }
        if (visible[GcodeModel.TRAVEL] && batchLen[GcodeModel.TRAVEL] > 0) {
            line.setColor(0xCC5C7CFF);
            line.setStrokeWidth(fine ? 0.12f : px);
            canvas.drawLines(batches[GcodeModel.TRAVEL], 0, batchLen[GcodeModel.TRAVEL], line);
        }
        if (visible[GcodeModel.RETRACT] && batchLen[GcodeModel.RETRACT] > 0) {
            dot.setColor(GcodeModel.COLORS[GcodeModel.RETRACT]);
            dot.setStrokeWidth(5f * px);
            canvas.drawPoints(batches[GcodeModel.RETRACT], 0, batchLen[GcodeModel.RETRACT], dot);
        }
        if (showSeams && seamLen > 0) {
            dot.setColor(0xFFF5F5F5);
            dot.setStrokeWidth(4.5f * px);
            canvas.drawPoints(seams, 0, seamLen, dot);
        }
        if (!Float.isNaN(nozzleX)) {
            dot.setColor(HubUi.ACCENT);
            dot.setStrokeWidth(11f * px);
            canvas.drawPoint(nozzleX, nozzleY, dot);
            dot.setColor(Color.BLACK);
            dot.setStrokeWidth(4f * px);
            canvas.drawPoint(nozzleX, nozzleY, dot);
        }
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        gestures.onTouchEvent(e);
        if (threeD && (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL)) {
            if (dragging3d) {
                dragging3d = false;
                request3d(false);
            }
        }
        getParent().requestDisallowInterceptTouchEvent(true);
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        generation.incrementAndGet();
        renderer.shutdownNow();
    }

    // ---------------------------------------------------------------- 3D

    /** Sampled outer surfaces of every layer, kept in memory for quick 3D redraws. */
    static final class Shell {
        short[] xy;      // x1 y1 x2 y2 in model units
        byte[] kind;
        int[] layerFirst; // per layer: first index (layers not sampled have an empty range)
        int count;
        int stride;
    }

    /** Kinds that form the outside of the print, drawn for the layers under the current one. */
    static boolean shellKind(int k) {
        return k == GcodeModel.OUTER_WALL || k == GcodeModel.OVERHANG || k == GcodeModel.TOP || k == GcodeModel.BOTTOM
                || k == GcodeModel.BRIDGE || k == GcodeModel.SUPPORT || k == GcodeModel.SUPPORT_IF
                || k == GcodeModel.SKIRT || k == GcodeModel.TOWER;
    }

    private static final int SHELL_BUDGET = 1_200_000;

    private void ensureShell() {
        if (shell != null || shellBuilding || shellFailed || model == null) return;
        shellBuilding = true;
        final GcodeModel m = model;
        if (listener != null) listener.onBusy("Preparing 3D view…");
        renderer.execute(() -> {
            Shell s = null;
            try {
                s = buildShell(m);
            } catch (Throwable ignored) {}
            final Shell done = s;
            post(() -> {
                shellBuilding = false;
                if (model != m) return;
                shell = done;
                shellFailed = done == null;
                if (listener != null) listener.onBusy(null);
                if (done != null) request3d(false);
            });
        });
    }

    static Shell buildShell(GcodeModel m) throws java.io.IOException {
        long total = 0;
        for (int i = 0; i < m.layerCount; i++)
            for (int k = 0; k < GcodeModel.KINDS; k++) if (shellKind(k)) total += m.count(i, k);
        int stride = (int) Math.max(1, Math.ceil(total / (double) SHELL_BUDGET));
        long capL = 0;
        for (int i = 0; i < m.layerCount; i += stride)
            for (int k = 0; k < GcodeModel.KINDS; k++) if (shellKind(k)) capL += m.count(i, k);
        int cap = (int) Math.min(Integer.MAX_VALUE / 4 - 8, capL);
        Shell s = new Shell();
        s.xy = new short[cap * 4];
        s.kind = new byte[cap];
        s.layerFirst = new int[m.layerCount + 1];
        s.stride = stride;
        int n = 0;
        for (int i = 0; i < m.layerCount; i++) {
            s.layerFirst[i] = n;
            if (i % stride != 0) continue;
            GcodeModel.Layer L = m.readLayer(i);
            for (int j = 0; j < L.count && n < cap; j++) {
                byte k = L.kind[j];
                if (!shellKind(k)) continue;
                int o = j * 4;
                s.xy[n * 4] = (short) GcodeModel.q(L.xy[o]);
                s.xy[n * 4 + 1] = (short) GcodeModel.q(L.xy[o + 1]);
                s.xy[n * 4 + 2] = (short) GcodeModel.q(L.xy[o + 2]);
                s.xy[n * 4 + 3] = (short) GcodeModel.q(L.xy[o + 3]);
                s.kind[n] = k;
                n++;
            }
        }
        s.layerFirst[m.layerCount] = n;
        s.count = n;
        return s;
    }

    /** Bumped on every change to what the 3D view shows; the bitmap is current when versions match. */
    private int stateVersion, bitmapVersion = -1;
    private float[] liveBuf;
    private static final int LIVE_BUDGET = 90_000;

    private final Runnable fullRender = this::startFullRender;

    /**
     * Something in the 3D view changed. Redraw live right away; build the full-detail picture in the
     * background once things settle (quick = a finger is still moving, so wait a little longer).
     */
    private void request3d(boolean quick) {
        if (!threeD || model == null || getWidth() == 0 || getHeight() == 0) return;
        if (shell == null) {
            ensureShell();
            return;
        }
        stateVersion++;
        invalidate();
        removeCallbacks(fullRender);
        postDelayed(fullRender, quick || dragging3d ? 260 : 60);
    }

    private Snapshot snapshot() {
        Snapshot snap = new Snapshot();
        snap.model = model;
        snap.shell = shell;
        snap.layer = layer;
        snap.cur = cur;
        snap.limit = moveLimit;
        snap.visible = visible.clone();
        snap.yaw = yaw;
        snap.pitch = pitch;
        snap.zoom = zoom3d;
        snap.panX = panX3d;
        snap.panY = panY3d;
        snap.density = getResources().getDisplayMetrics().density;
        snap.version = stateVersion;
        return snap;
    }

    private void startFullRender() {
        if (!threeD || shell == null || getWidth() == 0 || getHeight() == 0) return;
        if (dragging3d) {
            // still touching: try again shortly
            postDelayed(fullRender, 200);
            return;
        }
        final int gen = generation.incrementAndGet();
        final int w = getWidth(), h = getHeight();
        final Snapshot snap = snapshot();
        renderer.execute(() -> {
            if (generation.get() != gen) return;
            Bitmap b;
            try {
                // A fresh bitmap each time: the one on screen is never drawn into.
                b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                if (!drawScene(new Canvas(b), snap, w, h, Integer.MAX_VALUE, true, gen, new float[4 * 8192])) return;
            } catch (Throwable t) {
                return;
            }
            post(() -> {
                if (snap.version != stateVersion) return; // something changed meanwhile; live view covers it
                bitmap3d = b;
                bitmapVersion = snap.version;
                invalidate();
            });
        });
    }

    static final class Snapshot {
        GcodeModel model;
        Shell shell;
        int layer, limit, version;
        GcodeModel.Layer cur;
        boolean[] visible;
        float yaw, pitch, zoom, panX, panY, density;
    }

    /**
     * Draws the 3D scene. budget = most lines to draw (lower layers are thinned out evenly to fit),
     * gen = generation to watch for cancelling (-1 = never cancel). Returns false if cancelled.
     */
    private boolean drawScene(Canvas c, Snapshot s, int w, int h, int budget, boolean smooth, int gen, float[] buf) {
        GcodeModel m = s.model;
        double yawR = Math.toRadians(s.yaw), pitchR = Math.toRadians(s.pitch);
        final double cos = Math.cos(yawR), sin = Math.sin(yawR), cp = Math.cos(pitchR), sp = Math.sin(pitchR);
        final float cx = (m.minX + m.maxX) / 2f, cy = (m.minY + m.maxY) / 2f;

        // fit the whole print (not just the current layer) so the picture doesn't jump while scrubbing
        float[] corners = {m.minX, m.minY, m.maxX, m.minY, m.maxX, m.maxY, m.minX, m.maxY};
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE, left = Float.MAX_VALUE, right = -Float.MAX_VALUE;
        for (int i = 0; i < 8; i += 2) {
            double dx = corners[i] - cx, dy = corners[i + 1] - cy;
            double u = dx * cos - dy * sin, v = dx * sin + dy * cos;
            for (float zz : new float[]{0, m.maxZ}) {
                double up = zz * cp + v * sp;
                left = (float) Math.min(left, u);
                right = (float) Math.max(right, u);
                lo = (float) Math.min(lo, up);
                hi = (float) Math.max(hi, up);
            }
        }
        float pad = 20 * s.density;
        float scale = Math.min((w - 2 * pad) / Math.max(1, right - left), (h - 2 * pad) / Math.max(1, hi - lo)) * s.zoom;
        final float ox = w / 2f - (left + right) / 2f * scale + s.panX;
        final float oy = h / 2f + (lo + hi) / 2f * scale + s.panY;
        final float fscale = scale;

        Paint p = new Paint();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);

        // bed
        if (!Float.isNaN(m.bedMinX)) {
            float[] bed = {m.bedMinX, m.bedMinY, m.bedMaxX, m.bedMinY, m.bedMaxX, m.bedMaxY, m.bedMinX, m.bedMaxY};
            float[] pts = new float[16];
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                project(bed[i * 2], bed[i * 2 + 1], 0, cx, cy, cos, sin, cp, sp, fscale, ox, oy, pts, i * 4);
                project(bed[j * 2], bed[j * 2 + 1], 0, cx, cy, cos, sin, cp, sp, fscale, ox, oy, pts, i * 4 + 2);
            }
            p.setColor(0x40FFFFFF);
            p.setStrokeWidth(1.2f * s.density);
            p.setAntiAlias(true);
            c.drawLines(pts, p);
            p.setColor(0x12FFFFFF);
            p.setStrokeWidth(1f);
            float[] g = new float[4];
            for (float gx = (float) Math.ceil(m.bedMinX / 10) * 10; gx <= m.bedMaxX; gx += 10) {
                project(gx, m.bedMinY, 0, cx, cy, cos, sin, cp, sp, fscale, ox, oy, g, 0);
                project(gx, m.bedMaxY, 0, cx, cy, cos, sin, cp, sp, fscale, ox, oy, g, 2);
                c.drawLines(g, p);
            }
            for (float gy = (float) Math.ceil(m.bedMinY / 10) * 10; gy <= m.bedMaxY; gy += 10) {
                project(m.bedMinX, gy, 0, cx, cy, cos, sin, cp, sp, fscale, ox, oy, g, 0);
                project(m.bedMaxX, gy, 0, cx, cy, cos, sin, cp, sp, fscale, ox, oy, g, 2);
                c.drawLines(g, p);
            }
        }

        Shell sh = s.shell;
        GcodeModel.Layer L = s.cur;
        int lastLayer = Math.min(s.layer, m.layerCount);
        int end = sh.layerFirst[lastLayer];
        int curCount = L == null ? 0 : (s.limit < 0 ? L.count : Math.min(s.limit, L.count));
        // share the line budget: current layer gets up to a third, lower layers the rest
        int curStep = 1, step = 1;
        if (budget != Integer.MAX_VALUE) {
            int curBudget = Math.max(1, budget / 3);
            if (curCount > curBudget) curStep = (int) Math.ceil(curCount / (double) curBudget);
            int lowBudget = Math.max(1, budget - Math.min(curCount, curBudget));
            if (end > lowBudget) step = (int) Math.ceil(end / (double) lowBudget);
        }
        float lw = Math.max(1f, Math.min(6f * s.density, 0.45f * fscale));
        p.setStrokeWidth(lw);
        p.setAntiAlias(smooth && end < 400_000);

        // lower layers in chunks (bottom first), grouped by colour inside a chunk
        final int CHUNKS = 48;
        int layersPer = Math.max(1, (lastLayer + CHUNKS - 1) / CHUNKS);
        for (int L0 = 0; L0 < lastLayer; L0 += layersPer) {
            if (gen >= 0 && generation.get() != gen) return false;
            int L1 = Math.min(lastLayer, L0 + layersPer);
            if (sh.layerFirst[L0] >= sh.layerFirst[L1]) continue;
            float shade = 0.5f + 0.5f * (L1 / (float) Math.max(1, m.layerCount));
            for (int k = 0; k < GcodeModel.KINDS; k++) {
                if (!shellKind(k) || !s.visible[k]) continue;
                p.setColor(shadeColor(GcodeModel.COLORS[k], shade));
                int n = 0;
                for (int Li = L0; Li < L1; Li++) {
                    int a = sh.layerFirst[Li], bEnd = sh.layerFirst[Li + 1];
                    if (a >= bEnd) continue;
                    float z = m.z(Li);
                    // thin out evenly: start each layer at an offset so dropped lines don't line up
                    int first = step == 1 ? a : a + (Li % step);
                    for (int i = first; i < bEnd; i += step) {
                        if (sh.kind[i] != k) continue;
                        int o = i * 4;
                        project(sh.xy[o] * GcodeModel.UNIT, sh.xy[o + 1] * GcodeModel.UNIT, z, cx, cy, cos, sin, cp, sp, fscale, ox, oy, buf, n);
                        project(sh.xy[o + 2] * GcodeModel.UNIT, sh.xy[o + 3] * GcodeModel.UNIT, z, cx, cy, cos, sin, cp, sp, fscale, ox, oy, buf, n + 2);
                        n += 4;
                        if (n == buf.length) {
                            c.drawLines(buf, 0, n, p);
                            n = 0;
                        }
                    }
                }
                if (n > 0) c.drawLines(buf, 0, n, p);
            }
        }

        // current layer: everything that's switched on, full colour
        if (L != null && s.layer < m.layerCount) {
            float z = m.z(s.layer);
            p.setAntiAlias(smooth);
            for (int k = 0; k < GcodeModel.KINDS; k++) {
                if (!s.visible[k] || k == GcodeModel.RETRACT || k == GcodeModel.JUMP) continue;
                boolean thin = k == GcodeModel.TRAVEL || k == GcodeModel.WIPE;
                p.setStrokeWidth(thin ? Math.max(1f, lw / 3) : lw);
                p.setColor(k == GcodeModel.TRAVEL ? 0xCC5C7CFF : GcodeModel.COLORS[k]);
                int n = 0;
                for (int i = 0; i < curCount; i += curStep) {
                    if (L.kind[i] != k) continue;
                    int o = i * 4;
                    project(L.xy[o], L.xy[o + 1], z, cx, cy, cos, sin, cp, sp, fscale, ox, oy, buf, n);
                    project(L.xy[o + 2], L.xy[o + 3], z, cx, cy, cos, sin, cp, sp, fscale, ox, oy, buf, n + 2);
                    n += 4;
                    if (n == buf.length) {
                        c.drawLines(buf, 0, n, p);
                        n = 0;
                    }
                }
                if (n > 0) c.drawLines(buf, 0, n, p);
            }
            if (s.limit >= 0 && curCount > 0) {
                float[] pt = new float[2];
                project(L.xy[(curCount - 1) * 4 + 2], L.xy[(curCount - 1) * 4 + 3], z, cx, cy, cos, sin, cp, sp, fscale, ox, oy, pt, 0);
                Paint nd = new Paint(Paint.ANTI_ALIAS_FLAG);
                nd.setColor(HubUi.ACCENT);
                c.drawCircle(pt[0], pt[1], 5.5f * s.density, nd);
            }
        }
        return gen < 0 || generation.get() == gen;
    }

    private static void project(float x, float y, float z, float cx, float cy, double cos, double sin, double cp, double sp,
                                float scale, float ox, float oy, float[] out, int at) {
        double dx = x - cx, dy = y - cy;
        double u = dx * cos - dy * sin;
        double v = dx * sin + dy * cos;
        double up = z * cp + v * sp;
        out[at] = (float) (ox + u * scale);
        out[at + 1] = (float) (oy - up * scale);
    }

    private static int shadeColor(int c, float f) {
        int r = (int) (Color.red(c) * f), g = (int) (Color.green(c) * f), b = (int) (Color.blue(c) * f);
        return Color.argb(255, Math.min(255, r), Math.min(255, g), Math.min(255, b));
    }
}
