package com.litedesk.app.video;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import com.litedesk.app.protocol.InputProtocol;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lightweight hardware-friendly remote PC cursor overlay for Android API 19+.
 * Aligned pixel-for-pixel with the SurfaceView displaying the remote desktop.
 *
 * Draws either a decoded RGBA cursor bitmap (when uncompressed RGBA is received)
 * or a crisp high-contrast vector Windows arrow pointer anchored at tip (0, 0).
 */
public class CursorOverlayView extends View {

    private static final int MAX_CACHED_CURSORS = 24;

    private static final class CursorShape {
        final Bitmap bitmap;
        final int hotX;
        final int hotY;
        final int width;
        final int height;

        CursorShape(Bitmap bitmap, int hotX, int hotY, int width, int height) {
            this.bitmap = bitmap;
            this.hotX = hotX;
            this.hotY = hotY;
            this.width = width;
            this.height = height;
        }
    }

    private final Path arrowPath = new Path();
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF dstRect = new RectF();
    private final float shadowDx;
    private final float shadowDy;

    private final LinkedHashMap<Long, CursorShape> shapeCache =
            new LinkedHashMap<Long, CursorShape>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, CursorShape> eldest) {
                    if (size() > MAX_CACHED_CURSORS) {
                        CursorShape old = eldest.getValue();
                        if (old != null && old.bitmap != null && !old.bitmap.isRecycled()) {
                            old.bitmap.recycle();
                        }
                        return true;
                    }
                    return false;
                }
            };

    private int displayOffsetX = 0;
    private int displayOffsetY = 0;
    private int remoteWidth = 1280;
    private int remoteHeight = 720;

    private int remoteX = 640;
    private int remoteY = 360;
    private boolean hasPosition = false;
    private boolean cursorEnabled = true;
    private boolean cursorEmbedded = false;
    private long activeCursorId = 0L;

    public CursorOverlayView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);

        // Faithful Windows 100% DPI arrow geometry in remote PC pixels (~10x16 px),
        // dynamically scaled in onDraw() by the exact PC-to-tablet video ratio.
        arrowPath.moveTo(0f, 0f);
        arrowPath.lineTo(0f, 13.5f);
        arrowPath.lineTo(3.1f, 10.6f);
        arrowPath.lineTo(5.3f, 15.5f);
        arrowPath.lineTo(7.1f, 14.7f);
        arrowPath.lineTo(4.9f, 9.8f);
        arrowPath.lineTo(9.4f, 9.8f);
        arrowPath.close();

        shadowDx = 0.6f;
        shadowDy = 0.8f;

        shadowPaint.setStyle(Paint.Style.FILL);
        shadowPaint.setColor(Color.parseColor("#44000000"));

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(Color.BLACK);
        strokePaint.setStrokeWidth(1.15f);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(Color.WHITE);
    }

    /**
     * Computes the cursor scale factor matching the remote desktop's video scaling ratio
     * on the SurfaceView, clamped to keep the pointer crisp on extreme resolutions.
     */
    public static float computeCursorScale(int viewW, int viewH, int remoteW, int remoteH) {
        if (viewW <= 0 || viewH <= 0 || remoteW <= 0 || remoteH <= 0) {
            return 1.0f;
        }
        float scale = Math.min((float) viewW / (float) remoteW, (float) viewH / (float) remoteH);
        return Math.max(0.55f, Math.min(1.50f, scale));
    }

    public void setDisplayBounds(int displayX, int displayY, int width, int height) {
        this.displayOffsetX = displayX;
        this.displayOffsetY = displayY;
        if (width > 0) this.remoteWidth = width;
        if (height > 0) this.remoteHeight = height;
        invalidate();
    }

    public void setCursorEnabled(boolean enabled) {
        this.cursorEnabled = enabled;
        invalidate();
    }

    public boolean isCursorEnabled() {
        return cursorEnabled;
    }

    public void setCursorEmbedded(boolean embedded) {
        this.cursorEmbedded = embedded;
        invalidate();
    }

    public void setRemotePosition(int x, int y) {
        if (!hasPosition || this.remoteX != x || this.remoteY != y) {
            this.remoteX = x;
            this.remoteY = y;
            this.hasPosition = true;
            invalidate();
        }
    }

    /**
     * Caches a cursor shape if uncompressed RGBA pixels are supplied (width * height * 4 bytes).
     * Compressed zstd payloads safely fall back to the crisp vector arrow pointer.
     */
    public void registerCursorData(long id, int hotX, int hotY, int width, int height, byte[] colors) {
        this.activeCursorId = id;
        if (colors == null || width <= 0 || height <= 0 || width > 256 || height > 256) {
            invalidate();
            return;
        }
        int expectedBytes = width * height * 4;
        if (colors.length != expectedBytes) {
            // Compressed payload (e.g. zstd): keep crisp vector pointer fallback
            invalidate();
            return;
        }
        try {
            int pixelCount = width * height;
            int[] argb = new int[pixelCount];
            for (int i = 0; i < pixelCount; i++) {
                int off = i * 4;
                int r = colors[off] & 0xFF;
                int g = colors[off + 1] & 0xFF;
                int b = colors[off + 2] & 0xFF;
                int a = colors[off + 3] & 0xFF;
                argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
            }
            Bitmap bmp = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888);
            int clampedHotX = Math.max(0, Math.min(width - 1, hotX));
            int clampedHotY = Math.max(0, Math.min(height - 1, hotY));
            CursorShape old = shapeCache.put(id, new CursorShape(bmp, clampedHotX, clampedHotY, width, height));
            if (old != null && old.bitmap != null && !old.bitmap.isRecycled()) {
                old.bitmap.recycle();
            }
        } catch (Throwable ignored) {
            // Fall back to vector pointer
        }
        invalidate();
    }

    public void selectCursorId(long id) {
        if (this.activeCursorId != id) {
            this.activeCursorId = id;
            invalidate();
        }
    }

    public void releaseBitmaps() {
        for (CursorShape shape : shapeCache.values()) {
            if (shape != null && shape.bitmap != null && !shape.bitmap.isRecycled()) {
                shape.bitmap.recycle();
            }
        }
        shapeCache.clear();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!cursorEnabled || cursorEmbedded || !hasPosition) {
            return;
        }
        int vw = getWidth();
        int vh = getHeight();
        float[] pt = InputProtocol.mapRemoteToSurface(
                remoteX, remoteY, vw, vh,
                displayOffsetX, displayOffsetY,
                remoteWidth, remoteHeight
        );
        if (pt == null) {
            return;
        }

        float scale = computeCursorScale(vw, vh, remoteWidth, remoteHeight);

        CursorShape shape = shapeCache.get(activeCursorId);
        if (shape != null && shape.bitmap != null && !shape.bitmap.isRecycled()) {
            float left = pt[0] - shape.hotX * scale;
            float top = pt[1] - shape.hotY * scale;
            dstRect.set(left, top, left + shape.width * scale, top + shape.height * scale);
            canvas.drawBitmap(shape.bitmap, null, dstRect, bitmapPaint);
            return;
        }

        canvas.save();
        canvas.translate(pt[0], pt[1]);
        canvas.scale(scale, scale);

        canvas.save();
        canvas.translate(shadowDx, shadowDy);
        canvas.drawPath(arrowPath, shadowPaint);
        canvas.restore();

        canvas.drawPath(arrowPath, strokePaint);
        canvas.drawPath(arrowPath, fillPaint);

        canvas.restore();
    }
}
