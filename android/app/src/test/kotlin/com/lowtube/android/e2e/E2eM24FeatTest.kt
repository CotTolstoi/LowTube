package com.lowtube.android.e2e

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.navigation3.runtime.NavKey
import com.lowtube.android.Channel as ChannelRoute
import com.lowtube.android.DecoderBenchmark
import com.lowtube.android.Downloads
import com.lowtube.android.Library
import com.lowtube.android.Main
import com.lowtube.android.Player as PlayerRoute
import com.lowtube.android.Queue
import com.lowtube.android.Settings
import com.lowtube.android.data.AccountMessageStore
import com.lowtube.android.data.AccountSessionController
import com.lowtube.android.data.AccountStrings
import com.lowtube.android.data.AccountSubscriptionStore
import com.lowtube.android.data.AuthTokenResult
import com.lowtube.android.data.BrowserSessionStorage
import com.lowtube.android.data.DoubleTapSeekOptions
import com.lowtube.android.data.DownloadRepository
import com.lowtube.android.data.GoogleAccountProfile
import com.lowtube.android.data.GoogleAuthGateway
import com.lowtube.android.data.GoogleSignInResult
import com.lowtube.android.data.InMemoryAccountPreferencesStore
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.PlaybackSubtitlePreferences
import com.lowtube.android.data.SearchFilterParams
import com.lowtube.android.data.SettingsTransferRepository
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserCookie
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.model.ChannelAboutInfo
import com.lowtube.android.model.ChannelBrowsePage
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.DownloadRecord
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.model.canonicalChannelBaseUrl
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
import com.lowtube.android.ui.playback.ShortsContinuationResult
import com.lowtube.android.ui.playback.ShortsContinuationState
import com.lowtube.android.ui.playback.ShortsPlaybackPolicy
import com.lowtube.android.ui.playback.WatchHudPolicy
import com.lowtube.android.ui.playback.YoutubeChapterParser
import com.lowtube.android.ui.playback.loadShortsContinuation
import com.lowtube.android.ui.theme.DarkColorScheme
import com.lowtube.android.ui.theme.LightColorScheme
import com.lowtube.android.ui.theme.backgroundLight
import com.lowtube.android.ui.theme.errorContainerLight
import com.lowtube.android.ui.theme.errorLight
import com.lowtube.android.ui.theme.onBackgroundLight
import com.lowtube.android.ui.theme.onErrorContainerLight
import com.lowtube.android.ui.theme.onErrorLight
import com.lowtube.android.ui.theme.onPrimaryContainerLight
import com.lowtube.android.ui.theme.onPrimaryLight
import com.lowtube.android.ui.theme.onSurfaceLight
import com.lowtube.android.ui.theme.onSurfaceVariantLight
import com.lowtube.android.ui.theme.onTertiaryContainerLight
import com.lowtube.android.ui.theme.onTertiaryLight
import com.lowtube.android.ui.theme.outlineLight
import com.lowtube.android.ui.theme.outlineVariantLight
import com.lowtube.android.ui.theme.primaryContainerLight
import com.lowtube.android.ui.theme.primaryLight
import com.lowtube.android.ui.theme.surfaceContainerHighLight
import com.lowtube.android.ui.theme.surfaceContainerHighestLight
import com.lowtube.android.ui.theme.surfaceContainerLight
import com.lowtube.android.ui.theme.surfaceContainerLowLight
import com.lowtube.android.ui.theme.surfaceContainerLowestLight
import com.lowtube.android.ui.theme.surfaceLight
import com.lowtube.android.ui.theme.surfaceVariantLight
import com.lowtube.android.ui.theme.tertiaryContainerLight
import com.lowtube.android.ui.theme.tertiaryLight
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * E2E Tiers 1-2 feature completeness coverage for M2-M4 features (#3-#16).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class E2eM24FeatTest {
    private val mainDispatcher = UnconfinedTestDispatcher()
    private val harnesses = mutableListOf<E2eHttpHarness>()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        harnesses.forEach { runCatching { it.close() } }
        harnesses.clear()
        Dispatchers.resetMain()
    }

    private fun newHarness(): E2eHttpHarness = E2eHttpHarness().also { harnesses += it }

    private fun resDir(): File = listOf(
        File("src/main/res"),
        File("app/src/main/res"),
        File("android/app/src/main/res"),
    ).first { File(it, "values/strings.xml").isFile }

    private fun mainKotlinDir(): File = listOf(
        File("src/main/kotlin"),
        File("app/src/main/kotlin"),
        File("android/app/src/main/kotlin"),
    ).first { it.isDirectory }

    private fun contrast(fg: Color, bg: Color): Double {
        fun lin(c: Float): Double = c.toDouble().let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        val l1 = 0.2126 * lin(fg.red) + 0.7152 * lin(fg.green) + 0.0722 * lin(fg.blue)
        val l2 = 0.2126 * lin(bg.red) + 0.7152 * lin(bg.green) + 0.0722 * lin(bg.blue)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun sampleShort(id: String) = VideoItem(
        id = id,
        title = "Short $id",
        channel = "Shorts Creator",
        channelId = "UC1234567890123456789012",
        kind = "shorts",
        url = "https://www.youtube.com/shorts/$id",
    )

    private fun sampleVideo(id: String) = VideoItem(
        id = id,
        title = "Video $id",
        channel = "Creator",
        channelId = "UC1234567890123456789012",
        kind = "video",
        url = "https://www.youtube.com/watch?v=$id",
    )

    private fun newTestController(
        harness: E2eHttpHarness,
        auth: FakeAuth = FakeAuth(),
    ): AccountSessionController {
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
        return AccountSessionController(
            authGateway = auth,
            dataApiRepo = YouTubeDataApiRepository(harness.baseUrl(), client = client),
            accountHistoryRepo = YouTubeAccountHistoryRepository(
                baseUrl = harness.baseUrl(),
                client = client,
                pageParser = InnerTubeSearchRepository(context = null),
                nowMs = { 1_700_000_000_000L },
            ),
            browserSessionStore = FakeBrowserStore(),
            libraryRepo = FakeSubStore(),
            messageStore = FakeMsgStore(),
            preferencesStore = InMemoryAccountPreferencesStore(),
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = Dispatchers.IO,
            nowSeconds = { 1_700_000_000L },
        )
    }

    // -------------------------------------------------------------------------
    // #3 — LightColorScheme & DarkColorScheme contrast (5 T1 + 5 T2)
    // -------------------------------------------------------------------------

    @Test
    fun t1_m2_lightSchemeTokens() {
        assertEquals(Color(0xFFCC0000), LightColorScheme.primary)
        assertEquals(Color(0xFFFFFFFF), LightColorScheme.onPrimary)
        assertEquals(Color(0xFFFFFFFF), LightColorScheme.background)
        assertEquals(Color(0xFF0F0F0F), LightColorScheme.onBackground)
        assertEquals(Color(0xFFF2F2F2), LightColorScheme.surfaceVariant)
        assertEquals(Color(0xFF065FD4), LightColorScheme.tertiary)
    }

    @Test
    fun t1_m2_darkLightContrast() {
        val schemes = listOf(LightColorScheme, DarkColorScheme)
        schemes.forEach { s ->
            assertTrue(contrast(s.onPrimary, s.primary) >= 4.5)
            assertTrue(contrast(s.onBackground, s.background) >= 4.5)
            assertTrue(contrast(s.onSurface, s.surface) >= 4.5)
            assertTrue(contrast(s.onSurfaceVariant, s.surfaceVariant) >= 4.5)
            assertTrue(contrast(s.onError, s.error) >= 4.5)
        }
    }

    @Test
    fun t1_m2_lightSurfaceTiers() {
        assertEquals(surfaceLight, LightColorScheme.surface)
        assertEquals(surfaceContainerLowestLight, LightColorScheme.surfaceContainerLowest)
        assertEquals(surfaceContainerLowLight, LightColorScheme.surfaceContainerLow)
        assertEquals(surfaceContainerLight, LightColorScheme.surfaceContainer)
        assertEquals(surfaceContainerHighLight, LightColorScheme.surfaceContainerHigh)
        assertEquals(surfaceContainerHighestLight, LightColorScheme.surfaceContainerHighest)
    }

    @Test
    fun t1_m2_lightTextRoles() {
        assertEquals(onBackgroundLight, LightColorScheme.onBackground)
        assertEquals(onSurfaceLight, LightColorScheme.onSurface)
        assertEquals(onSurfaceVariantLight, LightColorScheme.onSurfaceVariant)
        assertEquals(outlineLight, LightColorScheme.outline)
        assertEquals(outlineVariantLight, LightColorScheme.outlineVariant)
    }

    @Test
    fun t1_m2_lightColorTokens() {
        assertEquals(primaryLight, LightColorScheme.primary)
        assertEquals(onPrimaryLight, LightColorScheme.onPrimary)
        assertEquals(backgroundLight, LightColorScheme.background)
        assertEquals(surfaceVariantLight, LightColorScheme.surfaceVariant)
        assertEquals(tertiaryLight, LightColorScheme.tertiary)
        assertEquals(errorLight, LightColorScheme.error)
        assertEquals(onErrorLight, LightColorScheme.onError)
    }

    @Test
    fun t2_m2_lightDarkDistinct() {
        assertNotEquals(LightColorScheme.background, DarkColorScheme.background)
        assertNotEquals(LightColorScheme.surface, DarkColorScheme.surface)
        assertNotEquals(LightColorScheme.onSurface, DarkColorScheme.onSurface)
        assertNotEquals(LightColorScheme.primary, DarkColorScheme.primary)
    }

    @Test
    fun t2_m2_lightOutlineContrast() {
        assertTrue(contrast(LightColorScheme.outline, LightColorScheme.surface) >= 4.5)
        assertTrue(contrast(LightColorScheme.onTertiary, LightColorScheme.tertiary) >= 4.5)
        assertTrue(contrast(LightColorScheme.onSecondaryContainer, LightColorScheme.secondaryContainer) >= 4.5)
    }

    @Test
    fun t2_m2_lightContainersAa() {
        assertEquals(primaryContainerLight, LightColorScheme.primaryContainer)
        assertEquals(onPrimaryContainerLight, LightColorScheme.onPrimaryContainer)
        assertEquals(tertiaryContainerLight, LightColorScheme.tertiaryContainer)
        assertEquals(onTertiaryContainerLight, LightColorScheme.onTertiaryContainer)
        assertTrue(contrast(LightColorScheme.onPrimaryContainer, LightColorScheme.primaryContainer) >= 4.5)
        assertTrue(contrast(LightColorScheme.onTertiaryContainer, LightColorScheme.tertiaryContainer) >= 4.5)
    }

    @Test
    fun t2_m2_darkOnPrimaryAa() {
        assertEquals(Color(0xFF0F0F0F), DarkColorScheme.onPrimary)
        assertTrue(contrast(DarkColorScheme.onPrimary, DarkColorScheme.primary) >= 4.5)
        assertTrue(contrast(DarkColorScheme.onTertiary, DarkColorScheme.tertiary) >= 4.5)
    }

    @Test
    fun t2_m2_lightErrorContainer() {
        assertEquals(errorContainerLight, LightColorScheme.errorContainer)
        assertEquals(onErrorContainerLight, LightColorScheme.onErrorContainer)
        assertTrue(contrast(LightColorScheme.onErrorContainer, LightColorScheme.errorContainer) >= 4.5)
        assertNotEquals(LightColorScheme.outlineVariant, LightColorScheme.surface)
    }

    // -------------------------------------------------------------------------
    // #4 — Vector Iconography (5 Tier 1 + 5 Tier 2)
    // -------------------------------------------------------------------------

    @Test
    fun t1_m2_reqDrawablesExist() {
        val dir = File(resDir(), "drawable")
        val required = listOf(
            "ic_arrow_back.xml", "ic_arrow_downward.xml", "ic_arrow_upward.xml",
            "ic_check.xml", "ic_close.xml", "ic_closed_caption.xml",
            "ic_comment.xml", "ic_delete.xml", "ic_filter_list.xml",
            "ic_fullscreen.xml", "ic_fullscreen_exit.xml", "ic_history.xml",
            "ic_more_vert.xml", "ic_pause.xml", "ic_play_arrow.xml",
            "ic_playlist_add.xml", "ic_playlist_play.xml", "ic_settings.xml",
            "ic_share.xml", "ic_skip_next.xml", "ic_skip_previous.xml",
            "ic_thumb_down.xml", "ic_thumb_up.xml", "ic_voice_search.xml",
        )
        required.forEach { name ->
            assertTrue("Missing drawable $name", File(dir, name).isFile)
        }
    }

    @Test
    fun t1_m2_drawablesVectors() {
        val dir = File(resDir(), "drawable")
        val icons = dir.listFiles { _, name -> name.startsWith("ic_") && name.endsWith(".xml") }
            ?.filterNot { it.name.contains("launcher") }
            .orEmpty()
        assertTrue("Expected at least 24 ic_*.xml vectors", icons.size >= 24)
        val factory = DocumentBuilderFactory.newInstance()
        icons.forEach { file ->
            val doc = factory.newDocumentBuilder().parse(file)
            assertEquals("Expected <vector> in ${file.name}", "vector", doc.documentElement.tagName)
        }
    }

    @Test
    fun t1_m2_kotlinNoUnicode() {
        val forbidden = setOf('\u22EE', '\u25F7', '\u2191', '\u2193', '\u2665', '\u2713')
        val ktFiles = mainKotlinDir().walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(ktFiles.isNotEmpty())
        ktFiles.forEach { file ->
            val text = file.readText(Charsets.UTF_8)
            forbidden.forEach { ch ->
                assertFalse("Legacy glyph $ch found in ${file.name}", text.contains(ch))
            }
        }
    }

    @Test
    fun t1_m2_stringsNoUnicode() {
        val forbidden = setOf('\u22EE', '\u25F7', '\u2191', '\u2193', '\u2665', '\u2713')
        val xml = File(resDir(), "values/strings.xml").readText(Charsets.UTF_8)
        forbidden.forEach { ch ->
            assertFalse("Legacy glyph $ch found in values/strings.xml", xml.contains(ch))
        }
    }

    @Test
    fun t1_m2_navDrawablesExist() {
        val dir = File(resDir(), "drawable")
        listOf("ic_nav_home.xml", "ic_nav_profile.xml", "ic_nav_search.xml", "ic_nav_subscriptions.xml")
            .forEach { assertTrue("Missing nav drawable $it", File(dir, it).isFile) }
    }

    @Test
    fun t2_m2_noLegacyGlyphs() {
        val escaped = listOf("\\u22EE", "\\u25F7", "\\u2191", "\\u2193", "\\u2665", "\\u2713")
        val ktFiles = mainKotlinDir().walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        ktFiles.forEach { file ->
            val text = file.readText(Charsets.UTF_8)
            escaped.forEach { tok ->
                assertFalse("Escaped glyph $tok found in ${file.name}", text.contains(tok, ignoreCase = true))
            }
        }
    }

    @Test
    fun t2_m2_vectorViewportOk() {
        val dir = File(resDir(), "drawable")
        val icons = dir.listFiles { _, name -> name.startsWith("ic_") && name.endsWith(".xml") }
            ?.filterNot { it.name.contains("launcher") }
            .orEmpty()
        icons.forEach { file ->
            val text = file.readText(Charsets.UTF_8)
            assertTrue("Missing viewportWidth in ${file.name}", text.contains("android:viewportWidth"))
            assertTrue("Missing viewportHeight in ${file.name}", text.contains("android:viewportHeight"))
        }
    }

    @Test
    fun t2_m2_noRasterIconFiles() {
        val res = resDir()
        val drawableDirs = res.listFiles { file -> file.isDirectory && file.name.startsWith("drawable") }.orEmpty()
        drawableDirs.forEach { dir ->
            val rasters = dir.listFiles { _, n -> n.startsWith("ic_") && (n.endsWith(".png") || n.endsWith(".webp")) }.orEmpty()
            assertTrue("Unexpected raster icons in ${dir.name}", rasters.isEmpty())
        }
    }

    @Test
    fun t2_m2_allLocalesNoGlyph() {
        val forbidden = setOf('\u22EE', '\u25F7', '\u2191', '\u2193', '\u2665', '\u2713')
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            val text = File(resDir(), "$folder/strings.xml").readText(Charsets.UTF_8)
            forbidden.forEach { ch ->
                assertFalse("Legacy glyph $ch found in $folder/strings.xml", text.contains(ch))
            }
        }
    }

    @Test
    fun t2_m2_noEqIconStrings() {
        val eqTerms = listOf("equalizer", "bass_boost", "bassboost", "audioeffect")
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            val lower = File(resDir(), "$folder/strings.xml").readText(Charsets.UTF_8).lowercase()
            eqTerms.forEach { term ->
                assertFalse("Forbidden EQ term $term in $folder/strings.xml", lower.contains(term))
            }
        }
    }

    // -------------------------------------------------------------------------
    // #5 — Root MiniPlayerHost Routes, Docking & Visibility (5 T1 + 5 T2)
    // -------------------------------------------------------------------------

    @Test
    fun t1_m2_miniHostRoutes() {
        val stack = mutableListOf<NavKey>(Main)
        pushTopLevelRoute(stack, Library)
        pushTopLevelRoute(stack, Library)
        pushTopLevelRoute(stack, Queue)
        pushTopLevelRoute(stack, Downloads)
        pushTopLevelRoute(stack, Settings)
        pushTopLevelRoute(stack, DecoderBenchmark)
        assertEquals(listOf<NavKey>(Main, Library, Queue, Downloads, Settings, DecoderBenchmark), stack)
        val vid = sampleVideo("host1")
        stack.forEach { route ->
            assertEquals(vid, resolveMiniPlayerActiveVideo(vid, route, inPictureInPictureMode = false))
        }
    }

    @Test
    fun t1_m2_miniHostDockAboveBar() {
        val vid = sampleVideo("host2")
        val active = resolveMiniPlayerActiveVideo(vid, Main, inPictureInPictureMode = false)
        assertEquals(vid, active)
        val dock = resolveMiniPlayerDockMode(hasActiveVideo = active != null, dockAboveMainBottomBar = true, mainBottomBarHeight = 80.dp)
        assertTrue(dock.active)
        assertTrue(dock.aboveBottomBar)
        assertFalse(dock.dockedAtBottom)
    }

    @Test
    fun t1_m2_miniHostDockBottom() {
        val vid = sampleVideo("host3")
        val active = resolveMiniPlayerActiveVideo(vid, ChannelRoute("https://www.youtube.com/@demo"), inPictureInPictureMode = false)
        assertEquals(vid, active)
        val dock = resolveMiniPlayerDockMode(hasActiveVideo = true, dockAboveMainBottomBar = false, mainBottomBarHeight = 0.dp)
        assertTrue(dock.active)
        assertFalse(dock.aboveBottomBar)
        assertTrue(dock.dockedAtBottom)
    }

    @Test
    fun t1_m2_miniHostRailMode() {
        val vid = sampleVideo("host4")
        val active = resolveMiniPlayerActiveVideo(vid, Main, inPictureInPictureMode = false)
        val dock = resolveMiniPlayerDockMode(hasActiveVideo = active != null, dockAboveMainBottomBar = true, mainBottomBarHeight = 0.dp)
        assertTrue(dock.active)
        assertFalse(dock.aboveBottomBar)
        assertTrue(dock.dockedAtBottom)
    }

    @Test
    fun t1_m2_miniHostChannelBar() {
        val stack = mutableListOf<NavKey>(Main)
        pushPlayerRoute(stack)
        assertNull(resolveMiniPlayerActiveVideo(sampleVideo("host5"), stack.last(), inPictureInPictureMode = false))
        pushChannelRoute(stack, "https://m.youtube.com/@demo")
        assertNotNull(resolveMiniPlayerActiveVideo(sampleVideo("host5"), stack.last(), inPictureInPictureMode = false))
    }

    @Test
    fun t2_m2_miniHostPlayerHide() {
        val stack = mutableListOf<NavKey>(Main, PlayerRoute)
        pushPlayerRoute(stack)
        assertEquals(listOf<NavKey>(Main, PlayerRoute), stack)
        assertNull(resolveMiniPlayerActiveVideo(sampleVideo("h1"), stack.last(), inPictureInPictureMode = false))
    }

    @Test
    fun t2_m2_miniHostPipHide() {
        val vid = sampleVideo("h2")
        assertNull(resolveMiniPlayerActiveVideo(vid, Main, inPictureInPictureMode = true))
        assertNull(resolveMiniPlayerActiveVideo(vid, Library, inPictureInPictureMode = true))
    }

    @Test
    fun t2_m2_miniHostNullVideo() {
        assertNull(resolveMiniPlayerActiveVideo(null, Main, inPictureInPictureMode = false))
        val dock = resolveMiniPlayerDockMode(hasActiveVideo = false, dockAboveMainBottomBar = true, mainBottomBarHeight = 80.dp)
        assertFalse(dock.active)
        assertFalse(dock.aboveBottomBar)
        assertFalse(dock.dockedAtBottom)
    }

    @Test
    fun t2_m2_miniHostNullRoute() {
        val vid = sampleVideo("h3")
        assertEquals(vid, resolveMiniPlayerActiveVideo(vid, null, inPictureInPictureMode = false))
        val dock = resolveMiniPlayerDockMode(hasActiveVideo = true, dockAboveMainBottomBar = true, mainBottomBarHeight = (-1).dp)
        assertFalse(dock.aboveBottomBar)
        assertTrue(dock.dockedAtBottom)
    }

    @Test
    fun t2_m2_miniHostReopenDedup() {
        val stack = mutableListOf<NavKey>(Main, PlayerRoute, Library)
        pushPlayerRoute(stack)
        assertEquals(listOf<NavKey>(Main, Library, PlayerRoute), stack)
        assertNull(resolveMiniPlayerActiveVideo(sampleVideo("h4"), stack.last(), inPictureInPictureMode = false))
    }

    // -------------------------------------------------------------------------
    // #6 — Dedicated Channel(url) Route & ChannelViewModel
    // -------------------------------------------------------------------------

    @Test
    fun t1_m2_channelStackDedup() {
        val stack = mutableListOf<NavKey>(Main)
        pushChannelRoute(stack, "https://m.youtube.com/@demo/featured")
        pushChannelRoute(stack, "https://www.youtube.com/@demo")
        assertEquals(listOf<NavKey>(Main, ChannelRoute("https://www.youtube.com/@demo")), stack)
    }

    @Test
    fun t1_m2_channelSixTabs() = runTest {
        val requested = mutableListOf<ChannelTabKind>()
        val vm = ChannelViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun loadChannelTab(
                    input: String,
                    tab: ChannelTabKind?,
                    tabEndpoint: ChannelTabEndpoint?,
                    continuation: String?,
                    language: String,
                ): ChannelBrowsePage {
                    val active = tab ?: ChannelTabKind.HOME
                    requested += active
                    return ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = active,
                        tabs = emptyList(),
                        items = if (active == ChannelTabKind.ABOUT) emptyList() else listOf(sampleVideo("vid_${active.name}")),
                        about = if (active == ChannelTabKind.ABOUT) ChannelAboutInfo(description = "Channel bio") else null,
                    )
                }
            },
        )
        vm.loadChannel("https://www.youtube.com/@demo", "en")
        ChannelTabKind.entries.forEach { vm.selectTab(it, "en") }
        assertEquals(ChannelTabKind.entries, requested)
        assertEquals("Channel bio", vm.state.value.tabStates[ChannelTabKind.ABOUT]?.about?.description)
    }

    @Test
    fun t2_m2_channelSwitchRace() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = ChannelViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun loadChannelTab(
                    input: String,
                    tab: ChannelTabKind?,
                    tabEndpoint: ChannelTabEndpoint?,
                    continuation: String?,
                    language: String,
                ): ChannelBrowsePage {
                    val active = tab ?: ChannelTabKind.HOME
                    if (active == ChannelTabKind.VIDEOS) gate.await()
                    return ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = null,
                        activeTab = active,
                        tabs = emptyList(),
                        items = listOf(sampleVideo("item_${active.name}")),
                    )
                }
            },
        )
        vm.loadChannel("https://www.youtube.com/@demo", "en")
        vm.selectTab(ChannelTabKind.VIDEOS, "en")
        vm.selectTab(ChannelTabKind.SHORTS, "en")
        gate.complete(Unit)
        assertEquals(ChannelTabKind.SHORTS, vm.state.value.activeTab)
        assertEquals(listOf("item_SHORTS"), vm.state.value.currentTabState.items.map { it.id })
    }

    @Test
    fun t2_m2_channelBadUrl() = runTest {
        val vm = ChannelViewModel(InnerTubeSearchRepository(context = null))
        vm.loadChannel("https://evil.example/@demo", "en", requestFailedMessage = "Bad URL")
        assertNotNull(vm.state.value.currentTabState.error)
        assertNull(canonicalChannelBaseUrl("https://evil.example/@demo"))
    }

    @Test
    fun t1_m2_channelLoadMoreAppend() = runTest {
        var calls = 0
        val vm = ChannelViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun loadChannelTab(
                    input: String,
                    tab: ChannelTabKind?,
                    tabEndpoint: ChannelTabEndpoint?,
                    continuation: String?,
                    language: String,
                ): ChannelBrowsePage {
                    calls++
                    return if (continuation == null) {
                        ChannelBrowsePage(
                            channelId = "UC1234567890123456789012",
                            canonicalUrl = "https://www.youtube.com/@demo",
                            header = ChannelHeader("UC1234567890123456789012", "Demo"),
                            activeTab = ChannelTabKind.VIDEOS,
                            tabs = emptyList(),
                            items = listOf(sampleVideo("c_v1")),
                            continuation = "tok-next",
                        )
                    } else {
                        ChannelBrowsePage(
                            channelId = "UC1234567890123456789012",
                            canonicalUrl = "https://www.youtube.com/@demo",
                            header = null,
                            activeTab = ChannelTabKind.VIDEOS,
                            tabs = emptyList(),
                            items = listOf(sampleVideo("c_v1"), sampleVideo("c_v2")),
                            continuation = null,
                        )
                    }
                }
            },
        )
        vm.loadChannel("https://www.youtube.com/@demo/videos", "en")
        vm.loadMore("en")
        assertEquals(2, calls)
        assertEquals(listOf("c_v1", "c_v2"), vm.state.value.currentTabState.items.map { it.id })
        assertNull(vm.state.value.currentTabState.continuation)
    }

    @Test
    fun t2_m2_channelTabRetryError() = runTest {
        var fail = true
        val vm = ChannelViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun loadChannelTab(
                    input: String,
                    tab: ChannelTabKind?,
                    tabEndpoint: ChannelTabEndpoint?,
                    continuation: String?,
                    language: String,
                ): ChannelBrowsePage {
                    if (fail) throw IOException("Network down")
                    return ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = ChannelTabKind.HOME,
                        tabs = emptyList(),
                        items = listOf(sampleVideo("recovered")),
                    )
                }
            },
        )
        vm.loadChannel("https://www.youtube.com/@demo", "en", requestFailedMessage = "Load failed")
        assertEquals("Network down", vm.state.value.currentTabState.error)
        fail = false
        vm.retryTab("en")
        assertNull(vm.state.value.currentTabState.error)
        assertEquals(listOf("recovered"), vm.state.value.currentTabState.items.map { it.id })
    }

    // -------------------------------------------------------------------------
    // #7 — SearchFilterParams & SearchViewModel
    // -------------------------------------------------------------------------

    @Test
    fun t1_m3_searchParamsAll() {
        assertNull(SearchFilterParams.encode("all", "any", "any", "relevance"))
        assertNotNull(SearchFilterParams.encode("shorts", "today", "any", "view_count"))
        assertNotNull(SearchFilterParams.encode("live", "week", "medium", "rating"))
        assertNotNull(SearchFilterParams.encode("playlist", "month", "any", "upload_date"))
        assertNotNull(SearchFilterParams.encode("channel", "year", "any", "relevance"))
    }

    @Test
    fun t1_m3_searchVmFilters() = runTest {
        val captured = mutableListOf<List<String?>>()
        val vm = SearchViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun search(
                    input: String,
                    continuation: String?,
                    language: String,
                    searchFilter: String,
                    uploadDate: String,
                    duration: String,
                    sortBy: String,
                ): SearchPage {
                    captured += listOf(input, searchFilter, uploadDate, duration, sortBy)
                    return SearchPage(listOf(sampleVideo("srch0000001")), null)
                }
            },
        )
        vm.search("kotlin", "en", searchFilter = "video", uploadDate = "today", duration = "medium", sortBy = "view_count")
        assertEquals(listOf("kotlin", "video", "today", "medium", "view_count"), captured.single())
    }

    @Test
    fun t2_m3_searchParamsOrder() {
        assertEquals(
            SearchFilterParams.encode("shorts", "today", "any", "rating"),
            SearchFilterParams.encode("shorts", "today", "long", "rating"),
        )
        assertNull(SearchFilterParams.encode("unknown", "unknown", "unknown", "unknown"))
    }

    @Test
    fun t2_m3_searchBlankQuerySkip() = runTest {
        var calls = 0
        val vm = SearchViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun search(
                    input: String,
                    continuation: String?,
                    language: String,
                    searchFilter: String,
                    uploadDate: String,
                    duration: String,
                    sortBy: String,
                ): SearchPage {
                    calls++
                    return SearchPage(emptyList(), null)
                }
            },
        )
        vm.search("   ", "en")
        assertEquals(0, calls)
        assertTrue(vm.state.value.items.isEmpty())
    }

    // -------------------------------------------------------------------------
    // #8 — Home Pull-to-Refresh & Fallback
    // -------------------------------------------------------------------------

    @Test
    fun t1_m3_homeForceRefresh() = runTest {
        var calls = 0
        val vm = SearchViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun recommendations(
                    language: String,
                    topic: String,
                    discoveryLanguage: String,
                    continuation: String?,
                ): SearchPage {
                    calls++
                    return SearchPage(listOf(sampleVideo("home000000$calls")), null)
                }
            },
        )
        vm.loadHome("en", force = false)
        vm.loadHome("en", force = false)
        assertEquals(1, calls)
        vm.loadHome("en", force = true)
        assertEquals(2, calls)
    }

    @Test
    fun t2_m3_homeRefreshFallback() = runTest {
        var fail = true
        val vm = SearchViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun recommendations(
                    language: String,
                    topic: String,
                    discoveryLanguage: String,
                    continuation: String?,
                ): SearchPage {
                    if (fail) throw IOException("")
                    return SearchPage(listOf(sampleVideo("homeRecovered")), null)
                }
            },
        )
        vm.loadHome("en", force = true, requestFailedMessage = "Load failed")
        assertEquals("Load failed", vm.state.value.error)
        fail = false
        vm.loadHome("en", force = true)
        assertNull(vm.state.value.error)
        assertEquals(listOf("homeRecovered"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t1_m3_homeForYouBlend() {
        val exp1 = sampleVideo("exp1")
        val exp2 = sampleVideo("exp2")
        val fol1 = sampleVideo("fol1").copy(publishedAtMs = 200L)
        val blended = ForYouMixer.blend(listOf(exp1, exp2), listOf(fol1), limit = 3)
        assertEquals(listOf("exp1", "fol1", "exp2"), blended.map { it.id })
    }

    @Test
    fun t2_m3_homeEmptyState() = runTest {
        val vm = SearchViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun recommendations(
                    language: String,
                    topic: String,
                    discoveryLanguage: String,
                    continuation: String?,
                ): SearchPage = SearchPage(emptyList(), null)
            },
        )
        vm.loadHome("en", force = true)
        assertTrue(vm.state.value.items.isEmpty())
        assertFalse(vm.state.value.loading)
    }

    // -------------------------------------------------------------------------
    // #9 — Subscriptions VideoCard Routing & Feed Filters
    // -------------------------------------------------------------------------

    @Test
    fun t1_m3_subsShortsRoute() {
        val v1 = sampleVideo("v1").copy(channelId = "UC0000000000000000000001")
        val s1 = sampleShort("s1").copy(channelId = "UC0000000000000000000001")
        val s2 = sampleShort("s2").copy(channelId = "UC0000000000000000000002")
        val cats = mapOf("UC0000000000000000000001" to "Tech", "UC0000000000000000000002" to "Music")
        val filtered = filterSubscriptionsFeed(listOf(v1, s1, s2), "", "Tech", "shorts", cats)
        assertEquals(listOf("s1"), filtered.map { it.id })

        var playedVideo = false
        var playedShort = false
        resolveVideoCardAction(s1, onClick = { playedVideo = true }, onPlayShorts = { playedShort = true })?.invoke()
        assertFalse(playedVideo)
        assertTrue(playedShort)
        val seeded = ShortsContinuationState().startSession(s1, listOf(s1, s2), "tok1")
        assertEquals(listOf("s1", "s2"), seeded.items.map { it.id })
        assertEquals(0, seeded.currentIndex)
    }

    @Test
    fun t2_m3_subsFilterAndCard() {
        val unavail = VideoItem("u1", "Unavailable", kind = "unavailable", url = "")
        assertNull(resolveVideoCardAction(unavail, onClick = {}, onPlayShorts = {}))
        val regular = sampleVideo("v2").copy(channelId = "UC0000000000000000000001")
        var regularClicked = false
        resolveVideoCardAction(regular, onClick = { regularClicked = true }, onPlayShorts = {})?.invoke()
        assertTrue(regularClicked)
        val empty = filterSubscriptionsFeed(listOf(regular), "UC9999999999999999999999", "", "all", emptyMap())
        assertTrue(empty.isEmpty())
    }

    @Test
    fun t1_m3_subsThumbFallback() {
        val v = VideoItem("dQw4w9WgXcQ", "No Thumb", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", VideoThumbnailPolicy.resolve(v))
        val ch = VideoItem("UC1234567890123456789012", "Channel", kind = "channel", url = "https://www.youtube.com/channel/UC1234567890123456789012")
        assertEquals("", VideoThumbnailPolicy.resolve(ch))
    }

    // -------------------------------------------------------------------------
    // #10 — Library Liked Videos (LL) Paging & Errors
    // -------------------------------------------------------------------------

    @Test
    fun t1_m3_likedPaging() = runTest {
        val h = newHarness()
        val auth = FakeAuth(GoogleAccountProfile("u1", "u1@example.com", "User"))
        val ctrl = newTestController(h, auth)
        ctrl.signInWithGoogle()
        h.enqueue("GET", "/youtube/v3/videos", E2eHttpHarness.MockResponse.json("""{"items":[{"id":"dQw4w9WgXcQ","snippet":{"title":"Liked 1"},"contentDetails":{"duration":"PT1M5S"}}],"nextPageToken":"ll-p2"}"""))
        val p1 = ctrl.loadLikedVideos(null).getOrThrow()
        assertEquals(listOf("dQw4w9WgXcQ"), p1.items.map { it.id })
        assertEquals("ll-p2", p1.continuation)
        h.enqueue("GET", "/youtube/v3/videos", E2eHttpHarness.MockResponse.json("""{"items":[{"id":"M7lc1UVf-VE","snippet":{"title":"Liked 2"},"contentDetails":{"duration":"PT2M"}}]}"""))
        val p2 = ctrl.loadLikedVideos(p1.continuation).getOrThrow()
        assertEquals(listOf("M7lc1UVf-VE"), p2.items.map { it.id })
        assertNull(p2.continuation)
    }

    @Test
    fun t2_m3_likedErrors() = runTest {
        val h = newHarness()
        val ctrl = newTestController(h)
        val unauth = ctrl.loadLikedVideos()
        assertTrue(unauth.isFailure)

        val auth = FakeAuth(GoogleAccountProfile("u1", "u1@example.com", "User"))
        val signedCtrl = newTestController(h, auth)
        signedCtrl.signInWithGoogle()
        val badToken = signedCtrl.loadLikedVideos("bad\ntoken")
        assertTrue(badToken.isFailure)
    }

    @Test
    fun t1_m3_likedBrowserSession() = runTest {
        val h = newHarness()
        val ctrl = newTestController(h)
        h.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        h.enqueue("POST", "/youtubei/v1/browse", E2eHttpHarness.MockResponse.json("""{"responseContext":{}}"""))
        val session = YouTubeBrowserSession(
            cookies = listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sapi", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "login", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SID", "sid", 1_900_000_000L, true),
            ),
        )
        assertTrue(ctrl.importBrowserSession(session).isSuccess)
        h.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        h.enqueue(
            "POST",
            "/youtubei/v1/browse",
            E2eHttpHarness.MockResponse.json("""{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"playlistVideoListRenderer":{"contents":[{"playlistVideoRenderer":{"videoId":"dQw4w9WgXcQ","title":{"runs":[{"text":"Browser Liked"}]}}}]}}]}}]}}}}]}}}"""),
        )
        val liked = ctrl.loadLikedVideos().getOrThrow()
        assertEquals(listOf("dQw4w9WgXcQ"), liked.items.map { it.id })
    }

    // -------------------------------------------------------------------------
    // #11 — Downloads Thumbnails, JSON Codec & Filters
    // -------------------------------------------------------------------------

    @Test
    fun t1_m3_dlCodecAndFilter() {
        val raw = VideoItem(
            id = "dQw4w9WgXcQ",
            title = "Clip",
            channel = "Creator",
            channelId = "UC1234567890123456789012",
            duration = "3:20",
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        )
        val decoded = DownloadRepository.decodeDownloadVideo(DownloadRepository.encodeDownloadVideo(raw))!!
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", VideoThumbnailPolicy.resolve(decoded))

        val records = listOf(
            DownloadRecord(1L, "Done Audio", DownloadStatus.SUCCESSFUL, "0", 10L, 10L, "u1", "audio/mp4", VideoThumbnailPolicy.resolve(decoded)),
            DownloadRecord(2L, "Run Video", DownloadStatus.RUNNING, "", 5L, 10L, "", "video/mp4", ""),
            DownloadRecord(3L, "Fail Video", DownloadStatus.FAILED, "403", 0L, 0L, "", "video/mp4", ""),
        )
        assertEquals(listOf(1L), filterDownloadRecords(records, "completed", "audio").map { it.id })
        assertEquals(listOf(2L), filterDownloadRecords(records, "active", "video").map { it.id })
        assertEquals(listOf(3L), filterDownloadRecords(records, "failed", "all").map { it.id })
    }

    @Test
    fun t2_m3_dlBadJsonAndFilter() {
        assertNull(DownloadRepository.decodeDownloadVideo("{not-json"))
        assertNull(DownloadRepository.decodeDownloadVideo("""{"title":"MissingId"}"""))
        val rec = DownloadRecord(2L, "Clip", DownloadStatus.FAILED, "403", 0L, 0L, "", "video/mp4")
        assertEquals("", rec.thumbnailUrl)
        assertTrue(filterDownloadRecords(listOf(rec), "completed", "all").isEmpty())
        assertTrue(filterDownloadRecords(listOf(rec), "all", "audio").isEmpty())
    }

    @Test
    fun t1_m3_dlAllFiltersAndCodec() {
        val v = VideoItem("dQw4w9WgXcQ", "Clip", channel = "Ch", channelId = "UC1234567890123456789012", kind = "shorts", url = "https://www.youtube.com/shorts/dQw4w9WgXcQ")
        val roundTrip = DownloadRepository.decodeDownloadVideo(DownloadRepository.encodeDownloadVideo(v))!!
        assertEquals("shorts", roundTrip.kind)
        assertEquals("Clip", roundTrip.title)
        val records = listOf(
            DownloadRecord(1L, "Done Audio", DownloadStatus.SUCCESSFUL, "0", 10L, 10L, "u1", "audio/mp4"),
            DownloadRecord(2L, "Queued Video", DownloadStatus.PENDING, "", 0L, 10L, "", "video/mp4"),
            DownloadRecord(3L, "Paused Video", DownloadStatus.PAUSED, "", 5L, 10L, "", "video/mp4"),
        )
        assertEquals(listOf(1L, 2L, 3L), filterDownloadRecords(records, "all", "all").map { it.id })
        assertEquals(listOf(2L, 3L), filterDownloadRecords(records, "active", "video").map { it.id })
    }

    // -------------------------------------------------------------------------
    // #12 — Settings Subtitles & Double-Tap Seek (NO EQ)
    // -------------------------------------------------------------------------

    @Test
    fun t1_m3_subPrefsResolve() {
        val auto = PlaybackSubtitlePreferences.fromStoredValues(true, "auto")
        assertEquals(listOf("uk", "en"), auto.resolvedPreferredLanguages("uk", "en"))
        val explicit = PlaybackSubtitlePreferences.fromStoredValues(false, "de")
        assertEquals(listOf("de", "uk", "en"), explicit.resolvedPreferredLanguages("uk", "en"))
    }

    @Test
    fun t1_m3_seekTransferOk() {
        val base = SettingsTransferRepository.Snapshot(
            language = "en",
            darkTheme = false,
            discoveryTopic = "music",
            discoveryLanguage = "en",
            maxHeight = 720,
            h264Only = true,
            fps30Only = true,
            audioOnly = false,
            autoEnableSubtitles = true,
            preferredSubtitleLanguage = "uk",
            doubleTapSeekSeconds = 15,
            pauseWatchHistory = true,
        )
        val encoded = SettingsTransferRepository.encode(base)
        assertFalse(encoded.lowercase().contains("equalizer"))
        assertEquals(base, SettingsTransferRepository.decode(encoded, base))
    }

    @Test
    fun t2_m3_badSeekAndSubLang() {
        assertEquals(10, DoubleTapSeekOptions.normalize(7))
        assertEquals("auto", PlaybackSubtitlePreferences.fromStoredValues(true, "xx").preferredLanguage)
        val def = SettingsTransferRepository.Snapshot("en", true, "tech", "any", 720, true, true, false)
        assertThrows(IllegalArgumentException::class.java) {
            SettingsTransferRepository.decode("""{"DoubleTapSeekSeconds":99}""", def)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SettingsTransferRepository.decode("""{"SubtitleLanguage":"zz"}""", def)
        }
    }

    @Test
    fun t2_m3_legacyTransferDef() {
        val def = SettingsTransferRepository.Snapshot("en", true, "tech", "any", 720, true, true, false)
        val decoded = SettingsTransferRepository.decode("""{"Language":"uk"}""", def)
        assertEquals("uk", decoded.language)
        assertEquals(10, decoded.doubleTapSeekSeconds)
        assertEquals("auto", decoded.preferredSubtitleLanguage)
        assertFalse(decoded.autoEnableSubtitles)
        assertFalse(decoded.pauseWatchHistory)
    }

    @Test
    fun t1_m3_seekOptionsValid() {
        assertEquals(listOf(5, 10, 15, 30), DoubleTapSeekOptions.SUPPORTED_SECONDS)
        DoubleTapSeekOptions.SUPPORTED_SECONDS.forEach { sec ->
            assertEquals(sec, DoubleTapSeekOptions.normalize(sec))
        }
        assertEquals(DoubleTapSeekOptions.DEFAULT_SECONDS, DoubleTapSeekOptions.normalize(-1))
    }

    // -------------------------------------------------------------------------
    // #13 — WatchHudPolicy
    // -------------------------------------------------------------------------

    @Test
    fun t1_m4_hudAutoHideFmt() {
        assertTrue(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = false))
        assertEquals("0:05", WatchHudPolicy.formatDurationMs(5_500L))
        assertEquals("1:01:01", WatchHudPolicy.formatDurationMs(3_661_000L))
    }

    @Test
    fun t2_m4_hudMenuBlocksHide() {
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = false, isPlaying = true, menuOpen = false))
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = false, menuOpen = false))
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = true))
        assertFalse(WatchHudPolicy.shouldAutoHide(hudVisible = true, isPlaying = true, menuOpen = false, isSeeking = true))
    }

    @Test
    fun t1_m4_hudProgressAndSeek() {
        assertEquals(15_000L, PlaybackSeekPolicy.target(currentPositionMs = 5_000L, durationMs = 40_000L, offsetMs = 10_000L))
        assertEquals(0L, PlaybackSeekPolicy.target(currentPositionMs = 3_000L, durationMs = 40_000L, offsetMs = -10_000L))
        assertEquals(40_000L, PlaybackSeekPolicy.target(currentPositionMs = 35_000L, durationMs = 40_000L, offsetMs = 10_000L))
        assertEquals("0:00", WatchHudPolicy.formatDurationMs(-500L))
    }

    // -------------------------------------------------------------------------
    // #14 — Watch Owner, Comments, Ratings & Chapters (Standalone 5 T1 + 5 T2)
    // -------------------------------------------------------------------------

    @Test
    fun t1_m4_ownerFullParse() {
        val parser = InnerTubeSearchRepository(context = null)
        val json = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[{"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.ggpht.com/a1","width":88,"height":88}]},"title":{"runs":[{"text":"Owner One","navigationEndpoint":{"browseEndpoint":{"browseId":"UC1234567890123456789012"}}}]},"subscriberCountText":{"simpleText":"1.2M subscribers"}}}}}]}}}}}"""
        val page = parser.parseSearchPage(JSONObject(json), includeSecondaryContents = false)
        val header = page.channelHeader!!
        assertEquals("UC1234567890123456789012", header.channelId)
        assertEquals("Owner One", header.title)
        assertEquals("https://yt3.ggpht.com/a1", header.avatarUrl)
        assertEquals("1.2M subscribers", header.subscriberCountText)
    }

    @Test
    fun t1_m4_rateCommentFlow() = runTest {
        val h = newHarness()
        val auth = FakeAuth(GoogleAccountProfile("u1", "u1@example.com", "User"))
        val ctrl = newTestController(h, auth)
        ctrl.signInWithGoogle()
        h.enqueue("GET", "/youtube/v3/videos/getRating", E2eHttpHarness.MockResponse.json("""{"items":[{"videoId":"dQw4w9WgXcQ","rating":"none"}]}"""))
        h.enqueue("POST", "/youtube/v3/videos/rate", E2eHttpHarness.MockResponse.empty(204))
        assertTrue(ctrl.rateVideo("dQw4w9WgXcQ", "LIKE").isSuccess)
    }

    @Test
    fun t1_m4_ownerProtoAvatar() {
        val parser = InnerTubeSearchRepository(context = null)
        val json = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[{"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"thumbnail":{"thumbnails":[{"url":"//yt3.ggpht.com/proto=s88","width":88,"height":88}]},"title":{"runs":[{"text":"Proto","navigationEndpoint":{"browseEndpoint":{"browseId":"UC1234567890123456789012"}}}]}}}}}]}}}}}"""
        val header = parser.parseSearchPage(JSONObject(json), includeSecondaryContents = false).channelHeader!!
        assertEquals("https://yt3.ggpht.com/proto=s88", header.avatarUrl)
    }

    @Test
    fun t1_m4_chaptersValidParse() {
        val chapters = YoutubeChapterParser.parse("0:00 Intro\n0:10 Middle\n0:25 Wrap")
        assertEquals(3, chapters.size)
        assertEquals(listOf(0L, 10_000L, 25_000L), chapters.map { it.positionMs })
        assertEquals(listOf("Intro", "Middle", "Wrap"), chapters.map { it.title })
    }

    @Test
    fun t1_m4_commentsReplyFlow() = runTest {
        val h = newHarness()
        val auth = FakeAuth(GoogleAccountProfile("u1", "u1@example.com", "User"))
        val ctrl = newTestController(h, auth)
        ctrl.signInWithGoogle()
        h.enqueue("POST", "/youtube/v3/commentThreads", E2eHttpHarness.MockResponse.json("""{"id":"top-comment-1"}"""))
        h.enqueue("POST", "/youtube/v3/comments", E2eHttpHarness.MockResponse.json("""{"id":"reply-comment-1"}"""))
        assertTrue(ctrl.postComment("dQw4w9WgXcQ", "UC1234567890123456789012", "Nice!").isSuccess)
        assertTrue(ctrl.postReply("top-comment-1", "Thanks!").isSuccess)
    }

    @Test
    fun t2_m4_ownerHandleFallback() {
        val parser = InnerTubeSearchRepository(context = null)
        val json = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[{"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"title":{"runs":[{"text":"Handle","navigationEndpoint":{"browseEndpoint":{"browseId":"UC1234567890123456789012"}}}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"@HandleFallback"}}}}}}]}}}}}"""
        val header = parser.parseSearchPage(JSONObject(json), includeSecondaryContents = false).channelHeader!!
        assertEquals("UC1234567890123456789012", header.channelId)
    }

    @Test
    fun t2_m4_rateCommentUnauth() = runTest {
        val h = newHarness()
        val ctrl = newTestController(h)
        assertTrue(ctrl.rateVideo("dQw4w9WgXcQ", "LIKE").isFailure)
        assertTrue(ctrl.postComment("dQw4w9WgXcQ", "UC1234567890123456789012", "Hi").isFailure)
        assertTrue(ctrl.postReply("c1", "Reply").isFailure)
    }

    @Test
    fun t2_m4_rateInvalidValue() = runTest {
        val h = newHarness()
        val auth = FakeAuth(GoogleAccountProfile("u1", "u1@example.com", "User"))
        val ctrl = newTestController(h, auth)
        ctrl.signInWithGoogle()
        assertTrue(ctrl.rateVideo("bad_id", "LIKE").isFailure)
        assertTrue(ctrl.rateVideo("dQw4w9WgXcQ", "superlike").isFailure)
    }

    @Test
    fun t2_m4_chaptersTooShort() {
        assertTrue(YoutubeChapterParser.parse("0:00 Intro\n0:02 Middle").isEmpty())
        assertTrue(YoutubeChapterParser.parse("0:05 Late\n0:20 Mid\n0:40 End").isEmpty())
    }

    @Test
    fun t2_m4_ownerBadAvatarDrop() {
        val parser = InnerTubeSearchRepository(context = null)
        val json = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[{"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"thumbnail":{"thumbnails":[{"url":"javascript:alert(1)","width":88,"height":88}]},"title":{"runs":[{"text":"Safe","navigationEndpoint":{"browseEndpoint":{"browseId":"UC1234567890123456789012"}}}]}}}}}]}}}}}"""
        val header = parser.parseSearchPage(JSONObject(json), includeSecondaryContents = false).channelHeader!!
        assertEquals("", header.avatarUrl)
    }

    // -------------------------------------------------------------------------
    // #15 — MiniPlayerSwipePolicy
    // -------------------------------------------------------------------------

    @Test
    fun t1_m4_miniSwipeDirs() {
        assertEquals(MiniPlayerSwipeAction.EXPAND, MiniPlayerSwipePolicy.resolveSwipeAction(0f, -60f, 100f, 48f))
        assertEquals(MiniPlayerSwipeAction.DISMISS, MiniPlayerSwipePolicy.resolveSwipeAction(0f, 60f, 100f, 48f))
        assertEquals(MiniPlayerSwipeAction.DISMISS, MiniPlayerSwipePolicy.resolveSwipeAction(-120f, 0f, 100f, 48f))
        assertEquals(MiniPlayerSwipeAction.DISMISS, MiniPlayerSwipePolicy.resolveSwipeAction(120f, 0f, 100f, 48f))
    }

    @Test
    fun t2_m4_miniSwipeCancel() {
        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveGestureRelease(2, 0f, -80f, 96f, 48f, cancelled = true))
        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveGestureRelease(0, 150f, -150f, 96f, 48f, cancelled = false))
        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveSwipeAction(20f, -15f, 100f, 48f))
    }

    @Test
    fun t1_m4_miniSwipeReleaseOk() {
        assertEquals(MiniPlayerSwipeAction.EXPAND, MiniPlayerSwipePolicy.resolveGestureRelease(2, 0f, -60f, 96f, 48f, cancelled = false))
        assertEquals(MiniPlayerSwipeAction.DISMISS, MiniPlayerSwipePolicy.resolveGestureRelease(2, 0f, 60f, 96f, 48f, cancelled = false))
        assertEquals(MiniPlayerSwipeAction.DISMISS, MiniPlayerSwipePolicy.resolveGestureRelease(1, -110f, 0f, 96f, 48f, cancelled = false))
    }

    @Test
    fun t2_m4_miniSwipeAxisLock() {
        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveGestureRelease(1, 10f, -90f, 96f, 48f, cancelled = false))
        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveGestureRelease(2, 150f, -10f, 96f, 48f, cancelled = false))
    }

    // -------------------------------------------------------------------------
    // #16 — ShortsPlaybackPolicy & Continuation
    // -------------------------------------------------------------------------

    @Test
    fun t1_m4_shortsRepeatOne() {
        assertEquals(Player.REPEAT_MODE_ONE, ShortsPlaybackPolicy.repeatMode(immersiveShorts = true))
        assertEquals(Player.REPEAT_MODE_OFF, ShortsPlaybackPolicy.repeatMode(immersiveShorts = false))
        assertFalse(ShortsPlaybackPolicy.shouldAdvanceQueueOnEnded(false, immersiveShorts = true, autoNext = true, endedHandled = false))
    }

    @Test
    fun t1_m4_shortsContFlow() = runTest {
        val s0 = sampleShort("s0")
        val s1 = sampleShort("s1")
        val s2 = sampleShort("s2")
        val start = ShortsContinuationState().startSession(s0, listOf(s0, s1), "tok1")
        val (loading, launch) = start.requestContinuation(advanceToFirstNew = true)
        assertTrue(launch)
        val res = loadShortsContinuation(loading.items, loading.continuation) {
            SearchPage(listOf(s2), "tok2")
        }
        val (done, idx) = loading.onContinuationLoaded(loading.generation, res)
        assertEquals(2, idx)
        assertEquals(listOf("s0", "s1", "s2"), done.items.map { it.id })
    }

    @Test
    fun t2_m4_shortsPauseRetry() {
        val s0 = sampleShort("s0")
        val start = ShortsContinuationState().startSession(s0, listOf(s0), "tok1")
        val (loading, _) = start.requestContinuation(advanceToFirstNew = false)
        val (paused, idx) = loading.onContinuationLoaded(loading.generation, ShortsContinuationResult(emptyList(), "tok2", 3))
        assertNull(idx)
        assertTrue(paused.hasError)
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(0, 1, true, false, paused.hasError))
    }

    @Test
    fun t2_m4_shortsSyncGuard() {
        assertTrue(ShortsPlaybackPolicy.isProgrammaticPageSyncPending(3L, 2L, 1, 1, currentPage = 2, settledPage = 2))
        assertFalse(ShortsPlaybackPolicy.isProgrammaticPageSyncPending(3L, 2L, 1, 1, currentPage = 1, settledPage = 1))
    }

    @Test
    fun t1_m4_shortsPrefetchGate() {
        assertTrue(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(currentPage = 3, itemCount = 5, hasMoreShorts = true, isLoadingMore = false, hasError = false))
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(currentPage = 0, itemCount = 5, hasMoreShorts = true, isLoadingMore = false, hasError = false))
    }

    private class FakeAuth(
        private val profile: GoogleAccountProfile? = null,
    ) : GoogleAuthGateway {
        override suspend fun signIn(activityContext: android.content.Context?, filterByAuthorized: Boolean): GoogleSignInResult =
            if (profile != null) GoogleSignInResult.Success(profile) else GoogleSignInResult.NoCredential

        override suspend fun authorizeYouTubeScope(scope: String): AuthTokenResult = AuthTokenResult.Success("tok")
        override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?): AuthTokenResult = AuthTokenResult.Success("tok")
        override suspend fun signOut(currentEmail: String?) = Unit
    }

    private class FakeBrowserStore : BrowserSessionStorage {
        var session: YouTubeBrowserSession? = null
        override fun read(uri: android.net.Uri): YouTubeBrowserSession = throw UnsupportedOperationException()
        override fun read(file: File): YouTubeBrowserSession = throw UnsupportedOperationException()
        override fun save(session: YouTubeBrowserSession) { this.session = session }
        override fun load(): YouTubeBrowserSession? = session
        override fun clear() { session = null }
    }

    private class FakeSubStore : AccountSubscriptionStore {
        override fun replaceYouTubeAccountSubscriptions(accountEmail: String, subscriptions: List<YouTubeSubscription>, syncedAt: Long) = Unit
        override fun setYouTubeAccountSubscription(accountEmail: String, channelId: String, title: String, subscribed: Boolean, syncedAt: Long) = Unit
        override fun clearYouTubeAccountSubscriptions(accountEmail: String) = Unit
    }

    private class FakeMsgStore : AccountMessageStore {
        var msg = ""
        override fun load(): String = msg
        override fun save(message: String) { msg = message }
    }
}
