package com.example.animelib.controllers;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.util.Log;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;

import com.example.animelib.api.ApiService;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.data.entity.OfflineBookmarkEntity;
import com.example.animelib.managers.EpisodesManager;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.models.AnimeBookmarkResponse;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.util.AutoQualityHelper;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.SkeletonHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Контроллер офлайн-режима и бесшовного воспроизведения скачанных серий
 * как в полностью автономном режиме, так и при наличии интернета с фоновой синхронизацией озвучек.
 */
public class PlayerOfflineController {

    private static final String TAG = "PlayerOfflineCtrl";

    public interface OfflineHost {
        Intent getIntent();
        String getCurrentAnimeId();
        void setCurrentAnimeId(String animeId);
        void setAutoPlayOnPrepare(boolean autoPlayOnPrepare);
        boolean isAutoPlayOnPrepare();
        ApiService getApiService();
        DatabaseManager getDatabaseManager();
        ExecutorService getExecutor();
        EpisodesManager getEpisodesManager();
        PlayersManager getPlayersManager();
        PlayerUIBinder getUiBinder();
        PlayerPlaybackController getPlaybackController();
        PlayerControlsOverlayManager getControlsOverlayManager();
        PlayerQualityController getQualityController();
        PlayerVideoResolverController getVideoResolverController();
        PlayerEpisodesController getEpisodesController();
        PlayerProgressController getProgressController();
        PlayerCommentsController getCommentsController();
        PlayerAnimeInfoController getAnimeInfoController();
        AppSplashController getSplashScreenController();
        PlayerPanelsController getPanelsController();
        PlayerDownloadController getDownloadController();
        PlayerSubtitlesController getSubtitlesController();
        PlayerPortraitController getPortraitController();
        @Nullable com.example.animelib.managers.TimecodeManager getTimecodeManager();
        void markAnimeInfoLoaded();
        void markEpisodeAndVoiceoversLoaded();
        void showLoading(String message);
        void hideLoading();
        void updateControllerAutoHide();
        void safeRunOnUiThread(Runnable runnable);
        void finishActivity();
    }

    private final Activity activity;
    private final OfflineHost host;

    private boolean isOfflineMode = false;
    private boolean isFirstOfflineLaunch = true;
    private final Map<String, DownloadedEpisodeEntity> offlineEpisodesMap = new HashMap<>();
    @Nullable private volatile DownloadedEpisodeEntity activeOfflineEpisode = null;
    private volatile boolean isSyncingPlayerData = false;

    public PlayerOfflineController(Activity activity, OfflineHost host) {
        this.activity = activity;
        this.host = host;
    }

    public boolean isOfflineMode() {
        return isOfflineMode;
    }

    public void setOfflineMode(boolean offlineMode) {
        this.isOfflineMode = offlineMode;
    }

    public boolean isFirstOfflineLaunch() {
        return isFirstOfflineLaunch;
    }

    public void setFirstOfflineLaunch(boolean firstOfflineLaunch) {
        this.isFirstOfflineLaunch = firstOfflineLaunch;
    }

    public void resetForNewAnime() {
        isOfflineMode = false;
        isFirstOfflineLaunch = true;
        offlineEpisodesMap.clear();
        activeOfflineEpisode = null;
    }

    @Nullable
    public DownloadedEpisodeEntity getOfflineEpisode(@Nullable EpisodesListResponse.EpisodeItem episode) {
        if (episode == null) return null;
        DownloadedEpisodeEntity offlineEp = offlineEpisodesMap.get(episode.getNumber());
        if (offlineEp == null) {
            offlineEp = offlineEpisodesMap.get(String.valueOf(episode.getId()));
        }
        return offlineEp;
    }

    @Nullable
    public DownloadedEpisodeEntity getDownloadedEpisodeForActive() {
        PlayerDownloadController downloadCtrl = host.getDownloadController();
        if (downloadCtrl == null) return null;
        Intent intent = host.getIntent();
        String animeId = host.getCurrentAnimeId() != null
                ? host.getCurrentAnimeId()
                : (intent != null ? intent.getStringExtra("EXTRA_ANIME_ID") : null);
        String localPath = intent != null ? intent.getStringExtra("EXTRA_LOCAL_FILE_PATH") : null;
        return downloadCtrl.getDownloadedEpisodeForActive(animeId, host.getEpisodesManager(), host.getPlayersManager(), localPath);
    }

    public boolean hasValidDownloadedFile(@Nullable DownloadedEpisodeEntity downloadedEp) {
        if (downloadedEp == null || downloadedEp.getLocalFilePath() == null) return false;
        File f = new File(downloadedEp.getLocalFilePath());
        return f.exists() && f.length() > 0;
    }

    public boolean isSyntheticPlayerData(@Nullable EpisodeResponse.PlayerData pd) {
        return PlayerMetadataHelper.isSyntheticPlayerData(pd);
    }

    @Nullable
    private String resolveCurrentAnimeId() {
        Intent intent = host.getIntent();
        String currentAnimeId = host.getCurrentAnimeId();
        if (currentAnimeId != null && !currentAnimeId.isEmpty()) {
            return currentAnimeId;
        }
        return intent != null ? intent.getStringExtra("EXTRA_ANIME_ID") : null;
    }

    private List<DownloadedEpisodeEntity> getValidDownloadedEpisodesForAnime(@Nullable String animeId) {
        List<DownloadedEpisodeEntity> valid = new ArrayList<>();
        if (animeId == null || animeId.isEmpty()) return valid;
        DatabaseManager dbMgr = host.getDatabaseManager();
        if (dbMgr == null && host.getApiService() != null) {
            dbMgr = host.getApiService().getDatabaseManager();
        }
        if (dbMgr == null) return valid;
        List<DownloadedEpisodeEntity> all = dbMgr.getEpisodesForAnimeSync(animeId);
        if (all != null) {
            for (DownloadedEpisodeEntity ep : all) {
                if (hasValidDownloadedFile(ep)) {
                    valid.add(ep);
                }
            }
        }
        return valid;
    }

    public List<DownloadedEpisodeEntity> getValidDownloadedEpisodesForCurrentAnime() {
        return getValidDownloadedEpisodesForAnime(resolveCurrentAnimeId());
    }

    @Nullable
    public DownloadedEpisodeEntity findDownloadedEpisodeForPlayer(@Nullable EpisodeResponse.PlayerData playerData) {
        EpisodesManager episodesManager = host.getEpisodesManager();
        EpisodesListResponse.EpisodeItem activeEp = episodesManager != null ? episodesManager.getCurrentEpisode() : null;
        if (activeEp == null) return null;
        List<DownloadedEpisodeEntity> valid = getValidDownloadedEpisodesForAnime(resolveCurrentAnimeId());
        return PlayerDownloadController.findDownloadedEpisodeForVoiceover(valid, activeEp, playerData);
    }

    @Nullable
    public DownloadedEpisodeEntity findDownloadedEpisodeForEpisodeStart(@Nullable EpisodesListResponse.EpisodeItem episode) {
        if (episode == null) return null;
        List<DownloadedEpisodeEntity> valid = getValidDownloadedEpisodesForAnime(resolveCurrentAnimeId());
        PlayersManager pm = host.getPlayersManager();
        EpisodeResponse.PlayerData currentPd = pm != null ? pm.getCurrentPlayerData() : null;
        PlayerDownloadController downloadCtrl = host.getDownloadController();
        if (downloadCtrl != null) {
            return downloadCtrl.getDownloadedEpisodeForEpisodeStart(valid, episode, currentPd);
        }
        return PlayerDownloadController.findDownloadedEpisodeForVoiceover(valid, episode, currentPd);
    }

    @Nullable
    public EpisodeResponse.PlayerData findExactOnlinePlayerForDownloaded(
            List<EpisodeResponse.PlayerData> allPlayers,
            @Nullable DownloadedEpisodeEntity downloadedEp) {
        if (allPlayers == null || allPlayers.isEmpty() || downloadedEp == null) return null;
        int targetPlayerId = downloadedEp.getPlayerId();
        int targetTeamId = downloadedEp.getTeamId();
        String targetTeam = downloadedEp.getTeamName() != null ? downloadedEp.getTeamName().trim() : "";
        String targetType = downloadedEp.getPlayerType() != null ? downloadedEp.getPlayerType().trim() : "";

        if (targetPlayerId > 0) {
            for (EpisodeResponse.PlayerData p : allPlayers) {
                if (p == null) continue;
                boolean typeOk = targetType.isEmpty() || p.getPlayer() == null
                        || targetType.equalsIgnoreCase(p.getPlayer().trim());
                if (p.getId() == targetPlayerId && typeOk) {
                    return p;
                }
            }
        }

        if (targetTeamId > 0) {
            if (!targetType.isEmpty()) {
                for (EpisodeResponse.PlayerData p : allPlayers) {
                    if (p == null || p.getTeam() == null) continue;
                    if (p.getTeam().getId() == targetTeamId
                            && p.getPlayer() != null && targetType.equalsIgnoreCase(p.getPlayer().trim())) {
                        return p;
                    }
                }
            }
            for (EpisodeResponse.PlayerData p : allPlayers) {
                if (p == null || p.getTeam() == null) continue;
                if (p.getTeam().getId() == targetTeamId) {
                    return p;
                }
            }
        }

        if (targetTeam.isEmpty()) return null;

        if (!targetType.isEmpty()) {
            for (EpisodeResponse.PlayerData p : allPlayers) {
                if (p == null) continue;
                int pTeamId = p.getTeam() != null ? p.getTeam().getId() : 0;
                if (targetTeamId > 0 && pTeamId > 0 && pTeamId != targetTeamId) continue;
                String teamName = (p.getTeam() != null && p.getTeam().getName() != null)
                        ? p.getTeam().getName().trim() : null;
                if (teamName != null && targetTeam.equalsIgnoreCase(teamName)
                        && p.getPlayer() != null && targetType.equalsIgnoreCase(p.getPlayer().trim())) {
                    return p;
                }
            }
        }
        for (EpisodeResponse.PlayerData p : allPlayers) {
            if (p == null) continue;
            int pTeamId = p.getTeam() != null ? p.getTeam().getId() : 0;
            if (targetTeamId > 0 && pTeamId > 0 && pTeamId != targetTeamId) continue;
            String teamName = (p.getTeam() != null && p.getTeam().getName() != null)
                    ? p.getTeam().getName().trim() : null;
            if (teamName != null && targetTeam.equalsIgnoreCase(teamName)) {
                return p;
            }
        }
        return null;
    }

    @Nullable
    public EpisodeResponse.PlayerData findMatchingOnlinePlayerForDownloaded(
            List<EpisodeResponse.PlayerData> allPlayers,
            @Nullable DownloadedEpisodeEntity downloadedEp) {
        int targetPlayerId = downloadedEp != null ? downloadedEp.getPlayerId() : 0;
        int targetTeamId = downloadedEp != null ? downloadedEp.getTeamId() : 0;
        String targetTeam = downloadedEp != null ? downloadedEp.getTeamName() : null;
        String targetType = downloadedEp != null ? downloadedEp.getPlayerType() : null;
        return PlayerMetadataHelper.findMatchingOnlinePlayerForDownloaded(
                allPlayers, targetPlayerId, targetTeamId, targetTeam, targetType);
    }

    public EpisodeResponse.PlayerData createSyntheticPlayerDataForDownloaded(@Nullable DownloadedEpisodeEntity downloadedEp) {
        String playerType = downloadedEp != null ? downloadedEp.getPlayerType() : "animelib";
        String teamName = downloadedEp != null ? downloadedEp.getTeamName() : "Офлайн";
        int playerId = downloadedEp != null ? downloadedEp.getPlayerId() : 0;
        int teamId = downloadedEp != null ? downloadedEp.getTeamId() : 0;
        EpisodeResponse.PlayerData pd = PlayerMetadataHelper.createSyntheticPlayerData(playerType, teamName, playerId, teamId);
        if (downloadedEp != null) {
            if (downloadedEp.getTranslationType() != null && !downloadedEp.getTranslationType().trim().isEmpty()) {
                EpisodeResponse.TranslationType tt = new EpisodeResponse.TranslationType();
                tt.setLabel(downloadedEp.getTranslationType().trim());
                pd.setTranslationType(tt);
            }
            List<EpisodeResponse.TimecodeData> offlineTimecodes =
                    com.example.animelib.models.OfflineEpisodeMetadata.parseTimecodesJson(downloadedEp.getTimecodesJson());
            if (!offlineTimecodes.isEmpty()) {
                pd.setTimecode(offlineTimecodes);
            }
        }
        return pd;
    }

    public List<String> getQualitiesWithDownloadedOption(List<String> onlineQualities) {
        PlayerDownloadController downloadCtrl = host.getDownloadController();
        if (downloadCtrl != null) {
            return downloadCtrl.getQualitiesWithDownloadedOption(onlineQualities, getDownloadedEpisodeForActive());
        }
        return onlineQualities != null ? onlineQualities : new ArrayList<>();
    }

    public boolean isPlayingDownloadedVideo() {
        if (isOfflineMode) {
            return true;
        }
        PlayerQualityController qualityCtrl = host.getQualityController();
        if (qualityCtrl == null || !qualityCtrl.isUsingDownloadedSource()) {
            return false;
        }
        return hasValidDownloadedFile(getDownloadedEpisodeForActive());
    }

    @Nullable
    public String resolveOfflineAnimeId() {
        Intent intent = host.getIntent();
        String currentAnimeId = host.getCurrentAnimeId();
        String animeId = (currentAnimeId != null && !currentAnimeId.isEmpty())
                ? currentAnimeId
                : (intent != null ? intent.getStringExtra("EXTRA_ANIME_ID") : null);
        if ((animeId == null || animeId.isEmpty()) && intent != null) {
            String localPath = intent.getStringExtra("EXTRA_LOCAL_FILE_PATH");
            if (localPath != null && !localPath.isEmpty()) {
                DatabaseManager dbMgr = host.getDatabaseManager();
                if (dbMgr == null && host.getApiService() != null) {
                    dbMgr = host.getApiService().getDatabaseManager();
                }
                if (dbMgr != null) {
                    DownloadedEpisodeEntity dep = dbMgr.findEpisodeByPath(localPath);
                    if (dep != null) {
                        animeId = dep.getAnimeId();
                    }
                }
            }
        }
        return animeId;
    }

    @Nullable
    public DownloadedEpisodeEntity getCurrentOfflineEpisode() {
        DownloadedEpisodeEntity activeDownloaded = getDownloadedEpisodeForActive();
        if (activeDownloaded != null) {
            return activeDownloaded;
        }
        if (!isOfflineMode) return null;

        EpisodesManager episodesManager = host.getEpisodesManager();
        EpisodesListResponse.EpisodeItem cur = episodesManager != null ? episodesManager.getCurrentEpisode() : null;
        if (cur != null) {
            if (cur.getNumber() != null && offlineEpisodesMap.containsKey(cur.getNumber())) {
                return offlineEpisodesMap.get(cur.getNumber());
            }
            if (offlineEpisodesMap.containsKey(String.valueOf(cur.getId()))) {
                return offlineEpisodesMap.get(String.valueOf(cur.getId()));
            }
        }
        if (activeOfflineEpisode != null) {
            return activeOfflineEpisode;
        }
        Intent intent = host.getIntent();
        String epNum = intent != null ? intent.getStringExtra("EXTRA_EPISODE_NUMBER") : null;
        if (epNum != null && offlineEpisodesMap.containsKey(epNum)) {
            return offlineEpisodesMap.get(epNum);
        }
        if (!offlineEpisodesMap.isEmpty()) {
            return offlineEpisodesMap.values().iterator().next();
        }
        return null;
    }

    public String getOfflineVoiceoverName() {
        DownloadedEpisodeEntity ep = getCurrentOfflineEpisode();
        if (ep != null && ep.getTeamName() != null && !ep.getTeamName().trim().isEmpty()) {
            return ep.getTeamName().trim();
        }
        return "Офлайн";
    }

    public String getOfflinePlayerTypeName() {
        DownloadedEpisodeEntity ep = getCurrentOfflineEpisode();
        if (ep != null && ep.getPlayerType() != null && !ep.getPlayerType().trim().isEmpty()) {
            return PlayerMetadataHelper.capitalizeFirst(ep.getPlayerType(), "Офлайн");
        }
        return "Офлайн";
    }

    public boolean tryStartDownloadedEpisodeImmediately(EpisodesListResponse.EpisodeItem episode, long initialBookmarkMs) {
        EpisodesManager episodesManager = host.getEpisodesManager();
        PlayersManager playersManager = host.getPlayersManager();
        if (isOfflineMode || episode == null || episodesManager == null || playersManager == null) {
            return false;
        }
        episodesManager.setCurrentEpisode(episode);
        DownloadedEpisodeEntity downloadedEp = findDownloadedEpisodeForEpisodeStart(episode);
        if (!hasValidDownloadedFile(downloadedEp)) {
            return false;
        }

        Log.d(TAG, "Starting downloaded episode immediately with online switch capability: ep=" + episode.getNumber());
        PlayerQualityController qualityCtrl = host.getQualityController();
        if (qualityCtrl != null) {
            qualityCtrl.setUsingDownloadedSource(true);
            qualityCtrl.setActivePlayingQuality(AutoQualityHelper.normalizeResolutionLabel(downloadedEp.getQuality()));
        }
        host.markEpisodeAndVoiceoversLoaded();

        PlayerEpisodesController epCtrl = host.getEpisodesController();
        if (epCtrl != null) {
            epCtrl.setNewEpisodeSelection(false);
            epCtrl.setSavedPlayerPosition(0);
            if (initialBookmarkMs > 0) {
                epCtrl.setBookmarkTimecode(initialBookmarkMs);
            }
        }

        PlayerCommentsController commentsCtrl = host.getCommentsController();
        if (commentsCtrl != null) {
            commentsCtrl.setCurrentEpisode(episode);
            if (activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT) {
                commentsCtrl.loadCommentsForPortraitIfNeeded();
            }
        }

        episodesManager.updateEpisodeNavigationButtonsVisibility();
        episodesManager.updateEpisodesRecyclerView();

        PlayerAnimeInfoController animeInfoCtrl = host.getAnimeInfoController();
        if (animeInfoCtrl != null) {
            animeInfoCtrl.hidePlaceholderAnimated();
        }
        EpisodeResponse.PlayerData syntheticData = createSyntheticPlayerDataForDownloaded(downloadedEp);
        playersManager.setCurrentPlayerData(syntheticData);
        playersManager.hideMenu();
        PlayerUIBinder ui = host.getUiBinder();
        if (ui != null && ui.menuLoadingOverlay != null) {
            ui.menuLoadingOverlay.setVisibility(View.GONE);
        }
        if (ui != null && ui.menuToggleButton != null) {
            ui.menuToggleButton.setEnabled(true);
            ui.menuToggleButton.setClickable(true);
            ui.menuToggleButton.setAlpha(1.0f);
        }
        host.hideLoading();

        PlayerPortraitController portraitCtrl = host.getPortraitController();
        if (portraitCtrl != null) {
            portraitCtrl.enableBookmarkButtons();
            portraitCtrl.updateEpisodeHeaderQuick();
            portraitCtrl.updatePortraitVoiceoverPlayerUI();
            portraitCtrl.updatePortraitHeaderTitlesUI();
        }

        PlayerVideoResolverController resolverCtrl = host.getVideoResolverController();
        if (resolverCtrl != null) {
            resolverCtrl.stopCurrentPlaybackAndRestartVoiceover(syntheticData);
        }
        playersManager.loadPlayersForEpisode(episode.getId(), false);
        return true;
    }

    public boolean handleOnlinePlayersErrorWithOfflineFallback() {
        DownloadedEpisodeEntity downloadedEp = getDownloadedEpisodeForActive();
        if (!hasValidDownloadedFile(downloadedEp)) {
            EpisodesManager em = host.getEpisodesManager();
            EpisodesListResponse.EpisodeItem activeEp = em != null ? em.getCurrentEpisode() : null;
            if (activeEp != null) {
                downloadedEp = PlayerDownloadController.findDownloadedEpisodeForVoiceover(
                        getValidDownloadedEpisodesForAnime(resolveCurrentAnimeId()), activeEp, null);
            }
        }
        if (!hasValidDownloadedFile(downloadedEp)) {
            return false;
        }
        PlayerQualityController qualityCtrl = host.getQualityController();
        if (qualityCtrl != null) {
            qualityCtrl.setUsingDownloadedSource(true);
            qualityCtrl.setActivePlayingQuality(AutoQualityHelper.normalizeResolutionLabel(downloadedEp.getQuality()));
        }
        PlayerUIBinder ui = host.getUiBinder();
        if (ui != null && ui.menuLoadingOverlay != null) {
            ui.menuLoadingOverlay.setVisibility(View.GONE);
        }
        if (ui != null && ui.menuToggleButton != null) {
            ui.menuToggleButton.setEnabled(true);
            ui.menuToggleButton.setClickable(true);
            ui.menuToggleButton.setAlpha(1.0f);
        }
        host.hideLoading();

        EpisodeResponse.PlayerData synthetic = createSyntheticPlayerDataForDownloaded(downloadedEp);
        PlayersManager playersManager = host.getPlayersManager();
        if (playersManager != null) {
            playersManager.setCurrentPlayerData(synthetic);
        }
        PlayerPortraitController portraitCtrl = host.getPortraitController();
        if (portraitCtrl != null) {
            portraitCtrl.updateEpisodeHeaderQuick();
            portraitCtrl.updatePortraitVoiceoverPlayerUI();
        }
        PlayerVideoResolverController resolverCtrl = host.getVideoResolverController();
        if (resolverCtrl != null) {
            resolverCtrl.stopCurrentPlaybackAndRestartVoiceover(synthetic);
        }
        return true;
    }

    public void syncCurrentPlayerDataForDownloadedIfNeeded() {
        if (isSyncingPlayerData) return;
        isSyncingPlayerData = true;
        try {
            DownloadedEpisodeEntity downloadedEp = getDownloadedEpisodeForActive();
            if (hasValidDownloadedFile(downloadedEp) && isPlayingDownloadedVideo()) {
                PlayersManager playersManager = host.getPlayersManager();
                if (playersManager == null) return;

                EpisodeResponse.PlayerData currentPD = playersManager.getCurrentPlayerData();
                if (currentPD != null && !isSyntheticPlayerData(currentPD)) {
                    return;
                }

                List<EpisodeResponse.PlayerData> allPlayers = new ArrayList<>();
                if (playersManager.getAnimelibPlayers() != null) allPlayers.addAll(playersManager.getAnimelibPlayers());
                if (playersManager.getKodikPlayers() != null) allPlayers.addAll(playersManager.getKodikPlayers());

                EpisodeResponse.PlayerData matchedPlayer = findExactOnlinePlayerForDownloaded(allPlayers, downloadedEp);
                if (matchedPlayer != null) {
                    playersManager.setCurrentPlayerData(matchedPlayer);
                } else if (currentPD == null) {
                    playersManager.setCurrentPlayerData(createSyntheticPlayerDataForDownloaded(downloadedEp));
                }
            }
        } finally {
            isSyncingPlayerData = false;
        }
    }

    public void onBackgroundOnlinePlayersLoadedForDownloaded(List<EpisodeResponse.PlayerData> players) {
        host.safeRunOnUiThread(() -> {
            host.markEpisodeAndVoiceoversLoaded();
            PlayerUIBinder ui = host.getUiBinder();
            if (ui != null && ui.menuLoadingOverlay != null) {
                ui.menuLoadingOverlay.setVisibility(View.GONE);
            }
            if (isPlayingDownloadedVideo()) {
                syncCurrentPlayerDataForDownloadedIfNeeded();
                PlayersManager pm = host.getPlayersManager();
                com.example.animelib.managers.TimecodeManager tcManager = host.getTimecodeManager();
                if (pm != null && pm.getCurrentPlayerData() != null) {
                    EpisodeResponse.PlayerData syncedPd = pm.getCurrentPlayerData();
                    if (syncedPd.getTimecode() != null && !syncedPd.getTimecode().isEmpty()) {
                        if (tcManager != null && !tcManager.hasTimecodes()) {
                            tcManager.setTimecodes(syncedPd);
                        }
                        // Автоматически дополняем сохранённую запись сегментами, если серия была скачана раньше без них
                        DownloadedEpisodeEntity dep = getDownloadedEpisodeForActive();
                        DatabaseManager dbMgr = host.getDatabaseManager();
                        if (dep != null && dbMgr != null && !com.example.animelib.models.OfflineEpisodeMetadata.hasTimecodes(dep)) {
                            String tcJson = com.example.animelib.models.OfflineEpisodeMetadata.toTimecodesJson(syncedPd.getTimecode());
                            if (tcJson != null) {
                                dep.setTimecodesJson(tcJson);
                                dbMgr.saveDownloadedEpisode(dep);
                            }
                        }
                    }
                }
                PlayerPortraitController portraitCtrl = host.getPortraitController();
                if (portraitCtrl != null) {
                    portraitCtrl.updateEpisodeHeaderQuick();
                    portraitCtrl.updatePortraitVoiceoverPlayerUI();
                }
                PlayerQualityController qualityCtrl = host.getQualityController();
                if (qualityCtrl != null) {
                    qualityCtrl.refreshQualityUiState();
                }
            }
        });
    }

    public void playOfflineFile(String localPath, String animeTitle, String episodeTitle) {
        host.markAnimeInfoLoaded();
        host.markEpisodeAndVoiceoversLoaded();
        AppSplashController splashCtrl = host.getSplashScreenController();
        if (splashCtrl != null) {
            splashCtrl.dismissImmediately();
        }
        isOfflineMode = true;

        File file = new File(localPath);
        if (!file.exists()) {
            CustomToast.showWarning(activity, "Офлайн файл не найден: " + localPath);
            host.finishActivity();
            return;
        }

        PlayerCommentsController commentsCtrl = host.getCommentsController();
        if (commentsCtrl != null) {
            commentsCtrl.setOfflineMode(true);
        }

        PlayerUIBinder ui = host.getUiBinder();
        PlayerPortraitController portraitCtrl = host.getPortraitController();
        if (ui != null && ui.animeTitleView != null) {
            SkeletonHelper.hideSkeleton(ui.animeTitleView, animeTitle != null ? animeTitle : "");
        }
        if (portraitCtrl != null) {
            portraitCtrl.applyOfflineTitleViews(animeTitle, episodeTitle);
        }

        Uri videoUri = Uri.fromFile(file);

        // Синхронно (из O(1) RAM-кэша DatabaseManager) резолвим DownloadedEpisodeEntity до создания MediaItem,
        // чтобы офлайн-субтитры и сегменты (таймкоды) подключились с первого кадра.
        DatabaseManager dbMgr = host.getDatabaseManager();
        if (dbMgr == null && host.getApiService() != null) {
            dbMgr = host.getApiService().getDatabaseManager();
        }
        DownloadedEpisodeEntity matchedOfflineEp = dbMgr != null ? dbMgr.findEpisodeByPath(file.getAbsolutePath()) : null;
        activeOfflineEpisode = matchedOfflineEp;

        com.example.animelib.managers.TimecodeManager tcManager = host.getTimecodeManager();
        if (tcManager != null) {
            List<EpisodeResponse.TimecodeData> offlineTimecodes = matchedOfflineEp != null
                    ? com.example.animelib.models.OfflineEpisodeMetadata.parseTimecodesJson(matchedOfflineEp.getTimecodesJson())
                    : java.util.Collections.emptyList();
            tcManager.setTimecodes(offlineTimecodes);
        }

        PlayerPlaybackController playbackCtrl = host.getPlaybackController();
        PlayerSubtitlesController subsCtrl = host.getSubtitlesController();
        if (playbackCtrl != null) {
            MediaItem mediaItem = subsCtrl != null
                    ? subsCtrl.createMediaItemWithSubtitles(videoUri.toString())
                    : MediaItem.fromUri(videoUri);
            playbackCtrl.initializeOfflinePlayer(videoUri.toString(), mediaItem, host.isAutoPlayOnPrepare());
            host.setAutoPlayOnPrepare(true);
            if (tcManager != null && playbackCtrl.getPlayer() != null) {
                tcManager.updatePlayer(playbackCtrl.getPlayer());
            }
        }

        if (ui != null && ui.playerView != null) {
            ui.playerView.setUseController(true);
        }
        host.updateControllerAutoHide();
        host.hideLoading();
        setupOfflineEpisodes(localPath);
        applyOfflineUIState();
        if (portraitCtrl != null) {
            portraitCtrl.hideAllSkeletonsForOffline();
        }
    }

    public void setupOfflineEpisodes(String localPath) {
        if (!isOfflineMode) return;
        ExecutorService executor = host.getExecutor();
        ApiService apiService = host.getApiService();
        if (executor == null || apiService == null) return;

        executor.execute(() -> {
            DatabaseManager databaseManager = apiService.getDatabaseManager();
            if (databaseManager == null) return;

            Intent intent = host.getIntent();
            String animeId = intent != null ? intent.getStringExtra("EXTRA_ANIME_ID") : null;
            String intentEpNumber = intent != null ? intent.getStringExtra("EXTRA_EPISODE_NUMBER") : null;

            if (animeId == null && localPath != null) {
                DownloadedEpisodeEntity currentEp = databaseManager.findEpisodeByPath(localPath);
                if (currentEp != null) {
                    animeId = currentEp.getAnimeId();
                }
            }

            if (animeId == null) return;
            host.setCurrentAnimeId(animeId);

            List<DownloadedEpisodeEntity> downloadedEps = databaseManager.getEpisodesForAnimeSync(animeId);
            if (downloadedEps == null || downloadedEps.isEmpty()) return;

            EpisodesManager episodesManager = host.getEpisodesManager();
            List<EpisodesListResponse.EpisodeItem> episodeItems = new ArrayList<>();
            EpisodesListResponse.EpisodeItem currentItem = null;

            for (DownloadedEpisodeEntity dep : downloadedEps) {
                EpisodesListResponse.EpisodeItem item = new EpisodesListResponse.EpisodeItem();
                int id = dep.getEpisodeId();
                if (id <= 0) {
                    try {
                        id = Integer.parseInt(dep.getEpisodeNumber());
                    } catch (Exception ignored) {
                        id = Math.abs(dep.getId().hashCode());
                    }
                }
                item.setId(id);
                item.setNumber(dep.getEpisodeNumber());
                item.setName(PlayerMetadataHelper.cleanEpisodeName(dep.getEpisodeName(), dep.getEpisodeNumber()));

                if (dep.getEpisodeNumber() != null) {
                    offlineEpisodesMap.put(dep.getEpisodeNumber(), dep);
                }
                offlineEpisodesMap.put(String.valueOf(id), dep);
                episodeItems.add(item);

                // Priority 1: Exact match by localPath
                if (localPath != null && dep.getLocalFilePath() != null) {
                    String normLocal = localPath.startsWith("file://") ? localPath.substring(7) : localPath;
                    String normDep = dep.getLocalFilePath().startsWith("file://") ? dep.getLocalFilePath().substring(7) : dep.getLocalFilePath();
                    File f1 = new File(normLocal);
                    File f2 = new File(normDep);
                    if (normLocal.equalsIgnoreCase(normDep)
                            || f1.getAbsolutePath().equalsIgnoreCase(f2.getAbsolutePath())
                            || (f1.getName() != null && f1.getName().equalsIgnoreCase(f2.getName()))) {
                        currentItem = item;
                    }
                }
            }

            // Priority 2: Match by existing episodesManager current episode
            if (currentItem == null && episodesManager != null) {
                EpisodesListResponse.EpisodeItem existingCur = episodesManager.getCurrentEpisode();
                if (existingCur != null) {
                    for (EpisodesListResponse.EpisodeItem item : episodeItems) {
                        if (item.getNumber() != null && item.getNumber().equals(existingCur.getNumber())) {
                            currentItem = item;
                            break;
                        }
                        if (item.getId() == existingCur.getId()) {
                            currentItem = item;
                            break;
                        }
                    }
                }
            }

            // Priority 3: Match by intent episode number (only on first launch)
            if (currentItem == null && isFirstOfflineLaunch && intentEpNumber != null && !intentEpNumber.isEmpty()) {
                for (EpisodesListResponse.EpisodeItem item : episodeItems) {
                    if (item.getNumber() != null && item.getNumber().equals(intentEpNumber)) {
                        currentItem = item;
                        break;
                    }
                }
            }

            // Priority 4: Bookmark (API when online, local DB only when offline / network unavailable)
            boolean hasInternet = com.example.animelib.managers.OfflineSyncManager.isNetworkAvailable(activity);
            if (hasInternet && !com.example.animelib.util.LatestViewsManager.hasCachedRemoteCover(activity, animeId)) {
                try {
                    apiService.fetchAnimeInfoSync(animeId);
                } catch (Exception ignored) {}
            }
            boolean allowOfflineDbFallback = !hasInternet;
            AnimeBookmarkResponse.BookmarkData resolvedOnlineBookmark = null;
            OfflineBookmarkEntity resolvedOfflineBookmark = null;

            if (hasInternet && apiService.isAuthorized()) {
                ApiService.BookmarkFetchSyncResult apiResult =
                        apiService.fetchAnimeBookmarkWithStatusSync(animeId, true);
                if (apiResult != null && apiResult.serverResponded) {
                    AnimeBookmarkResponse.BookmarkData apiBm =
                            apiResult.response != null ? apiResult.response.getData() : null;
                    if (com.example.animelib.managers.BookmarkManager.hasExplicitEpisodeReference(apiBm)) {
                        resolvedOnlineBookmark = apiBm;
                    } else {
                        databaseManager.deleteStaleOfflineBookmarkIfNoPendingSync(animeId, null);
                    }
                } else if (apiResult != null && apiResult.networkUnavailable) {
                    allowOfflineDbFallback = true;
                }
            }

            if (resolvedOnlineBookmark == null && allowOfflineDbFallback) {
                resolvedOfflineBookmark = databaseManager.getOfflineBookmarkSync(animeId);
            }

            if (currentItem == null && isFirstOfflineLaunch) {
                if (resolvedOnlineBookmark != null) {
                    currentItem = com.example.animelib.managers.BookmarkManager
                            .resolveBookmarkedEpisode(resolvedOnlineBookmark, episodeItems);
                } else if (resolvedOfflineBookmark != null) {
                    currentItem = com.example.animelib.managers.BookmarkManager
                            .resolveOfflineBookmarkedEpisode(resolvedOfflineBookmark, episodeItems);
                }
            }

            if (currentItem == null && !episodeItems.isEmpty()) {
                currentItem = episodeItems.get(0);
            }

            final List<EpisodesListResponse.EpisodeItem> finalItems = episodeItems;
            final EpisodesListResponse.EpisodeItem finalCurrent = currentItem;
            final AnimeBookmarkResponse.BookmarkData finalOnlineBookmark = resolvedOnlineBookmark;
            final OfflineBookmarkEntity finalOfflineBookmark = resolvedOfflineBookmark;

            host.safeRunOnUiThread(() -> {
                if (episodesManager != null) {
                    episodesManager.setEpisodes(finalItems);
                    if (finalCurrent != null) {
                        episodesManager.setCurrentEpisode(finalCurrent);
                    }
                    PlayerProgressController progressCtrl = host.getProgressController();
                    if (finalOnlineBookmark != null) {
                        episodesManager.updateBookmarkInAdapter(finalOnlineBookmark);
                        boolean isCurrentBookmarked = com.example.animelib.managers.BookmarkManager
                                .isBookmarkForEpisode(finalOnlineBookmark, finalCurrent);
                        if (progressCtrl != null) {
                            progressCtrl.updateBookmarkButtonColor(isCurrentBookmarked);
                        }
                        long apiPosMs = com.example.animelib.managers.BookmarkManager
                                .parseTimecodeToMillisecondsStatic(finalOnlineBookmark.getProgress());
                        if (isCurrentBookmarked && apiPosMs > 0 && isFirstOfflineLaunch) {
                            PlayerPlaybackController playbackCtrl = host.getPlaybackController();
                            ExoPlayer player = playbackCtrl != null ? playbackCtrl.getPlayer() : null;
                            if (player != null) {
                                player.seekTo(apiPosMs);
                                Log.d(TAG, "Seeked player to API bookmark position: " + apiPosMs + "ms");
                            }
                        }
                    } else if (finalOfflineBookmark != null) {
                        AnimeBookmarkResponse.BookmarkData bmData = new AnimeBookmarkResponse.BookmarkData();
                        bmData.setItemId(finalOfflineBookmark.getEpisodeId());
                        bmData.setProgress(finalOfflineBookmark.getTimecode());
                        episodesManager.updateBookmarkInAdapter(bmData);

                        boolean isCurrentBookmarked = finalCurrent != null && (
                                (finalOfflineBookmark.getEpisodeId() > 0 && finalCurrent.getId() == finalOfflineBookmark.getEpisodeId())
                                        || (finalOfflineBookmark.getEpisodeNumber() != null && !finalOfflineBookmark.getEpisodeNumber().trim().isEmpty()
                                        && finalCurrent.getNumber() != null
                                        && finalCurrent.getNumber().trim().equals(finalOfflineBookmark.getEpisodeNumber().trim())));

                        if (progressCtrl != null) {
                            progressCtrl.updateBookmarkButtonColor(isCurrentBookmarked);
                        }
                        if (isCurrentBookmarked && finalOfflineBookmark.getPositionMs() > 0 && isFirstOfflineLaunch) {
                            PlayerPlaybackController playbackCtrl = host.getPlaybackController();
                            ExoPlayer player = playbackCtrl != null ? playbackCtrl.getPlayer() : null;
                            if (player != null) {
                                player.seekTo(finalOfflineBookmark.getPositionMs());
                                Log.d(TAG, "Seeked player to offline bookmark position: " + finalOfflineBookmark.getPositionMs() + "ms");
                            }
                        }
                    } else {
                        episodesManager.updateBookmarkInAdapter(null);
                        if (progressCtrl != null) {
                            progressCtrl.updateBookmarkButtonColor(false);
                        }
                    }
                    episodesManager.updateEpisodeNavigationButtonsVisibility();
                }

                if (finalCurrent != null) {
                    DownloadedEpisodeEntity resolvedDep = getOfflineEpisode(finalCurrent);
                    if (resolvedDep != null) {
                        activeOfflineEpisode = resolvedDep;
                        com.example.animelib.managers.TimecodeManager tcManager = host.getTimecodeManager();
                        if (tcManager != null && !tcManager.hasTimecodes()) {
                            List<EpisodeResponse.TimecodeData> offlineTimecodes =
                                    com.example.animelib.models.OfflineEpisodeMetadata.parseTimecodesJson(resolvedDep.getTimecodesJson());
                            if (!offlineTimecodes.isEmpty()) {
                                tcManager.setTimecodes(offlineTimecodes);
                            }
                        }
                    }
                }

                isFirstOfflineLaunch = false;
                PlayerUIBinder ui = host.getUiBinder();
                if (ui != null && ui.episodesMenuButton != null) {
                    boolean isPortrait = activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
                    ui.episodesMenuButton.setEnabled(true);
                    ui.episodesMenuButton.setAlpha(1.0f);
                    ui.episodesMenuButton.setVisibility(isPortrait ? View.GONE : View.VISIBLE);
                }

                PlayerPortraitController portraitCtrl = host.getPortraitController();
                if (portraitCtrl != null) {
                    portraitCtrl.updateEpisodeHeaderQuick();
                    portraitCtrl.hideAllSkeletonsForOffline();
                }
            });
        });
    }

    public void applyOfflineUIState() {
        isOfflineMode = true;

        PlayerCommentsController commentsCtrl = host.getCommentsController();
        if (commentsCtrl != null) {
            commentsCtrl.setOfflineMode(true);
        }

        PlayerUIBinder ui = host.getUiBinder();
        if (ui != null) {
            if (ui.menuPanelContainer != null) {
                ui.menuPanelContainer.forceClose();
                ui.menuPanelContainer.setVisibility(View.GONE);
            }
            if (ui.commentsPanelContainer != null) {
                ui.commentsPanelContainer.forceClose();
                ui.commentsPanelContainer.setVisibility(View.GONE);
            }
            if (ui.menuOverlay != null) {
                ui.menuOverlay.setVisibility(View.GONE);
            }
            if (ui.slidingMenuPanel != null) {
                ui.slidingMenuPanel.setVisibility(View.GONE);
            }
        }

        PlayerAnimeInfoController animeInfoCtrl = host.getAnimeInfoController();
        if (animeInfoCtrl != null) {
            animeInfoCtrl.hidePlaceholderAnimated();
            animeInfoCtrl.setOfflineMode(true);
        }

        PlayerPanelsController panelsCtrl = host.getPanelsController();
        if (panelsCtrl != null) {
            panelsCtrl.applyPlayerSidePanelTransform(0f);
        }

        if (ui != null) {
            if (ui.playerContainer != null) {
                ui.playerContainer.setPivotX(0f);
                ui.playerContainer.setPivotY(0f);
                ui.playerContainer.setScaleX(1f);
                ui.playerContainer.setScaleY(1f);
                ui.playerContainer.setTranslationX(0f);
                ui.playerContainer.setTranslationY(0f);
            }

            if (ui.settingsButton != null) {
                ui.settingsButton.setEnabled(true);
                ui.settingsButton.setAlpha(1.0f);
                ui.settingsButton.setVisibility(View.VISIBLE);
            }

            if (ui.menuToggleButton != null) {
                ui.menuToggleButton.setEnabled(true);
                ui.menuToggleButton.setClickable(true);
                ui.menuToggleButton.setAlpha(0.3f);
            }

            EpisodesManager episodesManager = host.getEpisodesManager();
            boolean hasEpisodes = episodesManager != null && !episodesManager.getEpisodes().isEmpty();
            if (ui.episodesMenuButton != null) {
                boolean isPortrait = activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
                ui.episodesMenuButton.setEnabled(hasEpisodes);
                ui.episodesMenuButton.setAlpha(hasEpisodes ? 1.0f : 0.3f);
                ui.episodesMenuButton.setVisibility(isPortrait ? View.GONE : View.VISIBLE);
            }

            if (ui.commentsButton != null) {
                ui.commentsButton.setEnabled(false);
                ui.commentsButton.setAlpha(0.3f);
            }

            if (ui.bookmarkButton != null) {
                ui.bookmarkButton.setEnabled(true);
                ui.bookmarkButton.setClickable(true);
                ui.bookmarkButton.setAlpha(1.0f);
            }

            if (episodesManager != null) {
                episodesManager.updateEpisodeNavigationButtonsVisibility();
            }

            if (ui.btnDownloadFromMenu != null) {
                ui.btnDownloadFromMenu.setEnabled(false);
                ui.btnDownloadFromMenu.setAlpha(0.3f);
                ui.btnDownloadFromMenu.setVisibility(View.GONE);
            }
        }

        PlayerPortraitController portraitCtrl = host.getPortraitController();
        if (portraitCtrl != null) {
            portraitCtrl.applyOfflineButtonStates();
            portraitCtrl.hideAllSkeletonsForOffline();
        }

        host.hideLoading();
        PlayerControlsOverlayManager overlayCtrl = host.getControlsOverlayManager();
        if (overlayCtrl != null) {
            overlayCtrl.updatePlayPauseAndLoadingState(false);
        }
    }
}
