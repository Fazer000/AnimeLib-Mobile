package com.example.animelib.controllers;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.example.animelib.R;
import com.example.animelib.util.ItemAnimationUtils;
import com.example.animelib.util.SiteUtils;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.google.android.material.card.MaterialCardView;

public class MainBannerController {

    private static final long AUTO_HIDE_DELAY_MS = 5000L;
    private static final long SELECTED_HIDE_DELAY_MS = 1200L;

    public interface BannerCallback {
        void onChangeUrlRequested();
        void onDomainSelected(String targetUrl);
    }

    public interface VisibilityListener {
        void onVisibilityChanged(boolean visible);
    }

    private View urlTopBanner;
    private MaterialCardView btnBannerSelectCis;
    private MaterialCardView btnBannerSelectOther;
    private ImageView bannerIconCis;
    private ImageView bannerIconOther;
    private TextView tvBannerCisTitle;
    private TextView tvBannerCisHost;
    private TextView tvBannerOtherTitle;
    private TextView tvBannerOtherHost;

    private final Handler urlBannerHandler = new Handler(Looper.getMainLooper());
    private final Activity activity;
    private Runnable urlBannerRunnable;
    private final BannerCallback callback;
    private VisibilityListener visibilityListener;

    private String lastUrl = null;
    private boolean isBannerVisible = false;
    private boolean isSelectKeyDown = false;

    public MainBannerController(Activity activity, BannerCallback callback) {
        this.activity = activity;
        this.callback = callback;
        initViews(activity);
    }

    public void setVisibilityListener(@Nullable VisibilityListener visibilityListener) {
        this.visibilityListener = visibilityListener;
    }

    public boolean isVisible() {
        return isBannerVisible && urlTopBanner != null && urlTopBanner.getVisibility() == View.VISIBLE;
    }

    public void requestInitialTvFocus() {
        if (!TvDeviceUtils.isTv(activity) || !isVisible()) {
            return;
        }
        urlTopBanner.post(() -> {
            if (!isVisible()) {
                return;
            }
            boolean isOther = SiteUtils.isOtherRegion(lastUrl, activity);
            MaterialCardView preferred = isOther ? btnBannerSelectOther : btnBannerSelectCis;
            MaterialCardView fallback = isOther ? btnBannerSelectCis : btnBannerSelectOther;
            if (preferred != null && preferred.getVisibility() == View.VISIBLE && preferred.isEnabled()) {
                preferred.requestFocus();
            } else if (fallback != null && fallback.getVisibility() == View.VISIBLE && fallback.isEnabled()) {
                fallback.requestFocus();
            }
        });
    }

    /**
     * Перехватывает D-pad на TV пока открыт верхний баннер смены домена.
     * UP скрывает баннер, LEFT/RIGHT переключают сегменты, OK выбирает домен, DOWN удерживает фокус внутри баннера.
     */
    public boolean dispatchTvKeyEvent(@NonNull KeyEvent event) {
        if (!TvDeviceUtils.isTv(activity) || !isVisible()) {
            return false;
        }
        int keyCode = event.getKeyCode();
        int action = event.getAction();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    hideUrlTopBannerAnimated();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (action == KeyEvent.ACTION_DOWN && btnBannerSelectCis != null) {
                    btnBannerSelectCis.requestFocus();
                    scheduleAutoHide(AUTO_HIDE_DELAY_MS);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (action == KeyEvent.ACTION_DOWN && btnBannerSelectOther != null) {
                    btnBannerSelectOther.requestFocus();
                    scheduleAutoHide(AUTO_HIDE_DELAY_MS);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0) {
                        isSelectKeyDown = true;
                    }
                    return true;
                }
                if (action == KeyEvent.ACTION_UP) {
                    if (!isSelectKeyDown) {
                        return true;
                    }
                    isSelectKeyDown = false;
                    View target = getFocusedOrSelectedButton();
                    if (target != null) {
                        target.performClick();
                    }
                    return true;
                }
                return true;
            default:
                return false;
        }
    }

    @Nullable
    private View getFocusedOrSelectedButton() {
        if (btnBannerSelectCis != null && btnBannerSelectCis.hasFocus()) {
            return btnBannerSelectCis;
        }
        if (btnBannerSelectOther != null && btnBannerSelectOther.hasFocus()) {
            return btnBannerSelectOther;
        }
        boolean isOther = SiteUtils.isOtherRegion(lastUrl, activity);
        return isOther ? btnBannerSelectOther : btnBannerSelectCis;
    }

    private void initViews(Activity activity) {
        urlTopBanner = activity.findViewById(R.id.urlTopBanner);
        btnBannerSelectCis = activity.findViewById(R.id.btnBannerSelectCis);
        btnBannerSelectOther = activity.findViewById(R.id.btnBannerSelectOther);
        bannerIconCis = activity.findViewById(R.id.bannerIconCis);
        bannerIconOther = activity.findViewById(R.id.bannerIconOther);
        tvBannerCisTitle = activity.findViewById(R.id.tvBannerCisTitle);
        tvBannerCisHost = activity.findViewById(R.id.tvBannerCisHost);
        tvBannerOtherTitle = activity.findViewById(R.id.tvBannerOtherTitle);
        tvBannerOtherHost = activity.findViewById(R.id.tvBannerOtherHost);

        if (btnBannerSelectCis != null) {
            btnBannerSelectCis.setOnClickListener(v -> {
                SiteUtils.setSavedRegionOther(activity, false);
                String siteKey = SiteUtils.getSiteKey(lastUrl);
                String targetUrl = SiteUtils.getUrlForSiteAndRegion(siteKey, false);
                ItemAnimationUtils.animateItemStateTransition(v, true);
                selectDomainFromBanner(targetUrl);
            });
        }

        if (btnBannerSelectOther != null) {
            btnBannerSelectOther.setOnClickListener(v -> {
                SiteUtils.setSavedRegionOther(activity, true);
                String siteKey = SiteUtils.getSiteKey(lastUrl);
                String targetUrl = SiteUtils.getUrlForSiteAndRegion(siteKey, true);
                ItemAnimationUtils.animateItemStateTransition(v, true);
                selectDomainFromBanner(targetUrl);
            });
        }

        if (TvDeviceUtils.isTv(activity)) {
            TvFocusHelper.applyCardFocus(btnBannerSelectCis, 1.02f);
            TvFocusHelper.applyCardFocus(btnBannerSelectOther, 1.02f);
            if (btnBannerSelectCis != null && btnBannerSelectOther != null) {
                btnBannerSelectCis.setNextFocusRightId(R.id.btnBannerSelectOther);
                btnBannerSelectOther.setNextFocusLeftId(R.id.btnBannerSelectCis);
                btnBannerSelectCis.setNextFocusLeftId(R.id.btnBannerSelectCis);
                btnBannerSelectOther.setNextFocusRightId(R.id.btnBannerSelectOther);
            }
        }
    }

    private void scheduleAutoHide(long delayMs) {
        if (urlBannerRunnable != null) {
            urlBannerHandler.removeCallbacks(urlBannerRunnable);
        }
        urlBannerRunnable = this::hideUrlTopBannerAnimated;
        urlBannerHandler.postDelayed(urlBannerRunnable, delayMs);
    }

    private void selectDomainFromBanner(String targetUrl) {
        this.lastUrl = targetUrl;
        if (callback != null) {
            callback.onDomainSelected(targetUrl);
        }

        updateBannerSelectionUI(targetUrl);
        scheduleAutoHide(SELECTED_HIDE_DELAY_MS);
    }

    public void updateBannerSelectionUI(String currentUrl) {
        if (urlTopBanner == null) return;
        boolean isCis = !SiteUtils.isOtherRegion(currentUrl, activity);
        String siteKey = SiteUtils.getSiteKey(currentUrl);

        if (tvBannerCisHost != null) {
            tvBannerCisHost.setText(SiteUtils.getDomainHost(SiteUtils.getUrlForSiteAndRegion(siteKey, false)));
        }
        if (tvBannerOtherHost != null) {
            tvBannerOtherHost.setText(SiteUtils.getDomainHost(SiteUtils.getUrlForSiteAndRegion(siteKey, true)));
        }

        int selectedBg = ContextCompat.getColor(activity, R.color.ds_accent_container);
        int selectedStroke = ContextCompat.getColor(activity, R.color.ds_accent);
        int unselectedBg = ContextCompat.getColor(activity, R.color.ds_bg_surface_elevated);
        int unselectedStroke = ContextCompat.getColor(activity, R.color.ds_border_default);
        int primaryText = ContextCompat.getColor(activity, R.color.ds_text_primary);
        int secondaryText = ContextCompat.getColor(activity, R.color.ds_text_secondary);

        int selectedStrokePx = Math.max(1, Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 0.5f, activity.getResources().getDisplayMetrics())));
        int unselectedStrokePx = selectedStrokePx;

        applySegmentStyle(
                btnBannerSelectCis, bannerIconCis, tvBannerCisTitle, tvBannerCisHost,
                isCis, selectedBg, selectedStroke, selectedStrokePx,
                unselectedBg, unselectedStroke, unselectedStrokePx, primaryText, secondaryText
        );
        applySegmentStyle(
                btnBannerSelectOther, bannerIconOther, tvBannerOtherTitle, tvBannerOtherHost,
                !isCis, selectedBg, selectedStroke, selectedStrokePx,
                unselectedBg, unselectedStroke, unselectedStrokePx, primaryText, secondaryText
        );
    }

    private void applySegmentStyle(
            MaterialCardView card,
            ImageView checkIcon,
            TextView titleView,
            TextView hostView,
            boolean isSelected,
            int selectedBg,
            int selectedStroke,
            int selectedStrokePx,
            int unselectedBg,
            int unselectedStroke,
            int unselectedStrokePx,
            int primaryText,
            int secondaryText
    ) {
        if (card == null) return;
        if (isSelected) {
            card.setCardBackgroundColor(selectedBg);
            card.setStrokeColor(selectedStroke);
            card.setStrokeWidth(selectedStrokePx);
            if (checkIcon != null) checkIcon.setVisibility(View.VISIBLE);
            if (titleView != null) titleView.setTextColor(selectedStroke);
            if (hostView != null) hostView.setTextColor(selectedStroke);
        } else {
            card.setCardBackgroundColor(unselectedBg);
            card.setStrokeColor(unselectedStroke);
            card.setStrokeWidth(unselectedStrokePx);
            if (checkIcon != null) checkIcon.setVisibility(View.GONE);
            if (titleView != null) titleView.setTextColor(primaryText);
            if (hostView != null) hostView.setTextColor(secondaryText);
        }
    }

    public void showUrlTopBannerAnimated(String url) {
        if (urlTopBanner == null) return;
        this.lastUrl = url;

        updateBannerSelectionUI(url);

        boolean wasVisible = isBannerVisible;
        isBannerVisible = true;
        isSelectKeyDown = false;

        urlTopBanner.animate().cancel();
        urlTopBanner.setVisibility(View.VISIBLE);
        if (!wasVisible) {
            urlTopBanner.setAlpha(0f);
            urlTopBanner.post(() -> {
                if (!isBannerVisible) {
                    return;
                }
                int height = urlTopBanner.getHeight();
                if (height <= 0) {
                    height = (int) (64 * urlTopBanner.getResources().getDisplayMetrics().density);
                }
                urlTopBanner.setTranslationY(-height - 50f);
                urlTopBanner.animate()
                        .translationY(0f)
                        .alpha(1.0f)
                        .setDuration(400)
                        .setInterpolator(new DecelerateInterpolator(1.5f))
                        .start();
            });
        } else {
            urlTopBanner.setTranslationY(0f);
            urlTopBanner.setAlpha(1.0f);
        }

        scheduleAutoHide(AUTO_HIDE_DELAY_MS);

        if (!wasVisible && visibilityListener != null) {
            visibilityListener.onVisibilityChanged(true);
        } else if (TvDeviceUtils.isTv(activity)) {
            requestInitialTvFocus();
        }
    }

    public void hideUrlTopBannerAnimated() {
        if (urlBannerRunnable != null) {
            urlBannerHandler.removeCallbacks(urlBannerRunnable);
            urlBannerRunnable = null;
        }

        boolean wasVisible = isBannerVisible;
        isBannerVisible = false;
        isSelectKeyDown = false;

        if (btnBannerSelectCis != null) btnBannerSelectCis.clearFocus();
        if (btnBannerSelectOther != null) btnBannerSelectOther.clearFocus();

        if (urlTopBanner != null && urlTopBanner.getVisibility() == View.VISIBLE) {
            int height = urlTopBanner.getHeight();
            if (height <= 0) {
                height = (int) (72 * urlTopBanner.getResources().getDisplayMetrics().density);
            }
            urlTopBanner.animate().cancel();
            urlTopBanner.animate()
                    .translationY(-height - 100f)
                    .alpha(0f)
                    .setDuration(350)
                    .setInterpolator(new AccelerateInterpolator(1.5f))
                    .withEndAction(() -> {
                        if (!isBannerVisible && urlTopBanner != null) {
                            urlTopBanner.setVisibility(View.GONE);
                        }
                    })
                    .start();
        }

        if (wasVisible && visibilityListener != null) {
            visibilityListener.onVisibilityChanged(false);
        }
    }

    public void destroy() {
        if (urlBannerRunnable != null) {
            urlBannerHandler.removeCallbacks(urlBannerRunnable);
            urlBannerRunnable = null;
        }
        isBannerVisible = false;
        visibilityListener = null;
    }
}
