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

        if (btnOpenChronologyMap != null) {
            boolean isOffline = callback != null && callback.isOfflineMode();
            boolean canOpen = !isOffline && (currentShikimoriId > 0 || hasAnimeInfoLoaded);
            btnOpenChronologyMap.setEnabled(canOpen);
            btnOpenChronologyMap.setAlpha(canOpen ? 1.0f : 0.4f);
            btnOpenChronologyMap.setOnClickListener(v -> {
                boolean offlineNow = callback != null && callback.isOfflineMode();
                if (btnOpenChronologyMap.isEnabled() && !offlineNow && (currentShikimoriId > 0 || hasAnimeInfoLoaded)) {
                    openChronologyMapSheet();
                }
            });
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
            if (btnOpenChronologyMap != null) {
                btnOpenChronologyMap.setEnabled(false);
                btnOpenChronologyMap.setAlpha(0.4f);
            }
            return;
        }

        if (animeInfo == null || animeInfo.getData() == null) {
            Log.w(TAG, "animeInfo is null, cannot load franchise");
            if (btnOpenChronologyMap != null) {
                btnOpenChronologyMap.setEnabled(false);
                btnOpenChronologyMap.setAlpha(0.4f);
            }
            return;
        }

        hasAnimeInfoLoaded = true;
        String shikimoriHref = animeInfo.getData().getShikimori_href();
        long shikimoriId = ApiService.extractShikimoriId(shikimoriHref);
        this.currentShikimoriId = shikimoriId;

        // Enable Map button so user can open the chronology map sheet (or see missing ID error)
        if (btnOpenChronologyMap != null) {
            btnOpenChronologyMap.setVisibility(View.VISIBLE);
            btnOpenChronologyMap.setEnabled(true);
            btnOpenChronologyMap.setAlpha(1.0f);
        }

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
