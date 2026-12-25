package com.photosorter.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/**
 * Custom ImageView supporting smooth pinch-to-zoom, pan when zoomed,
 * double-tap zoom toggle (1x <-> 2.6x), and optional normalized zoom sync
 * for side-by-side photo comparison.
 */
public class ZoomImageView extends ImageView {

    public interface TransformListener {
        void onTransformChanged(float scale, float normPanX, float normPanY);
    }

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];

    private float minScale = 1f;
    private float maxScale = 5f;
    private float curScale = 1f;
    private float normPanX = 0f; // -1..1
    private float normPanY = 0f; // -1..1

    private float baseWidth = 0f;
    private float baseHeight = 0f;

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private final PointF lastTouch = new PointF();
    private boolean isDragging = false;
    private boolean isSyncing = false;
    private TransformListener transformListener;

    public ZoomImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                float next = clamp(curScale * factor, minScale, maxScale);
                if (next != curScale) {
                    curScale = next;
                    if (curScale <= 1.01f) {
                        normPanX = 0f;
                        normPanY = 0f;
                    }
                    applyMatrix(true);
                }
                return true;
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (curScale > 1.2f) {
                    curScale = 1f;
                    normPanX = 0f;
                    normPanY = 0f;
                } else {
                    curScale = 2.6f;
                    float vw = Math.max(1f, getWidth());
                    float vh = Math.max(1f, getHeight());
                    normPanX = clamp(-((e.getX() - vw / 2f) / (vw / 2f)) * 0.6f, -1f, 1f);
                    normPanY = clamp(-((e.getY() - vh / 2f) / (vh / 2f)) * 0.6f, -1f, 1f);
                }
                applyMatrix(true);
                return true;
            }
        });
    }

    public void setTransformListener(TransformListener listener) {
        this.transformListener = listener;
    }

    public void resetZoom() {
        curScale = 1f;
        normPanX = 0f;
        normPanY = 0f;
        applyMatrix(false);
    }

    public void applyExternalTransform(float scale, float panX, float panY) {
        isSyncing = true;
        curScale = clamp(scale, minScale, maxScale);
        normPanX = clamp(panX, -1f, 1f);
        normPanY = clamp(panY, -1f, 1f);
        applyMatrix(false);
        isSyncing = false;
    }

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        resetZoom();
        post(new Runnable() {
            @Override
            public void run() {
                applyMatrix(false);
            }
        });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        applyMatrix(false);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);

        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                lastTouch.set(event.getX(), event.getY());
                isDragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(curScale > 1.05f);
                break;
            case MotionEvent.ACTION_MOVE:
                if (isDragging && !scaleDetector.isInProgress() && curScale > 1.05f) {
                    float dx = event.getX() - lastTouch.x;
                    float dy = event.getY() - lastTouch.y;
                    lastTouch.set(event.getX(), event.getY());

                    float maxPanX = Math.max(1f, (baseWidth * curScale - getWidth()) / 2f);
                    float maxPanY = Math.max(1f, (baseHeight * curScale - getHeight()) / 2f);
                    if (baseWidth * curScale > getWidth()) {
                        normPanX = clamp(normPanX + dx / maxPanX, -1f, 1f);
                    }
                    if (baseHeight * curScale > getHeight()) {
                        normPanY = clamp(normPanY + dy / maxPanY, -1f, 1f);
                    }
                    applyMatrix(true);
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                isDragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                break;
        }
        return true;
    }

    private void applyMatrix(boolean notify) {
        Drawable d = getDrawable();
        int vw = getWidth();
        int vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) return;

        float dw = d.getIntrinsicWidth();
        float dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;

        float fitScale = Math.min((float) vw / dw, (float) vh / dh);
        baseWidth = dw * fitScale;
        baseHeight = dh * fitScale;

        float totalScale = fitScale * curScale;
        float scaledW = dw * totalScale;
        float scaledH = dh * totalScale;

        float maxPanX = Math.max(0f, (scaledW - vw) / 2f);
        float maxPanY = Math.max(0f, (scaledH - vh) / 2f);

        float tx = (vw - scaledW) / 2f + normPanX * maxPanX;
        float ty = (vh - scaledH) / 2f + normPanY * maxPanY;

        matrix.reset();
        matrix.postScale(totalScale, totalScale);
        matrix.postTranslate(tx, ty);
        setImageMatrix(matrix);

        if (notify && !isSyncing && transformListener != null) {
            transformListener.onTransformChanged(curScale, normPanX, normPanY);
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
