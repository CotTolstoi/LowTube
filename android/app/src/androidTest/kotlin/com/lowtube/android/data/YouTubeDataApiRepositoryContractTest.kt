package com.lowtube.android.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lowtube.android.model.YouTubePlaylist
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class YouTubeDataApiRepositoryContractTest {
    private lateinit var serverSocket: ServerSocket
    private lateinit var repo: YouTubeDataApiRepository
    private val capturedBodies = CopyOnWriteArrayList<String>()
    @Volatile
    private var nextStatusCode = 200
    @Volatile
    private var nextResponseBody = """{"id":"PL123"}"""
    private lateinit var serverThread: Thread

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        repo = YouTubeDataApiRepository("http://127.0.0.1:${serverSocket.localPort}".toHttpUrl())
        serverThread = thread(isDaemon = true) {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                }
                socket.use { client ->
                    val input = BufferedInputStream(client.getInputStream())
                    val headerBytes = ArrayList<Byte>()
                    var prev4 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBytes.add(b.toByte())
                        prev4 = (prev4 shl 8) or (b and 0xFF)
                        if (prev4 == 0x0D0A0D0A) break
                    }
                    val headers = String(headerBytes.toByteArray(), StandardCharsets.US_ASCII)
                    val contentLength = Regex("(?im)^Content-Length:\\s*(\\d+)")
                        .find(headers)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    if (contentLength > 0) {
                        val bodyBytes = ByteArray(contentLength)
                        var offset = 0
                        while (offset < contentLength) {
                            val read = input.read(bodyBytes, offset, contentLength - offset)
                            if (read <= 0) break
                            offset += read
                        }
                        capturedBodies += String(bodyBytes, 0, offset, StandardCharsets.UTF_8)
                    }
                    val payload = nextResponseBody.toByteArray(StandardCharsets.UTF_8)
                    val statusLine = if (nextStatusCode == 200) "HTTP/1.1 200 OK" else "HTTP/1.1 $nextStatusCode Bad Request"
                    val responseHeader = "$statusLine\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().apply {
                        write(responseHeader.toByteArray(StandardCharsets.US_ASCII))
                        write(payload)
                        flush()
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        serverSocket.close()
        serverThread.join(1_000)
    }

    @Test
    fun playlistUpdatesPreserveMetadataFieldsInPayload() = runBlocking {
        nextStatusCode = 200
        nextResponseBody = """{"id":"PL123"}"""
        val playlist = YouTubePlaylist(
            id = "PL123",
            title = "Old Title",
            videoCount = 5,
            description = "Keep description",
            defaultLanguage = "uk",
            privacyStatus = "private",
            podcastStatus = "enabled",
        )

        val renamed = repo.renamePlaylist("token", playlist, "New Title")
        val updatedPrivacy = repo.setPlaylistPrivacy("token", renamed, "unlisted")

        assertEquals("New Title", renamed.title)
        assertEquals("unlisted", updatedPrivacy.privacyStatus)
        assertEquals(2, capturedBodies.size)

        val renameJson = JSONObject(capturedBodies[0])
        assertEquals("New Title", renameJson.getJSONObject("snippet").getString("title"))
        assertEquals("Keep description", renameJson.getJSONObject("snippet").getString("description"))
        assertEquals("uk", renameJson.getJSONObject("snippet").getString("defaultLanguage"))

        val privacyJson = JSONObject(capturedBodies[1])
        assertEquals("Keep description", privacyJson.getJSONObject("snippet").getString("description"))
        assertEquals("uk", privacyJson.getJSONObject("snippet").getString("defaultLanguage"))
        assertEquals("unlisted", privacyJson.getJSONObject("status").getString("privacyStatus"))
        assertEquals("enabled", privacyJson.getJSONObject("status").getString("podcastStatus"))
    }

    @Test
    fun movePlaylistItemSendsPositionAndMapsManualSortRequiredError() = runBlocking {
        nextStatusCode = 400
        nextResponseBody = """{"error":{"errors":[{"reason":"manualSortRequired"}]}}"""

        try {
            repo.movePlaylistItem(
                accessToken = "token",
                playlistId = "PL123",
                playlistItemId = "UExfSVRFTS0x",
                videoId = "dQw4w9WgXcQ",
                newPosition = 2,
            )
            fail("Expected IOException")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("Manual", ignoreCase = true))
        }

        assertEquals(1, capturedBodies.size)
        val json = JSONObject(capturedBodies[0])
        assertEquals("UExfSVRFTS0x", json.getString("id"))
        val snippet = json.getJSONObject("snippet")
        assertEquals("PL123", snippet.getString("playlistId"))
        assertEquals(2, snippet.getInt("position"))
        assertEquals("dQw4w9WgXcQ", snippet.getJSONObject("resourceId").getString("videoId"))
    }
}
