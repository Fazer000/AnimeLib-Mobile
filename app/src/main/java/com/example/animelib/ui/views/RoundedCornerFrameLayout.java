package com.example.animelib.ui.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Custom FrameLayout that clips all child views (including TextureView / SurfaceView in ExoPlayer)
 * with anti-aliased rounded corners using both RenderThread Outline clipping and canvas clipPath.
 */
public class RoundedCornerFrameLayout extends FrameLayout {

    private float cornerRadiusPx = 0f;
    private boolean hasCustomClipBounds = false;
    private float clipLeft = 0f;
    private float clipTop = 0f;
    private float clipRight = 0f;
    private float clipBottom = 0f;
    private boolean hasCustomShadowBounds = false;
    private float shadowLeft = 0f;
    private float shadowTop = 0f;
    private float shadowRight = 0f;
    private float shadowBottom = 0f;
    private final Path clipPath = new Path();
    private final RectF rectF = new RectF();
    private ViewOutlineProvider outlineProvider;

    public RoundedCornerFrameLayout(@NonNull Context context) {
        super(context);
        init();
    }

    public RoundedCornerFrameLayout(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public RoundedCornerFrameLayout(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            outlineProvider = new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w <= 0 || h <= 0) {
                        outline.setEmpty();
                        return;
                    }
                    if (cornerRadiusPx > 0.5f) {
                        if (hasCustomClipBounds) {
                            int l = Math.max(0, Math.min(w, Math.round(clipLeft)));
                            int t = Math.max(0, Math.min(h, Math.round(clipTop)));
                            int r = Math.max(l, Math.min(w, Math.round(clipRight)));
                            int b = Math.max(t, Math.min(h, Math.round(clipBottom)));
                            if (r > l && b > t) {
                                outline.setRoundRect(l, t, r, b, cornerRadiusPx);
                            } else {
                                outline.setRoundRect(0, 0, w, h, cornerRadiusPx);
                            }
                        } else {
                            outline.setRoundRect(0, 0, w, h, cornerRadiusPx);
                        }
                    } else if (view == RoundedCornerFrameLayout.this && hasCustomShadowBounds) {
                        int l = shadowLeft > 0.5f ? (int) Math.ceil(shadowLeft) : 0;
                        int t = shadowTop > 0.5f ? (int) Math.ceil(shadowTop) : 0;
                        int r = shadowRight < (w - 0.5f) ? (int) Math.floor(shadowRight) : w;
                        int b = shadowBottom < (h - 0.5f) ? (int) Math.floor(shadowBottom) : h;
                        l = Math.max(0, Math.min(w, l));
                        t = Math.max(0, Math.min(h, t));
                        r = Math.max(l, Math.min(w, r));
                        b = Math.max(t, Math.min(h, b));
                        if (r > l && b > t) {
                            outline.setRect(l, t, r, b);
                            outline.setAlpha(1f);
                        } else {
                            outline.setRect(0, 0, w, h);
                        }
                    } else {
                        outline.setRect(0, 0, w, h);
                    }
                }
            };
            setOutlineProvider(outlineProvider);
            setClipToOutline(true);
        }
    }

    public void setVideoShadowBounds(float left, float top, float right, float bottom) {
        if (right <= left || bottom <= top) {
            clearVideoShadowBounds();
            return;
        }
        if (!hasCustomShadowBounds
                || Math.abs(shadowLeft - left) >= 0.5f
                || Math.abs(shadowTop - top) >= 0.5f
                || Math.abs(shadowRight - right) >= 0.5f
                || Math.abs(shadowBottom - bottom) >= 0.5f) {
            hasCustomShadowBounds = true;
            shadowLeft = left;
            shadowTop = top;
            shadowRight = right;
            shadowBottom = bottom;
            updateClipAndOutline();
        }
    }

    public void clearVideoShadowBounds() {
        if (hasCustomShadowBounds) {
            hasCustomShadowBounds = false;
            shadowLeft = 0f;
            shadowTop = 0f;
            shadowRight = 0f;
            shadowBottom = 0f;
            updateClipAndOutline();
        }
    }

    private boolean isShadowInsetFromContainer(int width, int height) {
        if (!hasCustomShadowBounds || width <= 0 || height <= 0) {
            return false;
        }
        return shadowLeft > 0.5f
                || shadowTop > 0.5f
                || shadowRight < (width - 0.5f)
                || shadowBottom < (height - 0.5f);
    }

    private void updateClipAndOutline() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            boolean shouldClip = cornerRadiusPx > 0.5f
                    || !isShadowInsetFromContainer(getWidth(), getHeight());
            if (getClipToOutline() != shouldClip) {
                setClipToOutline(shouldClip);
            }
            invalidateOutline();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateClipAndOutline();
    }

    public void setClipBoundsAndRadius(float left, float top, float right, float bottom, float radiusPx) {
        float newRadius = Math.max(0f, radiusPx);
        boolean newHasBounds = (newRadius > 0.5f && right > left && bottom > top);
        boolean changed = Math.abs(this.cornerRadiusPx - newRadius) > 0.1f
                || this.hasCustomClipBounds != newHasBounds
                || (newHasBounds && (
                        Math.abs(this.clipLeft - left) >= 0.5f
                        || Math.abs(this.clipTop - top) >= 0.5f
                        || Math.abs(this.clipRight - right) >= 0.5f
                        || Math.abs(this.clipBottom - bottom) >= 0.5f));
        if (changed) {
            this.cornerRadiusPx = newRadius;
            this.hasCustomClipBounds = newHasBounds;
            if (newHasBounds) {
                this.clipLeft = left;
                this.clipTop = top;
                this.clipRight = right;
                this.clipBottom = bottom;
            } else {
                this.clipLeft = 0f;
                this.clipTop = 0f;
                this.clipRight = 0f;
                this.clipBottom = 0f;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                updateClipAndOutline();
            } else {
                invalidate();
            }
        }
    }

    public void setCornerRadius(float radiusPx) {
        float newRadius = Math.max(0f, radiusPx);
        boolean clearBounds = newRadius <= 0.5f && this.hasCustomClipBounds;
        if (Math.abs(this.cornerRadiusPx - newRadius) > 0.1f || clearBounds) {
            this.cornerRadiusPx = newRadius;
            if (newRadius <= 0.5f) {
                this.hasCustomClipBounds = false;
                this.clipLeft = 0f;
                this.clipTop = 0f;
                this.clipRight = 0f;
                this.clipBottom = 0f;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                updateClipAndOutline();
            } else {
                invalidate();
            }
        }
    }

    public float getCornerRadius() {
        return cornerRadiusPx;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        // На API 21+ аппаратное скругление полностью выполняется RenderThread через setClipToOutline(true),
        // без тяжёлого стенсильного canvas.clipPath() на каждом кадре видео.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP && cornerRadiusPx > 0.5f) {
            int saveCount = canvas.save();
            clipPath.reset();
            if (hasCustomClipBounds && clipRight > clipLeft && clipBottom > clipTop) {
                rectF.set(clipLeft, clipTop, clipRight, clipBottom);
            } else {
                rectF.set(0, 0, getWidth(), getHeight());
            }
            clipPath.addRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
            canvas.clipPath(clipPath);
            super.dispatchDraw(canvas);
            canvas.restoreToCount(saveCount);
        } else {
            super.dispatchDraw(canvas);
        }
    }
}
