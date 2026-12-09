package com.example.animelib.controllers;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.R;
import com.example.animelib.adapters.HorizontalRelatedTitlesAdapter;
import com.example.animelib.api.ApiService;
import com.example.animelib.managers.AmbientLightManager;
import com.example.animelib.managers.RelatedTitlesManager;
import com.example.animelib.models.AnimeInfoResponse;
import com.example.animelib.models.RelatedTitlesResponse;
import com.example.animelib.util.CustomToast;
import com.google.android.material.chip.Chip;

import java.util.ArrayList;
import java.util.List;

public class PlayerRelatedTitlesController {

    private static final String TAG = "PlayerRelatedTitlesCtrl";

    public interface RelatedTitlesCallback {
        Context getContext();
        ApiService getApiService();
        AmbientLightManager getAmbientLightManager();
        View getExoController();
        PlayerDialogsController getPlayerDialogsController();
        void saveLatestViewOnExit();
        boolean isOfflineMode();
        default boolean canOpenChronologyMap() { return false; }
        default void openChronologyMap() {}
        void safeRunOnUiThread(Runnable runnable);
    }

    private final RelatedTitlesCallback callback;
    private RelatedTitlesManager relatedTitlesManager;
    private HorizontalRelatedTitlesAdapter relatedTitlesAdapter;
    private HorizontalRelatedTitlesAdapter portraitRelatedTitlesAdapter;

    private android.widget.FrameLayout relatedTitlesOverlay;
    private View relatedTitlesDimOverlay;
    private RecyclerView relatedTitlesRecyclerView;
    private View portraitRelatedTitlesContainer;
    private TextView tvPortraitRelatedCount;
    private RecyclerView portraitRelatedTitlesRecyclerView;
    private View portraitRelatedLoadingIndicator;
    private View portraitRelatedSkeletonContainer;
    private View portraitRelatedErrorContainer;
    private View btnRetryPortraitRelated;
    private View btnPortraitSortRelated;
    private TextView tvPortraitSortRelated;
    private List<RelatedTitlesResponse.RelatedTitle> allLoadedRelatedTitles = new java.util.ArrayList<>();
    private String currentRelatedFilter = "all";

    private final List<com.example.animelib.util.SkeletonHelper.SkeletonShimmerDrawable> activeShimmers = new ArrayList<>();
    private com.example.animelib.api.ApiClientCore.RequestHandle activeRelatedTitlesHandle;
    private android.widget.PopupWindow activeFilterPopupWindow;

    private String lastAnimeId;
    private String lastAnimeUrl;
    private boolean isLoading = false;
    private boolean isLoaded = false;

    public PlayerRelatedTitlesController(RelatedTitlesCallback callback) {
        this.callback = callback;
    }

    public void cleanup() {
        stopSkeletonShimmer();
        if (activeRelatedTitlesHandle != null) {
            try {
                activeRelatedTitlesHandle.cancel();
            } catch (Exception ignored) {}
            activeRelatedTitlesHandle = null;
        }
        dismissFilterPopup();
        if (relatedTitlesOverlay != null) {
            relatedTitlesOverlay.animate().cancel();
        }
        isLoading = false;
    }

    public void dismissFilterPopup() {
        if (activeFilterPopupWindow != null) {
            try {
                if (activeFilterPopupWindow.isShowing()) {
                    activeFilterPopupWindow.dismiss();
                }
            } catch (Exception ignored) {}
            activeFilterPopupWindow = null;
        }
    }

    public RelatedTitlesManager getRelatedTitlesManager() {
        return relatedTitlesManager;
    }

    public void initialize(
            android.widget.FrameLayout relatedTitlesOverlay,
            View relatedTitlesDimOverlay,
            RecyclerView relatedTitlesRecyclerView,
            View portraitRelatedTitlesContainer,
            RecyclerView portraitRelatedTitlesRecyclerView,
            View rootOverlay
    ) {
        this.relatedTitlesOverlay = relatedTitlesOverlay;
        this.relatedTitlesDimOverlay = relatedTitlesDimOverlay;
        this.relatedTitlesRecyclerView = relatedTitlesRecyclerView;
        this.portraitRelatedTitlesContainer = portraitRelatedTitlesContainer;
        this.portraitRelatedTitlesRecyclerView = portraitRelatedTitlesRecyclerView;

        Context context = callback != null ? callback.getContext() : null;
        if (context == null) return;

        // Setup main overlay RecyclerView
        if (relatedTitlesRecyclerView != null) {
            relatedTitlesRecyclerView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
            relatedTitlesAdapter = new HorizontalRelatedTitlesAdapter(new ArrayList<>(), this::onRelatedTitleSelected);
        }

        // Initialize RelatedTitlesManager
        relatedTitlesManager = new RelatedTitlesManager();
        if (rootOverlay != null) {
            TextView relatedTitlesHeader = rootOverlay.findViewById(R.id.relatedTitlesHeader);
            LinearLayout relatedAnimeInfoContainer = rootOverlay.findViewById(R.id.relatedAnimeInfoContainer);
            ImageView relatedAnimeCover = rootOverlay.findViewById(R.id.relatedAnimeCover);
            TextView relatedAnimeTitle = rootOverlay.findViewById(R.id.relatedAnimeTitle);
            TextView relatedAnimeEngTitle = rootOverlay.findViewById(R.id.relatedAnimeEngTitle);
            Chip relatedAnimeTypeChip = rootOverlay.findViewById(R.id.relatedAnimeTypeChip);
            Chip relatedAnimeStatusChip = rootOverlay.findViewById(R.id.relatedAnimeStatusChip);
            Chip relatedAnimeYearChip = rootOverlay.findViewById(R.id.relatedAnimeYearChip);
            Chip relatedAnimeAgeChip = rootOverlay.findViewById(R.id.relatedAnimeAgeChip);
            TextView relatedAnimeRating = rootOverlay.findViewById(R.id.relatedAnimeRating);
            TextView relatedAnimeVotes = rootOverlay.findViewById(R.id.relatedAnimeVotes);
            TextView relatedAnimeEpisodes = rootOverlay.findViewById(R.id.relatedAnimeEpisodes);

            relatedTitlesManager.initialize(
                    relatedTitlesOverlay, relatedTitlesDimOverlay, relatedTitlesRecyclerView,
                    relatedTitlesHeader, relatedAnimeInfoContainer, relatedAnimeCover,
                    relatedAnimeTitle, relatedAnimeEngTitle, relatedAnimeTypeChip,
                    relatedAnimeStatusChip, relatedAnimeYearChip, relatedAnimeAgeChip,
                    relatedAnimeRating, relatedAnimeVotes, relatedAnimeEpisodes
            );
            View btnRelatedChronologyMap = rootOverlay.findViewById(R.id.btnRelatedChronologyMap);
            relatedTitlesManager.setChronologyMapButton(
                    btnRelatedChronologyMap,
                    () -> callback != null && callback.canOpenChronologyMap(),
                    () -> {
                        if (callback != null) {
                            callback.openChronologyMap();
                        }
                    }
            );
            relatedTitlesManager.setAdapter(relatedTitlesAdapter);
        }

        relatedTitlesManager.setPlayerInterfaceControlListener(new RelatedTitlesManager.OnPlayerInterfaceControlListener() {
            @Override
            public void onHidePlayerInterface() {}

            @Override
            public void onShowPlayerInterface() {
                if (callback != null && callback.getAmbientLightManager() != null) {
                    callback.getAmbientLightManager().resume();
                }
            }

            @Override
            public void onPlayerInterfaceAlpha(float alpha) {
                if (callback != null && callback.getExoController() != null) {
                    callback.getExoController().setAlpha(alpha);
                }
            }
        });

        setupRelatedTitlesDragToClose(context);

        // Setup Portrait RecyclerView and controls
        if (portraitRelatedTitlesContainer != null) {
            tvPortraitRelatedCount = portraitRelatedTitlesContainer.findViewById(R.id.tvPortraitRelatedCount);
            portraitRelatedSkeletonContainer = portraitRelatedTitlesContainer.findViewById(R.id.portraitRelatedSkeletonContainer);
            portraitRelatedLoadingIndicator = portraitRelatedTitlesContainer.findViewById(R.id.portraitRelatedLoadingIndicator);
            portraitRelatedErrorContainer = portraitRelatedTitlesContainer.findViewById(R.id.portraitRelatedErrorContainer);
            btnRetryPortraitRelated = portraitRelatedTitlesContainer.findViewById(R.id.btnRetryPortraitRelated);
            btnPortraitSortRelated = portraitRelatedTitlesContainer.findViewById(R.id.btnPortraitSortRelated);
            tvPortraitSortRelated = portraitRelatedTitlesContainer.findViewById(R.id.tvPortraitSortRelated);

            View.OnClickListener retryListener = v -> {
                if (lastAnimeId != null || lastAnimeUrl != null) {
                    CustomToast.showInfo(context, "Повторная загрузка связанного...");
                    isLoading = false;
                    isLoaded = false;
                    loadRelatedTitles(lastAnimeId, lastAnimeUrl);
                }
            };

            if (btnRetryPortraitRelated != null) {
                btnRetryPortraitRelated.setOnClickListener(retryListener);
            }

            if (btnPortraitSortRelated != null) {
                btnPortraitSortRelated.setOnClickListener(v -> showRelatedFilterPopup(v));
            }
        }

        if (portraitRelatedTitlesRecyclerView != null) {
            portraitRelatedTitlesRecyclerView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
            portraitRelatedTitlesAdapter = new HorizontalRelatedTitlesAdapter(new ArrayList<>(), this::onRelatedTitleSelected);
            portraitRelatedTitlesRecyclerView.setAdapter(portraitRelatedTitlesAdapter);
        }
    }

    private void startSkeletonShimmer() {
        stopSkeletonShimmer();
        if (portraitRelatedSkeletonContainer == null) return;

        Context context = callback != null ? callback.getContext() : null;
        if (context == null) return;

        int[] viewIds = new int[]{
                R.id.skCover1, R.id.skTextType1, R.id.skTextTitle1, R.id.skTextSubTitle1, R.id.skTextStatus1,
                R.id.skCover2, R.id.skTextType2, R.id.skTextTitle2, R.id.skTextSubTitle2, R.id.skTextStatus2
        };

        for (int id : viewIds) {
            View v = portraitRelatedSkeletonContainer.findViewById(id);
            if (v != null) {
                com.example.animelib.util.SkeletonHelper.SkeletonShimmerDrawable shimmer =
                        new com.example.animelib.util.SkeletonHelper.SkeletonShimmerDrawable(context);
                v.setBackground(shimmer);
                activeShimmers.add(shimmer);
            }
        }
    }

    private void stopSkeletonShimmer() {
        for (com.example.animelib.util.SkeletonHelper.SkeletonShimmerDrawable shimmer : activeShimmers) {
            shimmer.stopAnimation();
        }
        activeShimmers.clear();
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupRelatedTitlesDragToClose(Context context) {
        if (relatedTitlesOverlay == null || context == null) return;

        final float[] initialY = {0f};
        final float[] lastY = {0f};
        final boolean[] isDragging = {false};
        final int touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        relatedTitlesOverlay.setOnTouchListener((v, event) -> {
            if (relatedTitlesManager == null || !relatedTitlesManager.isRelatedTitlesVisible()) {
                return false;
            }

            float currentY = event.getRawY();

            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    initialY[0] = currentY;
                    lastY[0] = currentY;
                    isDragging[0] = false;
                    relatedTitlesOverlay.animate().cancel();
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float deltaY = currentY - initialY[0];
                    float moveDelta = currentY - lastY[0];

                    if (!isDragging[0] && Math.abs(deltaY) > touchSlop) {
                        isDragging[0] = true;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }

                    if (isDragging[0]) {
                        if (deltaY < 0) {
                            relatedTitlesOverlay.setTranslationY(deltaY);
                        } else {
                            relatedTitlesOverlay.setTranslationY(0);
                        }

                        int screenHeight = v.getResources().getDisplayMetrics().heightPixels;
                        float currentTranslation = relatedTitlesOverlay.getTranslationY();
                        float progress = 1.0f + (currentTranslation / screenHeight);
                        progress = Math.max(0f, Math.min(1f, progress));

                        if (relatedTitlesDimOverlay != null) {
                            relatedTitlesDimOverlay.setAlpha(progress);
                        }

                        if (callback != null && callback.getExoController() != null) {
                            callback.getExoController().setAlpha(1f - progress);
                        }
                    }

                    lastY[0] = currentY;
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (isDragging[0]) {
                        float finalDeltaY = currentY - initialY[0];
                        float velocity = lastY[0] - currentY;

                        int screenHeight = v.getResources().getDisplayMetrics().heightPixels;
                        float dismissThreshold = screenHeight * 0.15f;

                        boolean shouldDismiss = (finalDeltaY < -dismissThreshold) || (velocity > 50 && finalDeltaY < 0);

                        if (shouldDismiss) {
                            relatedTitlesManager.hideRelatedTitles();
                            if (callback != null && callback.getAmbientLightManager() != null) {
                                callback.getAmbientLightManager().resume();
                            }
                        } else {
                            relatedTitlesOverlay.animate()
                                    .translationY(0f)
                                    .setDuration(200)
                                    .setInterpolator(new DecelerateInterpolator())
                                    .setUpdateListener(animation -> {
                                        float currentTranslation = relatedTitlesOverlay.getTranslationY();
                                        float progress = 1.0f + (currentTranslation / screenHeight);

                                        if (relatedTitlesDimOverlay != null) {
                                            relatedTitlesDimOverlay.setAlpha(progress);
                                        }

                                        if (callback != null && callback.getExoController() != null) {
                                            callback.getExoController().setAlpha(1f - progress);
                                        }
                                    })
                                    .start();
                        }

                        v.getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    isDragging[0] = false;
                    return true;
            }

            return false;
        });
    }

    public void loadRelatedTitles(String currentAnimeId, String animeUrl) {
        if (currentAnimeId == null) {
            Log.w(TAG, "No anime ID available for loading related titles");
            return;
        }

        if (currentAnimeId.equals(lastAnimeId) && (isLoading || isLoaded)) {
            Log.d(TAG, "Related titles already loading or loaded for anime: " + currentAnimeId);
            return;
        }

        if (!currentAnimeId.equals(lastAnimeId)) {
            isLoading = false;
            isLoaded = false;
        }

        isLoading = true;
        isLoaded = false;
        this.lastAnimeId = currentAnimeId;
        this.lastAnimeUrl = animeUrl;

        String animeSlug = currentAnimeId;
        if (animeUrl != null && !animeUrl.isEmpty()) {
            animeSlug = ApiService.extractMediaSlugFromUrl(animeUrl);
        }

        if (animeSlug == null || animeSlug.isEmpty()) {
            Log.w(TAG, "No anime slug available for loading related titles");
            return;
        }

        boolean isOffline = callback != null && callback.isOfflineMode();
        if (isOffline) {
            if (portraitRelatedTitlesContainer != null) {
                portraitRelatedTitlesContainer.setVisibility(View.GONE);
            }
            return;
        }

        Log.d(TAG, "Loading related titles for anime: " + animeSlug);

        Context ctx = callback != null ? callback.getContext() : null;
        boolean isPortrait = ctx != null && ctx.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;

        if (isPortrait) {
            if (portraitRelatedTitlesContainer != null) {
                portraitRelatedTitlesContainer.setVisibility(View.VISIBLE);
            }
            if (portraitRelatedSkeletonContainer != null) {
                portraitRelatedSkeletonContainer.setVisibility(View.VISIBLE);
                startSkeletonShimmer();
            }
            if (portraitRelatedTitlesRecyclerView != null) {
                portraitRelatedTitlesRecyclerView.setVisibility(View.GONE);
            }
        } else {
            if (portraitRelatedTitlesContainer != null) {
                portraitRelatedTitlesContainer.setVisibility(View.GONE);
            }
            stopSkeletonShimmer();
        }
        if (portraitRelatedLoadingIndicator != null) {
            portraitRelatedLoadingIndicator.setVisibility(View.GONE);
        }
        if (portraitRelatedErrorContainer != null) {
            portraitRelatedErrorContainer.setVisibility(View.GONE);
        }

        if (relatedTitlesManager != null) {
            relatedTitlesManager.updateRelatedTitles(new java.util.ArrayList<>());
        }
        if (portraitRelatedTitlesAdapter != null) {
            portraitRelatedTitlesAdapter.updateData(new java.util.ArrayList<>());
        }

        ApiService apiService = callback != null ? callback.getApiService() : null;
        if (apiService == null) {
            if (portraitRelatedSkeletonContainer != null) {
                stopSkeletonShimmer();
                portraitRelatedSkeletonContainer.setVisibility(View.GONE);
            }
            if (portraitRelatedLoadingIndicator != null) {
                portraitRelatedLoadingIndicator.setVisibility(View.GONE);
            }
            if (portraitRelatedErrorContainer != null) {
                portraitRelatedErrorContainer.setVisibility(View.VISIBLE);
            }
            return;
        }

        if (activeRelatedTitlesHandle != null) {
            activeRelatedTitlesHandle.cancel();
            activeRelatedTitlesHandle = null;
        }

        activeRelatedTitlesHandle = apiService.getRelatedTitles(animeSlug, new ApiService.RelatedTitlesCallback() {
            @Override
            public void onRelatedTitlesReceived(RelatedTitlesResponse response) {
                isLoading = false;
                isLoaded = true;
                if (callback != null) {
                    callback.safeRunOnUiThread(() -> {
                        if (portraitRelatedSkeletonContainer != null) {
                            stopSkeletonShimmer();
                            portraitRelatedSkeletonContainer.setVisibility(View.GONE);
                        }
                        if (portraitRelatedLoadingIndicator != null) {
                            portraitRelatedLoadingIndicator.setVisibility(View.GONE);
                        }
                        if (response.getData() != null && !response.getData().isEmpty()) {
                            Log.d(TAG, "Related titles loaded: " + response.getData().size());
                            if (portraitRelatedErrorContainer != null) {
                                portraitRelatedErrorContainer.setVisibility(View.GONE);
                            }
                            if (portraitRelatedTitlesRecyclerView != null) {
                                portraitRelatedTitlesRecyclerView.setVisibility(View.VISIBLE);
                            }
                            if (portraitRelatedTitlesContainer != null) {
                                portraitRelatedTitlesContainer.setVisibility(View.VISIBLE);
                            }
                            if (tvPortraitRelatedCount != null) {
                                tvPortraitRelatedCount.setText(String.valueOf(response.getData().size()));
                                tvPortraitRelatedCount.setVisibility(View.VISIBLE);
                            }
                            showRelatedTitles(response.getData());
                        } else {
                            Log.d(TAG, "No related titles found");
                            if (tvPortraitRelatedCount != null) {
                                tvPortraitRelatedCount.setVisibility(View.GONE);
                            }
                            if (portraitRelatedTitlesRecyclerView != null) {
                                portraitRelatedTitlesRecyclerView.setVisibility(View.GONE);
                            }
                            View btnMap = portraitRelatedTitlesContainer != null ? portraitRelatedTitlesContainer.findViewById(R.id.btnOpenChronologyMap) : null;
                            if (portraitRelatedTitlesContainer != null && (btnMap == null || btnMap.getVisibility() != View.VISIBLE)) {
                                portraitRelatedTitlesContainer.setVisibility(View.GONE);
                            }
                        }
                    });
                }
            }

            @Override
            public void onError(String error) {
                isLoading = false;
                isLoaded = false;
                Log.e(TAG, "Error loading related titles: " + error);
                if (callback != null) {
                    callback.safeRunOnUiThread(() -> {
                        if (portraitRelatedSkeletonContainer != null) {
                            stopSkeletonShimmer();
                            portraitRelatedSkeletonContainer.setVisibility(View.GONE);
                        }
                        if (portraitRelatedLoadingIndicator != null) {
                            portraitRelatedLoadingIndicator.setVisibility(View.GONE);
                        }
                        if (portraitRelatedTitlesRecyclerView != null) {
                            portraitRelatedTitlesRecyclerView.setVisibility(View.GONE);
                        }
                        if (portraitRelatedErrorContainer != null) {
                            portraitRelatedErrorContainer.setVisibility(View.VISIBLE);
                        }
                        if (portraitRelatedTitlesContainer != null) {
                            portraitRelatedTitlesContainer.setVisibility(View.VISIBLE);
                        }
                    });
                }
            }
        });
    }

    public void showRelatedTitles(List<RelatedTitlesResponse.RelatedTitle> relatedTitles) {
        if (relatedTitles != null) {
            this.allLoadedRelatedTitles = new ArrayList<>(relatedTitles);
        } else {
            this.allLoadedRelatedTitles.clear();
        }

        List<RelatedTitlesResponse.RelatedTitle> filtered = getFilteredRelatedTitles(currentRelatedFilter);

        if (relatedTitlesManager != null) {
            relatedTitlesManager.updateRelatedTitles(allLoadedRelatedTitles);
        }
        Context ctx = callback != null ? callback.getContext() : null;
        boolean isPortrait = ctx != null && ctx.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        if (isPortrait && portraitRelatedTitlesAdapter != null) {
            portraitRelatedTitlesAdapter.updateData(filtered);
            if (portraitRelatedTitlesContainer != null) {
                portraitRelatedTitlesContainer.setVisibility(View.VISIBLE);
            }
            if (portraitRelatedTitlesRecyclerView != null) {
                portraitRelatedTitlesRecyclerView.setVisibility(View.VISIBLE);
            }
            if (tvPortraitRelatedCount != null && allLoadedRelatedTitles != null && !allLoadedRelatedTitles.isEmpty()) {
                tvPortraitRelatedCount.setText(String.valueOf(filtered.size()));
                tvPortraitRelatedCount.setVisibility(View.VISIBLE);
            }
        }
    }

    private List<RelatedTitlesResponse.RelatedTitle> getFilteredRelatedTitles(String filter) {
        if (allLoadedRelatedTitles == null || allLoadedRelatedTitles.isEmpty()) {
            return new ArrayList<>();
        }
        if ("all".equals(filter)) {
            return new ArrayList<>(allLoadedRelatedTitles);
        }

        List<RelatedTitlesResponse.RelatedTitle> result = new ArrayList<>();
        for (RelatedTitlesResponse.RelatedTitle item : allLoadedRelatedTitles) {
            if (item == null || item.getMedia() == null) continue;
            RelatedTitlesResponse.Media m = item.getMedia();
            String model = m.getModel() != null ? m.getModel().toLowerCase() : "";
            if ("anime".equals(filter)) {
                if (model.contains("anime") || (!model.contains("manga") && !model.contains("ranobe") && !model.contains("novel"))) {
                    result.add(item);
                }
            } else if ("manga".equals(filter)) {
                if (model.contains("manga")) {
                    result.add(item);
                }
            } else if ("ranobe".equals(filter)) {
                if (model.contains("ranobe") || model.contains("novel")) {
                    result.add(item);
                }
            }
        }
        return result;
    }

    private void showRelatedFilterPopup(View anchor) {
        if (anchor == null) return;
        Context context = callback != null ? callback.getContext() : null;
        if (context == null) return;
        if (!anchor.isAttachedToWindow()) return;
        if (context instanceof android.app.Activity) {
            android.app.Activity act = (android.app.Activity) context;
            if (act.isFinishing() || act.isDestroyed()
                    || com.example.animelib.ui.sheets.FlexibleBottomSheetDialog.isActivityInPip(act)) {
                return;
            }
        }

        try {
            dismissFilterPopup();
            View popupView = android.view.LayoutInflater.from(context).inflate(R.layout.popup_related_filter, null);
            int popupWidth = dpToPx(context, 165);
            android.widget.PopupWindow popupWindow = new android.widget.PopupWindow(
                    popupView,
                    popupWidth,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    true
            );
            activeFilterPopupWindow = popupWindow;

            popupWindow.setOutsideTouchable(true);
            popupWindow.setFocusable(true);
            popupWindow.setElevation(dpToPx(context, 12));
            popupWindow.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));

            TextView itemAll = popupView.findViewById(R.id.item_filter_all);
            TextView itemAnime = popupView.findViewById(R.id.item_filter_anime);
            TextView itemManga = popupView.findViewById(R.id.item_filter_manga);
            TextView itemRanobe = popupView.findViewById(R.id.item_filter_ranobe);

            if (itemAll != null) resetPopupItemStyle(context, itemAll);
            if (itemAnime != null) resetPopupItemStyle(context, itemAnime);
            if (itemManga != null) resetPopupItemStyle(context, itemManga);
            if (itemRanobe != null) resetPopupItemStyle(context, itemRanobe);

            if ("anime".equals(currentRelatedFilter)) {
                if (itemAnime != null) setPopupItemSelectedStyle(context, itemAnime);
            } else if ("manga".equals(currentRelatedFilter)) {
                if (itemManga != null) setPopupItemSelectedStyle(context, itemManga);
            } else if ("ranobe".equals(currentRelatedFilter)) {
                if (itemRanobe != null) setPopupItemSelectedStyle(context, itemRanobe);
            } else {
                if (itemAll != null) setPopupItemSelectedStyle(context, itemAll);
            }

            if (itemAll != null) itemAll.setOnClickListener(v -> {
                popupWindow.dismiss();
                applyRelatedFilter("all", "Все");
            });
            if (itemAnime != null) itemAnime.setOnClickListener(v -> {
                popupWindow.dismiss();
                applyRelatedFilter("anime", "Аниме");
            });
            if (itemManga != null) itemManga.setOnClickListener(v -> {
                popupWindow.dismiss();
                applyRelatedFilter("manga", "Манга");
            });
            if (itemRanobe != null) itemRanobe.setOnClickListener(v -> {
                popupWindow.dismiss();
                applyRelatedFilter("ranobe", "Ранобэ");
            });

            int[] location = new int[2];
            anchor.getLocationOnScreen(location);
            int anchorX = location[0];
            int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
            int rightMarginPx = dpToPx(context, 16);
            int desiredRight = Math.min(anchorX + anchor.getWidth(), screenWidth - rightMarginPx);
            int targetX = Math.max(rightMarginPx, desiredRight - popupWidth);
            int offsetX = targetX - anchorX;

            popupWindow.showAsDropDown(anchor, offsetX, dpToPx(context, 6));
            com.example.animelib.util.TvFocusHelper.applyPopupFocus(
                    popupView,
                    R.id.item_filter_all,
                    R.id.item_filter_anime,
                    R.id.item_filter_manga,
                    R.id.item_filter_ranobe
            );
        } catch (Exception e) {
            Log.e(TAG, "Error showing related filter popup", e);
        }
    }

    private void resetPopupItemStyle(Context context, TextView textView) {
        if (textView == null || context == null) return;
        textView.setBackgroundResource(R.drawable.bg_popup_item_ripple);
        textView.setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.ds_text_secondary));
    }

    private void setPopupItemSelectedStyle(Context context, TextView textView) {
        if (textView == null || context == null) return;
        textView.setBackgroundResource(R.drawable.bg_sort_popup_item_selected);
        textView.setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.ds_text_selected_neutral));
    }

    private void applyRelatedFilter(String filterKey, String filterName) {
        this.currentRelatedFilter = filterKey;
        if (tvPortraitSortRelated != null) {
            tvPortraitSortRelated.setText(filterName);
        }
        List<RelatedTitlesResponse.RelatedTitle> filtered = getFilteredRelatedTitles(filterKey);
        if (portraitRelatedTitlesAdapter != null) {
            portraitRelatedTitlesAdapter.updateData(filtered);
        }
        if (tvPortraitRelatedCount != null) {
            tvPortraitRelatedCount.setText(String.valueOf(filtered.size()));
        }
    }

    private int dpToPx(Context context, int dp) {
        return (int) (dp * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    public void setAnimeInfoToRelatedPanel(AnimeInfoResponse.Data animeData) {
        if (relatedTitlesManager == null || animeData == null) {
            Log.w(TAG, "relatedTitlesManager or animeData is null");
            return;
        }

        String coverUrl = null;
        if (animeData.getCover() != null && animeData.getCover().getDefaultUrl() != null) {
            coverUrl = animeData.getCover().getDefaultUrl();
        }

        String title = animeData.getRus_name();
        if (title == null || title.trim().isEmpty()) {
            title = animeData.getEng_name();
        }
        if (title == null || title.trim().isEmpty()) {
            title = animeData.getName();
        }
        if (title == null) {
            title = "Без названия";
        }

        String engTitle = null;
        if (animeData.getRus_name() != null && !animeData.getRus_name().trim().isEmpty()) {
            engTitle = animeData.getEng_name();
        }

        String type = null;
        if (animeData.getType() != null && animeData.getType().getLabel() != null) {
            type = animeData.getType().getLabel();
        }

        String status = null;
        if (animeData.getStatus() != null && animeData.getStatus().getLabel() != null) {
            status = animeData.getStatus().getLabel();
        }

        String year = null;
        if (animeData.getReleaseDateString() != null && !animeData.getReleaseDateString().isEmpty()) {
            try {
                String dateStr = animeData.getReleaseDateString();
                if (dateStr.contains(".")) {
                    String[] parts = dateStr.split("\\.");
                    if (parts.length >= 3) {
                        year = parts[2];
                    }
                } else if (dateStr.matches("\\d{4}")) {
                    year = dateStr;
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to parse year from: " + animeData.getReleaseDateString());
            }
        }

        String ageRating = null;
        if (animeData.getAgeRestriction() != null && animeData.getAgeRestriction().getLabel() != null) {
            ageRating = animeData.getAgeRestriction().getLabel();
        }

        String rating = "";
        String votes = "";
        if (animeData.getRating() != null) {
            if (animeData.getRating().getAverageFormated() != null) {
                rating = animeData.getRating().getAverageFormated();
            }
            if (animeData.getRating().getVotesFormated() != null) {
                votes = "(" + animeData.getRating().getVotesFormated() + ")";
            }
        }

        String episodes = null;
        if (animeData.getItems_count() != null) {
            episodes = "Эпизоды: " + animeData.getItems_count().getUploaded() +
                    " / " + animeData.getItems_count().getTotal();
        }

        relatedTitlesManager.setAnimeInfo(coverUrl, title, engTitle, type, status, year,
                ageRating, rating, votes, episodes);
    }

    public void onRelatedTitleSelected(RelatedTitlesResponse.Media media) {
        if (media == null) {
            Log.w(TAG, "Related title media is null");
            return;
        }

        if (callback != null) {
            callback.saveLatestViewOnExit();
        }

        Context context = callback != null ? callback.getContext() : null;
        if (context == null) return;

        String titleName = HorizontalRelatedTitlesAdapter.getDisplayTitle(media);
        String webUrl = HorizontalRelatedTitlesAdapter.buildWebUrl(media, context);

        Log.d(TAG, "Related title selected: " + titleName + " -> " + webUrl);

        if (webUrl == null || webUrl.isEmpty()) {
            CustomToast.showWarning(context, "Не удалось сформировать ссылку для тайтла");
            return;
        }

        try {
            if (relatedTitlesManager != null && relatedTitlesManager.isRelatedTitlesVisible()) {
                relatedTitlesManager.hideRelatedTitles();
            }

            if (callback != null && callback.getPlayerDialogsController() != null) {
                callback.getPlayerDialogsController().showTitleWebViewBottomSheet(titleName, webUrl);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Error showing TitleWebViewBottomSheet: " + t.getMessage(), t);
            CustomToast.showWarning(context, "Не удалось открыть страницу тайтла");
        }
    }
}
