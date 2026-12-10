package com.lowtube.android.model

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ChannelTabKind(val pathSuffix: String) {
    HOME("featured"),
    VIDEOS("videos"),
    SHORTS("shorts"),
    LIVE("streams"),
    PLAYLISTS("playlists"),
    ABOUT("about"),
}

data class ChannelTabEndpoint(
    val kind: ChannelTabKind,
    val title: String = "",
    val browseId: String = "",
    val params: String = "",
    val url: String = "",
    val selected: Boolean = false,
)

data class ChannelHomeSection(
    val title: String,
    val subtitle: String = "",
    val items: List<VideoItem>,
    val targetTab: ChannelTabKind? = null,
)

data class ChannelExternalLink(
    val title: String,
    val url: String,
)

data class ChannelAboutInfo(
    val description: String = "",
    val subscriberCountText: String = "",
    val videoCountText: String = "",
    val viewCountText: String = "",
    val joinedDateText: String = "",
    val country: String = "",
    val canonicalChannelUrl: String = "",
    val links: List<ChannelExternalLink> = emptyList(),
)

data class ChannelBrowsePage(
    val channelId: String,
    val canonicalUrl: String,
    val header: ChannelHeader?,
    val activeTab: ChannelTabKind,
    val tabs: List<ChannelTabEndpoint>,
    val items: List<VideoItem>,
    val homeSections: List<ChannelHomeSection> = emptyList(),
    val about: ChannelAboutInfo? = null,
    val continuation: String? = null,
)

private val CHANNEL_ID_REGEX = Regex("UC[A-Za-z0-9_-]{22}")
private val LEGACY_SLUG_REGEX = Regex("[A-Za-z0-9._-]{1,100}")
private val HANDLE_REGEX = Regex("@[A-Za-z0-9._-]{3,30}")
private val CHANNEL_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")

internal fun canonicalChannelBaseUrl(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    if (CHANNEL_ID_REGEX.matches(trimmed)) return "https://www.youtube.com/channel/$trimmed"
    if (HANDLE_REGEX.matches(trimmed)) return "https://www.youtube.com/$trimmed"
    val httpUrl = trimmed.toHttpUrlOrNull() ?: return null
    val scheme = httpUrl.scheme.lowercase(Locale.ROOT)
    if (scheme != "https" && scheme != "http") return null
    val host = httpUrl.host.lowercase(Locale.ROOT)
    if (host !in CHANNEL_HOSTS) return null
    if (httpUrl.username.isNotEmpty() || httpUrl.password.isNotEmpty()) return null
    val expectedPort = if (scheme == "https") 443 else 80
    if (httpUrl.port != expectedPort) return null
    val segments = httpUrl.pathSegments.filter(String::isNotEmpty)
    val rootCount = when (segments.firstOrNull()) {
        "channel" -> if (segments.getOrNull(1)?.let(CHANNEL_ID_REGEX::matches) == true) 2 else return null
        "c", "user" -> if (segments.getOrNull(1)?.let(LEGACY_SLUG_REGEX::matches) == true) 2 else return null
        else -> if (segments.firstOrNull()?.let(HANDLE_REGEX::matches) == true) 1 else return null
    }
    val basePath = segments.take(rootCount).joinToString("/")
    return "https://www.youtube.com/$basePath"
}

internal fun parseChannelTabFromUrl(input: String): ChannelTabKind {
    val trimmed = input.trim()
    val httpUrl = trimmed.toHttpUrlOrNull() ?: return ChannelTabKind.HOME
    val segments = httpUrl.pathSegments.filter(String::isNotEmpty)
    val rootCount = when (segments.firstOrNull()) {
        "channel", "c", "user" -> 2
        else -> if (segments.firstOrNull()?.startsWith("@") == true) 1 else return ChannelTabKind.HOME
    }
    return when (segments.getOrNull(rootCount)?.lowercase(Locale.ROOT)) {
        "videos" -> ChannelTabKind.VIDEOS
        "shorts" -> ChannelTabKind.SHORTS
        "streams", "live" -> ChannelTabKind.LIVE
        "playlists" -> ChannelTabKind.PLAYLISTS
        "about" -> ChannelTabKind.ABOUT
        else -> ChannelTabKind.HOME
    }
}

internal fun channelTabUrl(input: String, tab: ChannelTabKind): String? {
    val base = canonicalChannelBaseUrl(input) ?: return null
    return if (tab == ChannelTabKind.HOME) base else "$base/${tab.pathSuffix}"
}
