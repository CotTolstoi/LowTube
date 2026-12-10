package com.lowtube.android.ui.playback

import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem

internal data class ShortsContinuationResult(
    val items: List<VideoItem>,
    val continuation: String?,
    val pagesRead: Int,
)

/** Reads a bounded number of continuation pages until new Shorts are available. */
internal suspend fun loadShortsContinuation(
    currentItems: List<VideoItem>,
    initialContinuation: String?,
    maxPages: Int = MAX_SHORTS_EMPTY_PAGES_PER_GESTURE,
    maxItems: Int = MAX_SHORTS_SESSION_ITEMS,
    fetchPage: suspend (String) -> SearchPage,
): ShortsContinuationResult {
    require(maxPages in 1..MAX_SHORTS_EMPTY_PAGES_PER_GESTURE)
    require(maxItems in 1..MAX_SHORTS_SESSION_ITEMS)
    if (initialContinuation == null || currentItems.size >= maxItems) {
        return ShortsContinuationResult(emptyList(), initialContinuation, 0)
    }

    val knownIds = currentItems.mapTo(HashSet()) { it.id }
    var continuation = initialContinuation
    var newItems = emptyList<VideoItem>()
    var pagesRead = 0
    while (continuation != null && newItems.isEmpty() && pagesRead < maxPages) {
        val requestedContinuation = continuation
        val page = fetchPage(requestedContinuation)
        continuation = page.continuation
        newItems = page.items.asSequence()
            .filter { it.kind == "shorts" && knownIds.add(it.id) }
            .take(maxItems - currentItems.size)
            .toList()
        pagesRead++
        if (continuation == requestedContinuation) break
    }
    return ShortsContinuationResult(newItems, continuation, pagesRead)
}

internal const val MAX_SHORTS_EMPTY_PAGES_PER_GESTURE = 3
internal const val MAX_SHORTS_SESSION_ITEMS = 5_000

internal data class ShortsContinuationState(
    val items: List<VideoItem> = emptyList(),
    val currentIndex: Int = -1,
    val continuation: String? = null,
    val isLoadingMore: Boolean = false,
    val hasError: Boolean = false,
    val pendingAdvanceToFirstNew: Boolean = false,
    val generation: Int = 0,
) {
    val canNavigateBack: Boolean
        get() = currentIndex > 0

    val canNavigateForward: Boolean
        get() = currentIndex in 0 until items.lastIndex || continuation != null

    val hasMoreShorts: Boolean
        get() = continuation != null

    fun clear(): ShortsContinuationState = ShortsContinuationState(generation = generation + 1)

    fun startSession(
        targetVideo: VideoItem,
        results: List<VideoItem>,
        initialContinuation: String?,
    ): ShortsContinuationState {
        val seeded = ShortsPlaybackPolicy.ensureTargetShortInSession(targetVideo, results)
        return ShortsContinuationState(
            items = seeded,
            currentIndex = seeded.indexOfFirst { it.id == targetVideo.id },
            continuation = initialContinuation,
            isLoadingMore = false,
            hasError = false,
            pendingAdvanceToFirstNew = false,
            generation = generation + 1,
        )
    }

    fun selectIndex(index: Int): ShortsContinuationState {
        if (index !in items.indices) return this
        return copy(
            currentIndex = index,
            hasError = false,
            pendingAdvanceToFirstNew = false,
        )
    }

    fun requestContinuation(
        advanceToFirstNew: Boolean,
        maxItems: Int = MAX_SHORTS_SESSION_ITEMS,
    ): Pair<ShortsContinuationState, Boolean> {
        if (continuation == null || items.size >= maxItems) return this to false
        if (isLoadingMore) {
            val updated = if (advanceToFirstNew && !pendingAdvanceToFirstNew) {
                copy(pendingAdvanceToFirstNew = true)
            } else this
            return updated to false
        }
        return copy(
            isLoadingMore = true,
            hasError = false,
            pendingAdvanceToFirstNew = advanceToFirstNew,
        ) to true
    }

    fun onContinuationLoaded(
        requestGeneration: Int,
        result: ShortsContinuationResult,
    ): Pair<ShortsContinuationState, Int?> {
        if (requestGeneration != generation) return this to null
        val knownIds = items.mapTo(HashSet()) { it.id }
        val addedItems = result.items.filter { knownIds.add(it.id) }
        val firstNewIndex = if (addedItems.isNotEmpty() && pendingAdvanceToFirstNew) items.size else null
        val updatedItems = if (addedItems.isNotEmpty()) items + addedItems else items
        val pausedEmptyBatch = addedItems.isEmpty() && result.continuation != null
        return copy(
            items = updatedItems,
            currentIndex = firstNewIndex ?: currentIndex,
            continuation = result.continuation,
            isLoadingMore = false,
            hasError = pausedEmptyBatch,
            pendingAdvanceToFirstNew = false,
        ) to firstNewIndex
    }

    fun onContinuationFailed(requestGeneration: Int): Pair<ShortsContinuationState, Boolean> {
        if (requestGeneration != generation) return this to false
        val wasAdvancing = pendingAdvanceToFirstNew
        return copy(
            isLoadingMore = false,
            hasError = true,
            pendingAdvanceToFirstNew = false,
        ) to wasAdvancing
    }
}
