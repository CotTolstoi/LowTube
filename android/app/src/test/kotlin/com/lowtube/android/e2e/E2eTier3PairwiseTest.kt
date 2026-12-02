package com.lowtube.android.e2e

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.lowtube.android.Channel as ChannelRoute
import com.lowtube.android.DecoderBenchmark
import com.lowtube.android.Downloads
import com.lowtube.android.Library
import com.lowtube.android.Main
import com.lowtube.android.Player as PlayerRoute
import com.lowtube.android.Queue
import com.lowtube.android.Settings
import com.lowtube.android.benchmark.AndroidDecoderBenchmarkResult
import com.lowtube.android.benchmark.AndroidDecoderProfile
import com.lowtube.android.benchmark.benchmarkReport
import com.lowtube.android.data.AccountMessageStore
import com.lowtube.android.data.AccountOperationKey
import com.lowtube.android.data.AccountSessionController
import com.lowtube.android.data.AccountStrings
import com.lowtube.android.data.AccountSubscriptionStore
import com.lowtube.android.data.AuthTokenResult
import com.lowtube.android.data.BrowserSessionStorage
import com.lowtube.android.data.DiagnosticReportFormatter
import com.lowtube.android.data.DiagnosticReportSnapshot
import com.lowtube.android.data.DownloadJobCounts
import com.lowtube.android.data.DownloadStreamPreferences
import com.lowtube.android.data.FirstRunSetupPreferences
import com.lowtube.android.data.FirstRunSetupSelection
import com.lowtube.android.data.GoogleAccountProfile
import com.lowtube.android.data.GoogleAuthGateway
import com.lowtube.android.data.GoogleSignInResult
import com.lowtube.android.data.InMemoryAccountPreferencesStore
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalLibraryTransferRepository
import com.lowtube.android.data.PlaybackBufferPreferences
import com.lowtube.android.data.PlaybackDecoderMode
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.SearchHistoryPolicy
import com.lowtube.android.data.SettingsTransferRepository
import com.lowtube.android.data.SharedPreferencesAccountPreferencesStore
import com.lowtube.android.data.UiScaleOptions
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserCookie
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeCaptionTrackParser
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.data.YoutubePlayerScriptCache
import com.lowtube.android.data.YoutubePlayerScriptScopeNormalizer
import com.lowtube.android.data.YoutubePlayerTransformLocator
import com.lowtube.android.data.YoutubePlayerUrlTransformer
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.SavedChannel
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.WatchHistoryEntry
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.playback.PlaybackArtworkPolicy
import com.lowtube.android.playback.PlaybackAudioAttributesPolicy
import com.lowtube.android.playback.PlaybackDecoderDiagnostics
import com.lowtube.android.playback.PlaybackSpeedPolicy
import com.lowtube.android.playback.VideoDecoderSnapshot
import com.lowtube.android.ui.main.FeedPagePolicy
import com.lowtube.android.ui.main.ForYouMixer
import com.lowtube.android.ui.main.SearchViewModel
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import com.lowtube.android.ui.playback.PlaybackPictureInPicturePolicy
import com.lowtube.android.ui.playback.PlaybackPipAspectRatio
import com.lowtube.android.ui.playback.PlaybackPreloadPolicy
import com.lowtube.android.ui.playback.PlaybackRecoveryPolicy
import com.lowtube.android.ui.playback.PlaybackRequestPolicy
import com.lowtube.android.ui.playback.PlaybackResumePolicy
import com.lowtube.android.ui.playback.PlaybackSeekPolicy
import com.lowtube.android.ui.playback.YoutubeChapterParser
import com.lowtube.android.ui.playback.loadShortsContinuation
import com.lowtube.android.ui.playback.qualitySwitchAlternateClientRetry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Tier 3 Pairwise Combinatorial E2E suite (P01-P21 from TEST_INFRA.md)
 * exercising cross-feature contracts on pure JVM with local HTTP test doubles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class E2eTier3PairwiseTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val httpClient = OkHttpClient.Builder().followRedirects(false).build()
    private lateinit var harness: E2eHttpHarness

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        harness = E2eHttpHarness()
    }

    @After
    fun tearDown() {
        harness.close()
        Dispatchers.resetMain()
    }

    private fun sampleVideo(
        id: String = "dQw4w9WgXcQ",
        title: String = "Pair Video $id",
        channel: String = "Pair Channel",
        channelId: String = "UC1234567890123456789012",
        kind: String = "video",
    ) = VideoItem(
        id = id,
        title = title,
        channel = channel,
        channelId = channelId,
        kind = kind,
        url = "https://www.youtube.com/watch?v=$id",
    )

    private fun fakeRepo(
        onRecommend: suspend (String, String, String, String?) -> SearchPage = { _, _, _, _ -> SearchPage(emptyList(), null) },
    ) = object : InnerTubeSearchRepository(context = null) {
        override suspend fun recommendations(
            language: String,
            topic: String,
            discoveryLanguage: String,
            continuation: String?,
        ) = onRecommend(language, topic, discoveryLanguage, continuation)
    }

    private class FakeAuthGateway(
        var signInHandler: suspend (Boolean) -> GoogleSignInResult = {
            GoogleSignInResult.Success(GoogleAccountProfile("sub-p", "pair@example.com", "Pair User"))
        },
        var authorizeHandler: suspend (String, String?) -> AuthTokenResult = { _, _ ->
            AuthTokenResult.Success("tok-pair")
        },
    ) : GoogleAuthGateway {
        override suspend fun signIn(activityContext: android.content.Context?, filterByAuthorized: Boolean) =
            signInHandler(filterByAuthorized)

        override suspend fun authorizeYouTubeScope(scope: String) = authorizeYouTubeScope(scope, null)
        override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?) =
            authorizeHandler(scope, accountEmail)

        override suspend fun signOut(currentEmail: String?) = Unit
    }

    private class FakeBrowserStore(var session: YouTubeBrowserSession? = null) : BrowserSessionStorage {
        var clearCount = 0
        override fun read(uri: android.net.Uri) = throw IOException("unused")
        override fun read(file: File) = throw IOException("unused")
        override fun save(session: YouTubeBrowserSession) {
            this.session = session
        }

        override fun load() = session
        override fun clear() {
            session = null
            clearCount++
        }
    }

    private class FakeSubStore : AccountSubscriptionStore {
        val replaced = linkedMapOf<String, List<YouTubeSubscription>>()
        val cleared = mutableListOf<String>()
        override fun replaceYouTubeAccountSubscriptions(accountEmail: String, subscriptions: List<YouTubeSubscription>, syncedAt: Long) {
            replaced[accountEmail] = subscriptions
        }

        override fun setYouTubeAccountSubscription(accountEmail: String, channelId: String, title: String, subscribed: Boolean, syncedAt: Long) = Unit
        override fun clearYouTubeAccountSubscriptions(accountEmail: String) {
            cleared += accountEmail
            replaced.remove(accountEmail)
        }
    }

    private class FakeMsgStore(var text: String = "") : AccountMessageStore {
        override fun load() = text
        override fun save(message: String) {
            text = message
        }
    }

    private class InMemoryPrefs : SharedPreferences {
        val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?) = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) =
            @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String?) = map.containsKey(key)
        override fun edit() = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toMutableSet()
            }

            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private fun newController(
        auth: FakeAuthGateway = FakeAuthGateway(),
        browserStore: FakeBrowserStore = FakeBrowserStore(),
        subStore: FakeSubStore = FakeSubStore(),
        prefs: InMemoryAccountPreferencesStore = InMemoryAccountPreferencesStore(),
    ): AccountSessionController {
        val dataApi = YouTubeDataApiRepository(harness.baseUrl())
        val histApi = YouTubeAccountHistoryRepository(
            baseUrl = harness.baseUrl(),
            client = httpClient,
            pageParser = InnerTubeSearchRepository(context = null),
            nowMs = { 1_700_000_000_000L },
        )
        return AccountSessionController(
            authGateway = auth,
            dataApiRepo = dataApi,
            accountHistoryRepo = histApi,
            browserSessionStore = browserStore,
            libraryRepo = subStore,
            messageStore = FakeMsgStore(),
            preferencesStore = prefs,
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = dispatcher,
            nowSeconds = { 1_700_000_000L },
        )
    }

    private fun browserSession(sapisid: String = "p-sap") = YouTubeBrowserSession(
        listOf(
            YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", sapisid, 1_800_000_000L, true),
            YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "p-login", 1_800_000_000L, true),
        ),
    )

    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"), File("android/app/src/main/res"))
        return candidates.first { File(it, "values/strings.xml").isFile }
    }

    private fun parseStrings(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val out = LinkedHashMap<String, String>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.nodeType == org.w3c.dom.Node.ELEMENT_NODE && (n as org.w3c.dom.Element).tagName == "string") {
                out[n.getAttribute("name")] = n.textContent
            }
        }
        return out
    }

    @Test
    fun t3_p01_shellAndChannelKeys() = runTest {
        val routes = setOf(Main, Settings, Library, Queue, Downloads, DecoderBenchmark, PlayerRoute, ChannelRoute("https://www.youtube.com/@pair"))
        assertEquals(8, routes.size)

        val parser = InnerTubeSearchRepository(context = null)
        val channelPage = parser.parseSearchPage(
            JSONObject(
                E2eFixtures.innerTubeBrowseJson(
                    videos = listOf(sampleVideo("chVid000001")),
                    channelHeader = ChannelHeader("UC1234567890123456789012", "Pair Channel", subscriberCountText = "50K"),
                ),
            ),
        )
        assertEquals("Pair Channel", channelPage.channelHeader?.title)
        assertEquals(listOf("chVid000001"), channelPage.items.map { it.id })

        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("hmVid000001")), null) })
        vm.search("   ", "en", emptySearchMessage = "Blank search preserved", pageSize = 20)
        vm.loadHome("en", pageSize = 25)
        vm.showSearch("Err", 25)
        assertEquals("Blank search preserved", vm.state.value.error)
        assertEquals(20, vm.state.value.displayLimit)
    }

    @Test
    fun t3_p02_onboardingLocaleTheme() {
        val prefs = InMemoryPrefs()
        FirstRunSetupPreferences.save(
            prefs,
            FirstRunSetupSelection(
                language = "uk",
                uiScale = 1.15f,
                darkTheme = false,
                playback = PlaybackStreamPreferences(1080, false, true, false, PlaybackDecoderMode.HARDWARE_PREFERRED),
                downloads = DownloadStreamPreferences(720, true, false, audioBitrateKbps = 256),
            ),
        )
        val snap = SettingsTransferRepository.Snapshot(
            language = "uk",
            darkTheme = prefs.getBoolean("dark_theme", true),
            discoveryTopic = "science",
            discoveryLanguage = "uk",
            maxHeight = prefs.getInt("playback_height", 720),
            h264Only = prefs.getBoolean("playback_h264", true),
            fps30Only = prefs.getBoolean("playback_fps30", true),
            audioOnly = prefs.getBoolean("playback_audio_only", false),
            uiScale = prefs.getFloat("ui_scale", 1.0f),
            decoderMode = PlaybackDecoderMode.fromStoredValue(prefs.getString("playback_decoder_mode", null)),
        )
        val restored = SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), snap)
        assertEquals("uk", restored.language)
        assertFalse(restored.darkTheme)
        assertEquals(1.15f, restored.uiScale, 0.001f)
        assertEquals(PlaybackDecoderMode.HARDWARE_PREFERRED, restored.decoderMode)

        val uk = parseStrings(File(resDir(), "values-uk/strings.xml"))
        assertEquals("Українська", uk["language_ukrainian"])
    }

    @Test
    fun t3_p03_searchAndHistoryPolicy() {
        val parser = InnerTubeSearchRepository(context = null)
        val query = "kotlin flows tutorial"
        assertFalse(SearchHistoryPolicy.isLink(query))
        val parsed = parser.parseSearchPage(
            JSONObject(E2eFixtures.innerTubeSearchJson(listOf(sampleVideo("srch0000001")), continuation = "c-next")),
        )
        assertEquals(listOf("srch0000001"), parsed.items.map { it.id })
        assertEquals("c-next", parsed.continuation)

        assertTrue(SearchHistoryPolicy.isLink("https://www.youtube.com/watch?v=srch0000001"))
        assertTrue(SearchHistoryPolicy.isLink("m.youtube.com/shorts/srch0000002"))
        assertFalse(SearchHistoryPolicy.isLink("youtube.com.evil.example/watch"))
    }

    @Test
    fun t3_p04_homeAndAccountSwitch() = runTest {
        harness.requireBearerToken("tok-p04", exemptPaths = setOf("/", "/youtubei/v1/browse"))
        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson(
            "POST",
            "/youtubei/v1/browse",
            E2eFixtures.innerTubeBrowseJson(listOf(sampleVideo("pers0000001"), sampleVideo("pers0000002"))),
        )
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "p04@example.com"),
        )
        val controller = newController(prefs = prefs)
        val home = controller.loadPersonalizedHome().getOrThrow()
        val mixed = ForYouMixer.blend(
            exploreItems = home.items,
            followedChannelItems = listOf(sampleVideo("fol00000001")),
            explorePerFollowed = 3,
        )
        assertEquals(listOf("pers0000001", "pers0000002", "fol00000001"), mixed.map { it.id })

        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("guest000001")), null) })
        vm.loadHome("en", cacheNamespace = "google:p04@example.com", homePageLoader = { SearchPage(mixed, null) })
        assertTrue(vm.state.value.homeUsingPersonalizedSource)

        controller.signOut()
        vm.clearHomeCache("google:p04@example.com")
        vm.loadHome("en", cacheNamespace = "guest")
        assertFalse(vm.state.value.homeUsingPersonalizedSource)
        assertEquals(listOf("guest000001"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t3_p05_subsAndMidSyncCancel() = runTest {
        val gate = CompletableDeferred<AuthTokenResult>()
        val auth = FakeAuthGateway(authorizeHandler = { _, _ -> gate.await() })
        val subStore = FakeSubStore()
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "p05@example.com"),
        )
        val controller = newController(auth = auth, subStore = subStore, prefs = prefs)
        val job = async { controller.syncAccountSubscriptions() }
        yield()
        assertTrue(AccountOperationKey.SUBSCRIPTIONS in controller.state.value.activeOperations)

        controller.signOut()
        val res = job.await()
        assertTrue(res.isFailure)
        assertTrue(subStore.replaced.isEmpty())
        assertTrue(subStore.cleared.contains("p05@example.com"))
    }

    @Test
    fun t3_p06_subsFeedAndShortsRoute() = runTest {
        val parser = InnerTubeSearchRepository(context = null)
        val page = parser.parseSearchPage(
            JSONObject(
                E2eFixtures.innerTubeBrowseJson(
                    videos = listOf(
                        sampleVideo("vidReg00001", kind = "video"),
                        sampleVideo("shSub000001", kind = "shorts"),
                    ),
                    continuation = "sh-cont",
                ),
            ),
        )
        val initialShorts = page.items.filter { it.kind == "shorts" }
        val next = loadShortsContinuation(initialShorts, page.continuation) {
            SearchPage(listOf(sampleVideo("shSub000002", kind = "shorts")), null)
        }
        assertEquals(listOf("shSub000002"), next.items.map { it.id })
        assertEquals(PlaybackPipAspectRatio(9, 16), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = true))
    }

    @Test
    fun t3_p07_channelParseAndOverflow() = runTest {
        val parser = InnerTubeSearchRepository(context = null)
        val page = parser.parseSearchPage(
            JSONObject(
                E2eFixtures.innerTubeBrowseJson(
                    videos = listOf(sampleVideo("chCard00001")),
                    playlists = listOf(YouTubePlaylist("PLch0000001", "Channel Series", 4)),
                    channelHeader = ChannelHeader("UC1234567890123456789012", "Creator"),
                ),
            ),
        )
        val video = page.items.first { it.kind == "video" }
        assertEquals("https://i.ytimg.com/vi/chCard00001/hqdefault.jpg", VideoThumbnailPolicy.resolve(video))
        assertEquals("https://i.ytimg.com/vi/chCard00001/hqdefault.jpg", PlaybackArtworkPolicy.resolve(video))

        val guestCtrl = newController()
        assertTrue(guestCtrl.changeSubscription("UC1234567890123456789012", true).isFailure)
        assertTrue(guestCtrl.addToPlaylist("PLch0000001", video.id).isFailure)
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t3_p08_queuePolicyAndBlocked() {
        val vHead = sampleVideo("qHead000001")
        val vTail = sampleVideo("qTail000001")
        val snap = LocalLibraryTransferRepository.Snapshot(
            channels = emptyList(),
            playlists = emptyList(),
            history = emptyList(),
            queue = listOf(QueueEntry(0L, vHead), QueueEntry(0L, vTail)),
        )
        val decoded = LocalLibraryTransferRepository.decode(LocalLibraryTransferRepository.encode(snap))
        val decodedQueue = decoded.queue!!
        assertEquals(listOf("qHead000001", "qTail000001"), decodedQueue.map { it.video.id })
        assertEquals(2, FeedPagePolicy.nextDisplayLimit(0, 2, decodedQueue.size))

        assertTrue(PlaybackPreloadPolicy.shouldStart(true, true, true, false, false, true, false, 15_000L, false))
        assertFalse(PlaybackPreloadPolicy.shouldStart(true, true, false, false, false, true, false, 15_000L, false))

        val badQueue = LocalLibraryTransferRepository.Snapshot(
            channels = emptyList(),
            playlists = emptyList(),
            history = emptyList(),
            queue = listOf(QueueEntry(0L, sampleVideo(id = "invalid-id"))),
        )
        try {
            LocalLibraryTransferRepository.encode(badQueue)
            fail("Expected IllegalArgumentException for invalid queued video ID")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun t3_p09_playlistsOAuthVsBrowser() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        harness.enqueueJson(
            "GET",
            "/youtube/v3/videos",
            E2eFixtures.playlistItemsPageJson(listOf(E2eFixtures.PlaylistItemFixture("li-1", "dQw4w9WgXcQ", "Liked Track", 0))),
        )
        assertEquals(1, repo.likedVideos("tok-oauth").items.size)

        harness.enqueueJson(
            "PUT",
            "/youtube/v3/playlistItems",
            E2eFixtures.apiErrorJson("manualSortRequired", "Manual sort required"),
            status = 400,
        )
        try {
            repo.movePlaylistItem("tok-oauth", "PLuser00001", "item-1", "dQw4w9WgXcQ", 0)
            fail("Expected IOException for manualSortRequired")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Manual"))
        }

        val session = browserSession()
        val browserCtrl = newController(browserStore = FakeBrowserStore(session))
        assertTrue(browserCtrl.createPlaylist("Blocked").isFailure)

        harness.requireSapisidAuth("p-sap")
        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson("POST", "/youtubei/v1/browse", E2eFixtures.innerTubeBrowseJson(listOf(sampleVideo("wlVid000001"))))
        val wl = browserCtrl.loadWatchLater().getOrThrow()
        assertEquals(listOf("wlVid000001"), wl.items.map { it.id })
    }

    @Test
    fun t3_p10_queueContinuationDedup() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, token ->
            when (token) {
                null -> SearchPage(listOf(sampleVideo("qDup0000001")), "q-tok-1")
                "q-tok-1" -> SearchPage(listOf(sampleVideo("qDup0000001"), sampleVideo("qDup0000002")), "q-tok-1")
                else -> SearchPage(emptyList(), null)
            }
        })
        vm.loadHome("en", pageSize = 5)
        vm.loadMore(pageSize = 5)
        assertEquals(listOf("qDup0000001", "qDup0000002"), vm.state.value.items.map { it.id })
        assertTrue(vm.state.value.paginationStopped)

        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("qDup0000001", 10L, "qDup0000001", 10L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("qDup0000001", 10L, "qDup0000002", 10L, Player.STATE_READY))
    }

    @Test
    fun t3_p11_downloadsAndWatchRange() {
        val dlPrefs = DownloadStreamPreferences(maxHeight = 1080, limitKiB = 512, audioBitrateKbps = 256)
        assertEquals(1080, dlPrefs.asPlaybackPreferences().maxHeight)

        val payload = ByteArray(1024) { i -> (i and 0x7F).toByte() }
        harness.mountMediaRangeRoute("/videoplayback", payload, maxRangeBytes = 512L)

        val part1 = httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=0-511").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            resp.body!!.bytes()
        }
        val part2 = httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=512-1023").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            resp.body!!.bytes()
        }
        assertArrayEquals(payload, part1 + part2)

        val counts = DownloadJobCounts.fromCounts(mapOf(DownloadStatus.PAUSED to 1L, DownloadStatus.SUCCESSFUL to 2L))
        val report = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot("1.0", "14", 34, "AVD", VideoDecoderSnapshot(), PlaybackBufferPreferences(), null, counts),
        )
        assertTrue(report.contains("1 paused, 2 successful"))
    }

    @Test
    fun t3_p12_downloadsAndLibraryOffline() {
        val counts = DownloadJobCounts.fromCounts(mapOf(DownloadStatus.SUCCESSFUL to 1L))
        assertEquals(1, counts.successful)

        val offlineSnap = LocalLibraryTransferRepository.Snapshot(
            channels = listOf(SavedChannel("UC1234567890123456789012", "Offline Channel", "https://www.youtube.com/channel/UC1234567890123456789012")),
            playlists = listOf(LocalLibraryTransferRepository.PlaylistSnapshot("off-1", "Commute", listOf(sampleVideo("offVid00001")))),
            history = listOf(WatchHistoryEntry(sampleVideo("offVid00001"), 30_000L, 120_000L, complete = false, updatedAt = 1000L)),
        )
        val restored = LocalLibraryTransferRepository.decode(LocalLibraryTransferRepository.encode(offlineSnap))
        assertEquals(30_000L, restored.history.single().positionMs)
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, PlaybackAudioAttributesPolicy.contentType("audio/mp4"))
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, PlaybackAudioAttributesPolicy.contentType("video/mp4"))
    }

    @Test
    fun t3_p13_settingsAndWatchSeek() {
        val snap = SettingsTransferRepository.Snapshot("en", true, "tech", "en", 720, true, true, false, bufferSeconds = 120)
        val decoded = SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), snap)
        val buffer = PlaybackBufferPreferences(maximumSeconds = decoded.bufferSeconds).toMedia3Policy()
        assertEquals(120_000, buffer.maximumBufferMs)

        val chapters = YoutubeChapterParser.parse("0:00 Intro\n0:20 Middle\n0:50 Summary")
        assertEquals(3, chapters.size)
        assertEquals(40_000L, PlaybackSeekPolicy.target(30_000L, 120_000L, 10_000L))
        assertEquals(1.5f, PlaybackSpeedPolicy.clamp(1.5f))
    }

    @Test
    fun t3_p14_settingsAndHistoryEntry() {
        val disabled = SettingsTransferRepository.Snapshot("en", true, "t", "en", 720, true, true, false, resumePlayback = false)
        val decodedDisabled = SettingsTransferRepository.decode(SettingsTransferRepository.encode(disabled), disabled)
        assertEquals(0L, PlaybackResumePolicy.position(decodedDisabled.resumePlayback, isLocalAudio = false) { 45_000L })

        val enabled = decodedDisabled.copy(resumePlayback = true)
        assertEquals(45_000L, PlaybackResumePolicy.position(enabled.resumePlayback, isLocalAudio = false) { 45_000L })
        val lib = LocalLibraryTransferRepository.Snapshot(
            channels = emptyList(),
            playlists = emptyList(),
            history = listOf(WatchHistoryEntry(sampleVideo("hist0000001"), 45_000L, 120_000L, complete = false, updatedAt = 1L)),
        )
        assertFalse(LocalLibraryTransferRepository.decode(LocalLibraryTransferRepository.encode(lib)).history.single().complete)
    }

    @Test
    fun t3_p15_settingsAndCaptionsParse() {
        val snap = SettingsTransferRepository.Snapshot("uk", true, "tech", "uk", 720, true, true, false)
        val decoded = SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), snap)
        val player = JSONObject(
            E2eFixtures.innerTubePlayerJson(
                videoId = "dQw4w9WgXcQ",
                durationSeconds = 120,
                captionUrl = "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=${decoded.language}",
            ),
        )
        val tracks = YouTubeCaptionTrackParser.parse(player, "dQw4w9WgXcQ")
        assertEquals(1, tracks.size)
        assertTrue(tracks.single().uri.contains("fmt=vtt"))
    }

    @Test
    fun t3_p16_playerCoreAnd403Rollback() {
        val retry1 = qualitySwitchAlternateClientRetry(0, 1080, 403, "ANDROID")!!
        assertEquals("WEB", retry1.preferredClientName)
        assertTrue(PlaybackRecoveryPolicy.shouldPreferWebClientOnRetry(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, 0))

        val retry2 = qualitySwitchAlternateClientRetry(retry1.nextAttempt, 1080, 403, retry1.preferredClientName, retry1.excludedClientNames)!!
        assertEquals("IOS", retry2.preferredClientName)
        assertTrue(PlaybackRecoveryPolicy.shouldPreferIosClientOnRetry(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, 1))
        assertNull(qualitySwitchAlternateClientRetry(retry2.nextAttempt, 1080, 403, retry2.preferredClientName, retry2.excludedClientNames))

        val js = YoutubePlayerScriptScopeNormalizer.prepare(
            "var _yt_player={};(function(g){var window=this;var sFn=function(a){a=a.split('');return a.join('');};var nFn=function(a){return a;};x.sig||sFn(a);x.get('n'))&&(b=nFn(b));})(_yt_player);",
        )
        val fns = YoutubePlayerTransformLocator.locateExecutable(js)
        assertEquals("sFn", fns.functions.signature)
        assertEquals("nFn", fns.functions.throttling)
        assertNotNull(YoutubePlayerUrlTransformer.applyN("https://rr1.googlevideo.com/videoplayback?n=abc", "def"))
    }

    @Test
    fun t3_p17_watchAndMiniplayerReuse() {
        val pos = PlaybackResumePolicy.position(resumePlayback = true, isLocalAudio = false) { 30_000L }
        assertEquals(30_000L, pos)
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("miniVid0001", 7L, "miniVid0001", 7L, Player.STATE_READY))
        assertEquals("https://i.ytimg.com/vi/miniVid0001/hqdefault.jpg", PlaybackArtworkPolicy.resolve(sampleVideo("miniVid0001")))
        assertTrue(PlaybackPreloadPolicy.shouldStart(true, true, true, false, false, true, false, 15_000L, false))
    }

    @Test
    fun t3_p18_miniplayerAndShortsSwitch() {
        assertEquals(PlaybackPipAspectRatio(9, 16), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = true))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("sh000000001", 10L, "reg00000001", 11L, Player.STATE_READY))
        assertEquals(PlaybackPipAspectRatio(16, 9), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = false))
        assertEquals(20_000L, PlaybackResumePolicy.position(resumePlayback = true, isLocalAudio = false) { 20_000L })
    }

    @Test
    fun t3_p19_shortsAndPersonalizedHome() = runTest {
        harness.requireSapisidAuth("p19-sap")
        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson(
            "POST",
            "/youtubei/v1/browse",
            E2eFixtures.innerTubeBrowseJson(
                videos = listOf(sampleVideo("reg00000001", kind = "video"), sampleVideo("sh000000001", kind = "shorts")),
                continuation = "p19-next",
            ),
        )
        val controller = newController(browserStore = FakeBrowserStore(browserSession("p19-sap")))
        val home = controller.loadPersonalizedHome().getOrThrow()

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        val shortsBrowseJson = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"reg00000002","title":{"runs":[{"text":"Regular 2"}]}}},{"reelItemRenderer":{"videoId":"sh000000002","title":{"simpleText":"Short 2"}}}]}}]}}}}]}}}"""
        harness.enqueueJson("POST", "/youtubei/v1/browse", shortsBrowseJson)
        val cont = loadShortsContinuation(home.items.filter { it.kind == "shorts" }, home.continuation) { tok ->
            controller.loadPersonalizedHome(tok).getOrThrow()
        }
        assertEquals(listOf("sh000000002"), cont.items.map { it.id })
    }

    @Test
    fun t3_p20_fullscreenAndPipPolicy() {
        assertTrue(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, true, false, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, true, false, true))
        assertEquals(60_000L, PlaybackSeekPolicy.target(50_000L, 120_000L, 10_000L))
        assertEquals(1.75f, PlaybackSpeedPolicy.clamp(1.75f))
    }

    @Test
    fun t3_p21_settingsAndNoEqInvariant() {
        val prefs = InMemoryPrefs()
        FirstRunSetupPreferences.save(prefs, FirstRunSetupSelection("en", 1.0f, true, PlaybackStreamPreferences(), DownloadStreamPreferences()))
        assertTrue(prefs.map.keys.none { it.contains("eq", ignoreCase = true) || it.contains("equalizer", ignoreCase = true) })

        val settingsJson = SettingsTransferRepository.encode(
            SettingsTransferRepository.Snapshot("en", true, "tech", "en", 720, true, true, false),
        ).lowercase(Locale.ROOT)
        assertFalse(settingsJson.contains("equalizer"))

        val diag = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot("1.0", "14", 34, "AVD", VideoDecoderSnapshot(), PlaybackBufferPreferences(), null),
        ).lowercase(Locale.ROOT)
        assertFalse(diag.contains("equalizer"))

        val bench = benchmarkReport(
            listOf(
                AndroidDecoderBenchmarkResult(
                    AndroidDecoderProfile.DEFAULT, "OK", "c2.avc", 1, "video/avc", 30.0, 30,
                    12.0, 20.0, 64.0, 70.0, 2048.0, 900L, 0L, 0L, 2.0, 30.0, 30.01, 0.2, "unavailable",
                ),
            ),
        ).lowercase(Locale.ROOT)
        assertFalse(bench.contains("equalizer"))

        val dir = resDir()
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            val map = parseStrings(File(dir, "$folder/strings.xml"))
            assertTrue(map.keys.none { it.contains("equalizer", ignoreCase = true) })
            assertTrue(map.values.none { it.contains("equalizer", ignoreCase = true) || it.contains("еквалайз", ignoreCase = true) })
        }
    }
}
