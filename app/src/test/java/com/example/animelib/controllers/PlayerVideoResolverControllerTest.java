package com.example.animelib.controllers;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlayerVideoResolverControllerTest {

    @Test
    @SuppressWarnings("ConstantConditions")
    public void isHttpNotFoundError_detects404And410Only() {
        HttpDataSource.InvalidResponseCodeException http404 = new HttpDataSource.InvalidResponseCodeException(
                404,
                "Not Found",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertTrue(PlayerVideoResolverController.isHttpNotFoundError(new IOException("wrapped", http404)));

        HttpDataSource.InvalidResponseCodeException http410 = new HttpDataSource.InvalidResponseCodeException(
                410,
                "Gone",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertTrue(PlayerVideoResolverController.isHttpNotFoundError(http410));

        HttpDataSource.InvalidResponseCodeException http503 = new HttpDataSource.InvalidResponseCodeException(
                503,
                "Service Unavailable",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError(http503));
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError(new IOException("timeout")));
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError((Throwable) null));
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError((PlaybackException) null));
    }

    @Test
    @SuppressWarnings("ConstantConditions")
    public void isHttpForbiddenError_detects403Only() {
        HttpDataSource.InvalidResponseCodeException http403 = new HttpDataSource.InvalidResponseCodeException(
                403,
                "Forbidden",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertTrue(PlayerVideoResolverController.isHttpForbiddenError(new IOException("wrapped", http403)));

        HttpDataSource.InvalidResponseCodeException http404 = new HttpDataSource.InvalidResponseCodeException(
                404,
                "Not Found",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertFalse(PlayerVideoResolverController.isHttpForbiddenError(http404));
        assertFalse(PlayerVideoResolverController.isHttpForbiddenError((Throwable) null));
        assertFalse(PlayerVideoResolverController.isHttpForbiddenError((PlaybackException) null));
    }

    @Test
    public void isVideoDecoderOrFormatError_detectsMediaCodecAndCapabilityErrors() {
        assertTrue(PlayerVideoResolverController.isVideoDecoderOrFormatError(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null));
        assertTrue(PlayerVideoResolverController.isVideoDecoderOrFormatError(
                PlaybackException.ERROR_CODE_DECODING_FAILED, null));
        assertTrue(PlayerVideoResolverController.isVideoDecoderOrFormatError(
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, null));
        assertTrue(PlayerVideoResolverController.isVideoDecoderOrFormatError(
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, null));
        assertTrue(PlayerVideoResolverController.isVideoDecoderOrFormatError(
                PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED, null));

        assertFalse(PlayerVideoResolverController.isVideoDecoderOrFormatError(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, new IOException("timeout")));
        assertFalse(PlayerVideoResolverController.isVideoDecoderOrFormatError(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, null));
        assertFalse(PlayerVideoResolverController.isVideoDecoderOrFormatError((PlaybackException) null));
    }

    @Test
    public void is4KQualityOrUrl_detectsActivePreferredAndUrlResolutions() {
        assertTrue(PlayerVideoResolverController.is4KQualityOrUrl("2160p", "1080p", "https://cdn/ep.mp4"));
        assertTrue(PlayerVideoResolverController.is4KQualityOrUrl("1080p", "1080p", "https://cdn/2160.mp4"));
        assertTrue(PlayerVideoResolverController.is4KQualityOrUrl(null, "4K", "https://cdn/ep.mp4"));
        assertFalse(PlayerVideoResolverController.is4KQualityOrUrl("1080p", "2160p", "https://cdn/1080.mp4"));
    }
}
