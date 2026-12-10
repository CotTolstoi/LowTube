package com.lowtube.android.ui.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchHudPolicyTest {
    @Test
    fun autoHideOnlyWhilePlayingAndNoMenuOpen() {
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = false, isPlaying = true, menuOpen = false))
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = false, menuOpen = false))
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = true))
        assertTrue(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = false))
    }

    @Test
    fun formatsPositionsCleanly() {
        assertEquals("0:00", WatchHudPolicy.formatDurationMs(-500L))
        assertEquals("0:00", WatchHudPolicy.formatDurationMs(0L))
        assertEquals("1:05", WatchHudPolicy.formatDurationMs(65_000L))
        assertEquals("1:01:01", WatchHudPolicy.formatDurationMs(3_661_000L))
    }

    @Test
    fun miniPlayerSwipePolicyResolvesDirections() {
        assertEquals(
            MiniPlayerSwipeAction.EXPAND,
            MiniPlayerSwipePolicy.resolveSwipeAction(0f, -60f, 100f, 48f),
        )
        assertEquals(
            MiniPlayerSwipeAction.DISMISS,
            MiniPlayerSwipePolicy.resolveSwipeAction(0f, 60f, 100f, 48f),
        )
        assertEquals(
            MiniPlayerSwipeAction.DISMISS,
            MiniPlayerSwipePolicy.resolveSwipeAction(-120f, 0f, 100f, 48f),
        )
        assertEquals(
            MiniPlayerSwipeAction.NONE,
            MiniPlayerSwipePolicy.resolveSwipeAction(30f, -20f, 100f, 48f),
        )
    }

    @Test
    fun miniPlayerGestureReleaseRespectsAxisAndCancellation() {
        assertEquals(
            MiniPlayerSwipeAction.DISMISS,
            MiniPlayerSwipePolicy.resolveGestureRelease(1, -150f, 0f, 96f, 48f, cancelled = false),
        )
        assertEquals(
            MiniPlayerSwipeAction.EXPAND,
            MiniPlayerSwipePolicy.resolveGestureRelease(2, 0f, -60f, 96f, 48f, cancelled = false),
        )
        assertEquals(
            MiniPlayerSwipeAction.DISMISS,
            MiniPlayerSwipePolicy.resolveGestureRelease(2, 0f, 120f, 96f, 48f, cancelled = false),
        )
        assertEquals(
            MiniPlayerSwipeAction.NONE,
            MiniPlayerSwipePolicy.resolveGestureRelease(2, 0f, 120f, 96f, 48f, cancelled = true),
        )
        assertEquals(
            MiniPlayerSwipeAction.NONE,
            MiniPlayerSwipePolicy.resolveGestureRelease(0, -150f, -150f, 96f, 48f, cancelled = false),
        )
    }
}
