package com.lowtube.android.ui.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import com.lowtube.android.playback.PLAYBACK_RESOLVER_CLIENT_EXTRA
import java.util.Locale

internal const val QUALITY_SWITCH_CONFIRMATION_POSITION_MS = 3_000L
internal const val QUALITY_SWITCH_REQUESTED_EXTRA = "com.lowtube.android.playback.quality_switch_requested"
internal const val QUALITY_SWITCH_HEIGHT_EXTRA = "com.lowtube.android.playback.quality_switch_height"
internal const val QUALITY_ALTERNATE_CLIENT_RETRIES_EXTRA = "com.lowtube.android.playback.quality_alternate_client_retries"
internal const val QUALITY_ATTEMPTED_CLIENTS_EXTRA = "com.lowtube.android.playback.quality_attempted_clients"

internal data class QualityPlaybackRollback(
    val mediaItem: MediaItem,
    val mediaId: String,
    val positionMs: Long,
    val wasPlaying: Boolean,
    val speed: Float,
    val playbackRequestId: Long,
    val queueRowId: Long?,
)

internal data class QualitySwitchClientRetry(
    val preferredClientName: String,
    val excludedClientNames: Set<String>,
    val height: Int,
    val nextAttempt: Int,
)

internal fun qualitySwitchAlternateClientRetry(mediaItem: MediaItem?, error: PlaybackException): QualitySwitchClientRetry? {
    if (PlaybackRecoveryPolicy.httpStatusCode(error.cause) != 403) return null
    val extras = mediaItem?.mediaMetadata?.extras ?: return null
    if (!extras.getBoolean(QUALITY_SWITCH_REQUESTED_EXTRA)) return null
    val attemptsUsed = extras.getInt(QUALITY_ALTERNATE_CLIENT_RETRIES_EXTRA, 0)
    val height = extras.getInt(QUALITY_SWITCH_HEIGHT_EXTRA, -1).takeIf { it >= 0 } ?: return null
    val attemptedClients = extras.getString(QUALITY_ATTEMPTED_CLIENTS_EXTRA).orEmpty()
        .split(',')
        .map(String::trim)
        .filter(String::isNotBlank)
        .toSet()
    val currentClient = extras.getString(PLAYBACK_RESOLVER_CLIENT_EXTRA).orEmpty()
    return qualitySwitchAlternateClientRetry(attemptsUsed, height, 403, currentClient, attemptedClients)
}

internal fun qualitySwitchAlternateClientRetry(
    attemptsUsed: Int,
    height: Int,
    httpStatusCode: Int?,
    currentClientName: String = "",
    attemptedClientNames: Set<String> = emptySet(),
): QualitySwitchClientRetry? {
    if (httpStatusCode != 403 || attemptsUsed !in 0..1 || height < 0) return null
    val currentClient = currentClientName.trim().uppercase(Locale.ROOT)
    val excludedClients = buildSet {
        addAll(attemptedClientNames)
        currentClient.takeIf(String::isNotBlank)?.let(::add)
    }.filterKnownPlaybackClients()
    val preferenceOrder = when (currentClient) {
        "ANDROID", "ANDROID_VR" -> listOf("WEB", "IOS", "MWEB", "WATCH_PAGE")
        "WEB" -> listOf("IOS", "ANDROID", "ANDROID_VR", "MWEB", "WATCH_PAGE")
        "IOS" -> listOf("ANDROID", "WEB", "ANDROID_VR", "MWEB", "WATCH_PAGE")
        "MWEB", "WATCH_PAGE" -> listOf("IOS", "ANDROID", "WEB", "ANDROID_VR")
        else -> if (attemptsUsed == 0) listOf("WEB", "IOS", "ANDROID", "ANDROID_VR", "MWEB", "WATCH_PAGE")
            else listOf("IOS", "ANDROID", "WEB", "ANDROID_VR", "MWEB", "WATCH_PAGE")
    }
    val preferredClient = preferenceOrder.firstOrNull { it !in excludedClients } ?: return null
    return QualitySwitchClientRetry(
        preferredClientName = preferredClient,
        excludedClientNames = excludedClients,
        height = height,
        nextAttempt = attemptsUsed + 1,
    )
}

internal fun Set<String>.filterKnownPlaybackClients(): Set<String> = filterTo(LinkedHashSet()) {
    it in setOf("ANDROID", "ANDROID_VR", "WEB", "IOS", "MWEB", "WATCH_PAGE")
}

internal fun QualityPlaybackRollback.matches(mediaItem: MediaItem?, currentRequestId: Long): Boolean {
    if (mediaItem == null || mediaItem.mediaId != mediaId) return false
    val extras = mediaItem.mediaMetadata.extras
    val itemRequestId = extras?.getLong(PLAYBACK_REQUEST_ID_EXTRA)
        ?.takeIf { extras.containsKey(PLAYBACK_REQUEST_ID_EXTRA) } ?: currentRequestId
    val itemQueueRowId = extras?.getLong(PRELOADED_QUEUE_ROW_ID_EXTRA)
        ?.takeIf { extras.containsKey(PRELOADED_QUEUE_ROW_ID_EXTRA) }
    return itemRequestId == playbackRequestId && itemQueueRowId == queueRowId
}

internal fun pendingQualityRollback(
    existing: QualityPlaybackRollback?,
    currentItem: MediaItem?,
    currentRequestId: Long,
    currentPositionMs: Long,
    isPlaying: Boolean,
): QualityPlaybackRollback? = existing?.takeIf {
    it.matches(currentItem, currentRequestId) &&
        (!isPlaying || currentPositionMs < it.positionMs + QUALITY_SWITCH_CONFIRMATION_POSITION_MS)
}
