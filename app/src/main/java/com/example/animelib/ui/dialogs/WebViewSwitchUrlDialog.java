package com.example.animelib.ui.dialogs;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.example.animelib.R;
import com.example.animelib.util.SiteUtils;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.example.animelib.util.WebViewAccessHelper;
import com.google.android.material.button.MaterialButton;

/**
 * Модальный алерт с предложением сменить ссылку AnimeLib при срабатывании DDoS-Guard
 * или длительной загрузке страницы в WebView.
 */
public class WebViewSwitchUrlDialog {

    public interface Listener {
        void onQuickSwitch(@NonNull WebViewAccessHelper.SwitchSuggestion suggestion);
        void onOpenUrlSelector();
        void onRetryCurrent();
        default void onDismissed() {}
    }

    private final Activity activity;
    private AlertDialog currentDialog;

    public WebViewSwitchUrlDialog(@NonNull Activity activity) {
        this.activity = activity;
    }

    public boolean isShowing() {
        return currentDialog != null && currentDialog.isShowing();
    }

    public void dismiss() {
        if (currentDialog != null) {
            try {
                if (currentDialog.isShowing()) {
                    currentDialog.dismiss();
                }
            } catch (Exception ignored) {}
            currentDialog = null;
        }
    }

    public void show(
            @NonNull WebViewAccessHelper.AlertReason reason,
            @Nullable String currentUrl,
            @Nullable String detectedOrigin,
            @NonNull Listener listener
    ) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        dismiss();

        boolean savedOtherRegion = SiteUtils.isSavedRegionOther(activity);
        String effectiveUrl = (currentUrl != null && !currentUrl.trim().isEmpty())
                ? currentUrl
                : (detectedOrigin != null ? detectedOrigin : "");
        WebViewAccessHelper.SwitchSuggestion suggestion =
                WebViewAccessHelper.resolveSwitchSuggestion(effectiveUrl, savedOtherRegion);

        String displayCurrentHost = (detectedOrigin != null && !detectedOrigin.trim().isEmpty())
                ? detectedOrigin.trim()
                : suggestion.currentHost;

        View dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_webview_switch_url, null);

        FrameLayout iconBadge = dialogView.findViewById(R.id.switchUrlIconBadge);
        ImageView headerIcon = dialogView.findViewById(R.id.switchUrlHeaderIcon);
        TextView tvTitle = dialogView.findViewById(R.id.tvSwitchUrlTitle);
        TextView tvMessage = dialogView.findViewById(R.id.tvSwitchUrlMessage);
        TextView tvCurrentHost = dialogView.findViewById(R.id.tvSwitchUrlCurrentHost);
        TextView tvTargetHost = dialogView.findViewById(R.id.tvSwitchUrlTargetHost);
        ImageButton btnClose = dialogView.findViewById(R.id.btnCloseSwitchUrl);
        MaterialButton btnQuickSwitch = dialogView.findViewById(R.id.btnSwitchQuickUrl);
        MaterialButton btnChooseOther = dialogView.findViewById(R.id.btnChooseOtherUrl);
        MaterialButton btnRetry = dialogView.findViewById(R.id.btnRetryCurrentUrl);

        if (reason == WebViewAccessHelper.AlertReason.DDOS_GUARD_BLOCKED) {
            if (tvTitle != null) {
                tvTitle.setText(R.string.webview_switch_alert_title_blocked);
            }
            if (tvMessage != null) {
                tvMessage.setText(R.string.webview_switch_alert_message_blocked);
            }
            if (iconBadge != null) {
                iconBadge.setBackgroundResource(R.drawable.bg_btn_ignore_danger);
            }
            if (headerIcon != null) {
                headerIcon.setImageResource(R.drawable.ic_exclamation_mark);
                headerIcon.setImageTintList(ColorStateList.valueOf(
                        ContextCompat.getColor(activity, R.color.ds_status_danger_fg)));
            }
        } else {
            if (tvTitle != null) {
                tvTitle.setText(R.string.webview_switch_alert_title_slow);
            }
            if (tvMessage != null) {
                tvMessage.setText(R.string.webview_switch_alert_message_slow);
            }
            if (iconBadge != null) {
                GradientDrawable accentBadge = new GradientDrawable();
                accentBadge.setColor(ContextCompat.getColor(activity, R.color.ds_accent_container));
                accentBadge.setCornerRadius(activity.getResources().getDimension(R.dimen.ds_radius_sm_plus));
                iconBadge.setBackground(accentBadge);
            }
            if (headerIcon != null) {
                headerIcon.setImageResource(R.drawable.ic_link);
                headerIcon.setImageTintList(ColorStateList.valueOf(
                        ContextCompat.getColor(activity, R.color.ds_accent)));
            }
        }

        if (tvCurrentHost != null) {
            tvCurrentHost.setText(activity.getString(R.string.webview_switch_alert_current_domain, displayCurrentHost));
        }
        if (tvTargetHost != null) {
            tvTargetHost.setText(activity.getString(R.string.webview_switch_alert_recommended_domain, suggestion.targetHost));
        }
        if (btnQuickSwitch != null) {
            btnQuickSwitch.setText(activity.getString(R.string.webview_switch_alert_btn_quick, suggestion.targetHost));
            btnQuickSwitch.setOnClickListener(v -> {
                dismiss();
                listener.onQuickSwitch(suggestion);
            });
        }
        if (btnChooseOther != null) {
            btnChooseOther.setOnClickListener(v -> {
                dismiss();
                listener.onOpenUrlSelector();
            });
        }
        if (btnRetry != null) {
            btnRetry.setOnClickListener(v -> {
                dismiss();
                listener.onRetryCurrent();
            });
        }
        if (btnClose != null) {
            btnClose.setOnClickListener(v -> dismiss());
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setView(dialogView);
        builder.setCancelable(true);
        currentDialog = builder.create();
        currentDialog.setCanceledOnTouchOutside(true);
        currentDialog.setOnDismissListener(d -> {
            if (currentDialog == d) {
                currentDialog = null;
            }
            listener.onDismissed();
        });

        if (TvDeviceUtils.isTv(activity)) {
            TvFocusHelper.applyFocusTree(dialogView);
            if (btnQuickSwitch != null && btnChooseOther != null) {
                btnQuickSwitch.setNextFocusDownId(R.id.btnChooseOtherUrl);
                btnChooseOther.setNextFocusUpId(R.id.btnSwitchQuickUrl);
            }
            if (btnChooseOther != null && btnRetry != null) {
                btnChooseOther.setNextFocusRightId(R.id.btnRetryCurrentUrl);
                btnRetry.setNextFocusLeftId(R.id.btnChooseOtherUrl);
                btnRetry.setNextFocusUpId(R.id.btnSwitchQuickUrl);
            }
        }

        currentDialog.show();

        Window window = currentDialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int maxDialogWidthPx = Math.round(380f * dm.density);
            int horizontalMarginPx = Math.round(40f * dm.density);
            int targetWidth = Math.min(maxDialogWidthPx, Math.max(0, dm.widthPixels - horizontalMarginPx));
            if (targetWidth > 0) {
                window.setLayout(targetWidth, WindowManager.LayoutParams.WRAP_CONTENT);
            }
        }

        if (TvDeviceUtils.isTv(activity)) {
            dialogView.post(() -> TvFocusHelper.requestInitialFocus(
                    dialogView, R.id.btnSwitchQuickUrl, R.id.btnChooseOtherUrl));
        }
    }
}
