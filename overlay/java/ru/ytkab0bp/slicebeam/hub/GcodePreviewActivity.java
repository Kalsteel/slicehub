package ru.ytkab0bp.slicebeam.hub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * SliceHub's G-code viewer: works for prints of any size because it reads one layer at a time.
 * Layer slider, move-by-move scrubbing, every feature type (supports included) with its own colour
 * and time, travel / wipe / retraction / seam markers, 2D and 3D views, the slicer's print time
 * for the printer, and Share / Save.
 */
@SuppressWarnings("deprecation")
public class GcodePreviewActivity extends Activity {
    private static final String EXTRA_PATH = "path";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_TOKEN = "token";
    private static final int REQUEST_OPEN = 4201, REQUEST_SAVE = 4202;
    /** Only SliceHub itself can ask to open a file by path (this screen also accepts files from other apps). */
    private static final String TOKEN = java.util.UUID.randomUUID().toString();

    public static void open(Context ctx, File gcode, String title) {
        Intent i = new Intent(ctx, GcodePreviewActivity.class);
        if (gcode != null) i.putExtra(EXTRA_PATH, gcode.getAbsolutePath());
        i.putExtra(EXTRA_TOKEN, TOKEN);
        if (title != null) i.putExtra(EXTRA_TITLE, title);
        if (!(ctx instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
    }

    /** Opens the viewer with a chooser: recently sliced G-code, or a file from the phone. */
    public static void choose(Context ctx) {
        open(ctx, null, null);
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile boolean cancelled;

    private GcodeModel model;
    private File file;
    private String title;

    private GcodeView view;
    private TextView titleText, subtitleText, timeValue, timeCaption, filamentValue, filamentCaption, layersValue, layersCaption;
    private TextView layerText, zText, layerInfo, moveText;
    private SeekBar layerBar, moveBar;
    private LinearLayout chips;
    private FrameLayout busy;
    private TextView busyText;
    private TextView mode2d, mode3d;
    private int currentLayer;
    private GcodeModel.Layer loadedLayer;
    private volatile int wantedLayer = -1;
    private boolean layerTaskQueued;

    private int dp(float v) {
        return HubUi.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HubUi.styleWindow(this);
        buildUi();

        boolean fromUs = TOKEN.equals(getIntent().getStringExtra(EXTRA_TOKEN));
        String path = fromUs ? getIntent().getStringExtra(EXTRA_PATH) : null;
        title = getIntent().getStringExtra(EXTRA_TITLE);
        Uri data = getIntent().getData();
        if (data == null && Intent.ACTION_SEND.equals(getIntent().getAction())) {
            data = android.os.Build.VERSION.SDK_INT >= 33
                    ? getIntent().getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                    : getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (path != null) {
            load(new File(path));
        } else if (data != null) {
            importAndLoad(data);
        } else if (fromUs) {
            showChooser();
        } else {
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        cancelled = true;
        io.shutdownNow();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(HubUi.BG);
        HubUi.applyInsets(root);

        // top bar
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(6), dp(10), dp(4));
        android.widget.ImageView back = new android.widget.ImageView(this);
        back.setImageDrawable(new HubIcons(HubIcons.BACK, HubUi.TEXT));
        back.setPadding(dp(10), dp(10), dp(10), dp(10));
        back.setBackground(HubUi.pressable(HubUi.BG, dp(21)));
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(6), 0, dp(6), 0);
        titleText = HubUi.text(this, "G-code viewer", 17, HubUi.TEXT, true);
        titleText.setSingleLine(true);
        titleText.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        subtitleText = HubUi.text(this, "", 12.5f, HubUi.TEXT_DIM, false);
        subtitleText.setSingleLine(true);
        subtitleText.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(titleText);
        titles.addView(subtitleText);
        bar.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(smallButton("Share", v -> share()));
        View gap = new View(this);
        bar.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
        bar.addView(smallButton("Save", v -> saveAs()));
        root.addView(bar);

        // stats
        LinearLayout stats = new LinearLayout(this);
        stats.setPadding(dp(12), dp(4), dp(12), dp(8));
        TextView[] t = stat(stats, "Print time");
        timeValue = t[0];
        timeCaption = t[1];
        t = stat(stats, "Filament");
        filamentValue = t[0];
        filamentCaption = t[1];
        t = stat(stats, "Layers");
        layersValue = t[0];
        layersCaption = t[1];
        root.addView(stats);

        // drawing area
        FrameLayout stage = new FrameLayout(this);
        view = new GcodeView(this);
        view.setListener(msg -> {
            if (msg == null) busy.setVisibility(View.GONE);
            else showBusy(msg);
        });
        stage.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout modes = new LinearLayout(this);
        modes.setBackground(HubUi.rounded(HubUi.CARD, dp(18)));
        modes.setPadding(dp(3), dp(3), dp(3), dp(3));
        mode2d = modeButton("Layer");
        mode3d = modeButton("3D");
        mode2d.setOnClickListener(v -> setMode(false));
        mode3d.setOnClickListener(v -> setMode(true));
        modes.addView(mode2d);
        modes.addView(mode3d);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        mlp.setMargins(dp(12), dp(8), 0, 0);
        stage.addView(modes, mlp);

        TextView fit = smallButton("Fit", v -> view.resetView());
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        flp.setMargins(0, dp(8), dp(12), 0);
        stage.addView(fit, flp);

        busy = new FrameLayout(this);
        busy.setBackgroundColor(0xB307090C);
        busy.setClickable(true);
        LinearLayout busyBox = new LinearLayout(this);
        busyBox.setOrientation(LinearLayout.VERTICAL);
        busyBox.setGravity(Gravity.CENTER_HORIZONTAL);
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(HubUi.ACCENT));
        busyBox.addView(spinner, new LinearLayout.LayoutParams(dp(44), dp(44)));
        busyText = HubUi.text(this, "", 14, HubUi.TEXT, true);
        busyText.setGravity(Gravity.CENTER);
        busyText.setPadding(dp(24), dp(12), dp(24), 0);
        busyBox.addView(busyText);
        busy.addView(busyBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        busy.setVisibility(View.GONE);
        stage.addView(busy, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // bottom panel
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(HubUi.CARD);
        float r = dp(22);
        pbg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(pbg);
        panel.setPadding(dp(16), dp(14), dp(16), dp(10));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        layerText = HubUi.text(this, "Layer –", 16, HubUi.TEXT, true);
        head.addView(layerText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        zText = HubUi.text(this, "", 14, HubUi.ACCENT, true);
        head.addView(zText);
        panel.addView(head);
        layerInfo = HubUi.text(this, "", 12.5f, HubUi.TEXT_DIM, false);
        layerInfo.setPadding(0, dp(2), 0, dp(4));
        panel.addView(layerInfo);

        LinearLayout layerRow = new LinearLayout(this);
        layerRow.setGravity(Gravity.CENTER_VERTICAL);
        layerRow.addView(stepButton("−", v -> stepLayer(-1)));
        layerBar = slider();
        layerRow.addView(layerBar, new LinearLayout.LayoutParams(0, dp(40), 1));
        layerRow.addView(stepButton("+", v -> stepLayer(1)));
        panel.addView(layerRow);

        LinearLayout moveRow = new LinearLayout(this);
        moveRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView ml = HubUi.text(this, "Moves", 12.5f, HubUi.TEXT_DIM, true);
        ml.setPadding(dp(4), 0, dp(4), 0);
        moveRow.addView(ml, new LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.WRAP_CONTENT));
        moveBar = slider();
        moveRow.addView(moveBar, new LinearLayout.LayoutParams(0, dp(36), 1));
        panel.addView(moveRow);
        moveText = HubUi.text(this, "Whole layer", 12, HubUi.TEXT_DIM, false);
        moveText.setPadding(dp(54), 0, 0, dp(6));
        panel.addView(moveText);

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        chips.setPadding(0, dp(2), 0, dp(2));
        chipScroll.addView(chips);
        panel.addView(chipScroll);
        TextView hint = HubUi.text(this, "Tap a colour to show or hide it · long-press to show only that one", 11, 0xFF5D6873, false);
        hint.setPadding(dp(2), dp(4), 0, 0);
        panel.addView(hint);

        root.addView(panel);
        setContentView(root);

        layerBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) showLayer(p);
            }

            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        moveBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) setMoves(p);
            }

            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        setMode(false);
    }

    private TextView[] stat(LinearLayout parent, String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(HubUi.rounded(HubUi.CARD, dp(14)));
        box.setPadding(dp(12), dp(9), dp(10), dp(9));
        TextView l = HubUi.text(this, label.toUpperCase(Locale.ROOT), 10.5f, HubUi.TEXT_DIM, true);
        l.setLetterSpacing(0.06f);
        TextView v = HubUi.text(this, "–", 17, HubUi.TEXT, true);
        v.setSingleLine(true);
        TextView c = HubUi.text(this, "", 11, HubUi.TEXT_DIM, false);
        c.setMaxLines(2);
        c.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(l);
        box.addView(v);
        box.addView(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        if (parent.getChildCount() > 0) lp.leftMargin = dp(8);
        parent.addView(box, lp);
        return new TextView[]{v, c};
    }

    private TextView smallButton(String label, View.OnClickListener l) {
        TextView b = HubUi.text(this, label, 13.5f, HubUi.TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setBackground(HubUi.pressable(HubUi.CARD, dp(17)));
        b.setOnClickListener(l);
        return b;
    }

    private TextView modeButton(String label) {
        TextView b = HubUi.text(this, label, 13.5f, HubUi.TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        return b;
    }

    private TextView stepButton(String label, View.OnClickListener l) {
        TextView b = HubUi.text(this, label, 20, HubUi.TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(HubUi.pressable(HubUi.CARD_PRESSED, dp(18)));
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
        return b;
    }

    private SeekBar slider() {
        SeekBar s = new SeekBar(this);
        s.setProgressTintList(ColorStateList.valueOf(HubUi.ACCENT));
        s.setThumbTintList(ColorStateList.valueOf(HubUi.ACCENT));
        s.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A4550));
        return s;
    }

    private void setMode(boolean threeD) {
        mode2d.setBackground(threeD ? null : HubUi.rounded(HubUi.CARD_PRESSED, dp(15)));
        mode3d.setBackground(threeD ? HubUi.rounded(HubUi.CARD_PRESSED, dp(15)) : null);
        mode2d.setTextColor(threeD ? HubUi.TEXT_DIM : HubUi.ACCENT);
        mode3d.setTextColor(threeD ? HubUi.ACCENT : HubUi.TEXT_DIM);
        if (view != null) view.set3d(threeD);
    }

    private void showBusy(String msg) {
        busyText.setText(msg);
        busy.setVisibility(View.VISIBLE);
    }

    // ---------------------------------------------------------------- loading

    private void load(File f) {
        file = f;
        if (title == null) title = f.getName();
        titleText.setText(title);
        subtitleText.setText(HubUi.formatSize(f.length()));
        showBusy("Reading G-code…");
        io.execute(() -> {
            try {
                GcodeModel m = GcodeModel.load(f, new File(getCacheDir(), "gcode_view"), p -> {
                    HubUi.MAIN.post(() -> {
                        if (!cancelled && busy.getVisibility() == View.VISIBLE && model == null) {
                            busyText.setText(String.format(Locale.US, "Reading G-code… %d%%", Math.round(p * 100)));
                        }
                    });
                    return !cancelled;
                });
                HubUi.MAIN.post(() -> onLoaded(m));
            } catch (Throwable t) {
                if (cancelled) return;
                HubUi.MAIN.post(() -> failed(t.getMessage() != null ? t.getMessage() : t.toString()));
            }
        });
    }

    private void failed(String message) {
        busy.setVisibility(View.GONE);
        HubUi.styled(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Couldn't read this G-code")
                .setMessage(message)
                .setPositiveButton("OK", (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show());
    }

    private void onLoaded(GcodeModel m) {
        if (isFinishing()) return;
        model = m;
        busy.setVisibility(View.GONE);
        if (m.layerCount == 0) {
            failed("No moves were found in this file.");
            return;
        }
        view.setModel(m);

        // header
        StringBuilder sub = new StringBuilder();
        if (m.printer != null) sub.append(m.printer).append(" · ");
        if (m.filamentType != null) sub.append(m.filamentType).append(" · ");
        sub.append(HubUi.formatSize(file.length()));
        subtitleText.setText(sub);

        timeValue.setText(GcodeModel.formatTime(m.totalTime()));
        timeCaption.setText(m.timeFromSlicer
                ? (m.printer != null ? "Slicer estimate for " + m.printer : "Slicer estimate for this printer")
                : "SliceHub estimate (file has none)");
        double meters = !Double.isNaN(m.filamentMm) ? m.filamentMm / 1000 : sumFilament(m) / 1000;
        filamentValue.setText(String.format(Locale.US, "%.2f m", meters));
        filamentCaption.setText(!Double.isNaN(m.filamentGrams) ? String.format(Locale.US, "%.1f g", m.filamentGrams) : "");
        layersValue.setText(String.valueOf(m.layerCount));
        layersCaption.setText(String.format(Locale.US, "%.2f mm tall", m.maxZ));

        buildChips();
        layerBar.setMax(Math.max(0, m.layerCount - 1));
        layerBar.setProgress(m.layerCount - 1);
        showLayer(m.layerCount - 1);
    }

    private static double sumFilament(GcodeModel m) {
        double s = 0;
        for (double v : m.kindFilament) s += v;
        return s;
    }

    // ---------------------------------------------------------------- layers & moves

    private void stepLayer(int d) {
        if (model == null) return;
        int l = Math.max(0, Math.min(model.layerCount - 1, currentLayer + d));
        layerBar.setProgress(l);
        showLayer(l);
    }

    private void showLayer(int l) {
        if (model == null) return;
        currentLayer = l;
        GcodeModel m = model;
        layerText.setText(String.format(Locale.US, "Layer %d / %d", l + 1, m.layerCount));
        zText.setText(String.format(Locale.US, "Z %.2f mm", m.z(l)));
        double done = m.timeUntilEnd(l), total = m.totalTime();
        layerInfo.setText(String.format(Locale.US, "Height %.2f mm · this layer %s · done by here %s (%d%%)",
                m.height(l), GcodeModel.formatTime(m.time(l)), GcodeModel.formatTime(done),
                total > 0 ? Math.round(done * 100 / total) : 0));
        wantedLayer = l;
        if (!layerTaskQueued) {
            layerTaskQueued = true;
            io.execute(this::readWantedLayer);
        }
    }

    /** Reads the most recently asked-for layer (skips layers the slider has already moved past). */
    private void readWantedLayer() {
        int l = wantedLayer;
        GcodeModel.Layer cur = null, below = null;
        try {
            cur = model.readLayer(l);
            if (l > 0) below = model.readLayer(l - 1);
        } catch (Throwable t) {
            // leave empty
        }
        final GcodeModel.Layer c = cur, b = below;
        HubUi.MAIN.post(() -> {
            layerTaskQueued = false;
            if (isFinishing()) return;
            if (wantedLayer != l) {
                showLayer(wantedLayer);
                return;
            }
            loadedLayer = c;
            view.setLayer(l, c, b);
            int n = c != null ? c.count : 0;
            moveBar.setMax(Math.max(1, n));
            moveBar.setProgress(moveBar.getMax());
            moveText.setText(String.format(Locale.US, "Whole layer · %,d moves", n));
        });
    }

    private void setMoves(int p) {
        GcodeModel.Layer L = loadedLayer;
        if (L == null) return;
        if (p >= L.count) {
            view.setMoveLimit(-1);
            moveText.setText(String.format(Locale.US, "Whole layer · %,d moves", L.count));
            return;
        }
        int n = Math.max(1, p);
        view.setMoveLimit(n);
        int k = L.kind[n - 1];
        moveText.setText(String.format(Locale.US, "Move %,d / %,d · %s", n, L.count, GcodeModel.NAMES[k]));
    }

    // ---------------------------------------------------------------- feature chips

    private final List<TextView> chipViews = new ArrayList<>();

    private void buildChips() {
        chips.removeAllViews();
        chipViews.clear();
        GcodeModel m = model;
        long[] present = new long[GcodeModel.KINDS];
        for (int i = 0; i < m.layerCount; i++)
            for (int k = 0; k < GcodeModel.KINDS; k++) present[k] += m.count(i, k);

        for (int k = GcodeModel.FIRST_EXTRUSION; k <= GcodeModel.LAST_EXTRUSION; k++) {
            if (present[k] == 0) continue;
            String label = GcodeModel.NAMES[k];
            if (m.kindTime[k] >= 1) label += "  " + GcodeModel.formatTime(m.kindTime[k]);
            addChip(label, GcodeModel.COLORS[k], k);
        }
        if (present[GcodeModel.TRAVEL] > 0) addChip("Travel", 0xFF5C7CFF, GcodeModel.TRAVEL);
        if (present[GcodeModel.WIPE] > 0) addChip("Wipe", GcodeModel.COLORS[GcodeModel.WIPE], GcodeModel.WIPE);
        if (present[GcodeModel.RETRACT] > 0) addChip("Retractions", GcodeModel.COLORS[GcodeModel.RETRACT], GcodeModel.RETRACT);
        if (present[GcodeModel.OUTER_WALL] > 0) addChip("Seams", 0xFFF5F5F5, -1);
        addChip("Layer below", 0xFF6B7681, -2);
        refreshChips();
    }

    private void addChip(String label, int color, int kind) {
        TextView c = HubUi.text(this, label, 13, HubUi.TEXT, true);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setSingleLine(true);
        GradientDrawable dotShape = new GradientDrawable();
        dotShape.setShape(GradientDrawable.OVAL);
        dotShape.setColor(color);
        dotShape.setSize(dp(10), dp(10));
        c.setCompoundDrawablesRelativeWithIntrinsicBounds(dotShape, null, null, null);
        c.setCompoundDrawablePadding(dp(7));
        c.setPadding(dp(11), dp(7), dp(13), dp(7));
        c.setTag(kind);
        c.setOnClickListener(v -> toggle(kind));
        c.setOnLongClickListener(v -> {
            solo(kind);
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(7);
        chips.addView(c, lp);
        chipViews.add(c);
    }

    private boolean isOn(int kind) {
        if (kind == -1) return view.showSeams;
        if (kind == -2) return view.showPrevious;
        return view.visible[kind];
    }

    private void toggle(int kind) {
        if (kind == -1) view.showSeams = !view.showSeams;
        else if (kind == -2) view.showPrevious = !view.showPrevious;
        else view.visible[kind] = !view.visible[kind];
        view.refresh();
        refreshChips();
    }

    private boolean[] beforeSolo;

    /** Long-press: show only this feature; long-press again to bring everything back. */
    private void solo(int kind) {
        if (kind < 0) {
            toggle(kind);
            return;
        }
        boolean alreadySolo = view.visible[kind];
        for (int k = 0; k < GcodeModel.KINDS; k++) if (k != kind && view.visible[k]) alreadySolo = false;
        if (alreadySolo && beforeSolo != null) {
            System.arraycopy(beforeSolo, 0, view.visible, 0, GcodeModel.KINDS);
            beforeSolo = null;
        } else {
            beforeSolo = view.visible.clone();
            Arrays.fill(view.visible, false);
            view.visible[kind] = true;
        }
        view.refresh();
        refreshChips();
    }

    private void refreshChips() {
        for (TextView c : chipViews) {
            int kind = (Integer) c.getTag();
            boolean on = isOn(kind);
            if (on) {
                c.setBackground(HubUi.pressable(HubUi.CARD_PRESSED, dp(16)));
                c.setTextColor(HubUi.TEXT);
                c.setAlpha(1f);
            } else {
                GradientDrawable off = new GradientDrawable();
                off.setCornerRadius(dp(16));
                off.setStroke(dp(1), 0xFF2A333C);
                c.setBackground(off);
                c.setTextColor(HubUi.TEXT_DIM);
                c.setAlpha(0.6f);
            }
            c.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
    }

    // ---------------------------------------------------------------- choosing a file

    private void showChooser() {
        File dir = new File(ModelImporter.modelsDir(this), "sliced");
        File[] saved = dir.listFiles((java.io.FileFilter) f -> f.isFile());
        List<File> files = new ArrayList<>();
        if (saved != null) files.addAll(Arrays.asList(saved));
        java.util.Collections.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String[] items = new String[files.size() + 1];
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            items[i] = f.getName() + "  ·  " + HubUi.formatSize(f.length());
        }
        items[files.size()] = "Open a G-code file from your phone…";
        HubUi.styled(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(files.isEmpty() ? "View a G-code file" : "Recently sliced")
                .setItems(items, (d, which) -> {
                    if (which < files.size()) {
                        load(files.get(which));
                    } else {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        startActivityForResult(i, REQUEST_OPEN);
                    }
                })
                .setOnCancelListener(d -> finish())
                .show());
    }

    private void importAndLoad(Uri uri) {
        showBusy("Copying file…");
        io.execute(() -> {
            try {
                String name = displayName(uri);
                if (name == null || name.isEmpty()) name = "print.gcode";
                File dir = new File(getCacheDir(), "gcode_open");
                File[] old = dir.listFiles();
                if (old != null) for (File o : old) o.delete();
                dir.mkdirs();
                File out = new File(dir, name.replaceAll("[\\\\/:*?\"<>|]", "_"));
                copy(getContentResolver().openInputStream(uri), new FileOutputStream(out));
                final String n = name;
                HubUi.MAIN.post(() -> {
                    title = n;
                    load(out);
                });
            } catch (Throwable t) {
                HubUi.MAIN.post(() -> failed(t.getMessage() != null ? t.getMessage() : t.toString()));
            }
        });
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return uri.getLastPathSegment();
    }

    // ---------------------------------------------------------------- share / save

    private void share() {
        if (file == null) return;
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/octet-stream");
            send.putExtra(Intent.EXTRA_STREAM, HubUi.uriFor(this, file));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, title));
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't share: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void saveAs() {
        if (file == null) return;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, title != null ? title : file.getName());
        startActivityForResult(i, REQUEST_SAVE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_OPEN) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) importAndLoad(data.getData());
            else if (model == null) finish();
        } else if (requestCode == REQUEST_SAVE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri target = data.getData();
            File src = file;
            io.execute(() -> {
                try {
                    copy(new FileInputStream(src), getContentResolver().openOutputStream(target));
                    HubUi.MAIN.post(() -> Toast.makeText(this, "G-code saved", Toast.LENGTH_SHORT).show());
                } catch (Throwable t) {
                    HubUi.MAIN.post(() -> Toast.makeText(this, "Couldn't save: " + t.getMessage(), Toast.LENGTH_LONG).show());
                }
            });
        }
    }

    private static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        try (InputStream i = in; OutputStream o = out) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = i.read(buf)) > 0) o.write(buf, 0, n);
        }
    }
}
