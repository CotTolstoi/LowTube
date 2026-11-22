package com.lowtube.android.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.text.CueGroup
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import com.lowtube.android.MainActivity
import com.lowtube.android.model.VideoItem
import com.lowtube.android.data.PlaybackDecoderMode
import com.lowtube.android.playback.PlaybackDecoderDiagnostics
import com.lowtube.android.playback.PlaybackDecoderSelector
import com.lowtube.android.playback.configurePlaybackPreload
import com.lowtube.android.playback.createPlaybackLoadControl
import com.lowtube.android.playback.createPlaybackDataSourceFactory
import com.lowtube.android.playback.youtubeCaptionConfigurations
import com.lowtube.android.playback.ExternalAudioMediaSourceFactory
import com.lowtube.android.playback.EXTERNAL_AUDIO_URI
import com.lowtube.android.playback.EXTERNAL_AUDIO_MIME_TYPE
import com.lowtube.android.playback.EXTERNAL_AUDIO_LABEL
import com.lowtube.android.ui.playback.PlaybackResumePolicy
import com.lowtube.android.ui.playback.PlaybackSeekPolicy
import com.lowtube.android.ui.playback.externalSubtitleConfiguration
import com.lowtube.android.ui.playback.replaceExternalSubtitle
import com.lowtube.android.ui.playback.trackOptions
import com.lowtube.android.ui.playback.updateTrackOverride
import com.lowtube.android.ui.playback.remoteMediaItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Manual network acceptance used only when stream resolver behavior changes. */
@RunWith(AndroidJUnit4::class)
class YoutubeResolverPlaybackAcceptanceTest {
    @Test
    fun qualityChangeRangeDiagnosticForPreviouslyFailingVideo() = runBlocking {
        assumeTrue(
            "Pass -e runQualityRangeDiagnostic true to probe signed CDN URLs without starting playback",
            InstrumentationRegistry.getArguments().getString("runQualityRangeDiagnostic") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "Glbx9ANeFRU",
            title = "What is Science, Technology and Innovation Studies?",
            channel = "School of Social and Political Science",
            duration = "5:52",
            url = "https://www.youtube.com/watch?v=Glbx9ANeFRU",
        )
        val repository = InnerTubeSearchRepository(context)
        val streams = listOf(
            "ANDROID_360" to repository.resolvePlayback(video, preferredVideoHeight = 360),
            "ANDROID_720" to repository.resolvePlayback(video, preferredVideoHeight = 720),
            "WEB_PREFERRED_720" to repository.resolvePlayback(video, preferWebClient = true, preferredVideoHeight = 720),
        )
        for ((requestedClient, stream) in streams) {
            val videoProbe = probeRange(stream.uri, stream.userAgent)
            val videoLength = Uri.parse(stream.uri).getQueryParameter("clen")?.toLongOrNull() ?: 0L
            val estimatedSeekByte = if (stream.durationMs > 0) {
                (videoLength * 28_646L / stream.durationMs).coerceAtLeast(0L)
            } else 0L
            val videoSeekProbe = if (estimatedSeekByte > 0) probeRange(stream.uri, stream.userAgent, estimatedSeekByte) else null
            val videoRangeAfter1MiB = probeRange(stream.uri, stream.userAgent, 1_048_576L, 65_536L)
            val videoRangeAfter1_5MiB = probeRange(stream.uri, stream.userAgent, 1_500_000L, 65_536L)
            val media3VideoProbe = if (stream.videoHeight == 720) {
                probeMedia3Range(stream.uri, stream.userAgent, 0L)
            } else null
            val media3VideoSeekProbe = if (stream.videoHeight == 720 && estimatedSeekByte > 0) {
                probeMedia3Range(stream.uri, stream.userAgent, estimatedSeekByte)
            } else null
            val media3VideoOneMegabyteProbe = if (stream.videoHeight == 720) {
                probeMedia3Range(stream.uri, stream.userAgent, 0L, 1_048_576L)
            } else null
            val audio = stream.companionAudio
            val audioProbe = audio?.let { probeRange(it.uri, it.userAgent) }
            val audioLength = audio?.let { Uri.parse(it.uri).getQueryParameter("clen")?.toLongOrNull() } ?: 0L
            val audioSeekByte = if (audioLength > 0 && stream.durationMs > 0) {
                audioLength * 28_646L / stream.durationMs
            } else 0L
            val audioSeekProbe = audio?.takeIf { audioSeekByte > 0 }
                ?.let { probeRange(it.uri, it.userAgent, audioSeekByte) }
            val media3AudioProbe = audio?.takeIf { stream.videoHeight == 720 }
                ?.let { probeMedia3Range(it.uri, it.userAgent, 0L) }
            val media3AudioSeekProbe = audio?.takeIf { stream.videoHeight == 720 && audioSeekByte > 0 }
                ?.let { probeMedia3Range(it.uri, it.userAgent, audioSeekByte) }
            val media3AudioOneMegabyteProbe = audio?.takeIf { stream.videoHeight == 720 }
                ?.let { probeMedia3Range(it.uri, it.userAgent, 0L, 1_048_576L) }
            val media3AudioSecondChunkProbe = audio?.takeIf { stream.videoHeight >= 720 }
                ?.let { probeMedia3Range(it.uri, it.userAgent, 1_048_576L, 65_536L) }
            val media3AudioLargerOffsetProbe = audio?.takeIf { stream.videoHeight >= 720 }
                ?.let { probeMedia3Range(it.uri, it.userAgent, 1_500_000L, 65_536L) }
            val audioRangeAfter1MiB = audio?.takeIf { stream.videoHeight >= 720 }
                ?.let { probeRange(it.uri, it.userAgent, 1_048_576L, 65_536L) }
            val audioRangeAfter1_5MiB = audio?.takeIf { stream.videoHeight >= 720 }
                ?.let { probeRange(it.uri, it.userAgent, 1_500_000L, 65_536L) }
            fun safeUrlSummary(raw: String): String {
                val uri = Uri.parse(raw)
                val names = runCatching { uri.queryParameterNames.sorted().joinToString(",") }.getOrDefault("")
                return "host=${uri.host};path=${uri.path};queryKeys=$names;hasPot=${uri.getQueryParameter("pot") != null};" +
                    "hasN=${uri.getQueryParameter("n") != null};hasSignature=${uri.getQueryParameter("sig") != null || uri.getQueryParameter("signature") != null}"
            }
            println(
                "qualityRangeDiagnostic; video=${video.id}; requestedClient=$requestedClient;requested=${stream.videoHeight}; " +
                    "itag=${stream.itag}; codec=${stream.videoCodec}; userAgentFamily=${stream.userAgent.substringBefore('/')}; " +
                    "videoLength=$videoLength;videoRange0=${videoProbe.status};videoSeekByte=$estimatedSeekByte;" +
                    "videoSeekMeta=${videoSeekProbe?.shortSummary() ?: "none"};" +
                    "videoRangeAfter1MiB=${videoRangeAfter1MiB.shortSummary()};" +
                    "videoRangeAfter1500000=${videoRangeAfter1_5MiB.shortSummary()};" +
                    "media3VideoRange0=${media3VideoProbe ?: "none"};media3VideoRangeAtSeek=${media3VideoSeekProbe ?: "none"};" +
                    "media3VideoRange1MiB=${media3VideoOneMegabyteProbe ?: "none"};" +
                    "videoUri=${safeUrlSummary(stream.uri)}; " +
                    "audioItag=${audio?.itag ?: 0};audioLength=$audioLength;audioRange0=${audioProbe?.status ?: "none"};" +
                    "audioSeekByte=$audioSeekByte;audioSeekMeta=${audioSeekProbe?.shortSummary() ?: "none"};" +
                    "media3AudioRange0=${media3AudioProbe ?: "none"};media3AudioRangeAtSeek=${media3AudioSeekProbe ?: "none"}; " +
                    "media3AudioRange1MiB=${media3AudioOneMegabyteProbe ?: "none"}; " +
                    "media3AudioRangeSecondChunk=${media3AudioSecondChunkProbe ?: "none"}; " +
                    "media3AudioRangeAt1500000=${media3AudioLargerOffsetProbe ?: "none"}; " +
                    "audioRangeAfter1MiB=${audioRangeAfter1MiB?.shortSummary() ?: "none"};" +
                    "audioRangeAfter1500000=${audioRangeAfter1_5MiB?.shortSummary() ?: "none"};" +
                    "audioUri=${audio?.uri?.let(::safeUrlSummary) ?: "none"}",
            )
        }
        val freshAudio = repository.resolvePlayback(video, preferredVideoHeight = 720).companionAudio
            ?: error("The isolated 720p resolver pass returned no companion audio.")
        val freshOffsetOnly = probeRange(freshAudio.uri, freshAudio.userAgent, 1_048_576L, 65_536L)
        val sequentialAudio = repository.resolvePlayback(video, preferredVideoHeight = 720).companionAudio
            ?: error("The sequential 720p resolver pass returned no companion audio.")
        val sequentialFirstMiB = probeRange(sequentialAudio.uri, sequentialAudio.userAgent, 0L, 1_048_576L)
        val sequentialOffset = probeRange(sequentialAudio.uri, sequentialAudio.userAgent, 1_048_576L, 65_536L)
        println(
            "qualityRangeIsolation; freshOffsetOnly=${freshOffsetOnly.shortSummary()}; " +
                "sequentialFirstMiB=${sequentialFirstMiB.shortSummary()}; " +
                "sequentialOffset=${sequentialOffset.shortSummary()}",
        )
    }

    @Test
    fun selected720pAtSavedPositionPlaysWithout403AndStopsWithinTwoMinutes() = runBlocking {
        assumeTrue(
            "Pass -e runQualitySeekDiagnostic true after YouTube CDN range handling changes",
            InstrumentationRegistry.getArguments().getString("runQualitySeekDiagnostic") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "Glbx9ANeFRU",
            title = "What is Science, Technology and Innovation Studies?",
            channel = "School of Social and Political Science",
            duration = "5:52",
            url = "https://www.youtube.com/watch?v=Glbx9ANeFRU",
        )
        val stream = InnerTubeSearchRepository(context).resolvePlayback(video, preferredVideoHeight = 720)
        assertEquals("The resolver did not retain the requested 720p video", 720, stream.videoHeight)
        val fallbackAudio = requireNotNull(stream.companionAudio) { "The 720p stream returned no compatible audio track." }
        assertEquals("A no-token separate audio URL must use the ranged muxed fallback", 18, fallbackAudio.itag)
        assertEquals("Muxed fallback must be exposed to Media3 as an audio track", "audio/mp4", fallbackAudio.mimeType)
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(ExternalAudioMediaSourceFactory(context, createPlaybackDataSourceFactory(context)))
                .setLoadControl(createPlaybackLoadControl(context))
                .build()
        }
        val failedRequest = java.util.concurrent.atomic.AtomicReference("")
        val loadErrorCount = AtomicInteger(0)
        var failure: PlaybackException? = null
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                loadErrorCount.incrementAndGet()
                val uri = loadEventInfo.dataSpec.uri
                val httpFailure = error as? HttpDataSource.InvalidResponseCodeException
                val httpCode = httpFailure?.responseCode ?: 0
                val failedSpec = httpFailure?.dataSpec ?: loadEventInfo.dataSpec
                val safeMessage = error.message.orEmpty()
                    .replace(Regex("(?i)https?://\\S+"), "<url>")
                    .replace(Regex("(?i)(sig|signature|n|pot)=([^&\\s]+)"), "$1=<redacted>")
                    .replace(Regex("\\s+"), " ")
                    .take(160)
                failedRequest.set(
                    "http=$httpCode;host=${uri.host};path=${uri.path};itag=${uri.getQueryParameter("itag") ?: "none"};" +
                        "rangeStart=${failedSpec.position};rangeLength=${failedSpec.length};" +
                        "track=${mediaLoadData.trackFormat?.sampleMimeType ?: "unknown"};" +
                        "exception=${error.javaClass.simpleName};message=$safeMessage",
                )
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failure = error }
        })
        val startPositionMs = 28_646L
        try {
            val item = remoteMediaItem(stream).buildUpon()
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(45_000).build())
                .build()
            withContext(Dispatchers.Main.immediate) {
                player.setMediaItem(item, startPositionMs)
                player.prepare()
                val ready = withTimeoutOrNull(30_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(50)
                    player.playbackState == Player.STATE_READY
                } == true
                if (ready) {
                    player.play()
                    withTimeoutOrNull(5_000) {
                        while (player.currentPosition < startPositionMs + 2_000L && failure == null) delay(50)
                    }
                    player.pause()
                }
                println(
                    "qualitySeekDiagnostic; video=${video.id};itag=${stream.itag};audioItag=${stream.companionAudio?.itag ?: 0};" +
                        "startMs=$startPositionMs;currentMs=${player.currentPosition};ready=$ready;" +
                        "error=${failure?.errorCodeName ?: "none"};loadErrors=${loadErrorCount.get()};" +
                        "request=${failedRequest.get()};playbackStarted=${player.isPlaying}",
                )
                assertTrue("720p stream did not become ready at the saved position", ready)
                assertNull("720p companion stream failed at the saved position: ${failedRequest.get()}", failure)
                assertTrue(
                    "Playback did not advance two seconds from the saved position",
                    player.currentPosition >= startPositionMs + 2_000L,
                )
                assertTrue("Quality seek diagnostic must stay below 2 minutes", player.currentPosition < 120_000L)
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.pause(); player.release() }
        }
    }

    @Test
    fun youtubeCaptionTracksResolveAndAreSelectableInMedia3() = runBlocking {
        assumeTrue(
            "Pass -e runYouTubeCaptionPlaybackAcceptance true after YouTube subtitle player changes",
            InstrumentationRegistry.getArguments().getString("runYouTubeCaptionPlaybackAcceptance") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "PRU2ShMzQRg",
            title = "YouTube caption acceptance",
            duration = "1:44",
            url = "https://www.youtube.com/watch?v=PRU2ShMzQRg",
        )
        val stream = InnerTubeSearchRepository(context).resolvePlayback(video)
        assertTrue("The public captioned video returned no YouTube caption tracks", stream.youtubeCaptionTracks.isNotEmpty())
        val preferredCaption = stream.youtubeCaptionTracks.firstOrNull { it.languageCode == "en-US" }
            ?: stream.youtubeCaptionTracks.firstOrNull { it.languageCode.startsWith("en", ignoreCase = true) }
            ?: throw AssertionError("The captioned video did not expose an English track")
        assertTrue("Caption URLs were not converted to Media3 WebVTT configurations", youtubeCaptionConfigurations(stream.youtubeCaptionTracks).all {
            it.mimeType == androidx.media3.common.MimeTypes.TEXT_VTT
        })
        var failure: PlaybackException? = null
        val youtubeCaptionCueReceived = AtomicBoolean(false)
        val captionBytesLoaded = AtomicLong(-1L)
        val captionLanguageLoaded = java.util.concurrent.atomic.AtomicReference("")
        val visibleSubtitlePixelsAtCue = AtomicInteger(0)
        var activityScenario: ActivityScenario<MainActivity>? = null
        var playerView: PlayerView? = null
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(createPlaybackDataSourceFactory(context)))
                .setLoadControl(createPlaybackLoadControl(context))
                .build()
                .apply {
                    addAnalyticsListener(object : AnalyticsListener {
                        override fun onLoadCompleted(
                            eventTime: AnalyticsListener.EventTime,
                            loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                            mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                        ) {
                            if (loadEventInfo.dataSpec.uri.path == "/api/timedtext") {
                                captionBytesLoaded.set(loadEventInfo.bytesLoaded)
                                captionLanguageLoaded.set(loadEventInfo.dataSpec.uri.getQueryParameter("lang").orEmpty())
                            }
                        }
                    })
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) { failure = error }
                        override fun onCues(cueGroup: CueGroup) {
                            if (cueGroup.cues.any { !it.text.isNullOrBlank() }) {
                                youtubeCaptionCueReceived.set(true)
                                playerView?.postDelayed({
                                    visibleSubtitlePixelsAtCue.set(renderedBrightSubtitlePixelCount(playerView?.subtitleView))
                                }, 100)
                            }
                        }
                    })
                }
        }
        try {
            activityScenario = ActivityScenario.launch(MainActivity::class.java)
            activityScenario.onActivity { activity ->
                playerView = PlayerView(activity).apply {
                    useController = false
                    this.player = player
                }
                activity.setContentView(playerView)
            }
            val item = remoteMediaItem(stream).buildUpon()
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(30_000).build())
                .build()
            withContext(Dispatchers.Main.immediate) {
                player.setMediaItem(item)
                player.prepare()
                withTimeout(60_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(100)
                }
                assertNull(failure)
                assertTrue("YouTube text tracks were not exposed by Media3", player.currentTracks.groups.any {
                    it.type == C.TRACK_TYPE_TEXT && (0 until it.length).any(it::isTrackSupported)
                })
                val options = trackOptions(player.currentTracks, C.TRACK_TYPE_TEXT, player, "Subtitle")
                assertTrue("The playback UI did not expose YouTube subtitle choices", options.isNotEmpty())
                val selectedOption = options.firstOrNull {
                    it.group.getFormat(it.index).language.equals(preferredCaption.languageCode, ignoreCase = true)
                } ?: throw AssertionError("Media3 did not expose the advertised English subtitle track")
                updateTrackOverride(player, C.TRACK_TYPE_TEXT, selectedOption)
                withTimeout(10_000) {
                    while (player.currentTracks.groups.none { group ->
                            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                        } && failure == null
                    ) delay(50)
                }
                assertNull(failure)
                assertTrue("The selected YouTube subtitle track was not enabled", player.currentTracks.groups.any { group ->
                    group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                })
                val trackDetails = stream.youtubeCaptionTracks.joinToString { track ->
                    "${track.languageCode}/${track.autoGenerated}/poToken=${track.uri.contains("&pot=")}"
                }
                println(
                    "youtubeCaptionTrackSummary; tracks=$trackDetails; selectedLabel=${selectedOption.label}; " +
                        "captionBytesLoaded=${captionBytesLoaded.get()}",
                )
                player.play()
                val cueReceived = withTimeoutOrNull(29_000) {
                    while (!youtubeCaptionCueReceived.get() && failure == null) {
                        assertTrue("Caption acceptance exceeded its 30-second clip", player.currentPosition < 30_000)
                        delay(50)
                    }
                    youtubeCaptionCueReceived.get()
                } == true
                player.pause()
                assertNull(failure)
                println(
                    "youtubeCaptionRuntime; cueReceived=$cueReceived; mediaPositionMs=${player.currentPosition}; " +
                        "captionBytesLoaded=${captionBytesLoaded.get()}; playbackState=${player.playbackState}; textGroups=" +
                        player.currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT } +
                        "; loadedLanguage=${captionLanguageLoaded.get()}; " +
                        "visibleSubtitlePixels=${visibleSubtitlePixelsAtCue.get()}",
                )
                assertTrue(
                    "The YouTube subtitle endpoint did not deliver a text cue; mediaPositionMs=${player.currentPosition}, " +
                        "captionBytesLoaded=${captionBytesLoaded.get()}, playbackState=${player.playbackState}, textGroups=" +
                        player.currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT } +
                        ", loadedLanguage=${captionLanguageLoaded.get()}",
                    cueReceived,
                )
                withTimeout(5_000) {
                    while (visibleSubtitlePixelsAtCue.get() < MIN_VISIBLE_SUBTITLE_PIXELS) delay(50)
                }
                assertTrue("PlayerView did not render YouTube subtitle pixels", visibleSubtitlePixelsAtCue.get() >= MIN_VISIBLE_SUBTITLE_PIXELS)
                assertTrue("Caption acceptance exceeded its 30-second clip", player.currentPosition < 30_000)
                println(
                    "youtubeCaptionAcceptance; tracks=${stream.youtubeCaptionTracks.size}; " +
                        "trackDetails=$trackDetails; " +
                        "selectedLanguage=${selectedOption.group.getFormat(selectedOption.index).language}; " +
                        "mediaPositionMs=${player.currentPosition}",
                )
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.pause(); player.release() }
            activityScenario?.close()
        }
    }

    @Test
    fun resolvedStreamStartsAndAdvancesWithoutReachingTwoMinutes() = runBlocking {
        assumeTrue(
            "Manual playback acceptance is opt-in; pass -e runPlaybackAcceptance true when the player changes",
            InstrumentationRegistry.getArguments().getString("runPlaybackAcceptance") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "aqz-KE-bpKQ",
            title = "Big Buck Bunny",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
        )
        PlaybackDecoderDiagnostics.clear(context)
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()
        val rssStarted = readRssKiB()
        val stream = InnerTubeSearchRepository(context).resolvePlayback(video)
        withContext(Dispatchers.Main.immediate) {
            val requestedMode = InstrumentationRegistry.getArguments().getString("decoderMode")
                ?.let { value -> PlaybackDecoderMode.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } }
                ?: PlaybackDecoderMode.SYSTEM_DEFAULT
            val renderersFactory = DefaultRenderersFactory(context)
                .setMediaCodecSelector(PlaybackDecoderSelector.forMode(requestedMode))
            val player = ExoPlayer.Builder(context, renderersFactory).setLoadControl(createPlaybackLoadControl(context)).build().apply {
                configurePlaybackPreload(this, true)
                addAnalyticsListener(PlaybackDecoderDiagnostics.analyticsListener(context))
            }
            var failure: PlaybackException? = null
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { failure = error }
            })

            try {
                val savedPositionMs = 15_000L
                val startPositionMs = PlaybackResumePolicy.position(false, false) { savedPositionMs }
                val firstItem = MediaItem.Builder()
                    .setMediaId("${video.id}-current")
                    .setUri(stream.uri)
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder().setEndPositionMs(12_000).build(),
                    )
                    .build()
                val nextItem = MediaItem.Builder()
                    .setMediaId("${video.id}-next")
                    .setUri(stream.uri)
                    .build()
                assertEquals(5_000_000L, player.preloadConfiguration.targetPreloadDurationUs)
                player.setMediaItems(listOf(firstItem, nextItem), 0, startPositionMs)
                player.prepare()
                withTimeout(60_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(100)
                }
                assertNull(failure)
                assertTrue("Disabled resume must ignore the saved 15 s position", player.currentPosition < 3_000)
                player.play()
                withTimeout(45_000) {
                    while (player.currentMediaItemIndex < 1 && failure == null) {
                        assertTrue("Playback acceptance must stop before 2 minutes", player.currentPosition < 120_000)
                        delay(100)
                    }
                }
                assertEquals("The preloaded queue item did not become current", 1, player.currentMediaItemIndex)
                withTimeout(15_000) {
                    while (player.currentPosition < 1_000 && failure == null) {
                        assertTrue("Playback acceptance must stop before 2 minutes", player.currentPosition < 120_000)
                        delay(100)
                    }
                }
                player.pause()
                assertNull(failure)
                assertTrue("Expected media time to advance to the next item", player.currentPosition >= 1_000)
                assertTrue("Playback must stop within the first 2 minutes", player.currentPosition < 120_000)
                val decoderSnapshot = PlaybackDecoderDiagnostics.read(
                    context.getSharedPreferences(PlaybackDecoderDiagnostics.PREFERENCES_NAME, Context.MODE_PRIVATE),
                )
                assertTrue("Media3 did not report the initialized video decoder", decoderSnapshot.name.isNotBlank())
                assertTrue("Media3 did not report the input codec/format", decoderSnapshot.inputFormat.isNotBlank())
                if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                    assertEquals(PlaybackDecoderDiagnostics.HARDWARE_STATUS_UNKNOWN, decoderSnapshot.hardwareStatus)
                }
                System.out.println(
                    "requestedVideoDecoderPreference=${requestedMode.name}; " +
                        "preloadAcceptance=enabled; targetPreloadUs=${player.preloadConfiguration.targetPreloadDurationUs}; " +
                        "currentMediaItemIndex=${player.currentMediaItemIndex}; resumePlaybackAcceptance=disabled; " +
                        "actualVideoDecoder=${decoderSnapshot.name}; inputFormat=${decoderSnapshot.inputFormat}; " +
                        "hardwareAccelerationStatus=${decoderSnapshot.hardwareStatus}; " +
                        "savedPositionMs=$savedPositionMs; startPositionMs=$startPositionMs; " +
                        "mediaMs=${player.currentPosition}; cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                        "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; pssKiB=$pssStarted->${Debug.getPss()}; " +
                        "rssKiB=$rssStarted->${readRssKiB()}",
                )
            } finally {
                player.pause()
                player.release()
                PlaybackDecoderDiagnostics.clear(context)
            }
        }
    }

    @Test
    fun separateAudioAnd720pVideoStartWithoutReachingTwoMinutes() = runBlocking {
        assumeTrue(
            "Pass -e runCompanionAudioPlaybackAcceptance true after companion-stream player changes",
            InstrumentationRegistry.getArguments().getString("runCompanionAudioPlaybackAcceptance") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "dQw4w9WgXcQ",
            title = "720p companion audio acceptance",
            duration = "3:33",
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        )
        val stream = InnerTubeSearchRepository(context).resolvePlayback(video, preferredVideoHeight = 720)
        assertEquals("The resolver did not choose 720p", 720, stream.videoHeight)
        val companionAudio = stream.companionAudio
            ?: throw AssertionError("The 720p video-only stream has no companion audio")
        var failure: PlaybackException? = null
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(
                    ExternalAudioMediaSourceFactory(context, createPlaybackDataSourceFactory(context)),
                )
                .setLoadControl(createPlaybackLoadControl(context))
                .build()
                .apply {
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) { failure = error }
                    })
                }
        }
        try {
            val item = remoteMediaItem(stream).buildUpon()
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(15_000).build())
                .build()
            withContext(Dispatchers.Main.immediate) {
                player.setMediaItem(item)
                player.prepare()
                withTimeout(60_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(100)
                }
                assertNull("Media3 failed to prepare the merged 720p streams", failure)
                assertTrue("Media3 did not select a video track", player.currentTracks.groups.any { group ->
                    group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any(group::isTrackSelected)
                })
                assertTrue("Media3 did not select the companion audio track", player.currentTracks.groups.any { group ->
                    group.type == C.TRACK_TYPE_AUDIO && (0 until group.length).any(group::isTrackSelected)
                })
                player.play()
                withTimeout(30_000) {
                    while (player.currentPosition < 5_000 && failure == null) {
                        assertTrue("Playback acceptance must stop before 2 minutes", player.currentPosition < 120_000)
                        delay(100)
                    }
                }
                player.pause()
                assertNull("Media3 failed while playing the merged streams", failure)
                assertTrue("Playback time did not advance", player.currentPosition >= 5_000)
                assertTrue("Playback must stop within the first 2 minutes", player.currentPosition < 120_000)
                System.out.println(
                    "companionAudioPlaybackAcceptance=videoItag=${stream.itag}; videoHeight=${stream.videoHeight}; " +
                        "videoCodec=${stream.videoCodec}; audioItag=${companionAudio.itag}; audioCodec=${companionAudio.codec}; " +
                        "mediaMs=${player.currentPosition}; playbackStarted=true",
                )
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.pause(); player.release() }
        }
    }

    @Test
    fun externalWebVttSubtitleAttachesWhilePreservingPlaybackPosition() = runBlocking {
        assumeTrue(
            "Pass -e runExternalSubtitlePlaybackAcceptance true after external subtitle player changes",
            InstrumentationRegistry.getArguments().getString("runExternalSubtitlePlaybackAcceptance") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "aqz-KE-bpKQ",
            title = "Big Buck Bunny",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
        )
        val stream = InnerTubeSearchRepository(context).resolvePlayback(video)
        val subtitleFile = File(context.cacheDir, "lowtube-external-${System.currentTimeMillis()}.vtt")
        subtitleFile.writeText(
            "WEBVTT\n\n00:00:00.000 --> 00:00:30.000\nLowTube external subtitle acceptance\n",
            Charsets.UTF_8,
        )
        val subtitleUri = FileProvider.getUriForFile(
            context,
            context.packageName + ".fileprovider",
            subtitleFile,
        )
        val subtitle = externalSubtitleConfiguration(context, subtitleUri)
            ?: throw AssertionError("The test WebVTT fixture was not recognized")
        var failure: PlaybackException? = null
        val expectedCueReceived = AtomicBoolean(false)
        val visibleSubtitlePixelsAtCue = AtomicInteger(0)
        var activityScenario: ActivityScenario<MainActivity>? = null
        var playerView: PlayerView? = null
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(context).setLoadControl(createPlaybackLoadControl(context)).build().apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { failure = error }
                    override fun onCues(cueGroup: CueGroup) {
                        if (cueGroup.cues.any { it.text?.toString()?.contains("LowTube external subtitle acceptance") == true }) {
                            expectedCueReceived.set(true)
                            playerView?.postDelayed({
                                visibleSubtitlePixelsAtCue.set(renderedBrightSubtitlePixelCount(playerView?.subtitleView))
                            }, 100)
                        }
                    }
                })
                setMediaItem(
                    MediaItem.Builder()
                        .setMediaId(video.id)
                        .setUri(stream.uri)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder().setEndPositionMs(30_000).build(),
                        )
                        .build(),
                )
                prepare()
            }
        }
        try {
            activityScenario = ActivityScenario.launch(MainActivity::class.java)
            val acceptancePlayer = player
            activityScenario.onActivity { activity ->
                playerView = PlayerView(activity).apply {
                    useController = false
                    this.player = acceptancePlayer
                }
                activity.setContentView(playerView)
            }
            withContext(Dispatchers.Main.immediate) {
                withTimeout(45_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(100)
                }
                assertNull(failure)
                player.play()
                withTimeout(20_000) {
                    while (player.currentPosition < 2_000 && failure == null) delay(50)
                }
                assertNull(failure)
                val beforeAttach = player.currentPosition
                assertTrue("The test player exceeded the two-minute limit", beforeAttach < 120_000)
                assertTrue("External subtitle item could not be applied", replaceExternalSubtitle(player, subtitle))
                withTimeout(45_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(100)
                }
                assertNull(failure)
                assertTrue("External subtitles were not exposed as a text track", player.currentTracks.groups.any {
                    it.type == C.TRACK_TYPE_TEXT && (0 until it.length).any(it::isTrackSupported)
                })
                val subtitleOptions = trackOptions(player.currentTracks, C.TRACK_TYPE_TEXT, player, "Subtitle")
                assertTrue("The playback controls did not expose a supported subtitle choice", subtitleOptions.isNotEmpty())
                updateTrackOverride(player, C.TRACK_TYPE_TEXT, null, disable = true)
                withTimeout(10_000) {
                    while (player.currentTracks.groups.any { group ->
                            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                        }
                    ) delay(50)
                }
                assertTrue("Subtitle Off left a text track selected", player.currentTracks.groups.none { group ->
                    group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                })
                updateTrackOverride(player, C.TRACK_TYPE_TEXT, subtitleOptions.first())
                withTimeout(10_000) {
                    while (player.currentTracks.groups.none { group ->
                            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                        }
                    ) delay(50)
                }
                assertTrue("The selected subtitle track was not enabled", player.currentTracks.groups.any { group ->
                    group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                })
                updateTrackOverride(player, C.TRACK_TYPE_TEXT, null, disable = true)
                withTimeout(10_000) {
                    while (player.currentTracks.groups.any { group ->
                            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                        }
                    ) delay(50)
                }
                assertTrue("Subtitle Off left a text track selected", player.currentTracks.groups.none { group ->
                    group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                })
                updateTrackOverride(player, C.TRACK_TYPE_TEXT, null)
                withTimeout(10_000) {
                    while (player.currentTracks.groups.none { group ->
                            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                        }
                    ) delay(50)
                }
                assertTrue("Subtitle Auto did not restore an available text track", player.currentTracks.groups.any { group ->
                    group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any(group::isTrackSelected)
                })
                assertTrue("Adding subtitles lost the current media position", player.currentPosition >= beforeAttach - 1_000)
                withTimeout(10_000) {
                    while (player.currentPosition < beforeAttach + 1_000 && failure == null) {
                        assertTrue("Subtitle acceptance exceeded two minutes", player.currentPosition < 120_000)
                        delay(50)
                    }
                }
                player.pause()
                assertNull(failure)
                assertTrue("The player did not resume after attaching subtitles", player.currentPosition >= beforeAttach + 1_000)
                val cueReceived = withTimeoutOrNull(5_000) {
                    while (!expectedCueReceived.get()) delay(50)
                    true
                } == true
                assertTrue(
                    "The expected subtitle cue did not reach Media3; current cue count=" + player.currentCues.cues.size,
                    cueReceived,
                )
                withTimeout(5_000) {
                    while (visibleSubtitlePixelsAtCue.get() < MIN_VISIBLE_SUBTITLE_PIXELS) {
                        assertTrue("Subtitle rendering exceeded the two-minute media limit", player.currentPosition < 120_000)
                        delay(50)
                    }
                }
                val visibleSubtitlePixels = visibleSubtitlePixelsAtCue.get()
                assertTrue(
                    "PlayerView SubtitleView did not render visible caption pixels: " + visibleSubtitlePixels +
                        ", size=" + playerView?.subtitleView?.width + "x" + playerView?.subtitleView?.height +
                        ", cues=" + player.currentCues.cues.size + ", received=" + expectedCueReceived.get(),
                    visibleSubtitlePixels >= MIN_VISIBLE_SUBTITLE_PIXELS,
                )
                println(
                    "externalSubtitleViewAcceptance; cueReceived=" + expectedCueReceived.get() +
                        "; visiblePixels=" + visibleSubtitlePixels + "; mediaPositionMs=" + player.currentPosition,
                )
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.pause(); player.release() }
            activityScenario?.close()
            subtitleFile.delete()
        }
    }

    @Test
    fun externalAudioTrackMergesWithVideoAndAdvancesWithinTwoMinutes() = runBlocking {
        assumeTrue(
            "Pass -e runExternalAudioPlaybackAcceptance true after external audio player changes",
            InstrumentationRegistry.getArguments().getString("runExternalAudioPlaybackAcceptance") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "aqz-KE-bpKQ",
            title = "Big Buck Bunny",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
        )
        val stream = InnerTubeSearchRepository(context).resolvePlayback(video)
        val cpuStarted = Process.getElapsedCpuTime()
        val wallStarted = SystemClock.elapsedRealtime()
        val pssStarted = Debug.getPss()
        val rssStarted = readRssKiB()
        val audioFile = File(context.cacheDir, "lowtube-external-${System.currentTimeMillis()}.wav")
        writePcmWave(audioFile, durationSeconds = 30)
        val audioUri = FileProvider.getUriForFile(
            context,
            context.packageName + ".fileprovider",
            audioFile,
        )
        val metadataExtras = Bundle().apply {
            putString(EXTERNAL_AUDIO_URI, audioUri.toString())
            putString(EXTERNAL_AUDIO_MIME_TYPE, "audio/wav")
            putString(EXTERNAL_AUDIO_LABEL, audioFile.name)
        }
        var failure: PlaybackException? = null
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(
                    ExternalAudioMediaSourceFactory(
                        context,
                        createPlaybackDataSourceFactory(context),
                    ),
                )
                .setLoadControl(createPlaybackLoadControl(context))
                .build().apply {
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) { failure = error }
                    })
                    setMediaItem(
                        MediaItem.Builder()
                            .setMediaId(video.id)
                            .setUri(stream.uri)
                            .setMediaMetadata(
                                androidx.media3.common.MediaMetadata.Builder().setExtras(metadataExtras).build(),
                            )
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder().setEndPositionMs(30_000).build(),
                            )
                            .build(),
                    )
                    prepare()
                }
        }
        try {
            withContext(Dispatchers.Main.immediate) {
                withTimeout(60_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(100)
                }
                assertNull(failure)
                assertTrue("Merged source did not expose an audio track", player.currentTracks.groups.any {
                    it.type == C.TRACK_TYPE_AUDIO && (0 until it.length).any(it::isTrackSupported)
                })
                player.play()
                withTimeout(20_000) {
                    while (player.currentPosition < 2_000 && failure == null) {
                        assertTrue("External audio test exceeded two minutes", player.currentPosition < 120_000)
                        delay(50)
                    }
                }
                player.pause()
                assertNull(failure)
                assertTrue("Video media time did not advance", player.currentPosition >= 2_000)
                assertTrue("External audio test exceeded two minutes", player.currentPosition < 120_000)
                println(
                    "externalAudioAcceptance=merged; mediaMs=${player.currentPosition}; " +
                        "cpuMs=${Process.getElapsedCpuTime() - cpuStarted}; " +
                        "wallMs=${SystemClock.elapsedRealtime() - wallStarted}; " +
                        "pssKiB=$pssStarted->${Debug.getPss()}; rssKiB=$rssStarted->${readRssKiB()}",
                )
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.pause(); player.release() }
            audioFile.delete()
        }
    }

    @Test
    fun tenSecondSeekTargetsMoveMediaInsideThirtySecondClip() = runBlocking {
        assumeTrue(
            "Pass -e runSeekGesturePlaybackAcceptance true after playback seek changes",
            InstrumentationRegistry.getArguments().getString("runSeekGesturePlaybackAcceptance") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoItem(
            id = "aqz-KE-bpKQ",
            title = "Big Buck Bunny",
            duration = "9:56",
            url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
        )
        val stream = InnerTubeSearchRepository(context).resolvePlayback(video)
        var failure: PlaybackException? = null
        val player = withContext(Dispatchers.Main.immediate) {
            ExoPlayer.Builder(context).setLoadControl(createPlaybackLoadControl(context)).build().apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { failure = error }
                })
                setMediaItem(
                    MediaItem.Builder()
                        .setMediaId(video.id)
                        .setUri(stream.uri)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder().setEndPositionMs(30_000).build(),
                        )
                        .build(),
                )
                prepare()
            }
        }
        try {
            withContext(Dispatchers.Main.immediate) {
                withTimeout(60_000) {
                    while (player.playbackState != Player.STATE_READY && failure == null) delay(100)
                }
                assertNull(failure)
                assertTrue("The seek fixture must remain clipped to 30 seconds", player.duration in 1L..30_000L)
                player.play()
                withTimeout(20_000) {
                    while (player.currentPosition < 1_000 && failure == null) {
                        assertTrue("Seek acceptance exceeded two minutes", player.currentPosition < 120_000)
                        delay(50)
                    }
                }
                player.pause()
                assertNull(failure)

                val forwardTarget = PlaybackSeekPolicy.target(player.currentPosition, player.duration, 10_000L)
                    ?: throw AssertionError("The forward seek target was rejected")
                player.seekTo(forwardTarget)
                withTimeout(10_000) {
                    while (player.currentPosition < forwardTarget - 1_000L && failure == null) delay(50)
                }
                assertNull(failure)
                assertTrue("Forward seek did not move the media position", player.currentPosition >= forwardTarget - 1_000L)

                val backwardTarget = PlaybackSeekPolicy.target(player.currentPosition, player.duration, -10_000L)
                    ?: throw AssertionError("The backward seek target was rejected")
                player.seekTo(backwardTarget)
                withTimeout(10_000) {
                    while (player.currentPosition > backwardTarget + 1_000L && failure == null) delay(50)
                }
                player.pause()
                assertNull(failure)
                assertTrue("Backward seek did not move the media position", player.currentPosition <= backwardTarget + 1_000L)
                assertTrue("Seek acceptance exceeded two minutes", player.currentPosition < 120_000)
                println(
                    "seekGesturePlaybackAcceptance=ten_seconds; durationMs=${player.duration}; " +
                        "forwardTargetMs=$forwardTarget; backwardTargetMs=$backwardTarget; mediaMs=${player.currentPosition}",
                )
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { player.pause(); player.release() }
        }
    }

    private fun writePcmWave(file: File, durationSeconds: Int) {
        val sampleRate = 8_000
        val channels = 1
        val bitsPerSample = 16
        val dataSize = sampleRate * channels * (bitsPerSample / 8) * durationSeconds
        java.io.DataOutputStream(file.outputStream().buffered()).use { output ->
            fun writeLittleEndian(value: Int) {
                output.writeByte(value and 0xff)
                output.writeByte((value shr 8) and 0xff)
                output.writeByte((value shr 16) and 0xff)
                output.writeByte((value shr 24) and 0xff)
            }
            output.writeBytes("RIFF")
            writeLittleEndian(36 + dataSize)
            output.writeBytes("WAVE")
            output.writeBytes("fmt ")
            writeLittleEndian(16)
            output.writeByte(1); output.writeByte(0)
            output.writeByte(channels); output.writeByte(0)
            writeLittleEndian(sampleRate)
            writeLittleEndian(sampleRate * channels * bitsPerSample / 8)
            output.writeByte(channels * bitsPerSample / 8); output.writeByte(0)
            output.writeByte(bitsPerSample); output.writeByte(0)
            output.writeBytes("data")
            writeLittleEndian(dataSize)
            repeat(dataSize / 2) { output.writeByte(0); output.writeByte(0) }
        }
    }

    private fun readRssKiB(): Long? = runCatching {
        java.io.File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("VmRSS:") }?.trim()?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()
        }
    }.getOrNull()

    private fun renderedBrightSubtitlePixelCount(view: android.view.View?): Int {
        val target = view ?: return 0
        if (target.width <= 0 || target.height <= 0) return 0
        val bitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
        return try {
            target.draw(Canvas(bitmap))
            val pixels = IntArray(target.width * target.height)
            bitmap.getPixels(pixels, 0, target.width, 0, 0, target.width, target.height)
            pixels.count { pixel ->
                Color.alpha(pixel) > 32 &&
                    Color.red(pixel) > 160 &&
                    Color.green(pixel) > 160 &&
                    Color.blue(pixel) > 160
            }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val MIN_VISIBLE_SUBTITLE_PIXELS = 20
    }
}

private data class RangeProbe(
    val status: Int,
    val bytesRead: Int,
    val contentRange: String,
    val contentType: String,
    val contentLength: String,
    val bodySample: String,
) {
    fun shortSummary(): String = "http=$status;read=$bytesRead;contentRange=$contentRange;" +
        "type=$contentType;contentLength=$contentLength;body=$bodySample"
}

private fun probeRange(
    rawUri: String,
    userAgent: String,
    startByte: Long = 0L,
    rangeLength: Long = 65_536L,
): RangeProbe {
    val connection = URL(rawUri).openConnection() as HttpURLConnection
    connection.connectTimeout = 20_000
    connection.readTimeout = 20_000
    connection.setRequestProperty("User-Agent", userAgent)
    connection.setRequestProperty("Range", "bytes=$startByte-${startByte + rangeLength - 1L}")
    connection.setRequestProperty("Accept-Encoding", "identity")
    return try {
        val status = connection.responseCode
        val body = if (status in 200..299) connection.inputStream else connection.errorStream
        val bytes = body?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(512)
            while (output.size() < 1_024) {
                val remaining = 1_024 - output.size()
                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (count <= 0) break
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: ByteArray(0)
        val bodySample = if (status in 200..299) "" else String(bytes, Charsets.UTF_8)
            .replace(Regex("(?i)(https?://)\\S+"), "<url>")
            .replace(Regex("(?i)(sig|signature|n|pot)=([^&\\s]+)"), "$1=<redacted>")
            .replace(Regex("\\s+"), " ")
            .take(512)
        RangeProbe(
            status = status,
            bytesRead = bytes.size,
            contentRange = connection.getHeaderField("Content-Range").orEmpty(),
            contentType = connection.getHeaderField("Content-Type").orEmpty(),
            contentLength = connection.getHeaderField("Content-Length").orEmpty(),
            bodySample = bodySample,
        )
    } finally {
        connection.disconnect()
    }
}

private fun probeMedia3Range(
    rawUri: String,
    userAgent: String,
    startByte: Long,
    rangeLength: Long = 65_536L,
): String {
    val source = DefaultHttpDataSource.Factory().setUserAgent(userAgent).createDataSource()
    return try {
        val length = source.open(
            DataSpec.Builder()
                .setUri(Uri.parse(rawUri))
                .setPosition(startByte)
                .setLength(rangeLength)
                .build(),
        )
        val contentRange = source.responseHeaders["Content-Range"]?.firstOrNull() ?: "none"
        val buffer = ByteArray(256)
        val read = source.read(buffer, 0, buffer.size).coerceAtLeast(0)
        "ok;contentRange=$contentRange;length=$length;read=$read"
    } catch (failure: HttpDataSource.InvalidResponseCodeException) {
        "http_${failure.responseCode}"
    } catch (failure: Exception) {
        "error_${failure.javaClass.simpleName}"
    } finally {
        runCatching { source.close() }
    }
}
