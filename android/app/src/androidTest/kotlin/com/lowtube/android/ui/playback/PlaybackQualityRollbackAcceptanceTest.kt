package com.lowtube.android.ui.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Guards quality rollback from applying to a different video or queue entry. */
@RunWith(AndroidJUnit4::class)
class PlaybackQualityRollbackAcceptanceTest {
    @Test
    fun rollbackMatchesOnlyItsOriginalMediaRequestAndQueueEntry() {
        val rollback = QualityPlaybackRollback(
            mediaItem = item("video-1", 7L, 11L), mediaId = "video-1", positionMs = 1_000L,
            wasPlaying = false, speed = 1.25f, playbackRequestId = 7L, queueRowId = 11L,
        )
        assertTrue(rollback.matches(item("video-1", 7L, 11L), 7L))
        assertFalse(rollback.matches(item("video-2", 7L, 11L), 7L))
        assertFalse(rollback.matches(item("video-1", 8L, 11L), 8L))
        assertFalse(rollback.matches(item("video-1", 7L, 12L), 7L))
    }

    @Test
    fun repeatedPausedQualityChangesKeepTheOriginalRollbackUntilPlaybackAdvances() {
        val original = QualityPlaybackRollback(
            mediaItem = item("video-1", 7L, 11L), mediaId = "video-1", positionMs = 10_000L,
            wasPlaying = false, speed = 1.25f, playbackRequestId = 7L, queueRowId = 11L,
        )
        val pendingItem = item("video-1", 7L, 11L)

        assertSame(original, pendingQualityRollback(original, pendingItem, 7L, 10_000L, isPlaying = false))
        assertSame(original, pendingQualityRollback(original, pendingItem, 7L, 12_999L, isPlaying = true))
        assertNull(pendingQualityRollback(original, pendingItem, 7L, 13_000L, isPlaying = true))
        assertNull(pendingQualityRollback(original, item("video-2", 7L, 11L), 7L, 10_000L, isPlaying = false))
    }

    @Test
    fun qualitySwitch403RetriesWebThenIosAndStopsAfterTwoFallbacks() {
        val web = requireNotNull(qualitySwitchAlternateClientRetry(0, 720, 403))
        assertEquals(true, web.preferWebClient)
        assertEquals(false, web.preferIosClient)
        assertEquals(720, web.height)
        assertEquals(1, web.nextAttempt)

        val ios = requireNotNull(qualitySwitchAlternateClientRetry(web.nextAttempt, web.height, 403))
        assertEquals(false, ios.preferWebClient)
        assertEquals(true, ios.preferIosClient)
        assertEquals(2, ios.nextAttempt)

        assertNull(qualitySwitchAlternateClientRetry(ios.nextAttempt, ios.height, 403))
        assertNull(qualitySwitchAlternateClientRetry(0, 720, 404))
    }

    private fun item(id: String, requestId: Long, queueRowId: Long): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply {
            putLong(PLAYBACK_REQUEST_ID_EXTRA, requestId)
            putLong(PRELOADED_QUEUE_ROW_ID_EXTRA, queueRowId)
        }).build())
        .build()
}
