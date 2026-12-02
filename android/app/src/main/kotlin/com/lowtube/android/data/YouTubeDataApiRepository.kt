package com.lowtube.android.data

import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

data class GoogleAccountProfile(
    val subject: String,
    val email: String,
    val displayName: String,
    val pictureUrl: String = "",
)

internal object GoogleProfileAvatarPolicy {
    private val trustedHosts = setOf("lh3.googleusercontent.com", "lh4.googleusercontent.com")
    private const val MAX_PICTURE_URL_LENGTH = 2048

    fun validate(raw: String): String {
        if (raw.isBlank() || raw.length > MAX_PICTURE_URL_LENGTH) return ""
        val uri = runCatching { URI(raw) }.getOrNull() ?: return ""
        if (uri.rawUserInfo != null) return ""
        val url = raw.toHttpUrlOrNull() ?: return ""
        if (!url.isHttps ||
            url.host.lowercase() !in trustedHosts ||
            url.username.isNotEmpty() ||
            url.password.isNotEmpty() ||
            url.port != 443 ||
            !url.encodedPath.startsWith("/")) return ""
        return url.toString()
    }
}

/** Reads the signed-in user's channel subscriptions through the official YouTube Data API. */
class YouTubeDataApiRepository internal constructor(
    private val apiBaseUrl: HttpUrl,
    private val openIdBaseUrl: HttpUrl = apiBaseUrl,
    private val oauthBaseUrl: HttpUrl = apiBaseUrl,
    private val client: OkHttpClient = defaultClient(),
) {
    constructor() : this(
        apiBaseUrl = DEFAULT_API_BASE_URL,
        openIdBaseUrl = DEFAULT_OPENID_BASE_URL,
        oauthBaseUrl = DEFAULT_OAUTH_BASE_URL,
    )

    private fun apiUrlBuilder(): HttpUrl.Builder = apiBaseUrl.newBuilder()

    suspend fun userProfile(accessToken: String): GoogleAccountProfile = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try signing in again."
        }
        val url = openIdBaseUrl.newBuilder().addPathSegments("v1/userinfo").build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Google could not return the signed-in account profile (HTTP ${response.code}).")
            val body = response.body ?: throw IOException("Google returned an empty account profile.")
            if (body.contentLength() > MAX_PROFILE_BYTES) throw IOException("Google returned an oversized account profile.")
            val json = parseJsonObject(readBounded(body.byteStream(), MAX_PROFILE_BYTES), "Google returned an invalid account profile.")
            val subject = json.optString("sub").trim()
            val email = json.optString("email").trim().take(MAX_EMAIL_LENGTH)
            val displayName = json.optString("name").trim().take(MAX_NAME_LENGTH)
            val pictureUrl = GoogleProfileAvatarPolicy.validate(json.optString("picture"))
            if (subject.isBlank() || email.isBlank() || !json.optBoolean("email_verified", false)) {
                throw IOException("Google did not return a verified account email.")
            }
            GoogleAccountProfile(subject, email, displayName, pictureUrl)
        }
    }

    suspend fun subscriptions(accessToken: String): List<YouTubeSubscription> = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) { "Google authorization is missing. Try syncing again." }
        val result = LinkedHashMap<String, YouTubeSubscription>()
        var pageToken: String? = null
        var pageCount = 0
        do {
            if (++pageCount > MAX_PAGES) throw IOException("This account has too many subscriptions to sync in one request.")
            val url = apiUrlBuilder()
                .addPathSegments("youtube/v3/subscriptions")
                .addQueryParameter("part", "snippet")
                .addQueryParameter("mine", "true")
                .addQueryParameter("maxResults", PAGE_SIZE.toString())
                .apply { if (!pageToken.isNullOrBlank()) addQueryParameter("pageToken", pageToken) }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException(apiError(response.code))
                val body = response.body ?: throw IOException("YouTube returned an empty subscriptions response.")
                if (body.contentLength() > MAX_PAGE_BYTES) throw IOException("YouTube returned an oversized subscriptions page.")
                val json = parseJsonObject(readBounded(body.byteStream(), MAX_PAGE_BYTES), "YouTube returned an invalid subscriptions response.")
                val items = json.optJSONArray("items") ?: throw IOException("YouTube returned an invalid subscriptions response.")
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: throw IOException("YouTube returned an invalid subscription entry.")
                    val snippet = item.optJSONObject("snippet") ?: throw IOException("YouTube returned an invalid subscription entry.")
                    val channelId = snippet.optJSONObject("resourceId")?.optString("channelId").orEmpty()
                    val title = snippet.optString("title").trim().take(MAX_TITLE_LENGTH)
                    if (!CHANNEL_ID.matches(channelId) || title.isBlank()) throw IOException("YouTube returned an invalid subscription entry.")
                    result[channelId] = YouTubeSubscription(channelId, title)
                    if (result.size > MAX_SUBSCRIPTIONS) throw IOException("This account has too many subscriptions to sync.")
                }
                pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
            }
        } while (pageToken != null)
        result.values.toList()
    }

    /** Lists the signed-in user's own playlists. The caller decides whether to retain results in memory. */
    suspend fun userPlaylists(accessToken: String): List<YouTubePlaylist> = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Load playlists again."
        }
        val result = LinkedHashMap<String, YouTubePlaylist>()
        var pageToken: String? = null
        var pageCount = 0
        do {
            if (++pageCount > MAX_PLAYLIST_PAGES) throw IOException("This account has too many playlists to load in one request.")
            val url = apiUrlBuilder()
                .addPathSegments("youtube/v3/playlists")
                .addQueryParameter("part", "snippet,contentDetails,status")
                .addQueryParameter("mine", "true")
                .addQueryParameter("maxResults", PAGE_SIZE.toString())
                .apply { if (!pageToken.isNullOrBlank()) addQueryParameter("pageToken", pageToken) }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException(apiError(response.code))
                val body = response.body ?: throw IOException("YouTube returned an empty playlists response.")
                if (body.contentLength() > MAX_PAGE_BYTES) throw IOException("YouTube returned an oversized playlists page.")
                val json = parseJsonObject(readBounded(body.byteStream(), MAX_PAGE_BYTES), "YouTube returned an invalid playlists response.")
                val items = json.optJSONArray("items") ?: throw IOException("YouTube returned an invalid playlists response.")
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: throw IOException("YouTube returned an invalid playlist entry.")
                    val id = item.optString("id")
                    val snippet = item.optJSONObject("snippet") ?: throw IOException("YouTube returned an invalid playlist entry.")
                    val title = snippet.optString("title").trim().take(MAX_TITLE_LENGTH)
                    val videoCount = item.optJSONObject("contentDetails")?.optInt("itemCount", 0)?.coerceAtLeast(0) ?: 0
                    if (!PLAYLIST_ID.matches(id) || title.isBlank()) throw IOException("YouTube returned an invalid playlist entry.")
                    result[id] = YouTubePlaylist(
                        id = id,
                        title = title,
                        videoCount = videoCount,
                        description = snippet.optString("description").take(MAX_PLAYLIST_DESCRIPTION_LENGTH),
                        defaultLanguage = snippet.optString("defaultLanguage").take(MAX_LANGUAGE_CODE_LENGTH),
                        privacyStatus = item.optJSONObject("status")?.optString("privacyStatus").orEmpty(),
                        podcastStatus = item.optJSONObject("status")?.optString("podcastStatus").orEmpty(),
                    )
                    if (result.size > MAX_PLAYLISTS) throw IOException("This account has too many playlists to load.")
                }
                pageToken = json.optString("nextPageToken").takeIf(String::isNotBlank)
            }
        } while (pageToken != null)
        result.values.toList()
    }

    /** Creates a private playlist owned by the signed-in user. */
    suspend fun createPrivatePlaylist(accessToken: String, title: String): YouTubePlaylist = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty() && cleanTitle.codePointCount(0, cleanTitle.length) <= MAX_PLAYLIST_TITLE_CODE_POINTS) {
            "Enter a playlist name up to $MAX_PLAYLIST_TITLE_CODE_POINTS characters long."
        }
        val body = JSONObject()
            .put("snippet", JSONObject().put("title", cleanTitle))
            .put("status", JSONObject().put("privacyStatus", "private"))
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/playlists")
            .addQueryParameter("part", "snippet,status,contentDetails")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException(playlistMutationError(response.code, readErrorBody(response), "create this playlist"))
            val responseBody = response.body ?: throw IOException("YouTube returned an empty playlist response.")
            if (responseBody.contentLength() > MAX_PAGE_BYTES) throw IOException("YouTube returned an oversized playlist response.")
            val item = parseJsonObject(readBounded(responseBody.byteStream(), MAX_PAGE_BYTES), "YouTube returned an invalid created playlist.")
            val id = item.optString("id")
            val savedTitle = item.optJSONObject("snippet")?.optString("title")?.trim().orEmpty()
            if (!PLAYLIST_ID.matches(id) || savedTitle.isBlank()) throw IOException("YouTube returned an invalid created playlist.")
            YouTubePlaylist(
                id = id,
                title = savedTitle.take(MAX_TITLE_LENGTH),
                videoCount = item.optJSONObject("contentDetails")?.optInt("itemCount", 0)?.coerceAtLeast(0) ?: 0,
                privacyStatus = item.optJSONObject("status")?.optString("privacyStatus").orEmpty().ifBlank { "private" },
            )
        }
    }

    suspend fun deletePlaylist(accessToken: String, playlistId: String) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(PLAYLIST_ID.matches(playlistId) && playlistId.startsWith("PL")) {
            "Only user-created YouTube playlists can be deleted."
        }
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/playlists")
            .addQueryParameter("id", playlistId)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException(playlistMutationError(response.code, readErrorBody(response), "delete this playlist"))
        }
    }

    /** Renames one user-created playlist while preserving its existing description. */
    suspend fun renamePlaylist(
        accessToken: String,
        playlist: YouTubePlaylist,
        title: String,
    ): YouTubePlaylist = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(PLAYLIST_ID.matches(playlist.id) && playlist.id.startsWith("PL")) {
            "Only user-created YouTube playlists can be renamed."
        }
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty() && cleanTitle.codePointCount(0, cleanTitle.length) <= MAX_PLAYLIST_TITLE_CODE_POINTS) {
            "Enter a playlist name up to $MAX_PLAYLIST_TITLE_CODE_POINTS characters long."
        }
        val description = playlist.description.take(MAX_PLAYLIST_DESCRIPTION_LENGTH)
        val body = JSONObject()
            .put("id", playlist.id)
            .put("snippet", JSONObject().apply {
                put("title", cleanTitle)
                put("description", description)
                playlist.defaultLanguage.take(MAX_LANGUAGE_CODE_LENGTH).takeIf(String::isNotBlank)?.let { put("defaultLanguage", it) }
            })
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/playlists")
            .addQueryParameter("part", "snippet")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .put(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException(playlistMutationError(response.code, readErrorBody(response), "rename this playlist"))
        }
        playlist.copy(title = cleanTitle.take(MAX_TITLE_LENGTH), description = description)
    }

    /** Changes visibility of a user-created playlist while preserving its mutable snippet/status fields. */
    suspend fun setPlaylistPrivacy(
        accessToken: String,
        playlist: YouTubePlaylist,
        privacyStatus: String,
    ): YouTubePlaylist = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(PLAYLIST_ID.matches(playlist.id) && playlist.id.startsWith("PL")) {
            "Only user-created YouTube playlists can change visibility."
        }
        require(privacyStatus in ALLOWED_PLAYLIST_PRIVACY_STATUSES) { "Choose a valid YouTube playlist visibility." }
        val snippet = JSONObject()
            .put("title", playlist.title)
            .put("description", playlist.description.take(MAX_PLAYLIST_DESCRIPTION_LENGTH))
        playlist.defaultLanguage.take(MAX_LANGUAGE_CODE_LENGTH).takeIf(String::isNotBlank)?.let { snippet.put("defaultLanguage", it) }
        val status = JSONObject().put("privacyStatus", privacyStatus)
        playlist.podcastStatus.take(MAX_PODCAST_STATUS_LENGTH).takeIf(String::isNotBlank)?.let { status.put("podcastStatus", it) }
        val body = JSONObject()
            .put("id", playlist.id)
            .put("snippet", snippet)
            .put("status", status)
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/playlists")
            .addQueryParameter("part", "snippet,status")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .put(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException(playlistMutationError(response.code, readErrorBody(response), "change this playlist's visibility"))
        }
        playlist.copy(privacyStatus = privacyStatus)
    }

    /** Reads one authenticated playlist, including private playlists owned by the signed-in user. */
    suspend fun playlistVideos(accessToken: String, playlistId: String): List<VideoItem> = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Open the playlist again."
        }
        require(PLAYLIST_ID.matches(playlistId)) { "This YouTube playlist has an invalid ID." }
        val result = ArrayList<VideoItem>()
        var pageToken: String? = null
        var pageCount = 0
        do {
            if (++pageCount > MAX_PLAYLIST_PAGES) throw IOException("This playlist has too many videos to load in one request.")
            val url = apiUrlBuilder()
                .addPathSegments("youtube/v3/playlistItems")
                .addQueryParameter("part", "snippet,contentDetails")
                .addQueryParameter("playlistId", playlistId)
                .addQueryParameter("maxResults", PAGE_SIZE.toString())
                .apply { if (!pageToken.isNullOrBlank()) addQueryParameter("pageToken", pageToken) }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException(apiError(response.code))
                val body = response.body ?: throw IOException("YouTube returned an empty playlist-items response.")
                if (body.contentLength() > MAX_PAGE_BYTES) throw IOException("YouTube returned an oversized playlist page.")
                val json = parseJsonObject(readBounded(body.byteStream(), MAX_PAGE_BYTES), "YouTube returned an invalid playlist-items response.")
                val items = json.optJSONArray("items") ?: throw IOException("YouTube returned an invalid playlist-items response.")
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: throw IOException("YouTube returned an invalid playlist item.")
                    val snippet = item.optJSONObject("snippet")
                    val videoId = snippet?.optJSONObject("resourceId")?.optString("videoId").orEmpty()
                    val title = snippet?.optString("title").orEmpty().trim().take(MAX_TITLE_LENGTH)
                    val playableVideoId = videoId.takeIf(VIDEO_ID::matches)
                    val unavailable = snippet == null || playableVideoId == null || title.isBlank() || title == "[Deleted video]" || title == "[Private video]"
                    val playlistItemId = item.optString("id").takeIf { it.matches(PLAYLIST_ITEM_ID) }.orEmpty()
                    val channelId = snippet?.optString("videoOwnerChannelId")?.takeIf(CHANNEL_ID::matches).orEmpty()
                    result += VideoItem(
                        id = playableVideoId ?: "unavailable-${playlistItemId.ifBlank { "$pageCount-$index" }}",
                        title = title,
                        channel = if (unavailable) "" else snippet.optString("videoOwnerChannelTitle").trim().take(MAX_TITLE_LENGTH),
                        channelId = if (unavailable) "" else channelId,
                        kind = if (unavailable) "unavailable" else "video",
                        thumbnailUrl = if (unavailable) "" else "https://i.ytimg.com/vi/$playableVideoId/hqdefault.jpg",
                        url = playableVideoId?.let { "https://www.youtube.com/watch?v=$it" }.orEmpty(),
                        playlistItemId = playlistItemId,
                        playlistPosition = snippet?.optInt("position", -1)?.takeIf { it >= 0 } ?: -1,
                    )
                    if (result.size > MAX_PLAYLIST_VIDEOS) throw IOException("This playlist has too many items to load in one request.")
                }
                pageToken = json.optString("nextPageToken").takeIf(String::isNotBlank)
            }
        } while (pageToken != null)
        result.toList()
    }

    /** Reads one page of the signed-in user's Liked videos (`LL`). */
    suspend fun likedVideos(accessToken: String, pageToken: String? = null): SearchPage = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Open Liked videos again."
        }
        val cleanPageToken = pageToken?.trim()?.takeIf(String::isNotEmpty)
        require(cleanPageToken == null || (cleanPageToken.length <= MAX_PAGE_TOKEN_LENGTH && cleanPageToken.none { it == '\r' || it == '\n' })) {
            "This Liked videos page token is invalid."
        }
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/videos")
            .addQueryParameter("part", "snippet,contentDetails")
            .addQueryParameter("myRating", "like")
            .addQueryParameter("maxResults", PAGE_SIZE.toString())
            .apply { if (cleanPageToken != null) addQueryParameter("pageToken", cleanPageToken) }
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException(apiError(response.code))
            val body = response.body ?: throw IOException("YouTube returned an empty liked-videos response.")
            if (body.contentLength() > MAX_PAGE_BYTES) throw IOException("YouTube returned an oversized liked-videos page.")
            val json = parseJsonObject(readBounded(body.byteStream(), MAX_PAGE_BYTES), "YouTube returned an invalid liked-videos response.")
            val items = json.optJSONArray("items") ?: throw IOException("YouTube returned an invalid liked-videos response.")
            val result = ArrayList<VideoItem>(items.length())
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: throw IOException("YouTube returned an invalid liked-video entry.")
                val videoId = item.optString("id")
                val snippet = item.optJSONObject("snippet")
                val title = snippet?.optString("title").orEmpty().trim().take(MAX_TITLE_LENGTH)
                val playableVideoId = videoId.takeIf(VIDEO_ID::matches)
                val unavailable = snippet == null || playableVideoId == null || title.isBlank() ||
                    title == "[Deleted video]" || title == "[Private video]"
                val channelId = snippet?.optString("channelId")?.takeIf(CHANNEL_ID::matches).orEmpty()
                val duration = if (unavailable) "" else formatIsoDuration(item.optJSONObject("contentDetails")?.optString("duration").orEmpty())
                result += VideoItem(
                    id = playableVideoId ?: "unavailable-liked-$index",
                    title = title,
                    channel = if (unavailable) "" else snippet.optString("channelTitle").trim().take(MAX_TITLE_LENGTH),
                    channelId = if (unavailable) "" else channelId,
                    published = if (unavailable) "" else snippet.optString("publishedAt").take(64),
                    duration = duration,
                    kind = if (unavailable) "unavailable" else "video",
                    thumbnailUrl = if (unavailable) "" else "https://i.ytimg.com/vi/$playableVideoId/hqdefault.jpg",
                    url = playableVideoId?.let { "https://www.youtube.com/watch?v=$it" }.orEmpty(),
                )
                if (result.size > MAX_PLAYLIST_VIDEOS) throw IOException("YouTube returned too many liked videos.")
            }
            SearchPage(
                items = result,
                continuation = json.optString("nextPageToken").takeIf(String::isNotBlank),
            )
        }
    }

    suspend fun videoRating(accessToken: String, videoId: String): String = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(VIDEO_ID.matches(videoId)) { "This video has an invalid YouTube ID." }
        currentRating(accessToken, videoId)
    }

    internal fun formatIsoDuration(raw: String): String {
        val match = ISO_DURATION.matchEntire(raw.trim()) ?: return ""
        val rawHours = match.groupValues[1].ifEmpty { "0" }.toLongOrNull() ?: return ""
        val rawMinutes = match.groupValues[2].ifEmpty { "0" }.toLongOrNull() ?: return ""
        val rawSeconds = match.groupValues[3].ifEmpty { "0" }.toLongOrNull() ?: return ""
        if (rawHours == 0L && rawMinutes == 0L && rawSeconds == 0L) return ""
        val totalSeconds = runCatching {
            val hoursSeconds = Math.multiplyExact(rawHours, 3600L)
            val minutesSeconds = Math.multiplyExact(rawMinutes, 60L)
            Math.addExact(Math.addExact(hoursSeconds, minutesSeconds), rawSeconds)
        }.getOrElse { return "" }
        if (totalSeconds <= 0L) return ""
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        }
    }

    /** Adds one public video to a playlist owned by the signed-in account. */
    suspend fun addVideoToPlaylist(accessToken: String, playlistId: String, videoId: String) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(PLAYLIST_ID.matches(playlistId)) { "This YouTube playlist has an invalid ID." }
        require(VIDEO_ID.matches(videoId)) { "This item is not a supported YouTube video." }
        val body = JSONObject()
            .put("snippet", JSONObject()
                .put("playlistId", playlistId)
                .put("resourceId", JSONObject()
                    .put("kind", "youtube#video")
                    .put("videoId", videoId)))
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/playlistItems")
            .addQueryParameter("part", "snippet")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = readErrorBody(response)
                throw IOException(playlistMutationError(response.code, errorBody, "save this video"))
            }
        }
    }

    suspend fun removePlaylistItem(accessToken: String, playlistId: String, playlistItemId: String) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(PLAYLIST_ID.matches(playlistId) && playlistId.startsWith("PL")) {
            "Only items in user-created YouTube playlists can be removed."
        }
        require(PLAYLIST_ITEM_ID.matches(playlistItemId)) { "This YouTube playlist item has an invalid ID." }
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/playlistItems")
            .addQueryParameter("id", playlistItemId)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val body = readErrorBody(response)
                val message = when {
                    body.contains("playlistItemNotFound") || response.code == 404 -> "This playlist item is no longer available. Reload the playlist."
                    body.contains("playlistOperationUnsupported") -> "YouTube does not allow removing items from this playlist."
                    response.code == 401 -> "YouTube authorization expired. Try removing the item again."
                    response.code == 403 -> "YouTube denied access to remove this playlist item."
                    else -> "YouTube could not remove this playlist item (HTTP ${response.code}). Try again later."
                }
                throw IOException(message)
            }
        }
    }

    suspend fun movePlaylistItem(
        accessToken: String,
        playlistId: String,
        playlistItemId: String,
        videoId: String,
        newPosition: Int,
    ) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(PLAYLIST_ID.matches(playlistId) && playlistId.startsWith("PL")) {
            "Only items in user-created YouTube playlists can be reordered."
        }
        require(PLAYLIST_ITEM_ID.matches(playlistItemId)) { "This YouTube playlist item has an invalid ID." }
        require(VIDEO_ID.matches(videoId)) { "This playlist item has no movable video." }
        require(newPosition in 0 until MAX_PLAYLIST_VIDEOS) { "Choose a valid playlist position." }
        val body = JSONObject()
            .put("id", playlistItemId)
            .put("snippet", JSONObject()
                .put("playlistId", playlistId)
                .put("resourceId", JSONObject().put("kind", "youtube#video").put("videoId", videoId))
                .put("position", newPosition))
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/playlistItems")
            .addQueryParameter("part", "snippet")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .put(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = readErrorBody(response)
                val message = when {
                    errorBody.contains("manualSortRequired") -> "Change this playlist's ordering to Manual on YouTube before moving videos."
                    errorBody.contains("playlistItemNotFound") || response.code == 404 -> "This playlist item is no longer available. Reload the playlist."
                    errorBody.contains("playlistOperationUnsupported") -> "YouTube does not allow reordering items in this playlist."
                    response.code == 401 -> "YouTube authorization expired. Try moving the item again."
                    response.code == 403 -> "YouTube denied access to reorder this playlist item."
                    else -> "YouTube could not reorder this playlist item (HTTP ${response.code}). Try again later."
                }
                throw IOException(message)
            }
        }
    }

    suspend fun setSubscription(accessToken: String, channelId: String, subscribe: Boolean) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(CHANNEL_ID.matches(channelId)) { "This channel does not have a valid YouTube channel ID." }
        if (subscribe) subscribe(accessToken, channelId) else unsubscribe(accessToken, channelId)
    }

    /** Applies/toggles the current user's personal video rating through the official YouTube Data API. */
    suspend fun rateVideo(accessToken: String, videoId: String, requested: String) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(VIDEO_ID.matches(videoId)) { "This video has an invalid YouTube ID." }
        require(requested == "LIKE" || requested == "DISLIKE") { "Choose Like or Dislike." }
        val current = currentRating(accessToken, videoId)
        val rating = if (current.equals(requested, ignoreCase = true)) "none" else requested.lowercase()
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/videos/rate")
            .addQueryParameter("id", videoId)
            .addQueryParameter("rating", rating)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code != 204 && !response.isSuccessful) {
                throw IOException(subscriptionMutationError(response.code, readErrorBody(response)))
            }
        }
    }

    /** Publishes a top-level video comment after the UI explicitly asks the user to authorize and send it. */
    suspend fun postVideoComment(accessToken: String, videoId: String, channelId: String, text: String) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(VIDEO_ID.matches(videoId)) { "This video has an invalid YouTube ID." }
        require(CHANNEL_ID.matches(channelId)) { "This video does not have a valid YouTube channel ID." }
        val commentText = text.trim()
        require(commentText.isNotEmpty()) { "A comment cannot be empty." }
        require(commentText.codePointCount(0, commentText.length) <= MAX_COMMENT_CODE_POINTS) {
            "This comment is too long. Shorten it and try again."
        }
        val body = JSONObject()
            .put("snippet", JSONObject()
                .put("channelId", channelId)
                .put("videoId", videoId)
                .put("topLevelComment", JSONObject()
                    .put("snippet", JSONObject().put("textOriginal", commentText))))
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/commentThreads")
            .addQueryParameter("part", "snippet")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = readErrorBody(response)
                val reason = Regex(""""reason"\s*:\s*"([A-Za-z]+)"""")
                    .find(errorBody)?.groupValues?.getOrNull(1).orEmpty()
                throw IOException(commentMutationError(response.code, reason))
            }
        }
    }

    /** Publishes a reply to a top-level comment; parentId is the comment thread ID. */
    suspend fun postCommentReply(accessToken: String, parentId: String, text: String) = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.length <= MAX_ACCESS_TOKEN_LENGTH) {
            "Google authorization is missing. Try again."
        }
        require(COMMENT_THREAD_ID.matches(parentId)) { "This comment has an invalid thread ID." }
        val replyText = text.trim()
        require(replyText.isNotEmpty()) { "A reply cannot be empty." }
        require(replyText.codePointCount(0, replyText.length) <= MAX_COMMENT_CODE_POINTS) {
            "This reply is too long. Shorten it and try again."
        }
        val body = JSONObject()
            .put("snippet", JSONObject()
                .put("parentId", parentId)
                .put("textOriginal", replyText))
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val url = apiUrlBuilder()
            .addPathSegments("youtube/v3/comments")
            .addQueryParameter("part", "snippet")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = readErrorBody(response)
                val reason = Regex(""""reason"\s*:\s*"([A-Za-z]+)"""")
                    .find(errorBody)?.groupValues?.getOrNull(1).orEmpty()
                throw IOException(commentMutationError(response.code, reason))
            }
        }
    }

    private fun currentRating(accessToken: String, videoId: String): String =
        apiUrlBuilder()
            .addPathSegments("youtube/v3/videos/getRating")
            .addQueryParameter("id", videoId)
            .build()
            .let { url ->
                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $accessToken")
                    .header("Accept", "application/json")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException(subscriptionMutationError(response.code, readErrorBody(response)))
                    val body = response.body ?: throw IOException("YouTube returned an empty rating response.")
                    if (body.contentLength() > MAX_PAGE_BYTES) throw IOException("YouTube returned an oversized rating response.")
                    val items = parseJsonObject(readBounded(body.byteStream(), MAX_PAGE_BYTES), "YouTube returned an invalid rating response.").optJSONArray("items")
                        ?: throw IOException("YouTube returned an invalid rating response.")
                    (0 until items.length()).asSequence()
                        .mapNotNull(items::optJSONObject)
                        .firstOrNull { it.optString("videoId") == videoId }
                        ?.optString("rating")
                        ?.takeIf { it in setOf("like", "dislike", "none") }
                        ?: "none"
                }
            }

    private fun subscribe(accessToken: String, channelId: String) {
        val body = JSONObject()
            .put("snippet", JSONObject().put("resourceId", JSONObject()
                .put("kind", "youtube#channel")
                .put("channelId", channelId)))
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(subscriptionCollectionUrl("snippet"))
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = readErrorBody(response)
                if (response.code == 400 && errorBody.contains("subscriptionDuplicate", ignoreCase = true)) return
                throw IOException(subscriptionMutationError(response.code, errorBody))
            }
        }
    }

    private fun unsubscribe(accessToken: String, channelId: String) {
        val lookupUrl = apiUrlBuilder()
            .addPathSegments("youtube/v3/subscriptions")
            .addQueryParameter("part", "id,snippet")
            .addQueryParameter("mine", "true")
            .addQueryParameter("forChannelId", channelId)
            .addQueryParameter("maxResults", "50")
            .build()
        val lookupRequest = Request.Builder()
            .url(lookupUrl)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .get()
            .build()
        val subscriptionId = client.newCall(lookupRequest).execute().use { response ->
            if (!response.isSuccessful) throw IOException(subscriptionMutationError(response.code, readErrorBody(response)))
            val body = response.body ?: throw IOException("YouTube returned an empty subscription lookup.")
            if (body.contentLength() > MAX_PAGE_BYTES) throw IOException("YouTube returned an oversized subscription lookup.")
            val items = parseJsonObject(readBounded(body.byteStream(), MAX_PAGE_BYTES), "YouTube returned an invalid subscription lookup.").optJSONArray("items")
                ?: throw IOException("YouTube returned an invalid subscription lookup.")
            (0 until items.length()).asSequence()
                .mapNotNull { index -> items.optJSONObject(index) }
                .firstOrNull { item ->
                    item.optJSONObject("snippet")?.optJSONObject("resourceId")?.optString("channelId") == channelId
                }
                ?.optString("id")
                .orEmpty()
        }
        if (subscriptionId.isBlank()) return
        val deleteUrl = apiUrlBuilder()
            .addPathSegments("youtube/v3/subscriptions")
            .addQueryParameter("id", subscriptionId)
            .build()
        val deleteRequest = Request.Builder()
            .url(deleteUrl)
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()
        client.newCall(deleteRequest).execute().use { response ->
            if (!response.isSuccessful) throw IOException(subscriptionMutationError(response.code, readErrorBody(response)))
        }
    }

    private fun subscriptionCollectionUrl(part: String): HttpUrl = apiUrlBuilder()
        .addPathSegments("youtube/v3/subscriptions")
        .addQueryParameter("part", part)
        .build()

    suspend fun revokeAccess(accessToken: String): Boolean = withContext(Dispatchers.IO) {
        if (accessToken.isBlank() || accessToken.length > MAX_ACCESS_TOKEN_LENGTH) return@withContext false
        val url = oauthBaseUrl.newBuilder().addPathSegments("revoke").build()
        val request = Request.Builder()
            .url(url)
            .post(FormBody.Builder().add("token", accessToken).build())
            .build()
        client.newCall(request).execute().use { it.isSuccessful }
    }

    private fun parseJsonObject(raw: String, message: String): JSONObject = try {
        JSONObject(raw)
    } catch (error: JSONException) {
        throw IOException(message, error)
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): String {
        input.use { stream ->
            val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw IOException("YouTube returned an oversized subscriptions page.")
                output.write(buffer, 0, read)
            }
            return output.toString(Charsets.UTF_8.name())
        }
    }

    private fun apiError(statusCode: Int): String = when (statusCode) {
        401 -> "YouTube authorization expired. Sync again to renew access."
        403 -> "YouTube denied access. Check API availability and the youtube.readonly permission."
        404 -> "The YouTube subscriptions endpoint is unavailable."
        else -> "YouTube could not load subscriptions (HTTP $statusCode). Try again later."
    }

    private fun subscriptionMutationError(statusCode: Int, body: String): String {
        if (statusCode == 400 && body.contains("subscriptionDuplicate", ignoreCase = true)) {
            return "This channel is already subscribed to. Sync your YouTube subscriptions and try again."
        }
        return when (statusCode) {
            401 -> "YouTube authorization expired. Try subscribing again."
            403 -> "YouTube denied this subscription change. Check account permission and YouTube API access."
            404 -> "This YouTube subscription could not be found. Sync and try again."
            else -> "YouTube could not change the subscription (HTTP $statusCode). Try again later."
        }
    }

    private fun playlistMutationError(statusCode: Int, body: String, action: String): String = when {
        body.contains("videoAlreadyInPlaylist") -> "This video is already in that YouTube playlist."
        body.contains("playlistItemLimitExceeded") -> "This YouTube playlist has reached its item limit."
        body.contains("playlistNotFound") || statusCode == 404 -> "This YouTube playlist is no longer available. Reload the playlist list."
        statusCode == 401 -> "YouTube authorization expired. Try to $action again."
        statusCode == 403 -> "YouTube denied access to change this playlist. Check account permission and YouTube API access."
        else -> "YouTube could not $action (HTTP $statusCode). Try again later."
    }

    private fun commentMutationError(statusCode: Int, reason: String): String = when {
        reason == "commentTextTooLong" -> "This comment is too long. Shorten it and try again."
        reason == "commentTextRequired" -> "A comment cannot be empty."
        reason == "ineligibleAccount" -> "This Google account is not linked to a YouTube channel that can comment."
        reason == "commentsDisabled" -> "Comments are disabled for this video."
        statusCode == 401 -> "YouTube authorization expired. Try sending the comment again."
        statusCode == 403 -> "YouTube denied this comment. Check account eligibility and YouTube API access."
        statusCode == 404 -> "This video could not be found. Refresh it and try again."
        else -> "YouTube could not post the comment (HTTP $statusCode). Try again later."
    }

    private fun readErrorBody(response: okhttp3.Response): String = response.body?.let { body ->
        runCatching { readBounded(body.byteStream(), MAX_ERROR_BYTES) }.getOrDefault("")
    }.orEmpty()

    companion object {
        private val DEFAULT_API_BASE_URL = "https://www.googleapis.com".toHttpUrl()
        private val DEFAULT_OPENID_BASE_URL = "https://openidconnect.googleapis.com".toHttpUrl()
        private val DEFAULT_OAUTH_BASE_URL = "https://oauth2.googleapis.com".toHttpUrl()
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .build()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val PAGE_SIZE = 50
        private const val MAX_PAGES = 100
        private const val MAX_SUBSCRIPTIONS = 5000
        private const val MAX_PAGE_BYTES = 2 * 1024 * 1024
        private const val MAX_PROFILE_BYTES = 64 * 1024
        private const val MAX_ERROR_BYTES = 8 * 1024
        private const val MAX_EMAIL_LENGTH = 320
        private const val MAX_NAME_LENGTH = 160
        private const val MAX_TITLE_LENGTH = 250
        private const val MAX_PLAYLIST_TITLE_CODE_POINTS = 150
        private const val MAX_PLAYLIST_DESCRIPTION_LENGTH = 5000
        private const val MAX_LANGUAGE_CODE_LENGTH = 32
        private const val MAX_PODCAST_STATUS_LENGTH = 32
        private val ALLOWED_PLAYLIST_PRIVACY_STATUSES = setOf("private", "unlisted", "public")
        private const val MAX_ACCESS_TOKEN_LENGTH = 8192
        private const val MAX_PAGE_TOKEN_LENGTH = 2048
        private const val MAX_COMMENT_CODE_POINTS = 10000
        private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
        private val PLAYLIST_ID = Regex("^[A-Za-z0-9_-]{1,256}$")
        private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
        private val ISO_DURATION = Regex("^PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?$")
        private val COMMENT_THREAD_ID = Regex("^[A-Za-z0-9_-]{1,256}$")
        private val PLAYLIST_ITEM_ID = Regex("^[A-Za-z0-9_-]{1,128}$")
        private const val MAX_PLAYLIST_PAGES = 100
        private const val MAX_PLAYLISTS = PAGE_SIZE * MAX_PLAYLIST_PAGES
        private const val MAX_PLAYLIST_VIDEOS = PAGE_SIZE * MAX_PLAYLIST_PAGES
    }
}
