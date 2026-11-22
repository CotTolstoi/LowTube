package com.lowtube.android.data

import android.content.Context
import android.net.Uri
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.lowtube.android.model.VideoItem
import com.lowtube.android.playback.PlaybackDecoderDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Opt-in resolver diagnostics; only explicit playback-acceptance arguments create Media3 players. */
@RunWith(AndroidJUnit4::class)
class YoutubePlayerClientComparisonDiagnosticTest {
    @Test
    fun androidVrDirectFormatCanServeBoundedCdnRange() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runAndroidVrRangeAcceptance true to run this bounded live network check",
            arguments.getString("runAndroidVrRangeAcceptance") == "true",
        )
        val videoId = arguments.getString("playerVariantVideoId")
            ?.takeIf(VIDEO_ID::matches)
            ?: DEFAULT_VIDEO_ID
        val configuration = readPublicConfiguration()
        val variant = PlayerVariant(
            name = "ANDROID_VR",
            version = "1.65.10",
            headerId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; " +
                "eureka-user Build/SQ3A.220605.009.A1) gzip",
            fields = JSONObject()
                .put("deviceMake", "Oculus")
                .put("deviceModel", "Quest 3")
                .put("androidSdkVersion", 32)
                .put("osName", "Android")
                .put("osVersion", "12L"),
        )
        val response = requestPublicPlayer(videoId, configuration, variant)
        val streaming = response.optJSONObject("streamingData")
            ?: error("Android VR returned no streaming data: ${response.optJSONObject("playabilityStatus")?.optString("status")}")
        val formats = streaming.optJSONArray("formats")
        val adaptive = streaming.optJSONArray("adaptiveFormats")
        val directFormats = buildList {
            listOfNotNull(formats, adaptive).forEach { array ->
                for (index in 0 until array.length()) {
                    val format = array.optJSONObject(index) ?: continue
                    val url = format.optString("url")
                    if (url.startsWith("https://") && Uri.parse(url).host.orEmpty().endsWith("googlevideo.com")) {
                        val mime = format.optString("mimeType").substringBefore(';')
                        add(Triple(format, mime, url))
                    }
                }
            }
        }.distinctBy { it.third }
        val directUrls = directFormats.take(3).map { it.first.optInt("itag").toString() to it.third }
        assertTrue("Android VR returned no direct googlevideo URLs", directUrls.isNotEmpty())
        val rangeResults = directUrls.map { (itag, url) ->
            itag to boundedRange(url, variant.userAgent)
        }
        val accepted = rangeResults.firstOrNull { (_, result) -> result?.let { it.status in 200..299 && it.bytes > 0 } == true }
            ?: error("Android VR bounded CDN requests failed: ${rangeResults.joinToString { (itag, result) -> "$itag:${result?.status ?: "error"}" }}")
        val range = accepted.second!!
        System.out.println(
            "androidVrRangeAcceptance; formats=${formats?.length() ?: 0}; adaptive=${adaptive?.length() ?: 0}; " +
                "probed=${rangeResults.joinToString { (itag, result) -> "$itag:${result?.status ?: "error"}" }}; " +
                "acceptedItag=${accepted.first}; httpStatus=${range.status}; bytes=${range.bytes}; " +
                "audio=${directFormats.filter { it.second.startsWith("audio/") }.joinToString { "${it.first.optInt("itag")}:${it.second}" }}; " +
                "cpuMs=${Process.getElapsedCpuTime()}; wallMs=${SystemClock.elapsedRealtime()}; pssKiB=${Debug.getPss()}",
        )
    }

    @Test
    fun audioDownloadUsesAndroidVrOnlyAfterStandardClientsFail() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runAndroidVrAudioDownloadAcceptance true to run this bounded live network check",
            arguments.getString("runAndroidVrAudioDownloadAcceptance") == "true",
        )
        val videoId = arguments.getString("playerVariantVideoId")
            ?.takeIf(VIDEO_ID::matches)
            ?: DEFAULT_VIDEO_ID
        val configuration = readPublicConfiguration()
        val vrVariant = PlayerVariant(
            name = "ANDROID_VR",
            version = "1.65.10",
            headerId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; " +
                "eureka-user Build/SQ3A.220605.009.A1) gzip",
            fields = JSONObject()
                .put("deviceMake", "Oculus")
                .put("deviceModel", "Quest 3")
                .put("androidSdkVersion", 32)
                .put("osName", "Android")
                .put("osVersion", "12L"),
        )
        val vrResponse = requestPublicPlayer(videoId, configuration, vrVariant)
        val repository = InnerTubeSearchRepository(ApplicationProvider.getApplicationContext<Context>())
        val attemptedClients = mutableListOf<String>()
        repository.playerRequestOverrideForAcceptance = { body, version, clientId, userAgent ->
            val name = JSONObject(body).getJSONObject("context").getJSONObject("client").optString("clientName")
            attemptedClients.add(name)
            if (name == "ANDROID_VR") {
                assertEquals(vrVariant.version, version)
                assertEquals(vrVariant.headerId, clientId)
                assertEquals(vrVariant.userAgent, userAgent)
                vrResponse
            } else {
                assertTrue("Unexpected player client $name", name in listOf("WEB", "ANDROID", "IOS"))
                JSONObject().put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            }
        }
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()
        val video = VideoItem(
            id = videoId,
            title = "Public audio fallback fixture",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=$videoId",
        )
        val option = repository.resolveDownloadOptions(video, DownloadStreamPreferences(), audioOnly = true).first()
        assertEquals(listOf("ANDROID", "WEB", "IOS", "ANDROID_VR"), attemptedClients)
        assertTrue("VR fallback did not return audio MIME: ${option.stream.mimeType}", option.stream.mimeType.startsWith("audio/"))
        assertTrue("VR audio download did not retain its client User-Agent", option.stream.userAgent.contains("youtube.vr.oculus"))
        val range = boundedRange(option.stream.uri, option.stream.userAgent)
            ?: error("Android VR audio download URL did not return an HTTP response.")
        assertEquals(HttpURLConnection.HTTP_PARTIAL, range.status)
        assertEquals(MAX_RANGE_BYTES, range.bytes)
        System.out.println(
            "androidVrAudioDownloadAcceptance; clients=${attemptedClients.joinToString(",")}; " +
                "itag=${option.stream.itag}; mime=${option.stream.mimeType}; httpStatus=${range.status}; " +
                "bytes=${range.bytes}; cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun videoDownloadUsesAndroidVrOnlyAfterStandardClientsFail() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runAndroidVrVideoDownloadAcceptance true to run this bounded live network check",
            arguments.getString("runAndroidVrVideoDownloadAcceptance") == "true",
        )
        val videoId = arguments.getString("playerVariantVideoId")
            ?.takeIf(VIDEO_ID::matches)
            ?: "dQw4w9WgXcQ"
        val configuration = readPublicConfiguration()
        val vrVariant = PlayerVariant(
            name = "ANDROID_VR",
            version = "1.65.10",
            headerId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; " +
                "eureka-user Build/SQ3A.220605.009.A1) gzip",
            fields = JSONObject()
                .put("deviceMake", "Oculus")
                .put("deviceModel", "Quest 3")
                .put("androidSdkVersion", 32)
                .put("osName", "Android")
                .put("osVersion", "12L"),
        )
        val vrResponse = requestPublicPlayer(videoId, configuration, vrVariant)
        val repository = InnerTubeSearchRepository(ApplicationProvider.getApplicationContext<Context>())
        val attemptedClients = mutableListOf<String>()
        repository.playerRequestOverrideForAcceptance = { body, version, clientId, userAgent ->
            val name = JSONObject(body).getJSONObject("context").getJSONObject("client").optString("clientName")
            attemptedClients.add(name)
            if (name == "ANDROID_VR") {
                assertEquals(vrVariant.version, version)
                assertEquals(vrVariant.headerId, clientId)
                assertEquals(vrVariant.userAgent, userAgent)
                vrResponse
            } else {
                assertTrue("Unexpected player client $name", name in listOf("WEB", "ANDROID", "IOS"))
                JSONObject().put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            }
        }
        val video = VideoItem(
            id = videoId,
            title = "Public Android VR video download fixture",
            duration = "3:33",
            url = "https://www.youtube.com/watch?v=$videoId",
        )
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()
        val options = repository.resolveDownloadOptions(
            video,
            DownloadStreamPreferences(maxHeight = 2160, h264Only = true, fps30Only = false),
        )
        assertEquals(listOf("ANDROID", "WEB", "IOS", "ANDROID_VR"), attemptedClients)
        assertTrue("Android VR returned no downloadable video format", options.isNotEmpty())
        assertTrue("Android VR option has neither muxed audio nor a separate audio track", options.any {
            it.stream.isMuxed || it.audioStream != null
        })
        val rangeResults = options.take(8).mapNotNull { option ->
            if (!option.stream.mimeType.startsWith("video/")) return@mapNotNull null
            val videoRange = boundedRange(option.stream.uri, option.stream.userAgent)
            val audioRange = option.audioStream?.let { boundedRange(it.uri, it.userAgent) }
            Triple(option, videoRange, audioRange)
        }
        val accepted = rangeResults.firstOrNull { (_, videoRange, audioRange) ->
            videoRange?.status == HttpURLConnection.HTTP_PARTIAL && videoRange.bytes == MAX_RANGE_BYTES &&
                (audioRange == null || audioRange.status == HttpURLConnection.HTTP_PARTIAL && audioRange.bytes == MAX_RANGE_BYTES)
        } ?: error("Android VR video/audio formats had no successful bounded Range response.")
        assertTrue("The resolver did not retain the Android VR User-Agent", accepted.first.stream.userAgent.contains("youtube.vr.oculus"))
        System.out.println(
            "androidVrVideoDownloadAcceptance; clients=${attemptedClients.joinToString(",")}; " +
                "options=${options.size}; itag=${accepted.first.stream.itag}; audioItag=${accepted.first.audioStream?.itag ?: 0}; " +
                "videoStatus=${accepted.second?.status}; videoBytes=${accepted.second?.bytes}; " +
                "audioStatus=${accepted.third?.status ?: 0}; audioBytes=${accepted.third?.bytes ?: 0}; " +
                "cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun videoDownloadDeciphersMwebSignatureAfterStandardClientsFail() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runMwebSignatureDownloadAcceptance true to run this bounded download-resolver check",
            arguments.getString("runMwebSignatureDownloadAcceptance") == "true",
        )
        val videoId = arguments.getString("playerVariantVideoId")
            ?.takeIf(VIDEO_ID::matches)
            ?: "dQw4w9WgXcQ"
        val configuration = readPublicConfiguration()
        val mwebConfig = readMwebWatchPlayerConfig(videoId, MWEB_USER_AGENT)
            ?: error("The MWEB watch page did not provide public player configuration.")
        val mwebVersion = mwebConfig.clientVersion.ifBlank { configuration.clientVersion }
        val mwebResponse = requestPublicPlayer(
            videoId,
            configuration.copy(signatureTimestamp = mwebConfig.signatureTimestamp),
            PlayerVariant("MWEB", mwebVersion, "2", MWEB_USER_AGENT),
        )
        val mwebStreaming = mwebResponse.optJSONObject("streamingData")
            ?: error("The live MWEB response did not contain streaming data.")
        assertTrue("The live MWEB fixture has no obfuscated signature challenge", (summarizeFormats(mwebStreaming)["obfuscatedS"] ?: 0) > 0)

        val repository = InnerTubeSearchRepository(ApplicationProvider.getApplicationContext<Context>())
        val attemptedClients = mutableListOf<String>()
        repository.playerRequestOverrideForAcceptance = { body, version, clientId, userAgent ->
            val client = JSONObject(body).getJSONObject("context").getJSONObject("client")
            val name = client.optString("clientName")
            attemptedClients.add(name)
            if (name == "MWEB") {
                assertEquals(mwebVersion, version)
                assertEquals("2", clientId)
                assertEquals(MWEB_USER_AGENT, userAgent)
                mwebResponse
            } else {
                assertTrue("Unexpected player client $name", name in listOf("ANDROID", "WEB", "IOS", "ANDROID_VR"))
                JSONObject().put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            }
        }
        val video = VideoItem(
            id = videoId,
            title = "Public MWEB signature download fixture",
            duration = "3:33",
            url = "https://www.youtube.com/watch?v=$videoId",
        )
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()
        val options = repository.resolveDownloadOptions(video, DownloadStreamPreferences(), audioOnly = false)
        assertEquals(listOf("ANDROID", "WEB", "IOS", "ANDROID_VR", "MWEB"), attemptedClients)
        assertTrue("The transformed MWEB signature produced no video download options", options.isNotEmpty())
        val rangeProbes = options.take(3).map { option ->
            assertTrue("The resolved video download MIME is not video/*: ${option.stream.mimeType}", option.stream.mimeType.startsWith("video/"))
            assertTrue("The resolved download URL is not a trusted CDN URL", Uri.parse(option.stream.uri).host.orEmpty().endsWith("googlevideo.com"))
            option to boundedRange(option.stream.uri, option.stream.userAgent)
        }
        rangeProbes.forEach { (option, range) ->
            val boundedRange = range ?: error("itag ${option.stream.itag} did not return an HTTP response.")
            assertEquals("itag ${option.stream.itag}", HttpURLConnection.HTTP_PARTIAL, boundedRange.status)
            assertEquals("itag ${option.stream.itag}", MAX_RANGE_BYTES, boundedRange.bytes)
        }
        System.out.println(
            "mwebSignatureDownloadAcceptance; clients=${attemptedClients.joinToString(",")}; " +
                "formats=${options.size}; probes=${rangeProbes.joinToString(",") { "${it.first.stream.itag}:${it.second?.status ?: "error"}:${it.second?.bytes ?: 0}" }}; " +
                "cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun resolvesLiveMwebAsLastFallbackAfterAndroidAndWebReturnNoStreams() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runMwebFallbackOrderAcceptance true to run this bounded live network check",
            arguments.getString("runMwebFallbackOrderAcceptance") == "true",
        )
        val configuration = readPublicConfiguration()
        val mwebVersion = readMwebWatchPlayerConfig(DEFAULT_VIDEO_ID, MWEB_USER_AGENT)?.clientVersion
            ?.takeIf(String::isNotBlank) ?: configuration.clientVersion
        val mwebResponse = requestPublicPlayer(
            DEFAULT_VIDEO_ID,
            configuration,
            PlayerVariant(
                name = "MWEB",
                version = mwebVersion,
                headerId = "2",
                userAgent = MWEB_USER_AGENT,
            ),
        )
        val repository = InnerTubeSearchRepository(ApplicationProvider.getApplicationContext<Context>())
        val attemptedClients = mutableListOf<String>()
        repository.playerRequestOverrideForAcceptance = { body, version, clientId, userAgent ->
            val client = JSONObject(body).getJSONObject("context").getJSONObject("client")
            val name = client.optString("clientName")
            attemptedClients.add(name)
            assertEquals(
                clientId,
                when (name) {
                    "ANDROID" -> "3"
                    "WEB" -> "1"
                    "IOS" -> "5"
                    "MWEB" -> "2"
                    else -> "unknown"
                },
            )
            if (clientId == "2") {
                assertEquals(mwebVersion, version)
                assertEquals(MWEB_USER_AGENT, userAgent)
                assertEquals(MWEB_USER_AGENT, client.optString("userAgent"))
                mwebResponse
            } else {
                JSONObject().put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            }
        }
        val video = VideoItem(
            id = DEFAULT_VIDEO_ID,
            title = "Public MWEB fallback fixture",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=$DEFAULT_VIDEO_ID",
        )
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()

        val stream = repository.resolvePlayback(video)

        assertEquals(listOf("ANDROID", "WEB", "IOS", "MWEB"), attemptedClients)
        assertTrue("The resolver did not return an MWEB User-Agent", stream.userAgent.contains("iPad"))
        assertTrue("The returned stream lacks its transformed n query", Uri.parse(stream.uri).getQueryParameter("n").orEmpty().isNotBlank())
        val range = boundedRange(stream.uri, stream.userAgent)
            ?: error("The production MWEB stream did not return a bounded CDN range.")
        assertEquals(HttpURLConnection.HTTP_PARTIAL, range.status)
        assertEquals(MAX_RANGE_BYTES, range.bytes)

        System.out.println(
            "mwebFallbackOrderAcceptance; clients=${attemptedClients.joinToString(",")}; " +
                "itag=${stream.itag}; height=${stream.videoHeight}; nPresent=true; " +
                "userAgent=iPad; httpStatus=${range.status}; bytes=${range.bytes}; " +
                "cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun resolvesObfuscatedMwebSignatureAndPlaysOnlyFirstTwelveSeconds() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runMwebSignaturePlaybackAcceptance true to run this bounded player-change acceptance",
            arguments.getString("runMwebSignaturePlaybackAcceptance") == "true",
        )
        val videoId = arguments.getString("playerVariantVideoId")
            ?.takeIf(VIDEO_ID::matches)
            ?: "dQw4w9WgXcQ"
        val configuration = readPublicConfiguration()
        val mwebConfig = readMwebWatchPlayerConfig(videoId, MWEB_USER_AGENT)
            ?: error("The MWEB watch page did not provide public player configuration.")
        val mwebVersion = mwebConfig.clientVersion.ifBlank { configuration.clientVersion }
        val mwebVariant = PlayerVariant("MWEB", mwebVersion, "2", MWEB_USER_AGENT)
        val mwebResponse = requestPublicPlayer(videoId, configuration.copy(signatureTimestamp = mwebConfig.signatureTimestamp), mwebVariant)
        val mwebStreaming = mwebResponse.optJSONObject("streamingData")
            ?: error("The live MWEB response did not contain streaming data.")
        assertTrue("The live MWEB fixture has no obfuscated signature challenge", (summarizeFormats(mwebStreaming)["obfuscatedS"] ?: 0) > 0)

        val repository = InnerTubeSearchRepository(ApplicationProvider.getApplicationContext<Context>())
        val attemptedClients = mutableListOf<String>()
        repository.playerRequestOverrideForAcceptance = { body, _, clientId, userAgent ->
            val client = JSONObject(body).getJSONObject("context").getJSONObject("client")
            val name = client.optString("clientName")
            attemptedClients.add(name)
            if (name == "MWEB") {
                assertEquals("2", clientId)
                assertEquals(MWEB_USER_AGENT, userAgent)
                mwebResponse
            } else {
                assertTrue("Unexpected player client $name", name in listOf("ANDROID", "WEB", "IOS"))
                JSONObject().put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            }
        }
        val video = VideoItem(
            id = videoId,
            title = "Public MWEB signature fixture",
            duration = "3:33",
            url = "https://www.youtube.com/watch?v=$videoId",
        )
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()
        val stream = repository.resolvePlayback(video)
        assertEquals(listOf("ANDROID", "WEB", "IOS", "MWEB"), attemptedClients)
        assertTrue("The resolver did not retain the MWEB User-Agent", stream.userAgent.contains("iPad"))
        assertTrue("The resolved format has no signature query parameter", listOf("signature", "sig").any {
            !Uri.parse(stream.uri).getQueryParameter(it).isNullOrBlank()
        })
        val range = boundedRange(stream.uri, stream.userAgent)
            ?: error("The transformed MWEB stream did not return a bounded CDN range.")
        assertEquals(HttpURLConnection.HTTP_PARTIAL, range.status)
        assertEquals(MAX_RANGE_BYTES, range.bytes)

        PlaybackDecoderDiagnostics.clear(ApplicationProvider.getApplicationContext())
        var playbackFailure: PlaybackException? = null
        var playbackPositionMs = 0L
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>())
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        DefaultHttpDataSource.Factory().setUserAgent(stream.userAgent),
                    ),
                )
                .build()
                .apply {
                    addAnalyticsListener(PlaybackDecoderDiagnostics.analyticsListener(ApplicationProvider.getApplicationContext()))
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            playbackFailure = error
                        }
                    })
                    setMediaItem(
                        MediaItem.Builder()
                            .setUri(stream.uri)
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder().setEndPositionMs(12_000).build(),
                            )
                            .build(),
                    )
                    prepare()
                }
        }
        try {
            withContext(Dispatchers.Main.immediate) {
                withTimeout(45_000) {
                    while (player.playbackState != Player.STATE_READY && playbackFailure == null) delay(100)
                }
                assertNull(playbackFailure)
                player.play()
                withTimeout(20_000) {
                    while (player.currentPosition < 2_000 && playbackFailure == null) {
                        assertTrue("MWEB signature playback must stop within the first 2 minutes", player.currentPosition < 120_000)
                        delay(50)
                    }
                }
                player.pause()
                assertNull(playbackFailure)
                assertTrue("Media3 did not advance the transformed MWEB stream", player.currentPosition >= 1_000)
                assertTrue("MWEB signature acceptance exceeded 2 minutes", player.currentPosition < 120_000)
                playbackPositionMs = player.currentPosition
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.release() }
        }
        val decoderName = PlaybackDecoderDiagnostics.read(
            ApplicationProvider.getApplicationContext<Context>()
                .getSharedPreferences(PlaybackDecoderDiagnostics.PREFERENCES_NAME, Context.MODE_PRIVATE),
        ).name
        System.out.println(
            "mwebSignaturePlaybackAcceptance; clients=${attemptedClients.joinToString(",")}; itag=${stream.itag}; " +
                "height=${stream.videoHeight}; httpStatus=${range.status}; rangeBytes=${range.bytes}; " +
                "mediaMs=$playbackPositionMs; decoder=${decoderName.ifBlank { "unknown" }}; " +
                "cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; wallMs=${SystemClock.elapsedRealtime() - wallStarted}; " +
                "pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun downloadResolverSkipsSyntheticIosHlsOnlyResponseAndContinuesToMwebDirectFormats() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runDownloadMwebFallbackAcceptance true to run this bounded live network check",
            arguments.getString("runDownloadMwebFallbackAcceptance") == "true",
        )
        val videoId = DEFAULT_VIDEO_ID
        val configuration = readPublicConfiguration()
        val iosResponse = JSONObject()
            .put("playabilityStatus", JSONObject().put("status", "OK"))
            .put("streamingData", JSONObject().put(
                "hlsManifestUrl",
                "https://manifest.googlevideo.com/api/manifest/hls_variant",
            ))

        val mwebVersion = readMwebWatchPlayerConfig(videoId, MWEB_USER_AGENT)?.clientVersion
            ?.takeIf(String::isNotBlank) ?: configuration.clientVersion
        val mwebResponse = requestPublicPlayer(
            videoId,
            configuration.copy(clientVersion = mwebVersion),
            PlayerVariant("MWEB", mwebVersion, "2", MWEB_USER_AGENT),
        )
        val repository = InnerTubeSearchRepository(ApplicationProvider.getApplicationContext<Context>())
        val attemptedClients = mutableListOf<String>()
        repository.playerRequestOverrideForAcceptance = { body, version, clientId, userAgent ->
            val client = JSONObject(body).getJSONObject("context").getJSONObject("client")
            val name = client.optString("clientName")
            attemptedClients.add(name)
            assertEquals(clientId, when (name) {
                "WEB" -> "1"
                "ANDROID" -> "3"
                "IOS" -> "5"
                "MWEB" -> "2"
                else -> "unknown"
            })
            when (name) {
                "IOS" -> {
                    assertEquals(IOS_CLIENT_VERSION, version)
                    assertEquals(IOS_USER_AGENT, userAgent)
                    iosResponse
                }
                "MWEB" -> {
                    assertEquals(mwebVersion, version)
                    assertEquals(MWEB_USER_AGENT, userAgent)
                    mwebResponse
                }
                else -> JSONObject().put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            }
        }
        val video = VideoItem(
            id = videoId,
            title = "Public download fallback fixture",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=$videoId",
        )
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()

        val option = repository.resolveDownloadOptions(video, DownloadStreamPreferences(), audioOnly = false).first()

        assertEquals(listOf("ANDROID", "WEB", "IOS", "MWEB"), attemptedClients)
        assertTrue("Download resolver returned a manifest instead of a direct format", !option.stream.isHlsManifest && !option.stream.isDashManifest)
        assertTrue("The download resolver did not retain the MWEB User-Agent", option.stream.userAgent.contains("iPad"))
        val range = boundedRange(option.stream.uri, option.stream.userAgent)
            ?: error("The production MWEB download URL did not return a bounded CDN range.")
        assertEquals(HttpURLConnection.HTTP_PARTIAL, range.status)
        assertEquals(MAX_RANGE_BYTES, range.bytes)

        System.out.println(
            "downloadMwebFallbackAcceptance; iosFixture=syntheticHlsOnly; clients=${attemptedClients.joinToString(",")}; " +
                "itag=${option.stream.itag}; mime=${option.stream.mimeType}; httpStatus=${range.status}; " +
                "bytes=${range.bytes}; cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun resolvesLiveIosHlsAsFallbackAfterAndroidAndWebReturnNoStreams() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runIosHlsFallbackAcceptance true to run this bounded live network check",
            arguments.getString("runIosHlsFallbackAcceptance") == "true",
        )
        val videoId = "dQw4w9WgXcQ"
        val configuration = readPublicConfiguration()
        val ios = PlayerVariant(
            name = "IOS",
            version = IOS_CLIENT_VERSION,
            headerId = "5",
            userAgent = IOS_USER_AGENT,
            fields = JSONObject()
                .put("deviceMake", "Apple")
                .put("deviceModel", "iPhone16,2")
                .put("osName", "iPhone")
                .put("osVersion", "18.3.2.22D82"),
        )
        val iosResponse = requestPublicPlayer(videoId, configuration, ios)
        val repository = InnerTubeSearchRepository(ApplicationProvider.getApplicationContext<Context>())
        val iosStreaming = iosResponse.optJSONObject("streamingData") ?: JSONObject()
        val hlsHost = Uri.parse(iosStreaming.optString("hlsManifestUrl")).host.orEmpty()
        assertTrue(
            "The live iOS response had no trusted HLS manifest",
            hlsHost == "googlevideo.com" || hlsHost.endsWith(".googlevideo.com"),
        )
        val attemptedClients = mutableListOf<String>()
        repository.playerRequestOverrideForAcceptance = { body, version, clientId, userAgent ->
            val client = JSONObject(body).getJSONObject("context").getJSONObject("client")
            val name = client.optString("clientName")
            attemptedClients.add(name)
            assertEquals(clientId, when (name) {
                "ANDROID" -> "3"
                "WEB" -> "1"
                "IOS" -> "5"
                "MWEB" -> "2"
                else -> "unknown"
            })
            if (name == "IOS") {
                assertEquals(IOS_CLIENT_VERSION, version)
                assertEquals(IOS_USER_AGENT, userAgent)
                assertEquals(IOS_USER_AGENT, client.optString("userAgent"))
                assertEquals("Apple", client.optString("deviceMake"))
                assertEquals("iPhone16,2", client.optString("deviceModel"))
                iosResponse
            } else {
                JSONObject().put("playabilityStatus", JSONObject().put("status", "LOGIN_REQUIRED"))
            }
        }
        val video = VideoItem(
            id = videoId,
            title = "Public iOS HLS fallback fixture",
            duration = "3:33",
            url = "https://www.youtube.com/watch?v=$videoId",
        )
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()

        val stream = repository.resolvePlayback(video)

        assertEquals(listOf("ANDROID", "WEB", "IOS"), attemptedClients)
        assertEquals(IOS_USER_AGENT, stream.userAgent)
        assertTrue("The resolver did not choose Media3 HLS", stream.isHlsManifest)
        val manifest = boundedRange(stream.uri, stream.userAgent)
            ?: error("The production iOS HLS manifest did not return bounded data.")
        assertTrue("The HLS manifest request failed", manifest.status in 200..299)
        assertTrue("The HLS manifest was empty", manifest.bytes > 0)
        PlaybackDecoderDiagnostics.clear(ApplicationProvider.getApplicationContext())
        var playbackFailure: PlaybackException? = null
        var decoderName = ""
        var playbackPositionMs = 0L
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build().apply {
                addAnalyticsListener(
                    PlaybackDecoderDiagnostics.analyticsListener(ApplicationProvider.getApplicationContext()),
                )
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        playbackFailure = error
                    }
                })
                setMediaItem(
                    MediaItem.Builder()
                        .setUri(stream.uri)
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder().setEndPositionMs(12_000).build(),
                        )
                        .build(),
                )
                prepare()
            }
        }
        try {
            withContext(Dispatchers.Main.immediate) {
                withTimeout(45_000) {
                    while (player.playbackState != Player.STATE_READY && playbackFailure == null) delay(100)
                }
                assertNull(playbackFailure)
                player.play()
                withTimeout(20_000) {
                    while (player.currentPosition < 2_000 && playbackFailure == null) {
                        assertTrue("iOS HLS playback must stop within the first 2 minutes", player.currentPosition < 120_000)
                        delay(50)
                    }
                }
                player.pause()
                assertNull(playbackFailure)
                assertTrue("Media3 did not advance the iOS HLS stream", player.currentPosition >= 1_000)
                assertTrue("iOS HLS acceptance exceeded 2 minutes", player.currentPosition < 120_000)
                playbackPositionMs = player.currentPosition
                decoderName = PlaybackDecoderDiagnostics.read(
                    ApplicationProvider.getApplicationContext<Context>()
                        .getSharedPreferences(PlaybackDecoderDiagnostics.PREFERENCES_NAME, Context.MODE_PRIVATE),
                ).name
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.pause(); player.release() }
            PlaybackDecoderDiagnostics.clear(ApplicationProvider.getApplicationContext())
        }
        assertTrue("Media3 did not report an initialized decoder", decoderName.isNotBlank())

        System.out.println(
            "iosHlsFallbackAcceptance; clients=${attemptedClients.joinToString(",")}; " +
                "mime=${stream.mimeType}; userAgent=iOS; decoder=$decoderName; " +
                "mediaMs=$playbackPositionMs; " +
                "httpStatus=${manifest.status}; bytes=${manifest.bytes}; " +
                "cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun reportsAggregateFormatsFromAndroidAndWebClients() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runPlayerClientComparison true to run this bounded network diagnostic",
            arguments.getString("runPlayerClientComparison") == "true",
        )
        val wallStarted = SystemClock.elapsedRealtime()
        val cpuStarted = Process.getElapsedCpuTime()
        val pssStarted = Debug.getPss()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = InnerTubeSearchRepository(context)
        val summaries = mutableListOf<PlayerClientStreamSummary>()
        repository.playerClientStreamSummaryObserver = { summaries.add(it) }
        val videoIds = arguments.getString("playerComparisonVideoIds").orEmpty()
            .take(256)
            .split(',')
            .map(String::trim)
            .filter { VIDEO_ID.matches(it) }
            .distinct()
            .take(MAX_VIDEO_IDS)
            .ifEmpty { listOf(DEFAULT_VIDEO_ID) }

        videoIds.forEach { videoId ->
            val video = VideoItem(
                id = videoId,
                title = "Public diagnostic fixture",
                url = "https://www.youtube.com/watch?v=$videoId",
            )
            listOf(false, true).forEach { preferWebClient ->
                val before = summaries.size
                val resolution = runCatching { repository.resolvePlayback(video, preferWebClient = preferWebClient) }
                val attempts = summaries.drop(before)
                attempts.forEach { summary ->
                    System.out.println(
                        "playerClientAggregate; video=$videoId; client=${summary.client}; formats=${summary.formatCount}; " +
                            "direct=${summary.directUrlCount}; signatureCipher=${summary.signatureCipherCount}; " +
                            "obfuscatedS=${summary.obfuscatedSignatureCount}; plainSig=${summary.plainSignatureCount}; " +
                            "directN=${summary.directUrlNCount}; dash=${summary.hasDashManifest}; " +
                            "hls=${summary.hasHlsManifest}; serverAbr=${summary.hasServerAbrStream}",
                    )
                }
                val failureReason = resolution.exceptionOrNull()?.message.orEmpty()
                    .replace(Regex("[^A-Za-z0-9_ -]"), " ")
                    .take(120)
                System.out.println(
                    "playerClientResolution; video=$videoId; preferred=${if (preferWebClient) "WEB" else "ANDROID"}; " +
                        "completed=${resolution.isSuccess}; failureType=${resolution.exceptionOrNull()?.javaClass?.simpleName.orEmpty()}; " +
                        "responses=${attempts.size}; failureReason=${failureReason.ifBlank { "none" }}",
                )
            }
        }

        assertFalse("The live player API returned no aggregate stream metadata", summaries.isEmpty())
        System.out.println(
            "playerClientComparisonResources; videos=${videoIds.size}; requests=${summaries.size}; " +
                "cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}",
        )
    }

    @Test
    fun reportsAlternativePublicPlayerClientVariants() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -e runPlayerVariantDiagnostic true to run this bounded client comparison",
            arguments.getString("runPlayerVariantDiagnostic") == "true",
        )
        val videoIds = arguments.getString("playerVariantVideoIds").orEmpty()
            .take(256)
            .split(',')
            .map(String::trim)
            .filter(VIDEO_ID::matches)
            .distinct()
            .take(2)
            .ifEmpty {
                listOf(arguments.getString("playerVariantVideoId")
                    ?.takeIf { VIDEO_ID.matches(it) }
                    ?: DEFAULT_VIDEO_ID)
            }
        val configuration = readPublicConfiguration()
        val mwebVersion = runCatching {
            readMwebWatchPlayerConfig(videoIds.first(), MWEB_USER_AGENT)?.clientVersion.orEmpty()
        }.getOrNull()?.ifBlank { configuration.clientVersion } ?: configuration.clientVersion
        val variants = listOf(
            PlayerVariant(
                name = "IOS",
                version = "21.26.4",
                headerId = "5",
                userAgent = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                fields = JSONObject()
                    .put("deviceMake", "Apple")
                    .put("deviceModel", "iPhone16,2")
                    .put("osName", "iPhone")
                    .put("osVersion", "18.3.2.22D82"),
            ),
            PlayerVariant(
                name = "MWEB",
                version = mwebVersion,
                headerId = "2",
                userAgent = MWEB_USER_AGENT,
            ),
            PlayerVariant(
                name = "ANDROID_CURRENT",
                version = "21.26.364",
                headerId = "3",
                userAgent = "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
                clientName = "ANDROID",
                fields = JSONObject()
                    .put("androidSdkVersion", 30)
                    .put("osName", "Android")
                    .put("osVersion", "11")
                    .put("deviceMake", "Google")
                    .put("deviceModel", "Pixel 5"),
            ),
            PlayerVariant(
                name = "ANDROID_VR",
                version = "1.65.10",
                headerId = "28",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; " +
                    "eureka-user Build/SQ3A.220605.009.A1) gzip",
                fields = JSONObject()
                    .put("deviceMake", "Oculus")
                    .put("deviceModel", "Quest 3")
                    .put("androidSdkVersion", 32)
                    .put("osName", "Android")
                    .put("osVersion", "12L"),
            ),
            PlayerVariant(
                name = "TVHTML5_DOWNGRADED",
                version = "5.20260707",
                headerId = "7",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                clientName = "TVHTML5",
            ),
            PlayerVariant(
                name = "TVHTML5",
                version = "7.20260707.07.00",
                headerId = "7",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold " +
                    "(unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)",
            ),
        )

        val cpuStarted = android.os.Process.getElapsedCpuTime()
        val wallStarted = android.os.SystemClock.elapsedRealtime()
        val pssStarted = android.os.Debug.getPss()
        var signatureProbeCompleted = false
        videoIds.forEach { videoId ->
            variants.forEach { variant ->
                val response = runCatching { requestPublicPlayer(videoId, configuration, variant) }
                val root = response.getOrNull()
                val statusObject = root?.optJSONObject("playabilityStatus")
                val status = statusObject?.optString("status").orEmpty()
                val streaming = root?.optJSONObject("streamingData")
                val counts = streaming?.let(::summarizeFormats)
                val directNFormats = listOf("formats", "adaptiveFormats").flatMap { key ->
                    val formats = streaming?.optJSONArray(key) ?: return@flatMap emptyList()
                    (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
                        .filter { format ->
                            val url = format.optString("url")
                            runCatching { Uri.parse(url).getQueryParameter("n").orEmpty().isNotBlank() }.getOrDefault(false)
                        }
                }
                val alrYesNCount = directNFormats.count { format ->
                    runCatching { Uri.parse(format.optString("url")).getQueryParameter("alr") == "yes" }.getOrDefault(false)
                }
                val playabilityReason = statusObject?.optString("reason").orEmpty()
                    .ifBlank { statusObject?.optJSONObject("errorScreen")?.optJSONObject("playerErrorMessageRenderer")?.optJSONObject("reason")?.optString("simpleText").orEmpty() }
                    .replace(Regex("[^A-Za-z0-9 .,;:_-]"), " ")
                    .replace(Regex("\\s+"), " ")
                    .take(160)
                val directFormatSummary = listOf("formats", "adaptiveFormats").flatMap { key ->
                    val formatArray = streaming?.optJSONArray(key) ?: return@flatMap emptyList()
                    (0 until formatArray.length()).mapNotNull { formatArray.optJSONObject(it) }
                        .filter { it.optString("url").startsWith("https://") }
                        .map { format ->
                            val uri = Uri.parse(format.optString("url"))
                            "${format.optInt("itag")}:${format.optString("mimeType").substringBefore(';')}:" +
                                "${format.optInt("height")}p:n=${uri.getQueryParameter("n") != null}:pot=${uri.getQueryParameter("pot") != null}"
                        }
                }.distinct().take(16).joinToString(",")
                System.out.println(
                    "playerVariantAggregate; video=$videoId; client=${variant.name}; " +
                        "playability=${status.ifBlank { "NO_RESPONSE" }}; " +
                        "reason=${playabilityReason.ifBlank { "none" }}; " +
                        "formats=${counts?.get("formats") ?: 0}; direct=${counts?.get("direct") ?: 0}; " +
                        "signatureCipher=${counts?.get("cipher") ?: 0}; obfuscatedS=${counts?.get("obfuscatedS") ?: 0}; " +
                        "plainSig=${counts?.get("plainSig") ?: 0}; directN=${counts?.get("directN") ?: 0}; " +
                        "directNAlrYes=$alrYesNCount/${directNFormats.size}; " +
                        "dash=${streaming?.optString("dashManifestUrl").orEmpty().isNotBlank()}; " +
                        "hls=${streaming?.optString("hlsManifestUrl").orEmpty().isNotBlank()}; " +
                        "serverAbr=${streaming?.optString("serverAbrStreamingUrl").orEmpty().isNotBlank()}; " +
                        "directFormatSummary=${directFormatSummary.ifBlank { "none" }}; " +
                        "httpStatus=${response.exceptionOrNull()?.let(::safeHttpStatus) ?: "200"}",
                )
                if (variant.name == "MWEB" && !signatureProbeCompleted &&
                    arguments.getString("runPlayerVariantSignatureChallenge") == "true" &&
                    streaming != null && (counts?.get("obfuscatedS") ?: 0) > 0
                ) {
                    val responseScriptUrl = root?.optJSONObject("assets")?.optString("js").orEmpty()
                        .ifBlank {
                            root?.optJSONObject("playerConfig")?.optJSONObject("assets")?.optString("js").orEmpty()
                        }
                    val playerConfigKeys = root?.optJSONObject("playerConfig")?.keys()?.asSequence()
                        ?.toList()?.sorted()?.joinToString(",").orEmpty()
                    System.out.println(
                        "playerVariantSignatureAssets; responseKeys=${root?.keys()?.asSequence()?.toList()?.sorted()?.joinToString(",").orEmpty()}; " +
                            "playerConfigKeys=$playerConfigKeys; responseAssetPresent=${responseScriptUrl.isNotBlank()}",
                    )
                    val mwebWatchConfig = runCatching {
                        readMwebWatchPlayerConfig(videoId, variant.userAgent)
                    }.getOrNull()
                    var signatureStreaming: JSONObject = streaming
                    val mwebSignatureTimestamp = mwebWatchConfig?.signatureTimestamp ?: 0
                    val mwebPageClientVersion = mwebWatchConfig?.clientVersion.orEmpty()
                    System.out.println(
                        "playerVariantSignatureTimestampSource; wwwSts=${configuration.signatureTimestamp}; " +
                            "mwebSts=$mwebSignatureTimestamp; mwebScriptPresent=${!mwebWatchConfig?.scriptUrl.isNullOrBlank()}; " +
                            "wwwClientVersion=${configuration.clientVersion.ifBlank { "missing" }}; " +
                            "mwebClientVersion=${mwebPageClientVersion.ifBlank { "missing" }}",
                    )
                    if (mwebPageClientVersion.isNotBlank() && mwebPageClientVersion != variant.version) {
                        val versionResponse = runCatching {
                            requestPublicPlayer(videoId, configuration, variant.copy(version = mwebPageClientVersion))
                        }.getOrNull()
                        val versionStreaming = versionResponse?.optJSONObject("streamingData")
                        val versionCounts = versionStreaming?.let(::summarizeFormats)
                        System.out.println(
                            "playerVariantSignatureClientVersion; outcome=${if (versionStreaming == null) "no_streaming_data" else "compared"}; " +
                                "configured=${variant.version}; mwebPage=$mwebPageClientVersion; " +
                                "formats=${versionCounts?.get("formats") ?: 0}; direct=${versionCounts?.get("direct") ?: 0}; " +
                                "cipher=${versionCounts?.get("cipher") ?: 0}; obfuscatedS=${versionCounts?.get("obfuscatedS") ?: 0}",
                        )
                        if ((versionCounts?.get("obfuscatedS") ?: 0) > 0) {
                            versionStreaming?.let { signatureStreaming = it }
                        }
                    }
                    if (mwebSignatureTimestamp > 0 &&
                        mwebSignatureTimestamp != configuration.signatureTimestamp
                    ) {
                        val alignedResponse = runCatching {
                            requestPublicPlayer(
                                videoId,
                                configuration.copy(signatureTimestamp = mwebSignatureTimestamp),
                                variant,
                            )
                        }.getOrNull()
                        val alignedStreaming = alignedResponse?.optJSONObject("streamingData")
                        val alignedCounts = alignedStreaming?.let(::summarizeFormats)
                        System.out.println(
                            "playerVariantSignatureTimestamp; outcome=${if (alignedStreaming == null) "no_streaming_data" else "compared"}; " +
                                "wwwSts=${configuration.signatureTimestamp}; mwebSts=$mwebSignatureTimestamp; " +
                                "formats=${alignedCounts?.get("formats") ?: 0}; direct=${alignedCounts?.get("direct") ?: 0}; " +
                                "cipher=${alignedCounts?.get("cipher") ?: 0}; obfuscatedS=${alignedCounts?.get("obfuscatedS") ?: 0}",
                        )
                        if ((alignedCounts?.get("obfuscatedS") ?: 0) > 0) {
                            alignedStreaming?.let { signatureStreaming = it }
                        }
                    }
                    val mwebWatchScriptUrl = mwebWatchConfig?.scriptUrl.orEmpty()
                    val scriptSource = when {
                        responseScriptUrl.isNotBlank() -> "player_response_assets"
                        mwebWatchScriptUrl.isNotBlank() -> "mweb_watch_page"
                        else -> "www_home_page"
                    }
                    inspectMwebSignatureCandidates(
                        signatureStreaming,
                        responseScriptUrl.ifBlank { mwebWatchScriptUrl.ifBlank { configuration.playerScriptUrl } },
                        variant.userAgent,
                        scriptSource,
                    )
                    signatureProbeCompleted = true
                }
                val inspectNChallenge = arguments.getString("runPlayerVariantNChallenge") == "true" ||
                    arguments.getString("runPlayerVariantNRange") == "true"
                val probeNRange = arguments.getString("runPlayerVariantNRange") == "true"
                if (variant.name == "MWEB" && inspectNChallenge) {
                    val challenge = response.getOrNull()?.optJSONObject("streamingData")?.let { streaming ->
                        runCatching {
                            inspectMwebNChallenge(streaming, configuration.playerScriptUrl, variant.userAgent, probeNRange)
                        }
                            .getOrElse { failure ->
                                NChallengeResult(
                                    "error",
                                    0,
                                    0,
                                    "error",
                                    failureType = failure.javaClass.simpleName + ":" +
                                        failure.stackTrace.firstOrNull()?.let { "${it.methodName}:${it.lineNumber}" }.orEmpty(),
                                )
                            }
                    } ?: NChallengeResult("no_streaming_data", 0, 0, "not_run")
                    System.out.println(
                        "playerVariantNChallenge; video=$videoId; client=MWEB; outcome=${challenge.outcome}; " +
                            "candidateCount=${challenge.candidateCount}; transformedCount=${challenge.transformedCount}; " +
                            "batchAccepted=${challenge.batchAccepted}; recoveryAccepted=${challenge.recoveryAccepted}; " +
                            "markerAccepted=${challenge.markerAccepted}; " +
                            "nOnlyAccepted=${challenge.nOnlyAccepted}; " +
                            "outputRejected=${challenge.outputRejected}; executionFailed=${challenge.executionFailed}; " +
                            "urlTransformFound=${challenge.urlTransformFound}; urlProgramBytes=${challenge.urlProgramBytes}; " +
                            "nTransformFound=${challenge.nTransformFound}; nProgramBytes=${challenge.nProgramBytes}; " +
                            "rejectedReasons=${challenge.rejectedReasons}; recoveryReasons=${challenge.recoveryReasons}; " +
                            "failureType=${challenge.failureType}; " +
                            "httpStatus=${challenge.httpStatus}; bytes=${challenge.bytes}",
                    )
                }
            }
        }
        System.out.println(
            "playerVariantDiagnosticResources; videos=${videoIds.size}; clients=${variants.size}; " +
                "cpuMs=${android.os.Process.getElapsedCpuTime() - cpuStarted}; " +
                "wallMs=${android.os.SystemClock.elapsedRealtime() - wallStarted}; " +
                "pssKiB=$pssStarted->${android.os.Debug.getPss()}",
        )
    }

    private fun readPublicConfiguration(): PublicConfiguration {
        val connection = URL("https://www.youtube.com/?hl=en").openConnection() as HttpURLConnection
        connection.connectTimeout = REQUEST_TIMEOUT_MS
        connection.readTimeout = REQUEST_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", BASE_USER_AGENT)
        connection.setRequestProperty("Accept", "*/*")
        try {
            if (connection.responseCode !in 200..299) throw IOException("YouTube configuration request failed.")
            val html = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_CONFIG_BYTES) throw IOException("YouTube configuration response is too large.")
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }
            val apiKey = captureConfigValue(html, "INNERTUBE_API_KEY")
                ?: throw IOException("YouTube player API configuration is unavailable.")
            val clientVersion = captureConfigValue(html, "INNERTUBE_CLIENT_VERSION").orEmpty()
            val signatureTimestamp = Regex("""[\"']STS[\"']\s*:\s*(\d{1,10})""")
                .find(html)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val playerScriptUrl = captureConfigValue(html, "PLAYER_JS_URL").orEmpty()
            return PublicConfiguration(apiKey, signatureTimestamp, playerScriptUrl, clientVersion)
        } finally {
            connection.disconnect()
        }
    }

    private fun captureConfigValue(html: String, key: String): String? {
        val pattern = Regex("""[\"']${Regex.escape(key)}[\"']\s*:\s*[\"']([^\"']{1,256})[\"']""")
        return pattern.find(html)?.groupValues?.getOrNull(1)
    }

    private fun readPlayerScriptBounded(url: String, maxBytes: Int, userAgent: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = REQUEST_TIMEOUT_MS
        connection.readTimeout = REQUEST_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Accept", "*/*")
        return try {
            if (connection.responseCode !in 200..299) throw IOException("The public player script request failed.")
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            connection.inputStream.use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) throw IOException("The public player script is too large.")
                    output.write(buffer, 0, count)
                }
            }
            String(output.toByteArray(), Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun readMwebWatchPlayerConfig(videoId: String, userAgent: String): MwebWatchPlayerConfig? {
        if (!VIDEO_ID.matches(videoId)) return null
        val html = readPlayerScriptBounded(
            "https://m.youtube.com/watch?v=$videoId",
            MAX_CONFIG_BYTES,
            userAgent,
        )
        val scriptUrl = captureConfigValue(html, "PLAYER_JS_URL")
            ?: captureConfigValue(html, "jsUrl")
            ?: ""
        val signatureTimestamp = Regex("""[\"']STS[\"']\s*:\s*(\d{1,10})""")
            .find(html)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val clientVersion = captureConfigValue(html, "INNERTUBE_CLIENT_VERSION").orEmpty()
        return MwebWatchPlayerConfig(scriptUrl, signatureTimestamp, clientVersion)
    }

    private fun requestPublicPlayer(
        videoId: String,
        configuration: PublicConfiguration,
        variant: PlayerVariant,
    ): JSONObject {
        val client = JSONObject()
            .put("clientName", variant.clientName)
            .put("clientVersion", variant.version)
            .put("hl", "en")
            .put("gl", "US")
            .put("userAgent", variant.userAgent)
        val fields = variant.fields.keys()
        while (fields.hasNext()) {
            val key = fields.next()
            client.put(key, variant.fields.opt(key))
        }
        val payload = JSONObject()
            .put("videoId", videoId)
            .put("context", JSONObject().put("client", client))
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
        if (configuration.signatureTimestamp > 0) payload.put(
            "playbackContext",
            JSONObject().put(
                "contentPlaybackContext",
                JSONObject().put("signatureTimestamp", configuration.signatureTimestamp),
            ),
        )
        val connection = URL(
            "https://www.youtube.com/youtubei/v1/player?key=${configuration.apiKey}&prettyPrint=false",
        ).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = REQUEST_TIMEOUT_MS
        connection.readTimeout = REQUEST_TIMEOUT_MS
        connection.doOutput = true
        connection.setRequestProperty("User-Agent", variant.userAgent)
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "*/*")
        connection.setRequestProperty("Origin", "https://www.youtube.com")
        connection.setRequestProperty("Referer", "https://www.youtube.com/")
        connection.setRequestProperty("X-Youtube-Client-Name", variant.headerId)
        connection.setRequestProperty("X-Youtube-Client-Version", variant.version)
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) throw IOException("YouTube player client HTTP $responseCode.")
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_PLAYER_RESPONSE_BYTES) throw IOException("YouTube player response is too large.")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return JSONObject(String(bytes, Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private fun summarizeFormats(streaming: JSONObject): Map<String, Int> {
        var formatCount = 0
        var directCount = 0
        var cipherCount = 0
        var obfuscatedSignatureCount = 0
        var plainSignatureCount = 0
        var directNCount = 0
        for (key in arrayOf("formats", "adaptiveFormats")) {
            val formats = streaming.optJSONArray(key) ?: continue
            for (index in 0 until formats.length()) {
                val format = formats.optJSONObject(index) ?: continue
                formatCount++
                val direct = format.optString("url")
                if (direct.isNotBlank()) {
                    directCount++
                    if (runCatching { android.net.Uri.parse(direct).getQueryParameter("n").orEmpty() }.getOrDefault("").isNotBlank()) {
                        directNCount++
                    }
                }
                val cipher = format.optString("signatureCipher").ifBlank { format.optString("cipher") }
                if (cipher.isNotBlank()) {
                    cipherCount++
                    val fields = android.net.Uri.parse("https://cipher.invalid/?$cipher")
                    if (!fields.getQueryParameter("s").isNullOrBlank()) obfuscatedSignatureCount++
                    if (!fields.getQueryParameter("sig").isNullOrBlank() || !fields.getQueryParameter("signature").isNullOrBlank()) {
                        plainSignatureCount++
                    }
                }
            }
        }
        return mapOf(
            "formats" to formatCount,
            "direct" to directCount,
            "cipher" to cipherCount,
            "obfuscatedS" to obfuscatedSignatureCount,
            "plainSig" to plainSignatureCount,
            "directN" to directNCount,
        )
    }

    /** Executes only bounded player candidates using real MWEB `s` inputs; it never plays media. */
    private fun inspectMwebSignatureCandidates(
        streaming: JSONObject,
        rawPlayerScriptUrl: String,
        userAgent: String,
        scriptSource: String,
    ) {
        val challenges = listOf("formats", "adaptiveFormats").flatMap { key ->
            val formats = streaming.optJSONArray(key) ?: return@flatMap emptyList()
            (0 until formats.length()).mapNotNull { index ->
                val format = formats.optJSONObject(index) ?: return@mapNotNull null
                val cipher = format.optString("signatureCipher").ifBlank { format.optString("cipher") }
                if (cipher.isBlank()) return@mapNotNull null
                val fields = android.net.Uri.parse("https://cipher.invalid/?$cipher")
                val signature = fields.getQueryParameter("s")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                SignatureChallengeInput(
                    signature = signature,
                    cipher = cipher,
                    itag = format.optInt("itag", -1),
                    signatureLength = signature.length,
                )
            }
        }.distinctBy { it.signature }.take(MAX_SIGNATURE_CHALLENGE_INPUTS)
        if (challenges.isEmpty()) {
            System.out.println("playerVariantSignatureProbe; outcome=no_obfuscated_s")
            return
        }
        val scriptUrl = YoutubePlayerScriptCache.normalizeUrl(rawPlayerScriptUrl)
            ?: throw IOException("The public player script URL is unavailable for signature diagnostics.")
        val script = YoutubePlayerScriptCache { url ->
            readPlayerScriptBounded(url, YoutubePlayerScriptCache.MAX_SCRIPT_BYTES, userAgent)
        }
            .load(scriptUrl)
        System.out.println(
            "playerVariantSignatureScriptMetadata; source=$scriptSource; " +
                "scriptSts=${YoutubePlayerScriptCache.extractSignatureTimestamp(script.source) ?: 0}; " +
                "scriptChars=${script.source.length}",
        )
        reportSignaturePatternContexts(script.source)
        val locator = YoutubePlayerTransformLocator.locateExecutable(
            script.source,
            includeMarkerCandidates = true,
            onDiagnosticStage = { detail ->
                if (detail.startsWith("locatorSignatureLiteral") || detail.startsWith("locatorCandidates")) {
                    System.out.println("playerVariantSignatureLocator; $detail")
                }
            },
        )
        val markerNames = locator.markerCandidateNames.take(MAX_MARKER_URL_CANDIDATES)
        if (markerNames.isNotEmpty()) {
            val signatureRuntime = YoutubePlayerJavaScriptRuntime()
            val markerResults = runCatching {
                runBlocking {
                    signatureRuntime.executeFullPlayerUrlObjectSignatureTransforms(
                        script.source,
                        markerNames,
                        List(challenges.size) { "https://youtube.com/watch?v=yt-dlp-wins" },
                        challenges.map { it.signature },
                    )
                }
            }.getOrElse { failure ->
                System.out.println(
                    "playerVariantSignatureObjectProbe; outcome=execution_failed; " +
                        "failure=${failure.javaClass.simpleName}; markers=${markerNames.size}; inputs=${challenges.size}",
                )
                emptyList()
            }
            markerResults.forEachIndexed { index, result ->
                val input = challenges.getOrNull(index)?.signature.orEmpty()
                val output = result.signature
                val permutation = output != null && output.length == input.length &&
                    output.groupingBy { it }.eachCount() == input.groupingBy { it }.eachCount()
                System.out.println(
                    "playerVariantSignatureObjectCandidate; name=${result.candidateName.orEmpty()}; " +
                        "found=${result.candidateFound}; methods=${result.methodCount}; changed=${result.signatureChanged}; " +
                        "outputLength=${output?.length ?: 0}; permutation=$permutation",
                )
            }
            System.out.println(
                "playerVariantSignatureObjectProbe; outcome=completed; markers=${markerNames.joinToString(",")}; " +
                    "inputs=${challenges.joinToString(",") { "itag${it.itag}:${it.signatureLength}" }}",
            )
            val rangeProbes = runCatching {
                runBlocking {
                    markerResults.mapIndexedNotNull { index, result ->
                        val challenge = challenges.getOrNull(index) ?: return@mapIndexedNotNull null
                        val signature = result.signature ?: return@mapIndexedNotNull null
                        val signedUrl = YoutubePlayerUrlTransformer.applySignatureCipher(challenge.cipher, signature)
                            ?.takeIf { Uri.parse(it).host.orEmpty().endsWith("googlevideo.com") }
                            ?: return@mapIndexedNotNull null
                        val throttled = Uri.parse(signedUrl).getQueryParameter("n").orEmpty()
                        val streamUrl = if (throttled.isBlank()) signedUrl else {
                            val nResult = signatureRuntime.executeFullPlayerUrlObjectNTransforms(
                                script.source,
                                markerNames,
                                listOf(signedUrl),
                            ).firstOrNull()?.url
                            nResult?.let { YoutubePlayerUrlTransformer.acceptUrlNTransform(signedUrl, it) }
                        }
                        val range = streamUrl?.let { boundedRange(it, userAgent) }
                        challenge.itag to range
                    }
                }
            }.getOrElse { failure ->
                System.out.println("playerVariantSignatureRangeProbe; outcome=execution_failed; failure=${failure.javaClass.simpleName}")
                emptyList()
            }
            System.out.println(
                "playerVariantSignatureRangeProbe; results=" +
                    rangeProbes.joinToString(",") { (itag, result) -> "itag$itag:${result?.status ?: "no_url"}:${result?.bytes ?: 0}" },
            )
        } else {
            System.out.println("playerVariantSignatureObjectProbe; outcome=no_marker_candidates")
        }
        val stringCandidates = YoutubePlayerTransformLocator.findStringOperationCandidates(
            script.source,
            MAX_SIGNATURE_STRING_CANDIDATES,
        )
        val candidateNames = (listOfNotNull(locator.functions.signature) +
            locator.markerCandidates.filterNot { it.isAsync }.map { it.name } + stringCandidates)
            .distinct()
            .take(MAX_SIGNATURE_CANDIDATE_FUNCTIONS)
        val calls = candidateNames.flatMap { name -> challenges.map { name to it.signature } }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val outputs = if (calls.isEmpty()) emptyList() else runCatching {
            runBlocking {
                YoutubePlayerJavaScriptRuntime().executeFullPlayerFunctions(
                    script.source,
                    calls.map { (name, input) -> YoutubePlayerJavaScriptRuntime.FunctionCall(name, input) },
                )
            }
        }.getOrElse { failure ->
            System.out.println(
                "playerVariantSignatureProbe; outcome=execution_failed; " +
                    "failure=${failure.javaClass.simpleName}; candidates=${candidateNames.size}; " +
                    "inputs=${challenges.size}; scriptChars=${script.source.length}",
            )
            return
        }
        candidateNames.forEachIndexed { candidateIndex, name ->
            val candidateOutputs = outputs.drop(candidateIndex * challenges.size).take(challenges.size)
            val inputValues = challenges.map { it.signature }
            val usable = candidateOutputs.zip(inputValues).filter { (output, _) -> !output.isNullOrBlank() }
            val changed = usable.count { (output, input) -> output != input }
            val permutations = usable.count { (output, input) ->
                output!!.length == input.length && output.groupingBy { it }.eachCount() == input.groupingBy { it }.eachCount()
            }
            System.out.println(
                "playerVariantSignatureCandidate; name=$name; " +
                    "outputs=${usable.size}; changed=$changed; lengthPreserving=" +
                    "${usable.count { (output, input) -> output!!.length == input.length }}; " +
                    "permutations=$permutations; outputLengths=" +
                    usable.joinToString(",") { (output, _) -> output!!.length.toString() },
            )
        }
        System.out.println(
            "playerVariantSignatureProbe; outcome=completed; callSite=${locator.functions.signature ?: "not_found"}; " +
                "candidateFunctions=${candidateNames.size}; stringFunctions=${stringCandidates.size}; " +
                "markerFunctions=${locator.markerCandidates.count { !it.isAsync }}; " +
                "inputs=${challenges.joinToString(",") { "itag${it.itag}:${it.signatureLength}" }}; " +
                "userAgent=${if (userAgent.contains("iPad")) "iPad" else "other"}; " +
                "scriptSource=$scriptSource; " +
                "scriptChars=${script.source.length}; wallMs=${android.os.SystemClock.elapsedRealtime() - startedAt}",
        )
    }

    private fun reportSignaturePatternContexts(source: String) {
        val patterns = listOf(
            "get_s" to Regex("""\.get\(\s*[\"']s[\"']\s*\)"""),
            "get_sig" to Regex("""\.get\(\s*[\"']sig[\"']\s*\)"""),
            "set_sig" to Regex("""\.set\(\s*[\"']sig[\"']\s*,"""),
            "set_signature" to Regex("""\.set\(\s*[\"']signature[\"']\s*,"""),
            "decode_uri" to Regex("""decodeURIComponent\s*\("""),
            "cipher_key" to Regex("""[\"']signatureCipher[\"']"""),
        )
        patterns.forEach { (name, pattern) ->
            val matches = pattern.findAll(source).take(MAX_SIGNATURE_PATTERN_CONTEXTS).toList()
            val total = pattern.findAll(source).count()
            System.out.println("playerVariantSignaturePattern; name=$name; count=$total")
            matches.take(MAX_SIGNATURE_CONTEXT_SAMPLES).forEachIndexed { index, match ->
                val start = (match.range.first - SIGNATURE_CONTEXT_RADIUS).coerceAtLeast(0)
                val end = (match.range.last + SIGNATURE_CONTEXT_RADIUS + 1).coerceAtMost(source.length)
                val context = source.substring(start, end)
                    .replace(Regex("""\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'"""), "<literal>")
                    .replace(Regex("\\s+"), " ")
                System.out.println("playerVariantSignaturePatternContext; name=$name; index=$index; tokens=$context")
            }
        }
    }

    private fun inspectMwebNChallenge(
        streaming: JSONObject,
        rawPlayerScriptUrl: String,
        userAgent: String,
        probeRange: Boolean,
    ): NChallengeResult {
        var stage = "start"
        val scriptUrl = YoutubePlayerScriptCache.normalizeUrl(rawPlayerScriptUrl)
            ?: return NChallengeResult("player_script_missing", 0, 0, "not_run")
        val executableFormats = listOf("formats", "adaptiveFormats").flatMap { key ->
            val formats = streaming.optJSONArray(key) ?: return@flatMap emptyList()
            (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
                .mapNotNull { format ->
                    val url = format.optString("url")
                    if (url.isBlank()) return@mapNotNull null
                    if (runCatching { android.net.Uri.parse(url).getQueryParameter("n").orEmpty() }.getOrDefault("").isBlank()) {
                        return@mapNotNull null
                    }
                    format to url
                }
        }.take(
            InstrumentationRegistry.getArguments().getString("playerVariantNBatchSize")
                ?.toIntOrNull()?.coerceIn(1, MAX_DIAGNOSTIC_N_BATCH_SIZE)
                ?: MAX_N_CHALLENGE_CANDIDATES,
        )
        if (executableFormats.isEmpty()) return NChallengeResult("n_missing", 0, 0, "not_run")

        val playerScript = YoutubePlayerScriptCache().load(scriptUrl)
        stage = "player_script_loaded"
        val indexedNCallSites = Regex(
            """\([A-Za-z_$][A-Za-z0-9_$]*\([A-Za-z_$][A-Za-z0-9_$]*\),[A-Za-z_$][A-Za-z0-9_$]*=[A-Za-z_$][A-Za-z0-9_$]*\.j\.n\|\|null\)\s*&&\([A-Za-z_$][A-Za-z0-9_$]*=([A-Za-z_$][A-Za-z0-9_$]*)\[(\d{1,3})\]\(""",
        ).findAll(playerScript.source).take(5).map { match ->
            "${match.groupValues[1]}[${match.groupValues[2]}]"
        }.toList()
        val nMarkerCounts = listOf(
            "getN" to Regex("""\.get\(\s*["']n["']\s*\)"""),
            "setN" to Regex("""\.set\(\s*["']n["']"""),
            "memberJn" to Regex("""\.j\.n\b"""),
            "memberN" to Regex("""\.n\b"""),
            "charCodeN" to Regex("""fromCharCode\(110\)"""),
        ).associate { (name, pattern) -> name to pattern.findAll(playerScript.source).take(MAX_JS_MARKER_MATCHES).count() }
        val getNContext = Regex("""\.get\(\s*["']n["']\s*\)""").find(playerScript.source)?.let { match ->
            val start = (match.range.first - MAX_N_CONTEXT_CHARS).coerceAtLeast(0)
            val end = (match.range.last + MAX_N_CONTEXT_CHARS + 1).coerceAtMost(playerScript.source.length)
            sanitizePlayerContext(playerScript.source.substring(start, end))
        }.orEmpty()
        val locatorEvents = mutableListOf<String>()
        var executable = YoutubePlayerTransformLocator.locateExecutable(
            playerScript.source,
            onDiagnosticStage = { event: String ->
                if ((event.startsWith("locatorGetNContext;") ||
                        event.startsWith("locatorNPropertyContext;") ||
                        event.startsWith("locatorNStringContext;") ||
                        event.startsWith("locatorAlrMarker;") ||
                        event.startsWith("locatorFunctionReference;") ||
                        event.startsWith("locatorSetNContext;") ||
                        event.startsWith("locatorMarkerCandidate;") ||
                        event.startsWith("locatorCandidates;")) && locatorEvents.size < MAX_LOCATOR_EVENTS
                ) locatorEvents.add(event.take(MAX_LOCATOR_EVENT_CHARS))
            },
            includeMarkerCandidates = true,
        )
        locatorEvents.forEach { System.out.println("playerVariantLocatorShape; $it") }
        System.out.println("playerVariantNStage; stage=locator_complete")
        System.out.println(
            "playerVariantNCallSite; indexedNCallSites=${indexedNCallSites.size}; " +
                "arrayEntries=${indexedNCallSites.joinToString(",").ifBlank { "none" }}; " +
                "markerCounts=${nMarkerCounts.entries.joinToString(",") { "${it.key}:${it.value}" }}; " +
                "urlFunction=${executable.functions.urlThrottling.orEmpty()}; " +
                "getNContext=${getNContext.ifBlank { "none" }}",
        )
        stage = "locator_complete"
        val runtime = YoutubePlayerJavaScriptRuntime()
        val fullPlayerBundleProbe = InstrumentationRegistry.getArguments().getString("playerVariantFullBundleProbe") == "true"
        val requestedMarker = InstrumentationRegistry.getArguments().getString("playerVariantMarker")
            ?.takeIf { Regex("^[A-Za-z_$][A-Za-z0-9_$]{0,127}$").matches(it) }
        val markerCandidates = executable.markerCandidates
            .filter { requestedMarker == null || it.name == requestedMarker }
            .take(MAX_MARKER_URL_CANDIDATES)
        val markerInspections = ArrayList<UrlObjectProbe>()
        markerCandidates.forEach { marker ->
            if (marker.isAsync) {
                markerInspections.add(UrlObjectProbe(marker.name, "async"))
                return@forEach
            }
            var candidate = marker
            var failure: Throwable? = null
            var result: JSONObject? = null
            val requiredSymbols = LinkedHashSet<String>()
            val targetGraphEvents = ArrayList<String>()
            for (attemptIndex in 0..MAX_MARKER_URL_RECOVERIES) {
                val candidateSource = if (fullPlayerBundleProbe) playerScript.source else candidate.program
                val attempt = runCatching {
                    kotlinx.coroutines.runBlocking {
                        runtime.inspectUrlCandidate(
                            candidateSource,
                            candidate.name,
                            timeoutMillis = if (fullPlayerBundleProbe) 15_000L else 5_000L,
                            inputUrl = executableFormats.first().second,
                        )
                    }
                }
                val output = attempt.getOrNull()
                result = output?.let { runCatching { JSONObject(it) }.getOrNull() }
                failure = attempt.exceptionOrNull()
                if (result?.optBoolean("ok") == true) break
                val unresolved = failure?.let { YoutubePlayerJavaScriptRuntime.unresolvedIdentifier(it) }
                if (unresolved.isNullOrBlank() || !requiredSymbols.add(unresolved) ||
                    requiredSymbols.size > MAX_MARKER_URL_RECOVERIES
                ) break
                val rebuilt = runCatching {
                    YoutubePlayerTransformLocator.locateMarkerCandidate(
                        playerScript.source,
                        marker.name,
                        onDiagnosticStage = { event ->
                            if ((event.startsWith("locatorTargetSymbol;") ||
                                    event.startsWith("locatorDiagnosticIdentifier;")) && targetGraphEvents.size < 4
                            ) {
                                targetGraphEvents.add(event.take(MAX_LOCATOR_EVENT_CHARS))
                            }
                        },
                        diagnosticIdentifiers = requiredSymbols,
                    )
                }
                if (rebuilt.isFailure) {
                    failure = rebuilt.exceptionOrNull()
                    break
                }
                candidate = rebuilt.getOrNull() ?: break
            }
            targetGraphEvents.forEach { event -> System.out.println("playerVariantTargetGraph; $event") }
            val methods = result?.optString("methods").orEmpty().split(',').filter(String::isNotBlank)
            val ownNames = result?.optString("ownNames").orEmpty()
                .replace(Regex("[^A-Za-z0-9_,$-]"), "")
                .take(180)
            val innerType = result?.optString("innerType").orEmpty()
                .takeIf { it in setOf("string", "object", "function", "undefined", "number", "boolean") }
                .orEmpty()
            val trigger = result?.optString("trigger").orEmpty()
                .takeIf { Regex("^[A-Za-z_$][A-Za-z0-9_$]{0,127}$").matches(it) }.orEmpty()
            val error = result?.optString("error").orEmpty().ifBlank { failure?.message.orEmpty() }
                .replace(Regex("[^A-Za-z0-9 _-]"), " ").take(96)
            val jsStackHint = result?.optString("stack").orEmpty()
                .lineSequence()
                .firstOrNull()
                .orEmpty()
                .replace(Regex("[^A-Za-z0-9_.$:-]"), " ")
                .take(96)
            val unresolved = failure?.let { YoutubePlayerJavaScriptRuntime.unresolvedIdentifier(it) }.orEmpty()
            val transformedUrl = result?.optString("url").orEmpty()
            val inputN = runCatching { android.net.Uri.parse(executableFormats.first().second).getQueryParameter("n") }.getOrNull()
            val outputN = result?.optString("n")?.takeIf(String::isNotBlank)
            val returnedUri = runCatching { URI(transformedUrl) }.getOrNull()
            val inputUri = runCatching { URI(executableFormats.first().second) }.getOrNull()
            val outputQueryN = runCatching { android.net.Uri.parse(transformedUrl).getQueryParameter("n") }.getOrNull()
            val playerNChanged = inputN != null && outputN != null && inputN != outputN
            val urlNChanged = inputN != null && outputQueryN != null && inputN != outputQueryN
            val hostPathPreserved = inputUri != null && returnedUri != null &&
                inputUri.scheme.equals("https", ignoreCase = true) &&
                returnedUri.scheme.equals(inputUri.scheme, ignoreCase = true) &&
                returnedUri.host.equals(inputUri.host, ignoreCase = true) &&
                returnedUri.port == inputUri.port && returnedUri.rawPath == inputUri.rawPath &&
                inputUri.rawUserInfo == null && returnedUri.rawUserInfo == null
            val acceptedNTransform = result?.optBoolean("ok") == true &&
                YoutubePlayerUrlTransformer.acceptUrlNTransform(executableFormats.first().second, transformedUrl) != null
            val failureFrames = failure?.stackTrace?.take(4)?.joinToString(",") {
                "${it.className.substringAfterLast('.')}:${it.methodName}:${it.lineNumber}"
            }.orEmpty()
            markerInspections.add(
                UrlObjectProbe(
                    name = marker.name,
                    outcome = if (result?.optBoolean("ok") == true) "ok" else "failed",
                    trigger = trigger,
                    methodCount = methods.size,
                    ownNames = ownNames,
                    innerType = innerType,
                    unresolved = unresolved,
                    error = (error + " js=" + jsStackHint + " stack=" + failureFrames).take(220),
                    recoveredSymbols = requiredSymbols.size,
                    nChanged = acceptedNTransform,
                    playerNChanged = playerNChanged,
                    urlNChanged = urlNChanged,
                    hostPathPreserved = hostPathPreserved,
                ),
            )
        }
        markerInspections.forEach { probe ->
            System.out.println(
                "playerVariantUrlObjectProbe; name=${probe.name}; outcome=${probe.outcome}; trigger=${probe.trigger}; " +
                    "methodCount=${probe.methodCount}; unresolved=${probe.unresolved}; error=${probe.error}; " +
                    "recoveredSymbols=${probe.recoveredSymbols}; source=${if (fullPlayerBundleProbe) "full_bundle" else "isolated"}; " +
                    "ownNames=${probe.ownNames}; innerType=${probe.innerType}; " +
                    "playerNChanged=${probe.playerNChanged}; urlNChanged=${probe.urlNChanged}; " +
                    "hostPathPreserved=${probe.hostPathPreserved}; " +
                    "nChanged=${probe.nChanged}",
            )
        }
        val fallbackNames = markerCandidates.filterNot { it.isAsync }.map { it.name }
        val fallbackStatus = if (fullPlayerBundleProbe && fallbackNames.isNotEmpty() && executableFormats.isNotEmpty()) {
            runProductionUrlObjectFallback(runtime, playerScript.source, fallbackNames, executableFormats.first().second)
        } else "not_run"
        System.out.println(
            "playerVariantUrlObjectRuntimeProbe; candidateCount=${fallbackNames.size}; " +
                "status=$fallbackStatus",
        )
        val objectMutators = markerInspections.count { it.outcome == "ok" && it.nChanged }
        System.out.println(
            "playerVariantUrlObjectProbeSummary; candidates=${markerCandidates.size}; " +
                "async=${markerCandidates.count { it.isAsync }}; nMutators=$objectMutators",
        )
        val function = executable.functions.urlThrottling
        val results = if (function == null) {
            emptyList()
        } else {
            val calls = executableFormats.map { (_, url) -> YoutubePlayerJavaScriptRuntime.FunctionCall(function, url) }
            System.out.println("playerVariantNStage; stage=url_batch_start")
            kotlinx.coroutines.runBlocking { runtime.executeFullPlayerFunctions(playerScript.source, calls) }
                .also {
                    System.out.println("playerVariantNStage; stage=url_batch_complete")
                    stage = "url_batch_complete"
                }
        }
        var batchAccepted = 0
        var markerAccepted = 0
        var recoveryAccepted = 0
        var nOnlyAccepted = 0
        var outputRejected = 0
        var executionFailed = 0
        val rejectedReasons = mutableMapOf<String, Int>()
        val recoveryReasons = mutableMapOf<String, Int>()
        val transformed = mutableListOf<String>()
        if (function != null) executableFormats.zip(results).forEach { (candidate, result) ->
            val accepted = result?.let { YoutubePlayerUrlTransformer.acceptUrlNTransform(candidate.second, it) }
            if (accepted != null) {
                batchAccepted++
                transformed.add(accepted)
            } else if (result != null) {
                outputRejected++
                rejectedReasons.increment(classifyNOutput(candidate.second, result))
                val recovered = runCatching {
                    val value = kotlinx.coroutines.runBlocking {
                        executeUrlTransformWithRecovery(
                            playerScript.source,
                            executable,
                            candidate.second,
                            runtime,
                        ) { expanded -> executable = expanded }
                    }
                    value?.let { YoutubePlayerUrlTransformer.acceptUrlNTransform(candidate.second, it) }
                }.getOrElse {
                    executionFailed++
                    recoveryReasons.increment("recovery_exception")
                    null
                }
                if (recovered != null) {
                    recoveryAccepted++
                    transformed.add(recovered)
                } else {
                    val fallback = runCatching {
                        kotlinx.coroutines.runBlocking { executeNOnlyFallback(candidate.second, executable, runtime) }
                    }.getOrNull()
                    if (fallback != null) {
                        nOnlyAccepted++
                        transformed.add(fallback)
                    }
                }
            } else {
                executionFailed++
                recoveryReasons.increment("batch_function_error")
                val recovered = runCatching {
                    val value = kotlinx.coroutines.runBlocking {
                        executeUrlTransformWithRecovery(
                            playerScript.source,
                            executable,
                            candidate.second,
                            runtime,
                        ) { expanded -> executable = expanded }
                    }
                    value?.let { YoutubePlayerUrlTransformer.acceptUrlNTransform(candidate.second, it) }
                }.getOrElse {
                    executionFailed++
                    recoveryReasons.increment("recovery_exception")
                    null
                }
                if (recovered != null) {
                    recoveryAccepted++
                    transformed.add(recovered)
                } else {
                    val fallback = runCatching {
                        kotlinx.coroutines.runBlocking { executeNOnlyFallback(candidate.second, executable, runtime) }
                    }.getOrNull()
                    if (fallback != null) {
                        nOnlyAccepted++
                        transformed.add(fallback)
                    }
                }
            }
        }
        val markerNames = executable.markerCandidateNames.take(MAX_MARKER_URL_CANDIDATES)
        if (function == null && markerNames.isNotEmpty()) {
            stage = "marker_url_batch_start"
            val markerResults = runCatching {
                kotlinx.coroutines.runBlocking {
                    runtime.executeFullPlayerUrlObjectNTransforms(
                        playerScript.source,
                        markerNames,
                        executableFormats.map { it.second },
                    )
                }
            }.getOrDefault(emptyList())
            executableFormats.zip(markerResults).forEach { (candidate, result) ->
                val accepted = result.url?.let { YoutubePlayerUrlTransformer.acceptUrlNTransform(candidate.second, it) }
                if (accepted != null) {
                    markerAccepted++
                    transformed.add(accepted)
                }
            }
            stage = "marker_url_batch_complete"
        }
        val range = if (probeRange) transformed.firstOrNull()?.let { boundedRange(it, userAgent) } else null
        val outcome = when {
            transformed.isEmpty() -> "transform_rejected"
            range == null -> "range_not_run"
            range.status == HttpURLConnection.HTTP_PARTIAL && range.bytes == MAX_RANGE_BYTES -> "range_ok"
            else -> "range_rejected"
        }
        return NChallengeResult(
            outcome,
            executableFormats.size,
            transformed.size,
            range?.status?.toString() ?: "not_run",
            range?.bytes ?: 0,
            batchAccepted,
            recoveryAccepted,
            nOnlyAccepted,
            outputRejected,
            executionFailed,
            rejectedReasons.entries.joinToString(",") { "${it.key}:${it.value}" }.ifBlank { "none" },
            recoveryReasons.entries.joinToString(",") { "${it.key}:${it.value}" }.ifBlank { "none" },
            executable.functions.urlThrottling != null,
            executable.urlThrottlingProgram?.length ?: 0,
            executable.functions.throttling != null,
            executable.throttlingProgram?.length ?: 0,
            failureType = stage,
            markerAccepted = markerAccepted,
        )
    }

    private fun runProductionUrlObjectFallback(
        runtime: YoutubePlayerJavaScriptRuntime,
        source: String,
        candidates: List<String>,
        inputUrl: String,
    ): String = try {
        val result = kotlinx.coroutines.runBlocking {
            runtime.executeFullPlayerUrlObjectNTransforms(source, candidates, listOf(inputUrl)).firstOrNull()
        }
        if (result == null) "no_result" else {
            val output = result.url
            if (output.isNullOrBlank()) {
                when {
                    !result.candidateFound -> "candidate_unresolved"
                    result.methodCount == 0 -> "no_methods"
                    !result.nChanged -> "n_unchanged"
                    else -> "empty_serialized_url"
                }
            } else if (YoutubePlayerUrlTransformer.acceptUrlNTransform(inputUrl, output) != null) {
                "accepted"
            } else {
                val input = runCatching { URI(inputUrl) }.getOrNull()
                val returned = runCatching { URI(output) }.getOrNull()
                val sameHostPath = input != null && returned != null &&
                    input.scheme.equals("https", true) && returned.scheme.equals(input.scheme, true) &&
                    returned.host.equals(input.host, true) && returned.port == input.port &&
                    returned.rawPath == input.rawPath && input.rawUserInfo == null && returned.rawUserInfo == null
                if (!sameHostPath) "host_path_rejected" else {
                    val inputN = android.net.Uri.parse(inputUrl).getQueryParameter("n")
                    val outputN = android.net.Uri.parse(output).getQueryParameter("n")
                    if (inputN == outputN) "n_unchanged" else "other_rejected"
                }
            }
        }
    } catch (failure: Exception) {
        val detail = generateSequence(failure as Throwable?) { it.cause }
            .take(4)
            .joinToString(" | ") { it.message ?: it.javaClass.simpleName }
            .replace(Regex("[^A-Za-z0-9 _:-]"), " ")
            .take(180)
        "execution_error:$detail"
    }

    private fun classifyNOutput(originalUrl: String, output: String): String {
        if (output.isBlank()) return "empty"
        val original = runCatching { java.net.URI(originalUrl) }.getOrNull() ?: return "source_uri_invalid"
        val transformed = runCatching { java.net.URI(output) }.getOrNull() ?: return "output_uri_invalid"
        if (!original.scheme.equals("https", true) ||
            !original.scheme.equals(transformed.scheme, true) ||
            !original.host.equals(transformed.host, true) || original.port != transformed.port ||
            original.rawPath != transformed.rawPath || original.rawUserInfo != null || transformed.rawUserInfo != null
        ) return "origin_or_path_changed"
        val beforeN = queryValue(original.rawQuery, "n") ?: return "source_n_missing"
        val afterN = queryValue(transformed.rawQuery, "n") ?: return "output_n_missing"
        return if (afterN == beforeN) "n_unchanged" else "accepted"
    }

    private fun queryValue(query: String?, name: String): String? = query?.split('&')
        ?.firstNotNullOfOrNull { part ->
            val key = runCatching { java.net.URLDecoder.decode(part.substringBefore('='), "UTF-8") }.getOrNull()
            if (key == name) runCatching {
                java.net.URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
            }.getOrNull() else null
        }

    private fun sanitizePlayerContext(value: String): String = buildString(value.length) {
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '\'' || char == '"' || char == '`') {
                append("<literal>")
                index++
                while (index < value.length) {
                    if (value[index] == '\\') {
                        index = (index + 2).coerceAtMost(value.length)
                    } else if (value[index++] == char) break
                }
            } else if (char == '/' && value.getOrNull(index + 1) == '*') {
                append("<comment>")
                index += 2
                while (index + 1 < value.length && !(value[index] == '*' && value[index + 1] == '/')) index++
                index = (index + 2).coerceAtMost(value.length)
            } else if (char == '/' && value.getOrNull(index + 1) == '/') {
                append("<comment>")
                index += 2
                while (index < value.length && value[index] !in setOf('\n', '\r')) index++
            } else {
                append(char)
                index++
            }
        }
    }.take(MAX_N_CONTEXT_CHARS * 2)

    private suspend fun executeNOnlyFallback(
        originalUrl: String,
        executable: YoutubePlayerTransformLocator.ExecutableFunctions,
        runtime: YoutubePlayerJavaScriptRuntime,
    ): String? {
        val function = executable.functions.throttling ?: return null
        val source = executable.throttlingProgram?.takeIf(String::isNotBlank) ?: return null
        val n = runCatching { android.net.Uri.parse(originalUrl).getQueryParameter("n") }.getOrNull()
            ?.takeIf(String::isNotBlank) ?: return null
        val transformedN = runtime.executeFunction(source, function, n)
        val updated = YoutubePlayerUrlTransformer.applyN(originalUrl, transformedN) ?: return null
        return updated.takeIf { YoutubePlayerUrlTransformer.acceptUrlNTransform(originalUrl, it) != null }
    }

    private fun MutableMap<String, Int>.increment(key: String) {
        this[key] = getOrDefault(key, 0) + 1
    }

    private suspend fun executeUrlTransformWithRecovery(
        playerScript: String,
        initial: YoutubePlayerTransformLocator.ExecutableFunctions,
        directUrl: String,
        runtime: YoutubePlayerJavaScriptRuntime,
        onExpanded: (YoutubePlayerTransformLocator.ExecutableFunctions) -> Unit,
    ): String? {
        var executable = initial
        val requiredDependencies = executable.requiredDependencies.toMutableSet()
        for (attempt in 0..MAX_URL_RECOVERY_ATTEMPTS) {
            val function = executable.functions.urlThrottling ?: return null
            val source = executable.urlThrottlingProgram?.takeIf(String::isNotBlank) ?: return null
            try {
                return runtime.executeFunction(source, function, directUrl)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val unresolved = YoutubePlayerJavaScriptRuntime.unresolvedIdentifier(failure) ?: return null
                if (!requiredDependencies.add(unresolved) || requiredDependencies.size > MAX_URL_RECOVERY_DEPENDENCIES) return null
                val expanded = YoutubePlayerTransformLocator.locateExecutable(
                    playerScript,
                    requiredDependencies = requiredDependencies,
                )
                if (expanded.urlThrottlingProgram == source) return null
                executable = expanded
                onExpanded(expanded)
            }
        }
        return null
    }

    private fun boundedRange(url: String, userAgent: String): RangeResult? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = REQUEST_TIMEOUT_MS
        connection.readTimeout = REQUEST_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Range", "bytes=0-${MAX_RANGE_BYTES - 1}")
        return try {
            val status = connection.responseCode
            if (status !in 200..299) return RangeResult(status, 0)
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                var count = 0
                while (count < MAX_RANGE_BYTES) {
                    val read = input.read(buffer, 0, minOf(buffer.size, MAX_RANGE_BYTES - count))
                    if (read < 0) break
                    count += read
                }
                count
            }
            RangeResult(status, bytes)
        } finally {
            connection.disconnect()
        }
    }

    private fun safeHttpStatus(error: Throwable): String =
        Regex("HTTP (\\d{3})").find(error.message.orEmpty())?.groupValues?.getOrNull(1) ?: "error"

    private data class PlayerVariant(
        val name: String,
        val version: String,
        val headerId: String,
        val userAgent: String,
        val clientName: String = name,
        val fields: JSONObject = JSONObject(),
    )

    private data class UrlObjectProbe(
        val name: String,
        val outcome: String = "failed",
        val trigger: String = "",
        val methodCount: Int = 0,
        val ownNames: String = "",
        val innerType: String = "",
        val unresolved: String = "",
        val error: String = "",
        val recoveredSymbols: Int = 0,
        val playerNChanged: Boolean = false,
        val urlNChanged: Boolean = false,
        val hostPathPreserved: Boolean = false,
        val nChanged: Boolean = false,
    )

    private data class PublicConfiguration(
        val apiKey: String,
        val signatureTimestamp: Int,
        val playerScriptUrl: String,
        val clientVersion: String,
    )
    private data class MwebWatchPlayerConfig(
        val scriptUrl: String,
        val signatureTimestamp: Int,
        val clientVersion: String,
    )
    private data class SignatureChallengeInput(val signature: String, val cipher: String, val itag: Int, val signatureLength: Int)
    private data class NChallengeResult(
        val outcome: String,
        val candidateCount: Int,
        val transformedCount: Int,
        val httpStatus: String,
        val bytes: Int = 0,
        val batchAccepted: Int = 0,
        val recoveryAccepted: Int = 0,
        val nOnlyAccepted: Int = 0,
        val outputRejected: Int = 0,
        val executionFailed: Int = 0,
        val rejectedReasons: String = "none",
        val recoveryReasons: String = "none",
        val urlTransformFound: Boolean = false,
        val urlProgramBytes: Int = 0,
        val nTransformFound: Boolean = false,
        val nProgramBytes: Int = 0,
        val failureType: String = "none",
        val markerAccepted: Int = 0,
    )
    private data class RangeResult(val status: Int, val bytes: Int)

    companion object {
        private const val DEFAULT_VIDEO_ID = "aqz-KE-bpKQ"
        private const val MWEB_USER_AGENT = "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)"
        private const val IOS_CLIENT_VERSION = "21.26.4"
        private const val IOS_USER_AGENT = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        private const val MAX_VIDEO_IDS = 3
        private const val REQUEST_TIMEOUT_MS = 10_000
        private const val MAX_CONFIG_BYTES = 4 * 1024 * 1024
        private const val MAX_PLAYER_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val MAX_SIGNATURE_CHALLENGE_INPUTS = 2
        private const val MAX_SIGNATURE_STRING_CANDIDATES = 30
        private const val MAX_SIGNATURE_CANDIDATE_FUNCTIONS = 36
        private const val MAX_SIGNATURE_PATTERN_CONTEXTS = 16
        private const val MAX_SIGNATURE_CONTEXT_SAMPLES = 8
        private const val SIGNATURE_CONTEXT_RADIUS = 180
        private const val MAX_N_CHALLENGE_CANDIDATES = 3
        private const val MAX_DIAGNOSTIC_N_BATCH_SIZE = 24
        private const val MAX_MARKER_URL_CANDIDATES = 3
        private const val MAX_MARKER_URL_RECOVERIES = 8
        private const val MAX_URL_RECOVERY_ATTEMPTS = 8
        private const val MAX_URL_RECOVERY_DEPENDENCIES = 8
        private const val MAX_JS_MARKER_MATCHES = 1000
        private const val MAX_N_CONTEXT_CHARS = 112
        private const val MAX_LOCATOR_EVENTS = 20
        private const val MAX_LOCATOR_EVENT_CHARS = 1200
        private const val MAX_RANGE_BYTES = 65_536
        private const val BASE_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    }
}
