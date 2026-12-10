package com.lowtube.android.e2e

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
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
import com.lowtube.android.ui.playback.loadShortsContinuation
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
 * Tier 4 end-to-end real-world user scenarios across M2-M4 features (#3-#16).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class E2eM24ScenTest {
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
    fun t4_s11_filterChannelWatch() = runTest {
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun search(
                input: String,
                continuation: String?,
                language: String,
                searchFilter: String,
                uploadDate: String,
                duration: String,
                sortBy: String,
            ): SearchPage {
                assertNotNull(SearchFilterParams.encode(searchFilter, uploadDate, duration, sortBy))
                return SearchPage(
                    items = listOf(
                        VideoItem(
                            id = "dQw4w9WgXcQ",
                            title = "Watch Tutorial",
                            channel = "Edu Channel",
                            channelId = "UC1234567890123456789012",
                            description = "0:00 Intro\n0:15 Core\n0:30 Wrap",
                            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                        ),
                    ),
                    continuation = null,
                )
            }

            override suspend fun loadChannelTab(
                input: String,
                tab: ChannelTabKind?,
                tabEndpoint: ChannelTabEndpoint?,
                continuation: String?,
                language: String,
            ): ChannelBrowsePage = ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/channel/UC1234567890123456789012",
                header = ChannelHeader("UC1234567890123456789012", "Edu Channel"),
                activeTab = tab ?: ChannelTabKind.VIDEOS,
                tabs = emptyList(),
                items = emptyList(),
            )
        }

        val searchVm = SearchViewModel(repo)
        searchVm.search("kotlin", "en", searchFilter = "video", uploadDate = "today", duration = "medium", sortBy = "relevance")
        val video = searchVm.state.value.items.single()
        val chapters = YoutubeChapterParser.parse(video.description)
        assertEquals(3, chapters.size)

        val stack = mutableListOf<NavKey>(Main)
        pushPlayerRoute(stack)
        pushChannelRoute(stack, "https://m.youtube.com/channel/${video.channelId}/videos")
        assertEquals(ChannelRoute("https://www.youtube.com/channel/${video.channelId}/videos"), stack.last())

        val channelVm = ChannelViewModel(repo)
        channelVm.loadChannel((stack.last() as ChannelRoute).url, "en")
        assertEquals("Edu Channel", channelVm.state.value.header?.title)
    }

    @Test
    fun t4_s12_likedPauseSubTransfer() {
        val initial = SettingsTransferRepository.Snapshot(
            language = "uk",
            darkTheme = false,
            discoveryTopic = "science",
            discoveryLanguage = "uk",
            maxHeight = 720,
            h264Only = true,
            fps30Only = true,
            audioOnly = false,
            autoEnableSubtitles = true,
            preferredSubtitleLanguage = "uk",
            doubleTapSeekSeconds = 15,
            pauseWatchHistory = true,
        )
        val payload = SettingsTransferRepository.encode(initial)
        assertFalse(payload.lowercase().contains("equalizer"))

        val fallback = initial.copy(
            language = "en",
            autoEnableSubtitles = false,
            preferredSubtitleLanguage = "auto",
            doubleTapSeekSeconds = 10,
            pauseWatchHistory = false,
        )
        val restored = SettingsTransferRepository.decode(payload, fallback)
        assertTrue(restored.pauseWatchHistory)
        assertEquals(15, DoubleTapSeekOptions.normalize(restored.doubleTapSeekSeconds))
        val subPrefs = PlaybackSubtitlePreferences.fromStoredValues(restored.autoEnableSubtitles, restored.preferredSubtitleLanguage)
        assertEquals(listOf("uk", "en"), subPrefs.resolvedPreferredLanguages("uk", "en"))

        val seekTarget = PlaybackSeekPolicy.target(5_000L, 40_000L, restored.doubleTapSeekSeconds * 1_000L)
        assertEquals(20_000L, seekTarget)
    }

    @Test
    fun t4_s13_shortsBingeMiniSwipe() = runTest {
        val s1 = VideoItem("s01", "Short 1", kind = "shorts", url = "https://www.youtube.com/shorts/s01")
        val s2 = VideoItem("s02", "Short 2", kind = "shorts", url = "https://www.youtube.com/shorts/s02")
        val s3 = VideoItem("s03", "Short 3", kind = "shorts", url = "https://www.youtube.com/shorts/s03")

        val stack = mutableListOf<NavKey>(Main)
        pushPlayerRoute(stack)
        assertEquals(Player.REPEAT_MODE_ONE, ShortsPlaybackPolicy.repeatMode(immersiveShorts = true))

        var state = ShortsContinuationState().startSession(s1, listOf(s1, s2), "tok-page-2")
        assertTrue(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(1, state.items.size, state.hasMoreShorts, state.isLoadingMore))
        val (loading, shouldLaunch) = state.requestContinuation(advanceToFirstNew = true)
        assertTrue(shouldLaunch)
        val result = loadShortsContinuation(loading.items, loading.continuation) {
            SearchPage(listOf(s3), null)
        }
        val (loaded, nextIdx) = loading.onContinuationLoaded(loading.generation, result)
        state = loaded
        assertEquals(2, nextIdx)
        assertEquals(listOf("s01", "s02", "s03"), state.items.map { it.id })

        // Return to Main (MiniPlayer active) and dismiss via swipe
        stack.removeLastOrNull()
        assertEquals(Main, stack.last())
        assertEquals(MiniPlayerSwipeAction.DISMISS, MiniPlayerSwipePolicy.resolveGestureRelease(1, -140f, 0f, 96f, 48f, false))
    }

    @Test
    fun t4_s14_themeIconsMiniHost() {
        val resDir = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("android/app/src/main/res"),
        ).first { File(it, "values/strings.xml").isFile }
        assertTrue(File(resDir, "drawable/ic_play_arrow.xml").isFile)
        assertTrue(File(resDir, "drawable/ic_close.xml").isFile)
        assertNotEquals(LightColorScheme.background, DarkColorScheme.background)
        assertEquals(Color(0xFF0F0F0F), LightColorScheme.onBackground)

        val video = VideoItem("s14vid00001", "Shell Flow", url = "https://www.youtube.com/watch?v=s14vid00001")
        val stack = mutableListOf<NavKey>(Main)
        pushPlayerRoute(stack)
        assertNull(resolveMiniPlayerActiveVideo(video, stack.last(), inPictureInPictureMode = false))
        pushTopLevelRoute(stack, Library)
        assertEquals(video, resolveMiniPlayerActiveVideo(video, stack.last(), inPictureInPictureMode = false))
        val dock = resolveMiniPlayerDockMode(hasActiveVideo = true, dockAboveMainBottomBar = false, mainBottomBarHeight = 0.dp)
        assertTrue(dock.dockedAtBottom)
    }

    @Test
    fun t4_s15_homeSubsQueueDl() = runTest {
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(
                language: String,
                topic: String,
                discoveryLanguage: String,
                continuation: String?,
            ): SearchPage = SearchPage(
                listOf(VideoItem("dQw4w9WgXcQ", "Home Feed", channelId = "UC0000000000000000000001", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")),
                null,
            )
        }
        val searchVm = SearchViewModel(repo)
        searchVm.loadHome("en", "tech", "en", force = true)
        val subShort = VideoItem("M7lc1UVf-VE", "Sub Short", channelId = "UC0000000000000000000002", kind = "shorts", url = "https://www.youtube.com/shorts/M7lc1UVf-VE")
        val mixed = ForYouMixer.blend(searchVm.state.value.items, listOf(subShort), limit = 10)
        val filtered = filterSubscriptionsFeed(mixed, "", "Tech", "shorts", mapOf("UC0000000000000000000002" to "Tech"))
        assertEquals(listOf("M7lc1UVf-VE"), filtered.map { it.id })

        var playedShorts = false
        resolveVideoCardAction(filtered.single(), onClick = {}, onPlayShorts = { playedShorts = true })?.invoke()
        assertTrue(playedShorts)

        val decoded = DownloadRepository.decodeDownloadVideo(DownloadRepository.encodeDownloadVideo(searchVm.state.value.items.single()))!!
        val dl = DownloadRecord(1L, decoded.title, DownloadStatus.SUCCESSFUL, "0", 100L, 100L, "u", "video/mp4", VideoThumbnailPolicy.resolve(decoded))
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", dl.thumbnailUrl)
        assertEquals(listOf(1L), filterDownloadRecords(listOf(dl), "completed", "video").map { it.id })
    }

    @Test
    fun t4_s16_watchHudSheetsNav() {
        val parser = InnerTubeSearchRepository(context = null)
        val watchJson = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[{"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"title":{"runs":[{"text":"Watch Creator","navigationEndpoint":{"browseEndpoint":{"browseId":"UC1234567890123456789012"}}}]},"subscriberCountText":{"simpleText":"500K"}}}}}]}}}}}"""
        val owner = parser.parseSearchPage(JSONObject(watchJson), includeSecondaryContents = false).channelHeader!!
        assertEquals("UC1234567890123456789012", owner.channelId)

        val chapters = YoutubeChapterParser.parse("0:00 Intro\n0:15 Deep\n0:30 End")
        assertEquals(15_000L, chapters[1].positionMs)
        assertEquals("0:15", WatchHudPolicy.formatDurationMs(chapters[1].positionMs))
        assertEquals(25_000L, PlaybackSeekPolicy.target(chapters[1].positionMs, 45_000L, DoubleTapSeekOptions.normalize(10) * 1_000L))

        val stack = mutableListOf<NavKey>(Main)
        pushPlayerRoute(stack)
        pushChannelRoute(stack, "https://www.youtube.com/channel/${owner.channelId}")
        assertEquals(ChannelRoute("https://www.youtube.com/channel/${owner.channelId}"), stack.last())
    }
}
