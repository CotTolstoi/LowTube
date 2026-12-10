package com.lowtube.android.e2e

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.lowtube.android.data.DownloadJobStore
import com.lowtube.android.data.DownloadRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackSession
import com.lowtube.android.data.PlaybackSessionStore
import com.lowtube.android.playback.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/**
 * Reusable Compose UI & Instrumentation opaque-box E2E harness.
 * Uses java.net.ServerSocket and kotlinx.coroutines primitives.
 */
object E2eUiHarness {
    const val MAX_BOUNDED_PLAYBACK_MS = 60_000L

    data class UiHttpRequest(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
        val body: String,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]

        fun queryParam(name: String): String? {
            if (query.isEmpty()) return null
            for (part in query.split('&')) {
                if (part.isEmpty()) continue
                val idx = part.indexOf('=')
                val rawKey = if (idx < 0) part else part.substring(0, idx)
                if (decodeQueryPart(rawKey) == name) {
                    val rawVal = if (idx < 0) "" else part.substring(idx + 1)
                    return decodeQueryPart(rawVal)
                }
            }
            return null
        }

        private fun decodeQueryPart(raw: String): String =
            runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
    }

    data class UiHttpResponse(
        val status: Int = 200,
        val contentType: String = "application/json; charset=utf-8",
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val truncateAfterBytes: Int? = null,
    ) {
        companion object {
            fun json(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                UiHttpResponse(status, "application/json; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun text(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                UiHttpResponse(status, "text/plain; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun html(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                UiHttpResponse(status, "text/html; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun xml(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                UiHttpResponse(status, "application/atom+xml; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun bytes(
                data: ByteArray,
                contentType: String = "application/octet-stream",
                status: Int = 200,
                headers: Map<String, String> = emptyMap(),
                truncateAfterBytes: Int? = null,
            ) = UiHttpResponse(status, contentType, data, headers, truncateAfterBytes)
        }
    }

    private data class RouteKey(val method: String, val path: String)

    /**
     * Concurrent java.net.ServerSocket loopback HTTP server with full Range support and fault injection.
     */
    class UiLoopbackServer : AutoCloseable {
        private val threadSeq = AtomicInteger(1)
        private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "e2e-ui-http-${threadSeq.getAndIncrement()}").apply { isDaemon = true }
        }
        private val serverSocket = ServerSocket(0, 256, InetAddress.getByName("127.0.0.1"))
        private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
        private val acceptThread: Thread
        private val queuedRoutes = ConcurrentHashMap<RouteKey, ConcurrentLinkedQueue<UiHttpResponse>>()
        private val handlers = ConcurrentHashMap<RouteKey, (UiHttpRequest) -> UiHttpResponse>()
        @Volatile
        private var defaultHandler: ((UiHttpRequest) -> UiHttpResponse)? = null

        val recordedRequests = CopyOnWriteArrayList<UiHttpRequest>()
        val port: Int get() = serverSocket.localPort

        init {
            acceptThread = Thread({
                while (!serverSocket.isClosed) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: SocketException) {
                        break
                    } catch (_: IOException) {
                        if (serverSocket.isClosed) break
                        continue
                    }
                    activeSockets.add(client)
                    try {
                        executor.execute { handleClient(client) }
                    } catch (_: RejectedExecutionException) {
                        activeSockets.remove(client)
                        runCatching { client.close() }
                    }
                }
            }, "e2e-ui-http-accept").apply {
                isDaemon = true
                start()
            }
        }

        fun baseUrl(): HttpUrl = "http://127.0.0.1:$port".toHttpUrl()

        fun url(path: String): String {
            val normalized = if (path.startsWith('/')) path else "/$path"
            return "http://127.0.0.1:$port$normalized"
        }

        fun clearRequests() {
            recordedRequests.clear()
        }

        fun enqueue(method: String, path: String, response: UiHttpResponse) {
            val key = RouteKey(method.uppercase(Locale.ROOT), normalizePath(path))
            queuedRoutes.computeIfAbsent(key) { ConcurrentLinkedQueue() }.add(response)
        }

        fun setHandler(method: String, path: String, handler: (UiHttpRequest) -> UiHttpResponse) {
            handlers[RouteKey(method.uppercase(Locale.ROOT), normalizePath(path))] = handler
        }

        fun setDefaultHandler(handler: ((UiHttpRequest) -> UiHttpResponse)?) {
            defaultHandler = handler
        }

        fun serveBytes(
            path: String,
            data: ByteArray,
            contentType: String,
            statusOverride: Int? = null,
            truncateAfterBytes: Int? = null,
        ) {
            val handler: (UiHttpRequest) -> UiHttpResponse = { req ->
                if (statusOverride != null) {
                    UiHttpResponse.text("Status override $statusOverride", status = statusOverride)
                } else {
                    buildRangeResponse(req, data, contentType, truncateAfterBytes)
                }
            }
            setHandler("GET", path, handler)
            setHandler("HEAD", path, handler)
        }

        private fun rangeNotSatisfiable(total: Long): UiHttpResponse = UiHttpResponse(
            status = 416,
            contentType = "text/plain; charset=utf-8",
            body = ByteArray(0),
            headers = mapOf("Content-Range" to "bytes */$total"),
        )

        private fun buildRangeResponse(
            req: UiHttpRequest,
            data: ByteArray,
            contentType: String,
            truncateAfterBytes: Int?,
        ): UiHttpResponse {
            val total = data.size.toLong()
            val rangeHeader = req.header("range")
            if (rangeHeader.isNullOrBlank()) {
                val payload = if (req.method == "HEAD") ByteArray(0) else data
                return UiHttpResponse(
                    status = 200,
                    contentType = contentType,
                    body = payload,
                    headers = mapOf(
                        "Accept-Ranges" to "bytes",
                        "Content-Length" to data.size.toString(),
                    ),
                    truncateAfterBytes = truncateAfterBytes,
                )
            }
            val match = RANGE_REGEX.matchEntire(rangeHeader.trim())
                ?: return rangeNotSatisfiable(total)
            val start = match.groupValues[1].toLongOrNull()
                ?: return rangeNotSatisfiable(total)
            val endToken = match.groupValues[2]
            val rawEnd = if (endToken.isEmpty()) {
                null
            } else {
                endToken.toLongOrNull() ?: return rangeNotSatisfiable(total)
            }
            if (start < 0L || start >= total) {
                return rangeNotSatisfiable(total)
            }
            val end = (rawEnd ?: (total - 1L)).coerceAtMost(total - 1L)
            if (end < start) {
                return rangeNotSatisfiable(total)
            }
            val len = (end - start + 1L).toInt()
            val slice = if (req.method == "HEAD") ByteArray(0) else data.copyOfRange(start.toInt(), end.toInt() + 1)
            return UiHttpResponse(
                status = 206,
                contentType = contentType,
                body = slice,
                headers = mapOf(
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes $start-$end/$total",
                    "Content-Length" to len.toString(),
                ),
                truncateAfterBytes = truncateAfterBytes,
            )
        }

        private fun handleClient(socket: Socket) {
            try {
                socket.use { client ->
                    client.soTimeout = 10_000
                    val input = BufferedInputStream(client.getInputStream())
                    val rawHeader = readHttpHeaderBlock(input) ?: return
                    val lines = rawHeader.split("\r\n")
                    if (lines.isEmpty()) return
                    val requestParts = lines[0].split(' ')
                    if (requestParts.size < 2) return
                    val method = requestParts[0].uppercase(Locale.ROOT)
                    val target = requestParts[1]
                    val qIdx = target.indexOf('?')
                    val path = normalizePath(if (qIdx < 0) target else target.substring(0, qIdx))
                    val query = if (qIdx < 0) "" else target.substring(qIdx + 1)

                    val headers = LinkedHashMap<String, String>()
                    for (i in 1 until lines.size) {
                        val line = lines[i]
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                            val value = line.substring(colon + 1).trim()
                            val prev = headers[key]
                            headers[key] = if (prev == null) value else "$prev, $value"
                        }
                    }
                    val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
                    val bodyBytes = if (isChunked) {
                        readChunkedBody(input)
                    } else {
                        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                        if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
                    }
                    val req = UiHttpRequest(
                        method = method,
                        path = path,
                        query = query,
                        headers = headers,
                        body = String(bodyBytes, StandardCharsets.UTF_8),
                    )
                    recordedRequests.add(req)

                    val key = RouteKey(method, path)
                    val resp = queuedRoutes[key]?.poll()
                        ?: handlers[key]?.invoke(req)
                        ?: defaultHandler?.invoke(req)
                        ?: UiHttpResponse.json("""{"error":"not found"}""", status = 404)

                    writeHttpResponse(client, method, resp)
                }
            } catch (_: IOException) {
                // Client disconnect, read timeout, or server close()
            } finally {
                activeSockets.remove(socket)
            }
        }

        private fun readHttpHeaderBlock(input: BufferedInputStream): String? {
            val out = ArrayList<Byte>(256)
            var prev4 = 0
            while (true) {
                val b = input.read()
                if (b == -1) return null
                out.add(b.toByte())
                prev4 = (prev4 shl 8) or (b and 0xFF)
                if (prev4 == 0x0D0A0D0A) break
                if (out.size > 65_536) return null
            }
            return String(out.toByteArray(), StandardCharsets.US_ASCII)
        }

        private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
            val buf = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val n = input.read(buf, offset, length - offset)
                if (n <= 0) break
                offset += n
            }
            return if (offset == length) buf else buf.copyOf(offset)
        }

        private fun readLineCrlf(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) {
                    return if (buf.size() == 0) null else String(buf.toByteArray(), StandardCharsets.US_ASCII)
                }
                if (b == '\n'.code && prev == '\r'.code) {
                    val raw = buf.toByteArray()
                    return String(raw, 0, (raw.size - 1).coerceAtLeast(0), StandardCharsets.US_ASCII)
                }
                buf.write(b)
                prev = b
                if (buf.size() > 65_536) return null
            }
        }

        private fun readChunkedBody(input: BufferedInputStream): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLineCrlf(input) ?: break
                val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                if (chunkSize < 0) break
                if (chunkSize == 0) {
                    while (true) {
                        val trailer = readLineCrlf(input)
                        if (trailer.isNullOrEmpty()) break
                    }
                    break
                }
                val chunk = readExact(input, chunkSize)
                out.write(chunk)
                if (chunk.size < chunkSize) break
                readLineCrlf(input)
            }
            return out.toByteArray()
        }

        private fun writeHttpResponse(socket: Socket, method: String, resp: UiHttpResponse) {
            val reason = when (resp.status) {
                200 -> "OK"
                204 -> "No Content"
                206 -> "Partial Content"
                304 -> "Not Modified"
                400 -> "Bad Request"
                401 -> "Unauthorized"
                403 -> "Forbidden"
                404 -> "Not Found"
                416 -> "Range Not Satisfiable"
                429 -> "Too Many Requests"
                503 -> "Service Unavailable"
                else -> "Response"
            }
            val noBodyStatus = resp.status in 100..199 || resp.status == 204 || resp.status == 304
            val headerMap = LinkedHashMap<String, String>()
            headerMap["Content-Type"] = resp.contentType
            resp.headers.forEach { (k, v) -> headerMap[k] = v }
            if (noBodyStatus) {
                val clKeys = headerMap.keys.filter { it.equals("Content-Length", ignoreCase = true) }
                clKeys.forEach { headerMap.remove(it) }
            } else if (!headerMap.keys.any { it.equals("Content-Length", ignoreCase = true) }) {
                headerMap["Content-Length"] = resp.body.size.toString()
            }
            headerMap["Connection"] = "close"

            val sb = StringBuilder()
            sb.append("HTTP/1.1 ").append(resp.status).append(' ').append(reason).append("\r\n")
            headerMap.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
            sb.append("\r\n")

            val out = socket.getOutputStream()
            out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
            if (!noBodyStatus && method != "HEAD" && resp.body.isNotEmpty()) {
                val truncate = resp.truncateAfterBytes
                if (truncate != null && truncate in 0 until resp.body.size) {
                    if (truncate > 0) out.write(resp.body, 0, truncate)
                } else {
                    out.write(resp.body)
                }
            }
            out.flush()
        }

        private fun normalizePath(raw: String): String = if (raw.startsWith('/')) raw else "/$raw"

        override fun close() {
            runCatching { serverSocket.close() }
            for (sock in activeSockets) {
                runCatching { sock.close() }
            }
            activeSockets.clear()
            runCatching { acceptThread.join(1_000) }
            runCatching { executor.shutdownNow() }
        }

        companion object {
            private val RANGE_REGEX = Regex("""^bytes=(\d+)-(\d*)$""", RegexOption.IGNORE_CASE)
        }
    }

    class IsolatedLibraryEnv(
        private val context: Context,
        val dbName: String,
        val repository: LocalLibraryRepository,
    ) : AutoCloseable {
        override fun close() {
            runCatching { repository.close() }
            runCatching { context.deleteDatabase(dbName) }
        }
    }

    internal class IsolatedDownloadEnv(
        private val context: Context,
        val dbName: String,
        val prefsName: String,
        val repository: DownloadRepository,
        val jobStore: DownloadJobStore,
    ) : AutoCloseable {
        override fun close() {
            runCatching { repository.close() }
            runCatching { jobStore.close() }
            runCatching { context.deleteDatabase(dbName) }
            runCatching {
                if (Build.VERSION.SDK_INT >= 24) {
                    context.deleteSharedPreferences(prefsName)
                } else {
                    context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
                }
            }
        }
    }

    class SettingsSnapshot private constructor(
        private val prefs: SharedPreferences,
        private val original: Map<String, Any?>,
    ) : AutoCloseable {
        fun restore() {
            val editor = prefs.edit()
            val currentKeys = prefs.all.keys.toSet()
            for (key in currentKeys) {
                if (!original.containsKey(key)) editor.remove(key)
            }
            for ((key, value) in original) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(key, value as Set<String>)
                    null -> editor.remove(key)
                }
            }
            editor.commit()
        }

        override fun close() = restore()

        companion object {
            fun captureAndApply(
                context: Context,
                prefsName: String = "lowtube_settings",
                apply: SharedPreferences.Editor.() -> Unit = {},
            ): SettingsSnapshot {
                val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                val snapshot = LinkedHashMap<String, Any?>()
                prefs.all.forEach { (k, v) ->
                    snapshot[k] = if (v is Set<*>) v.toSet() else v
                }
                prefs.edit().apply(apply).commit()
                return SettingsSnapshot(prefs, snapshot)
            }
        }
    }

    class PlaybackSessionSnapshot private constructor(
        private val store: PlaybackSessionStore,
        private val previous: PlaybackSession?,
    ) : AutoCloseable {
        fun restore() {
            if (previous == null) {
                store.clear()
            } else {
                store.save(previous.video, previous.queueRowId, previous.localAudioTrack, previous.localVideoSource)
            }
        }

        override fun close() = restore()

        companion object {
            fun captureAndClear(context: Context): PlaybackSessionSnapshot {
                val store = PlaybackSessionStore(context)
                val previous = store.load()
                store.clear()
                return PlaybackSessionSnapshot(store, previous)
            }
        }
    }

    data class StagedMedia(
        val file: File,
        val contentUri: Uri,
        val bytes: ByteArray,
        val mimeType: String,
        val fileUri: Uri = Uri.fromFile(file),
    ) : AutoCloseable {
        override fun close() {
            runCatching { file.delete() }
        }
    }

    private fun resolveAppContext(context: Context): Context =
        if (context.packageName.endsWith(".test")) {
            InstrumentationRegistry.getInstrumentation().targetContext
        } else {
            context.applicationContext ?: context
        }

    fun openLibrary(context: Context, prefix: String = "e2e-lib"): IsolatedLibraryEnv {
        val dbName = "$prefix-${UUID.randomUUID()}.db"
        return IsolatedLibraryEnv(context, dbName, LocalLibraryRepository(context, dbName))
    }

    internal fun openDownloads(context: Context, prefix: String = "e2e-dl"): IsolatedDownloadEnv {
        val dbName = "$prefix-${UUID.randomUUID()}.db"
        val prefsName = "lowtube_downloads_$dbName"
        return IsolatedDownloadEnv(
            context = context,
            dbName = dbName,
            prefsName = prefsName,
            repository = DownloadRepository(context, dbName),
            jobStore = DownloadJobStore(context, dbName),
        )
    }

    fun clearSearchHistory(context: Context, prefsName: String = "lowtube_search_history") {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
    }

    fun str(context: Context, @StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    fun waitForTag(rule: ComposeTestRule, tag: String, timeoutMs: Long = 10_000L) {
        rule.waitUntil(timeoutMs) {
            rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    fun waitForText(
        rule: ComposeTestRule,
        text: String,
        substring: Boolean = false,
        ignoreCase: Boolean = false,
        timeoutMs: Long = 10_000L,
    ) {
        rule.waitUntil(timeoutMs) {
            rule.onAllNodesWithText(text, substring = substring, ignoreCase = ignoreCase).fetchSemanticsNodes().isNotEmpty()
        }
    }

    fun clickText(rule: ComposeTestRule, text: String, timeoutMs: Long = 10_000L) {
        waitForText(rule, text, timeoutMs = timeoutMs)
        rule.onNodeWithText(text).performClick()
    }

    fun clickTag(rule: ComposeTestRule, tag: String, timeoutMs: Long = 10_000L) {
        waitForTag(rule, tag, timeoutMs = timeoutMs)
        rule.onNodeWithTag(tag, useUnmergedTree = true).performClick()
    }

    fun assertNoEqualizerUi(rule: ComposeTestRule) {
        val eqRegex = Regex("""(?i)\b(equalizer|eq|еквалайзер|эквалайзер)\b""")
        val matcher = SemanticsMatcher("No Equalizer or EQ token") { node ->
            val texts = node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
                .joinToString(" ") { it.text }
            val desc = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                .joinToString(" ")
            eqRegex.containsMatchIn(texts) || eqRegex.containsMatchIn(desc)
        }
        val matches = rule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("Android UI must never expose Equalizer/EQ controls, found ${matches.size}", matches.isEmpty())
    }

    fun stageAssetFixture(
        context: Context,
        assetName: String = "webm_vp8_vorbis.webm",
        mimeType: String = "video/webm",
    ): StagedMedia {
        val targetContext = resolveAppContext(context)
        val assetPath = "com/lowtube/android/downloads/$assetName"
        val bytes = runCatching {
            InstrumentationRegistry.getInstrumentation().context.assets.open(assetPath).use { it.readBytes() }
        }.getOrElse {
            targetContext.assets.open(assetPath).use { it.readBytes() }
        }
        val outFile = File(targetContext.cacheDir, "e2e-${UUID.randomUUID()}-$assetName")
        FileOutputStream(outFile).use { it.write(bytes) }
        val uri = FileProvider.getUriForFile(targetContext, "${targetContext.packageName}.fileprovider", outFile)
        return StagedMedia(outFile, uri, bytes, mimeType, Uri.fromFile(outFile))
    }

    fun stageWaveFixture(
        context: Context,
        durationSeconds: Int = 8,
        sampleRate: Int = 8_000,
    ): StagedMedia {
        val targetContext = resolveAppContext(context)
        val safeDuration = durationSeconds.coerceAtLeast(8)
        val numSamples = safeDuration * sampleRate
        val dataBytes = numSamples * 2
        val totalBytes = 44 + dataBytes
        val pcm = ByteArray(totalBytes)
        fun putIntLE(offset: Int, value: Int) {
            pcm[offset] = (value and 0xFF).toByte()
            pcm[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            pcm[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            pcm[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }
        fun putShortLE(offset: Int, value: Int) {
            pcm[offset] = (value and 0xFF).toByte()
            pcm[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(pcm, 0)
        putIntLE(4, 36 + dataBytes)
        "WAVEfmt ".toByteArray(Charsets.US_ASCII).copyInto(pcm, 8)
        putIntLE(16, 16)
        putShortLE(20, 1)
        putShortLE(22, 1)
        putIntLE(24, sampleRate)
        putIntLE(28, sampleRate * 2)
        putShortLE(32, 2)
        putShortLE(34, 16)
        "data".toByteArray(Charsets.US_ASCII).copyInto(pcm, 36)
        putIntLE(40, dataBytes)
        for (i in 0 until numSamples) {
            val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 6_000.0).toInt().coerceIn(-32768, 32767)
            putShortLE(44 + i * 2, sample)
        }
        val outFile = File(targetContext.cacheDir, "e2e-${UUID.randomUUID()}.wav")
        FileOutputStream(outFile).use { it.write(pcm) }
        val uri = FileProvider.getUriForFile(targetContext, "${targetContext.packageName}.fileprovider", outFile)
        return StagedMedia(outFile, uri, pcm, "audio/wav", Uri.fromFile(outFile))
    }

    suspend fun <T> withPlaybackController(
        context: Context,
        timeoutMs: Long = 20_000L,
        block: suspend (MediaController) -> T,
    ): T {
        val future = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        ).buildAsync()
        var controller: MediaController? = null
        return try {
            controller = withContext(Dispatchers.Main.immediate) {
                withTimeout(timeoutMs) {
                    while (!future.isDone) delay(50)
                    future.get()
                }
            }
            block(controller)
        } finally {
            withContext(Dispatchers.Main.immediate + NonCancellable) {
                val active = controller
                    ?: if (future.isDone && !future.isCancelled) runCatching { future.get() }.getOrNull() else null
                if (active != null) {
                    runCatching { active.pause() }
                    runCatching { active.stop() }
                    runCatching { active.clearMediaItems() }
                }
                runCatching { MediaController.releaseFuture(future) }
            }
        }
    }

    suspend fun assertBoundedPlaybackAdvances(
        controller: MediaController,
        minAdvanceMs: Long = 500L,
        maxPositionMs: Long = MAX_BOUNDED_PLAYBACK_MS,
        timeoutMs: Long = 15_000L,
    ): Long {
        val boundedMax = maxPositionMs.coerceAtMost(MAX_BOUNDED_PLAYBACK_MS)
        return withTimeout(timeoutMs) {
            var startPos = -1L
            while (true) {
                val snapshot = withContext(Dispatchers.Main.immediate) {
                    val err = controller.playerError
                    if (err != null) fail("Playback error: ${err.message}")
                    val state = controller.playbackState
                    if (state == Player.STATE_ENDED) fail("Bounded playback check must never reach STATE_ENDED")
                    val pos = controller.currentPosition
                    if (startPos < 0L) startPos = pos
                    assertTrue("Bounded playback exceeded ${boundedMax}ms (pos=$pos)", pos < boundedMax)
                    Triple(controller.isPlaying, pos, state)
                }
                if (snapshot.first && (snapshot.second - startPos) >= minAdvanceMs && snapshot.second > startPos) {
                    withContext(Dispatchers.Main.immediate) {
                        controller.pause()
                        assertTrue(
                            "Playback must not be at STATE_ENDED on pause",
                            controller.playbackState != Player.STATE_ENDED,
                        )
                        assertTrue(
                            "Playback position exceeded limit on pause",
                            controller.currentPosition < boundedMax,
                        )
                    }
                    return@withTimeout snapshot.second
                }
                delay(50)
            }
            @Suppress("UNREACHABLE_CODE")
            0L
        }
    }
}
