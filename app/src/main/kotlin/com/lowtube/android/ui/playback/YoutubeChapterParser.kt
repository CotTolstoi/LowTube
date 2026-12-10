package com.lowtube.android.ui.playback

internal data class YoutubeChapter(
    val positionMs: Long,
    val title: String,
) {
    val timestamp: String
        get() {
            val totalSeconds = positionMs / 1_000
            val hours = totalSeconds / 3_600
            val minutes = (totalSeconds % 3_600) / 60
            val seconds = totalSeconds % 60
            return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
            else "%d:%02d".format(minutes, seconds)
        }
}

/** Parses YouTube's description-based chapter convention and rejects incomplete/non-chapter timestamps. */
internal object YoutubeChapterParser {
    private val linePattern = Regex("^\\s*\\[?(\\d{1,2}:)?(\\d{1,2}):(\\d{2})\\]?\\s+(?:[-–—|:]\\s*)?(.+?)\\s*$")

    fun parse(description: String): List<YoutubeChapter> {
        val candidates = description.lineSequence().mapNotNull { line ->
            val match = linePattern.matchEntire(line) ?: return@mapNotNull null
            val minutesOrHours = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
            val seconds = match.groupValues[3].toLongOrNull() ?: return@mapNotNull null
            if (seconds >= 60) return@mapNotNull null
            val hours = match.groupValues[1].removeSuffix(":").toLongOrNull() ?: 0L
            if (match.groupValues[1].isNotEmpty() && minutesOrHours >= 60) return@mapNotNull null
            val title = match.groupValues[4].trim()
            if (title.isBlank()) return@mapNotNull null
            val totalSeconds = hours * 3_600 + minutesOrHours * 60 + seconds
            YoutubeChapter(totalSeconds * 1_000, title)
        }.distinctBy(YoutubeChapter::positionMs)
            .sortedBy(YoutubeChapter::positionMs)
            .take(MAX_CHAPTER_COUNT)
            .toList()

        if (candidates.size < MIN_CHAPTERS || candidates.first().positionMs != 0L) return emptyList()
        if (candidates.zipWithNext().any { (current, next) -> next.positionMs - current.positionMs < MIN_CHAPTER_LENGTH_MS }) {
            return emptyList()
        }
        return candidates
    }

    private const val MIN_CHAPTERS = 3
    private const val MIN_CHAPTER_LENGTH_MS = 10_000L
    private const val MAX_CHAPTER_COUNT = 100
}
