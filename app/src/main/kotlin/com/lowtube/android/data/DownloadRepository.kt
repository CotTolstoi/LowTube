package com.lowtube.android.data

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.lowtube.android.downloads.DownloadService
import com.lowtube.android.model.DownloadFormatOption
import com.lowtube.android.model.DownloadJob
import com.lowtube.android.model.DownloadRecord
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.DownloadedVideo
import com.lowtube.android.model.LocalVideoSource
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** LowTube-managed foreground transfer queue; pre-existing system downloads remain visible. */
class DownloadRepository private constructor(
    context: Context,
    private val jobs: DownloadJobStore,
    preferencesName: String,
) : AutoCloseable {
    constructor(context: Context) : this(
        context.applicationContext,
        DownloadJobStore(context.applicationContext),
        DEFAULT_PREFERENCES_NAME,
    )

    internal constructor(context: Context, databaseName: String) :
        this(
            context.applicationContext,
            DownloadJobStore(context.applicationContext, databaseName),
            "${DEFAULT_PREFERENCES_NAME}_$databaseName",
        )

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val preferences = appContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val resolver = InnerTubeSearchRepository(appContext)

    suspend fun options(video: VideoItem, streamPreferences: DownloadStreamPreferences, audioOnly: Boolean): List<DownloadFormatOption> {
        val sourceOptions = resolver.resolveDownloadOptions(video, streamPreferences, audioOnly)
        if (!audioOnly) return sourceOptions
        val mp3Option = sourceOptions.firstOrNull()?.copy(
            container = "MP3",
            bitrateKbps = streamPreferences.audioBitrateKbps,
            targetMp3BitrateKbps = streamPreferences.audioBitrateKbps,
        )
        return sourceOptions + listOfNotNull(mp3Option)
    }

    fun enqueue(video: VideoItem, option: DownloadFormatOption): Long {
        require(option.stream.video.id == video.id) { "Selected format belongs to another video." }
        val uri = Uri.parse(option.stream.uri)
        val host = uri.host?.lowercase().orEmpty()
        require(uri.scheme == "https" && (host == "googlevideo.com" || host.endsWith(".googlevideo.com"))) { "Selected download format has an untrusted stream address." }
        require(option.stream.mimeType in SUPPORTED_MIME_TYPES) { "Selected download format is not supported." }
        require(option.targetMp3BitrateKbps == 0 || (option.audioOnly && option.targetMp3BitrateKbps in DownloadStreamPreferences.SUPPORTED_AUDIO_BITRATES_KBPS)) { "Unsupported MP3 bitrate." }
        require(if (option.audioOnly) option.stream.isAudioOnly else option.stream.isMuxed || option.requiresMuxing) { "Selected format is not a downloadable video." }
        if (option.requiresMuxing) {
            val audio = option.audioStream ?: throw IllegalArgumentException("The selected format has no separate audio track.")
            val audioUri = Uri.parse(audio.uri)
            val audioHost = audioUri.host?.lowercase().orEmpty()
            require(audioUri.scheme == "https" && (audioHost == "googlevideo.com" || audioHost.endsWith(".googlevideo.com"))) { "Selected audio format has an untrusted stream address." }
            val supportedPair = when (option.container) {
                "MP4" -> option.stream.mimeType == "video/mp4" && audio.mimeType == "audio/mp4"
                "WebM" -> option.stream.mimeType == "video/webm" && audio.mimeType == "audio/webm"
                "MKV" -> (option.stream.mimeType == "video/mp4" && audio.mimeType == "audio/mp4") ||
                    (option.stream.mimeType == "video/webm" && audio.mimeType == "audio/webm")
                else -> false
            }
            require(supportedPair && !option.stream.isMuxed && audio.isAudioOnly) { "Selected track pair cannot be combined into ${option.container}." }
        }
        val fileName = buildFileName(video, option)
        val partialDir = File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir, "LowTube/.partial")
        if (!partialDir.isDirectory && !partialDir.mkdirs() && !partialDir.isDirectory) throw IOException("Android could not prepare private download storage.")
        val partial = File(partialDir, "$fileName.part")
        val mimeType = when {
            option.targetMp3BitrateKbps > 0 -> "audio/mpeg"
            option.container == "MKV" -> "video/x-matroska"
            else -> option.stream.mimeType
        }
        val id = jobs.insert(encodeVideo(video), option.key, option.audioOnly, fileName, mimeType, option.stream.userAgent, partial.absolutePath, transcodeMp3 = option.targetMp3BitrateKbps > 0, targetAudioBitrateKbps = option.targetMp3BitrateKbps.takeIf { it > 0 } ?: 192)
        startService()
        return id
    }

    suspend fun retry(id: Long, streamPreferences: DownloadStreamPreferences = DownloadStreamPreferences()) {
        if (id >= OWN_ID_BASE) {
            if (jobs.requeueRetryable(id)) startService()
            else if (jobs.get(id) == null) throw IllegalStateException("This LowTube download no longer exists.")
            return
        }
        val video = storedLegacyVideo(id) ?: throw IllegalStateException("The original video details for this download are unavailable.")
        val audioOnly = preferences.getBoolean(audioOnlyKey(id), false)
        val selectedKey = preferences.getString(formatKeyKey(id), "").orEmpty()
        val option = if (selectedKey.isBlank()) resolver.resolveDownloadOptions(video, streamPreferences, audioOnly).firstOrNull()
            ?: throw IOException("YouTube did not return a directly downloadable format that matches these settings.")
        else resolver.resolveDownloadOption(video, streamPreferences, audioOnly, selectedKey)
        enqueue(video, option)
        manager.remove(id)
        val remaining = trackedIds() - id
        preferences.edit().putStringSet(KEY_IDS, remaining.map(Long::toString).toSet()).remove(videoKey(id)).remove(mimeKey(id)).remove(audioOnlyKey(id)).remove(formatKeyKey(id)).apply()
    }

    fun cancel(id: Long) {
        if (id >= OWN_ID_BASE) {
            val intent = Intent(appContext, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL).putExtra(DownloadService.EXTRA_ID, id)
            if (Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(appContext, intent) else appContext.startService(intent)
        } else manager.remove(id)
    }

    fun records(): List<DownloadRecord> {
        val custom = jobs.all().map { job ->
            val decoded = decodeVideo(job.videoJson)
            val thumbnailUrl = decoded?.let(VideoThumbnailPolicy::resolve).orEmpty()
            DownloadRecord(
                id = job.id,
                title = decoded?.title?.takeIf(String::isNotBlank) ?: videoTitle(job.videoJson),
                status = job.status,
                reason = job.reason,
                downloadedBytes = job.downloadedBytes,
                totalBytes = job.totalBytes,
                localUri = job.localUri,
                mimeType = job.mimeType,
                thumbnailUrl = thumbnailUrl,
            )
        }
        return (custom + legacyRecords()).sortedByDescending { it.id }
    }

    /** Aggregates statuses only; it never reads or returns titles, video identifiers, URLs, or paths. */
    internal fun diagnosticStatusCounts(): DownloadJobCounts {
        val customCounts = DownloadJobCounts.fromCounts(jobs.statusCounts())
        val legacyIds = trackedIds()
        val boundedIds = legacyIds.sortedDescending().take(MAX_DIAGNOSTIC_LEGACY_IDS).toLongArray()
        if (boundedIds.isEmpty()) return customCounts
        val legacyCounts = mutableMapOf<Int, Long>()
        manager.query(DownloadManager.Query().setFilterById(*boundedIds))?.use { cursor ->
            val statusColumn = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
            if (statusColumn >= 0) {
                while (cursor.moveToNext()) {
                    val status = cursor.getInt(statusColumn)
                    legacyCounts[status] = (legacyCounts[status] ?: 0L) + 1L
                }
            }
        }
        return customCounts + DownloadJobCounts.fromCounts(
            legacyCounts,
            legacyScanTruncated = legacyIds.size > MAX_DIAGNOSTIC_LEGACY_IDS,
        )
    }

    fun resumePending() {
        if (jobs.pending() != null) startService()
    }

    override fun close() = jobs.close()

    fun videoItem(id: Long): VideoItem? {
        val decoded = if (id >= OWN_ID_BASE) {
            jobs.get(id)?.let { decodeVideo(it.videoJson) }
        } else {
            storedLegacyVideo(id)
        } ?: return null
        val resolvedThumb = VideoThumbnailPolicy.resolve(decoded)
        return if (decoded.thumbnailUrl.isBlank() && resolvedThumb.isNotBlank()) {
            decoded.copy(thumbnailUrl = resolvedThumb)
        } else {
            decoded
        }
    }

    fun clearCompleted(deleteFiles: Boolean = false): Int {
        var cleared = 0
        val completedJobs = jobs.all().filter { it.status == DownloadStatus.SUCCESSFUL }
        completedJobs.forEach { job ->
            deletePartialFiles(job.partialPath)
            if (deleteFiles && job.localUri.isNotBlank()) {
                runCatching {
                    val uri = Uri.parse(job.localUri)
                    if (uri.scheme == "file") File(uri.path.orEmpty()).delete()
                    else appContext.contentResolver.delete(uri, null, null)
                }
            }
            jobs.remove(job.id)
            cleared++
        }
        val legacyIds = trackedIds()
        if (legacyIds.isNotEmpty()) {
            val completedLegacyIds = mutableSetOf<Long>()
            legacyIds.chunked(MAX_DIAGNOSTIC_LEGACY_IDS).forEach { chunk ->
                manager.query(DownloadManager.Query().setFilterById(*chunk.toLongArray()))?.use { cursor ->
                    val idColumn = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
                    val statusColumn = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    if (idColumn >= 0 && statusColumn >= 0) {
                        while (cursor.moveToNext()) {
                            if (cursor.getInt(statusColumn) == DownloadManager.STATUS_SUCCESSFUL) {
                                completedLegacyIds += cursor.getLong(idColumn)
                            }
                        }
                    }
                }
            }
            if (completedLegacyIds.isNotEmpty()) {
                if (deleteFiles) {
                    completedLegacyIds.forEach { manager.remove(it) }
                }
                val remaining = legacyIds - completedLegacyIds
                val edit = preferences.edit().putStringSet(KEY_IDS, remaining.map(Long::toString).toSet())
                completedLegacyIds.forEach {
                    edit.remove(videoKey(it)).remove(mimeKey(it)).remove(audioOnlyKey(it)).remove(formatKeyKey(it))
                }
                edit.apply()
                cleared += completedLegacyIds.size
            }
        }
        return cleared
    }

    fun remove(id: Long) {
        if (id >= OWN_ID_BASE) {
            jobs.get(id)?.let { job ->
                deletePartialFiles(job.partialPath)
                if (job.localUri.isNotBlank()) runCatching {
                    val uri = Uri.parse(job.localUri)
                    if (uri.scheme == "file") File(uri.path.orEmpty()).delete()
                    else appContext.contentResolver.delete(uri, null, null)
                }
            }
            jobs.remove(id)
        } else {
            manager.remove(id)
            val remaining = trackedIds() - id
            preferences.edit().putStringSet(KEY_IDS, remaining.map(Long::toString).toSet()).remove(videoKey(id)).remove(mimeKey(id)).remove(audioOnlyKey(id)).remove(formatKeyKey(id)).apply()
        }
    }

    private fun deletePartialFiles(partialPath: String) {
        File(partialPath).delete()
        File("$partialPath.mp3").delete()
        File("$partialPath.ready.mp3").delete()
        File("$partialPath.mkv").delete()
        File("$partialPath.ready.mkv").delete()
        File("$partialPath.ready.mux").delete()
        File("$partialPath.pcm").delete()
        File("$partialPath.video").delete()
        File("$partialPath.audio").delete()
        File("$partialPath.video.total").delete()
        File("$partialPath.audio.total").delete()
        File("$partialPath.video.total.tmp").delete()
        File("$partialPath.audio.total.tmp").delete()
    }

    fun open(id: Long) {
        if (id >= OWN_ID_BASE) {
            val job = jobs.get(id) ?: throw IllegalStateException("This download no longer exists.")
            if (job.localUri.isBlank()) throw IllegalStateException("This file is not ready yet.")
            val storedUri = Uri.parse(job.localUri)
            val uri = if (storedUri.scheme == "file") FileProvider.getUriForFile(appContext, appContext.packageName + ".fileprovider", File(storedUri.path.orEmpty())) else storedUri
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, job.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            return
        }
        val uri = manager.getUriForDownloadedFile(id) ?: throw IllegalStateException("This file is not ready yet.")
        val mime = preferences.getString(mimeKey(id), "application/octet-stream") ?: "application/octet-stream"
        appContext.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun playableVideo(id: Long): DownloadedVideo {
        if (id >= OWN_ID_BASE) {
            val job = jobs.get(id) ?: throw IllegalStateException("This LowTube download no longer exists.")
            if (job.status != DownloadStatus.SUCCESSFUL || job.audioOnly || job.localUri.isBlank()) {
                throw IllegalStateException("Only completed video downloads can play in LowTube.")
            }
            val video = decodeVideo(job.videoJson)
                ?: throw IllegalStateException("The original video details for this download are unavailable.")
            return DownloadedVideo(video, localVideoSource(job.localUri, job.mimeType))
        }

        if (preferences.getBoolean(audioOnlyKey(id), false)) {
            throw IllegalStateException("Only completed video downloads can play in LowTube.")
        }
        val cursor = manager.query(DownloadManager.Query().setFilterById(id))
            ?: throw IllegalStateException("This download could not be opened.")
        val successful = cursor.use {
            it.moveToFirst() && it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
        }
        if (!successful) throw IllegalStateException("Only completed video downloads can play in LowTube.")
        val video = storedLegacyVideo(id)
            ?: throw IllegalStateException("The original video details for this download are unavailable.")
        val uri = manager.getUriForDownloadedFile(id)?.toString()
            ?: throw IllegalStateException("This downloaded file is no longer available.")
        val mimeType = preferences.getString(mimeKey(id), "application/octet-stream").orEmpty()
        return DownloadedVideo(video, localVideoSource(uri, mimeType))
    }

    fun playableAudio(id: Long): LocalAudioTrack {
        if (id >= OWN_ID_BASE) {
            val job = jobs.get(id) ?: throw IllegalStateException("This LowTube download no longer exists.")
            if (job.status != DownloadStatus.SUCCESSFUL || !job.audioOnly || job.localUri.isBlank()) {
                throw IllegalStateException("Only completed audio downloads can play in LowTube.")
            }
            return localAudioTrack(job.localUri, videoTitle(job.videoJson), job.mimeType)
        }

        if (!preferences.getBoolean(audioOnlyKey(id), false)) {
            throw IllegalStateException("Only completed audio downloads can play in LowTube.")
        }
        val cursor = manager.query(DownloadManager.Query().setFilterById(id))
            ?: throw IllegalStateException("This download could not be opened.")
        val successful = cursor.use {
            it.moveToFirst() && it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
        }
        if (!successful) throw IllegalStateException("Only completed audio downloads can play in LowTube.")
        val uri = manager.getUriForDownloadedFile(id)?.toString()
            ?: throw IllegalStateException("This downloaded file is no longer available.")
        val mimeType = preferences.getString(mimeKey(id), "application/octet-stream").orEmpty()
        return localAudioTrack(uri, storedLegacyVideo(id)?.title.orEmpty(), mimeType)
    }

    private fun localAudioTrack(rawUri: String, title: String, mimeType: String): LocalAudioTrack {
        require(mimeType.startsWith("audio/", ignoreCase = true)) { "This download is not an audio file." }
        val uri = Uri.parse(rawUri)
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "This downloaded audio has an unsupported location." }
        val readable = runCatching { appContext.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true }.getOrDefault(false)
        require(readable) { "This downloaded audio file is no longer available." }
        return LocalAudioTrack(uri.toString(), title.ifBlank { "Downloaded audio" }.take(512), mimeType.take(128), System.currentTimeMillis())
    }

    private fun localVideoSource(rawUri: String, mimeType: String): LocalVideoSource {
        require(mimeType.startsWith("video/")) { "Only downloaded video files can play in LowTube." }
        val storedUri = Uri.parse(rawUri)
        val playbackUri = when (storedUri.scheme) {
            "content" -> storedUri
            "file" -> {
                val file = File(storedUri.path.orEmpty())
                require(file.isFile) { "This downloaded file is no longer available." }
                FileProvider.getUriForFile(appContext, appContext.packageName + ".fileprovider", file)
            }
            else -> throw IllegalStateException("This downloaded file has an unsupported location.")
        }
        return LocalVideoSource(playbackUri.toString(), mimeType)
    }

    private fun legacyRecords(): List<DownloadRecord> {
        val ids = trackedIds()
        if (ids.isEmpty()) return emptyList()
        val result = mutableListOf<DownloadRecord>()
        val queriedIds = mutableSetOf<Long>()
        ids.chunked(MAX_DIAGNOSTIC_LEGACY_IDS).forEach { chunk ->
            val cursor = manager.query(DownloadManager.Query().setFilterById(*chunk.toLongArray())) ?: return@forEach
            queriedIds += chunk
            cursor.use {
                while (it.moveToNext()) {
                    val id = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                    val thumbnailUrl = storedLegacyVideo(id)?.let(VideoThumbnailPolicy::resolve).orEmpty()
                    result += DownloadRecord(
                        id = id,
                        title = it.getString(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)).orEmpty(),
                        status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                        reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)).toString(),
                        downloadedBytes = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0),
                        totalBytes = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).coerceAtLeast(0),
                        localUri = it.getString(it.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)).orEmpty(),
                        mimeType = preferences.getString(mimeKey(id), "application/octet-stream").orEmpty(),
                        thumbnailUrl = thumbnailUrl,
                    )
                }
            }
        }
        val found = result.map { it.id }.toSet()
        val missing = queriedIds - found
        if (missing.isNotEmpty()) {
            val edit = preferences.edit().putStringSet(KEY_IDS, (ids - missing).map(Long::toString).toSet())
            missing.forEach { edit.remove(videoKey(it)).remove(mimeKey(it)).remove(audioOnlyKey(it)).remove(formatKeyKey(it)) }
            edit.apply()
        }
        return result
    }

    private fun startService() {
        val intent = Intent(appContext, DownloadService::class.java).setAction(DownloadService.ACTION_START)
        if (Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(appContext, intent) else appContext.startService(intent)
    }

    private fun buildFileName(video: VideoItem, option: DownloadFormatOption): String {
        val extension = when {
            option.targetMp3BitrateKbps > 0 -> "mp3"
            option.container == "MKV" -> "mkv"
            option.container == "WebM" -> "webm"
            option.audioOnly && option.stream.mimeType == "audio/mp4" -> "m4a"
            option.audioOnly && option.stream.mimeType == "audio/mpeg" -> "mp3"
            else -> "mp4"
        }
        val safe = video.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().replace(Regex("\\s+"), " ").trimEnd('.', ' ').take(70).ifBlank { "LowTube video" }
        val uniqueTag = UUID.randomUUID().toString().take(8)
        val audioTag = option.audioStream?.itag?.let { "_a$it" }.orEmpty()
        return "LowTube_${safe}_${video.id}_${option.stream.itag}${audioTag}_$uniqueTag.$extension"
    }

    private fun encodeVideo(video: VideoItem) = encodeDownloadVideo(video)
    private fun videoTitle(json: String) = runCatching { JSONObject(json).optString("title", "LowTube download") }.getOrDefault("LowTube download")
    private fun storedLegacyVideo(id: Long): VideoItem? =
        preferences.getString(videoKey(id), null)?.let(::decodeVideo)
    private fun decodeVideo(json: String): VideoItem? = decodeDownloadVideo(json)
    private fun videoKey(id: Long) = "download_video_$id"
    private fun mimeKey(id: Long) = "download_mime_$id"
    private fun audioOnlyKey(id: Long) = "download_audio_only_$id"
    private fun formatKeyKey(id: Long) = "download_format_key_$id"
    private fun trackedIds(): Set<Long> = preferences.getStringSet(KEY_IDS, emptySet()).orEmpty().mapNotNull(String::toLongOrNull).toSet()

    companion object {
        internal fun encodeDownloadVideo(video: VideoItem): String = JSONObject()
            .put("id", video.id)
            .put("title", video.title)
            .put("channel", video.channel)
            .put("channelId", video.channelId)
            .put("published", video.published)
            .put("duration", video.duration)
            .put("kind", video.kind)
            .put("liveStatus", video.liveStatus)
            .put("thumbnailUrl", video.thumbnailUrl)
            .put("url", video.url)
            .put("channelAvatarUrl", video.channelAvatarUrl)
            .toString()

        internal fun decodeDownloadVideo(json: String): VideoItem? = runCatching {
            val root = JSONObject(json)
            val id = (root.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val title = (root.opt("title") as? String)?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val url = (root.opt("url") as? String)?.takeIf { it.isNotBlank() } ?: return@runCatching null
            fun optStringField(key: String, default: String = ""): String =
                (root.opt(key) as? String)?.takeIf { !it.equals("null", ignoreCase = true) } ?: default
            VideoItem(
                id = id,
                title = title,
                channel = optStringField("channel"),
                channelId = optStringField("channelId"),
                published = optStringField("published"),
                duration = optStringField("duration", "—").ifBlank { "—" },
                kind = optStringField("kind", "video").ifBlank { "video" },
                liveStatus = optStringField("liveStatus"),
                thumbnailUrl = optStringField("thumbnailUrl"),
                url = url,
                channelAvatarUrl = optStringField("channelAvatarUrl"),
            )
        }.getOrNull()

        private const val KEY_IDS = "download_manager_ids"
        private const val DEFAULT_PREFERENCES_NAME = "lowtube_downloads"
        private const val OWN_ID_BASE = 1_000_000_000_000L
        private const val MAX_DIAGNOSTIC_LEGACY_IDS = 500
        private val SUPPORTED_MIME_TYPES = setOf("video/mp4", "video/webm", "audio/mp4", "audio/webm", "audio/mpeg")
    }
}
