package com.example.animelib.controllers;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;

import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.util.AnimelibCdnManager;
import com.example.animelib.util.VideoUrlHelper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PlayerVideoResolverControllerTest {

    @Before
    public void setUp() {
        VideoUrlHelper.clearDynamicVideoServersForTests();
        AnimelibCdnManager.resetState();
    }

    @After
    public void tearDown() {
        VideoUrlHelper.clearDynamicVideoServersForTests();
        AnimelibCdnManager.resetState();
    }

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
    public void findNextUntriedAnimelibCandidateUrl_iteratesAllVariantsWithoutRepeating() {
        String rawHref = "/uploads/converted_videos/anime/26685/ep_1080.mp4";
        Set<String> tried = new LinkedHashSet<>();

        int count = 0;
        String next;
        while ((next = PlayerVideoResolverController.findNextUntriedAnimelibCandidateUrl(
                rawHref, VideoUrlHelper.DOMAIN_MAIN, tried)) != null) {
            assertFalse("Candidate URL should not repeat: " + next, tried.contains(next));
            tried.add(next);
            count++;
            assertTrue("Loop guard exceeded", count <= 20);
        }

        assertTrue("Expected multiple CDN/prefix candidates", count >= 6);
        assertTrue(tried.contains("https://video1.cdnlibs.org/.%D0%B0s//uploads/converted_videos/anime/26685/ep_1080.mp4"));
        assertTrue(tried.contains("https://video2.cdnlibs.org/uploads/converted_videos/anime/26685/ep_1080.mp4"));
        assertTrue(tried.contains("https://video2.cdnlibs.org/.%D0%B0s//uploads/converted_videos/anime/26685/ep_1080.mp4"));
        assertTrue(tried.contains("https://video1.imglib.info/uploads/converted_videos/anime/26685/ep_1080.mp4"));
    }

    @Test
    public void selectNextFallbackAnimelibQuality_fallsBackDownwardAndRespects4KAndTriedSets() {
        EpisodeResponse.QualityData q2160 = new EpisodeResponse.QualityData();
        q2160.setQuality(2160);
        q2160.setHref("/uploads/ep_2160.mp4");

        EpisodeResponse.QualityData q1080 = new EpisodeResponse.QualityData();
        q1080.setQuality(1080);
        q1080.setHref("/uploads/ep_1080.mp4");

        EpisodeResponse.QualityData q720 = new EpisodeResponse.QualityData();
        q720.setQuality(720);
        q720.setHref("/uploads/ep_720.mp4");

        EpisodeResponse.QualityData q480 = new EpisodeResponse.QualityData();
        q480.setQuality(480);
        q480.setHref("/uploads/ep_480.mp4");

        EpisodeResponse.QualityData qBrokenEmpty = new EpisodeResponse.QualityData();
        qBrokenEmpty.setQuality(360);
        qBrokenEmpty.setHref("   ");

        EpisodeResponse.VideoData videoData = new EpisodeResponse.VideoData();
        videoData.setQuality(Arrays.asList(q2160, q1080, q720, q480, qBrokenEmpty));

        EpisodeResponse.PlayerData playerData = new EpisodeResponse.PlayerData();
        playerData.setPlayer("Animelib");
        playerData.setVideo(videoData);

        Set<Integer> triedRes = new LinkedHashSet<>();
        triedRes.add(1080);
        Set<String> triedUrls = new LinkedHashSet<>();

        // 1080p failed -> should pick 720p first
        EpisodeResponse.QualityData first = PlayerVideoResolverController.selectNextFallbackAnimelibQuality(
                playerData, 1080, false, triedRes, triedUrls, VideoUrlHelper.DOMAIN_MAIN);
        assertNotNull(first);
        assertEquals(720, first.getQuality());
        triedRes.add(720);

        // 720p also failed -> should pick 480p (skipping 2160p because enable4K=false and 360p because empty href)
        EpisodeResponse.QualityData second = PlayerVideoResolverController.selectNextFallbackAnimelibQuality(
                playerData, 720, false, triedRes, triedUrls, VideoUrlHelper.DOMAIN_MAIN);
        assertNotNull(second);
        assertEquals(480, second.getQuality());
        triedRes.add(480);

        // No more qualities when enable4K=false
        assertNull(PlayerVideoResolverController.selectNextFallbackAnimelibQuality(
                playerData, 480, false, triedRes, triedUrls, VideoUrlHelper.DOMAIN_MAIN));

        // When enable4K=true, 2160p is picked as remaining available quality
        EpisodeResponse.QualityData fourK = PlayerVideoResolverController.selectNextFallbackAnimelibQuality(
                playerData, 480, true, triedRes, triedUrls, VideoUrlHelper.DOMAIN_MAIN);
        assertNotNull(fourK);
        assertEquals(2160, fourK.getQuality());
    }
}

