package com.example.animelib.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AnimelibCdnManagerTest {

    private AtomicLong fakeClock;

    @Before
    public void setUp() {
        fakeClock = new AtomicLong(1_000_000L);
        VideoUrlHelper.clearDynamicVideoServersForTests();
        AnimelibCdnManager.resetState();
        AnimelibCdnManager.setClockForTests(fakeClock::get);
    }

    @After
    public void tearDown() {
        AnimelibCdnManager.setClockForTests(null);
        AnimelibCdnManager.resetState();
        VideoUrlHelper.clearDynamicVideoServersForTests();
    }

    @Test
    public void normalizeDomainKey_handlesKeysAndFullUrls() {
        assertEquals(VideoUrlHelper.DOMAIN_MAIN, AnimelibCdnManager.normalizeDomainKey("main"));
        assertEquals(VideoUrlHelper.DOMAIN_MAIN, AnimelibCdnManager.normalizeDomainKey("https://video1.cdnlibs.org/.%D0%B0s/v/1080.mp4"));
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1, AnimelibCdnManager.normalizeDomainKey("secondary_1"));
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1, AnimelibCdnManager.normalizeDomainKey("https://video2.cdnlibs.org/v/1080.mp4"));
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_2, AnimelibCdnManager.normalizeDomainKey("secondary_2"));
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_2, AnimelibCdnManager.normalizeDomainKey("https://video1.imglib.info/v/1080.mp4"));
        assertNull(AnimelibCdnManager.normalizeDomainKey("https://kodik.info/stream.m3u8"));
        assertNull(AnimelibCdnManager.normalizeDomainKey(""));
        assertNull(AnimelibCdnManager.normalizeDomainKey(null));
    }

    @Test
    public void resolvePreferredDomain_skipsFailedServerAndRemembersLastWorking() {
        assertEquals(VideoUrlHelper.DOMAIN_MAIN,
                AnimelibCdnManager.resolvePreferredDomain(VideoUrlHelper.DOMAIN_MAIN, null));

        // Main CDN fails -> immediately prefers secondary_1
        AnimelibCdnManager.markDomainFailed(VideoUrlHelper.DOMAIN_MAIN);
        assertTrue(AnimelibCdnManager.isDomainInCooldown(VideoUrlHelper.DOMAIN_MAIN));
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1,
                AnimelibCdnManager.resolvePreferredDomain(VideoUrlHelper.DOMAIN_MAIN, null));

        // Secondary 1 succeeds -> remembered across subsequent episodes even if API suggests main
        AnimelibCdnManager.markDomainSuccess("https://video2.cdnlibs.org/video/ep1.mp4");
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1, AnimelibCdnManager.getLastWorkingDomain());
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1,
                AnimelibCdnManager.resolvePreferredDomain(VideoUrlHelper.DOMAIN_MAIN, null));

        // Explicit manual override in Settings takes precedence while healthy
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_2,
                AnimelibCdnManager.resolvePreferredDomain(VideoUrlHelper.DOMAIN_MAIN, VideoUrlHelper.DOMAIN_SECONDARY_2));

        // After 3-minute cooldown expires, main is no longer in cooldown
        fakeClock.addAndGet(AnimelibCdnManager.DOMAIN_FAILURE_COOLDOWN_MS + 1L);
        assertFalse(AnimelibCdnManager.isDomainInCooldown(VideoUrlHelper.DOMAIN_MAIN));
    }

    @Test
    public void resolvePreferredDomain_prioritizesHealthyApiDomainOverLastWorking() {
        AnimelibCdnManager.markDomainSuccess("https://video2.cdnlibs.org/video/ep1.mp4");
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1, AnimelibCdnManager.getLastWorkingDomain());

        // When API explicitly specifies a healthy video_domain for the current episode, respect it first
        assertEquals(VideoUrlHelper.DOMAIN_MAIN,
                AnimelibCdnManager.resolvePreferredDomain(VideoUrlHelper.DOMAIN_MAIN, null));
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_2,
                AnimelibCdnManager.resolvePreferredDomain(VideoUrlHelper.DOMAIN_SECONDARY_2, null));

        // If API did not provide video_domain (null/empty), fall back to lastWorkingDomain
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1,
                AnimelibCdnManager.resolvePreferredDomain(null, null));
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1,
                AnimelibCdnManager.resolvePreferredDomain("", null));
    }

    @Test
    public void findNextFallbackDomain_cyclesAllDomainsWithoutLooping() {
        Set<String> tried = new LinkedHashSet<>();
        tried.add(VideoUrlHelper.DOMAIN_SECONDARY_1);

        // Starting from secondary_1 -> secondary_2 -> main -> null
        String firstFallback = AnimelibCdnManager.findNextFallbackDomain(
                "https://video2.cdnlibs.org/ep.mp4", VideoUrlHelper.DOMAIN_SECONDARY_1, tried);
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_2, firstFallback);
        tried.add(firstFallback);

        String secondFallback = AnimelibCdnManager.findNextFallbackDomain(
                "https://video1.imglib.info/ep.mp4", VideoUrlHelper.DOMAIN_SECONDARY_2, tried);
        assertEquals(VideoUrlHelper.DOMAIN_MAIN, secondFallback);
        tried.add(secondFallback);

        String exhausted = AnimelibCdnManager.findNextFallbackDomain(
                "https://video1.cdnlibs.org/ep.mp4", VideoUrlHelper.DOMAIN_MAIN, tried);
        assertNull(exhausted);

        // Never returns a CDN fallback for Kodik URLs
        assertNull(AnimelibCdnManager.findNextFallbackDomain(
                "https://kodik.info/stream.m3u8", VideoUrlHelper.DOMAIN_MAIN, Collections.emptySet()));
    }

    @Test
    public void findNextFallbackDomain_prioritizesHealthyDomainsOverCooldownOnes() {
        AnimelibCdnManager.markDomainFailed(VideoUrlHelper.DOMAIN_SECONDARY_1);
        Set<String> tried = new LinkedHashSet<>();
        tried.add(VideoUrlHelper.DOMAIN_MAIN);

        // Since secondary_1 is in cooldown, failover jumps straight to healthy secondary_2
        String next = AnimelibCdnManager.findNextFallbackDomain(
                "https://video1.cdnlibs.org/ep.mp4", VideoUrlHelper.DOMAIN_MAIN, tried);
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_2, next);
    }

    @Test
    public void clearLastWorkingDomainIfMatches_clearsWithoutCooldown() {
        AnimelibCdnManager.markDomainSuccess("https://video2.cdnlibs.org/video/ep1.mp4");
        assertEquals(VideoUrlHelper.DOMAIN_SECONDARY_1, AnimelibCdnManager.getLastWorkingDomain());

        AnimelibCdnManager.clearLastWorkingDomainIfMatches(VideoUrlHelper.DOMAIN_SECONDARY_1);
        assertNull(AnimelibCdnManager.getLastWorkingDomain());
        assertFalse(AnimelibCdnManager.isDomainInCooldown(VideoUrlHelper.DOMAIN_SECONDARY_1));
    }

    @Test
    public void dynamicVideoServers_areRecognizedInRoutingAndFailover() {
        VideoUrlHelper.updateDynamicVideoServers(Collections.singletonList(
                new VideoUrlHelper.VideoServerInfo("secondary_3", "Резервный 3", "https://video3.cdnlibs.org/.%D0%B0s/")
        ));

        assertTrue(AnimelibCdnManager.isAnimelibCdnUrl("https://video3.cdnlibs.org/.%D0%B0s//uploads/ep.mp4"));
        assertEquals("secondary_3", AnimelibCdnManager.normalizeDomainKey("secondary_3"));
        assertEquals("secondary_3", AnimelibCdnManager.normalizeDomainKey("https://video3.cdnlibs.org/uploads/ep.mp4"));
        assertEquals("secondary_3", AnimelibCdnManager.resolvePreferredDomain("secondary_3", null));

        Set<String> tried = new LinkedHashSet<>();
        tried.add(VideoUrlHelper.DOMAIN_MAIN);
        tried.add(VideoUrlHelper.DOMAIN_SECONDARY_1);
        tried.add(VideoUrlHelper.DOMAIN_SECONDARY_2);

        String fallback = AnimelibCdnManager.findNextFallbackDomain(
                "https://video1.imglib.info/uploads/ep.mp4", VideoUrlHelper.DOMAIN_SECONDARY_2, tried);
        assertEquals("secondary_3", fallback);
    }
}

