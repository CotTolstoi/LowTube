package com.lowtube.android.e2e

import android.content.Context
import android.content.pm.ActivityInfo
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lowtube.android.MainActivity
import com.lowtube.android.R
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackSessionStore
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.LocalVideoSource
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.playback.AdaptivePlaybackLayout
import com.lowtube.android.ui.playback.MINI_PLAYER_CLOSE_TEST_TAG
import com.lowtube.android.ui.playback.MiniPlayerBar
import com.lowtube.android.ui.playback.PLAYBACK_COMPACT_LAYOUT_TEST_TAG
import com.lowtube.android.ui.playback.PLAYBACK_DETAILS_PANE_TEST_TAG
import com.lowtube.android.ui.playback.PLAYBACK_FULLSCREEN_ENTER_TAG
import com.lowtube.android.ui.playback.PLAYBACK_FULLSCREEN_EXIT_TAG
import com.lowtube.android.ui.playback.PLAYBACK_START_OVER_TEST_TAG
import com.lowtube.android.ui.playback.PLAYBACK_VIDEO_PANE_TEST_TAG
import com.lowtube.android.ui.playback.PlaybackPictureInPicturePolicy
import com.lowtube.android.ui.playback.PlaybackPipAspectRatio
import com.lowtube.android.ui.playback.PlaybackScreen
import com.lowtube.android.ui.playback.PlaybackSeekGestureOverlay
import com.lowtube.android.ui.playback.loadShortsContinuation
import com.lowtube.android.ui.theme.LowTubeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Opaque-box Compose UI & Instrumentation E2E suite for Player, Watch UX,
 * MiniPlayer, Shorts, and PiP. Every media check is strictly bounded <= 60 s
 * and NEVER reaches EOF.
 */
@RunWith(AndroidJUnit4::class)
class E2ePlaybackUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private suspend fun withWebmEnv(
        ctx: Context,
        block: suspend (E2eUiHarness.StagedMedia, LocalLibraryRepository, MediaController) -> Unit,
    ) {
        val settings = E2eUiHarness.SettingsSnapshot.captureAndApply(ctx)
        val session = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        val webm = E2eUiHarness.stageAssetFixture(ctx)
        val libEnv = E2eUiHarness.openLibrary(ctx)
        try {
            E2eUiHarness.withPlaybackController(ctx) { controller ->
                try {
                    block(webm, libEnv.repository, controller)
                } finally {
                    withContext(Dispatchers.Main.immediate + NonCancellable) {
                        runCatching { controller.playbackParameters = PlaybackParameters.DEFAULT }
                    }
                }
            }
        } finally {
            libEnv.close()
            webm.close()
            session.close()
            settings.close()
        }
    }

    @Test
    fun t1_f12_localWebmBounded() = runBlocking {
        val ctx = compose.activity
        val ready = AtomicBoolean(false)
        withWebmEnv(ctx) { webm, lib, controller ->
            val video = sampleVideo("e2e-webm-001", "Local WebM Playback")
            compose.setContent {
                LowTubeTheme {
                    PlaybackScreen(
                        video = video,
                        playbackRequestId = 901_001L,
                        isFollowing = false,
                        onToggleFollow = { false },
                        localAudioTrack = null,
                        localVideoSource = LocalVideoSource(webm.contentUri.toString(), webm.mimeType),
                        library = lib,
                        playbackPreferences = PlaybackStreamPreferences(),
                        playbackSpeed = 1f,
                        resumePlayback = false,
                        preloadNext = false,
                        onPlaybackSpeedChanged = {},
                        autoNext = false,
                        hasQueuedItems = false,
                        queueHeadRowId = null,
                        onResolveNextQueueEntry = { null },
                        onIsQueueHead = { false },
                        onPreloadedQueueEntryStarted = {},
                        onPlaybackReady = { ready.set(true) },
                        onAdvanceQueue = {},
                        onPreviousVideo = {},
                        onBack = {},
                    )
                }
            }
            compose.waitUntil(15_000L) { ready.get() }
            val stoppedAt = E2eUiHarness.assertBoundedPlaybackAdvances(
                controller = controller,
                minAdvanceMs = 400L,
                maxPositionMs = 4_000L,
            )
            assertTrue(stoppedAt in 400L until 4_000L)
            E2eUiHarness.assertNoEqualizerUi(compose)
        }
    }

    @Test
    fun t1_f12_localAudioBounded() = runBlocking {
        val ctx = compose.activity
        val ready = AtomicBoolean(false)
        val settings = E2eUiHarness.SettingsSnapshot.captureAndApply(ctx)
        val session = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        val wav = E2eUiHarness.stageWaveFixture(ctx, durationSeconds = 20)
        val libEnv = E2eUiHarness.openLibrary(ctx)
        try {
            E2eUiHarness.withPlaybackController(ctx) { controller ->
                val track = LocalAudioTrack(wav.contentUri.toString(), "Bounded WAV Track", wav.mimeType, 1L)
                val video = sampleVideo("e2e-audio-01", "Bounded WAV Track", kind = "local-audio")
                compose.setContent {
                    LowTubeTheme {
                        PlaybackScreen(
                            video = video,
                            playbackRequestId = 901_002L,
                            isFollowing = false,
                            onToggleFollow = { false },
                            localAudioTrack = track,
                            localVideoSource = null,
                            library = libEnv.repository,
                            playbackPreferences = PlaybackStreamPreferences(audioOnly = true),
                            playbackSpeed = 1f,
                            resumePlayback = false,
                            preloadNext = false,
                            onPlaybackSpeedChanged = {},
                            autoNext = false,
                            hasQueuedItems = false,
                            queueHeadRowId = null,
                            onResolveNextQueueEntry = { null },
                            onIsQueueHead = { false },
                            onPreloadedQueueEntryStarted = {},
                            onPlaybackReady = { ready.set(true) },
                            onAdvanceQueue = {},
                            onPreviousVideo = {},
                            onBack = {},
                        )
                    }
                }
                compose.waitUntil(15_000L) { ready.get() }
                val stoppedAt = E2eUiHarness.assertBoundedPlaybackAdvances(
                    controller = controller,
                    minAdvanceMs = 500L,
                    maxPositionMs = 6_000L,
                )
                assertTrue(stoppedAt in 500L until 6_000L)
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.audio_only_playback))
                E2eUiHarness.assertNoEqualizerUi(compose)
            }
        } finally {
            libEnv.close()
            wav.close()
            session.close()
            settings.close()
        }
    }

    @Test
    fun t1_f13_watchActions() = runBlocking {
        val ctx = compose.activity
        val ready = AtomicBoolean(false)
        var speed by mutableFloatStateOf(1f)
        var nextClicked = false
        var followToggled = false
        val settings = E2eUiHarness.SettingsSnapshot.captureAndApply(ctx)
        val session = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        val wav = E2eUiHarness.stageWaveFixture(ctx, durationSeconds = 40)
        val libEnv = E2eUiHarness.openLibrary(ctx)
        try {
            E2eUiHarness.withPlaybackController(ctx) { controller ->
                try {
                    val video = sampleVideo(
                        id = "e2e-watch-01",
                        title = "Watch Controls Fixture",
                        description = "0:00 Intro\n0:10 Middle\n0:25 Wrap",
                    )
                    compose.setContent {
                        LowTubeTheme {
                            PlaybackScreen(
                                video = video,
                                playbackRequestId = 901_003L,
                                isFollowing = false,
                                onToggleFollow = {
                                    followToggled = true
                                    true
                                },
                                localAudioTrack = null,
                                localVideoSource = LocalVideoSource(wav.contentUri.toString(), wav.mimeType),
                                library = libEnv.repository,
                                playbackPreferences = PlaybackStreamPreferences(),
                                playbackSpeed = speed,
                                resumePlayback = false,
                                preloadNext = false,
                                onPlaybackSpeedChanged = { speed = it },
                                autoNext = false,
                                hasQueuedItems = true,
                                queueHeadRowId = null,
                                onResolveNextQueueEntry = { null },
                                onIsQueueHead = { false },
                                onPreloadedQueueEntryStarted = {},
                                onPlaybackReady = { ready.set(true) },
                                onAdvanceQueue = { nextClicked = true },
                                onPreviousVideo = {},
                                onBack = {},
                            )
                        }
                    }
                    compose.waitUntil(15_000L) { ready.get() }
                    E2eUiHarness.assertBoundedPlaybackAdvances(
                        controller = controller,
                        minAdvanceMs = 350L,
                        maxPositionMs = 4_000L,
                    )

                    // Start over resets position to 0 while paused
                    compose.onNodeWithTag(PLAYBACK_START_OVER_TEST_TAG).performScrollTo().performClick()
                    withTimeout(5_000L) {
                        while (withContext(Dispatchers.Main.immediate) { controller.currentPosition > 150L }) {
                            delay(50)
                        }
                    }

                    // Chapters, Follow, Next in queue, Speed 1.5x, NO EQ
                    compose.onNodeWithText(ctx.getString(R.string.video_chapters)).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("0:10  Middle").performScrollTo().performClick()
                    compose.waitForIdle()
                    val (chapterPos, chapterState) = withContext(Dispatchers.Main.immediate) {
                        controller.currentPosition to controller.playbackState
                    }
                    assertTrue(
                        "Seeking to chapter 0:10 must land in [9_500, 35_000) (pos=$chapterPos)",
                        chapterPos in 9_500L until 35_000L,
                    )
                    assertTrue("Chapter seek must not reach STATE_ENDED", chapterState != Player.STATE_ENDED)

                    compose.onNodeWithText(ctx.getString(R.string.follow)).performScrollTo().performClick()
                    assertTrue(followToggled)
                    compose.onNodeWithText(ctx.getString(R.string.followed)).assertExists()

                    compose.onNodeWithText(ctx.getString(R.string.next_in_queue)).performScrollTo().performClick()
                    assertTrue(nextClicked)

                    compose.onNodeWithText("1×").performScrollTo().performClick()
                    compose.onNodeWithText("1.5×").performClick()
                    compose.waitForIdle()
                    assertEquals(1.5f, speed)
                    assertEquals(1.5f, withContext(Dispatchers.Main.immediate) { controller.playbackParameters.speed })
                    E2eUiHarness.assertNoEqualizerUi(compose)
                } finally {
                    withContext(Dispatchers.Main.immediate + NonCancellable) {
                        runCatching { controller.playbackParameters = PlaybackParameters.DEFAULT }
                    }
                }
            }
        } finally {
            libEnv.close()
            wav.close()
            session.close()
            settings.close()
        }
    }

    @Test
    fun t1_f14_miniPlayerAndE09() = runBlocking {
        val ctx = compose.activity
        var opened = false
        var dismissed = false
        val session = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        val wav = E2eUiHarness.stageWaveFixture(ctx, durationSeconds = 20)
        try {
            val video = sampleVideo("e2e-mini-001", "MiniPlayer Bounded Audio")
            E2eUiHarness.withPlaybackController(ctx) { controller ->
                val item = MediaItem.Builder()
                    .setMediaId(video.id)
                    .setUri(wav.contentUri)
                    .setMimeType(wav.mimeType)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(video.title).build())
                    .build()
                withContext(Dispatchers.Main.immediate) {
                    controller.setMediaItem(item)
                    controller.prepare()
                    controller.play()
                }
                val advanced = E2eUiHarness.assertBoundedPlaybackAdvances(
                    controller = controller,
                    minAdvanceMs = 400L,
                    maxPositionMs = 6_000L,
                )
                assertTrue(advanced >= 400L)

                compose.setContent {
                    LowTubeTheme {
                        MiniPlayerBar(
                            video = video,
                            onOpenPlayer = { opened = true },
                            onDismissPlayer = { dismissed = true },
                            sharedController = controller,
                        )
                    }
                }
                withContext(Dispatchers.Main.immediate) { controller.play() }
                val pauseLabel = ctx.getString(R.string.mini_player_pause)
                val playLabel = ctx.getString(R.string.mini_player_play)
                compose.waitUntil(10_000L) {
                    compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(pauseLabel))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription(pauseLabel).performClick()
                withTimeout(5_000L) {
                    while (withContext(Dispatchers.Main.immediate) { controller.isPlaying }) delay(50)
                }
                compose.waitUntil(10_000L) {
                    compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(playLabel))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription(playLabel).performClick()
                E2eUiHarness.assertBoundedPlaybackAdvances(
                    controller = controller,
                    minAdvanceMs = 200L,
                    maxPositionMs = 6_000L,
                )
                compose.onNodeWithText(video.channel).assertExists()
                compose.onNodeWithText(video.title).performClick()
                assertTrue(opened)
                compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).performClick()
                assertTrue(dismissed)
            }
        } finally {
            wav.close()
            session.close()
        }
    }

    @Test
    fun t2_f14_sessionStoreRestore() {
        val ctx = compose.activity
        val session = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        val webm = E2eUiHarness.stageAssetFixture(ctx)
        try {
            val store = PlaybackSessionStore(ctx)
            val video = sampleVideo("e2esess0001", "Restored Video Session", kind = "video")
            val source = LocalVideoSource(webm.contentUri.toString(), webm.mimeType)
            store.save(video, null, null, source)

            val loaded = store.load()
            assertNotNull(loaded)
            assertEquals(video.id, loaded!!.video.id)
            assertEquals(source.uri, loaded.localVideoSource?.uri)

            store.clear()
            assertNull(store.load())
        } finally {
            webm.close()
            session.close()
        }
    }

    @Test
    fun t1_f15_shortsSwipeAndCont() = runBlocking {
        val ctx = compose.activity
        val ready = AtomicBoolean(false)
        var navDelta = 0
        withWebmEnv(ctx) { webm, lib, controller ->
            val shortVideo = sampleVideo("e2e-short-01", "Bounded Short Clip", kind = "shorts")
            compose.setContent {
                LowTubeTheme {
                    PlaybackScreen(
                        video = shortVideo,
                        playbackRequestId = 901_005L,
                        isFollowing = false,
                        onToggleFollow = { true },
                        localAudioTrack = null,
                        localVideoSource = LocalVideoSource(webm.contentUri.toString(), webm.mimeType),
                        library = lib,
                        playbackPreferences = PlaybackStreamPreferences(),
                        playbackSpeed = 1f,
                        resumePlayback = false,
                        preloadNext = false,
                        onPlaybackSpeedChanged = {},
                        autoNext = false,
                        hasQueuedItems = false,
                        queueHeadRowId = null,
                        onResolveNextQueueEntry = { null },
                        onIsQueueHead = { false },
                        onPreloadedQueueEntryStarted = {},
                        onPlaybackReady = { ready.set(true) },
                        onAdvanceQueue = {},
                        onPreviousVideo = {},
                        onBack = {},
                        canNavigateShortsBack = false,
                        canNavigateShortsForward = true,
                        onNavigateShorts = { navDelta = it },
                    )
                }
            }
            compose.waitUntil(15_000L) { ready.get() }
            E2eUiHarness.assertBoundedPlaybackAdvances(
                controller = controller,
                minAdvanceMs = 300L,
                maxPositionMs = 4_000L,
            )

            compose.onNodeWithText(ctx.getString(R.string.shorts_save)).assertExists().performClick()
            compose.waitUntil(5_000L) {
                lib.playlists().any { pl -> lib.videos(pl.id).any { it.id == shortVideo.id } }
            }
            compose.onNodeWithText(ctx.getString(R.string.share_link)).assertExists()
            compose.onNodeWithText(ctx.getString(R.string.follow)).assertExists()

            compose.onRoot().performTouchInput { swipeUp() }
            compose.runOnIdle { assertEquals(1, navDelta) }
        }

        val continuation = loadShortsContinuation(
            currentItems = listOf(sampleVideo("s1", kind = "shorts")),
            initialContinuation = "next-shorts",
        ) { token ->
            assertEquals("next-shorts", token)
            SearchPage(listOf(sampleVideo("s2", kind = "shorts")), null)
        }
        assertEquals(listOf("s1", "s2"), continuation.items.map { it.id })
    }

    @Test
    fun t1_f16_pipEligibility() = runBlocking {
        val ctx = compose.activity
        var lastEligible by mutableStateOf<Pair<Boolean, Boolean>?>(null)
        val ready = AtomicBoolean(false)
        assertEquals(PlaybackPipAspectRatio(16, 9), PlaybackPictureInPicturePolicy.aspectRatio(false))
        assertEquals(PlaybackPipAspectRatio(9, 16), PlaybackPictureInPicturePolicy.aspectRatio(true))

        withWebmEnv(ctx) { webm, lib, controller ->
            val video = sampleVideo("e2e-pip-0001", "PiP Eligible WebM")
            compose.setContent {
                LowTubeTheme {
                    PlaybackScreen(
                        video = video,
                        playbackRequestId = 901_006L,
                        isFollowing = false,
                        onToggleFollow = { false },
                        localAudioTrack = null,
                        localVideoSource = LocalVideoSource(webm.contentUri.toString(), webm.mimeType),
                        library = lib,
                        playbackPreferences = PlaybackStreamPreferences(),
                        playbackSpeed = 1f,
                        resumePlayback = false,
                        preloadNext = false,
                        onPlaybackSpeedChanged = {},
                        autoNext = false,
                        hasQueuedItems = false,
                        queueHeadRowId = null,
                        onResolveNextQueueEntry = { null },
                        onIsQueueHead = { false },
                        onPreloadedQueueEntryStarted = {},
                        onPlaybackReady = { ready.set(true) },
                        onAdvanceQueue = {},
                        onPreviousVideo = {},
                        onBack = {},
                        onPictureInPictureEligibilityChanged = { eligible, isShorts ->
                            lastEligible = eligible to isShorts
                        },
                    )
                }
            }
            compose.waitUntil(15_000L) { ready.get() && lastEligible?.first == true }
            val pos = withContext(Dispatchers.Main.immediate) {
                controller.pause()
                assertTrue(controller.playbackState != Player.STATE_ENDED)
                controller.currentPosition
            }
            assertEquals(true to false, lastEligible)
            assertTrue("Position must stay bounded (pos=$pos)", pos < 4_000L)
        }
        assertFalse(
            PlaybackPictureInPicturePolicy.isEligible(
                isPlaying = true,
                playbackState = Player.STATE_READY,
                hasCurrentItem = true,
                hasLocalAudioTrack = true,
                audioOnly = false,
            ),
        )
    }

    @Test
    fun t4_s09_adaptiveLayout() {
        compose.setContent {
            LowTubeTheme {
                AdaptivePlaybackLayout(
                    hasVideoPane = true,
                    videoPane = { androidx.compose.material3.Text("Video Pane") },
                    detailsPane = { androidx.compose.material3.Text("Details Pane") },
                )
            }
        }
        compose.onNodeWithTag(PLAYBACK_VIDEO_PANE_TEST_TAG).assertExists()
        compose.onNodeWithTag(PLAYBACK_DETAILS_PANE_TEST_TAG).assertExists()
        val compact = compose.onAllNodes(androidx.compose.ui.test.hasTestTag(PLAYBACK_COMPACT_LAYOUT_TEST_TAG))
            .fetchSemanticsNodes()
        assertTrue(compact.size <= 1)
        E2eUiHarness.assertNoEqualizerUi(compose)
    }
}

/**
 * Hosts landscape fullscreen orientation transitions on MainActivity (which declares
 * configChanges for orientation|screenSize) so rotation does not destroy the Activity.
 */
@RunWith(AndroidJUnit4::class)
class E2eFullscreenUiTest {
    private var settingsSnapshot: E2eUiHarness.SettingsSnapshot? = null
    private var sessionSnapshot: E2eUiHarness.PlaybackSessionSnapshot? = null

    private val prepRule = object : TestWatcher() {
        override fun starting(description: Description) {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            settingsSnapshot = E2eUiHarness.SettingsSnapshot.captureAndApply(ctx) {
                putBoolean("first_run_complete", false)
            }
            sessionSnapshot = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        }

        override fun finished(description: Description) {
            runCatching { sessionSnapshot?.close() }
            runCatching { settingsSnapshot?.close() }
            sessionSnapshot = null
            settingsSnapshot = null
        }
    }

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(prepRule).around(compose)

    @Test
    fun t1_f13_seekAndFullscreen() = runBlocking {
        val ctx = compose.activity
        val originalOrientation = ctx.requestedOrientation
        val seeks = mutableStateListOf<Long>()
        var showPlayer by mutableStateOf(false)
        val ready = AtomicBoolean(false)
        val webm = E2eUiHarness.stageAssetFixture(ctx)
        val libEnv = E2eUiHarness.openLibrary(ctx)
        val video = sampleVideo("e2e-full-001", "Fullscreen Test Video")
        try {
            ctx.runOnUiThread {
                ctx.setContentView(
                    ComposeView(ctx).apply {
                        setContent {
                            LowTubeTheme {
                                if (!showPlayer) {
                                    Box(Modifier.fillMaxSize()) {
                                        PlaybackSeekGestureOverlay(onShowControls = {}, onSeek = seeks::add)
                                    }
                                } else {
                                    PlaybackScreen(
                                        video = video,
                                        playbackRequestId = 901_004L,
                                        isFollowing = false,
                                        onToggleFollow = { false },
                                        localAudioTrack = null,
                                        localVideoSource = LocalVideoSource(webm.contentUri.toString(), webm.mimeType),
                                        library = libEnv.repository,
                                        playbackPreferences = PlaybackStreamPreferences(),
                                        playbackSpeed = 1f,
                                        resumePlayback = false,
                                        preloadNext = false,
                                        onPlaybackSpeedChanged = {},
                                        autoNext = false,
                                        hasQueuedItems = false,
                                        queueHeadRowId = null,
                                        onResolveNextQueueEntry = { null },
                                        onIsQueueHead = { false },
                                        onPreloadedQueueEntryStarted = {},
                                        onPlaybackReady = { ready.set(true) },
                                        onAdvanceQueue = {},
                                        onPreviousVideo = {},
                                        onBack = {},
                                    )
                                }
                            }
                        }
                    },
                )
            }
            compose.onNodeWithContentDescription(ctx.getString(R.string.seek_backward_10_seconds))
                .performTouchInput { doubleClick() }
            compose.onNodeWithContentDescription(ctx.getString(R.string.seek_forward_10_seconds))
                .performTouchInput { doubleClick() }
            compose.runOnIdle { assertEquals(listOf(-10_000L, 10_000L), seeks.toList()) }

            E2eUiHarness.withPlaybackController(ctx) { controller ->
                showPlayer = true
                compose.waitUntil(15_000L) { ready.get() }
                withContext(Dispatchers.Main.immediate) { controller.pause() }
                compose.onNodeWithTag(PLAYBACK_FULLSCREEN_ENTER_TAG).performClick()
                compose.waitUntil(5_000L) {
                    ctx.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                compose.onNodeWithTag(PLAYBACK_FULLSCREEN_EXIT_TAG).assertExists().performClick()
                compose.waitUntil(5_000L) {
                    ctx.requestedOrientation == originalOrientation
                }
                compose.onNodeWithTag(PLAYBACK_FULLSCREEN_ENTER_TAG).assertExists()
                val pos = withContext(Dispatchers.Main.immediate) {
                    assertEquals(video.id, controller.currentMediaItem?.mediaId)
                    assertTrue(controller.playbackState != Player.STATE_ENDED)
                    controller.currentPosition
                }
                assertTrue("Position must stay bounded (pos=$pos)", pos < 4_000L)
            }
        } finally {
            ctx.runOnUiThread {
                ctx.requestedOrientation = originalOrientation
                ctx.setContentView(FrameLayout(ctx))
            }
            libEnv.close()
            webm.close()
        }
    }
}

private fun sampleVideo(
    id: String = "e2e-webm-001",
    title: String = "Bounded WebM Fixture",
    kind: String = "video",
    description: String = "",
) = VideoItem(
    id = id,
    title = title,
    channel = "E2E Playback Channel",
    channelId = "UC1234567890123456789012",
    duration = "0:05",
    kind = kind,
    url = "https://www.youtube.com/watch?v=$id",
    description = description,
)
