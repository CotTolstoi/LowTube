package com.lowtube.android.ui.channel

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lowtube.android.R
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.e2e.E2eUiHarness
import com.lowtube.android.model.ChannelAboutInfo
import com.lowtube.android.model.ChannelBrowsePage
import com.lowtube.android.model.ChannelExternalLink
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelHomeSection
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.main.CHANNEL_HEADER_TEST_TAG
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class ChannelScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showsHeaderAndAllTabs() {
        val ctx = compose.activity
        val header = ChannelHeader("UC1234567890123456789012", "Compose Channel", subscriberCountText = "120K")
        val homeVid = VideoItem("vid00000001", "Home Showcase", channel = header.title, channelId = header.channelId, url = "https://www.youtube.com/watch?v=vid00000001")
        val vm = ChannelViewModel(
            fakeRepo { _, tab, _, _ ->
                ChannelBrowsePage(
                    channelId = header.channelId,
                    canonicalUrl = "https://www.youtube.com/channel/${header.channelId}",
                    header = header,
                    activeTab = tab ?: ChannelTabKind.HOME,
                    tabs = emptyList(),
                    items = listOf(homeVid),
                    homeSections = listOf(ChannelHomeSection("Featured", items = listOf(homeVid), targetTab = ChannelTabKind.VIDEOS)),
                )
            },
        )
        var backCalled = false
        compose.setContent {
            LowTubeTheme {
                ChannelScreen(
                    channelUrl = "https://www.youtube.com/channel/${header.channelId}",
                    onBack = { backCalled = true },
                    viewModel = vm,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(CHANNEL_HEADER_TEST_TAG).assertIsDisplayed()
        listOf(
            R.string.home,
            R.string.filter_videos,
            R.string.filter_shorts,
            R.string.filter_live,
            R.string.filter_playlists,
            R.string.channel_tab_about,
        ).forEach { labelRes ->
            compose.onNodeWithText(ctx.getString(labelRes)).assertExists()
        }
        E2eUiHarness.assertNoEqualizerUi(compose)
        compose.onNodeWithContentDescription(ctx.getString(R.string.back)).performClick()
        assertTrue(backCalled)
    }

    @Test
    fun switchesTabsAndAbout() {
        val ctx = compose.activity
        val longBio = "Untruncated channel story " + "Z".repeat(650)
        val shortItem = VideoItem("sht00000001", "Channel Short", kind = "shorts", url = "https://www.youtube.com/shorts/sht00000001")
        var playedShorts = false
        val vm = ChannelViewModel(
            fakeRepo { _, tab, _, _ ->
                when (tab ?: ChannelTabKind.HOME) {
                    ChannelTabKind.SHORTS -> ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = ChannelTabKind.SHORTS,
                        tabs = emptyList(),
                        items = listOf(shortItem),
                    )
                    ChannelTabKind.ABOUT -> ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = ChannelTabKind.ABOUT,
                        tabs = emptyList(),
                        items = emptyList(),
                        about = ChannelAboutInfo(
                            description = longBio,
                            country = "Ukraine",
                            links = listOf(ChannelExternalLink("Docs", "https://example.org/docs")),
                        ),
                    )
                    else -> ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = tab ?: ChannelTabKind.HOME,
                        tabs = emptyList(),
                        items = emptyList(),
                    )
                }
            },
        )
        compose.setContent {
            LowTubeTheme {
                ChannelScreen(
                    channelUrl = "https://www.youtube.com/@demo",
                    onPlayShorts = { _, _, _, _, _, _, _ -> playedShorts = true },
                    viewModel = vm,
                )
            }
        }
        compose.onNodeWithText(ctx.getString(R.string.filter_shorts)).performClick()
        compose.onNodeWithText("Channel Short").performScrollTo().performClick()
        assertTrue(playedShorts)

        compose.onNodeWithText(ctx.getString(R.string.channel_tab_about)).performScrollTo().performClick()
        compose.onNodeWithText(longBio).assertExists()
        compose.onNodeWithText("Docs").assertExists()
    }

    @Test
    fun showsErrorAndRetries() {
        val ctx = compose.activity
        var attempts = 0
        val vm = ChannelViewModel(
            fakeRepo { _, tab, _, _ ->
                attempts++
                if (attempts == 1) throw IOException("Network failure")
                ChannelBrowsePage(
                    channelId = "UC1234567890123456789012",
                    canonicalUrl = "https://www.youtube.com/@retry",
                    header = ChannelHeader("UC1234567890123456789012", "Retry Channel"),
                    activeTab = tab ?: ChannelTabKind.HOME,
                    tabs = emptyList(),
                    items = emptyList(),
                )
            },
        )
        compose.setContent {
            LowTubeTheme {
                ChannelScreen(channelUrl = "https://www.youtube.com/@retry", viewModel = vm)
            }
        }
        compose.onNodeWithText(ctx.getString(R.string.retry)).assertIsDisplayed().performClick()
        compose.onNodeWithText(ctx.getString(R.string.channel_tab_empty)).assertExists()
    }

    private fun fakeRepo(
        loader: suspend (String, ChannelTabKind?, ChannelTabEndpoint?, String?) -> ChannelBrowsePage,
    ): InnerTubeSearchRepository = object : InnerTubeSearchRepository(context = null) {
        override suspend fun loadChannelTab(
            input: String,
            tab: ChannelTabKind?,
            tabEndpoint: ChannelTabEndpoint?,
            continuation: String?,
            language: String,
        ): ChannelBrowsePage = loader(input, tab, tabEndpoint, continuation)
    }
}
