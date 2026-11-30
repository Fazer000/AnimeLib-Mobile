package com.example.animelib.controllers;

import androidx.media3.common.C;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SeamlessPlayerSwitcherUnitTest {

    @Test
    public void computePredictiveTargetMs_scalesWithSpeedAndClampsNearEnd() {
        assertEquals(10_110L, SeamlessPlayerSwitcher.computePredictiveTargetMs(10_000L, 1.0f, 120_000L));
        assertEquals(10_220L, SeamlessPlayerSwitcher.computePredictiveTargetMs(10_000L, 2.0f, 120_000L));
        assertEquals(10_055L, SeamlessPlayerSwitcher.computePredictiveTargetMs(10_000L, 0.5f, 120_000L));
        // Clamped safely before duration end
        assertEquals(119_600L, SeamlessPlayerSwitcher.computePredictiveTargetMs(119_900L, 1.0f, 120_000L));
        // Unknown duration does not clip
        assertEquals(50_110L, SeamlessPlayerSwitcher.computePredictiveTargetMs(50_000L, 1.0f, C.TIME_UNSET));
    }

    @Test
    public void hasSufficientBufferCushion_handlesLocalNetworkAndNearEnd() {
        assertTrue(SeamlessPlayerSwitcher.hasSufficientBufferCushion(10_000L, 10_000L, 120_000L, true));
        assertFalse(SeamlessPlayerSwitcher.hasSufficientBufferCushion(10_000L, 11_000L, 120_000L, false));
        assertTrue(SeamlessPlayerSwitcher.hasSufficientBufferCushion(10_000L, 11_800L, 120_000L, false));
        // Near end of episode passes without waiting for 1.8s past EOF
        assertTrue(SeamlessPlayerSwitcher.hasSufficientBufferCushion(118_000L, 118_500L, 120_000L, false));
        // Buffered all the way to EOF passes even if livePos is slightly further back
        assertTrue(SeamlessPlayerSwitcher.hasSufficientBufferCushion(116_500L, 119_700L, 120_000L, false));
    }

    @Test
    public void syncThresholds_distinguishPlayingAndPausedDrift() {
        assertFalse(SeamlessPlayerSwitcher.needsPreSwapSeek(10_000L, 9_850L, true));
        assertTrue(SeamlessPlayerSwitcher.needsPreSwapSeek(10_000L, 9_700L, true));

        assertFalse(SeamlessPlayerSwitcher.needsPreSwapSeek(10_000L, 9_850L, false));
        assertTrue(SeamlessPlayerSwitcher.needsPreSwapSeek(10_000L, 9_750L, false));

        assertTrue(SeamlessPlayerSwitcher.isWithinSyncTolerance(10_000L, 9_650L, true));
        assertFalse(SeamlessPlayerSwitcher.isWithinSyncTolerance(10_000L, 9_500L, true));
        assertTrue(SeamlessPlayerSwitcher.isWithinSyncTolerance(10_000L, 9_820L, false));
        assertFalse(SeamlessPlayerSwitcher.isWithinSyncTolerance(10_000L, 9_700L, false));
    }
}
