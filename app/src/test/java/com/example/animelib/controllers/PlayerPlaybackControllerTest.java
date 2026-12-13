package com.example.animelib.controllers;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlayerPlaybackControllerTest {

    @Test
    public void computeBufferingTimeoutMs_usesFasterInitialWatchdogOnlyForAnimelibCdn() {
        String animelibUrl = "https://video1.cdnlibs.org/.%D0%B0s/test/1080.mp4";
        String kodikUrl = "https://cloud.kodik-storage.com/useruploads/test/720.mp4:hls:manifest.m3u8";

        assertEquals(14_000L, PlayerPlaybackController.computeBufferingTimeoutMs(false, animelibUrl));
        assertEquals(18_000L, PlayerPlaybackController.computeBufferingTimeoutMs(true, animelibUrl));
        assertEquals(18_000L, PlayerPlaybackController.computeBufferingTimeoutMs(false, kodikUrl));
        assertEquals(18_000L, PlayerPlaybackController.computeBufferingTimeoutMs(false, "file:///tmp/ep.mp4"));
    }

    @Test
    public void shouldResetBufferingWatchdogOnProgress_resetsOnlyWhenBufferAdvances() {
        assertFalse(PlayerPlaybackController.shouldResetBufferingWatchdogOnProgress(1_000L, -1L));
        assertFalse(PlayerPlaybackController.shouldResetBufferingWatchdogOnProgress(1_400L, 1_000L));
        assertTrue(PlayerPlaybackController.shouldResetBufferingWatchdogOnProgress(1_500L, 1_000L));
        assertTrue(PlayerPlaybackController.shouldResetBufferingWatchdogOnProgress(4_000L, 2_000L));
    }

    @Test
    public void progressiveErrorPolicy_failsFastOn404AndRetries5xxOnce() {
        LoadErrorHandlingPolicy progressive = PlayerPlaybackController.createStreamErrorHandlingPolicy(false);
        LoadErrorHandlingPolicy hls = PlayerPlaybackController.createStreamErrorHandlingPolicy(true);

        assertEquals(2, progressive.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA));
        assertEquals(4, hls.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA));

        HttpDataSource.InvalidResponseCodeException http404 = new HttpDataSource.InvalidResponseCodeException(
                404,
                "Not Found",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        LoadErrorHandlingPolicy.LoadErrorInfo err404 = new LoadErrorHandlingPolicy.LoadErrorInfo(
                null,
                new MediaLoadData(C.DATA_TYPE_MEDIA),
                http404,
                1
        );
        assertEquals(C.TIME_UNSET, progressive.getRetryDelayMsFor(err404));

        HttpDataSource.InvalidResponseCodeException http503 = new HttpDataSource.InvalidResponseCodeException(
                503,
                "Service Unavailable",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        LoadErrorHandlingPolicy.LoadErrorInfo err503First = new LoadErrorHandlingPolicy.LoadErrorInfo(
                null,
                new MediaLoadData(C.DATA_TYPE_MEDIA),
                http503,
                1
        );
        LoadErrorHandlingPolicy.LoadErrorInfo err503Second = new LoadErrorHandlingPolicy.LoadErrorInfo(
                null,
                new MediaLoadData(C.DATA_TYPE_MEDIA),
                http503,
                2
        );

        assertEquals(400L, progressive.getRetryDelayMsFor(err503First));
        assertEquals(C.TIME_UNSET, progressive.getRetryDelayMsFor(err503Second));
        assertTrue(hls.getRetryDelayMsFor(err503First) > 0L);

        LoadErrorHandlingPolicy.LoadErrorInfo ioErr3 = new LoadErrorHandlingPolicy.LoadErrorInfo(
                null,
                new MediaLoadData(C.DATA_TYPE_MEDIA),
                new IOException("timeout"),
                3
        );
        assertEquals(C.TIME_UNSET, progressive.getRetryDelayMsFor(ioErr3));
        assertTrue(hls.getRetryDelayMsFor(ioErr3) > 0L);
    }

    @Test
    public void subtitleErrorPolicy_capsAtSingleRetry() {
        LoadErrorHandlingPolicy subPolicy = PlayerPlaybackController.createSubtitleErrorHandlingPolicy();
        assertEquals(1, subPolicy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA));

        LoadErrorHandlingPolicy.LoadErrorInfo firstErr = new LoadErrorHandlingPolicy.LoadErrorInfo(
                null,
                new MediaLoadData(C.DATA_TYPE_MEDIA),
                new IOException("socket timeout"),
                1
        );
        LoadErrorHandlingPolicy.LoadErrorInfo secondErr = new LoadErrorHandlingPolicy.LoadErrorInfo(
                null,
                new MediaLoadData(C.DATA_TYPE_MEDIA),
                new IOException("socket timeout"),
                2
        );
        assertEquals(200L, subPolicy.getRetryDelayMsFor(firstErr));
        assertEquals(C.TIME_UNSET, subPolicy.getRetryDelayMsFor(secondErr));
    }

    @Test
    public void shouldUseFastDnsForUrl_enabledForAnimelibAndDisabledForKodik() {
        assertTrue(PlayerPlaybackController.shouldUseFastDnsForUrl("https://video1.cdnlibs.org/.%D0%B0s/test/1080.mp4"));
        assertTrue(PlayerPlaybackController.shouldUseFastDnsForUrl("https://video2.cdnlibs.org/test/720.mp4"));
        assertTrue(PlayerPlaybackController.shouldUseFastDnsForUrl("https://video1.imglib.info/test/480.mp4"));
        assertFalse(PlayerPlaybackController.shouldUseFastDnsForUrl("https://cloud.kodik-storage.com/useruploads/test/720.mp4:hls:manifest.m3u8"));
        assertFalse(PlayerPlaybackController.shouldUseFastDnsForUrl("https://aniqit.com/video/123/index.m3u8"));
    }

    @Test
    public void supportsSubtitleExtraction_handlesSsaVttAndSrtWithoutLegacyDecoding() {
        assertTrue(PlayerPlaybackController.supportsSubtitleExtraction(MimeTypes.TEXT_SSA));
        assertTrue(PlayerPlaybackController.supportsSubtitleExtraction(MimeTypes.TEXT_VTT));
        assertTrue(PlayerPlaybackController.supportsSubtitleExtraction(MimeTypes.APPLICATION_SUBRIP));
        assertFalse(PlayerPlaybackController.supportsSubtitleExtraction(null));
        assertFalse(PlayerPlaybackController.supportsSubtitleExtraction("application/octet-stream"));
    }

    @Test
    public void faultTolerantSubtitleDataSource_convertsOpenAndReadFailuresToEmptyStream() throws IOException {
        PlayerPlaybackController.FaultTolerantSubtitleDataSource ds =
                new PlayerPlaybackController.FaultTolerantSubtitleDataSource(new FailingDataSource());
        long length = ds.open(null);
        assertEquals(0L, length);
        assertEquals(C.RESULT_END_OF_INPUT, ds.read(new byte[16], 0, 16));
        ds.close();
    }

    @Test
    public void computeBufferingTimeoutMs_gives4KStreamsExtraInitialAndMidPlaybackHeadroom() {
        String animelib4K = "https://video1.cdnlibs.org/test/2160.mp4";
        String kodik4K = "https://cloud.kodik-storage.com/useruploads/test/2160.mp4:hls:manifest.m3u8";

        assertTrue(PlayerPlaybackController.isHighResStreamUrl(animelib4K));
        assertTrue(PlayerPlaybackController.isHighResStreamUrl(kodik4K));
        assertFalse(PlayerPlaybackController.isHighResStreamUrl("https://video1.cdnlibs.org/test/1080.mp4"));

        assertEquals(24_000L, PlayerPlaybackController.computeBufferingTimeoutMs(false, animelib4K));
        assertEquals(26_000L, PlayerPlaybackController.computeBufferingTimeoutMs(true, animelib4K));
        assertEquals(26_000L, PlayerPlaybackController.computeBufferingTimeoutMs(false, kodik4K));
    }

    @Test
    public void computeTargetBufferBytesForMemoryClassMb_clampsBetween48MbAnd128Mb() {
        assertEquals(48 * 1024 * 1024, PlayerPlaybackController.computeTargetBufferBytesForMemoryClassMb(128));
        assertEquals(64 * 1024 * 1024, PlayerPlaybackController.computeTargetBufferBytesForMemoryClassMb(256));
        assertEquals(128 * 1024 * 1024, PlayerPlaybackController.computeTargetBufferBytesForMemoryClassMb(512));
        assertEquals(128 * 1024 * 1024, PlayerPlaybackController.computeTargetBufferBytesForMemoryClassMb(1024));
    }

    @Test
    public void isSoftwareDecoderName_identifiesGoogleAndAndroidSoftwareCodecs() {
        assertTrue(PlayerPlaybackController.isSoftwareDecoderName("c2.android.hevc.decoder"));
        assertTrue(PlayerPlaybackController.isSoftwareDecoderName("c2.android.avc.decoder"));
        assertTrue(PlayerPlaybackController.isSoftwareDecoderName("OMX.google.h264.decoder"));
        assertTrue(PlayerPlaybackController.isSoftwareDecoderName("c2.vendor.sw.av1"));
        assertFalse(PlayerPlaybackController.isSoftwareDecoderName("c2.qti.hevc.decoder"));
        assertFalse(PlayerPlaybackController.isSoftwareDecoderName("OMX.qcom.video.decoder.avc"));
        assertFalse(PlayerPlaybackController.isSoftwareDecoderName(null));
    }

    @Test
    public void shouldUseSeamlessSwitch_disablesDualDecoderWhenInvolving4K() {
        assertFalse(PlayerQualityController.shouldUseSeamlessSwitch(
                "2160p", "1080p", "https://video1.cdnlibs.org/ep/2160.mp4", "https://video1.cdnlibs.org/ep/1080.mp4"));
        assertFalse(PlayerQualityController.shouldUseSeamlessSwitch(
                "1080p", "2160p", "https://video1.cdnlibs.org/ep/1080.mp4", "https://video1.cdnlibs.org/ep/2160.mp4"));
        assertFalse(PlayerQualityController.shouldUseSeamlessSwitch(
                "Авто", null, "https://video1.cdnlibs.org/ep/4k.mp4", "https://video1.cdnlibs.org/ep/720.mp4"));
        assertTrue(PlayerQualityController.shouldUseSeamlessSwitch(
                "1080p", "720p", "https://video1.cdnlibs.org/ep/1080.mp4", "https://video1.cdnlibs.org/ep/720.mp4"));
    }

    private static final class FailingDataSource implements DataSource {
        @Override
        public void addTransferListener(@NonNull TransferListener transferListener) {}

        @Override
        public long open(@NonNull DataSpec dataSpec) throws IOException {
            throw new IOException("HTTP 404");
        }

        @Override
        public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
            throw new IOException("read failed");
        }

        @Nullable
        @Override
        public Uri getUri() {
            return null;
        }

        @NonNull
        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return Collections.emptyMap();
        }

        @Override
        public void close() {}
    }
}
