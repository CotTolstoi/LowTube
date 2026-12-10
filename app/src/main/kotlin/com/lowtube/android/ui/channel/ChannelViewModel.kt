package com.lowtube.android.ui.channel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.model.ChannelAboutInfo
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelHomeSection
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.canonicalChannelBaseUrl
import com.lowtube.android.model.parseChannelTabFromUrl
import com.lowtube.android.ui.main.FeedPagePolicy
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ChannelTabContentState(
    val items: List<VideoItem> = emptyList(),
    val homeSections: List<ChannelHomeSection> = emptyList(),
    val about: ChannelAboutInfo? = null,
    val continuation: String? = null,
    val displayLimit: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val continuationPagesLoaded: Int = 0,
    val requestedContinuationFingerprints: Set<Long> = emptySet(),
    val paginationStopped: Boolean = false,
)

data class ChannelUiState(
    val channelUrl: String = "",
    val canonicalBaseUrl: String = "",
    val channelId: String = "",
    val header: ChannelHeader? = null,
    val activeTab: ChannelTabKind = ChannelTabKind.HOME,
    val tabEndpoints: Map<ChannelTabKind, ChannelTabEndpoint> = emptyMap(),
    val tabStates: Map<ChannelTabKind, ChannelTabContentState> = emptyMap(),
) {
    val currentTabState: ChannelTabContentState
        get() = tabStates[activeTab] ?: ChannelTabContentState()
}

class ChannelViewModel(
    private val repository: InnerTubeSearchRepository = InnerTubeSearchRepository(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(ChannelUiState())
    val state: StateFlow<ChannelUiState> = mutableState.asStateFlow()
    private var activeJob: Job? = null
    private var generation = 0
    private val inFlightGenerations = mutableMapOf<ChannelTabKind, Int>()
    private var cancelActiveCleanup: (() -> Unit)? = null

    fun loadChannel(
        url: String,
        language: String = "en",
        pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
        requestFailedMessage: String = DEFAULT_REQUEST_FAILED_MESSAGE,
    ) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val trimmed = url.trim()
        val canonical = canonicalChannelBaseUrl(trimmed)
        val initialTab = parseChannelTabFromUrl(trimmed)
        if (canonical == null) {
            generation++
            inFlightGenerations.clear()
            cancelActiveCleanup = null
            activeJob?.cancel()
            mutableState.value = ChannelUiState(
                channelUrl = trimmed,
                activeTab = initialTab,
                tabStates = mapOf(
                    initialTab to ChannelTabContentState(
                        displayLimit = pageSize,
                        error = requestFailedMessage,
                    ),
                ),
            )
            return
        }

        val current = mutableState.value
        val targetTab: ChannelTabKind
        if (current.canonicalBaseUrl == canonical) {
            if (current.channelUrl == trimmed) {
                targetTab = current.activeTab
                val currentTab = current.tabStates[targetTab]
                if (currentTab != null && (currentTab.loaded || currentTab.loading)) return
            } else {
                mutableState.value = current.copy(channelUrl = trimmed)
                if (current.activeTab != initialTab) {
                    selectTab(initialTab, language, pageSize, requestFailedMessage)
                    return
                }
                targetTab = initialTab
                val currentTab = current.tabStates[targetTab]
                if (currentTab != null && (currentTab.loaded || currentTab.loading)) return
            }
        } else {
            generation++
            inFlightGenerations.clear()
            cancelActiveCleanup = null
            activeJob?.cancel()
            targetTab = initialTab
            mutableState.value = ChannelUiState(
                channelUrl = trimmed,
                canonicalBaseUrl = canonical,
                activeTab = initialTab,
            )
        }
        fetchTab(
            tab = targetTab,
            canonical = canonical,
            language = language,
            pageSize = pageSize,
            requestFailedMessage = requestFailedMessage,
        )
    }

    fun selectTab(
        tab: ChannelTabKind,
        language: String = "en",
        pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
        requestFailedMessage: String = DEFAULT_REQUEST_FAILED_MESSAGE,
    ) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val current = mutableState.value
        if (current.canonicalBaseUrl.isBlank()) return
        if (current.activeTab != tab) {
            mutableState.value = current.copy(activeTab = tab)
        }
        val existing = mutableState.value.tabStates[tab]
        if (existing != null && (existing.loaded || existing.loading)) return
        fetchTab(
            tab = tab,
            canonical = current.canonicalBaseUrl,
            language = language,
            pageSize = pageSize,
            requestFailedMessage = requestFailedMessage,
        )
    }

    fun retryTab(
        language: String = "en",
        pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
        requestFailedMessage: String = DEFAULT_REQUEST_FAILED_MESSAGE,
    ) {
        val current = mutableState.value
        val canonical = current.canonicalBaseUrl
        if (canonical.isBlank()) {
            loadChannel(current.channelUrl, language, pageSize, requestFailedMessage)
            return
        }
        fetchTab(
            tab = current.activeTab,
            canonical = canonical,
            language = language,
            pageSize = pageSize,
            requestFailedMessage = requestFailedMessage,
        )
    }

    fun setPageSize(pageSize: Int) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val current = mutableState.value
        val updatedTabs = current.tabStates.mapValues { (_, tabState) ->
            if (tabState.displayLimit == pageSize) tabState else tabState.copy(displayLimit = pageSize)
        }
        if (updatedTabs != current.tabStates) {
            mutableState.value = current.copy(tabStates = updatedTabs)
        }
    }

    fun loadMore(
        language: String = "en",
        pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
        requestFailedMessage: String = DEFAULT_REQUEST_FAILED_MESSAGE,
        paginationStoppedMessage: String = DEFAULT_PAGINATION_STOPPED_MESSAGE,
    ) {
        require(pageSize in FeedPagePolicy.MIN_PAGE_SIZE..FeedPagePolicy.MAX_PAGE_SIZE)
        val current = mutableState.value
        val tab = current.activeTab
        val tabState = current.tabStates[tab] ?: return
        if (tabState.loading || tabState.loadingMore) return
        if (FeedPagePolicy.hasBufferedResults(tabState.items.size, tabState.displayLimit)) {
            val updated = tabState.copy(
                displayLimit = FeedPagePolicy.nextDisplayLimit(tabState.displayLimit, pageSize, tabState.items.size),
                error = null,
            )
            mutableState.value = current.copy(tabStates = current.tabStates + (tab to updated))
            return
        }
        val token = tabState.continuation ?: return
        if (tabState.continuationPagesLoaded >= MAX_CONTINUATION_PAGES) {
            val stopped = tabState.copy(continuation = null, error = paginationStoppedMessage, paginationStopped = true)
            mutableState.value = current.copy(tabStates = current.tabStates + (tab to stopped))
            return
        }
        val tokenFingerprint = continuationFingerprint(token)
        if (tokenFingerprint in tabState.requestedContinuationFingerprints) {
            val stopped = tabState.copy(continuation = null, error = paginationStoppedMessage, paginationStopped = true)
            mutableState.value = current.copy(tabStates = current.tabStates + (tab to stopped))
            return
        }
        val canonical = current.canonicalBaseUrl.ifBlank { return }
        activeJob?.cancel()
        cancelActiveCleanup?.invoke()
        cancelActiveCleanup = null
        val requestGeneration = ++generation
        inFlightGenerations[tab] = requestGeneration
        val currentAfterCleanup = mutableState.value
        val currentTabAfterCleanup = currentAfterCleanup.tabStates[tab] ?: tabState
        val priorError = currentTabAfterCleanup.error
        val restoreLoadMore = {
            if (inFlightGenerations[tab] == requestGeneration) {
                inFlightGenerations.remove(tab)
                val latest = mutableState.value
                if (latest.canonicalBaseUrl == canonical) {
                    val latestTab = latest.tabStates[tab]
                    if (latestTab != null && latestTab.loadingMore) {
                        mutableState.value = latest.copy(
                            tabStates = latest.tabStates + (
                                tab to latestTab.copy(
                                    loadingMore = false,
                                    error = priorError,
                                )
                            ),
                        )
                    }
                }
            }
        }
        cancelActiveCleanup = restoreLoadMore
        val loadingState = currentTabAfterCleanup.copy(loadingMore = true, error = null)
        mutableState.value = currentAfterCleanup.copy(tabStates = currentAfterCleanup.tabStates + (tab to loadingState))
        activeJob = viewModelScope.launch {
            try {
                val page = repository.loadChannelTab(
                    input = canonical,
                    tab = tab,
                    continuation = token,
                    language = language,
                )
                if (requestGeneration != generation) return@launch
                inFlightGenerations.remove(tab)
                cancelActiveCleanup = null
                val latest = mutableState.value
                if (latest.canonicalBaseUrl != canonical) return@launch
                val latestTab = latest.tabStates[tab] ?: loadingState
                val merged = (latestTab.items + page.items).distinctBy { it.kind + ":" + it.id }.take(5_000)
                val requestedTokens = latestTab.requestedContinuationFingerprints + tokenFingerprint
                val loadedPages = latestTab.continuationPagesLoaded + 1
                val nextToken = page.continuation?.takeUnless {
                    merged.size == 5_000 || it == token || continuationFingerprint(it) in requestedTokens ||
                        loadedPages >= MAX_CONTINUATION_PAGES
                }
                val paginationStopped = page.continuation != null && nextToken == null && merged.size < 5_000
                val updatedTab = latestTab.copy(
                    items = merged,
                    continuation = nextToken,
                    loadingMore = false,
                    error = if (paginationStopped) paginationStoppedMessage else null,
                    continuationPagesLoaded = loadedPages,
                    requestedContinuationFingerprints = requestedTokens,
                    paginationStopped = paginationStopped,
                )
                mutableState.value = latest.copy(
                    channelId = latest.channelId.ifBlank { page.channelId },
                    header = latest.header ?: page.header,
                    tabStates = latest.tabStates + (tab to updatedTab),
                )
            } catch (error: Exception) {
                if (error is CancellationException) {
                    restoreLoadMore()
                    throw error
                }
                if (requestGeneration != generation) return@launch
                inFlightGenerations.remove(tab)
                cancelActiveCleanup = null
                val latest = mutableState.value
                if (latest.canonicalBaseUrl != canonical) return@launch
                val latestTab = latest.tabStates[tab] ?: return@launch
                mutableState.value = latest.copy(
                    tabStates = latest.tabStates + (
                        tab to latestTab.copy(
                            loadingMore = false,
                            error = safeMessage(error, requestFailedMessage),
                        )
                    ),
                )
            }
        }
    }

    private fun fetchTab(
        tab: ChannelTabKind,
        canonical: String,
        language: String,
        pageSize: Int,
        requestFailedMessage: String,
    ) {
        activeJob?.cancel()
        cancelActiveCleanup?.invoke()
        cancelActiveCleanup = null
        val requestGeneration = ++generation
        inFlightGenerations[tab] = requestGeneration
        val current = mutableState.value
        val existingTab = current.tabStates[tab] ?: ChannelTabContentState(displayLimit = pageSize)
        val endpoint = current.tabEndpoints[tab]
        val restoreFetch = {
            if (inFlightGenerations[tab] == requestGeneration) {
                inFlightGenerations.remove(tab)
                val latest = mutableState.value
                if (latest.canonicalBaseUrl == canonical) {
                    val latestTab = latest.tabStates[tab]
                    if (latestTab != null && latestTab.loading) {
                        mutableState.value = latest.copy(
                            tabStates = latest.tabStates + (
                                tab to latestTab.copy(
                                    loading = false,
                                    loadingMore = false,
                                    error = existingTab.error,
                                )
                            ),
                        )
                    }
                }
            }
        }
        cancelActiveCleanup = restoreFetch
        val loadingState = existingTab.copy(loading = true, loadingMore = false, error = null, displayLimit = pageSize)
        mutableState.value = current.copy(tabStates = current.tabStates + (tab to loadingState))

        activeJob = viewModelScope.launch {
            try {
                val page = repository.loadChannelTab(
                    input = canonical,
                    tab = tab,
                    tabEndpoint = endpoint,
                    language = language,
                )
                if (requestGeneration != generation) return@launch
                inFlightGenerations.remove(tab)
                cancelActiveCleanup = null
                val latest = mutableState.value
                if (latest.canonicalBaseUrl != canonical) return@launch
                val mergedEndpoints = latest.tabEndpoints + page.tabs.associateBy { it.kind }
                val updatedTab = ChannelTabContentState(
                    items = page.items,
                    homeSections = page.homeSections,
                    about = page.about,
                    continuation = page.continuation,
                    displayLimit = pageSize,
                    loading = false,
                    loadingMore = false,
                    loaded = true,
                    error = null,
                )
                mutableState.value = latest.copy(
                    channelId = page.channelId.ifBlank { latest.channelId },
                    header = mergeHeader(latest.header, page.header),
                    tabEndpoints = mergedEndpoints,
                    tabStates = latest.tabStates + (tab to updatedTab),
                )
            } catch (error: Exception) {
                if (error is CancellationException) {
                    restoreFetch()
                    throw error
                }
                if (requestGeneration != generation) return@launch
                inFlightGenerations.remove(tab)
                cancelActiveCleanup = null
                val latest = mutableState.value
                if (latest.canonicalBaseUrl != canonical) return@launch
                val failedTab = (latest.tabStates[tab] ?: ChannelTabContentState(displayLimit = pageSize)).copy(
                    loading = false,
                    loadingMore = false,
                    error = safeMessage(error, requestFailedMessage),
                )
                mutableState.value = latest.copy(tabStates = latest.tabStates + (tab to failedTab))
            }
        }
    }

    private fun mergeHeader(existing: ChannelHeader?, incoming: ChannelHeader?): ChannelHeader? {
        if (incoming == null) return existing
        if (existing == null) return incoming
        return ChannelHeader(
            channelId = incoming.channelId.ifBlank { existing.channelId },
            title = incoming.title.ifBlank { existing.title },
            avatarUrl = incoming.avatarUrl.ifBlank { existing.avatarUrl },
            bannerUrl = incoming.bannerUrl.ifBlank { existing.bannerUrl },
            subscriberCountText = incoming.subscriberCountText.ifBlank { existing.subscriberCountText },
            description = incoming.description.ifBlank { existing.description },
        )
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

    companion object {
        private const val DEFAULT_REQUEST_FAILED_MESSAGE = "The request failed. Retry."
        private const val DEFAULT_PAGINATION_STOPPED_MESSAGE =
            "Further pages were stopped to avoid repeated or excessive requests. Refine or resubmit your search."
        private const val MAX_CONTINUATION_PAGES = 64
    }
}
