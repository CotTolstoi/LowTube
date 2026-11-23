package com.lowtube.android.e2e

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.lowtube.android.benchmark.AndroidDecoderBenchmarkResult
import com.lowtube.android.benchmark.AndroidDecoderProfile
import com.lowtube.android.benchmark.DecoderBenchmarkEngine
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
import com.lowtube.android.data.ResourceUsageSample
import com.lowtube.android.data.ResourceUsageSampler
import com.lowtube.android.data.SearchHistoryPolicy
import com.lowtube.android.data.SessionEnvelopeCodec
import com.lowtube.android.data.SettingsTransferRepository
import com.lowtube.android.data.SharedPreferencesAccountPreferencesStore
import com.lowtube.android.data.SubscriptionFeedRefreshPolicy
import com.lowtube.android.data.UiScaleOptions
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeBrowserSessionExpiredException
import com.lowtube.android.data.YouTubeCaptionTrackParser
import com.lowtube.android.data.YouTubeCookieFileParser
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.data.YoutubePlayerScriptCache
import com.lowtube.android.data.YoutubePlayerScriptScopeNormalizer
import com.lowtube.android.data.YoutubePlayerTransformLocator
import com.lowtube.android.data.YoutubePlayerUrlTransformer
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.DownloadRecord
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
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.crypto.KeyGenerator
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Tier 4 Real-World End-to-End Workload Scenarios (S01-S10 from TEST_INFRA.md)
 * orchestrating multi-component flows against pure-JVM production code & local HTTP doubles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class E2eTier4ScenariosTest {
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
        title: String = "Scenario $id",
        channel: String = "Scenario Channel",
        channelId: String = "UC1234567890123456789012",
        kind: String = "video",
        publishedAtMs: Long = 1_700_000_000_000L,
    ) = VideoItem(
        id = id,
        title = title,
        channel = channel,
        channelId = channelId,
        kind = kind,
        url = "https://www.youtube.com/watch?v=$id",
        publishedAtMs = publishedAtMs,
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
            GoogleSignInResult.Success(GoogleAccountProfile("sub-s", "daily@example.com", "Daily Driver"))
        },
        var authorizeHandler: suspend (String, String?) -> AuthTokenResult = { _, _ ->
            AuthTokenResult.Success("tok-daily")
        },
        var signOutHandler: suspend (String?) -> Unit = {},
    ) : GoogleAuthGateway {
        override suspend fun signIn(activityContext: android.content.Context?, filterByAuthorized: Boolean) =
            signInHandler(filterByAuthorized)

        override suspend fun authorizeYouTubeScope(scope: String) = authorizeYouTubeScope(scope, null)
        override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?) =
            authorizeHandler(scope, accountEmail)

        override suspend fun signOut(currentEmail: String?) {
            signOutHandler(currentEmail)
        }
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
        msgStore: FakeMsgStore = FakeMsgStore(),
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
            messageStore = msgStore,
            preferencesStore = prefs,
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = dispatcher,
            nowSeconds = { 1_700_000_000L },
        )
    }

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
    fun t4_s01_guestDiscoveryBoundedWatch() = runTest {
        val prefs = InMemoryPrefs()
        FirstRunSetupPreferences.save(
            prefs,
            FirstRunSetupSelection("en", 1.0f, true, PlaybackStreamPreferences(720), DownloadStreamPreferences()),
        )
        assertTrue(prefs.getBoolean("first_run_complete", false))

        val vm = SearchViewModel(fakeRepo { _, _, _, token ->
            if (token == null) {
                SearchPage(
                    listOf(sampleVideo("g0000000001"), sampleVideo("g0000000002"), sampleVideo("g0000000003")),
                    "g-p2",
                )
            } else {
                SearchPage(listOf(sampleVideo("g0000000004")), null)
            }
        })
        vm.loadHome("en", topic = "robotics", pageSize = 2, cacheNamespace = "guest")
        assertEquals(2, vm.state.value.displayLimit)
        vm.loadMore(pageSize = 2)
        assertEquals(3, vm.state.value.displayLimit)
        vm.loadMore(pageSize = 2)
        assertEquals(4, vm.state.value.items.size)

        val query = "robotics documentary"
        assertFalse(SearchHistoryPolicy.isLink(query))
        val mixed = ForYouMixer.blend(vm.state.value.items, listOf(sampleVideo("fol00000001")), explorePerFollowed = 3)
        val watched = mixed.first()
        assertNotNull(PlaybackArtworkPolicy.resolve(watched))

        val chapters = YoutubeChapterParser.parse("0:00 Intro\n0:25 Demo\n1:00 Wrap")
        assertEquals(3, chapters.size)
        val resumePos = PlaybackResumePolicy.position(true, false) { 35_000L }
        val seekTarget = PlaybackSeekPolicy.target(resumePos, durationMs = 120_000L, offsetMs = 10_000L)
        assertEquals(45_000L, seekTarget)
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem(watched.id, 1L, watched.id, 1L, Player.STATE_READY))
    }

    @Test
    fun t4_s02_searchChannelFeedRefresh() {
        val parser = InnerTubeSearchRepository(context = null)
        val searchPage = parser.parseSearchPage(
            JSONObject(E2eFixtures.innerTubeSearchJson(listOf(sampleVideo("sr000000001", channelId = "UC1234567890123456789012")))),
        )
        val channelId = searchPage.items.single().channelId
        val channelBrowse = parser.parseSearchPage(
            JSONObject(
                E2eFixtures.innerTubeBrowseJson(
                    videos = listOf(sampleVideo("ch000000001", channelId = channelId), sampleVideo("ch000000002", channelId = channelId)),
                    channelHeader = ChannelHeader(channelId, "Robotics Lab", subscriberCountText = "250K"),
                    playlists = listOf(YouTubePlaylist("PLlab000001", "Lab Notes", 12)),
                ),
            ),
        )
        assertEquals("Robotics Lab", channelBrowse.channelHeader?.title)

        val policy = SubscriptionFeedRefreshPolicy.fromPreset(1)
        assertEquals(4, policy.channelsPerBatch)
        val saved = SavedChannel(channelId, "Robotics Lab", "https://www.youtube.com/channel/$channelId", category = "Tech")
        val libSnap = LocalLibraryTransferRepository.Snapshot(listOf(saved), emptyList(), emptyList())
        val restored = LocalLibraryTransferRepository.decode(LocalLibraryTransferRepository.encode(libSnap))
        assertEquals(channelId, restored.channels.single().id)

        val blended = ForYouMixer.blend(
            exploreItems = listOf(sampleVideo("ex000000001"), sampleVideo("ex000000002"), sampleVideo("ex000000003")),
            followedChannelItems = channelBrowse.items.filter { it.kind == "video" },
            explorePerFollowed = 3,
        )
        assertEquals("ch000000001", blended[3].id)

        val uk = parseStrings(File(resDir(), "values-uk/strings.xml"))
        assertEquals("LowStream", uk["app_name"])
    }

    @Test
    fun t4_s03_curatedQueueAndPlaylist() {
        val v1 = sampleVideo("qCur0000001")
        val v2 = sampleVideo("qCur0000002")
        val v3 = sampleVideo("qCur0000003")
        val orderedQueue = listOf(QueueEntry(0L, v3), QueueEntry(0L, v1), QueueEntry(0L, v2))
        val savedPlaylist = LocalLibraryTransferRepository.PlaylistSnapshot("pl-curated", "Curated Session", orderedQueue.map { it.video })
        val snap = LocalLibraryTransferRepository.Snapshot(
            channels = emptyList(),
            playlists = listOf(savedPlaylist),
            history = listOf(WatchHistoryEntry(v3, positionMs = 40_000L, durationMs = 120_000L, complete = false, updatedAt = 500L)),
            queue = orderedQueue,
        )
        val restored = LocalLibraryTransferRepository.decode(LocalLibraryTransferRepository.encode(snap))
        assertEquals(listOf("qCur0000003", "qCur0000001", "qCur0000002"), restored.playlists.single().videos.map { it.id })
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem(v3.id, 1L, v3.id, 1L, Player.STATE_READY))
        assertTrue(PlaybackPreloadPolicy.shouldStart(true, true, true, false, false, true, false, 15_000L, false))
        assertEquals(1.25f, PlaybackSpeedPolicy.clamp(1.25f))
        assertEquals(50_000L, PlaybackSeekPolicy.target(40_000L, 120_000L, 10_000L))
    }

    @Test
    fun t4_s04_offlineCommuterDownload() {
        val dlPrefs = DownloadStreamPreferences(maxHeight = 720, audioBitrateKbps = 192)
        assertEquals(720, dlPrefs.asPlaybackPreferences().maxHeight)

        val mediaBytes = ByteArray(1024) { idx -> ((idx * 17) and 0xFF).toByte() }
        harness.mountMediaRangeRoute("/videoplayback", mediaBytes, maxRangeBytes = 512L, truncateAfterBytes = 256)

        val partialRead = runCatching {
            httpClient.newCall(Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=0-511").build())
                .execute().use { it.body!!.bytes() }
        }.getOrNull()
        if (partialRead != null) {
            assertTrue(partialRead.size <= 256)
        }

        harness.mountMediaRangeRoute("/videoplayback", mediaBytes, maxRangeBytes = 512L, truncateAfterBytes = null)
        val firstHalf = httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=0-511").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            resp.body!!.bytes()
        }
        val secondHalf = httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=512-1023").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            resp.body!!.bytes()
        }
        assertArrayEquals(mediaBytes, firstHalf + secondHalf)

        httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=1024-1200").build(),
        ).execute().use { resp ->
            assertEquals(416, resp.code)
        }

        val counts = DownloadJobCounts.from(
            listOf(DownloadRecord(1L, "Commute Episode", DownloadStatus.SUCCESSFUL, "", 1024L, 1024L, "", "audio/mp4")),
        )
        val report = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot("1.0", "14", 34, "AVD", VideoDecoderSnapshot(), PlaybackBufferPreferences(), null, counts),
        )
        assertTrue(report.contains("1 successful"))
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, PlaybackAudioAttributesPolicy.contentType("audio/mp4"))
    }

    @Test
    fun t4_s05_googleOAuthDailyDriver() = runTest {
        harness.requireBearerToken("tok-daily", exemptPaths = setOf("/"))
        val controller = newController()
        assertTrue(controller.signInWithGoogle().isSuccess)

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson("POST", "/youtubei/v1/browse", E2eFixtures.innerTubeBrowseJson(listOf(sampleVideo("home0000001"))))
        val home = controller.loadPersonalizedHome().getOrThrow()
        assertEquals(listOf("home0000001"), home.items.map { it.id })

        harness.enqueueJson(
            "GET",
            "/youtube/v3/subscriptions",
            E2eFixtures.subscriptionsPageJson(listOf("UC1234567890123456789012" to "Daily Sub")),
        )
        assertEquals(1, controller.syncAccountSubscriptions().getOrThrow().size)

        val pl = YouTubePlaylist("PLdaily00001", "Daily Mix", 0, privacyStatus = "private")
        harness.enqueueJson("POST", "/youtube/v3/playlists", E2eFixtures.playlistCreatedJson(pl.id, pl.title))
        val created = controller.createPlaylist("Daily Mix").getOrThrow()

        harness.enqueueJson("PUT", "/youtube/v3/playlists", E2eFixtures.playlistCreatedJson(pl.id, "Daily Mix v2"))
        val renamed = controller.renamePlaylist(created, "Daily Mix v2").getOrThrow()
        assertEquals("Daily Mix v2", renamed.title)

        harness.enqueueJson("PUT", "/youtube/v3/playlists", E2eFixtures.playlistCreatedJson(pl.id, renamed.title, "unlisted"))
        assertEquals("unlisted", controller.setPlaylistPrivacy(renamed, "unlisted").getOrThrow().privacyStatus)

        harness.enqueueJson("POST", "/youtube/v3/playlistItems", """{"id":"pli-1"}""")
        assertTrue(controller.addToPlaylist(pl.id, "dQw4w9WgXcQ").isSuccess)

        harness.enqueueJson("PUT", "/youtube/v3/playlistItems", """{"id":"pli-1"}""")
        assertTrue(controller.movePlaylistItem(pl.id, "pli-1", "dQw4w9WgXcQ", 0).isSuccess)

        harness.enqueueJson("GET", "/youtube/v3/videos/getRating", E2eFixtures.getRatingJson("dQw4w9WgXcQ", "none"))
        harness.enqueue("POST", "/youtube/v3/videos/rate", E2eHttpHarness.MockResponse.empty(204))
        assertTrue(controller.rateVideo("dQw4w9WgXcQ", "LIKE").isSuccess)

        harness.enqueueJson("POST", "/youtube/v3/commentThreads", E2eFixtures.commentThreadJson("Ugz123", "dQw4w9WgXcQ", "Great video"))
        assertTrue(controller.postComment("dQw4w9WgXcQ", "UC1234567890123456789012", "Great video").isSuccess)

        harness.enqueueJson("POST", "/youtube/v3/comments", E2eFixtures.commentReplyJson("Ugz123.r1", "Ugz123", "Thanks"))
        assertTrue(controller.postReply("Ugz123", "Thanks").isSuccess)
    }

    @Test
    fun t4_s06_browserCookieSessionExpiry() = runTest {
        val now = 1_700_000_000L
        val rawCookies = E2eFixtures.netscapeCookiesTxt(sapisid = "s06-sap", loginInfo = "s06-log", expirySeconds = now + 7200)
        val parsed = YouTubeCookieFileParser.parse(rawCookies, now)
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val sealed = SessionEnvelopeCodec.encode(parsed, aesKey, now)
        val restored = SessionEnvelopeCodec.decode(sealed, { aesKey }, now)!!

        harness.requireSapisidAuth("s06-sap")
        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson("POST", "/youtubei/v1/browse", E2eFixtures.innerTubeBrowseJson(emptyList()))
        val browserStore = FakeBrowserStore()
        val controller = newController(browserStore = browserStore)
        assertTrue(controller.importBrowserSession(restored).isSuccess)
        val browserKey = controller.state.value.browserLibraryKey
        assertTrue(browserKey.startsWith("browser:"))

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson("POST", "/youtubei/v1/browse", E2eFixtures.innerTubeBrowseJson(listOf(sampleVideo("wl000000001"))))
        assertEquals(listOf("wl000000001"), controller.loadWatchLater().getOrThrow().items.map { it.id })

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson("POST", "/youtubei/v1/browse/edit_playlist", E2eFixtures.innerTubeStatusOkJson())
        assertTrue(controller.editWatchLater("wl000000001", add = true).isSuccess)

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson("POST", "/youtubei/v1/browse", E2eFixtures.innerTubeBrowseJson(listOf(sampleVideo("ll000000001"))))
        assertEquals(listOf("ll000000001"), controller.loadLikedVideos().getOrThrow().items.map { it.id })

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueUnauthorized("POST", "/youtubei/v1/browse")
        val expiredRes = controller.loadWatchLater()
        assertTrue(expiredRes.isFailure)
        assertFalse(controller.state.value.browserSessionConnected)
        assertEquals("", controller.state.value.browserLibraryKey)
        assertEquals(AccountStrings().browserSessionExpired, controller.state.value.statusNotice)
        assertEquals(1, browserStore.clearCount)
    }

    @Test
    fun t4_s07_accountSwitchSignOutRace() = runTest {
        val gate = CompletableDeferred<AuthTokenResult>()
        val auth = FakeAuthGateway(authorizeHandler = { _, _ -> gate.await() })
        val subStore = FakeSubStore()
        val browserStore = FakeBrowserStore()
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "userA@example.com"),
        )
        val controller = newController(auth = auth, browserStore = browserStore, subStore = subStore, prefs = prefs)
        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("guest000001")), null) })
        vm.loadHome("en", cacheNamespace = "google:userA@example.com", homePageLoader = { SearchPage(listOf(sampleVideo("userA000001")), null) })

        val syncJob = async { controller.syncAccountSubscriptions() }
        yield()
        assertTrue(AccountOperationKey.SUBSCRIPTIONS in controller.state.value.activeOperations)

        controller.signOut()
        vm.clearHomeCache("google:userA@example.com")
        assertTrue(syncJob.await().isFailure)
        assertTrue(subStore.replaced.isEmpty())
        assertTrue(subStore.cleared.contains("userA@example.com"))

        val sessionB = YouTubeCookieFileParser.parse(E2eFixtures.netscapeCookiesTxt(sapisid = "s07-sap"), 1_700_000_000L)
        harness.requireSapisidAuth("s07-sap")
        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson("POST", "/youtubei/v1/browse", E2eFixtures.innerTubeBrowseJson(emptyList()))
        assertTrue(controller.importBrowserSession(sessionB).isSuccess)
        val bKey = controller.state.value.browserLibraryKey
        assertTrue(controller.createPlaylist("Blocked For Browser").isFailure)

        controller.signOut()
        assertTrue(subStore.cleared.contains(bKey))
        assertNull(controller.state.value.activeLibraryAccountKey)
    }

    @Test
    fun t4_s08_shortsBingeAndWatchReturn() = runTest {
        val session = YouTubeCookieFileParser.parse(E2eFixtures.netscapeCookiesTxt(sapisid = "s08-sap"), 1_700_000_000L)
        harness.requireSapisidAuth("s08-sap")
        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        val firstShortsBrowseJson = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"reelItemRenderer":{"videoId":"sh000000001","title":{"simpleText":"Short 1"}}},{"videoRenderer":{"videoId":"vid00000001","title":{"runs":[{"text":"Regular 1"}]}}},{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"sh-p2"}}}}]}}]}}}}]}}}"""
        harness.enqueueJson("POST", "/youtubei/v1/browse", firstShortsBrowseJson)
        val controller = newController(browserStore = FakeBrowserStore(session))
        val home = controller.loadPersonalizedHome().getOrThrow()
        val initialShorts = home.items.filter { it.kind == "shorts" }
        assertEquals(listOf("sh000000001"), initialShorts.map { it.id })

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        val shortsBrowseJson = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"reelItemRenderer":{"videoId":"sh000000002","title":{"simpleText":"Short 2"}}},{"reelItemRenderer":{"videoId":"sh000000001","title":{"simpleText":"Short 1"}}},{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"sh-p2"}}}}]}}]}}}}]}}}"""
        harness.enqueueJson("POST", "/youtubei/v1/browse", shortsBrowseJson)
        val cont = loadShortsContinuation(initialShorts, home.continuation) { tok ->
            controller.loadPersonalizedHome(tok).getOrThrow()
        }
        assertEquals(listOf("sh000000002"), cont.items.map { it.id })
        assertEquals(PlaybackPipAspectRatio(9, 16), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = true))

        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("sh000000002", 10L, "vid00000001", 11L, Player.STATE_READY))
        assertEquals(PlaybackPipAspectRatio(16, 9), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = false))
        assertEquals(25_000L, PlaybackResumePolicy.position(true, false) { 25_000L })
    }

    @Test
    fun t4_s09_fullscreenSeekCaptions403Pip() {
        val js = "var _yt_player={};(function(g){var window=this;var signatureTimestamp=19999;" +
            "var sigFn=function(a){a=a.split('');return a.join('');};" +
            "var nFn=function(a){return a;};" +
            "x.sig||sigFn(a);x.get('n'))&&(b=nFn(b));})(_yt_player);"
        harness.enqueue("GET", "/s/player/s09/base.js", E2eHttpHarness.MockResponse.text(js))
        val cache = YoutubePlayerScriptCache { normalized ->
            val path = java.net.URI(normalized).path
            httpClient.newCall(Request.Builder().url(harness.url(path)).build()).execute().use { it.body!!.string() }
        }
        val script = cache.load("/s/player/s09/base.js")
        val normalized = YoutubePlayerScriptScopeNormalizer.prepare(script.source)
        val exec = YoutubePlayerTransformLocator.locateExecutable(normalized)
        assertEquals("sigFn", exec.functions.signature)
        assertEquals("nFn", exec.functions.throttling)

        val transformed = YoutubePlayerUrlTransformer.applyN("https://rr1.googlevideo.com/videoplayback?itag=18&n=oldN", "newN")
        assertNotNull(YoutubePlayerUrlTransformer.acceptUrlNTransform("https://rr1.googlevideo.com/videoplayback?itag=18&n=oldN", transformed!!))

        val playerJson = JSONObject(
            E2eFixtures.innerTubePlayerJson(
                "dQw4w9WgXcQ",
                durationSeconds = 120,
                captionUrl = "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en",
            ),
        )
        assertEquals(1, YouTubeCaptionTrackParser.parse(playerJson, "dQw4w9WgXcQ").size)
        assertEquals(3, YoutubeChapterParser.parse("0:00 Start\n0:20 Mid\n0:55 End").size)

        val r1 = qualitySwitchAlternateClientRetry(0, 1080, 403, "ANDROID")!!
        val r2 = qualitySwitchAlternateClientRetry(r1.nextAttempt, 1080, 403, r1.preferredClientName, r1.excludedClientNames)!!
        assertEquals("IOS", r2.preferredClientName)
        assertTrue(PlaybackRecoveryPolicy.shouldRetryPlayerError(true, 1, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403))

        assertEquals(50_000L, PlaybackSeekPolicy.target(40_000L, 120_000L, 10_000L))
        assertTrue(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, true, false, false))
    }

    @Test
    fun t4_s10_settingsBackupPrivacyBench() {
        val prefs = InMemoryPrefs()
        val pbPrefs = PlaybackStreamPreferences(720, h264Only = true, fps30Only = true, audioOnly = false, decoderMode = PlaybackDecoderMode.HARDWARE_PREFERRED)
        val dlPrefs = DownloadStreamPreferences(720)
        FirstRunSetupPreferences.save(prefs, FirstRunSetupSelection("uk", 1.15f, false, pbPrefs, dlPrefs))

        val snap = SettingsTransferRepository.Snapshot(
            language = "uk",
            darkTheme = false,
            discoveryTopic = "physics",
            discoveryLanguage = "uk",
            maxHeight = 720,
            h264Only = true,
            fps30Only = true,
            audioOnly = false,
            resumePlayback = false,
            bufferSeconds = 120,
            bufferMiB = 128,
            uiScale = UiScaleOptions.normalize(1.15f),
            decoderMode = PlaybackDecoderMode.HARDWARE_PREFERRED,
        )
        val restored = SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), snap)
        assertEquals(0L, PlaybackResumePolicy.position(restored.resumePlayback, false) { 25_000L })
        assertEquals(120_000, PlaybackBufferPreferences(maximumSeconds = restored.bufferSeconds, memoryLimitMiB = restored.bufferMiB).toMedia3Policy().maximumBufferMs)

        assertTrue(DecoderBenchmarkEngine.isHardwareProfileAvailable(33))
        assertFalse(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(5L, 1000L, 30.0, 60_000L))
        val benchText = benchmarkReport(
            listOf(
                AndroidDecoderBenchmarkResult(
                    AndroidDecoderProfile.HARDWARE_ONLY, "OK", "c2.qti.avc", 1, "video/avc", 30.0, 60,
                    15.0, 28.0, 80.0, 90.0, 2048.0, 1800L, 5L, 0L, 3.0, 60.0, 60.05, 0.2, "unavailable",
                ),
            ),
        )
        val cpu = ResourceUsageSampler.cpuPercentOneCore(300L, 2_000L)
        val diagText = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot(
                "1.0", "14", 34, "AVD",
                VideoDecoderSnapshot("c2.qti.avc", "video/avc", PlaybackDecoderDiagnostics.HARDWARE_STATUS_HARDWARE),
                PlaybackBufferPreferences(120, 128),
                ResourceUsageSample(2_000L, cpu, 50_000L, 51_000L, null, null, null, 4096L, 2000L, 1980L),
            ),
        )
        assertFalse(benchText.lowercase(Locale.ROOT).contains("equalizer"))
        assertFalse(diagText.lowercase(Locale.ROOT).contains("equalizer"))

        val dir = resDir()
        val en = parseStrings(File(dir, "values/strings.xml"))
        val uk = parseStrings(File(dir, "values-uk/strings.xml"))
        val ru = parseStrings(File(dir, "values-ru/strings.xml"))
        assertEquals(en.keys, uk.keys)
        assertEquals(en.keys, ru.keys)
    }
}
