package com.lowtube.android.ui.playback

import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MiniPlayerBarTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun fixtureVideo() = VideoItem(
        id = "mini-player-fixture",
        title = "Mini player fixture",
        channel = "Fixture channel",
        url = "https://www.youtube.com/watch?v=mini-player-fixture",
    )

    @Test
    fun currentVideoChannelAndControlsAreVisible() {
        var reopenCount = 0
        var dismissCount = 0
        val video = fixtureVideo()

        composeTestRule.setContent {
            LowTubeTheme {
                MiniPlayerBar(
                    video = video,
                    onOpenPlayer = { reopenCount++ },
                    onDismissPlayer = { dismissCount++ },
                )
            }
        }

        composeTestRule.onNodeWithText(video.title).assertExists().performClick()
        composeTestRule.onNodeWithText(video.channel).assertExists()
        composeTestRule.onNodeWithTag(MINI_PLAYER_PLAY_PAUSE_TEST_TAG).assertExists()
        composeTestRule.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertExists().performClick()
        assertEquals(1, reopenCount)
        assertEquals(1, dismissCount)
    }

    @Test
    fun swipeGesturesExpandAndDismiss() {
        var reopenCount = 0
        var dismissCount = 0
        val video = fixtureVideo()

        composeTestRule.setContent {
            LowTubeTheme {
                MiniPlayerBar(
                    video = video,
                    onOpenPlayer = { reopenCount++ },
                    onDismissPlayer = { dismissCount++ },
                    modifier = Modifier.testTag("mini-bar"),
                )
            }
        }

        composeTestRule.onNodeWithTag("mini-bar").performTouchInput { swipeUp() }
        composeTestRule.runOnIdle { assertTrue("Swipe up should expand", reopenCount >= 1) }

        composeTestRule.onNodeWithTag("mini-bar").performTouchInput { swipeDown() }
        composeTestRule.runOnIdle { assertTrue("Swipe down should dismiss", dismissCount >= 1) }

        val prevDismiss = dismissCount
        composeTestRule.onNodeWithTag("mini-bar").performTouchInput { swipeLeft() }
        composeTestRule.runOnIdle { assertTrue("Swipe left should dismiss", dismissCount > prevDismiss) }
    }
}
