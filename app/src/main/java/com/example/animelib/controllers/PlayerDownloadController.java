package com.example.animelib.controllers;

import android.content.Context;
import android.util.Log;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;

import com.example.animelib.R;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.DownloadedAnimeEntity;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.managers.DownloadsManager;
import com.example.animelib.managers.EpisodesManager;
import com.example.animelib.managers.OfflineSyncManager;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.models.DownloadTask;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.models.OfflineEpisodeMetadata;
import com.example.animelib.services.DownloadService;
import com.example.animelib.ui.sheets.DownloadBottomSheet;
import com.example.animelib.ui.sheets.DownloadProgressBottomSheet;
import com.example.animelib.util.AutoQualityHelper;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.DownloadAnimationUtils;
import com.example.animelib.util.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Контроллер скачивания серий и отслеживания прогресса скачивания.
 */
public class PlayerDownloadController {

    private static final String TAG = "PlayerDownloadCtrl";

    private final FragmentActivity activity;
    private final DatabaseManager databaseManager;

    private View portraitDownloadProgressContainer;
    private TextView tvPortraitDownloadPercent;
    private ImageButton downloadButton;
    private ImageButton downloadButtonTop;
    private View btnDownloadFromMenu;
    private ImageButton portraitDownloadButton;

    private boolean isDownloading = false;
    private int currentDownloadPercent = 0;
    private DownloadService.ProgressListener progressListener;
    private DownloadService.QueueProgressListener queueProgressListener;
    private DownloadService.ProgressListener redownloadOfflineListener;

    public interface DownloadCallback {
        String getAnimeId();
        String getAnimeTitle();
        String getPosterUrl();
        String getCurrentVideoUrl();
        void safeRunOnUiThread(Runnable runnable);
    }

    private DownloadCallback callback;

    public PlayerDownloadController(FragmentActivity activity, DatabaseManager databaseManager) {
        this.activity = activity;
        this.databaseManager = databaseManager;
    }

    public void setCallback(DownloadCallback callback) {
        this.callback = callback;
    }

    public void initViews(View rootView) {
        if (rootView == null) return;
        portraitDownloadProgressContainer = rootView.findViewById(R.id.portraitDownloadProgressContainer);
        tvPortraitDownloadPercent = rootView.findViewById(R.id.tvPortraitDownloadPercent);
        btnDownloadFromMenu = rootView.findViewById(R.id.btnDownloadFromMenu);
        portraitDownloadButton = rootView.findViewById(R.id.portraitDownloadButton);
    }

    public boolean isCurrentTitleInQueue() {
        return callback != null && DownloadService.isTitleInQueue(callback.getAnimeId());
    }

    public boolean isCurrentTitleDownloading() {
        return callback != null && DownloadService.isTitleDownloading(callback.getAnimeId());
    }

    public void syncDownloadUiState(PlayersManager playersManager) {
        if (isCurrentTitleDownloading()) {
            showDownloadProgress(DownloadService.getCurrentTaskPercent(), playersManager);
        } else {
            resetDownloadUi(playersManager);
        }
    }

    public void setupDownloadListener(PlayersManager playersManager) {
        if (progressListener != null) {
            DownloadService.removeProgressListener(progressListener);
        }
        progressListener = new DownloadService.ProgressListener() {
            @Override
            public void onProgress(int currentTaskIndex, int totalTasks, int taskPercent, String currentTaskTitle) {
                if (callback != null) {
                    callback.safeRunOnUiThread(() -> {
                        if (isCurrentTitleDownloading()) {
                            showDownloadProgress(taskPercent, playersManager);
                        } else {
                            resetDownloadUi(playersManager);
                        }
                    });
                }
            }

            @Override
            public void onFinished(int totalDownloaded, int errorCount, boolean wasCancelled) {
                if (callback != null) {
                    callback.safeRunOnUiThread(() -> syncDownloadUiState(playersManager));
                }
            }

            @Override
            public void onError(String message) {
                if (callback != null) {
                    callback.safeRunOnUiThread(() -> syncDownloadUiState(playersManager));
                }
            }
        };
        DownloadService.addProgressListener(progressListener);

        if (queueProgressListener != null) {
            DownloadService.removeQueueProgressListener(queueProgressListener);
        }
        queueProgressListener = () -> {
            if (callback != null) {
                callback.safeRunOnUiThread(() -> syncDownloadUiState(playersManager));
            }
        };
        DownloadService.addQueueProgressListener(queueProgressListener);

        syncDownloadUiState(playersManager);
    }

    public void showDownloadProgress(int percent, PlayersManager playersManager) {
        isDownloading = true;
        currentDownloadPercent = percent;

        if (portraitDownloadProgressContainer != null) {
            portraitDownloadProgressContainer.setVisibility(View.VISIBLE);
            if (tvPortraitDownloadPercent != null) {
                if (percent > 0) {
                    tvPortraitDownloadPercent.setText("Скачивание: " + percent + "%");
                } else {
                    tvPortraitDownloadPercent.setText("Подготовка к скачиванию...");
                }
            }
        }

        if (downloadButton != null) {
            DownloadAnimationUtils.startDownloadAnimation(downloadButton);
        }
        if (downloadButtonTop != null) {
            DownloadAnimationUtils.startDownloadAnimation(downloadButtonTop);
        }
        if (btnDownloadFromMenu != null) {
            btnDownloadFromMenu.setAlpha(1.0f);
            DownloadAnimationUtils.startDownloadAnimation(btnDownloadFromMenu);
        }
        if (portraitDownloadButton != null) {
            portraitDownloadButton.setAlpha(1.0f);
            DownloadAnimationUtils.startDownloadAnimation(portraitDownloadButton);
        }

        if (playersManager != null) {
            playersManager.updateDownloadButtonState(true);
        }
    }

    public void resetDownloadUi(PlayersManager playersManager) {
        isDownloading = false;
        currentDownloadPercent = 0;

        if (portraitDownloadProgressContainer != null) {
            portraitDownloadProgressContainer.setVisibility(View.GONE);
        }

        if (downloadButton != null) {
            DownloadAnimationUtils.stopDownloadAnimation(downloadButton);
        }
        if (downloadButtonTop != null) {
            DownloadAnimationUtils.stopDownloadAnimation(downloadButtonTop);
        }
        if (btnDownloadFromMenu != null) {
            DownloadAnimationUtils.stopDownloadAnimation(btnDownloadFromMenu);
        }
        if (portraitDownloadButton != null) {
            DownloadAnimationUtils.stopDownloadAnimation(portraitDownloadButton);
        }

        if (playersManager != null) {
            playersManager.updateDownloadButtonState(false);
        }
    }

    public void showDownloadBottomSheet(EpisodesManager episodesManager, PlayersManager playersManager) {
        showDownloadBottomSheet(episodesManager, playersManager, null);
    }

    public void showDownloadBottomSheet(EpisodesManager episodesManager, PlayersManager playersManager, Runnable onBackPressedAction) {
        if (episodesManager == null || callback == null) return;
        List<EpisodesListResponse.EpisodeItem> episodeList = episodesManager.getEpisodes();
        if (episodeList == null || episodeList.isEmpty()) {
            return;
        }

        List<EpisodeResponse.PlayerData> players = playersManager != null ? playersManager.getAllPlayers() : new ArrayList<>();
        EpisodesListResponse.EpisodeItem currentEp = episodesManager.getCurrentEpisode();
        int sourceEpisodeId = currentEp != null ? currentEp.getId() : 0;

        DownloadBottomSheet bottomSheet = DownloadBottomSheet.newInstance(
                callback.getAnimeId(),
                callback.getAnimeTitle(),
                callback.getPosterUrl(),
                episodeList,
                players,
                sourceEpisodeId
        );
        bottomSheet.setOnBackPressedAction(onBackPressedAction);
        bottomSheet.show(activity.getSupportFragmentManager(), "DownloadBottomSheet");
    }

    public void showDownloadProgressBottomSheet() {
        showDownloadProgressBottomSheet(null);
    }

    public void showDownloadProgressBottomSheet(Runnable onBackPressedAction) {
        String animeId = callback != null ? callback.getAnimeId() : null;
        DownloadProgressBottomSheet progressSheet = DownloadProgressBottomSheet.newInstance(animeId);
        progressSheet.setOnBackPressedAction(onBackPressedAction);
        progressSheet.show(activity.getSupportFragmentManager(), "DownloadProgressBottomSheet");
    }

    public DownloadedEpisodeEntity getDownloadedEpisodeForActive(String animeId, EpisodesManager episodesManager, PlayersManager playersManager, String localFilePath) {
        if (databaseManager == null) return null;

        if (localFilePath != null) {
            DownloadedEpisodeEntity dep = databaseManager.findEpisodeByPath(localFilePath);
            if (dep != null) return dep;
        }

        if (episodesManager == null) return null;
        EpisodesListResponse.EpisodeItem activeEp = episodesManager.getCurrentEpisode();
        if (activeEp == null) return null;

        EpisodeResponse.PlayerData currentPlayerData = playersManager != null ? playersManager.getCurrentPlayerData() : null;
        return getDownloadedEpisodeForVoiceover(animeId, activeEp, currentPlayerData);
    }

    public DownloadedEpisodeEntity getDownloadedEpisodeForVoiceover(
            String animeId,
            EpisodesListResponse.EpisodeItem episode,
            EpisodeResponse.PlayerData playerData) {
        if (databaseManager == null || animeId == null || episode == null) return null;
        List<DownloadedEpisodeEntity> downloadedEps = databaseManager.getEpisodesForAnimeSync(animeId);
        return findDownloadedEpisodeForVoiceover(downloadedEps, episode, playerData);
    }

    public DownloadedEpisodeEntity getDownloadedEpisodeForEpisodeStart(
            List<DownloadedEpisodeEntity> validDownloadedEps,
            EpisodesListResponse.EpisodeItem episode,
            EpisodeResponse.PlayerData currentPlayerData) {
        if (episode == null || validDownloadedEps == null || validDownloadedEps.isEmpty()) return null;
        if (currentPlayerData != null) {
            return findDownloadedEpisodeForVoiceover(validDownloadedEps, episode, currentPlayerData);
        }
        return findDownloadedEpisodeForVoiceover(validDownloadedEps, episode, null);
    }

    public static DownloadedEpisodeEntity findDownloadedEpisodeForVoiceover(
            List<DownloadedEpisodeEntity> downloadedEps,
            EpisodesListResponse.EpisodeItem episode,
            EpisodeResponse.PlayerData playerData) {
        if (downloadedEps == null || downloadedEps.isEmpty() || episode == null) {
            return null;
        }
        if (playerData == null) {
            return findDownloadedEpisodeForVoiceoverIds(
                    downloadedEps, episode.getId(), episode.getNumber(), 0, 0, null, null, null);
        }
        int targetPlayerId = playerData.getId();
        int targetTeamId = playerData.getTeam() != null ? playerData.getTeam().getId() : 0;
        String targetTeam = (playerData.getTeam() != null && playerData.getTeam().getName() != null)
                ? playerData.getTeam().getName().trim() : "";
        String targetPlayerType = playerData.getPlayer() != null ? playerData.getPlayer().trim() : "";
        String targetTransLabel = (playerData.getTranslationType() != null && playerData.getTranslationType().getLabel() != null)
                ? playerData.getTranslationType().getLabel().trim() : "";
        return findDownloadedEpisodeForVoiceoverIds(
                downloadedEps,
                episode.getId(),
                episode.getNumber(),
                targetPlayerId,
                targetTeamId,
                targetTeam,
                targetPlayerType,
                targetTransLabel
        );
    }

    public static DownloadedEpisodeEntity findDownloadedEpisodeForVoiceoverIds(
            List<DownloadedEpisodeEntity> downloadedEps,
            int epId,
            String epNum,
            int targetPlayerId,
            int targetTeamId,
            String targetTeamName,
            String targetPlayerType) {
        return findDownloadedEpisodeForVoiceoverIds(
                downloadedEps, epId, epNum, targetPlayerId, targetTeamId, targetTeamName, targetPlayerType, null);
    }

    public static DownloadedEpisodeEntity findDownloadedEpisodeForVoiceoverIds(
            List<DownloadedEpisodeEntity> downloadedEps,
            int epId,
            String epNum,
            int targetPlayerId,
            int targetTeamId,
            String targetTeamName,
            String targetPlayerType,
            String targetTranslationTypeLabel) {
        if (downloadedEps == null || downloadedEps.isEmpty()) {
            return null;
        }

        List<DownloadedEpisodeEntity> episodeMatches = new ArrayList<>();
        for (DownloadedEpisodeEntity ep : downloadedEps) {
            if (ep == null || ep.getLocalFilePath() == null || ep.getLocalFilePath().trim().isEmpty()) {
                continue;
            }
            boolean idMatch = epId != 0 && ep.getEpisodeId() == epId;
            boolean numMatch = epNum != null && !epNum.isEmpty() && epNum.equals(ep.getEpisodeNumber());
            if (idMatch || numMatch) {
                episodeMatches.add(ep);
            }
        }

        if (episodeMatches.isEmpty()) {
            return null;
        }

        String targetTeam = targetTeamName != null ? targetTeamName.trim() : "";
        String targetType = targetPlayerType != null ? targetPlayerType.trim() : "";
        String targetTrans = targetTranslationTypeLabel != null ? targetTranslationTypeLabel.trim() : "";

        if (targetPlayerId <= 0 && targetTeamId <= 0 && targetTeam.isEmpty() && targetType.isEmpty()) {
            return episodeMatches.get(0);
        }

        // 1. Точное совпадение по playerId (уникальный ID дорожки/озвучки в серии)
        if (targetPlayerId > 0) {
            for (DownloadedEpisodeEntity ep : episodeMatches) {
                String epType = ep.getPlayerType() != null ? ep.getPlayerType().trim() : "";
                boolean typeCompatible = targetType.isEmpty() || epType.isEmpty()
                        || targetType.equalsIgnoreCase(epType);
                if (ep.getPlayerId() > 0 && ep.getPlayerId() == targetPlayerId && typeCompatible) {
                    return ep;
                }
            }
        }

        // 2. Совпадение по teamId + playerType (+ translationType), исключая записи с другим ненулевым playerId
        if (targetTeamId > 0) {
            for (DownloadedEpisodeEntity ep : episodeMatches) {
                if (targetPlayerId > 0 && ep.getPlayerId() > 0 && ep.getPlayerId() != targetPlayerId) {
                    continue;
                }
                String epType = ep.getPlayerType() != null ? ep.getPlayerType().trim() : "";
                boolean typeCompatible = targetType.isEmpty() || epType.isEmpty()
                        || targetType.equalsIgnoreCase(epType);
                String epTrans = ep.getTranslationType() != null ? ep.getTranslationType().trim() : "";
                boolean transCompatible = targetTrans.isEmpty() || epTrans.isEmpty()
                        || targetTrans.equalsIgnoreCase(epTrans);
                if (ep.getTeamId() > 0 && ep.getTeamId() == targetTeamId && typeCompatible && transCompatible) {
                    return ep;
                }
            }
        }

        // 3. Fallback по названию команды ТОЛЬКО если нет конфликтующих ID (для старых скачанных записей без playerId/teamId)
        if (!targetTeam.isEmpty()) {
            for (DownloadedEpisodeEntity ep : episodeMatches) {
                if (targetPlayerId > 0 && ep.getPlayerId() > 0 && ep.getPlayerId() != targetPlayerId) {
                    continue;
                }
                if (targetTeamId > 0 && ep.getTeamId() > 0 && ep.getTeamId() != targetTeamId) {
                    continue;
                }
                String epTeam = ep.getTeamName() != null ? ep.getTeamName().trim() : "";
                String epType = ep.getPlayerType() != null ? ep.getPlayerType().trim() : "";
                boolean typeCompatible = targetType.isEmpty() || epType.isEmpty()
                        || targetType.equalsIgnoreCase(epType);
                String epTrans = ep.getTranslationType() != null ? ep.getTranslationType().trim() : "";
                boolean transCompatible = targetTrans.isEmpty() || epTrans.isEmpty()
                        || targetTrans.equalsIgnoreCase(epTrans);
                if (targetTeam.equalsIgnoreCase(epTeam) && typeCompatible && transCompatible) {
                    return ep;
                }
            }
            return null;
        }

        if (!targetType.isEmpty() && targetPlayerId <= 0 && targetTeamId <= 0) {
            for (DownloadedEpisodeEntity ep : episodeMatches) {
                String epType = ep.getPlayerType() != null ? ep.getPlayerType().trim() : "";
                if (targetType.equalsIgnoreCase(epType)) {
                    return ep;
                }
            }
            return null;
        }

        return null;
    }

    public static String formatDownloadedOptionLabel(DownloadedEpisodeEntity downloadedEp) {
        if (downloadedEp == null) return "Скачанный файл";
        String norm = com.example.animelib.util.AutoQualityHelper.normalizeResolutionLabel(downloadedEp.getQuality());
        if (norm != null && !norm.isEmpty()) {
            return "Скачанный файл (" + norm + ")";
        }
        String raw = downloadedEp.getQuality();
        if (raw != null && !raw.trim().isEmpty()) {
            return "Скачанный файл (" + raw.trim() + ")";
        }
        return "Скачанный файл";
    }

    public List<String> getQualitiesWithDownloadedOption(List<String> onlineQualities, DownloadedEpisodeEntity downloadedEp) {
        List<String> qualities = new ArrayList<>();
        if (downloadedEp != null && downloadedEp.getLocalFilePath() != null) {
            java.io.File f = new java.io.File(downloadedEp.getLocalFilePath());
            if (f.exists() && f.length() > 0) {
                qualities.add(formatDownloadedOptionLabel(downloadedEp));
            }
        }
        if (onlineQualities != null && !onlineQualities.isEmpty()) {
            qualities.add("Авто");
            for (String q : onlineQualities) {
                if (!qualities.contains(q)) {
                    qualities.add(q);
                }
            }
        }
        return qualities;
    }

    public boolean isDownloadedQuality(String quality) {
        return com.example.animelib.util.AutoQualityHelper.isDownloadedQuality(quality);
    }

    public void redownloadBrokenEpisode(
            @Nullable String failedVideoUrl,
            @Nullable ExecutorService executor,
            @Nullable EpisodesManager episodesManager,
            @Nullable PlayersManager playersManager,
            @Nullable PlayerQualityController qualityController,
            @Nullable PlayerOfflineController offlineController,
            @Nullable PlayerVideoResolverController videoResolverController,
            @Nullable Runnable requestNotificationPermissionAction) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        if (!OfflineSyncManager.isNetworkAvailable(activity)) {
            CustomToast.showWarning(activity, "Нет подключения к интернету для перекачивания эпизода");
            return;
        }

        Runnable work = () -> {
            DownloadedEpisodeEntity dep = null;
            if (databaseManager != null && failedVideoUrl != null && !failedVideoUrl.trim().isEmpty()) {
                dep = databaseManager.findEpisodeByPath(failedVideoUrl);
            }
            if (dep == null && offlineController != null) {
                dep = offlineController.getDownloadedEpisodeForActive();
                if (dep == null) {
                    dep = offlineController.getCurrentOfflineEpisode();
                }
            }

            EpisodesListResponse.EpisodeItem curEp = episodesManager != null ? episodesManager.getCurrentEpisode() : null;
            EpisodeResponse.PlayerData curPd = playersManager != null ? playersManager.getCurrentPlayerData() : null;

            String animeId = dep != null && dep.getAnimeId() != null && !dep.getAnimeId().trim().isEmpty()
                    ? dep.getAnimeId().trim()
                    : (callback != null ? callback.getAnimeId() : null);

            String animeTitle = dep != null && dep.getAnimeTitle() != null && !dep.getAnimeTitle().trim().isEmpty()
                    ? dep.getAnimeTitle().trim()
                    : (callback != null ? callback.getAnimeTitle() : null);

            String posterUrl = callback != null ? callback.getPosterUrl() : null;
            if ((posterUrl == null || posterUrl.trim().isEmpty()) && databaseManager != null && animeId != null) {
                DownloadedAnimeEntity animeEntity = databaseManager.getDownloadedAnimeSync(animeId);
                if (animeEntity != null) {
                    if (posterUrl == null || posterUrl.trim().isEmpty()) {
                        posterUrl = animeEntity.getPosterUrl();
                    }
                    if ((animeTitle == null || animeTitle.trim().isEmpty()) && animeEntity.getTitle() != null) {
                        animeTitle = animeEntity.getTitle();
                    }
                }
            }

            int episodeId = dep != null && dep.getEpisodeId() > 0
                    ? dep.getEpisodeId()
                    : (curEp != null ? curEp.getId() : 0);
            String episodeNumber = dep != null && dep.getEpisodeNumber() != null && !dep.getEpisodeNumber().trim().isEmpty()
                    ? dep.getEpisodeNumber().trim()
                    : (curEp != null && curEp.getNumber() != null ? curEp.getNumber().trim() : "1");
            String episodeName = dep != null && dep.getEpisodeName() != null
                    ? dep.getEpisodeName()
                    : (curEp != null ? curEp.getName() : "");

            String teamName = dep != null && dep.getTeamName() != null && !dep.getTeamName().trim().isEmpty()
                    ? dep.getTeamName().trim()
                    : ((curPd != null && curPd.getTeam() != null && curPd.getTeam().getName() != null)
                            ? curPd.getTeam().getName().trim() : "Озвучка");
            int teamId = dep != null && dep.getTeamId() > 0
                    ? dep.getTeamId()
                    : ((curPd != null && curPd.getTeam() != null) ? curPd.getTeam().getId() : 0);
            int playerId = dep != null && dep.getPlayerId() > 0
                    ? dep.getPlayerId()
                    : (curPd != null ? curPd.getId() : 0);
            int translationTypeId = (curPd != null && curPd.getTranslationType() != null)
                    ? curPd.getTranslationType().getId() : 0;
            String playerType = dep != null && dep.getPlayerType() != null && !dep.getPlayerType().trim().isEmpty()
                    ? dep.getPlayerType().trim()
                    : (curPd != null && curPd.getPlayer() != null ? curPd.getPlayer().trim() : "animelib");

            String rawQuality = dep != null && dep.getQuality() != null && !dep.getQuality().trim().isEmpty()
                    ? dep.getQuality().trim()
                    : (qualityController != null ? qualityController.getPreferredQuality() : "1080p");
            String normalizedQuality = AutoQualityHelper.normalizeResolutionLabel(rawQuality);
            if (normalizedQuality == null || normalizedQuality.isEmpty() || "Авто".equalsIgnoreCase(normalizedQuality)) {
                normalizedQuality = "1080p";
            }
            String qualityNum = normalizedQuality.replace("p", "").trim();
            if (qualityNum.isEmpty()) {
                qualityNum = "1080";
            }

            if (animeId == null || animeId.isEmpty() || episodeId <= 0) {
                Runnable warn = () -> CustomToast.showWarning(activity,
                        "Не удалось определить параметры эпизода для перекачивания");
                if (callback != null) callback.safeRunOnUiThread(warn);
                else activity.runOnUiThread(warn);
                return;
            }

            final DownloadTask task = new DownloadTask(
                    animeId,
                    animeTitle != null && !animeTitle.isEmpty() ? animeTitle : ("Аниме #" + animeId),
                    posterUrl,
                    episodeId,
                    episodeNumber,
                    episodeName,
                    teamName,
                    teamId,
                    playerId,
                    translationTypeId,
                    playerType,
                    qualityNum
            );

            // Удаляем повреждённый файл и запись в БД синхронно на фоновом потоке до постановки в очередь
            if (dep != null && databaseManager != null) {
                databaseManager.deleteDownloadedEpisodeSync(dep.getId(), dep.getAnimeId());
            }
            if (failedVideoUrl != null) {
                FileUtils.deleteDownloadedEpisodeFiles(failedVideoUrl);
                FileUtils.deleteDownloadTempFiles(failedVideoUrl);
            }
            File expectedOutFile = DownloadsManager.resolveOutputFileForTask(activity, task);
            FileUtils.deleteDownloadedEpisodeFiles(expectedOutFile.getAbsolutePath());
            FileUtils.deleteDownloadTempFiles(expectedOutFile.getAbsolutePath());

            final boolean isOfflineMode = offlineController != null && offlineController.isOfflineMode();
            final DownloadedEpisodeEntity finalDep = dep;
            final String finalAnimeTitle = task.getAnimeTitle();
            final String finalEpisodeTitle = "Серия " + episodeNumber;

            Runnable uiAction = () -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;

                if (requestNotificationPermissionAction != null) {
                    requestNotificationPermissionAction.run();
                }

                if (isOfflineMode) {
                    attachOfflineRedownloadListener(expectedOutFile, finalAnimeTitle, finalEpisodeTitle, offlineController);
                }

                DownloadService.forceRedownload(activity, task);
                CustomToast.showInfo(activity, "Перекачивание эпизода запущено: " + finalEpisodeTitle);

                if (qualityController != null) {
                    qualityController.setUsingDownloadedSource(false);
                    qualityController.refreshQualityUiState();
                }

                if (!isOfflineMode) {
                    boolean canStreamOnline = curPd != null
                            && (offlineController == null || !offlineController.isSyntheticPlayerData(curPd));
                    if (canStreamOnline && videoResolverController != null) {
                        videoResolverController.onPlayerSelected(curPd);
                    } else if (playersManager != null && episodeId > 0) {
                        playersManager.loadPlayersForEpisode(episodeId, false);
                    } else {
                        showDownloadProgressBottomSheet();
                    }
                } else {
                    showDownloadProgressBottomSheet();
                }
            };

            if (callback != null) {
                callback.safeRunOnUiThread(uiAction);
            } else {
                activity.runOnUiThread(uiAction);
            }
        };

        if (executor != null) {
            executor.execute(work);
        } else {
            new Thread(work, "redownload-episode-init").start();
        }
    }

    private void attachOfflineRedownloadListener(
            File expectedOutFile,
            String animeTitle,
            String episodeTitle,
            PlayerOfflineController offlineController) {
        if (redownloadOfflineListener != null) {
            DownloadService.removeProgressListener(redownloadOfflineListener);
            redownloadOfflineListener = null;
        }
        redownloadOfflineListener = new DownloadService.ProgressListener() {
            @Override
            public void onProgress(int currentTaskIndex, int totalTasks, int taskPercent, String currentTaskTitle) {}

            @Override
            public void onFinished(int totalDownloaded, int errorCount, boolean wasCancelled) {
                DownloadService.removeProgressListener(this);
                if (redownloadOfflineListener == this) {
                    redownloadOfflineListener = null;
                }
                if (wasCancelled || activity == null || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                if (expectedOutFile.exists() && expectedOutFile.length() > 0 && offlineController != null) {
                    Runnable resumePlay = () -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        Fragment sheet = activity.getSupportFragmentManager().findFragmentByTag("DownloadProgressBottomSheet");
                        if (sheet instanceof DownloadProgressBottomSheet) {
                            ((DownloadProgressBottomSheet) sheet).dismissAllowingStateLoss();
                        }
                        CustomToast.showSuccess(activity, "Эпизод перекачан, запускаем воспроизведение");
                        offlineController.playOfflineFile(expectedOutFile.getAbsolutePath(), animeTitle, episodeTitle);
                    };
                    if (callback != null) callback.safeRunOnUiThread(resumePlay);
                    else activity.runOnUiThread(resumePlay);
                }
            }

            @Override
            public void onError(String message) {}
        };
        DownloadService.addProgressListener(redownloadOfflineListener);
    }

    public void cleanup() {
        if (progressListener != null) {
            DownloadService.removeProgressListener(progressListener);
            progressListener = null;
        }
        if (queueProgressListener != null) {
            DownloadService.removeQueueProgressListener(queueProgressListener);
            queueProgressListener = null;
        }
        if (redownloadOfflineListener != null) {
            DownloadService.removeProgressListener(redownloadOfflineListener);
            redownloadOfflineListener = null;
        }
        if (btnDownloadFromMenu != null) {
            DownloadAnimationUtils.stopDownloadAnimation(btnDownloadFromMenu);
        }
        if (downloadButton != null) {
            DownloadAnimationUtils.stopDownloadAnimation(downloadButton);
        }
        if (downloadButtonTop != null) {
            DownloadAnimationUtils.stopDownloadAnimation(downloadButtonTop);
        }
        if (portraitDownloadButton != null) {
            DownloadAnimationUtils.stopDownloadAnimation(portraitDownloadButton);
        }
    }

    public boolean isDownloading() {
        return isDownloading;
    }

    public int getCurrentDownloadPercent() {
        return currentDownloadPercent;
    }
}
