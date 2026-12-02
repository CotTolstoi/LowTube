package com.lowtube.android.e2e

import androidx.media3.common.Player
import com.lowtube.android.Channel as ChannelRoute
import com.lowtube.android.DecoderBenchmark
import com.lowtube.android.Downloads
import com.lowtube.android.Library
import com.lowtube.android.Main
import com.lowtube.android.MainActivity
import com.lowtube.android.Player as PlayerRoute
import com.lowtube.android.Queue
import com.lowtube.android.Settings
import com.lowtube.android.data.AccountMessageStore
import com.lowtube.android.data.AccountOperationKey
import com.lowtube.android.data.AccountSessionController
import com.lowtube.android.data.AccountSessionState
import com.lowtube.android.data.AccountStrings
import com.lowtube.android.data.AccountSubscriptionStore
import com.lowtube.android.data.AuthTokenResult
import com.lowtube.android.data.BrowserSessionStorage
import com.lowtube.android.data.DownloadStreamPreferences
import com.lowtube.android.data.GoogleAccountProfile
import com.lowtube.android.data.GoogleAuthGateway
import com.lowtube.android.data.GoogleProfileAvatarPolicy
import com.lowtube.android.data.GoogleSignInResult
import com.lowtube.android.data.InMemoryAccountPreferencesStore
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.PlayServicesGoogleAuthGateway
import com.lowtube.android.data.PlaybackBufferPreferences
import com.lowtube.android.data.PlaybackDecoderMode
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.SearchHistoryPolicy
import com.lowtube.android.data.SharedPreferencesAccountPreferencesStore
import com.lowtube.android.data.SubscriptionFeedRefreshPolicy
import com.lowtube.android.data.UiScaleOptions
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserCookie
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeBrowserSessionExpiredException
import com.lowtube.android.data.YouTubeCookieFileParser
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.data.retryAfterSeconds
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.ui.main.FeedAutoPaginationPolicy
import com.lowtube.android.ui.main.FeedPagePolicy
import com.lowtube.android.ui.main.ForYouMixer
import com.lowtube.android.ui.main.SearchUiState
import com.lowtube.android.ui.main.SearchViewModel
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import com.lowtube.android.ui.playback.MAX_SHORTS_EMPTY_PAGES_PER_GESTURE
import com.lowtube.android.ui.playback.MAX_SHORTS_SESSION_ITEMS
import com.lowtube.android.ui.playback.PlaybackPictureInPicturePolicy
import com.lowtube.android.ui.playback.PlaybackPipAspectRatio
import com.lowtube.android.ui.playback.PlaybackPreloadPolicy
import com.lowtube.android.ui.playback.PlaybackRequestPolicy
import com.lowtube.android.ui.playback.loadShortsContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import kotlinx.serialization.ExperimentalSerializationApi
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Opaque-box JVM E2E Tier 1 (happy-path) and Tier 2 (boundary/edge/error) suite
 * covering F01-F09 + F18 (R3 isolated auth/account flows) against real production code.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalSerializationApi::class)
class E2eBrowseAccountTest {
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
        title: String = "Sample $id",
        channel: String = "Channel",
        channelId: String = "UC1234567890123456789012",
        kind: String = "video",
        publishedAtMs: Long = 1_700_000_000_000L,
        thumbnailUrl: String = "",
    ) = VideoItem(
        id = id,
        title = title,
        channel = channel,
        channelId = channelId,
        kind = kind,
        thumbnailUrl = thumbnailUrl,
        url = "https://www.youtube.com/watch?v=$id",
        publishedAtMs = publishedAtMs,
    )

    private fun fakeRepo(
        onRecommend: suspend (String, String, String, String?) -> SearchPage = { _, _, _, _ ->
            SearchPage(emptyList(), null)
        },
    ): InnerTubeSearchRepository = object : InnerTubeSearchRepository(context = null) {
        override suspend fun recommendations(
            language: String,
            topic: String,
            discoveryLanguage: String,
            continuation: String?,
        ): SearchPage = onRecommend(language, topic, discoveryLanguage, continuation)
    }

    private class FakeAuthGateway(
        var signInHandler: suspend (Boolean) -> GoogleSignInResult = {
            GoogleSignInResult.Success(
                GoogleAccountProfile(
                    subject = "sub-e2e-1",
                    email = "e2e@example.com",
                    displayName = "E2E User",
                    pictureUrl = "https://lh3.googleusercontent.com/a/e2e",
                ),
            )
        },
        var authorizeHandler: suspend (String, String?) -> AuthTokenResult = { _, _ ->
            AuthTokenResult.Success("tok-e2e-1")
        },
        var signOutHandler: suspend (String?) -> Unit = {},
    ) : GoogleAuthGateway {
        val signInCalls = mutableListOf<Boolean>()
        val requestedScopes = mutableListOf<Pair<String, String?>>()
        val signOutEmails = mutableListOf<String?>()

        override suspend fun signIn(
            activityContext: android.content.Context?,
            filterByAuthorized: Boolean,
        ): GoogleSignInResult {
            signInCalls += filterByAuthorized
            return signInHandler(filterByAuthorized)
        }

        override suspend fun authorizeYouTubeScope(scope: String): AuthTokenResult =
            authorizeYouTubeScope(scope, null)

        override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?): AuthTokenResult {
            requestedScopes += scope to accountEmail
            return authorizeHandler(scope, accountEmail)
        }

        override suspend fun signOut(currentEmail: String?) {
            signOutEmails += currentEmail
            signOutHandler(currentEmail)
        }
    }

    private class FakeBrowserSessionStorage(
        var stored: YouTubeBrowserSession? = null,
    ) : BrowserSessionStorage {
        var saveCount = 0
        var clearCount = 0

        override fun read(uri: android.net.Uri): YouTubeBrowserSession =
            stored ?: throw IOException("No browser session")

        override fun read(file: File): YouTubeBrowserSession =
            stored ?: throw IOException("No browser session")

        override fun save(session: YouTubeBrowserSession) {
            stored = session
            saveCount++
        }

        override fun load(): YouTubeBrowserSession? = stored

        override fun clear() {
            stored = null
            clearCount++
        }
    }

    private class FakeSubscriptionStore : AccountSubscriptionStore {
        val replaced = linkedMapOf<String, List<YouTubeSubscription>>()
        val updated = mutableListOf<Triple<String, String, Boolean>>()
        val clearedKeys = mutableListOf<String>()

        override fun replaceYouTubeAccountSubscriptions(
            accountEmail: String,
            subscriptions: List<YouTubeSubscription>,
            syncedAt: Long,
        ) {
            replaced[accountEmail] = subscriptions
        }

        override fun setYouTubeAccountSubscription(
            accountEmail: String,
            channelId: String,
            title: String,
            subscribed: Boolean,
            syncedAt: Long,
        ) {
            updated += Triple(accountEmail, channelId, subscribed)
        }

        override fun clearYouTubeAccountSubscriptions(accountEmail: String) {
            clearedKeys += accountEmail
            replaced.remove(accountEmail)
        }
    }

    private class FakeMessageStore(var text: String = "") : AccountMessageStore {
        override fun load(): String = text
        override fun save(message: String) {
            text = message
        }
    }

    private fun newController(
        authGateway: FakeAuthGateway = FakeAuthGateway(),
        browserStore: FakeBrowserSessionStorage = FakeBrowserSessionStorage(),
        subStore: FakeSubscriptionStore = FakeSubscriptionStore(),
        msgStore: FakeMessageStore = FakeMessageStore(),
        prefsStore: InMemoryAccountPreferencesStore = InMemoryAccountPreferencesStore(),
        nowSeconds: () -> Long = { 1_700_000_000L },
        resolutionHandler: (suspend (AuthTokenResult.ResolutionRequired) -> AuthTokenResult)? = null,
    ): AccountSessionController {
        val dataApi = YouTubeDataApiRepository(harness.baseUrl())
        val historyApi = YouTubeAccountHistoryRepository(
            baseUrl = harness.baseUrl(),
            client = httpClient,
            pageParser = InnerTubeSearchRepository(context = null),
            nowMs = { nowSeconds() * 1000L },
        )
        return AccountSessionController(
            authGateway = authGateway,
            dataApiRepo = dataApi,
            accountHistoryRepo = historyApi,
            browserSessionStore = browserStore,
            libraryRepo = subStore,
            messageStore = msgStore,
            preferencesStore = prefsStore,
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = dispatcher,
            nowSeconds = nowSeconds,
            resolutionHandler = resolutionHandler,
        )
    }

    private fun testBrowserSession(
        sapisid: String = "e2e-sap-token",
        loginInfo: String = "e2e-login-1",
        expiry: Long = 1_800_000_000L,
    ) = YouTubeBrowserSession(
        listOf(
            YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", sapisid, expiry, true),
            YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", loginInfo, expiry, true),
        ),
    )

    // =========================================================================
    // F01 — Shell & Top-Level Navigation (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f01_navKeysDistinct() {
        val channelRoute = ChannelRoute("https://www.youtube.com/@test")
        val destinations = listOf(Main, Settings, Library, Queue, Downloads, DecoderBenchmark, PlayerRoute, channelRoute)
        assertEquals(8, destinations.toSet().size)
        assertEquals(Main, Main)
        assertEquals(channelRoute, ChannelRoute("https://www.youtube.com/@test"))
        assertNotEquals(Main, Downloads)
    }

    @Test
    fun t1_f01_navKeySerialUnique() {
        val descriptors = listOf(
            Main.serializer().descriptor,
            Settings.serializer().descriptor,
            Library.serializer().descriptor,
            Queue.serializer().descriptor,
            Downloads.serializer().descriptor,
            DecoderBenchmark.serializer().descriptor,
            PlayerRoute.serializer().descriptor,
            ChannelRoute.serializer().descriptor,
        )
        val names = descriptors.map { it.serialName }
        assertTrue(names.all { it.isNotBlank() })
        assertEquals(8, names.toSet().size)
    }

    @Test
    fun t1_f01_openDownloadsAction() {
        assertEquals("com.lowtube.android.OPEN_DOWNLOADS", MainActivity.ACTION_OPEN_DOWNLOADS)
    }

    @Test
    fun t1_f01_tabSwitchRestores() = runTest {
        val vm = SearchViewModel(
            fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("homeVid0001")), null) },
        )
        vm.search("   ", "uk", emptySearchMessage = "Enter query", pageSize = 30)
        assertTrue(vm.state.value.searched)
        assertEquals("Enter query", vm.state.value.error)

        vm.loadHome("uk", pageSize = 25)
        assertTrue(vm.state.value.isHome)
        assertEquals(1, vm.state.value.items.size)

        vm.showSearch("Failed", 25)
        assertFalse(vm.state.value.isHome)
        assertTrue(vm.state.value.searched)
        assertEquals("Enter query", vm.state.value.error)
        assertEquals(30, vm.state.value.displayLimit)
    }

    @Test
    fun t1_f01_uiScalePresets() {
        assertEquals(1.0f, UiScaleOptions.DEFAULT)
        UiScaleOptions.VALUES.forEach { preset ->
            assertEquals(preset, UiScaleOptions.normalize(preset))
        }
    }

    @Test
    fun t2_f01_navKeySerialNoArgs() {
        val noArgDescriptors = listOf(
            Main.serializer().descriptor,
            Settings.serializer().descriptor,
            Library.serializer().descriptor,
            Queue.serializer().descriptor,
            Downloads.serializer().descriptor,
            DecoderBenchmark.serializer().descriptor,
            PlayerRoute.serializer().descriptor,
        )
        noArgDescriptors.forEach { desc ->
            assertEquals(0, desc.elementsCount)
            assertFalse(desc.isNullable)
        }
        val channelDesc = ChannelRoute.serializer().descriptor
        assertEquals(1, channelDesc.elementsCount)
        assertEquals("url", channelDesc.getElementName(0))
        assertFalse(channelDesc.isNullable)
    }

    @Test
    fun t2_f01_showSearchGuards() = runTest {
        val vm = SearchViewModel(
            fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("homeVid0002")), null) },
        )
        vm.search("   ", "en", emptySearchMessage = "Blank", pageSize = 20)
        vm.showSearch("Failed", 15)
        assertFalse(vm.state.value.isHome)
        assertTrue(vm.state.value.searched)
        assertEquals("Blank", vm.state.value.error)

        val homeOnlyVm = SearchViewModel(
            fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("homeVid0003")), null) },
        )
        homeOnlyVm.loadHome("en", pageSize = 25)
        assertTrue(homeOnlyVm.state.value.isHome)
        homeOnlyVm.showSearch("Failed", 15)
        assertFalse(homeOnlyVm.state.value.isHome)
        assertFalse(homeOnlyVm.state.value.searched)
        assertTrue(homeOnlyVm.state.value.items.isEmpty())
        assertEquals(15, homeOnlyVm.state.value.displayLimit)
    }

    @Test
    fun t2_f01_uiScaleOutOfRange() {
        listOf(0f, -1f, 0.5f, 2.5f, Float.NaN, Float.POSITIVE_INFINITY).forEach { invalid ->
            assertEquals(1.0f, UiScaleOptions.normalize(invalid))
        }
    }

    @Test
    fun t2_f01_pipEligibilityBounds() {
        assertTrue(
            PlaybackPictureInPicturePolicy.isEligible(
                isPlaying = true,
                playbackState = Player.STATE_READY,
                hasCurrentItem = true,
                hasLocalAudioTrack = false,
                audioOnly = false,
            ),
        )
        assertFalse(
            PlaybackPictureInPicturePolicy.isEligible(
                isPlaying = false,
                playbackState = Player.STATE_READY,
                hasCurrentItem = true,
                hasLocalAudioTrack = false,
                audioOnly = false,
            ),
        )
        listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_ENDED).forEach { state ->
            assertFalse(
                PlaybackPictureInPicturePolicy.isEligible(
                    isPlaying = true,
                    playbackState = state,
                    hasCurrentItem = true,
                    hasLocalAudioTrack = false,
                    audioOnly = false,
                ),
            )
        }
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, false, false, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, true, true, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, true, false, true))
        assertEquals(PlaybackPipAspectRatio(9, 16), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = true))
        assertEquals(PlaybackPipAspectRatio(16, 9), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = false))
    }

    @Test
    fun t2_f01_accountKeyPriority() {
        val both = AccountSessionState(
            googleEmail = "user@example.com",
            browserSessionConnected = true,
            browserLibraryKey = "browser:1234567890abcdef",
        )
        assertEquals("user@example.com", both.activeLibraryAccountKey)

        val browserOnly = AccountSessionState(
            googleEmail = "",
            browserSessionConnected = true,
            browserLibraryKey = "browser:1234567890abcdef",
        )
        assertEquals("browser:1234567890abcdef", browserOnly.activeLibraryAccountKey)

        val disconnected = browserOnly.copy(browserSessionConnected = false)
        assertNull(disconnected.activeLibraryAccountKey)
        assertNull(AccountSessionState(browserSessionConnected = true, browserLibraryKey = "  ").activeLibraryAccountKey)
    }

    // =========================================================================
    // F02 — First-Run Setup Wizard (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f02_firstRunMsgLifecycle() {
        val controller = newController()
        assertEquals("", controller.state.value.firstRunYouTubeMessage)
        controller.setFirstRunMessage("Connected 5")
        assertEquals("Connected 5", controller.state.value.firstRunYouTubeMessage)
        controller.clearFirstRunMessage()
        assertEquals("", controller.state.value.firstRunYouTubeMessage)
    }

    @Test
    fun t1_f02_playbackHeightsValid() {
        PlaybackStreamPreferences.SUPPORTED_HEIGHTS.forEach { height ->
            val prefs = PlaybackStreamPreferences(maxHeight = height)
            assertEquals(height, prefs.maxHeight)
        }
    }

    @Test
    fun t1_f02_decoderModeMapping() {
        assertEquals(PlaybackDecoderMode.SYSTEM_DEFAULT, PlaybackDecoderMode.fromStoredValue("auto"))
        listOf("auto-copy", "d3d11va", "d3d11va-copy", "dxva2", "nvdec", "nvdec-copy").forEach { raw ->
            assertEquals(PlaybackDecoderMode.HARDWARE_PREFERRED, PlaybackDecoderMode.fromStoredValue(raw))
        }
        assertEquals(PlaybackDecoderMode.SOFTWARE_PREFERRED, PlaybackDecoderMode.fromStoredValue("no"))
    }

    @Test
    fun t1_f02_downloadBitratesValid() {
        DownloadStreamPreferences.SUPPORTED_AUDIO_BITRATES_KBPS.forEach { kbps ->
            val dl = DownloadStreamPreferences(maxHeight = 1080, h264Only = false, fps30Only = true, limitKiB = 512, audioBitrateKbps = kbps)
            assertEquals(kbps, dl.audioBitrateKbps)
            val pb = dl.asPlaybackPreferences(audioOnly = true)
            assertEquals(1080, pb.maxHeight)
            assertFalse(pb.h264Only)
            assertTrue(pb.fps30Only)
            assertTrue(pb.audioOnly)
        }
    }

    @Test
    fun t1_f02_bufferToMedia3Policy() {
        val policy = PlaybackBufferPreferences(
            maximumSeconds = 120,
            memoryLimitMiB = 128,
            backBufferMiB = 16,
            startupSeconds = 5,
        ).toMedia3Policy()
        assertEquals(50_000, policy.minimumBufferMs)
        assertEquals(120_000, policy.maximumBufferMs)
        assertEquals(5_000, policy.startupBufferMs)
        assertEquals(128 * 1024 * 1024, policy.targetBufferBytes)
        assertEquals(16 * 1049, policy.backBufferDurationMs)

        assertEquals(32, PlaybackBufferPreferences.memoryLimitForPcDefault(12))
        assertEquals(128, PlaybackBufferPreferences.memoryLimitForPcDefault(120))
        assertEquals(64, PlaybackBufferPreferences.memoryLimitForPcDefault(60))
    }

    @Test
    fun t2_f02_invalidPlaybackHeight() {
        listOf(0, -1, 721, 4320).forEach { bad ->
            try {
                PlaybackStreamPreferences(maxHeight = bad)
                fail("Expected IllegalArgumentException for height $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f02_invalidDownloadBitrate() {
        listOf(0, 64, 193, 512).forEach { bad ->
            try {
                DownloadStreamPreferences(audioBitrateKbps = bad)
                fail("Expected IllegalArgumentException for bitrate $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f02_downloadLimitBounds() {
        assertEquals(0, DownloadStreamPreferences(limitKiB = 0).limitKiB)
        assertEquals(1_048_576, DownloadStreamPreferences(limitKiB = 1_048_576).limitKiB)
        listOf(-1, 1_048_577).forEach { bad ->
            try {
                DownloadStreamPreferences(limitKiB = bad)
                fail("Expected IllegalArgumentException for limitKiB $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f02_decoderUnknownFallback() {
        listOf(null, "", "vulkan-x", "mediacodec-unknown").forEach { raw ->
            assertEquals(PlaybackDecoderMode.SYSTEM_DEFAULT, PlaybackDecoderMode.fromStoredValue(raw))
        }
    }

    @Test
    fun t2_f02_bufferBoundsRejected() {
        val invalidCases = listOf(
            { PlaybackBufferPreferences(maximumSeconds = 4) },
            { PlaybackBufferPreferences(maximumSeconds = 3601) },
            { PlaybackBufferPreferences(memoryLimitMiB = 15) },
            { PlaybackBufferPreferences(memoryLimitMiB = 1025) },
            { PlaybackBufferPreferences(backBufferMiB = -1) },
            { PlaybackBufferPreferences(backBufferMiB = 513) },
            { PlaybackBufferPreferences(startupSeconds = 0) },
            { PlaybackBufferPreferences(startupSeconds = 31) },
            { PlaybackBufferPreferences(maximumSeconds = 10, startupSeconds = 11) },
        )
        invalidCases.forEach { block ->
            try {
                block()
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertEquals(
            PlaybackBufferPreferences(),
            PlaybackBufferPreferences.fromStoredValues(maximumSeconds = 4, memoryLimitMiB = 15, backBufferMiB = -1, startupSeconds = 99),
        )
    }

    // =========================================================================
    // F03 — Search & Discovery, E01 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f03_textQueriesNotLinks() {
        assertFalse(SearchHistoryPolicy.isLink("kotlin coroutines tutorial"))
        assertFalse(SearchHistoryPolicy.isLink("музика для роботи 2026"))
        assertFalse(SearchHistoryPolicy.isLink("новости науки и техники"))
    }

    @Test
    fun t1_f03_searchViewModelPageSize() = runTest {
        val vm = SearchViewModel(fakeRepo())
        vm.setPageSize(40)
        assertEquals(40, vm.state.value.displayLimit)
        vm.setPageSize(40)
        assertEquals(40, vm.state.value.displayLimit)
    }

    @Test
    fun t1_f03_showSearchRestores() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("hm123456789")), null) })
        vm.search("   ", "en", emptySearchMessage = "Type query", pageSize = 20)
        vm.loadHome("en", pageSize = 25)
        assertTrue(vm.state.value.isHome)

        vm.showSearch("Error", 25)
        assertFalse(vm.state.value.isHome)
        assertTrue(vm.state.value.searched)
        assertEquals("Type query", vm.state.value.error)
        assertEquals(20, vm.state.value.displayLimit)
    }

    @Test
    fun t1_f03_topicAndLangNormalized() = runTest {
        val vm = SearchViewModel(fakeRepo { lang, topic, disc, _ ->
            SearchPage(listOf(sampleVideo("tp123456789", title = "$lang|$topic|$disc")), null)
        })
        vm.loadHome("uk", topic = "  music  ", discoveryLanguage = "uk")
        assertEquals("music", vm.state.value.homeTopic)
        assertEquals("uk", vm.state.value.discoveryLanguage)
        assertEquals("uk|music|uk", vm.state.value.items.single().title)

        vm.loadHome("en", topic = "   ", discoveryLanguage = "en", force = true)
        assertEquals("science and technology", vm.state.value.homeTopic)
        assertEquals("en", vm.state.value.discoveryLanguage)
    }

    @Test
    fun t1_f03_bufferedRevealBeforeNet() = runTest {
        var loaderCalls = 0
        val vm = SearchViewModel(fakeRepo())
        vm.loadHome(
            language = "en",
            pageSize = 2,
            homePageLoader = { token ->
                loaderCalls++
                if (token == null) {
                    SearchPage(
                        items = (1..5).map { sampleVideo("bufVid0000$it") },
                        continuation = "cont-2",
                    )
                } else {
                    SearchPage(listOf(sampleVideo("netVid00006")), null)
                }
            },
        )
        assertEquals(1, loaderCalls)
        assertEquals(2, vm.state.value.displayLimit)

        vm.loadMore(pageSize = 2)
        assertEquals(1, loaderCalls)
        assertEquals(4, vm.state.value.displayLimit)

        vm.loadMore(pageSize = 2)
        assertEquals(1, loaderCalls)
        assertEquals(5, vm.state.value.displayLimit)

        vm.loadMore(pageSize = 2)
        assertEquals(2, loaderCalls)
        assertEquals(6, vm.state.value.items.size)
    }

    @Test
    fun t2_f03_e01BlocksSchemes() {
        assertTrue(SearchHistoryPolicy.isLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(SearchHistoryPolicy.isLink("http://youtu.be/dQw4w9WgXcQ"))
        assertTrue(SearchHistoryPolicy.isLink("ftp://example.org/file"))
        assertTrue(SearchHistoryPolicy.isLink("custom+app://open/video"))
    }

    @Test
    fun t2_f03_e01BlocksYoutubeUrls() {
        assertTrue(SearchHistoryPolicy.isLink("youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(SearchHistoryPolicy.isLink("www.youtube.com/@LowStream"))
        assertTrue(SearchHistoryPolicy.isLink("m.youtube.com/shorts/abc12345678"))
        assertTrue(SearchHistoryPolicy.isLink("music.youtube.com/playlist?list=PL1234567890"))
        assertTrue(SearchHistoryPolicy.isLink("youtu.be/dQw4w9WgXcQ"))
    }

    @Test
    fun t2_f03_e01AllowsLookalikeText() {
        assertFalse(SearchHistoryPolicy.isLink("how youtube.com works"))
        assertFalse(SearchHistoryPolicy.isLink("youtube.com.example.org/watch"))
        assertFalse(SearchHistoryPolicy.isLink("myyoutu.be/test"))
    }

    @Test
    fun t2_f03_blankSearchNoNetwork() = runTest {
        var repoCalls = 0
        val vm = SearchViewModel(fakeRepo { _, _, _, _ ->
            repoCalls++
            SearchPage(emptyList(), null)
        })
        vm.search("   \t\n ", "en", emptySearchMessage = "Empty query")
        assertTrue(vm.state.value.searched)
        assertFalse(vm.state.value.loading)
        assertEquals("Empty query", vm.state.value.error)
        assertEquals(0, repoCalls)
    }

    @Test
    fun t2_f03_invalidPageSizeAndLang() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("clamp000001")), null) })
        listOf(0, -5, 251).forEach { bad ->
            try {
                vm.setPageSize(bad)
                fail("Expected IllegalArgumentException for pageSize $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        vm.loadHome("en", topic = "a".repeat(250), discoveryLanguage = "xx")
        assertEquals(200, vm.state.value.homeTopic.length)
        assertEquals("any", vm.state.value.discoveryLanguage)
    }

    // =========================================================================
    // F04 — Home / For You Feed, E02 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f04_homePersonalizedLoads() = runTest {
        val vm = SearchViewModel(fakeRepo())
        vm.loadHome(
            language = "en",
            cacheNamespace = "google:u1",
            homePageLoader = { SearchPage(listOf(sampleVideo("pers0000001")), "next-1") },
        )
        assertTrue(vm.state.value.isHome)
        assertTrue(vm.state.value.homeUsingPersonalizedSource)
        assertNull(vm.state.value.homeNotice)
        assertEquals(listOf("pers0000001"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t1_f04_forYouMix3to1And1to1() {
        val explore = (1..6).map { sampleVideo("exp0000000$it") }
        val followed = (1..2).map { sampleVideo("fol0000000$it", publishedAtMs = 2_000L - it) }

        val mix3to1 = ForYouMixer.blend(explore, followed, limit = 8, explorePerFollowed = 3)
        assertEquals(
            listOf("exp00000001", "exp00000002", "exp00000003", "fol00000001", "exp00000004", "exp00000005", "exp00000006", "fol00000002"),
            mix3to1.map { it.id },
        )

        val mix1to1 = ForYouMixer.blend(explore.take(2), followed, limit = 4, explorePerFollowed = 1)
        assertEquals(listOf("exp00000001", "fol00000001", "exp00000002", "fol00000002"), mix1to1.map { it.id })
    }

    @Test
    fun t1_f04_forYouHistoryAffinity() {
        val history = listOf(sampleVideo("watched0001", title = "Quantum Physics", channelId = "UCaaaaaaaaaaaaaaaaaaaaaa"))
        val watchedSameTopic = sampleVideo("watched0001", title = "Quantum Physics", channelId = "UCbbbbbbbbbbbbbbbbbbbbbb")
        val matchingNew = sampleVideo("matchNew001", title = "Quantum Optics", channelId = "UCaaaaaaaaaaaaaaaaaaaaaa")
        val unrelated = sampleVideo("unrelat0001", title = "Cooking Pasta", channelId = "UCbbbbbbbbbbbbbbbbbbbbbb")

        val blended = ForYouMixer.blend(
            exploreItems = listOf(unrelated, watchedSameTopic, matchingNew),
            followedChannelItems = emptyList(),
            recentWatchHistory = history,
        )
        assertEquals("matchNew001", blended.first().id)
        assertEquals("watched0001", blended.last().id)
    }

    @Test
    fun t1_f04_feedPagePolicySlices() {
        assertTrue(FeedPagePolicy.hasBufferedResults(availableCount = 30, displayLimit = 25))
        assertFalse(FeedPagePolicy.hasBufferedResults(availableCount = 25, displayLimit = 25))
        assertEquals(25, FeedPagePolicy.nextDisplayLimit(0, 25, 60))
        assertEquals(50, FeedPagePolicy.nextDisplayLimit(25, 25, 60))
        assertEquals(60, FeedPagePolicy.nextDisplayLimit(50, 25, 60))
    }

    @Test
    fun t1_f04_homeCacheAndClear() = runTest {
        var calls = 0
        val vm = SearchViewModel(fakeRepo { _, _, _, _ ->
            calls++
            SearchPage(listOf(sampleVideo("cache00000$calls")), null)
        })
        vm.loadHome("en", cacheNamespace = "acct-a")
        vm.loadHome("en", cacheNamespace = "acct-b")
        assertEquals(2, calls)

        vm.clearHomeCache("acct-a")
        vm.loadHome("en", cacheNamespace = "acct-b")
        assertEquals(2, calls)

        vm.loadHome("en", cacheNamespace = "acct-a")
        assertEquals(3, calls)
    }

    @Test
    fun t2_f04_e02InitialErrorFallback() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("gen00000001")), null) })
        vm.loadHome(
            language = "en",
            homePageLoader = { throw IOException("Personalized backend 500") },
            personalizedFallbackMessage = "Fallback active",
        )
        assertFalse(vm.state.value.homeUsingPersonalizedSource)
        assertEquals("Fallback active", vm.state.value.homeNotice)
        assertEquals(listOf("gen00000001"), vm.state.value.items.map { it.id })
        assertNull(vm.state.value.error)
    }

    @Test
    fun t2_f04_e02InitialEmptyFallback() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("genEmpty001")), null) })
        vm.loadHome(
            language = "en",
            homePageLoader = { SearchPage(emptyList(), null) },
            personalizedFallbackMessage = "Empty personalized fallback",
        )
        assertFalse(vm.state.value.homeUsingPersonalizedSource)
        assertEquals("Empty personalized fallback", vm.state.value.homeNotice)
        assertEquals(listOf("genEmpty001"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t2_f04_e02MidStreamFallback() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, _ ->
            SearchPage(listOf(sampleVideo("pers0000001"), sampleVideo("genMore0002")), "gen-cont-2")
        })
        vm.loadHome(
            language = "en",
            pageSize = 1,
            homePageLoader = { token ->
                if (token == null) SearchPage(listOf(sampleVideo("pers0000001")), "pers-cont-2")
                else throw IOException("Token expired")
            },
            personalizedFallbackMessage = "Switched to general picks",
        )
        assertTrue(vm.state.value.homeUsingPersonalizedSource)
        vm.loadMore(pageSize = 1, personalizedFallbackMessage = "Switched to general picks")
        assertFalse(vm.state.value.homeUsingPersonalizedSource)
        assertEquals("Switched to general picks", vm.state.value.homeNotice)
        assertEquals(0, vm.state.value.continuationPagesLoaded)
        assertEquals("gen-cont-2", vm.state.value.continuation)
        assertEquals(listOf("pers0000001", "genMore0002"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t2_f04_duplicateTokenStops() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, token ->
            when (token) {
                null -> SearchPage(listOf(sampleVideo("dupTok00001")), "tok-loop")
                "tok-loop" -> SearchPage(listOf(sampleVideo("dupTok00002")), "tok-loop")
                else -> throw AssertionError("Unexpected token $token")
            }
        })
        vm.loadHome("en", pageSize = 1)
        vm.loadMore(pageSize = 1)
        assertNull(vm.state.value.continuation)
        assertTrue(vm.state.value.paginationStopped)
        assertNotNull(vm.state.value.error)
    }

    @Test
    fun t2_f04_forYouLimitZeroAndDupes() {
        val shared = sampleVideo("sharedId001")
        assertTrue(ForYouMixer.blend(listOf(shared), listOf(shared), limit = 0).isEmpty())

        val explore = (1..12).map { sampleVideo("expClamp0${it.toString().padStart(2, '0')}") } + shared
        val followed = listOf(shared, sampleVideo("folUnique01"))
        val result = ForYouMixer.blend(explore, followed, explorePerFollowed = 99)
        assertEquals(1, result.count { it.id == "sharedId001" })
        // explorePerFollowed=99 clamps to 10 explore items before first followed item
        assertEquals("folUnique01", result[10].id)
    }

    // =========================================================================
    // F05 — Subscriptions Feed & Management, E03 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f05_refreshPresets012() {
        val p0 = SubscriptionFeedRefreshPolicy.fromPreset(0)
        val p1 = SubscriptionFeedRefreshPolicy.fromPreset(1)
        val p2 = SubscriptionFeedRefreshPolicy.fromPreset(2)
        assertEquals(SubscriptionFeedRefreshPolicy(2, 1, 30), p0)
        assertEquals(SubscriptionFeedRefreshPolicy(4, 2, 15), p1)
        assertEquals(SubscriptionFeedRefreshPolicy(6, 3, 15), p2)
    }

    @Test
    fun t1_f05_followedSortedNewest() {
        val older = sampleVideo("vidB0000001", publishedAtMs = 1_000L)
        val tieA = sampleVideo("vidA0000002", publishedAtMs = 2_000L)
        val tieB = sampleVideo("vidB0000002", publishedAtMs = 2_000L)
        val blended = ForYouMixer.blend(emptyList(), listOf(older, tieB, tieA))
        assertEquals(listOf("vidA0000002", "vidB0000002", "vidB0000001"), blended.map { it.id })
    }

    @Test
    fun t1_f05_subOpsDecoupledLocks() = runTest {
        val subsGate = CompletableDeferred<AuthTokenResult>()
        val homeGate = CompletableDeferred<AuthTokenResult>()
        val auth = FakeAuthGateway(
            authorizeHandler = { scope, _ ->
                if (scope == PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE && !subsGate.isCompleted) {
                    subsGate.await()
                } else {
                    homeGate.await()
                }
            },
        )
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(
                SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "e2e@example.com",
                SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_NAME to "E2E",
            ),
        )
        val controller = newController(authGateway = auth, prefsStore = prefs)
        val subJob = async { controller.syncAccountSubscriptions() }
        yield()
        assertTrue(AccountOperationKey.SUBSCRIPTIONS in controller.state.value.activeOperations)

        val homeJob = async { controller.loadPersonalizedHome() }
        yield()
        assertEquals(
            setOf(AccountOperationKey.SUBSCRIPTIONS, AccountOperationKey.HOME),
            controller.state.value.activeOperations,
        )

        subsGate.complete(AuthTokenResult.Cancelled("subs cancelled"))
        homeGate.complete(AuthTokenResult.Cancelled("home cancelled"))
        assertTrue(subJob.await().isFailure)
        assertTrue(homeJob.await().isFailure)
        assertTrue(controller.state.value.activeOperations.isEmpty())
    }

    @Test
    fun t1_f05_signOutClearsSubsKeys() = runTest {
        val session = testBrowserSession()
        val browserStore = FakeBrowserSessionStorage(session)
        val subStore = FakeSubscriptionStore()
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(
                SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "google-user@example.com",
                SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_NAME to "Google User",
            ),
        )
        val auth = FakeAuthGateway()
        val controller = newController(authGateway = auth, browserStore = browserStore, subStore = subStore, prefsStore = prefs)
        val expectedBrowserKey = session.libraryKey(1_700_000_000L)
        assertEquals("google-user@example.com", controller.state.value.activeLibraryAccountKey)
        assertEquals(expectedBrowserKey, controller.state.value.browserLibraryKey)

        controller.signOut()
        assertTrue(subStore.clearedKeys.contains("google-user@example.com"))
        assertTrue(subStore.clearedKeys.contains(expectedBrowserKey))
        assertEquals(1, browserStore.clearCount)
        assertEquals(listOf("google-user@example.com"), auth.signOutEmails)
        assertNull(controller.state.value.activeLibraryAccountKey)
    }

    @Test
    fun t1_f05_retryAfterHttpDate() {
        val dateFormat = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val futureHeader = dateFormat.format(Date(System.currentTimeMillis() + 30_000L))
        harness.enqueueRateLimited("GET", "/feeds/videos.xml", "25")
        harness.enqueueRateLimited("GET", "/feeds/videos.xml", futureHeader)

        httpClient.newCall(Request.Builder().url(harness.url("/feeds/videos.xml")).build()).execute().use { resp ->
            assertEquals(429, resp.code)
            assertEquals(25L, retryAfterSeconds(resp.header("Retry-After"), fallback = 10L, maximum = 120L))
        }
        httpClient.newCall(Request.Builder().url(harness.url("/feeds/videos.xml")).build()).execute().use { resp ->
            assertEquals(429, resp.code)
            val parsed = retryAfterSeconds(resp.header("Retry-After"), fallback = 10L, maximum = 120L)
            assertTrue("Expected HTTP-date Retry-After in 15..35s, got $parsed", parsed in 15L..35L)
        }
    }

    @Test
    fun t2_f05_invalidRefreshPreset() {
        listOf(-1, 3, 99).forEach { bad ->
            try {
                SubscriptionFeedRefreshPolicy.fromPreset(bad)
                fail("Expected IllegalArgumentException for preset $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f05_subsApiHttpErrorMapped() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        val expected = mapOf(
            401 to "YouTube authorization expired. Sync again to renew access.",
            403 to "YouTube denied access. Check API availability and the youtube.readonly permission.",
            404 to "The YouTube subscriptions endpoint is unavailable.",
        )
        expected.forEach { (code, msg) ->
            harness.clearRequests()
            harness.enqueueJson("GET", "/youtube/v3/subscriptions", E2eFixtures.apiErrorJson("err", "fail"), status = code)
            try {
                repo.subscriptions("tok-sub")
                fail("Expected IOException for HTTP $code")
            } catch (e: IOException) {
                assertEquals(msg, e.message)
            }
            val req = harness.lastRequest("/youtube/v3/subscriptions")
            assertNotNull(req)
            assertEquals("Bearer tok-sub", req!!.header("authorization"))
        }
    }

    @Test
    fun t2_f05_atom503RetryAfterClamp() {
        harness.enqueueServiceUnavailable("GET", "/feeds/videos.xml", "99999")
        harness.enqueueRateLimited("GET", "/feeds/videos.xml", "0")

        httpClient.newCall(Request.Builder().url(harness.url("/feeds/videos.xml")).build()).execute().use { resp ->
            assertEquals(503, resp.code)
            assertEquals(120L, retryAfterSeconds(resp.header("Retry-After"), fallback = 10L, maximum = 120L))
        }
        httpClient.newCall(Request.Builder().url(harness.url("/feeds/videos.xml")).build()).execute().use { resp ->
            assertEquals(429, resp.code)
            assertEquals(1L, retryAfterSeconds(resp.header("Retry-After"), fallback = 10L, maximum = 120L))
        }
    }

    @Test
    fun t2_f05_e03SignOutCancelsSync() = runTest {
        val gate = CompletableDeferred<AuthTokenResult>()
        val auth = FakeAuthGateway(authorizeHandler = { _, _ -> gate.await() })
        val subStore = FakeSubscriptionStore()
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "e2e@example.com"),
        )
        val controller = newController(authGateway = auth, subStore = subStore, prefsStore = prefs)
        val syncJob = async { controller.syncAccountSubscriptions() }
        yield()
        assertTrue(AccountOperationKey.SUBSCRIPTIONS in controller.state.value.activeOperations)

        controller.signOut()
        val syncResult = syncJob.await()
        assertTrue(syncResult.isFailure)
        assertEquals("The YouTube account changed before the request finished.", syncResult.exceptionOrNull()?.message)
        assertTrue(controller.state.value.activeOperations.isEmpty())
        assertTrue(subStore.replaced.isEmpty())
    }

    @Test
    fun t2_f05_e03DuplicateSubOpGuard() = runTest {
        val guestController = newController()
        val guestResult = guestController.syncAccountSubscriptions()
        assertTrue(guestResult.isFailure)
        assertTrue(guestResult.exceptionOrNull()!!.message!!.contains("Sign in"))

        val gate = CompletableDeferred<AuthTokenResult>()
        val auth = FakeAuthGateway(authorizeHandler = { _, _ -> gate.await() })
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "e2e@example.com"),
        )
        val controller = newController(authGateway = auth, prefsStore = prefs)
        val first = async { controller.syncAccountSubscriptions() }
        yield()
        val dup = controller.syncAccountSubscriptions()
        assertTrue(dup.isFailure)
        assertEquals("This YouTube account request is already in progress.", dup.exceptionOrNull()?.message)
        gate.complete(AuthTokenResult.Cancelled("done"))
        first.await()
    }

    // =========================================================================
    // F06 — Dedicated Channel Page (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f06_channelHeaderRetained() = runTest {
        val header = ChannelHeader(
            channelId = "UC1234567890123456789012",
            title = "LowStream Channel",
            subscriberCountText = "100K",
        )
        val vm = SearchViewModel(fakeRepo { _, _, _, token ->
            when (token) {
                null -> SearchPage(listOf(sampleVideo("chVid000001")), "p2", channelHeader = null)
                "p2" -> SearchPage(listOf(sampleVideo("chVid000002")), "p3", channelHeader = header)
                else -> SearchPage(listOf(sampleVideo("chVid000003")), null, channelHeader = null)
            }
        })
        vm.loadHome("en", pageSize = 1)
        assertNull(vm.state.value.channelHeader)
        vm.loadMore(pageSize = 1)
        assertEquals(header, vm.state.value.channelHeader)
        vm.loadMore(pageSize = 1)
        assertEquals(header, vm.state.value.channelHeader)
    }

    @Test
    fun t1_f06_channelAffinityBoost() {
        val favChannel = "UC1111111111111111111111"
        val otherChannel = "UC2222222222222222222222"
        val history = listOf(sampleVideo("histCh00001", title = "Alpha", channelId = favChannel))
        val candOther = sampleVideo("candOther01", title = "Zeta", channelId = otherChannel)
        val candFav = sampleVideo("candFav0001", title = "Beta", channelId = favChannel)

        val blended = ForYouMixer.blend(listOf(candOther, candFav), emptyList(), recentWatchHistory = history)
        assertEquals("candFav0001", blended.first().id)
    }

    @Test
    fun t1_f06_channelTabsAbout() {
        val parser = InnerTubeSearchRepository(context = null)
        val homeJson = E2eFixtures.innerTubeChannelTabsJson(
            channelId = "UC1234567890123456789012",
            title = "E2E Tab Channel",
            homeItems = listOf(sampleVideo("chHome00001")),
        )
        val homePage = parser.parseChannelBrowsePage(org.json.JSONObject(homeJson), ChannelTabKind.HOME)
        assertEquals(ChannelTabKind.HOME, homePage.activeTab)
        assertEquals(6, homePage.tabs.size)
        assertTrue(homePage.homeSections.isNotEmpty())
        assertEquals("chHome00001", homePage.items.first().id)

        val longDesc = "Channel bio " + "A".repeat(650)
        val aboutJson = E2eFixtures.innerTubeChannelAboutJson(
            channelId = "UC1234567890123456789012",
            title = "E2E Tab Channel",
            description = longDesc,
            country = "Ukraine",
            linkTitle = "Homepage",
            linkUrl = "https://example.org/lowtube",
        )
        val aboutPage = parser.parseChannelBrowsePage(org.json.JSONObject(aboutJson), ChannelTabKind.ABOUT)
        assertEquals(ChannelTabKind.ABOUT, aboutPage.activeTab)
        assertEquals(longDesc, aboutPage.about?.description)
        assertEquals("Ukraine", aboutPage.about?.country)
        assertEquals("https://example.org/lowtube", aboutPage.about?.links?.firstOrNull()?.url)
    }

    @Test
    fun t1_f06_channelSubScopeAndUrl() = runTest {
        val chId = "UC1234567890123456789012"
        harness.requireBearerToken("tok-manage")
        val auth = FakeAuthGateway(authorizeHandler = { _, _ -> AuthTokenResult.Success("tok-manage") })
        val subStore = FakeSubscriptionStore()
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "e2e@example.com"),
        )
        val controller = newController(authGateway = auth, subStore = subStore, prefsStore = prefs)
        val result = controller.changeSubscription(chId, subscribe = false)
        assertTrue(result.isFailure)
        assertEquals(listOf(PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE to "e2e@example.com"), auth.requestedScopes)
        val req = harness.lastRequest("/youtube/v3/subscriptions")
        assertNotNull(req)
        assertEquals("GET", req!!.method)
        assertEquals("id,snippet", req.queryParam("part"))
        assertEquals("true", req.queryParam("mine"))
        assertEquals(chId, req.queryParam("forChannelId"))
        assertEquals("Bearer tok-manage", req.header("authorization"))
        assertTrue(subStore.updated.isEmpty())
    }

    @Test
    fun t1_f06_channelForceReload() = runTest {
        var calls = 0
        val vm = SearchViewModel(fakeRepo { _, _, _, _ ->
            calls++
            if (calls == 1) throw IOException("Transient error")
            SearchPage(listOf(sampleVideo("force000001")), null)
        })
        vm.loadHome("en", cacheNamespace = "ch")
        assertTrue(vm.state.value.homeRefreshFailed)
        assertNotNull(vm.state.value.error)

        vm.loadHome("en", cacheNamespace = "ch", force = true)
        assertEquals(2, calls)
        assertFalse(vm.state.value.homeRefreshFailed)
        assertNull(vm.state.value.error)
        assertEquals(listOf("force000001"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t1_f06_channelPageSizeCap() = runTest {
        val items = (1..10).map { sampleVideo("capVid000${it.toString().padStart(2, '0')}") }
        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(items, null) })
        vm.loadHome("en", pageSize = 3)
        assertEquals(3, vm.state.value.displayLimit)
        assertTrue(FeedPagePolicy.hasBufferedResults(vm.state.value.items.size, vm.state.value.displayLimit))
        vm.setPageSize(6)
        assertEquals(6, vm.state.value.displayLimit)
        assertEquals(9, FeedPagePolicy.nextDisplayLimit(vm.state.value.displayLimit, 3, items.size))
    }

    @Test
    fun t2_f06_invalidChannelIdCheck() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        listOf("UC123", "AB1234567890123456789012", "").forEach { bad ->
            try {
                repo.setSubscription("tok", bad, subscribe = true)
                fail("Expected IllegalArgumentException for $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t2_f06_unsub403And404Mapped() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        val chId = "UC1234567890123456789012"
        harness.enqueueForbidden("GET", "/youtube/v3/subscriptions")
        try {
            repo.setSubscription("tok", chId, subscribe = false)
            fail("Expected IOException for 403")
        } catch (e: IOException) {
            assertEquals(
                "YouTube denied this subscription change. Check account permission and YouTube API access.",
                e.message,
            )
        }
        harness.enqueueJson("GET", "/youtube/v3/subscriptions", E2eFixtures.apiErrorJson("notFound", "missing"), 404)
        try {
            repo.setSubscription("tok", chId, subscribe = false)
            fail("Expected IOException for 404")
        } catch (e: IOException) {
            assertEquals("This YouTube subscription could not be found. Sync and try again.", e.message)
        }
    }

    @Test
    fun t2_f06_changeSubUnauthGuard() = runTest {
        val auth = FakeAuthGateway()
        val controller = newController(authGateway = auth)
        val result = controller.changeSubscription("UC1234567890123456789012", subscribe = true)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("Sign in"))
        assertTrue(auth.requestedScopes.isEmpty())
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t2_f06_blankChannelIdNoAffinity() {
        val history = listOf(sampleVideo("h0000000001", title = "xyz", channelId = "   "))
        val v1 = sampleVideo("v1000000001", title = "Alpha", channelId = "")
        val v2 = sampleVideo("v2000000001", title = "Beta", channelId = "UC1234567890123456789012")
        val blended = ForYouMixer.blend(listOf(v1, v2), emptyList(), recentWatchHistory = history)
        assertEquals(listOf("v1000000001", "v2000000001"), blended.map { it.id })
    }

    @Test
    fun t2_f06_retryAfterInvalidHeader() {
        assertEquals(15L, retryAfterSeconds(null, fallback = 15L, maximum = 120L))
        assertEquals(15L, retryAfterSeconds("   ", fallback = 15L, maximum = 120L))
        assertEquals(15L, retryAfterSeconds("invalid-date", fallback = 15L, maximum = 120L))
        assertEquals(15L, retryAfterSeconds("Wed, 21 Oct 2026 07:28:00 GMT trailing", fallback = 15L, maximum = 120L))
    }

    // =========================================================================
    // F07 — Unified VideoCard & Overflow Actions, E05 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f07_thumbExplicitKept() {
        val explicit = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        assertEquals(explicit, VideoThumbnailPolicy.resolve(sampleVideo(thumbnailUrl = explicit)))
    }

    @Test
    fun t1_f07_thumbFallbackAllKinds() {
        listOf("video", "shorts", "live", "was_live").forEach { kind ->
            assertEquals(
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                VideoThumbnailPolicy.resolve(sampleVideo(kind = kind, thumbnailUrl = "")),
            )
        }
    }

    @Test
    fun t1_f07_autoPaginatePrefetch() {
        assertFalse(FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex = 5, itemCount = 10))
        assertTrue(FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex = 6, itemCount = 10))
        assertTrue(FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex = 0, itemCount = 2))
    }

    @Test
    fun t1_f07_kindIdDedupAcrossFeed() = runTest {
        val v1 = sampleVideo("sameId00001", kind = "video")
        val v1Dup = sampleVideo("sameId00001", kind = "video", title = "Dup")
        val s1 = sampleVideo("sameId00001", kind = "shorts")
        val vm = SearchViewModel(fakeRepo { _, _, _, token ->
            if (token == null) SearchPage(listOf(v1), "p2")
            else SearchPage(listOf(v1Dup, s1), null)
        })
        vm.loadHome("en", pageSize = 1)
        vm.loadMore(pageSize = 1)
        assertEquals(2, vm.state.value.items.size)
        assertEquals(listOf("video", "shorts"), vm.state.value.items.map { it.kind })
    }

    @Test
    fun t1_f07_removeItemLoopbackHttp() = runTest {
        harness.requireBearerToken("tok-ov")
        harness.enqueue("DELETE", "/youtube/v3/playlistItems", E2eHttpHarness.MockResponse.empty(204))
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        repo.removePlaylistItem("tok-ov", "PL1234567890", "UExITEM1")
        val req = harness.lastRequest("/youtube/v3/playlistItems")
        assertNotNull(req)
        assertEquals("DELETE", req!!.method)
        assertEquals("UExITEM1", req.queryParam("id"))
        assertEquals("Bearer tok-ov", req.header("authorization"))
    }

    @Test
    fun t2_f07_e05UnavailableNoThumb() {
        listOf("unavailable", "playlist", "channel").forEach { kind ->
            assertEquals("", VideoThumbnailPolicy.resolve(sampleVideo(kind = kind, thumbnailUrl = "")))
        }
    }

    @Test
    fun t2_f07_e05BadVideoIdNoThumb() {
        listOf("", "short", "too_long_video_id", "bad!char@12").forEach { badId ->
            assertEquals("", VideoThumbnailPolicy.resolve(sampleVideo(id = badId, thumbnailUrl = "")))
        }
    }

    @Test
    fun t2_f07_e05RemoveItemNotFound() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        val cases = listOf(
            404 to "playlistItemNotFound" to "This playlist item is no longer available. Reload the playlist.",
            400 to "playlistOperationUnsupported" to "YouTube does not allow removing items from this playlist.",
            401 to "authError" to "YouTube authorization expired. Try removing the item again.",
            403 to "forbidden" to "YouTube denied access to remove this playlist item.",
        )
        cases.forEach { (statusReason, expectedMsg) ->
            val (code, reason) = statusReason
            harness.enqueueJson("DELETE", "/youtube/v3/playlistItems", E2eFixtures.apiErrorJson(reason, reason), status = code)
            try {
                repo.removePlaylistItem("tok-ov", "PL1234567890", "UExITEM1")
                fail("Expected IOException for $code/$reason")
            } catch (e: IOException) {
                assertEquals(expectedMsg, e.message)
            }
        }
    }

    @Test
    fun t2_f07_overflowUnauthGuards() = runTest {
        val controller = newController()
        assertTrue(controller.addToPlaylist("PL1234567890", "dQw4w9WgXcQ").isFailure)
        assertTrue(controller.rateVideo("dQw4w9WgXcQ", "LIKE").isFailure)
        assertTrue(controller.editWatchLater("dQw4w9WgXcQ", add = true).isFailure)
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t2_f07_prefetchEmptyAndNegative() {
        assertFalse(FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex = 0, itemCount = 0))
        assertFalse(FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex = -1, itemCount = 10))
    }

    // =========================================================================
    // F08 — Library / "You", Playlists & Liked Videos, E04, E05 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f08_deletePlaylistLoopback() = runTest {
        harness.requireBearerToken("tok-pl")
        harness.enqueue("DELETE", "/youtube/v3/playlists", E2eHttpHarness.MockResponse.empty(204))
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        repo.deletePlaylist("tok-pl", "PLroadtrip01")
        val req = harness.lastRequest("/youtube/v3/playlists")
        assertNotNull(req)
        assertEquals("DELETE", req!!.method)
        assertEquals("PLroadtrip01", req.queryParam("id"))
        assertEquals("Bearer tok-pl", req.header("authorization"))
    }

    @Test
    fun t1_f08_ctrlDeletePlaylistFlow() = runTest {
        harness.requireBearerToken("tok-res")
        harness.enqueue("DELETE", "/youtube/v3/playlists", E2eHttpHarness.MockResponse.empty(204))
        val auth = FakeAuthGateway(
            authorizeHandler = { _, _ ->
                AuthTokenResult.ResolutionRequired(launcher = { AuthTokenResult.Success("tok-res") })
            },
        )
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "e2e@example.com"),
        )
        val controller = newController(authGateway = auth, prefsStore = prefs)
        val res = controller.deletePlaylist("PLctrl012345")
        assertTrue(res.isSuccess)
        assertTrue(controller.state.value.activeOperations.isEmpty())
        assertEquals("PLctrl012345", harness.lastRequest("/youtube/v3/playlists")?.queryParam("id"))
    }

    @Test
    fun t1_f08_ctrlRemoveItemFlow() = runTest {
        harness.requireBearerToken("tok-rm")
        harness.enqueue("DELETE", "/youtube/v3/playlistItems", E2eHttpHarness.MockResponse.empty(204))
        val auth = FakeAuthGateway(authorizeHandler = { _, _ -> AuthTokenResult.Success("tok-rm") })
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "e2e@example.com"),
        )
        val controller = newController(authGateway = auth, prefsStore = prefs)
        val res = controller.removeFromPlaylist("PLctrl012345", "item-77")
        assertTrue(res.isSuccess)
        assertEquals("item-77", harness.lastRequest("/youtube/v3/playlistItems")?.queryParam("id"))
    }

    @Test
    fun t1_f08_libraryFeedBufferedPage() {
        assertEquals(25, FeedPagePolicy.nextDisplayLimit(0, 25, 60))
        assertEquals(50, FeedPagePolicy.nextDisplayLimit(25, 25, 60))
        assertEquals(60, FeedPagePolicy.nextDisplayLimit(50, 25, 60))
        assertFalse(FeedPagePolicy.hasBufferedResults(60, 60))
    }

    @Test
    fun t1_f08_browserStateFromStore() {
        val session = testBrowserSession()
        val controller = newController(browserStore = FakeBrowserSessionStorage(session))
        assertTrue(controller.state.value.browserSessionConnected)
        assertEquals(session.libraryKey(1_700_000_000L), controller.state.value.activeLibraryAccountKey)
    }

    @Test
    fun t2_f08_e04RejectSystemIds() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        listOf("WL", "LL", "FL1234567890").forEach { sysId ->
            val pl = YouTubePlaylist(sysId, "System", 5)
            val guards = listOf<suspend () -> Unit>(
                { repo.deletePlaylist("tok", sysId) },
                { repo.renamePlaylist("tok", pl, "New") },
                { repo.setPlaylistPrivacy("tok", pl, "public") },
                { repo.removePlaylistItem("tok", sysId, "item1") },
                { repo.movePlaylistItem("tok", sysId, "item1", "dQw4w9WgXcQ", 0) },
            )
            guards.forEach { call ->
                try {
                    call()
                    fail("Expected IllegalArgumentException for $sysId")
                } catch (_: IllegalArgumentException) {
                    // expected
                }
            }
        }
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t2_f08_e04RejectBadPrivacyTitle() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        val pl = YouTubePlaylist("PL1234567890", "Valid", 1)
        val guards = listOf<suspend () -> Unit>(
            { repo.createPrivatePlaylist("tok", "   ") },
            { repo.createPrivatePlaylist("tok", "a".repeat(151)) },
            { repo.renamePlaylist("tok", pl, "   ") },
            { repo.renamePlaylist("tok", pl, "a".repeat(151)) },
            { repo.setPlaylistPrivacy("tok", pl, "friends") },
        )
        guards.forEach { call ->
            try {
                call()
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t2_f08_e04RejectBadPosition() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        val guards = listOf<suspend () -> Unit>(
            { repo.movePlaylistItem("tok", "PL1234567890", "item1", "dQw4w9WgXcQ", -1) },
            { repo.movePlaylistItem("tok", "PL1234567890", "item1", "dQw4w9WgXcQ", 5000) },
            { repo.movePlaylistItem("tok", "PL1234567890", "bad!id", "dQw4w9WgXcQ", 0) },
            { repo.addVideoToPlaylist("tok", "PL1234567890", "bad-vid") },
            { repo.likedVideos("tok", "tok\nbad") },
        )
        guards.forEach { call ->
            try {
                call()
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t2_f08_e04BrowserBlockedPlCrud() = runTest {
        val guestCtrl = newController()
        val pl = YouTubePlaylist("PL1234567890", "Test", 1)
        assertTrue(guestCtrl.createPlaylist("X").isFailure)
        assertTrue(guestCtrl.renamePlaylist(pl, "Y").isFailure)
        assertTrue(guestCtrl.setPlaylistPrivacy(pl, "public").isFailure)
        assertTrue(guestCtrl.deletePlaylist(pl.id).isFailure)
        assertTrue(guestCtrl.addToPlaylist(pl.id, "dQw4w9WgXcQ").isFailure)
        assertTrue(guestCtrl.removeFromPlaylist(pl.id, "item1").isFailure)
        assertTrue(guestCtrl.movePlaylistItem(pl.id, "item1", "dQw4w9WgXcQ", 0).isFailure)

        val googleCtrl = newController(
            prefsStore = InMemoryAccountPreferencesStore(
                mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "e2e@example.com"),
            ),
        )
        assertTrue(googleCtrl.loadWatchLater().isFailure)
        assertTrue(googleCtrl.editWatchLater("dQw4w9WgXcQ", true).isFailure)
        assertTrue(harness.recordedRequests.isEmpty())
    }

    @Test
    fun t2_f08_e05DeletePlaylistErrors() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        val deleteErrors = listOf(
            404 to "playlistNotFound" to "This YouTube playlist is no longer available. Reload the playlist list.",
            401 to "authError" to "YouTube authorization expired. Try to delete this playlist again.",
            403 to "forbidden" to "YouTube denied access to change this playlist. Check account permission and YouTube API access.",
            500 to "backendError" to "YouTube could not delete this playlist (HTTP 500). Try again later.",
        )
        deleteErrors.forEach { (statusReason, expectedMsg) ->
            val (code, reason) = statusReason
            harness.enqueueJson("DELETE", "/youtube/v3/playlists", E2eFixtures.apiErrorJson(reason, reason), status = code)
            try {
                repo.deletePlaylist("tok-pl", "PLroadtrip01")
                fail("Expected IOException for $code")
            } catch (e: IOException) {
                assertEquals(expectedMsg, e.message)
            }
        }
        harness.enqueueUnauthorized("GET", "/youtube/v3/videos")
        try {
            repo.likedVideos("tok-pl")
            fail("Expected IOException for likedVideos 401")
        } catch (e: IOException) {
            assertEquals("YouTube authorization expired. Sync again to renew access.", e.message)
        }
    }

    // =========================================================================
    // F09 — Watch Queue, E05 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f09_preloadQueuedNextWindow() {
        assertTrue(
            PlaybackPreloadPolicy.shouldStart(
                enabled = true,
                autoNext = true,
                hasQueuedItem = true,
                isLocalAudio = false,
                isLive = false,
                isPlaying = true,
                isBuffering = false,
                remainingMs = 15_000L,
                attemptedForCurrentItem = false,
            ),
        )
        assertTrue(
            PlaybackPreloadPolicy.shouldStart(
                enabled = true,
                autoNext = true,
                hasQueuedItem = true,
                isLocalAudio = false,
                isLive = false,
                isPlaying = true,
                isBuffering = false,
                remainingMs = PlaybackPreloadPolicy.START_BEFORE_END_MS,
                attemptedForCurrentItem = false,
            ),
        )
    }

    @Test
    fun t1_f09_dedupContinuationMerge() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, token ->
            when (token) {
                null -> SearchPage(listOf(sampleVideo("qVid0000001"), sampleVideo("qVid0000002")), "q2")
                else -> SearchPage(listOf(sampleVideo("qVid0000002"), sampleVideo("qVid0000003")), null)
            }
        })
        vm.loadHome("en", pageSize = 2)
        vm.loadMore(pageSize = 2)
        assertEquals(listOf("qVid0000001", "qVid0000002", "qVid0000003"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t1_f09_shortsQueueContinuation() = runTest {
        val current = listOf(sampleVideo("sh000000001", kind = "shorts"))
        val res = loadShortsContinuation(current, "sh-p1") { tok ->
            when (tok) {
                "sh-p1" -> SearchPage(listOf(sampleVideo("reg00000001", kind = "video"), sampleVideo("sh000000001", kind = "shorts")), "sh-p2")
                else -> SearchPage(listOf(sampleVideo("sh000000002", kind = "shorts")), "sh-p3")
            }
        }
        assertEquals(2, res.pagesRead)
        assertEquals("sh-p3", res.continuation)
        assertEquals(listOf("sh000000002"), res.items.map { it.id })
    }

    @Test
    fun t1_f09_requestReuseVsReplay() {
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 7L, "vid1", 7L, Player.STATE_READY))
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", null, "vid1", 0L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 7L, "vid1", 8L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 7L, "vid2", 7L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 7L, "vid1", 7L, Player.STATE_ENDED))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 7L, "vid1", 7L, Player.STATE_IDLE))
    }

    @Test
    fun t1_f09_queueBufferPageSlice() {
        assertTrue(FeedPagePolicy.hasBufferedResults(50, 25))
        assertEquals(50, FeedPagePolicy.nextDisplayLimit(25, 25, 50))
        assertFalse(FeedPagePolicy.hasBufferedResults(50, 50))
    }

    @Test
    fun t2_f09_preloadBlockedConditions() {
        val base = { enabled: Boolean, autoNext: Boolean, hasQueue: Boolean, local: Boolean, live: Boolean, playing: Boolean, buffering: Boolean, rem: Long, attempted: Boolean ->
            PlaybackPreloadPolicy.shouldStart(enabled, autoNext, hasQueue, local, live, playing, buffering, rem, attempted)
        }
        assertFalse(base(false, true, true, false, false, true, false, 5_000L, false))
        assertFalse(base(true, false, true, false, false, true, false, 5_000L, false))
        assertFalse(base(true, true, false, false, false, true, false, 5_000L, false))
        assertFalse(base(true, true, true, true, false, true, false, 5_000L, false))
        assertFalse(base(true, true, true, false, true, true, false, 5_000L, false))
        assertFalse(base(true, true, true, false, false, false, false, 5_000L, false))
        assertFalse(base(true, true, true, false, false, true, true, 5_000L, false))
        assertFalse(base(true, true, true, false, false, true, false, 5_000L, true))
        assertFalse(base(true, true, true, false, false, true, false, 0L, false))
        assertFalse(base(true, true, true, false, false, true, false, -100L, false))
        assertFalse(base(true, true, true, false, false, true, false, 20_001L, false))
    }

    @Test
    fun t2_f09_emptyContStopsExpand() = runTest {
        var calls = 0
        val vm = SearchViewModel(fakeRepo { _, _, _, _ ->
            calls++
            SearchPage(listOf(sampleVideo("one00000001")), null)
        })
        vm.loadHome("en", pageSize = 1)
        assertEquals(1, calls)
        vm.loadMore(pageSize = 1)
        assertEquals(1, calls)
    }

    @Test
    fun t2_f09_dupContTokenStops() = runTest {
        val vm = SearchViewModel(fakeRepo { _, _, _, token ->
            when (token) {
                null -> SearchPage(listOf(sampleVideo("a0000000001")), "tok-a")
                "tok-a" -> SearchPage(listOf(sampleVideo("a0000000002")), "tok-b")
                else -> SearchPage(listOf(sampleVideo("a0000000003")), "tok-a")
            }
        })
        vm.loadHome("en", pageSize = 2)
        vm.loadMore(pageSize = 2)
        vm.loadMore(pageSize = 2)
        assertNull(vm.state.value.continuation)
        assertTrue(vm.state.value.paginationStopped)
    }

    @Test
    fun t2_f09_maxContinuation64Cap() = runTest {
        var pageNum = 0
        val vm = SearchViewModel(fakeRepo { _, _, _, _ ->
            pageNum++
            SearchPage(listOf(sampleVideo("cap${pageNum.toString().padStart(8, '0')}")), "next-$pageNum")
        })
        vm.loadHome("en", pageSize = 100)
        repeat(65) { vm.loadMore(pageSize = 100) }
        assertEquals(64, vm.state.value.continuationPagesLoaded)
        assertNull(vm.state.value.continuation)
        assertTrue(vm.state.value.paginationStopped)
    }

    @Test
    fun t2_f09_shortsContBoundsAndLoop() = runTest {
        val loopRes = loadShortsContinuation(listOf(sampleVideo("s0000000001", kind = "shorts")), "loop") {
            SearchPage(emptyList(), "loop")
        }
        assertEquals(1, loopRes.pagesRead)
        assertTrue(loopRes.items.isEmpty())

        var emptyPages = 0
        val capRes = loadShortsContinuation(listOf(sampleVideo("s0000000001", kind = "shorts")), "c0") { tok ->
            emptyPages++
            SearchPage(emptyList(), "c$emptyPages")
        }
        assertEquals(MAX_SHORTS_EMPTY_PAGES_PER_GESTURE, capRes.pagesRead)

        val fullList = (1..MAX_SHORTS_SESSION_ITEMS).map { sampleVideo("id$it", kind = "shorts") }
        val maxRes = loadShortsContinuation(fullList, "c0") { throw AssertionError("Should not fetch at maxItems") }
        assertEquals(0, maxRes.pagesRead)

        try {
            loadShortsContinuation(emptyList(), "c0", maxPages = 4) { SearchPage(emptyList(), null) }
            fail("Expected IllegalArgumentException for maxPages=4")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    // =========================================================================
    // F18 — Google/YouTube Account & Auth Flows R3, E03, E10, E11 (6 Tier 1 + 6 Tier 2)
    // =========================================================================

    @Test
    fun t1_f18_parseNetscapeCookies() {
        val now = 1_700_000_000L
        val raw = buildString {
            append("\uFEFF# HTTP Cookie File\n")
            append(".youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tses-sap\n")
            append("#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t${now + 3600}\tLOGIN_INFO\tses-login\n")
        }
        val session = YouTubeCookieFileParser.parse(raw, nowSeconds = now)
        assertTrue(session.isAuthenticated(now))
        val header = session.cookieHeader(nowSeconds = now)
        assertTrue(header.contains("SAPISID=ses-sap"))
        assertTrue(header.contains("LOGIN_INFO=ses-login"))
    }

    @Test
    fun t1_f18_browserLibraryKeyHash() {
        val s1 = testBrowserSession(sapisid = "sap-a", loginInfo = "log-a")
        val s2 = testBrowserSession(sapisid = "sap-b", loginInfo = "log-b")
        val k1 = s1.libraryKey(1_700_000_000L)
        assertTrue(Regex("^browser:[0-9a-f]{32}$").matches(k1))
        assertEquals(k1, s1.libraryKey(1_700_000_000L))
        assertNotEquals(k1, s2.libraryKey(1_700_000_000L))
    }

    @Test
    fun t1_f18_sapisidSessionHeaders() {
        val now = 1_700_000_000L
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "root-sap", now + 1000, true),
                YouTubeBrowserCookie(".youtube.com", "/youtubei/v1", "SAPISID", "scoped-sap", now + 1000, true),
                YouTubeBrowserCookie(".youtube.com", "/", "__Secure-1PAPISID", "sap-1p", now + 1000, true),
                YouTubeBrowserCookie(".youtube.com", "/", "__Secure-3PAPISID", "sap-3p", now + 1000, true),
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "login-1", now + 1000, true),
            ),
        )
        val auth = session.authorizationHeader(path = "/youtubei/v1/browse", nowSeconds = now)!!
        assertTrue(E2eFixtures.verifySapisidScheme(auth, "scoped-sap", "https://www.youtube.com", "SAPISIDHASH"))
        assertTrue(E2eFixtures.verifySapisidScheme(auth, "sap-1p", "https://www.youtube.com", "SAPISID1PHASH"))
        assertTrue(E2eFixtures.verifySapisidScheme(auth, "sap-3p", "https://www.youtube.com", "SAPISID3PHASH"))

        harness.requireSapisidAuth("scoped-sap")
        harness.enqueueJson("GET", "/youtubei/v1/browse", """{"ok":true}""")
        val cookies = session.cookieHeader(path = "/youtubei/v1/browse", nowSeconds = now)
        assertTrue(cookies.startsWith("SAPISID=scoped-sap"))
        httpClient.newCall(
            Request.Builder()
                .url(harness.url("/youtubei/v1/browse"))
                .header("Authorization", auth)
                .header("Cookie", cookies)
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }
    }

    @Test
    fun t1_f18_googleSignInAndFallback() = runTest {
        val auth = FakeAuthGateway(
            signInHandler = { filterByAuthorized ->
                if (filterByAuthorized) {
                    GoogleSignInResult.NoCredential
                } else {
                    GoogleSignInResult.Success(
                        GoogleAccountProfile(
                            subject = "sub-2",
                            email = "user2@example.com",
                            displayName = "User Two",
                            pictureUrl = "https://lh3.googleusercontent.com/a/avatar2",
                        ),
                    )
                }
            },
        )
        val prefs = InMemoryAccountPreferencesStore()
        val msgStore = FakeMessageStore()
        val controller = newController(authGateway = auth, msgStore = msgStore, prefsStore = prefs)
        val res = controller.signInWithGoogle()
        assertTrue(res.isSuccess)
        assertEquals(listOf(true, false), auth.signInCalls)
        assertEquals("user2@example.com", controller.state.value.googleEmail)
        assertEquals("https://lh3.googleusercontent.com/a/avatar2", controller.state.value.googlePictureUrl)
        assertEquals("user2@example.com", prefs.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL))
        assertEquals(AccountStrings().profileLocalNote, msgStore.text)
    }

    @Test
    fun t1_f18_revokeAccessLoopback() = runTest {
        harness.enqueue("POST", "/revoke", E2eHttpHarness.MockResponse.empty(200))
        harness.enqueue("POST", "/revoke", E2eHttpHarness.MockResponse.text("invalid_token", status = 400))
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        assertTrue(repo.revokeAccess("rev-tok-1"))
        assertEquals("token=rev-tok-1", harness.lastRequest("/revoke")?.body)
        assertFalse(repo.revokeAccess("rev-tok-bad"))
    }

    @Test
    fun t1_f18_homeCacheAccountIso() = runTest {
        var calls = 0
        val vm = SearchViewModel(fakeRepo { _, _, _, _ ->
            calls++
            SearchPage(listOf(sampleVideo("iso0000000$calls")), null)
        })
        vm.loadHome("en", cacheNamespace = "guest")
        vm.loadHome("en", cacheNamespace = "browser:abc123")
        vm.loadHome("en", cacheNamespace = "google:u@example.com")
        assertEquals(3, calls)

        vm.clearHomeCache("browser:abc123")
        vm.loadHome("en", cacheNamespace = "guest")
        vm.loadHome("en", cacheNamespace = "google:u@example.com")
        assertEquals(3, calls)

        vm.loadHome("en", cacheNamespace = "browser:abc123")
        assertEquals(4, calls)
    }

    @Test
    fun t2_f18_e10RejectBadCookies() {
        val now = 1_700_000_000L
        val badHeader = "SAPISID\tTRUE\t/\tTRUE\t0\tSAPISID\tx\n"
        val expiredOnly = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t${now - 1}\tSAPISID\tx\n.youtube.com\tTRUE\t/\tTRUE\t${now + 10}\tLOGIN_INFO\tl\n"
        val insecure = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tFALSE\t0\tSAPISID\tx\n.youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\tl\n"
        val wrongDomain = "# Netscape HTTP Cookie File\n.example.com\tTRUE\t/\tTRUE\t0\tSAPISID\tx\n.youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\tl\n"
        val semicolonVal = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\ta;b\n.youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\tl\n"
        val missingLogin = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tx\n"
        val over48 = buildString {
            appendLine("# Netscape HTTP Cookie File")
            appendLine(".youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tx")
            appendLine(".youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\tl")
            repeat(47) { i -> appendLine(".youtube.com\tTRUE\t/p$i\tTRUE\t0\tSID\tv$i") }
        }
        listOf(badHeader, expiredOnly, insecure, wrongDomain, semicolonVal, missingLogin, over48).forEach { raw ->
            try {
                YouTubeCookieFileParser.parse(raw, nowSeconds = now)
                fail("Expected IllegalArgumentException for bad cookie export")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f18_e10SessionExpiryBoundary() {
        val exp = 1_700_001_000L
        val session = testBrowserSession(expiry = exp)
        assertTrue(session.isAuthenticated(exp - 1))
        assertNotNull(session.authorizationHeader(nowSeconds = exp - 1))
        assertFalse(session.isAuthenticated(exp))
        assertNull(session.authorizationHeader(nowSeconds = exp))
    }

    @Test
    fun t2_f18_e10ExpireBrowserSession() = runTest {
        val session = testBrowserSession()
        val browserStore = FakeBrowserSessionStorage(session)
        val msgStore = FakeMessageStore()
        val controller = newController(browserStore = browserStore, msgStore = msgStore)
        val key = controller.state.value.browserLibraryKey
        assertTrue(controller.state.value.browserSessionConnected)

        controller.expireBrowserSessionIfRejected("browser:wrong", YouTubeBrowserSessionExpiredException())
        assertTrue(controller.state.value.browserSessionConnected)

        controller.expireBrowserSessionIfRejected(key, IOException("transient"))
        assertTrue(controller.state.value.browserSessionConnected)

        controller.expireBrowserSessionIfRejected(key, YouTubeBrowserSessionExpiredException())
        assertFalse(controller.state.value.browserSessionConnected)
        assertEquals("", controller.state.value.browserLibraryKey)
        assertEquals(AccountStrings().browserSessionExpired, controller.state.value.statusNotice)
        assertEquals(AccountStrings().browserSessionExpired, msgStore.text)
        assertEquals(1, browserStore.clearCount)
    }

    @Test
    fun t2_f18_preNetworkGuardsAndAvtr() = runTest {
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        assertFalse(repo.revokeAccess("   "))
        assertFalse(repo.revokeAccess("x".repeat(8193)))

        val guards = listOf<suspend () -> Unit>(
            { repo.rateVideo("tok", "bad-id", "LIKE") },
            { repo.rateVideo("tok", "dQw4w9WgXcQ", "LOVE") },
            { repo.postVideoComment("tok", "dQw4w9WgXcQ", "UC1234567890123456789012", "   ") },
            { repo.postVideoComment("tok", "dQw4w9WgXcQ", "UC1234567890123456789012", "a".repeat(10001)) },
            { repo.postCommentReply("tok", "bad!thread", "hi") },
            { repo.postCommentReply("tok", "Ugx123", "   ") },
        )
        guards.forEach { call ->
            try {
                call()
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertTrue(harness.recordedRequests.isEmpty())

        assertEquals(
            "https://lh3.googleusercontent.com/a/ok",
            GoogleProfileAvatarPolicy.validate("https://lh3.googleusercontent.com/a/ok"),
        )
        listOf(
            "http://lh3.googleusercontent.com/a/ok",
            "https://evil.example.com/a/ok",
            "https://user:pass@lh3.googleusercontent.com/a/ok",
            "https://lh3.googleusercontent.com:8443/a/ok",
        ).forEach { badUrl ->
            assertEquals("", GoogleProfileAvatarPolicy.validate(badUrl))
        }
    }

    @Test
    fun t2_f18_authCancelAndResolution() = runTest {
        val signInGate = CompletableDeferred<GoogleSignInResult>()
        val auth = FakeAuthGateway(
            signInHandler = { signInGate.await() },
            authorizeHandler = { _, _ -> AuthTokenResult.Cancelled("User denied consent") },
        )
        val ctrl = newController(authGateway = auth)
        val firstSignIn = async { ctrl.signInWithGoogle() }
        yield()
        assertTrue(ctrl.state.value.googleSignInBusy)
        val dupSignIn = ctrl.signInWithGoogle()
        assertTrue(dupSignIn.isFailure)
        signInGate.complete(GoogleSignInResult.Cancelled)
        assertTrue(firstSignIn.await().isFailure)
        assertEquals(AccountStrings().signInCancelled, ctrl.state.value.statusNotice)

        auth.signInHandler = { GoogleSignInResult.NoCredential }
        assertTrue(ctrl.signInWithGoogle().isFailure)
        assertEquals(AccountStrings().signInNoCredential, ctrl.state.value.statusNotice)

        auth.signInHandler = { GoogleSignInResult.Error("Play Services error") }
        assertTrue(ctrl.signInWithGoogle().isFailure)
        assertEquals("Play Services error", ctrl.state.value.authDiagnostics)

        auth.signInHandler = {
            GoogleSignInResult.Success(GoogleAccountProfile("sub", "u@example.com", "User"))
        }
        assertTrue(ctrl.signInWithGoogle().isSuccess)
        val cancelOp = ctrl.deletePlaylist("PL1234567890")
        assertTrue(cancelOp.isFailure)
        assertEquals("User denied consent", ctrl.state.value.authDiagnostics)

        auth.authorizeHandler = { _, _ -> AuthTokenResult.ResolutionRequired() }
        val noLauncherOp = ctrl.deletePlaylist("PL1234567890")
        assertTrue(noLauncherOp.isFailure)
        assertEquals("YouTube permission request was cancelled.", noLauncherOp.exceptionOrNull()?.message)
        assertEquals("YouTube permission resolution is unavailable.", ctrl.state.value.authDiagnostics)

        auth.authorizeHandler = { _, _ ->
            AuthTokenResult.ResolutionRequired(launcher = { AuthTokenResult.ResolutionRequired() })
        }
        val unresolvedOp = ctrl.deletePlaylist("PL1234567890")
        assertTrue(unresolvedOp.isFailure)
        assertEquals("YouTube permission resolution was not completed.", unresolvedOp.exceptionOrNull()?.message)
    }

    @Test
    fun t2_f18_e03SignOutIdentityRace() = runTest {
        harness.enqueue("POST", "/revoke", E2eHttpHarness.MockResponse.empty(200))
        val gate = CompletableDeferred<AuthTokenResult>()
        val repo = YouTubeDataApiRepository(harness.baseUrl())
        val auth = FakeAuthGateway(
            authorizeHandler = { _, _ -> gate.await() },
            signOutHandler = { email ->
                if (email != null) repo.revokeAccess("rev-tok-signout")
            },
        )
        val prefs = InMemoryAccountPreferencesStore(
            mapOf(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL to "race@example.com"),
        )
        val controller = newController(authGateway = auth, prefsStore = prefs)
        val vm = SearchViewModel(fakeRepo { _, _, _, _ -> SearchPage(listOf(sampleVideo("raceVid0001")), null) })
        vm.loadHome("en", cacheNamespace = "google:race@example.com")

        val deleteJob = async { controller.deletePlaylist("PLrace012345") }
        yield()
        assertTrue(AccountOperationKey.PLAYLISTS in controller.state.value.activeOperations)

        controller.signOut()
        vm.clearHomeCache("google:race@example.com")
        val deleteResult = deleteJob.await()
        assertTrue(deleteResult.isFailure)
        assertEquals("The YouTube account changed before the request finished.", deleteResult.exceptionOrNull()?.message)
        assertTrue(controller.state.value.activeOperations.isEmpty())
        assertEquals("token=rev-tok-signout", harness.lastRequest("/revoke")?.body)
    }
}
