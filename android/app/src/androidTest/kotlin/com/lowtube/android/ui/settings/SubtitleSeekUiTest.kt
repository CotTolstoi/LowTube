package com.lowtube.android.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lowtube.android.R
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.e2e.E2eUiHarness
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SubtitleSeekUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun subtitleSeekAndNoEq() {
        val ctx = compose.activity
        var darkChanged: Boolean? = null
        var autoSubs by mutableStateOf(false)
        var subLang by mutableStateOf("auto")
        var seekSec by mutableIntStateOf(10)
        var pauseHistory by mutableStateOf(false)

        E2eUiHarness.SettingsSnapshot.captureAndApply(ctx).use {
            compose.setContent {
                LowTubeTheme {
                    SettingsScreen(
                        onDarkThemeChanged = { darkChanged = it },
                        onLanguageChanged = {},
                        discoveryTopic = "science and technology",
                        discoveryLanguage = "any",
                        onDiscoveryPreferencesChanged = { _, _ -> },
                        playbackPreferences = PlaybackStreamPreferences(),
                        onPlaybackPreferencesChanged = {},
                        libraryImport = LibraryImportViewModel(),
                        autoEnableSubtitles = autoSubs,
                        onAutoEnableSubtitlesChanged = { autoSubs = it },
                        preferredSubtitleLanguage = subLang,
                        onPreferredSubtitleLanguageChanged = { subLang = it },
                        doubleTapSeekSeconds = seekSec,
                        onDoubleTapSeekSecondsChanged = { seekSec = it },
                        pauseWatchHistory = pauseHistory,
                        onPauseWatchHistoryChanged = { pauseHistory = it },
                    )
                }
            }
            compose.waitForIdle()
            E2eUiHarness.assertNoEqualizerUi(compose)

            // dark_theme must remain first toggleable control
            compose.onAllNodes(isToggleable())[0].performScrollTo().performClick()
            compose.runOnIdle { assertEquals(false, darkChanged) }

            // Auto-enable subtitles & pause watch history switches
            compose.onNodeWithText(ctx.getString(R.string.auto_enable_subtitles)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(ctx.getString(R.string.pause_watch_history)).performScrollTo().assertIsDisplayed()

            // Preferred subtitle language menu
            compose.onNodeWithText(ctx.getString(R.string.subtitle_language_auto)).performScrollTo().performClick()
            compose.onNodeWithText("Українська").performClick()
            compose.runOnIdle { assertEquals("uk", subLang) }

            // Double-tap seek step menu (5 / 10 / 15 / 30)
            compose.onNodeWithText(ctx.getString(R.string.duration_seconds_short, 10)).performScrollTo().performClick()
            compose.onNodeWithText(ctx.getString(R.string.duration_seconds_short, 15)).performClick()
            compose.runOnIdle { assertEquals(15, seekSec) }

            // Toggle autoEnableSubtitles and pauseWatchHistory via toggleables after dark_theme
            val toggles = compose.onAllNodes(isToggleable()).fetchSemanticsNodes()
            assertTrue(toggles.size >= 3)
        }
    }
}
