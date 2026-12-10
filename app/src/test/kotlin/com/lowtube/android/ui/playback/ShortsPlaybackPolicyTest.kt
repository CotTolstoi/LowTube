package com.lowtube.android.ui.playback

import androidx.media3.common.Player
import com.lowtube.android.model.VideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsPlaybackPolicyTest {
    @Test
    fun repeatModeLoopsShortsOnly() {
        assertEquals(Player.REPEAT_MODE_ONE, ShortsPlaybackPolicy.repeatMode(immersiveShorts = true))
        assertEquals(Player.REPEAT_MODE_OFF, ShortsPlaybackPolicy.repeatMode(immersiveShorts = false))
    }

    @Test
    fun suppressesQueueAdvanceOnShortsEnd() {
        assertFalse(
            ShortsPlaybackPolicy.shouldAdvanceQueueOnEnded(
                isLocalAudio = false,
                immersiveShorts = true,
                autoNext = true,
                endedHandled = false,
            ),
        )
        assertTrue(
            ShortsPlaybackPolicy.shouldAdvanceQueueOnEnded(
                isLocalAudio = false,
                immersiveShorts = false,
                autoNext = true,
                endedHandled = false,
            ),
        )
        assertFalse(
            ShortsPlaybackPolicy.shouldAdvanceQueueOnEnded(
                isLocalAudio = true,
                immersiveShorts = false,
                autoNext = true,
                endedHandled = false,
            ),
        )
        assertFalse(
            ShortsPlaybackPolicy.shouldAdvanceQueueOnEnded(
                isLocalAudio = false,
                immersiveShorts = false,
                autoNext = true,
                endedHandled = true,
            ),
        )
    }

    @Test
    fun prefetchThresholdTriggersNearEnd() {
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(0, 5, true, false))
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(2, 5, true, false))
        assertTrue(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(3, 5, true, false))
        assertTrue(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(4, 5, true, false))
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(3, 5, false, false))
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(3, 5, true, true))
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(3, 5, true, false, hasError = true))
        assertTrue(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(0, 1, true, false))
    }

    @Test
    fun ensureTargetShortInSessionDeduplicatesAndIncludesTarget() {
        val target = shortItem("s0")
        val list = listOf(shortItem("s1"), regularItem("v1"), shortItem("s2"), shortItem("s1"))
        val seeded = ShortsPlaybackPolicy.ensureTargetShortInSession(target, list)
        assertEquals(listOf("s0", "s1", "s2"), seeded.map { it.id })

        val alreadyPresent = ShortsPlaybackPolicy.ensureTargetShortInSession(shortItem("s2"), list)
        assertEquals(listOf("s1", "s2"), alreadyPresent.map { it.id })
    }

    @Test
    fun immersiveShortsRequiresShortsWithoutAudioOnlyOrLocalAudio() {
        assertTrue(ShortsPlaybackPolicy.isImmersiveShorts("shorts", hasLocalAudio = false, audioOnly = false))
        assertFalse(ShortsPlaybackPolicy.isImmersiveShorts("shorts", hasLocalAudio = true, audioOnly = false))
        assertFalse(ShortsPlaybackPolicy.isImmersiveShorts("shorts", hasLocalAudio = false, audioOnly = true))
        assertFalse(ShortsPlaybackPolicy.isImmersiveShorts("video", hasLocalAudio = false, audioOnly = false))
    }

    @Test
    fun continuationStateKeepsPrefetchAcrossSwipesAndPromotesPendingAdvance() {
        val s0 = shortItem("s0")
        val s1 = shortItem("s1")
        val s2 = shortItem("s2")
        val s3 = shortItem("s3")

        val started = ShortsContinuationState().startSession(s0, listOf(s0, s1), "tok1")
        assertTrue(started.hasMoreShorts)
        assertTrue(started.canNavigateForward)

        // Start background prefetch from page 0
        val (loading, shouldLaunch) = started.requestContinuation(advanceToFirstNew = false)
        assertTrue(shouldLaunch)
        assertTrue(loading.isLoadingMore)

        // Swipe to s1 while prefetch is in-flight
        val swiped = loading.selectIndex(1)
        assertEquals(1, swiped.currentIndex)
        assertFalse(swiped.pendingAdvanceToFirstNew)

        // Swipe to sentinel while prefetch is still in-flight -> promotes pendingAdvanceToFirstNew
        val (atSentinel, launchDup) = swiped.requestContinuation(advanceToFirstNew = true)
        assertFalse(launchDup)
        assertTrue(atSentinel.pendingAdvanceToFirstNew)

        // In-flight prefetch finishes with s2, s3 and no further continuation
        val (loaded, advanceIdx) = atSentinel.onContinuationLoaded(
            requestGeneration = atSentinel.generation,
            result = ShortsContinuationResult(listOf(s2, s3), continuation = null, pagesRead = 1),
        )
        assertEquals(2, advanceIdx)
        assertEquals(2, loaded.currentIndex)
        assertEquals(listOf("s0", "s1", "s2", "s3"), loaded.items.map { it.id })
        assertFalse(loaded.hasMoreShorts)
        assertTrue(loaded.canNavigateForward)
    }

    @Test
    fun continuationStateGuardsErrorRetryAndStaleGeneration() {
        val s0 = shortItem("s0")
        val s1 = shortItem("s1")
        val started = ShortsContinuationState().startSession(s0, listOf(s0, s1), "tok1")
        val (loading, _) = started.requestContinuation(advanceToFirstNew = false)
        val (failed, wasAdvancing) = loading.onContinuationFailed(loading.generation)
        assertFalse(wasAdvancing)
        assertFalse(failed.isLoadingMore)
        assertTrue(failed.hasError)
        assertFalse(
            ShortsPlaybackPolicy.shouldPrefetchMoreShorts(
                currentPage = 1,
                itemCount = failed.items.size,
                hasMoreShorts = failed.hasMoreShorts,
                isLoadingMore = failed.isLoadingMore,
                hasError = failed.hasError,
            ),
        )

        // Selecting another Short clears the error flag
        val clearedErr = failed.selectIndex(1)
        assertFalse(clearedErr.hasError)

        // Starting a new session invalidates previous generation responses
        val nextSession = clearedErr.startSession(s1, listOf(s1), "tok2")
        val (afterStale, staleIdx) = nextSession.onContinuationLoaded(
            requestGeneration = failed.generation,
            result = ShortsContinuationResult(listOf(shortItem("old")), null, 1),
        )
        assertEquals(null, staleIdx)
        assertEquals(listOf("s1"), afterStale.items.map { it.id })
    }

    @Test
    fun continuationStatePausesEmptyBatchWithNonNullTokenUntilRetryOrSwipe() {
        val s0 = shortItem("s0")
        val s1 = shortItem("s1")
        val s2 = shortItem("s2")
        val started = ShortsContinuationState().startSession(s0, listOf(s0, s1), "tok1")
        val (loading, shouldLaunch) = started.requestContinuation(advanceToFirstNew = false)
        assertTrue(shouldLaunch)

        // Empty Shorts batch with non-null continuation pauses auto-prefetch (prevents tight loop)
        val (paused, advanceIdx) = loading.onContinuationLoaded(
            requestGeneration = loading.generation,
            result = ShortsContinuationResult(emptyList(), continuation = "tok2", pagesRead = 3),
        )
        assertEquals(null, advanceIdx)
        assertFalse(paused.isLoadingMore)
        assertTrue(paused.hasMoreShorts)
        assertTrue(paused.hasError)
        assertFalse(
            ShortsPlaybackPolicy.shouldPrefetchMoreShorts(
                currentPage = 1,
                itemCount = paused.items.size,
                hasMoreShorts = paused.hasMoreShorts,
                isLoadingMore = paused.isLoadingMore,
                hasError = paused.hasError,
            ),
        )

        // Duplicate-only Shorts batch with non-null continuation also yields 0 new items and pauses
        val (dupRetry, shouldLaunchDupRetry) = paused.requestContinuation(advanceToFirstNew = true)
        assertTrue(shouldLaunchDupRetry)
        val (pausedDup, dupIdx) = dupRetry.onContinuationLoaded(
            requestGeneration = dupRetry.generation,
            result = ShortsContinuationResult(listOf(s1), continuation = "tok3", pagesRead = 1),
        )
        assertEquals(null, dupIdx)
        assertTrue(pausedDup.hasError)
        assertTrue(pausedDup.hasMoreShorts)

        // Manual retry clears error and advances when new Shorts arrive
        val (retrying, shouldLaunchRetry) = pausedDup.requestContinuation(advanceToFirstNew = true)
        assertTrue(shouldLaunchRetry)
        assertFalse(retrying.hasError)
        val (resumed, resumedIdx) = retrying.onContinuationLoaded(
            requestGeneration = retrying.generation,
            result = ShortsContinuationResult(listOf(s2), continuation = null, pagesRead = 1),
        )
        assertEquals(2, resumedIdx)
        assertFalse(resumed.hasError)
        assertFalse(resumed.hasMoreShorts)

        // Swipe (selectIndex) also clears the paused/error flag, and null-continuation empty batch never sets error
        val (loadingEnd, _) = ShortsContinuationState().startSession(s0, listOf(s0, s1), "tok1")
            .requestContinuation(advanceToFirstNew = false)
        val (atEnd, _) = loadingEnd.onContinuationLoaded(
            requestGeneration = loadingEnd.generation,
            result = ShortsContinuationResult(emptyList(), continuation = null, pagesRead = 1),
        )
        assertFalse(atEnd.hasError)
        assertFalse(atEnd.hasMoreShorts)
    }

    @Test
    fun programmaticPageSyncPendingGuardsSuspendedScrollToPage() {
        // Normal user swipe: requestId and resolvedIndex already synced
        assertFalse(
            ShortsPlaybackPolicy.isProgrammaticPageSyncPending(
                playbackRequestId = 2L,
                lastSyncedRequestId = 2L,
                resolvedIndex = 1,
                lastSyncedResolvedIndex = 1,
                currentPage = 2,
                settledPage = 2,
            ),
        )
        // RequestId bumped and scrollToPage(1) still suspended on sentinel page 2
        assertTrue(
            ShortsPlaybackPolicy.isProgrammaticPageSyncPending(
                playbackRequestId = 3L,
                lastSyncedRequestId = 2L,
                resolvedIndex = 1,
                lastSyncedResolvedIndex = 1,
                currentPage = 2,
                settledPage = 2,
            ),
        )
        // Backward sentinel page 0 while scrollToPage(1) suspended
        assertTrue(
            ShortsPlaybackPolicy.isProgrammaticPageSyncPending(
                playbackRequestId = 4L,
                lastSyncedRequestId = 3L,
                resolvedIndex = 1,
                lastSyncedResolvedIndex = 1,
                currentPage = 0,
                settledPage = 0,
            ),
        )
        // Once both currentPage and settledPage reach resolvedIndex, no longer pending
        assertFalse(
            ShortsPlaybackPolicy.isProgrammaticPageSyncPending(
                playbackRequestId = 3L,
                lastSyncedRequestId = 2L,
                resolvedIndex = 1,
                lastSyncedResolvedIndex = 1,
                currentPage = 1,
                settledPage = 1,
            ),
        )
    }

    private fun shortItem(id: String) = VideoItem(id, id, kind = "shorts", url = "https://www.youtube.com/shorts/$id")
    private fun regularItem(id: String) = VideoItem(id, id, kind = "video", url = "https://www.youtube.com/watch?v=$id")
}
