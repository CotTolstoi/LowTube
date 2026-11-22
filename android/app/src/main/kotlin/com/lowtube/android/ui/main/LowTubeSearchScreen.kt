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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserSessionStore
import com.lowtube.android.data.YouTubeBrowserSessionExpiredException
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
    onGoogleSignIn: () -> Unit,
    onImportYouTubeBrowserSession: () -> Unit = {},
    onGoogleSignOut: () -> Unit,
    onSyncYouTubeSubscriptions: () -> Unit,
    onOpenSettings: (String) -> Unit,
    onOpenLibrary: (String) -> Unit,
    selectedTab: String,
    onSelectedTabChanged: (String) -> Unit,
    miniPlayerVideo: VideoItem?,
    onOpenMiniPlayer: () -> Unit,
    onDismissMiniPlayer: () -> Unit = {},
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
    channelBrowseRequest: String?,
    onChannelBrowseConsumed: () -> Unit,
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
    val browserSessionStore = remember(context) { YouTubeBrowserSessionStore(context.applicationContext) }
    val accountFeedRepository = remember { YouTubeAccountHistoryRepository() }
    var query by rememberSaveable { mutableStateOf(state.query) }
    var searchFocused by remember { mutableStateOf(false) }
    var searchSubmitted by remember { mutableStateOf(false) }
    var recentSearches by remember(searchHistory) { mutableStateOf(searchHistory.recent()) }
    var remoteSearchSuggestions by remember { mutableStateOf(emptyList<String>()) }
    var searchKind by rememberSaveable { mutableStateOf("all") }
    var recommendationKind by rememberSaveable {
        mutableStateOf(lowtubePreferences.getString(PREF_RECOMMENDATION_FILTER, "all").orEmpty().takeIf { it in RECOMMENDATION_FILTERS } ?: "all")
    }
    var homeTopicCategory by rememberSaveable {
        mutableStateOf(lowtubePreferences.getString(PREF_HOME_TOPIC_CATEGORY, "for_you").orEmpty().takeIf { it in HOME_TOPIC_CATEGORIES } ?: "for_you")
    }
    var autoLoadAttemptedToken by remember(state.query, state.isHome, state.homeCacheKey, selectedTab, state.displayLimit) { mutableStateOf<String?>(null) }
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
        browserSessionStore,
        accountFeedRepository,
        youtubeBrowserSessionConnected,
        youtubeLibraryAccountKey,
        googleAccountEmail,
        onRequestYouTubeHomePage,
        onBrowserSessionExpired,
    ) {
        when {
            googleAccountEmail.isNotBlank() -> {
                { continuation ->
                    suspendCancellableCoroutine { resultContinuation ->
                        onRequestYouTubeHomePage(continuation) { result ->
                            if (resultContinuation.isActive) resultContinuation.resumeWith(result)
                        }
                    }
                }
            }
            youtubeBrowserSessionConnected && youtubeLibraryAccountKey.isNotBlank() -> {
                { continuation ->
                    try {
                        val session = withContext(Dispatchers.IO) { browserSessionStore.load() }
                            ?: throw YouTubeBrowserSessionExpiredException()
                        accountFeedRepository.home(session, continuation, AppLocale.language(context))
                    } catch (expired: YouTubeBrowserSessionExpiredException) {
                        onBrowserSessionExpired(youtubeLibraryAccountKey)
                        throw expired
                    }
            }
            }
            else -> null
        }
    }
    val activeHomePageLoader = accountHomePageLoader.takeIf { homeTopicCategory == "for_you" }
    val loadCurrentHome: (Boolean) -> Unit = { force ->
        viewModel.loadHome(
            language,
            homeDiscoveryTopic,
            discoveryLanguage,
            force = force,
            requestFailedMessage = requestFailedMessage,
            pageSize = pageSize,
            cacheNamespace = if (activeHomePageLoader != null) youtubeLibraryAccountKey else "",
            homePageLoader = activeHomePageLoader,
            personalizedFallbackMessage = personalizedFallbackMessage,
        )
    }
    val paginationStoppedMessage = stringResource(R.string.feed_pagination_stopped)
    val downloadFailedMessage = stringResource(R.string.download_failed)
    val mainTabState = rememberSaveableStateHolder()
    val searchGridState = rememberLazyGridState()
    val recommendationsGridState = rememberLazyGridState()
    val resultsGridState = if (selectedTab == "home") recommendationsGridState else searchGridState
    val forYouItems = remember(state.items, state.isHome, state.homeUsingPersonalizedSource, selectedTab, homeTopicCategory, followedChannelItems, recentWatchHistoryItems, activeHomePageLoader) {
        if (state.isHome && selectedTab == "home" && homeTopicCategory == "for_you") {
            ForYouMixer.blend(
                exploreItems = state.items,
                followedChannelItems = followedChannelItems,
                recentWatchHistory = recentWatchHistoryItems.takeIf { !state.homeUsingPersonalizedSource }.orEmpty(),
                explorePerFollowed = if (state.homeUsingPersonalizedSource) 3 else 1,
            )
        } else state.items
    }
    val channelBrowse = remember(state.query, selectedTab) {
        if (selectedTab == "search") channelBrowseTab(state.query) else null
    }
    val channelHeader = state.channelHeader.takeIf { channelBrowse != null }
    val activeKind = when {
        selectedTab == "home" -> recommendationKind
        channelBrowse != null -> channelBrowse.kind
        else -> searchKind
    }
    val visibleItems = remember(forYouItems, activeKind, channelBrowse) {
        if (channelBrowse != null || activeKind == "all") forYouItems
        else forYouItems.filter { it.kind == activeKind }
    }
    val displayedItems = remember(visibleItems, state.displayLimit) { visibleItems.take(state.displayLimit) }
    val directPlaylistQueueItem = remember(state.query, selectedTab, state.playlistTitle, context) {
        if (selectedTab == "search") {
            youtubePlaylistQueueMarker(state.query, state.playlistTitle?.takeIf(String::isNotBlank) ?: context.getString(R.string.playlist))
        } else null
    }
    val submitSearch: (String) -> Unit = { target ->
        searchGridState.requestScrollToItem(0)
        viewModel.search(target, language, emptySearchMessage, requestFailedMessage, pageSize)
    }
    val executeSearch: (String) -> Unit = { input ->
        val normalized = input.trim()
        if (normalized.isNotEmpty()) {
            recentSearches = searchHistory.record(normalized)
            val target = channelBrowseUrl(normalized) ?: normalized
            query = target
            searchSubmitted = true
            searchKind = channelBrowseTab(target)?.kind ?: "all"
            onSelectedTabChanged("search")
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

    LaunchedEffect(language, requestFailedMessage, selectedTab, homeDiscoveryTopic, discoveryLanguage, activeHomePageLoader) {
        if (selectedTab == "home") {
            loadCurrentHome(false)
        }
    }

    LaunchedEffect(query, searchFocused, selectedTab, language) {
        remoteSearchSuggestions = emptyList()
        val cleanQuery = query.trim()
        if (selectedTab != "search" || !searchFocused || cleanQuery.length < 2 ||
            cleanQuery.contains("://") || channelBrowseUrl(cleanQuery) != null
        ) return@LaunchedEffect
        delay(300)
        remoteSearchSuggestions = YouTubeSearchSuggestions.load(cleanQuery, language)
    }

    LaunchedEffect(pageSize) { viewModel.setPageSize(pageSize) }

    LaunchedEffect(libraryRepository, libraryRevision, selectedTab, youtubeLibraryAccountKey) {
        if (selectedTab == "home") {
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
        onSelectedTabChanged("search")
        submitSearch(target)
        onChannelBrowseConsumed()
    }

    LaunchedEffect(
        selectedTab,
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
        if (selectedTab != "search" && selectedTab != "home") return@LaunchedEffect
        val hasBufferedItems = FeedPagePolicy.hasBufferedResults(visibleItems.size, state.displayLimit)
        if (!hasBufferedItems && state.continuation == null) return@LaunchedEffect
        val attemptKey = "${state.continuation}|${state.displayLimit}|$activeKind|${visibleItems.size}"
        if (state.loading || state.loadingMore || state.error != null || visibleItems.isEmpty() ||
            autoLoadAttemptedToken == attemptKey
        ) return@LaunchedEffect

        fun nearEnd(lastVisibleIndex: Int) = FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex, displayedItems.size)
        val lastVisibleIndex = resultsGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (!resultsGridState.isScrollInProgress || !nearEnd(lastVisibleIndex)) {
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
        onSelectedTabChanged(tab)
        if (tab == "search") viewModel.showSearch(requestFailedMessage, pageSize)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    val windowConfiguration = LocalConfiguration.current
    val density = LocalDensity.current
    val availableWidthDp = maxWidth.value * density.density / (windowConfiguration.densityDpi / 160f)
    val useNavigationRail = availableWidthDp >= 600f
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
                        TextButton(onClick = { moreMenuExpanded = true }) { Text("⋮  " + stringResource(R.string.more_menu)) }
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
                miniPlayerVideo?.let { video ->
                    MiniPlayerBar(video = video, onOpenPlayer = onOpenMiniPlayer, onDismissPlayer = onDismissMiniPlayer)
                }
                if (!useNavigationRail) {
                    NavigationBar(modifier = Modifier.testTag(MAIN_TAB_BOTTOM_BAR_TEST_TAG)) {
                        MainTabDestinations.forEach { destination ->
                            NavigationBarItem(
                                selected = selectedTab == destination.key,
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
                            selected = selectedTab == destination.key,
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
                        onOpenSearch = { onSelectedTabChanged("search") },
                        onAddChannel = onAddChannel,
                        onBrowseChannel = onBrowseChannel,
                        onPlay = onPlay,
                        modifier = Modifier.weight(1f),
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
                )
                else -> Column(Modifier.weight(1f).fillMaxSize()) {
            if (selectedTab == "search") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it; searchSubmitted = false },
                    modifier = Modifier.weight(1f).onFocusChanged { searchFocused = it.isFocused },
                    singleLine = true,
                    label = { Text(stringResource(R.string.search_hint)) },
                    trailingIcon = {
                        IconButton(onClick = startVoiceSearch) {
                            Icon(
                                painter = painterResource(R.drawable.ic_voice_search),
                                contentDescription = stringResource(R.string.voice_search),
                            )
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
                        Text("◷  $recent", modifier = Modifier.fillMaxWidth(), maxLines = 1)
                    }
                }
            }

            }

            if (selectedTab == "home") {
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

            if (selectedTab == "home" && !state.homeNotice.isNullOrBlank()) {
                Text(
                    state.homeNotice.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            if (selectedTab == "search" || selectedTab == "home") {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val filters = if (selectedTab == "home") listOf(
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
                                if (selectedTab == "home") {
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
                                    val requestedServerFilter = value.takeIf { it in setOf("video", "channel", "playlist") } ?: "all"
                                    if (requestedServerFilter != state.searchFilter) {
                                        searchGridState.requestScrollToItem(0)
                                        viewModel.search(
                                            state.query,
                                            language,
                                            emptySearchMessage,
                                            requestFailedMessage,
                                            pageSize,
                                            searchFilter = requestedServerFilter,
                                        )
                                    }
                                }
                            },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
            }

            if (state.homeRefreshFailed && state.error != null && state.items.isNotEmpty()) {
                Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    loadCurrentHome(true)
                }) { Text(stringResource(R.string.retry)) }
            }
            if (state.loading && state.isHome && state.items.isNotEmpty()) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.loading && (!state.isHome || state.items.isEmpty())) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (state.error != null && state.items.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    if (state.isHome || state.query.isNotBlank()) {
                        Button(onClick = {
                            if (state.isHome) {
                                loadCurrentHome(true)
                            } else {
                                viewModel.search(
                                    state.query,
                                    language,
                                    emptySearchMessage,
                                    requestFailedMessage,
                                    pageSize,
                                    searchFilter = state.searchFilter,
                                )
                            }
                        }) { Text(stringResource(R.string.retry)) }
                    }
                }
            } else if (visibleItems.isEmpty() && channelHeader == null && state.continuation == null) {
                MessagePanel(when {
                    state.isHome -> stringResource(R.string.recommendations_empty)
                    state.searched -> stringResource(R.string.search_empty)
                    else -> stringResource(R.string.search_start)
                })
            } else {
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
                            onDownload = {
                                downloadRequestGeneration++
                                downloadOptions = null
                                downloadOptionsLoading = false
                                downloadOptionsError = null
                                downloadTarget = item
                            },
                            onSave = { saveTarget = item },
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
                            onShare = {
                                runCatching {
                                    context.startActivity(
                                        Intent.createChooser(
                                            createShareIntent(item),
                                            context.getString(R.string.share_link),
                                        ),
                                    )
                                }.onFailure { Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show() }
                            },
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
                            {
                                query = item.url
                                submitSearch(item.url)
                            }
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
                        )
                    }
                    if (state.continuation != null || visibleItems.size > state.displayLimit) {
                        item(key = "load-more", span = { GridItemSpan(maxLineSpan) }) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                                if (visibleItems.isEmpty()) Text(stringResource(R.string.feed_no_matches_yet))
                                if (state.error != null && !state.homeRefreshFailed) Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                                Button(onClick = { viewModel.loadMore(requestFailedMessage, pageSize, visibleItems.size, paginationStoppedMessage, personalizedFallbackMessage) }, enabled = !state.loading && !state.loadingMore) {
                                    if (state.loadingMore) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    else Text(stringResource(
                                        if (state.error != null && state.continuation != null) R.string.retry
                                        else R.string.load_more,
                                    ))
                                }
                            }
                        }
                    }
                    if (state.error != null && !state.homeRefreshFailed && state.continuation == null) item(span = { GridItemSpan(maxLineSpan) }) { Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error) }
                }
            }
                }
        }
    }
    }
    }

    saveTarget?.let { video ->
        AlertDialog(
            onDismissRequest = { saveTarget = null },
            title = { Text(stringResource(R.string.save_to_playlist)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { saveTarget = null; onSaveVideo(video) }) {
                        Text(stringResource(R.string.watch_later))
                    }
                    if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank()) {
                        TextButton(
                            enabled = !youtubeSyncBusy,
                            onClick = { saveTarget = null; onSaveToYouTubeWatchLater(video) },
                        ) {
                            Text(stringResource(R.string.youtube_watch_later))
                        }
                    }
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        item(key = "local-playlist-heading") { Text(stringResource(R.string.local_playlists)) }
                        if (localPlaylists.isEmpty()) {
                            item(key = "local-playlist-empty") {
                                Text(stringResource(R.string.no_local_playlists), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            items(localPlaylists, key = { "local:${it.id}" }) { playlist ->
                                TextButton(onClick = { saveTarget = null; onSaveToPlaylist(video, playlist.id) }) {
                                    Text(playlist.name)
                                }
                            }
                        }
                        if (googleAccountEmail.isNotBlank()) {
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
                                        onClick = { saveTarget = null; onAddVideoToYouTubePlaylist(video, playlist.id) },
                                    ) {
                                        Text(playlist.title)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { saveTarget = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    downloadTarget?.takeIf { downloadOptions == null }?.let { video ->
        AlertDialog(
            onDismissRequest = dismissDownloadDialog,
            title = { Text(stringResource(R.string.download_options)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { requestDownloadOptions(video, false) }) {
                        Text(stringResource(R.string.download_video))
                    }
                    TextButton(onClick = { requestDownloadOptions(video, true) }) {
                        Text(stringResource(R.string.download_audio_only))
                    }
                }
                if (downloadOptionsLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.download_loading_formats))
                    }
                }
                downloadOptionsError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            },
            confirmButton = { TextButton(onClick = dismissDownloadDialog) { Text(stringResource(R.string.cancel)) } },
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
    MainTabDestination("search", R.drawable.ic_nav_search, R.string.search_tab),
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
internal fun DownloadFormatPickerDialog(
    options: List<DownloadFormatOption>,
    audioOnly: Boolean,
    onDismiss: () -> Unit,
    onSelect: (DownloadFormatOption) -> Unit,
) {
    val audioCodecFallback = stringResource(R.string.audio_codec_generic)
    val videoCodecFallback = stringResource(R.string.video_codec_generic)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (audioOnly) R.string.download_audio_only else R.string.download_video)) },
        text = {
            if (options.isEmpty()) {
                Text(stringResource(R.string.download_no_formats))
            } else {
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
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun VideoCard(
    item: VideoItem,
    isFollowing: Boolean,
    onQueue: () -> Unit,
    onDownload: () -> Unit,
    onSave: () -> Unit,
    onToggleFollow: () -> Boolean,
    onChannelClick: () -> Unit,
    onShare: () -> Unit,
    onClick: (() -> Unit)?,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val thumbnailUrl = VideoThumbnailPolicy.resolve(item)
    val channelResult = item.kind == "channel"
    val unavailable = item.kind == "unavailable"
    var followed by remember(item.channelId) { mutableStateOf(isFollowing) }
    var moreActionsExpanded by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(isFollowing) { followed = isFollowing }
    Card(
        modifier = Modifier.fillMaxWidth().then(if (onClick == null || unavailable) Modifier else Modifier.clickable(onClick = onClick)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.background),
    ) {
        Column {
            if (thumbnailUrl.isNotBlank() && !channelResult) {
                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)),
                ) {
                    AsyncImage(
                        model = thumbnailUrl,
                        contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                    val thumbnailBadge = when (item.kind) {
                        "shorts" -> stringResource(R.string.filter_shorts)
                        "live" -> stringResource(R.string.filter_live)
                        else -> item.duration.takeIf { it.isNotBlank() && it != "—" }
                    }
                    if (!thumbnailBadge.isNullOrBlank()) {
                        Text(
                            text = thumbnailBadge,
                            modifier = Modifier.align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.78f))
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (item.channel.isNotBlank()) {
                    Box(
                        modifier = Modifier.size(if (channelResult) 56.dp else 40.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = item.channelId.isNotBlank(), onClick = onChannelClick),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (item.channelAvatarUrl.isNotBlank()) {
                            SubcomposeAsyncImage(
                                model = item.channelAvatarUrl,
                                contentDescription = item.channel,
                                modifier = Modifier.fillMaxSize().clip(CircleShape),
                                contentScale = ContentScale.Crop,
                                loading = { Text(item.channel.trim().firstOrNull()?.uppercaseChar()?.toString().orEmpty(), style = MaterialTheme.typography.titleSmall) },
                                error = { Text(item.channel.trim().firstOrNull()?.uppercaseChar()?.toString().orEmpty(), style = MaterialTheme.typography.titleSmall) },
                                success = { SubcomposeAsyncImageContent() },
                            )
                        } else {
                            Text(item.channel.trim().firstOrNull()?.uppercaseChar()?.toString().orEmpty(), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                    if (item.channel.isNotBlank() && !channelResult) {
                        Text(
                            item.channel,
                            modifier = if (item.channelId.isNotBlank()) Modifier.clickable(onClick = onChannelClick) else Modifier,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    if (unavailable) {
                        Text(stringResource(R.string.video_unavailable), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    } else {
                        val contentTypeLabel = when (item.kind) {
                            "shorts" -> stringResource(R.string.filter_shorts)
                            "live" -> stringResource(R.string.filter_live)
                            "playlist" -> stringResource(R.string.playlist)
                            "channel" -> stringResource(R.string.filter_channels)
                            else -> item.kind.takeIf { it != "video" }
                        }
                        val viewCountLabel = item.viewCount.takeIf { it > 0L }
                            ?.let(NumberFormat.getIntegerInstance()::format)
                            ?.let { context.getString(R.string.video_views_count, it) }
                        val details = listOf(viewCountLabel, item.published.takeIf(String::isNotBlank), contentTypeLabel)
                            .filterNotNull().joinToString(" · ")
                        if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                Box {
                    IconButton(
                        onClick = { moreActionsExpanded = true },
                        modifier = Modifier.semantics { contentDescription = context.getString(R.string.more_actions) },
                    ) {
                        Text("⋮", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.DropdownMenu(
                        expanded = moreActionsExpanded,
                        onDismissRequest = { moreActionsExpanded = false },
                    ) {
                        if (!unavailable && !channelResult) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.add_to_queue)) },
                                onClick = { moreActionsExpanded = false; onQueue() },
                            )
                        }
                        if (item.kind != "playlist" && !unavailable && !channelResult) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.download)) },
                                onClick = { moreActionsExpanded = false; onDownload() },
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.save_for_later)) },
                                onClick = { moreActionsExpanded = false; onSave() },
                            )
                        }
                        if (item.channelId.isNotBlank() && !unavailable) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(if (followed) R.string.followed else R.string.follow)) },
                                onClick = { moreActionsExpanded = false; followed = onToggleFollow() },
                            )
                        }
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.open_url)) },
                            onClick = {
                                moreActionsExpanded = false
                                val intent = runCatching { createOpenUrlIntent(item) }.getOrNull()
                                if (intent != null) {
                                    runCatching { context.startActivity(intent) }
                                        .onFailure { Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show() }
                                } else {
                                    Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.copy_url)) },
                            onClick = {
                                moreActionsExpanded = false
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText(item.title, item.url))
                                Toast.makeText(context, R.string.url_copied, Toast.LENGTH_SHORT).show()
                            },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.share_link)) },
                            onClick = { moreActionsExpanded = false; onShare() },
                        )
                    }
                }
            }
            if (item.kind == "playlist") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onQueue) {
                        Text(stringResource(R.string.add_playlist_to_queue_action))
                    }
                }
            }
        }
    }
}

@Composable
private fun MessagePanel(message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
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

internal fun createShareIntent(item: VideoItem): Intent {
    val uri = Uri.parse(item.url)
    require(isTrustedYouTubeUri(uri)) { "Only HTTPS YouTube links can be shared." }
    val content = if (item.title.isBlank()) item.url else "${item.title}\n${item.url}"
    return Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, content)
}

internal fun createOpenUrlIntent(item: VideoItem): Intent {
    val uri = Uri.parse(item.url)
    require(isTrustedYouTubeUri(uri)) { "Only HTTPS YouTube links can be opened externally." }
    return Intent(Intent.ACTION_VIEW, uri)
}

private fun isTrustedYouTubeUri(uri: Uri): Boolean {
    val host = uri.host?.lowercase(java.util.Locale.ROOT)
    return uri.scheme == "https" &&
        host in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be") &&
        uri.userInfo == null &&
        (uri.port == -1 || uri.port == 443)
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
    val uri = runCatching { Uri.parse(input) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
    if (host !in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")) return null
    if (uri.scheme != "https" && uri.scheme != "http") return null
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
    private const val PREFETCH_DISTANCE = 4

    fun shouldPrefetch(lastVisibleIndex: Int, itemCount: Int): Boolean =
        itemCount > 0 && lastVisibleIndex >= 0 && lastVisibleIndex >= (itemCount - PREFETCH_DISTANCE).coerceAtLeast(0)
}

internal const val SEARCH_RESULTS_LIST_TEST_TAG = "lowtube-search-results"
internal const val CHANNEL_HEADER_TEST_TAG = "lowtube-channel-header"
