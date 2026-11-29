package com.example.animelib.util;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.animation.LinearInterpolator;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.R;

public class SkeletonHelper {

    /**
     * Custom shimmer drawable for text skeletons
     */
    public static class SkeletonShimmerDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rectF = new RectF();
        private final float cornerRadius;
        private ValueAnimator animator;
        private float gradientTranslate = 0f;
        private final int baseColor;
        private final int shimmerColor;

        public SkeletonShimmerDrawable(@NonNull android.content.Context context, float cornerRadiusPx) {
            this.cornerRadius = cornerRadiusPx;
            this.baseColor = DesignTokens.color(context, R.color.ds_shimmer_base);
            this.shimmerColor = DesignTokens.color(context, R.color.ds_shimmer_highlight);
            startAnimation();
        }

        public SkeletonShimmerDrawable(@NonNull android.content.Context context) {
            this(context, DesignTokens.dimen(context, R.dimen.ds_radius_sm));
        }

        private void startAnimation() {
            if (animator != null) {
                if (!animator.isStarted()) {
                    animator.start();
                }
                return;
            }
            animator = ValueAnimator.ofFloat(-1.2f, 2.2f);
            animator.setDuration(1200);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(animation -> {
                gradientTranslate = (float) animation.getAnimatedValue();
                invalidateSelf();
            });
            animator.start();
        }

        public void ensureStarted() {
            if (isVisible()) {
                startAnimation();
            }
        }

        public void stopAnimation() {
            if (animator != null) {
                animator.removeAllUpdateListeners();
                animator.cancel();
                animator = null;
            }
        }

        @Override
        public boolean setVisible(boolean visible, boolean restart) {
            boolean changed = super.setVisible(visible, restart);
            if (visible) {
                startAnimation();
            } else {
                stopAnimation();
            }
            return changed;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            rectF.set(bounds);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            float width = rectF.width();
            if (width <= 0) return;

            float shimmerWidth = width * 0.9f;
            float left = gradientTranslate * width;

            LinearGradient shader = new LinearGradient(
                    left, 0, left + shimmerWidth, 0,
                    new int[]{baseColor, shimmerColor, baseColor},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
            );

            paint.setShader(shader);
            canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final android.view.View.OnAttachStateChangeListener SKELETON_ATTACH_LISTENER =
            new android.view.View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(@NonNull android.view.View v) {
                    if (Boolean.TRUE.equals(v.getTag(R.id.tag_skeleton_active))) {
                        Drawable bg = v.getBackground();
                        if (bg instanceof SkeletonShimmerDrawable) {
                            ((SkeletonShimmerDrawable) bg).ensureStarted();
                        }
                    }
                }

                @Override
                public void onViewDetachedFromWindow(@NonNull android.view.View v) {
                    Drawable bg = v.getBackground();
                    if (bg instanceof SkeletonShimmerDrawable) {
                        ((SkeletonShimmerDrawable) bg).stopAnimation();
                    }
                }
            };

    /**
     * Показывает скелетон-анимацию на TextView или любом другом View (ImageView, etc.)
     */
    public static void showSkeleton(android.view.View view) {
        showSkeleton(view, 100, 8f);
    }

    public static void showSkeleton(android.view.View view, int minWidthDp) {
        showSkeleton(view, minWidthDp, 8f);
    }

    public static void showSkeleton(android.view.View view, int minWidthDp, float cornerRadiusDp) {
        if (view == null) return;

        view.animate().cancel();
        view.setAlpha(1.0f);

        // Если скелетон уже запущен, убеждаемся что анимация активна и выходим
        if (Boolean.TRUE.equals(view.getTag(R.id.tag_skeleton_active))) {
            Drawable currentBg = view.getBackground();
            if (currentBg instanceof SkeletonShimmerDrawable && view.isAttachedToWindow()) {
                ((SkeletonShimmerDrawable) currentBg).ensureStarted();
            }
            return;
        }

        android.content.Context context = view.getContext();

        view.setTag(R.id.tag_skeleton_bg, view.getBackground());
        view.setTag(R.id.tag_skeleton_active, true);

        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            tv.setTag(R.id.tag_skeleton_color, tv.getCurrentTextColor());
            tv.setTextColor(android.graphics.Color.TRANSPARENT);

            CharSequence currentText = tv.getText();
            if (currentText == null || currentText.length() == 0) {
                tv.setText("                      ");
            }
        } else if (view instanceof android.widget.ImageView) {
            android.widget.ImageView iv = (android.widget.ImageView) view;
            iv.setTag(R.id.tag_skeleton_image_drawable, iv.getDrawable());
            iv.setImageDrawable(null);
        }

        float density = view.getResources().getDisplayMetrics().density;
        int minPx = Math.round(minWidthDp * density);
        if (view.getWidth() < minPx && minWidthDp > 0) {
            view.setMinimumWidth(minPx);
        }

        float cornerRadiusPx = cornerRadiusDp == 8f
                ? DesignTokens.dimen(context, R.dimen.ds_radius_sm)
                : cornerRadiusDp * density;
        SkeletonShimmerDrawable drawable = new SkeletonShimmerDrawable(context, cornerRadiusPx);
        if (!view.isAttachedToWindow()) {
            drawable.stopAnimation();
        }
        view.removeOnAttachStateChangeListener(SKELETON_ATTACH_LISTENER);
        view.addOnAttachStateChangeListener(SKELETON_ATTACH_LISTENER);
        view.setBackground(drawable);
    }

    public static void showSkeletons(android.view.View... views) {
        if (views == null) return;
        for (android.view.View v : views) {
            showSkeleton(v);
        }
    }

    /**
     * Скрывает скелетон и восстанавливает исходное состояние View
     */
    public static void hideSkeleton(android.view.View view, CharSequence actualText) {
        if (view == null) return;

        view.animate().cancel();
        view.removeOnAttachStateChangeListener(SKELETON_ATTACH_LISTENER);

        if (!Boolean.TRUE.equals(view.getTag(R.id.tag_skeleton_active))) {
            if (view.getAlpha() < 1.0f) {
                view.setAlpha(1.0f);
            }
            if (view instanceof TextView && actualText != null) {
                ((TextView) view).setText(actualText);
            }
            return;
        }

        Drawable bg = view.getBackground();
        if (bg instanceof SkeletonShimmerDrawable) {
            ((SkeletonShimmerDrawable) bg).stopAnimation();
        }

        // Восстанавливаем фон
        Object origBg = view.getTag(R.id.tag_skeleton_bg);
        if (origBg instanceof Drawable) {
            view.setBackground((Drawable) origBg);
        } else {
            view.setBackground(null);
        }
        view.setTag(R.id.tag_skeleton_bg, null);

        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            Object origColor = tv.getTag(R.id.tag_skeleton_color);
            if (origColor instanceof Integer) {
                tv.setTextColor((Integer) origColor);
            } else {
                tv.setTextColor(DesignTokens.color(tv.getContext(), R.color.ds_text_primary));
            }
            tv.setTag(R.id.tag_skeleton_color, null);
            tv.setText(actualText != null ? actualText : "");
        } else if (view instanceof android.widget.ImageView) {
            android.widget.ImageView iv = (android.widget.ImageView) view;
            Object origImg = iv.getTag(R.id.tag_skeleton_image_drawable);
            if (origImg instanceof Drawable) {
                iv.setImageDrawable((Drawable) origImg);
            }
            iv.setTag(R.id.tag_skeleton_image_drawable, null);
        }

        // Сбрасываем минимальную ширину и активный флаг
        view.setMinimumWidth(0);
        view.setTag(R.id.tag_skeleton_active, false);

        // Плавно подставляем текст или рисунок только если View реально виден на экране;
        // для скрытых (GONE) контейнеров сразу ставим alpha=1f, чтобы TransitionManager не захватил 0.2f
        if (view.isShown()) {
            view.setAlpha(0.2f);
            view.animate()
                    .alpha(1.0f)
                    .setDuration(DesignTokens.animDuration(view.getContext(), R.integer.ds_anim_normal))
                    .start();
        } else {
            view.setAlpha(1.0f);
        }
    }
}
