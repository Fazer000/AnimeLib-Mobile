package com.example.animelib.controllers;

import android.content.Context;
import android.util.Log;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.fragment.app.FragmentActivity;

import com.example.animelib.R;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.managers.EpisodesManager;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.services.DownloadService;
import com.example.animelib.ui.sheets.DownloadBottomSheet;
import com.example.animelib.ui.sheets.DownloadProgressBottomSheet;
import com.example.animelib.util.DownloadAnimationUtils;

import java.util.ArrayList;
import java.util.List;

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

    public void cleanup() {
        if (progressListener != null) {
            DownloadService.removeProgressListener(progressListener);
            progressListener = null;
        }
        if (queueProgressListener != null) {
            DownloadService.removeQueueProgressListener(queueProgressListener);
            queueProgressListener = null;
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
