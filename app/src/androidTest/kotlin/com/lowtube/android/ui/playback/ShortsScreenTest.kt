package com.lowtube.android.ui.playback

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.lowtube.android.R
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShortsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun overlayActionsAndVerticalPagerWork() {
        val ctx = compose.activity
        val s1 = VideoItem(
            id = "short000001",
            title = "First Short",
            channel = "Shorts Creator",
            channelId = "UC1234567890123456789012",
            kind = "shorts",
            url = "https://www.youtube.com/shorts/short000001",
        )
        val s2 = VideoItem(
            id = "short000002",
            title = "Second Short",
            channel = "Shorts Creator",
            channelId = "UC1234567890123456789012",
            kind = "shorts",
            url = "https://www.youtube.com/shorts/short000002",
        )
        var selectedIndex by mutableIntStateOf(0)
        var commentsOpened = false
        var saved = false
        var browsedUrl = ""
        var ratedAction = ""
        var prefetched = false

        compose.setContent {
            LowTubeTheme {
                ShortsScreen(
                    watchedVideo = if (selectedIndex == 0) s1 else s2,
                    playbackRequestId = 1L + selectedIndex,
                    controller = null,
                    isPlaying = false,
                    loading = false,
                    message = null,
                    shortsSession = listOf(s1, s2),
                    shortsSessionIndex = selectedIndex,
                    canNavigateForward = true,
                    isLoadingMore = false,
                    onSelectShortsIndex = { selectedIndex = it },
                    onNavigateShorts = {},
                    onPrefetchMoreShorts = { prefetched = true },
                    onSaveWatchProgress = {},
                    isFollowing = false,
                    onToggleFollow = {},
                    onBrowseChannel = { browsedUrl = it },
                    browserRatingAvailable = false,
                    ratingBusy = false,
                    activeRating = null,
                    onRateVideo = { ratedAction = it },
                    onOpenComments = { commentsOpened = true },
                    commentsCountText = "42",
                    onSaveLocalWatchLater = { saved = true },
                    watchLaterBusy = false,
                    onSaveBrowserWatchLater = {},
                    onShare = {},
                    onBack = {},
                )
            }
        }

        compose.onNodeWithText("Shorts Creator").performClick()
        assertEquals("https://www.youtube.com/channel/UC1234567890123456789012", browsedUrl)
        compose.onNodeWithText(ctx.getString(R.string.youtube_like)).performClick()
        assertEquals("LIKE", ratedAction)
        compose.onNodeWithText("42").performClick()
        assertTrue(commentsOpened)
        compose.onNodeWithText(ctx.getString(R.string.shorts_save)).performClick()
        assertTrue(saved)
        assertTrue("Prefetch should trigger when near end of session", prefetched)

        compose.onNodeWithTag(SHORTS_PAGER_TEST_TAG).performTouchInput { swipeUp() }
        compose.runOnIdle { assertEquals(1, selectedIndex) }
    }
}
