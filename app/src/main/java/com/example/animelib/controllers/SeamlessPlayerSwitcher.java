package com.example.animelib.controllers;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.TextureView;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;

import com.example.animelib.util.Surround51AudioProcessor;

/**
 * Multi-stage clock-locked seamless switcher for quality and voiceover transitions.
 *
 * Pipeline:
 * 1. PREPARING      — Builds an isolated background ExoPlayer (dedicated Surround51AudioProcessor,
 *                     full LoadControl buffer, hidden warm-up TextureView) at current playback position.
 * 2. BUFFER_CUSHION — Waits until MediaCodec renders its first warm-up frame and the stream has a
 *                     healthy forward buffer ahead of the live playback position (instant for cache/local).
 * 3. SYNCING        — Re-reads the active player's live position, speed, and play/pause state and
 *                     clock-locks the background player completely in the background (no post-swap seek).
 * 4. COMMITTING     — Hands the pre-warmed, synced, playing ExoPlayer atomically to PlayerPlaybackController
 *                     so PlayerView transfers the hardware MediaCodec output surface without black flash
 *                     or buffering spinner.
 */
@OptIn(markerClass = UnstableApi.class)
public final class SeamlessPlayerSwitcher {

    private static final String TAG = "SeamlessPlayerSwitcher";

    static final long OVERALL_TIMEOUT_MS = 12_000L;
    static final long MIN_SWAP_BUFFER_AHEAD_MS = 1_800L;
    static final long MAX_CUSHION_WAIT_MS = 1_500L;
    static final long MAX_FIRST_FRAME_WAIT_MS = 350L;
    static final long CUSHION_POLL_INTERVAL_MS = 50L;

    static final long PLAYING_SEEK_THRESHOLD_MS = 180L;
    static final long PLAYING_SYNC_TOLERANCE_MS = 380L;
    static final long PAUSED_SYNC_TOLERANCE_MS = 200L;
    static final long SYNC_SEEK_LEAD_MS = 110L;
    static final long SYNC_POLL_INTERVAL_MS = 35L;
    static final long MIN_SEEK_SETTLE_MS = 55L;
    static final long PAUSED_SEEK_SETTLE_MS = 140L;
    static final long MAX_SYNC_WAIT_MS = 2_500L;
    static final int MAX_SYNC_ATTEMPTS = 2;

    static final long NEAR_END_MARGIN_MS = 3_000L;
    static final long END_SAFETY_MARGIN_MS = 400L;

    private enum Phase {
        IDLE,
        PREPARING,
        BUFFER_CUSHION,
        SYNCING,
        COMMITTING
    }

    public interface Host {
        @Nullable Context getPlayerContext();
        @Nullable ExoPlayer getActivePlayer();
        @Nullable TextureView getWarmupTextureView();
        long resolveCurrentPlaybackPositionMs();
        boolean isActivityFinishingOrDestroyed();
        boolean isLocalOrContentUri(@Nullable String videoUrl);
        @Nullable Surround51AudioProcessor createDedicatedAudioProcessor();
        void onBackgroundSwitchCancelled();
        ExoPlayer buildBackgroundExoPlayer(@NonNull Context context, @Nullable Surround51AudioProcessor audioProcessor);
        MediaSource buildMediaSourceForUrl(@NonNull Context context, @NonNull String videoUrl, @NonNull MediaItem item);
        void onPrepareBackgroundPlayer(@NonNull ExoPlayer backgroundPlayer);
        void onBackgroundVideoSizeChanged(@NonNull VideoSize videoSize);
        void commitSeamlessSwap(
                @NonNull ExoPlayer promotedPlayer,
                @Nullable Surround51AudioProcessor promotedAudioProcessor,
                @NonNull MediaItem promotedMediaItem,
                @NonNull String newQuality,
                @NonNull String newVideoUrl,
                float targetVolume,
                boolean livePlayWhenReady
        );
        void onSeamlessSwitchFailed();
        default void onSeamlessSwitchFailed(@Nullable PlaybackException error, @Nullable String failedUrl) {
            onSeamlessSwitchFailed();
        }
    }

    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int generation = 0;
    private Phase phase = Phase.IDLE;
    private ExoPlayer bgPlayer;
    private Player.Listener bgListener;
    private Surround51AudioProcessor bgAudioProcessor;
    private MediaItem pendingMediaItem;
    private String pendingNewQuality;
    private String pendingVideoUrl;
    private boolean pendingIsLocal;
    private boolean initialWasPlaying;
    private PlaybackParameters initialPlaybackParameters = PlaybackParameters.DEFAULT;

    private long initialStartPositionMs = 0L;
    private boolean bgRenderedFirstFrame = false;
    private long readyReachedElapsedMs = 0L;
    private int syncAttempts = 0;
    private boolean awaitingPlayStart = false;
    private boolean awaitingSeekSettle = false;
    private long syncDispatchedElapsedMs = 0L;
    private long syncTargetPosMs = 0L;
    private boolean syncExpectedPlaying = false;

    public SeamlessPlayerSwitcher(@NonNull Host host) {
        this.host = host;
    }

    public boolean isSwitching() {
        return phase != Phase.IDLE && bgPlayer != null;
    }

    public long getPendingStartPositionMs() {
        return isSwitching() ? initialStartPositionMs : 0L;
    }

    public void startSwitch(
            @NonNull String newQuality,
            @NonNull String newVideoUrl,
            @Nullable MediaItem mediaItem
    ) {
        if (host.isActivityFinishingOrDestroyed()) return;
        Context ctx = host.getPlayerContext();
        if (ctx == null) {
            host.onSeamlessSwitchFailed();
            return;
        }

        // Cancel any previously in-flight background switch without touching the active player
        cancelInternal(true);

        final int myGen = ++generation;
        phase = Phase.PREPARING;

        ExoPlayer activePlayer = host.getActivePlayer();
        long startPos = Math.max(0L, host.resolveCurrentPlaybackPositionMs());
        initialStartPositionMs = startPos;
        initialWasPlaying = activePlayer == null || activePlayer.getPlayWhenReady();
        initialPlaybackParameters = activePlayer != null
                ? activePlayer.getPlaybackParameters()
                : PlaybackParameters.DEFAULT;

        pendingNewQuality = newQuality;
        pendingVideoUrl = newVideoUrl;
        pendingIsLocal = host.isLocalOrContentUri(newVideoUrl);
        pendingMediaItem = mediaItem != null ? mediaItem : MediaItem.fromUri(newVideoUrl);

        bgRenderedFirstFrame = false;
        readyReachedElapsedMs = 0L;
        syncAttempts = 0;
        awaitingPlayStart = false;
        awaitingSeekSettle = false;

        bgAudioProcessor = host.createDedicatedAudioProcessor();
        bgPlayer = host.buildBackgroundExoPlayer(ctx, bgAudioProcessor);
        bgPlayer.setVolume(0f);
        bgPlayer.setPlaybackParameters(initialPlaybackParameters);

        TextureView warmupView = host.getWarmupTextureView();
        if (warmupView != null) {
            warmupView.setAlpha(0.01f);
            warmupView.setVisibility(View.VISIBLE);
            bgPlayer.setVideoTextureView(warmupView);
        }

        host.onPrepareBackgroundPlayer(bgPlayer);

        MediaSource mediaSource = host.buildMediaSourceForUrl(ctx, newVideoUrl, pendingMediaItem);
        bgPlayer.setMediaSource(mediaSource, startPos);

        bgListener = new Player.Listener() {
            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (myGen != generation || bgPlayer == null) return;
                if (videoSize.width > 0 && videoSize.height > 0) {
                    host.onBackgroundVideoSizeChanged(videoSize);
                }
            }

            @Override
            public void onRenderedFirstFrame() {
                if (myGen != generation || bgPlayer == null) return;
                bgRenderedFirstFrame = true;
                if (phase == Phase.BUFFER_CUSHION) {
                    evaluateBufferCushion(myGen);
                }
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (myGen != generation || bgPlayer == null) return;
                if (playbackState == Player.STATE_READY) {
                    if (phase == Phase.PREPARING) {
                        enterBufferCushionPhase(myGen);
                    } else if (phase == Phase.BUFFER_CUSHION) {
                        evaluateBufferCushion(myGen);
                    } else if (phase == Phase.SYNCING) {
                        evaluateSyncCompletion(myGen);
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    if (phase == Phase.PREPARING || phase == Phase.BUFFER_CUSHION || phase == Phase.SYNCING) {
                        commitSwapNow(myGen);
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (myGen != generation || bgPlayer == null) return;
                if (isPlaying && phase == Phase.SYNCING) {
                    evaluateSyncCompletion(myGen);
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (myGen != generation) return;
                Log.e(TAG, "Background player error during seamless switch to " + newQuality, error);
                String failedUrl = pendingVideoUrl;
                cancelInternal(true);
                host.onSeamlessSwitchFailed(error, failedUrl);
            }
        };
        bgPlayer.addListener(bgListener);

        // Keep paused during PREPARING so ExoPlayer buffers smoothly from startPos without drifting
        bgPlayer.setPlayWhenReady(false);
        bgPlayer.prepare();

        mainHandler.postDelayed(() -> {
            if (myGen != generation || phase == Phase.IDLE) return;
            Log.w(TAG, "Seamless switch timed out after " + OVERALL_TIMEOUT_MS + "ms (phase=" + phase + ")");
            cancelInternal(true);
            host.onSeamlessSwitchFailed();
        }, OVERALL_TIMEOUT_MS);
    }

    private void enterBufferCushionPhase(int myGen) {
        if (myGen != generation || bgPlayer == null) return;
        phase = Phase.BUFFER_CUSHION;
        readyReachedElapsedMs = SystemClock.elapsedRealtime();
        evaluateBufferCushion(myGen);
    }

    private void evaluateBufferCushion(int myGen) {
        if (myGen != generation || bgPlayer == null || phase != Phase.BUFFER_CUSHION) return;
        if (host.isActivityFinishingOrDestroyed()) {
            cancelInternal(true);
            return;
        }

        long elapsedSinceReady = SystemClock.elapsedRealtime() - readyReachedElapsedMs;
        boolean hasWarmupView = host.getWarmupTextureView() != null;
        boolean frameWarmEnough = !hasWarmupView
                || bgRenderedFirstFrame
                || elapsedSinceReady >= MAX_FIRST_FRAME_WAIT_MS;

        long livePos = getLiveReferencePositionMs();
        long bufferedPos = bgPlayer.getBufferedPosition();
        long duration = bgPlayer.getDuration();
        boolean bufferReady = hasSufficientBufferCushion(livePos, bufferedPos, duration, pendingIsLocal)
                || elapsedSinceReady >= MAX_CUSHION_WAIT_MS;

        if (frameWarmEnough && bufferReady) {
            beginSyncPass(myGen);
        } else {
            mainHandler.postDelayed(() -> evaluateBufferCushion(myGen), CUSHION_POLL_INTERVAL_MS);
        }
    }

    private void beginSyncPass(int myGen) {
        if (myGen != generation || bgPlayer == null) return;
        if (host.isActivityFinishingOrDestroyed()) {
            cancelInternal(true);
            return;
        }

        phase = Phase.SYNCING;

        ExoPlayer activePlayer = host.getActivePlayer();
        boolean livePlayWhenReady = activePlayer != null ? activePlayer.getPlayWhenReady() : initialWasPlaying;
        PlaybackParameters liveParams = activePlayer != null
                ? activePlayer.getPlaybackParameters()
                : initialPlaybackParameters;
        long livePos = getLiveReferencePositionMs();
        long bgPos = bgPlayer.getCurrentPosition();
        long duration = bgPlayer.getDuration();

        bgPlayer.setPlaybackParameters(liveParams);
        syncExpectedPlaying = livePlayWhenReady;
        syncDispatchedElapsedMs = SystemClock.elapsedRealtime();

        if (!livePlayWhenReady) {
            // Active player is currently paused: keep background paused and seek only if user scrubbed
            bgPlayer.setPlayWhenReady(false);
            if (!needsPreSwapSeek(livePos, bgPos, false) || syncAttempts >= MAX_SYNC_ATTEMPTS) {
                commitSwapNow(myGen);
                return;
            }
            syncAttempts++;
            awaitingSeekSettle = true;
            awaitingPlayStart = false;
            syncTargetPosMs = clampTargetPositionMs(livePos, duration);
            bgPlayer.seekTo(syncTargetPosMs);
            scheduleSyncPoll(myGen);
            return;
        }

        // Active player is playing: sync in background and start playing muted before atomic swap
        if (!needsPreSwapSeek(livePos, bgPos, true) || syncAttempts >= MAX_SYNC_ATTEMPTS) {
            awaitingSeekSettle = false;
            awaitingPlayStart = true;
            syncTargetPosMs = livePos;
            bgPlayer.setPlayWhenReady(true);
            if (bgPlayer.getPlaybackState() == Player.STATE_READY && bgPlayer.isPlaying()) {
                commitSwapNow(myGen);
            } else {
                scheduleSyncPoll(myGen);
            }
            return;
        }

        syncAttempts++;
        awaitingSeekSettle = true;
        awaitingPlayStart = true;
        syncTargetPosMs = computePredictiveTargetMs(livePos, liveParams.speed, duration);
        bgPlayer.seekTo(syncTargetPosMs);
        bgPlayer.setPlayWhenReady(true);
        scheduleSyncPoll(myGen);
    }

    private void scheduleSyncPoll(int myGen) {
        mainHandler.postDelayed(() -> evaluateSyncCompletion(myGen), SYNC_POLL_INTERVAL_MS);
    }

    private void evaluateSyncCompletion(int myGen) {
        if (myGen != generation || bgPlayer == null || phase != Phase.SYNCING) return;
        if (host.isActivityFinishingOrDestroyed()) {
            cancelInternal(true);
            return;
        }

        long elapsed = SystemClock.elapsedRealtime() - syncDispatchedElapsedMs;
        int bgState = bgPlayer.getPlaybackState();

        if (bgState == Player.STATE_ENDED) {
            commitSwapNow(myGen);
            return;
        }

        // Check if user toggled play/pause while we were syncing
        ExoPlayer activePlayer = host.getActivePlayer();
        boolean currentLivePlaying = activePlayer != null ? activePlayer.getPlayWhenReady() : syncExpectedPlaying;
        if (currentLivePlaying != syncExpectedPlaying && syncAttempts < MAX_SYNC_ATTEMPTS) {
            beginSyncPass(myGen);
            return;
        }

        boolean seekSettled;
        if (!awaitingSeekSettle) {
            seekSettled = true;
        } else if (syncExpectedPlaying) {
            seekSettled = elapsed >= MIN_SEEK_SETTLE_MS && bgState == Player.STATE_READY && bgPlayer.isPlaying();
        } else {
            seekSettled = elapsed >= PAUSED_SEEK_SETTLE_MS && bgState == Player.STATE_READY;
        }

        boolean playStarted = !awaitingPlayStart
                || !syncExpectedPlaying
                || (bgState == Player.STATE_READY && bgPlayer.isPlaying());

        if ((seekSettled && playStarted) || (elapsed >= MAX_SYNC_WAIT_MS && bgState == Player.STATE_READY)) {
            long livePos = getLiveReferencePositionMs();
            long bgPos = bgPlayer.getCurrentPosition();

            // If the user scrubbed the seekbar during sync and we still have a retry pass, re-lock cleanly
            if (!isWithinSyncTolerance(livePos, bgPos, syncExpectedPlaying) && syncAttempts < MAX_SYNC_ATTEMPTS) {
                Log.d(TAG, "Drift after sync pass (" + Math.abs(livePos - bgPos) + "ms), running correction pass");
                beginSyncPass(myGen);
                return;
            }

            commitSwapNow(myGen);
        } else {
            scheduleSyncPoll(myGen);
        }
    }

    private void commitSwapNow(int myGen) {
        if (myGen != generation || bgPlayer == null || phase == Phase.COMMITTING || phase == Phase.IDLE) {
            return;
        }
        if (host.isActivityFinishingOrDestroyed()) {
            cancelInternal(true);
            return;
        }

        phase = Phase.COMMITTING;
        mainHandler.removeCallbacksAndMessages(null);

        ExoPlayer promoted = bgPlayer;
        Player.Listener listenerToRemove = bgListener;
        Surround51AudioProcessor promotedProcessor = bgAudioProcessor;
        MediaItem promotedItem = pendingMediaItem != null ? pendingMediaItem : MediaItem.fromUri(pendingVideoUrl);
        String qualityLabel = pendingNewQuality != null ? pendingNewQuality : "";
        String videoUrl = pendingVideoUrl != null ? pendingVideoUrl : "";

        // Clear local state before delegating so any callback sees isSwitching() == false
        bgPlayer = null;
        bgListener = null;
        bgAudioProcessor = null;
        pendingMediaItem = null;
        pendingNewQuality = null;
        pendingVideoUrl = null;
        initialStartPositionMs = 0L;
        phase = Phase.IDLE;

        if (listenerToRemove != null) {
            try {
                promoted.removeListener(listenerToRemove);
            } catch (Exception ignored) {}
        }

        ExoPlayer activePlayer = host.getActivePlayer();
        boolean livePlayWhenReady = activePlayer != null ? activePlayer.getPlayWhenReady() : initialWasPlaying;
        float targetVolume = activePlayer != null ? activePlayer.getVolume() : 1.0f;
        PlaybackParameters liveParams = activePlayer != null
                ? activePlayer.getPlaybackParameters()
                : initialPlaybackParameters;

        promoted.setPlaybackParameters(liveParams);
        promoted.setPlayWhenReady(livePlayWhenReady);

        Log.d(TAG, "Committing atomic seamless swap to " + qualityLabel
                + " (oldPos=" + (activePlayer != null ? activePlayer.getCurrentPosition() : -1)
                + "ms, newPos=" + promoted.getCurrentPosition() + "ms, playing=" + livePlayWhenReady + ")");

        host.commitSeamlessSwap(
                promoted,
                promotedProcessor,
                promotedItem,
                qualityLabel,
                videoUrl,
                targetVolume,
                livePlayWhenReady
        );
    }

    private long getLiveReferencePositionMs() {
        ExoPlayer active = host.getActivePlayer();
        if (active != null) {
            long pos = active.getCurrentPosition();
            if (pos > 0) {
                return pos;
            }
        }
        long resolved = host.resolveCurrentPlaybackPositionMs();
        return resolved > 0 ? resolved : initialStartPositionMs;
    }

    public void cancel() {
        cancelInternal(true);
    }

    private void cancelInternal(boolean hideWarmupView) {
        generation++;
        phase = Phase.IDLE;
        mainHandler.removeCallbacksAndMessages(null);

        ExoPlayer toRelease = bgPlayer;
        Player.Listener listenerToRemove = bgListener;
        bgPlayer = null;
        bgListener = null;
        bgAudioProcessor = null;
        pendingMediaItem = null;
        pendingNewQuality = null;
        pendingVideoUrl = null;
        initialStartPositionMs = 0L;
        bgRenderedFirstFrame = false;

        if (toRelease != null) {
            try {
                if (listenerToRemove != null) {
                    toRelease.removeListener(listenerToRemove);
                }
                toRelease.stop();
                toRelease.release();
            } catch (Exception ignored) {}
        }

        if (hideWarmupView) {
            TextureView warmupView = host.getWarmupTextureView();
            if (warmupView != null) {
                warmupView.setVisibility(View.GONE);
            }
        }

        host.onBackgroundSwitchCancelled();
    }

    // ---- Pure synchronization helpers (unit-tested) ----

    static long computePredictiveTargetMs(long livePosMs, float speed, long durationMs) {
        float safeSpeed = Float.isFinite(speed) ? Math.max(0.25f, Math.min(4.0f, speed)) : 1.0f;
        long leadMs = Math.round(SYNC_SEEK_LEAD_MS * safeSpeed);
        return clampTargetPositionMs(Math.max(0L, livePosMs) + leadMs, durationMs);
    }

    static long clampTargetPositionMs(long targetMs, long durationMs) {
        long clamped = Math.max(0L, targetMs);
        if (durationMs > 0 && durationMs != C.TIME_UNSET) {
            long maxTarget = Math.max(0L, durationMs - END_SAFETY_MARGIN_MS);
            return Math.min(clamped, maxTarget);
        }
        return clamped;
    }

    static boolean hasSufficientBufferCushion(long livePosMs, long bufferedPosMs, long durationMs, boolean isLocalSource) {
        if (isLocalSource) {
            return true;
        }
        if (durationMs > 0 && durationMs != C.TIME_UNSET) {
            if (livePosMs >= durationMs - NEAR_END_MARGIN_MS) {
                return true;
            }
            if (bufferedPosMs >= durationMs - 500L) {
                return true;
            }
        }
        return bufferedPosMs >= Math.max(0L, livePosMs) + MIN_SWAP_BUFFER_AHEAD_MS;
    }

    static boolean needsPreSwapSeek(long oldPosMs, long bgPosMs, boolean isPlaying) {
        long threshold = isPlaying ? PLAYING_SEEK_THRESHOLD_MS : PAUSED_SYNC_TOLERANCE_MS;
        return Math.abs(oldPosMs - bgPosMs) > threshold;
    }

    static boolean isWithinSyncTolerance(long oldPosMs, long bgPosMs, boolean isPlaying) {
        long tolerance = isPlaying ? PLAYING_SYNC_TOLERANCE_MS : PAUSED_SYNC_TOLERANCE_MS;
        return Math.abs(oldPosMs - bgPosMs) <= tolerance;
    }
}
