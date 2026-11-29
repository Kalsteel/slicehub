package ru.ytkab0bp.slicebeam.hub;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Stroke icons drawn on a 24x24 grid, so they stay razor sharp at any screen density. */
public final class HubIcons extends Drawable {
    public static final int CLOSE = 0, BACK = 1, FORWARD = 2, RELOAD = 3, SEARCH = 4, DOWNLOAD = 5, LOCK = 6;

    private final int type;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public HubIcons(int type, int color) {
        this.type = type;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height()) / 24f;
        c.save();
        c.translate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f);
        c.scale(s, s);
        paint.setStrokeWidth(2f);
        path.reset();
        switch (type) {
            case CLOSE:
                path.moveTo(6.5f, 6.5f); path.lineTo(17.5f, 17.5f);
                path.moveTo(17.5f, 6.5f); path.lineTo(6.5f, 17.5f);
                break;
            case BACK:
                path.moveTo(14.5f, 5.5f); path.lineTo(8f, 12f); path.lineTo(14.5f, 18.5f);
                break;
            case FORWARD:
                path.moveTo(9.5f, 5.5f); path.lineTo(16f, 12f); path.lineTo(9.5f, 18.5f);
                break;
            case RELOAD:
                path.addArc(new RectF(5f, 5f, 19f, 19f), -60, 300);
                path.moveTo(15.2f, 3.6f); path.lineTo(15.6f, 6.9f); path.lineTo(12.4f, 7.6f);
                break;
            case SEARCH:
                path.addCircle(11f, 11f, 6.2f, Path.Direction.CW);
                path.moveTo(15.8f, 15.8f); path.lineTo(20f, 20f);
                break;
            case DOWNLOAD:
                path.moveTo(12f, 4.5f); path.lineTo(12f, 15f);
                path.moveTo(7.5f, 10.5f); path.lineTo(12f, 15f); path.lineTo(16.5f, 10.5f);
                path.moveTo(5f, 19.5f); path.lineTo(19f, 19.5f);
                break;
            case LOCK:
                paint.setStrokeWidth(1.8f);
                path.addRoundRect(new RectF(6f, 10.5f, 18f, 19.5f), 2.5f, 2.5f, Path.Direction.CW);
                path.moveTo(8.8f, 10.5f); path.lineTo(8.8f, 8f);
                path.cubicTo(8.8f, 4.3f, 15.2f, 4.3f, 15.2f, 8f); path.lineTo(15.2f, 10.5f);
                break;
        }
        c.drawPath(path, paint);
        c.restore();
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return -1; }
    @Override public int getIntrinsicHeight() { return -1; }
}
