package com.example.animelib.controllers;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ImageView;

import androidx.annotation.Nullable;
import androidx.media3.common.Player;

import com.example.animelib.R;
import com.example.animelib.api.ApiCacheManager;
import com.example.animelib.api.ApiService;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.DownloadedAnimeEntity;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.data.entity.OfflineBookmarkEntity;
import com.example.animelib.managers.BookmarkManager;
import com.example.animelib.managers.BookmarkSyncDispatcher;
import com.example.animelib.managers.EpisodesManager;
import com.example.animelib.managers.OfflineSyncManager;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.models.AnimeBookmarkResponse;
import com.example.animelib.models.AnimeInfoResponse;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.util.VideoUrlHelper;
import com.example.animelib.ui.sheets.WatchStatusBottomSheet;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.LatestViewsManager;
import com.google.gson.JsonObject;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Контроллер для отслеживания прогресса просмотра, ручного/автоматического сохранения закладок
 * и управления статусом просмотра аниме.
 */
public class PlayerProgressController {

    private static final String TAG = "PlayerProgressCtrl";

    private static final ExecutorService DB_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PlayerProgressDb");
        t.setDaemon(true);
        return t;
    });

    private final Context context;
    private final Context appContext;
    private final ApiService apiService;

    private boolean isCurrentEpisodeMarkedViewed = false;
    private boolean autoBookmarkSaved = false;
    private int lastAutoSavedEpisodeId = -1;
    private String lastAutoSavedTimecode = null;
    private Object currentWatchStatusId = null;

    // Снимок последнего валидного состояния воспроизведения, чтобы при выходе из плеера
    // позиция, эпизод, озвучка и слаг никогда не терялись даже после остановки/очистки ExoPlayer
    private EpisodesListResponse.EpisodeItem lastValidEpisode = null;
    private EpisodeResponse.PlayerData lastValidPlayer = null;
    private long lastValidPositionMs = 0L;
    private long lastValidDurationMs = 0L;
    private String lastValidMediaSlug = null;
    private String lastValidOfflineAnimeId = null;
    private boolean hasPlaybackStartedForCurrentEpisode = false;

    private final Handler viewProgressHandler = new Handler(Looper.getMainLooper());
    private Runnable viewProgressRunnable;

    public interface ProgressCallback {
        String getAnimeId();
        String getAnimeUrl();
        String getMediaSlug();
        String resolveOfflineAnimeId();
        boolean isOfflineMode();
        boolean hasUserSwitchedEpisode();
        boolean hasRenderedFirstFrame();
        Player getPlayer();
        EpisodesManager getEpisodesManager();
        PlayersManager getPlayersManager();
        ImageView getBookmarkButton();
        ImageView getPortraitBookmarkButton();
        Object getCurrentWatchStatusId();
        void saveLatestViewOnExit();
        void safeRunOnUiThread(Runnable runnable);
    }

    private ProgressCallback callback;

    public PlayerProgressController(Context context, ApiService apiService) {
        this.context = context;
        this.appContext = (context != null && context.getApplicationContext() != null)
                ? context.getApplicationContext()
                : context;
        this.apiService = apiService;
    }

    public void setCallback(ProgressCallback callback) {
        this.callback = callback;
    }

    public Object getCurrentWatchStatusId() {
        return currentWatchStatusId;
    }

    public void updatePortraitWatchStatusUI(Object statusId) {
        this.currentWatchStatusId = statusId;
    }

    public boolean isCurrentEpisodeMarkedViewed() {
        return isCurrentEpisodeMarkedViewed;
    }

    public void setCurrentEpisodeMarkedViewed(boolean viewed) {
        this.isCurrentEpisodeMarkedViewed = viewed;
    }

    public boolean isAutoBookmarkSaved() {
        return autoBookmarkSaved;
    }

    public void setAutoBookmarkSaved(boolean saved) {
        this.autoBookmarkSaved = saved;
    }

    public void onPlaybackReady() {
        hasPlaybackStartedForCurrentEpisode = true;
        capturePlaybackSnapshot();
    }

    public long getLastValidPositionMsForEpisode(int episodeId) {
        if (lastValidEpisode != null && lastValidEpisode.getId() == episodeId && lastValidPositionMs > 0) {
            return lastValidPositionMs;
        }
        return 0L;
    }

    public long getLastValidDurationMsForEpisode(int episodeId) {
        if (lastValidEpisode != null && lastValidEpisode.getId() == episodeId && lastValidDurationMs > 0) {
            return lastValidDurationMs;
        }
        return 0L;
    }

    @Nullable
    public EpisodesListResponse.EpisodeItem getLastValidEpisode() {
        return lastValidEpisode;
    }

    @Nullable
    public EpisodeResponse.PlayerData getLastValidPlayer() {
        return lastValidPlayer;
    }

    public void resetProgressForNewEpisode() {
        isCurrentEpisodeMarkedViewed = false;
        autoBookmarkSaved = false;
        lastAutoSavedEpisodeId = -1;
        lastAutoSavedTimecode = null;
        lastValidEpisode = null;
        lastValidPositionMs = 0L;
        lastValidDurationMs = 0L;
        hasPlaybackStartedForCurrentEpisode = false;
    }

    public void resetForNewAnime() {
        resetProgressForNewEpisode();
        lastValidPlayer = null;
        lastValidMediaSlug = null;
        lastValidOfflineAnimeId = null;
        currentWatchStatusId = null;
    }

    public void capturePlaybackSnapshot() {
        if (callback == null) return;

        EpisodesManager em = callback.getEpisodesManager();
        if (em != null && em.getCurrentEpisode() != null) {
            EpisodesListResponse.EpisodeItem curEp = em.getCurrentEpisode();
            if (lastValidEpisode != null && lastValidEpisode.getId() != curEp.getId()) {
                lastValidPositionMs = 0L;
                lastValidDurationMs = 0L;
            }
            lastValidEpisode = curEp;
        }

        PlayersManager pm = callback.getPlayersManager();
        if (pm != null && pm.getCurrentPlayerData() != null) {
            lastValidPlayer = pm.getCurrentPlayerData();
        }

        String slug = callback.getMediaSlug();
        if (slug != null && !slug.trim().isEmpty()) {
            lastValidMediaSlug = slug.trim();
        }

        String offlineId = callback.resolveOfflineAnimeId();
        if (offlineId != null && !offlineId.trim().isEmpty()) {
            lastValidOfflineAnimeId = offlineId.trim();
        }

        if (callback.hasRenderedFirstFrame()) {
            hasPlaybackStartedForCurrentEpisode = true;
        }

        Player p = callback.getPlayer();
        if (p != null) {
            long pos = p.getCurrentPosition();
            long dur = p.getDuration();
            if (pos > 0) {
                lastValidPositionMs = pos;
                hasPlaybackStartedForCurrentEpisode = true;
            }
            if (dur > 0) {
                lastValidDurationMs = dur;
            }
        }
    }

    public void startViewProgressTracking() {
        stopViewProgressTracking();
        viewProgressRunnable = new Runnable() {
            @Override
            public void run() {
                capturePlaybackSnapshot();
                checkPlaybackViewProgress();
                if (callback != null) {
                    Player p = callback.getPlayer();
                    if (p != null && p.isPlaying()) {
                        viewProgressHandler.postDelayed(this, 1000);
                    }
                }
            }
        };
        viewProgressHandler.post(viewProgressRunnable);
    }

    public void stopViewProgressTracking() {
        capturePlaybackSnapshot();
        if (viewProgressRunnable != null) {
            viewProgressHandler.removeCallbacks(viewProgressRunnable);
            viewProgressRunnable = null;
        }
    }

    private void checkPlaybackViewProgress() {
        if (isCurrentEpisodeMarkedViewed || callback == null) return;
        Player p = callback.getPlayer();
        if (p == null) return;

        long duration = p.getDuration();
        long currentPos = p.getCurrentPosition();

        if (duration > 0 && currentPos >= (long) (duration * 0.60)) {
            isCurrentEpisodeMarkedViewed = true;
            Log.d(TAG, "60% view threshold reached: " + currentPos + "/" + duration + "ms");

            String animeId = callback.getAnimeId();

            int playerId = 0;
            PlayersManager pm = callback.getPlayersManager();
            if (pm != null && pm.getCurrentPlayerData() != null) {
                playerId = pm.getCurrentPlayerData().getId();
            } else if (lastValidPlayer != null) {
                playerId = lastValidPlayer.getId();
            }

            if (animeId != null && !animeId.isEmpty() && playerId > 0) {
                Log.d(TAG, "Enqueuing VIEW task for animeId: " + animeId + ", playerId: " + playerId);
                OfflineSyncManager.getInstance(appContext).enqueueViewTask(animeId, playerId);
            }
        }
    }

    public void enableBookmarkButton() {
        if (callback == null) return;
        boolean isAuthOrOffline = callback.isOfflineMode() || (apiService != null && apiService.isAuthorized());
        float alpha = isAuthOrOffline ? 1.0f : 0.5f;
        ImageView bmBtn = callback.getBookmarkButton();
        if (bmBtn != null) {
            bmBtn.setEnabled(true);
            bmBtn.setClickable(true);
            bmBtn.setAlpha(alpha);
        }
        ImageView portraitBmBtn = callback.getPortraitBookmarkButton();
        if (portraitBmBtn != null) {
            portraitBmBtn.setEnabled(true);
            portraitBmBtn.setClickable(true);
            portraitBmBtn.setFocusable(true);
            portraitBmBtn.setAlpha(alpha);
        }
    }

    public void addBookmark() {
        if (callback == null) return;
        Log.d(TAG, "Add bookmark method called");

        EpisodesManager em = callback.getEpisodesManager();
        EpisodesListResponse.EpisodeItem currentEpisode = em != null ? em.getCurrentEpisode() : null;
        if (currentEpisode == null) {
            currentEpisode = lastValidEpisode;
        }
        if (currentEpisode == null || currentEpisode.getId() <= 0) {
            Log.e(TAG, "Current episode is null, cannot add bookmark");
            CustomToast.showWarning(context, "Не удалось добавить закладку: эпизод не выбран");
            return;
        }

        Player p = callback.getPlayer();
        long livePosition = p != null ? p.getCurrentPosition() : 0L;
        long currentPosition = livePosition > 0
                ? livePosition
                : getLastValidPositionMsForEpisode(currentEpisode.getId());
        final String timecode = ApiService.formatTimecode(currentPosition);

        if (callback.isOfflineMode()) {
            String animeId = callback.resolveOfflineAnimeId();
            DatabaseManager dbMgr = BookmarkSyncDispatcher.getInstance(context).getAppDatabaseManager();
            if (dbMgr == null && apiService != null) {
                dbMgr = apiService.getDatabaseManager();
            }

            if (animeId != null && !animeId.trim().isEmpty() && dbMgr != null) {
                final EpisodesListResponse.EpisodeItem savedEp = currentEpisode;
                final String finalAnimeId = animeId.trim();
                final DatabaseManager finalDbMgr = dbMgr;
                dbMgr.saveOfflineBookmark(
                        finalAnimeId,
                        savedEp.getId(),
                        savedEp.getNumber(),
                        timecode,
                        currentPosition,
                        () -> {
                            syncOfflineBookmarkWithApiOrWorker(finalAnimeId, savedEp, timecode, finalDbMgr);
                            callback.safeRunOnUiThread(() -> {
                                autoBookmarkSaved = true;
                                updateBookmarkButtonColor(true);

                                AnimeBookmarkResponse.BookmarkData offlineBookmark = buildBookmarkData(
                                        savedEp, savedEp.getId(), timecode, null, em != null ? em.getAnimeBookmark() : null);
                                if (em != null) {
                                    em.updateBookmarkInAdapter(offlineBookmark);
                                }

                                CustomToast.showSuccess(context, "Закладка сохранена (" + timecode + ")");
                            });
                        },
                        () -> callback.safeRunOnUiThread(() -> {
                            updateBookmarkButtonColor(false);
                            CustomToast.showWarning(context, "Не удалось добавить закладку");
                        })
                );
            } else {
                CustomToast.showWarning(context, "Не удалось добавить закладку");
            }
            return;
        }

        boolean authorized = (apiService != null && apiService.isAuthorized())
                || BookmarkSyncDispatcher.getInstance(context).isAuthorized();
        if (!authorized) {
            CustomToast.showWarning(context, "Без авторизации поставить закладку нельзя");
            return;
        }

        PlayersManager pm = callback.getPlayersManager();
        EpisodeResponse.PlayerData currentPlayer = pm != null ? pm.getCurrentPlayerData() : null;
        if (currentPlayer == null) {
            currentPlayer = lastValidPlayer;
        }

        String mediaSlug = callback.getMediaSlug();
        if (mediaSlug == null || mediaSlug.trim().isEmpty()) {
            Log.e(TAG, "Media slug is null, cannot add bookmark");
            CustomToast.showWarning(context, "Не удалось добавить закладку: не определено аниме");
            return;
        }

        Object effectiveStatus = currentWatchStatusId != null ? currentWatchStatusId : callback.getCurrentWatchStatusId();
        if (effectiveStatus == null && em != null && em.getAnimeBookmark() != null && em.getAnimeBookmark().getStatus() > 0) {
            effectiveStatus = em.getAnimeBookmark().getStatus();
        }

        BookmarkManager bmManager = (em != null && em.getBookmarkManager() != null)
                ? em.getBookmarkManager()
                : new BookmarkManager(context, apiService);

        final EpisodesListResponse.EpisodeItem savedEpisode = currentEpisode;
        final Object finalEffectiveStatus = effectiveStatus;

        bmManager.addBookmark(
                mediaSlug,
                currentPlayer,
                currentEpisode,
                currentPosition,
                effectiveStatus,
                new BookmarkManager.BookmarkAddCallback() {
                    @Override
                    public void onBookmarkAdded(int episodeId) {
                        updateBookmarkButtonColor(true);

                        callback.safeRunOnUiThread(() -> {
                            AnimeBookmarkResponse.BookmarkData updatedBookmark = buildBookmarkData(
                                    savedEpisode, episodeId, timecode, finalEffectiveStatus,
                                    em != null ? em.getAnimeBookmark() : null);
                            if (em != null) {
                                em.updateBookmarkInAdapter(updatedBookmark);
                            }
                            updateEpisodesListAfterBookmark(episodeId);
                        });
                    }

                    @Override
                    public void onBookmarkError(String error) {
                        updateBookmarkButtonColor(false);
                    }
                },
                true
        );
    }

    public void fetchAndApplyWatchStatus() {
        if (callback == null || callback.isOfflineMode() || apiService == null) return;
        String mediaSlug = callback.getMediaSlug();
        if (mediaSlug != null && !mediaSlug.isEmpty()) {
            apiService.fetchAnimeBookmark(mediaSlug, new ApiService.AnimeBookmarkCallback() {
                @Override
                public void onBookmarkReceived(AnimeBookmarkResponse response) {
                    if (response != null && response.getData() != null) {
                        int status = response.getData().getStatus();
                        if (status > 0) {
                            callback.safeRunOnUiThread(() -> updatePortraitWatchStatusUI(status));
                        }
                    }
                }

                @Override
                public void onError(String error) {
                    Log.d(TAG, "Error fetching watch status: " + error);
                }
            });
        }
    }

    public void showWatchStatusBottomSheet() {
        if (callback == null) return;
        if (apiService == null || !apiService.isAuthorized()) {
            CustomToast.showWarning(context, "Для изменения статуса просмотра необходимо авторизоваться");
            return;
        }
        if (callback.isOfflineMode()) {
            CustomToast.showInfo(context, "Смена статуса недоступна в офлайн режиме");
            return;
        }

        String mediaSlug = callback.getMediaSlug();
        if (mediaSlug == null || mediaSlug.isEmpty()) {
            CustomToast.showWarning(context, "Не удалось определить аниме для обновления статуса");
            return;
        }

        final String finalMediaSlug = mediaSlug;
        EpisodesManager em = callback.getEpisodesManager();
        WatchStatusBottomSheet bottomSheet = new WatchStatusBottomSheet(context, currentWatchStatusId, item -> {
            updatePortraitWatchStatusUI(item.getId());
            apiService.updateWatchStatus(finalMediaSlug, item.getId(), new ApiService.BookmarkCallback() {
                @Override
                public void onSuccess(String message) {
                    if (em != null && em.getBookmarkManager() != null) {
                        em.getBookmarkManager().invalidateCache(finalMediaSlug);
                    }
                    CustomToast.showSuccess(context, "Статус изменен: " + item.getLabel());
                }

                @Override
                public void onError(String error) {
                    CustomToast.showWarning(context, "Не удалось изменить статус просмотра");
                }
            });
        });
        bottomSheet.show();
    }

    public void autoSaveBookmark() {
        if (callback == null) return;

        capturePlaybackSnapshot();
        saveLatestViewOnExit();

        EpisodesManager em = callback.getEpisodesManager();
        EpisodesListResponse.EpisodeItem currentEpisode = (em != null && em.getCurrentEpisode() != null)
                ? em.getCurrentEpisode()
                : lastValidEpisode;
        if (currentEpisode == null || currentEpisode.getId() <= 0) return;

        Player p = callback.getPlayer();
        long livePos = p != null ? p.getCurrentPosition() : 0L;
        long currentPosition = livePos > 0
                ? livePos
                : getLastValidPositionMsForEpisode(currentEpisode.getId());

        boolean playbackReady = hasPlaybackStartedForCurrentEpisode || callback.hasRenderedFirstFrame();
        AnimeBookmarkResponse.BookmarkData existingBookmark = em != null ? em.getAnimeBookmark() : null;
        boolean switchedToNewEpisode = callback.hasUserSwitchedEpisode()
                && (existingBookmark == null || existingBookmark.getItemId() != currentEpisode.getId());

        if (currentPosition < 1000 && !(switchedToNewEpisode && playbackReady)) {
            return;
        }

        final long safePosition = Math.max(0L, currentPosition);
        final String timecode = ApiService.formatTimecode(safePosition);

        boolean isOffline = callback.isOfflineMode();
        if (isOffline) {
            String animeId = callback.resolveOfflineAnimeId();
            if (animeId == null || animeId.trim().isEmpty()) {
                animeId = lastValidOfflineAnimeId != null ? lastValidOfflineAnimeId : callback.getAnimeId();
            }
            if (animeId == null || animeId.trim().isEmpty()) {
                showAutoSaveErrorToast("Не удалось сохранить закладку");
                return;
            }
            DatabaseManager dbMgr = appContext != null
                    ? BookmarkSyncDispatcher.getInstance(appContext).getAppDatabaseManager()
                    : (apiService != null ? apiService.getDatabaseManager() : null);
            if (dbMgr != null) {
                if (lastAutoSavedEpisodeId == currentEpisode.getId() && timecode.equals(lastAutoSavedTimecode)) {
                    return;
                }
                lastAutoSavedEpisodeId = currentEpisode.getId();
                lastAutoSavedTimecode = timecode;
                final EpisodesListResponse.EpisodeItem savedEp = currentEpisode;
                final String finalAnimeId = animeId.trim();
                final DatabaseManager finalDbMgr = dbMgr;
                dbMgr.saveOfflineBookmark(
                        finalAnimeId,
                        savedEp.getId(),
                        savedEp.getNumber(),
                        timecode,
                        safePosition,
                        () -> {
                            autoBookmarkSaved = true;
                            callback.safeRunOnUiThread(() -> {
                                if (em != null) {
                                    AnimeBookmarkResponse.BookmarkData offlineBookmark = buildBookmarkData(
                                            savedEp, savedEp.getId(), timecode, null, em.getAnimeBookmark());
                                    em.updateBookmarkInAdapter(offlineBookmark);
                                    EpisodesListResponse.EpisodeItem activeEp = em.getCurrentEpisode();
                                    if (activeEp != null && activeEp.getId() == savedEp.getId()) {
                                        updateBookmarkButtonColor(true);
                                    }
                                }
                            });
                            syncOfflineBookmarkWithApiOrWorker(finalAnimeId, savedEp, timecode, finalDbMgr);
                        },
                        () -> {
                            lastAutoSavedEpisodeId = -1;
                            lastAutoSavedTimecode = null;
                            showAutoSaveErrorToast("Не удалось сохранить закладку");
                        }
                );
            } else {
                showAutoSaveErrorToast("Не удалось сохранить закладку");
            }
            return;
        }

        boolean authorized = (apiService != null && apiService.isAuthorized())
                || (appContext != null && BookmarkSyncDispatcher.getInstance(appContext).isAuthorized());
        if (!authorized) {
            return;
        }

        String mediaSlug = callback.getMediaSlug();
        if (mediaSlug == null || mediaSlug.trim().isEmpty()) {
            mediaSlug = lastValidMediaSlug;
        }
        if (mediaSlug == null || mediaSlug.trim().isEmpty()) {
            String animeUrl = callback.getAnimeUrl();
            mediaSlug = (animeUrl != null && !animeUrl.isEmpty()) ? ApiService.extractMediaSlugFromUrl(animeUrl) : null;
        }
        if (mediaSlug == null || mediaSlug.trim().isEmpty()) {
            showAutoSaveErrorToast("Не удалось сохранить закладку: не определено аниме");
            return;
        }

        PlayersManager pm = callback.getPlayersManager();
        EpisodeResponse.PlayerData currentPlayer = (pm != null && pm.getCurrentPlayerData() != null)
                ? pm.getCurrentPlayerData()
                : lastValidPlayer;

        if (lastAutoSavedEpisodeId == currentEpisode.getId() && timecode.equals(lastAutoSavedTimecode)) {
            return;
        }
        lastAutoSavedEpisodeId = currentEpisode.getId();
        lastAutoSavedTimecode = timecode;

        Object statusId = currentWatchStatusId != null ? currentWatchStatusId : callback.getCurrentWatchStatusId();
        if (statusId == null && existingBookmark != null && existingBookmark.getStatus() > 0) {
            statusId = existingBookmark.getStatus();
        }

        BookmarkManager bmManager = (em != null && em.getBookmarkManager() != null)
                ? em.getBookmarkManager()
                : (appContext != null ? new BookmarkManager(appContext, apiService) : null);
        if (bmManager == null) {
            lastAutoSavedEpisodeId = -1;
            lastAutoSavedTimecode = null;
            return;
        }

        final EpisodesListResponse.EpisodeItem savedAutoEpisode = currentEpisode;
        final Object finalAutoStatusId = statusId;

        bmManager.addBookmark(
                mediaSlug,
                currentPlayer,
                currentEpisode,
                safePosition,
                statusId,
                new BookmarkManager.BookmarkAddCallback() {
                    @Override
                    public void onBookmarkAdded(int episodeId) {
                        autoBookmarkSaved = true;
                        callback.safeRunOnUiThread(() -> {
                            if (em != null) {
                                AnimeBookmarkResponse.BookmarkData updatedBookmark = buildBookmarkData(
                                        savedAutoEpisode, episodeId, timecode, finalAutoStatusId, em.getAnimeBookmark());
                                em.updateBookmarkInAdapter(updatedBookmark);
                                EpisodesListResponse.EpisodeItem activeEp = em.getCurrentEpisode();
                                if (activeEp != null && activeEp.getId() == episodeId) {
                                    updateBookmarkButtonColor(true);
                                }
                            }
                        });
                    }

                    @Override
                    public void onBookmarkError(String error) {
                        Log.e(TAG, "Failed to auto-save bookmark: " + error);
                        lastAutoSavedEpisodeId = -1;
                        lastAutoSavedTimecode = null;
                    }
                },
                false
        );
    }

    private void syncOfflineBookmarkWithApiOrWorker(String animeId,
                                                    EpisodesListResponse.EpisodeItem episode,
                                                    String timecode,
                                                    DatabaseManager dbMgr) {
        Context effectiveCtx = this.appContext != null ? this.appContext : this.context;
        if (effectiveCtx == null || episode == null) {
            return;
        }
        boolean authorized = (apiService != null && apiService.isAuthorized())
                || BookmarkSyncDispatcher.getInstance(effectiveCtx).isAuthorized();
        if (!authorized) {
            return;
        }

        int parsedEpNumber = parseEpisodeNumber(episode.getNumber());
        DownloadedEpisodeEntity downloadedEp = dbMgr != null
                ? dbMgr.findDownloadedEpisode(animeId, episode.getId(), episode.getNumber(), null)
                : null;
        int realEpisodeId = (downloadedEp != null)
                ? (downloadedEp.getEpisodeId() > 0 ? downloadedEp.getEpisodeId() : 0)
                : (episode.getId() > 0 ? episode.getId() : 0);
        int resolvedTeamId = (downloadedEp != null && downloadedEp.getTeamId() > 0)
                ? downloadedEp.getTeamId()
                : 0;

        String mediaSlug = callback != null ? callback.getMediaSlug() : null;
        if (mediaSlug == null || mediaSlug.trim().isEmpty()) {
            mediaSlug = lastValidMediaSlug;
        }
        Object statusId = currentWatchStatusId != null
                ? currentWatchStatusId
                : (callback != null ? callback.getCurrentWatchStatusId() : null);

        OfflineSyncManager.getInstance(effectiveCtx).handleOfflinePlayerBookmark(
                animeId,
                mediaSlug,
                realEpisodeId,
                resolvedTeamId,
                parsedEpNumber,
                timecode,
                statusId
        );
    }

    private static int parseEpisodeNumber(@Nullable String rawNumber) {
        if (rawNumber == null || rawNumber.trim().isEmpty()) {
            return 1;
        }
        try {
            int parsed = Integer.parseInt(rawNumber.trim());
            if (parsed > 0) return parsed;
        } catch (NumberFormatException ignored) {
            String digits = rawNumber.replaceAll("[^0-9]", "");
            if (!digits.isEmpty()) {
                try {
                    int parsed = Integer.parseInt(digits);
                    if (parsed > 0) return parsed;
                } catch (NumberFormatException ignored2) {}
            }
        }
        return 1;
    }

    private void showAutoSaveErrorToast(String message) {
        final Context ctx = this.appContext != null ? this.appContext : this.context;
        if (ctx == null) return;
        viewProgressHandler.post(() -> CustomToast.showWarning(ctx, message));
    }

    public void saveLatestViewOnExit() {
        if (callback != null) {
            callback.saveLatestViewOnExit();
        }
    }

    public void updateBookmarkButtonColor(boolean isBookmarked) {
        if (callback == null) return;
        callback.safeRunOnUiThread(() -> {
            boolean isAuthOrOffline = callback.isOfflineMode() || (apiService != null && apiService.isAuthorized());
            float alpha = isAuthOrOffline ? 1.0f : 0.5f;

            ImageView bmBtn = callback.getBookmarkButton();
            if (bmBtn != null) {
                bmBtn.setEnabled(true);
                bmBtn.setClickable(true);
                bmBtn.setAlpha(alpha);
                int targetColor = isBookmarked ? context.getResources().getColor(R.color.ds_bookmark_accent) : context.getResources().getColor(R.color.ds_player_text_primary);
                animateImageColorFilter(bmBtn, targetColor);
            }

            ImageView portraitBmBtn = callback.getPortraitBookmarkButton();
            if (portraitBmBtn != null) {
                portraitBmBtn.setEnabled(true);
                portraitBmBtn.setClickable(true);
                portraitBmBtn.setFocusable(true);
                portraitBmBtn.setAlpha(alpha);
                int targetColor = isBookmarked ? context.getResources().getColor(R.color.ds_bookmark_accent) : context.getResources().getColor(R.color.ds_icon_primary);
                animateImageColorFilter(portraitBmBtn, targetColor);
            }
        });
    }

    private AnimeBookmarkResponse.BookmarkData buildBookmarkData(
            @Nullable EpisodesListResponse.EpisodeItem episode,
            int episodeId,
            @Nullable String timecode,
            @Nullable Object statusObj,
            @Nullable AnimeBookmarkResponse.BookmarkData existingBookmark) {
        AnimeBookmarkResponse.BookmarkData data = new AnimeBookmarkResponse.BookmarkData();
        data.setItemId(episodeId);
        data.setProgress(timecode);

        int resolvedStatus = 0;
        if (statusObj instanceof Number) {
            resolvedStatus = ((Number) statusObj).intValue();
        } else if (statusObj != null) {
            try {
                resolvedStatus = Integer.parseInt(statusObj.toString().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        if (resolvedStatus <= 0 && existingBookmark != null && existingBookmark.getStatus() > 0) {
            resolvedStatus = existingBookmark.getStatus();
        }
        if (resolvedStatus > 0) {
            data.setStatus(resolvedStatus);
        }

        if (episode != null || episodeId > 0) {
            AnimeBookmarkResponse.ItemData itemData = new AnimeBookmarkResponse.ItemData();
            itemData.setId(episodeId > 0 ? episodeId : (episode != null ? episode.getId() : 0));
            if (episode != null && episode.getNumber() != null) {
                itemData.setNumber(episode.getNumber());
            }
            data.setItem(itemData);
        }
        return data;
    }

    public void updateEpisodesListAfterBookmark() {
        updateEpisodesListAfterBookmark(-1);
    }

    public void updateEpisodesListAfterBookmark(int expectedEpisodeId) {
        if (callback == null) return;
        callback.safeRunOnUiThread(() -> {
            EpisodesManager em = callback.getEpisodesManager();
            if (em == null) return;

            if (callback.isOfflineMode()) {
                final String animeId = callback.resolveOfflineAnimeId();
                final DatabaseManager dbMgr = (apiService != null) ? apiService.getDatabaseManager() : null;
                if (animeId != null && dbMgr != null) {
                    DB_EXECUTOR.execute(() -> {
                        try {
                            OfflineBookmarkEntity bm = dbMgr.getOfflineBookmarkSync(animeId);
                            if (bm == null) return;
                            AnimeBookmarkResponse.BookmarkData bookmarkData = new AnimeBookmarkResponse.BookmarkData();
                            bookmarkData.setItemId(bm.getEpisodeId());
                            bookmarkData.setProgress(bm.getTimecode());
                            if (bm.getEpisodeNumber() != null) {
                                AnimeBookmarkResponse.ItemData itemData = new AnimeBookmarkResponse.ItemData();
                                itemData.setId(bm.getEpisodeId());
                                itemData.setNumber(bm.getEpisodeNumber());
                                bookmarkData.setItem(itemData);
                            }
                            ProgressCallback cb = this.callback;
                            if (cb != null) {
                                cb.safeRunOnUiThread(() -> {
                                    EpisodesManager currentEm = cb.getEpisodesManager();
                                    if (currentEm != null) {
                                        currentEm.updateBookmarkInAdapter(bookmarkData);
                                    }
                                });
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "Error loading offline bookmark for episodes list", e);
                        }
                    });
                }
                return;
            }

            String mediaSlug = callback.getMediaSlug();
            if (mediaSlug != null && !mediaSlug.isEmpty()) {
                em.getBookmarkManager().fetchAnimeBookmark(mediaSlug, new BookmarkManager.AnimeBookmarkCallback() {
                    @Override
                    public void onBookmarkReceived(AnimeBookmarkResponse response) {
                        callback.safeRunOnUiThread(() -> {
                            if (response != null && response.getData() != null) {
                                AnimeBookmarkResponse.BookmarkData fetched = response.getData();
                                if (expectedEpisodeId > 0) {
                                    int fetchedEpId = fetched.getItemId();
                                    if (fetchedEpId <= 0 && fetched.getItem() != null) {
                                        fetchedEpId = fetched.getItem().getId();
                                    }
                                    if (fetchedEpId > 0 && fetchedEpId != expectedEpisodeId) {
                                        Log.w(TAG, "Ignoring stale bookmark response for ep " + fetchedEpId
                                                + " while expected ep " + expectedEpisodeId);
                                        return;
                                    }
                                }
                                em.updateBookmarkInAdapter(fetched);
                            }
                        });
                    }

                    @Override
                    public void onError(String error) {
                        Log.e(TAG, "Failed to update bookmark in episodes list: " + error);
                    }
                });
            }
        });
    }

    private static class ColorAnimHolder {
        int color;
        ValueAnimator animator;
    }

    private void animateImageColorFilter(ImageView imageView, int targetColor) {
        if (imageView == null) return;
        ColorAnimHolder holder = (ColorAnimHolder) imageView.getTag();
        if (holder == null) {
            holder = new ColorAnimHolder();
            holder.color = targetColor;
            imageView.setTag(holder);
            imageView.setColorFilter(targetColor);
            return;
        }

        if (holder.animator != null) {
            holder.animator.cancel();
            holder.animator = null;
        }

        if (holder.color == targetColor) {
            imageView.setColorFilter(targetColor);
            return;
        }

        final ColorAnimHolder finalHolder = holder;
        ValueAnimator anim = ValueAnimator.ofObject(new ArgbEvaluator(), holder.color, targetColor);
        anim.setDuration(220);
        anim.addUpdateListener(animation -> {
            int val = (int) animation.getAnimatedValue();
            finalHolder.color = val;
            imageView.setColorFilter(val);
        });
        holder.animator = anim;
        anim.start();
    }

    public void saveLatestViewOnExit(
            AnimeInfoResponse currentAnimeInfo,
            String currentAnimeId,
            String animeUrl,
            String intentAnimeTitle,
            EpisodesListResponse.EpisodeItem currentEpisode,
            EpisodeResponse.PlayerData currentPlayer,
            long currentPosition,
            long duration
    ) {
        EpisodesListResponse.EpisodeItem ep = currentEpisode != null ? currentEpisode : lastValidEpisode;
        if (context == null || ep == null) return;

        long effectivePos = currentPosition > 0 ? currentPosition : getLastValidPositionMsForEpisode(ep.getId());
        long effectiveDur = duration > 0 ? duration : getLastValidDurationMsForEpisode(ep.getId());
        if (effectivePos < 1000) return;

        EpisodeResponse.PlayerData effPlayer = currentPlayer != null ? currentPlayer : lastValidPlayer;

        try {
            final Context targetCtx = appContext != null ? appContext : context;
            final String effectiveAnimeId = firstNonEmpty(
                    currentAnimeId,
                    lastValidOfflineAnimeId,
                    callback != null ? callback.resolveOfflineAnimeId() : null,
                    callback != null ? callback.getAnimeId() : null
            );
            final String activeAnimeUrl = (animeUrl != null && !animeUrl.trim().isEmpty())
                    ? animeUrl
                    : (callback != null ? callback.getAnimeUrl() : null);

            final String rawSlug = firstNonEmpty(
                    lastValidMediaSlug,
                    callback != null ? callback.getMediaSlug() : null,
                    activeAnimeUrl != null ? ApiService.extractMediaSlugFromUrl(activeAnimeUrl) : null,
                    (effectiveAnimeId != null && effectiveAnimeId.contains("--")) ? effectiveAnimeId : null
            );
            String parsedNumericId = OfflineSyncManager.extractNumericAnimeId(
                    firstNonEmpty(rawSlug, effectiveAnimeId, activeAnimeUrl)
            );
            int parsedAnimeIdInt = 0;
            if (parsedNumericId != null) {
                try { parsedAnimeIdInt = Integer.parseInt(parsedNumericId); } catch (Exception ignored) {}
            } else if (effectiveAnimeId != null) {
                String extractedNumeric = VideoUrlHelper.extractAnimeId(effectiveAnimeId);
                if (extractedNumeric != null) {
                    try { parsedAnimeIdInt = Integer.parseInt(extractedNumeric); } catch (Exception ignored) {}
                    parsedNumericId = extractedNumeric;
                }
            }
            final String numericIdStr = parsedNumericId;
            final int animeIdInt = parsedAnimeIdInt;

            final AnimeInfoResponse.Data resolvedAnimeData = (currentAnimeInfo != null && currentAnimeInfo.getData() != null)
                    ? currentAnimeInfo.getData()
                    : findCachedAnimeData(rawSlug, effectiveAnimeId, numericIdStr);

            final DatabaseManager dbMgr = targetCtx != null
                    ? DatabaseManager.getInstance(targetCtx)
                    : (apiService != null ? apiService.getDatabaseManager() : null);

            final int episodeIdSnapshot = ep.getId();
            final String episodeNumberSnapshot = ep.getNumber();
            final int teamIdSnapshot = (effPlayer != null && effPlayer.getTeam() != null) ? effPlayer.getTeam().getId() : 0;
            final int transTypeSnapshot = (effPlayer != null && effPlayer.getTranslationType() != null) ? effPlayer.getTranslationType().getId() : 1;
            final String playerNameSnapshot = (effPlayer != null && effPlayer.getPlayer() != null && !effPlayer.getPlayer().trim().isEmpty())
                    ? effPlayer.getPlayer().trim()
                    : null;
            final String titleSnapshot = intentAnimeTitle;
            final long posSnapshot = effectivePos;
            final long durSnapshot = effectiveDur;

            DB_EXECUTOR.execute(() -> {
                try {
                    DownloadedAnimeEntity downloadedAnime = null;
                    DownloadedEpisodeEntity downloadedEpisode = null;
                    if (dbMgr != null) {
                        if (effectiveAnimeId != null) {
                            downloadedAnime = dbMgr.getDownloadedAnimeSync(effectiveAnimeId);
                            downloadedEpisode = dbMgr.findDownloadedEpisode(effectiveAnimeId, episodeIdSnapshot, episodeNumberSnapshot, null);
                        }
                        if (downloadedAnime == null && numericIdStr != null) {
                            downloadedAnime = dbMgr.getDownloadedAnimeSync(numericIdStr);
                        }
                        if (downloadedEpisode == null && numericIdStr != null) {
                            downloadedEpisode = dbMgr.findDownloadedEpisode(numericIdStr, episodeIdSnapshot, episodeNumberSnapshot, null);
                        }
                    }

                    JsonObject viewObj = new JsonObject();
                    JsonObject mediaObj;

                    if (resolvedAnimeData != null) {
                        mediaObj = LatestViewsManager.buildMediaObjectFromAnimeInfo(resolvedAnimeData);
                        LatestViewsManager.cacheMediaFromAnimeInfo(targetCtx, resolvedAnimeData);
                    } else {
                        mediaObj = new JsonObject();
                        mediaObj.addProperty("id", animeIdInt);

                        String bestTitle = firstNonPlaceholderTitle(
                                titleSnapshot,
                                downloadedAnime != null ? downloadedAnime.getTitle() : null,
                                downloadedEpisode != null ? downloadedEpisode.getAnimeTitle() : null
                        );
                        mediaObj.addProperty("name", bestTitle != null ? bestTitle : "");
                        mediaObj.addProperty("rus_name", bestTitle != null ? bestTitle : "");
                        mediaObj.addProperty("eng_name", "");

                        String slugUrlStr = firstNonEmpty(
                                rawSlug,
                                numericIdStr,
                                effectiveAnimeId
                        );
                        String safeSlugUrl = slugUrlStr != null ? slugUrlStr : "";
                        String safeSlug = "";
                        if (safeSlugUrl.contains("--")) {
                            String[] parts = safeSlugUrl.split("--", 2);
                            if (parts.length > 1) safeSlug = parts[1];
                        } else if (!safeSlugUrl.isEmpty() && !safeSlugUrl.matches("^\\d+$") && !"anime".equalsIgnoreCase(safeSlugUrl)) {
                            safeSlug = safeSlugUrl;
                        }
                        mediaObj.addProperty("slug", safeSlug);
                        mediaObj.addProperty("slug_url", safeSlugUrl);

                        JsonObject coverObj = new JsonObject();
                        String downloadedPoster = downloadedAnime != null ? downloadedAnime.getPosterUrl() : null;
                        String normalizedPoster = LatestViewsManager.normalizeRemoteCoverUrl(downloadedPoster);
                        if (normalizedPoster != null) {
                            coverObj.addProperty("default", normalizedPoster);
                            coverObj.addProperty("md", normalizedPoster);
                            coverObj.addProperty("thumbnail", normalizedPoster);
                            LatestViewsManager.cacheMediaFromPosterUrl(targetCtx, safeSlugUrl, bestTitle, normalizedPoster);
                        }
                        mediaObj.add("cover", coverObj);
                        mediaObj.addProperty("site", 5);
                        mediaObj.addProperty("model", "anime");

                        JsonObject cachedMedia = LatestViewsManager.findCachedMedia(
                                targetCtx, rawSlug, effectiveAnimeId, numericIdStr
                        );
                        if (cachedMedia != null) {
                            mediaObj = LatestViewsManager.mergeMediaObjects(mediaObj, cachedMedia);
                        }
                    }
                    viewObj.add("media", mediaObj);

                    int resolvedEpisodeId = episodeIdSnapshot;
                    if (downloadedEpisode != null && downloadedEpisode.getEpisodeId() > 0) {
                        resolvedEpisodeId = downloadedEpisode.getEpisodeId();
                    }

                    JsonObject itemObj = new JsonObject();
                    itemObj.addProperty("id", resolvedEpisodeId);
                    itemObj.addProperty("number", episodeNumberSnapshot != null ? episodeNumberSnapshot : "1");
                    viewObj.add("item", itemObj);

                    JsonObject progressObj = new JsonObject();
                    progressObj.addProperty("current", ApiService.formatTimecode(posSnapshot));
                    progressObj.addProperty("total", ApiService.formatTimecode(durSnapshot));
                    double percent = durSnapshot > 0 ? (double) Math.round((posSnapshot * 100.0 / durSnapshot) * 100.0) / 100.0 : 0.0;
                    progressObj.addProperty("percent", percent);
                    viewObj.add("progress", progressObj);

                    JsonObject metaObj = new JsonObject();
                    String playerStr;
                    if (playerNameSnapshot != null) {
                        playerStr = playerNameSnapshot;
                    } else if (downloadedEpisode != null && downloadedEpisode.getPlayerType() != null
                            && !downloadedEpisode.getPlayerType().trim().isEmpty()) {
                        String pt = downloadedEpisode.getPlayerType().trim();
                        playerStr = "kodik".equalsIgnoreCase(pt) ? "Kodik" : "Animelib";
                    } else {
                        playerStr = "Animelib";
                    }

                    metaObj.addProperty("team", teamIdSnapshot);
                    metaObj.addProperty("translation_type", transTypeSnapshot);
                    metaObj.addProperty("player", playerStr);
                    metaObj.addProperty("episode", resolvedEpisodeId);
                    viewObj.add("meta", metaObj);

                    LatestViewsManager.saveLatestView(targetCtx, viewObj);
                    if (LatestViewsManager.hasIncompleteEntries(targetCtx)) {
                        LatestViewsManager.enrichIncompleteLatestViewsAsync(targetCtx, null);
                    }
                    String loggedName = mediaObj.has("name") ? mediaObj.get("name").getAsString() : "";
                    Log.d(TAG, "Saved latest-view on exit for media: " + loggedName);
                } catch (Exception e) {
                    Log.e(TAG, "Error saving latest view on exit (async)", e);
                }
            });

        } catch (Exception e) {
            Log.e(TAG, "Error saving latest view on exit", e);
        }
    }

    @Nullable
    private static AnimeInfoResponse.Data findCachedAnimeData(String... keys) {
        if (keys == null) return null;
        for (String key : keys) {
            if (key == null || key.trim().isEmpty()) continue;
            AnimeInfoResponse cached = ApiCacheManager.ANIME_INFO.getStale(key.trim().toLowerCase(Locale.ROOT));
            if (cached != null && cached.getData() != null) {
                return cached.getData();
            }
        }
        return null;
    }

    @Nullable
    private static String firstNonEmpty(String... candidates) {
        if (candidates == null) return null;
        for (String candidate : candidates) {
            if (candidate != null && !candidate.trim().isEmpty()) {
                return candidate.trim();
            }
        }
        return null;
    }

    @Nullable
    private static String firstNonPlaceholderTitle(String... candidates) {
        if (candidates == null) return null;
        for (String candidate : candidates) {
            if (candidate != null && !LatestViewsManager.isPlaceholderTitle(candidate)) {
                return candidate.trim();
            }
        }
        return null;
    }
}
