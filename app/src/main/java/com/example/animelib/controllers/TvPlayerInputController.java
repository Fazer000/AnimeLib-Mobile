package com.example.animelib.controllers;

import android.app.Activity;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.content.ContextCompat;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.R;
import com.example.animelib.managers.EpisodesManager;
import com.example.animelib.managers.GesturesManager;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.managers.RelatedTitlesManager;
import com.example.animelib.util.TvFocusHelper;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Контроллер D-Pad и мультимедийного пульта для VideoPlayerActivity (только в TV-режиме).
 * Использует детерминированную 2D-маршрутизацию по строкам контроллера, чтобы фокус не прыгал
 * на скрытые/отключённые элементы. Не влияет на мобильное сенсорное управление.
 */
@OptIn(markerClass = UnstableApi.class)
public class TvPlayerInputController {

    public interface TvPlayerHost {
        @Nullable Player getPlayer();
        @Nullable PlayerUIBinder getUiBinder();
        @Nullable PlayerControlsOverlayManager getControlsOverlayManager();
        @Nullable PlayerPanelsController getPanelsController();
        @Nullable PlayersManager getPlayersManager();
        @Nullable PlayerRelatedTitlesController getRelatedTitlesController();
        @Nullable PlayerNextEpisodeController getNextEpisodeController();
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

    @Nullable
    private View lastRow0Focus;
    @Nullable
    private View lastRow2Focus;
    private int activeConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;
    private int activePanelConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;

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
            if (timeBarContainer != null) {
                float density = activity.getResources().getDisplayMetrics().density;
                int padH = Math.round(6f * density);
                int padV = Math.round(2f * density);
                timeBarContainer.setPadding(padH, padV, padH, padV);
                if (timeBarContainer instanceof ViewGroup) {
                    ((ViewGroup) timeBarContainer).setClipChildren(false);
                    ((ViewGroup) timeBarContainer).setClipToPadding(false);
                }
            }
            ui.timeBar.setOnFocusChangeListener((v, hasFocus) -> {
                v.animate().cancel();
                v.animate()
                        .scaleY(hasFocus ? 1.18f : 1.0f)
                        .setDuration(120L)
                        .start();
                if (timeBarContainer != null) {
                    if (hasFocus) {
                        timeBarContainer.setBackgroundResource(R.drawable.bg_tv_timebar_focus);
                        timeBarContainer.setSelected(true);
                    } else {
                        timeBarContainer.setSelected(false);
                        timeBarContainer.setBackground(null);
                    }
                }
            });
        }

        if (ui.episodesHorizontalRecyclerView != null) {
            ui.episodesHorizontalRecyclerView.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            ui.episodesHorizontalRecyclerView.setFocusable(false);
        }

        tvUiConfigured = true;
    }

    private void applyCircleFocusStyle(@Nullable View view) {
        if (view == null) return;
        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setBackgroundResource(R.drawable.bg_tv_player_focus_circle);
        view.setForeground(null);
        TvFocusHelper.ensureUnclippedParents(view);
        view.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                TvFocusHelper.ensureUnclippedParents(v);
            }
            float targetScale = hasFocus ? 1.04f : 1.0f;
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
        TvFocusHelper.ensureUnclippedParents(view);
        view.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                TvFocusHelper.ensureUnclippedParents(v);
            }
            float targetScale = hasFocus ? 1.02f : 1.0f;
            v.animate().cancel();
            v.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(120L)
                    .start();
        });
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

        // Пока идёт начальная загрузка — не перехватываем
        if (ui.loadingOverlay != null && ui.loadingOverlay.getVisibility() == View.VISIBLE) {
            return false;
        }

        // 0. Оверлей следующей серии (BACK отменяет, D-Pad остаётся внутри оверлея)
        PlayerNextEpisodeController nextEpisodeCtrl = host.getNextEpisodeController();
        if (nextEpisodeCtrl != null && nextEpisodeCtrl.isOverlayVisible()) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (action == KeyEvent.ACTION_UP) {
                    nextEpisodeCtrl.cancelNextEpisode();
                    ensureControllerFocus();
                }
                return true;
            }
            if (isDpadOrSelectKey(keyCode) && action == KeyEvent.ACTION_DOWN) {
                nextEpisodeCtrl.ensureOverlayFocus();
            }
            return false;
        }

        // 0.1. Активный нумпад поиска серии
        EpisodesManager episodesManager = host.getEpisodesManager();
        if (episodesManager != null && episodesManager.isLandscapeSearchActive()) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (action == KeyEvent.ACTION_UP) {
                    episodesManager.closeLandscapeSearch(false);
                }
                return true;
            }
            return false;
        }

        // 1. Открытые боковые панели или оверлей связанных тайтлов
        if (handleSidePanelsAndOverlays(keyCode, action)) {
            return true;
        }
        if (isAnySidePanelOrOverlayOpen()) {
            syncPlayerAreaFocusBlocked(ui, true);
            return handleKeyInsideActivePanelOrOverlay(ui, keyCode, action);
        }
        syncPlayerAreaFocusBlocked(ui, false);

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

    private void syncPlayerAreaFocusBlocked(@NonNull PlayerUIBinder ui, boolean blocked) {
        if (ui.menuOverlay != null) {
            ui.menuOverlay.setFocusable(false);
            ui.menuOverlay.setFocusableInTouchMode(false);
        }
        if (ui.relatedTitlesDimOverlay != null) {
            ui.relatedTitlesDimOverlay.setFocusable(false);
            ui.relatedTitlesDimOverlay.setFocusableInTouchMode(false);
        }
        int descendantMode = blocked ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS;
        if (ui.mainVideoLayout instanceof ViewGroup) {
            ((ViewGroup) ui.mainVideoLayout).setDescendantFocusability(descendantMode);
            if (blocked) {
                ui.mainVideoLayout.clearFocus();
            }
        }
        if (ui.playerContainer != null) {
            ui.playerContainer.setDescendantFocusability(descendantMode);
            if (blocked) {
                ui.playerContainer.clearFocus();
            }
        }
        if (ui.playerView != null) {
            ui.playerView.setFocusable(!blocked);
            ui.playerView.setDescendantFocusability(descendantMode);
            if (blocked) {
                ui.playerView.clearFocus();
                ui.playerView.hideController();
            }
        }
    }

    @Nullable
    private View getActivePanelOrOverlayContainer(@NonNull PlayerUIBinder ui) {
        PlayerPanelsController panels = host.getPanelsController();
        if (panels != null && panels.isMenuPanelOpen()) {
            return ui.slidingMenuPanel;
        }
        if (panels != null && panels.isCommentsPanelOpen()) {
            return ui.commentsPanel;
        }
        PlayerRelatedTitlesController relatedCtrl = host.getRelatedTitlesController();
        RelatedTitlesManager rtm = relatedCtrl != null ? relatedCtrl.getRelatedTitlesManager() : null;
        if (rtm != null && rtm.isRelatedTitlesVisible()) {
            return ui.relatedTitlesOverlay;
        }
        return null;
    }

    private void focusActivePanelOrOverlay(@NonNull PlayerUIBinder ui, @NonNull View activeContainer) {
        if (activeContainer == ui.slidingMenuPanel) {
            PlayersManager pm = host.getPlayersManager();
            if (pm != null) {
                pm.requestTvPanelFocus();
            } else {
                TvFocusHelper.requestInitialFocus(activeContainer, R.id.tabLayout, R.id.closeMenuButton);
            }
        } else if (activeContainer == ui.commentsPanel) {
            TvFocusHelper.requestInitialFocus(
                    activeContainer,
                    R.id.commentsRecyclerView,
                    R.id.btnSortComments,
                    R.id.btnCommentSettings,
                    R.id.closeCommentsButton
            );
        } else if (activeContainer == ui.relatedTitlesOverlay) {
            TvFocusHelper.requestInitialFocus(
                    activeContainer,
                    R.id.relatedTitlesRecyclerView,
                    R.id.btnRelatedChronologyMap
            );
        }
    }

    private boolean handleKeyInsideActivePanelOrOverlay(@NonNull PlayerUIBinder ui, int keyCode, int action) {
        if (!isDpadOrSelectKey(keyCode)) {
            return false;
        }

        if (action == KeyEvent.ACTION_UP) {
            if (activePanelConsumedDpadKeyCode == keyCode) {
                activePanelConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;
                return true;
            }
            return false;
        }

        if (action != KeyEvent.ACTION_DOWN) {
            return false;
        }

        View activeContainer = getActivePanelOrOverlayContainer(ui);
        if (activeContainer == null) {
            activePanelConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;
            return false;
        }

        View currentFocus = activity.getCurrentFocus();
        if (currentFocus == null || !isDescendantOf(currentFocus, activeContainer)) {
            focusActivePanelOrOverlay(ui, activeContainer);
            activePanelConsumedDpadKeyCode = keyCode;
            return true;
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            activePanelConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;
            return false;
        }

        if (currentFocus instanceof EditText
                && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            activePanelConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;
            return false;
        }

        if (activeContainer == ui.slidingMenuPanel && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            View filterBar = ui.slidingMenuPanel.findViewById(R.id.voiceoverFilterBar);
            if (filterBar != null && isDescendantOf(currentFocus, filterBar)) {
                PlayersManager pm = host.getPlayersManager();
                if (pm != null && pm.focusActiveTabVoiceoverList()) {
                    activePanelConsumedDpadKeyCode = keyCode;
                    return true;
                }
            }
        }

        int direction = keyCodeToFocusDirection(keyCode);
        if (direction != 0) {
            View next = currentFocus.focusSearch(direction);
            if (next != null && next != activeContainer && isDescendantOf(next, activeContainer)) {
                if (next.requestFocus()) {
                    activePanelConsumedDpadKeyCode = keyCode;
                    return true;
                }
            }
            if (resolvePanelFallbackFocus(ui, activeContainer, currentFocus, keyCode)) {
                activePanelConsumedDpadKeyCode = keyCode;
                return true;
            }
        }

        // Не выпускаем фокус за пределы активной панели/оверлея на контролы плеера
        activePanelConsumedDpadKeyCode = keyCode;
        return true;
    }

    private boolean resolvePanelFallbackFocus(@NonNull PlayerUIBinder ui,
                                              @NonNull View activeContainer,
                                              @NonNull View currentFocus,
                                              int keyCode) {
        if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN) {
            return false;
        }

        if (activeContainer == ui.slidingMenuPanel) {
            View tabLayout = activeContainer.findViewById(R.id.tabLayout);
            View filterBar = activeContainer.findViewById(R.id.voiceoverFilterBar);
            View playersContainer = activeContainer.findViewById(R.id.playersContainer);

            boolean inHeader = currentFocus.getId() == R.id.closeMenuButton
                    || currentFocus.getId() == R.id.btnDownloadFromMenu;
            boolean inTabs = tabLayout != null && isDescendantOf(currentFocus, tabLayout);
            boolean inFilter = filterBar != null && isDescendantOf(currentFocus, filterBar);
            boolean inContent = playersContainer != null && isDescendantOf(currentFocus, playersContainer);

            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (inHeader) {
                    return focusSelectedTab(tabLayout)
                            || focusFirstNavigable(activeContainer, R.id.btnSortVoiceovers, R.id.btnClearVoiceoversSearch, R.id.etSearchVoiceovers)
                            || focusVoiceoverList();
                }
                if (inTabs) {
                    return focusFirstNavigable(activeContainer, R.id.btnSortVoiceovers, R.id.btnClearVoiceoversSearch, R.id.etSearchVoiceovers)
                            || focusVoiceoverList();
                }
            } else {
                if (inContent) {
                    return focusFirstNavigable(activeContainer, R.id.btnSortVoiceovers, R.id.btnClearVoiceoversSearch, R.id.etSearchVoiceovers)
                            || focusSelectedTab(tabLayout)
                            || focusFirstNavigable(activeContainer, R.id.closeMenuButton, R.id.btnDownloadFromMenu);
                }
                if (inFilter) {
                    return focusSelectedTab(tabLayout)
                            || focusFirstNavigable(activeContainer, R.id.closeMenuButton, R.id.btnDownloadFromMenu);
                }
                if (inTabs) {
                    return focusFirstNavigable(activeContainer, R.id.closeMenuButton, R.id.btnDownloadFromMenu);
                }
            }
        } else if (activeContainer == ui.commentsPanel) {
            View commentsContainer = activeContainer.findViewById(R.id.commentsContainer);
            View commentInputContainer = activeContainer.findViewById(R.id.commentInputContainer);

            boolean inHeader = currentFocus.getId() == R.id.btnSortComments
                    || currentFocus.getId() == R.id.btnCommentSettings
                    || currentFocus.getId() == R.id.btnCommentRules
                    || currentFocus.getId() == R.id.closeCommentsButton;
            boolean inBody = commentsContainer != null && isDescendantOf(currentFocus, commentsContainer);
            boolean inInput = commentInputContainer != null && isDescendantOf(currentFocus, commentInputContainer);

            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (inHeader) {
                    return focusCommentsBody(activeContainer)
                            || focusCommentsInput(activeContainer);
                }
                if (inBody) {
                    return focusCommentsInput(activeContainer);
                }
            } else {
                if (inInput) {
                    return focusCommentsBody(activeContainer)
                            || focusFirstNavigable(activeContainer, R.id.btnSortComments, R.id.btnCommentSettings, R.id.btnCommentRules, R.id.closeCommentsButton);
                }
                if (inBody) {
                    return focusFirstNavigable(activeContainer, R.id.btnSortComments, R.id.btnCommentSettings, R.id.btnCommentRules, R.id.closeCommentsButton);
                }
            }
        }

        return false;
    }

    private boolean focusVoiceoverList() {
        PlayersManager pm = host.getPlayersManager();
        return pm != null && pm.focusActiveTabVoiceoverList();
    }

    private static boolean focusSelectedTab(@Nullable View tabLayoutView) {
        if (!(tabLayoutView instanceof TabLayout) || tabLayoutView.getVisibility() != View.VISIBLE) {
            return false;
        }
        TabLayout tabLayout = (TabLayout) tabLayoutView;
        int count = tabLayout.getTabCount();
        if (count <= 0) {
            return false;
        }
        int selected = tabLayout.getSelectedTabPosition();
        if (selected >= 0 && selected < count) {
            TabLayout.Tab tab = tabLayout.getTabAt(selected);
            if (tab != null && isNavigable(tab.view) && tab.view.requestFocus()) {
                return true;
            }
        }
        for (int i = 0; i < count; i++) {
            TabLayout.Tab tab = tabLayout.getTabAt(i);
            if (tab != null && isNavigable(tab.view) && tab.view.requestFocus()) {
                return true;
            }
        }
        return false;
    }

    private static boolean focusCommentsBody(@NonNull View commentsPanel) {
        View loadingOverlay = commentsPanel.findViewById(R.id.commentsLoadingOverlay);
        boolean isLoading = loadingOverlay != null && loadingOverlay.getVisibility() == View.VISIBLE;
        if (!isLoading) {
            RecyclerView rv = commentsPanel.findViewById(R.id.commentsRecyclerView);
            if (rv != null && rv.getVisibility() == View.VISIBLE && rv.getChildCount() > 0) {
                View firstChild = rv.getChildAt(0);
                if (firstChild != null && firstChild.requestFocus()) {
                    return true;
                }
                if (rv.requestFocus()) {
                    return true;
                }
            }
        }
        return focusFirstNavigable(commentsPanel, R.id.btnRetryComments, R.id.btnLandscapeEnableComments);
    }

    private static boolean focusCommentsInput(@NonNull View commentsPanel) {
        View inputContainer = commentsPanel.findViewById(R.id.commentInputContainer);
        if (inputContainer == null || inputContainer.getVisibility() != View.VISIBLE) {
            return false;
        }
        return focusFirstNavigable(
                inputContainer,
                R.id.commentInputField,
                R.id.btnFormatBold,
                R.id.btnSendComment,
                R.id.btnCancelReply
        );
    }

    private static boolean focusFirstNavigable(@NonNull View root, int... ids) {
        for (int id : ids) {
            View candidate = root.findViewById(id);
            if (isNavigable(candidate) && candidate.requestFocus()) {
                return true;
            }
        }
        return false;
    }

    private static int keyCodeToFocusDirection(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                return View.FOCUS_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return View.FOCUS_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return View.FOCUS_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return View.FOCUS_RIGHT;
            default:
                return 0;
        }
    }

    public void ensureControllerFocus() {
        if (isDestroyed || host.isInPipMode() || host.isScreenLocked()) return;
        PlayerUIBinder ui = host.getUiBinder();
        PlayerControlsOverlayManager overlayManager = host.getControlsOverlayManager();
        if (ui == null || overlayManager == null || !overlayManager.isControllerVisible()) return;
        if (isAnySidePanelOrOverlayOpen()) return;
        EpisodesManager em = host.getEpisodesManager();
        if (em != null && em.isLandscapeSearchActive()) return;
        PlayerNextEpisodeController nec = host.getNextEpisodeController();
        if (nec != null && nec.isOverlayVisible()) return;

        View currentFocus = activity.getCurrentFocus();
        if (currentFocus != null && isDescendantOf(currentFocus, ui.controllerView)) {
            return;
        }
        View target = pickFallbackControllerTarget(ui);
        if (target != null && ui.playerView != null) {
            ui.playerView.post(() -> {
                if (!isDestroyed) {
                    target.requestFocus();
                }
            });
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
                    syncPlayerAreaFocusBlocked(ui, false);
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
                    syncPlayerAreaFocusBlocked(ui, false);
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
                    syncPlayerAreaFocusBlocked(ui, false);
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
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    EpisodesManager em = host.getEpisodesManager();
                    if (em != null) {
                        em.navigateToNextEpisode();
                    }
                }
                return true;

            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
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
                    showControllerAndFocus(pickFallbackControllerTarget(ui));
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
                    if (isEpisodesCarouselOpen(ui) && ui.episodesHorizontalRecyclerView != null) {
                        target = ui.episodesHorizontalRecyclerView;
                    } else if (isNavigable(ui.timeBar)) {
                        target = ui.timeBar;
                    } else {
                        target = pickFallbackControllerTarget(ui);
                    }
                    showControllerAndFocus(target);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    showControllerAndFocus(pickFallbackControllerTarget(ui));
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
                    if (isNavigable(ui.episodesMenuButton)) {
                        ui.episodesMenuButton.requestFocus();
                    } else {
                        View fallback = pickFallbackControllerTarget(ui);
                        if (fallback != null) fallback.requestFocus();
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

        if (action == KeyEvent.ACTION_UP) {
            if (activeConsumedDpadKeyCode == keyCode) {
                activeConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;
                return true;
            }
            return false;
        }

        if (action != KeyEvent.ACTION_DOWN) {
            return false;
        }

        wakeControllerTemporarily();

        View currentFocus = activity.getCurrentFocus();
        boolean focusInsideController = currentFocus != null && isDescendantOf(currentFocus, ui.controllerView);
        if (!focusInsideController) {
            View target = pickFallbackControllerTarget(ui);
            if (target != null) {
                target.requestFocus();
            }
            activeConsumedDpadKeyCode = keyCode;
            return true;
        }

        // OK / Enter на таймбаре — сразу Play/Pause
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (currentFocus == ui.timeBar) {
                if (repeatCount == 0) {
                    togglePlayPause();
                }
                activeConsumedDpadKeyCode = keyCode;
                return true;
            }
            activeConsumedDpadKeyCode = KeyEvent.KEYCODE_UNKNOWN;
            return false;
        }

        // Детерминированная навигация по 5 логическим строкам контроллера
        boolean handled = routeControllerDpad(ui, currentFocus, keyCode, repeatCount);
        activeConsumedDpadKeyCode = handled ? keyCode : KeyEvent.KEYCODE_UNKNOWN;
        return handled;
    }

    private boolean routeControllerDpad(@NonNull PlayerUIBinder ui,
                                        @NonNull View currentFocus,
                                        int keyCode,
                                        int repeatCount) {
        List<View> row0 = buildRow0(ui);
        List<View> row1 = buildRow1(ui);
        List<View> row2 = buildRow2(ui);

        int idx0 = row0.indexOf(currentFocus);
        if (idx0 >= 0) {
            lastRow0Focus = currentFocus;
            return handleRow0Dpad(ui, row0, idx0, row1, row2, keyCode, repeatCount);
        }

        int idx1 = row1.indexOf(currentFocus);
        if (idx1 >= 0) {
            return handleRow1Dpad(ui, row1, idx1, row0, row2, keyCode);
        }

        int idx2 = row2.indexOf(currentFocus);
        if (idx2 >= 0) {
            lastRow2Focus = currentFocus;
            return handleRow2Dpad(ui, row2, idx2, row0, row1, keyCode);
        }

        if (currentFocus == ui.timeBar) {
            return handleTimeBarDpad(ui, row0, row1, row2, keyCode);
        }

        if (isEpisodesCarouselOpen(ui)) {
            if (ui.episodesHorizontalRecyclerView != null
                    && isDescendantOf(currentFocus, ui.episodesHorizontalRecyclerView)) {
                return handleEpisodesRecyclerDpad(ui, currentFocus, keyCode);
            }
            if (currentFocus == ui.btnLandscapeEpisodeSearch || currentFocus == ui.etLandscapeEpisodeNumber) {
                return handleEpisodeSearchDpad(ui, keyCode);
            }
        }

        return false;
    }

    private boolean handleRow0Dpad(@NonNull PlayerUIBinder ui,
                                   @NonNull List<View> row0,
                                   int idx0,
                                   @NonNull List<View> row1,
                                   @NonNull List<View> row2,
                                   int keyCode,
                                   int repeatCount) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (idx0 > 0) {
                    focusViewAndTrack(ui, row0.get(idx0 - 1));
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (idx0 < row0.size() - 1) {
                    focusViewAndTrack(ui, row0.get(idx0 + 1));
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                if (repeatCount == 0) {
                    PlayerRelatedTitlesController relatedCtrl = host.getRelatedTitlesController();
                    RelatedTitlesManager rtm = relatedCtrl != null ? relatedCtrl.getRelatedTitlesManager() : null;
                    if (rtm != null && !rtm.isRelatedTitlesVisible()) {
                        ui.playerView.hideController();
                        rtm.showRelatedTitles();
                    }
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                View current = row0.get(idx0);
                View target = null;
                if (current == ui.ibClosePlayer && isNavigable(ui.prevEpisodeButton)) {
                    target = ui.prevEpisodeButton;
                } else if (isNavigable(ui.btnPlayerPlayPause)) {
                    target = ui.btnPlayerPlayPause;
                } else if (!row1.isEmpty()) {
                    target = row1.get(0);
                } else {
                    target = pickRow2Target(ui, row2, current == ui.ibClosePlayer ? 0f : 1f);
                    if (target == null && isNavigable(ui.timeBar)) {
                        target = ui.timeBar;
                    }
                }
                focusViewAndTrack(ui, target);
                return true;

            default:
                return false;
        }
    }

    private boolean handleRow1Dpad(@NonNull PlayerUIBinder ui,
                                   @NonNull List<View> row1,
                                   int idx1,
                                   @NonNull List<View> row0,
                                   @NonNull List<View> row2,
                                   int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (idx1 > 0) {
                    focusViewAndTrack(ui, row1.get(idx1 - 1));
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (idx1 < row1.size() - 1) {
                    focusViewAndTrack(ui, row1.get(idx1 + 1));
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                View current = row1.get(idx1);
                View targetUp = null;
                if (current == ui.prevEpisodeButton && isNavigable(ui.ibClosePlayer)) {
                    targetUp = ui.ibClosePlayer;
                } else if (current == ui.nextEpisodeButton) {
                    targetUp = isNavigable(ui.settingsButton)
                            ? ui.settingsButton
                            : firstIn(row0);
                } else if (isNavigable(lastRow0Focus) && row0.contains(lastRow0Focus)) {
                    targetUp = lastRow0Focus;
                } else {
                    targetUp = isNavigable(ui.settingsButton) ? ui.settingsButton : firstIn(row0);
                }
                focusViewAndTrack(ui, targetUp);
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                View cur = row1.get(idx1);
                View targetDown;
                if (isNavigable(lastRow2Focus) && row2.contains(lastRow2Focus)) {
                    targetDown = lastRow2Focus;
                } else {
                    float bias = (cur == ui.prevEpisodeButton) ? 0f
                            : (cur == ui.nextEpisodeButton ? 1f : 0.5f);
                    targetDown = pickRow2Target(ui, row2, bias);
                }
                if (targetDown == null && isNavigable(ui.timeBar)) {
                    targetDown = ui.timeBar;
                }
                focusViewAndTrack(ui, targetDown);
                return true;

            default:
                return false;
        }
    }

    private boolean handleRow2Dpad(@NonNull PlayerUIBinder ui,
                                   @NonNull List<View> row2,
                                   int idx2,
                                   @NonNull List<View> row0,
                                   @NonNull List<View> row1,
                                   int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (idx2 > 0) {
                    focusViewAndTrack(ui, row2.get(idx2 - 1));
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (idx2 < row2.size() - 1) {
                    focusViewAndTrack(ui, row2.get(idx2 + 1));
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                View targetUp;
                if (isNavigable(ui.btnPlayerPlayPause)) {
                    targetUp = ui.btnPlayerPlayPause;
                } else if (!row1.isEmpty()) {
                    boolean rightSide = row2.size() > 1 && idx2 >= row2.size() / 2;
                    targetUp = rightSide ? row1.get(row1.size() - 1) : row1.get(0);
                } else if (isNavigable(lastRow0Focus) && row0.contains(lastRow0Focus)) {
                    targetUp = lastRow0Focus;
                } else {
                    targetUp = firstIn(row0);
                }
                focusViewAndTrack(ui, targetUp);
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (isNavigable(ui.timeBar)) {
                    focusViewAndTrack(ui, ui.timeBar);
                } else if (isEpisodesCarouselOpen(ui)) {
                    focusEpisodesRow(ui, false);
                }
                return true;

            default:
                return false;
        }
    }

    private boolean handleTimeBarDpad(@NonNull PlayerUIBinder ui,
                                      @NonNull List<View> row0,
                                      @NonNull List<View> row1,
                                      @NonNull List<View> row2,
                                      int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                // Пусть DefaultTimeBar сам перематывает видео по шагам
                return false;

            case KeyEvent.KEYCODE_DPAD_UP:
                View targetUp = null;
                if (isNavigable(lastRow2Focus) && row2.contains(lastRow2Focus)) {
                    targetUp = lastRow2Focus;
                } else if (!row2.isEmpty()) {
                    targetUp = row2.get(row2.size() - 1);
                } else if (isNavigable(ui.btnPlayerPlayPause)) {
                    targetUp = ui.btnPlayerPlayPause;
                } else if (!row1.isEmpty()) {
                    targetUp = row1.get(0);
                } else {
                    targetUp = firstIn(row0);
                }
                focusViewAndTrack(ui, targetUp);
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (isEpisodesCarouselOpen(ui)) {
                    focusEpisodesRow(ui, false);
                }
                return true;

            default:
                return false;
        }
    }

    private boolean handleEpisodesRecyclerDpad(@NonNull PlayerUIBinder ui,
                                               @NonNull View currentFocus,
                                               int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (isNavigable(ui.timeBar)) {
                    focusViewAndTrack(ui, ui.timeBar);
                } else {
                    focusViewAndTrack(ui, pickFallbackControllerTarget(ui));
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;

            case KeyEvent.KEYCODE_DPAD_LEFT: {
                RecyclerView rv = ui.episodesHorizontalRecyclerView;
                if (rv == null) return true;
                View itemView = rv.findContainingItemView(currentFocus);
                int pos = itemView != null ? rv.getChildAdapterPosition(itemView) : RecyclerView.NO_POSITION;
                if (pos == 0) {
                    return true;
                }
                return false;
            }

            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                RecyclerView rv = ui.episodesHorizontalRecyclerView;
                if (rv == null) return true;
                RecyclerView.Adapter<?> adapter = rv.getAdapter();
                View itemView = rv.findContainingItemView(currentFocus);
                int pos = itemView != null ? rv.getChildAdapterPosition(itemView) : RecyclerView.NO_POSITION;
                int count = adapter != null ? adapter.getItemCount() : 0;
                if (count > 0 && pos >= count - 1) {
                    View searchBtn = getVisibleSearchButton(ui);
                    if (isNavigable(searchBtn)) {
                        searchBtn.requestFocus();
                    }
                    return true;
                }
                return false;
            }

            default:
                return false;
        }
    }

    private boolean handleEpisodeSearchDpad(@NonNull PlayerUIBinder ui, int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (isNavigable(ui.timeBar)) {
                    focusViewAndTrack(ui, ui.timeBar);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_LEFT:
                focusEpisodesRow(ui, true);
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;

            default:
                return false;
        }
    }

    private void focusEpisodesRow(@NonNull PlayerUIBinder ui, boolean preferLastVisible) {
        RecyclerView rv = ui.episodesHorizontalRecyclerView;
        if (rv != null && rv.getChildCount() > 0) {
            if (preferLastVisible) {
                View lastChild = rv.getChildAt(rv.getChildCount() - 1);
                if (lastChild != null && lastChild.requestFocus()) {
                    return;
                }
            }
            if (rv.requestFocus()) {
                return;
            }
        }
        View searchBtn = getVisibleSearchButton(ui);
        if (isNavigable(searchBtn)) {
            searchBtn.requestFocus();
        }
    }

    @Nullable
    private View getVisibleSearchButton(@NonNull PlayerUIBinder ui) {
        if (isNavigable(ui.btnLandscapeEpisodeSearch)) {
            return ui.btnLandscapeEpisodeSearch;
        }
        if (isNavigable(ui.etLandscapeEpisodeNumber)) {
            return ui.etLandscapeEpisodeNumber;
        }
        return null;
    }

    private boolean isEpisodesCarouselOpen(@NonNull PlayerUIBinder ui) {
        EpisodesManager em = host.getEpisodesManager();
        if (em != null && em.isEpisodesMenuVisible()) {
            return true;
        }
        return ui.landscapeEpisodesContainer != null
                && ui.landscapeEpisodesContainer.getVisibility() == View.VISIBLE;
    }

    @NonNull
    private List<View> buildRow0(@NonNull PlayerUIBinder ui) {
        List<View> row = new ArrayList<>(2);
        addIfNavigable(row, ui.ibClosePlayer);
        addIfNavigable(row, ui.settingsButton);
        return row;
    }

    @NonNull
    private List<View> buildRow1(@NonNull PlayerUIBinder ui) {
        List<View> row = new ArrayList<>(3);
        addIfNavigable(row, ui.prevEpisodeButton);
        addIfNavigable(row, ui.btnPlayerPlayPause);
        addIfNavigable(row, ui.nextEpisodeButton);
        return row;
    }

    @NonNull
    private List<View> buildRow2(@NonNull PlayerUIBinder ui) {
        List<View> row = new ArrayList<>(6);
        addIfNavigable(row, ui.skipSegmentButton);
        addIfNavigable(row, ui.skipForwardButton);
        addIfNavigable(row, ui.bookmarkButton);
        addIfNavigable(row, ui.commentsButton);
        addIfNavigable(row, ui.episodesMenuButton);
        addIfNavigable(row, ui.menuToggleButton);
        return row;
    }

    @Nullable
    private View pickRow2Target(@NonNull PlayerUIBinder ui, @NonNull List<View> row2, float bias) {
        if (row2.isEmpty()) return null;
        if (bias <= 0.1f) return row2.get(0);
        if (bias >= 0.9f) return row2.get(row2.size() - 1);
        if (isNavigable(ui.bookmarkButton)) return ui.bookmarkButton;
        if (isNavigable(ui.commentsButton)) return ui.commentsButton;
        if (isNavigable(ui.episodesMenuButton)) return ui.episodesMenuButton;
        return row2.get(row2.size() / 2);
    }

    @Nullable
    private View pickFallbackControllerTarget(@NonNull PlayerUIBinder ui) {
        if (isNavigable(ui.btnPlayerPlayPause)) return ui.btnPlayerPlayPause;
        if (isNavigable(ui.timeBar)) return ui.timeBar;
        List<View> row2 = buildRow2(ui);
        if (!row2.isEmpty()) return row2.get(0);
        List<View> row1 = buildRow1(ui);
        if (!row1.isEmpty()) return row1.get(0);
        List<View> row0 = buildRow0(ui);
        return !row0.isEmpty() ? row0.get(0) : null;
    }

    private void focusViewAndTrack(@NonNull PlayerUIBinder ui, @Nullable View target) {
        if (target == null) return;
        if (target == ui.ibClosePlayer || target == ui.settingsButton) {
            lastRow0Focus = target;
        } else if (target == ui.skipSegmentButton
                || target == ui.skipForwardButton
                || target == ui.bookmarkButton
                || target == ui.commentsButton
                || target == ui.episodesMenuButton
                || target == ui.menuToggleButton) {
            lastRow2Focus = target;
        }
        target.requestFocus();
    }

    private static void addIfNavigable(@NonNull List<View> list, @Nullable View view) {
        if (isNavigable(view)) {
            list.add(view);
        }
    }

    @Nullable
    private static View firstIn(@NonNull List<View> list) {
        return list.isEmpty() ? null : list.get(0);
    }

    private static boolean isNavigable(@Nullable View view) {
        return view != null
                && view.getVisibility() == View.VISIBLE
                && view.isEnabled()
                && view.isFocusable();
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
        lastRow0Focus = null;
        lastRow2Focus = null;
    }
}
