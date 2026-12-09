package com.example.animelib.controllers;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import com.example.animelib.R;
import com.example.animelib.api.ApiService;
import com.example.animelib.models.AnimeInfoResponse;
import com.example.animelib.models.FranchiseResponse;
import com.example.animelib.ui.sheets.FranchiseMapBottomSheet;

/**
 * Контроллер для управления кнопкой интерактивной карты франшизы и фоновой предзагрузкой
 */
public class PlayerChronologyController {

    private static final String TAG = "PlayerChronologyCtrl";
    private static final long PRELOAD_DELAY_MS = 500L;

    public interface ChronologyCallback {
        Context getContext();
        ApiService getApiService();
        void safeRunOnUiThread(Runnable runnable);
        PlayerDialogsController getPlayerDialogsController();
        boolean isOfflineMode();
    }

    private final ChronologyCallback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private View btnOpenChronologyMap;
    private View ibChronologyMap;
    private FranchiseResponse currentFranchiseResponse;
    private long currentShikimoriId = -1;
    private boolean hasAnimeInfoLoaded = false;
    private Runnable pendingPreloadRunnable;
    private FranchiseMapBottomSheet currentFranchiseMapSheet;

    public PlayerChronologyController(ChronologyCallback callback) {
        this.callback = callback;
    }

    public void initViews(View rootView) {
        if (rootView == null) return;

        btnOpenChronologyMap = rootView.findViewById(R.id.btnOpenChronologyMap);
        ibChronologyMap = rootView.findViewById(R.id.ibChronologyMap);

        bindChronologyTrigger(btnOpenChronologyMap);
        bindChronologyTrigger(ibChronologyMap);
        syncTriggerButtonsState(false);
    }

    private void bindChronologyTrigger(View trigger) {
        if (trigger == null) return;
        trigger.setOnClickListener(v -> {
            if (trigger.isEnabled() && canOpenChronology()) {
                openChronologyMapSheet();
            }
        });
    }

    public boolean canOpenChronology() {
        boolean isOffline = callback != null && callback.isOfflineMode();
        return !isOffline && (currentShikimoriId > 0 || hasAnimeInfoLoaded);
    }

    private void syncTriggerButtonsState(boolean showPortraitButtonIfEnabled) {
        boolean canOpen = canOpenChronology();
        float alpha = canOpen ? 1.0f : 0.4f;
        if (btnOpenChronologyMap != null) {
            if (showPortraitButtonIfEnabled && canOpen) {
                btnOpenChronologyMap.setVisibility(View.VISIBLE);
            }
            btnOpenChronologyMap.setEnabled(canOpen);
            btnOpenChronologyMap.setAlpha(alpha);
        }
        if (ibChronologyMap != null) {
            ibChronologyMap.setEnabled(canOpen);
            ibChronologyMap.setAlpha(alpha);
        }
    }

    public void cancelPendingPreload() {
        if (pendingPreloadRunnable != null) {
            mainHandler.removeCallbacks(pendingPreloadRunnable);
            pendingPreloadRunnable = null;
        }
    }

    public void dismissFranchiseMapSheet() {
        if (currentFranchiseMapSheet != null) {
            try {
                if (currentFranchiseMapSheet.isShowing()) {
                    currentFranchiseMapSheet.dismiss();
                }
            } catch (Exception ignored) {}
            currentFranchiseMapSheet = null;
        }
    }

    public void cleanup() {
        cancelPendingPreload();
        dismissFranchiseMapSheet();
    }

    public void loadChronologyForAnime(AnimeInfoResponse animeInfo) {
        cancelPendingPreload();
        currentFranchiseResponse = null;
        currentShikimoriId = -1;
        hasAnimeInfoLoaded = false;

        if (callback != null && callback.isOfflineMode()) {
            syncTriggerButtonsState(false);
            return;
        }

        if (animeInfo == null || animeInfo.getData() == null) {
            Log.w(TAG, "animeInfo is null, cannot load franchise");
            syncTriggerButtonsState(false);
            return;
        }

        hasAnimeInfoLoaded = true;
        String shikimoriHref = animeInfo.getData().getShikimori_href();
        long shikimoriId = ApiService.extractShikimoriId(shikimoriHref);
        this.currentShikimoriId = shikimoriId;

        // Enable Map buttons so user can open the chronology map sheet (or see missing ID error)
        syncTriggerButtonsState(true);

        if (shikimoriId <= 0) {
            Log.d(TAG, "No valid Shikimori ID found in shikimori_href: " + shikimoriHref);
            return;
        }

        // Check if already in cache
        FranchiseResponse cached = ApiService.getCachedFranchise(shikimoriId);
        if (cached != null) {
            Log.d(TAG, "Franchise already in memory cache for ID: " + shikimoriId);
            this.currentFranchiseResponse = cached;
            return;
        }

        // Preload franchise in background with a slight delay so critical video playback starts first
        final long targetShikimoriId = shikimoriId;
        pendingPreloadRunnable = () -> {
            pendingPreloadRunnable = null;
            if (currentShikimoriId != targetShikimoriId || (callback != null && callback.isOfflineMode())) {
                return;
            }
            ApiService apiService = callback != null ? callback.getApiService() : null;
            if (apiService == null) return;

            Log.d(TAG, "Preloading franchise data for Shikimori ID: " + targetShikimoriId);
            apiService.getFranchise(targetShikimoriId, new ApiService.FranchiseCallback() {
                @Override
                public void onFranchiseReceived(FranchiseResponse response) {
                    if (currentShikimoriId == targetShikimoriId) {
                        currentFranchiseResponse = response;
                    }
                    Log.d(TAG, "Franchise preloaded successfully for ID: " + targetShikimoriId);
                }

                @Override
                public void onError(String error) {
                    Log.w(TAG, "Franchise background preload warning: " + error);
                }
            });
        };
        mainHandler.postDelayed(pendingPreloadRunnable, PRELOAD_DELAY_MS);
    }

    public void openChronologyMapSheet() {
        cancelPendingPreload();
        if (callback == null) return;
        Context context = callback.getContext();
        if (context == null) return;
        if (context instanceof android.app.Activity) {
            android.app.Activity act = (android.app.Activity) context;
            if (act.isFinishing() || act.isDestroyed()) return;
        }

        try {
            dismissFranchiseMapSheet();
            currentFranchiseMapSheet = new FranchiseMapBottomSheet(context, currentFranchiseResponse, currentShikimoriId);
            currentFranchiseMapSheet.show();
        } catch (Exception e) {
            Log.e(TAG, "Error showing FranchiseMapBottomSheet", e);
        }
    }
}
