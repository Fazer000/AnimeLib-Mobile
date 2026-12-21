package com.example.animelib.util;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.R;
import com.example.animelib.models.UpdateInfo;
import android.util.Log;

public class CustomToast {

    public static final int TYPE_WARNING = 0;
    public static final int TYPE_SUCCESS = 1;
    public static final int TYPE_INFO = 2;

    public interface UpdateAlertVisibilityListener {
        void onUpdateAlertVisibilityChanged(boolean visible);
    }

    private static final String TAG_CUSTOM_TOAST = "CUSTOM_TOAST_VIEW_TAG";
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static Runnable currentDismissRunnable = null;
    private static java.lang.ref.WeakReference<View> lastToastViewRef = null;
    private static java.lang.ref.WeakReference<View> activeUpdateAlertRef = null;
    private static java.lang.ref.WeakReference<ViewGroup> activeUpdateAlertRootRef = null;
    private static UpdateAlertVisibilityListener updateAlertVisibilityListener = null;
    private static boolean isUpdateAlertSelectDown = false;

    public static void setUpdateAlertVisibilityListener(@Nullable UpdateAlertVisibilityListener listener) {
        updateAlertVisibilityListener = listener;
    }

    public static boolean isUpdateAlertShowing() {
        View alert = activeUpdateAlertRef != null ? activeUpdateAlertRef.get() : null;
        return alert != null && alert.isAttachedToWindow() && alert.getVisibility() == View.VISIBLE;
    }

    public static void requestUpdateAlertFocus() {
        View alert = activeUpdateAlertRef != null ? activeUpdateAlertRef.get() : null;
        if (alert == null || !alert.isAttachedToWindow() || alert.getVisibility() != View.VISIBLE) {
            return;
        }
        alert.post(() -> {
            View current = activeUpdateAlertRef != null ? activeUpdateAlertRef.get() : null;
            if (current == alert && current.isAttachedToWindow() && current.getVisibility() == View.VISIBLE) {
                current.requestFocus();
            }
        });
    }

    public static void dismissActiveUpdateAlert() {
        View alert = activeUpdateAlertRef != null ? activeUpdateAlertRef.get() : null;
        ViewGroup root = activeUpdateAlertRootRef != null ? activeUpdateAlertRootRef.get() : null;
        if (alert != null) {
            dismissToast(root, alert);
        } else {
            clearActiveUpdateAlertAndNotify();
        }
    }

    /**
     * Перехватывает D-pad на TV пока открыт нижний алерт обновления.
     * DOWN скрывает алерт, OK открывает обновление, остальные направления удерживают фокус на алерте.
     */
    public static boolean dispatchUpdateAlertKeyEvent(@NonNull KeyEvent event) {
        View alert = activeUpdateAlertRef != null ? activeUpdateAlertRef.get() : null;
        if (alert == null || !alert.isAttachedToWindow() || alert.getVisibility() != View.VISIBLE) {
            return false;
        }
        int keyCode = event.getKeyCode();
        int action = event.getAction();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    dismissActiveUpdateAlert();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0) {
                        isUpdateAlertSelectDown = true;
                    }
                    return true;
                }
                if (action == KeyEvent.ACTION_UP) {
                    if (!isUpdateAlertSelectDown) {
                        return true;
                    }
                    isUpdateAlertSelectDown = false;
                    alert.performClick();
                    return true;
                }
                return true;
            default:
                return false;
        }
    }

    private static void clearActiveUpdateAlertAndNotify() {
        boolean wasActive = activeUpdateAlertRef != null && activeUpdateAlertRef.get() != null;
        activeUpdateAlertRef = null;
        activeUpdateAlertRootRef = null;
        isUpdateAlertSelectDown = false;
        if (wasActive && updateAlertVisibilityListener != null) {
            updateAlertVisibilityListener.onUpdateAlertVisibilityChanged(false);
        }
    }

    /**
     * Показывает красивое всплывающее уведомление снизу экрана.
     * Тип уведомления подбирается автоматически по тексту.
     */
    public static void show(Context context, String message) {
        if (message == null || message.trim().isEmpty()) return;
        int type = autoDetectType(message);
        show(context, message, type);
    }

    public static void showWarning(Context context, String message) {
        show(context, message, TYPE_WARNING);
    }

    public static void showSuccess(Context context, String message) {
        show(context, message, TYPE_SUCCESS);
    }

    public static void showInfo(Context context, String message) {
        show(context, message, TYPE_INFO);
    }

    public static void showUpdateAlert(Context context, UpdateInfo updateInfo) {
        if (context == null || updateInfo == null) return;

        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> showUpdateAlert(context, updateInfo));
            return;
        }

        Activity activity = getActivity(context);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        if (activity instanceof com.example.animelib.UrlInputActivity) {
            return;
        }

        if (lastToastViewRef != null) {
            View oldToast = lastToastViewRef.get();
            if (oldToast != null) {
                try {
                    android.view.ViewParent parent = oldToast.getParent();
                    if (parent instanceof ViewGroup) {
                        ((ViewGroup) parent).removeView(oldToast);
                    }
                } catch (Exception ignored) {}
            }
            lastToastViewRef = null;
        }
        clearActiveUpdateAlertAndNotify();

        if (currentDismissRunnable != null) {
            mainHandler.removeCallbacks(currentDismissRunnable);
            currentDismissRunnable = null;
        }

        ViewGroup rootView = getTopMostRootView(activity);
        if (rootView == null) return;

        View oldViewInRoot = rootView.findViewWithTag(TAG_CUSTOM_TOAST);
        if (oldViewInRoot != null) {
            try {
                rootView.removeView(oldViewInRoot);
            } catch (Exception ignored) {}
        }

        LayoutInflater inflater = LayoutInflater.from(activity);
        View toastView = inflater.inflate(R.layout.layout_custom_toast, rootView, false);
        toastView.setTag(TAG_CUSTOM_TOAST);

        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int maxToastWidth = Math.min((int) (screenWidth * 0.90f), Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 360f, activity.getResources().getDisplayMetrics())));
        int reservedPadding = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 60f, activity.getResources().getDisplayMetrics()));

        ImageView iconView = toastView.findViewById(R.id.customToastIcon);
        TextView textView = toastView.findViewById(R.id.customToastText);

        String tagName = updateInfo.getTagName() != null ? updateInfo.getTagName() : "";
        String message = "Доступно обновление " + tagName + "! Нажмите, чтобы обновиться";
        textView.setText(message);
        textView.setMaxWidth(Math.max(maxToastWidth - reservedPadding, 140));

        ViewGroup.LayoutParams lp;
        int marginBottom = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 80f, activity.getResources().getDisplayMetrics()));
        int marginHorizontal = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 16f, activity.getResources().getDisplayMetrics()));

        if (rootView instanceof android.widget.FrameLayout) {
            android.widget.FrameLayout.LayoutParams flp = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            flp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            flp.bottomMargin = marginBottom;
            flp.leftMargin = marginHorizontal;
            flp.rightMargin = marginHorizontal;
            lp = flp;
        } else if (rootView instanceof android.widget.RelativeLayout) {
            android.widget.RelativeLayout.LayoutParams rlp = new android.widget.RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rlp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM);
            rlp.addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL);
            rlp.bottomMargin = marginBottom;
            rlp.leftMargin = marginHorizontal;
            rlp.rightMargin = marginHorizontal;
            lp = rlp;
        } else if (rootView instanceof androidx.coordinatorlayout.widget.CoordinatorLayout) {
            androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams clp = new androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            clp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            clp.bottomMargin = marginBottom;
            clp.leftMargin = marginHorizontal;
            clp.rightMargin = marginHorizontal;
            lp = clp;
        } else if (rootView instanceof android.widget.LinearLayout) {
            android.widget.LinearLayout.LayoutParams llp = new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            llp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            llp.bottomMargin = marginBottom;
            llp.leftMargin = marginHorizontal;
            llp.rightMargin = marginHorizontal;
            lp = llp;
        } else {
            ViewGroup.MarginLayoutParams mlp = new ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            mlp.bottomMargin = marginBottom;
            mlp.leftMargin = marginHorizontal;
            mlp.rightMargin = marginHorizontal;
            lp = mlp;
        }

        toastView.setLayoutParams(lp);

        toastView.setElevation(2000f);
        toastView.setTranslationZ(2000f);
        androidx.core.view.ViewCompat.setElevation(toastView, 2000f);
        androidx.core.view.ViewCompat.setTranslationZ(toastView, 2000f);

        iconView.setImageResource(R.drawable.ic_toast_update);

        applyToastSurfaceAndGlow(activity, toastView, textView, DesignTokens.color(activity, R.color.ds_accent));

        float initialTranslationY = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 48f, activity.getResources().getDisplayMetrics());
        toastView.setAlpha(0f);
        toastView.setScaleX(0.88f);
        toastView.setScaleY(0.88f);
        toastView.setTranslationY(initialTranslationY);

        toastView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(DesignTokens.animDuration(activity, R.integer.ds_anim_slow))
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();

        final java.lang.ref.WeakReference<Activity> activityRef = new java.lang.ref.WeakReference<>(activity);
        final java.lang.ref.WeakReference<ViewGroup> rootRef = new java.lang.ref.WeakReference<>(rootView);
        final java.lang.ref.WeakReference<View> toastRef = new java.lang.ref.WeakReference<>(toastView);

        toastView.setOnClickListener(v -> {
            dismissToast(rootRef.get(), toastRef.get());
            Activity targetActivity = activityRef.get();
            if (targetActivity != null && !targetActivity.isFinishing() && !targetActivity.isDestroyed()) {
                com.example.animelib.UpdateActivity.start(targetActivity, updateInfo);
            }
        });

        scheduleDismiss(rootRef, toastRef, 10000);

        if (TvDeviceUtils.isTv(activity)) {
            TvFocusHelper.applyCardFocus(toastView, 1.03f);
        }

        try {
            rootView.addView(toastView);
            lastToastViewRef = new java.lang.ref.WeakReference<>(toastView);
            activeUpdateAlertRef = new java.lang.ref.WeakReference<>(toastView);
            activeUpdateAlertRootRef = new java.lang.ref.WeakReference<>(rootView);
            isUpdateAlertSelectDown = false;
            if (updateAlertVisibilityListener != null) {
                updateAlertVisibilityListener.onUpdateAlertVisibilityChanged(true);
            } else if (TvDeviceUtils.isTv(activity)) {
                toastView.post(CustomToast::requestUpdateAlertFocus);
            }
        } catch (Exception e) {
            cancelScheduledDismiss();
            Log.e("CustomToast", "Failed to add update alert to rootView", e);
        }
    }

    public static void show(Context context, String message, int type) {
        if (context == null || message == null || message.trim().isEmpty()) return;

        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> show(context, message, type));
            return;
        }

        Activity activity = getActivity(context);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            activity = com.example.animelib.AnimeLibApplication.getCurrentActivity();
        }
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            // Фолбэк на стандартный тост через ApplicationContext, если нет активной Activity
            Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            Toast.makeText(appCtx, formatUserFriendlyMessage(message), Toast.LENGTH_SHORT).show();
            return;
        }

        // Удаляем предыдущий тост из любого родительского View
        if (lastToastViewRef != null) {
            View oldToast = lastToastViewRef.get();
            if (oldToast != null) {
                try {
                    android.view.ViewParent parent = oldToast.getParent();
                    if (parent instanceof ViewGroup) {
                        ((ViewGroup) parent).removeView(oldToast);
                    }
                } catch (Exception ignored) {}
            }
            lastToastViewRef = null;
        }
        clearActiveUpdateAlertAndNotify();

        // Отменяем предыдущие запланированные скрытия
        if (currentDismissRunnable != null) {
            mainHandler.removeCallbacks(currentDismissRunnable);
            currentDismissRunnable = null;
        }

        ViewGroup rootView = getTopMostRootView(activity);
        if (rootView == null) {
            Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            Toast.makeText(appCtx, formatUserFriendlyMessage(message), Toast.LENGTH_SHORT).show();
            return;
        }

        View oldViewInRoot = rootView.findViewWithTag(TAG_CUSTOM_TOAST);
        if (oldViewInRoot != null) {
            try {
                rootView.removeView(oldViewInRoot);
            } catch (Exception ignored) {}
        }

        // Инфлейтим новый макет
        LayoutInflater inflater = LayoutInflater.from(activity);
        View toastView = inflater.inflate(R.layout.layout_custom_toast, rootView, false);
        toastView.setTag(TAG_CUSTOM_TOAST);

        // Гарантируем правильные параметры выравнивания по центру снизу с высокими слоями z-index
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int maxToastWidth = Math.min((int) (screenWidth * 0.82f), Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 320f, activity.getResources().getDisplayMetrics())));
        int reservedPadding = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 70f, activity.getResources().getDisplayMetrics()));

        ImageView iconView = toastView.findViewById(R.id.customToastIcon);
        TextView textView = toastView.findViewById(R.id.customToastText);

        String displayMessage = formatUserFriendlyMessage(message);
        textView.setText(displayMessage);
        textView.setMaxWidth(Math.max(maxToastWidth - reservedPadding, 120));

        ViewGroup.LayoutParams lp;
        int marginBottom = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 72f, activity.getResources().getDisplayMetrics()));
        int marginHorizontal = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 24f, activity.getResources().getDisplayMetrics()));

        if (rootView instanceof android.widget.FrameLayout) {
            android.widget.FrameLayout.LayoutParams flp = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            flp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            flp.bottomMargin = marginBottom;
            flp.leftMargin = marginHorizontal;
            flp.rightMargin = marginHorizontal;
            lp = flp;
        } else if (rootView instanceof android.widget.RelativeLayout) {
            android.widget.RelativeLayout.LayoutParams rlp = new android.widget.RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rlp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM);
            rlp.addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL);
            rlp.bottomMargin = marginBottom;
            rlp.leftMargin = marginHorizontal;
            rlp.rightMargin = marginHorizontal;
            lp = rlp;
        } else if (rootView instanceof androidx.coordinatorlayout.widget.CoordinatorLayout) {
            androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams clp = new androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            clp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            clp.bottomMargin = marginBottom;
            clp.leftMargin = marginHorizontal;
            clp.rightMargin = marginHorizontal;
            lp = clp;
        } else if (rootView instanceof android.widget.LinearLayout) {
            android.widget.LinearLayout.LayoutParams llp = new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            llp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            llp.bottomMargin = marginBottom;
            llp.leftMargin = marginHorizontal;
            llp.rightMargin = marginHorizontal;
            lp = llp;
        } else {
            ViewGroup.MarginLayoutParams mlp = new ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            mlp.bottomMargin = marginBottom;
            mlp.leftMargin = marginHorizontal;
            mlp.rightMargin = marginHorizontal;
            lp = mlp;
        }

        toastView.setLayoutParams(lp);

        // Высокий z-index / elevation для отображения поверх диалогов и BottomSheet
        toastView.setElevation(2000f);
        toastView.setTranslationZ(2000f);
        androidx.core.view.ViewCompat.setElevation(toastView, 2000f);
        androidx.core.view.ViewCompat.setTranslationZ(toastView, 2000f);

        int accentColor;
        switch (type) {
            case TYPE_SUCCESS:
                iconView.setImageResource(R.drawable.ic_toast_success);
                accentColor = DesignTokens.color(activity, R.color.ds_status_success_bar);
                break;
            case TYPE_INFO:
                iconView.setImageResource(R.drawable.ic_toast_info);
                accentColor = DesignTokens.color(activity, R.color.ds_accent);
                break;
            case TYPE_WARNING:
            default:
                iconView.setImageResource(R.drawable.ic_toast_warning);
                accentColor = DesignTokens.color(activity, R.color.ds_status_danger_accent);
                break;
        }

        // Адаптация под тему (Light / Dark) через DesignTokens + рассеянная подсветка под иконкой
        applyToastSurfaceAndGlow(activity, toastView, textView, accentColor);

        try {
            rootView.addView(toastView);
            lastToastViewRef = new java.lang.ref.WeakReference<>(toastView);
        } catch (Exception e) {
            android.util.Log.e("CustomToast", "Failed to add toast to rootView", e);
            Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            Toast.makeText(appCtx, displayMessage, Toast.LENGTH_SHORT).show();
            return;
        }

        // Начальное состояние для плавного всплывания с масштабированием
        float initialTranslationY = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 48f, activity.getResources().getDisplayMetrics());
        toastView.setAlpha(0f);
        toastView.setScaleX(0.88f);
        toastView.setScaleY(0.88f);
        toastView.setTranslationY(initialTranslationY);

        // Анимация появления снизу вверх с эффектом легкой упругости
        toastView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(DesignTokens.animDuration(activity, R.integer.ds_anim_slow))
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();

        final java.lang.ref.WeakReference<ViewGroup> rootRef = new java.lang.ref.WeakReference<>(rootView);
        final java.lang.ref.WeakReference<View> toastRef = new java.lang.ref.WeakReference<>(toastView);

        // Скрытие по клику
        toastView.setOnClickListener(v -> dismissToast(rootRef.get(), toastRef.get()));

        // Таймер скрытия через 3.2 секунды
        scheduleDismiss(rootRef, toastRef, 3200);
    }

    private static void applyToastSurfaceAndGlow(
            Activity activity,
            View toastView,
            TextView textView,
            int accentRgb
    ) {
        boolean isDark = isDarkTheme(activity);
        float cornerRadius = DesignTokens.dimen(activity, R.dimen.ds_radius_md);
        int strokeWidth = Math.max(1, DesignTokens.dimenPx(activity, R.dimen.ds_stroke_hairline));

        int surfaceColor = DesignTokens.color(activity, R.color.ds_bg_toast);
        int borderColor = DesignTokens.color(activity, R.color.ds_border_default);

        textView.setTextColor(DesignTokens.color(activity, R.color.ds_text_primary));

        // Центр подсветки строго под иконкой (24dp)
        float glowCenterX = DesignTokens.dimen(activity, R.dimen.ds_space_xxl);
        float coreRadius = DesignTokens.dimen(activity, R.dimen.ds_space_xxl);
        float ambientRadius = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 68f, activity.getResources().getDisplayMetrics());
        toastView.setBackground(new FrostedToastBackgroundDrawable(
                surfaceColor,
                borderColor,
                accentRgb,
                isDark,
                cornerRadius,
                strokeWidth,
                glowCenterX,
                coreRadius,
                ambientRadius
        ));
        toastView.setClipToOutline(true);
    }

    private static int withAlpha(int rgb, float alphaFraction) {
        return DesignTokens.withAlpha(rgb, alphaFraction);
    }

    /**
     * Легковесный аппаратно-ускоренный фон тоста с мягкой рассеянной подсветкой под иконкой
     * без отдельной подложки вокруг самой иконки.
     */
    private static final class FrostedToastBackgroundDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint basePaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint ambientGlowPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint coreGlowPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint strokePaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF rect = new android.graphics.RectF();
        private final android.graphics.RectF strokeRect = new android.graphics.RectF();

        private final int accentRgb;
        private final boolean isDark;
        private final float cornerRadius;
        private final float strokeWidth;
        private final float glowCenterX;
        private final float coreRadius;
        private final float ambientRadius;

        FrostedToastBackgroundDrawable(
                int surfaceColor,
                int borderColor,
                int accentRgb,
                boolean isDark,
                float cornerRadius,
                int strokeWidth,
                float glowCenterX,
                float coreRadius,
                float ambientRadius
        ) {
            this.accentRgb = accentRgb;
            this.isDark = isDark;
            this.cornerRadius = cornerRadius;
            this.strokeWidth = strokeWidth;
            this.glowCenterX = glowCenterX;
            this.coreRadius = Math.max(1f, coreRadius);
            this.ambientRadius = Math.max(1f, ambientRadius);

            basePaint.setStyle(android.graphics.Paint.Style.FILL);
            basePaint.setColor(surfaceColor);

            ambientGlowPaint.setStyle(android.graphics.Paint.Style.FILL);
            ambientGlowPaint.setDither(true);

            coreGlowPaint.setStyle(android.graphics.Paint.Style.FILL);
            coreGlowPaint.setDither(true);

            strokePaint.setStyle(android.graphics.Paint.Style.STROKE);
            strokePaint.setStrokeWidth(strokeWidth);
            strokePaint.setColor(borderColor);
        }

        @Override
        protected void onBoundsChange(android.graphics.Rect bounds) {
            super.onBoundsChange(bounds);
            rect.set(bounds);
            float inset = strokeWidth * 0.5f;
            strokeRect.set(
                    bounds.left + inset,
                    bounds.top + inset,
                    bounds.right - inset,
                    bounds.bottom - inset
            );

            float cx = bounds.left + glowCenterX;
            float cy = bounds.exactCenterY();

            ambientGlowPaint.setShader(new android.graphics.RadialGradient(
                    cx,
                    cy,
                    ambientRadius,
                    new int[]{
                            withAlpha(accentRgb, isDark ? 0.22f : 0.14f),
                            withAlpha(accentRgb, isDark ? 0.11f : 0.07f),
                            withAlpha(accentRgb, isDark ? 0.035f : 0.02f),
                            withAlpha(accentRgb, 0f)
                    },
                    new float[]{0f, 0.36f, 0.70f, 1f},
                    android.graphics.Shader.TileMode.CLAMP
            ));

            coreGlowPaint.setShader(new android.graphics.RadialGradient(
                    cx,
                    cy,
                    coreRadius,
                    new int[]{
                            withAlpha(accentRgb, isDark ? 0.26f : 0.18f),
                            withAlpha(accentRgb, isDark ? 0.10f : 0.07f),
                            withAlpha(accentRgb, 0f)
                    },
                    new float[]{0f, 0.52f, 1f},
                    android.graphics.Shader.TileMode.CLAMP
            ));
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, basePaint);
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, ambientGlowPaint);
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, coreGlowPaint);
            float strokeRadius = Math.max(0f, cornerRadius - strokeWidth * 0.5f);
            canvas.drawRoundRect(strokeRect, strokeRadius, strokeRadius, strokePaint);
        }

        @Override
        public void getOutline(android.graphics.Outline outline) {
            outline.setRoundRect(getBounds(), cornerRadius);
        }

        @Override
        public void setAlpha(int alpha) {
            basePaint.setAlpha(alpha);
            ambientGlowPaint.setAlpha(alpha);
            coreGlowPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            basePaint.setColorFilter(colorFilter);
            ambientGlowPaint.setColorFilter(colorFilter);
            coreGlowPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    private static ViewGroup getTopMostRootView(Activity activity) {
        if (activity == null) return null;

        // 1. Попытка получить топовый View из WindowManagerGlobal (активный диалог / BottomSheet)
        try {
            Class<?> wmClass = Class.forName("android.view.WindowManagerGlobal");
            Object wmInstance = wmClass.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field viewsField = wmClass.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            Object viewsObj = viewsField.get(wmInstance);

            if (viewsObj instanceof java.util.List) {
                java.util.List<?> views = (java.util.List<?>) viewsObj;
                for (int i = views.size() - 1; i >= 0; i--) {
                    Object obj = views.get(i);
                    if (obj instanceof View) {
                        View v = (View) obj;
                        if (v.isShown() && v.isAttachedToWindow() && v.getWindowVisibility() == View.VISIBLE) {
                            if (v instanceof ViewGroup) {
                                return (ViewGroup) v;
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            android.util.Log.d("CustomToast", "WindowManagerGlobal reflection fallback: " + t.getMessage());
        }

        // 2. Попытка через FragmentManager найти видимый DialogFragment
        if (activity instanceof androidx.fragment.app.FragmentActivity) {
            try {
                androidx.fragment.app.FragmentManager fm = ((androidx.fragment.app.FragmentActivity) activity).getSupportFragmentManager();
                java.util.List<androidx.fragment.app.Fragment> fragments = fm.getFragments();
                if (fragments != null) {
                    for (int i = fragments.size() - 1; i >= 0; i--) {
                        androidx.fragment.app.Fragment f = fragments.get(i);
                        if (f instanceof androidx.fragment.app.DialogFragment) {
                            androidx.fragment.app.DialogFragment df = (androidx.fragment.app.DialogFragment) f;
                            if (df.isVisible() && df.getDialog() != null && df.getDialog().isShowing()) {
                                android.view.Window w = df.getDialog().getWindow();
                                if (w != null && w.getDecorView() instanceof ViewGroup) {
                                    return (ViewGroup) w.getDecorView();
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 3. Фолбэк на DecorView или android.R.id.content стандартной Activity
        android.view.Window window = activity.getWindow();
        if (window != null && window.getDecorView() instanceof ViewGroup) {
            return (ViewGroup) window.getDecorView();
        }

        View content = activity.findViewById(android.R.id.content);
        if (content instanceof ViewGroup) {
            return (ViewGroup) content;
        }

        return null;
    }

    private static void cancelScheduledDismiss() {
        if (currentDismissRunnable != null) {
            mainHandler.removeCallbacks(currentDismissRunnable);
            currentDismissRunnable = null;
        }
    }

    private static void scheduleDismiss(
            java.lang.ref.WeakReference<ViewGroup> rootRef,
            java.lang.ref.WeakReference<View> toastRef,
            long delayMs
    ) {
        cancelScheduledDismiss();
        currentDismissRunnable = () -> {
            currentDismissRunnable = null;
            View toast = toastRef.get();
            if (toast == null) {
                return;
            }
            dismissToast(rootRef.get(), toast);
        };
        mainHandler.postDelayed(currentDismissRunnable, delayMs);
    }

    private static void dismissToast(ViewGroup rootView, View toastView) {
        if (toastView == null) return;

        cancelScheduledDismiss();

        if (lastToastViewRef != null && lastToastViewRef.get() == toastView) {
            lastToastViewRef = null;
        }
        if (activeUpdateAlertRef != null && activeUpdateAlertRef.get() == toastView) {
            clearActiveUpdateAlertAndNotify();
        }

        if (!toastView.isAttachedToWindow()) {
            try {
                toastView.animate().cancel();
                android.view.ViewParent parent = toastView.getParent();
                if (parent instanceof ViewGroup) {
                    ((ViewGroup) parent).removeView(toastView);
                } else if (rootView != null) {
                    rootView.removeView(toastView);
                }
            } catch (Exception ignored) {}
            return;
        }

        final java.lang.ref.WeakReference<ViewGroup> rootRef = new java.lang.ref.WeakReference<>(rootView);
        final java.lang.ref.WeakReference<View> toastRef = new java.lang.ref.WeakReference<>(toastView);

        float exitTranslationY = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 36f, toastView.getContext().getResources().getDisplayMetrics());

        toastView.animate()
                .alpha(0f)
                .translationY(exitTranslationY)
                .setDuration(DesignTokens.animDuration(toastView.getContext(), R.integer.ds_anim_normal))
                .setInterpolator(new AccelerateInterpolator(1.5f))
                .withEndAction(() -> {
                    View targetToast = toastRef.get();
                    if (targetToast == null) return;
                    try {
                        android.view.ViewParent parent = targetToast.getParent();
                        if (parent instanceof ViewGroup) {
                            ((ViewGroup) parent).removeView(targetToast);
                        } else {
                            ViewGroup targetRoot = rootRef.get();
                            if (targetRoot != null) {
                                targetRoot.removeView(targetToast);
                            }
                        }
                    } catch (Exception ignored) {}
                })
                .start();
    }

    private static Activity getActivity(Context context) {
        if (context == null) return null;
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) {
                return (Activity) context;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    public static String formatUserFriendlyMessage(String rawMessage) {
        if (rawMessage == null) return "Ошибка загрузки";
        String trimmed = rawMessage.trim();
        if (trimmed.isEmpty()) return "Ошибка загрузки";

        String lower = trimmed.toLowerCase();

        boolean isTechnical = lower.contains("server error")
                || lower.contains("request error")
                || lower.contains("parse error")
                || lower.contains("http ")
                || lower.contains("404")
                || lower.contains("500")
                || lower.contains("502")
                || lower.contains("503")
                || lower.contains("504")
                || lower.contains("exception")
                || lower.contains("failed to connect")
                || lower.contains("unknownhost")
                || lower.contains("sockettimeout")
                || lower.contains("connectexception")
                || lower.contains("timeout")
                || lower.contains("json")
                || lower.contains("nullpointer")
                || lower.contains("network error")
                || lower.startsWith("ошибка сети:")
                || lower.startsWith("ошибка сервера:")
                || lower.startsWith("ошибка обработки:")
                || lower.startsWith("ошибка запроса:")
                || lower.startsWith("ошибка:");

        if (!isTechnical) {
            return trimmed;
        }

        if (lower.contains("comment") || lower.contains("коммент")) {
            if (lower.contains("отправк") || lower.contains("публикац") || lower.contains("post")) {
                return "Ошибка публикации комментария";
            } else if (lower.contains("сохран") || lower.contains("редакт") || lower.contains("edit")) {
                return "Ошибка сохранения комментария";
            } else if (lower.contains("удал") || lower.contains("delete")) {
                return "Ошибка удаления комментария";
            } else if (lower.contains("оцен") || lower.contains("лайк") || lower.contains("like") || lower.contains("vote")) {
                return "Не удалось оценить комментарий";
            }
            return "Ошибка загрузки комментариев";
        }

        if (lower.contains("episod") || lower.contains("эпизод") || lower.contains("сери")) {
            return "Ошибка загрузки эпизодов";
        }

        if (lower.contains("player") || lower.contains("плеер") || lower.contains("озвуч")) {
            return "Ошибка загрузки плееров";
        }

        if (lower.contains("anime") || lower.contains("аниме") || lower.contains("title") || lower.contains("тайтл")) {
            return "Ошибка загрузки данных аниме";
        }

        if (lower.contains("rule") || lower.contains("правил")) {
            return "Ошибка загрузки правил";
        }

        if (lower.contains("status") || lower.contains("статус")) {
            return "Не удалось изменить статус просмотра";
        }

        if (lower.contains("bookmark") || lower.contains("закладк")) {
            return "Не удалось сохранить закладку";
        }

        if (lower.contains("apk") || lower.contains("скачиван") || lower.contains("download") || lower.contains("обновлен")) {
            return "Ошибка загрузки обновления";
        }

        if (lower.contains("игнор") || lower.contains("пользовател")) {
            return "Не удалось выполнить действие с пользователем";
        }

        return "Ошибка соединения с сервером";
    }

    private static int autoDetectType(String message) {
        String lower = message.toLowerCase();
        if (lower.contains("ошибк") || lower.contains("не удалось") || lower.contains("нельзя")
                || lower.contains("невозможн") || lower.contains("сбой")) {
            return TYPE_WARNING;
        }
        if (lower.contains("успеш") || lower.contains("сохранен") || lower.contains("удален") 
                || lower.contains("завершен") || lower.contains("опубликован") || lower.contains("добавлен")) {
            return TYPE_SUCCESS;
        }
        if (lower.contains("правила") || lower.contains("информац")) {
            return TYPE_INFO;
        }
        return TYPE_WARNING;
    }

    public static boolean isDarkTheme(Context context) {
        if (context == null) return false;

        // 1. Проверяем сохраненную настройку темы пользователя через ThemeUtils
        try {
            int savedTheme = ThemeUtils.getSavedThemePreference(context);
            if (savedTheme == ThemeUtils.THEME_LIGHT) {
                return false;
            } else if (savedTheme == ThemeUtils.THEME_DARK) {
                return true;
            }
        } catch (Exception ignored) {}

        // 2. Проверяем глобальный AppCompatDelegate режим
        try {
            int defaultNight = androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode();
            if (defaultNight == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO) {
                return false;
            } else if (defaultNight == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES) {
                return true;
            }
        } catch (Exception ignored) {}

        // 3. Проверяем локальный режим активности
        if (context instanceof androidx.appcompat.app.AppCompatActivity) {
            try {
                int localNight = ((androidx.appcompat.app.AppCompatActivity) context).getDelegate().getLocalNightMode();
                if (localNight == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO) {
                    return false;
                } else if (localNight == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES) {
                    return true;
                }
            } catch (Exception ignored) {}
        }

        // 4. Проверяем системную конфигурацию UI_MODE_NIGHT_MASK
        try {
            int nightMode = context.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            if (nightMode == android.content.res.Configuration.UI_MODE_NIGHT_NO) {
                return false;
            } else if (nightMode == android.content.res.Configuration.UI_MODE_NIGHT_YES) {
                return true;
            }
        } catch (Exception ignored) {}

        // 5. Фолбэк: определяем тему по цвету текста темы (в светлой теме primaryTextColor темный)
        try {
            TypedValue typedValue = new TypedValue();
            if (context.getTheme().resolveAttribute(android.R.attr.textColorPrimary, typedValue, true)
                    || context.getTheme().resolveAttribute(R.attr.dsTextPrimary, typedValue, true)) {
                int color;
                if (typedValue.resourceId != 0) {
                    color = androidx.core.content.ContextCompat.getColor(context, typedValue.resourceId);
                } else {
                    color = typedValue.data;
                }
                double luminance = (0.299 * android.graphics.Color.red(color) 
                        + 0.587 * android.graphics.Color.green(color) 
                        + 0.114 * android.graphics.Color.blue(color)) / 255.0;
                return luminance > 0.5;
            }
        } catch (Exception ignored) {}

        return false;
    }
}
