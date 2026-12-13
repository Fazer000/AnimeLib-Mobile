package com.example.animelib.controllers;

import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.TextureView;
import android.view.View;
import android.view.ViewParent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.source.SingleSampleMediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleExtractor;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import com.example.animelib.R;
import com.example.animelib.api.ApiClientCore;
import com.example.animelib.api.ApiService;
import com.example.animelib.api.FastDns;
import com.example.animelib.api.KodikLinksExtractor;
import com.example.animelib.managers.AmbientLightManager;
import com.example.animelib.managers.GesturesManager;
import com.example.animelib.managers.TimecodeManager;
import com.example.animelib.util.AnimelibCdnManager;
import com.example.animelib.util.AutoQualityHelper;
import com.example.animelib.util.Surround51AudioProcessor;
import com.example.animelib.util.VpnNetworkHelper;
import com.google.android.material.button.MaterialButton;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;

@OptIn(markerClass = UnstableApi.class)
public class PlayerPlaybackController {

    private static final String TAG = "PlayerPlaybackController";
    private static final long BUFFERING_TIMEOUT_MS = 18_000L;
    private static final long INITIAL_ANIMELIB_BUFFERING_TIMEOUT_MS = 14_000L;
    private static final long INITIAL_4K_BUFFERING_TIMEOUT_MS = 24_000L;
    private static final long HIGH_RES_BUFFERING_TIMEOUT_MS = 26_000L;
    private static final long BUFFERING_WATCHDOG_POLL_MS = 1_500L;
    private static final long BUFFERING_PROGRESS_STEP_MS = 500L;
    private static final int PROGRESSIVE_CONTINUE_LOADING_INTERVAL_BYTES = 256 * 1024;
    private static final int MIN_TARGET_BUFFER_BYTES = 48 * 1024 * 1024;
    private static final int DEFAULT_TARGET_BUFFER_BYTES = 64 * 1024 * 1024;
    private static final int MAX_TARGET_BUFFER_BYTES = 128 * 1024 * 1024;
    private static final String STREAM_USER_AGENT = ApiClientCore.USER_AGENT_MOBILE;

    private static final ConnectionPool SHARED_STREAM_POOL = new ConnectionPool(12, 3, TimeUnit.MINUTES);
    private static final SubtitleParser.Factory SUBTITLE_PARSER_FACTORY = new DefaultSubtitleParserFactory();

    public interface PlaybackCallback {
        Context getPlayerContext();
        PlayerAudioController getPlayerAudioController();
        AmbientLightManager getAmbientLightManager();
        GesturesManager getGesturesManager();
        TimecodeManager getTimecodeManager();
        HttpDataSource.Factory getHttpDataSourceFactory();
        ApiService getApiService();
        void onFirstFrameRendered();
        void onPlaybackStateChanged(int state, boolean playWhenReady);
        void onPlayerError(PlaybackException error);
        void safeRunOnUiThread(Runnable runnable);
        default void onVideoSizeChanged(@NonNull VideoSize videoSize) {}
        default void onPositionDiscontinuity(int reason) {}
        default void onIsLoadingChanged(boolean isLoading) {}
        default void onIsPlayingChanged(boolean isPlaying) {}
        default void onEvents() {}
        default void onPlayerAttached(ExoPlayer player) {}
        default void onPrepareBackgroundPlayer(@NonNull ExoPlayer backgroundPlayer) {}
        default void onBeforeSeamlessSwap() {}
        default void onSeamlessSwitchTimedOutOrFailed() {}
        default void onSeamlessSwitchCompleted(String newQuality, String newVideoUrl) {}
        default boolean isActivityFinishingOrDestroyed() { return false; }
    }

    private static final long AUDIO_FADE_IN_DURATION_MS = 45L;
    private static final long OLD_PLAYER_RELEASE_DELAY_MS = 80L;

    private final Context context;
    private final PlayerView playerView;
    private final HttpDataSource.Factory httpDataSourceFactory;
    private final Handler watchdogHandler = new Handler(Looper.getMainLooper());
    private final Set<ExoPlayer> pendingReleasePlayers = new LinkedHashSet<>();
    private final SeamlessPlayerSwitcher seamlessSwitcher;
    private Runnable bufferingWatchdogRunnable = null;
    private ValueAnimator audioFadeAnimator = null;
    private OkHttpClient streamingOkHttpClient;
    private OkHttpClient directNonVpnStreamingClient;
    private OkHttpClient animelibStreamingOkHttpClient;
    private OkHttpClient animelibDirectNonVpnStreamingClient;
    private ExoPlayer player;
    private int currentResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT;
    private float lastValidAspectRatio = 16f / 9f;
    private PlaybackCallback callback;
    private boolean isFirstFrameRendered = false;
    private long lastKnownValidPositionMs = 0L;
    private String currentStreamUrl = null;
    private boolean preferSoftwareVideoDecoder = false;

    public PlayerPlaybackController(Context context, PlayerView playerView, HttpDataSource.Factory httpDataSourceFactory) {
        this.context = context;
        this.playerView = playerView;
        this.httpDataSourceFactory = httpDataSourceFactory;
        this.seamlessSwitcher = new SeamlessPlayerSwitcher(createSeamlessSwitcherHost());
    }

    private SeamlessPlayerSwitcher.Host createSeamlessSwitcherHost() {
        return new SeamlessPlayerSwitcher.Host() {
            @Override
            public Context getPlayerContext() {
                Context playerContext = callback != null ? callback.getPlayerContext() : context;
                return playerContext != null ? playerContext : context;
            }

            @Override
            public ExoPlayer getActivePlayer() {
                return player;
            }

            @Override
            public TextureView getWarmupTextureView() {
                return findWarmupTextureView();
            }

            @Override
            public long resolveCurrentPlaybackPositionMs() {
                return PlayerPlaybackController.this.resolveCurrentPlaybackPositionMs();
            }

            @Override
            public boolean isActivityFinishingOrDestroyed() {
                return callback != null && callback.isActivityFinishingOrDestroyed();
            }

            @Override
            public boolean isLocalOrContentUri(String videoUrl) {
                return PlayerPlaybackController.isLocalOrContentUri(videoUrl);
            }

            @Override
            public Surround51AudioProcessor createDedicatedAudioProcessor() {
                PlayerAudioController audioController = callback != null ? callback.getPlayerAudioController() : null;
                return audioController != null ? audioController.createDedicatedAudioProcessor() : null;
            }

            @Override
            public void onBackgroundSwitchCancelled() {
                PlayerAudioController audioController = callback != null ? callback.getPlayerAudioController() : null;
                if (audioController != null) {
                    audioController.clearPendingAudioProcessor();
                }
            }

            @Override
            public ExoPlayer buildBackgroundExoPlayer(@NonNull Context ctx, Surround51AudioProcessor audioProcessor) {
                return buildConfiguredExoPlayer(ctx, audioProcessor);
            }

            @Override
            public MediaSource buildMediaSourceForUrl(@NonNull Context ctx, @NonNull String videoUrl, @NonNull MediaItem item) {
                return PlayerPlaybackController.this.buildMediaSourceForUrl(ctx, videoUrl, item);
            }

            @Override
            public void onPrepareBackgroundPlayer(@NonNull ExoPlayer backgroundPlayer) {
                if (callback != null) {
                    callback.onPrepareBackgroundPlayer(backgroundPlayer);
                }
            }

            @Override
            public void onBackgroundVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    lastValidAspectRatio = (float) (videoSize.width * videoSize.pixelWidthHeightRatio) / (float) videoSize.height;
                }
            }

            @Override
            public void commitSeamlessSwap(
                    @NonNull ExoPlayer promotedPlayer,
                    Surround51AudioProcessor promotedAudioProcessor,
                    @NonNull MediaItem promotedMediaItem,
                    @NonNull String newQuality,
                    @NonNull String newVideoUrl,
                    float targetVolume,
                    boolean livePlayWhenReady
            ) {
                PlayerPlaybackController.this.commitSeamlessSwap(
                        promotedPlayer,
                        promotedAudioProcessor,
                        promotedMediaItem,
                        newQuality,
                        newVideoUrl,
                        targetVolume,
                        livePlayWhenReady
                );
            }

            @Override
            public void onSeamlessSwitchFailed() {
                if (callback != null) {
                    callback.onSeamlessSwitchTimedOutOrFailed();
                }
            }
        };
    }

    private TextureView findWarmupTextureView() {
        if (playerView == null) return null;
        ViewParent parent = playerView.getParent();
        if (parent instanceof View) {
            View found = ((View) parent).findViewById(R.id.seamlessWarmupTextureView);
            if (found instanceof TextureView) {
                return (TextureView) found;
            }
        }
        return null;
    }

    static int computeAdaptiveTargetBufferBytes(@Nullable Context ctx) {
        if (ctx != null) {
            try {
                ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    int memClassMb = am.getMemoryClass();
                    if (memClassMb > 0) {
                        return computeTargetBufferBytesForMemoryClassMb(memClassMb);
                    }
                }
            } catch (Throwable ignored) {}
        }
        return DEFAULT_TARGET_BUFFER_BYTES;
    }

    static int computeTargetBufferBytesForMemoryClassMb(int memoryClassMb) {
        if (memoryClassMb <= 0) {
            return DEFAULT_TARGET_BUFFER_BYTES;
        }
        long quarterHeapBytes = ((long) memoryClassMb * 1024L * 1024L) / 4L;
        long clamped = Math.max(MIN_TARGET_BUFFER_BYTES, Math.min(MAX_TARGET_BUFFER_BYTES, quarterHeapBytes));
        return (int) clamped;
    }

    static boolean isHighResStreamUrl(@Nullable String streamUrl) {
        String detected = PlayerMetadataHelper.extractResolutionFromUrl(streamUrl);
        return detected != null && AutoQualityHelper.extractResolution(detected) >= 2160;
    }

    static boolean isSoftwareDecoderName(@Nullable String codecName) {
        if (codecName == null || codecName.isEmpty()) {
            return false;
        }
        String lower = codecName.toLowerCase(Locale.ROOT);
        return lower.startsWith("c2.android.")
                || lower.startsWith("omx.google.")
                || lower.startsWith("omx.ffmpeg.")
                || lower.contains(".sw.")
                || lower.contains(".software.");
    }

    static boolean isSoftwareDecoder(@Nullable MediaCodecInfo info) {
        if (info == null) {
            return false;
        }
        return info.softwareOnly || !info.hardwareAccelerated || isSoftwareDecoderName(info.name);
    }

    static List<MediaCodecInfo> prioritizeDecoders(
            @Nullable List<MediaCodecInfo> decoders,
            boolean preferSoftware
    ) {
        if (decoders == null || decoders.isEmpty()) {
            return Collections.emptyList();
        }
        if (!preferSoftware) {
            return new ArrayList<>(decoders);
        }
        List<MediaCodecInfo> software = new ArrayList<>();
        List<MediaCodecInfo> hardware = new ArrayList<>();
        for (MediaCodecInfo info : decoders) {
            if (isSoftwareDecoder(info)) {
                software.add(info);
            } else {
                hardware.add(info);
            }
        }
        List<MediaCodecInfo> ordered = new ArrayList<>(decoders.size());
        ordered.addAll(software);
        ordered.addAll(hardware);
        return ordered;
    }

    static MediaCodecSelector buildResilientMediaCodecSelector(boolean preferSoftwareVideoDecoder) {
        return (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
            List<MediaCodecInfo> decoders = MediaCodecUtil.getDecoderInfos(
                    mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            if ((decoders == null || decoders.isEmpty())
                    && (requiresSecureDecoder || requiresTunnelingDecoder)) {
                decoders = MediaCodecUtil.getDecoderInfos(mimeType, false, false);
            }
            if (MimeTypes.isVideo(mimeType)) {
                return prioritizeDecoders(decoders, preferSoftwareVideoDecoder);
            }
            return decoders != null ? decoders : Collections.emptyList();
        };
    }

    private static DefaultTrackSelector build4KCapableTrackSelector(@NonNull Context playerContext) {
        DefaultTrackSelector trackSelector = new DefaultTrackSelector(playerContext);
        trackSelector.setParameters(
                trackSelector.buildUponParameters()
                        .clearViewportSizeConstraints()
                        .clearVideoSizeConstraints()
                        .setExceedVideoConstraintsIfNecessary(true)
                        .setExceedRendererCapabilitiesIfNecessary(true)
                        .setAllowVideoMixedMimeTypeAdaptiveness(true)
                        .setAllowVideoMixedDecoderSupportAdaptiveness(true)
                        .setAllowVideoNonSeamlessAdaptiveness(true)
                        .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
        );
        return trackSelector;
    }

    private static DefaultLoadControl buildAdaptiveLoadControl(@NonNull Context playerContext, boolean isOffline) {
        int targetBufferBytes = computeAdaptiveTargetBufferBytes(playerContext);
        return new DefaultLoadControl.Builder()
                .setTargetBufferBytes(targetBufferBytes)
                .setBufferDurationsMs(
                        12_000,
                        35_000,
                        isOffline ? 1_200 : 1_000,
                        isOffline ? 2_500 : 2_000
                )
                .setBackBuffer(10_000, true)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build();
    }

    private ExoPlayer buildConfiguredExoPlayer(@NonNull Context playerContext, Surround51AudioProcessor audioProcessor) {
        SurroundRenderersFactory rf = new SurroundRenderersFactory(
                playerContext, audioProcessor, preferSoftwareVideoDecoder);
        DefaultTrackSelector trackSelector = build4KCapableTrackSelector(playerContext);
        DefaultLoadControl loadControl = buildAdaptiveLoadControl(playerContext, false);

        return new ExoPlayer.Builder(playerContext, rf)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .setBandwidthMeter(DefaultBandwidthMeter.getSingletonInstance(playerContext))
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(10000)
                .build();
    }

    public boolean isPreferSoftwareVideoDecoder() {
        return preferSoftwareVideoDecoder;
    }

    /**
     * Пересоздаёт экземпляр ExoPlayer с выбранным режимом декодирования (аппаратный / программный fallback)
     * и гарантированно освобождает предыдущий MediaCodec до создания нового.
     */
    public void recreatePlayerForDecoderMode(boolean preferSoftware) {
        cancelBufferingWatchdog();
        cancelAudioFadeAnimator();
        cleanupBackgroundPlayer();
        flushPendingReleasedPlayers();
        this.preferSoftwareVideoDecoder = preferSoftware;
        if (this.player != null) {
            try {
                if (playerListener != null) {
                    this.player.removeListener(playerListener);
                }
                if (playerView != null) {
                    playerView.setPlayer(null);
                }
                this.player.stop();
                this.player.release();
            } catch (Exception ignored) {}
            this.player = null;
        }
    }

    public void setCallback(PlaybackCallback callback) {
        this.callback = callback;
    }

    public ExoPlayer getPlayer() {
        return player;
    }

    public boolean isSeamlessSwitching() {
        return seamlessSwitcher.isSwitching();
    }

    public long getLastKnownValidPositionMs() {
        return lastKnownValidPositionMs;
    }

    public long resolveCurrentPlaybackPositionMs() {
        if (player != null) {
            long live = player.getCurrentPosition();
            if (live > 0) {
                lastKnownValidPositionMs = live;
                return live;
            }
        }
        return Math.max(seamlessSwitcher.getPendingStartPositionMs(), lastKnownValidPositionMs);
    }

    public void recordValidPositionMs(long positionMs) {
        if (positionMs > 0) {
            lastKnownValidPositionMs = positionMs;
        }
    }

    public void resetLastKnownValidPosition() {
        lastKnownValidPositionMs = 0L;
    }

    private void captureValidPositionFromPlayer() {
        if (player != null) {
            long pos = player.getCurrentPosition();
            if (pos > 0) {
                lastKnownValidPositionMs = pos;
            }
        }
    }

    public int getCurrentResizeMode() {
        return currentResizeMode;
    }

    public void setVideoResizeMode(int resizeMode) {
        this.currentResizeMode = resizeMode;
        if (playerView != null) {
            playerView.setResizeMode(resizeMode);
        }
        if (player != null) {
            if (resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) {
                player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
            } else {
                player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
            }
        }
    }

    public void preservePlayerAspectRatio() {
        if (playerView != null) {
            AspectRatioFrameLayout contentFrame = playerView.findViewById(androidx.media3.ui.R.id.exo_content_frame);
            if (contentFrame != null && lastValidAspectRatio > 0f) {
                contentFrame.setAspectRatio(lastValidAspectRatio);
            }
        }
    }

    public boolean isFirstFrameRendered() {
        return isFirstFrameRendered;
    }

    private synchronized OkHttpClient getOrCreateStreamingOkHttpClient() {
        if (streamingOkHttpClient == null) {
            streamingOkHttpClient = new OkHttpClient.Builder()
                    .connectionPool(SHARED_STREAM_POOL)
                    .dispatcher(FastDns.createDispatcher(64, 16))
                    .dns(okhttp3.Dns.SYSTEM)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .writeTimeout(12, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .addInterceptor(chain -> {
                        Request original = chain.request();
                        String urlStr = original.url().toString();
                        Request.Builder builder = original.newBuilder();

                        if (ApiService.isKodikStreamUrl(urlStr)) {
                            builder.removeHeader("Authorization");
                            for (Map.Entry<String, String> entry : ApiService.buildKodikStreamHeaders().entrySet()) {
                                builder.header(entry.getKey(), entry.getValue());
                            }
                        } else if (callback != null && callback.getApiService() != null) {
                            Map<String, String> animeLibHeaders = callback.getApiService().getVideoRequestHeaders();
                            if (animeLibHeaders != null) {
                                for (Map.Entry<String, String> entry : animeLibHeaders.entrySet()) {
                                    if (original.header(entry.getKey()) == null) {
                                        builder.header(entry.getKey(), entry.getValue());
                                    }
                                }
                            }
                        }
                        return chain.proceed(builder.build());
                    })
                    .build();
        }
        return streamingOkHttpClient;
    }

    private synchronized OkHttpClient getOrCreateDirectNonVpnStreamingClient() {
        if (directNonVpnStreamingClient == null) {
            directNonVpnStreamingClient = getOrCreateStreamingOkHttpClient().newBuilder()
                    .socketFactory(VpnNetworkHelper.createPhysicalNetworkSocketFactory())
                    .dns(VpnNetworkHelper.createPhysicalNetworkDns(okhttp3.Dns.SYSTEM))
                    .build();
        }
        return directNonVpnStreamingClient;
    }

    private synchronized OkHttpClient getOrCreateAnimelibStreamingOkHttpClient() {
        if (animelibStreamingOkHttpClient == null) {
            animelibStreamingOkHttpClient = getOrCreateStreamingOkHttpClient().newBuilder()
                    .dns(FastDns.INSTANCE)
                    .build();
        }
        return animelibStreamingOkHttpClient;
    }

    private synchronized OkHttpClient getOrCreateAnimelibDirectNonVpnStreamingClient() {
        if (animelibDirectNonVpnStreamingClient == null) {
            animelibDirectNonVpnStreamingClient = getOrCreateStreamingOkHttpClient().newBuilder()
                    .socketFactory(VpnNetworkHelper.createPhysicalNetworkSocketFactory())
                    .dns(VpnNetworkHelper.createPhysicalNetworkDns(FastDns.INSTANCE))
                    .build();
        }
        return animelibDirectNonVpnStreamingClient;
    }

    static boolean shouldUseFastDnsForUrl(String targetUrl) {
        return !ApiService.isKodikStreamUrl(targetUrl);
    }

    public OkHttpClient getStreamingOkHttpClientForUrl(String targetUrl) {
        if (!shouldUseFastDnsForUrl(targetUrl)) {
            if (KodikLinksExtractor.didLastExtractionUseDirectNetwork()) {
                return getOrCreateDirectNonVpnStreamingClient();
            }
            return getOrCreateStreamingOkHttpClient();
        }
        if (AnimelibCdnManager.isAnimelibCdnUrl(targetUrl)
                && AnimelibCdnManager.shouldUseDirectNetworkForAnimelib(context)) {
            return getOrCreateAnimelibDirectNonVpnStreamingClient();
        }
        return getOrCreateAnimelibStreamingOkHttpClient();
    }

    public HttpDataSource.Factory buildStreamHttpDataSourceFactory(String targetUrl) {
        boolean isKodik = ApiService.isKodikStreamUrl(targetUrl);
        OkHttpClient activeClient = getStreamingOkHttpClientForUrl(targetUrl);
        OkHttpDataSource.Factory okFactory = new OkHttpDataSource.Factory(activeClient)
                .setUserAgent(STREAM_USER_AGENT);
        if (context != null) {
            try {
                okFactory.setTransferListener(DefaultBandwidthMeter.getSingletonInstance(context.getApplicationContext()));
            } catch (Exception ignored) {}
        }
        if (isKodik) {
            okFactory.setDefaultRequestProperties(ApiService.buildKodikStreamHeaders());
        } else if (callback != null && callback.getApiService() != null) {
            Map<String, String> headers = callback.getApiService().getVideoRequestHeaders();
            if (headers != null) {
                okFactory.setDefaultRequestProperties(headers);
            }
        }
        return okFactory;
    }

    static LoadErrorHandlingPolicy createStreamErrorHandlingPolicy(boolean isHls) {
        final int maxRetries = isHls ? 4 : 2;
        return new DefaultLoadErrorHandlingPolicy(maxRetries) {
            @Override
            public long getRetryDelayMsFor(@NonNull LoadErrorInfo loadErrorInfo) {
                Throwable ex = loadErrorInfo.exception;
                if (ex instanceof HttpDataSource.InvalidResponseCodeException) {
                    int code = ((HttpDataSource.InvalidResponseCodeException) ex).responseCode;
                    if (code == 403 || code == 404 || code == 410 || code == 451) {
                        return C.TIME_UNSET;
                    }
                    if (!isHls && (code == 500 || code == 502 || code == 503 || code == 504 || code == 429)) {
                        return loadErrorInfo.errorCount <= 1 ? 400L : C.TIME_UNSET;
                    }
                }
                if (loadErrorInfo.errorCount > maxRetries) {
                    return C.TIME_UNSET;
                }
                long baseDelay = isHls ? 350L : 300L;
                return Math.min(baseDelay * loadErrorInfo.errorCount, isHls ? 1500L : 800L);
            }

            @Override
            public int getMinimumLoadableRetryCount(int dataType) {
                return maxRetries;
            }
        };
    }

    static LoadErrorHandlingPolicy createSubtitleErrorHandlingPolicy() {
        return new DefaultLoadErrorHandlingPolicy(1) {
            @Override
            public long getRetryDelayMsFor(@NonNull LoadErrorInfo loadErrorInfo) {
                Throwable ex = loadErrorInfo.exception;
                if (ex instanceof HttpDataSource.InvalidResponseCodeException) {
                    int code = ((HttpDataSource.InvalidResponseCodeException) ex).responseCode;
                    if (code >= 400 && code < 500) {
                        return C.TIME_UNSET;
                    }
                }
                return loadErrorInfo.errorCount > 1 ? C.TIME_UNSET : 200L;
            }

            @Override
            public int getMinimumLoadableRetryCount(int dataType) {
                return 1;
            }
        };
    }

    static boolean isHlsStreamUrl(String videoUrl) {
        if (videoUrl == null || videoUrl.isEmpty()) return false;
        String lower = videoUrl.toLowerCase(Locale.ROOT);
        return lower.contains(".m3u8")
                || lower.contains(":hls:")
                || (ApiService.isKodikStreamUrl(videoUrl) && !lower.endsWith(".mp4"));
    }

    private static boolean isLocalOrContentUri(String videoUrl) {
        if (videoUrl == null) return false;
        return videoUrl.startsWith("file://")
                || videoUrl.startsWith("content://")
                || videoUrl.startsWith("/");
    }

    public MediaSource buildMediaSourceForUrl(Context playerContext, String videoUrl, MediaItem itemToPlay) {
        HttpDataSource.Factory httpFactory = buildStreamHttpDataSourceFactory(videoUrl);
        DataSource.Factory baseDsFactory = new DefaultDataSource.Factory(playerContext, httpFactory);

        boolean isLocal = isLocalOrContentUri(videoUrl);
        boolean isHls = !isLocal && isHlsStreamUrl(videoUrl);
        LoadErrorHandlingPolicy errorPolicy = createStreamErrorHandlingPolicy(isHls);
        LoadErrorHandlingPolicy subtitleErrorPolicy = createSubtitleErrorHandlingPolicy();

        List<MediaItem.SubtitleConfiguration> subtitleConfigs =
                (itemToPlay.localConfiguration != null && itemToPlay.localConfiguration.subtitleConfigurations != null)
                        ? itemToPlay.localConfiguration.subtitleConfigurations
                        : Collections.emptyList();
        boolean hasExternalSubtitles = !subtitleConfigs.isEmpty();

        MediaItem.Builder videoOnlyBuilder = itemToPlay.buildUpon()
                .setSubtitleConfigurations(Collections.emptyList());

        MediaSource videoSource;
        if (isHls) {
            if (itemToPlay.localConfiguration == null || itemToPlay.localConfiguration.mimeType == null) {
                videoOnlyBuilder.setMimeType(MimeTypes.APPLICATION_M3U8);
            }
            videoSource = new HlsMediaSource.Factory(baseDsFactory)
                    .setAllowChunklessPreparation(true)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(videoOnlyBuilder.build());
        } else if (isLocal) {
            videoSource = new DefaultMediaSourceFactory(baseDsFactory)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(videoOnlyBuilder.build());
        } else {
            // Прямой сетевой поток (AnimeLib MP4) без дискового SimpleCache/SQLite:
            // убирает блокировки кэша, запись 5MB-фрагментов на флеш и задержки старта/перемотки.
            DefaultExtractorsFactory extractorsFactory = new DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(true);
            videoSource = new ProgressiveMediaSource.Factory(baseDsFactory, extractorsFactory)
                    .setContinueLoadingCheckIntervalBytes(PROGRESSIVE_CONTINUE_LOADING_INTERVAL_BYTES)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(videoOnlyBuilder.build());
        }

        if (!hasExternalSubtitles) {
            return videoSource;
        }

        List<MediaSource> merged = new ArrayList<>(1 + subtitleConfigs.size());
        merged.add(videoSource);
        for (MediaItem.SubtitleConfiguration subConfig : subtitleConfigs) {
            if (subConfig != null) {
                merged.add(buildExternalSubtitleMediaSource(baseDsFactory, subConfig, subtitleErrorPolicy));
            }
        }
        return new MergingMediaSource(merged.toArray(new MediaSource[0]));
    }

    static boolean supportsSubtitleExtraction(@Nullable String mimeType) {
        if (mimeType == null || mimeType.isEmpty()) {
            return false;
        }
        Format format = new Format.Builder()
                .setSampleMimeType(mimeType)
                .build();
        return SUBTITLE_PARSER_FACTORY.supportsFormat(format);
    }

    static MediaSource buildExternalSubtitleMediaSource(
            @NonNull DataSource.Factory baseDsFactory,
            @NonNull MediaItem.SubtitleConfiguration subConfig,
            @NonNull LoadErrorHandlingPolicy subtitleErrorPolicy
    ) {
        Format format = new Format.Builder()
                .setSampleMimeType(subConfig.mimeType)
                .setLanguage(subConfig.language)
                .setSelectionFlags(subConfig.selectionFlags)
                .setRoleFlags(subConfig.roleFlags)
                .setLabel(subConfig.label)
                .setId(subConfig.id)
                .build();
        if (SUBTITLE_PARSER_FACTORY.supportsFormat(format)) {
            DataSource.Factory safeSubtitleDsFactory =
                    () -> new FaultTolerantSubtitleDataSource(baseDsFactory.createDataSource());
            ExtractorsFactory subtitleExtractorsFactory = () -> new Extractor[] {
                    new SubtitleExtractor(SUBTITLE_PARSER_FACTORY.create(format), format)
            };
            return new ProgressiveMediaSource.Factory(safeSubtitleDsFactory, subtitleExtractorsFactory)
                    .setLoadErrorHandlingPolicy(subtitleErrorPolicy)
                    .createMediaSource(MediaItem.fromUri(subConfig.uri));
        }
        return new SingleSampleMediaSource.Factory(baseDsFactory)
                .setTreatLoadErrorsAsEndOfStream(true)
                .setLoadErrorHandlingPolicy(subtitleErrorPolicy)
                .createMediaSource(subConfig, C.TIME_UNSET);
    }

    static final class FaultTolerantSubtitleDataSource implements DataSource {
        private final DataSource upstream;
        private boolean failed = false;
        private boolean upstreamOpened = false;
        @Nullable
        private Uri lastUri = null;

        FaultTolerantSubtitleDataSource(@NonNull DataSource upstream) {
            this.upstream = upstream;
        }

        @Override
        public void addTransferListener(@NonNull TransferListener transferListener) {
            upstream.addTransferListener(transferListener);
        }

        @Override
        public long open(@NonNull DataSpec dataSpec) {
            failed = false;
            upstreamOpened = false;
            lastUri = dataSpec != null ? dataSpec.uri : null;
            try {
                long length = upstream.open(dataSpec);
                upstreamOpened = true;
                return length;
            } catch (IOException | RuntimeException e) {
                failed = true;
                try {
                    upstream.close();
                } catch (IOException | RuntimeException ignored) {}
                try {
                    Log.w(TAG, "External subtitle load failed, continuing without track: " + lastUri, e);
                } catch (RuntimeException ignored) {}
                return 0L;
            }
        }

        @Override
        public int read(@NonNull byte[] buffer, int offset, int length) {
            if (failed) {
                return C.RESULT_END_OF_INPUT;
            }
            try {
                return upstream.read(buffer, offset, length);
            } catch (IOException | RuntimeException e) {
                failed = true;
                try {
                    Log.w(TAG, "External subtitle read failed, ending track gracefully: " + lastUri, e);
                } catch (RuntimeException ignored) {}
                return C.RESULT_END_OF_INPUT;
            }
        }

        @Nullable
        @Override
        public Uri getUri() {
            if (failed) {
                return lastUri;
            }
            Uri uri = upstream.getUri();
            return uri != null ? uri : lastUri;
        }

        @NonNull
        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return failed ? Collections.emptyMap() : upstream.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            boolean shouldClose = upstreamOpened;
            upstreamOpened = false;
            failed = false;
            if (shouldClose) {
                try {
                    upstream.close();
                } catch (IOException | RuntimeException ignored) {}
            }
        }
    }

    public ExoPlayer initializePlayer(String videoUrl, MediaItem mediaItem, int resizeMode, boolean playWhenReady) {
        return initializePlayer(videoUrl, mediaItem, resizeMode, playWhenReady, 0);
    }

    public ExoPlayer initializePlayer(String videoUrl, MediaItem mediaItem, int resizeMode, boolean playWhenReady, long startPosition) {
        if (context == null || videoUrl == null) return player;

        this.currentResizeMode = resizeMode;
        Context playerContext = callback != null ? callback.getPlayerContext() : context;
        if (playerContext == null) playerContext = context;

        isFirstFrameRendered = false;
        currentStreamUrl = videoUrl;

        PlayerAudioController audioController = callback != null ? callback.getPlayerAudioController() : null;

        if (player == null) {
            Surround51AudioProcessor audioProcessor = audioController != null
                    ? audioController.getSurroundAudioProcessor()
                    : null;
            player = buildConfiguredExoPlayer(playerContext, audioProcessor);
            if (playerView != null) {
                playerView.setPlayer(player);
            }
            setupPlayerListener();
        } else {
            player.stop();
            player.clearMediaItems();
        }
        setVideoResizeMode(resizeMode);

        MediaItem itemToPlay = mediaItem != null ? mediaItem : MediaItem.fromUri(videoUrl);
        MediaSource mediaSource = buildMediaSourceForUrl(playerContext, videoUrl, itemToPlay);

        long safeStart = Math.max(0L, startPosition);
        if (safeStart > 0) {
            lastKnownValidPositionMs = safeStart;
        }
        player.setMediaSource(mediaSource, safeStart);

        AmbientLightManager ambientLightManager = callback != null ? callback.getAmbientLightManager() : null;
        if (ambientLightManager != null) {
            ambientLightManager.setPlayer(player, itemToPlay, videoUrl);
        }

        if (audioController != null) {
            audioController.attachPlayer(player);
        }

        GesturesManager gesturesManager = callback != null ? callback.getGesturesManager() : null;
        if (gesturesManager != null) {
            gesturesManager.updatePlayer(player);
        }

        TimecodeManager timecodeManager = callback != null ? callback.getTimecodeManager() : null;
        if (timecodeManager != null && playerView != null) {
            View controllerView = playerView.findViewById(R.id.exo_controller);
            MaterialButton skipButton = controllerView != null ? controllerView.findViewById(R.id.skipSegmentButton) : null;
            timecodeManager.initializeViews(player, playerView, skipButton);
        }

        if (playWhenReady) {
            startBufferingWatchdog();
        }
        player.setPlayWhenReady(playWhenReady);
        player.prepare();

        if (callback != null) {
            callback.onPlayerAttached(player);
        }

        return player;
    }

    public ExoPlayer initializeOfflinePlayer(String videoUrl, MediaItem mediaItem, boolean playWhenReady) {
        if (context == null || videoUrl == null) return player;

        Context playerContext = callback != null ? callback.getPlayerContext() : context;
        if (playerContext == null) playerContext = context;

        isFirstFrameRendered = false;
        PlayerAudioController audioController = callback != null ? callback.getPlayerAudioController() : null;

        if (player == null) {
            SurroundRenderersFactory rf = new SurroundRenderersFactory(
                    playerContext,
                    audioController != null ? audioController.getSurroundAudioProcessor() : null,
                    preferSoftwareVideoDecoder);
            DefaultTrackSelector trackSelector = build4KCapableTrackSelector(playerContext);
            DefaultLoadControl loadControl = buildAdaptiveLoadControl(playerContext, true);
            DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                    .setUserAgent(STREAM_USER_AGENT)
                    .setConnectTimeoutMs(10000)
                    .setReadTimeoutMs(20000)
                    .setAllowCrossProtocolRedirects(true);
            if (callback != null && callback.getApiService() != null) {
                httpFactory.setDefaultRequestProperties(callback.getApiService().getVideoRequestHeaders());
            }
            DataSource.Factory dsFactory = new DefaultDataSource.Factory(playerContext, httpFactory);
            player = new ExoPlayer.Builder(playerContext, rf)
                    .setTrackSelector(trackSelector)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(dsFactory))
                    .setLoadControl(loadControl)
                    .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                    .setSeekBackIncrementMs(10000)
                    .setSeekForwardIncrementMs(10000)
                    .build();
            if (playerView != null) {
                playerView.setPlayer(player);
            }
            setVideoResizeMode(currentResizeMode);
            setupPlayerListener();
        } else {
            player.stop();
            player.clearMediaItems();
            if (playerView != null) {
                playerView.setPlayer(player);
                preservePlayerAspectRatio();
                setVideoResizeMode(currentResizeMode);
            }
            setupPlayerListener();
        }

        AmbientLightManager ambientLightManager = callback != null ? callback.getAmbientLightManager() : null;
        if (ambientLightManager != null) {
            ambientLightManager.setPlayer(player);
        }

        if (audioController != null) {
            audioController.attachPlayer(player);
        }

        if (playerView != null) {
            playerView.setUseController(true);
        }

        GesturesManager gesturesManager = callback != null ? callback.getGesturesManager() : null;
        if (gesturesManager != null) {
            gesturesManager.updatePlayer(player);
        }

        TimecodeManager timecodeManager = callback != null ? callback.getTimecodeManager() : null;
        if (timecodeManager != null && playerView != null) {
            View controllerView = playerView.findViewById(R.id.exo_controller);
            MaterialButton skipButton = controllerView != null ? controllerView.findViewById(R.id.skipSegmentButton) : null;
            timecodeManager.initializeViews(player, playerView, skipButton);
        }

        MediaItem itemToPlay = mediaItem != null ? mediaItem : MediaItem.fromUri(videoUrl);
        player.setMediaItem(itemToPlay, 0L);
        if (ambientLightManager != null) {
            ambientLightManager.setPlayer(player, itemToPlay, videoUrl);
        }
        player.prepare();

        if (callback != null) {
            callback.onPlayerAttached(player);
        }

        player.setPlayWhenReady(playWhenReady);
        return player;
    }

    public ExoPlayer switchMediaSource(String videoUrl, MediaItem mediaItem, long startPosition, boolean playWhenReady) {
        cleanupBackgroundPlayer();
        if (player == null) {
            return initializePlayer(videoUrl, mediaItem, currentResizeMode, playWhenReady, startPosition);
        }

        Context playerContext = callback != null ? callback.getPlayerContext() : context;
        if (playerContext == null) playerContext = context;

        boolean switchingHighRes = isHighResStreamUrl(videoUrl) || isHighResStreamUrl(currentStreamUrl);
        isFirstFrameRendered = false;
        currentStreamUrl = videoUrl;

        MediaItem itemToPlay = mediaItem != null ? mediaItem : MediaItem.fromUri(videoUrl);
        MediaSource mediaSource = buildMediaSourceForUrl(playerContext, videoUrl, itemToPlay);

        AmbientLightManager ambientLightManager = callback != null ? callback.getAmbientLightManager() : null;
        if (ambientLightManager != null) {
            ambientLightManager.setPlayer(player, itemToPlay, videoUrl);
        }

        long safeStart = Math.max(0L, startPosition);
        if (safeStart > 0) {
            lastKnownValidPositionMs = safeStart;
        }
        if (switchingHighRes) {
            // Полностью освобождаем аппаратный декодер перед инициализацией 4K-потока
            player.stop();
        }
        player.setMediaSource(mediaSource, safeStart);

        if (playWhenReady) {
            startBufferingWatchdog();
        } else {
            cancelBufferingWatchdog();
        }

        player.setPlayWhenReady(playWhenReady);
        player.prepare();

        if (callback != null) {
            callback.onPlayerAttached(player);
        }

        return player;
    }

    public ExoPlayer initializeHlsPlayer(String hlsUrl, MediaItem mediaItem, int resizeMode, boolean playWhenReady) {
        return initializePlayer(hlsUrl, mediaItem, resizeMode, playWhenReady, 0);
    }

    public ExoPlayer initializeHlsPlayer(String hlsUrl, MediaItem mediaItem, int resizeMode, boolean playWhenReady, long startPosition) {
        return initializePlayer(hlsUrl, mediaItem, resizeMode, playWhenReady, startPosition);
    }

    public void cleanupBackgroundPlayer() {
        seamlessSwitcher.cancel();
    }

    public void switchQualitySeamlessly(String newQuality, String oldQuality, String newVideoUrl, MediaItem mediaItem) {
        long currentPosition = resolveCurrentPlaybackPositionMs();
        if (currentPosition > 0) {
            lastKnownValidPositionMs = currentPosition;
        }
        seamlessSwitcher.startSwitch(
                newQuality != null ? newQuality : "",
                newVideoUrl != null ? newVideoUrl : "",
                mediaItem
        );
    }

    private void commitSeamlessSwap(
            @NonNull ExoPlayer promotedPlayer,
            Surround51AudioProcessor promotedAudioProcessor,
            @NonNull MediaItem promotedMediaItem,
            @NonNull String newQuality,
            @NonNull String newVideoUrl,
            float targetVolume,
            boolean livePlayWhenReady
    ) {
        if (callback != null && callback.isActivityFinishingOrDestroyed()) {
            try {
                promotedPlayer.stop();
                promotedPlayer.release();
            } catch (Exception ignored) {}
            return;
        }

        cancelBufferingWatchdog();
        cancelAudioFadeAnimator();

        ExoPlayer oldPlayer = this.player;
        if (oldPlayer != null && oldPlayer != promotedPlayer) {
            try {
                if (playerListener != null) {
                    oldPlayer.removeListener(playerListener);
                }
                long oldPos = oldPlayer.getCurrentPosition();
                if (oldPos > 0) {
                    lastKnownValidPositionMs = oldPos;
                }
                // Instant mute + pause prevents any double-audio echo during surface handoff
                oldPlayer.setVolume(0f);
                oldPlayer.pause();
            } catch (Exception ignored) {}
        }

        long promotedPos = promotedPlayer.getCurrentPosition();
        if (promotedPos > 0) {
            lastKnownValidPositionMs = promotedPos;
        }

        // Activate seamless UI grace window BEFORE touching playerView or attaching listeners
        if (callback != null) {
            callback.onBeforeSeamlessSwap();
        }

        this.player = promotedPlayer;
        this.isFirstFrameRendered = true;
        this.currentStreamUrl = newVideoUrl;

        // Atomic single-pass surface handoff (MediaCodec.setOutputSurface from warm-up TextureView -> playerView)
        if (playerView != null) {
            playerView.setPlayer(this.player);
            preservePlayerAspectRatio();
            setVideoResizeMode(currentResizeMode);
        }

        TextureView warmupView = findWarmupTextureView();
        if (warmupView != null) {
            warmupView.setVisibility(View.GONE);
        }

        // Micro fade-in eliminates audible DC click/pop when switching between voiceover encodings
        applyAudioHandoffVolume(this.player, targetVolume, livePlayWhenReady);

        setupPlayerListener();

        PlayerAudioController audioController = callback != null ? callback.getPlayerAudioController() : null;
        if (audioController != null) {
            audioController.attachPlayer(this.player, promotedAudioProcessor);
        }
        GesturesManager gesturesManager = callback != null ? callback.getGesturesManager() : null;
        if (gesturesManager != null) {
            gesturesManager.updatePlayer(this.player);
        }
        TimecodeManager timecodeManager = callback != null ? callback.getTimecodeManager() : null;
        if (timecodeManager != null) {
            timecodeManager.updatePlayer(this.player);
        }
        AmbientLightManager ambientLightManager = callback != null ? callback.getAmbientLightManager() : null;
        if (ambientLightManager != null) {
            ambientLightManager.setPlayer(this.player, promotedMediaItem, newVideoUrl);
        }

        if (callback != null) {
            callback.onPlayerAttached(this.player);
            callback.onSeamlessSwitchCompleted(newQuality, newVideoUrl);
        }

        // Release old ExoPlayer asynchronously after the swap frame so UI thread never stalls
        if (oldPlayer != null && oldPlayer != this.player) {
            scheduleDeferredPlayerRelease(oldPlayer);
        }
    }

    private void applyAudioHandoffVolume(@NonNull ExoPlayer targetPlayer, float targetVolume, boolean playing) {
        float clampedTarget = Math.max(0f, Math.min(1f, targetVolume));
        if (!playing || clampedTarget <= 0.01f) {
            targetPlayer.setVolume(clampedTarget);
            return;
        }
        audioFadeAnimator = ValueAnimator.ofFloat(0f, clampedTarget);
        audioFadeAnimator.setDuration(AUDIO_FADE_IN_DURATION_MS);
        audioFadeAnimator.addUpdateListener(anim -> {
            if (this.player == targetPlayer) {
                try {
                    targetPlayer.setVolume((float) anim.getAnimatedValue());
                } catch (Exception ignored) {}
            }
        });
        audioFadeAnimator.start();
    }

    private void cancelAudioFadeAnimator() {
        if (audioFadeAnimator != null) {
            audioFadeAnimator.cancel();
            audioFadeAnimator = null;
        }
    }

    private void scheduleDeferredPlayerRelease(@NonNull ExoPlayer oldPlayer) {
        pendingReleasePlayers.add(oldPlayer);
        watchdogHandler.postDelayed(() -> releaseDeferredPlayer(oldPlayer), OLD_PLAYER_RELEASE_DELAY_MS);
    }

    private void releaseDeferredPlayer(@NonNull ExoPlayer oldPlayer) {
        if (!pendingReleasePlayers.remove(oldPlayer)) {
            return;
        }
        try {
            oldPlayer.stop();
            oldPlayer.release();
        } catch (Exception ignored) {}
    }

    private void flushPendingReleasedPlayers() {
        if (pendingReleasePlayers.isEmpty()) return;
        List<ExoPlayer> snapshot = new ArrayList<>(pendingReleasePlayers);
        pendingReleasePlayers.clear();
        for (ExoPlayer stale : snapshot) {
            try {
                stale.stop();
                stale.release();
            } catch (Exception ignored) {}
        }
    }

    public void stopCurrentPlayback() {
        captureValidPositionFromPlayer();
        cancelBufferingWatchdog();
        cleanupBackgroundPlayer();
        currentStreamUrl = null;
        if (player != null) {
            Log.d(TAG, "Stopping current playback");
            player.stop();
            player.clearMediaItems();
        }
    }

    static long computeBufferingTimeoutMs(boolean isFirstFrameRendered, String streamUrl) {
        boolean isHighRes = isHighResStreamUrl(streamUrl);
        if (!isFirstFrameRendered && AnimelibCdnManager.isAnimelibCdnUrl(streamUrl)) {
            return isHighRes ? INITIAL_4K_BUFFERING_TIMEOUT_MS : INITIAL_ANIMELIB_BUFFERING_TIMEOUT_MS;
        }
        return isHighRes ? HIGH_RES_BUFFERING_TIMEOUT_MS : BUFFERING_TIMEOUT_MS;
    }

    static boolean shouldResetBufferingWatchdogOnProgress(long currentBufferedMs, long lastBufferedMs) {
        return lastBufferedMs >= 0L && (currentBufferedMs - lastBufferedMs) >= BUFFERING_PROGRESS_STEP_MS;
    }

    private void startBufferingWatchdog() {
        cancelBufferingWatchdog();
        final long timeoutMs = computeBufferingTimeoutMs(isFirstFrameRendered, currentStreamUrl);
        final long[] stallStartElapsedMs = { SystemClock.elapsedRealtime() };
        final long[] lastBufferedPosMs = { player != null ? Math.max(0L, player.getBufferedPosition()) : -1L };
        bufferingWatchdogRunnable = new Runnable() {
            @Override
            public void run() {
                if (player == null || player.getPlaybackState() != Player.STATE_BUFFERING || !player.getPlayWhenReady()) {
                    return;
                }
                if (seamlessSwitcher.isSwitching()) {
                    stallStartElapsedMs[0] = SystemClock.elapsedRealtime();
                    watchdogHandler.postDelayed(this, BUFFERING_WATCHDOG_POLL_MS);
                    return;
                }
                long nowElapsed = SystemClock.elapsedRealtime();
                long currentBuffered = Math.max(0L, player.getBufferedPosition());
                if (shouldResetBufferingWatchdogOnProgress(currentBuffered, lastBufferedPosMs[0])) {
                    lastBufferedPosMs[0] = currentBuffered;
                    stallStartElapsedMs[0] = nowElapsed;
                    watchdogHandler.postDelayed(this, BUFFERING_WATCHDOG_POLL_MS);
                    return;
                }
                lastBufferedPosMs[0] = Math.max(lastBufferedPosMs[0], currentBuffered);
                if (nowElapsed - stallStartElapsedMs[0] >= timeoutMs) {
                    Log.w(TAG, "Playback stuck in buffering for " + timeoutMs + "ms (url=" + currentStreamUrl + ")");
                    if (callback != null) {
                        callback.onPlayerError(new PlaybackException(
                                "Превышено время ожидания видеопотока. Попробуйте сменить качество или озвучку.",
                                null,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT));
                    }
                    return;
                }
                watchdogHandler.postDelayed(this, BUFFERING_WATCHDOG_POLL_MS);
            }
        };
        watchdogHandler.postDelayed(bufferingWatchdogRunnable, BUFFERING_WATCHDOG_POLL_MS);
    }

    private void cancelBufferingWatchdog() {
        if (bufferingWatchdogRunnable != null) {
            watchdogHandler.removeCallbacks(bufferingWatchdogRunnable);
            bufferingWatchdogRunnable = null;
        }
    }

    private Player.Listener playerListener;

    private void setupPlayerListener() {
        if (player == null) return;
        if (playerListener != null) {
            player.removeListener(playerListener);
        }
        playerListener = new Player.Listener() {
            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    lastValidAspectRatio = (float) (videoSize.width * videoSize.pixelWidthHeightRatio) / (float) videoSize.height;
                }
                preservePlayerAspectRatio();
                if (callback != null) {
                    callback.onVideoSizeChanged(videoSize);
                }
            }

            @Override
            public void onRenderedFirstFrame() {
                isFirstFrameRendered = true;
                cancelBufferingWatchdog();
                if (callback != null) {
                    callback.onFirstFrameRendered();
                }
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                captureValidPositionFromPlayer();
                if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                    cancelBufferingWatchdog();
                } else if (playbackState == Player.STATE_BUFFERING && player != null && player.getPlayWhenReady()) {
                    startBufferingWatchdog();
                }
                if (callback != null) {
                    callback.onPlaybackStateChanged(playbackState, player != null && player.getPlayWhenReady());
                }
            }

            @Override
            public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition, @NonNull Player.PositionInfo newPosition, int reason) {
                if (newPosition.positionMs > 0) {
                    lastKnownValidPositionMs = newPosition.positionMs;
                } else if (oldPosition.positionMs > 0 && reason != Player.DISCONTINUITY_REASON_SEEK) {
                    lastKnownValidPositionMs = oldPosition.positionMs;
                }
                if (callback != null) {
                    callback.onPositionDiscontinuity(reason);
                }
            }

            @Override
            public void onIsLoadingChanged(boolean isLoading) {
                captureValidPositionFromPlayer();
                if (callback != null) {
                    callback.onIsLoadingChanged(isLoading);
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                captureValidPositionFromPlayer();
                if (callback != null) {
                    callback.onIsPlayingChanged(isPlaying);
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                captureValidPositionFromPlayer();
                Log.e(TAG, "ExoPlayer error", error);
                cancelBufferingWatchdog();
                if (callback != null) {
                    callback.onPlayerError(error);
                }
            }

            @Override
            public void onEvents(@NonNull Player p, @NonNull Player.Events events) {
                captureValidPositionFromPlayer();
                if (callback != null) {
                    callback.onEvents();
                }
            }
        };
        player.addListener(playerListener);
    }

    public void attachNewPlayer(ExoPlayer newPlayer) {
        cancelBufferingWatchdog();
        if (this.player != null && this.player != newPlayer) {
            try {
                if (playerListener != null) {
                    this.player.removeListener(playerListener);
                }
                this.player.stop();
                this.player.release();
            } catch (Exception ignored) {}
        }
        this.player = newPlayer;
        if (playerView != null) {
            playerView.setPlayer(newPlayer);
        }
        isFirstFrameRendered = true;
        setupPlayerListener();
        TimecodeManager timecodeManager = callback != null ? callback.getTimecodeManager() : null;
        if (timecodeManager != null) {
            timecodeManager.updatePlayer(newPlayer);
        }
        if (callback != null) {
            callback.onPlayerAttached(newPlayer);
        }
    }

    public void release() {
        cancelBufferingWatchdog();
        cancelAudioFadeAnimator();
        cleanupBackgroundPlayer();
        flushPendingReleasedPlayers();
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private static final class SurroundRenderersFactory extends DefaultRenderersFactory {

        private final AudioProcessor surroundAudioProcessor;

        SurroundRenderersFactory(Context context, AudioProcessor surroundAudioProcessor, boolean preferSoftwareVideoDecoder) {
            super(context);
            this.surroundAudioProcessor = surroundAudioProcessor;
            setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON);
            setEnableDecoderFallback(true);
            forceEnableMediaCodecAsynchronousQueueing();
            setMediaCodecSelector(buildResilientMediaCodecSelector(preferSoftwareVideoDecoder));
        }

        @Override
        protected AudioSink buildAudioSink(
                Context context,
                boolean enableFloatOutput,
                boolean enableAudioTrackPlaybackParams
        ) {
            if (surroundAudioProcessor != null) {
                return new DefaultAudioSink.Builder(context)
                        .setAudioProcessors(new AudioProcessor[]{ surroundAudioProcessor })
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .build();
            }
            return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams);
        }
    }
}
