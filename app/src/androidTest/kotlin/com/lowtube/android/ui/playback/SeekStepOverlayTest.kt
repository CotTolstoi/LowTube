package com.lowtube.android.ui.playback

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.lowtube.android.R
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SeekStepOverlayTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun step5Seconds() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val seeks5 = mutableStateListOf<Long>()
        compose.setContent {
            LowTubeTheme {
                Box(Modifier.fillMaxSize()) {
                    PlaybackSeekGestureOverlay(
                        onShowControls = {},
                        onSeek = seeks5::add,
                        seekStepSeconds = 5,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription(ctx.getString(R.string.seek_backward_seconds, 5))
            .performTouchInput { doubleClick() }
        compose.onNodeWithContentDescription(ctx.getString(R.string.seek_forward_seconds, 5))
            .performTouchInput { doubleClick() }
        compose.runOnIdle {
            assertEquals(listOf(-5_000L, 5_000L), seeks5.toList())
        }
    }

    @Test
    fun step30Seconds() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val seeks30 = mutableStateListOf<Long>()
        compose.setContent {
            LowTubeTheme {
                Box(Modifier.fillMaxSize()) {
                    PlaybackSeekGestureOverlay(
                        onShowControls = {},
                        onSeek = seeks30::add,
                        seekStepSeconds = 30,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription(ctx.getString(R.string.seek_backward_seconds, 30))
            .performTouchInput { doubleClick() }
        compose.onNodeWithContentDescription(ctx.getString(R.string.seek_forward_seconds, 30))
            .performTouchInput { doubleClick() }
        compose.runOnIdle {
            assertEquals(listOf(-30_000L, 30_000L), seeks30.toList())
        }
    }
}
