package com.lowtube.android.ui.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.MimeTypes.VIDEO_H264
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.model.ResolvedVideoStream
import com.lowtube.android.playback.AVAILABLE_VIDEO_HEIGHTS_EXTRA
import com.lowtube.android.playback.COMPANION_AUDIO_MIME_TYPE
import com.lowtube.android.playback.COMPANION_AUDIO_URI
import com.lowtube.android.playback.COMPANION_AUDIO_USER_AGENT
import com.lowtube.android.playback.EXTERNAL_AUDIO_LABEL
import com.lowtube.android.playback.EXTERNAL_AUDIO_MIME_TYPE
import com.lowtube.android.playback.EXTERNAL_AUDIO_URI
import com.lowtube.android.playback.PLAYBACK_RESOLVER_CLIENT_EXTRA
import com.lowtube.android.playback.PLAYBACK_USER_AGENT_EXTRA
import com.lowtube.android.playback.PlaybackArtworkPolicy
import com.lowtube.android.playback.youtubeCaptionConfigurations
import java.util.Locale
import kotlin.math.roundToInt

internal val YOUTUBE_COMMENT_VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
internal val YOUTUBE_CHANNEL_ID_REGEX = Regex("^UC[A-Za-z0-9_-]{22}$")

internal const val PLAYBACK_START_OVER_TEST_TAG = "lowtube-playback-start-over"
internal const val PLAYBACK_FULLSCREEN_ENTER_TAG = "lowtube-playback-fullscreen-enter"
internal const val PLAYBACK_FULLSCREEN_EXIT_TAG = "lowtube-playback-fullscreen-exit"
internal const val PRELOADED_QUEUE_ROW_ID_EXTRA = "com.lowtube.android.playback.PRELOADED_QUEUE_ROW_ID"

internal object WatchHudPolicy {
    const val AUTO_HIDE_DELAY_MS = 3_500L

    fun shouldAutoHide(
        hudVisible: Boolean,
        isPlaying: Boolean,
        menuOpen: Boolean,
        isSeeking: Boolean = false,
    ): Boolean = hudVisible && isPlaying && !menuOpen && !isSeeking

    fun formatDurationMs(positionMs: Long): String {
        val totalSeconds = (positionMs.coerceAtLeast(0L) / 1_000L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        }
    }
}

internal data class TrackOption(
    val group: TrackGroup,
    val index: Int,
    val label: String,
    val videoHeight: Int = 0,
    val selected: Boolean = false,
)

internal fun videoTrackOptions(tracks: Tracks, genericTrackLabel: String): List<TrackOption> {
    data class Candidate(
        val group: TrackGroup,
        val index: Int,
        val height: Int,
        val frameRate: Float,
        val baseLabel: String,
        val codecLabel: String,
        val selected: Boolean,
    )

    val candidates = tracks.groups.flatMap { group ->
        if (group.type != C.TRACK_TYPE_VIDEO) return@flatMap emptyList()
        (0 until group.length).mapNotNull { index ->
            if (!group.isTrackSupported(index)) return@mapNotNull null
            val format = group.getTrackFormat(index)
            val height = format.height.coerceAtLeast(0)
            val frameRate = format.frameRate.takeIf { it.isFinite() && it > 0f } ?: 0f
            val quality = if (height > 0) "${height}p" else format.label?.takeIf(String::isNotBlank)
                ?: "$genericTrackLabel ${index + 1}"
            val fps = frameRate.roundToInt().takeIf { it > 30 }
            val baseLabel = if (fps == null) quality else "$quality $fps fps"
            val codecLabel = when (format.codecs.orEmpty().substringBefore('.').lowercase(Locale.ROOT)) {
                "avc1" -> "H.264"
                "vp09" -> "VP9"
                "av01" -> "AV1"
                else -> format.codecs?.substringBefore('.')?.takeIf(String::isNotBlank).orEmpty()
            }
            Candidate(group.mediaTrackGroup, index, height, frameRate, baseLabel, codecLabel, group.isTrackSelected(index))
        }
    }
    val repeatedLabels = candidates.groupingBy(Candidate::baseLabel).eachCount()
    return candidates
        .sortedWith(compareByDescending<Candidate> { it.height }.thenByDescending { it.frameRate }.thenBy { it.codecLabel })
        .map { candidate ->
            val codecSuffix = if (repeatedLabels[candidate.baseLabel] ?: 0 > 1 && candidate.codecLabel.isNotBlank()) {
                " · ${candidate.codecLabel}"
            } else ""
            TrackOption(
                candidate.group,
                candidate.index,
                candidate.baseLabel + codecSuffix,
                candidate.height,
                selected = candidate.selected,
            )
        }
        .distinctBy { it.group to it.index }
}

internal fun remoteMediaItem(
    stream: ResolvedVideoStream,
    externalAudio: ExternalAudioConfiguration? = null,
    playbackRequestId: Long? = null,
    queueRowId: Long? = null,
    externalSubtitle: MediaItem.SubtitleConfiguration? = null,
    qualitySwitchRequested: Boolean = false,
    requestedVideoHeight: Int? = null,
    qualityAlternateClientRetries: Int = 0,
    qualityAttemptedClients: Set<String> = emptySet(),
): MediaItem {
    val metadataBuilder = MediaMetadata.Builder()
        .setTitle(stream.video.title)
        .setArtist(stream.video.channel)
    PlaybackArtworkPolicy.resolve(stream.video)?.let { metadataBuilder.setArtworkUri(Uri.parse(it)) }
    val metadata = metadataBuilder.build()
    val withExternalAudio = if (externalAudio == null) metadata else metadataWithExternalAudio(metadata, externalAudio)
    val identityMetadata = metadataWithQueueIdentity(withExternalAudio, playbackRequestId, queueRowId)
    val itemMetadata = if (stream.availableVideoHeights.isEmpty() && stream.userAgent.isBlank() && stream.companionAudio == null &&
        stream.resolverClientName.isBlank() && !qualitySwitchRequested
    ) identityMetadata else {
        val extras = Bundle(identityMetadata.extras ?: Bundle()).apply {
            if (stream.availableVideoHeights.isNotEmpty()) {
                putString(AVAILABLE_VIDEO_HEIGHTS_EXTRA, stream.availableVideoHeights.joinToString(","))
            }
            stream.userAgent.takeIf(String::isNotBlank)?.let { putString(PLAYBACK_USER_AGENT_EXTRA, it) }
            stream.resolverClientName.takeIf(String::isNotBlank)?.let { putString(PLAYBACK_RESOLVER_CLIENT_EXTRA, it) }
            stream.companionAudio?.let { audio ->
                putString(COMPANION_AUDIO_URI, audio.uri)
                putString(COMPANION_AUDIO_MIME_TYPE, audio.mimeType)
                putString(COMPANION_AUDIO_USER_AGENT, audio.userAgent)
            }
            if (qualitySwitchRequested) {
                putBoolean(QUALITY_SWITCH_REQUESTED_EXTRA, true)
                putInt(QUALITY_SWITCH_HEIGHT_EXTRA, requestedVideoHeight ?: 0)
                putInt(QUALITY_ALTERNATE_CLIENT_RETRIES_EXTRA, qualityAlternateClientRetries.coerceIn(0, 2))
                val attemptedClients = (qualityAttemptedClients + stream.resolverClientName)
                    .filterKnownPlaybackClients()
                putString(QUALITY_ATTEMPTED_CLIENTS_EXTRA, attemptedClients.joinToString(","))
            }
        }
        identityMetadata.buildUpon().setExtras(extras).build()
    }
    val builder = MediaItem.Builder()
        .setMediaId(stream.video.id)
        .setUri(stream.uri)
        .setMediaMetadata(itemMetadata)
        .setSubtitleConfigurations(youtubeCaptionConfigurations(stream.youtubeCaptionTracks) + listOfNotNull(externalSubtitle))
    if (stream.isAudioOnly) {
        builder.setMimeType(stream.mimeType)
    } else if (stream.isDashManifest || stream.mimeType.contains("dash", ignoreCase = true)) {
        builder.setMimeType(MimeTypes.APPLICATION_MPD)
    } else if (stream.isHlsManifest || stream.mimeType.contains("mpegurl", ignoreCase = true)) {
        builder.setMimeType(MimeTypes.APPLICATION_M3U8)
    }
    return builder.build()
}

private fun metadataWithQueueIdentity(metadata: MediaMetadata, requestId: Long?, queueRowId: Long?): MediaMetadata {
    if (requestId == null && queueRowId == null) return metadata
    val extras = Bundle(metadata.extras ?: Bundle()).apply {
        requestId?.let { putLong(PLAYBACK_REQUEST_ID_EXTRA, it) }
        queueRowId?.let { putLong(PRELOADED_QUEUE_ROW_ID_EXTRA, it) }
    }
    return metadata.buildUpon().setExtras(extras).build()
}

internal data class ExternalAudioConfiguration(
    val uri: Uri,
    val mimeType: String?,
    val label: String,
)

internal fun externalAudioConfiguration(context: Context, uri: Uri): ExternalAudioConfiguration? {
    if (uri.scheme != "content") return null
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        }
    }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment.orEmpty() }
    val inferredMime = context.contentResolver.getType(uri)?.takeIf { it.startsWith("audio/") }
        ?: when (name.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "3gp", "3gpp" -> "audio/3gpp"
            else -> null
        }
    val hasAudioMime = context.contentResolver.getType(uri)?.startsWith("audio/") == true
    if (inferredMime == null && !hasAudioMime && name.substringAfterLast('.', "").lowercase() !in
        setOf("mp3", "m4a", "mp4", "aac", "wav", "ogg", "oga", "opus", "flac", "3gp", "3gpp")
    ) return null
    return ExternalAudioConfiguration(uri, inferredMime, name.take(256).ifBlank { uri.lastPathSegment.orEmpty() })
}

internal fun externalAudioConfiguration(mediaItem: MediaItem?): ExternalAudioConfiguration? {
    val extras = mediaItem?.mediaMetadata?.extras ?: return null
    val rawUri = extras.getString(EXTERNAL_AUDIO_URI).orEmpty()
    val uri = runCatching { Uri.parse(rawUri) }.getOrNull()?.takeIf { it.scheme == "content" } ?: return null
    return ExternalAudioConfiguration(
        uri = uri,
        mimeType = extras.getString(EXTERNAL_AUDIO_MIME_TYPE),
        label = extras.getString(EXTERNAL_AUDIO_LABEL).orEmpty().ifBlank { uri.lastPathSegment.orEmpty() },
    )
}

private fun metadataWithExternalAudio(
    metadata: MediaMetadata,
    configuration: ExternalAudioConfiguration,
): MediaMetadata {
    val extras = Bundle(metadata.extras ?: Bundle()).apply {
        putString(EXTERNAL_AUDIO_URI, configuration.uri.toString())
        putString(EXTERNAL_AUDIO_MIME_TYPE, configuration.mimeType)
        putString(EXTERNAL_AUDIO_LABEL, configuration.label)
    }
    return metadata.buildUpon().setExtras(extras).build()
}

internal fun replaceExternalAudio(
    player: Player?,
    configuration: ExternalAudioConfiguration?,
): Boolean {
    val active = player ?: return false
    val current = active.currentMediaItem ?: return false
    val updatedMetadata = if (configuration == null) {
        val extras = Bundle(current.mediaMetadata.extras ?: Bundle()).apply {
            remove(EXTERNAL_AUDIO_URI)
            remove(EXTERNAL_AUDIO_MIME_TYPE)
            remove(EXTERNAL_AUDIO_LABEL)
        }
        current.mediaMetadata.buildUpon().setExtras(extras).build()
    } else metadataWithExternalAudio(current.mediaMetadata, configuration)
    val updated = current.buildUpon().setMediaMetadata(updatedMetadata).build()
    val position = active.currentPosition.coerceAtLeast(0)
    val resume = active.playWhenReady
    active.setMediaItem(updated, position)
    active.prepare()
    if (resume) active.play() else active.pause()
    active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
        .build()
    return true
}

internal fun externalSubtitleConfiguration(context: Context, uri: Uri): MediaItem.SubtitleConfiguration? {
    if (uri.scheme != "content") return null
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        }
    }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment.orEmpty() }
    val extension = name.substringAfterLast('.', "").lowercase()
    val mimeType = when {
        extension == "vtt" -> MimeTypes.TEXT_VTT
        extension == "srt" -> MimeTypes.APPLICATION_SUBRIP
        context.contentResolver.getType(uri)?.equals(MimeTypes.TEXT_VTT, ignoreCase = true) == true -> MimeTypes.TEXT_VTT
        context.contentResolver.getType(uri)?.contains("subrip", ignoreCase = true) == true -> MimeTypes.APPLICATION_SUBRIP
        else -> return null
    }
    return MediaItem.SubtitleConfiguration.Builder(uri)
        .setMimeType(mimeType)
        .setLanguage(Locale.getDefault().language.takeIf(String::isNotBlank) ?: "und")
        .setLabel(name.take(256))
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
}

internal fun replaceExternalSubtitle(
    player: Player?,
    subtitle: MediaItem.SubtitleConfiguration?,
): Boolean {
    val active = player ?: return false
    val current = active.currentMediaItem ?: return false
    val local = current.localConfiguration ?: return false
    val existing = local.subtitleConfigurations.filterNot { it.uri.scheme == "content" }
    val configurations = if (subtitle == null) existing else existing + subtitle
    val updated = current.buildUpon().setSubtitleConfigurations(configurations).build()
    val position = active.currentPosition.coerceAtLeast(0)
    val resume = active.playWhenReady
    active.setMediaItem(updated, position)
    active.prepare()
    if (resume) active.play() else active.pause()
    active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .build()
    return true
}

internal fun removeFutureMediaItem(player: Player, mediaId: String) {
    if (mediaId.isBlank()) return
    val firstFutureIndex = player.currentMediaItemIndex + 1
    for (index in player.mediaItemCount - 1 downTo firstFutureIndex) {
        if (player.getMediaItemAt(index).mediaId == mediaId) {
            player.removeMediaItems(index, index + 1)
        }
    }
}

internal fun applyPlaybackStreamPreferences(
    player: Player,
    preferences: PlaybackStreamPreferences,
    requestedHeight: Int? = null,
) {
    val trackParameters = player.trackSelectionParameters.buildUpon()
        .setMaxVideoSize(Int.MAX_VALUE, minOf(preferences.maxHeight, requestedHeight ?: preferences.maxHeight))
    if (preferences.fps30Only) trackParameters.setMaxVideoFrameRate(30)
    if (preferences.h264Only) trackParameters.setPreferredVideoMimeType(VIDEO_H264)
    player.trackSelectionParameters = trackParameters.build()
}

internal fun trackOptions(tracks: Tracks, type: Int, player: Player, genericTrackLabel: String): List<TrackOption> =
    tracks.groups.flatMap { group ->
        if (group.type != type) return@flatMap emptyList()
        (0 until group.length).mapNotNull { index ->
            if (!group.isTrackSupported(index)) return@mapNotNull null
            val format = group.getTrackFormat(index)
            val language = format.language?.takeUnless { it == "und" }.orEmpty()
            val label = format.label?.takeIf(String::isNotBlank)
                ?: language.takeIf(String::isNotBlank)
                ?: format.codecs?.takeIf(String::isNotBlank)
                ?: "$genericTrackLabel ${index + 1}"
            TrackOption(group.mediaTrackGroup, index, label, selected = group.isTrackSelected(index))
        }
    }.distinctBy { it.group to it.index }

internal fun updateTrackOverride(player: Player?, type: Int, option: TrackOption?, disable: Boolean = false) {
    player ?: return
    val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
    if (option != null) builder.setOverrideForType(TrackSelectionOverride(option.group, listOf(option.index)))
    if (disable) builder.setTrackTypeDisabled(type, true) else builder.setTrackTypeDisabled(type, false)
    player.trackSelectionParameters = builder.build()
}
