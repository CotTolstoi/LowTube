package com.lowtube.android.ui.main

import com.lowtube.android.model.VideoItem
import java.util.Locale

/** Ranks topic results with local viewing interests and mixes in recent uploads from followed channels. */
internal object ForYouMixer {
    fun blend(
        exploreItems: List<VideoItem>,
        followedChannelItems: List<VideoItem>,
        limit: Int = MAX_ITEMS,
        recentWatchHistory: List<VideoItem> = emptyList(),
        explorePerFollowed: Int = 1,
    ): List<VideoItem> {
        if (limit <= 0) return emptyList()
        val exploreCadence = explorePerFollowed.coerceIn(1, MAX_EXPLORE_CADENCE)
        val recentHistory = recentWatchHistory.take(MAX_HISTORY_ITEMS)
        val channelAffinity = HashMap<String, Double>()
        val termAffinity = HashMap<String, Double>()
        recentHistory.forEachIndexed { index, video ->
            val weight = (recentHistory.size - index).toDouble() / recentHistory.size.coerceAtLeast(1)
            if (video.channelId.isNotBlank()) channelAffinity[video.channelId] = (channelAffinity[video.channelId] ?: 0.0) + weight
            tokenize("${video.title} ${video.channel}").forEach { term ->
                termAffinity[term] = (termAffinity[term] ?: 0.0) + weight
            }
        }
        val uniqueExplore = exploreItems.distinctBy { it.id }
        val explore = if (recentHistory.isEmpty()) uniqueExplore else {
            val watchedIds = recentHistory.mapTo(HashSet()) { it.id }
            uniqueExplore.mapIndexed { index, video ->
                val channelScore = channelAffinity[video.channelId] ?: 0.0
                val topicScore = tokenize("${video.title} ${video.channel}").sumOf { termAffinity[it] ?: 0.0 }
                val affinity = channelScore * CHANNEL_WEIGHT + topicScore * TERM_WEIGHT -
                    if (video.id in watchedIds) WATCHED_PENALTY else 0.0
                ScoredVideo(index, video, affinity)
            }.sortedWith(compareByDescending<ScoredVideo> { it.affinity }.thenBy { it.index }).map { it.video }
        }
        val followed = followedChannelItems
            .distinctBy { it.id }
            .sortedWith(compareByDescending<VideoItem> { it.publishedAtMs }.thenBy { it.id })
        val result = ArrayList<VideoItem>(minOf(limit, explore.size + followed.size))
        val seen = HashSet<String>()
        var exploreIndex = 0
        var followedIndex = 0

        fun appendNext(items: List<VideoItem>, startIndex: Int): Int {
            var index = startIndex
            while (index < items.size && result.size < limit) {
                val video = items[index++]
                if (seen.add(video.id)) {
                    result.add(video)
                    break
                }
            }
            return index
        }

        while (result.size < limit && (exploreIndex < explore.size || followedIndex < followed.size)) {
            repeat(exploreCadence) {
                if (result.size < limit && exploreIndex < explore.size) {
                    exploreIndex = appendNext(explore, exploreIndex)
                }
            }
            if (result.size < limit && followedIndex < followed.size) {
                followedIndex = appendNext(followed, followedIndex)
            }
        }
        return result
    }

    private fun tokenize(text: String): Set<String> = TOKEN_PATTERN.findAll(text.lowercase(Locale.ROOT))
        .map { it.value }
        .filter { it.any(Char::isLetter) && it !in STOP_WORDS }
        .toSet()

    private data class ScoredVideo(val index: Int, val video: VideoItem, val affinity: Double)

    private val TOKEN_PATTERN = Regex("[\\p{L}\\p{N}]{3,}")
    private val STOP_WORDS = setOf(
        "the", "and", "with", "from", "this", "that", "you", "your", "are", "for", "into", "how", "what", "why",
        "was", "were", "will", "can", "has", "have", "had", "not", "but", "about", "new", "best", "top",
        "для", "це", "що", "як", "та", "але", "про", "від", "від", "який", "яка", "яке", "які", "його", "її",
        "это", "как", "что", "для", "или", "при", "над", "под", "его", "она", "они", "это", "все",
    )
    const val MAX_HISTORY_ITEMS = 100
    private const val MAX_EXPLORE_CADENCE = 10
    private const val CHANNEL_WEIGHT = 2.0
    private const val TERM_WEIGHT = 0.35
    private const val WATCHED_PENALTY = 1.5
    private const val MAX_ITEMS = 5_000
}
