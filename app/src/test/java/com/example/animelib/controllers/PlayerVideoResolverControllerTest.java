package com.example.animelib.controllers;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;

import com.example.animelib.models.EpisodeResponse;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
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
    public void findFallbackQualityOn404_prefersClosestLowerThenHigherAndRespects4k() {
        EpisodeResponse.PlayerData pd = new EpisodeResponse.PlayerData();
        EpisodeResponse.VideoData vd = new EpisodeResponse.VideoData();
        vd.setQuality(Arrays.asList(
                quality(2160, "/v/2160.mp4"),
                quality(1080, "/v/1080.mp4"),
                quality(720, "/v/720.mp4"),
                quality(480, "/v/480.mp4"),
                quality(360, "/v/360.mp4")
        ));
        pd.setVideo(vd);

        Set<String> tried = new HashSet<>(Collections.singletonList("720p"));
        assertEquals("480p", PlayerVideoResolverController.findFallbackQualityOn404(pd, tried, "720p", false));

        tried.add("480p");
        assertEquals("360p", PlayerVideoResolverController.findFallbackQualityOn404(pd, tried, "480p", false));

        tried.add("360p");
        assertEquals("1080p", PlayerVideoResolverController.findFallbackQualityOn404(pd, tried, "360p", false));

        tried.add("1080p");
        assertNull(PlayerVideoResolverController.findFallbackQualityOn404(pd, tried, "1080p", false));
        assertEquals("2160p", PlayerVideoResolverController.findFallbackQualityOn404(pd, tried, "1080p", true));
    }

    private static EpisodeResponse.QualityData quality(int res, String href) {
        EpisodeResponse.QualityData qd = new EpisodeResponse.QualityData();
        qd.setQuality(res);
        qd.setHref(href);
        return qd;
    }
}
