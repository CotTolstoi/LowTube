package com.lowtube.android.ui.channel

import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.model.ChannelAboutInfo
import com.lowtube.android.model.ChannelBrowsePage
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelHomeSection
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.VideoItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelVmTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun loadsHeaderAndHomeTab() = runTest {
        val header = ChannelHeader("UC1234567890123456789012", "Demo Channel", subscriberCountText = "50K")
        val video = VideoItem("vid00000001", "Home Pick", url = "https://www.youtube.com/watch?v=vid00000001")
        val repo = fakeChannelRepo { _, tab, _, _ ->
            ChannelBrowsePage(
                channelId = header.channelId,
                canonicalUrl = "https://www.youtube.com/channel/${header.channelId}",
                header = header,
                activeTab = tab ?: ChannelTabKind.HOME,
                tabs = listOf(ChannelTabEndpoint(ChannelTabKind.HOME, selected = true)),
                items = listOf(video),
                homeSections = listOf(ChannelHomeSection("Featured", items = listOf(video), targetTab = ChannelTabKind.VIDEOS)),
            )
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/channel/${header.channelId}", "en")

        val state = vm.state.value
        assertEquals(header.title, state.header?.title)
        assertEquals(ChannelTabKind.HOME, state.activeTab)
        assertTrue(state.currentTabState.loaded)
        assertEquals(1, state.currentTabState.homeSections.size)
        assertEquals("vid00000001", state.currentTabState.items.single().id)
    }

    @Test
    fun switchesTabsAndCaches() = runTest {
        var calls = 0
        val repo = fakeChannelRepo { _, tab, _, _ ->
            calls++
            val resolved = tab ?: ChannelTabKind.HOME
            val items = when (resolved) {
                ChannelTabKind.VIDEOS -> listOf(VideoItem("v1000000001", "Tab Video", url = "https://www.youtube.com/watch?v=v1000000001"))
                else -> emptyList()
            }
            val about = if (resolved == ChannelTabKind.ABOUT) ChannelAboutInfo(description = "Full bio") else null
            ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/@demo",
                header = ChannelHeader("UC1234567890123456789012", "Demo"),
                activeTab = resolved,
                tabs = emptyList(),
                items = items,
                about = about,
            )
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@demo", "en")
        assertEquals(1, calls)

        vm.selectTab(ChannelTabKind.VIDEOS, "en")
        assertEquals(2, calls)
        assertEquals("v1000000001", vm.state.value.currentTabState.items.single().id)

        vm.selectTab(ChannelTabKind.ABOUT, "en")
        assertEquals(3, calls)
        assertEquals("Full bio", vm.state.value.currentTabState.about?.description)

        vm.selectTab(ChannelTabKind.VIDEOS, "en")
        assertEquals(3, calls)
        assertEquals(ChannelTabKind.VIDEOS, vm.state.value.activeTab)
    }

    @Test
    fun loadsMoreWithLoopGuard() = runTest {
        val repo = fakeChannelRepo { _, tab, _, cont ->
            val resolved = tab ?: ChannelTabKind.VIDEOS
            when (cont) {
                null -> ChannelBrowsePage(
                    channelId = "UC1234567890123456789012",
                    canonicalUrl = "https://www.youtube.com/@demo",
                    header = ChannelHeader("UC1234567890123456789012", "Demo"),
                    activeTab = resolved,
                    tabs = emptyList(),
                    items = listOf(VideoItem("v1000000001", "Page 1", url = "https://www.youtube.com/watch?v=v1000000001")),
                    continuation = "tok-2",
                )
                "tok-2" -> ChannelBrowsePage(
                    channelId = "UC1234567890123456789012",
                    canonicalUrl = "https://www.youtube.com/@demo",
                    header = null,
                    activeTab = resolved,
                    tabs = emptyList(),
                    items = listOf(VideoItem("v1000000002", "Page 2", url = "https://www.youtube.com/watch?v=v1000000002")),
                    continuation = "tok-2",
                )
                else -> error("Unexpected token $cont")
            }
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@demo/videos", "en", pageSize = 10)
        vm.loadMore("en", pageSize = 10, paginationStoppedMessage = "Stopped")

        val tabState = vm.state.value.currentTabState
        assertEquals(listOf("v1000000001", "v1000000002"), tabState.items.map { it.id })
        assertNull(tabState.continuation)
        assertTrue(tabState.paginationStopped)
        assertEquals("Stopped", tabState.error)
    }

    @Test
    fun rejectsInvalidUrl() = runTest {
        var calls = 0
        val repo = fakeChannelRepo { _, _, _, _ ->
            calls++
            error("Should not be invoked")
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://evil.example.com/@bad", "en", requestFailedMessage = "Invalid channel")
        assertEquals(0, calls)
        assertEquals("Invalid channel", vm.state.value.currentTabState.error)
    }

    @Test
    fun retriesFailedTab() = runTest {
        var attempt = 0
        val repo = fakeChannelRepo { _, tab, _, _ ->
            attempt++
            if (attempt == 1) throw IOException("Temporary failure")
            ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/@retry",
                header = ChannelHeader("UC1234567890123456789012", "Recovered"),
                activeTab = tab ?: ChannelTabKind.HOME,
                tabs = emptyList(),
                items = listOf(VideoItem("v1000000009", "Recovered Vid", url = "https://www.youtube.com/watch?v=v1000000009")),
            )
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@retry", "en")
        assertNotNull(vm.state.value.currentTabState.error)

        vm.retryTab("en")
        assertNull(vm.state.value.currentTabState.error)
        assertEquals("Recovered", vm.state.value.header?.title)
        assertEquals("v1000000009", vm.state.value.currentTabState.items.single().id)
    }

    @Test
    fun fetchTabRecoversAfterSwitch() = runTest {
        val homeGate = CompletableDeferred<ChannelBrowsePage>()
        var homeAttempts = 0
        val repo = fakeChannelRepo { _, tab, _, _ ->
            when (tab ?: ChannelTabKind.HOME) {
                ChannelTabKind.HOME -> {
                    homeAttempts++
                    if (homeAttempts == 1) homeGate.await()
                    else ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = ChannelTabKind.HOME,
                        tabs = emptyList(),
                        items = listOf(VideoItem("vidHome0001", "Home Recovered", url = "https://www.youtube.com/watch?v=vidHome0001")),
                    )
                }
                ChannelTabKind.VIDEOS -> ChannelBrowsePage(
                    channelId = "UC1234567890123456789012",
                    canonicalUrl = "https://www.youtube.com/@demo",
                    header = ChannelHeader("UC1234567890123456789012", "Demo"),
                    activeTab = ChannelTabKind.VIDEOS,
                    tabs = emptyList(),
                    items = listOf(VideoItem("vidTab00001", "Tab Video", url = "https://www.youtube.com/watch?v=vidTab00001")),
                )
                else -> error("Unexpected tab $tab")
            }
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@demo", "en")
        assertTrue(vm.state.value.tabStates[ChannelTabKind.HOME]?.loading == true)

        vm.selectTab(ChannelTabKind.VIDEOS, "en")
        val cancelledHome = vm.state.value.tabStates[ChannelTabKind.HOME]
        assertNotNull(cancelledHome)
        assertFalse(cancelledHome!!.loading)
        assertFalse(cancelledHome.loaded)
        assertTrue(vm.state.value.tabStates[ChannelTabKind.VIDEOS]?.loaded == true)

        vm.selectTab(ChannelTabKind.HOME, "en")
        assertEquals(2, homeAttempts)
        val recoveredHome = vm.state.value.tabStates[ChannelTabKind.HOME]
        assertTrue(recoveredHome?.loaded == true)
        assertFalse(recoveredHome?.loading ?: true)
        assertEquals("vidHome0001", recoveredHome?.items?.single()?.id)
    }

    @Test
    fun loadMoreRecoversAfterSwitch() = runTest {
        val page2Gate = CompletableDeferred<ChannelBrowsePage>()
        var page2Attempts = 0
        val repo = fakeChannelRepo { _, tab, _, cont ->
            when (tab ?: ChannelTabKind.VIDEOS) {
                ChannelTabKind.VIDEOS -> when (cont) {
                    null -> ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = ChannelTabKind.VIDEOS,
                        tabs = emptyList(),
                        items = listOf(VideoItem("v1000000001", "Page 1", url = "https://www.youtube.com/watch?v=v1000000001")),
                        continuation = "tok-2",
                    )
                    "tok-2" -> {
                        page2Attempts++
                        if (page2Attempts == 1) page2Gate.await()
                        else ChannelBrowsePage(
                            channelId = "UC1234567890123456789012",
                            canonicalUrl = "https://www.youtube.com/@demo",
                            header = null,
                            activeTab = ChannelTabKind.VIDEOS,
                            tabs = emptyList(),
                            items = listOf(VideoItem("v1000000002", "Page 2", url = "https://www.youtube.com/watch?v=v1000000002")),
                        )
                    }
                    else -> error("Unexpected token $cont")
                }
                ChannelTabKind.ABOUT -> ChannelBrowsePage(
                    channelId = "UC1234567890123456789012",
                    canonicalUrl = "https://www.youtube.com/@demo",
                    header = null,
                    activeTab = ChannelTabKind.ABOUT,
                    tabs = emptyList(),
                    items = emptyList(),
                    about = ChannelAboutInfo(description = "About info"),
                )
                else -> error("Unexpected tab $tab")
            }
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@demo/videos", "en", pageSize = 10)
        vm.loadMore("en", pageSize = 10)
        assertTrue(vm.state.value.tabStates[ChannelTabKind.VIDEOS]?.loadingMore == true)

        vm.selectTab(ChannelTabKind.ABOUT, "en")
        val pausedVideos = vm.state.value.tabStates[ChannelTabKind.VIDEOS]
        assertNotNull(pausedVideos)
        assertFalse(pausedVideos!!.loadingMore)
        assertEquals(listOf("v1000000001"), pausedVideos.items.map { it.id })
        assertEquals("tok-2", pausedVideos.continuation)

        vm.selectTab(ChannelTabKind.VIDEOS, "en")
        vm.loadMore("en", pageSize = 10)
        assertEquals(2, page2Attempts)
        val resumedVideos = vm.state.value.tabStates[ChannelTabKind.VIDEOS]
        assertFalse(resumedVideos?.loadingMore ?: true)
        assertEquals(listOf("v1000000001", "v1000000002"), resumedVideos?.items?.map { it.id })
    }

    @Test
    fun loadChannelKeepsActiveTab() = runTest {
        var calls = 0
        val repo = fakeChannelRepo { _, tab, _, _ ->
            calls++
            val resolved = tab ?: ChannelTabKind.HOME
            ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/@demo",
                header = ChannelHeader("UC1234567890123456789012", "Demo"),
                activeTab = resolved,
                tabs = emptyList(),
                items = listOf(VideoItem("vid_${resolved.name}", resolved.name, url = "https://www.youtube.com/watch?v=vid00000001")),
            )
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@demo", "en")
        vm.selectTab(ChannelTabKind.VIDEOS, "en")
        assertEquals(ChannelTabKind.VIDEOS, vm.state.value.activeTab)
        assertEquals(2, calls)

        vm.loadChannel("https://www.youtube.com/@demo", "en")
        assertEquals(ChannelTabKind.VIDEOS, vm.state.value.activeTab)
        assertEquals(2, calls)
    }

    private fun fakeChannelRepo(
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
