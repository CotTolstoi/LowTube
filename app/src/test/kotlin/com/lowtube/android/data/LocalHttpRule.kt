package com.lowtube.android.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.rules.ExternalResource
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class RecordedHttpRequest(
    val method: String,
    val target: String,
    val path: String,
    val query: String,
    val headers: Map<String, String>,
    val body: String,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

data class LocalHttpResponse(
    val statusCode: Int = 200,
    val body: String = "{}",
    val contentType: String = "application/json; charset=utf-8",
    val headers: Map<String, String> = emptyMap(),
)

class LocalHttpRule : ExternalResource() {
    private lateinit var socket: ServerSocket
    private lateinit var serverThread: Thread
    private lateinit var workers: ExecutorService
    private val queuedResponses = LinkedBlockingQueue<LocalHttpResponse>()
    val requests = CopyOnWriteArrayList<RecordedHttpRequest>()

    @Volatile
    var handler: ((RecordedHttpRequest) -> LocalHttpResponse)? = null

    val port: Int
        get() = socket.localPort

    fun baseUrl(): HttpUrl = "http://127.0.0.1:$port".toHttpUrl()

    fun enqueue(
        statusCode: Int = 200,
        body: String = "{}",
        contentType: String = "application/json; charset=utf-8",
        headers: Map<String, String> = emptyMap(),
    ) {
        queuedResponses.add(LocalHttpResponse(statusCode, body, contentType, headers))
    }

    fun reset() {
        requests.clear()
        queuedResponses.clear()
        handler = null
    }

    override fun before() {
        socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        workers = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "local-http-worker").apply { isDaemon = true }
        }
        serverThread = thread(isDaemon = true, name = "local-http-rule") {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                }
                workers.execute {
                    client.use { conn ->
                        conn.soTimeout = 10_000
                        val input = BufferedInputStream(conn.getInputStream())
                        val headerRaw = readHeaderBlock(input)
                        if (headerRaw.isBlank()) return@use
                        val request = parseRequest(headerRaw, input)
                        requests.add(request)
                        val resp = handler?.invoke(request)
                            ?: queuedResponses.poll()
                            ?: LocalHttpResponse(404, """{"error":"unhandled"}""")
                        val payload = resp.body.toByteArray(StandardCharsets.UTF_8)
                        val reason = reasonPhrase(resp.statusCode)
                        val headerText = buildString {
                            append("HTTP/1.1 ").append(resp.statusCode).append(' ').append(reason).append("\r\n")
                            append("Content-Type: ").append(resp.contentType).append("\r\n")
                            append("Content-Length: ").append(payload.size).append("\r\n")
                            append("Connection: close\r\n")
                            resp.headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                            append("\r\n")
                        }
                        conn.getOutputStream().apply {
                            write(headerText.toByteArray(StandardCharsets.US_ASCII))
                            if (payload.isNotEmpty()) write(payload)
                            flush()
                        }
                    }
                }
            }
        }
    }

    override fun after() {
        runCatching { socket.close() }
        if (::workers.isInitialized) {
            workers.shutdownNow()
            workers.awaitTermination(1_500, TimeUnit.MILLISECONDS)
        }
        if (::serverThread.isInitialized) {
            serverThread.join(1_500)
        }
    }

    private fun readHeaderBlock(input: BufferedInputStream): String {
        val bytes = ArrayList<Byte>(256)
        var tail = 0
        while (true) {
            val b = input.read()
            if (b == -1) break
            bytes.add(b.toByte())
            tail = (tail shl 8) or (b and 0xFF)
            if (tail == 0x0D0A0D0A) break
        }
        return String(bytes.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun parseRequest(headerBlock: String, input: BufferedInputStream): RecordedHttpRequest {
        val lines = headerBlock.split("\r\n").filter(String::isNotEmpty)
        val requestLine = lines.firstOrNull().orEmpty().split(' ')
        val method = requestLine.getOrNull(0).orEmpty()
        val target = requestLine.getOrNull(1).orEmpty()
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val headers = LinkedHashMap<String, String>()
        lines.drop(1).forEach { line ->
            val sep = line.indexOf(':')
            if (sep > 0) {
                headers[line.substring(0, sep).trim()] = line.substring(sep + 1).trim()
            }
        }
        val contentLength = headers.entries
            .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
            ?.value?.toIntOrNull() ?: 0
        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(buf, offset, contentLength - offset)
                if (read <= 0) break
                offset += read
            }
            String(buf, 0, offset, StandardCharsets.UTF_8)
        } else {
            ""
        }
        return RecordedHttpRequest(method, target, path, query, headers, body)
    }

    private fun reasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        302 -> "Found"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        429 -> "Too Many Requests"
        503 -> "Service Unavailable"
        else -> "Status $code"
    }
}
