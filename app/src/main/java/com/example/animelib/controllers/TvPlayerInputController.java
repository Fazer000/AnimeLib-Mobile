package com.example.animelib.controllers;

import android.app.Activity;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.content.ContextCompat;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;

import com.example.animelib.R;
import com.example.animelib.managers.EpisodesManager;
import com.example.animelib.managers.GesturesManager;
import com.example.animelib.managers.RelatedTitlesManager;

/**
 * Контроллер D-Pad и мультимедийного пульта для VideoPlayerActivity (только в TV-режиме).
 * Не влияет на мобильное сенсорное управление.
 */
@OptIn(markerClass = UnstableApi.class)
public class TvPlayerInputController {

    public interface TvPlayerHost {
        @Nullable Player getPlayer();
        @Nullable PlayerUIBinder getUiBinder();
        @Nullable PlayerControlsOverlayManager getControlsOverlayManager();
        @Nullable PlayerPanelsController getPanelsController();
        @Nullable PlayerRelatedTitlesController getRelatedTitlesController();
        @Nullable EpisodesManager getEpisodesManager();
        @Nullable GesturesManager getGesturesManager();
        boolean isInPipMode();
        boolean isScreenLocked();
        boolean isControllerAutoHideEnabled();
        void closeMenuPanel();
        void closeCommentsPanel();
    }

    private static final long HOLD_SEEK_REPEAT_INTERVAL_MS = 200L;

    private final Activity activity;
    private final TvPlayerHost host;
    private long lastRemoteSeekUptimeMs = 0L;
    private boolean tvUiConfigured = false;
    private boolean isDestroyed = false;

    public TvPlayerInputController(@NonNull Activity activity, @NonNull TvPlayerHost host) {
        this.activity = activity;
        this.host = host;
    }

    /**
     * Настраивает кнопки контроллера, скрывает ненужные на TV элементы
     * и добавляет визуальную подсветку фокуса (state_focused + лёгкий scale).
     */
    public void configureTvControllerUi() {
        if (isDestroyed) return;
        PlayerUIBinder ui = host.getUiBinder();
        if (ui == null) return;

        // Скрываем мобильные элементы, неактуальные на телевизоре
        if (ui.menuToggleFullscreen != null) {
            ui.menuToggleFullscreen.setVisibility(View.GONE);
            ui.menuToggleFullscreen.setFocusable(false);
        }
        if (ui.pipButton != null) {
            ui.pipButton.setVisibility(View.GONE);
            ui.pipButton.setFocusable(false);
        }
        if (ui.btnLockScreen != null) {
            ui.btnLockScreen.setVisibility(View.GONE);
            ui.btnLockScreen.setFocusable(false);
        }

        applyCircleFocusStyle(ui.ibClosePlayer);
        applyCircleFocusStyle(ui.settingsButton);
        applyCircleFocusStyle(ui.prevEpisodeButton);
        applyCircleFocusStyle(ui.btnPlayerPlayPause);
        applyCircleFocusStyle(ui.nextEpisodeButton);
        applyCircleFocusStyle(ui.skipForwardButton);
        applyCircleFocusStyle(ui.bookmarkButton);
        applyCircleFocusStyle(ui.commentsButton);
        applyCircleFocusStyle(ui.episodesMenuButton);
        applyCircleFocusStyle(ui.menuToggleButton);
        applyCircleFocusStyle(ui.closeMenuButton);
        applyCircleFocusStyle(ui.closeCommentsButton);

        applyPillFocusStyle(ui.skipSegmentButton);
        applyPillFocusStyle(ui.btnLandscapeEpisodeSearch);

        if (ui.timeBar != null) {
            ui.timeBar.setFocusable(true);
            ui.timeBar.setFocusableInTouchMode(false);
            final View timeBarContainer = ui.controllerView != null
                    ? ui.controllerView.findViewById(R.id.timeBarContainer)
                    : null;
            ui.timeBar.setOnFocusChangeListener((v, hasFocus) -> {
                if (timeBarContainer != null) {
                    if (hasFocus) {
                        timeBarContainer.setBackgroundResource(R.drawable.bg_tv_player_focus_pill);
                        timeBarContainer.setSelected(true);
                    } else {
                        timeBarContainer.setBackground(null);
                        timeBarContainer.setSelected(false);
                    }
                }
            });
        }

        if (ui.episodesHorizontalRecyclerView != null) {
            ui.episodesHorizontalRecyclerView.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            ui.episodesHorizontalRecyclerView.setFocusable(false);
        }

        wireFocusNavigation(ui);
        tvUiConfigured = true;
    }

    private void applyCircleFocusStyle(@Nullable View view) {
        if (view == null) return;
        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setBackgroundResource(R.drawable.bg_tv_player_focus_circle);
        view.setForeground(null);
        view.setOnFocusChangeListener((v, hasFocus) -> {
            float targetScale = hasFocus ? 1.12f : 1.0f;
            v.animate().cancel();
            v.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(120L)
                    .start();
        });
    }

    private void applyPillFocusStyle(@Nullable View view) {
        if (view == null) return;
        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setForeground(ContextCompat.getDrawable(activity, R.drawable.bg_tv_player_focus_pill));
        view.setOnFocusChangeListener((v, hasFocus) -> {
            float targetScale = hasFocus ? 1.06f : 1.0f;
            v.animate().cancel();
            v.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(120L)
                    .start();
        });
    }

    private void wireFocusNavigation(@NonNull PlayerUIBinder ui) {
        if (ui.ibClosePlayer != null) {
            ui.ibClosePlayer.setNextFocusRightId(R.id.settingsButton);
            ui.ibClosePlayer.setNextFocusDownId(R.id.btnPlayerPlayPause);
        }
        if (ui.settingsButton != null) {
            ui.settingsButton.setNextFocusLeftId(R.id.ibClosePlayer);
            ui.settingsButton.setNextFocusDownId(R.id.btnPlayerPlayPause);
        }

        if (ui.prevEpisodeButton != null) {
            ui.prevEpisodeButton.setNextFocusLeftId(R.id.prevEpisodeButton);
            ui.prevEpisodeButton.setNextFocusRightId(R.id.btnPlayerPlayPause);
            ui.prevEpisodeButton.setNextFocusUpId(R.id.ibClosePlayer);
            ui.prevEpisodeButton.setNextFocusDownId(R.id.exo_progress);
        }
        if (ui.btnPlayerPlayPause != null) {
            ui.btnPlayerPlayPause.setNextFocusLeftId(R.id.prevEpisodeButton);
            ui.btnPlayerPlayPause.setNextFocusRightId(R.id.nextEpisodeButton);
            ui.btnPlayerPlayPause.setNextFocusUpId(R.id.settingsButton);
            ui.btnPlayerPlayPause.setNextFocusDownId(R.id.exo_progress);
        }
        if (ui.nextEpisodeButton != null) {
            ui.nextEpisodeButton.setNextFocusLeftId(R.id.btnPlayerPlayPause);
            ui.nextEpisodeButton.setNextFocusRightId(R.id.nextEpisodeButton);
            ui.nextEpisodeButton.setNextFocusUpId(R.id.settingsButton);
            ui.nextEpisodeButton.setNextFocusDownId(R.id.exo_progress);
        }

        if (ui.skipSegmentButton != null) {
            ui.skipSegmentButton.setNextFocusUpId(R.id.btnPlayerPlayPause);
            ui.skipSegmentButton.setNextFocusDownId(R.id.exo_progress);
            ui.skipSegmentButton.setNextFocusRightId(R.id.skipForwardButton);
        }
        if (ui.skipForwardButton != null) {
            ui.skipForwardButton.setNextFocusUpId(R.id.btnPlayerPlayPause);
            ui.skipForwardButton.setNextFocusDownId(R.id.exo_progress);
        }
        if (ui.bookmarkButton != null) {
            ui.bookmarkButton.setNextFocusUpId(R.id.btnPlayerPlayPause);
            ui.bookmarkButton.setNextFocusDownId(R.id.exo_progress);
        }
        if (ui.commentsButton != null) {
            ui.commentsButton.setNextFocusUpId(R.id.btnPlayerPlayPause);
            ui.commentsButton.setNextFocusDownId(R.id.exo_progress);
        }
        if (ui.episodesMenuButton != null) {
            ui.episodesMenuButton.setNextFocusUpId(R.id.btnPlayerPlayPause);
            ui.episodesMenuButton.setNextFocusDownId(R.id.exo_progress);
        }
        if (ui.menuToggleButton != null) {
            ui.menuToggleButton.setNextFocusUpId(R.id.btnPlayerPlayPause);
            ui.menuToggleButton.setNextFocusDownId(R.id.exo_progress);
        }
        if (ui.timeBar != null) {
            ui.timeBar.setNextFocusDownId(R.id.episodesHorizontalRecyclerView);
        }
    }

    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        if (isDestroyed || host.isInPipMode() || host.isScreenLocked()) {
            return false;
        }

        if (!tvUiConfigured) {
            configureTvControllerUi();
        }

        PlayerUIBinder ui = host.getUiBinder();
        if (ui == null || ui.playerView == null) {
            return false;
        }

        final int keyCode = event.getKeyCode();
        final int action = event.getAction();

        // Пока идёт начальная загрузка или открыт цифровой поиск серии — не мешаем
        if (ui.loadingOverlay != null && ui.loadingOverlay.getVisibility() == View.VISIBLE) {
            return false;
        }
        EpisodesManager episodesManager = host.getEpisodesManager();
        if (episodesManager != null && episodesManager.isLandscapeSearchActive()) {
            return false;
        }

        // 1. Открытые боковые панели или оверлей связанных тайтлов
        if (handleSidePanelsAndOverlays(keyCode, action)) {
            return true;
        }
        if (isAnySidePanelOrOverlayOpen()) {
            // Фокус остаётся в панели, система сама перемещает его по спискам
            return false;
        }

        // 2. Мультимедийные кнопки пульта (работают всегда, независимо от видимости контроллера)
        if (handleMediaKeys(keyCode, action, event.getRepeatCount())) {
            return true;
        }

        // 3. Навигация по открытому или скрытому контроллеру плеера
        PlayerControlsOverlayManager overlayManager = host.getControlsOverlayManager();
        boolean controllerVisible = overlayManager != null && overlayManager.isControllerVisible();

        if (controllerVisible) {
            return handleKeyWhenControllerVisible(ui, keyCode, action, event.getRepeatCount());
        } else {
            return handleKeyWhenControllerHidden(ui, keyCode, action, event.getRepeatCount());
        }
    }

    private boolean isAnySidePanelOrOverlayOpen() {
        PlayerPanelsController panels = host.getPanelsController();
        if (panels != null && (panels.isMenuPanelOpen() || panels.isCommentsPanelOpen())) {
            return true;
        }
        PlayerRelatedTitlesController relatedCtrl = host.getRelatedTitlesController();
        RelatedTitlesManager rtm = relatedCtrl != null ? relatedCtrl.getRelatedTitlesManager() : null;
        return rtm != null && rtm.isRelatedTitlesVisible();
    }

    private boolean handleSidePanelsAndOverlays(int keyCode, int action) {
        if (keyCode != KeyEvent.KEYCODE_BACK) {
            return false;
        }
        PlayerUIBinder ui = host.getUiBinder();
        PlayerPanelsController panels = host.getPanelsController();
        if (panels != null && panels.isMenuPanelOpen()) {
            if (action == KeyEvent.ACTION_UP) {
                if (ui != null && ui.slidingMenuPanel != null) {
                    ui.slidingMenuPanel.clearFocus();
                }
                host.closeMenuPanel();
                if (ui != null) {
                    showControllerAndFocus(ui.menuToggleButton != null ? ui.menuToggleButton : ui.btnPlayerPlayPause);
                }
            }
            return true;
        }
        if (panels != null && panels.isCommentsPanelOpen()) {
            if (action == KeyEvent.ACTION_UP) {
                if (ui != null && ui.commentsPanel != null) {
                    ui.commentsPanel.clearFocus();
                }
                host.closeCommentsPanel();
                if (ui != null) {
                    showControllerAndFocus(ui.commentsButton != null ? ui.commentsButton : ui.btnPlayerPlayPause);
                }
            }
            return true;
        }
        PlayerRelatedTitlesController relatedCtrl = host.getRelatedTitlesController();
        RelatedTitlesManager rtm = relatedCtrl != null ? relatedCtrl.getRelatedTitlesManager() : null;
        if (rtm != null && rtm.isRelatedTitlesVisible()) {
            if (action == KeyEvent.ACTION_UP) {
                if (ui != null && ui.relatedTitlesOverlay != null) {
                    ui.relatedTitlesOverlay.clearFocus();
                }
                rtm.hideRelatedTitles();
                if (ui != null) {
                    showControllerAndFocus(ui.settingsButton != null ? ui.settingsButton : ui.btnPlayerPlayPause);
                }
            }
            return true;
        }
        return false;
    }

    private boolean handleMediaKeys(int keyCode, int action, int repeatCount) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_SPACE:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    togglePlayPause();
                    wakeControllerTemporarily();
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    Player p = host.getPlayer();
                    if (p != null) {
                        if (p.getPlaybackState() == Player.STATE_ENDED) {
                            p.seekTo(0);
                        }
                        p.play();
                        syncPlayPauseUi();
                    }
                    wakeControllerTemporarily();
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    Player p = host.getPlayer();
                    if (p != null) {
                        p.pause();
                        syncPlayPauseUi();
                    }
                    wakeControllerTemporarily();
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (action == KeyEvent.ACTION_DOWN) {
                    triggerSeekStep(true, repeatCount);
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (action == KeyEvent.ACTION_DOWN) {
                    triggerSeekStep(false, repeatCount);
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_NEXT:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    EpisodesManager em = host.getEpisodesManager();
                    if (em != null) {
                        em.navigateToNextEpisode();
                    }
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    EpisodesManager em = host.getEpisodesManager();
                    if (em != null) {
                        em.navigateToPreviousEpisode();
                    }
                }
                return true;

            default:
                return false;
        }
    }

    private boolean handleKeyWhenControllerHidden(@NonNull PlayerUIBinder ui, int keyCode, int action, int repeatCount) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    togglePlayPause();
                    showControllerAndFocus(ui.btnPlayerPlayPause != null && ui.btnPlayerPlayPause.getVisibility() == View.VISIBLE
                            ? ui.btnPlayerPlayPause
                            : ui.timeBar);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (action == KeyEvent.ACTION_DOWN) {
                    triggerSeekStep(false, repeatCount);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (action == KeyEvent.ACTION_DOWN) {
                    triggerSeekStep(true, repeatCount);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    View target;
                    if (ui.landscapeEpisodesContainer != null
                            && ui.landscapeEpisodesContainer.getVisibility() == View.VISIBLE
                            && ui.episodesHorizontalRecyclerView != null) {
                        target = ui.episodesHorizontalRecyclerView;
                    } else if (ui.timeBar != null) {
                        target = ui.timeBar;
                    } else {
                        target = ui.skipForwardButton;
                    }
                    showControllerAndFocus(target);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    View target = (ui.btnPlayerPlayPause != null && ui.btnPlayerPlayPause.getVisibility() == View.VISIBLE)
                            ? ui.btnPlayerPlayPause
                            : ui.settingsButton;
                    showControllerAndFocus(target);
                }
                return true;

            default:
                return false;
        }
    }

    private boolean handleKeyWhenControllerVisible(@NonNull PlayerUIBinder ui, int keyCode, int action, int repeatCount) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN) {
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                EpisodesManager em = host.getEpisodesManager();
                if (em != null && em.isEpisodesMenuVisible()) {
                    em.hideEpisodesMenu();
                    if (ui.episodesMenuButton != null) {
                        ui.episodesMenuButton.requestFocus();
                    }
                    return true;
                }
                ui.playerView.hideController();
                return true;
            }
            return true;
        }

        if (!isDpadOrSelectKey(keyCode)) {
            return false;
        }

        // Продлеваем таймер авто-скрытия контроллера при любой активности пульта
        if (action == KeyEvent.ACTION_DOWN) {
            wakeControllerTemporarily();

            View currentFocus = activity.getCurrentFocus();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                    && repeatCount == 0
                    && currentFocus != null
                    && (currentFocus == ui.ibClosePlayer || currentFocus == ui.settingsButton)) {
                PlayerRelatedTitlesController relatedCtrl = host.getRelatedTitlesController();
                RelatedTitlesManager rtm = relatedCtrl != null ? relatedCtrl.getRelatedTitlesManager() : null;
                if (rtm != null && !rtm.isRelatedTitlesVisible()) {
                    ui.playerView.hideController();
                    rtm.showRelatedTitles();
                    return true;
                }
            }

            boolean focusInsideController = currentFocus != null && isDescendantOf(currentFocus, ui.controllerView);
            if (!focusInsideController) {
                View target = (ui.btnPlayerPlayPause != null && ui.btnPlayerPlayPause.getVisibility() == View.VISIBLE)
                        ? ui.btnPlayerPlayPause
                        : ui.timeBar;
                if (target != null) {
                    target.requestFocus();
                }
                return true;
            }
        }

        return false;
    }

    private static boolean isDpadOrSelectKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private static boolean isDescendantOf(@NonNull View view, @Nullable View container) {
        if (container == null) return false;
        View current = view;
        while (current != null) {
            if (current == container) {
                return true;
            }
            if (current.getParent() instanceof View) {
                current = (View) current.getParent();
            } else {
                break;
            }
        }
        return false;
    }

    private void triggerSeekStep(boolean isForward, int repeatCount) {
        long now = SystemClock.uptimeMillis();
        if (repeatCount > 0 && (now - lastRemoteSeekUptimeMs) < HOLD_SEEK_REPEAT_INTERVAL_MS) {
            return;
        }
        lastRemoteSeekUptimeMs = now;

        GesturesManager gm = host.getGesturesManager();
        if (gm != null) {
            gm.triggerSkipFromRemote(isForward);
        }
    }

    private void togglePlayPause() {
        Player p = host.getPlayer();
        if (p == null) return;
        if (p.getPlaybackState() == Player.STATE_ENDED) {
            p.seekTo(0);
            p.play();
        } else if (p.isPlaying() || p.getPlayWhenReady()) {
            p.pause();
        } else {
            p.play();
        }
        syncPlayPauseUi();
    }

    private void syncPlayPauseUi() {
        PlayerControlsOverlayManager overlayManager = host.getControlsOverlayManager();
        if (overlayManager != null) {
            overlayManager.updatePlayPauseAndLoadingState(true);
        }
    }

    private void wakeControllerTemporarily() {
        PlayerUIBinder ui = host.getUiBinder();
        if (ui != null && ui.playerView != null && host.isControllerAutoHideEnabled()) {
            ui.playerView.showController();
        }
    }

    private void showControllerAndFocus(@Nullable View target) {
        PlayerUIBinder ui = host.getUiBinder();
        if (ui == null || ui.playerView == null) return;
        PlayerView pv = ui.playerView;
        pv.showController();
        if (target != null) {
            pv.post(() -> {
                if (!isDestroyed) {
                    target.requestFocus();
                }
            });
        }
    }

    public void cleanup() {
        isDestroyed = true;
    }
}
