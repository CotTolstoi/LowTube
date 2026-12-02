package com.lowtube.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.playback.MINI_PLAYER_CLOSE_TEST_TAG
import com.lowtube.android.ui.playback.MiniPlayerBar
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class MiniPlayerHostTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val sampleVideo = VideoItem(
        id = "hostVid0001",
        title = "Persistent Host Video",
        channel = "Host Channel",
        url = "https://www.youtube.com/watch?v=hostVid0001",
    )

    @Test
    fun visibleOnNonPlayerRoutes() {
        var route by mutableStateOf<Any>(Main)
        compose.setContent {
            LowTubeTheme {
                val active = sampleVideo.takeIf { route != Player }
                MiniPlayerHost(
                    activeVideo = active,
                    dockAboveMainBottomBar = route == Main,
                    mainBottomBarHeight = if (route == Main) 80.dp else 0.dp,
                    miniPlayerSlot = { video, mod ->
                        MiniPlayerBar(video = video, onOpenPlayer = { route = Player }, modifier = mod)
                    },
                ) {
                    Box(Modifier.fillMaxSize()) { Text("Route:${route::class.simpleName}") }
                }
            }
        }
        listOf<Any>(Main, Channel("https://www.youtube.com/@demo"), Library, Queue, Downloads, Settings, DecoderBenchmark).forEach { target ->
            route = target
            compose.waitForIdle()
            compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertIsDisplayed()
            compose.onNodeWithText(sampleVideo.title).assertIsDisplayed()
        }
    }

    @Test
    fun hiddenOnPlayerAndPip() {
        var isPlayer by mutableStateOf(false)
        var inPip by mutableStateOf(false)
        compose.setContent {
            LowTubeTheme {
                val active = sampleVideo.takeIf { !isPlayer && !inPip }
                MiniPlayerHost(
                    activeVideo = active,
                    dockAboveMainBottomBar = false,
                    mainBottomBarHeight = 0.dp,
                    miniPlayerSlot = { video, mod ->
                        MiniPlayerBar(video = video, onOpenPlayer = {}, modifier = mod)
                    },
                ) {
                    Box(Modifier.fillMaxSize()) { Text("ScreenContent") }
                }
            }
        }
        compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertIsDisplayed()

        isPlayer = true
        compose.waitForIdle()
        compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertDoesNotExist()

        isPlayer = false
        inPip = true
        compose.waitForIdle()
        compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun docksAboveBottomBar() {
        compose.setContent {
            LowTubeTheme {
                Box(Modifier.fillMaxSize().testTag("host-root")) {
                    MiniPlayerHost(
                        activeVideo = sampleVideo,
                        dockAboveMainBottomBar = true,
                        mainBottomBarHeight = 80.dp,
                        miniPlayerSlot = { video, mod ->
                            MiniPlayerBar(video = video, onOpenPlayer = {}, modifier = mod.testTag("mini-bar"))
                        },
                    ) {
                        Box(Modifier.fillMaxSize()) { Text("MainContent") }
                    }
                }
            }
        }
        compose.onNodeWithText("MainContent").assertIsDisplayed()
        compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertIsDisplayed()
        val rootBounds = compose.onNodeWithTag("host-root").getBoundsInRoot()
        val miniBounds = compose.onNodeWithTag("mini-bar").getBoundsInRoot()
        assertTrue(
            "Expected miniPlayer bottom (${miniBounds.bottom}) <= root bottom - 80.dp (${rootBounds.bottom - 80.dp})",
            miniBounds.bottom <= rootBounds.bottom - 79.dp,
        )
    }

    @Test
    fun railModeDocksAtBottom() {
        compose.setContent {
            LowTubeTheme {
                Box(Modifier.fillMaxSize().testTag("host-root")) {
                    MiniPlayerHost(
                        activeVideo = sampleVideo,
                        dockAboveMainBottomBar = false,
                        mainBottomBarHeight = 0.dp,
                        miniPlayerSlot = { video, mod ->
                            MiniPlayerBar(video = video, onOpenPlayer = {}, modifier = mod.testTag("mini-bar"))
                        },
                    ) {
                        Box(Modifier.fillMaxSize().testTag("rail-content")) { Text("RailContent") }
                    }
                }
            }
        }
        compose.onNodeWithText("RailContent").assertIsDisplayed()
        compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertIsDisplayed()
        val contentBounds = compose.onNodeWithTag("rail-content").getBoundsInRoot()
        val miniBounds = compose.onNodeWithTag("mini-bar").getBoundsInRoot()
        assertTrue(
            "Expected content bottom (${contentBounds.bottom}) <= miniPlayer top (${miniBounds.top})",
            contentBounds.bottom <= miniBounds.top + 1.dp,
        )
    }

    @Test
    fun densityChangeUpdatesSlot() {
        var scale by mutableFloatStateOf(1f)
        var measuredDp by mutableStateOf(0.dp)
        compose.setContent {
            LowTubeTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = scale, fontScale = 1f)) {
                    val slot = remember {
                        movableContentOf<VideoItem, Modifier> { video, mod ->
                            val currentDensity = LocalDensity.current
                            MiniPlayerBar(
                                video = video,
                                onOpenPlayer = {},
                                modifier = mod.onSizeChanged {
                                    measuredDp = with(currentDensity) { it.height.toDp() }
                                },
                            )
                        }
                    }
                    MiniPlayerHost(
                        activeVideo = sampleVideo,
                        dockAboveMainBottomBar = false,
                        mainBottomBarHeight = 0.dp,
                        miniPlayerSlot = slot,
                    ) {
                        Box(Modifier.fillMaxSize()) { Text("ScaleContent") }
                    }
                }
            }
        }
        compose.waitForIdle()
        val initialDp = measuredDp
        assertTrue("Expected positive initial height, got $initialDp", initialDp > 0.dp)

        scale = 2f
        compose.waitForIdle()
        val updatedDp = measuredDp
        assertTrue(
            "Expected consistent dp height across density change ($initialDp vs $updatedDp)",
            abs(initialDp.value - updatedDp.value) <= 2f,
        )
    }
}
