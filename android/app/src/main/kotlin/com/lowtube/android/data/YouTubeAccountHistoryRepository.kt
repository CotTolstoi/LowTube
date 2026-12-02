package com.lowtube.android.data

import com.lowtube.android.model.YouTubePlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Experimental adapter for YouTube's private InnerTube account browse pages and explicit actions.
 * OAuth tokens and imported browser cookies are request-scoped and never logged; this endpoint is
 * not part of the supported YouTube Data API and may stop accepting these authorization flows.
 */
internal class YouTubeAccountHistoryRepository(
    private val baseUrl: HttpUrl = DEFAULT_BASE_URL,
    private val client: OkHttpClient = defaultClient(),
    private val pageParser: InnerTubeSearchRepository = InnerTubeSearchRepository(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var cachedConfiguration: Configuration? = null
    private val sessionConfigurations = object : LinkedHashMap<String, Configuration>(MAX_SESSION_CONFIGURATIONS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Configuration>?): Boolean =
            size > MAX_SESSION_CONFIGURATIONS
    }

    private fun invalidateSessionConfiguration(session: YouTubeBrowserSession?) {
        session ?: return
        val keyPrefix = runCatching { session.libraryKey(nowSeconds()) + "|" }.getOrNull() ?: return
        synchronized(sessionConfigurations) {
            sessionConfigurations.keys.removeAll { it.startsWith(keyPrefix) }
        }
    }

    private fun nowSeconds(): Long = nowMs() / 1000L

    private fun innerTubeUrl(pathSegments: String, apiKey: String): HttpUrl = baseUrl.newBuilder()
        .addPathSegments(pathSegments)
        .addQueryParameter("key", apiKey)
        .addQueryParameter("prettyPrint", "false")
        .build()

    private fun isExpectedOrigin(url: HttpUrl): Boolean =
        url.scheme == baseUrl.scheme && url.host == baseUrl.host && url.port == baseUrl.port

    private fun requireAuthorizationHeader(session: YouTubeBrowserSession, path: String): String =
        session.authorizationHeader(path = path, nowSeconds = nowSeconds())
            ?: throw YouTubeBrowserSessionExpiredException()

    suspend fun page(accessToken: String, continuation: String? = null, language: String = "en"):
        com.lowtube.android.model.SearchPage = pageInternal(accessToken, null, continuation, language)

    suspend fun page(session: YouTubeBrowserSession, continuation: String? = null, language: String = "en"):
        com.lowtube.android.model.SearchPage = pageInternal(null, session, continuation, language)

    /** Experimental, read-only personalized Home feed. YouTube may change this private endpoint. */
    suspend fun home(session: YouTubeBrowserSession, continuation: String? = null, language: String = "en"):
        com.lowtube.android.model.SearchPage = pageForBrowse(session, HOME_BROWSE_ID, continuation, language)

    /** Experimental, read-only personalized Home feed using a just-in-time Google OAuth token. */
    suspend fun home(accessToken: String, continuation: String? = null, language: String = "en"):
        com.lowtube.android.model.SearchPage = pageForBrowse(accessToken, HOME_BROWSE_ID, continuation, language)

    /** Experimental, read-only access to the account's server-side Watch later playlist. */
    suspend fun watchLater(session: YouTubeBrowserSession, continuation: String? = null, language: String = "en"):
        com.lowtube.android.model.SearchPage = pageForBrowse(session, WATCH_LATER_BROWSE_ID, continuation, language)

    /** Experimental, read-only access to the account's Liked videos (`VLLL` / `FElikes`). */
    suspend fun likedVideos(session: YouTubeBrowserSession, continuation: String? = null, language: String = "en"):
        com.lowtube.android.model.SearchPage = pageForBrowse(session, LIKED_VIDEOS_BROWSE_ID, continuation, language)

    suspend fun likedVideos(accessToken: String, continuation: String? = null, language: String = "en"):
        com.lowtube.android.model.SearchPage = pageForBrowse(accessToken, LIKED_VIDEOS_BROWSE_ID, continuation, language)

    /** Experimental, read-only list of the signed-in user's playlists. */
    suspend fun playlists(session: YouTubeBrowserSession, language: String = "en") = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        val configuration = configuration(language, session)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val playlists = linkedMapOf<String, com.lowtube.android.model.YouTubePlaylist>()
        var continuation: String? = null
        repeat(MAX_PLAYLIST_PAGES) { pageIndex ->
            val root = browse(session, configuration, PLAYLISTS_BROWSE_ID, continuation, language)
            val page = pageParser.parseSearchPage(root)
            page.items.asSequence().filter { it.kind == "playlist" }.forEach { item ->
                if (PLAYLIST_ID.matches(item.id) && item.title.isNotBlank()) {
                    playlists.putIfAbsent(item.id, com.lowtube.android.model.YouTubePlaylist(item.id, item.title, -1))
                }
            }
            if (playlists.size > MAX_YOUTUBE_PLAYLISTS) {
                throw IOException("YouTube returned too many playlists to load safely.")
            }
            val nextContinuation = page.continuation ?: findContinuation(root)
            if (nextContinuation.isNullOrBlank()) return@withContext playlists.values.toList()
            if (nextContinuation.length > MAX_CONTINUATION_LENGTH) {
                throw IOException("YouTube returned an invalid playlists continuation.")
            }
            continuation = nextContinuation
            if (pageIndex == MAX_PLAYLIST_PAGES - 1) {
                throw IOException("YouTube returned too many playlist pages. Try again later.")
            }
        }
        playlists.values.toList()
    }

    /** Reads all pages of one private playlist with explicit bounds for the account library UI. */
    suspend fun playlistVideos(
        session: YouTubeBrowserSession,
        playlistId: String,
        language: String = "en",
    ): List<com.lowtube.android.model.VideoItem> = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(PLAYLIST_ID.matches(playlistId)) { "This YouTube playlist has an invalid ID." }
        val configuration = configuration(language, session)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val videos = linkedMapOf<String, com.lowtube.android.model.VideoItem>()
        var continuation: String? = null
        repeat(MAX_PLAYLIST_PAGES) { pageIndex ->
            val root = browse(session, configuration, "VL$playlistId", continuation, language)
            val page = pageParser.parseSearchPage(root)
            page.items.filter { it.kind != "playlist" }.forEach { item -> videos.putIfAbsent(item.id, item) }
            if (videos.size > MAX_PLAYLIST_VIDEOS) {
                throw IOException("This YouTube playlist has too many videos to load safely.")
            }
            val nextContinuation = page.continuation ?: findContinuation(root)
            if (nextContinuation.isNullOrBlank()) return@withContext videos.values.toList()
            if (nextContinuation.length > MAX_CONTINUATION_LENGTH) {
                throw IOException("YouTube returned an invalid playlist continuation.")
            }
            continuation = nextContinuation
            if (pageIndex == MAX_PLAYLIST_PAGES - 1) {
                throw IOException("This YouTube playlist has too many pages to load at once.")
            }
        }
        videos.values.toList()
    }

    suspend fun verify(session: YouTubeBrowserSession): Boolean = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        val configuration = configuration("en", session)
        if (!configuration.loggedIn) return@withContext false
        // Session acceptance must not depend on FEhistory: it is experimental and may fail
        // independently while the user's authenticated subscription feed still works.
        browse(session, configuration, SUBSCRIPTIONS_BROWSE_ID, null, "en")
        true
    }

    /** Experimental, read-only account subscription list. YouTube may change this private endpoint. */
    suspend fun subscriptions(session: YouTubeBrowserSession, language: String = "en") = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        val configuration = configuration(language, session)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val subscriptions = linkedMapOf<String, String>()
        var continuation: String? = null
        repeat(MAX_SUBSCRIPTION_PAGES) { pageIndex ->
            val root = browse(session, configuration, SUBSCRIPTIONS_BROWSE_ID, continuation, language)
            collectChannels(root, subscriptions)
            if (subscriptions.size > MAX_YOUTUBE_SUBSCRIPTIONS) {
                throw IOException("YouTube returned too many subscriptions to import safely.")
            }
            continuation = findContinuation(root)
            if (continuation != null && continuation.length > MAX_CONTINUATION_LENGTH) {
                throw IOException("YouTube returned an invalid subscriptions continuation.")
            }
            if (continuation.isNullOrBlank()) return@withContext subscriptions.map { (id, title) ->
                com.lowtube.android.model.YouTubeSubscription(id, title)
            }
            if (pageIndex == MAX_SUBSCRIPTION_PAGES - 1) {
                throw IOException("YouTube returned too many subscription pages. Try again later.")
            }
        }
        subscriptions.map { (id, title) -> com.lowtube.android.model.YouTubeSubscription(id, title) }
    }

    /** Mutates a YouTube subscription only after the user explicitly invokes Subscribe/Unsubscribe. */
    suspend fun changeSubscription(
        session: YouTubeBrowserSession,
        channelId: String,
        subscribed: Boolean,
        language: String = "en",
    ) = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(CHANNEL_ID.matches(channelId)) { "This channel has an invalid YouTube channel ID." }
        val configuration = configuration(language, session)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val endpoint = if (subscribed) "subscribe" else "unsubscribe"
        val params = if (subscribed) SUBSCRIBE_PARAMS else UNSUBSCRIBE_PARAMS
        val clientContext = JSONObject()
            .put("clientName", "WEB")
            .put("clientVersion", configuration.clientVersion)
            .put("hl", language.take(8))
            .put("gl", "US")
            .put("timeZone", "UTC")
            .put("utcOffsetMinutes", 0)
        if (configuration.visitorData.isNotBlank()) clientContext.put("visitorData", configuration.visitorData)
        val body = JSONObject()
            .put("context", JSONObject().put("client", clientContext))
            .put("channelIds", JSONArray().put(channelId))
            .put("params", params)
        val url = innerTubeUrl("youtubei/v1/subscription/$endpoint", configuration.apiKey)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Origin", YOUTUBE_ORIGIN)
            .header("Referer", "$YOUTUBE_ORIGIN/")
            .header("X-Origin", YOUTUBE_ORIGIN)
            .header("X-Goog-AuthUser", configuration.authUser)
            .header("X-Youtube-Client-Name", "1")
            .header("X-Youtube-Client-Version", configuration.clientVersion)
            .apply { if (configuration.visitorData.isNotBlank()) header("X-Goog-Visitor-Id", configuration.visitorData) }
            .header("Cookie", session.cookieHeader(path = url.encodedPath, nowSeconds = nowSeconds()))
            .header("Authorization", requireAuthorizationHeader(session, url.encodedPath))
            .header("X-Youtube-Bootstrap-Logged-In", "true")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            if (!isExpectedOrigin(response.request.url)) {
                throw IOException("YouTube redirected the subscription request to an unexpected host.")
            }
            if (!response.isSuccessful) throw subscriptionHttpError(response.code)
            val responseBody = response.body ?: return@use
            if (responseBody.contentLength() > MAX_MUTATION_RESPONSE_BYTES) {
                throw IOException("YouTube returned an oversized subscription response.")
            }
            val content = readBounded(responseBody.byteStream(), MAX_MUTATION_RESPONSE_BYTES)
            if (content.isNotBlank()) {
                val root = runCatching { JSONObject(content) }.getOrElse { error ->
                    throw IOException("YouTube returned an invalid subscription response.", error)
                }
                if (root.has("error")) throw IOException("YouTube rejected the subscription change.")
            }
        }
    }

    /** Adds/removes a video in the account's YouTube Watch later list after an explicit user action. */
    suspend fun editWatchLater(session: YouTubeBrowserSession, videoId: String, add: Boolean, language: String = "en") =
        withContext(Dispatchers.IO) {
            if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
            require(VIDEO_ID.matches(videoId)) { "This video has an invalid YouTube ID." }
            val configuration = configuration(language, session)
            if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
            val action = if (add) JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", videoId)
            else JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", videoId)
            val clientContext = JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", configuration.clientVersion)
                .put("hl", language.take(8))
                .put("gl", "US")
                .put("timeZone", "UTC")
                .put("utcOffsetMinutes", 0)
            if (configuration.visitorData.isNotBlank()) clientContext.put("visitorData", configuration.visitorData)
            val body = JSONObject()
                .put("context", JSONObject().put("client", clientContext))
                .put("playlistId", WATCH_LATER_PLAYLIST_ID)
                .put("actions", JSONArray().put(action))
            val url = innerTubeUrl("youtubei/v1/browse/edit_playlist", configuration.apiKey)
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .header("Origin", YOUTUBE_ORIGIN)
                .header("Referer", "$YOUTUBE_ORIGIN/")
                .header("X-Origin", YOUTUBE_ORIGIN)
                .header("X-Goog-AuthUser", configuration.authUser)
                .header("X-Youtube-Client-Name", "1")
                .header("X-Youtube-Client-Version", configuration.clientVersion)
                .apply { if (configuration.visitorData.isNotBlank()) header("X-Goog-Visitor-Id", configuration.visitorData) }
                .header("Cookie", session.cookieHeader(path = url.encodedPath, nowSeconds = nowSeconds()))
                .header("Authorization", requireAuthorizationHeader(session, url.encodedPath))
                .header("X-Youtube-Bootstrap-Logged-In", "true")
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                if (!isExpectedOrigin(response.request.url)) {
                    throw IOException("YouTube redirected the playlist request to an unexpected host.")
                }
                if (!response.isSuccessful) throw subscriptionHttpError(response.code)
                val responseBody = response.body ?: return@use
                if (responseBody.contentLength() > MAX_MUTATION_RESPONSE_BYTES) {
                    throw IOException("YouTube returned an oversized playlist response.")
                }
                val content = readBounded(responseBody.byteStream(), MAX_MUTATION_RESPONSE_BYTES)
                if (content.isNotBlank()) {
                    val root = runCatching { JSONObject(content) }.getOrElse { error ->
                        throw IOException("YouTube returned an invalid playlist response.", error)
                    }
                    if (root.has("error")) throw IOException("YouTube rejected the Watch later change.")
                }
            }
        }

    /** Sends the exact like command supplied by the authenticated WEB watch-next response. */
    suspend fun rateVideo(session: YouTubeBrowserSession, videoId: String, requested: String, language: String = "en") =
        withContext(Dispatchers.IO) {
            if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
            require(VIDEO_ID.matches(videoId)) { "This video has an invalid YouTube ID." }
            require(requested == "LIKE" || requested == "DISLIKE") { "Choose Like or Dislike." }
            val configuration = configuration(language, session)
            if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
            val context = clientContext(configuration, language)
            val nextBody = JSONObject()
                .put("context", JSONObject().put("client", context))
                .put("videoId", videoId)
                .put("racyCheckOk", true)
                .put("contentCheckOk", true)
            val nextRoot = postAccountJson(session, configuration, "next", nextBody, MAX_RESPONSE_BYTES)
            val currentRating = findRatingStatus(nextRoot)
            val requestedPath = when {
                currentRating == requested -> "removelike"
                requested == "LIKE" -> "like"
                else -> "dislike"
            }
            val endpoint = findRatingEndpoint(nextRoot, requestedPath, videoId)
                ?: throw IOException("YouTube did not provide an available rating action for this video.")
            val apiUrl = endpoint.first
            val payload = endpoint.second
            val body = JSONObject().put("context", JSONObject().put("client", context))
            endpoint.third?.let { body.put("clickTrackingParams", it) }
            val keys = payload.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key != "context") {
                    body.put(key, payload.get(key))
                }
            }
            val result = postAccountJson(session, configuration, apiUrl, body, MAX_MUTATION_RESPONSE_BYTES)
            if (result.has("error")) throw IOException("YouTube rejected the rating change.")
        }

    suspend fun createPlaylist(session: YouTubeBrowserSession, title: String, language: String = "en"): YouTubePlaylist =
        withContext(Dispatchers.IO) {
            if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
            val cleanTitle = title.trim().takeIf { it.isNotBlank() && it.length <= 150 }
                ?: throw IllegalArgumentException("Enter a valid YouTube playlist title.")
            val configuration = configuration(language, session, useCached = true)
            if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
            val body = JSONObject()
                .put("context", JSONObject().put("client", clientContext(configuration, language)))
                .put("title", cleanTitle)
                .put("privacyStatus", "PRIVATE")
            val result = postAccountJson(session, configuration, "playlist/create", body, MAX_MUTATION_RESPONSE_BYTES)
            if (result.has("error")) throw IOException("YouTube rejected creating this playlist.")
            val playlistId = result.optString("playlistId").takeIf { PLAYLIST_ID.matches(it) }
                ?: throw IOException("YouTube did not return the created playlist ID.")
            YouTubePlaylist(playlistId, cleanTitle, 0)
        }

    suspend fun renamePlaylist(
        session: YouTubeBrowserSession,
        playlist: YouTubePlaylist,
        title: String,
        language: String = "en",
    ): YouTubePlaylist = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(PLAYLIST_ID.matches(playlist.id)) { "This YouTube playlist has an invalid ID." }
        val cleanTitle = title.trim().takeIf { it.isNotBlank() && it.length <= 150 }
            ?: throw IllegalArgumentException("Enter a valid YouTube playlist title.")
        editPlaylist(
            session = session,
            playlistId = playlist.id,
            action = JSONObject().put("action", "ACTION_SET_PLAYLIST_NAME").put("playlistName", cleanTitle),
            language = language,
        )
        playlist.copy(title = cleanTitle)
    }

    suspend fun setPlaylistPrivacy(
        session: YouTubeBrowserSession,
        playlist: YouTubePlaylist,
        privacyStatus: String,
        language: String = "en",
    ): YouTubePlaylist = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(PLAYLIST_ID.matches(playlist.id)) { "This YouTube playlist has an invalid ID." }
        val privacyValue = when (privacyStatus.trim().lowercase()) {
            "public" -> "PRIVACY_PUBLIC"
            "unlisted" -> "PRIVACY_UNLISTED"
            "private" -> "PRIVACY_PRIVATE"
            else -> throw IllegalArgumentException("Choose a valid playlist visibility.")
        }
        editPlaylist(
            session = session,
            playlistId = playlist.id,
            action = JSONObject().put("action", "ACTION_SET_PLAYLIST_PRIVACY").put("playlistPrivacy", privacyValue),
            language = language,
        )
        playlist
    }

    suspend fun deletePlaylist(session: YouTubeBrowserSession, playlistId: String, language: String = "en") =
        withContext(Dispatchers.IO) {
            if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
            require(PLAYLIST_ID.matches(playlistId)) { "This YouTube playlist has an invalid ID." }
            val configuration = configuration(language, session, useCached = true)
            if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
            val body = JSONObject()
                .put("context", JSONObject().put("client", clientContext(configuration, language)))
                .put("playlistId", playlistId)
            val result = postAccountJson(session, configuration, "playlist/delete", body, MAX_MUTATION_RESPONSE_BYTES)
            if (result.has("error")) throw IOException("YouTube rejected deleting this playlist.")
        }

    suspend fun addToPlaylist(
        session: YouTubeBrowserSession,
        playlistId: String,
        videoId: String,
        language: String = "en",
    ) = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(PLAYLIST_ID.matches(playlistId)) { "This YouTube playlist has an invalid ID." }
        require(VIDEO_ID.matches(videoId)) { "This video has an invalid YouTube ID." }
        editPlaylist(
            session = session,
            playlistId = playlistId,
            action = JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", videoId),
            language = language,
        )
    }

    suspend fun removeFromPlaylist(
        session: YouTubeBrowserSession,
        playlistId: String,
        playlistItemId: String,
        language: String = "en",
    ) = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(PLAYLIST_ID.matches(playlistId)) { "This YouTube playlist has an invalid ID." }
        val cleanItemId = playlistItemId.trim()
        require(cleanItemId.isNotEmpty() && cleanItemId.length <= 256) { "Invalid playlist item ID." }
        val action = if (VIDEO_ID.matches(cleanItemId)) {
            JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", cleanItemId)
        } else {
            JSONObject().put("action", "ACTION_REMOVE_VIDEO").put("setVideoId", cleanItemId)
        }
        editPlaylist(session, playlistId, action, language)
    }

    suspend fun movePlaylistItem(
        session: YouTubeBrowserSession,
        playlistId: String,
        playlistItemId: String,
        videoId: String,
        newPosition: Int,
        language: String = "en",
    ) = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(PLAYLIST_ID.matches(playlistId)) { "This YouTube playlist has an invalid ID." }
        require(newPosition >= 0) { "Choose a valid playlist item position." }
        val configuration = configuration(language, session)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val root = browse(session, configuration, "VL$playlistId", null, language)
        val entries = mutableListOf<Pair<String, String>>() // videoId to setVideoId
        collectPlaylistSetVideoIds(root, entries)
        val currentIndex = entries.indexOfFirst { (vid, setId) ->
            setId == playlistItemId || (vid == videoId && setId.isNotEmpty())
        }
        if (currentIndex < 0) throw IOException("YouTube could not locate this video in the playlist.")
        val clampedTarget = newPosition.coerceIn(0, entries.lastIndex)
        if (currentIndex == clampedTarget) return@withContext
        val movedSetVideoId = entries[currentIndex].second
        val predecessorSetVideoId = if (clampedTarget == 0) "" else {
            entries[if (clampedTarget > currentIndex) clampedTarget else clampedTarget - 1].second
        }
        val action = JSONObject()
            .put("action", "ACTION_MOVE_VIDEO_AFTER")
            .put("setVideoId", movedSetVideoId)
        if (predecessorSetVideoId.isNotEmpty()) action.put("movedVideoIdPredecessor", predecessorSetVideoId)
        editPlaylist(session, playlistId, action, language)
    }

    suspend fun postComment(
        session: YouTubeBrowserSession,
        videoId: String,
        text: String,
        language: String = "en",
    ) = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        require(VIDEO_ID.matches(videoId)) { "This video has an invalid YouTube ID." }
        val cleanText = text.trim().takeIf { it.isNotBlank() && it.length <= 10_000 }
            ?: throw IllegalArgumentException("Enter a comment before sending.")
        val configuration = configuration(language, session, useCached = true)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val nextBody = JSONObject()
            .put("context", JSONObject().put("client", clientContext(configuration, language)))
            .put("videoId", videoId)
        val nextRoot = postAccountJson(session, configuration, "next", nextBody, MAX_RESPONSE_BYTES)
        val createParams = findCreateCommentParams(nextRoot)
            ?: throw IOException("YouTube did not provide comment creation parameters for this video.")
        val commentBody = JSONObject()
            .put("context", JSONObject().put("client", clientContext(configuration, language)))
            .put("createCommentParams", createParams)
            .put("commentText", cleanText)
        val result = postAccountJson(session, configuration, "comment/create_comment", commentBody, MAX_MUTATION_RESPONSE_BYTES)
        if (result.has("error")) throw IOException("YouTube rejected posting this comment.")
    }

    suspend fun postReply(
        session: YouTubeBrowserSession,
        parentId: String,
        text: String,
        language: String = "en",
    ) = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        val cleanParent = parentId.trim().takeIf { it.isNotBlank() && it.length <= MAX_CONTINUATION_LENGTH }
            ?: throw IllegalArgumentException("This comment cannot be replied to.")
        val cleanText = text.trim().takeIf { it.isNotBlank() && it.length <= 10_000 }
            ?: throw IllegalArgumentException("Enter a reply before sending.")
        val configuration = configuration(language, session, useCached = true)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val replyBody = JSONObject()
            .put("context", JSONObject().put("client", clientContext(configuration, language)))
            .put("createReplyParams", cleanParent)
            .put("commentText", cleanText)
        val result = postAccountJson(session, configuration, "comment/create_comment_reply", replyBody, MAX_MUTATION_RESPONSE_BYTES)
        if (result.has("error")) throw IOException("YouTube rejected posting this reply.")
    }

    private fun editPlaylist(
        session: YouTubeBrowserSession,
        playlistId: String,
        action: JSONObject,
        language: String,
    ) {
        val configuration = configuration(language, session, useCached = true)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val body = JSONObject()
            .put("context", JSONObject().put("client", clientContext(configuration, language)))
            .put("playlistId", playlistId)
            .put("actions", JSONArray().put(action))
        val result = postAccountJson(session, configuration, "browse/edit_playlist", body, MAX_MUTATION_RESPONSE_BYTES)
        if (result.has("error")) throw IOException("YouTube rejected this playlist change.")
    }

    private fun findCreateCommentParams(value: Any?): String? = when (value) {
        is JSONObject -> {
            val direct = value.optJSONObject("createCommentEndpoint")?.optString("createCommentParams")
                ?.takeIf(String::isNotBlank)
            if (direct != null) direct else {
                val keys = value.keys()
                var found: String? = null
                while (keys.hasNext() && found == null) found = findCreateCommentParams(value.opt(keys.next()))
                found
            }
        }
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { findCreateCommentParams(value.opt(it)) }
        else -> null
    }

    private fun collectPlaylistSetVideoIds(value: Any?, out: MutableList<Pair<String, String>>) {
        when (value) {
            is JSONObject -> {
                val renderer = value.optJSONObject("playlistVideoRenderer")
                if (renderer != null) {
                    val vid = renderer.optString("videoId")
                    val setId = renderer.optString("setVideoId")
                    if (vid.isNotBlank() && setId.isNotBlank()) out.add(vid to setId)
                }
                val keys = value.keys()
                while (keys.hasNext()) collectPlaylistSetVideoIds(value.opt(keys.next()), out)
            }
            is JSONArray -> for (index in 0 until value.length()) collectPlaylistSetVideoIds(value.opt(index), out)
        }
    }

    private fun clientContext(configuration: Configuration, language: String): JSONObject = JSONObject()
        .put("clientName", "WEB")
        .put("clientVersion", configuration.clientVersion)
        .put("hl", language.take(8))
        .put("gl", "US")
        .put("timeZone", "UTC")
        .put("utcOffsetMinutes", 0)
        .apply { if (configuration.visitorData.isNotBlank()) put("visitorData", configuration.visitorData) }

    private fun postAccountJson(
        session: YouTubeBrowserSession,
        configuration: Configuration,
        apiPath: String,
        body: JSONObject,
        maxBytes: Int,
    ): JSONObject {
        val path = apiPath.removePrefix("/youtubei/v1/").trim('/')
        if (!ACCOUNT_ACTION_PATH.matches(path)) throw IOException("YouTube returned an unsupported account action.")
        val url = innerTubeUrl("youtubei/v1/$path", configuration.apiKey)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Origin", YOUTUBE_ORIGIN)
            .header("Referer", "$YOUTUBE_ORIGIN/")
            .header("X-Origin", YOUTUBE_ORIGIN)
            .header("X-Goog-AuthUser", configuration.authUser)
            .header("X-Youtube-Client-Name", "1")
            .header("X-Youtube-Client-Version", configuration.clientVersion)
            .apply { if (configuration.visitorData.isNotBlank()) header("X-Goog-Visitor-Id", configuration.visitorData) }
            .header("Cookie", session.cookieHeader(path = url.encodedPath, nowSeconds = nowSeconds()))
            .header("Authorization", requireAuthorizationHeader(session, url.encodedPath))
            .header("X-Youtube-Bootstrap-Logged-In", "true")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!isExpectedOrigin(response.request.url)) {
                    throw IOException("YouTube redirected the account action to an unexpected host.")
                }
                if (!response.isSuccessful) throw subscriptionHttpError(response.code)
                val responseBody = response.body ?: return@use JSONObject()
                if (responseBody.contentLength() > maxBytes) throw IOException("YouTube returned an oversized account action response.")
                val content = readBounded(responseBody.byteStream(), maxBytes)
                if (content.isBlank()) JSONObject() else runCatching { JSONObject(content) }
                    .getOrElse { error -> throw IOException("YouTube returned an invalid account action response.", error) }
            }
        } catch (expired: YouTubeBrowserSessionExpiredException) {
            invalidateSessionConfiguration(session)
            throw expired
        }
    }

    private fun findRatingStatus(value: Any?): String? = when (value) {
        is JSONObject -> {
            val direct = value.optJSONObject("likeStatusEntity")?.optString("likeStatus")
                ?: value.optString("likeStatus").takeIf { it == "LIKE" || it == "DISLIKE" }
            if (direct == "LIKE" || direct == "DISLIKE") direct else {
                val keys = value.keys()
                var found: String? = null
                while (keys.hasNext() && found == null) found = findRatingStatus(value.opt(keys.next()))
                found
            }
        }
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { findRatingStatus(value.opt(it)) }
        else -> null
    }

    private fun findRatingEndpoint(value: Any?, path: String, videoId: String): Triple<String, JSONObject, String?>? {
        when (value) {
            is JSONObject -> {
                val metaPath = value.optJSONObject("commandMetadata")?.optJSONObject("webCommandMetadata")
                    ?.optString("apiUrl").orEmpty().removePrefix("/youtubei/v1/").trim('/')
                val endpoint = value.optJSONObject("likeEndpoint")
                if (metaPath == "like/$path" && endpoint != null &&
                    endpoint.optJSONObject("target")?.optString("videoId") == videoId
                ) return Triple(metaPath, endpoint, value.optString("clickTrackingParams").takeIf(String::isNotBlank))
                val keys = value.keys()
                while (keys.hasNext()) findRatingEndpoint(value.opt(keys.next()), path, videoId)?.let { return it }
            }
            is JSONArray -> for (index in 0 until value.length()) {
                findRatingEndpoint(value.opt(index), path, videoId)?.let { return it }
            }
        }
        return null
    }

    private suspend fun pageInternal(
        accessToken: String?,
        cookieSession: YouTubeBrowserSession?,
        continuation: String?,
        language: String,
    ): com.lowtube.android.model.SearchPage = withContext(Dispatchers.IO) {
        if (accessToken == null && cookieSession != null && !cookieSession.isAuthenticated(nowSeconds())) {
            throw YouTubeBrowserSessionExpiredException()
        }
        require((accessToken?.isNotBlank() == true) || cookieSession?.isAuthenticated(nowSeconds()) == true) {
            "Connect a Google account or import an active YouTube browser session."
        }
        require(accessToken == null || (accessToken.length <= MAX_ACCESS_TOKEN_LENGTH && accessToken.none { it == '\r' || it == '\n' })) {
            "Google authorization is invalid. Sign in again."
        }
        val token = continuation?.trim()?.takeIf(String::isNotEmpty)
        require(token == null || token.length <= MAX_CONTINUATION_LENGTH) {
            "YouTube returned an invalid history continuation. Reload the history page."
        }
        val configuration = configuration(language, cookieSession, useCached = token != null)
        if (cookieSession != null && !configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val root = browse(cookieSession, configuration, HISTORY_BROWSE_ID, token, language, accessToken)
        val page = pageParser.parseSearchPage(root)
        if (page.items.size > MAX_PAGE_ITEMS) throw IOException("YouTube returned too many account-history entries in one page.")
        if (page.continuation?.length?.let { it > MAX_CONTINUATION_LENGTH } == true) {
            throw IOException("YouTube returned an invalid account-history continuation.")
        }
        page
    }

    private suspend fun pageForBrowse(
        session: YouTubeBrowserSession,
        browseId: String,
        continuation: String?,
        language: String,
    ): com.lowtube.android.model.SearchPage = withContext(Dispatchers.IO) {
        if (!session.isAuthenticated(nowSeconds())) throw YouTubeBrowserSessionExpiredException()
        val token = continuation?.trim()?.takeIf(String::isNotEmpty)
        require(token == null || token.length <= MAX_CONTINUATION_LENGTH) {
            "YouTube returned an invalid recommendation continuation. Reload recommendations."
        }
        val configuration = configuration(language, session, useCached = token != null)
        if (!configuration.loggedIn) throw YouTubeBrowserSessionExpiredException()
        val root = browse(session, configuration, browseId, token, language)
        val page = pageParser.parseSearchPage(root)
        if (page.items.size > MAX_PAGE_ITEMS) throw IOException("YouTube returned too many account recommendations in one page.")
        if (page.continuation?.length?.let { it > MAX_CONTINUATION_LENGTH } == true) {
            throw IOException("YouTube returned an invalid recommendation continuation.")
        }
        page
    }

    private suspend fun pageForBrowse(
        accessToken: String,
        browseId: String,
        continuation: String?,
        language: String,
    ): com.lowtube.android.model.SearchPage = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH && accessToken.none { it == '\r' || it == '\n' }) {
            "Google authorization is missing or invalid. Sign in again."
        }
        val token = continuation?.trim()?.takeIf(String::isNotEmpty)
        require(token == null || token.length <= MAX_CONTINUATION_LENGTH) {
            "YouTube returned an invalid recommendation continuation. Reload recommendations."
        }
        val configuration = configuration(language, null)
        val root = browse(null, configuration, browseId, token, language, accessToken)
        val page = pageParser.parseSearchPage(root)
        if (page.items.size > MAX_PAGE_ITEMS) throw IOException("YouTube returned too many account recommendations in one page.")
        if (page.continuation?.length?.let { it > MAX_CONTINUATION_LENGTH } == true) {
            throw IOException("YouTube returned an invalid recommendation continuation.")
        }
        page
    }

    private fun browse(
        cookieSession: YouTubeBrowserSession?,
        configuration: Configuration,
        browseId: String,
        continuation: String?,
        language: String,
        accessToken: String? = null,
    ): JSONObject {
        val body = browseBody(configuration, language, browseId, continuation)
        val url = innerTubeUrl("youtubei/v1/browse", configuration.apiKey)
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Origin", YOUTUBE_ORIGIN)
            .header("Referer", "$YOUTUBE_ORIGIN/")
            .header("X-Origin", YOUTUBE_ORIGIN)
            .header("X-Goog-AuthUser", configuration.authUser)
            .header("X-Youtube-Client-Name", "1")
            .header("X-Youtube-Client-Version", configuration.clientVersion)
            .apply { if (configuration.visitorData.isNotBlank()) header("X-Goog-Visitor-Id", configuration.visitorData) }
        if (accessToken != null) {
            requestBuilder.header("Authorization", "Bearer $accessToken")
                .header("X-Youtube-Bootstrap-Logged-In", "true")
        } else {
            val session = requireNotNull(cookieSession)
            requestBuilder.header("Cookie", session.cookieHeader(path = url.encodedPath, nowSeconds = nowSeconds()))
                .header("Authorization", requireAuthorizationHeader(session, url.encodedPath))
                .header("X-Youtube-Bootstrap-Logged-In", "true")
        }
        val request = requestBuilder
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!isExpectedOrigin(response.request.url)) {
                    throw IOException("YouTube redirected the account-history request to an unexpected host.")
                }
                if (!response.isSuccessful) {
                    if (cookieSession != null && response.code == 401) throw YouTubeBrowserSessionExpiredException()
                    throw historyHttpError(response.code)
                }
                val responseBody = response.body ?: throw IOException("YouTube returned an empty account-history page.")
                if (responseBody.contentLength() > MAX_RESPONSE_BYTES) throw IOException("YouTube returned an oversized account-history page.")
                runCatching {
                    JSONObject(readBounded(responseBody.byteStream(), MAX_RESPONSE_BYTES))
                }.getOrElse { error ->
                    throw IOException("YouTube returned an invalid account-history response.", error)
                }
            }
        } catch (expired: YouTubeBrowserSessionExpiredException) {
            invalidateSessionConfiguration(cookieSession)
            throw expired
        }
    }

    private fun configuration(
        language: String,
        cookieSession: YouTubeBrowserSession? = null,
        useCached: Boolean = false,
    ): Configuration {
        val now = nowMs()
        if (cookieSession == null) cachedConfiguration?.takeIf { now - it.fetchedAtMs < CONFIGURATION_TTL_MS }?.let { return it }
        val sessionCacheKey = cookieSession?.let { "${it.libraryKey(nowSeconds())}|${language.take(8)}" }
        if (useCached && sessionCacheKey != null) {
            synchronized(sessionConfigurations) {
                sessionConfigurations[sessionCacheKey]?.takeIf { now - it.fetchedAtMs < CONFIGURATION_TTL_MS }?.let { return it }
            }
        }
        val configUrl = baseUrl.newBuilder().addQueryParameter("hl", language.take(8)).build()
        val requestBuilder = Request.Builder()
            .url(configUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
        if (cookieSession != null) {
            requestBuilder.header("Cookie", cookieSession.cookieHeader(nowSeconds = nowSeconds()))
                .header("Authorization", requireAuthorizationHeader(cookieSession, "/"))
        }
        val request = requestBuilder.get().build()
        val loaded = client.newCall(request).execute().use { response ->
            if (!isExpectedOrigin(response.request.url)) {
                throw IOException("YouTube redirected the account-history configuration request to an unexpected host.")
            }
            if (!response.isSuccessful) {
                if (cookieSession != null && response.code == 401) {
                    invalidateSessionConfiguration(cookieSession)
                    throw YouTubeBrowserSessionExpiredException()
                }
                throw IOException("YouTube configuration request failed (HTTP ${response.code}).")
            }
            val body = response.body ?: throw IOException("YouTube returned an empty configuration response.")
            if (body.contentLength() > MAX_CONFIGURATION_BYTES) throw IOException("YouTube configuration response is oversized.")
            val html = readBounded(body.byteStream(), MAX_CONFIGURATION_BYTES)
            val config = embeddedObject(html, "ytcfg.set(")
                ?: throw IOException("YouTube catalogue configuration is unavailable. Retry later.")
            val clientConfig = config.optJSONObject("INNERTUBE_CONTEXT")?.optJSONObject("client")
            val clientVersion = config.optString("INNERTUBE_CLIENT_VERSION", clientConfig?.optString("clientVersion").orEmpty())
            val apiKey = config.optString("INNERTUBE_API_KEY")
            val visitorData = config.optString("VISITOR_DATA", clientConfig?.optString("visitorData").orEmpty())
            val authUser = config.optString("SESSION_INDEX").toIntOrNull()?.takeIf { it in 0..99 }?.toString() ?: "0"
            if (!CLIENT_VERSION.matches(clientVersion) || !API_KEY.matches(apiKey)) {
                throw IOException("YouTube catalogue configuration is incomplete. Retry later.")
            }
            Configuration(
                clientVersion,
                apiKey,
                visitorData.take(MAX_VISITOR_DATA_LENGTH),
                authUser,
                config.optBoolean("LOGGED_IN"),
                now,
            )
        }
        if (cookieSession == null) cachedConfiguration = loaded
        else if (loaded.loggedIn && sessionCacheKey != null) {
            synchronized(sessionConfigurations) {
                sessionConfigurations[sessionCacheKey] = loaded
            }
        } else if (!loaded.loggedIn) {
            invalidateSessionConfiguration(cookieSession)
        }
        return loaded
    }

    internal fun historyBrowseBody(configuration: Configuration, language: String, continuation: String?): JSONObject =
        browseBody(configuration, language, HISTORY_BROWSE_ID, continuation)

    private fun browseBody(configuration: Configuration, language: String, browseId: String, continuation: String?): JSONObject {
        val clientContext = JSONObject()
            .put("clientName", "WEB")
            .put("clientVersion", configuration.clientVersion)
            .put("hl", language.take(8))
            .put("gl", "US")
            .put("timeZone", "UTC")
            .put("utcOffsetMinutes", 0)
        if (configuration.visitorData.isNotBlank()) clientContext.put("visitorData", configuration.visitorData)
        val body = JSONObject().put("context", JSONObject().put("client", clientContext))
        if (continuation.isNullOrBlank()) body.put("browseId", browseId)
        else body.put("continuation", continuation)
        return body
    }

    private fun collectChannels(value: Any?, output: MutableMap<String, String>) {
        when (value) {
            is JSONObject -> {
                val renderer = value.optJSONObject("channelRenderer")
                if (renderer != null) {
                    val id = renderer.optString("channelId")
                    val titleValue = renderer.opt("title")
                    val title = when (titleValue) {
                        is JSONObject -> titleValue.optString("simpleText").ifBlank {
                            titleValue.optJSONArray("runs")?.let { runs ->
                                buildString { for (index in 0 until runs.length()) append(runs.optJSONObject(index)?.optString("text").orEmpty()) }
                            }.orEmpty()
                        }
                        null -> ""
                        else -> ""
                    }.trim()
                    if (CHANNEL_ID.matches(id) && title.isNotBlank() && title.length <= 250 && id !in output) output[id] = title
                }
                val keys = value.keys()
                while (keys.hasNext()) collectChannels(value.opt(keys.next()), output)
            }
            is JSONArray -> for (index in 0 until value.length()) collectChannels(value.opt(index), output)
            null -> Unit
            else -> Unit
        }
    }

    private fun findContinuation(value: Any?): String? = when (value) {
        is JSONObject -> {
            value.optJSONObject("continuationCommand")?.optString("token")?.takeIf(String::isNotBlank)
                ?: run {
                    val keys = value.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) found = findContinuation(value.opt(keys.next()))
                    found
                }
        }
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { findContinuation(value.opt(it)) }
        else -> null
    }

    private fun embeddedObject(source: String, marker: String): JSONObject? {
        var offset = 0
        while (offset < source.length) {
            val markerAt = source.indexOf(marker, offset)
            if (markerAt < 0) return null
            var start = markerAt + marker.length
            while (start < source.length && source[start].isWhitespace()) start++
            if (start >= source.length || source[start] != '{') {
                offset = start
                continue
            }
            var depth = 0
            var quoted = false
            var escaped = false
            for (index in start until source.length) {
                val char = source[index]
                if (quoted) {
                    if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
                } else when (char) {
                    '"' -> quoted = true
                    '{' -> depth++
                    '}' -> if (--depth == 0) {
                        runCatching { JSONObject(source.substring(start, index + 1)) }.getOrNull()?.let { return it }
                        offset = index + 1
                        break
                    }
                }
            }
            if (offset <= markerAt) return null
        }
        return null
    }

    private fun readBounded(input: java.io.InputStream, maximumBytes: Int): String = input.use {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            total += count
            if (total > maximumBytes) throw IOException("YouTube account-history response exceeds its size limit.")
            output.write(buffer, 0, count)
        }
        output.toString(Charsets.UTF_8.name())
    }

    internal data class Configuration(
        val clientVersion: String,
        val apiKey: String,
        val visitorData: String,
        val authUser: String = "0",
        val loggedIn: Boolean = false,
        val fetchedAtMs: Long = 0L,
    )

    private fun historyHttpError(status: Int): IOException = YouTubeAccountHistoryHttpException(status)

    private fun subscriptionHttpError(status: Int): IOException {
        if (status == 401) return YouTubeBrowserSessionExpiredException()
        return IOException(when (status) {
            400, 401, 403 -> "YouTube did not accept the imported session for this subscription change (HTTP $status)."
            429, 503 -> "YouTube temporarily limited subscription changes (HTTP $status)."
            else -> "YouTube subscription change failed (HTTP $status)."
        })
    }

    private companion object {
        const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        val DEFAULT_BASE_URL = YOUTUBE_ORIGIN.toHttpUrl()
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
        const val HISTORY_BROWSE_ID = "FEhistory"
        private const val SUBSCRIPTIONS_BROWSE_ID = "FEchannels"
        private const val HOME_BROWSE_ID = "FEwhat_to_watch"
        private const val PLAYLISTS_BROWSE_ID = "FEplaylist_aggregation"
        private const val WATCH_LATER_BROWSE_ID = "VLWL"
        private const val LIKED_VIDEOS_BROWSE_ID = "VLLL"
        private const val WATCH_LATER_PLAYLIST_ID = "WL"
        private const val MAX_SUBSCRIPTION_PAGES = 50
        private const val MAX_YOUTUBE_SUBSCRIPTIONS = 5_000
        private const val MAX_PLAYLIST_PAGES = 50
        private const val MAX_YOUTUBE_PLAYLISTS = 1_000
        private const val MAX_PLAYLIST_VIDEOS = 5_000
        const val MAX_ACCESS_TOKEN_LENGTH = 16_384
        const val MAX_CONTINUATION_LENGTH = 16_384
        const val MAX_VISITOR_DATA_LENGTH = 4_096
        const val MAX_CONFIGURATION_BYTES = 4 * 1024 * 1024
        const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        const val MAX_PAGE_ITEMS = 100
        private const val MAX_MUTATION_RESPONSE_BYTES = 512 * 1024
        const val CONFIGURATION_TTL_MS = 15 * 60 * 1000L
        private const val MAX_SESSION_CONFIGURATIONS = 4
        val API_KEY = Regex("^[A-Za-z0-9_-]{20,256}$")
        val CLIENT_VERSION = Regex("^[0-9.]{1,64}$")
        private val ACCOUNT_ACTION_PATH = Regex("^(?:next|like/(?:like|dislike|removelike)|playlist/(?:create|delete)|browse/edit_playlist|comment/(?:create_comment|create_comment_reply))$")
        val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
        val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
        private val PLAYLIST_ID = Regex("^[A-Za-z0-9_-]{10,200}$")
        private const val SUBSCRIBE_PARAMS = "EgIIAhgA"
        private const val UNSUBSCRIBE_PARAMS = "CgIIAhgA"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    }
}

internal class YouTubeAccountHistoryHttpException(val statusCode: Int) : IOException(
    when (statusCode) {
        400, 401, 403 -> "YouTube did not accept authorization for its experimental account-history endpoint (HTTP $statusCode)."
        429, 503 -> "YouTube temporarily limited account-history requests (HTTP $statusCode)."
        else -> "YouTube account-history request failed (HTTP $statusCode)."
    },
)

internal class YouTubeBrowserSessionExpiredException : IOException(
    "YouTube no longer accepts the imported browser session. Import a fresh session.",
)
