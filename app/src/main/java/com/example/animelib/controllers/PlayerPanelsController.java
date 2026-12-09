package com.example.animelib.controllers;

import android.app.Activity;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.OptIn;
import androidx.core.view.ViewCompat;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import com.example.animelib.managers.CommentsManager;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.ui.views.DraggableSidePanel;
import com.example.animelib.util.TvDeviceUtils;

@OptIn(markerClass = UnstableApi.class)
public class PlayerPanelsController {

    private final Activity activity;
    private final PanelsCallback callback;

    private DraggableSidePanel menuPanelContainer;
    private DraggableSidePanel commentsPanelContainer;
    private View slidingMenuPanel;
    private View commentsPanel;
    private View menuOverlay;
    private ViewGroup playerContainer;

    public interface PanelsCallback {
        ExoPlayer getPlayer();
        PlayerView getPlayerView();
        PlayersManager getPlayersManager();
        CommentsManager getCommentsManager();
        boolean isOfflineMode();
        boolean isPlayingDownloadedVideo();
        int getStatusBarHeight();
        void updateAmbientPlayerTransform(float scale, float translationX, float translationY, boolean isCropped, float availRight);
        void setAmbientTransitionAnimating(boolean animating);
        void onOutlineValuesChanged(float left, float top, float right, float bottom, float radiusPx);
    }

    public PlayerPanelsController(Activity activity, PanelsCallback callback) {
        this.activity = activity;
        this.callback = callback;
    }

    public void initViews(DraggableSidePanel menuPanelContainer,
                          DraggableSidePanel commentsPanelContainer,
                          View slidingMenuPanel,
                          View commentsPanel,
                          View menuOverlay,
                          ViewGroup playerContainer) {
        this.menuPanelContainer = menuPanelContainer;
        this.commentsPanelContainer = commentsPanelContainer;
        this.slidingMenuPanel = slidingMenuPanel;
        this.commentsPanel = commentsPanel;
        this.menuOverlay = menuOverlay;
        this.playerContainer = playerContainer;

        if (this.menuOverlay != null && TvDeviceUtils.isTv(activity)) {
            this.menuOverlay.setFocusable(false);
            this.menuOverlay.setFocusableInTouchMode(false);
        }

        setupDraggablePanels();
    }

    private void setPlayerFocusBlocked(boolean blocked) {
        if (!TvDeviceUtils.isTv(activity)) return;
        if (menuOverlay != null) {
            menuOverlay.setFocusable(false);
            menuOverlay.setFocusableInTouchMode(false);
        }
        if (playerContainer != null) {
            playerContainer.setDescendantFocusability(
                    blocked ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
            if (blocked) {
                playerContainer.clearFocus();
            }
        }
        PlayerView pv = callback.getPlayerView();
        if (pv != null) {
            pv.setFocusable(!blocked);
            pv.setDescendantFocusability(
                    blocked ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
            if (blocked) {
                pv.clearFocus();
                pv.hideController();
            }
        }
    }

    public void openMenuPanel() {
        if (callback.isOfflineMode()) return;
        setPlayerFocusBlocked(true);
        PlayerView pv = callback.getPlayerView();
        if (pv != null) {
            pv.hideController();
        }
        if (slidingMenuPanel != null) {
            slidingMenuPanel.setVisibility(View.VISIBLE);
        }
        if (menuPanelContainer != null) {
            menuPanelContainer.openPanel();
        }
    }

    public void closeMenuPanel() {
        if (menuPanelContainer != null) {
            menuPanelContainer.closePanel();
        }
    }

    public void openCommentsPanel() {
        if (callback.isOfflineMode()) return;
        setPlayerFocusBlocked(true);
        PlayerView pv = callback.getPlayerView();
        if (pv != null) {
            pv.hideController();
        }
        if (commentsPanel != null) {
            commentsPanel.setVisibility(View.VISIBLE);
        }
        if (commentsPanelContainer != null) {
            commentsPanelContainer.openPanel();
        }
    }

    public void closeCommentsPanel() {
        if (commentsPanelContainer != null) {
            commentsPanelContainer.closePanel();
        }
    }

    public boolean isMenuPanelOpen() {
        return menuPanelContainer != null && menuPanelContainer.isOpen();
    }

    public boolean isCommentsPanelOpen() {
        return commentsPanelContainer != null && commentsPanelContainer.isOpen();
    }

    private void setupDraggablePanels() {
        if (menuPanelContainer != null) {
            menuPanelContainer.setOnPanelStateChangeListener(new DraggableSidePanel.OnPanelStateChangeListener() {
                @Override
                public void onPanelDragStart() {
                    setPlayerFocusBlocked(true);
                    if (slidingMenuPanel != null && slidingMenuPanel.getVisibility() != View.VISIBLE) {
                        slidingMenuPanel.setVisibility(View.VISIBLE);
                    }
                    callback.setAmbientTransitionAnimating(true);
                    PlayersManager pm = callback.getPlayersManager();
                    if (pm != null) {
                        pm.onPanelDragStart();
                    }
                }

                @Override
                public void onPanelOpened() {
                    setPlayerFocusBlocked(true);
                    callback.setAmbientTransitionAnimating(false);
                    applyPlayerSidePanelTransform(1f);
                    if (menuOverlay != null) {
                        menuOverlay.setVisibility(View.VISIBLE);
                        menuOverlay.setAlpha(1f);
                    }
                    PlayersManager pm = callback.getPlayersManager();
                    if (pm != null) {
                        pm.onPanelOpened();
                    }
                }

                @Override
                public void onPanelClosed() {
                    callback.setAmbientTransitionAnimating(false);
                    applyPlayerSidePanelTransform(0f);
                    if (slidingMenuPanel != null && TvDeviceUtils.isTv(activity)) {
                        slidingMenuPanel.clearFocus();
                    }
                    if (!isMenuPanelOpen() && !isCommentsPanelOpen()) {
                        setPlayerFocusBlocked(false);
                    }
                    if (menuOverlay != null) {
                        menuOverlay.setVisibility(View.GONE);
                        menuOverlay.setAlpha(0f);
                    }
                    PlayersManager pm = callback.getPlayersManager();
                    if (pm != null) {
                        pm.onPanelClosedByDrag();
                    }
                }

                @Override
                public void onPanelSliding(float slideOffset) {
                    applyPlayerSidePanelTransform(1f - slideOffset);
                    if (menuOverlay != null) {
                        if (slideOffset < 1f) {
                            if (menuOverlay.getVisibility() != View.VISIBLE) {
                                menuOverlay.setVisibility(View.VISIBLE);
                            }
                            menuOverlay.setAlpha(1f - slideOffset);
                        } else {
                            menuOverlay.setVisibility(View.GONE);
                            menuOverlay.setAlpha(0f);
                        }
                    }
                }

                @Override
                public boolean canClosePanel() {
                    if (callback.isOfflineMode()) {
                        return true;
                    }
                    PlayersManager pm = callback.getPlayersManager();
                    if (pm != null && pm.getCurrentPlayerData() == null) {
                        return false;
                    }
                    return true;
                }
            });
        }

        if (commentsPanelContainer != null) {
            commentsPanelContainer.setOnPanelStateChangeListener(new DraggableSidePanel.OnPanelStateChangeListener() {
                @Override
                public void onPanelDragStart() {
                    setPlayerFocusBlocked(true);
                    if (commentsPanel != null && commentsPanel.getVisibility() != View.VISIBLE) {
                        commentsPanel.setVisibility(View.VISIBLE);
                    }
                    callback.setAmbientTransitionAnimating(true);
                    CommentsManager cm = callback.getCommentsManager();
                    if (cm != null) {
                        cm.onPanelDragStart();
                    }
                }

                @Override
                public void onPanelOpened() {
                    setPlayerFocusBlocked(true);
                    callback.setAmbientTransitionAnimating(false);
                    applyPlayerSidePanelTransform(1f);
                    if (menuOverlay != null) {
                        menuOverlay.setVisibility(View.VISIBLE);
                        menuOverlay.setAlpha(1f);
                    }
                    CommentsManager cm = callback.getCommentsManager();
                    if (cm != null) {
                        cm.onPanelOpened();
                    }
                }

                @Override
                public void onPanelClosed() {
                    callback.setAmbientTransitionAnimating(false);
                    applyPlayerSidePanelTransform(0f);
                    if (commentsPanel != null && TvDeviceUtils.isTv(activity)) {
                        commentsPanel.clearFocus();
                    }
                    if (!isMenuPanelOpen() && !isCommentsPanelOpen()) {
                        setPlayerFocusBlocked(false);
                    }
                    if (menuOverlay != null) {
                        menuOverlay.setVisibility(View.GONE);
                        menuOverlay.setAlpha(0f);
                    }
                    CommentsManager cm = callback.getCommentsManager();
                    if (cm != null) {
                        cm.onPanelClosedByDrag();
                    }
                }

                @Override
                public void onPanelSliding(float slideOffset) {
                    applyPlayerSidePanelTransform(1f - slideOffset);
                    if (menuOverlay != null) {
                        if (slideOffset < 1f) {
                            if (menuOverlay.getVisibility() != View.VISIBLE) {
                                menuOverlay.setVisibility(View.VISIBLE);
                            }
                            menuOverlay.setAlpha(1f - slideOffset);
                        } else {
                            menuOverlay.setVisibility(View.GONE);
                            menuOverlay.setAlpha(0f);
                        }
                    }
                }
            });
        }
    }

    public void applyPlayerSidePanelTransform(float openProgress) {
        openProgress = Math.max(0f, Math.min(1f, openProgress));

        if (playerContainer == null) {
            return;
        }

        ExoPlayer player = callback.getPlayer();
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        View decorView = activity.getWindow().getDecorView();
        int screenW = (decorView != null && decorView.getWidth() > 0) ? decorView.getWidth() : dm.widthPixels;
        int screenH = (decorView != null && decorView.getHeight() > 0) ? decorView.getHeight() : dm.heightPixels;
        boolean isPortrait = (activity.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) || (screenH > screenW);
        ViewCompat.setElevation(playerContainer, isPortrait ? 10f : 0f);

        if (isPortrait) {
            playerContainer.setPivotX(0f);
            playerContainer.setPivotY(0f);
            playerContainer.setScaleX(1f);
            playerContainer.setScaleY(1f);
            playerContainer.setTranslationX(0f);
            playerContainer.setTranslationY(0f);
            callback.onOutlineValuesChanged(0f, 0f, 0f, 0f, 0f);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                playerContainer.invalidateOutline();
            }
            ViewGroup.LayoutParams lp = playerContainer.getLayoutParams();
            if (lp != null) {
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    mlp.leftMargin = 0;
                    mlp.topMargin = 0;
                    mlp.rightMargin = 0;
                    mlp.bottomMargin = 0;
                    if (mlp instanceof FrameLayout.LayoutParams) {
                        ((FrameLayout.LayoutParams) mlp).gravity = Gravity.TOP | Gravity.START;
                    } else if (mlp instanceof LinearLayout.LayoutParams) {
                        ((LinearLayout.LayoutParams) mlp).gravity = Gravity.TOP | Gravity.START;
                    }
                }
                int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
                int targetH = screenWidth * 9 / 16;
                if (lp.height != targetH || lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.height = targetH;
                    if (lp instanceof LinearLayout.LayoutParams) {
                        ((LinearLayout.LayoutParams) lp).weight = 0;
                    }
                    playerContainer.setLayoutParams(lp);
                }
            }
            callback.updateAmbientPlayerTransform(1f, 0f, 0f, true, -1f);
            return;
        }

        // Landscape mode
        boolean isMenuVisible = menuPanelContainer != null && menuPanelContainer.getVisibility() == View.VISIBLE;
        boolean isCommentsVisible = commentsPanelContainer != null && commentsPanelContainer.getVisibility() == View.VISIBLE;
        if (!isMenuVisible && !isCommentsVisible) {
            openProgress = 0f;
        }

        if (openProgress <= 0f) {
            playerContainer.setPivotX(0f);
            playerContainer.setPivotY(0f);
            playerContainer.setScaleX(1f);
            playerContainer.setScaleY(1f);
            playerContainer.setTranslationX(0f);
            playerContainer.setTranslationY(0f);
            callback.onOutlineValuesChanged(0f, 0f, 0f, 0f, 0f);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                playerContainer.invalidateOutline();
            }
            callback.updateAmbientPlayerTransform(1f, 0f, 0f, false, -1f);
            ViewGroup.LayoutParams rawLp = playerContainer.getLayoutParams();
            if (rawLp != null) {
                boolean needsLayout = rawLp.width != ViewGroup.LayoutParams.MATCH_PARENT
                        || rawLp.height != ViewGroup.LayoutParams.MATCH_PARENT;
                if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) rawLp;
                    if (mlp.leftMargin != 0 || mlp.topMargin != 0 || mlp.rightMargin != 0 || mlp.bottomMargin != 0) {
                        mlp.leftMargin = 0;
                        mlp.topMargin = 0;
                        mlp.rightMargin = 0;
                        mlp.bottomMargin = 0;
                        needsLayout = true;
                    }
                    if (mlp instanceof FrameLayout.LayoutParams) {
                        FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) mlp;
                        if (flp.gravity != (Gravity.TOP | Gravity.START)) {
                            flp.gravity = Gravity.TOP | Gravity.START;
                            needsLayout = true;
                        }
                    } else if (mlp instanceof LinearLayout.LayoutParams) {
                        LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) mlp;
                        if (llp.gravity != (Gravity.TOP | Gravity.START)) {
                            llp.gravity = Gravity.TOP | Gravity.START;
                            needsLayout = true;
                        }
                    }
                }
                if (needsLayout) {
                    rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    rawLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    if (rawLp instanceof LinearLayout.LayoutParams) {
                        ((LinearLayout.LayoutParams) rawLp).weight = 0;
                    }
                    playerContainer.setLayoutParams(rawLp);
                }
            }
            return;
        }

        int screenWidth = 0;
        int screenHeight = 0;
        View containerParent = (playerContainer.getParent() instanceof View)
                ? (View) playerContainer.getParent()
                : null;
        if (containerParent != null && containerParent.getWidth() > 0 && containerParent.getHeight() > 0) {
            screenWidth = containerParent.getWidth();
            screenHeight = containerParent.getHeight();
        } else if (decorView != null && decorView.getWidth() > 0 && decorView.getHeight() > 0) {
            screenWidth = decorView.getWidth();
            screenHeight = decorView.getHeight();
        } else {
            screenWidth = dm.widthPixels;
            screenHeight = dm.heightPixels;
        }

        if (screenWidth <= 0 || screenHeight <= 0) return;

        ViewGroup.LayoutParams rawLp = playerContainer.getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) rawLp;
            if (mlp.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                    mlp.height != ViewGroup.LayoutParams.MATCH_PARENT ||
                    mlp.leftMargin != 0 || mlp.topMargin != 0) {
                mlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                mlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                mlp.leftMargin = 0;
                mlp.topMargin = 0;
                if (mlp instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) mlp).gravity = Gravity.TOP | Gravity.START;
                } else if (mlp instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) mlp).gravity = Gravity.TOP | Gravity.START;
                }
                playerContainer.setLayoutParams(mlp);
            }
        } else if (rawLp != null) {
            if (rawLp.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                    rawLp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                rawLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                playerContainer.setLayoutParams(rawLp);
            }
        }

        float videoAspect = 16f / 9f;
        if (player != null) {
            VideoSize vs = player.getVideoSize();
            if (vs != null && vs.width > 0 && vs.height > 0) {
                float pixelRatio = vs.pixelWidthHeightRatio > 0f ? vs.pixelWidthHeightRatio : 1f;
                videoAspect = ((float) vs.width * pixelRatio) / (float) vs.height;
            }
        }

        PlayerView pv = callback.getPlayerView();
        int resizeMode = (pv != null) ? pv.getResizeMode() : AspectRatioFrameLayout.RESIZE_MODE_FIT;

        float density = activity.getResources().getDisplayMetrics().density;
        float panelWidthPx = 360f * density;
        float dragZoneWidthPx = 20f * density;

        DraggableSidePanel activePanel = null;
        if (commentsPanelContainer != null && commentsPanelContainer.getVisibility() == View.VISIBLE) {
            activePanel = commentsPanelContainer;
        } else if (menuPanelContainer != null && menuPanelContainer.getVisibility() == View.VISIBLE) {
            activePanel = menuPanelContainer;
        }

        if (activePanel != null) {
            float measuredPanelW = activePanel.getPanelWidth();
            if (measuredPanelW > 0f) {
                panelWidthPx = measuredPanelW;
            }
            float measuredDragW = activePanel.getDragZoneWidth();
            if (measuredDragW > 0f) {
                dragZoneWidthPx = measuredDragW;
            }
        }

        // Видимая карточка боковой панели начинается правее прозрачной dragZone (20dp: 8dp + 4dp pill + 8dp).
        // Чтобы отступы слева (от края экрана) и справа (до карточки панели) были строго равны,
        // центрируем видео в видимой области [0 .. screenWidth - visiblePanelWidthPx] с одинаковым
        // боковым отступом sideMarginPx = max(12dp, dragZoneWidthPx) (тогда и ползунок dragZone ровно по центру правого зазора).
        float visiblePanelWidthPx = Math.max(0f, panelWidthPx - dragZoneWidthPx);
        float vertMarginPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12f, activity.getResources().getDisplayMetrics());
        float sideMarginPx = Math.max(vertMarginPx, dragZoneWidthPx);

        float availW = Math.max(0f, screenWidth - visiblePanelWidthPx - (2f * sideMarginPx));
        float availH = Math.max(0f, screenHeight - (2f * vertMarginPx));

        // Реальный видимый прямоугольник видео внутри playerContainer с учётом текущего режима отображения
        // и порога деформации 1% (как в Media3 AspectRatioFrameLayout):
        float viewAspect = (float) screenWidth / (float) screenHeight;
        float aspectDeformation = (videoAspect / viewAspect) - 1f;
        float rawVideoW;
        float rawVideoH;
        switch (resizeMode) {
            case AspectRatioFrameLayout.RESIZE_MODE_FILL:
            case AspectRatioFrameLayout.RESIZE_MODE_ZOOM:
                rawVideoW = (float) screenWidth;
                rawVideoH = (float) screenHeight;
                break;
            case AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH:
                rawVideoW = (float) screenWidth;
                rawVideoH = (Math.abs(aspectDeformation) <= 0.01f)
                        ? (float) screenHeight
                        : (float) screenWidth / videoAspect;
                break;
            case AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT:
                rawVideoW = (Math.abs(aspectDeformation) <= 0.01f)
                        ? (float) screenWidth
                        : (float) screenHeight * videoAspect;
                rawVideoH = (float) screenHeight;
                break;
            case AspectRatioFrameLayout.RESIZE_MODE_FIT:
            default:
                if (Math.abs(aspectDeformation) <= 0.01f) {
                    rawVideoW = (float) screenWidth;
                    rawVideoH = (float) screenHeight;
                } else if (aspectDeformation > 0f) {
                    rawVideoW = (float) screenWidth;
                    rawVideoH = (float) screenWidth / videoAspect;
                } else {
                    rawVideoW = (float) screenHeight * videoAspect;
                    rawVideoH = (float) screenHeight;
                }
                break;
        }
        float fullVideoW = Math.min((float) screenWidth, rawVideoW);
        float fullVideoH = Math.min((float) screenHeight, rawVideoH);

        float videoLeft = (screenWidth - fullVideoW) * 0.5f;
        float videoTop = (screenHeight - fullVideoH) * 0.5f;
        float videoRight = videoLeft + fullVideoW;
        float videoBottom = videoTop + fullVideoH;

        float scaleByW = (fullVideoW > 0f) ? (availW / fullVideoW) : (availW / (float) screenWidth);
        float scaleByH = (fullVideoH > 0f) ? (availH / fullVideoH) : (availH / (float) screenHeight);
        float targetScale = Math.min(scaleByW, scaleByH);
        targetScale = Math.max(0.1f, Math.min(1f, targetScale));

        float currentScale = 1f + (targetScale - 1f) * openProgress;

        float currentVisibleAvailW = screenWidth - (visiblePanelWidthPx * openProgress);
        float scaledW = screenWidth * currentScale;
        float scaledH = screenHeight * currentScale;

        float translationX = (currentVisibleAvailW - scaledW) * 0.5f;
        float translationY = (screenHeight - scaledH) * 0.5f;

        playerContainer.setPivotX(0f);
        playerContainer.setPivotY(0f);
        playerContainer.setScaleX(currentScale);
        playerContainer.setScaleY(currentScale);
        playerContainer.setTranslationX(translationX);
        playerContainer.setTranslationY(translationY);

        float maxRadiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20f, activity.getResources().getDisplayMetrics());
        float cornerRadiusPx = (currentScale > 0) ? (maxRadiusPx * openProgress / currentScale) : 0f;
        callback.onOutlineValuesChanged(videoLeft, videoTop, videoRight, videoBottom, cornerRadiusPx);

        callback.updateAmbientPlayerTransform(currentScale, translationX, translationY, false, currentVisibleAvailW);
    }
}
