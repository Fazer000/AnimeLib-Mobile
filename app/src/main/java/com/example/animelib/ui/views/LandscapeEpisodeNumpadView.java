package com.example.animelib.ui.views;

import android.content.Context;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.example.animelib.R;
import com.example.animelib.managers.PlayerBackdropBlurManager;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * Компактная кастомная числовая клавиатура для поиска серий в ландшафтном режиме плеера.
 */
public class LandscapeEpisodeNumpadView {

    public interface Listener {
        void onDigitPressed(char digit);
        void onBackspacePressed();
        void onClearPressed();
        void onConfirmPressed();
        void onDismissRequested();
    }

    private final View rootView;
    private final TextView tvPreview;
    private final TextView tvRange;
    private final View keyBackspace;
    private final View keyConfirm;
    private final ImageButton btnClose;
    private final List<View> interactiveKeys = new ArrayList<>(13);
    @Nullable
    private Listener listener;
    private boolean isVisible = false;
    private boolean isHiding = false;
    private int animGeneration = 0;

    public LandscapeEpisodeNumpadView(@NonNull View rootView) {
        this.rootView = rootView;
        this.tvPreview = rootView.findViewById(R.id.tvNumpadPreview);
        this.tvRange = rootView.findViewById(R.id.tvNumpadRange);
        this.keyBackspace = rootView.findViewById(R.id.numpadKeyBackspace);
        this.keyConfirm = rootView.findViewById(R.id.numpadKeyConfirm);
        this.btnClose = rootView.findViewById(R.id.btnNumpadClose);
        // На Android 15+ (ARR) крупная (>7% экрана) панель матового стекла с обновлением ~24 FPS
        // не должна голосовать за снижение герцовки всего окна до 24/30 Гц.
        PlayerBackdropBlurManager.applyVrrNoPreference(rootView);
        setupKeys();
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    private void setupKeys() {
        int[] digitIds = {
                R.id.numpadKey0, R.id.numpadKey1, R.id.numpadKey2,
                R.id.numpadKey3, R.id.numpadKey4, R.id.numpadKey5,
                R.id.numpadKey6, R.id.numpadKey7, R.id.numpadKey8,
                R.id.numpadKey9
        };

        for (int i = 0; i < digitIds.length; i++) {
            final char digit = (char) ('0' + i);
            View key = rootView.findViewById(digitIds[i]);
            if (key != null) {
                interactiveKeys.add(key);
                key.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (listener != null) {
                        listener.onDigitPressed(digit);
                    }
                });
            }
        }

        if (keyBackspace != null) {
            interactiveKeys.add(keyBackspace);
            keyBackspace.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (listener != null) {
                    listener.onBackspacePressed();
                }
            });
            keyBackspace.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                if (listener != null) {
                    listener.onClearPressed();
                }
                return true;
            });
        }

        if (keyConfirm != null) {
            interactiveKeys.add(keyConfirm);
            keyConfirm.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (listener != null) {
                    listener.onConfirmPressed();
                }
            });
        }

        if (btnClose != null) {
            interactiveKeys.add(btnClose);
            btnClose.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (listener != null) {
                    listener.onDismissRequested();
                }
            });
        }

        if (TvDeviceUtils.isTv(rootView.getContext())) {
            setupTvFocusGrid();
        }
    }

    private void setupTvFocusGrid() {
        for (View key : interactiveKeys) {
            if (key == btnClose) {
                TvFocusHelper.applyCircleFocus(key);
            } else {
                TvFocusHelper.applyCardFocus(key, 1.06f);
            }
        }
        View k1 = rootView.findViewById(R.id.numpadKey1);
        View k2 = rootView.findViewById(R.id.numpadKey2);
        View k3 = rootView.findViewById(R.id.numpadKey3);
        View k4 = rootView.findViewById(R.id.numpadKey4);
        View k5 = rootView.findViewById(R.id.numpadKey5);
        View k6 = rootView.findViewById(R.id.numpadKey6);
        View k7 = rootView.findViewById(R.id.numpadKey7);
        View k8 = rootView.findViewById(R.id.numpadKey8);
        View k9 = rootView.findViewById(R.id.numpadKey9);
        View k0 = rootView.findViewById(R.id.numpadKey0);

        if (btnClose != null) {
            btnClose.setNextFocusLeftId(R.id.btnNumpadClose);
            btnClose.setNextFocusRightId(R.id.btnNumpadClose);
            btnClose.setNextFocusUpId(R.id.btnNumpadClose);
            btnClose.setNextFocusDownId(R.id.numpadKey3);
        }
        wireKey(k1, R.id.numpadKey1, R.id.numpadKey2, R.id.btnNumpadClose, R.id.numpadKey4);
        wireKey(k2, R.id.numpadKey1, R.id.numpadKey3, R.id.btnNumpadClose, R.id.numpadKey5);
        wireKey(k3, R.id.numpadKey2, R.id.numpadKey3, R.id.btnNumpadClose, R.id.numpadKey6);

        wireKey(k4, R.id.numpadKey4, R.id.numpadKey5, R.id.numpadKey1, R.id.numpadKey7);
        wireKey(k5, R.id.numpadKey4, R.id.numpadKey6, R.id.numpadKey2, R.id.numpadKey8);
        wireKey(k6, R.id.numpadKey5, R.id.numpadKey6, R.id.numpadKey3, R.id.numpadKey9);

        wireKey(k7, R.id.numpadKey7, R.id.numpadKey8, R.id.numpadKey4, R.id.numpadKeyBackspace);
        wireKey(k8, R.id.numpadKey7, R.id.numpadKey9, R.id.numpadKey5, R.id.numpadKey0);
        wireKey(k9, R.id.numpadKey8, R.id.numpadKey9, R.id.numpadKey6, R.id.numpadKeyConfirm);

        wireKey(keyBackspace, R.id.numpadKeyBackspace, R.id.numpadKey0, R.id.numpadKey7, R.id.numpadKeyBackspace);
        wireKey(k0, R.id.numpadKeyBackspace, R.id.numpadKeyConfirm, R.id.numpadKey8, R.id.numpadKey0);
        wireKey(keyConfirm, R.id.numpadKey0, R.id.numpadKeyConfirm, R.id.numpadKey9, R.id.numpadKeyConfirm);
    }

    private static void wireKey(@Nullable View view, int leftId, int rightId, int upId, int downId) {
        if (view == null) return;
        view.setNextFocusLeftId(leftId);
        view.setNextFocusRightId(rightId);
        view.setNextFocusUpId(upId);
        view.setNextFocusDownId(downId);
    }

    private void cancelChildRipples() {
        rootView.setPressed(false);
        rootView.jumpDrawablesToCurrentState();
        for (int i = 0, size = interactiveKeys.size(); i < size; i++) {
            View key = interactiveKeys.get(i);
            key.setPressed(false);
            key.jumpDrawablesToCurrentState();
        }
    }

    private void setTransitionFrameRateActive(boolean active) {
        if (rootView.getLayerType() != View.LAYER_TYPE_NONE) {
            rootView.setLayerType(View.LAYER_TYPE_NONE, null);
        }
        PlayerBackdropBlurManager.setPreferredHighFrameRate(rootView, active);
    }

    public boolean isVisible() {
        return isVisible;
    }

    public boolean isPointInside(float rawX, float rawY) {
        if (!isVisible || rootView.getVisibility() != View.VISIBLE) {
            return false;
        }
        int[] location = new int[2];
        rootView.getLocationOnScreen(location);
        float left = location[0];
        float top = location[1];
        float right = left + rootView.getWidth() * rootView.getScaleX();
        float bottom = top + rootView.getHeight() * rootView.getScaleY();
        return rawX >= left && rawX <= right && rawY >= top && rawY <= bottom;
    }

    public void show() {
        if (isVisible && rootView.getVisibility() == View.VISIBLE && !isHiding) {
            return;
        }
        isVisible = true;
        isHiding = false;
        final int myGen = ++animGeneration;
        rootView.animate().setListener(null).withEndAction(null).cancel();
        cancelChildRipples();
        rootView.setVisibility(View.VISIBLE);
        rootView.setAlpha(0f);
        rootView.setScaleX(0.94f);
        rootView.setScaleY(0.94f);
        rootView.setTranslationY(dpToPx(rootView.getContext(), 14f));
        setTransitionFrameRateActive(true);
        rootView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(160L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (myGen != animGeneration) return;
                    setTransitionFrameRateActive(false);
                })
                .start();
        if (TvDeviceUtils.isTv(rootView.getContext())) {
            rootView.post(() -> {
                if (isVisible) {
                    TvFocusHelper.requestInitialFocus(rootView, R.id.numpadKey1);
                }
            });
        }
    }

    public void hide(boolean immediate) {
        if (!isVisible && (rootView.getVisibility() == View.GONE || (!immediate && isHiding))) {
            return;
        }
        isVisible = false;
        final int myGen = ++animGeneration;
        rootView.animate().setListener(null).withEndAction(null).cancel();
        cancelChildRipples();
        if (immediate) {
            isHiding = false;
            setTransitionFrameRateActive(false);
            rootView.setVisibility(View.GONE);
            rootView.setAlpha(1f);
            rootView.setScaleX(1f);
            rootView.setScaleY(1f);
            rootView.setTranslationY(0f);
            return;
        }
        isHiding = true;
        setTransitionFrameRateActive(true);
        rootView.animate()
                .alpha(0f)
                .scaleX(0.95f)
                .scaleY(0.95f)
                .translationY(dpToPx(rootView.getContext(), 12f))
                .setDuration(110L)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    if (myGen != animGeneration) return;
                    isHiding = false;
                    setTransitionFrameRateActive(false);
                    if (!isVisible) {
                        cancelChildRipples();
                        rootView.setVisibility(View.GONE);
                        rootView.setAlpha(1f);
                        rootView.setScaleX(1f);
                        rootView.setScaleY(1f);
                        rootView.setTranslationY(0f);
                    }
                })
                .start();
    }

    public void updatePreview(@Nullable String query,
                              boolean hasMatch,
                              @Nullable String matchedEpisodeNumber,
                              @Nullable String rangeLabel) {
        Context ctx = rootView.getContext();
        String trimmed = query != null ? query.trim() : "";

        if (tvRange != null) {
            if (rangeLabel != null && !rangeLabel.isEmpty()) {
                tvRange.setText(rangeLabel);
                tvRange.setVisibility(View.VISIBLE);
            } else {
                tvRange.setVisibility(View.GONE);
            }
        }

        if (tvPreview != null) {
            if (trimmed.isEmpty()) {
                tvPreview.setText("Поиск серии");
                tvPreview.setTextColor(ContextCompat.getColor(ctx, R.color.ds_player_text_secondary));
            } else if (hasMatch) {
                String labelNum = (matchedEpisodeNumber != null && !matchedEpisodeNumber.isEmpty())
                        ? matchedEpisodeNumber
                        : trimmed;
                tvPreview.setText("Серия " + labelNum);
                tvPreview.setTextColor(ContextCompat.getColor(ctx, R.color.ds_player_text_primary));
            } else {
                tvPreview.setText("Нет серии №" + trimmed);
                tvPreview.setTextColor(ContextCompat.getColor(ctx, R.color.ds_bookmark_accent));
            }
        }

        if (keyConfirm != null) {
            keyConfirm.setAlpha((!trimmed.isEmpty() && hasMatch) ? 1.0f : 0.45f);
        }

        if (keyBackspace != null) {
            keyBackspace.setAlpha(trimmed.isEmpty() ? 0.5f : 1.0f);
        }
    }

    private static int dpToPx(@NonNull Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }
}
