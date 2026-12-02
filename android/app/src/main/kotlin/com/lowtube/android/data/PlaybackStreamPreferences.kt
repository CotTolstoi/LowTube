package com.lowtube.android.data

import androidx.media3.common.C
import androidx.media3.common.Player
import java.util.Locale

/** User-facing stream rules that map directly to the corresponding desktop playback options. */
data class PlaybackStreamPreferences(
    val maxHeight: Int = 720,
    val h264Only: Boolean = true,
    val fps30Only: Boolean = true,
    val audioOnly: Boolean = false,
    val decoderMode: PlaybackDecoderMode = PlaybackDecoderMode.SYSTEM_DEFAULT,
) {
    init {
        require(maxHeight in SUPPORTED_HEIGHTS) { "Unsupported playback quality cap." }
    }

    companion object {
        val SUPPORTED_HEIGHTS = setOf(144, 240, 360, 480, 720, 1080, 1440, 2160)
    }
}

/** Android mapping for the desktop decoder choice; this is a preference, not a hardware guarantee. */
enum class PlaybackDecoderMode(val transferValue: String) {
    SYSTEM_DEFAULT("auto"),
    HARDWARE_PREFERRED("auto-copy"),
    SOFTWARE_PREFERRED("no");

    companion object {
        fun fromStoredValue(value: String?): PlaybackDecoderMode = when (value) {
            HARDWARE_PREFERRED.transferValue, "d3d11va", "d3d11va-copy", "dxva2", "dxva2-copy", "nvdec", "nvdec-copy" -> HARDWARE_PREFERRED
            SOFTWARE_PREFERRED.transferValue -> SOFTWARE_PREFERRED
            else -> SYSTEM_DEFAULT
        }
    }
}

/** Subtitle defaults stored in local preferences; never overrides manual per-video subtitle selections. */
data class PlaybackSubtitlePreferences(
    val autoEnable: Boolean = false,
    val preferredLanguage: String = DEFAULT_LANGUAGE,
) {
    init {
        require(preferredLanguage in SUPPORTED_LANGUAGES) { "Unsupported subtitle language." }
    }

    fun resolvedPreferredLanguages(
        appLanguage: String,
        systemLanguage: String = Locale.getDefault().language,
    ): List<String> = when (preferredLanguage) {
        DEFAULT_LANGUAGE -> listOf(appLanguage, systemLanguage, "en")
        else -> listOf(preferredLanguage, appLanguage, "en")
    }.map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotBlank() && it != DEFAULT_LANGUAGE }
        .distinct()

    companion object {
        const val DEFAULT_LANGUAGE = "auto"
        val SUPPORTED_LANGUAGES = setOf("auto", "en", "uk", "ru", "pl", "de", "fr", "es", "it", "pt", "ja", "ko")

        fun fromStoredValues(autoEnable: Boolean, preferredLanguage: String?): PlaybackSubtitlePreferences =
            PlaybackSubtitlePreferences(
                autoEnable = autoEnable,
                preferredLanguage = preferredLanguage?.takeIf { it in SUPPORTED_LANGUAGES } ?: DEFAULT_LANGUAGE,
            )
    }
}

/** Validated step sizes (seconds) for double-tap seek gestures. */
internal object DoubleTapSeekOptions {
    const val DEFAULT_SECONDS = 10
    val SUPPORTED_SECONDS = listOf(5, 10, 15, 30)

    fun normalize(seconds: Int): Int = if (seconds in SUPPORTED_SECONDS) seconds else DEFAULT_SECONDS
}

internal fun applyPlaybackSubtitlePreferences(
    player: Player,
    preferences: PlaybackSubtitlePreferences,
    appLanguage: String,
    systemLanguage: String = Locale.getDefault().language,
) {
    val languages = preferences.resolvedPreferredLanguages(appLanguage, systemLanguage)
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !preferences.autoEnable)
        .setPreferredTextRoleFlags(C.ROLE_FLAG_CAPTION)
        .setPreferredTextLanguages(*languages.toTypedArray())
        .build()
}
