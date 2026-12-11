package com.example.animelib.controllers;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.example.animelib.R;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.DownloadsActivity;
import com.example.animelib.ui.sheets.FlexibleBottomSheetDialog;
import com.example.animelib.ui.sheets.TitleWebViewBottomSheet;
import com.example.animelib.ui.sheets.settings.BugReportBottomSheet;
import com.example.animelib.ui.sheets.settings.SettingsBottomSheet;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.example.animelib.util.VpnNetworkHelper;
import com.google.android.material.button.MaterialButton;

import java.util.List;

/**
 * Контроллер для отображения и управления диалоговыми окнами и BottomSheet в плеере.
 */
public class PlayerDialogsController {

    private final Activity activity;
    private AlertDialog currentErrorDialog;
    private SettingsBottomSheet currentSettingsBottomSheet;
    private BugReportBottomSheet currentBugReportBottomSheet;
    private TitleWebViewBottomSheet currentTitleWebViewBottomSheet;

    public interface DialogCallback {
        PlayersManager getPlayersManager();
        String getPreferredQuality();
        @Nullable
        default String getDownloadedPlayerDetailsSummary() { return null; }
        void hideLoading();
        void showLoading(String message);
        void safeRunOnUiThread(Runnable runnable);
    }

    private DialogCallback callback;

    public PlayerDialogsController(Activity activity) {
        this.activity = activity;
    }

    public void setCallback(DialogCallback callback) {
        this.callback = callback;
    }

    public void dismissErrorDialog() {
        if (currentErrorDialog != null) {
            try {
                if (currentErrorDialog.isShowing()) {
                    currentErrorDialog.dismiss();
                }
            } catch (Exception ignored) {}
            currentErrorDialog = null;
        }
    }

    public void dismissBugReportBottomSheet() {
        if (currentBugReportBottomSheet != null) {
            try {
                if (currentBugReportBottomSheet.isShowing()) {
                    currentBugReportBottomSheet.dismiss();
                }
            } catch (Exception ignored) {}
            currentBugReportBottomSheet = null;
        }
    }

    public void dismissTitleWebViewBottomSheet() {
        if (currentTitleWebViewBottomSheet != null) {
            try {
                if (currentTitleWebViewBottomSheet.isShowing()) {
                    currentTitleWebViewBottomSheet.dismiss();
                }
            } catch (Exception ignored) {}
            currentTitleWebViewBottomSheet = null;
        }
    }

    public void dismissAllDialogs() {
        dismissErrorDialog();
        dismissSettingsBottomSheet();
        dismissBugReportBottomSheet();
        dismissTitleWebViewBottomSheet();
    }

    public void showVideoErrorDialog(String title, String message, Runnable retryAction) {
        showVideoErrorDialog(title, message, null, retryAction, false);
    }

    public void showVideoErrorDialog(String title, String message, Runnable retryAction, boolean isVoiceoverError) {
        showVideoErrorDialog(title, message, null, retryAction, isVoiceoverError);
    }

    public void showVideoErrorDialog(String title, String message, @Nullable String logDetails, Runnable retryAction, boolean isVoiceoverError) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || FlexibleBottomSheetDialog.isActivityInPip(activity)) return;

        Runnable action = () -> {
            if (activity.isFinishing() || activity.isDestroyed()
                    || FlexibleBottomSheetDialog.isActivityInPip(activity)) return;
            dismissErrorDialog();

            if (callback != null) {
                callback.hideLoading();
            }

            LayoutInflater inflater = activity.getLayoutInflater();
            View dialogView = inflater.inflate(R.layout.dialog_video_error, null);
            TextView titleTv = dialogView.findViewById(R.id.errorTitleText);
            TextView messageTv = dialogView.findViewById(R.id.errorMessageText);
            TextView detailsTv = dialogView.findViewById(R.id.errorPlayerDetailsText);
            View vpnWarningContainer = dialogView.findViewById(R.id.errorVpnWarningContainer);
            TextView vpnWarningTv = dialogView.findViewById(R.id.errorVpnWarningText);
            TextView logTv = dialogView.findViewById(R.id.errorLogDetailsText);
            MaterialButton retryBtn = dialogView.findViewById(R.id.retryButton);
            MaterialButton goToDownloadsBtn = dialogView.findViewById(R.id.goToDownloadsButton);
            MaterialButton copyLogBtn = dialogView.findViewById(R.id.copyLogButton);
            MaterialButton exitBtn = dialogView.findViewById(R.id.exitButton);
            ImageButton closeCrossBtn = dialogView.findViewById(R.id.closeErrorCrossButton);

            if (goToDownloadsBtn != null) {
                goToDownloadsBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    DownloadsActivity.start(activity);
                });
            }

            if (titleTv != null) {
                titleTv.setText((title != null && !title.isEmpty()) ? title : "Ошибка загрузки видео");
            }

            if (messageTv != null) {
                messageTv.setText(message != null ? message : "Произошла ошибка при загрузке видео.");
            }

            boolean vpnActive = VpnNetworkHelper.isVpnActive(activity);
            PlayersManager pm = callback != null ? callback.getPlayersManager() : null;
            EpisodeResponse.PlayerData playerData = pm != null ? pm.getCurrentPlayerData() : null;
            boolean isKodikPlayer = playerData != null && "kodik".equalsIgnoreCase(playerData.getPlayer());
            if (vpnWarningContainer != null && vpnWarningTv != null) {
                if (isVoiceoverError || !isKodikPlayer) {
                    vpnWarningContainer.setVisibility(View.GONE);
                } else {
                    vpnWarningContainer.setVisibility(View.VISIBLE);
                    if (vpnActive) {
                        vpnWarningTv.setText("Обнаружен включённый VPN. Для работы плеера Kodik необходимо выключить VPN.");
                    } else {
                        vpnWarningTv.setText("Для работы плеера Kodik необходимо выключить VPN.");
                    }
                }
            }

            StringBuilder playerDetailsBuilder = new StringBuilder();
            if (playerData != null && !isVoiceoverError && detailsTv != null) {
                String pName = playerData.getPlayer() != null ? playerData.getPlayer() : "Неизвестный";
                String tName = playerData.getTeam() != null ? playerData.getTeam().getName() : "";
                String qName = callback != null ? callback.getPreferredQuality() : "";
                playerDetailsBuilder.append("Плеер: ").append(pName);
                if (tName != null && !tName.isEmpty()) {
                    playerDetailsBuilder.append(" (").append(tName).append(")");
                }
                if (qName != null && !qName.isEmpty()) {
                    playerDetailsBuilder.append(" • ").append(qName);
                }
                detailsTv.setText(playerDetailsBuilder.toString());
                detailsTv.setVisibility(View.VISIBLE);
            } else if (detailsTv != null) {
                detailsTv.setVisibility(View.GONE);
            }

            final StringBuilder fullLogBuilder = new StringBuilder();
            fullLogBuilder.append("=== ANIME LIB ERROR LOG ===");
            fullLogBuilder.append("\nTitle: ").append(title != null ? title : "Ошибка");
            fullLogBuilder.append("\nMessage: ").append(message != null ? message : "Нет сообщения");
            fullLogBuilder.append("\nVPN Active: ").append(vpnActive);
            if (playerDetailsBuilder.length() > 0) {
                fullLogBuilder.append("\nDetails: ").append(playerDetailsBuilder);
            }
            if (logDetails != null && !logDetails.isEmpty()) {
                fullLogBuilder.append("\n\n--- TECHNICAL DETAILS ---\n").append(logDetails);
            }

            final String fullLogString = fullLogBuilder.toString();

            if (logTv != null) {
                logTv.setText(fullLogString);
            }

            MaterialButton reportBugBtn = dialogView.findViewById(R.id.reportBugButton);
            if (reportBugBtn != null) {
                reportBugBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    dismissBugReportBottomSheet();
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        currentBugReportBottomSheet = new BugReportBottomSheet(activity, title, fullLogString);
                        currentBugReportBottomSheet.show();
                    }
                });
            }

            if (copyLogBtn != null) {
                copyLogBtn.setOnClickListener(v -> {
                    try {
                        android.content.ClipboardManager clipboard = (android.content.ClipboardManager) activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                        android.content.ClipData clip = android.content.ClipData.newPlainText("AnimeLib Error Log", fullLogString);
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(clip);
                            CustomToast.showInfo(activity, "Лог скопирован в буфер обмена");
                        }
                    } catch (Exception e) {
                        CustomToast.showWarning(activity, "Ошибка копирования лога");
                    }
                });
            }

            AlertDialog.Builder builder = new AlertDialog.Builder(activity);
            builder.setView(dialogView);
            currentErrorDialog = builder.create();

            if (currentErrorDialog.getWindow() != null) {
                currentErrorDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            }

            if (retryBtn != null) {
                retryBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    if (retryAction != null) {
                        if (callback != null) callback.showLoading("Повторная попытка...");
                        retryAction.run();
                    }
                });
            }

            if (exitBtn != null) {
                exitBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    activity.finish();
                });
            }

            if (closeCrossBtn != null) {
                closeCrossBtn.setOnClickListener(v -> dismissErrorDialog());
            }

            if (TvDeviceUtils.isTv(activity)) {
                TvFocusHelper.applyFocusTree(dialogView);
            }
            currentErrorDialog.show();
            if (TvDeviceUtils.isTv(activity)) {
                dialogView.post(() -> TvFocusHelper.requestInitialFocus(dialogView, R.id.retryButton, R.id.exitButton));
            }
        };

        if (callback != null) {
            callback.safeRunOnUiThread(action);
        } else {
            activity.runOnUiThread(action);
        }
    }

    public void showDownloadedVideoErrorDialog(String title,
                                             String message,
                                             @Nullable String logDetails,
                                             @Nullable Runnable retryAction,
                                             @Nullable Runnable redownloadAction) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || FlexibleBottomSheetDialog.isActivityInPip(activity)) return;

        Runnable action = () -> {
            if (activity.isFinishing() || activity.isDestroyed()
                    || FlexibleBottomSheetDialog.isActivityInPip(activity)) return;
            dismissErrorDialog();

            if (callback != null) {
                callback.hideLoading();
            }

            LayoutInflater inflater = activity.getLayoutInflater();
            View dialogView = inflater.inflate(R.layout.dialog_downloaded_video_error, null);
            TextView titleTv = dialogView.findViewById(R.id.downloadedErrorTitleText);
            TextView messageTv = dialogView.findViewById(R.id.downloadedErrorMessageText);
            TextView detailsTv = dialogView.findViewById(R.id.downloadedErrorPlayerDetailsText);
            TextView logTv = dialogView.findViewById(R.id.downloadedErrorLogDetailsText);
            MaterialButton redownloadBtn = dialogView.findViewById(R.id.redownloadEpisodeButton);
            MaterialButton retryBtn = dialogView.findViewById(R.id.downloadedRetryButton);
            MaterialButton goToDownloadsBtn = dialogView.findViewById(R.id.downloadedGoToDownloadsButton);
            MaterialButton reportBugBtn = dialogView.findViewById(R.id.downloadedReportBugButton);
            MaterialButton copyLogBtn = dialogView.findViewById(R.id.downloadedCopyLogButton);
            MaterialButton exitBtn = dialogView.findViewById(R.id.downloadedExitButton);
            ImageButton closeCrossBtn = dialogView.findViewById(R.id.closeDownloadedErrorCrossButton);

            String resolvedTitle = (title != null && !title.isEmpty()) ? title : "Ошибка скачанного файла";
            String resolvedMessage = (message != null && !message.isEmpty())
                    ? message
                    : "Не удалось воспроизвести скачанный эпизод: файл повреждён или загружен не полностью. Перекачайте эпизод, чтобы восстановить воспроизведение.";

            if (titleTv != null) {
                titleTv.setText(resolvedTitle);
            }
            if (messageTv != null) {
                messageTv.setText(resolvedMessage);
            }

            StringBuilder playerDetailsBuilder = new StringBuilder();
            PlayersManager pm = callback != null ? callback.getPlayersManager() : null;
            EpisodeResponse.PlayerData playerData = pm != null ? pm.getCurrentPlayerData() : null;
            if (playerData != null) {
                String pName = playerData.getPlayer() != null ? playerData.getPlayer() : "Неизвестный";
                String tName = playerData.getTeam() != null ? playerData.getTeam().getName() : "";
                String qName = callback != null ? callback.getPreferredQuality() : "";
                playerDetailsBuilder.append("Плеер: ").append(pName);
                if (tName != null && !tName.isEmpty()) {
                    playerDetailsBuilder.append(" (").append(tName).append(")");
                }
                if (qName != null && !qName.isEmpty()) {
                    playerDetailsBuilder.append(" • ").append(qName);
                }
            } else if (callback != null) {
                String fallbackSummary = callback.getDownloadedPlayerDetailsSummary();
                if (fallbackSummary != null && !fallbackSummary.trim().isEmpty()) {
                    playerDetailsBuilder.append(fallbackSummary.trim());
                }
            }

            if (detailsTv != null) {
                if (playerDetailsBuilder.length() > 0) {
                    detailsTv.setText(playerDetailsBuilder.toString());
                    detailsTv.setVisibility(View.VISIBLE);
                } else {
                    detailsTv.setVisibility(View.GONE);
                }
            }

            final StringBuilder fullLogBuilder = new StringBuilder();
            fullLogBuilder.append("=== ANIME LIB ERROR LOG ===");
            fullLogBuilder.append("\nTitle: ").append(resolvedTitle);
            fullLogBuilder.append("\nMessage: ").append(resolvedMessage);
            if (playerDetailsBuilder.length() > 0) {
                fullLogBuilder.append("\nDetails: ").append(playerDetailsBuilder);
            }
            if (logDetails != null && !logDetails.isEmpty()) {
                fullLogBuilder.append("\n\n--- TECHNICAL DETAILS ---\n").append(logDetails);
            }
            final String fullLogString = fullLogBuilder.toString();

            if (logTv != null) {
                logTv.setText(fullLogString);
            }

            AlertDialog.Builder builder = new AlertDialog.Builder(activity);
            builder.setView(dialogView);
            currentErrorDialog = builder.create();

            if (currentErrorDialog.getWindow() != null) {
                currentErrorDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            }

            if (redownloadBtn != null) {
                redownloadBtn.setVisibility(redownloadAction != null ? View.VISIBLE : View.GONE);
                redownloadBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    if (redownloadAction != null) {
                        redownloadAction.run();
                    }
                });
            }

            if (retryBtn != null) {
                retryBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    if (retryAction != null) {
                        if (callback != null) callback.showLoading("Повторная попытка...");
                        retryAction.run();
                    }
                });
            }

            if (goToDownloadsBtn != null) {
                goToDownloadsBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    DownloadsActivity.start(activity);
                });
            }

            if (reportBugBtn != null) {
                reportBugBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    dismissBugReportBottomSheet();
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        currentBugReportBottomSheet = new BugReportBottomSheet(activity, resolvedTitle, fullLogString);
                        currentBugReportBottomSheet.show();
                    }
                });
            }

            if (copyLogBtn != null) {
                copyLogBtn.setOnClickListener(v -> {
                    try {
                        android.content.ClipboardManager clipboard = (android.content.ClipboardManager) activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                        android.content.ClipData clip = android.content.ClipData.newPlainText("AnimeLib Error Log", fullLogString);
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(clip);
                            CustomToast.showInfo(activity, "Лог скопирован в буфер обмена");
                        }
                    } catch (Exception e) {
                        CustomToast.showWarning(activity, "Ошибка копирования лога");
                    }
                });
            }

            if (exitBtn != null) {
                exitBtn.setOnClickListener(v -> {
                    dismissErrorDialog();
                    activity.finish();
                });
            }

            if (closeCrossBtn != null) {
                closeCrossBtn.setOnClickListener(v -> dismissErrorDialog());
            }

            if (TvDeviceUtils.isTv(activity)) {
                TvFocusHelper.applyFocusTree(dialogView);
            }
            currentErrorDialog.show();
            if (TvDeviceUtils.isTv(activity)) {
                dialogView.post(() -> TvFocusHelper.requestInitialFocus(
                        dialogView,
                        R.id.redownloadEpisodeButton,
                        R.id.downloadedRetryButton,
                        R.id.downloadedExitButton
                ));
            }
        };

        if (callback != null) {
            callback.safeRunOnUiThread(action);
        } else {
            activity.runOnUiThread(action);
        }
    }

    public void showTitleWebViewBottomSheet(String titleName, String webUrl) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || FlexibleBottomSheetDialog.isActivityInPip(activity)) return;
        try {
            dismissTitleWebViewBottomSheet();
            currentTitleWebViewBottomSheet = new TitleWebViewBottomSheet(activity, titleName, webUrl);
            currentTitleWebViewBottomSheet.show();
        } catch (Exception e) {
            android.util.Log.e("PlayerDialogsCtrl", "Error showing TitleWebViewBottomSheet", e);
        }
    }

    public interface SettingsDataProvider {
        boolean isOfflineMode();
        PlayersManager getPlayersManager();
        List<String> getAvailableQualities();
        String getPreferredQuality();
        void onQualitySelected(String newQuality);
        float getPlaybackSpeed();
        void onSpeedChanged(float speed);
        boolean isEnable4K();
        void onEnable4KChanged(boolean enabled);
        boolean isEnableAmbientLight();
        void onEnableAmbientLightChanged(boolean enabled);
        boolean isAutoPlay();
        void onAutoPlayChanged(boolean enabled);
        int getLongSkipDuration();
        void onLongSkipDurationChanged(int duration);
        default boolean isAutoSkipOpening() { return false; }
        default boolean isAutoSkipEnding() { return false; }
        default boolean isAutoSkipSplashscreen() { return false; }
        default boolean isAutoSkipCompilation() { return false; }
        default void onAutoSkipSegmentsChanged(boolean opening, boolean ending, boolean splashscreen, boolean compilation) {}
        default boolean isOpeningDetectionEnabled() { return true; }
        default void onOpeningDetectionChanged(boolean enabled) {}
        int getCurrentTheme();
        void onThemeChanged(int themeMode);
        default void onFrostedGlassChanged(boolean enabled) {}
        float[] getVideoFilters();
        void onVideoFiltersChanged(float b, float c, float s, float g, float h);
        boolean isSurround3DEnabled();
        int getSurroundMode();
        float getSurroundSpatialWidth();
        float getSurroundDialogueBoost();
        float getSurroundBassBoost();
        default float getSurroundMidBoost() { return 1.0f; }
        float getSurroundTrebleBoost();
        void onSurround3DChanged(boolean enabled, int mode, float spatialWidth, float dialogueBoost, float bassBoost, float trebleBoost);
        default void onSurround3DChanged(boolean enabled, int mode, float spatialWidth, float dialogueBoost, float bassBoost, float trebleBoost, float midBoost) {
            onSurround3DChanged(enabled, mode, spatialWidth, dialogueBoost, bassBoost, trebleBoost);
        }
        int getCurrentResizeMode();
        void onResizeModeChanged(int newMode);
        boolean isSubtitlesEnabled();
        String getSubtitleFormat();
        List<EpisodeResponse.SubtitleData> getSubtitles();
        void onSubtitleSettingsChanged(boolean enabled, String format);
        float getSubtitleTextSize();
        int getSubtitleTextColor();
        int getSubtitleBackgroundColor();
        int getSubtitleEdgeType();
        int getSubtitleEdgeColor();
        void onSubtitleStyleSettingsChanged(float textSize, int textColor, int bgColor, int edgeType, int edgeColor);
        String getCurrentVideoDomain();
        void onVideoDomainChanged(String domain);
        default boolean isPlayingDownloadedVideo() {
            return isOfflineMode();
        }
        default String getActivePlayingQuality() {
            return null;
        }
    }

    public void showSettingsDialog(SettingsDataProvider provider) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || FlexibleBottomSheetDialog.isActivityInPip(activity) || provider == null) return;

        if (!provider.isOfflineMode() && (provider.getPlayersManager() == null || provider.getPlayersManager().getCurrentPlayerData() == null)) {
            return;
        }

        List<String> availableQualities = provider.getAvailableQualities();
        if (!provider.isOfflineMode() && (availableQualities == null || availableQualities.isEmpty())) {
            CustomToast.showWarning(activity, "Качества недоступны");
            return;
        }

        SettingsBottomSheet dialog = new SettingsBottomSheet(activity, availableQualities, provider.getPreferredQuality(),
                provider::onQualitySelected,
                provider.getPlaybackSpeed(),
                provider::onSpeedChanged,
                provider.isEnable4K(),
                provider::onEnable4KChanged,
                provider.isEnableAmbientLight(),
                provider::onEnableAmbientLightChanged,
                provider.isAutoPlay(),
                provider::onAutoPlayChanged,
                provider.getLongSkipDuration(),
                provider::onLongSkipDurationChanged,
                provider.getCurrentTheme(),
                provider::onThemeChanged);

        dialog.setOfflineMode(provider.isOfflineMode());
        dialog.setDownloadedVideo(provider.isPlayingDownloadedVideo());
        dialog.setActivePlayingQuality(provider.getActivePlayingQuality());
        dialog.setAutoSkipSegmentsSettings(
                provider.isAutoSkipOpening(),
                provider.isAutoSkipEnding(),
                provider.isAutoSkipSplashscreen(),
                provider.isAutoSkipCompilation(),
                provider::onAutoSkipSegmentsChanged
        );
        dialog.setOpeningDetectionSettings(
                provider.isOpeningDetectionEnabled(),
                provider::onOpeningDetectionChanged
        );

        float[] filters = provider.getVideoFilters();
        if (filters != null && filters.length >= 5) {
            dialog.setVideoFilters(filters[0], filters[1], filters[2], filters[3], filters[4],
                    provider::onVideoFiltersChanged);
        }

        dialog.setSurround3DSettings(
                provider.isSurround3DEnabled(),
                provider.getSurroundMode(),
                provider.getSurroundSpatialWidth(),
                provider.getSurroundDialogueBoost(),
                provider.getSurroundBassBoost(),
                provider.getSurroundMidBoost(),
                provider.getSurroundTrebleBoost(),
                provider::onSurround3DChanged
        );

        dialog.setResizeMode(provider.getCurrentResizeMode(), provider::onResizeModeChanged);

        dialog.setSubtitleSettings(
                provider.isSubtitlesEnabled(),
                provider.getSubtitleFormat(),
                provider.getSubtitles(),
                provider::onSubtitleSettingsChanged
        );

        dialog.setSubtitleStyleSettings(
                provider.getSubtitleTextSize(),
                provider.getSubtitleTextColor(),
                provider.getSubtitleBackgroundColor(),
                provider.getSubtitleEdgeType(),
                provider.getSubtitleEdgeColor(),
                provider::onSubtitleStyleSettingsChanged
        );

        boolean checkKodik = false;
        if (provider.getPlayersManager() != null && provider.getPlayersManager().getCurrentPlayerData() != null) {
            String pType = provider.getPlayersManager().getCurrentPlayerData().getPlayer();
            if (pType != null && "kodik".equalsIgnoreCase(pType)) {
                checkKodik = true;
            }
        }
        dialog.setVideoServerSettings(provider.getCurrentVideoDomain(), checkKodik, provider::onVideoDomainChanged);
        dialog.setOnFrostedGlassChangedListener(provider::onFrostedGlassChanged);

        this.currentSettingsBottomSheet = dialog;
        dialog.show();
    }

    public void setCurrentSettingsBottomSheet(SettingsBottomSheet bottomSheet) {
        this.currentSettingsBottomSheet = bottomSheet;
    }

    public SettingsBottomSheet getCurrentSettingsBottomSheet() {
        return currentSettingsBottomSheet;
    }

    public void dismissSettingsBottomSheet() {
        if (currentSettingsBottomSheet != null && currentSettingsBottomSheet.isShowing()) {
            try {
                currentSettingsBottomSheet.dismiss();
            } catch (Exception ignored) {}
            currentSettingsBottomSheet = null;
        }
    }

    public void updateSettingsQualities(List<String> newQualities, String preferredQuality) {
        if (currentSettingsBottomSheet != null) {
            currentSettingsBottomSheet.updateQualities(newQualities, preferredQuality);
        }
    }

    public void updateSettingsQualities(List<String> newQualities, String displayQuality, String activePlayingQuality, boolean isDownloaded) {
        if (currentSettingsBottomSheet != null) {
            currentSettingsBottomSheet.updateQualities(newQualities, displayQuality, activePlayingQuality, isDownloaded);
        }
    }
}
