package com.lowtube.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPrefsTest {
    private val defaults = SettingsTransferRepository.Snapshot(
        language = "en",
        darkTheme = true,
        discoveryTopic = "science and technology",
        discoveryLanguage = "any",
        maxHeight = 720,
        h264Only = true,
        fps30Only = true,
        audioOnly = false,
    )

    @Test
    fun subtitlePreferencesResolveLanguageFallbacks() {
        val autoPrefs = PlaybackSubtitlePreferences.fromStoredValues(autoEnable = true, preferredLanguage = "unknown")
        assertTrue(autoPrefs.autoEnable)
        assertEquals("auto", autoPrefs.preferredLanguage)
        assertEquals(listOf("uk", "en"), autoPrefs.resolvedPreferredLanguages(appLanguage = "uk", systemLanguage = "uk"))

        val explicitPrefs = PlaybackSubtitlePreferences.fromStoredValues(autoEnable = false, preferredLanguage = "de")
        assertFalse(explicitPrefs.autoEnable)
        assertEquals(listOf("de", "uk", "en"), explicitPrefs.resolvedPreferredLanguages(appLanguage = "uk", systemLanguage = "en"))
    }

    @Test
    fun doubleTapSeekOptionsNormalizesSupportedSteps() {
        assertEquals(listOf(5, 10, 15, 30), DoubleTapSeekOptions.SUPPORTED_SECONDS)
        assertEquals(10, DoubleTapSeekOptions.DEFAULT_SECONDS)
        assertEquals(5, DoubleTapSeekOptions.normalize(5))
        assertEquals(15, DoubleTapSeekOptions.normalize(15))
        assertEquals(30, DoubleTapSeekOptions.normalize(30))
        assertEquals(10, DoubleTapSeekOptions.normalize(12))
    }

    @Test
    fun settingsTransferRoundTripsSubtitlesSeekAndHistoryPauseWithoutEq() {
        val custom = defaults.copy(
            autoEnableSubtitles = true,
            preferredSubtitleLanguage = "uk",
            doubleTapSeekSeconds = 15,
            pauseWatchHistory = true,
        )
        val json = SettingsTransferRepository.encode(custom)
        val decoded = SettingsTransferRepository.decode(json, defaults)
        assertEquals(custom, decoded)

        val lower = json.lowercase()
        assertFalse(lower.contains("equalizer"))
        assertFalse(lower.contains("bass_boost"))
        assertFalse(lower.contains("bassboost"))

        val legacy = SettingsTransferRepository.decode("""{"Language":"en"}""", defaults)
        assertFalse(legacy.autoEnableSubtitles)
        assertEquals("auto", legacy.preferredSubtitleLanguage)
        assertEquals(10, legacy.doubleTapSeekSeconds)
        assertFalse(legacy.pauseWatchHistory)

        assertThrows(IllegalArgumentException::class.java) {
            SettingsTransferRepository.decode("""{"DoubleTapSeekSeconds":7}""", defaults)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SettingsTransferRepository.decode("""{"SubtitleLanguage":"xx"}""", defaults)
        }
    }
}
