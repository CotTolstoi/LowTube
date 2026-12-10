package com.lowtube.android.e2e

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import com.lowtube.android.Channel as ChannelRoute
import com.lowtube.android.Library
import com.lowtube.android.Main
import com.lowtube.android.Player as PlayerRoute
import com.lowtube.android.data.DoubleTapSeekOptions
import com.lowtube.android.data.DownloadRepository
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.PlaybackSubtitlePreferences
import com.lowtube.android.data.SearchFilterParams
import com.lowtube.android.data.SettingsTransferRepository
import com.lowtube.android.model.ChannelBrowsePage
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.DownloadRecord
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.channelTabUrl
import com.lowtube.android.pushChannelRoute
import com.lowtube.android.pushPlayerRoute
import com.lowtube.android.pushTopLevelRoute
import com.lowtube.android.resolveMiniPlayerActiveVideo
import com.lowtube.android.resolveMiniPlayerDockMode
import com.lowtube.android.ui.channel.ChannelViewModel
import com.lowtube.android.ui.downloads.filterDownloadRecords
import com.lowtube.android.ui.main.ForYouMixer
import com.lowtube.android.ui.main.SearchViewModel
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import com.lowtube.android.ui.main.filterSubscriptionsFeed
import com.lowtube.android.ui.main.resolveVideoCardAction
import com.lowtube.android.ui.playback.MiniPlayerSwipeAction
import com.lowtube.android.ui.playback.MiniPlayerSwipePolicy
import com.lowtube.android.ui.playback.PlaybackSeekPolicy
import com.lowtube.android.ui.playback.ShortsContinuationState
import com.lowtube.android.ui.playback.ShortsPlaybackPolicy
import com.lowtube.android.ui.playback.WatchHudPolicy
import com.lowtube.android.ui.playback.YoutubeChapterParser
import com.lowtube.android.ui.theme.DarkColorScheme
import com.lowtube.android.ui.theme.LightColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Tier 3 pairwise E2E combinations across M2-M4 features (#3-#16).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class E2eM24PairTest {
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun t3_p22_filterAndChannelTab() = runTest {
        val sp = SearchFilterParams.encode(searchFilter = "shorts", uploadDate = "week", sortBy = "view_count")
        assertNotNull(sp)
        val stack = mutableListOf<NavKey>(Main)
        val target = channelTabUrl("https://m.youtube.com/@creator", ChannelTabKind.SHORTS)!!
        pushChannelRoute(stack, target)
        assertEquals(ChannelRoute("https://www.youtube.com/@creator/shorts"), stack.last())

        val vm = ChannelViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun loadChannelTab(
                    input: String,
                    tab: ChannelTabKind?,
                    tabEndpoint: ChannelTabEndpoint?,
                    continuation: String?,
                    language: String,
                ): ChannelBrowsePage = ChannelBrowsePage(
                    channelId = "UC1234567890123456789012",
                    canonicalUrl = "https://www.youtube.com/@creator",
                    header = ChannelHeader("UC1234567890123456789012", "Creator"),
                    activeTab = tab ?: ChannelTabKind.SHORTS,
                    tabs = emptyList(),
                    items = listOf(VideoItem("sh1", "Short", kind = "shorts", url = "https://www.youtube.com/shorts/sh1")),
                )
            },
        )
        vm.loadChannel(target, "en")
        assertEquals(ChannelTabKind.SHORTS, vm.state.value.activeTab)
        assertEquals(listOf("sh1"), vm.state.value.currentTabState.items.map { it.id })
    }

    @Test
    fun t3_p23_seekStepAndHud() {
        val stepSec = DoubleTapSeekOptions.normalize(15)
        val forward = PlaybackSeekPolicy.target(currentPositionMs = 10_000L, durationMs = 45_000L, offsetMs = stepSec * 1_000L)
        assertEquals(25_000L, forward)
        assertEquals("0:25", WatchHudPolicy.formatDurationMs(forward!!))
        assertTrue(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = false, isSeeking = false))
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = false, isSeeking = true))
    }

    @Test
    fun t3_p24_subPrefsAndCaptions() {
        val snap = SettingsTransferRepository.Snapshot(
            language = "uk",
            darkTheme = false,
            discoveryTopic = "tech",
            discoveryLanguage = "uk",
            maxHeight = 720,
            h264Only = true,
            fps30Only = true,
            audioOnly = false,
            autoEnableSubtitles = true,
            preferredSubtitleLanguage = "de",
            doubleTapSeekSeconds = 30,
            pauseWatchHistory = true,
        )
        val roundTripped = SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), snap)
        val subPrefs = PlaybackSubtitlePreferences.fromStoredValues(roundTripped.autoEnableSubtitles, roundTripped.preferredSubtitleLanguage)
        assertTrue(subPrefs.autoEnable)
        assertEquals(listOf("de", "uk", "en"), subPrefs.resolvedPreferredLanguages(appLanguage = roundTripped.language, systemLanguage = "en"))
    }

    @Test
    fun t3_p25_shortsPolicyAndSwipe() {
        val s1 = VideoItem("s1", "S1", kind = "shorts", url = "https://www.youtube.com/shorts/s1")
        val state = ShortsContinuationState().startSession(s1, listOf(s1), null)
        assertTrue(ShortsPlaybackPolicy.isImmersiveShorts(s1.kind, hasLocalAudio = false, audioOnly = false))
        assertFalse(ShortsPlaybackPolicy.shouldAdvanceQueueOnEnded(false, immersiveShorts = true, autoNext = true, endedHandled = false))
        assertEquals(MiniPlayerSwipeAction.EXPAND, MiniPlayerSwipePolicy.resolveGestureRelease(2, 0f, -72f, 96f, 48f, false))
        assertEquals(0, state.currentIndex)
    }

    @Test
    fun t3_p26_ownerParseAndTheme() {
        val parser = InnerTubeSearchRepository(context = null)
        val json = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[{"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"title":{"runs":[{"text":"ThemeOwner","navigationEndpoint":{"browseEndpoint":{"browseId":"UC1234567890123456789012"}}}]},"subscriberCountText":{"simpleText":"800K"}}}}}]}}}}}"""
        val owner = parser.parseSearchPage(JSONObject(json), includeSecondaryContents = false).channelHeader!!
        assertEquals("ThemeOwner", owner.title)
        assertNotEquals(LightColorScheme.surface, DarkColorScheme.surface)
        assertEquals(Color(0xFF0F0F0F), LightColorScheme.onSurface)
    }

    @Test
    fun t3_p27_themeAndVectors() {
        val resDir = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("android/app/src/main/res"),
        ).first { File(it, "values/strings.xml").isFile }
        val icons = File(resDir, "drawable").listFiles { _, name ->
            name.startsWith("ic_") && name.endsWith(".xml")
        }.orEmpty()
        assertTrue(icons.size >= 24)
        assertEquals(Color(0xFFCC0000), LightColorScheme.primary)
        assertEquals(Color(0xFF0F0F0F), DarkColorScheme.onPrimary)
    }

    @Test
    fun t3_p28_miniHostAndRoute() {
        val video = VideoItem("mh000000001", "Host Pair", url = "https://www.youtube.com/watch?v=mh000000001")
        val stack = mutableListOf<NavKey>(Main)
        pushPlayerRoute(stack)
        assertNull(resolveMiniPlayerActiveVideo(video, stack.last(), inPictureInPictureMode = false))
        pushTopLevelRoute(stack, Library)
        val active = resolveMiniPlayerActiveVideo(video, stack.last(), inPictureInPictureMode = false)
        assertEquals(video, active)
        val dock = resolveMiniPlayerDockMode(hasActiveVideo = true, dockAboveMainBottomBar = false, mainBottomBarHeight = 0.dp)
        assertTrue(dock.dockedAtBottom)
    }

    @Test
    fun t3_p29_homeRefreshAndSubs() = runTest {
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ): SearchPage = SearchPage(
                listOf(VideoItem("hm000000001", "Home Item", channelId = "UC0000000000000000000001", url = "https://www.youtube.com/watch?v=hm000000001")),
                null,
            )
        }
        val vm = SearchViewModel(repo)
        vm.loadHome("en", "tech", "en", force = true)
        val short = VideoItem("sh000000001", "Sub Short", channelId = "UC0000000000000000000002", kind = "shorts", url = "https://www.youtube.com/shorts/sh000000001")
        val blended = ForYouMixer.blend(vm.state.value.items, listOf(short), limit = 5)
        val subsShorts = filterSubscriptionsFeed(blended, "", "Music", "shorts", mapOf("UC0000000000000000000002" to "Music"))
        assertEquals(listOf("sh000000001"), subsShorts.map { it.id })
        var shortsHit = false
        resolveVideoCardAction(subsShorts.single(), onClick = {}, onPlayShorts = { shortsHit = true })?.invoke()
        assertTrue(shortsHit)
    }

    @Test
    fun t3_p30_dlFilterAndSeekStep() {
        val v = VideoItem("dQw4w9WgXcQ", "DL Seek", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        val decoded = DownloadRepository.decodeDownloadVideo(DownloadRepository.encodeDownloadVideo(v))!!
        val rec = DownloadRecord(10L, decoded.title, DownloadStatus.SUCCESSFUL, "0", 100L, 100L, "u", "video/mp4", VideoThumbnailPolicy.resolve(decoded))
        assertEquals(listOf(10L), filterDownloadRecords(listOf(rec), "completed", "video").map { it.id })
        val step = DoubleTapSeekOptions.normalize(30)
        assertEquals(30_000L, PlaybackSeekPolicy.target(0L, 60_000L, step * 1_000L))
    }

    @Test
    fun t3_p31_watchHudAndSheet() {
        val chapters = YoutubeChapterParser.parse("0:00 Start\n0:12 Middle\n0:24 End")
        assertEquals(3, chapters.size)
        val target = chapters[1].positionMs
        assertEquals("0:12", WatchHudPolicy.formatDurationMs(target))
        assertTrue(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = false))
    }
}
