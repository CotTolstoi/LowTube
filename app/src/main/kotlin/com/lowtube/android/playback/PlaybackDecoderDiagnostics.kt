package com.lowtube.android.playback

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaCodecList
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.util.Locale

internal data class VideoDecoderSnapshot(
    val name: String = "",
    val inputFormat: String = "",
    val hardwareStatus: Int = PlaybackDecoderDiagnostics.HARDWARE_STATUS_UNKNOWN,
)

internal data class PlaybackFailureSnapshot(
    val errorCodeName: String = "",
    val httpStatusCode: Int? = null,
    val mediaLoadFailure: PlaybackMediaLoadFailureSnapshot? = null,
)

internal data class PlaybackMediaLoadFailureSnapshot(
    val resolverClientName: String = "unknown",
    val host: String = "other",
    val path: String = "",
    val itag: Int? = null,
    val trackType: String = "unknown",
    val sampleMimeType: String = "",
    val requestPosition: Long = -1L,
    val requestLength: Long = -1L,
    val bytesLoaded: Long = 0L,
    val loadDurationMs: Long = 0L,
    val httpStatusCode: Int? = null,
    val hasNParameter: Boolean = false,
    val hasPoToken: Boolean = false,
    val responseHint: String = "unknown",
)

/** Records the decoder Media3 actually initialized. No video ID, URL, or playback history is stored. */
internal object PlaybackDecoderDiagnostics {
    const val HARDWARE_STATUS_UNKNOWN = -1
    const val HARDWARE_STATUS_SOFTWARE = 0
    const val HARDWARE_STATUS_HARDWARE = 1

    fun analyticsListener(context: Context): AnalyticsListener {
        val appContext = context.applicationContext
        return object : AnalyticsListener {
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                if (!wasCanceled) recordPendingMediaLoadFailure(
                    appContext,
                    loadEventInfo.dataSpec,
                    mediaLoadData,
                    loadEventInfo.bytesLoaded,
                    loadEventInfo.loadDurationMs,
                    error,
                )
            }

            override fun onMediaItemTransition(
                eventTime: AnalyticsListener.EventTime,
                mediaItem: androidx.media3.common.MediaItem?,
                reason: Int,
            ) = clearPendingMediaLoadFailure(appContext)

            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                if (state == Player.STATE_READY) clearPendingMediaLoadFailure(appContext)
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                val status = hardwareStatus(
                    Build.VERSION.SDK_INT,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) hardwareCodecFlags[decoderName] else null,
                )
                preferences(appContext).edit()
                    .putString(KEY_DECODER_NAME, decoderName.take(MAX_DECODER_NAME_LENGTH))
                    .putInt(KEY_HARDWARE_STATUS, status)
                    .apply()
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                val inputFormat = format.codecs?.takeIf(String::isNotBlank)
                    ?: format.sampleMimeType.orEmpty()
                val boundedFormat = inputFormat.take(MAX_INPUT_FORMAT_LENGTH)
                val storedPreferences = preferences(appContext)
                if (storedPreferences.getString(KEY_INPUT_FORMAT, "") != boundedFormat) {
                    storedPreferences.edit().putString(KEY_INPUT_FORMAT, boundedFormat).apply()
                }
            }
        }
    }

    fun read(preferences: SharedPreferences): VideoDecoderSnapshot = VideoDecoderSnapshot(
        name = preferences.getString(KEY_DECODER_NAME, "").orEmpty(),
        inputFormat = preferences.getString(KEY_INPUT_FORMAT, "").orEmpty(),
        hardwareStatus = preferences.getInt(KEY_HARDWARE_STATUS, HARDWARE_STATUS_UNKNOWN),
    )

    fun clear(context: Context) {
        clearDecoder(context)
        preferences(context.applicationContext).edit()
            .remove(KEY_PLAYBACK_ERROR_CODE)
            .remove(KEY_PLAYBACK_HTTP_STATUS)
            .remove(KEY_MEDIA_LOAD_FAILURE)
            .remove(KEY_PENDING_MEDIA_LOAD_FAILURE)
            .remove(KEY_CURRENT_RESOLVER_CLIENT)
            .apply()
    }

    fun setCurrentResolverClient(context: Context, clientName: String?) {
        val client = clientName.orEmpty().uppercase(Locale.ROOT)
            .takeIf { it in SAFE_RESOLVER_CLIENTS }
        val editor = preferences(context.applicationContext).edit()
        if (client == null) editor.remove(KEY_CURRENT_RESOLVER_CLIENT)
        else editor.putString(KEY_CURRENT_RESOLVER_CLIENT, client)
        editor.apply()
    }

    fun clearDecoder(context: Context) {
        preferences(context.applicationContext).edit()
            .remove(KEY_DECODER_NAME)
            .remove(KEY_INPUT_FORMAT)
            .remove(KEY_HARDWARE_STATUS)
            .remove(KEY_PENDING_MEDIA_LOAD_FAILURE)
            .apply()
    }

    fun recordFailure(context: Context, error: PlaybackException) {
        val codeName = PlaybackException.getErrorCodeName(error.errorCode)
            .takeIf { it.matches(SAFE_ERROR_CODE) }
            .orEmpty()
        if (codeName.isEmpty()) return
        val statusCode = findHttpStatusCode(error)
        val storedPreferences = preferences(context.applicationContext)
        val pendingLoadFailure = readMediaLoadFailure(storedPreferences, KEY_PENDING_MEDIA_LOAD_FAILURE)
        storedPreferences.edit()
            .putString(KEY_PLAYBACK_ERROR_CODE, codeName)
            .apply {
                if (statusCode == null) remove(KEY_PLAYBACK_HTTP_STATUS)
                else putInt(KEY_PLAYBACK_HTTP_STATUS, statusCode)
                if (pendingLoadFailure != null) putString(KEY_MEDIA_LOAD_FAILURE, encodeMediaLoadFailure(pendingLoadFailure))
                else remove(KEY_MEDIA_LOAD_FAILURE)
                remove(KEY_PENDING_MEDIA_LOAD_FAILURE)
            }
            .apply()
    }

    fun readFailure(preferences: SharedPreferences): PlaybackFailureSnapshot {
        val codeName = preferences.getString(KEY_PLAYBACK_ERROR_CODE, "").orEmpty()
            .takeIf { it.matches(SAFE_ERROR_CODE) }
            .orEmpty()
        val statusCode = preferences.getInt(KEY_PLAYBACK_HTTP_STATUS, 0).takeIf { it in 100..599 }
        return PlaybackFailureSnapshot(
            errorCodeName = codeName,
            httpStatusCode = statusCode,
            mediaLoadFailure = readMediaLoadFailure(preferences, KEY_MEDIA_LOAD_FAILURE),
        )
    }

    private fun recordPendingMediaLoadFailure(
        context: Context,
        dataSpec: androidx.media3.datasource.DataSpec,
        mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
        bytesLoaded: Long,
        loadDurationMs: Long,
        error: Throwable,
    ) {
        val uri = dataSpec.uri
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        val isGoogleVideo = host == GOOGLEVIDEO_HOST || host.endsWith(".$GOOGLEVIDEO_HOST")
        val sampleMimeType = mediaLoadData.trackFormat?.sampleMimeType.orEmpty()
            .takeIf { SAFE_MIME_TYPE.matches(it) }
            .orEmpty()
        val resolverClientName = preferences(context.applicationContext)
            .getString(KEY_CURRENT_RESOLVER_CLIENT, "")
            .orEmpty()
            .takeIf { it in SAFE_RESOLVER_CLIENTS }
            ?: "unknown"
        val request = PlaybackMediaLoadFailureSnapshot(
            resolverClientName = resolverClientName,
            host = if (isGoogleVideo) GOOGLEVIDEO_HOST else "other",
            path = if (isGoogleVideo && uri.path == PLAYBACK_PATH) PLAYBACK_PATH else "",
            itag = if (isGoogleVideo) uri.getQueryParameter("itag")?.toIntOrNull()?.takeIf { it in 1..10_000 } else null,
            trackType = when (mediaLoadData.trackType) {
                C.TRACK_TYPE_VIDEO -> "video"
                C.TRACK_TYPE_AUDIO -> "audio"
                C.TRACK_TYPE_TEXT -> "text"
                else -> "other"
            },
            sampleMimeType = sampleMimeType,
            requestPosition = dataSpec.position.coerceAtLeast(0L),
            requestLength = dataSpec.length.takeIf { it >= 0L } ?: -1L,
            bytesLoaded = bytesLoaded.coerceIn(0L, MAX_DIAGNOSTIC_BYTES),
            loadDurationMs = loadDurationMs.coerceIn(0L, MAX_DIAGNOSTIC_DURATION_MS),
            httpStatusCode = findHttpStatusCode(error),
            hasNParameter = isGoogleVideo && uri.getQueryParameter("n").isNullOrBlank().not(),
            hasPoToken = isGoogleVideo && uri.getQueryParameter("pot").isNullOrBlank().not(),
            responseHint = classifyResponseHint(error),
        )
        preferences(context).edit()
            .putString(KEY_PENDING_MEDIA_LOAD_FAILURE, encodeMediaLoadFailure(request))
            .apply()
    }

    private fun clearPendingMediaLoadFailure(context: Context) {
        preferences(context.applicationContext).edit().remove(KEY_PENDING_MEDIA_LOAD_FAILURE).apply()
    }

    private fun readMediaLoadFailure(preferences: SharedPreferences, key: String): PlaybackMediaLoadFailureSnapshot? =
        preferences.getString(key, null)?.let { raw ->
            runCatching {
                val values = raw.split('|')
                if (values.size !in setOf(LEGACY_MEDIA_LOAD_FIELD_COUNT, PREVIOUS_MEDIA_LOAD_FIELD_COUNT, MEDIA_LOAD_FIELD_COUNT)) return@runCatching null
                val offset = if (values.size == LEGACY_MEDIA_LOAD_FIELD_COUNT) -1 else 0
                fun field(index: Int) = values[index + offset]
                PlaybackMediaLoadFailureSnapshot(
                    resolverClientName = if (offset == 0) field(0).takeIf { it in SAFE_RESOLVER_CLIENTS } ?: "unknown" else "unknown",
                    host = field(1).takeIf { it == GOOGLEVIDEO_HOST } ?: "other",
                    path = field(2).takeIf { it == PLAYBACK_PATH }.orEmpty(),
                    itag = field(3).toIntOrNull()?.takeIf { it in 1..10_000 },
                    trackType = field(4).takeIf { it in setOf("video", "audio", "text", "other") } ?: "unknown",
                    sampleMimeType = field(5).takeIf { SAFE_MIME_TYPE.matches(it) }.orEmpty(),
                    requestPosition = field(6).toLongOrNull()?.takeIf { it >= 0L } ?: -1L,
                    requestLength = field(7).toLongOrNull()?.takeIf { it >= 0L } ?: -1L,
                    bytesLoaded = field(8).toLongOrNull()?.coerceIn(0L, MAX_DIAGNOSTIC_BYTES) ?: 0L,
                    loadDurationMs = field(9).toLongOrNull()?.coerceIn(0L, MAX_DIAGNOSTIC_DURATION_MS) ?: 0L,
                    httpStatusCode = field(10).toIntOrNull()?.takeIf { it in 100..599 },
                    hasNParameter = field(11) == "1",
                    hasPoToken = field(12) == "1",
                    responseHint = if (values.size == MEDIA_LOAD_FIELD_COUNT) field(13).takeIf { it in SAFE_RESPONSE_HINTS } ?: "unknown" else "unknown",
                )
            }.getOrNull()
        }

    private fun encodeMediaLoadFailure(value: PlaybackMediaLoadFailureSnapshot): String = listOf(
        value.resolverClientName,
        value.host,
        value.path,
        value.itag?.toString().orEmpty(),
        value.trackType,
        value.sampleMimeType,
        value.requestPosition.toString(),
        value.requestLength.toString(),
        value.bytesLoaded.toString(),
        value.loadDurationMs.toString(),
        value.httpStatusCode?.toString().orEmpty(),
        if (value.hasNParameter) "1" else "0",
        if (value.hasPoToken) "1" else "0",
        value.responseHint.takeIf { it in SAFE_RESPONSE_HINTS } ?: "unknown",
    ).joinToString("|")

    internal fun hardwareStatus(androidApi: Int, hardwareAccelerated: Boolean?): Int {
        if (androidApi < Build.VERSION_CODES.Q || hardwareAccelerated == null) return HARDWARE_STATUS_UNKNOWN
        return if (hardwareAccelerated) HARDWARE_STATUS_HARDWARE else HARDWARE_STATUS_SOFTWARE
    }

    private val hardwareCodecFlags: Map<String, Boolean> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.associate { it.name to it.isHardwareAccelerated }
        }.getOrDefault(emptyMap())
    }

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun findHttpStatusCode(error: Throwable): Int? {
        val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        repeat(MAX_CAUSE_DEPTH) {
            val cause = current ?: return null
            if (!visited.add(cause)) return null
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                return cause.responseCode.takeIf { it in 100..599 }
            }
            current = cause.cause
        }
        return null
    }

    /** Keeps only a coarse allowlisted classification of a CDN error body, never its contents. */
    private fun classifyResponseHint(error: Throwable): String {
        val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        repeat(MAX_CAUSE_DEPTH) {
            val cause = current ?: return "unknown"
            if (!visited.add(cause)) return "unknown"
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                if (cause.responseCode != 403) return "not_applicable"
                val body = cause.responseBody
                    .take(MAX_ERROR_BODY_CLASSIFICATION_BYTES)
                    .toByteArray()
                    .toString(Charsets.UTF_8)
                    .lowercase(Locale.ROOT)
                if (body.isBlank()) return "empty"
                return when {
                    "po_token" in body || "pot required" in body || "proof of origin" in body -> "po_token"
                    "signature" in body || "cipher" in body || "n parameter" in body -> "url_signature"
                    "rate limit" in body || "too many requests" in body -> "rate_limited"
                    "video unavailable" in body || "content unavailable" in body -> "content_unavailable"
                    "accessdenied" in body || "access denied" in body || "forbidden" in body -> "access_denied"
                    else -> "unclassified"
                }
            }
            current = cause.cause
        }
        return "unknown"
    }

    const val PREFERENCES_NAME = "lowtube_playback_diagnostics"
    private const val KEY_DECODER_NAME = "video_decoder_name"
    private const val KEY_INPUT_FORMAT = "video_input_format"
    private const val KEY_HARDWARE_STATUS = "video_hardware_status"
    private const val KEY_PLAYBACK_ERROR_CODE = "last_playback_error_code"
    private const val KEY_PLAYBACK_HTTP_STATUS = "last_playback_http_status"
    private const val KEY_MEDIA_LOAD_FAILURE = "last_playback_media_load_failure"
    private const val KEY_PENDING_MEDIA_LOAD_FAILURE = "pending_playback_media_load_failure"
    private const val KEY_CURRENT_RESOLVER_CLIENT = "current_playback_resolver_client"
    private const val GOOGLEVIDEO_HOST = "googlevideo.com"
    private const val PLAYBACK_PATH = "/videoplayback"
    private const val MEDIA_LOAD_FIELD_COUNT = 14
    private const val PREVIOUS_MEDIA_LOAD_FIELD_COUNT = 13
    private const val LEGACY_MEDIA_LOAD_FIELD_COUNT = 12
    private const val MAX_ERROR_BODY_CLASSIFICATION_BYTES = 8 * 1024
    private const val MAX_DIAGNOSTIC_BYTES = 1_000_000_000_000L
    private const val MAX_DIAGNOSTIC_DURATION_MS = 24L * 60L * 60L * 1_000L
    private const val MAX_DECODER_NAME_LENGTH = 256
    private const val MAX_INPUT_FORMAT_LENGTH = 128
    private const val MAX_CAUSE_DEPTH = 8
    private val SAFE_MIME_TYPE = Regex("[A-Za-z0-9.+/-]{1,64}")
    private val SAFE_RESOLVER_CLIENTS = setOf("ANDROID", "WEB", "IOS", "MWEB", "ANDROID_VR", "WATCH_PAGE")
    private val SAFE_RESPONSE_HINTS = setOf(
        "unknown", "not_applicable", "empty", "po_token", "url_signature", "rate_limited",
        "content_unavailable", "access_denied", "unclassified",
    )
    private val SAFE_ERROR_CODE = Regex("[A-Z0-9_]{1,80}")
}
