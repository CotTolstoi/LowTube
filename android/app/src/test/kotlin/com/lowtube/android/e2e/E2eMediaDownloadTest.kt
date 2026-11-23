package com.lowtube.android.e2e

import android.content.SharedPreferences
import androidx.compose.ui.graphics.Color
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.lowtube.android.benchmark.AndroidDecoderBenchmarkResult
import com.lowtube.android.benchmark.AndroidDecoderProfile
import com.lowtube.android.benchmark.DecoderBenchmarkEngine
import com.lowtube.android.benchmark.benchmarkReport
import com.lowtube.android.data.AccountMessageStore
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
import com.lowtube.android.data.SettingsTransferRepository
import com.lowtube.android.data.UiScaleOptions
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserCookie
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeCaptionTrackParser
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.data.YoutubePlayerArrowCompat
import com.lowtube.android.data.YoutubePlayerJavaScriptRuntime
import com.lowtube.android.data.YoutubePlayerScriptCache
import com.lowtube.android.data.YoutubePlayerScriptScopeNormalizer
import com.lowtube.android.data.YoutubePlayerTransformLocator
import com.lowtube.android.data.YoutubePlayerUrlTransformer
import com.lowtube.android.model.DownloadRecord
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.SavedChannel
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.WatchHistoryEntry
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.playback.PlaybackArtworkPolicy
import com.lowtube.android.playback.PlaybackAudioAttributesPolicy
import com.lowtube.android.playback.PlaybackDecoderDiagnostics
import com.lowtube.android.playback.PlaybackFailureSnapshot
import com.lowtube.android.playback.PlaybackMediaLoadFailureSnapshot
import com.lowtube.android.playback.PlaybackSpeedPolicy
import com.lowtube.android.playback.VideoDecoderSnapshot
import com.lowtube.android.ui.main.SearchViewModel
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import com.lowtube.android.ui.playback.MAX_SHORTS_EMPTY_PAGES_PER_GESTURE
import com.lowtube.android.ui.playback.MAX_SHORTS_SESSION_ITEMS
import com.lowtube.android.ui.playback.PLAYBACK_COMPACT_LAYOUT_TEST_TAG
import com.lowtube.android.ui.playback.PLAYBACK_DETAILS_PANE_TEST_TAG
import com.lowtube.android.ui.playback.PLAYBACK_VIDEO_PANE_TEST_TAG
import com.lowtube.android.ui.playback.PlaybackFailureMessages
import com.lowtube.android.ui.playback.PlaybackPictureInPicturePolicy
import com.lowtube.android.ui.playback.PlaybackPipAspectRatio
import com.lowtube.android.ui.playback.PlaybackPreloadPolicy
import com.lowtube.android.ui.playback.PlaybackRecoveryPolicy
import com.lowtube.android.ui.playback.PlaybackRequestPolicy
import com.lowtube.android.ui.playback.PlaybackResumePolicy
import com.lowtube.android.ui.playback.PlaybackSeekPolicy
import com.lowtube.android.ui.playback.YoutubeChapterParser
import com.lowtube.android.ui.playback.filterKnownPlaybackClients
import com.lowtube.android.ui.playback.loadShortsContinuation
import com.lowtube.android.ui.playback.qualitySwitchAlternateClientRetry
import com.lowtube.android.ui.theme.primaryContainerDark
import com.lowtube.android.ui.theme.primaryContainerLight
import com.lowtube.android.ui.theme.primaryDark
import com.lowtube.android.ui.theme.primaryLight
import com.lowtube.android.ui.theme.secondaryDark
import com.lowtube.android.ui.theme.secondaryLight
import com.lowtube.android.ui.theme.tertiaryDark
import com.lowtube.android.ui.theme.tertiaryLight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.net.SocketTimeoutException
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Opaque-box JVM E2E Tier 1 (happy-path) and Tier 2 (boundary/edge/error) suite
 * covering F10-F17 and F19 against real pure-JVM production code and local HTTP doubles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class E2eMediaDownloadTest {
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
        title: String = "Media Sample $id",
        channel: String = "Media Channel",
        channelId: String = "UC1234567890123456789012",
        kind: String = "video",
        thumbnailUrl: String = "",
    ) = VideoItem(
        id = id,
        title = title,
        channel = channel,
        channelId = channelId,
        kind = kind,
        thumbnailUrl = thumbnailUrl,
        url = "https://www.youtube.com/watch?v=$id",
    )

    private class InMemorySharedPreferences : SharedPreferences {
        val values = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (values[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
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
                if (clearAll) values.clear()
                pending.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private fun newController(
        browserSession: YouTubeBrowserSession? = null,
    ): AccountSessionController {
        val authGateway = object : GoogleAuthGateway {
            override suspend fun signIn(activityContext: android.content.Context?, filterByAuthorized: Boolean) =
                GoogleSignInResult.Success(GoogleAccountProfile("sub-m2", "m2@example.com", "M2 User"))

            override suspend fun authorizeYouTubeScope(scope: String) = AuthTokenResult.Success("tok-m2")
            override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?) = AuthTokenResult.Success("tok-m2")
            override suspend fun signOut(currentEmail: String?) = Unit
        }
        val browserStorage = object : BrowserSessionStorage {
            private var stored: YouTubeBrowserSession? = browserSession
            override fun read(uri: android.net.Uri) = throw IOException("unused")
            override fun read(file: File) = throw IOException("unused")
            override fun save(session: YouTubeBrowserSession) {
                stored = session
            }

            override fun load(): YouTubeBrowserSession? = stored
            override fun clear() {
                stored = null
            }
        }
        val subStore = object : AccountSubscriptionStore {
            override fun replaceYouTubeAccountSubscriptions(accountEmail: String, subscriptions: List<YouTubeSubscription>, syncedAt: Long) = Unit
            override fun setYouTubeAccountSubscription(accountEmail: String, channelId: String, title: String, subscribed: Boolean, syncedAt: Long) = Unit
            override fun clearYouTubeAccountSubscriptions(accountEmail: String) = Unit
        }
        val msgStore = object : AccountMessageStore {
            private var msg = ""
            override fun load() = msg
            override fun save(message: String) {
                msg = message
            }
        }
        val dataApi = YouTubeDataApiRepository(harness.baseUrl())
        val historyApi = YouTubeAccountHistoryRepository(
            baseUrl = harness.baseUrl(),
            client = httpClient,
            pageParser = InnerTubeSearchRepository(context = null),
            nowMs = { 1_700_000_000_000L },
        )
        return AccountSessionController(
            authGateway = authGateway,
            dataApiRepo = dataApi,
            accountHistoryRepo = historyApi,
            browserSessionStore = browserStorage,
            libraryRepo = subStore,
            messageStore = msgStore,
            preferencesStore = InMemoryAccountPreferencesStore(),
            stringsProvider = { AccountStrings() },
            languageProvider = { "en" },
            googleSignInConfigured = true,
            ioDispatcher = dispatcher,
            nowSeconds = { 1_700_000_000L },
        )
    }

    private fun resDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("android/app/src/main/res"),
        )
        return candidates.firstOrNull { File(it, "values/strings.xml").isFile }
            ?: error("Could not locate src/main/res from ${File(".").absolutePath}")
    }

    private fun parseStringsXml(file: File): Pair<List<String>, LinkedHashMap<String, String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        assertEquals("resources", doc.documentElement.tagName)
        val keysInOrder = mutableListOf<String>()
        val map = LinkedHashMap<String, String>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType != org.w3c.dom.Node.ELEMENT_NODE) continue
            val elem = node as org.w3c.dom.Element
            if (elem.tagName != "string") continue
            val name = elem.getAttribute("name")
            keysInOrder += name
            map[name] = elem.textContent
        }
        return keysInOrder to map
    }

    private fun sampleBenchResult(
        profile: AndroidDecoderProfile = AndroidDecoderProfile.HARDWARE_ONLY,
        status: String = "OK",
        decoderName: String = "c2.qti.avc.decoder",
        hardwareStatus: Int = PlaybackDecoderDiagnostics.HARDWARE_STATUS_HARDWARE,
        inputFormat: String = "video/avc 1280x720@30.00",
        frameRate: Double = 30.0,
        rssPeakMiB: Double? = 92.4,
        availableRamMiB: Double? = 2048.0,
        frameProcessingOffsetMaxMs: Double? = 4.25,
        firstFrameSeconds: Double? = 0.24,
    ) = AndroidDecoderBenchmarkResult(
        profile = profile,
        status = status,
        decoderName = decoderName,
        hardwareStatus = hardwareStatus,
        inputFormat = inputFormat,
        frameRate = frameRate,
        sampleCount = 60,
        cpuMeanPercentOneCore = 18.5,
        cpuPeakPercentOneCore = 34.25,
        pssPeakMiB = 84.3,
        rssPeakMiB = rssPeakMiB,
        availableRamMiB = availableRamMiB,
        processedFrames = 1800L,
        droppedFrames = 2L,
        audioUnderruns = 0L,
        frameProcessingOffsetMaxMs = frameProcessingOffsetMaxMs,
        mediaAdvanceSeconds = 60.0,
        wallSeconds = 60.05,
        firstFrameSeconds = firstFrameSeconds,
        avSync = "unavailable",
    )

    // =========================================================================
    // F10 — Downloads & E08 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f10_dlPrefsToPlayback() {
        val defaults = DownloadStreamPreferences()
        assertEquals(720, defaults.maxHeight)
        assertTrue(defaults.h264Only)
        assertFalse(defaults.fps30Only)
        assertEquals(0, defaults.limitKiB)
        assertEquals(192, defaults.audioBitrateKbps)
        assertEquals(listOf(96, 128, 192, 256, 320), DownloadStreamPreferences.SUPPORTED_AUDIO_BITRATES_KBPS)

        val custom = DownloadStreamPreferences(
            maxHeight = 1080,
            h264Only = false,
            fps30Only = true,
            limitKiB = 512,
            audioBitrateKbps = 320,
        )
        val pb = custom.asPlaybackPreferences(audioOnly = true)
        assertEquals(1080, pb.maxHeight)
        assertFalse(pb.h264Only)
        assertTrue(pb.fps30Only)
        assertTrue(pb.audioOnly)
    }

    @Test
    fun t1_f10_dlCountsAndReport() {
        val records = listOf(
            DownloadRecord(1L, "A", DownloadStatus.PENDING, "", 0L, 100L, "", "video/mp4"),
            DownloadRecord(2L, "B", DownloadStatus.RUNNING, "", 50L, 100L, "", "video/mp4"),
            DownloadRecord(3L, "C", DownloadStatus.PAUSED, "", 50L, 100L, "", "video/mp4"),
            DownloadRecord(4L, "D", DownloadStatus.SUCCESSFUL, "", 100L, 100L, "", "video/mp4"),
            DownloadRecord(5L, "E", DownloadStatus.FAILED, "403", 10L, 100L, "", "video/mp4"),
            DownloadRecord(6L, "F", DownloadStatus.CANCELLED, "", 0L, 100L, "", "video/mp4"),
        )
        val counts = DownloadJobCounts.from(records) + DownloadJobCounts(successful = 2)
        assertEquals(1, counts.pending)
        assertEquals(1, counts.running)
        assertEquals(1, counts.paused)
        assertEquals(3, counts.successful)
        assertEquals(1, counts.failed)
        assertEquals(1, counts.cancelled)

        val report = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot(
                appVersion = "1.0.0",
                androidRelease = "14",
                androidApi = 34,
                deviceModel = "Pixel",
                decoder = VideoDecoderSnapshot("c2.android.avc.decoder", "video/avc", PlaybackDecoderDiagnostics.HARDWARE_STATUS_SOFTWARE),
                buffer = PlaybackBufferPreferences(),
                resourceSample = null,
                downloadJobs = counts,
            ),
        )
        assertTrue(report.contains("Download jobs: 1 pending, 1 running, 1 paused, 3 successful, 1 failed, 1 cancelled, 0 unknown"))
        assertTrue(report.contains("Privacy: this report excludes account details"))
    }

    @Test
    fun t1_f10_settingsDlKeysRoundTrip() {
        val snap = SettingsTransferRepository.Snapshot(
            language = "en",
            darkTheme = true,
            discoveryTopic = "tech",
            discoveryLanguage = "en",
            maxHeight = 720,
            h264Only = true,
            fps30Only = true,
            audioOnly = false,
            downloadMaxHeight = 1440,
            downloadH264Only = false,
            downloadFps30Only = true,
            downloadLimitKiB = 2048,
            downloadAudioBitrateKbps = 256,
        )
        val encoded = SettingsTransferRepository.encode(snap)
        val decoded = SettingsTransferRepository.decode(encoded, SettingsTransferRepository.Snapshot("en", true, "t", "en", 720, true, true, false))
        assertEquals(1440, decoded.downloadMaxHeight)
        assertFalse(decoded.downloadH264Only)
        assertTrue(decoded.downloadFps30Only)
        assertEquals(2048, decoded.downloadLimitKiB)
        assertEquals(256, decoded.downloadAudioBitrateKbps)
    }

    @Test
    fun t1_f10_range200And206Resume() {
        val payload = ByteArray(2048) { idx -> ((idx * 31) and 0xFF).toByte() }
        harness.mountMediaRangeRoute("/videoplayback", payload, contentType = "video/mp4")

        httpClient.newCall(Request.Builder().url(harness.url("/videoplayback")).build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("bytes", resp.header("Accept-Ranges"))
            assertArrayEquals(payload, resp.body!!.bytes())
        }

        val chunk1 = httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=0-1023").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            assertEquals("bytes 0-1023/2048", resp.header("Content-Range"))
            resp.body!!.bytes()
        }
        val chunk2 = httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=1024-2047").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            assertEquals("bytes 1024-2047/2048", resp.header("Content-Range"))
            resp.body!!.bytes()
        }
        assertArrayEquals(payload, chunk1 + chunk2)
    }

    @Test
    fun t1_f10_headRangeProbe() {
        val payload = ByteArray(1536) { 0x42 }
        harness.mountMediaRangeRoute("/videoplayback", payload)

        httpClient.newCall(Request.Builder().url(harness.url("/videoplayback")).head().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("1536", resp.header("Content-Length"))
            assertEquals(0, resp.body!!.bytes().size)
        }
        httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=512-1023").head().build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            assertEquals("bytes 512-1023/1536", resp.header("Content-Range"))
            assertEquals("512", resp.header("Content-Length"))
        }
    }

    @Test
    fun t2_f10_invalidDlPrefsRejected() {
        val badCases = listOf(
            { DownloadStreamPreferences(maxHeight = 721) },
            { DownloadStreamPreferences(limitKiB = -1) },
            { DownloadStreamPreferences(limitKiB = 1_048_577) },
            { DownloadStreamPreferences(audioBitrateKbps = 64) },
            { DownloadStreamPreferences(audioBitrateKbps = 257) },
        )
        badCases.forEach { block ->
            try {
                block()
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f10_dlCountsOverflowUnknown() {
        val counts = DownloadJobCounts.fromCounts(
            mapOf(
                DownloadStatus.PENDING to -5L,
                DownloadStatus.SUCCESSFUL to Int.MAX_VALUE.toLong(),
                999 to 4L,
                1001 to 3L,
            ),
            legacyScanTruncated = true,
        )
        assertEquals(0, counts.pending)
        assertEquals(Int.MAX_VALUE, counts.successful)
        assertEquals(7, counts.unknown)
        assertTrue(counts.legacyScanTruncated)

        val sum = counts + DownloadJobCounts(successful = 10, legacyScanTruncated = false)
        assertEquals(Int.MAX_VALUE, sum.successful)
        assertTrue(sum.legacyScanTruncated)
    }

    @Test
    fun t2_f10_range416OutOfBounds() {
        val payload = ByteArray(100) { 0x11 }
        harness.mountMediaRangeRoute("/videoplayback", payload)

        listOf("bytes=100-150", "bytes=80-20", "items=0-10").forEach { badRange ->
            httpClient.newCall(
                Request.Builder().url(harness.url("/videoplayback")).header("Range", badRange).build(),
            ).execute().use { resp ->
                assertEquals(416, resp.code)
                assertEquals("bytes */100", resp.header("Content-Range"))
            }
        }
    }

    @Test
    fun t2_f10_range403OverMaxChunk() {
        val payload = ByteArray(4096) { 0x22 }
        harness.mountMediaRangeRoute("/videoplayback", payload, maxRangeBytes = 1024L)

        httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=0-2047").build(),
        ).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=0-1023").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            assertEquals(1024, resp.body!!.bytes().size)
        }
    }

    @Test
    fun t2_f10_rangeTruncatedEarlyEof() {
        val payload = ByteArray(1024) { 0x33 }
        harness.mountMediaRangeRoute("/videoplayback", payload, truncateAfterBytes = 128)

        httpClient.newCall(
            Request.Builder().url(harness.url("/videoplayback")).header("Range", "bytes=0-511").build(),
        ).execute().use { resp ->
            assertEquals(206, resp.code)
            assertEquals("512", resp.header("Content-Length"))
            val readResult = runCatching { resp.body!!.bytes() }
            if (readResult.isSuccess) {
                assertTrue(readResult.getOrThrow().size < 512)
            }
        }
    }

    // =========================================================================
    // F11 — Settings, Diagnostics & Strict NO EQ (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f11_firstRunPrefsSave() {
        val prefs = InMemorySharedPreferences()
        FirstRunSetupPreferences.save(
            prefs,
            FirstRunSetupSelection(
                language = "uk",
                uiScale = 1.15f,
                darkTheme = false,
                playback = PlaybackStreamPreferences(1080, h264Only = false, fps30Only = false, audioOnly = false, decoderMode = PlaybackDecoderMode.HARDWARE_PREFERRED),
                downloads = DownloadStreamPreferences(720, h264Only = true, fps30Only = true, audioBitrateKbps = 256),
            ),
        )
        assertEquals(true, prefs.getBoolean("first_run_complete", false))
        assertEquals(false, prefs.getBoolean("dark_theme", true))
        assertEquals(1.15f, prefs.getFloat("ui_scale", 1.0f), 0.001f)
        assertEquals(1080, prefs.getInt("playback_height", 0))
        assertEquals("auto-copy", prefs.getString("playback_decoder_mode", ""))
        assertEquals(256, prefs.getInt("download_audio_bitrate", 0))
    }

    @Test
    fun t1_f11_settingsTransferRoundTrip() {
        val original = SettingsTransferRepository.Snapshot(
            language = "uk",
            darkTheme = false,
            discoveryTopic = "astronomy",
            discoveryLanguage = "ru",
            maxHeight = 1080,
            h264Only = false,
            fps30Only = false,
            audioOnly = true,
            downloadMaxHeight = 720,
            downloadH264Only = true,
            downloadFps30Only = true,
            downloadLimitKiB = 1024,
            resumePlayback = false,
            bufferSeconds = 90,
            bufferMiB = 128,
            backBufferMiB = 12,
            bufferStartSeconds = 4,
            autoRecover = false,
            autoNext = false,
            preloadNext = false,
            feedPreset = 2,
            pageSize = 50,
            downloadAudioBitrateKbps = 320,
            uiScale = 1.30f,
            decoderMode = PlaybackDecoderMode.SOFTWARE_PREFERRED,
        )
        val json = SettingsTransferRepository.encode(original)
        val decoded = SettingsTransferRepository.decode(json, SettingsTransferRepository.Snapshot("en", true, "t", "en", 720, true, true, false))
        assertEquals(original, decoded)
    }

    @Test
    fun t1_f11_localLibTransferRoundTrip() {
        val v1 = sampleVideo("vid00000001", title = "Bounded Watch")
        val v2 = sampleVideo("vid00000002", title = "Queued Video")
        val playlistItem = VideoItem("PL1234567890", "Queued Playlist", kind = "playlist", url = "https://www.youtube.com/playlist?list=PL1234567890")
        val snap = LocalLibraryTransferRepository.Snapshot(
            channels = listOf(SavedChannel("UC1234567890123456789012", "Tech", "https://www.youtube.com/channel/UC1234567890123456789012", category = "STEM")),
            playlists = listOf(LocalLibraryTransferRepository.PlaylistSnapshot("pl-1", "Favorites", listOf(v1))),
            history = listOf(WatchHistoryEntry(v1, positionMs = 45_000L, durationMs = 120_000L, complete = false, updatedAt = 1_700_000_000L)),
            queue = listOf(QueueEntry(0L, v2), QueueEntry(0L, playlistItem, continuation = "cont-tok")),
        )
        val json = LocalLibraryTransferRepository.encode(snap)
        val decoded = LocalLibraryTransferRepository.decode(json)
        assertEquals(1, decoded.channels.size)
        assertEquals("STEM", decoded.channels.single().category)
        assertEquals(45_000L, decoded.history.single().positionMs)
        assertFalse(decoded.history.single().complete)
        val decodedQueue = decoded.queue!!
        assertEquals(2, decodedQueue.size)
        assertEquals("cont-tok", decodedQueue[1].continuation)
    }

    @Test
    fun t1_f11_bufferAndCpuSampling() {
        val media3 = PlaybackBufferPreferences(maximumSeconds = 120, memoryLimitMiB = 96, backBufferMiB = 10, startupSeconds = 4).toMedia3Policy()
        assertEquals(50_000, media3.minimumBufferMs)
        assertEquals(120_000, media3.maximumBufferMs)
        assertEquals(4_000, media3.startupBufferMs)
        assertEquals(96 * 1024 * 1024, media3.targetBufferBytes)
        assertEquals(10 * 1049, media3.backBufferDurationMs)

        assertEquals(25.0, ResourceUsageSampler.cpuPercentOneCore(cpuMs = 500L, wallMs = 2_000L), 0.001)
        assertEquals(0.0, ResourceUsageSampler.cpuPercentOneCore(cpuMs = 0L, wallMs = 2_000L), 0.001)
    }

    @Test
    fun t1_f11_captionTrackAndDecoderMode() {
        val player = JSONObject(
            """
            {
              "captions": {
                "playerCaptionsTracklistRenderer": {
                  "captionTracks": [
                    {"baseUrl": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=uk", "name": {"simpleText": "Ukrainian"}, "languageCode": "uk", "vssId": ".uk"},
                    {"baseUrl": "/api/timedtext?v=dQw4w9WgXcQ&lang=en&fmt=srv3", "name": {"runs": [{"text": "English (auto)"}]}, "languageCode": "en", "kind": "asr"}
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        val tracks = YouTubeCaptionTrackParser.parse(player, "dQw4w9WgXcQ")
        assertEquals(2, tracks.size)
        assertFalse(tracks[0].autoGenerated)
        assertTrue(tracks[0].uri.endsWith("fmt=vtt"))
        assertTrue(tracks[1].autoGenerated)
        assertTrue(tracks[1].uri.contains("fmt=vtt"))
        assertEquals("English (auto)", tracks[1].label)

        assertEquals(PlaybackDecoderMode.HARDWARE_PREFERRED, PlaybackDecoderMode.fromStoredValue("dxva2-copy"))
        assertEquals(PlaybackDecoderMode.SOFTWARE_PREFERRED, PlaybackDecoderMode.fromStoredValue("no"))
        assertEquals(PlaybackDecoderMode.SYSTEM_DEFAULT, PlaybackDecoderMode.fromStoredValue("auto"))
    }

    @Test
    fun t2_f11_noEqInvariantEnforced() {
        val prefs = InMemorySharedPreferences()
        FirstRunSetupPreferences.save(
            prefs,
            FirstRunSetupSelection("en", 1.0f, true, PlaybackStreamPreferences(), DownloadStreamPreferences()),
        )
        assertTrue(prefs.values.keys.none { it.contains("eq", ignoreCase = true) || it.contains("equalizer", ignoreCase = true) })

        val injected = """{"Language":"en","Theme":"dark","Equalizer":true,"EqBands":[1,2,3],"BassBoost":5}"""
        val decoded = SettingsTransferRepository.decode(
            injected,
            SettingsTransferRepository.Snapshot("en", true, "science", "any", 720, true, true, false),
        )
        val reEncoded = SettingsTransferRepository.encode(decoded)
        val lower = reEncoded.lowercase(Locale.ROOT)
        assertFalse(lower.contains("equalizer"))
        assertFalse(lower.contains("eqbands"))
        assertFalse(lower.contains("bassboost"))

        val report = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot(
                appVersion = "1.0",
                androidRelease = "14",
                androidApi = 34,
                deviceModel = "AVD",
                decoder = VideoDecoderSnapshot(),
                buffer = PlaybackBufferPreferences(),
                resourceSample = null,
            ),
        ).lowercase(Locale.ROOT)
        assertFalse(report.contains("equalizer"))
        assertFalse(report.contains("bassboost"))
    }

    @Test
    fun t2_f11_settingsSecretsStripped() {
        val withSecrets = """
            {
              "Language": "ru",
              "Theme": "light",
              "BufferSeconds": 120,
              "BufferMiB": 0,
              "Auth": "secret-token",
              "Cookie": "SAPISID=secret",
              "FirefoxProfile": "/home/user/.mozilla"
            }
        """.trimIndent()
        val fallback = SettingsTransferRepository.Snapshot("en", true, "tech", "en", 720, true, true, false)
        val decoded = SettingsTransferRepository.decode(withSecrets, fallback)
        assertEquals("ru", decoded.language)
        assertFalse(decoded.darkTheme)
        assertEquals(128, decoded.bufferMiB)

        val reEncoded = SettingsTransferRepository.encode(decoded)
        assertFalse(reEncoded.contains("secret-token"))
        assertFalse(reEncoded.contains("SAPISID"))
        assertFalse(reEncoded.contains("FirefoxProfile"))

        try {
            SettingsTransferRepository.decode("{bad", fallback)
            fail("Expected IllegalArgumentException for bad JSON")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            SettingsTransferRepository.decode("{" + " ".repeat(64 * 1024 + 1) + "}", fallback)
            fail("Expected IllegalArgumentException for oversized JSON")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun t2_f11_localLibInvalidRejected() {
        val base = LocalLibraryTransferRepository.Snapshot(emptyList(), emptyList(), emptyList(), null)
        val validJson = JSONObject(LocalLibraryTransferRepository.encode(base))

        val badFormat = JSONObject(validJson.toString()).put("Format", "OtherApp").toString()
        val badVersion = JSONObject(validJson.toString()).put("SchemaVersion", 99).toString()
        val dupChannels = LocalLibraryTransferRepository.Snapshot(
            channels = listOf(
                SavedChannel("UC1234567890123456789012", "A", "u"),
                SavedChannel("UC1234567890123456789012", "B", "u"),
            ),
            playlists = emptyList(),
            history = emptyList(),
        )
        val badQueueCont = LocalLibraryTransferRepository.Snapshot(
            channels = emptyList(),
            playlists = emptyList(),
            history = emptyList(),
            queue = listOf(QueueEntry(0L, sampleVideo("dQw4w9WgXcQ"), continuation = "illegal-for-video")),
        )
        val negProgress = LocalLibraryTransferRepository.Snapshot(
            channels = emptyList(),
            playlists = emptyList(),
            history = listOf(WatchHistoryEntry(sampleVideo("dQw4w9WgXcQ"), -1L, 120_000L, false, 1L)),
        )

        listOf(
            { LocalLibraryTransferRepository.decode(badFormat) },
            { LocalLibraryTransferRepository.decode(badVersion) },
            { LocalLibraryTransferRepository.encode(dupChannels) },
            { LocalLibraryTransferRepository.encode(badQueueCont) },
            { LocalLibraryTransferRepository.encode(negProgress) },
        ).forEach { block ->
            try {
                block()
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f11_diagnosticPrivacyScrub() {
        val longModel = "Pixel\u0007\n" + "X".repeat(200)
        val sample = ResourceUsageSample(
            durationMs = 5_000L,
            cpuPercentOneCore = 12.34,
            pssStartKiB = 50_000L,
            pssEndKiB = 52_000L,
            rssStartKiB = null,
            rssEndKiB = null,
            peakRssKiB = null,
            totalRamMiB = 4096L,
            availableRamStartMiB = 1800L,
            availableRamEndMiB = 1750L,
        )
        val report = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot(
                appVersion = "1.0\u0000",
                androidRelease = "14",
                androidApi = -1,
                deviceModel = longModel,
                decoder = VideoDecoderSnapshot("", "", PlaybackDecoderDiagnostics.HARDWARE_STATUS_UNKNOWN),
                buffer = PlaybackBufferPreferences(),
                resourceSample = sample,
                playbackFailure = PlaybackFailureSnapshot(
                    errorCodeName = "ERROR_CODE_IO_BAD_HTTP_STATUS",
                    httpStatusCode = 403,
                    mediaLoadFailure = PlaybackMediaLoadFailureSnapshot(
                        resolverClientName = "ANDROID",
                        host = "googlevideo.com",
                        path = "/videoplayback",
                        itag = 137,
                        trackType = "video",
                        sampleMimeType = "video/mp4",
                        httpStatusCode = 403,
                        hasNParameter = true,
                    ),
                ),
            ),
        )
        assertTrue(report.contains("Android: 14 (API 0)"))
        assertTrue(report.contains("Device model: Pixel" + "X".repeat(122)))
        assertFalse(report.contains("X".repeat(130)))
        assertTrue(report.contains("LowTube RSS: unavailable → unavailable KiB"))
        assertTrue(report.contains("Download jobs: unavailable"))
        assertTrue(report.contains("Failed media request: client=ANDROID, host=googlevideo.com"))
    }

    @Test
    fun t2_f11_captionUrlValidation() {
        val player = JSONObject(
            """
            {
              "captions": {
                "playerCaptionsTracklistRenderer": {
                  "captionTracks": [
                    {"baseUrl": "http://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ", "languageCode": "en"},
                    {"baseUrl": "https://evil.example.com/api/timedtext?v=dQw4w9WgXcQ", "languageCode": "en"},
                    {"baseUrl": "https://www.youtube.com/api/timedtext?v=OTHER_VIDEO", "languageCode": "en"},
                    {"baseUrl": "https://user:pass@www.youtube.com/api/timedtext?v=dQw4w9WgXcQ", "languageCode": "en"},
                    {"baseUrl": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ#frag", "languageCode": "en"}
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        assertTrue(YouTubeCaptionTrackParser.parse(player, "dQw4w9WgXcQ").isEmpty())
        assertTrue(YouTubeCaptionTrackParser.parse(player, "   ").isEmpty())
    }

    // =========================================================================
    // F12 — Player Core & Resolver, E06 & E07 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f12_urlNAndCipherTransform() {
        val original = "https://rr1.googlevideo.com/videoplayback?itag=18&n=abc123&n=dup#frag"
        val updatedN = YoutubePlayerUrlTransformer.applyN(original, "xyz789")
        assertEquals("https://rr1.googlevideo.com/videoplayback?itag=18&n=xyz789#frag", updatedN)

        assertEquals(updatedN, YoutubePlayerUrlTransformer.acceptUrlNTransform(original, updatedN!!))

        val pathOriginal = "https://rr1.googlevideo.com/videoplayback/n/oldToken/itag/18?n=keep"
        val pathTransformed = "https://rr1.googlevideo.com/videoplayback/n/newToken99/itag/18?n=keep"
        assertEquals(pathTransformed, YoutubePlayerUrlTransformer.acceptUrlNTransform(pathOriginal, pathTransformed))

        val signed = YoutubePlayerUrlTransformer.applySignatureCipher(
            "sp=sig&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback%3Fitag%3D18",
            "decipheredSig==",
        )
        assertEquals("https://rr1.googlevideo.com/videoplayback?itag=18&sig=decipheredSig%3D%3D", signed)
    }

    @Test
    fun t1_f12_scriptCacheAndSts() {
        var fetchCalls = 0
        harness.enqueue(
            "GET",
            "/s/player/abc123/base.js",
            E2eHttpHarness.MockResponse.text("var yt={signatureTimestamp:19876};function s(a){return a;}"),
        )
        val cache = YoutubePlayerScriptCache { normalizedUrl ->
            fetchCalls++
            assertEquals("https://www.youtube.com/s/player/abc123/base.js", normalizedUrl)
            val path = java.net.URI(normalizedUrl).path
            httpClient.newCall(Request.Builder().url(harness.url(path)).build()).execute().use { it.body!!.string() }
        }
        val first = cache.load("/s/player/abc123/base.js")
        val second = cache.load("https://www.youtube.com/s/player/abc123/base.js")
        assertEquals(1, fetchCalls)
        assertEquals(19876, first.signatureTimestamp)
        assertEquals(first, second)
    }

    @Test
    fun t1_f12_transformLocatorAndNormalizer() {
        val wrapped = "var _yt_player={};(function(g){var window=this;" +
            "var sigDec=function(a){a=a.split('');a.reverse();return a.join('');};" +
            "const nDec=(a)=>a.slice(1);" +
            "x.sig||sigDec(a);x.get('n'))&&(b=nDec(b));" +
            "})(_yt_player);"
        val scoped = YoutubePlayerScriptScopeNormalizer.prepare(wrapped)
        assertTrue(scoped.startsWith("var g={};var window=this;"))
        assertFalse(scoped.contains("})(_yt_player);"))

        val es5 = YoutubePlayerArrowCompat.normalize(scoped, "nDec")
        assertTrue(es5.contains("var nDec=function(a){return a.slice(1);};"))

        val exec = YoutubePlayerTransformLocator.locateExecutable(es5)
        assertEquals("sigDec", exec.functions.signature)
        assertEquals("nDec", exec.functions.throttling)
        assertNotNull(exec.signatureProgram)
        assertNotNull(exec.throttlingProgram)
    }

    @Test
    fun t1_f12_quality403ClientRetry() {
        val retry1 = qualitySwitchAlternateClientRetry(
            attemptsUsed = 0,
            height = 1080,
            httpStatusCode = 403,
            currentClientName = "ANDROID",
        )
        assertNotNull(retry1)
        assertEquals("WEB", retry1!!.preferredClientName)
        assertEquals(setOf("ANDROID"), retry1.excludedClientNames)
        assertEquals(1, retry1.nextAttempt)

        val retry2 = qualitySwitchAlternateClientRetry(
            attemptsUsed = retry1.nextAttempt,
            height = 1080,
            httpStatusCode = 403,
            currentClientName = retry1.preferredClientName,
            attemptedClientNames = retry1.excludedClientNames,
        )
        assertNotNull(retry2)
        assertEquals("IOS", retry2!!.preferredClientName)
        assertEquals(setOf("ANDROID", "WEB"), retry2.excludedClientNames)
        assertEquals(2, retry2.nextAttempt)

        assertNull(
            qualitySwitchAlternateClientRetry(
                attemptsUsed = retry2.nextAttempt,
                height = 1080,
                httpStatusCode = 403,
                currentClientName = retry2.preferredClientName,
                attemptedClientNames = retry2.excludedClientNames,
            ),
        )
        assertEquals(setOf("WEB", "IOS"), setOf("WEB", "IOS", "UNKNOWN_CLIENT").filterKnownPlaybackClients())
    }

    @Test
    fun t1_f12_recoveryPreloadAudioArtwork() {
        assertTrue(PlaybackRecoveryPolicy.shouldRetryResolution(true, 0, SocketTimeoutException("timed out")))
        assertTrue(PlaybackRecoveryPolicy.shouldRetryResolution(true, 1, IOException("YouTube request failed with HTTP 403.")))
        assertTrue(PlaybackRecoveryPolicy.shouldRetryPlayerError(true, 0, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403))
        assertTrue(PlaybackRecoveryPolicy.shouldPreferWebClientOnRetry(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, 0))
        assertTrue(PlaybackRecoveryPolicy.shouldPreferIosClientOnRetry(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, 1))
        assertEquals(1_000L, PlaybackRecoveryPolicy.retryDelayMillis(1))
        assertEquals(3_000L, PlaybackRecoveryPolicy.retryDelayMillis(2))

        assertTrue(PlaybackPreloadPolicy.shouldStart(true, true, true, false, false, true, false, 10_000L, false))
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, PlaybackAudioAttributesPolicy.contentType("audio/mp4"))
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, PlaybackAudioAttributesPolicy.contentType("video/mp4"))
        assertEquals(PlaybackDecoderDiagnostics.HARDWARE_STATUS_HARDWARE, PlaybackDecoderDiagnostics.hardwareStatus(29, true))
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", PlaybackArtworkPolicy.resolve(sampleVideo()))
        assertEquals(1.5f, PlaybackSpeedPolicy.clamp(1.5f))
    }

    @Test
    fun t2_f12_e07TransformRejectsInvalid() {
        assertNull(YoutubePlayerUrlTransformer.applyN("https://rr1.googlevideo.com/videoplayback?itag=18", "abc"))
        assertNull(YoutubePlayerUrlTransformer.applyN("https://rr1.googlevideo.com/videoplayback?n=1", "   "))
        assertNull(YoutubePlayerUrlTransformer.applyN("https://rr1.googlevideo.com/videoplayback?n=1", "a".repeat(16 * 1024 + 1)))

        val orig = "https://rr1.googlevideo.com/videoplayback?n=same"
        assertNull(YoutubePlayerUrlTransformer.acceptUrlNTransform(orig, orig))
        assertNull(YoutubePlayerUrlTransformer.acceptUrlNTransform(orig, "http://rr1.googlevideo.com/videoplayback?n=other"))
        assertNull(YoutubePlayerUrlTransformer.acceptUrlNTransform(orig, "https://evil.example.com/videoplayback?n=other"))
        assertNull(YoutubePlayerUrlTransformer.acceptUrlNTransform(orig, "https://user:pass@rr1.googlevideo.com/videoplayback?n=other"))
        assertNull(
            YoutubePlayerUrlTransformer.acceptUrlNTransform(
                "https://rr1.googlevideo.com/videoplayback/n/a/x/1?n=k",
                "https://rr1.googlevideo.com/videoplayback/n/b/x/2?n=k",
            ),
        )
        assertNull(YoutubePlayerUrlTransformer.applySignatureCipher("sp=sig", "abc"))
    }

    @Test
    fun t2_f12_scriptCacheRejectsBadScript() {
        val badUrls = listOf(
            "http://www.youtube.com/s/player/a/base.js",
            "https://evil.example.com/s/player/a/base.js",
            "https://user:pass@www.youtube.com/s/player/a/base.js",
            "https://www.youtube.com:8443/s/player/a/base.js",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        )
        val cache = YoutubePlayerScriptCache { "" }
        badUrls.forEach { bad ->
            assertNull(YoutubePlayerScriptCache.normalizeUrl(bad))
            try {
                cache.load(bad)
                fail("Expected IOException for $bad")
            } catch (_: IOException) {
                // expected
            }
        }
        try {
            YoutubePlayerScriptCache { "x".repeat(YoutubePlayerScriptCache.MAX_SCRIPT_BYTES + 1) }
                .load("/s/player/a/base.js")
            fail("Expected IOException for oversized script")
        } catch (_: IOException) {
            // expected
        }

        val err = IllegalStateException("wrapper", RuntimeException("ReferenceError: 'helperFn' is not defined"))
        assertEquals("helperFn", YoutubePlayerJavaScriptRuntime.unresolvedIdentifier(err))
        assertNull(YoutubePlayerJavaScriptRuntime.unresolvedIdentifier(IllegalStateException("other error")))
    }

    @Test
    fun t2_f12_e06RetryNon403AndExhaust() {
        assertNull(qualitySwitchAlternateClientRetry(0, 720, 404, "ANDROID"))
        assertNull(qualitySwitchAlternateClientRetry(0, 720, null, "ANDROID"))
        assertNull(qualitySwitchAlternateClientRetry(-1, 720, 403, "ANDROID"))
        assertNull(qualitySwitchAlternateClientRetry(2, 720, 403, "ANDROID"))
        assertNull(qualitySwitchAlternateClientRetry(0, -1, 403, "ANDROID"))
        assertNull(
            qualitySwitchAlternateClientRetry(
                attemptsUsed = 0,
                height = 720,
                httpStatusCode = 403,
                currentClientName = "ANDROID",
                attemptedClientNames = setOf("WEB", "IOS", "ANDROID_VR", "MWEB", "WATCH_PAGE"),
            ),
        )
        assertFalse(PlaybackRecoveryPolicy.shouldRetryPlayerError(false, 0, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403))
        assertFalse(PlaybackRecoveryPolicy.shouldRetryPlayerError(true, 2, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403))
        assertFalse(PlaybackRecoveryPolicy.shouldRetryPlayerError(true, 0, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404))
    }

    @Test
    fun t2_f12_signInRequiredAndArtwork() {
        val nested = IllegalStateException("outer", IOException("LOGIN_REQUIRED: Sign in to confirm your age"))
        assertTrue(PlaybackFailureMessages.requiresYouTubeSignIn(nested))
        assertFalse(PlaybackFailureMessages.requiresYouTubeSignIn(IOException("transient error")))

        val cyclicA = RuntimeException("A")
        val cyclicB = RuntimeException("B", cyclicA)
        cyclicA.initCause(cyclicB)
        assertFalse(PlaybackFailureMessages.requiresYouTubeSignIn(cyclicA))

        listOf(
            sampleVideo(id = "bad"),
            sampleVideo(thumbnailUrl = "http://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"),
            sampleVideo(thumbnailUrl = "https://evil.example.com/vi/dQw4w9WgXcQ/hqdefault.jpg"),
            sampleVideo(thumbnailUrl = "https://user:pass@i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"),
            sampleVideo(thumbnailUrl = "https://i.ytimg.com/vi/OTHER_VIDEO/hqdefault.jpg"),
        ).forEach { bad ->
            assertNull(PlaybackArtworkPolicy.resolve(bad))
        }
    }

    @Test
    fun t2_f12_locatorMarkerNotExecutable() {
        val js = """var nCandidate=function(a){a.set("alr","yes");q&&x;return a;};"""
        val heuristic = YoutubePlayerTransformLocator.locate(js)
        assertEquals("nCandidate", heuristic.throttling)

        val exec = YoutubePlayerTransformLocator.locateExecutable(js, includeMarkerCandidates = true, includeMarkerPrograms = true)
        assertNull(exec.functions.throttling)
        assertNull(exec.throttlingProgram)
        assertEquals(listOf("nCandidate"), exec.markerCandidateNames)
        assertEquals(1, exec.markerCandidates.size)
    }

    // =========================================================================
    // F13 — Watch Screen UX Policies (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f13_chapterParserValidDesc() {
        val desc = """
            Intro text
            [0:00] - Intro
            0:30 | Setup
            1:05:00 Deep Dive
        """.trimIndent()
        val chapters = YoutubeChapterParser.parse(desc)
        assertEquals(3, chapters.size)
        assertEquals(0L, chapters[0].positionMs)
        assertEquals("0:00", chapters[0].timestamp)
        assertEquals("Intro", chapters[0].title)
        assertEquals(30_000L, chapters[1].positionMs)
        assertEquals("0:30", chapters[1].timestamp)
        assertEquals(3_900_000L, chapters[2].positionMs)
        assertEquals("1:05:00", chapters[2].timestamp)
    }

    @Test
    fun t1_f13_seekPolicyForwardBackward() {
        val duration = 120_000L
        assertEquals(40_000L, PlaybackSeekPolicy.target(30_000L, duration, 10_000L))
        assertEquals(20_000L, PlaybackSeekPolicy.target(30_000L, duration, -10_000L))
    }

    @Test
    fun t1_f13_requestPolicyReuseSameId() {
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("vid12345678", 5L, "vid12345678", 5L, Player.STATE_READY))
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("vid12345678", 5L, "vid12345678", 5L, Player.STATE_BUFFERING))
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("vid12345678", null, "vid12345678", 0L, Player.STATE_READY))
    }

    @Test
    fun t1_f13_preloadWindowBeforeEnd() {
        assertTrue(
            PlaybackPreloadPolicy.shouldStart(
                enabled = true,
                autoNext = true,
                hasQueuedItem = true,
                isLocalAudio = false,
                isLive = false,
                isPlaying = true,
                isBuffering = false,
                remainingMs = 12_000L,
                attemptedForCurrentItem = false,
            ),
        )
    }

    @Test
    fun t1_f13_adaptiveLayoutTagsAndCaptions() {
        val tags = setOf(PLAYBACK_VIDEO_PANE_TEST_TAG, PLAYBACK_DETAILS_PANE_TEST_TAG, PLAYBACK_COMPACT_LAYOUT_TEST_TAG)
        assertEquals(3, tags.size)
        assertTrue(tags.all { it.isNotBlank() })

        val playerJson = JSONObject(
            E2eFixtures.innerTubePlayerJson(
                videoId = "dQw4w9WgXcQ",
                durationSeconds = 120,
                captionUrl = "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en",
            ),
        )
        val tracks = YouTubeCaptionTrackParser.parse(playerJson, "dQw4w9WgXcQ")
        assertEquals(1, tracks.size)
        assertEquals("en", tracks.single().languageCode)
        assertTrue(tracks.single().uri.contains("fmt=vtt"))
    }

    @Test
    fun t2_f13_chapterParserRejectsInvalid() {
        assertTrue(YoutubeChapterParser.parse("0:00 One\n0:20 Two").isEmpty())
        assertTrue(YoutubeChapterParser.parse("0:10 Start late\n0:30 Mid\n0:50 End").isEmpty())
        assertTrue(YoutubeChapterParser.parse("0:00 One\n0:09 Too close\n0:30 Three").isEmpty())
        assertTrue(YoutubeChapterParser.parse("0:00 One\n0:65 Bad sec\n1:00 Three").isEmpty())
        assertEquals(
            listOf("One", "Three", "Four"),
            YoutubeChapterParser.parse("0:00 One\n0:65 Bad sec\n1:00 Three\n2:00 Four").map { it.title },
        )

        val over100 = (0 until 105).joinToString("\n") { idx ->
            val sec = idx * 15
            "${sec / 60}:%02d Chapter $idx".format(sec % 60)
        }
        assertEquals(100, YoutubeChapterParser.parse(over100).size)
    }

    @Test
    fun t2_f13_seekPolicyClampsAndBounds() {
        assertNull(PlaybackSeekPolicy.target(-1L, 120_000L, 10_000L))
        assertNull(PlaybackSeekPolicy.target(10_000L, 120_000L, 0L))
        assertEquals(0L, PlaybackSeekPolicy.target(5_000L, 120_000L, -10_000L))
        assertEquals(120_000L, PlaybackSeekPolicy.target(115_000L, 120_000L, 10_000L))
        assertEquals(200_000L, PlaybackSeekPolicy.target(190_000L, -1L, 10_000L))
        assertEquals(Long.MAX_VALUE, PlaybackSeekPolicy.target(Long.MAX_VALUE - 5L, 0L, 100L))
    }

    @Test
    fun t2_f13_requestPolicyReplayBlocked() {
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 5L, "vid2", 5L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 5L, "vid1", 6L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", null, "vid1", 1L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 5L, "vid1", 5L, Player.STATE_IDLE))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vid1", 5L, "vid1", 5L, Player.STATE_ENDED))
    }

    @Test
    fun t2_f13_playbackSpeedClampBounds() {
        assertEquals(0.25f, PlaybackSpeedPolicy.clamp(-1.0f))
        assertEquals(0.25f, PlaybackSpeedPolicy.clamp(0.10f))
        assertEquals(0.25f, PlaybackSpeedPolicy.clamp(0.25f))
        assertEquals(1.25f, PlaybackSpeedPolicy.clamp(1.25f))
        assertEquals(2.0f, PlaybackSpeedPolicy.clamp(2.0f))
        assertEquals(2.0f, PlaybackSpeedPolicy.clamp(4.0f))
    }

    @Test
    fun t2_f13_chapterDedupAndSortOrder() {
        val messy = """
            0:40 Third
            0:20 Second
            0:00 First
            0:20 Duplicate
            0:50
        """.trimIndent()
        val parsed = YoutubeChapterParser.parse(messy)
        assertEquals(listOf(0L, 20_000L, 40_000L), parsed.map { it.positionMs })
        assertEquals(listOf("First", "Second", "Third"), parsed.map { it.title })
    }

    // =========================================================================
    // F14 — Miniplayer & Session Continuity / SAF E09 (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f14_resumePolicyEnabledVideo() {
        var calls = 0
        val pos = PlaybackResumePolicy.position(resumePlayback = true, isLocalAudio = false) {
            calls++
            42_000L
        }
        assertEquals(1, calls)
        assertEquals(42_000L, pos)
    }

    @Test
    fun t1_f14_resumePolicyLocalAudioZero() {
        var calls = 0
        val pos = PlaybackResumePolicy.position(resumePlayback = true, isLocalAudio = true) {
            calls++
            42_000L
        }
        assertEquals(0, calls)
        assertEquals(0L, pos)
    }

    @Test
    fun t1_f14_artworkPolicyMiniplayer() {
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            PlaybackArtworkPolicy.resolve(sampleVideo(id = "dQw4w9WgXcQ", thumbnailUrl = "")),
        )
        assertEquals(
            "https://img.youtube.com/vi_webp/dQw4w9WgXcQ/mqdefault.webp",
            PlaybackArtworkPolicy.resolve(sampleVideo(id = "dQw4w9WgXcQ", thumbnailUrl = "https://img.youtube.com/vi_webp/dQw4w9WgXcQ/mqdefault.webp")),
        )
    }

    @Test
    fun t1_f14_localLibQueueSessionSave() {
        val v1 = sampleVideo("sess0000001")
        val snap = LocalLibraryTransferRepository.Snapshot(
            channels = emptyList(),
            playlists = emptyList(),
            history = listOf(WatchHistoryEntry(v1, positionMs = 35_000L, durationMs = 120_000L, complete = false, updatedAt = 999L)),
            queue = listOf(QueueEntry(0L, v1)),
        )
        val restored = LocalLibraryTransferRepository.decode(LocalLibraryTransferRepository.encode(snap))
        assertEquals(35_000L, restored.history.single().positionMs)
        assertEquals(120_000L, restored.history.single().durationMs)
        assertFalse(restored.history.single().complete)
        assertEquals("sess0000001", restored.queue!!.single().video.id)
    }

    @Test
    fun t1_f14_requestReuseAcrossNav() {
        assertTrue(PlaybackRequestPolicy.shouldReuseCurrentItem("vidMini0001", 99L, "vidMini0001", 99L, Player.STATE_READY))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vidMini0001", 99L, "vidMini0001", 100L, Player.STATE_READY))
    }

    @Test
    fun t2_f14_resumePolicyDisabledOrNeg() {
        var calls = 0
        assertEquals(0L, PlaybackResumePolicy.position(false, false) {
            calls++
            50_000L
        })
        assertEquals(0, calls)

        assertEquals(0L, PlaybackResumePolicy.position(true, false) { -900L })
    }

    @Test
    fun t2_f14_artworkRejectsSpoofedUrls() {
        listOf(
            sampleVideo(id = "bad"),
            sampleVideo(thumbnailUrl = "http://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"),
            sampleVideo(thumbnailUrl = "https://i.ytimg.com:443/vi/dQw4w9WgXcQ/hqdefault.jpg"),
            sampleVideo(thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/${"a".repeat(2040)}"),
            sampleVideo(thumbnailUrl = "https://i.ytimg.com/other/dQw4w9WgXcQ/hqdefault.jpg"),
        ).forEach { bad ->
            assertNull(PlaybackArtworkPolicy.resolve(bad))
        }
    }

    @Test
    fun t2_f14_localLibRejectsBadProgress() {
        val badJson = """
            {
              "Format": "LowTube.LocalLibrary",
              "SchemaVersion": 1,
              "Channels": [],
              "Playlists": [],
              "WatchHistory": [
                {
                  "Id": "dQw4w9WgXcQ",
                  "Title": "Bad",
                  "PositionMs": 1000,
                  "DurationMs": 120000,
                  "Complete": "false",
                  "UpdatedAt": 100
                }
              ]
            }
        """.trimIndent()
        try {
            LocalLibraryTransferRepository.decode(badJson)
            fail("Expected IllegalArgumentException for string Complete")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun t2_f14_settingsResumeAndAutoNext() {
        val snap = SettingsTransferRepository.Snapshot(
            language = "en",
            darkTheme = true,
            discoveryTopic = "t",
            discoveryLanguage = "en",
            maxHeight = 720,
            h264Only = true,
            fps30Only = true,
            audioOnly = false,
            resumePlayback = false,
            autoNext = false,
            preloadNext = false,
        )
        val decoded = SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), snap.copy(resumePlayback = true))
        assertFalse(decoded.resumePlayback)
        assertFalse(decoded.autoNext)
        assertFalse(decoded.preloadNext)

        try {
            SettingsTransferRepository.decode("""{"ResumePlayback":"yes"}""", snap)
            fail("Expected IllegalArgumentException for non-boolean ResumePlayback")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun t2_f14_audioContentTypeMusicVsMovie() {
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, PlaybackAudioAttributesPolicy.contentType("AUDIO/WEBM"))
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, PlaybackAudioAttributesPolicy.contentType("audio/mpeg"))
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, PlaybackAudioAttributesPolicy.contentType("video/webm"))
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, PlaybackAudioAttributesPolicy.contentType(null))
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, PlaybackAudioAttributesPolicy.contentType(""))
    }

    // =========================================================================
    // F15 — Shorts Vertical Player (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f15_shortsContLoadsNextPage() = runTest {
        val existing = listOf(sampleVideo("sh000000001", kind = "shorts"))
        val result = loadShortsContinuation(existing, "tok-1") { token ->
            assertEquals("tok-1", token)
            SearchPage(
                items = listOf(
                    sampleVideo("sh000000002", kind = "shorts"),
                    sampleVideo("sh000000003", kind = "shorts"),
                ),
                continuation = "tok-2",
            )
        }
        assertEquals(1, result.pagesRead)
        assertEquals("tok-2", result.continuation)
        assertEquals(listOf("sh000000002", "sh000000003"), result.items.map { it.id })
    }

    @Test
    fun t1_f15_shortsContSkipsEmptyPages() = runTest {
        val existing = listOf(sampleVideo("sh000000001", kind = "shorts"))
        val result = loadShortsContinuation(existing, "p1", maxPages = 3) { token ->
            when (token) {
                "p1" -> SearchPage(listOf(sampleVideo("vid00000001", kind = "video")), "p2")
                "p2" -> SearchPage(listOf(sampleVideo("sh000000001", kind = "shorts")), "p3")
                else -> SearchPage(listOf(sampleVideo("sh000000004", kind = "shorts")), "p4")
            }
        }
        assertEquals(3, result.pagesRead)
        assertEquals("p4", result.continuation)
        assertEquals(listOf("sh000000004"), result.items.map { it.id })
    }

    @Test
    fun t1_f15_shortsContWithAccountHome() = runTest {
        val now = 1_700_000_000L
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sh-sap", now + 3600, true),
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "sh-log", now + 3600, true),
            ),
        )
        harness.requireSapisidAuth("sh-sap", exemptPaths = emptySet())
        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        harness.enqueueJson(
            "POST",
            "/youtubei/v1/browse",
            E2eFixtures.innerTubeBrowseJson(
                videos = listOf(sampleVideo("vid00000009", kind = "video"), sampleVideo("sh000000009", kind = "shorts")),
                continuation = "home-next",
            ),
        )
        val controller = newController(browserSession = session)
        val homePage = controller.loadPersonalizedHome().getOrThrow()
        assertEquals("home-next", homePage.continuation)

        harness.enqueue("GET", "/", E2eHttpHarness.MockResponse.html(E2eFixtures.ytcfgHtml(loggedIn = true)))
        val shortsBrowseJson = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"reelItemRenderer":{"videoId":"sh000000010","title":{"simpleText":"Short 10"}}}]}}]}}}}]}}}"""
        harness.enqueueJson("POST", "/youtubei/v1/browse", shortsBrowseJson)
        val nextShorts = loadShortsContinuation(homePage.items, homePage.continuation) { token ->
            controller.loadPersonalizedHome(token).getOrThrow()
        }
        assertEquals(1, nextShorts.pagesRead)
        assertEquals(listOf("sh000000010"), nextShorts.items.map { it.id })
    }

    @Test
    fun t1_f15_shortsPipAspectRatio9x16() {
        assertEquals(PlaybackPipAspectRatio(9, 16), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = true))
        assertEquals(PlaybackPipAspectRatio(16, 9), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = false))
    }

    @Test
    fun t1_f15_shortsThumbFallback() {
        val item = sampleVideo("sh000000011", kind = "shorts", thumbnailUrl = "")
        assertEquals("https://i.ytimg.com/vi/sh000000011/hqdefault.jpg", VideoThumbnailPolicy.resolve(item))
    }

    @Test
    fun t2_f15_shortsContFiltersNonShorts() = runTest {
        val current = listOf(sampleVideo("sh000000001", kind = "shorts"))
        val result = loadShortsContinuation(current, "tok-1") {
            SearchPage(
                items = listOf(
                    sampleVideo("vid00000001", kind = "video"),
                    sampleVideo("liv00000001", kind = "live"),
                    sampleVideo("sh000000001", kind = "shorts"),
                    sampleVideo("sh000000002", kind = "shorts"),
                    sampleVideo("sh000000002", kind = "shorts"),
                ),
                continuation = null,
            )
        }
        assertEquals(listOf("sh000000002"), result.items.map { it.id })
    }

    @Test
    fun t2_f15_shortsContRepeatedTokenStop() = runTest {
        var calls = 0
        val result = loadShortsContinuation(emptyList(), "loop-tok", maxPages = 3) {
            calls++
            SearchPage(emptyList(), "loop-tok")
        }
        assertEquals(1, calls)
        assertEquals(1, result.pagesRead)
        assertEquals("loop-tok", result.continuation)
        assertTrue(result.items.isEmpty())
    }

    @Test
    fun t2_f15_shortsContCapsAndNullToken() = runTest {
        val nullRes = loadShortsContinuation(emptyList(), null) { throw AssertionError("Should not fetch") }
        assertEquals(0, nullRes.pagesRead)

        val capped = loadShortsContinuation(listOf(sampleVideo("sh000000001", kind = "shorts")), "c1", maxItems = 2) {
            SearchPage(
                listOf(sampleVideo("sh000000002", kind = "shorts"), sampleVideo("sh000000003", kind = "shorts")),
                "c2",
            )
        }
        assertEquals(listOf("sh000000002"), capped.items.map { it.id })

        val full = (1..MAX_SHORTS_SESSION_ITEMS).map { sampleVideo("id$it", kind = "shorts") }
        assertEquals(0, loadShortsContinuation(full, "c1") { throw AssertionError("Should not fetch") }.pagesRead)

        listOf(0, MAX_SHORTS_EMPTY_PAGES_PER_GESTURE + 1).forEach { badPages ->
            try {
                loadShortsContinuation(emptyList(), "c1", maxPages = badPages) { SearchPage(emptyList(), null) }
                fail("Expected IllegalArgumentException for maxPages=$badPages")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f15_shortsGuestFallbackOnError() = runTest {
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(language: String, topic: String, discoveryLanguage: String, continuation: String?) =
                SearchPage(listOf(sampleVideo("guestSh0001", kind = "shorts")), null)
        }
        val vm = SearchViewModel(repo)
        vm.loadHome(
            language = "en",
            cacheNamespace = "signed-in",
            homePageLoader = { throw IOException("HTTP 500") },
            personalizedFallbackMessage = "Fallback active",
        )
        assertFalse(vm.state.value.homeUsingPersonalizedSource)
        assertEquals("Fallback active", vm.state.value.homeNotice)
        assertEquals(listOf("guestSh0001"), vm.state.value.items.map { it.id })
    }

    @Test
    fun t2_f15_shortsNoPreloadWhenLocal() {
        assertFalse(PlaybackPreloadPolicy.shouldStart(true, true, true, isLocalAudio = true, isLive = false, isPlaying = true, isBuffering = false, remainingMs = 5_000L, attemptedForCurrentItem = false))
        assertFalse(PlaybackPreloadPolicy.shouldStart(true, true, true, isLocalAudio = false, isLive = true, isPlaying = true, isBuffering = false, remainingMs = 5_000L, attemptedForCurrentItem = false))
        assertFalse(PlaybackPreloadPolicy.shouldStart(true, true, false, isLocalAudio = false, isLive = false, isPlaying = true, isBuffering = false, remainingMs = 5_000L, attemptedForCurrentItem = false))
        assertFalse(PlaybackPreloadPolicy.shouldStart(true, true, true, isLocalAudio = false, isLive = false, isPlaying = true, isBuffering = false, remainingMs = 25_000L, attemptedForCurrentItem = false))
    }

    // =========================================================================
    // F16 — PiP & Landscape Fullscreen (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f16_pipEligibleReadyVideo() {
        assertTrue(
            PlaybackPictureInPicturePolicy.isEligible(
                isPlaying = true,
                playbackState = Player.STATE_READY,
                hasCurrentItem = true,
                hasLocalAudioTrack = false,
                audioOnly = false,
            ),
        )
    }

    @Test
    fun t1_f16_pipAspectRatiosBoth() {
        assertEquals(PlaybackPipAspectRatio(16, 9), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = false))
        assertEquals(PlaybackPipAspectRatio(9, 16), PlaybackPictureInPicturePolicy.aspectRatio(isShorts = true))
    }

    @Test
    fun t1_f16_fullscreenBoundedSeek() {
        val durationMs = 120_000L
        assertEquals(55_000L, PlaybackSeekPolicy.target(45_000L, durationMs, 10_000L))
        assertEquals(35_000L, PlaybackSeekPolicy.target(45_000L, durationMs, -10_000L))
    }

    @Test
    fun t1_f16_fullscreenSpeedPresets() {
        listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
            assertEquals(speed, PlaybackSpeedPolicy.clamp(speed))
        }
    }

    @Test
    fun t1_f16_fullscreenWatchTagsAndCaps() {
        assertNotEquals(PLAYBACK_VIDEO_PANE_TEST_TAG, PLAYBACK_DETAILS_PANE_TEST_TAG)
        assertNotEquals(PLAYBACK_VIDEO_PANE_TEST_TAG, PLAYBACK_COMPACT_LAYOUT_TEST_TAG)
        val policy = PlaybackBufferPreferences(maximumSeconds = 120).toMedia3Policy()
        assertEquals(120_000, policy.maximumBufferMs)
    }

    @Test
    fun t2_f16_pipIneligibleStates() {
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(false, Player.STATE_READY, true, false, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_IDLE, true, false, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_BUFFERING, true, false, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_ENDED, true, false, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, false, false, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, true, true, false))
        assertFalse(PlaybackPictureInPicturePolicy.isEligible(true, Player.STATE_READY, true, false, true))
    }

    @Test
    fun t2_f16_fullscreenSeekBoundaries() {
        assertEquals(0L, PlaybackSeekPolicy.target(3_000L, 120_000L, -10_000L))
        assertEquals(120_000L, PlaybackSeekPolicy.target(115_000L, 120_000L, 10_000L))
        assertNull(PlaybackSeekPolicy.target(30_000L, 120_000L, 0L))
        assertNull(PlaybackSeekPolicy.target(-5L, 120_000L, 10_000L))
    }

    @Test
    fun t2_f16_speedClampExtremes() {
        assertEquals(0.25f, PlaybackSpeedPolicy.clamp(0.0f))
        assertEquals(0.25f, PlaybackSpeedPolicy.clamp(0.24f))
        assertEquals(2.0f, PlaybackSpeedPolicy.clamp(2.01f))
        assertEquals(2.0f, PlaybackSpeedPolicy.clamp(10.0f))
    }

    @Test
    fun t2_f16_bufferStartupBounds() {
        listOf(
            { PlaybackBufferPreferences(maximumSeconds = 4) },
            { PlaybackBufferPreferences(startupSeconds = 0) },
            { PlaybackBufferPreferences(maximumSeconds = 10, startupSeconds = 11) },
        ).forEach { block ->
            try {
                block()
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f16_pipReuseDisabledOnEnded() {
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vidPip00001", 4L, "vidPip00001", 4L, Player.STATE_ENDED))
        assertFalse(PlaybackRequestPolicy.shouldReuseCurrentItem("vidPip00001", 4L, "vidPip00001", 4L, Player.STATE_IDLE))
    }

    // =========================================================================
    // F17 — Decoder Benchmark (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f17_benchHardwareApiGate() {
        assertTrue(DecoderBenchmarkEngine.isHardwareProfileAvailable(29))
        assertTrue(DecoderBenchmarkEngine.isHardwareProfileAvailable(36))
    }

    @Test
    fun t1_f17_benchReportLineFormat() {
        val line = sampleBenchResult().asReportLine()
        assertTrue(line.contains("profile=HARDWARE_ONLY"))
        assertTrue(line.contains("status=OK"))
        assertTrue(line.contains("actual_video_decoder=c2.qti.avc.decoder"))
        assertTrue(line.contains("hardware_status=hardware"))
        assertTrue(line.contains("fps=30.000"))
        assertTrue(line.contains("media_advance_seconds=60.000"))
        assertTrue(line.contains("rss_peak_mib=92.4"))
    }

    @Test
    fun t1_f17_benchMultiRunExportReport() {
        val r1 = sampleBenchResult(profile = AndroidDecoderProfile.DEFAULT, hardwareStatus = PlaybackDecoderDiagnostics.HARDWARE_STATUS_HARDWARE)
        val r2 = sampleBenchResult(profile = AndroidDecoderProfile.SOFTWARE_PREFERRED, hardwareStatus = PlaybackDecoderDiagnostics.HARDWARE_STATUS_SOFTWARE)
        val report = benchmarkReport(listOf(r1, r2))
        assertTrue(report.contains("maximum clip endpoint 120 s"))
        assertTrue(report.contains("Privacy: source URI, path, filename, video title and account data are excluded."))
        assertTrue(report.contains("Run 1: "))
        assertTrue(report.contains("Run 2: "))
    }

    @Test
    fun t1_f17_benchDropRatioAcceptable() {
        assertFalse(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(0L, 1000L, 30.0, 60_000L))
        assertFalse(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(10L, 1000L, 30.0, 60_000L))
        assertFalse(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(18L, 0L, 30.0, 60_000L))
    }

    @Test
    fun t1_f17_benchDecoderStatusMapping() {
        assertEquals(PlaybackDecoderDiagnostics.HARDWARE_STATUS_HARDWARE, PlaybackDecoderDiagnostics.hardwareStatus(29, true))
        assertEquals(PlaybackDecoderDiagnostics.HARDWARE_STATUS_SOFTWARE, PlaybackDecoderDiagnostics.hardwareStatus(29, false))

        val hwReport = DiagnosticReportFormatter.format(
            DiagnosticReportSnapshot(
                "1.0", "14", 34, "Device",
                VideoDecoderSnapshot("hw.dec", "video/avc", PlaybackDecoderDiagnostics.HARDWARE_STATUS_HARDWARE),
                PlaybackBufferPreferences(), null,
            ),
        )
        assertTrue(hwReport.contains("Hardware decoder: hardware (reported by Android)"))
    }

    @Test
    fun t2_f17_benchHardwareApiBelow29() {
        listOf(23, 24, 28).forEach { api ->
            assertFalse(DecoderBenchmarkEngine.isHardwareProfileAvailable(api))
            assertEquals(PlaybackDecoderDiagnostics.HARDWARE_STATUS_UNKNOWN, PlaybackDecoderDiagnostics.hardwareStatus(api, true))
        }
        assertEquals(PlaybackDecoderDiagnostics.HARDWARE_STATUS_UNKNOWN, PlaybackDecoderDiagnostics.hardwareStatus(33, null))
    }

    @Test
    fun t2_f17_benchNullableFieldsFormat() {
        val line = sampleBenchResult(
            decoderName = "",
            hardwareStatus = PlaybackDecoderDiagnostics.HARDWARE_STATUS_UNKNOWN,
            inputFormat = "",
            frameRate = 0.0,
            rssPeakMiB = null,
            availableRamMiB = null,
            frameProcessingOffsetMaxMs = null,
            firstFrameSeconds = null,
        ).asReportLine()
        assertTrue(line.contains("actual_video_decoder=unknown"))
        assertTrue(line.contains("hardware_status=unknown"))
        assertTrue(line.contains("input_format=unknown"))
        assertTrue(line.contains("fps=unknown"))
        assertTrue(line.contains("rss_peak_mib=unavailable"))
        assertTrue(line.contains("available_ram_mib=unavailable"))
        assertTrue(line.contains("max_frame_batch_mean_processing_offset_ms=unavailable"))
        assertTrue(line.contains("first_frame_seconds=unavailable"))
    }

    @Test
    fun t2_f17_benchDropRatioExcessive() {
        assertTrue(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(11L, 1000L, 30.0, 60_000L))
        assertTrue(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(19L, 0L, 30.0, 60_000L))
        assertFalse(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(5L, 0L, 0.0, 60_000L))
        assertFalse(DecoderBenchmarkEngine.hasExcessiveDroppedFrameRatio(5L, 0L, 30.0, 0L))
    }

    @Test
    fun t2_f17_benchReportEmptyList() {
        val report = benchmarkReport(emptyList())
        assertTrue(report.contains("LowTube Android decoder benchmark"))
        assertTrue(report.contains("maximum clip endpoint 120 s"))
        assertFalse(report.contains("Run 1:"))
    }

    @Test
    fun t2_f17_benchProfileEnumAndReport() {
        assertEquals(
            setOf(AndroidDecoderProfile.DEFAULT, AndroidDecoderProfile.SOFTWARE_PREFERRED, AndroidDecoderProfile.HARDWARE_ONLY),
            AndroidDecoderProfile.entries.toSet(),
        )
        val report = benchmarkReport(listOf(sampleBenchResult())).lowercase(Locale.ROOT)
        assertFalse(report.contains("equalizer"))
        assertFalse(report.contains("content://"))
    }

    // =========================================================================
    // F19 — Theme & EN/UK/RU Localization Parity (5 Tier 1 + 5 Tier 2)
    // =========================================================================

    @Test
    fun t1_f19_localeKeyParityEnUkRu() {
        val dir = resDir()
        val (_, en) = parseStringsXml(File(dir, "values/strings.xml"))
        val (_, uk) = parseStringsXml(File(dir, "values-uk/strings.xml"))
        val (_, ru) = parseStringsXml(File(dir, "values-ru/strings.xml"))

        assertTrue(en.size > 400)
        assertEquals(en.keys, uk.keys)
        assertEquals(en.keys, ru.keys)
    }

    @Test
    fun t1_f19_localeAutonymsAndAppName() {
        val dir = resDir()
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            val (_, strings) = parseStringsXml(File(dir, "$folder/strings.xml"))
            assertEquals("LowStream", strings["app_name"])
            assertEquals("English", strings["language_english"])
            assertEquals("Українська", strings["language_ukrainian"])
            assertEquals("Русский", strings["language_russian"])
        }
    }

    @Test
    fun t1_f19_localeFormatSpecifierParity() {
        val dir = resDir()
        val (_, en) = parseStringsXml(File(dir, "values/strings.xml"))
        val (_, uk) = parseStringsXml(File(dir, "values-uk/strings.xml"))
        val (_, ru) = parseStringsXml(File(dir, "values-ru/strings.xml"))
        val placeholderRegex = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]""")

        en.forEach { (key, enVal) ->
            val expected = placeholderRegex.findAll(enVal).map { it.value }.sorted().toList()
            val ukActual = placeholderRegex.findAll(uk.getValue(key)).map { it.value }.sorted().toList()
            val ruActual = placeholderRegex.findAll(ru.getValue(key)).map { it.value }.sorted().toList()
            assertEquals("UK format mismatch on key=$key", expected, ukActual)
            assertEquals("RU format mismatch on key=$key", expected, ruActual)
        }
    }

    @Test
    fun t1_f19_themeColorTokensValid() {
        val lightTokens = listOf(primaryLight, primaryContainerLight, secondaryLight, tertiaryLight)
        val darkTokens = listOf(primaryDark, primaryContainerDark, secondaryDark, tertiaryDark)
        (lightTokens + darkTokens).forEach { token ->
            assertNotEquals(Color.Unspecified, token)
            assertEquals(1.0f, token.alpha, 0.001f)
        }
        assertEquals(4, lightTokens.toSet().size)
        assertEquals(4, darkTokens.toSet().size)
    }

    @Test
    fun t1_f19_localeAndScaleInTransfer() {
        listOf("en", "uk", "ru").forEachIndexed { idx, lang ->
            val scale = UiScaleOptions.VALUES[idx]
            val snap = SettingsTransferRepository.Snapshot(
                language = lang,
                darkTheme = idx % 2 == 0,
                discoveryTopic = "music",
                discoveryLanguage = lang,
                maxHeight = 720,
                h264Only = true,
                fps30Only = true,
                audioOnly = false,
                uiScale = scale,
            )
            val decoded = SettingsTransferRepository.decode(SettingsTransferRepository.encode(snap), snap)
            assertEquals(lang, decoded.language)
            assertEquals(scale, decoded.uiScale, 0.001f)
        }
    }

    @Test
    fun t2_f19_localeNonEmptyNoPlaceholders() {
        val dir = resDir()
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            val (_, map) = parseStringsXml(File(dir, "$folder/strings.xml"))
            map.forEach { (key, value) ->
                assertTrue("Blank string $folder:$key", value.isNotBlank())
                assertFalse("Placeholder marker in $folder:$key", value.contains("TODO") || value.contains("TBD"))
            }
        }
    }

    @Test
    fun t2_f19_localeZeroEqualizerStrings() {
        val dir = resDir()
        val forbidden = listOf("equalizer", "ekval", "еквалайз", "эквалайз", "bass_boost", "bass boost")
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            val (_, map) = parseStringsXml(File(dir, "$folder/strings.xml"))
            map.forEach { (key, value) ->
                val lowerKey = key.lowercase(Locale.ROOT)
                val lowerVal = value.lowercase(Locale.ROOT)
                forbidden.forEach { term ->
                    assertFalse("Forbidden EQ key in $folder: $key", lowerKey.contains(term))
                    assertFalse("Forbidden EQ text in $folder:$key", lowerVal.contains(term))
                }
            }
        }
    }

    @Test
    fun t2_f19_transferRejectsUnsupportedLang() {
        val fallback = SettingsTransferRepository.Snapshot("en", true, "tech", "en", 720, true, true, false)
        listOf(
            """{"Language":"fr"}""",
            """{"Language":""}""",
            """{"Theme":"sepia"}""",
            """{"UiScale":1.25}""",
        ).forEach { badJson ->
            try {
                SettingsTransferRepository.decode(badJson, fallback)
                fail("Expected IllegalArgumentException for $badJson")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun t2_f19_uiScaleOutOfRangeDefaults() {
        listOf(0f, -1f, 0.5f, 2.0f, Float.NaN, Float.POSITIVE_INFINITY).forEach { bad ->
            assertEquals(1.0f, UiScaleOptions.normalize(bad), 0.001f)
        }
    }

    @Test
    fun t2_f19_missingLocaleFileCheck() {
        val dir = resDir()
        listOf("values", "values-uk", "values-ru").forEach { folder ->
            val file = File(dir, "$folder/strings.xml")
            assertTrue("Missing $folder/strings.xml", file.isFile)
            val (keysInOrder, map) = parseStringsXml(file)
            assertEquals("Duplicate string keys in $folder/strings.xml", keysInOrder.size, map.size)
        }
    }
}
