package com.example.animelib.controllers;

import androidx.media3.common.C;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PlayerPlaybackControllerTest {

    @Test
    public void computeBufferingTimeoutMs_usesFasterInitialWatchdogOnlyForAnimelibCdn() {
        String animelibUrl = "https://video1.cdnlibs.org/.%D0%B0s/test/1080.mp4";
        String kodikUrl = "https://cloud.kodik-storage.com/useruploads/test/720.mp4:hls:manifest.m3u8";

        assertEquals(7_500L, PlayerPlaybackController.computeBufferingTimeoutMs(false, animelibUrl));
        assertEquals(12_000L, PlayerPlaybackController.computeBufferingTimeoutMs(true, animelibUrl));
        assertEquals(12_000L, PlayerPlaybackController.computeBufferingTimeoutMs(false, kodikUrl));
        assertEquals(12_000L, PlayerPlaybackController.computeBufferingTimeoutMs(false, "file:///tmp/ep.mp4"));
    }

    @Test
    public void progressiveErrorPolicy_failsFastOn5xxAndLimitsRetriesComparedToHls() {
        LoadErrorHandlingPolicy progressive = PlayerPlaybackController.createStreamErrorHandlingPolicy(false);
        LoadErrorHandlingPolicy hls = PlayerPlaybackController.createStreamErrorHandlingPolicy(true);

        assertEquals(2, progressive.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA));
        assertEquals(4, hls.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA));

        HttpDataSource.InvalidResponseCodeException http503 = new HttpDataSource.InvalidResponseCodeException(
                503,
                "Service Unavailable",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        LoadErrorHandlingPolicy.LoadErrorInfo err503 = new LoadErrorHandlingPolicy.LoadErrorInfo(
                null,
                new MediaLoadData(C.DATA_TYPE_MEDIA),
                http503,
                1
        );

        assertEquals(C.TIME_UNSET, progressive.getRetryDelayMsFor(err503));
        assertTrue(hls.getRetryDelayMsFor(err503) > 0L);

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
}
