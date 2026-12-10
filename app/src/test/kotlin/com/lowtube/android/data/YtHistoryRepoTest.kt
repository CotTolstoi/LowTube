package com.lowtube.android.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

class YtHistoryRepoTest {
    @get:Rule
    val youtubeServer = LocalHttpRule()

    @get:Rule
    val externalServer = LocalHttpRule()

    private fun configHtml(loggedIn: Boolean = true): String = """
        <html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","VISITOR_DATA":"vis-1","SESSION_INDEX":"0","LOGGED_IN":$loggedIn});</script></html>
    """.trimIndent()

    private fun videoBrowseJson(videoId: String, title: String, continuation: String? = null): String {
        val contPart = if (continuation != null) {
            """,{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$continuation"}}}}"""
        } else {
            ""
        }
        return """
            {
              "contents": {
                "browseResultsRenderer": {
                  "contents": [
                    {
                      "videoRenderer": {
                        "videoId": "$videoId",
                        "title": {"simpleText": "$title"},
                        "ownerText": {"runs": [{"text": "Channel A"}]},
                        "lengthText": {"simpleText": "3:45"},
                        "thumbnail": {"thumbnails": [{"url": "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"}]}
                      }
                    }$contPart
                  ]
                }
              }
            }
        """.trimIndent()
    }

    private fun activeSession(expirySeconds: Long = 2_000_000L): YouTubeBrowserSession = YouTubeBrowserSession(
        listOf(
            YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "login-val", expirySeconds, true),
            YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sapi-secret", expirySeconds, true),
            YouTubeBrowserCookie(".youtube.com", "/", "__Secure-1PAPISID", "1p-secret", expirySeconds, true),
            YouTubeBrowserCookie(".youtube.com", "/", "__Secure-3PAPISID", "3p-secret", expirySeconds, true),
        ),
    )

    private fun repo(clockMs: AtomicLong): YouTubeAccountHistoryRepository =
        YouTubeAccountHistoryRepository(
            baseUrl = youtubeServer.baseUrl(),
            client = OkHttpClient.Builder().followRedirects(false).build(),
            pageParser = InnerTubeSearchRepository(context = null),
            nowMs = { clockMs.get() },
        )

    @Test
    fun homeAndHistoryWithSessionCacheTtl() = runBlocking {
        val clockMs = AtomicLong(1_000_000_000L)
        val repository = repo(clockMs)
        val session = activeSession(expirySeconds = 2_000_000L)

        youtubeServer.enqueue(contentType = "text/html", body = configHtml(loggedIn = true))
        youtubeServer.enqueue(body = videoBrowseJson("dQw4w9WgXcQ", "Home Item", "home-c2"))
        val homePage = repository.home(session, null, "en")
        assertEquals(1, homePage.items.size)
        assertEquals("Home Item", homePage.items[0].title)
        assertEquals("home-c2", homePage.continuation)
        assertTrue(youtubeServer.requests[1].header("Authorization").orEmpty().startsWith("SAPISIDHASH "))
        assertTrue(youtubeServer.requests[1].header("Cookie").orEmpty().contains("LOGIN_INFO=login-val"))
        assertEquals("FEwhat_to_watch", JSONObject(youtubeServer.requests[1].body).getString("browseId"))

        clockMs.addAndGet(5 * 60 * 1000L)
        youtubeServer.enqueue(body = videoBrowseJson("aqz-KE-bpKQ", "Home Page 2"))
        val secondPage = repository.home(session, "home-c2", "en")
        assertEquals(1, secondPage.items.size)
        assertEquals(3, youtubeServer.requests.size)

        clockMs.addAndGet(16 * 60 * 1000L)
        youtubeServer.enqueue(contentType = "text/html", body = configHtml(loggedIn = true))
        youtubeServer.enqueue(body = videoBrowseJson("aqz-KE-bpKQ", "History Item 2", "hist-c2"))
        val historyPage = repository.page(session, "hist-c1", "en")
        assertEquals(1, historyPage.items.size)
        assertEquals(5, youtubeServer.requests.size)
    }

    @Test
    fun cookieBrowseEndpointsAndAuth() = runBlocking {
        val clockMs = AtomicLong(1_700_000_000_000L)
        val repository = repo(clockMs)
        val session = activeSession(expirySeconds = 1_800_000_000L)
        val channelId = "UC" + "h".repeat(22)

        youtubeServer.handler = { req ->
            when {
                req.path == "/" -> LocalHttpResponse(200, configHtml(loggedIn = true), "text/html")
                req.path == "/youtubei/v1/browse" -> {
                    val browseId = JSONObject(req.body).optString("browseId")
                    when (browseId) {
                        "FEchannels" -> LocalHttpResponse(
                            200,
                            """{"contents":{"browseResultsRenderer":{"contents":[{"channelRenderer":{"channelId":"$channelId","title":{"simpleText":"Subbed Chan"}}}]}}}""",
                        )
                        "FEplaylist_aggregation" -> LocalHttpResponse(
                            200,
                            """{"contents":{"browseResultsRenderer":{"contents":[{"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST","contentId":"PLabc1234567","metadata":{"lockupMetadataViewModel":{"title":{"content":"Cookie PL"}}}}}]}}}""",
                        )
                        "VLPLabc1234567" -> LocalHttpResponse(200, videoBrowseJson("dQw4w9WgXcQ", "PL Vid"))
                        "VLWL" -> LocalHttpResponse(200, videoBrowseJson("dQw4w9WgXcQ", "WL Vid"))
                        "VLLL" -> LocalHttpResponse(200, videoBrowseJson("aqz-KE-bpKQ", "Liked Vid"))
                        else -> LocalHttpResponse(200, videoBrowseJson("dQw4w9WgXcQ", "Browse $browseId"))
                    }
                }
                else -> LocalHttpResponse(404, "{}")
            }
        }

        assertEquals(1, repository.home(session).items.size)
        assertEquals(1, repository.page(session).items.size)
        assertEquals("Subbed Chan", repository.subscriptions(session).single().title)
        assertEquals("Cookie PL", repository.playlists(session).single().title)
        assertEquals("PL Vid", repository.playlistVideos(session, "PLabc1234567").single().title)
        assertEquals("WL Vid", repository.watchLater(session).items.single().title)
        assertEquals("Liked Vid", repository.likedVideos(session).items.single().title)

        val browseReq = youtubeServer.requests.last { it.path == "/youtubei/v1/browse" }
        val auth = browseReq.header("Authorization").orEmpty()
        assertTrue(auth.contains("SAPISIDHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID1PHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID3PHASH 1700000000_"))
        assertTrue(browseReq.header("Cookie").orEmpty().contains("LOGIN_INFO=login-val"))
    }

    @Test
    fun mutationsSendExpectedPayloads() = runBlocking {
        val clockMs = AtomicLong(1_700_000_000_000L)
        val repository = repo(clockMs)
        val session = activeSession(expirySeconds = 1_800_000_000L)
        val ch = "UC" + "m".repeat(22)

        youtubeServer.handler = { req ->
            when (req.path) {
                "/" -> LocalHttpResponse(200, configHtml(loggedIn = true), "text/html")
                "/youtubei/v1/subscription/subscribe",
                "/youtubei/v1/subscription/unsubscribe",
                "/youtubei/v1/browse/edit_playlist",
                "/youtubei/v1/like/like",
                "/youtubei/v1/like/removelike", -> LocalHttpResponse(200, "{}")
                "/youtubei/v1/next" -> LocalHttpResponse(
                    200,
                    """
                        {
                          "likeStatusEntity": {"likeStatus": "INDIFFERENT"},
                          "buttons": [
                            {
                              "commandMetadata": {"webCommandMetadata": {"apiUrl": "/youtubei/v1/like/like"}},
                              "likeEndpoint": {"status": "LIKE", "target": {"videoId": "dQw4w9WgXcQ"}},
                              "clickTrackingParams": "ctp-1"
                            }
                          ]
                        }
                    """.trimIndent(),
                )
                else -> LocalHttpResponse(404, "{}")
            }
        }

        repository.changeSubscription(session, ch, true)
        repository.changeSubscription(session, ch, false)
        repository.editWatchLater(session, "dQw4w9WgXcQ", true)
        repository.editWatchLater(session, "dQw4w9WgXcQ", false)
        repository.rateVideo(session, "dQw4w9WgXcQ", "LIKE")

        val paths = youtubeServer.requests.map { it.path }
        assertTrue("/youtubei/v1/subscription/subscribe" in paths)
        assertTrue("/youtubei/v1/subscription/unsubscribe" in paths)
        assertTrue("/youtubei/v1/browse/edit_playlist" in paths)
        assertTrue("/youtubei/v1/next" in paths)
        assertTrue("/youtubei/v1/like/like" in paths)
        val wlAddBody = JSONObject(youtubeServer.requests.first { it.path == "/youtubei/v1/browse/edit_playlist" }.body)
        assertEquals("ACTION_ADD_VIDEO", wlAddBody.getJSONArray("actions").getJSONObject(0).getString("action"))
    }

    @Test
    fun expired401VsForbidden403() = runBlocking {
        val clockMs = AtomicLong(1_700_000_000_000L)
        val repository = repo(clockMs)
        val session = activeSession(expirySeconds = 1_800_000_000L)

        youtubeServer.enqueue(contentType = "text/html", body = configHtml(loggedIn = true))
        youtubeServer.enqueue(statusCode = 401, body = "{}")
        try {
            repository.home(session)
            fail("Expected YouTubeBrowserSessionExpiredException")
        } catch (_: YouTubeBrowserSessionExpiredException) {
        }

        youtubeServer.reset()
        youtubeServer.enqueue(contentType = "text/html", body = configHtml(loggedIn = true))
        youtubeServer.enqueue(statusCode = 403, body = "{}")
        try {
            repository.home(session)
            fail("Expected YouTubeAccountHistoryHttpException")
        } catch (expected: YouTubeAccountHistoryHttpException) {
            assertEquals(403, expected.statusCode)
        }

        youtubeServer.reset()
        youtubeServer.enqueue(contentType = "text/html", body = configHtml(loggedIn = false))
        try {
            repository.page(session)
            fail("Expected YouTubeBrowserSessionExpiredException for loggedOut FEhistory")
        } catch (_: YouTubeBrowserSessionExpiredException) {
        }

        youtubeServer.reset()
        youtubeServer.enqueue(
            statusCode = 302,
            headers = mapOf("Location" to externalServer.baseUrl().toString()),
        )
        try {
            repository.home(session)
            fail("Expected IOException on unexpected redirect host")
        } catch (expected: IOException) {
            assertFalse(expected is YouTubeBrowserSessionExpiredException)
        }
    }
}
