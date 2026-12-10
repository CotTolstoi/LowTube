package com.lowtube.android.data

import com.lowtube.android.model.DownloadRecord
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.ui.playback.PlaybackSeekPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueDlRepoTest {
    @Test
    fun downloadRecordDefaultsThumbnailAndPreservesExplicitThumbnail() {
        val legacy = DownloadRecord(
            id = 1L,
            title = "Legacy",
            status = DownloadStatus.SUCCESSFUL,
            reason = "",
            downloadedBytes = 100L,
            totalBytes = 100L,
            localUri = "content://downloads/1",
            mimeType = "video/mp4",
        )
        assertEquals("", legacy.thumbnailUrl)

        val withThumb = legacy.copy(thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", withThumb.thumbnailUrl)
    }

    @Test
    fun playbackSeekPolicyHandlesConfiguredStepSizes() {
        assertEquals(5_000L, PlaybackSeekPolicy.target(10_000L, 60_000L, -5_000L))
        assertEquals(45_000L, PlaybackSeekPolicy.target(15_000L, 60_000L, 30_000L))
        assertEquals(60_000L, PlaybackSeekPolicy.target(50_000L, 60_000L, 30_000L))
        assertEquals(0L, PlaybackSeekPolicy.target(5_000L, 60_000L, -15_000L))
    }
}
