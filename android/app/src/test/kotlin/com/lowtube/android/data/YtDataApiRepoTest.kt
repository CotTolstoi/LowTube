package com.lowtube.android.data

import com.lowtube.android.model.YouTubePlaylist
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

class YtDataApiRepoTest {
    @get:Rule
    val apiServer = LocalHttpRule()

    @get:Rule
    val openIdServer = LocalHttpRule()

    @get:Rule
    val oauthServer = LocalHttpRule()

    private fun repo(singleHost: Boolean = false): YouTubeDataApiRepository =
        if (singleHost) {
            YouTubeDataApiRepository(apiServer.baseUrl())
        } else {
            YouTubeDataApiRepository(
                apiBaseUrl = apiServer.baseUrl(),
                openIdBaseUrl = openIdServer.baseUrl(),
                oauthBaseUrl = oauthServer.baseUrl(),
                client = OkHttpClient(),
            )
        }

    @Test
    fun userProfileVerifiedAndAvatar() = runBlocking {
        openIdServer.enqueue(
            body = """
                {
                  "sub": "sub-123",
                  "email": "user@example.com",
                  "name": "Test User",
                  "email_verified": true,
                  "picture": "https://lh3.googleusercontent.com/a/avatar123"
                }
            """.trimIndent(),
        )
        val profile = repo().userProfile("access-tok-1")
        assertEquals("sub-123", profile.subject)
        assertEquals("user@example.com", profile.email)
        assertEquals("Test User", profile.displayName)
        assertEquals("https://lh3.googleusercontent.com/a/avatar123", profile.pictureUrl)
        val req = openIdServer.requests.single()
        assertEquals("/v1/userinfo", req.path)
        assertEquals("Bearer access-tok-1", req.header("Authorization"))
        assertTrue(apiServer.requests.isEmpty())

        openIdServer.reset()
        openIdServer.enqueue(
            body = """
                {
                  "sub": "sub-123",
                  "email": "user@example.com",
                  "name": "Test User",
                  "email_verified": true,
                  "picture": "https://evil.example.com/avatar.png"
                }
            """.trimIndent(),
        )
        val untrusted = repo().userProfile("access-tok-1")
        assertEquals("", untrusted.pictureUrl)
    }

    @Test
    fun userProfileRejectsUnverified() = runBlocking {
        openIdServer.enqueue(
            body = """{"sub":"s1","email":"u@example.com","email_verified":false}""",
        )
        try {
            repo().userProfile("tok")
            fail("Expected IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("verified", ignoreCase = true))
        }
    }

    @Test
    fun subscriptionsPaginatesAndMaps() = runBlocking {
        val ch1 = "UC" + "a".repeat(22)
        val ch2 = "UC" + "b".repeat(22)
        apiServer.enqueue(
            body = """
                {
                  "nextPageToken": "page2",
                  "items": [
                    {"snippet":{"title":"Channel One","resourceId":{"channelId":"$ch1"}}},
                    {"snippet":{"title":"Channel Two","resourceId":{"channelId":"$ch2"}}}
                  ]
                }
            """.trimIndent(),
        )
        apiServer.enqueue(
            body = """
                {
                  "items": [
                    {"snippet":{"title":"Channel One Updated","resourceId":{"channelId":"$ch1"}}}
                  ]
                }
            """.trimIndent(),
        )
        val subs = repo(singleHost = true).subscriptions("tok-sub")
        assertEquals(2, subs.size)
        assertEquals("Channel One Updated", subs[0].title)
        assertEquals("Channel Two", subs[1].title)
        assertEquals(2, apiServer.requests.size)
        assertTrue(apiServer.requests[0].query.contains("mine=true"))
        assertTrue(apiServer.requests[1].query.contains("pageToken=page2"))
    }

    @Test
    fun subscribeAndUnsubscribeUsesBase() = runBlocking {
        val ch = "UC" + "c".repeat(22)
        val repository = repo(singleHost = true)
        apiServer.enqueue(statusCode = 200, body = """{"id":"sub-id"}""")
        repository.setSubscription("tok", ch, true)
        assertEquals("POST", apiServer.requests[0].method)
        assertEquals("/youtube/v3/subscriptions", apiServer.requests[0].path)

        apiServer.enqueue(
            statusCode = 400,
            body = """{"error":{"errors":[{"reason":"subscriptionDuplicate"}]}}""",
        )
        repository.setSubscription("tok", ch, true)

        apiServer.enqueue(
            statusCode = 200,
            body = """{"items":[{"id":"sub-row-9","snippet":{"resourceId":{"channelId":"$ch"}}}]}""",
        )
        apiServer.enqueue(statusCode = 204, body = "")
        repository.setSubscription("tok", ch, false)
        assertEquals(4, apiServer.requests.size)
        assertEquals("GET", apiServer.requests[2].method)
        assertTrue(apiServer.requests[2].query.contains("forChannelId=$ch"))
        assertEquals("DELETE", apiServer.requests[3].method)
        assertTrue(apiServer.requests[3].query.contains("id=sub-row-9"))
    }

    @Test
    fun playlistsCrudAndMetadata() = runBlocking {
        val repository = repo(singleHost = true)
        apiServer.enqueue(
            body = """
                {
                  "items": [
                    {
                      "id": "PL111",
                      "snippet": {"title":"Favs","description":"Desc","defaultLanguage":"uk"},
                      "contentDetails": {"itemCount": 3},
                      "status": {"privacyStatus":"unlisted","podcastStatus":"enabled"}
                    }
                  ]
                }
            """.trimIndent(),
        )
        val list = repository.userPlaylists("tok")
        assertEquals(1, list.size)
        assertEquals("Favs", list[0].title)
        assertEquals("Desc", list[0].description)
        assertEquals("uk", list[0].defaultLanguage)

        apiServer.enqueue(
            body = """{"id":"PL222","snippet":{"title":"Created"},"contentDetails":{"itemCount":0},"status":{"privacyStatus":"private"}}""",
        )
        val created = repository.createPrivatePlaylist("tok", "Created")
        assertEquals("PL222", created.id)

        apiServer.enqueue(body = """{"id":"PL111"}""")
        val renamed = repository.renamePlaylist("tok", list[0], "Renamed")
        assertEquals("Renamed", renamed.title)
        val renameBody = JSONObject(apiServer.requests.last().body)
        assertEquals("Desc", renameBody.getJSONObject("snippet").getString("description"))
        assertEquals("uk", renameBody.getJSONObject("snippet").getString("defaultLanguage"))

        apiServer.enqueue(body = """{"id":"PL111"}""")
        val priv = repository.setPlaylistPrivacy("tok", renamed, "public")
        assertEquals("public", priv.privacyStatus)
        val privBody = JSONObject(apiServer.requests.last().body)
        assertEquals("enabled", privBody.getJSONObject("status").getString("podcastStatus"))

        apiServer.enqueue(statusCode = 204, body = "")
        repository.deletePlaylist("tok", "PL111")
        assertEquals("DELETE", apiServer.requests.last().method)
    }

    @Test
    fun playlistItemsCrudAndReorder() = runBlocking {
        val repository = repo(singleHost = true)
        val ch = "UC" + "d".repeat(22)
        apiServer.enqueue(
            body = """
                {
                  "items": [
                    {
                      "id": "item-1",
                      "snippet": {
                        "title": "Public vid",
                        "position": 0,
                        "videoOwnerChannelTitle": "Owner",
                        "videoOwnerChannelId": "$ch",
                        "resourceId": {"videoId": "dQw4w9WgXcQ"}
                      }
                    },
                    {
                      "id": "item-2",
                      "snippet": {
                        "title": "[Private video]",
                        "position": 1,
                        "resourceId": {"videoId": "abc12345678"}
                      }
                    }
                  ]
                }
            """.trimIndent(),
        )
        val items = repository.playlistVideos("tok", "PL999")
        assertEquals(2, items.size)
        assertEquals("video", items[0].kind)
        assertEquals("unavailable", items[1].kind)

        apiServer.enqueue(body = """{"id":"item-3"}""")
        repository.addVideoToPlaylist("tok", "PL999", "dQw4w9WgXcQ")
        assertEquals("POST", apiServer.requests.last().method)

        apiServer.enqueue(statusCode = 204, body = "")
        repository.removePlaylistItem("tok", "PL999", "item-1")
        assertEquals("DELETE", apiServer.requests.last().method)

        apiServer.enqueue(
            statusCode = 400,
            body = """{"error":{"errors":[{"reason":"manualSortRequired"}]}}""",
        )
        try {
            repository.movePlaylistItem("tok", "PL999", "item-1", "dQw4w9WgXcQ", 0)
            fail("Expected IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("Manual", ignoreCase = true))
        }

        try {
            repository.movePlaylistItem("tok", "WL", "item-1", "dQw4w9WgXcQ", 0)
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun likedVideosPaginatesAndMaps() = runBlocking {
        val repository = repo(singleHost = true)
        val ch = "UC" + "e".repeat(22)
        apiServer.enqueue(
            body = """
                {
                  "nextPageToken": "liked-p2",
                  "items": [
                    {
                      "id": "dQw4w9WgXcQ",
                      "snippet": {
                        "title": "Liked One",
                        "channelTitle": "Chan",
                        "channelId": "$ch",
                        "publishedAt": "2026-01-01T00:00:00Z"
                      },
                      "contentDetails": {"duration": "PT1H2M3S"}
                    }
                  ]
                }
            """.trimIndent(),
        )
        val page1 = repository.likedVideos("tok")
        assertEquals(1, page1.items.size)
        assertEquals("Liked One", page1.items[0].title)
        assertEquals("1:02:03", page1.items[0].duration)
        assertEquals("liked-p2", page1.continuation)
        assertEquals("/youtube/v3/videos", apiServer.requests[0].path)
        assertTrue(apiServer.requests[0].query.contains("myRating=like"))

        apiServer.enqueue(body = """{"items":[]}""")
        val page2 = repository.likedVideos("tok", "liked-p2")
        assertTrue(page2.items.isEmpty())
        assertNull(page2.continuation)
        assertTrue(apiServer.requests[1].query.contains("pageToken=liked-p2"))
    }

    @Test
    fun rateCommentsRevokeAndErrors() = runBlocking {
        val repository = repo()
        val ch = "UC" + "f".repeat(22)
        apiServer.enqueue(body = """{"items":[{"videoId":"dQw4w9WgXcQ","rating":"like"}]}""")
        apiServer.enqueue(statusCode = 204, body = "")
        repository.rateVideo("tok", "dQw4w9WgXcQ", "LIKE")
        assertTrue(apiServer.requests[1].query.contains("rating=none"))

        apiServer.enqueue(body = """{"items":[{"videoId":"dQw4w9WgXcQ","rating":"none"}]}""")
        apiServer.enqueue(statusCode = 204, body = "")
        repository.rateVideo("tok", "dQw4w9WgXcQ", "DISLIKE")
        assertTrue(apiServer.requests[3].query.contains("rating=dislike"))

        apiServer.enqueue(body = """{"id":"thread-1"}""")
        repository.postVideoComment("tok", "dQw4w9WgXcQ", ch, "Great video")
        assertEquals("/youtube/v3/commentThreads", apiServer.requests[4].path)

        apiServer.enqueue(body = """{"id":"reply-1"}""")
        repository.postCommentReply("tok", "thread-1", "Nice reply")
        assertEquals("/youtube/v3/comments", apiServer.requests[5].path)

        oauthServer.enqueue(statusCode = 200, body = "")
        assertTrue(repository.revokeAccess("rev-tok-9"))
        assertEquals("/revoke", oauthServer.requests.single().path)
        assertEquals("token=rev-tok-9", oauthServer.requests.single().body)

        apiServer.enqueue(statusCode = 403, body = """{"error":{"errors":[{"reason":"commentsDisabled"}]}}""")
        try {
            repository.postVideoComment("tok", "dQw4w9WgXcQ", ch, "Hello")
            fail("Expected IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("disabled", ignoreCase = true))
        }

        apiServer.enqueue(statusCode = 403, body = """{"error":{"errors":[{"reason":"ineligibleAccount"}]}}""")
        try {
            repository.postCommentReply("tok", "thread-1", "Hi")
            fail("Expected IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("not linked", ignoreCase = true))
        }

        apiServer.enqueue(statusCode = 401, body = "{}")
        try {
            repository.subscriptions("tok")
            fail("Expected IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("expired", ignoreCase = true))
        }
    }
}
