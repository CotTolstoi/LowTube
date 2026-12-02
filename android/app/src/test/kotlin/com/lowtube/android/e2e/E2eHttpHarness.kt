package com.lowtube.android.e2e

import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.YouTubeSubscription
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JDK ServerSocket loopback HTTP server & fixture builder for opaque-box JVM E2E tests.
 * Zero android / org-json dependencies and zero live credentials.
 */
class E2eHttpHarness : AutoCloseable {
    data class RecordedRequest(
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

    data class MockResponse(
        val status: Int = 200,
        val contentType: String = "application/json; charset=utf-8",
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val truncateAfterBytes: Int? = null,
    ) {
        companion object {
            fun json(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                MockResponse(status, "application/json; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun text(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                MockResponse(status, "text/plain; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun html(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                MockResponse(status, "text/html; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun xml(body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
                MockResponse(status, "application/atom+xml; charset=utf-8", body.toByteArray(Charsets.UTF_8), headers)

            fun bytes(
                data: ByteArray,
                contentType: String = "application/octet-stream",
                status: Int = 200,
                headers: Map<String, String> = emptyMap(),
                truncateAfterBytes: Int? = null,
            ) = MockResponse(status, contentType, data, headers, truncateAfterBytes)

            fun empty(status: Int = 204, headers: Map<String, String> = emptyMap()) =
                MockResponse(status, "text/plain; charset=utf-8", ByteArray(0), headers)
        }
    }

    private data class RouteKey(val method: String, val path: String)

    private val threadSeq = AtomicInteger(1)
    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "e2e-http-${threadSeq.getAndIncrement()}").apply { isDaemon = true }
    }
    private val serverSocket = ServerSocket(0, 256, InetAddress.getByName("127.0.0.1"))
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val acceptThread: Thread

    val recordedRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val queuedRoutes = ConcurrentHashMap<RouteKey, ConcurrentLinkedQueue<MockResponse>>()
    private val handlers = ConcurrentHashMap<RouteKey, (RecordedRequest) -> MockResponse>()
    @Volatile
    private var defaultHandler: ((RecordedRequest) -> MockResponse)? = null
    @Volatile
    private var authValidator: ((RecordedRequest) -> MockResponse?)? = null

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
        }, "e2e-http-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun baseUrl(): HttpUrl = "http://127.0.0.1:$port".toHttpUrl()

    fun url(path: String): String {
        val normalized = normalizePath(path)
        return "http://127.0.0.1:$port$normalized"
    }

    fun clearRequests() {
        recordedRequests.clear()
    }

    fun requestsFor(path: String): List<RecordedRequest> {
        val normalized = normalizePath(path)
        return recordedRequests.filter { it.path == normalized }
    }

    fun lastRequest(path: String? = null): RecordedRequest? {
        if (path == null) return recordedRequests.lastOrNull()
        val normalized = normalizePath(path)
        return recordedRequests.lastOrNull { it.path == normalized }
    }

    fun enqueue(method: String, path: String, response: MockResponse) {
        val key = RouteKey(method.uppercase(Locale.ROOT), normalizePath(path))
        queuedRoutes.computeIfAbsent(key) { ConcurrentLinkedQueue() }.add(response)
    }

    fun enqueueJson(
        method: String,
        path: String,
        body: String,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
    ) {
        enqueue(method, path, MockResponse.json(body, status, headers))
    }

    fun setHandler(method: String, path: String, handler: (RecordedRequest) -> MockResponse) {
        handlers[RouteKey(method.uppercase(Locale.ROOT), normalizePath(path))] = handler
    }

    fun setDefaultHandler(handler: ((RecordedRequest) -> MockResponse)?) {
        defaultHandler = handler
    }

    fun setAuthValidator(validator: ((RecordedRequest) -> MockResponse?)?) {
        authValidator = validator
    }

    fun requireBearerToken(expectedToken: String, exemptPaths: Set<String> = emptySet()) {
        val normalizedExempt = exemptPaths.mapTo(HashSet()) { normalizePath(it) }
        setAuthValidator { req ->
            if (req.path in normalizedExempt) return@setAuthValidator null
            val auth = req.header("authorization")
            if (auth == "Bearer $expectedToken") null
            else MockResponse.json(E2eFixtures.apiErrorJson("authError", "Invalid Credentials"), 401)
        }
    }

    fun requireSapisidAuth(
        sapisid: String,
        origin: String = "https://www.youtube.com",
        exemptPaths: Set<String> = emptySet(),
    ) {
        val normalizedExempt = exemptPaths.mapTo(HashSet()) { normalizePath(it) }
        setAuthValidator { req ->
            if (req.path in normalizedExempt) return@setAuthValidator null
            val auth = req.header("authorization")
            val cookies = parseCookies(req.header("cookie").orEmpty())
            val authorized = SAPISID_COOKIE_SCHEMES.any { (cookieName, scheme) ->
                cookies[cookieName] == sapisid &&
                    E2eFixtures.verifySapisidScheme(auth, sapisid, origin, scheme)
            }
            if (authorized) null
            else MockResponse.json(E2eFixtures.apiErrorJson("unauthorized", "Session expired"), 401)
        }
    }

    private fun parseCookies(cookieHeader: String): Map<String, String> {
        if (cookieHeader.isBlank()) return emptyMap()
        val parsed = LinkedHashMap<String, String>()
        for (segment in cookieHeader.split(';')) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) continue
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val name = trimmed.substring(0, eq).trim()
            val value = trimmed.substring(eq + 1).trim()
            parsed.putIfAbsent(name, value)
        }
        return parsed
    }

    fun enqueueUnauthorized(method: String, path: String, reason: String = "authError") {
        enqueueJson(method, path, E2eFixtures.apiErrorJson(reason, "Unauthorized"), status = 401)
    }

    fun enqueueForbidden(method: String, path: String, reason: String = "forbidden") {
        enqueueJson(method, path, E2eFixtures.apiErrorJson(reason, "Forbidden"), status = 403)
    }

    fun enqueueRateLimited(method: String, path: String, retryAfterHeader: String = "15") {
        enqueueJson(
            method,
            path,
            E2eFixtures.apiErrorJson("rateLimitExceeded", "Too many requests"),
            status = 429,
            headers = mapOf("Retry-After" to retryAfterHeader),
        )
    }

    fun enqueueServiceUnavailable(method: String, path: String, retryAfterHeader: String? = "5") {
        val headers = if (retryAfterHeader != null) mapOf("Retry-After" to retryAfterHeader) else emptyMap()
        enqueueJson(
            method,
            path,
            E2eFixtures.apiErrorJson("backendError", "Service unavailable"),
            status = 503,
            headers = headers,
        )
    }

    fun mountMediaRangeRoute(
        path: String = "/videoplayback",
        data: ByteArray,
        contentType: String = "video/mp4",
        maxRangeBytes: Long = 1_048_576L,
        statusOverride: Int? = null,
        truncateAfterBytes: Int? = null,
    ) {
        val handler: (RecordedRequest) -> MockResponse = { req ->
            if (statusOverride != null) {
                MockResponse.text("Override status $statusOverride", status = statusOverride)
            } else {
                serveByteRange(req, data, contentType, maxRangeBytes, truncateAfterBytes)
            }
        }
        setHandler("GET", path, handler)
        setHandler("HEAD", path, handler)
    }

    private fun rangeNotSatisfiable(total: Long): MockResponse = MockResponse(
        status = 416,
        contentType = "text/plain; charset=utf-8",
        body = ByteArray(0),
        headers = mapOf("Content-Range" to "bytes */$total"),
    )

    private fun serveByteRange(
        req: RecordedRequest,
        data: ByteArray,
        contentType: String,
        maxRangeBytes: Long,
        truncateAfterBytes: Int?,
    ): MockResponse {
        val total = data.size.toLong()
        val rangeHeader = req.header("range")
        if (rangeHeader.isNullOrBlank()) {
            val payload = if (req.method == "HEAD") ByteArray(0) else data
            return MockResponse(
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
        val requestedSize = end - start + 1L
        if (maxRangeBytes > 0L && requestedSize > maxRangeBytes) {
            return MockResponse.text("Range exceeds $maxRangeBytes bytes", status = 403)
        }
        val slice = if (req.method == "HEAD") ByteArray(0) else data.copyOfRange(start.toInt(), end.toInt() + 1)
        return MockResponse(
            status = 206,
            contentType = contentType,
            body = slice,
            headers = mapOf(
                "Accept-Ranges" to "bytes",
                "Content-Range" to "bytes $start-$end/$total",
                "Content-Length" to requestedSize.toString(),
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
                val rawPath = if (qIdx < 0) target else target.substring(0, qIdx)
                val path = normalizePath(rawPath)
                val query = if (qIdx < 0) "" else target.substring(qIdx + 1)

                val headerMap = LinkedHashMap<String, String>()
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val value = line.substring(colon + 1).trim()
                        val prev = headerMap[key]
                        headerMap[key] = if (prev == null) value else "$prev, $value"
                    }
                }

                val isChunked = headerMap["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
                val bodyBytes = if (isChunked) {
                    readChunkedBody(input)
                } else {
                    val contentLength = headerMap["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
                }

                val recorded = RecordedRequest(
                    method = method,
                    path = path,
                    query = query,
                    headers = headerMap,
                    body = String(bodyBytes, Charsets.UTF_8),
                )
                recordedRequests.add(recorded)

                val key = RouteKey(method, path)
                val response = authValidator?.invoke(recorded)
                    ?: queuedRoutes[key]?.poll()
                    ?: handlers[key]?.invoke(recorded)
                    ?: defaultHandler?.invoke(recorded)
                    ?: MockResponse.json("""{"error":"no route for $method $path"}""", status = 404)

                writeResponse(client, method, response)
            }
        } catch (_: IOException) {
            // Client disconnect, read timeout, or server close()
        } finally {
            activeSockets.remove(socket)
        }
    }

    private fun readHttpHeaderBlock(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream(256)
        var prev4 = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            prev4 = (prev4 shl 8) or (b and 0xFF)
            if (prev4 == 0x0D0A0D0A) break
            if (out.size() > 65_536) return null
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

    private fun writeResponse(socket: Socket, method: String, response: MockResponse) {
        val reason = when (response.status) {
            200 -> "OK"
            201 -> "Created"
            204 -> "No Content"
            206 -> "Partial Content"
            302 -> "Found"
            304 -> "Not Modified"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            416 -> "Range Not Satisfiable"
            429 -> "Too Many Requests"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Response"
        }
        val noBodyStatus = response.status in 100..199 || response.status == 204 || response.status == 304
        val headerMap = LinkedHashMap<String, String>()
        headerMap["Content-Type"] = response.contentType
        response.headers.forEach { (k, v) -> headerMap[k] = v }
        if (noBodyStatus) {
            val clKeys = headerMap.keys.filter { it.equals("Content-Length", ignoreCase = true) }
            clKeys.forEach { headerMap.remove(it) }
        } else if (!headerMap.keys.any { it.equals("Content-Length", ignoreCase = true) }) {
            headerMap["Content-Length"] = response.body.size.toString()
        }
        headerMap["Connection"] = "close"

        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(response.status).append(' ').append(reason).append("\r\n")
        headerMap.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")

        val out = socket.getOutputStream()
        out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        if (!noBodyStatus && method != "HEAD" && response.body.isNotEmpty()) {
            val truncate = response.truncateAfterBytes
            if (truncate != null && truncate in 0 until response.body.size) {
                if (truncate > 0) out.write(response.body, 0, truncate)
            } else {
                out.write(response.body)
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
        private val SAPISID_COOKIE_SCHEMES = listOf(
            "SAPISID" to "SAPISIDHASH",
            "__Secure-1PAPISID" to "SAPISID1PHASH",
            "__Secure-3PAPISID" to "SAPISID3PHASH",
        )
    }
}

/**
 * Pure-Kotlin JSON/XML/HTML/Cookie/SAPISIDHASH fixture builders without org.json or android.*.
 */
object E2eFixtures {
    data class PlaylistItemFixture(
        val playlistItemId: String,
        val videoId: String,
        val title: String,
        val position: Int,
        val channelTitle: String = "Test Channel",
        val channelId: String = "UC1234567890123456789012",
        val omitResourceId: Boolean = false,
    )

    fun jsonEscape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun apiErrorJson(reason: String, message: String = reason): String =
        """{"error":{"code":400,"message":"${jsonEscape(message)}","errors":[{"reason":"${jsonEscape(reason)}","message":"${jsonEscape(message)}"}]}}"""

    fun userInfoJson(
        sub: String = "sub-e2e-001",
        email: String = "e2e-user@example.com",
        name: String = "E2E Tester",
        picture: String = "https://lh3.googleusercontent.com/a/e2e-avatar",
        verified: Boolean = true,
    ): String =
        """{"sub":"${jsonEscape(sub)}","email":"${jsonEscape(email)}","name":"${jsonEscape(name)}","picture":"${jsonEscape(picture)}","email_verified":$verified}"""

    fun subscriptionsPageJson(
        channels: List<Pair<String, String>>,
        nextPageToken: String? = null,
    ): String {
        val items = channels.mapIndexed { idx, (channelId, title) ->
            """{"id":"sub-${idx + 1}","snippet":{"title":"${jsonEscape(title)}","resourceId":{"kind":"youtube#channel","channelId":"${jsonEscape(channelId)}"}}}"""
        }.joinToString(",")
        val next = nextPageToken?.let { ""","nextPageToken":"${jsonEscape(it)}"""" }.orEmpty()
        return """{"items":[$items]$next}"""
    }

    fun playlistsPageJson(
        playlists: List<YouTubePlaylist>,
        nextPageToken: String? = null,
    ): String {
        val items = playlists.joinToString(",") { pl ->
            """{"id":"${jsonEscape(pl.id)}","snippet":{"title":"${jsonEscape(pl.title)}","description":"${jsonEscape(pl.description)}","defaultLanguage":"${jsonEscape(pl.defaultLanguage)}"},"contentDetails":{"itemCount":${pl.videoCount}},"status":{"privacyStatus":"${jsonEscape(pl.privacyStatus.ifBlank { "private" })}","podcastStatus":"${jsonEscape(pl.podcastStatus)}"}}"""
        }
        val next = nextPageToken?.let { ""","nextPageToken":"${jsonEscape(it)}"""" }.orEmpty()
        return """{"items":[$items]$next}"""
    }

    fun playlistCreatedJson(
        id: String,
        title: String,
        privacyStatus: String = "private",
    ): String =
        """{"id":"${jsonEscape(id)}","snippet":{"title":"${jsonEscape(title)}"},"contentDetails":{"itemCount":0},"status":{"privacyStatus":"${jsonEscape(privacyStatus)}"}}"""

    fun playlistItemsPageJson(
        items: List<PlaylistItemFixture>,
        nextPageToken: String? = null,
    ): String {
        val entries = items.joinToString(",") { item ->
            val resourceJson = if (item.omitResourceId) {
                ""
            } else {
                ""","resourceId":{"kind":"youtube#video","videoId":"${jsonEscape(item.videoId)}"}"""
            }
            """{"id":"${jsonEscape(item.playlistItemId)}","snippet":{"title":"${jsonEscape(item.title)}","position":${item.position},"videoOwnerChannelTitle":"${jsonEscape(item.channelTitle)}","videoOwnerChannelId":"${jsonEscape(item.channelId)}"$resourceJson}}"""
        }
        val next = nextPageToken?.let { ""","nextPageToken":"${jsonEscape(it)}"""" }.orEmpty()
        return """{"items":[$entries]$next}"""
    }

    fun getRatingJson(videoId: String, rating: String = "none"): String =
        """{"items":[{"videoId":"${jsonEscape(videoId)}","rating":"${jsonEscape(rating)}"}]}"""

    fun commentThreadJson(id: String, videoId: String, text: String): String =
        """{"id":"${jsonEscape(id)}","snippet":{"videoId":"${jsonEscape(videoId)}","topLevelComment":{"id":"${jsonEscape(id)}","snippet":{"textOriginal":"${jsonEscape(text)}"}}}}"""

    fun commentReplyJson(id: String, parentId: String, text: String): String =
        """{"id":"${jsonEscape(id)}","snippet":{"parentId":"${jsonEscape(parentId)}","textOriginal":"${jsonEscape(text)}"}}"""

    fun ytcfgHtml(
        loggedIn: Boolean = true,
        apiKey: String = "AIza0123456789abcdefghijklmnopqrstuv",
        clientVersion: String = "2.20261119.01.00",
        visitorData: String = "visitor-e2e-001",
        sessionIndex: String = "0",
        sts: Int = 19000,
    ): String {
        val payload = """{"INNERTUBE_CLIENT_VERSION":"${jsonEscape(clientVersion)}","INNERTUBE_API_KEY":"${jsonEscape(apiKey)}","VISITOR_DATA":"${jsonEscape(visitorData)}","SESSION_INDEX":"${jsonEscape(sessionIndex)}","STS":$sts,"LOGGED_IN":$loggedIn}"""
            .replace("</", "<\\/")
        return """<!DOCTYPE html><html><head><script>ytcfg.set($payload);</script></head><body></body></html>"""
    }

    fun watchHtml(
        videoId: String,
        title: String = "E2E Watch Fixture",
        streamUrl: String = "https://rr1.googlevideo.com/videoplayback?id=$videoId",
        captionUrl: String? = null,
    ): String {
        val playerJson = innerTubePlayerJson(videoId, title, streamUrl, captionUrl = captionUrl)
            .replace("</", "<\\/")
        return """<!DOCTYPE html><html><head><script>var ytInitialPlayerResponse = $playerJson;</script></head><body></body></html>"""
    }

    fun innerTubePlayerJson(
        videoId: String,
        title: String = "E2E Player Fixture",
        streamUrl: String = "https://rr1.googlevideo.com/videoplayback?id=$videoId",
        playabilityStatus: String = "OK",
        durationSeconds: Int = 180,
        captionUrl: String? = null,
    ): String {
        val captionsJson = if (captionUrl != null) {
            ""","captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[{"baseUrl":"${jsonEscape(captionUrl)}","name":{"simpleText":"English"},"languageCode":"en","kind":"asr"}]}}"""
        } else {
            ""
        }
        return """{"playabilityStatus":{"status":"${jsonEscape(playabilityStatus)}"},"videoDetails":{"videoId":"${jsonEscape(videoId)}","title":"${jsonEscape(title)}","lengthSeconds":"$durationSeconds","channelId":"UC1234567890123456789012","author":"E2E Channel"},"streamingData":{"formats":[{"itag":18,"url":"${jsonEscape(streamUrl)}","mimeType":"video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"","bitrate":650000,"width":640,"height":360,"fps":30}],"adaptiveFormats":[{"itag":137,"url":"${jsonEscape(streamUrl)}","mimeType":"video/mp4; codecs=\"avc1.640028\"","bitrate":2400000,"width":1920,"height":1080,"fps":30},{"itag":140,"url":"${jsonEscape(streamUrl)}&audio=1","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":128000,"audioQuality":"AUDIO_QUALITY_MEDIUM"}]}$captionsJson}"""
    }

    fun innerTubeSearchJson(videos: List<VideoItem>, continuation: String? = null): String {
        val renderers = buildList {
            videos.forEach { add(videoRendererJson(it)) }
            if (continuation != null) add(continuationRendererJson(continuation))
        }.joinToString(",")
        return """{"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[$renderers]}}]}}}}}"""
    }

    fun innerTubeBrowseJson(
        videos: List<VideoItem>,
        continuation: String? = null,
        channelHeader: ChannelHeader? = null,
        playlists: List<YouTubePlaylist> = emptyList(),
        channels: List<YouTubeSubscription> = emptyList(),
    ): String {
        val renderers = buildList {
            videos.forEach { add(videoRendererJson(it)) }
            playlists.forEach { pl ->
                add("""{"playlistRenderer":{"playlistId":"${jsonEscape(pl.id)}","title":{"simpleText":"${jsonEscape(pl.title)}"},"videoCount":"${pl.videoCount}"}}""")
            }
            channels.forEach { ch ->
                add("""{"channelRenderer":{"channelId":"${jsonEscape(ch.channelId)}","title":{"simpleText":"${jsonEscape(ch.title)}"}}}""")
            }
            if (continuation != null) add(continuationRendererJson(continuation))
        }.joinToString(",")
        val headerJson = channelHeader?.let { hdr ->
            ""","header":{"c4TabbedHeaderRenderer":{"channelId":"${jsonEscape(hdr.channelId)}","title":"${jsonEscape(hdr.title)}","subscriberCountText":{"simpleText":"${jsonEscape(hdr.subscriberCountText)}"}}}"""
        }.orEmpty()
        return """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[$renderers]}}]}}}}]}}$headerJson}"""
    }

    fun innerTubeResolveChannelJson(
        channelId: String,
        canonicalUrl: String = "https://www.youtube.com/channel/$channelId",
    ): String =
        """{"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"${jsonEscape(canonicalUrl)}"}}}"""

    fun innerTubeChannelTabsJson(
        channelId: String,
        title: String,
        homeItems: List<VideoItem>,
        subscriberCountText: String = "100K",
    ): String {
        val itemsJson = homeItems.joinToString(",") { videoRendererJson(it) }
        val basePath = "/channel/${jsonEscape(channelId)}"
        return """{"header":{"c4TabbedHeaderRenderer":{"channelId":"${jsonEscape(channelId)}","title":"${jsonEscape(title)}","subscriberCountText":{"simpleText":"${jsonEscape(subscriberCountText)}"}}},"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"title":"Home","selected":true,"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"$basePath/featured"}},"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"shelfRenderer":{"title":{"simpleText":"Videos"},"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"$basePath/videos"}},"content":{"horizontalListRenderer":{"items":[$itemsJson]}}}}]}}]}}}},{"tabRenderer":{"title":"Videos","selected":false,"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"$basePath/videos"}}}},{"tabRenderer":{"title":"Shorts","selected":false,"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"$basePath/shorts"}}}},{"tabRenderer":{"title":"Live","selected":false,"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"$basePath/streams"}}}},{"tabRenderer":{"title":"Playlists","selected":false,"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"$basePath/playlists"}}}},{"tabRenderer":{"title":"About","selected":false,"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"$basePath/about"}}}}]}}}"""
    }

    fun innerTubeChannelAboutJson(
        channelId: String,
        title: String,
        description: String,
        country: String = "Ukraine",
        joinedDateText: String = "Joined Jan 1, 2020",
        viewCountText: String = "1,234,567 views",
        videoCountText: String = "42 videos",
        linkTitle: String = "Website",
        linkUrl: String = "https://example.org",
    ): String {
        val encodedRedirect = "https://www.youtube.com/redirect?q=${java.net.URLEncoder.encode(linkUrl, "UTF-8")}"
        return """{"header":{"c4TabbedHeaderRenderer":{"channelId":"${jsonEscape(channelId)}","title":"${jsonEscape(title)}"}},"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"title":"About","selected":true,"endpoint":{"browseEndpoint":{"browseId":"${jsonEscape(channelId)}","canonicalBaseUrl":"/channel/${jsonEscape(channelId)}/about"}},"content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"channelAboutFullMetadataRenderer":{"description":{"simpleText":"${jsonEscape(description)}"},"country":{"simpleText":"${jsonEscape(country)}"},"joinedDateText":{"simpleText":"${jsonEscape(joinedDateText)}"},"viewCountText":{"simpleText":"${jsonEscape(viewCountText)}"},"videoCountText":{"simpleText":"${jsonEscape(videoCountText)}"},"canonicalChannelUrl":"https://www.youtube.com/channel/${jsonEscape(channelId)}","primaryLinks":[{"title":{"simpleText":"${jsonEscape(linkTitle)}"},"navigationEndpoint":{"urlEndpoint":{"url":"${jsonEscape(encodedRedirect)}"}}}]}}]}}]}}}}]}}}"""
    }

    fun innerTubeNextJson(
        videoId: String,
        upNext: List<VideoItem> = emptyList(),
        currentLikeStatus: String = "INDIFFERENT",
    ): String {
        val results = upNext.joinToString(",") { videoRendererJson(it) }
        return """{"currentVideoEndpoint":{"watchEndpoint":{"videoId":"${jsonEscape(videoId)}"}},"frameworkUpdates":{"entityBatchUpdate":{"mutations":[{"payload":{"likeStatusEntity":{"likeStatus":"${jsonEscape(currentLikeStatus)}"}}}]}},"contents":{"twoColumnWatchNextResults":{"secondaryResults":{"secondaryResults":{"results":[$results]}}}}}"""
    }

    fun innerTubeStatusOkJson(action: String = "OK"): String =
        """{"responseContext":{},"status":"${jsonEscape(action)}"}"""

    fun searchSuggestJson(query: String, suggestions: List<String>): String {
        val listJson = suggestions.joinToString(",") { "\"${jsonEscape(it)}\"" }
        return """["${jsonEscape(query)}",[${listJson}]]"""
    }

    fun atomFeedXml(channelId: String, channelTitle: String, entries: List<VideoItem>): String {
        val entriesXml = entries.joinToString("\n") { v ->
            val published = v.published.ifBlank { "2026-11-20T12:00:00+00:00" }
            """  <entry>
    <id>yt:video:${xmlEscape(v.id)}</id>
    <yt:videoId>${xmlEscape(v.id)}</yt:videoId>
    <yt:channelId>${xmlEscape(channelId)}</yt:channelId>
    <title>${xmlEscape(v.title)}</title>
    <link rel="alternate" href="https://www.youtube.com/watch?v=${xmlEscape(v.id)}"/>
    <author><name>${xmlEscape(channelTitle)}</name></author>
    <published>${xmlEscape(published)}</published>
  </entry>"""
        }
        return """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns="http://www.w3.org/2005/Atom">
  <yt:channelId>${xmlEscape(channelId)}</yt:channelId>
  <title>${xmlEscape(channelTitle)}</title>
$entriesXml
</feed>"""
    }

    fun netscapeCookiesTxt(
        sapisid: String = "e2e-sapisid-token",
        loginInfo: String = "e2e-login-info",
        expirySeconds: Long = 4_102_444_800L,
        include1p: Boolean = true,
        include3p: Boolean = true,
        includeHttpOnly: Boolean = true,
        domain: String = ".youtube.com",
        secure: Boolean = true,
    ): String = buildString {
        val subdomains = if (domain.startsWith('.')) "TRUE" else "FALSE"
        val sec = if (secure) "TRUE" else "FALSE"
        appendLine("# Netscape HTTP Cookie File")
        appendLine("$domain\t$subdomains\t/\t$sec\t$expirySeconds\tSAPISID\t$sapisid")
        if (include1p) {
            appendLine("$domain\t$subdomains\t/\t$sec\t$expirySeconds\t__Secure-1PAPISID\t${sapisid}-1p")
        }
        if (include3p) {
            appendLine("$domain\t$subdomains\t/\t$sec\t$expirySeconds\t__Secure-3PAPISID\t${sapisid}-3p")
        }
        val prefix = if (includeHttpOnly) "#HttpOnly_" else ""
        appendLine("${prefix}$domain\t$subdomains\t/\t$sec\t$expirySeconds\tLOGIN_INFO\t$loginInfo")
    }

    fun sapisidHash(
        sapisid: String,
        timestampSeconds: Long,
        origin: String = "https://www.youtube.com",
    ): String {
        val input = "$timestampSeconds $sapisid $origin"
        val sha1 = MessageDigest.getInstance("SHA-1")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${timestampSeconds}_$sha1"
    }

    fun verifySapisidHash(
        authHeader: String?,
        sapisid: String,
        origin: String = "https://www.youtube.com",
    ): Boolean = SUPPORTED_SAPISID_SCHEMES.any { scheme ->
        verifySapisidScheme(authHeader, sapisid, origin, scheme)
    }

    fun verifySapisidScheme(
        authHeader: String?,
        sapisid: String,
        origin: String = "https://www.youtube.com",
        scheme: String = "SAPISIDHASH",
    ): Boolean {
        if (authHeader.isNullOrBlank()) return false
        val token = authHeader.split(' ')
            .windowed(2, 1)
            .firstOrNull { it[0] == scheme }
            ?.get(1) ?: return false
        val parts = token.split('_')
        if (parts.size != 2) return false
        val ts = parts[0].toLongOrNull() ?: return false
        val expectedHash = sapisidHash(sapisid, ts, origin).substringAfter(' ')
        return expectedHash == token
    }

    private val SUPPORTED_SAPISID_SCHEMES = setOf("SAPISIDHASH", "SAPISID1PHASH", "SAPISID3PHASH")

    private fun videoRendererJson(v: VideoItem): String {
        val thumb = v.thumbnailUrl.ifBlank { "https://i.ytimg.com/vi/${v.id}/hqdefault.jpg" }
        val chId = v.channelId.ifBlank { "UC1234567890123456789012" }
        return """{"videoRenderer":{"videoId":"${jsonEscape(v.id)}","title":{"runs":[{"text":"${jsonEscape(v.title)}"}]},"ownerText":{"runs":[{"text":"${jsonEscape(v.channel.ifBlank { "Channel" })}","navigationEndpoint":{"browseEndpoint":{"browseId":"${jsonEscape(chId)}"}}}]},"lengthText":{"simpleText":"${jsonEscape(v.duration)}"},"thumbnail":{"thumbnails":[{"url":"${jsonEscape(thumb)}"}]}}}"""
    }

    private fun continuationRendererJson(token: String): String =
        """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"${jsonEscape(token)}"}}}}"""
}
