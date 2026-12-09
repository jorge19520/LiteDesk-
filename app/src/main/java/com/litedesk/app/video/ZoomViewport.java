package com.litedesk.app.video;

/**
 * Computes local pinch-to-zoom and pan viewport geometry inside the Android app
 * without sending any zoom events to the remote PC.
 */
public final class ZoomViewport {

    public static final float MIN_SCALE = 1.0f;
    public static final float MAX_SCALE = 4.0f;

    private float scale = 1.0f;
    private float panX = 0f;
    private float panY = 0f;

    private int parentW = 0;
    private int parentH = 0;
    private int remoteW = 1280;
    private int remoteH = 720;

    private int viewLeft = 0;
    private int viewTop = 0;
    private int viewW = 0;
    private int viewH = 0;

    public void setBounds(int parentW, int parentH, int remoteW, int remoteH) {
        if (parentW > 0) this.parentW = parentW;
        if (parentH > 0) this.parentH = parentH;
        if (remoteW > 0) this.remoteW = remoteW;
        if (remoteH > 0) this.remoteH = remoteH;
        recompute();
    }

    public float getScale() {
        return scale;
    }

    public boolean isZoomed() {
        return scale > 1.02f;
    }

    public int getViewLeft() {
        return viewLeft;
    }

    public int getViewTop() {
        return viewTop;
    }

    public int getViewW() {
        return viewW;
    }

    public int getViewH() {
        return viewH;
    }

    public void reset() {
        scale = MIN_SCALE;
        panX = 0f;
        panY = 0f;
        recompute();
    }

    public void snapToUnitIfClose() {
        if (scale <= 1.04f) {
            reset();
        }
    }

    /**
     * Applies simultaneous 4-finger zoom around the centroid focal point plus panning.
     */
    public void applyFourFingerTransform(
            float prevCx, float prevCy, float prevRadius,
            float curCx, float curCy, float curRadius
    ) {
        if (parentW <= 0 || parentH <= 0 || remoteW <= 0 || remoteH <= 0) {
            return;
        }
        recompute();
        if (viewW <= 0 || viewH <= 0) {
            return;
        }

        float oldLeft = viewLeft;
        float oldTop = viewTop;
        float oldW = viewW;
        float oldH = viewH;

        float factor = 1.0f;
        if (prevRadius > 12f && curRadius > 12f) {
            factor = curRadius / prevRadius;
            factor = Math.max(0.75f, Math.min(1.35f, factor));
        }

        float newScale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, scale * factor));
        float u = (prevCx - oldLeft) / oldW;
        float v = (prevCy - oldTop) / oldH;

        float fitScale = Math.min((float) parentW / remoteW, (float) parentH / remoteH);
        float newW = remoteW * fitScale * newScale;
        float newH = remoteH * fitScale * newScale;

        float newLeft = curCx - u * newW;
        float newTop = curCy - v * newH;

        scale = newScale;
        panX = newLeft - (parentW - newW) * 0.5f;
        panY = newTop - (parentH - newH) * 0.5f;
        recompute();
    }

    public void recompute() {
        if (parentW <= 0 || parentH <= 0 || remoteW <= 0 || remoteH <= 0) {
            return;
        }
        float fitScale = Math.min((float) parentW / remoteW, (float) parentH / remoteH);
        float curW = remoteW * fitScale * scale;
        float curH = remoteH * fitScale * scale;

        float maxPanX = Math.max(0f, (curW - parentW) * 0.5f);
        float maxPanY = Math.max(0f, (curH - parentH) * 0.5f);
        panX = Math.max(-maxPanX, Math.min(maxPanX, panX));
        panY = Math.max(-maxPanY, Math.min(maxPanY, panY));

        viewW = Math.max(1, Math.round(curW));
        viewH = Math.max(1, Math.round(curH));
        viewLeft = Math.round((parentW - curW) * 0.5f + panX);
        viewTop = Math.round((parentH - curH) * 0.5f + panY);
    }

    /**
     * Converts touch coordinates in the full parent touch layer into coordinates local to the
     * scaled/panned SurfaceView.
     */
    public float toSurfaceLocalX(float parentTouchX) {
        return parentTouchX - viewLeft;
    }

    public float toSurfaceLocalY(float parentTouchY) {
        return parentTouchY - viewTop;
    }
}
