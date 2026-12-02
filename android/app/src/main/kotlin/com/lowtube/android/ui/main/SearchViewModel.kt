package com.lowtube.android.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.SearchPage
import java.security.MessageDigest
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val searchFilter: String = "all",
    val searchUploadDate: String = "any",
    val searchDuration: String = "any",
    val searchSortBy: String = "relevance",
    val requestLanguage: String = "en",
    val items: List<VideoItem> = emptyList(),
    val continuation: String? = null,
    val playlistTitle: String? = null,
    val channelHeader: com.lowtube.android.model.ChannelHeader? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val displayLimit: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
    val searched: Boolean = false,
    val isHome: Boolean = false,
    val homeTopic: String = "science and technology",
    val discoveryLanguage: String = "any",
    val homeCacheKey: String = "",
    val homeNotice: String? = null,
    val homeUsingPersonalizedSource: Boolean = false,
    val error: String? = null,
    val homeRefreshFailed: Boolean = false,
    val continuationPagesLoaded: Int = 0,
    val requestedContinuationFingerprints: Set<Long> = emptySet(),
    val paginationStopped: Boolean = false,
)

class SearchViewModel(
    private val repository: InnerTubeSearchRepository = InnerTubeSearchRepository(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = mutableState.asStateFlow()
    private val homePages = LinkedHashMap<String, SearchUiState>()
    private var savedSearch: SearchUiState? = null
    private var activeHomePageLoader: (suspend (String?) -> SearchPage)? = null
    private var searchJob: Job? = null
    private var generation = 0

    fun loadHome(
        language: String,
        topic: String = "science and technology",
        discoveryLanguage: String = "any",
        force: Boolean = false,
        requestFailedMessage: String = DEFAULT_REQUEST_FAILED_MESSAGE,
        pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
        cacheNamespace: String = "",
        homePageLoader: (suspend (String?) -> SearchPage)? = null,
        personalizedFallbackMessage: String = "Personalized recommendations are unavailable. Showing general picks.",
    ) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val cleanTopic = topic.trim().take(200).ifBlank { "science and technology" }
        val cleanDiscoveryLanguage = discoveryLanguage.takeIf { it in DISCOVERY_LANGUAGES } ?: "any"
        activeHomePageLoader = homePageLoader
        val namespace = cacheNamespace.trim().take(128)
        val cacheKey = "${namespace.takeIf(String::isNotBlank)?.let { "$it|"}.orEmpty()}$language|$cleanTopic|$cleanDiscoveryLanguage"
        val current = mutableState.value
        if (!current.isHome && current.searched) savedSearch = current
        if (!force && current.isHome && current.homeCacheKey == cacheKey && (current.loading || current.items.isNotEmpty())) return
        val cached = homePages[cacheKey]
        if (!force && cached != null) {
            generation++
            searchJob?.cancel()
            val restored = cached.copy(
                displayLimit = pageSize,
                loading = false,
                loadingMore = false,
                error = cached.error.takeIf { cached.paginationStopped },
            )
            mutableState.value = restored
            rememberHomePage(restored)
            return
        }
        val requestGeneration = ++generation
        searchJob?.cancel()
        val preserveHomeMeta = if (current.isHome && current.homeCacheKey == cacheKey) current else cached
        searchJob = viewModelScope.launch {
            mutableState.value = SearchUiState(
                requestLanguage = language,
                items = cached?.items.orEmpty(),
                continuation = cached?.continuation,
                loading = true,
                displayLimit = pageSize,
                isHome = true,
                homeTopic = cleanTopic,
                discoveryLanguage = cleanDiscoveryLanguage,
                homeCacheKey = cacheKey,
                homeNotice = preserveHomeMeta?.homeNotice,
                homeUsingPersonalizedSource = preserveHomeMeta?.homeUsingPersonalizedSource ?: false,
            )
            try {
                var notice: String? = null
                var page = try {
                    homePageLoader?.invoke(null)
                        ?: repository.recommendations(language, cleanTopic, cleanDiscoveryLanguage)
                } catch (failure: Exception) {
                    if (failure is kotlinx.coroutines.CancellationException || homePageLoader == null) throw failure
                    val generalPage = repository.recommendations(language, cleanTopic, cleanDiscoveryLanguage)
                    notice = personalizedFallbackMessage
                    generalPage
                }
                if (homePageLoader != null && page.items.isEmpty()) {
                    page = repository.recommendations(language, cleanTopic, cleanDiscoveryLanguage)
                    notice = personalizedFallbackMessage
                }
                if (requestGeneration == generation) {
                    val loaded = mutableState.value.copy(
                        items = page.items,
                        continuation = page.continuation,
                        homeNotice = notice,
                        homeUsingPersonalizedSource = homePageLoader != null && notice == null,
                        loading = false,
                        error = null,
                        homeRefreshFailed = false,
                    )
                    mutableState.value = loaded
                    rememberHomePage(loaded)
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (requestGeneration == generation) {
                    val failed = mutableState.value.copy(
                        loading = false,
                        error = safeMessage(error, requestFailedMessage),
                        homeRefreshFailed = true,
                    )
                    mutableState.value = failed
                }
            }
        }
    }

    fun showSearch(requestFailedMessage: String, pageSize: Int) {
        if (!mutableState.value.isHome) return
        val previous = savedSearch
        if (previous?.loading == true) {
            search(
                previous.query,
                previous.requestLanguage,
                requestFailedMessage = requestFailedMessage,
                pageSize = pageSize,
                searchFilter = previous.searchFilter,
                uploadDate = previous.searchUploadDate,
                duration = previous.searchDuration,
                sortBy = previous.searchSortBy,
            )
            return
        }
        generation++
        searchJob?.cancel()
        mutableState.value = previous?.copy(loadingMore = false) ?: SearchUiState(displayLimit = pageSize)
    }

    fun setPageSize(pageSize: Int) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val current = mutableState.value
        if (current.displayLimit == pageSize) return
        val updated = current.copy(displayLimit = pageSize)
        mutableState.value = updated
    }

    fun search(
        query: String,
        language: String,
        emptySearchMessage: String = DEFAULT_EMPTY_SEARCH_MESSAGE,
        requestFailedMessage: String = DEFAULT_REQUEST_FAILED_MESSAGE,
        pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
        searchFilter: String = "all",
        uploadDate: String = "any",
        duration: String = "any",
        sortBy: String = "relevance",
    ) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val normalized = query.trim()
        if (normalized.isEmpty()) {
            generation++
            searchJob?.cancel()
            mutableState.value = SearchUiState(error = emptySearchMessage, searched = true, displayLimit = pageSize)
            return
        }
        val requestGeneration = ++generation
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            mutableState.value = SearchUiState(
                query = normalized,
                searchFilter = searchFilter,
                searchUploadDate = uploadDate,
                searchDuration = duration,
                searchSortBy = sortBy,
                requestLanguage = language,
                loading = true,
                searched = true,
                displayLimit = pageSize,
            )
            try {
                val page = repository.search(
                    normalized,
                    language = language,
                    searchFilter = searchFilter,
                    uploadDate = uploadDate,
                    duration = duration,
                    sortBy = sortBy,
                )
                if (requestGeneration == generation) {
                    mutableState.value = mutableState.value.copy(
                        requestLanguage = language,
                        items = page.items,
                        continuation = page.continuation,
                        playlistTitle = page.playlistTitle,
                        channelHeader = page.channelHeader,
                        loading = false,
                    )
                }
            } catch (error: Exception) {
                if (requestGeneration == generation) {
                    mutableState.value = mutableState.value.copy(loading = false, error = safeMessage(error, requestFailedMessage))
                }
            }
        }
    }

    fun loadMore(
        requestFailedMessage: String = DEFAULT_REQUEST_FAILED_MESSAGE,
        pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
        availableItemCount: Int = -1,
        paginationStoppedMessage: String = DEFAULT_PAGINATION_STOPPED_MESSAGE,
        personalizedFallbackMessage: String = "Personalized recommendations are unavailable. Showing general picks.",
    ) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val current = mutableState.value
        if (current.loading || current.loadingMore) return
        val availableCount = availableItemCount.takeIf { it >= 0 } ?: current.items.size
        if (FeedPagePolicy.hasBufferedResults(availableCount, current.displayLimit)) {
            mutableState.value = current.copy(
                displayLimit = FeedPagePolicy.nextDisplayLimit(current.displayLimit, pageSize, availableCount),
                error = null,
            )
            return
        }
        val token = current.continuation ?: return
        if (current.continuationPagesLoaded >= MAX_CONTINUATION_PAGES) {
            mutableState.value = current.copy(continuation = null, error = paginationStoppedMessage, paginationStopped = true)
            return
        }
        val tokenFingerprint = continuationFingerprint(token)
        if (tokenFingerprint in current.requestedContinuationFingerprints) {
            mutableState.value = current.copy(continuation = null, error = paginationStoppedMessage, paginationStopped = true)
            return
        }
        val requestGeneration = generation
        mutableState.value = current.copy(loadingMore = true, error = null, homeRefreshFailed = false)
        searchJob = viewModelScope.launch {
            try {
                val page = if (current.isHome && current.homeUsingPersonalizedSource) {
                    activeHomePageLoader?.invoke(token)
                        ?: repository.recommendations(
                            current.requestLanguage,
                            current.homeTopic,
                            current.discoveryLanguage,
                            token,
                        )
                } else if (current.isHome) repository.recommendations(
                        current.requestLanguage,
                        current.homeTopic,
                        current.discoveryLanguage,
                        token,
                    )
                else repository.search(
                    current.query,
                    continuation = token,
                    language = current.requestLanguage,
                    searchFilter = current.searchFilter,
                    uploadDate = current.searchUploadDate,
                    duration = current.searchDuration,
                    sortBy = current.searchSortBy,
                )
                if (requestGeneration == generation) {
                    val merged = (current.items + page.items).distinctBy { it.kind + ":" + it.id }.take(5_000)
                    val requestedTokens = current.requestedContinuationFingerprints + tokenFingerprint
                    val loadedPages = current.continuationPagesLoaded + 1
                    val nextToken = page.continuation?.takeUnless {
                        merged.size == 5_000 || it == token || continuationFingerprint(it) in requestedTokens ||
                            loadedPages >= MAX_CONTINUATION_PAGES
                    }
                    val paginationStopped = page.continuation != null && nextToken == null && merged.size < 5_000
                    val updated = mutableState.value.copy(
                        items = merged,
                        continuation = nextToken,
                        playlistTitle = page.playlistTitle ?: current.playlistTitle,
                        channelHeader = page.channelHeader ?: current.channelHeader,
                        displayLimit = FeedPagePolicy.nextDisplayLimit(current.displayLimit, pageSize, merged.size),
                        loadingMore = false,
                        error = if (paginationStopped) paginationStoppedMessage else null,
                        continuationPagesLoaded = loadedPages,
                        requestedContinuationFingerprints = requestedTokens,
                        paginationStopped = paginationStopped,
                    )
                    mutableState.value = updated
                    if (updated.isHome) rememberHomePage(updated)
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (requestGeneration == generation) {
                    val personalizedLoader = activeHomePageLoader.takeIf { current.isHome && current.homeUsingPersonalizedSource }
                    if (current.isHome && personalizedLoader != null) {
                        try {
                            val fallback = repository.recommendations(
                                current.requestLanguage,
                                current.homeTopic,
                                current.discoveryLanguage,
                            )
                            if (requestGeneration == generation) {
                                val fallbackMerged = (current.items + fallback.items)
                                    .distinctBy { it.kind + ":" + it.id }
                                    .take(5_000)
                                val updated = mutableState.value.copy(
                                    // The fallback starts a different continuation stream. Keep the
                                    // already visible personalized cards, then append unique general
                                    // recommendations and continue only with the new stream's token.
                                    items = fallbackMerged,
                                    displayLimit = FeedPagePolicy.nextDisplayLimit(current.displayLimit, pageSize, fallbackMerged.size),
                                    continuation = fallback.continuation,
                                    loadingMore = false,
                                    error = null,
                                    homeNotice = personalizedFallbackMessage,
                                    homeUsingPersonalizedSource = false,
                                    continuationPagesLoaded = 0,
                                    requestedContinuationFingerprints = emptySet(),
                                    paginationStopped = false,
                                    homeRefreshFailed = false,
                                )
                                mutableState.value = updated
                                rememberHomePage(updated)
                            }
                        } catch (fallbackError: Exception) {
                            if (fallbackError is kotlinx.coroutines.CancellationException) throw fallbackError
                            if (requestGeneration == generation) {
                                mutableState.value = mutableState.value.copy(
                                    loadingMore = false,
                                    error = safeMessage(fallbackError, requestFailedMessage),
                                )
                            }
                        }
                    } else {
                        mutableState.value = mutableState.value.copy(loadingMore = false, error = safeMessage(error, requestFailedMessage))
                    }
                }
            }
        }
    }

    private fun safeMessage(error: Exception, fallback: String): String =
        error.message?.take(240)?.ifBlank { fallback } ?: fallback

    private fun continuationFingerprint(token: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        var fingerprint = 0L
        repeat(Long.SIZE_BYTES) { index ->
            fingerprint = (fingerprint shl 8) or (digest[index].toLong() and 0xFF)
        }
        return fingerprint
    }

    private fun rememberHomePage(page: SearchUiState) {
        if (page.homeCacheKey.isBlank()) return
        homePages[page.homeCacheKey] = page
        while (homePages.size > MAX_HOME_PAGES) homePages.remove(homePages.keys.first())
    }

    fun clearHomeCache(namespace: String? = null) {
        val current = mutableState.value
        if (namespace == null) {
            homePages.clear()
            if (current.isHome && current.homeCacheKey.isNotEmpty()) {
                mutableState.value = current.copy(homeCacheKey = "")
            }
            return
        }
        val cleanNamespace = namespace.trim().take(128)
        if (cleanNamespace.isEmpty()) {
            homePages.keys.removeAll { key -> key.count { it == '|' } == 2 }
            if (current.isHome && current.homeCacheKey.count { it == '|' } == 2) {
                mutableState.value = current.copy(homeCacheKey = "")
            }
        } else {
            val prefix = "$cleanNamespace|"
            homePages.keys.removeAll { it.startsWith(prefix) }
            if (current.isHome && current.homeCacheKey.startsWith(prefix)) {
                mutableState.value = current.copy(homeCacheKey = "")
            }
        }
    }

    companion object {
        private const val DEFAULT_EMPTY_SEARCH_MESSAGE = "Enter a video title or YouTube URL."
        private const val DEFAULT_REQUEST_FAILED_MESSAGE = "The request failed. Retry."
        private const val DEFAULT_PAGINATION_STOPPED_MESSAGE = "Further pages were stopped to avoid repeated or excessive requests. Refine or resubmit your search."
        private const val MAX_CONTINUATION_PAGES = 64
        private const val MAX_HOME_PAGES = 4
        private val DISCOVERY_LANGUAGES = setOf("any", "en", "uk", "ru", "pl", "de", "fr", "es", "it", "pt", "ja", "ko")
    }
}
