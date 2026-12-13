package com.example.animelib.controllers;

import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException;
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;

import com.example.animelib.api.ApiCacheManager;
import com.example.animelib.api.ApiService;
import com.example.animelib.api.KodikLinksExtractor;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.data.entity.PlayerPreferences;
import com.example.animelib.managers.DownloadsManager;
import com.example.animelib.managers.EpisodesManager;
import com.example.animelib.managers.PlayersManager;
import com.example.animelib.managers.TimecodeManager;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.models.KodikResponse;
import com.example.animelib.models.OfflineEpisodeMetadata;
import com.example.animelib.util.AnimelibCdnManager;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.VideoUrlHelper;
import com.example.animelib.util.AutoQualityHelper;

import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Контроллер разрешения видеоисточников (AnimeLib, Kodik HLS, локальные скачанные файлы),
 * выбора/переключения озвучки и бесшовного авто-восстановления потоков Kodik / fallback CDN.
 */
public class PlayerVideoResolverController {

    private static final String TAG = "PlayerVideoResolver";
    private static final int MAX_SILENT_KODIK_REFETCHES = 2;

    public interface ResolverProvider {
        android.content.Context getContext();
        boolean isDownloadedQuality(String quality);
        boolean shouldPlayDownloadedFile();
        DownloadedEpisodeEntity getDownloadedEpisodeForActive();
        void setCurrentVideoUrl(String url);
        void onActiveQualityResolved(String resolvedQuality);
        String getPreferredQuality();
        void setPreferredQuality(String quality);
        boolean isEnable4K();
        String getCurrentVideoDomain();
        void showLoading(String message);
        void hideLoading();
        void showVideoErrorDialog(String title, String message, Runnable retryAction);
        void initializePlayer();
        void initializePlayer(long startPosition);
        ExoPlayer getPlayer();
        View getMenuLoadingOverlay();
        void setVideoLoading(boolean loading);
        void setHasRenderedFirstFrame(boolean rendered);
        void updatePlayPauseAndLoadingState(boolean animate);
        void setCurrentKodikResponse(KodikResponse response);
        void initializeHlsPlayer(String hlsUrl);
        void initializeHlsPlayer(String hlsUrl, long startPosition);
        void safeRunOnUiThread(Runnable runnable);
        void onPlayerSelected(EpisodeResponse.PlayerData playerData);
    }

    public interface ResolverHost {
        String getCurrentAnimeId();
        boolean isAutoPlayEnabled();
        void setAutoPlayOnPrepare(boolean autoPlayOnPrepare);
        EpisodesManager getEpisodesManager();
        PlayerEpisodesController getEpisodesController();
        PlayerQualityController getQualityController();
        PlayerPlaybackController getPlaybackController();
        PlayerProgressController getProgressController();
        PlayerDialogsController getDialogsController();
        PlayerPanelsController getPanelsController();
        PlayerOfflineController getOfflineController();
        PlayerPortraitController getPortraitController();
        PlayerAnimeInfoController getAnimeInfoController();
        void markEpisodeAndVoiceoversLoaded();
        void onEpisodeHeaderUpdateQuick();
        void onAnimeInfoHeaderFull();
        void switchMediaSource(String newVideoUrl, long startPosition, boolean playWhenReady);
        default void onVoiceoverSelected(@Nullable EpisodeResponse.PlayerData playerData, boolean isNewEpisode) {}
        default void onRedownloadBrokenEpisode(@Nullable String failedVideoUrl) {}
    }

    private final ApiService apiService;
    private final TimecodeManager timecodeManager;
    private final PlayersManager playersManager;
    private final ResolverProvider provider;
    private final Handler retryHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger activeRequestToken = new AtomicInteger(0);
    private final AtomicInteger voiceoverSwitchToken = new AtomicInteger(0);

    private ResolverHost host;
    private ExecutorService executor;
    private int playbackRestartGeneration = 0;
    private EpisodeResponse.PlayerData lastSelectedPlayerData = null;

    // Состояние авто-восстановления для текущего выбранного источника Kodik
    private String activeKodikSrc = null;
    private List<String> currentKodikCandidates = Collections.emptyList();
    private final Set<String> triedKodikUrls = new LinkedHashSet<>();
    private int kodikSilentRefetchCount = 0;

    // Состояние авто-восстановления для текущего выбранного источника AnimeLib CDN
    private final Set<String> triedAnimelibDomains = new LinkedHashSet<>();
    private final Set<Boolean> triedAnimelibDirectRoutes = new LinkedHashSet<>();
    private boolean sawNon404AnimelibError = false;
    private boolean sawHttp404AnimelibError = false;
    private boolean sawHttpForbiddenAnimelibError = false;
    private boolean hasRefreshedEpisodeOn404 = false;

    // Состояние авто-восстановления при ошибке декодирования (4K / неподдерживаемый аппаратный профиль)
    private boolean hasTriedSoftwareDecoderFallback = false;
    private boolean hasDowngradedFrom4KOnDecoderError = false;

    public PlayerVideoResolverController(ApiService apiService, TimecodeManager timecodeManager, PlayersManager playersManager, ResolverProvider provider) {
        this.apiService = apiService;
        this.timecodeManager = timecodeManager;
        this.playersManager = playersManager;
        this.provider = provider;
    }

    public void setHost(ResolverHost host, ExecutorService executor) {
        this.host = host;
        this.executor = executor;
    }

    public int getPlaybackRestartGeneration() {
        return playbackRestartGeneration;
    }

    public int incrementPlaybackRestartGeneration() {
        return ++playbackRestartGeneration;
    }

    public void cancelPendingResolutions() {
        activeRequestToken.incrementAndGet();
        voiceoverSwitchToken.incrementAndGet();
        retryHandler.removeCallbacksAndMessages(null);
    }

    public void onPlaybackStartedSuccessfully() {
        kodikSilentRefetchCount = 0;
        triedKodikUrls.clear();
        resetAnimelibRecoveryState();
        PlayerQualityController qualityCtrl = host != null ? host.getQualityController() : null;
        if (qualityCtrl != null && AnimelibCdnManager.isAnimelibCdnUrl(qualityCtrl.getCurrentVideoUrl())) {
            AnimelibCdnManager.markDomainSuccess(qualityCtrl.getCurrentVideoUrl());
        }
    }

    public void resetAnimelibRecoveryState() {
        triedAnimelibDomains.clear();
        triedAnimelibDirectRoutes.clear();
        sawNon404AnimelibError = false;
        sawHttp404AnimelibError = false;
        sawHttpForbiddenAnimelibError = false;
        hasRefreshedEpisodeOn404 = false;
    }

    public void resetKodikRecoveryState() {
        kodikSilentRefetchCount = 0;
        triedKodikUrls.clear();
        currentKodikCandidates = Collections.emptyList();
    }

    public void resetDecoderRecoveryState() {
        hasTriedSoftwareDecoderFallback = false;
        hasDowngradedFrom4KOnDecoderError = false;
    }

    public void setActiveKodikContext(String kodikSrc, KodikResponse response, String effectiveQuality) {
        if (kodikSrc != null && !kodikSrc.isEmpty()) {
            this.activeKodikSrc = kodikSrc.startsWith("http") ? kodikSrc : ("https:" + kodikSrc);
        }
        boolean enable4K = provider != null && provider.isEnable4K();
        this.currentKodikCandidates = KodikLinksExtractor.collectCandidateUrls(response, effectiveQuality, enable4K);
    }

    public void onPlayerSelected(EpisodeResponse.PlayerData playerData) {
        if (host == null || provider == null) return;

        Log.d(TAG, "Player selected: " + (playerData != null ? playerData.getPlayer() : "null"));
        host.markEpisodeAndVoiceoversLoaded();

        PlayerQualityController qualityCtrl = host.getQualityController();
        PlayerEpisodesController epCtrl = host.getEpisodesController();
        PlayerPlaybackController playbackCtrl = host.getPlaybackController();
        PlayerProgressController progressCtrl = host.getProgressController();
        PlayerAnimeInfoController animeInfoCtrl = host.getAnimeInfoController();
        PlayerPortraitController portraitCtrl = host.getPortraitController();

        resetAnimelibRecoveryState();
        resetDecoderRecoveryState();
        if (playbackCtrl != null && playbackCtrl.isPreferSoftwareVideoDecoder()) {
            playbackCtrl.recreatePlayerForDecoderMode(false);
        }
        if (playerData != null && "animelib".equalsIgnoreCase(playerData.getPlayer()) && qualityCtrl != null) {
            String resolvedDomain = AnimelibCdnManager.resolvePreferredDomain(
                    playerData.getVideoDomain(),
                    qualityCtrl.getUserSelectedVideoDomain()
            );
            qualityCtrl.setCurrentVideoDomain(resolvedDomain);
            AnimelibCdnManager.prewarmCdnDnsAsync(resolvedDomain);
            Log.d(TAG, "Resolved AnimeLib CDN domain: " + resolvedDomain + " (api=" + playerData.getVideoDomain() + ")");
        }

        ExoPlayer player = playbackCtrl != null ? playbackCtrl.getPlayer() : null;
        boolean isNew = epCtrl == null || epCtrl.isNewEpisodeSelection();
        if (isNew) {
            host.setAutoPlayOnPrepare(host.isAutoPlayEnabled());
            if (epCtrl != null) {
                epCtrl.setNewEpisodeSelection(false);
                epCtrl.setSavedPlayerPosition(0);
            }
        } else if (player != null) {
            host.setAutoPlayOnPrepare(player.getPlayWhenReady());
        } else {
            host.setAutoPlayOnPrepare(host.isAutoPlayEnabled());
        }

        if (animeInfoCtrl != null) {
            animeInfoCtrl.hidePlaceholderAnimated();
        }
        host.onEpisodeHeaderUpdateQuick();

        if (playerData != null && playerData.getPlayer() != null && playerData.getTeam() != null && !provider.shouldPlayDownloadedFile()) {
            apiService.savePlayerPreferences(playerData.getPlayer(), playerData.getTeam().getId());
        }

        final int switchToken = voiceoverSwitchToken.incrementAndGet();
        boolean canSwitchSeamlessly = player != null && (player.isPlaying() || player.getPlaybackState() == Player.STATE_READY);
        if (isNew) {
            lastSelectedPlayerData = null;
        }
        boolean sameVoiceoverSelection = isSamePlayerData(lastSelectedPlayerData, playerData);
        lastSelectedPlayerData = playerData;

        long currentPos = 0;
        boolean wasPlaying = player != null ? player.getPlayWhenReady() : host.isAutoPlayEnabled();
        if (!isNew) {
            currentPos = resolvePositionForVoiceoverSwitch(player, playbackCtrl, epCtrl, progressCtrl);
            if (currentPos > 0 && epCtrl != null) {
                epCtrl.setSavedPlayerPosition(currentPos);
            }
            if (currentPos > 0 && playbackCtrl != null) {
                playbackCtrl.recordValidPositionMs(currentPos);
            }
        }

        if (playerData != null) {
            playersManager.setCurrentPlayerData(playerData);
            host.onVoiceoverSelected(playerData, isNew);
            if (progressCtrl != null) progressCtrl.enableBookmarkButton();
            host.onEpisodeHeaderUpdateQuick();
            if (portraitCtrl != null) portraitCtrl.updatePortraitVoiceoverPlayerUI();

            String prefQuality = qualityCtrl != null ? qualityCtrl.getPreferredQuality() : provider.getPreferredQuality();
            String currentVideoUrl = qualityCtrl != null ? qualityCtrl.getCurrentVideoUrl() : null;

            if (!isNew && provider.shouldPlayDownloadedFile() && qualityCtrl != null) {
                DownloadedEpisodeEntity downloadedEp = provider.getDownloadedEpisodeForActive();
                if (downloadedEp != null && downloadedEp.getLocalFilePath() != null) {
                    File localFile = new File(downloadedEp.getLocalFilePath());
                    if (localFile.exists() && localFile.length() > 0) {
                        String localUrl = Uri.fromFile(localFile).toString();
                        String downloadedLabel = PlayerDownloadController.formatDownloadedOptionLabel(downloadedEp);
                        if (localUrl.equals(currentVideoUrl) && sameVoiceoverSelection && canSwitchSeamlessly) {
                            if (playbackCtrl != null) playbackCtrl.cleanupBackgroundPlayer();
                            if (timecodeManager != null) timecodeManager.setTimecodes(playerData);
                            qualityCtrl.refreshQualityUiState();
                            host.onAnimeInfoHeaderFull();
                            return;
                        }
                        String downloadedQuality = AutoQualityHelper.normalizeResolutionLabel(downloadedEp.getQuality());
                        boolean allowSeamlessLocal = PlayerQualityController.shouldUseSeamlessSwitch(
                                downloadedQuality, qualityCtrl.getActivePlayingQuality(), localUrl, currentVideoUrl);
                        qualityCtrl.setActivePlayingQuality(downloadedQuality);
                        qualityCtrl.refreshQualityUiState();
                        if (timecodeManager != null) timecodeManager.setTimecodes(playerData);
                        host.onAnimeInfoHeaderFull();
                        if (canSwitchSeamlessly && allowSeamlessLocal) {
                            qualityCtrl.switchQualitySeamlesslyInternal(downloadedLabel, prefQuality, localUrl);
                        } else {
                            qualityCtrl.setCurrentVideoUrl(localUrl);
                            host.switchMediaSource(localUrl, currentPos, wasPlaying);
                        }
                        return;
                    }
                }
            }

            if (!isNew && !provider.shouldPlayDownloadedFile() && qualityCtrl != null) {
                if ("animelib".equalsIgnoreCase(playerData.getPlayer())) {
                    String prevActiveQuality = qualityCtrl.getActivePlayingQuality();
                    String newVideoUrl = qualityCtrl.resolveAnimelibUrl(playerData, prefQuality);
                    if (newVideoUrl != null) {
                        if (newVideoUrl.equals(currentVideoUrl) && sameVoiceoverSelection && canSwitchSeamlessly) {
                            if (playbackCtrl != null) playbackCtrl.cleanupBackgroundPlayer();
                            qualityCtrl.refreshQualityUiState();
                            if (timecodeManager != null) timecodeManager.setTimecodes(playerData);
                            host.onAnimeInfoHeaderFull();
                            return;
                        }
                        Log.d(TAG, "Seamlessly switching voiceover (Animelib)");
                        qualityCtrl.refreshQualityUiState();
                        if (timecodeManager != null) timecodeManager.setTimecodes(playerData);
                        host.onAnimeInfoHeaderFull();
                        String resolvedLabel = (qualityCtrl.getActivePlayingQuality() != null && !qualityCtrl.getActivePlayingQuality().isEmpty())
                                ? qualityCtrl.getActivePlayingQuality() : prefQuality;
                        boolean allowSeamlessAnimelib = PlayerQualityController.shouldUseSeamlessSwitch(
                                resolvedLabel, prevActiveQuality, newVideoUrl, currentVideoUrl);
                        if (canSwitchSeamlessly && allowSeamlessAnimelib) {
                            qualityCtrl.switchQualitySeamlesslyInternal(resolvedLabel, prefQuality, newVideoUrl);
                        } else {
                            qualityCtrl.setCurrentVideoUrl(newVideoUrl);
                            host.switchMediaSource(newVideoUrl, currentPos, wasPlaying);
                        }
                        return;
                    }
                } else if ("kodik".equalsIgnoreCase(playerData.getPlayer())) {
                    String kodikSrc = playerData.getSrc();
                    if (kodikSrc != null && !kodikSrc.isEmpty()) {
                        if (!kodikSrc.startsWith("http")) kodikSrc = "https:" + kodikSrc;
                        final String finalKodikSrc = kodikSrc;
                        final long posToRestore = currentPos;
                        final boolean playState = wasPlaying;
                        final boolean shouldBeSeamless = canSwitchSeamlessly;
                        final int switchGen = playbackRestartGeneration;
                        if (!shouldBeSeamless) {
                            provider.showLoading("Загрузка озвучки...");
                        }
                        apiService.fetchKodikVideoLinks(finalKodikSrc, false, new ApiService.KodikVideoCallback() {
                            @Override
                            public void onKodikVideoReceived(KodikResponse response) {
                                provider.safeRunOnUiThread(() -> {
                                    if (switchToken != voiceoverSwitchToken.get() || switchGen != playbackRestartGeneration) {
                                        return;
                                    }
                                    if (!shouldBeSeamless) {
                                        provider.hideLoading();
                                    }
                                    provider.setCurrentKodikResponse(response);
                                    resetKodikRecoveryState();
                                    setActiveKodikContext(finalKodikSrc, response, prefQuality);

                                    String newVideoUrl = qualityCtrl.resolveKodikHlsUrlWithContext(response, prefQuality);
                                    qualityCtrl.refreshQualityUiState();
                                    String latestUrl = qualityCtrl.getCurrentVideoUrl();
                                    ExoPlayer livePlayer = playbackCtrl != null ? playbackCtrl.getPlayer() : null;
                                    boolean liveReady = livePlayer != null && (livePlayer.isPlaying() || livePlayer.getPlaybackState() == Player.STATE_READY);
                                    if (newVideoUrl != null) {
                                        if (timecodeManager != null) timecodeManager.setTimecodes(playerData);
                                        host.onAnimeInfoHeaderFull();
                                        if (newVideoUrl.equals(latestUrl) && sameVoiceoverSelection && liveReady) {
                                            if (playbackCtrl != null) playbackCtrl.cleanupBackgroundPlayer();
                                            return;
                                        }
                                        String resolvedLabel = (qualityCtrl.getActivePlayingQuality() != null && !qualityCtrl.getActivePlayingQuality().isEmpty())
                                                ? qualityCtrl.getActivePlayingQuality() : prefQuality;
                                        boolean allowSeamlessKodik = PlayerQualityController.shouldUseSeamlessSwitch(
                                                resolvedLabel, null, newVideoUrl, latestUrl);
                                        if (allowSeamlessKodik && shouldBeSeamless && liveReady) {
                                            qualityCtrl.switchQualitySeamlesslyInternal(resolvedLabel, prefQuality, newVideoUrl);
                                        } else {
                                            qualityCtrl.setCurrentVideoUrl(newVideoUrl);
                                            host.switchMediaSource(newVideoUrl, posToRestore, playState);
                                        }
                                    } else {
                                        if (epCtrl != null) epCtrl.setSavedPlayerPosition(Math.max(0L, posToRestore));
                                        stopCurrentPlaybackAndRestartVoiceover(playerData);
                                    }
                                });
                            }

                            @Override
                            public void onError(String error) {
                                provider.safeRunOnUiThread(() -> {
                                    if (switchToken != voiceoverSwitchToken.get() || switchGen != playbackRestartGeneration) {
                                        return;
                                    }
                                    provider.hideLoading();
                                    if (epCtrl != null) epCtrl.setSavedPlayerPosition(Math.max(0L, posToRestore));
                                    stopCurrentPlaybackAndRestartVoiceover(playerData);
                                });
                            }
                        });
                        return;
                    }
                }
            }
        }

        stopCurrentPlaybackAndRestartVoiceover(playerData);
    }

    private static boolean isSamePlayerData(@Nullable EpisodeResponse.PlayerData a, @Nullable EpisodeResponse.PlayerData b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.getId() > 0 && b.getId() > 0) {
            return a.getId() == b.getId();
        }
        boolean samePlayer = a.getPlayer() != null && a.getPlayer().equalsIgnoreCase(b.getPlayer());
        int teamA = a.getTeam() != null ? a.getTeam().getId() : -1;
        int teamB = b.getTeam() != null ? b.getTeam().getId() : -1;
        String srcA = a.getSrc() != null ? a.getSrc() : "";
        String srcB = b.getSrc() != null ? b.getSrc() : "";
        return samePlayer && teamA == teamB && srcA.equals(srcB);
    }

    private long resolvePositionForVoiceoverSwitch(@Nullable ExoPlayer player,
                                                   @Nullable PlayerPlaybackController playbackCtrl,
                                                   @Nullable PlayerEpisodesController epCtrl,
                                                   @Nullable PlayerProgressController progressCtrl) {
        if (player != null) {
            long live = player.getCurrentPosition();
            if (live > 0) return live;
        }
        if (epCtrl != null && epCtrl.getSavedPlayerPosition() > 0) {
            return epCtrl.getSavedPlayerPosition();
        }
        if (playbackCtrl != null) {
            long recorded = playbackCtrl.resolveCurrentPlaybackPositionMs();
            if (recorded > 0) return recorded;
        }
        EpisodesManager em = host != null ? host.getEpisodesManager() : null;
        if (progressCtrl != null && em != null && em.getCurrentEpisode() != null) {
            long fromProgress = progressCtrl.getLastValidPositionMsForEpisode(em.getCurrentEpisode().getId());
            if (fromProgress > 0) return fromProgress;
        }
        return 0L;
    }

    public void stopCurrentPlaybackAndRestartVoiceover(EpisodeResponse.PlayerData playerData) {
        if (host == null || provider == null) return;
        PlayerPlaybackController playback = host.getPlaybackController();
        PlayerPanelsController panels = host.getPanelsController();
        PlayerProgressController progressCtrl = host.getProgressController();
        PlayerEpisodesController epCtrl = host.getEpisodesController();
        PlayerQualityController qualityCtrl = host.getQualityController();

        if (progressCtrl != null) {
            progressCtrl.capturePlaybackSnapshot();
        }
        if (playback != null) {
            playback.preservePlayerAspectRatio();
            playback.stopCurrentPlayback();
        }
        if (panels != null) {
            panels.applyPlayerSidePanelTransform(0f);
        }

        cancelPendingResolutions();

        if (playerData == null) {
            return;
        }

        final int restartGen = incrementPlaybackRestartGeneration();
        final long startPosition = epCtrl != null ? epCtrl.consumeStartPosition() : 0L;

        playersManager.setCurrentPlayerData(playerData);
        if (progressCtrl != null) {
            progressCtrl.enableBookmarkButton();
        }

        Log.d(TAG, "Player selected, ready to start playback with startPosition=" + startPosition + "ms");

        if (qualityCtrl != null && (qualityCtrl.isPreferredQualityLoadedFromDb() || qualityCtrl.isPreferredQualityChangedByUser())) {
            qualityCtrl.setPreferredQuality(AutoQualityHelper.sanitizeSavedOnlineQuality(qualityCtrl.getPreferredQuality()));
            launchPlayerAfterQualityReady(playerData, restartGen, startPosition);
            return;
        }

        if (executor != null) {
            executor.execute(() -> {
                if (qualityCtrl != null) {
                    qualityCtrl.ensurePreferredQualityLoadedSync(apiService);
                }
                provider.safeRunOnUiThread(() -> launchPlayerAfterQualityReady(playerData, restartGen, startPosition));
            });
        } else {
            launchPlayerAfterQualityReady(playerData, restartGen, startPosition);
        }
    }

    private void launchPlayerAfterQualityReady(EpisodeResponse.PlayerData playerData, int restartGen, long startPosition) {
        if (restartGen != playbackRestartGeneration || host == null || provider == null) {
            Log.d(TAG, "Ignoring stale playback restart task (gen=" + restartGen + ")");
            return;
        }

        if (!provider.shouldPlayDownloadedFile() && playerData.getPlayer() != null && playerData.getTeam() != null && playerData.getTeam().getId() > 0) {
            apiService.savePlayerPreferences(playerData.getPlayer(), playerData.getTeam().getId());
        }

        PlayerQualityController qualityCtrl = host.getQualityController();
        if (qualityCtrl != null) {
            qualityCtrl.refreshQualityUiState();
        }

        if (playerData.getPlayer() != null && "animelib".equalsIgnoreCase(playerData.getPlayer())) {
            handleAnimelibPlayer(playerData, startPosition);
        } else if (playerData.getPlayer() != null && "kodik".equalsIgnoreCase(playerData.getPlayer())) {
            handleKodikPlayer(playerData, startPosition);
        } else if (provider.shouldPlayDownloadedFile()) {
            handleAnimelibPlayer(playerData, startPosition);
        }

        host.onAnimeInfoHeaderFull();
    }

    public void showPlayerSelectionDialogWithAutoSelect(List<EpisodeResponse.PlayerData> players) {
        if (provider == null || host == null) return;
        provider.hideLoading();

        DownloadedEpisodeEntity downloadedEp = provider.getDownloadedEpisodeForActive();
        if (downloadedEp != null && downloadedEp.getLocalFilePath() != null && new File(downloadedEp.getLocalFilePath()).exists() && provider.shouldPlayDownloadedFile()) {
            PlayerOfflineController offlineCtrl = host.getOfflineController();
            if (offlineCtrl != null) {
                offlineCtrl.syncCurrentPlayerDataForDownloadedIfNeeded();
            }
            provider.safeRunOnUiThread(() -> {
                if (host.getPortraitController() != null) {
                    host.getPortraitController().updatePortraitVoiceoverPlayerUI();
                }
                View overlay = provider.getMenuLoadingOverlay();
                if (overlay != null) overlay.setVisibility(View.GONE);
            });
            return;
        }

        if (executor == null) return;
        executor.execute(() -> {
            PlayerPreferences prefs = apiService.loadPlayerPreferences();
            EpisodeResponse.PlayerData matchingPlayer = (prefs != null)
                    ? PlayerMetadataHelper.findBestSavedPlayerMatch(players, prefs.getPlayer(), prefs.getTeamId())
                    : null;

            final EpisodeResponse.PlayerData finalMatchingPlayer = matchingPlayer;
            provider.safeRunOnUiThread(() -> {
                if (finalMatchingPlayer != null) {
                    onPlayerSelected(finalMatchingPlayer);
                } else if (players != null && !players.isEmpty()) {
                    onPlayerSelected(players.get(0));
                }
                View overlay = provider.getMenuLoadingOverlay();
                if (overlay != null) overlay.setVisibility(View.GONE);
            });
        });
    }

    public void handlePlaybackError(PlaybackException error) {
        if (host == null || provider == null) return;
        Log.e(TAG, "Playback error: " + (error != null ? error.getMessage() : "unknown"), error);

        PlayerQualityController qualityCtrl = host.getQualityController();
        PlayerPlaybackController playback = host.getPlaybackController();
        EpisodesManager em = host.getEpisodesManager();

        ExoPlayer player = playback != null ? playback.getPlayer() : null;
        long livePos = player != null ? Math.max(0L, player.getCurrentPosition()) : 0L;
        final long resumePos = (livePos > 0L || playback == null)
                ? livePos
                : Math.max(0L, playback.getLastKnownValidPositionMs());
        String currentVideoUrl = qualityCtrl != null ? qualityCtrl.getCurrentVideoUrl() : null;

        if (isVideoDecoderOrFormatError(error)) {
            if (tryRecoverFromVideoDecoderError(error, qualityCtrl, playback, currentVideoUrl, resumePos)) {
                return;
            }
            if (playback != null && playback.isPreferSoftwareVideoDecoder()) {
                playback.recreatePlayerForDecoderMode(false);
            }
            showPlaybackFailureDialog(error, resumePos, currentVideoUrl, buildErrorLog(error));
            return;
        }

        boolean isKodikActive = (playersManager != null
                && playersManager.getCurrentPlayerData() != null
                && "kodik".equalsIgnoreCase(playersManager.getCurrentPlayerData().getPlayer()))
                || ApiService.isKodikStreamUrl(currentVideoUrl);
        if (isKodikActive && tryRecoverKodikPlayback(currentVideoUrl, resumePos)) {
            return;
        }

        boolean is404Error = isHttpNotFoundError(error);
        boolean isForbiddenError = isHttpForbiddenError(error);
        if (qualityCtrl != null && AnimelibCdnManager.isAnimelibCdnUrl(currentVideoUrl)) {
            String failedDomain = AnimelibCdnManager.extractDomainKeyFromUrl(currentVideoUrl);
            if (failedDomain == null) {
                failedDomain = AnimelibCdnManager.normalizeDomainKey(qualityCtrl.getCurrentVideoDomain());
            }
            if (failedDomain != null) {
                triedAnimelibDomains.add(failedDomain);
                if (is404Error) {
                    sawHttp404AnimelibError = true;
                    AnimelibCdnManager.clearLastWorkingDomainIfMatches(failedDomain);
                } else {
                    if (isForbiddenError) {
                        sawHttpForbiddenAnimelibError = true;
                    }
                    sawNon404AnimelibError = true;
                    AnimelibCdnManager.markDomainFailed(failedDomain);
                }
            } else if (is404Error) {
                sawHttp404AnimelibError = true;
            } else {
                if (isForbiddenError) {
                    sawHttpForbiddenAnimelibError = true;
                }
                sawNon404AnimelibError = true;
            }

            EpisodeResponse.PlayerData activePd = playersManager != null ? playersManager.getCurrentPlayerData() : null;
            String nextDomain = AnimelibCdnManager.findNextFallbackDomain(
                    currentVideoUrl, failedDomain, triedAnimelibDomains);
            if (nextDomain != null && activePd != null && "animelib".equalsIgnoreCase(activePd.getPlayer())) {
                Log.w(TAG, "CDN server " + failedDomain + " failed/stalled. Trying fallback CDN server: " + nextDomain);
                triedAnimelibDomains.add(nextDomain);
                qualityCtrl.setCurrentVideoDomain(nextDomain);
                AnimelibCdnManager.prewarmCdnDnsAsync(nextDomain);
                handleAnimelibPlayer(activePd, resumePos);
                return;
            }

            if (sawNon404AnimelibError
                    && activePd != null
                    && "animelib".equalsIgnoreCase(activePd.getPlayer())
                    && AnimelibCdnManager.tryToggleVpnRoute(provider.getContext(), triedAnimelibDirectRoutes)) {
                triedAnimelibDomains.clear();
                String freshDomain = AnimelibCdnManager.resolvePreferredDomain(
                        activePd.getVideoDomain(), qualityCtrl.getUserSelectedVideoDomain());
                Log.w(TAG, "All AnimeLib CDN servers failed on current VPN route. Retrying via alternate route on: " + freshDomain);
                triedAnimelibDomains.add(freshDomain);
                qualityCtrl.setCurrentVideoDomain(freshDomain);
                AnimelibCdnManager.prewarmCdnDnsAsync(freshDomain);
                handleAnimelibPlayer(activePd, resumePos);
                return;
            }

            if (triedAnimelibDirectRoutes.size() > 1) {
                AnimelibCdnManager.resetPreferDirectOverVpn();
            }

            if ((is404Error || sawHttp404AnimelibError || isForbiddenError || sawHttpForbiddenAnimelibError)
                    && activePd != null
                    && "animelib".equalsIgnoreCase(activePd.getPlayer())) {
                EpisodesListResponse.EpisodeItem currentEp = em != null ? em.getCurrentEpisode() : null;
                int epId = currentEp != null ? currentEp.getId() : 0;
                if (!hasRefreshedEpisodeOn404 && epId > 0 && apiService != null) {
                    hasRefreshedEpisodeOn404 = true;
                    final int requestToken = activeRequestToken.incrementAndGet();
                    final int restartGen = playbackRestartGeneration;
                    final String logDetailsSnapshot = buildErrorLog(error);
                    ApiCacheManager.EPISODE_DATA.remove(epId);
                    provider.showLoading("Обновление ссылок серии...");
                    apiService.fetchEpisodeData(epId, new ApiService.EpisodeDataCallback() {
                        @Override
                        public void onEpisodeDataReceived(EpisodeResponse response) {
                            provider.safeRunOnUiThread(() -> {
                                if (requestToken != activeRequestToken.get() || restartGen != playbackRestartGeneration) {
                                    return;
                                }
                                provider.hideLoading();
                                EpisodeResponse.PlayerData refreshedPd = findMatchingRefreshedPlayer(response, activePd);
                                if (refreshedPd != null && hasDifferentAnimelibVideoSources(activePd, refreshedPd)) {
                                    Log.w(TAG, "Episode data refreshed after 404/403; retrying with updated video URLs");
                                    playersManager.setCurrentPlayerData(refreshedPd);
                                    triedAnimelibDomains.clear();
                                    triedAnimelibDirectRoutes.clear();
                                    sawNon404AnimelibError = false;
                                    sawHttp404AnimelibError = false;
                                    sawHttpForbiddenAnimelibError = false;
                                    String freshDomain = AnimelibCdnManager.resolvePreferredDomain(
                                            refreshedPd.getVideoDomain(), qualityCtrl.getUserSelectedVideoDomain());
                                    triedAnimelibDomains.add(freshDomain);
                                    qualityCtrl.setCurrentVideoDomain(freshDomain);
                                    AnimelibCdnManager.prewarmCdnDnsAsync(freshDomain);
                                    handleAnimelibPlayer(refreshedPd, resumePos);
                                    return;
                                }
                                showPlaybackFailureDialog(error, resumePos, currentVideoUrl, logDetailsSnapshot);
                            });
                        }

                        @Override
                        public void onError(String err) {
                            provider.safeRunOnUiThread(() -> {
                                if (requestToken != activeRequestToken.get() || restartGen != playbackRestartGeneration) {
                                    return;
                                }
                                provider.hideLoading();
                                showPlaybackFailureDialog(error, resumePos, currentVideoUrl, logDetailsSnapshot);
                            });
                        }
                    });
                    return;
                }
            }
        }

        showPlaybackFailureDialog(error, resumePos, currentVideoUrl, buildErrorLog(error));
    }

    private void showPlaybackFailureDialog(
            @Nullable PlaybackException error,
            long resumePos,
            @Nullable String currentVideoUrl,
            String logDetails) {
        PlayerEpisodesController epCtrl = host != null ? host.getEpisodesController() : null;
        PlayerDialogsController dialogsCtrl = host != null ? host.getDialogsController() : null;
        EpisodesManager em = host != null ? host.getEpisodesManager() : null;

        boolean is404 = isHttpNotFoundError(error) || sawHttp404AnimelibError;
        boolean isDecoderError = isVideoDecoderOrFormatError(error);
        String errorMsg;
        if (is404) {
            errorMsg = "Видеофайл не найден на сервере (HTTP 404). Попробуйте выбрать другую озвучку.";
        } else if (isDecoderError) {
            errorMsg = "Устройство не поддерживает аппаратное или программное декодирование этого видео (кодек/4K-профиль). Попробуйте снизить качество до 1080p или выбрать другую озвучку.";
        } else {
            errorMsg = "Ошибка воспроизведения: " + (error != null ? error.getMessage() : "неизвестная ошибка");
        }

        if (dialogsCtrl != null) {
            Runnable retryAction = () -> {
                resetKodikRecoveryState();
                resetAnimelibRecoveryState();
                resetDecoderRecoveryState();
                AnimelibCdnManager.resetPreferDirectOverVpn();
                PlayerPlaybackController playbackCtrl = host != null ? host.getPlaybackController() : null;
                if (playbackCtrl != null && playbackCtrl.isPreferSoftwareVideoDecoder()) {
                    playbackCtrl.recreatePlayerForDecoderMode(false);
                }
                EpisodesListResponse.EpisodeItem ep = em != null ? em.getCurrentEpisode() : null;
                if (ep != null && ep.getId() > 0) {
                    ApiCacheManager.EPISODE_DATA.remove(ep.getId());
                }
                if (playersManager != null && playersManager.getCurrentPlayerData() != null) {
                    EpisodeResponse.PlayerData pd = playersManager.getCurrentPlayerData();
                    if ("kodik".equalsIgnoreCase(pd.getPlayer()) && apiService != null && pd.getSrc() != null) {
                        apiService.invalidateKodikCache(pd.getSrc());
                    }
                    if (epCtrl != null) epCtrl.setSavedPlayerPosition(resumePos);
                    onPlayerSelected(pd);
                } else if (currentVideoUrl != null) {
                    retryWithUrl(currentVideoUrl);
                }
            };

            if (isCorruptedDownloadedFileError(error, currentVideoUrl, provider.shouldPlayDownloadedFile())) {
                String downloadedErrorMsg = "Не удалось воспроизвести скачанный эпизод: файл повреждён или загружен не полностью. Перекачайте эпизод, чтобы восстановить воспроизведение.";
                dialogsCtrl.showDownloadedVideoErrorDialog(
                        "Ошибка скачанного файла",
                        downloadedErrorMsg,
                        logDetails,
                        retryAction,
                        () -> host.onRedownloadBrokenEpisode(currentVideoUrl)
                );
                return;
            }

            dialogsCtrl.showVideoErrorDialog("Ошибка воспроизведения", errorMsg, logDetails, retryAction, false);
        }
    }

    private boolean tryRecoverFromVideoDecoderError(
            @Nullable PlaybackException error,
            @Nullable PlayerQualityController qualityCtrl,
            @Nullable PlayerPlaybackController playback,
            @Nullable String currentVideoUrl,
            long resumePos
    ) {
        if (provider == null || playback == null || currentVideoUrl == null || currentVideoUrl.isEmpty()) {
            return false;
        }

        // Этап 1: Переключаемся на программный декодер (c2.android.* / OMX.google.*), сохраняя 4K
        if (!hasTriedSoftwareDecoderFallback && !playback.isPreferSoftwareVideoDecoder()) {
            hasTriedSoftwareDecoderFallback = true;
            Log.w(TAG, "Hardware video decoder failed ("
                    + (error != null ? error.getErrorCodeName() : "unknown")
                    + "), retrying same stream with software video decoder fallback: " + currentVideoUrl);
            provider.setVideoLoading(true);
            provider.setHasRenderedFirstFrame(false);
            provider.updatePlayPauseAndLoadingState(true);
            playback.recreatePlayerForDecoderMode(true);
            if (PlayerPlaybackController.isHlsStreamUrl(currentVideoUrl)) {
                provider.initializeHlsPlayer(currentVideoUrl, Math.max(0L, resumePos));
            } else {
                provider.initializePlayer(Math.max(0L, resumePos));
            }
            return true;
        }

        // Этап 2: Если 4K не воспроизводится даже программным декодером — мягко понижаем до 1440p/1080p с HW-декодером
        if (!hasDowngradedFrom4KOnDecoderError
                && qualityCtrl != null
                && !provider.shouldPlayDownloadedFile()
                && is4KQualityOrUrl(qualityCtrl.getActivePlayingQuality(), qualityCtrl.getPreferredQuality(), currentVideoUrl)) {
            EpisodeResponse.PlayerData activePd = playersManager != null ? playersManager.getCurrentPlayerData() : null;
            List<String> available = playersManager != null ? playersManager.getAvailableQualities() : null;
            String fallbackQuality = PlayerMetadataHelper.findLowerQualityForStall(available, "2160p");
            if (activePd != null && fallbackQuality != null && !fallbackQuality.isEmpty()) {
                String fallbackUrl = qualityCtrl.resolveUrlForQuality(activePd, fallbackQuality);
                if (fallbackUrl != null && !fallbackUrl.isEmpty() && !fallbackUrl.equals(currentVideoUrl)) {
                    hasDowngradedFrom4KOnDecoderError = true;
                    hasTriedSoftwareDecoderFallback = false;
                    Log.w(TAG, "4K decoding failed even with software fallback; downgrading gracefully to " + fallbackQuality);
                    if (playback.isPreferSoftwareVideoDecoder()) {
                        playback.recreatePlayerForDecoderMode(false);
                    }
                    qualityCtrl.setActivePlayingQuality(fallbackQuality);
                    qualityCtrl.setCurrentVideoUrl(fallbackUrl);
                    qualityCtrl.refreshQualityUiState();
                    provider.setVideoLoading(true);
                    provider.setHasRenderedFirstFrame(false);
                    provider.updatePlayPauseAndLoadingState(true);
                    if (provider.getContext() != null) {
                        CustomToast.showWarning(
                                provider.getContext(),
                                "Устройство не поддерживает декодирование 4K — переключено на " + fallbackQuality
                        );
                    }
                    if (PlayerPlaybackController.isHlsStreamUrl(fallbackUrl)) {
                        provider.initializeHlsPlayer(fallbackUrl, Math.max(0L, resumePos));
                    } else {
                        provider.initializePlayer(Math.max(0L, resumePos));
                    }
                    return true;
                }
            }
        }

        return false;
    }

    @OptIn(markerClass = UnstableApi.class)
    public static boolean isVideoDecoderOrFormatError(@Nullable PlaybackException error) {
        if (error == null) return false;
        return isVideoDecoderOrFormatError(error.errorCode, error.getCause());
    }

    @OptIn(markerClass = UnstableApi.class)
    public static boolean isVideoDecoderOrFormatError(int errorCode, @Nullable Throwable initialCause) {
        if (errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                || errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
                || errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                || errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                || errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                || errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED
                || errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED) {
            return true;
        }
        Throwable cause = initialCause;
        int depth = 0;
        while (cause != null && depth < 6) {
            if (cause instanceof MediaCodecRenderer.DecoderInitializationException
                    || cause instanceof MediaCodecDecoderException
                    || cause instanceof android.media.MediaCodec.CodecException) {
                return true;
            }
            cause = cause.getCause();
            depth++;
        }
        return false;
    }

    static boolean is4KQualityOrUrl(
            @Nullable String activeQuality,
            @Nullable String preferredQuality,
            @Nullable String videoUrl
    ) {
        if (AutoQualityHelper.extractResolution(activeQuality) >= 2160) return true;
        if (PlayerPlaybackController.isHighResStreamUrl(videoUrl)) return true;
        return activeQuality == null && AutoQualityHelper.extractResolution(preferredQuality) >= 2160;
    }

    public static boolean isHttpNotFoundError(@Nullable PlaybackException error) {
        return error != null && isHttpNotFoundError(error.getCause());
    }

    public static boolean isHttpNotFoundError(@Nullable Throwable initialCause) {
        Throwable cause = initialCause;
        int depth = 0;
        while (cause != null && depth < 6) {
            if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                int code = ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
                return code == 404 || code == 410;
            }
            cause = cause.getCause();
            depth++;
        }
        return false;
    }

    public static boolean isHttpForbiddenError(@Nullable PlaybackException error) {
        return error != null && isHttpForbiddenError(error.getCause());
    }

    public static boolean isHttpForbiddenError(@Nullable Throwable initialCause) {
        Throwable cause = initialCause;
        int depth = 0;
        while (cause != null && depth < 6) {
            if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                int code = ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
                return code == 403;
            }
            cause = cause.getCause();
            depth++;
        }
        return false;
    }

    @Nullable
    private static EpisodeResponse.PlayerData findMatchingRefreshedPlayer(
            @Nullable EpisodeResponse response,
            @Nullable EpisodeResponse.PlayerData currentPd) {
        if (response == null || response.getData() == null || response.getData().getPlayers() == null || currentPd == null) {
            return null;
        }
        String teamName = currentPd.getTeam() != null ? currentPd.getTeam().getName() : null;
        int teamId = currentPd.getTeam() != null ? currentPd.getTeam().getId() : 0;
        int transId = currentPd.getTranslationType() != null ? currentPd.getTranslationType().getId() : 0;
        return DownloadsManager.findMatchingPlayer(
                response.getData().getPlayers(),
                currentPd.getPlayer(),
                currentPd.getId(),
                teamId,
                transId,
                teamName
        );
    }

    private static boolean hasDifferentAnimelibVideoSources(
            @Nullable EpisodeResponse.PlayerData oldPd,
            @Nullable EpisodeResponse.PlayerData newPd) {
        if (oldPd == null || newPd == null) return false;
        String oldDomain = oldPd.getVideoDomain() != null ? oldPd.getVideoDomain() : "";
        String newDomain = newPd.getVideoDomain() != null ? newPd.getVideoDomain() : "";
        if (!oldDomain.equalsIgnoreCase(newDomain)) {
            return true;
        }
        List<EpisodeResponse.QualityData> oldQ = oldPd.getVideo() != null ? oldPd.getVideo().getQuality() : null;
        List<EpisodeResponse.QualityData> newQ = newPd.getVideo() != null ? newPd.getVideo().getQuality() : null;
        int oldSize = oldQ != null ? oldQ.size() : 0;
        int newSize = newQ != null ? newQ.size() : 0;
        if (oldSize != newSize) return true;
        for (int i = 0; i < oldSize; i++) {
            EpisodeResponse.QualityData a = oldQ.get(i);
            EpisodeResponse.QualityData b = newQ.get(i);
            if (a == null || b == null) return true;
            if (a.getQuality() != b.getQuality()) return true;
            String ha = a.getHref() != null ? a.getHref() : "";
            String hb = b.getHref() != null ? b.getHref() : "";
            if (!ha.equals(hb)) return true;
        }
        return false;
    }

    public static boolean isCorruptedDownloadedFileError(
            @Nullable PlaybackException error,
            @Nullable String currentVideoUrl,
            boolean isPlayingDownloadedSource) {
        if (error == null) return false;
        return isCorruptedDownloadedFileError(
                error.errorCode, error.getCause(), currentVideoUrl, isPlayingDownloadedSource);
    }

    public static boolean isCorruptedDownloadedFileError(
            int errorCode,
            @Nullable Throwable initialCause,
            @Nullable String currentVideoUrl,
            boolean isPlayingDownloadedSource) {
        boolean isLocalFile = OfflineEpisodeMetadata.isLocalMediaPath(currentVideoUrl);
        if (!isLocalFile) {
            if (!isPlayingDownloadedSource) {
                return false;
            }
            if (currentVideoUrl != null) {
                String lower = currentVideoUrl.trim().toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    return false;
                }
            }
        }

        if (errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                || errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                || errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                || errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            return true;
        }

        Throwable cause = initialCause;
        int depth = 0;
        while (cause != null && depth < 6) {
            if (cause instanceof FileDataSource.FileDataSourceException
                    || cause instanceof EOFException
                    || cause instanceof FileNotFoundException) {
                return true;
            }
            cause = cause.getCause();
            depth++;
        }

        return errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED && isLocalFile;
    }

    private String buildErrorLog(PlaybackException error) {
        PlayerQualityController qualityCtrl = host != null ? host.getQualityController() : null;
        EpisodesManager em = host != null ? host.getEpisodesManager() : null;
        EpisodeResponse.PlayerData pd = playersManager != null ? playersManager.getCurrentPlayerData() : null;
        EpisodesListResponse.EpisodeItem ep = em != null ? em.getCurrentEpisode() : null;

        String timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date());
        String deviceSummary = Build.MANUFACTURER + " " + Build.MODEL + " (Android " + Build.VERSION.RELEASE + ", API " + Build.VERSION.SDK_INT + ")";

        String errorCodeName = null;
        Integer errorCode = null;
        String errorMessage = null;
        String causeClassName = null;
        String causeMessage = null;
        String httpRequestUri = null;
        Integer httpResponseCode = null;
        String httpResponseMessage = null;
        String stackTrace = null;

        if (error != null) {
            errorCodeName = error.getErrorCodeName();
            errorCode = error.errorCode;
            errorMessage = error.getMessage();
            Throwable cause = error.getCause();
            if (cause != null) {
                causeClassName = cause.getClass().getName();
                causeMessage = cause.getMessage();
                if (cause instanceof HttpDataSource.HttpDataSourceException) {
                    HttpDataSource.HttpDataSourceException httpEx = (HttpDataSource.HttpDataSourceException) cause;
                    if (httpEx.dataSpec != null) {
                        httpRequestUri = String.valueOf(httpEx.dataSpec.uri);
                    }
                    if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                        HttpDataSource.InvalidResponseCodeException codeEx = (HttpDataSource.InvalidResponseCodeException) cause;
                        httpResponseCode = codeEx.responseCode;
                        httpResponseMessage = codeEx.responseMessage;
                    }
                }
            }
            stackTrace = Log.getStackTraceString(error);
        }

        return PlayerMetadataHelper.formatPlaybackErrorDiagnostic(
                timestamp,
                qualityCtrl != null ? qualityCtrl.getCurrentVideoUrl() : null,
                host != null ? host.getCurrentAnimeId() : null,
                ep != null ? ep.getNumber() : null,
                pd != null ? pd.getPlayer() : null,
                (pd != null && pd.getTeam() != null) ? pd.getTeam().getName() : null,
                qualityCtrl != null ? qualityCtrl.getPreferredQuality() : "Авто",
                qualityCtrl != null ? qualityCtrl.getCurrentVideoDomain() : VideoUrlHelper.DOMAIN_MAIN,
                deviceSummary,
                errorCodeName,
                errorCode,
                errorMessage,
                causeClassName,
                causeMessage,
                httpRequestUri,
                httpResponseCode,
                httpResponseMessage,
                stackTrace
        );
    }

    public void retryWithUrl(String newUrl) {
        if (provider == null || newUrl == null) return;
        provider.safeRunOnUiThread(() -> {
            Log.d(TAG, "Retrying playback with new URL: " + newUrl);
            provider.setCurrentVideoUrl(newUrl);
            boolean isHls = newUrl.contains(".m3u8") || newUrl.contains(":hls:");
            if (isHls) {
                provider.initializeHlsPlayer(newUrl);
            } else if (host != null && host.getPlaybackController() != null) {
                host.switchMediaSource(newUrl, 0L, true);
            } else {
                provider.initializePlayer();
            }
        });
    }

    public void handleAnimelibPlayer(EpisodeResponse.PlayerData playerData, long seekToPosition) {
        if (provider == null) return;
        cancelPendingResolutions();
        resetKodikRecoveryState();
        activeKodikSrc = null;

        Log.d(TAG, "Handling Animelib player");
        provider.setVideoLoading(true);
        provider.setHasRenderedFirstFrame(false);
        provider.updatePlayPauseAndLoadingState(true);

        if (provider.shouldPlayDownloadedFile()) {
            DownloadedEpisodeEntity downloadedEp = provider.getDownloadedEpisodeForActive();
            if (downloadedEp != null && downloadedEp.getLocalFilePath() != null) {
                File file = new File(downloadedEp.getLocalFilePath());
                if (file.exists() && file.length() > 0) {
                    provider.setCurrentVideoUrl(Uri.fromFile(file).toString());
                    provider.onActiveQualityResolved(downloadedEp.getQuality());
                    applyTimecodesWithOfflineFallback(playerData, downloadedEp);
                    provider.initializePlayer(seekToPosition);
                    ExoPlayer player = provider.getPlayer();
                    if (seekToPosition > 0 && player != null) {
                        player.seekTo(seekToPosition);
                    }
                    Log.d(TAG, "Playing downloaded local file: " + file.getAbsolutePath());
                    return;
                }
            }
        }

        if (playerData.getVideo() != null && playerData.getVideo().getQuality() != null && !playerData.getVideo().getQuality().isEmpty()) {
            EpisodeResponse.QualityData selectedQuality = null;

            String preferredQuality = provider.getPreferredQuality();

            List<String> available = new ArrayList<>();
            List<EpisodeResponse.QualityData> qList = new ArrayList<>(playerData.getVideo().getQuality());
            qList.sort((q1, q2) -> Integer.compare(q2.getQuality(), q1.getQuality()));
            for (EpisodeResponse.QualityData q : qList) {
                int res = q.getQuality();
                if (res == 2160 && !provider.isEnable4K()) continue;
                available.add(res + "p");
            }

            long estimate = 0;
            try {
                estimate = DefaultBandwidthMeter.getSingletonInstance(provider.getContext()).getBitrateEstimate();
            } catch (Exception ignored) {}

            String effectiveQuality = AutoQualityHelper.resolveBestQuality(
                    provider.getContext(), available, preferredQuality, estimate);

            int targetRes = AutoQualityHelper.extractResolution(effectiveQuality);
            for (EpisodeResponse.QualityData qData : qList) {
                if (qData.getQuality() == targetRes) {
                    selectedQuality = qData;
                    break;
                }
            }
            if (selectedQuality == null && !qList.isEmpty()) {
                selectedQuality = qList.get(0);
            }

            if (selectedQuality == null) {
                provider.showVideoErrorDialog("Ошибка плеера AnimeLib", "Нет подходящего качества видео для этой озвучки.", () -> {
                    provider.onPlayerSelected(playerData);
                });
                return;
            }

            String selectedQualityLabel = selectedQuality.getQuality() + "p";

            String videoUrl = VideoUrlHelper.toAbsoluteVideoUrl(selectedQuality.getHref(), provider.getCurrentVideoDomain());
            provider.setCurrentVideoUrl(videoUrl);
            provider.onActiveQualityResolved(selectedQualityLabel);

            if (timecodeManager != null) timecodeManager.setTimecodes(playerData);

            provider.initializePlayer(seekToPosition);
        } else {
            provider.showVideoErrorDialog("Видео недоступно", "У выбранной озвучки AnimeLib отсутствуют ссылки на видео.", () -> {
                provider.onPlayerSelected(playerData);
            });
        }
    }

    public void handleKodikPlayer(EpisodeResponse.PlayerData playerData, long seekToPosition) {
        if (provider == null) return;
        cancelPendingResolutions();
        resetKodikRecoveryState();

        Log.d(TAG, "Handling Kodik player");

        if (provider.shouldPlayDownloadedFile()) {
            DownloadedEpisodeEntity downloadedEp = provider.getDownloadedEpisodeForActive();
            if (downloadedEp != null && downloadedEp.getLocalFilePath() != null) {
                File file = new File(downloadedEp.getLocalFilePath());
                if (file.exists() && file.length() > 0) {
                    provider.setCurrentVideoUrl(Uri.fromFile(file).toString());
                    provider.onActiveQualityResolved(downloadedEp.getQuality());
                    applyTimecodesWithOfflineFallback(playerData, downloadedEp);
                    provider.initializePlayer(seekToPosition);
                    return;
                }
            }
        }

        if (timecodeManager != null) timecodeManager.setTimecodes(playerData);

        if (playerData.getSrc() != null && !playerData.getSrc().isEmpty()) {
            String kodikSrc = playerData.getSrc().trim();
            if (!kodikSrc.startsWith("http")) {
                kodikSrc = "https:" + kodikSrc;
            }
            activeKodikSrc = kodikSrc;
            fetchKodikVideoLinks(kodikSrc, seekToPosition, false);
        } else {
            provider.showVideoErrorDialog("Ошибка Kodik", "Ссылка на плеер Kodik отсутствует. Попробуйте выбрать другую озвучку.", () -> {
                handleKodikPlayer(playerData, seekToPosition);
            });
            ExoPlayer player = provider.getPlayer();
            if (player != null) {
                player.stop();
                player.clearMediaItems();
            }
            View overlay = provider.getMenuLoadingOverlay();
            if (overlay != null) overlay.setVisibility(View.GONE);
        }
    }

    public void fetchKodikVideoLinks(String kodikSrc, long seekToPosition) {
        fetchKodikVideoLinks(kodikSrc, seekToPosition, false);
    }

    public void fetchKodikVideoLinks(String kodikSrc, long seekToPosition, boolean forceRefresh) {
        if (provider == null || apiService == null) return;
        final int requestToken = activeRequestToken.incrementAndGet();
        final String normalizedSrc = (kodikSrc != null && !kodikSrc.startsWith("http"))
                ? ("https:" + kodikSrc) : kodikSrc;
        activeKodikSrc = normalizedSrc;

        provider.safeRunOnUiThread(() -> {
            if (requestToken != activeRequestToken.get()) return;
            provider.showLoading("Получение HLS ссылок...");
        });

        apiService.fetchKodikVideoLinks(normalizedSrc, forceRefresh, new ApiService.KodikVideoCallback() {
            @Override
            public void onKodikVideoReceived(KodikResponse response) {
                provider.safeRunOnUiThread(() -> {
                    if (requestToken != activeRequestToken.get()) return;
                    provider.hideLoading();
                    startHlsPlayer(response, seekToPosition);
                });
            }

            @Override
            public void onError(String error) {
                provider.safeRunOnUiThread(() -> {
                    if (requestToken != activeRequestToken.get()) return;
                    if (!forceRefresh) {
                        retryHandler.post(() -> {
                            if (requestToken == activeRequestToken.get()) {
                                fetchKodikVideoLinks(normalizedSrc, seekToPosition, true);
                            }
                        });
                        return;
                    }

                    provider.hideLoading();
                    provider.showVideoErrorDialog("Ошибка загрузки Kodik", "Не удалось загрузить HLS видеоссылки Kodik:\n" + error, () -> {
                        fetchKodikVideoLinks(normalizedSrc, seekToPosition, true);
                    });
                    ExoPlayer player = provider.getPlayer();
                    if (player != null) {
                        player.stop();
                        player.clearMediaItems();
                    }
                    View overlay = provider.getMenuLoadingOverlay();
                    if (overlay != null) overlay.setVisibility(View.GONE);
                });
            }
        });
    }

    public void startHlsPlayer(KodikResponse kodikResponse, long seekToPosition) {
        if (provider == null) return;
        provider.setCurrentKodikResponse(kodikResponse);
        if (playersManager != null) {
            playersManager.setCurrentKodikResponse(kodikResponse);
        }

        String effectiveQuality = computeEffectiveKodikQuality(kodikResponse, provider.getPreferredQuality());
        List<String> candidates = KodikLinksExtractor.collectCandidateUrls(
                kodikResponse, effectiveQuality, provider.isEnable4K());
        currentKodikCandidates = candidates;

        String hlsUrl = selectNextUntriedCandidate(candidates);
        if (hlsUrl == null && !candidates.isEmpty()) {
            hlsUrl = candidates.get(0);
        }

        if (hlsUrl != null && !hlsUrl.isEmpty()) {
            triedKodikUrls.add(hlsUrl);
            provider.setCurrentVideoUrl(hlsUrl);
            provider.onActiveQualityResolved(effectiveQuality);
            provider.initializeHlsPlayer(hlsUrl, seekToPosition);
        } else {
            provider.showVideoErrorDialog("HLS видео недоступно", "HLS ссылка для выбранного качества Kodik не найдена.", () -> {
                if (activeKodikSrc != null && !activeKodikSrc.isEmpty()) {
                    fetchKodikVideoLinks(activeKodikSrc, seekToPosition, true);
                } else if (playersManager != null && playersManager.getCurrentPlayerData() != null) {
                    handleKodikPlayer(playersManager.getCurrentPlayerData(), seekToPosition);
                }
            });
        }
    }

    public boolean tryRecoverKodikPlayback(String failedUrl, long resumePosition) {
        if (provider == null || apiService == null) return false;

        if (failedUrl != null && !failedUrl.isEmpty()) {
            triedKodikUrls.add(failedUrl);
        }

        String nextCandidate = selectNextUntriedCandidate(currentKodikCandidates);
        if (nextCandidate != null) {
            triedKodikUrls.add(nextCandidate);
            Log.w(TAG, "Kodik stream failed, switching to fallback candidate URL: " + nextCandidate);
            provider.setVideoLoading(true);
            provider.setHasRenderedFirstFrame(false);
            provider.updatePlayPauseAndLoadingState(true);
            provider.setCurrentVideoUrl(nextCandidate);
            provider.initializeHlsPlayer(nextCandidate, Math.max(0L, resumePosition));
            return true;
        }

        String srcToRefresh = activeKodikSrc;
        if ((srcToRefresh == null || srcToRefresh.isEmpty())
                && playersManager != null
                && playersManager.getCurrentPlayerData() != null
                && "kodik".equalsIgnoreCase(playersManager.getCurrentPlayerData().getPlayer())) {
            String rawSrc = playersManager.getCurrentPlayerData().getSrc();
            if (rawSrc != null && !rawSrc.isEmpty()) {
                srcToRefresh = rawSrc.startsWith("http") ? rawSrc : ("https:" + rawSrc);
                activeKodikSrc = srcToRefresh;
            }
        }

        if (srcToRefresh != null && !srcToRefresh.isEmpty() && kodikSilentRefetchCount < MAX_SILENT_KODIK_REFETCHES) {
            kodikSilentRefetchCount++;
            final String finalSrc = srcToRefresh;
            final int requestToken = activeRequestToken.incrementAndGet();

            apiService.invalidateKodikCache(finalSrc);
            provider.setVideoLoading(true);
            provider.setHasRenderedFirstFrame(false);
            provider.updatePlayPauseAndLoadingState(true);
            provider.showLoading("Переподключение к серверу Kodik...");

            apiService.fetchKodikVideoLinks(finalSrc, true, new ApiService.KodikVideoCallback() {
                @Override
                public void onKodikVideoReceived(KodikResponse response) {
                    provider.safeRunOnUiThread(() -> {
                        if (requestToken != activeRequestToken.get()) return;
                        provider.hideLoading();

                        provider.setCurrentKodikResponse(response);
                        if (playersManager != null) {
                            playersManager.setCurrentKodikResponse(response);
                        }

                        String effectiveQuality = computeEffectiveKodikQuality(response, provider.getPreferredQuality());
                        List<String> freshCandidates = KodikLinksExtractor.collectCandidateUrls(
                                response, effectiveQuality, provider.isEnable4K());
                        currentKodikCandidates = freshCandidates;

                        String freshUrl = selectNextUntriedCandidate(freshCandidates);
                        if (freshUrl == null && !freshCandidates.isEmpty()) {
                            triedKodikUrls.clear();
                            freshUrl = freshCandidates.get(0);
                        }

                        if (freshUrl != null && !freshUrl.isEmpty()) {
                            triedKodikUrls.add(freshUrl);
                            provider.setCurrentVideoUrl(freshUrl);
                            provider.onActiveQualityResolved(effectiveQuality);
                            provider.initializeHlsPlayer(freshUrl, Math.max(0L, resumePosition));
                        } else {
                            provider.showVideoErrorDialog("Ошибка воспроизведения Kodik",
                                    "Не удалось получить рабочую видеоссылку Kodik.",
                                    () -> fetchKodikVideoLinks(finalSrc, Math.max(0L, resumePosition), true));
                        }
                    });
                }

                @Override
                public void onError(String error) {
                    provider.safeRunOnUiThread(() -> {
                        if (requestToken != activeRequestToken.get()) return;
                        provider.hideLoading();
                        provider.showVideoErrorDialog("Ошибка загрузки Kodik",
                                "Сервер Kodik временно недоступен:\n" + error,
                                () -> {
                                    resetKodikRecoveryState();
                                    fetchKodikVideoLinks(finalSrc, Math.max(0L, resumePosition), true);
                                });
                    });
                }
            });
            return true;
        }

        return false;
    }

    private String selectNextUntriedCandidate(List<String> candidates) {
        if (candidates == null || candidates.isEmpty()) return null;
        for (String url : candidates) {
            if (url != null && !url.isEmpty() && !triedKodikUrls.contains(url)) {
                return url;
            }
        }
        return null;
    }

    private String computeEffectiveKodikQuality(KodikResponse kodikResponse, String preferredQuality) {
        List<String> availableQualities = new ArrayList<>();
        if (kodikResponse != null && kodikResponse.getData() != null && !kodikResponse.getData().isEmpty()) {
            List<String> rawKeys = new ArrayList<>(kodikResponse.getData().keySet());
            rawKeys.sort((k1, k2) -> Integer.compare(
                    AutoQualityHelper.extractResolution(k2),
                    AutoQualityHelper.extractResolution(k1)
            ));
            for (String key : rawKeys) {
                int res = AutoQualityHelper.extractResolution(key);
                if (res == 2160 && !provider.isEnable4K()) continue;
                String qStr = res > 0 ? res + "p" : key;
                if (!availableQualities.contains(qStr)) {
                    availableQualities.add(qStr);
                }
            }
        }
        if (availableQualities.isEmpty()) {
            availableQualities.add("720p");
            availableQualities.add("480p");
            availableQualities.add("360p");
        }

        long estimate = 0;
        try {
            estimate = DefaultBandwidthMeter.getSingletonInstance(provider.getContext()).getBitrateEstimate();
        } catch (Exception ignored) {}

        return AutoQualityHelper.resolveBestQuality(
                provider.getContext(), availableQualities, preferredQuality, estimate);
    }

    private void applyTimecodesWithOfflineFallback(@androidx.annotation.Nullable EpisodeResponse.PlayerData playerData,
                                                   @androidx.annotation.Nullable DownloadedEpisodeEntity downloadedEp) {
        if (timecodeManager == null) return;
        if (playerData != null && playerData.getTimecode() != null && !playerData.getTimecode().isEmpty()) {
            timecodeManager.setTimecodes(playerData);
            return;
        }
        if (downloadedEp != null) {
            List<EpisodeResponse.TimecodeData> offlineTimecodes =
                    com.example.animelib.models.OfflineEpisodeMetadata.parseTimecodesJson(downloadedEp.getTimecodesJson());
            if (!offlineTimecodes.isEmpty()) {
                timecodeManager.setTimecodes(offlineTimecodes);
                return;
            }
        }
        timecodeManager.setTimecodes(playerData);
    }
}
