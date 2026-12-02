package com.lowtube.android.ui.main

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import android.os.Build
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import java.text.NumberFormat
import com.lowtube.android.R
import com.lowtube.android.AppLocale
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.LocalPlaylist
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.DownloadFormatOption
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.LocalSearchHistoryRepository
import com.lowtube.android.data.YouTubeSearchSuggestions
import com.lowtube.android.ui.playback.MiniPlayerBar
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LowTubeSearchScreen(
    googleAccountName: String,
    googleAccountEmail: String,
    youtubeAccountPlaylists: List<YouTubePlaylist> = emptyList(),
    youtubeAccountPlaylistsBusy: Boolean = false,
    onLoadYouTubeAccountPlaylists: () -> Unit = {},
    onAddVideoToYouTubePlaylist: (VideoItem, String) -> Unit = { _, _ -> },
    youtubeLibraryAccountKey: String = googleAccountEmail,
    googleAccountAvatarUrl: String = "",
    googleAccountMessage: String,
    youtubeBrowserSessionConnected: Boolean = false,
    googleSignInConfigured: Boolean = false,
    googleSignInBusy: Boolean,
    youtubeSyncBusy: Boolean,
    youtubeSyncMessage: String,
    youtubeHistoryItems: List<VideoItem> = emptyList(),
    youtubeHistoryBusy: Boolean = false,
    youtubeHistoryMessage: String = "",
    youtubeHistoryHasMore: Boolean = false,
    onLoadYouTubeHistory: (Boolean) -> Unit = {},
    onRequestYouTubeHomePage: (String?, (Result<com.lowtube.android.model.SearchPage>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("Google account recommendations are unavailable.")))
    },
    onBrowserSessionExpired: (String) -> Unit = {},
    youtubeWatchLaterBusy: Boolean = false,
    onHomePersonalizedSourceChanged: (Boolean) -> Unit = {},
    onGoogleSignIn: () -> Unit,
    onImportYouTubeBrowserSession: () -> Unit = {},
    onGoogleSignOut: () -> Unit,
    onSyncYouTubeSubscriptions: () -> Unit,
    onOpenSettings: (String) -> Unit,
    onOpenLibrary: (String) -> Unit,
    selectedTab: String,
    onSelectedTabChanged: (String) -> Unit,
    onResetPlaylistReturn: () -> Unit = {},
    miniPlayerVideo: VideoItem? = null,
    onOpenMiniPlayer: () -> Unit = {},
    onDismissMiniPlayer: () -> Unit = {},
    externalMiniPlayerPadding: Dp = 0.dp,
    onBottomNavBarHeightChanged: (Dp) -> Unit = {},
    onOpenQueue: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenDecoderBenchmark: () -> Unit = {},
    onPlay: (VideoItem) -> Unit,
    onPlayShorts: (VideoItem, List<VideoItem>, String?, Boolean, String, String, String) -> Unit,
    onAddToQueue: (VideoItem) -> Unit,
    onResolveDownloadOptions: (VideoItem, Boolean, (Result<List<DownloadFormatOption>>) -> Unit) -> Unit,
    onDownload: (VideoItem, DownloadFormatOption) -> Unit,
    onSaveVideo: (VideoItem) -> Unit,
    onSaveToYouTubeWatchLater: (VideoItem) -> Unit = {},
    onSaveToPlaylist: (VideoItem, String) -> Unit,
    localPlaylists: List<LocalPlaylist>,
    channelBrowseRequest: String? = null,
    onChannelBrowseConsumed: () -> Unit = {},
    onToggleFollow: (VideoItem) -> Boolean,
    isFollowing: (String) -> Boolean,
    discoveryTopic: String,
    discoveryLanguage: String,
    feedRefreshPreset: Int = 1,
    pageSize: Int = 25,
    libraryRepository: LocalLibraryRepository,
    libraryRevision: Int,
    onAddChannel: (String) -> Unit,
    onBrowseChannel: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SearchViewModel = viewModel(),
    searchHistoryRepository: LocalSearchHistoryRepository? = null,
    onPlayNext: ((VideoItem) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val uiScope = rememberCoroutineScope()
    val searchHistory = remember(context, searchHistoryRepository) {
        searchHistoryRepository ?: LocalSearchHistoryRepository(context)
    }
    val lowtubePreferences = remember(context) {
        context.getSharedPreferences("lowtube_settings", android.content.Context.MODE_PRIVATE)
    }
    var previousLibraryAccountKey by remember { mutableStateOf(youtubeLibraryAccountKey) }
    var previousBrowserSessionConnected by remember { mutableStateOf(youtubeBrowserSessionConnected) }
    var query by rememberSaveable { mutableStateOf(state.query) }
    var searchFocused by remember { mutableStateOf(false) }
    var searchSubmitted by remember { mutableStateOf(false) }
    var recentSearches by remember(searchHistory) { mutableStateOf(searchHistory.recent()) }
    var remoteSearchSuggestions by remember { mutableStateOf(emptyList<String>()) }
    var searchKind by rememberSaveable { mutableStateOf("all") }
    var searchUploadDate by rememberSaveable { mutableStateOf("any") }
    var searchDuration by rememberSaveable { mutableStateOf("any") }
    var searchSortBy by rememberSaveable { mutableStateOf("relevance") }
    var showSearchFilters by rememberSaveable { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    var homeProfileRefreshTick by remember { mutableIntStateOf(0) }
    var recommendationKind by rememberSaveable {
        mutableStateOf(lowtubePreferences.getString(PREF_RECOMMENDATION_FILTER, "all").orEmpty().takeIf { it in RECOMMENDATION_FILTERS } ?: "all")
    }
    var homeTopicCategory by rememberSaveable {
        mutableStateOf(lowtubePreferences.getString(PREF_HOME_TOPIC_CATEGORY, "for_you").orEmpty().takeIf { it in HOME_TOPIC_CATEGORIES } ?: "for_you")
    }
    var autoLoadAttemptedToken by remember(state.query, state.isHome, state.homeCacheKey, selectedTab, state.displayLimit, state.continuation) { mutableStateOf<String?>(null) }
    var saveTarget by remember { mutableStateOf<VideoItem?>(null) }
    var downloadTarget by remember { mutableStateOf<VideoItem?>(null) }
    var downloadOptions by remember { mutableStateOf<List<DownloadFormatOption>?>(null) }
    var downloadOptionsLoading by remember { mutableStateOf(false) }
    var downloadOptionsError by remember { mutableStateOf<String?>(null) }
    var downloadAudioOnly by remember { mutableStateOf(false) }
    var downloadRequestGeneration by remember { mutableStateOf(0) }
    var moreMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var followedChannelItems by remember(libraryRepository, youtubeLibraryAccountKey) { mutableStateOf(emptyList<VideoItem>()) }
    var recentWatchHistoryItems by remember(libraryRepository, libraryRevision) { mutableStateOf(emptyList<VideoItem>()) }
    val language = currentLanguage()
    val emptySearchMessage = stringResource(R.string.search_empty_query)
    val requestFailedMessage = stringResource(R.string.request_failed_retry)
    val personalizedFallbackMessage = stringResource(R.string.recommendations_general_fallback)
    val homeDiscoveryTopic = when (homeTopicCategory) {
        "music" -> "music"
        "gaming" -> "gaming"
        "news" -> "news"
        "sports" -> "sports"
        else -> discoveryTopic
    }
    val accountHomePageLoader: (suspend (String?) -> com.lowtube.android.model.SearchPage)? = remember(
        youtubeBrowserSessionConnected,
        youtubeLibraryAccountKey,
        googleAccountEmail,
        onRequestYouTubeHomePage,
    ) {
        if (googleAccountEmail.isNotBlank() || (youtubeBrowserSessionConnected && youtubeLibraryAccountKey.isNotBlank())) {
            { continuation ->
                suspendCancellableCoroutine { resultContinuation ->
                    onRequestYouTubeHomePage(continuation) { result ->
                        if (resultContinuation.isActive) resultContinuation.resumeWith(result)
                    }
                }
            }
        } else {
            null
        }
    }
    val activeHomePageLoader = accountHomePageLoader.takeIf { homeTopicCategory == "for_you" }
    val loadCurrentHome: (Boolean) -> Unit = { force ->
        val namespace = if (activeHomePageLoader != null) {
            "${if (youtubeBrowserSessionConnected) "browser:" else "google:"}$youtubeLibraryAccountKey"
        } else {
            ""
        }
        viewModel.loadHome(
            language,
            homeDiscoveryTopic,
            discoveryLanguage,
            force = force,
            requestFailedMessage = requestFailedMessage,
            pageSize = pageSize,
            cacheNamespace = namespace,
            homePageLoader = activeHomePageLoader,
            personalizedFallbackMessage = personalizedFallbackMessage,
        )
    }
    val refreshHome: () -> Unit = {
        homeProfileRefreshTick++
        loadCurrentHome(true)
    }
    val paginationStoppedMessage = stringResource(R.string.feed_pagination_stopped)
    val downloadFailedMessage = stringResource(R.string.download_failed)
    var pendingFocusSearch by remember { mutableStateOf(false) }
    val isHomeTab = selectedTab != "subscriptions" && selectedTab != "profile"
    val isSearchMode = isHomeTab && (selectedTab == "search" || (!state.isHome && (state.searched || state.query.isNotBlank() || channelBrowseTab(state.query) != null)))
    val mainTabState = rememberSaveableStateHolder()
    val searchGridState = rememberLazyGridState()
    val recommendationsGridState = rememberLazyGridState()
    val resultsGridState = if (!isSearchMode) recommendationsGridState else searchGridState
    val forYouItems = remember(state.items, state.isHome, state.homeUsingPersonalizedSource, isHomeTab, isSearchMode, homeTopicCategory, followedChannelItems, recentWatchHistoryItems, activeHomePageLoader) {
        if (state.isHome && isHomeTab && !isSearchMode && homeTopicCategory == "for_you") {
            ForYouMixer.blend(
                exploreItems = state.items,
                followedChannelItems = followedChannelItems,
                recentWatchHistory = recentWatchHistoryItems.takeIf { !state.homeUsingPersonalizedSource }.orEmpty(),
                explorePerFollowed = if (state.homeUsingPersonalizedSource) 3 else 1,
            )
        } else state.items
    }
    val channelBrowse = remember(state.query, isHomeTab, isSearchMode) {
        if (isHomeTab && isSearchMode) channelBrowseTab(state.query) else null
    }
    val channelHeader = state.channelHeader.takeIf { channelBrowse != null }
    val activeKind = when {
        !isSearchMode -> recommendationKind
        channelBrowse != null -> channelBrowse.kind
        else -> searchKind
    }
    val visibleItems = remember(forYouItems, activeKind, channelBrowse) {
        if (channelBrowse != null || activeKind == "all") forYouItems
        else forYouItems.filter { it.kind == activeKind }
    }
    val displayedItems = remember(visibleItems, state.displayLimit) { visibleItems.take(state.displayLimit) }
    val directPlaylistQueueItem = remember(state.query, isHomeTab, isSearchMode, state.playlistTitle, context) {
        if (isHomeTab && isSearchMode) {
            youtubePlaylistQueueMarker(state.query, state.playlistTitle?.takeIf(String::isNotBlank) ?: context.getString(R.string.playlist))
        } else null
    }
    val activeServerFilter: (String) -> String = { kind ->
        kind.takeIf { it in setOf("video", "shorts", "live", "playlist", "channel") } ?: "all"
    }
    val submitSearch: (String) -> Unit = { target ->
        searchGridState.requestScrollToItem(0)
        val serverFilter = activeServerFilter(searchKind)
        val effectiveDuration = if (serverFilter in setOf("channel", "playlist", "shorts")) "any" else searchDuration
        viewModel.search(
            target,
            language,
            emptySearchMessage,
            requestFailedMessage,
            pageSize,
            searchFilter = serverFilter,
            uploadDate = searchUploadDate,
            duration = effectiveDuration,
            sortBy = searchSortBy,
        )
    }
    val exitSearchToHome: () -> Unit = {
        query = ""
        searchSubmitted = false
        searchFocused = false
        remoteSearchSuggestions = emptyList()
        showSearchFilters = false
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        onResetPlaylistReturn()
        onSelectedTabChanged("home")
        loadCurrentHome(false)
    }
    val executeSearch: (String) -> Unit = { input ->
        val normalized = input.trim()
        if (normalized.isNotEmpty()) {
            recentSearches = searchHistory.record(normalized)
            val target = channelBrowseUrl(normalized) ?: normalized
            query = target
            searchSubmitted = true
            searchKind = channelBrowseTab(target)?.kind ?: searchKind
            onResetPlaylistReturn()
            onSelectedTabChanged("home")
            submitSearch(target)
        }
        searchFocused = false
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        uiScope.launch {
            delay(120)
            searchFocused = false
            keyboardController?.hide()
            focusManager.clearFocus(force = true)
        }
    }
    val searchAction = { executeSearch(query) }
    val voiceSearchLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val recognized = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (recognized.isNotEmpty()) {
                query = recognized
                executeSearch(recognized)
            }
        }
    }
    val startVoiceSearch = {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, com.lowtube.android.AppLocale.language(context))
            putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.voice_search_prompt))
        }
        try {
            voiceSearchLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.voice_search_unavailable, Toast.LENGTH_LONG).show()
        }
    }
    val dismissDownloadDialog = {
        downloadRequestGeneration++
        downloadTarget = null
        downloadOptions = null
        downloadOptionsLoading = false
        downloadOptionsError = null
    }
    val requestDownloadOptions: (VideoItem, Boolean) -> Unit = { video, audioOnly ->
        val generation = downloadRequestGeneration + 1
        downloadRequestGeneration = generation
        downloadAudioOnly = audioOnly
        downloadOptions = null
        downloadOptionsError = null
        downloadOptionsLoading = true
        onResolveDownloadOptions(video, audioOnly) { result ->
            if (downloadRequestGeneration == generation && downloadTarget?.id == video.id) {
                downloadOptionsLoading = false
                result.onSuccess { downloadOptions = it }
                    .onFailure { downloadOptionsError = it.message ?: downloadFailedMessage }
            }
        }
    }

    LaunchedEffect(youtubeLibraryAccountKey, youtubeBrowserSessionConnected) {
        if (previousLibraryAccountKey != youtubeLibraryAccountKey ||
            previousBrowserSessionConnected != youtubeBrowserSessionConnected
        ) {
            previousLibraryAccountKey = youtubeLibraryAccountKey
            previousBrowserSessionConnected = youtubeBrowserSessionConnected
            viewModel.clearHomeCache()
        }
    }

    LaunchedEffect(state.isHome, state.homeUsingPersonalizedSource) {
        onHomePersonalizedSourceChanged(state.isHome && state.homeUsingPersonalizedSource)
    }

    LaunchedEffect(pendingFocusSearch, isHomeTab) {
        if (isHomeTab && pendingFocusSearch) {
            searchFocusRequester.requestFocus()
            pendingFocusSearch = false
        }
    }

    LaunchedEffect(language, requestFailedMessage, selectedTab, isSearchMode, homeDiscoveryTopic, discoveryLanguage, activeHomePageLoader, youtubeLibraryAccountKey, youtubeBrowserSessionConnected) {
        if (selectedTab == "home" && !isSearchMode) {
            loadCurrentHome(false)
        }
    }

    LaunchedEffect(query, searchFocused, isHomeTab, language) {
        remoteSearchSuggestions = emptyList()
        val cleanQuery = query.trim()
        if (!isHomeTab || !searchFocused || cleanQuery.length < 2 ||
            cleanQuery.contains("://") || channelBrowseUrl(cleanQuery) != null
        ) return@LaunchedEffect
        delay(300)
        remoteSearchSuggestions = YouTubeSearchSuggestions.load(cleanQuery, language)
    }

    LaunchedEffect(pageSize) { viewModel.setPageSize(pageSize) }

    LaunchedEffect(libraryRepository, libraryRevision, isHomeTab, isSearchMode, youtubeLibraryAccountKey, homeProfileRefreshTick) {
        if (isHomeTab && !isSearchMode) {
            val localProfile = withContext(Dispatchers.IO) {
                libraryRepository.subscriptionFeed(youtubeLibraryAccountKey) to
                    libraryRepository.watchHistory().take(ForYouMixer.MAX_HISTORY_ITEMS).map { it.video }
            }
            followedChannelItems = localProfile.first
            recentWatchHistoryItems = localProfile.second
        }
    }

    LaunchedEffect(channelBrowseRequest, language) {
        val request = channelBrowseRequest?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        val target = channelBrowseUrl(request) ?: request
        query = target
        searchKind = channelBrowseTab(target)?.kind ?: "all"
        if (selectedTab != "search") onSelectedTabChanged("home")
        submitSearch(target)
        onChannelBrowseConsumed()
    }

    LaunchedEffect(
        selectedTab,
        isHomeTab,
        isSearchMode,
        state.query,
        state.isHome,
        state.homeCacheKey,
        state.continuation,
        state.loading,
        state.loadingMore,
        state.error,
        activeKind,
        visibleItems.size,
        displayedItems.size,
        state.displayLimit,
    ) {
        if (!isHomeTab) return@LaunchedEffect
        val hasBufferedItems = FeedPagePolicy.hasBufferedResults(visibleItems.size, state.displayLimit)
        if (!hasBufferedItems && state.continuation == null) return@LaunchedEffect
        val attemptKey = "${state.continuation}|${state.displayLimit}|$activeKind|${visibleItems.size}"
        if (state.loading || state.loadingMore || state.error != null || visibleItems.isEmpty() ||
            autoLoadAttemptedToken == attemptKey
        ) return@LaunchedEffect

        val isInfiniteHomeFeed = !isSearchMode && state.isHome
        val prefetchDistance = if (isInfiniteHomeFeed) {
            maxOf(FeedAutoPaginationPolicy.HOME_INFINITE_PREFETCH_DISTANCE, 12)
        } else {
            FeedAutoPaginationPolicy.DEFAULT_PREFETCH_DISTANCE
        }
        fun nearEnd(lastVisibleIndex: Int) = FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex, displayedItems.size, prefetchDistance)
        val lastVisibleIndex = resultsGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (isInfiniteHomeFeed) {
            if (!nearEnd(lastVisibleIndex)) {
                snapshotFlow {
                    resultsGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                }.first { index -> nearEnd(index) }
            }
        } else if (!resultsGridState.isScrollInProgress || !nearEnd(lastVisibleIndex)) {
            snapshotFlow {
                (resultsGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) to resultsGridState.isScrollInProgress
            }.first { (index, isScrolling) -> isScrolling && nearEnd(index) }
        }
        if (autoLoadAttemptedToken == attemptKey) return@LaunchedEffect
        autoLoadAttemptedToken = attemptKey
        viewModel.loadMore(requestFailedMessage, pageSize, visibleItems.size, paginationStoppedMessage, personalizedFallbackMessage)
    }

    val navigationItemColors = NavigationBarItemDefaults.colors(
        indicatorColor = Color.Transparent,
    )

    val selectMainTab: (String) -> Unit = { tab ->
        if (tab == "home" && isHomeTab) {
            if (isSearchMode) {
                exitSearchToHome()
            } else {
                uiScope.launch { recommendationsGridState.animateScrollToItem(0) }
            }
        } else {
            onSelectedTabChanged(tab)
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    val windowConfiguration = LocalConfiguration.current
    val density = LocalDensity.current
    val availableWidthDp = maxWidth.value * density.density / (windowConfiguration.densityDpi / 160f)
    val useNavigationRail = availableWidthDp >= 600f
    LaunchedEffect(useNavigationRail) {
        if (useNavigationRail) onBottomNavBarHeightChanged(0.dp)
    }
    ResetNavHeight(onBottomNavBarHeightChanged)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (selectedTab) {
                            "subscriptions" -> stringResource(R.string.subscriptions_tab)
                            "profile" -> stringResource(R.string.profile)
                            else -> stringResource(R.string.app_name)
                        },
                    )
                },
                actions = {
                    Box {
                        TextButton(onClick = { moreMenuExpanded = true }) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_more_vert),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(stringResource(R.string.more_menu))
                            }
                        }
                        DropdownMenu(expanded = moreMenuExpanded, onDismissRequest = { moreMenuExpanded = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.library)) }, onClick = { moreMenuExpanded = false; onOpenLibrary(selectedTab) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.watch_queue)) }, onClick = { moreMenuExpanded = false; onOpenQueue() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.downloads)) }, onClick = { moreMenuExpanded = false; onOpenDownloads() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.decoder_benchmark)) }, onClick = { moreMenuExpanded = false; onOpenDecoderBenchmark() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.settings)) }, onClick = { moreMenuExpanded = false; onOpenSettings(selectedTab) })
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            Column {
                if (miniPlayerVideo != null) {
                    MiniPlayerBar(video = miniPlayerVideo, onOpenPlayer = onOpenMiniPlayer, onDismissPlayer = onDismissMiniPlayer)
                } else if (externalMiniPlayerPadding > 0.dp) {
                    Spacer(Modifier.height(externalMiniPlayerPadding))
                }
                if (!useNavigationRail) {
                    NavigationBar(
                        modifier = Modifier
                            .testTag(MAIN_TAB_BOTTOM_BAR_TEST_TAG)
                            .onSizeChanged { onBottomNavBarHeightChanged(with(density) { it.height.toDp() }) },
                    ) {
                        MainTabDestinations.forEach { destination ->
                            NavigationBarItem(
                                selected = (destination.key == "home" && isHomeTab) || selectedTab == destination.key,
                                onClick = { selectMainTab(destination.key) },
                                icon = { Icon(painterResource(destination.icon), contentDescription = null) },
                                label = { Text(stringResource(destination.label)) },
                                colors = navigationItemColors,
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Row(Modifier.fillMaxSize().padding(innerPadding)) {
            if (useNavigationRail) {
                NavigationRail(modifier = Modifier.testTag(MAIN_TAB_RAIL_TEST_TAG)) {
                    MainTabDestinations.forEach { destination ->
                        NavigationRailItem(
                            selected = (destination.key == "home" && isHomeTab) || selectedTab == destination.key,
                            onClick = { selectMainTab(destination.key) },
                            icon = { Icon(painterResource(destination.icon), contentDescription = null) },
                            label = { Text(stringResource(destination.label)) },
                            alwaysShowLabel = true,
                        )
                    }
                }
            }
            when (selectedTab) {
                "subscriptions" -> mainTabState.SaveableStateProvider("subscriptions") {
                    SubscriptionsTab(
                        repository = libraryRepository,
                        accountEmail = youtubeLibraryAccountKey,
                        refreshRevision = libraryRevision,
                        feedRefreshPreset = feedRefreshPreset,
                        youtubeSyncBusy = youtubeSyncBusy,
                        youtubeSyncMessage = youtubeSyncMessage,
                        onSyncYouTubeSubscriptions = onSyncYouTubeSubscriptions,
                        onOpenProfile = { onSelectedTabChanged("profile") },
                        onOpenSearch = { onResetPlaylistReturn(); onSelectedTabChanged("home"); pendingFocusSearch = true },
                        onAddChannel = onAddChannel,
                        onBrowseChannel = onBrowseChannel,
                        onPlay = onPlay,
                        modifier = Modifier.weight(1f),
                        onPlayShorts = onPlayShorts,
                        onAddToQueue = onAddToQueue,
                        onPlayNext = onPlayNext,
                        onDownload = { video ->
                            downloadRequestGeneration++
                            downloadOptions = null
                            downloadOptionsLoading = false
                            downloadOptionsError = null
                            downloadTarget = video
                        },
                        onSave = { video -> saveTarget = video },
                        onToggleFollow = onToggleFollow,
                        isFollowing = isFollowing,
                    )
                }
                "profile" -> ProfileTab(
                    accountName = googleAccountName,
                    accountEmail = googleAccountEmail,
                    accountAvatarUrl = googleAccountAvatarUrl,
                    accountMessage = googleAccountMessage,
                    browserSessionConnected = youtubeBrowserSessionConnected,
                    googleSignInConfigured = googleSignInConfigured,
                    signInBusy = googleSignInBusy,
                    youtubeHistoryItems = youtubeHistoryItems,
                    youtubeHistoryBusy = youtubeHistoryBusy,
                    youtubeHistoryMessage = youtubeHistoryMessage,
                    youtubeHistoryHasMore = youtubeHistoryHasMore,
                    onLoadYouTubeHistory = onLoadYouTubeHistory,
                    onPlayHistoryVideo = onPlay,
                    onSignIn = onGoogleSignIn,
                    onImportYouTubeBrowserSession = onImportYouTubeBrowserSession,
                    onSignOut = onGoogleSignOut,
                    modifier = Modifier.weight(1f),
                    onOpenLibrary = { onOpenLibrary(selectedTab) },
                    onOpenQueue = onOpenQueue,
                    onOpenDownloads = onOpenDownloads,
                )
                else -> Column(Modifier.weight(1f).fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it; searchSubmitted = false },
                    modifier = Modifier.weight(1f)
                        .focusRequester(searchFocusRequester)
                        .onFocusChanged { searchFocused = it.isFocused },
                    singleLine = true,
                    label = { Text(stringResource(R.string.search_hint)) },
                    leadingIcon = if (isSearchMode) {
                        {
                            IconButton(onClick = exitSearchToHome) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_arrow_back),
                                    contentDescription = stringResource(R.string.back),
                                )
                            }
                        }
                    } else null,
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    query = ""
                                    searchSubmitted = false
                                    remoteSearchSuggestions = emptyList()
                                    searchFocusRequester.requestFocus()
                                },
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = stringResource(R.string.clear_search),
                                )
                            }
                        } else {
                            IconButton(onClick = startVoiceSearch) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_voice_search),
                                    contentDescription = stringResource(R.string.voice_search),
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { searchAction() }),
                )
                IconButton(
                    onClick = searchAction,
                    enabled = !state.loading,
                    modifier = Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_nav_search),
                        contentDescription = stringResource(R.string.search_action),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            directPlaylistQueueItem?.let { playlist ->
                TextButton(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    onClick = { onAddToQueue(playlist) },
                ) {
                    Text(stringResource(R.string.add_playlist_to_queue_action))
                }
            }

            val matchingRecentSearches = if (query.isBlank()) recentSearches else recentSearches.filter {
                it.startsWith(query.trim(), ignoreCase = true)
            }
            val matchingLiveSuggestions = remoteSearchSuggestions.filterNot {
                it.equals(query.trim(), ignoreCase = true)
            }
            if (searchFocused && !searchSubmitted && matchingLiveSuggestions.isNotEmpty()) {
                Text(
                    stringResource(R.string.search_suggestions),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
                matchingLiveSuggestions.take(6).forEach { suggestion ->
                    TextButton(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                        onClick = { query = suggestion; executeSearch(suggestion) },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_nav_search),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(suggestion, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (searchFocused && !searchSubmitted && matchingRecentSearches.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.recent_searches), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { searchHistory.clear(); recentSearches = emptyList() }) {
                        Text(stringResource(R.string.clear_recent_searches))
                    }
                }
                matchingRecentSearches.take(6).forEach { recent ->
                    TextButton(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        onClick = { query = recent; executeSearch(recent) },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_history),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(recent, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            if (!isSearchMode) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        "for_you" to R.string.feed_topic_for_you,
                        "music" to R.string.feed_topic_music,
                        "gaming" to R.string.feed_topic_gaming,
                        "news" to R.string.feed_topic_news,
                        "sports" to R.string.feed_topic_sports,
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = homeTopicCategory == value,
                            onClick = {
                                if (homeTopicCategory != value) {
                                    homeTopicCategory = value
                                    lowtubePreferences.edit().putString(PREF_HOME_TOPIC_CATEGORY, value).apply()
                                    recommendationsGridState.requestScrollToItem(0)
                                }
                            },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
            }

            if (!isSearchMode && !state.homeNotice.isNullOrBlank()) {
                Text(
                    state.homeNotice.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val filters = if (!isSearchMode) listOf(
                    "all" to R.string.filter_all,
                    "video" to R.string.filter_videos,
                    "shorts" to R.string.filter_shorts,
                    "live" to R.string.filter_live,
                ) else if (channelBrowse != null) listOf(
                    "video" to R.string.filter_videos,
                    "shorts" to R.string.filter_shorts,
                    "live" to R.string.filter_live,
                    "playlist" to R.string.filter_playlists,
                ) else listOf(
                    "all" to R.string.filter_all,
                    "video" to R.string.filter_videos,
                    "shorts" to R.string.filter_shorts,
                    "live" to R.string.filter_live,
                    "playlist" to R.string.filter_playlists,
                    "channel" to R.string.filter_channels,
                )
                filters.forEach { (value, label) ->
                    FilterChip(
                        selected = activeKind == value,
                        onClick = {
                            if (!isSearchMode) {
                                recommendationKind = value
                                lowtubePreferences.edit().putString(PREF_RECOMMENDATION_FILTER, value).apply()
                            } else if (channelBrowse != null) {
                                val target = channelBrowseUrl(state.query, value)
                                if (target != null) {
                                    searchKind = value
                                    query = target
                                    submitSearch(target)
                                }
                            } else {
                                searchKind = value
                                val requestedServerFilter = activeServerFilter(value)
                                val effectiveDuration = if (requestedServerFilter in setOf("channel", "playlist", "shorts")) {
                                    searchDuration = "any"
                                    "any"
                                } else searchDuration
                                if (state.query.isNotBlank() &&
                                    (requestedServerFilter != state.searchFilter || effectiveDuration != state.searchDuration)
                                ) {
                                    searchGridState.requestScrollToItem(0)
                                    viewModel.search(
                                        state.query,
                                        language,
                                        emptySearchMessage,
                                        requestFailedMessage,
                                        pageSize,
                                        searchFilter = requestedServerFilter,
                                        uploadDate = searchUploadDate,
                                        duration = effectiveDuration,
                                        sortBy = searchSortBy,
                                    )
                                }
                            }
                        },
                        label = { Text(stringResource(label)) },
                    )
                }
                if (isSearchMode && channelBrowse == null) {
                    val hasRefinements = searchUploadDate != "any" || searchDuration != "any" || searchSortBy != "relevance"
                    FilterChip(
                        selected = showSearchFilters || hasRefinements,
                        onClick = { showSearchFilters = !showSearchFilters },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_filter_list),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        label = { Text(stringResource(R.string.search_filters)) },
                    )
                }
            }
            if (isSearchMode && channelBrowse == null && showSearchFilters) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.search_upload_date), style = MaterialTheme.typography.labelMedium)
                        listOf(
                            "any" to R.string.search_upload_any,
                            "hour" to R.string.search_upload_hour,
                            "today" to R.string.search_upload_today,
                            "week" to R.string.search_upload_week,
                            "month" to R.string.search_upload_month,
                            "year" to R.string.search_upload_year,
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = searchUploadDate == value,
                                onClick = {
                                    if (searchUploadDate != value) {
                                        searchUploadDate = value
                                        if (state.query.isNotBlank()) submitSearch(state.query)
                                    }
                                },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                    if (searchKind !in setOf("channel", "playlist", "shorts")) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.search_duration), style = MaterialTheme.typography.labelMedium)
                            listOf(
                                "any" to R.string.search_duration_any,
                                "short" to R.string.search_duration_short,
                                "medium" to R.string.search_duration_medium,
                                "long" to R.string.search_duration_long,
                            ).forEach { (value, label) ->
                                FilterChip(
                                    selected = searchDuration == value,
                                    onClick = {
                                        if (searchDuration != value) {
                                            searchDuration = value
                                            if (state.query.isNotBlank()) submitSearch(state.query)
                                        }
                                    },
                                    label = { Text(stringResource(label)) },
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.search_sort_by), style = MaterialTheme.typography.labelMedium)
                        listOf(
                            "relevance" to R.string.search_sort_relevance,
                            "upload_date" to R.string.search_sort_upload_date,
                            "view_count" to R.string.search_sort_view_count,
                            "rating" to R.string.search_sort_rating,
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = searchSortBy == value,
                                onClick = {
                                    if (searchSortBy != value) {
                                        searchSortBy = value
                                        if (state.query.isNotBlank()) submitSearch(state.query)
                                    }
                                },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                }
            }

            val feedBody: @Composable () -> Unit = {
                if (state.homeRefreshFailed && state.error != null && state.items.isNotEmpty()) {
                    Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = refreshHome) { Text(stringResource(R.string.retry)) }
                }
                if (state.loading && state.isHome && state.items.isNotEmpty()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (state.loading && (!state.isHome || state.items.isEmpty())) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else if (state.error != null && state.items.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (!isSearchMode) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        if (state.isHome || state.query.isNotBlank()) {
                            Button(onClick = {
                                if (state.isHome) {
                                    refreshHome()
                                } else {
                                    viewModel.search(
                                        state.query,
                                        language,
                                        emptySearchMessage,
                                        requestFailedMessage,
                                        pageSize,
                                        searchFilter = state.searchFilter,
                                        uploadDate = state.searchUploadDate,
                                        duration = state.searchDuration,
                                        sortBy = state.searchSortBy,
                                    )
                                }
                            }) { Text(stringResource(R.string.retry)) }
                        }
                    }
                } else if (visibleItems.isEmpty() && channelHeader == null && state.continuation == null) {
                    MessagePanel(
                        message = when {
                            state.isHome -> stringResource(R.string.recommendations_empty)
                            state.searched -> stringResource(R.string.search_empty)
                            else -> stringResource(R.string.search_start)
                        },
                        scrollable = !isSearchMode,
                    )
                } else {
                    FeedResultsGrid(
                        resultsGridState = resultsGridState,
                        channelHeader = channelHeader,
                        displayedItems = displayedItems,
                        visibleItems = visibleItems,
                        state = state,
                        isFollowing = isFollowing,
                        onToggleFollow = onToggleFollow,
                        onAddToQueue = onAddToQueue,
                        onRequestDownload = { item ->
                            downloadRequestGeneration++
                            downloadOptions = null
                            downloadOptionsLoading = false
                            downloadOptionsError = null
                            downloadTarget = item
                        },
                        onSaveTarget = { saveTarget = it },
                        onBrowseChannel = onBrowseChannel,
                        onShare = { shareVideoItem(context, it) },
                        onSubmitPlaylist = { url ->
                            query = url
                            submitSearch(url)
                        },
                        onPlayShorts = onPlayShorts,
                        onPlay = onPlay,
                        onPlayNext = onPlayNext,
                        onLoadMore = {
                            viewModel.loadMore(requestFailedMessage, pageSize, visibleItems.size, paginationStoppedMessage, personalizedFallbackMessage)
                        },
                    )
                }
            }
            if (!isSearchMode) {
                PullToRefreshBox(
                    isRefreshing = state.loading && state.items.isNotEmpty(),
                    onRefresh = refreshHome,
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag(HOME_PULL_TO_REFRESH_TEST_TAG),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        feedBody()
                    }
                }
            } else {
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    feedBody()
                }
            }
                }
        }
    }
    }
    }

    saveTarget?.let { video ->
        SaveToPlaylistDialog(
            video = video,
            localPlaylists = localPlaylists,
            googleAccountEmail = googleAccountEmail,
            youtubeBrowserSessionConnected = youtubeBrowserSessionConnected,
            youtubeWatchLaterBusy = youtubeWatchLaterBusy,
            youtubeAccountPlaylists = youtubeAccountPlaylists,
            youtubeAccountPlaylistsBusy = youtubeAccountPlaylistsBusy,
            onLoadYouTubeAccountPlaylists = onLoadYouTubeAccountPlaylists,
            onSaveVideo = { saveTarget = null; onSaveVideo(video) },
            onSaveToYouTubeWatchLater = { saveTarget = null; onSaveToYouTubeWatchLater(video) },
            onSaveToPlaylist = { playlistId -> saveTarget = null; onSaveToPlaylist(video, playlistId) },
            onAddVideoToYouTubePlaylist = { playlistId -> saveTarget = null; onAddVideoToYouTubePlaylist(video, playlistId) },
            onDismiss = { saveTarget = null },
        )
    }

    downloadTarget?.takeIf { downloadOptions == null }?.let { video ->
        DownloadTypeDialog(
            loading = downloadOptionsLoading,
            error = downloadOptionsError,
            onSelectVideo = { requestDownloadOptions(video, false) },
            onSelectAudioOnly = { requestDownloadOptions(video, true) },
            onDismiss = dismissDownloadDialog,
        )
    }
    val availableDownloadOptions = downloadOptions
    val formatVideo = downloadTarget
    if (formatVideo != null && availableDownloadOptions != null) {
        DownloadFormatPickerDialog(
            options = availableDownloadOptions,
            audioOnly = downloadAudioOnly,
            onDismiss = dismissDownloadDialog,
            onSelect = { option ->
                dismissDownloadDialog()
                onDownload(formatVideo, option)
            },
        )
    }
}

private data class MainTabDestination(val key: String, val icon: Int, val label: Int)

private val MainTabDestinations = listOf(
    MainTabDestination("home", R.drawable.ic_nav_home, R.string.recommendations_tab),
    MainTabDestination("subscriptions", R.drawable.ic_nav_subscriptions, R.string.subscriptions_tab),
    MainTabDestination("profile", R.drawable.ic_nav_profile, R.string.profile),
)

internal const val MAIN_TAB_RAIL_TEST_TAG = "lowtube-main-tab-navigation-rail"
internal const val MAIN_TAB_BOTTOM_BAR_TEST_TAG = "lowtube-main-tab-navigation-bottom-bar"

@Composable
internal fun ChannelHeaderCard(
    header: com.lowtube.android.model.ChannelHeader,
    isFollowing: Boolean,
    onToggleFollow: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().testTag(CHANNEL_HEADER_TEST_TAG)) {
        Column {
            if (header.bannerUrl.isNotBlank()) {
                AsyncImage(
                    model = header.bannerUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().height(112.dp),
                    contentScale = ContentScale.Crop,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (header.avatarUrl.isNotBlank()) {
                        SubcomposeAsyncImage(
                            model = header.avatarUrl,
                            contentDescription = header.title,
                            modifier = Modifier.fillMaxSize().clip(CircleShape),
                            contentScale = ContentScale.Crop,
                            loading = { Text(header.title.firstOrNull()?.uppercaseChar()?.toString().orEmpty()) },
                            error = { Text(header.title.firstOrNull()?.uppercaseChar()?.toString().orEmpty()) },
                            success = { SubcomposeAsyncImageContent() },
                        )
                    } else {
                        Text(header.title.firstOrNull()?.uppercaseChar()?.toString().orEmpty())
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(header.title, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                    if (header.subscriberCountText.isNotBlank()) {
                        Text(header.subscriberCountText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (header.channelId.isNotBlank()) {
                    Button(onClick = onToggleFollow) {
                        Text(stringResource(if (isFollowing) R.string.followed else R.string.follow))
                    }
                }
            }
            if (header.description.isNotBlank()) {
                Text(
                    header.description,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private const val PREF_RECOMMENDATION_FILTER = "recommendation_filter"
private const val PREF_HOME_TOPIC_CATEGORY = "recommendation_topic_category"
private val HOME_TOPIC_CATEGORIES = setOf("for_you", "music", "gaming", "news", "sports")
private val RECOMMENDATION_FILTERS = setOf("all", "video", "shorts", "live")

@Composable
internal fun SaveToPlaylistDialog(
    video: VideoItem,
    localPlaylists: List<LocalPlaylist>,
    googleAccountEmail: String,
    youtubeBrowserSessionConnected: Boolean,
    youtubeWatchLaterBusy: Boolean,
    youtubeAccountPlaylists: List<YouTubePlaylist>,
    youtubeAccountPlaylistsBusy: Boolean,
    onLoadYouTubeAccountPlaylists: () -> Unit,
    onSaveVideo: () -> Unit,
    onSaveToYouTubeWatchLater: () -> Unit,
    onSaveToPlaylist: (String) -> Unit,
    onAddVideoToYouTubePlaylist: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.save_to_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onSaveVideo) {
                    Text(stringResource(R.string.watch_later))
                }
                if (youtubeBrowserSessionConnected) {
                    TextButton(
                        enabled = !youtubeWatchLaterBusy,
                        onClick = onSaveToYouTubeWatchLater,
                    ) {
                        Text(stringResource(R.string.youtube_watch_later))
                    }
                }
                SavePlaylistList(
                    localPlaylists = localPlaylists,
                    googleAccountEmail = googleAccountEmail,
                    youtubeBrowserSessionConnected = youtubeBrowserSessionConnected,
                    youtubeAccountPlaylists = youtubeAccountPlaylists,
                    youtubeAccountPlaylistsBusy = youtubeAccountPlaylistsBusy,
                    onLoadYouTubeAccountPlaylists = onLoadYouTubeAccountPlaylists,
                    onSaveToPlaylist = onSaveToPlaylist,
                    onAddVideoToYouTubePlaylist = onAddVideoToYouTubePlaylist,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun DownloadTypeDialog(
    loading: Boolean,
    error: String?,
    onSelectVideo: () -> Unit,
    onSelectAudioOnly: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.download_options)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onSelectVideo) {
                    Text(stringResource(R.string.download_video))
                }
                TextButton(onClick = onSelectAudioOnly) {
                    Text(stringResource(R.string.download_audio_only))
                }
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.download_loading_formats))
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun DownloadFormatPickerDialog(
    options: List<DownloadFormatOption>,
    audioOnly: Boolean,
    onDismiss: () -> Unit,
    onSelect: (DownloadFormatOption) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (audioOnly) R.string.download_audio_only else R.string.download_video)) },
        text = {
            if (options.isEmpty()) {
                Text(stringResource(R.string.download_no_formats))
            } else {
                DlFormatList(options = options, onSelect = onSelect)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ResetNavHeight(onBottomNavBarHeightChanged: (Dp) -> Unit) {
    DisposableEffect(Unit) {
        onDispose { onBottomNavBarHeightChanged(0.dp) }
    }
}

@Composable
private fun FeedResultsGrid(
    resultsGridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    channelHeader: com.lowtube.android.model.ChannelHeader?,
    displayedItems: List<VideoItem>,
    visibleItems: List<VideoItem>,
    state: SearchUiState,
    isFollowing: (String) -> Boolean,
    onToggleFollow: (VideoItem) -> Boolean,
    onAddToQueue: (VideoItem) -> Unit,
    onRequestDownload: (VideoItem) -> Unit,
    onSaveTarget: (VideoItem) -> Unit,
    onBrowseChannel: (String) -> Unit,
    onShare: (VideoItem) -> Unit,
    onSubmitPlaylist: (String) -> Unit,
    onPlayShorts: (VideoItem, List<VideoItem>, String?, Boolean, String, String, String) -> Unit,
    onPlay: (VideoItem) -> Unit,
    onPlayNext: ((VideoItem) -> Unit)?,
    onLoadMore: () -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 220.dp),
        state = resultsGridState,
        modifier = Modifier.fillMaxSize().testTag(SEARCH_RESULTS_LIST_TEST_TAG),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (channelHeader != null) {
            item(key = "channel-header", span = { GridItemSpan(maxLineSpan) }) {
                ChannelHeaderCard(
                    header = channelHeader,
                    isFollowing = channelHeader.channelId.isNotBlank() && isFollowing(channelHeader.channelId),
                    onToggleFollow = {
                        if (channelHeader.channelId.isNotBlank()) {
                            onToggleFollow(
                                VideoItem(
                                    id = channelHeader.channelId,
                                    title = channelHeader.title,
                                    channel = channelHeader.title,
                                    channelId = channelHeader.channelId,
                                    kind = "channel",
                                    url = "https://www.youtube.com/channel/${channelHeader.channelId}",
                                ),
                            )
                        }
                    },
                )
            }
        }
        items(displayedItems, key = { it.kind + ":" + it.id }) { item ->
            VideoCard(
                item = item,
                isFollowing = isFollowing(item.channelId),
                onQueue = { onAddToQueue(item) },
                onDownload = { onRequestDownload(item) },
                onSave = { onSaveTarget(item) },
                onToggleFollow = { onToggleFollow(item) },
                onChannelClick = {
                    val channelUrl = Uri.Builder()
                        .scheme("https")
                        .authority("www.youtube.com")
                        .appendPath("channel")
                        .appendPath(item.channelId)
                        .build()
                    onBrowseChannel(channelUrl.toString())
                },
                onShare = { onShare(item) },
                onClick = if (item.kind == "channel") {
                    {
                        val channelUri = Uri.Builder()
                            .scheme("https")
                            .authority("www.youtube.com")
                            .appendPath("channel")
                            .appendPath(item.channelId)
                            .build()
                        onBrowseChannel(channelUri.toString())
                    }
                } else if (item.kind == "playlist") {
                    { onSubmitPlaylist(item.url) }
                } else ({
                    if (item.kind == "shorts") {
                        onPlayShorts(
                            item,
                            visibleItems,
                            state.continuation,
                            state.isHome,
                            state.query,
                            state.homeTopic,
                            state.discoveryLanguage,
                        )
                    } else onPlay(item)
                }),
                onPlayNext = onPlayNext?.let { callback -> { callback(item) } },
                onPlayShorts = if (item.kind == "shorts") ({
                    onPlayShorts(
                        item,
                        visibleItems,
                        state.continuation,
                        state.isHome,
                        state.query,
                        state.homeTopic,
                        state.discoveryLanguage,
                    )
                }) else null,
            )
        }
        if (state.continuation != null || visibleItems.size > state.displayLimit || (state.isHome && state.loadingMore)) {
            item(key = "load-more", span = { GridItemSpan(maxLineSpan) }) {
                if (state.isHome && state.error == null && visibleItems.isNotEmpty()) {
                    LaunchedEffect(state.continuation, visibleItems.size, state.displayLimit, state.loadingMore) {
                        if (!state.loadingMore) onLoadMore()
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.loadingMore) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        } else {
                            TextButton(onClick = onLoadMore) {
                                Text(stringResource(R.string.load_more))
                            }
                        }
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        if (visibleItems.isEmpty()) Text(stringResource(R.string.feed_no_matches_yet))
                        if (state.error != null && !state.homeRefreshFailed) Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        Button(onClick = onLoadMore, enabled = !state.loading && !state.loadingMore) {
                            if (state.loadingMore) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Text(stringResource(
                                if (state.error != null && state.continuation != null) R.string.retry
                                else R.string.load_more,
                            ))
                        }
                    }
                }
            }
        }
        if (state.error != null && !state.homeRefreshFailed && state.continuation == null) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun SavePlaylistList(
    localPlaylists: List<LocalPlaylist>,
    googleAccountEmail: String,
    youtubeBrowserSessionConnected: Boolean,
    youtubeAccountPlaylists: List<YouTubePlaylist>,
    youtubeAccountPlaylistsBusy: Boolean,
    onLoadYouTubeAccountPlaylists: () -> Unit,
    onSaveToPlaylist: (String) -> Unit,
    onAddVideoToYouTubePlaylist: (String) -> Unit,
) {
    LazyColumn(Modifier.heightIn(max = 420.dp)) {
        item(key = "local-playlist-heading") { Text(stringResource(R.string.local_playlists)) }
        if (localPlaylists.isEmpty()) {
            item(key = "local-playlist-empty") {
                Text(stringResource(R.string.no_local_playlists), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(localPlaylists, key = { "local:${it.id}" }) { playlist ->
                TextButton(onClick = { onSaveToPlaylist(playlist.id) }) {
                    Text(playlist.name)
                }
            }
        }
        if (googleAccountEmail.isNotBlank() || youtubeBrowserSessionConnected) {
            item(key = "youtube-playlist-heading") { Text(stringResource(R.string.youtube_playlists)) }
            if (youtubeAccountPlaylists.isEmpty()) {
                item(key = "youtube-playlist-load") {
                    if (youtubeAccountPlaylistsBusy) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        TextButton(onClick = onLoadYouTubeAccountPlaylists) {
                            Text(stringResource(R.string.load_youtube_playlists))
                        }
                    }
                }
            } else {
                items(youtubeAccountPlaylists, key = { "youtube:${it.id}" }) { playlist ->
                    TextButton(
                        enabled = !youtubeAccountPlaylistsBusy,
                        onClick = { onAddVideoToYouTubePlaylist(playlist.id) },
                    ) {
                        Text(playlist.title)
                    }
                }
            }
        }
    }
}

@Composable
private fun DlFormatList(
    options: List<DownloadFormatOption>,
    onSelect: (DownloadFormatOption) -> Unit,
) {
    val audioCodecFallback = stringResource(R.string.audio_codec_generic)
    val videoCodecFallback = stringResource(R.string.video_codec_generic)
    LazyColumn(
        modifier = Modifier.heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(options, key = { "${it.key}|mp3=${it.targetMp3BitrateKbps}" }) { option ->
            val stream = option.stream
            val codec = if (option.audioOnly) stream.audioCodec else stream.videoCodec
            val caption = if (option.audioOnly && option.targetMp3BitrateKbps > 0) {
                stringResource(R.string.download_audio_mp3_format, option.targetMp3BitrateKbps)
            } else if (option.audioOnly) {
                stringResource(
                    R.string.download_audio_format,
                    codec.ifBlank { audioCodecFallback },
                    option.bitrateKbps.takeIf { it > 0 }?.toString() ?: "?",
                    option.container,
                )
            } else {
                stringResource(
                    R.string.download_video_format,
                    stream.videoHeight,
                    stream.fps.roundToInt(),
                    codec.ifBlank { videoCodecFallback },
                    (option.audioStream?.audioCodec ?: stream.audioCodec).ifBlank { audioCodecFallback },
                    option.container,
                )
            }
            TextButton(modifier = Modifier.fillMaxWidth(), onClick = { onSelect(option) }) { Text(caption) }
        }
    }
}

@Composable
private fun MessagePanel(message: String, scrollable: Boolean = false) {
    Box(
        Modifier
            .fillMaxSize()
            .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun currentLanguage(): String {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val locale = if (Build.VERSION.SDK_INT >= 24) configuration.locales[0] else {
        @Suppress("DEPRECATION")
        configuration.locale
    }
    return locale.language.takeIf { it in setOf("en", "uk", "ru") } ?: "en"
}

internal fun youtubePlaylistQueueMarker(input: String, title: String): VideoItem? {
    val uri = runCatching { Uri.parse(input) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(java.util.Locale.ROOT)
    if (uri.scheme != "https" || host !in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")) return null
    if (uri.userInfo != null || (uri.port != -1 && uri.port != 443) || uri.path != "/playlist") return null
    val ids = uri.getQueryParameters("list")
    if (ids.size != 1) return null
    val id = ids.single().takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,256}")) } ?: return null
    return VideoItem(
        id = id,
        title = title,
        kind = "playlist",
        url = "https://www.youtube.com/playlist?list=$id",
    )
}

internal data class ChannelBrowseTab(val baseUrl: String, val kind: String)

internal fun channelBrowseTab(input: String): ChannelBrowseTab? {
    val uri = runCatching { Uri.parse(input.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT) ?: return null
    if (scheme != "https" && scheme != "http") return null
    val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
    if (host !in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")) return null
    if (uri.userInfo != null) return null
    val defaultPort = if (scheme == "https") 443 else 80
    if (uri.port != -1 && uri.port != defaultPort) return null
    val segments = uri.pathSegments
    val rootCount = when (segments.firstOrNull()) {
        "channel" -> if (segments.getOrNull(1)?.matches(Regex("UC[A-Za-z0-9_-]{22}")) == true) 2 else return null
        "c", "user" -> if (segments.getOrNull(1)?.matches(Regex("[A-Za-z0-9._-]{1,100}")) == true) 2 else return null
        else -> if (segments.firstOrNull()?.matches(Regex("@[A-Za-z0-9._-]{3,30}")) == true) 1 else return null
    }
    val kind = when (segments.getOrNull(rootCount)) {
        "shorts" -> "shorts"
        "streams" -> "live"
        "playlists" -> "playlist"
        else -> "video"
    }
    val basePath = segments.take(rootCount).joinToString("/")
    return ChannelBrowseTab("https://www.youtube.com/$basePath", kind)
}

internal fun channelBrowseUrl(input: String, requestedKind: String? = null): String? {
    val current = channelBrowseTab(input) ?: return null
    val suffix = when (requestedKind ?: current.kind) {
        "all", "video" -> "videos"
        "shorts" -> "shorts"
        "live" -> "streams"
        "playlist" -> "playlists"
        else -> return null
    }
    return "${current.baseUrl}/$suffix"
}

internal object FeedAutoPaginationPolicy {
    const val DEFAULT_PREFETCH_DISTANCE = 4
    const val HOME_INFINITE_PREFETCH_DISTANCE = 8

    fun shouldPrefetch(
        lastVisibleIndex: Int,
        itemCount: Int,
        prefetchDistance: Int = DEFAULT_PREFETCH_DISTANCE,
    ): Boolean =
        itemCount > 0 && lastVisibleIndex >= 0 && lastVisibleIndex >= (itemCount - prefetchDistance).coerceAtLeast(0)
}

internal const val SEARCH_RESULTS_LIST_TEST_TAG = "lowtube-search-results"
internal const val HOME_PULL_TO_REFRESH_TEST_TAG = "lowtube-home-pull-to-refresh"
internal const val CHANNEL_HEADER_TEST_TAG = "lowtube-channel-header"
