package com.lowtube.android.e2e

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import com.lowtube.android.Channel as ChannelRoute
import com.lowtube.android.DecoderBenchmark
import com.lowtube.android.Downloads
import com.lowtube.android.Library
import com.lowtube.android.Main
import com.lowtube.android.Player as PlayerRoute
import com.lowtube.android.PlaylistReturnState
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
import com.lowtube.android.data.LocalLibraryPolicy
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackSubtitlePreferences
import com.lowtube.android.data.SearchFilterParams
import com.lowtube.android.data.SettingsTransferRepository
import com.lowtube.android.data.SharedPreferencesAccountPreferencesStore
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserCookie
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeBrowserSessionExpiredException
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.expandQueuedPlaylistOnce
import com.lowtube.android.model.ChannelBrowsePage
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.DownloadRecord
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.captureSubRoutesForPlaylist
import com.lowtube.android.playlistReturnStateToMap
import com.lowtube.android.resolveMiniPlayerActiveVideo
import com.lowtube.android.resolveMiniPlayerDockMode
import com.lowtube.android.resolveNextPlayableQueueEntry
import com.lowtube.android.restoreChannelStackFromPlaylist
import com.lowtube.android.restorePlaylistReturnStateFromMap
import com.lowtube.android.restoreShortsStateFromMap
import com.lowtube.android.restoreVideoItemFromMap
import com.lowtube.android.shortsStateToMap
import com.lowtube.android.ui.channel.ChannelViewModel
import com.lowtube.android.ui.downloads.filterDownloadRecords
import com.lowtube.android.ui.main.ForYouMixer
import com.lowtube.android.ui.main.filterSubscriptionsFeed
import com.lowtube.android.ui.main.resolveVideoCardAction
import com.lowtube.android.ui.playback.MiniPlayerSwipeAction
import com.lowtube.android.ui.playback.MiniPlayerSwipePolicy
import com.lowtube.android.ui.playback.ShortsContinuationResult
import com.lowtube.android.ui.playback.ShortsContinuationState
import com.lowtube.android.ui.playback.ShortsOverlayColors
import com.lowtube.android.ui.playback.ShortsPlaybackPolicy
import com.lowtube.android.ui.playback.YoutubeChapterParser
import com.lowtube.android.ui.playback.loadShortsContinuation
import com.lowtube.android.ui.playback.playbackClipboardUrl
import com.lowtube.android.ui.playback.resolveNextQueueEntrySafely
import com.lowtube.android.ui.theme.DarkColorScheme
import com.lowtube.android.ui.theme.LightColorScheme
import com.lowtube.android.videoItemToMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.modules.EmptySerializersModule
import okhttp3.OkHttpClient
import org.json.JSONException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Tier 5 white-box adversarial hardening suite covering M1-M5 fixes,
 * concurrency races, malformed payloads, state restoration, and invariants.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalSerializationApi::class)
class E2eTier5AdvTest {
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

    private fun httpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    private fun mainDir(): File = listOf(
        File("src/main"),
        File("app/src/main"),
        File("android/app/src/main"),
    ).first { File(it, "res/values/strings.xml").isFile }

    @Test
    fun t5_playerMalJsonAndWatchSrc() {
        val repo = InnerTubeSearchRepository(context = null)
        val payloads = listOf("", "<html>502</html>", "{truncated", "[]", "null")
        payloads.forEach { raw ->
            val err = assertThrows(IOException::class.java) {
                repo.parseJsonObject(raw, "Invalid InnerTube player JSON")
            }
            assertTrue("Cause should be JSONException for '$raw'", err.cause is JSONException)
        }

        val playbackKt = File(mainDir(), "kotlin/com/lowtube/android/ui/playback/PlaybackScreen.kt").readText()
        assertTrue(playbackKt.contains("onSaveLocalWatchLater = {"))
        assertTrue(playbackKt.contains("library.saveToWatchLater("))
        assertTrue(playbackKt.contains("LaunchedEffect(commentsSheetOpen, watchedVideo.id)"))
    }

    @Test
    fun t5_dataApiMalJson() = runTest {
        val h = newHarness()
        val repo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient())
        val malformed = E2eHttpHarness.MockResponse.html("<html>not-json</html>", 200)

        h.enqueue("GET", "/v1/userinfo", malformed)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.userProfile("tok") } }

        h.enqueue("GET", "/youtube/v3/subscriptions", malformed)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.subscriptions("tok") } }

        h.enqueue("GET", "/youtube/v3/playlists", malformed)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.userPlaylists("tok") } }

        h.enqueue("POST", "/youtube/v3/playlists", malformed)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.createPrivatePlaylist("tok", "Mix") } }

        h.enqueue("GET", "/youtube/v3/playlistItems", malformed)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.playlistVideos("tok", "PL12345") } }

        h.enqueue("GET", "/youtube/v3/videos", malformed)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.likedVideos("tok") } }

        h.enqueue("GET", "/youtube/v3/videos/getRating", malformed)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { repo.videoRating("tok", "dQw4w9WgXcQ") } }

        h.enqueue("GET", "/youtube/v3/subscriptions", malformed)
        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking { repo.setSubscription("tok", "UC1234567890123456789012", false) }
        }
    }

    @Test
    fun t5_historyMalJson() = runTest {
        val h = newHarness()
        val cfgHtml = E2eFixtures.ytcfgHtml(loggedIn = true)
        h.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(cfgHtml))
        h.enqueue("POST", "/youtubei/v1/browse", E2eHttpHarness.MockResponse.html("<html>bad-browse</html>"))
        val repo = YouTubeAccountHistoryRepository(
            baseUrl = h.baseUrl(),
            client = httpClient(),
            pageParser = InnerTubeSearchRepository(context = null),
            nowMs = { 1_700_000_000_000L },
        )
        val err = assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking { repo.page("tok-1") }
        }
        assertTrue(
            "Unexpected cause chain: " + generateSequence<Throwable>(err) { it.cause }
                .joinToString(" -> ") { "${it::class.java.name}(${it.message})" },
            generateSequence<Throwable>(err) { it.cause }.any { it is JSONException },
        )
    }

    @Test
    fun t5_authSignOutRaces() = runTest {
        val h = newHarness()
        val signInGate = CompletableDeferred<GoogleSignInResult>()
        val auth = object : GoogleAuthGateway {
            override suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean) = signInGate.await()
            override suspend fun authorizeYouTubeScope(scope: String) = AuthTokenResult.Success("tok")
            override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?) = AuthTokenResult.Success("tok")
            override suspend fun signOut(currentEmail: String?) = Unit
        }
        val browserStore = FakeBrowserStore()
        val prefs = InMemoryAccountPreferencesStore()
        val cfgHtml = E2eFixtures.ytcfgHtml(loggedIn = true)
        val ctrl = AccountSessionController(
            authGateway = auth,
            dataApiRepo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient()),
            accountHistoryRepo = YouTubeAccountHistoryRepository(h.baseUrl(), httpClient(), InnerTubeSearchRepository(null)),
            browserSessionStore = browserStore,
            libraryRepo = FakeSubStore(),
            messageStore = FakeMsgStore(),
            preferencesStore = prefs,
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = Dispatchers.Unconfined,
            nowSeconds = { 1_700_000_000L },
        )

        // Race 1: signInWithGoogle vs signOut()
        val signInJob = async(start = CoroutineStart.UNDISPATCHED) { ctrl.signInWithGoogle() }
        ctrl.signOut()
        signInGate.complete(GoogleSignInResult.Success(GoogleAccountProfile("u1", "race@example.com", "Race")))
        val signInRes = signInJob.await()
        assertTrue(signInRes.isFailure)
        assertEquals("", ctrl.state.value.googleEmail)
        assertEquals("", prefs.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL))
        assertFalse(ctrl.state.value.googleSignInBusy)

        // Race 2: importBrowserSession vs signOut() when /browse succeeds after signOut
        val session = YouTubeBrowserSession(
            cookies = listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sapi123", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "login123", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SID", "sid123", 1_900_000_000L, true),
            ),
        )
        val enteredBrowse = CountDownLatch(1)
        val releaseBrowse = CountDownLatch(1)
        h.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(cfgHtml))
        h.setHandler("POST", "/youtubei/v1/browse") {
            enteredBrowse.countDown()
            releaseBrowse.await(5, TimeUnit.SECONDS)
            E2eHttpHarness.MockResponse.json("""{"responseContext":{}}""")
        }
        val raceHistory = YouTubeAccountHistoryRepository(h.baseUrl(), httpClient(), InnerTubeSearchRepository(null))
        val gateAuth = object : GoogleAuthGateway by auth {
            override suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean) =
                GoogleSignInResult.NoCredential
        }
        val ctrl2 = AccountSessionController(
            authGateway = gateAuth,
            dataApiRepo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient()),
            accountHistoryRepo = raceHistory,
            browserSessionStore = browserStore,
            libraryRepo = FakeSubStore(),
            messageStore = FakeMsgStore(),
            preferencesStore = prefs,
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = Dispatchers.IO,
            nowSeconds = { 1_700_000_000L },
        )
        val importJob = async(Dispatchers.IO) { ctrl2.importBrowserSession(session) }
        assertTrue("Expected /browse verification request to enter handler", enteredBrowse.await(5, TimeUnit.SECONDS))
        ctrl2.signOut()
        releaseBrowse.countDown()
        val importRes = importJob.await()
        assertTrue(importRes.isFailure)
        assertFalse(ctrl2.state.value.browserSessionConnected)
        assertNull(browserStore.load())
    }

    @Test
    fun t5_chanRapidReloadOrder() = runTest {
        val gate1 = CompletableDeferred<ChannelBrowsePage>()
        val gate2 = CompletableDeferred<ChannelBrowsePage>()
        var calls = 0
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun loadChannelTab(
                input: String,
                tab: ChannelTabKind?,
                tabEndpoint: ChannelTabEndpoint?,
                continuation: String?,
                language: String,
            ): ChannelBrowsePage {
                calls++
                return when (calls) {
                    1 -> ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@demo",
                        header = ChannelHeader("UC1234567890123456789012", "Demo"),
                        activeTab = ChannelTabKind.VIDEOS,
                        tabs = emptyList(),
                        items = listOf(VideoItem("v1", "V1", url = "https://www.youtube.com/watch?v=v1")),
                        continuation = "tok-1",
                    )
                    2 -> gate1.await()
                    else -> gate2.await()
                }
            }
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@demo/videos", "en")
        vm.loadMore("en")
        assertTrue(vm.state.value.currentTabState.loadingMore)

        // Rapid retryTab cancels active loadMore and must clear loadingMore before overwriting inFlightGenerations
        vm.retryTab("en")
        assertFalse(vm.state.value.currentTabState.loadingMore)
        assertTrue(vm.state.value.currentTabState.loading)
        gate1.complete(
            ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/@demo",
                header = ChannelHeader("UC1234567890123456789012", "Demo"),
                activeTab = ChannelTabKind.VIDEOS,
                tabs = emptyList(),
                items = listOf(VideoItem("stale", "Stale", url = "https://www.youtube.com/watch?v=stale")),
            ),
        )
        gate2.complete(
            ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/@demo",
                header = ChannelHeader("UC1234567890123456789012", "Demo"),
                activeTab = ChannelTabKind.VIDEOS,
                tabs = emptyList(),
                items = listOf(VideoItem("fresh", "Fresh", url = "https://www.youtube.com/watch?v=fresh")),
            ),
        )
        assertFalse(vm.state.value.currentTabState.loading)
        assertFalse(vm.state.value.currentTabState.loadingMore)
        assertEquals(listOf("fresh"), vm.state.value.currentTabState.items.map { it.id })
    }

    @Test
    fun t5_videoItemSaverRt() {
        val full = VideoItem(
            id = "dQw4w9WgXcQ",
            title = "Full Item",
            channel = "Creator",
            channelId = "UC1234567890123456789012",
            published = "2026-10-01",
            duration = "4:20",
            kind = "video",
            liveStatus = "none",
            thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            publishedAtMs = 1_700_000_000_000L,
            channelAvatarUrl = "https://yt3.ggpht.com/avatar",
            description = "0:00 Intro\n0:15 Middle\n0:30 End",
            viewCount = 987_654L,
            playlistItemId = "PLITEM_01",
            playlistPosition = 7,
        )
        val restored = restoreVideoItemFromMap(videoItemToMap(full))
        assertEquals(full, restored)
        assertTrue(videoItemToMap(null).isEmpty())
        assertNull(restoreVideoItemFromMap(emptyMap()))
        assertNull(restoreVideoItemFromMap(mapOf("id" to "   ", "title" to "T", "url" to "U")))
        assertNull(restoreVideoItemFromMap(mapOf("id" to "v1", "url" to "U")))
        assertNull(restoreVideoItemFromMap(mapOf("id" to "v1", "title" to "T")))

        val coerced = restoreVideoItemFromMap(
            mapOf(
                "id" to "v1",
                "title" to "T",
                "url" to "https://www.youtube.com/watch?v=v1",
                "viewCount" to "bad-type",
                "playlistPosition" to "bad-type",
                "description" to 42,
            ),
        )!!
        assertEquals(0L, coerced.viewCount)
        assertEquals(-1, coerced.playlistPosition)
        assertEquals("", coerced.description)
    }

    @Test
    fun t5_transferValidation() {
        val base = SettingsTransferRepository.Snapshot(
            language = "en",
            darkTheme = true,
            discoveryTopic = "tech",
            discoveryLanguage = "any",
            maxHeight = 720,
            h264Only = true,
            fps30Only = true,
            audioOnly = false,
            autoEnableSubtitles = false,
            preferredSubtitleLanguage = "auto",
            doubleTapSeekSeconds = 10,
            pauseWatchHistory = false,
        )
        val badPayloads = listOf(
            "",
            "{bad-json",
            "[]",
            """{"Height":720.0}""",
            """{"DoubleTapSeekSeconds":10.0}""",
            """{"DoubleTapSeekSeconds":7}""",
            """{"DoubleTapSeekSeconds":-5}""",
            """{"SubtitleLanguage":"zz"}""",
            """{"AutoSubtitles":"yes"}""",
            """{"PauseWatchHistory":1}""",
            """{"Height":9999}""",
        )
        badPayloads.forEach { raw ->
            assertThrows("Expected failure for $raw", IllegalArgumentException::class.java) {
                SettingsTransferRepository.decode(raw, base)
            }
        }
        listOf(5, 10, 15, 30).forEach { step ->
            val snap = base.copy(doubleTapSeekSeconds = step, autoEnableSubtitles = true, preferredSubtitleLanguage = "uk", pauseWatchHistory = true)
            assertEquals(snap, SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), base))
        }
        assertEquals("auto", PlaybackSubtitlePreferences.fromStoredValues(true, "invalid-lang").preferredLanguage)
        assertEquals(10, DoubleTapSeekOptions.normalize(999))
    }

    @Test
    fun t5_policyBoundaries() {
        assertNull(DownloadRepository.decodeDownloadVideo(""))
        assertNull(DownloadRepository.decodeDownloadVideo("{"))
        assertNull(DownloadRepository.decodeDownloadVideo("""{"id":"1"}"""))
        assertTrue(filterDownloadRecords(emptyList(), "unknown", "unknown").isEmpty())
        assertTrue(filterSubscriptionsFeed(emptyList(), "ch", "cat", "shorts", emptyMap()).isEmpty())
        assertNull(resolveVideoCardAction(VideoItem("x", "X", kind = "unavailable", url = ""), {}, {}))
        assertNull(SearchFilterParams.encode("unknown", "unknown", "unknown", "unknown"))
        assertTrue(YoutubeChapterParser.parse("0:00 A\n0:05 B\n0:20 C").isEmpty())
        assertTrue(ForYouMixer.blend(emptyList(), emptyList(), limit = 0).isEmpty())
        assertNull(resolveMiniPlayerActiveVideo(VideoItem("v", "V", url = "u"), PlayerRoute, false))
        assertFalse(resolveMiniPlayerDockMode(false, true, 80.dp).active)
    }

    @Test
    fun t5_i18nEqNavKey() {
        val res = File(mainDir(), "res")
        val factory = DocumentBuilderFactory.newInstance()
        val placeholderRegex = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[bBhHsScCdoxXeEfgGaAtT%]")

        fun loadStrings(folder: String): Map<String, String> {
            val doc = factory.newDocumentBuilder().parse(File(res, "$folder/strings.xml"))
            val nodes = doc.getElementsByTagName("string")
            val out = LinkedHashMap<String, String>(nodes.length)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i)
                val name = el.attributes.getNamedItem("name").nodeValue
                out[name] = el.textContent.orEmpty()
            }
            return out
        }

        val en = loadStrings("values")
        val uk = loadStrings("values-uk")
        val ru = loadStrings("values-ru")
        assertEquals(en.keys, uk.keys)
        assertEquals(en.keys, ru.keys)
        en.forEach { (key, enVal) ->
            val enArgs = placeholderRegex.findAll(enVal).map { it.value }.toList()
            val ukArgs = placeholderRegex.findAll(uk.getValue(key)).map { it.value }.toList()
            val ruArgs = placeholderRegex.findAll(ru.getValue(key)).map { it.value }.toList()
            assertEquals("UK placeholder mismatch for $key", enArgs, ukArgs)
            assertEquals("RU placeholder mismatch for $key", enArgs, ruArgs)
        }

        val eqRegex = Regex("(?i)\\bequalizer\\b|audioeffect|eq_band|bass_boost")
        File(mainDir(), "kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            assertFalse("EQ hit in ${f.name}", eqRegex.containsMatchIn(f.readText()))
        }
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            assertFalse("EQ hit in $folder", eqRegex.containsMatchIn(File(res, "$folder/strings.xml").readText()))
        }

        val routes: List<NavKey> = listOf(
            Main, Settings, Library, Queue, Downloads, DecoderBenchmark, PlayerRoute,
            ChannelRoute("https://www.youtube.com/@adv"),
        )
        assertEquals(8, routes.distinct().size)
        val original = ChannelRoute("https://www.youtube.com/@adv/shorts")
        var encodedUrl = ""
        ChannelRoute.serializer().serialize(
            object : AbstractEncoder() {
                override val serializersModule = EmptySerializersModule()
                override fun encodeString(value: String) { encodedUrl = value }
            },
            original,
        )
        val decoded = ChannelRoute.serializer().deserialize(
            object : AbstractDecoder() {
                private var idx = 0
                override val serializersModule = EmptySerializersModule()
                override fun decodeElementIndex(descriptor: SerialDescriptor) =
                    if (idx == 0) idx++ else CompositeDecoder.DECODE_DONE
                override fun decodeString() = encodedUrl
            },
        )
        assertEquals(original, decoded)
    }

    @Test
    fun t5_shortsAndPlaylistNav() {
        val s1 = VideoItem("s01", "Short 1", kind = "shorts", url = "https://www.youtube.com/shorts/s01")
        val s2 = VideoItem("s02", "Short 2", kind = "shorts", url = "https://www.youtube.com/shorts/s02")
        val original = ShortsContinuationState(
            items = listOf(s1, s2),
            currentIndex = 1,
            continuation = "tok-next",
            isLoadingMore = true,
            hasError = true,
            pendingAdvanceToFirstNew = true,
            generation = 4,
        )
        val restored = restoreShortsStateFromMap(shortsStateToMap(original))
        assertEquals(listOf(s1, s2), restored.items)
        assertEquals(1, restored.currentIndex)
        assertEquals("tok-next", restored.continuation)
        assertTrue(restored.hasError)
        assertEquals(4, restored.generation)
        assertFalse(restored.isLoadingMore)
        assertFalse(restored.pendingAdvanceToFirstNew)

        val large = (0 until 75).map { idx ->
            VideoItem("s$idx", "Short $idx", kind = "shorts", url = "https://www.youtube.com/shorts/s$idx")
        }
        val windowed = restoreShortsStateFromMap(
            shortsStateToMap(ShortsContinuationState(items = large, currentIndex = 60, continuation = "tok-big")),
        )
        assertEquals(50, windowed.items.size)
        assertEquals("s60", windowed.items[windowed.currentIndex].id)

        val clamped = restoreShortsStateFromMap(
            mapOf("items" to listOf(videoItemToMap(s1)), "currentIndex" to 999, "continuation" to "   "),
        )
        assertEquals(0, clamped.currentIndex)
        assertNull(clamped.continuation)
        assertEquals(ShortsContinuationState(), restoreShortsStateFromMap(emptyMap()))

        val chA = ChannelRoute("https://www.youtube.com/@alpha")
        val chB = ChannelRoute("https://www.youtube.com/@beta")
        val encoded = captureSubRoutesForPlaylist(listOf(Main, chA, chB))
        val targetStack = mutableListOf<NavKey>(Main)
        assertTrue(restoreChannelStackFromPlaylist(targetStack, encoded + listOf("channel:", "unknown")))
        assertEquals(listOf<NavKey>(Main, chA, chB), targetStack)
        assertFalse(restoreChannelStackFromPlaylist(mutableListOf(Main), listOf("invalid")))

        assertEquals("https://www.youtube.com/shorts/s01", playbackClipboardUrl(s1))
        val vid = VideoItem("dQw4w9WgXcQ", "Reg", kind = "video", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", playbackClipboardUrl(vid))
    }

    @Test
    fun t5_shortsWindowBounds() {
        val items100 = (0 until 100).map { idx ->
            VideoItem("s$idx", "Short $idx", kind = "shorts", url = "https://www.youtube.com/shorts/s$idx")
        }
        val expectedRestoredIndices = mapOf(
            0 to 0,
            24 to 24,
            25 to 25,
            49 to 25,
            50 to 25,
            75 to 25,
            99 to 49,
        )
        expectedRestoredIndices.forEach { (idx, expectedIdx) ->
            val saved = shortsStateToMap(ShortsContinuationState(items = items100, currentIndex = idx, continuation = "tok"))
            val restored = restoreShortsStateFromMap(saved)
            assertEquals("size for idx=$idx", 50, restored.items.size)
            assertEquals("restoredIdx for idx=$idx", expectedIdx, restored.currentIndex)
            assertEquals("id for idx=$idx", "s$idx", restored.items[restored.currentIndex].id)
        }

        val negRestored = restoreShortsStateFromMap(
            shortsStateToMap(ShortsContinuationState(items = items100, currentIndex = -3, continuation = "tok")),
        )
        assertEquals(50, negRestored.items.size)
        assertEquals(0, negRestored.currentIndex)
        assertEquals("s0", negRestored.items[0].id)

        val emptyWithToken = restoreShortsStateFromMap(
            shortsStateToMap(ShortsContinuationState(items = emptyList(), currentIndex = -1, continuation = "tok-e", hasError = true, generation = 2)),
        )
        assertTrue(emptyWithToken.items.isEmpty())
        assertEquals(-1, emptyWithToken.currentIndex)
        assertEquals("tok-e", emptyWithToken.continuation)
        assertTrue(emptyWithToken.hasError)
        assertEquals(2, emptyWithToken.generation)
    }

    @Test
    fun t5_queueExpandAndPeek() = runTest {
        val pl = VideoItem("PL1", "List", kind = "playlist", url = "https://www.youtube.com/playlist?list=PL1")
        val v1 = VideoItem("v1234567890", "Video 1", kind = "video", url = "https://www.youtube.com/watch?v=v1234567890")
        val queue = mutableListOf(QueueEntry(10L, pl))
        var expandCount = 0

        val resolved = resolveNextPlayableQueueEntry(
            headEntry = { queue.firstOrNull() },
            loadPage = { SearchPage(listOf(v1), null) },
            expandEntry = { rowId, items, _ ->
                queue.removeAll { it.rowId == rowId }
                items.forEachIndexed { i, item -> queue.add(i, QueueEntry(20L + i, item)) }
            },
            onExpanded = { expandCount++ },
        )
        assertEquals(v1.id, resolved?.video?.id)
        assertEquals(1, expandCount)

        // 3-page bound stops if playlist never yields a video
        val boundedQueue = mutableListOf(QueueEntry(1L, pl, continuation = "c0"))
        var pagesFetched = 0
        val boundedResult = resolveNextPlayableQueueEntry(
            maxPages = 3,
            headEntry = { boundedQueue.firstOrNull() },
            loadPage = {
                pagesFetched++
                SearchPage(emptyList(), "c$pagesFetched")
            },
            expandEntry = { rowId, _, nextCont ->
                boundedQueue[0] = QueueEntry(rowId, pl, continuation = nextCont.orEmpty())
            },
        )
        assertEquals(3, pagesFetched)
        assertNull(boundedResult)

        // expandQueuedPlaylistOnce returns true for first page and false for continuation page
        var expandedRow = -1L
        assertTrue(
            expandQueuedPlaylistOnce(
                entry = QueueEntry(5L, pl, continuation = ""),
                loadPage = { SearchPage(listOf(v1), "c1") },
                expandEntry = { rowId, _, _ -> expandedRow = rowId },
            ),
        )
        assertEquals(5L, expandedRow)
        assertFalse(
            expandQueuedPlaylistOnce(
                entry = QueueEntry(5L, pl, continuation = "c1"),
                loadPage = { SearchPage(listOf(v1), null) },
                expandEntry = { _, _, _ -> },
            ),
        )

        // resolveNextQueueEntrySafely absorbs IOException and rethrows CancellationException
        assertNull(resolveNextQueueEntrySafely { throw IOException("offline") })
        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking {
                resolveNextQueueEntrySafely { throw CancellationException("cancelled") }
            }
        }
    }

    @Test
    fun t5_playlistReturnReset() {
        val chA = ChannelRoute("https://www.youtube.com/@alpha")
        val chB = ChannelRoute("https://www.youtube.com/@beta")
        val backStack = mutableListOf<NavKey>(Main, chA, chB)
        var popCalls = 0
        val popEntry: () -> Unit = {
            popCalls++
            backStack.removeLastOrNull()
        }

        var state = PlaylistReturnState(mainTab = "home")
        state = state.onOpenPlaylistFromChannel(backStack = backStack, popEntry = popEntry)
        assertEquals(2, popCalls)
        assertEquals(listOf<NavKey>(Main), backStack)
        assertEquals("search", state.mainTab)
        assertEquals("home", state.playlistReturnMainTab)
        assertEquals(listOf("channel:https://www.youtube.com/@alpha", "channel:https://www.youtube.com/@beta"), state.playlistReturnStack)
        assertTrue(state.handlesBack(backStack))

        // Switching to "search" preserves playlistReturnStack and playlistReturnMainTab
        state = state.onSelectedTabChanged("search")
        assertEquals("search", state.mainTab)
        assertEquals("home", state.playlistReturnMainTab)
        assertTrue(state.playlistReturnStack.isNotEmpty())

        // Bundle save/restore round-trip preserves full PlaylistReturnState
        val savedMap = playlistReturnStateToMap(state)
        val restored = restorePlaylistReturnStateFromMap(savedMap)
        assertEquals(state, restored)
        assertEquals(PlaylistReturnState(), restorePlaylistReturnStateFromMap(emptyMap()))

        // Back 1 -> restores Channel(A), Channel(B) without invoking popEntry
        val (afterRestore, handledRestore) = restored.navigateBack(backStack = backStack, popEntry = popEntry)
        state = afterRestore
        assertTrue(handledRestore)
        assertEquals(2, popCalls)
        assertEquals(listOf<NavKey>(Main, chA, chB), backStack)
        assertTrue(state.playlistReturnStack.isEmpty())
        assertEquals("home", state.playlistReturnMainTab)

        // Back 2 & 3 -> pops back to Main via popEntry and restores "home" tab
        val (afterBack2, handledBack2) = state.navigateBack(backStack = backStack, popEntry = popEntry)
        state = afterBack2
        assertTrue(handledBack2)
        assertEquals(3, popCalls)
        assertEquals(listOf<NavKey>(Main, chA), backStack)
        val (afterBack3, handledBack3) = state.navigateBack(backStack = backStack, popEntry = popEntry)
        state = afterBack3
        assertTrue(handledBack3)
        assertEquals(4, popCalls)
        assertEquals(listOf<NavKey>(Main), backStack)
        assertEquals("home", state.mainTab)
        assertEquals("", state.playlistReturnMainTab)
        assertFalse(state.handlesBack(backStack))

        // Re-open playlist from Channel(A), then reset via onResetPlaylistReturn() -> Back must NOT restore Channel(A)
        backStack.add(chA)
        state = state.onSelectedTabChanged("subscriptions")
            .onOpenPlaylistFromChannel(backStack = backStack, popEntry = popEntry)
        assertEquals(5, popCalls)
        assertTrue(state.handlesBack(backStack))
        state = state.onResetPlaylistReturn().onSelectedTabChanged("search")
        assertFalse(state.handlesBack(backStack))
        assertTrue(state.playlistReturnStack.isEmpty())
        assertEquals("", state.playlistReturnMainTab)
        assertEquals("search", state.mainTab)
        val (afterResetBack, handledResetBack) = state.navigateBack(backStack = backStack, popEntry = popEntry)
        state = afterResetBack
        assertFalse(handledResetBack)
        assertEquals(5, popCalls)

        // Switching to another main tab also clears playlist return state
        backStack.add(chA)
        state = state.onSelectedTabChanged("home")
            .onOpenPlaylistFromChannel(backStack = backStack, popEntry = popEntry)
        assertEquals(6, popCalls)
        state = state.onSelectedTabChanged("profile")
        assertFalse(state.handlesBack(backStack))
        assertEquals("profile", state.mainTab)
        assertTrue(state.playlistReturnStack.isEmpty())
        assertEquals("", state.playlistReturnMainTab)

        // onOpenSettings / onOpenLibrary capture returnMainTab and navigateBack restores it on Main
        state = state.onOpenSettings("subscriptions").copy(mainTab = "settings")
        backStack.add(Settings)
        val (afterSettingsBack, handledSettingsBack) = state.navigateBack(backStack = backStack, popEntry = popEntry)
        state = afterSettingsBack
        assertTrue(handledSettingsBack)
        assertEquals(7, popCalls)
        assertEquals("subscriptions", state.mainTab)

        state = state.onOpenLibrary("profile").copy(mainTab = "library")
        backStack.add(Library)
        val (afterLibraryBack, handledLibraryBack) = state.navigateBack(backStack = backStack, popEntry = popEntry)
        state = afterLibraryBack
        assertTrue(handledLibraryBack)
        assertEquals(8, popCalls)
        assertEquals("profile", state.mainTab)

        // Corrupted return token clears stale return state cleanly without false handling
        val staleState = PlaylistReturnState(
            mainTab = "search",
            playlistReturnStack = listOf("corrupt:token"),
            playlistReturnMainTab = "home",
        )
        val (afterCorruptBack, handledCorruptBack) = staleState.navigateBack(backStack = backStack, popEntry = popEntry)
        assertFalse(handledCorruptBack)
        assertTrue(afterCorruptBack.playlistReturnStack.isEmpty())
        assertEquals("", afterCorruptBack.playlistReturnMainTab)
        assertEquals(8, popCalls)
    }

    @Test
    fun t5_localLibraryPolicy() {
        val valid = VideoItem("dQw4w9WgXcQ", "Valid", kind = "video", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        LocalLibraryPolicy.validatePlayNextVideo(valid)
        listOf(
            valid.copy(id = ""),
            valid.copy(url = ""),
            valid.copy(kind = "playlist"),
            valid.copy(kind = "unavailable"),
            valid.copy(kind = "channel"),
        ).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) {
                LocalLibraryPolicy.validatePlayNextVideo(invalid)
            }
        }

        val queueIds = mutableListOf(10L, 20L, 30L)
        assertEquals(0, LocalLibraryPolicy.moveQueueIdToTop(queueIds, 99L))
        assertEquals(1, LocalLibraryPolicy.moveQueueIdToTop(queueIds, 10L))
        assertEquals(2, LocalLibraryPolicy.moveQueueIdToTop(queueIds, 30L))
        assertEquals(listOf(30L, 10L, 20L), queueIds)

        LocalLibraryPolicy.requirePlaylistCapacity(LocalLibraryRepository.MAX_ITEMS_PER_PLAYLIST - 1)
        assertThrows(IllegalArgumentException::class.java) {
            LocalLibraryPolicy.requirePlaylistCapacity(LocalLibraryRepository.MAX_ITEMS_PER_PLAYLIST)
        }

        val prefs = InMemoryPrefs()
        assertFalse(LocalLibraryPolicy.isWatchHistoryPaused(prefs))
        LocalLibraryPolicy.setWatchHistoryPaused(prefs, true)
        assertTrue(LocalLibraryPolicy.isWatchHistoryPaused(prefs))
        assertFalse(LocalLibraryPolicy.canRecordWatchProgress(true, 1L, 1L, valid, 5_000L, 10_000L, false))
        assertTrue(LocalLibraryPolicy.canRecordWatchProgress(false, 1L, 1L, valid, 5_000L, 10_000L, false))
        assertFalse(LocalLibraryPolicy.canRecordWatchProgress(false, 1L, 2L, valid, 5_000L, 10_000L, false))
    }

    @Test
    fun t5_histEndpointsMalJson() = runTest {
        val h = newHarness()
        val cfgHtml = E2eFixtures.ytcfgHtml(loggedIn = true)
        h.setHandler("GET", "/") { E2eHttpHarness.MockResponse.html(cfgHtml) }
        val badHtml = E2eHttpHarness.MockResponse.html("<html>bad-json</html>")
        h.setHandler("POST", "/youtubei/v1/browse") { badHtml }
        h.setHandler("POST", "/youtubei/v1/subscription/subscribe") { badHtml }
        h.setHandler("POST", "/youtubei/v1/browse/edit_playlist") { badHtml }
        h.setHandler("POST", "/youtubei/v1/next") { badHtml }

        val repo = YouTubeAccountHistoryRepository(
            baseUrl = h.baseUrl(),
            client = httpClient(),
            pageParser = InnerTubeSearchRepository(context = null),
            nowMs = { 1_700_000_000_000L },
        )
        val session = YouTubeBrowserSession(
            cookies = listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sapi123", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "login123", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SID", "sid123", 1_900_000_000L, true),
            ),
        )

        fun assertJsonIo(block: suspend () -> Unit) {
            val err = assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking { block() }
            }
            assertTrue(
                "Expected JSONException in cause chain",
                generateSequence<Throwable>(err) { it.cause }.any { it is JSONException },
            )
        }

        assertJsonIo { repo.home(session) }
        assertJsonIo { repo.home("oauth-tok") }
        assertJsonIo { repo.watchLater(session) }
        assertJsonIo { repo.likedVideos(session) }
        assertJsonIo { repo.likedVideos("oauth-tok") }
        assertJsonIo { repo.playlists(session) }
        assertJsonIo { repo.playlistVideos(session, "PL1234567890") }
        assertJsonIo { repo.subscriptions(session) }
        assertJsonIo { repo.changeSubscription(session, "UC1234567890123456789012", true) }
        assertJsonIo { repo.editWatchLater(session, "dQw4w9WgXcQ", true) }
        assertJsonIo { repo.rateVideo(session, "dQw4w9WgXcQ", "LIKE") }

        val nextWithLike = """
            {
              "endpointWrapper": {
                "commandMetadata": { "webCommandMetadata": { "apiUrl": "/youtubei/v1/like/like" } },
                "likeEndpoint": { "target": { "videoId": "dQw4w9WgXcQ" } }
              }
            }
        """.trimIndent()
        h.setHandler("POST", "/youtubei/v1/next") { E2eHttpHarness.MockResponse.json(nextWithLike) }
        h.setHandler("POST", "/youtubei/v1/like/like") { badHtml }
        assertJsonIo { repo.rateVideo(session, "dQw4w9WgXcQ", "LIKE") }
    }

    @Test
    fun t5_isoDurArabicLocale() {
        val h = newHarness()
        val dataRepo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient())
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            assertEquals("1:30", dataRepo.formatIsoDuration("PT90S"))
            assertEquals("1:01:05", dataRepo.formatIsoDuration("PT3665S"))
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun t5_darkLightContrastAa() {
        fun lum(color: Color): Double {
            fun ch(v: Float): Double {
                val d = v.toDouble()
                return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * ch(color.red) + 0.7152 * ch(color.green) + 0.0722 * ch(color.blue)
        }

        fun ratio(fg: Color, bg: Color): Double {
            val l1 = lum(fg)
            val l2 = lum(bg)
            return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
        }

        val darkPairs = listOf(
            "dark primary/surface" to (DarkColorScheme.primary to DarkColorScheme.surface),
            "dark primary/surfaceContainer" to (DarkColorScheme.primary to DarkColorScheme.surfaceContainer),
            "dark primary/surfaceContainerLow" to (DarkColorScheme.primary to DarkColorScheme.surfaceContainerLow),
            "dark primary/surfaceContainerHigh" to (DarkColorScheme.primary to DarkColorScheme.surfaceContainerHigh),
            "dark primary/surfaceContainerHighest" to (DarkColorScheme.primary to DarkColorScheme.surfaceContainerHighest),
            "dark primary/surfaceVariant" to (DarkColorScheme.primary to DarkColorScheme.surfaceVariant),
            "dark primary/secondaryContainer" to (DarkColorScheme.primary to DarkColorScheme.secondaryContainer),
            "dark tertiary/surfaceVariant" to (DarkColorScheme.tertiary to DarkColorScheme.surfaceVariant),
            "dark onSurface/surfaceContainer" to (DarkColorScheme.onSurface to DarkColorScheme.surfaceContainer),
            "dark onSurface/surfaceContainerHighest" to (DarkColorScheme.onSurface to DarkColorScheme.surfaceContainerHighest),
            "dark onSurfaceVariant/surfaceContainerLow" to (DarkColorScheme.onSurfaceVariant to DarkColorScheme.surfaceContainerLow),
            "dark onSurfaceVariant/surfaceContainerHighest" to (DarkColorScheme.onSurfaceVariant to DarkColorScheme.surfaceContainerHighest),
            "dark onSecondaryContainer/secondaryContainer" to (DarkColorScheme.onSecondaryContainer to DarkColorScheme.secondaryContainer),
        )
        val lightPairs = listOf(
            "light primary/surface" to (LightColorScheme.primary to LightColorScheme.surface),
            "light primary/surfaceContainer" to (LightColorScheme.primary to LightColorScheme.surfaceContainer),
            "light primary/surfaceContainerLow" to (LightColorScheme.primary to LightColorScheme.surfaceContainerLow),
            "light primary/surfaceContainerHigh" to (LightColorScheme.primary to LightColorScheme.surfaceContainerHigh),
            "light primary/surfaceContainerHighest" to (LightColorScheme.primary to LightColorScheme.surfaceContainerHighest),
            "light primary/surfaceVariant" to (LightColorScheme.primary to LightColorScheme.surfaceVariant),
            "light primary/secondaryContainer" to (LightColorScheme.primary to LightColorScheme.secondaryContainer),
            "light tertiary/surfaceVariant" to (LightColorScheme.tertiary to LightColorScheme.surfaceVariant),
            "light onSurface/surfaceContainer" to (LightColorScheme.onSurface to LightColorScheme.surfaceContainer),
            "light onSurfaceVariant/surfaceContainerLow" to (LightColorScheme.onSurfaceVariant to LightColorScheme.surfaceContainerLow),
        )
        val shortsPairs = listOf(
            "shorts activeAccent/black" to (ShortsOverlayColors.activeAccent to Color.Black),
            "shorts followControl/black" to (ShortsOverlayColors.followControl to Color.Black),
            "shorts followControl/scrimOverWhite" to (ShortsOverlayColors.followControl to Color(0xFF383838)),
        )
        (darkPairs + lightPairs + shortsPairs).forEach { (label, pair) ->
            val r = ratio(pair.first, pair.second)
            assertTrue("$label contrast $r < 4.5", r >= 4.5)
        }
        assertTrue(
            "regression guard: LightColorScheme.primary on black must stay < 4.5",
            ratio(LightColorScheme.primary, Color.Black) < 4.5,
        )
    }

    @Test
    fun t5_isoDurAndBlankCont() {
        val h = newHarness()
        val dataRepo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient())
        assertEquals("1:30", dataRepo.formatIsoDuration("PT90S"))
        assertEquals("1:01:05", dataRepo.formatIsoDuration("PT3665S"))
        assertEquals("", dataRepo.formatIsoDuration("PT0S"))
        assertEquals("", dataRepo.formatIsoDuration("PT99999999999999999999H"))
        assertEquals("", dataRepo.formatIsoDuration("not-iso"))

        val searchRepo = InnerTubeSearchRepository(context = null)
        val json = org.json.JSONObject(
            """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [
                    { "nextContinuationData": { "continuation": "valid-tok-1" } },
                    { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "   " } } } }
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        val page = searchRepo.parseSearchPage(json)
        assertEquals("valid-tok-1", page.continuation)
    }

    @Test
    fun t5_chanFetchTabRace() = runTest {
        val gate1 = CompletableDeferred<ChannelBrowsePage>()
        val gate2 = CompletableDeferred<ChannelBrowsePage>()
        var calls = 0
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun loadChannelTab(
                input: String,
                tab: ChannelTabKind?,
                tabEndpoint: ChannelTabEndpoint?,
                continuation: String?,
                language: String,
            ): ChannelBrowsePage {
                calls++
                return if (calls == 1) gate1.await() else gate2.await()
            }
        }
        val vm = ChannelViewModel(repo)
        vm.loadChannel("https://www.youtube.com/@demo/videos", "en")
        assertTrue(vm.state.value.currentTabState.loading)
        vm.retryTab("en")
        assertTrue(vm.state.value.currentTabState.loading)
        gate1.complete(
            ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/@demo",
                header = null,
                activeTab = ChannelTabKind.VIDEOS,
                tabs = emptyList(),
                items = listOf(VideoItem("stale", "Stale", url = "https://www.youtube.com/watch?v=stale")),
            ),
        )
        gate2.complete(
            ChannelBrowsePage(
                channelId = "UC1234567890123456789012",
                canonicalUrl = "https://www.youtube.com/@demo",
                header = null,
                activeTab = ChannelTabKind.VIDEOS,
                tabs = emptyList(),
                items = listOf(VideoItem("fresh", "Fresh", url = "https://www.youtube.com/watch?v=fresh")),
            ),
        )
        assertFalse(vm.state.value.currentTabState.loading)
        assertEquals(listOf("fresh"), vm.state.value.currentTabState.items.map { it.id })
    }

    @Test
    fun t5_shortsAndSwipeEdges() = runTest {
        val s1 = VideoItem("s1", "S1", kind = "shorts", url = "https://www.youtube.com/shorts/s1")
        var pageCalls = 0
        val dupResult = loadShortsContinuation(listOf(s1), "same-tok") { tok ->
            pageCalls++
            com.lowtube.android.model.SearchPage(emptyList(), tok)
        }
        assertEquals(1, pageCalls)
        assertEquals(0, dupResult.items.size)

        val state = ShortsContinuationState().startSession(s1, listOf(s1), "tok-1")
        val (loading, _) = state.requestContinuation(advanceToFirstNew = false)
        val (staleIgnored, _) = loading.onContinuationLoaded(loading.generation + 99, ShortsContinuationResult(emptyList(), null, 0))
        assertTrue(staleIgnored.isLoadingMore)
        val (paused, _) = loading.onContinuationLoaded(loading.generation, ShortsContinuationResult(emptyList(), "tok-2", 3))
        assertTrue(paused.hasError)
        assertFalse(ShortsPlaybackPolicy.shouldPrefetchMoreShorts(0, 1, true, false, paused.hasError))

        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveSwipeAction(95f, -47f, 96f, 48f))
        assertEquals(MiniPlayerSwipeAction.EXPAND, MiniPlayerSwipePolicy.resolveSwipeAction(0f, -48f, 96f, 48f))
        assertEquals(MiniPlayerSwipeAction.DISMISS, MiniPlayerSwipePolicy.resolveSwipeAction(96f, 0f, 96f, 48f))
        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveGestureRelease(0, 0f, -90f, 96f, 48f, false))
        assertEquals(MiniPlayerSwipeAction.NONE, MiniPlayerSwipePolicy.resolveGestureRelease(1, 0f, -90f, 96f, 48f, true))
    }

    @Test
    fun t5_authDelayedClearRace() = kotlinx.coroutines.runBlocking {
        val h = newHarness()
        val cfgHtml = E2eFixtures.ytcfgHtml(loggedIn = true)
        h.setHandler("GET", "/") { E2eHttpHarness.MockResponse.html(cfgHtml) }
        h.setHandler("POST", "/youtubei/v1/browse") {
            E2eHttpHarness.MockResponse.json("""{"responseContext":{}}""")
        }
        val oldSession = YouTubeBrowserSession(
            cookies = listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "old_sapi", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "old_login", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SID", "old_sid", 1_900_000_000L, true),
            ),
        )
        val newSession = YouTubeBrowserSession(
            cookies = listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "new_sapi", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "new_login", 1_900_000_000L, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SID", "new_sid", 1_900_000_000L, true),
            ),
        )
        val clearEntered = CountDownLatch(1)
        val releaseClear = CountDownLatch(1)
        var armClearBlock = false
        val blockingStore = object : BrowserSessionStorage {
            @Volatile var current: YouTubeBrowserSession? = null
            override fun read(uri: Uri): YouTubeBrowserSession = throw UnsupportedOperationException()
            override fun read(file: File): YouTubeBrowserSession = throw UnsupportedOperationException()
            override fun save(session: YouTubeBrowserSession) { current = session }
            override fun load(): YouTubeBrowserSession? = current
            override fun clear() {
                if (armClearBlock) {
                    clearEntered.countDown()
                    releaseClear.await(5, TimeUnit.SECONDS)
                }
                current = null
            }
        }
        val prefs = InMemoryAccountPreferencesStore()
        val auth = object : GoogleAuthGateway {
            override suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean) =
                GoogleSignInResult.Success(GoogleAccountProfile("u2", "fresh@example.com", "Fresh"))
            override suspend fun authorizeYouTubeScope(scope: String) = AuthTokenResult.Success("tok")
            override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?) = AuthTokenResult.Success("tok")
            override suspend fun signOut(currentEmail: String?) = Unit
        }
        val ctrl = AccountSessionController(
            authGateway = auth,
            dataApiRepo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient()),
            accountHistoryRepo = YouTubeAccountHistoryRepository(h.baseUrl(), httpClient(), InnerTubeSearchRepository(null)),
            browserSessionStore = blockingStore,
            libraryRepo = FakeSubStore(),
            messageStore = FakeMsgStore(),
            preferencesStore = prefs,
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = Dispatchers.IO,
            nowSeconds = { 1_700_000_000L },
        )

        // 1a. Delayed signOut() clear must NOT wipe newer importBrowserSession()
        assertTrue(ctrl.importBrowserSession(oldSession).isSuccess)
        armClearBlock = true
        val signOutJob = async(Dispatchers.IO) { ctrl.signOut() }
        assertTrue("Expected signOut to enter browserSessionStore.clear()", clearEntered.await(5, TimeUnit.SECONDS))
        val importNewJob = async(Dispatchers.IO) { ctrl.importBrowserSession(newSession) }
        releaseClear.countDown()
        signOutJob.await()
        assertTrue(importNewJob.await().isSuccess)
        assertTrue(ctrl.state.value.browserSessionConnected)
        assertEquals(newSession, blockingStore.load())

        // 1b. Delayed signOut() clear must NOT wipe newer signInWithGoogle()
        val clearEntered2 = CountDownLatch(1)
        val releaseClear2 = CountDownLatch(1)
        val blockingStore2 = object : BrowserSessionStorage {
            @Volatile var current: YouTubeBrowserSession? = newSession
            @Volatile var armed = true
            override fun read(uri: Uri): YouTubeBrowserSession = throw UnsupportedOperationException()
            override fun read(file: File): YouTubeBrowserSession = throw UnsupportedOperationException()
            override fun save(session: YouTubeBrowserSession) { current = session }
            override fun load(): YouTubeBrowserSession? = current
            override fun clear() {
                if (armed) {
                    armed = false
                    clearEntered2.countDown()
                    releaseClear2.await(5, TimeUnit.SECONDS)
                }
                current = null
            }
        }
        val prefs2 = InMemoryAccountPreferencesStore()
        val ctrlGoogle = AccountSessionController(
            authGateway = auth,
            dataApiRepo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient()),
            accountHistoryRepo = YouTubeAccountHistoryRepository(h.baseUrl(), httpClient(), InnerTubeSearchRepository(null)),
            browserSessionStore = blockingStore2,
            libraryRepo = FakeSubStore(),
            messageStore = FakeMsgStore(),
            preferencesStore = prefs2,
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = Dispatchers.IO,
            nowSeconds = { 1_700_000_000L },
        )
        val signOutJob2 = async(Dispatchers.IO) { ctrlGoogle.signOut() }
        assertTrue("Expected second signOut to enter clear()", clearEntered2.await(5, TimeUnit.SECONDS))
        val signInJob = async(Dispatchers.IO) { ctrlGoogle.signInWithGoogle() }
        releaseClear2.countDown()
        signOutJob2.await()
        assertTrue(signInJob.await().isSuccess)
        assertEquals("fresh@example.com", ctrlGoogle.state.value.googleEmail)
        assertEquals("fresh@example.com", prefs2.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL))

        // 2. Delayed expireBrowserSessionIfRejected() clear must NOT wipe newer importBrowserSession()
        armClearBlock = false
        ctrl.signOut()
        val oldKey = ctrl.importBrowserSession(oldSession).getOrThrow()
        val expEntered = CountDownLatch(1)
        val expRelease = CountDownLatch(1)
        val expStore = object : BrowserSessionStorage {
            @Volatile var current: YouTubeBrowserSession? = oldSession
            @Volatile var armed = true
            override fun read(uri: Uri): YouTubeBrowserSession = throw UnsupportedOperationException()
            override fun read(file: File): YouTubeBrowserSession = throw UnsupportedOperationException()
            override fun save(session: YouTubeBrowserSession) { current = session }
            override fun load(): YouTubeBrowserSession? = current
            override fun clear() {
                if (armed) {
                    armed = false
                    expEntered.countDown()
                    expRelease.await(5, TimeUnit.SECONDS)
                }
                current = null
            }
        }
        val ctrlExp = AccountSessionController(
            authGateway = auth,
            dataApiRepo = YouTubeDataApiRepository(h.baseUrl(), h.baseUrl(), h.baseUrl(), httpClient()),
            accountHistoryRepo = YouTubeAccountHistoryRepository(h.baseUrl(), httpClient(), InnerTubeSearchRepository(null)),
            browserSessionStore = expStore,
            libraryRepo = FakeSubStore(),
            messageStore = FakeMsgStore(),
            preferencesStore = InMemoryAccountPreferencesStore(),
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = Dispatchers.IO,
            nowSeconds = { 1_700_000_000L },
        )
        val expireJob = async(Dispatchers.IO) {
            ctrlExp.expireBrowserSessionIfRejected(oldKey, YouTubeBrowserSessionExpiredException())
        }
        assertTrue("Expected expireBrowserSessionIfRejected to enter clear()", expEntered.await(5, TimeUnit.SECONDS))
        val reimportJob = async(Dispatchers.IO) { ctrlExp.importBrowserSession(newSession) }
        expRelease.countDown()
        expireJob.await()
        assertTrue(reimportJob.await().isSuccess)
        assertTrue(ctrlExp.state.value.browserSessionConnected)
        assertEquals(newSession, expStore.load())
    }

    @Test
    fun t5_downloadDecodeValidation() {
        val invalidPayloads = listOf(
            "",
            "{",
            "[]",
            "null",
            """{"id":"","title":"T","url":"https://www.youtube.com/watch?v=1"}""",
            """{"id":"   ","title":"T","url":"https://www.youtube.com/watch?v=1"}""",
            """{"id":"v1","title":"   ","url":"https://www.youtube.com/watch?v=1"}""",
            """{"id":"v1","title":"T","url":""}""",
            """{"id":"v1","title":"T","url":"   "}""",
            """{"id":123,"title":"T","url":"https://www.youtube.com/watch?v=1"}""",
            """{"id":"v1","title":true,"url":"https://www.youtube.com/watch?v=1"}""",
            """{"id":"v1","title":"T","url":999}""",
            """{"id":null,"title":"T","url":"https://www.youtube.com/watch?v=1"}""",
            """{"id":"v1","title":null,"url":"https://www.youtube.com/watch?v=1"}""",
            """{"id":"v1","title":"T","url":null}""",
        )
        invalidPayloads.forEach { payload ->
            assertNull("Expected null for $payload", DownloadRepository.decodeDownloadVideo(payload))
        }

        val sanitized = DownloadRepository.decodeDownloadVideo(
            """{"id":"dQw4w9WgXcQ","title":"Clip","url":"https://www.youtube.com/watch?v=dQw4w9WgXcQ","channel":null,"duration":123,"kind":null,"liveStatus":"null","thumbnailUrl":false}""",
        )!!
        assertEquals("dQw4w9WgXcQ", sanitized.id)
        assertEquals("", sanitized.channel)
        assertEquals("—", sanitized.duration)
        assertEquals("video", sanitized.kind)
        assertEquals("", sanitized.liveStatus)
        assertEquals("", sanitized.thumbnailUrl)
    }

    private class FakeBrowserStore : BrowserSessionStorage {
        var session: YouTubeBrowserSession? = null
        override fun read(uri: Uri): YouTubeBrowserSession = throw UnsupportedOperationException()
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

    private class InMemoryPrefs : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var cleared = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { cleared = true; pending.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) data.clear()
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
