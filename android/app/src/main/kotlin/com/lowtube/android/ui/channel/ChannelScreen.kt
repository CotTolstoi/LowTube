package com.lowtube.android.ui.channel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lowtube.android.R
import com.lowtube.android.model.ChannelAboutInfo
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.DownloadFormatOption
import com.lowtube.android.model.LocalPlaylist
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.channelTabUrl
import com.lowtube.android.ui.main.ChannelHeaderCard
import com.lowtube.android.ui.main.DownloadFormatPickerDialog
import com.lowtube.android.ui.main.DownloadTypeDialog
import com.lowtube.android.ui.main.FeedAutoPaginationPolicy
import com.lowtube.android.ui.main.FeedPagePolicy
import com.lowtube.android.ui.main.SaveToPlaylistDialog
import com.lowtube.android.ui.main.VideoCard
import com.lowtube.android.ui.main.createShareIntent
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelScreen(
    channelUrl: String,
    pageSize: Int = FeedPagePolicy.DEFAULT_PAGE_SIZE,
    localPlaylists: List<LocalPlaylist> = emptyList(),
    googleAccountEmail: String = "",
    youtubeBrowserSessionConnected: Boolean = false,
    youtubeWatchLaterBusy: Boolean = false,
    youtubeAccountPlaylists: List<YouTubePlaylist> = emptyList(),
    youtubeAccountPlaylistsBusy: Boolean = false,
    onLoadYouTubeAccountPlaylists: () -> Unit = {},
    onAddVideoToYouTubePlaylist: (VideoItem, String) -> Unit = { _, _ -> },
    isFollowing: (String) -> Boolean = { false },
    onToggleFollow: (VideoItem) -> Boolean = { false },
    onPlay: (VideoItem) -> Unit = {},
    onPlayShorts: (VideoItem, List<VideoItem>, String?, Boolean, String, String, String) -> Unit = { _, _, _, _, _, _, _ -> },
    onOpenPlaylist: (String) -> Unit = {},
    onAddToQueue: (VideoItem) -> Unit = {},
    onSaveVideo: (VideoItem) -> Unit = {},
    onSaveToYouTubeWatchLater: (VideoItem) -> Unit = {},
    onSaveToPlaylist: (VideoItem, String) -> Unit = { _, _ -> },
    onResolveDownloadOptions: (VideoItem, Boolean, (Result<List<DownloadFormatOption>>) -> Unit) -> Unit = { _, _, done ->
        done(Result.failure(IllegalStateException("Downloads are unavailable.")))
    },
    onDownload: (VideoItem, DownloadFormatOption) -> Unit = { _, _ -> },
    onBrowseChannel: (String) -> Unit = {},
    onBack: () -> Unit = {},
    onPlayNext: ((VideoItem) -> Unit)? = null,
    viewModel: ChannelViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val language = currentChannelLanguage()
    val requestFailedMessage = stringResource(R.string.request_failed_retry)
    val paginationStoppedMessage = stringResource(R.string.feed_pagination_stopped)
    val downloadFailedMessage = stringResource(R.string.download_failed)
    val gridState = rememberLazyGridState()

    var saveTarget by remember { mutableStateOf<VideoItem?>(null) }
    var downloadTarget by remember { mutableStateOf<VideoItem?>(null) }
    var downloadOptions by remember { mutableStateOf<List<DownloadFormatOption>?>(null) }
    var downloadOptionsLoading by remember { mutableStateOf(false) }
    var downloadOptionsError by remember { mutableStateOf<String?>(null) }
    var downloadAudioOnly by remember { mutableStateOf(false) }
    var downloadRequestGeneration by remember { mutableIntStateOf(0) }
    var autoLoadAttemptedToken by remember(state.canonicalBaseUrl, state.activeTab, state.currentTabState.displayLimit) {
        mutableStateOf<String?>(null)
    }

    LaunchedEffect(channelUrl, language, pageSize) {
        viewModel.loadChannel(channelUrl, language, pageSize, requestFailedMessage)
    }
    LaunchedEffect(pageSize) {
        viewModel.setPageSize(pageSize)
    }

    val tabState = state.currentTabState
    val displayedItems = remember(tabState.items, tabState.displayLimit) {
        tabState.items.take(tabState.displayLimit)
    }
    val channelFeedUrl = remember(state.canonicalBaseUrl, state.activeTab, channelUrl) {
        channelTabUrl(state.canonicalBaseUrl.ifBlank { channelUrl }, state.activeTab) ?: channelUrl
    }

    LaunchedEffect(
        state.canonicalBaseUrl,
        state.activeTab,
        tabState.continuation,
        tabState.loading,
        tabState.loadingMore,
        tabState.error,
        tabState.items.size,
        displayedItems.size,
        tabState.displayLimit,
    ) {
        if (state.activeTab == ChannelTabKind.HOME || state.activeTab == ChannelTabKind.ABOUT) return@LaunchedEffect
        val hasBufferedItems = FeedPagePolicy.hasBufferedResults(tabState.items.size, tabState.displayLimit)
        if (!hasBufferedItems && tabState.continuation == null) return@LaunchedEffect
        val attemptKey = "${state.activeTab}|${tabState.continuation}|${tabState.displayLimit}|${tabState.items.size}"
        if (tabState.loading || tabState.loadingMore || tabState.error != null || tabState.items.isEmpty() ||
            autoLoadAttemptedToken == attemptKey
        ) return@LaunchedEffect

        fun nearEnd(lastVisibleIndex: Int) = FeedAutoPaginationPolicy.shouldPrefetch(lastVisibleIndex, displayedItems.size)
        val lastVisibleIndex = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (!gridState.isScrollInProgress || !nearEnd(lastVisibleIndex)) {
            snapshotFlow {
                (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) to gridState.isScrollInProgress
            }.first { (index, isScrolling) -> isScrolling && nearEnd(index) }
        }
        if (autoLoadAttemptedToken == attemptKey) return@LaunchedEffect
        autoLoadAttemptedToken = attemptKey
        viewModel.loadMore(language, pageSize, requestFailedMessage, paginationStoppedMessage)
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

    val shareableChannelUrl = state.canonicalBaseUrl.ifBlank {
        if (state.channelId.isNotBlank()) "https://www.youtube.com/channel/${state.channelId}" else channelUrl
    }
    val channelTitle = state.header?.title?.takeIf(String::isNotBlank) ?: stringResource(R.string.browse_channel)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(channelTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText(channelTitle, shareableChannelUrl))
                            Toast.makeText(context, R.string.url_copied, Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Text(stringResource(R.string.copy_url))
                    }
                    IconButton(
                        onClick = {
                            runCatching {
                                val sendIntent = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, "$channelTitle\n$shareableChannelUrl")
                                context.startActivity(Intent.createChooser(sendIntent, context.getString(R.string.share_channel)))
                            }.onFailure {
                                Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_share),
                            contentDescription = stringResource(R.string.share_channel),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 220.dp),
            state = gridState,
            modifier = Modifier.fillMaxSize().padding(padding).testTag(CHANNEL_SCREEN_GRID_TEST_TAG),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            state.header?.let { header ->
                item(key = "channel-header", span = { GridItemSpan(maxLineSpan) }) {
                    ChannelHeaderCard(
                        header = header,
                        isFollowing = header.channelId.isNotBlank() && isFollowing(header.channelId),
                        onToggleFollow = {
                            if (header.channelId.isNotBlank()) {
                                onToggleFollow(
                                    VideoItem(
                                        id = header.channelId,
                                        title = header.title,
                                        channel = header.title,
                                        channelId = header.channelId,
                                        kind = "channel",
                                        url = "https://www.youtube.com/channel/${header.channelId}",
                                    ),
                                )
                            }
                        },
                    )
                }
            }

            item(key = "channel-tabs", span = { GridItemSpan(maxLineSpan) }) {
                val tabs = ChannelTabKind.entries
                val selectedIndex = tabs.indexOf(state.activeTab).coerceAtLeast(0)
                SecondaryScrollableTabRow(
                    selectedTabIndex = selectedIndex,
                    edgePadding = 4.dp,
                ) {
                    tabs.forEach { tab ->
                        val labelRes = when (tab) {
                            ChannelTabKind.HOME -> R.string.home
                            ChannelTabKind.VIDEOS -> R.string.filter_videos
                            ChannelTabKind.SHORTS -> R.string.filter_shorts
                            ChannelTabKind.LIVE -> R.string.filter_live
                            ChannelTabKind.PLAYLISTS -> R.string.filter_playlists
                            ChannelTabKind.ABOUT -> R.string.channel_tab_about
                        }
                        Tab(
                            selected = state.activeTab == tab,
                            onClick = { viewModel.selectTab(tab, language, pageSize, requestFailedMessage) },
                            text = { Text(stringResource(labelRes), maxLines = 1) },
                        )
                    }
                }
            }

            if (tabState.loading && !tabState.loaded) {
                item(key = "channel-loading", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            } else if (tabState.error != null && tabState.items.isEmpty() && tabState.homeSections.isEmpty() && tabState.about == null) {
                item(key = "channel-error", span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(tabState.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        Button(onClick = { viewModel.retryTab(language, pageSize, requestFailedMessage) }) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                }
            } else if (state.activeTab == ChannelTabKind.ABOUT) {
                item(key = "channel-about", span = { GridItemSpan(maxLineSpan) }) {
                    ChannelAboutContent(about = tabState.about)
                }
            } else if (state.activeTab == ChannelTabKind.HOME) {
                if (tabState.homeSections.isNotEmpty()) {
                    tabState.homeSections.forEachIndexed { index, section ->
                        item(key = "home-section-header-$index", span = { GridItemSpan(maxLineSpan) }) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        section.title.ifBlank { stringResource(R.string.channel_featured) },
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (section.subtitle.isNotBlank()) {
                                        Text(
                                            section.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                section.targetTab?.let { target ->
                                    TextButton(onClick = { viewModel.selectTab(target, language, pageSize, requestFailedMessage) }) {
                                        Text(stringResource(R.string.channel_see_all))
                                    }
                                }
                            }
                        }
                        item(key = "home-section-items-$index", span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(section.items, key = { "${index}:${it.kind}:${it.id}" }) { item ->
                                    Box(Modifier.width(260.dp)) {
                                        ChannelVideoCard(
                                            item = item,
                                            isFollowing = isFollowing,
                                            onToggleFollow = onToggleFollow,
                                            onAddToQueue = onAddToQueue,
                                            onPlayNext = onPlayNext,
                                            onDownload = {
                                                downloadRequestGeneration++
                                                downloadOptions = null
                                                downloadOptionsLoading = false
                                                downloadOptionsError = null
                                                downloadTarget = item
                                            },
                                            onSave = { saveTarget = item },
                                            onBrowseChannel = onBrowseChannel,
                                            onPlay = onPlay,
                                            onPlayShorts = { shortsItem ->
                                                onPlayShorts(shortsItem, section.items, null, false, channelFeedUrl, "", "")
                                            },
                                            onOpenPlaylist = onOpenPlaylist,
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (displayedItems.isNotEmpty()) {
                    items(displayedItems, key = { it.kind + ":" + it.id }) { item ->
                        ChannelVideoCard(
                            item = item,
                            isFollowing = isFollowing,
                            onToggleFollow = onToggleFollow,
                            onAddToQueue = onAddToQueue,
                            onPlayNext = onPlayNext,
                            onDownload = {
                                downloadRequestGeneration++
                                downloadOptions = null
                                downloadOptionsLoading = false
                                downloadOptionsError = null
                                downloadTarget = item
                            },
                            onSave = { saveTarget = item },
                            onBrowseChannel = onBrowseChannel,
                            onPlay = onPlay,
                            onPlayShorts = { shortsItem ->
                                onPlayShorts(shortsItem, tabState.items, tabState.continuation, false, channelFeedUrl, "", "")
                            },
                            onOpenPlaylist = onOpenPlaylist,
                        )
                    }
                } else {
                    item(key = "channel-home-empty", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.channel_tab_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                if (displayedItems.isEmpty() && tabState.continuation == null) {
                    item(key = "channel-tab-empty", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.channel_tab_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    items(displayedItems, key = { it.kind + ":" + it.id }) { item ->
                        ChannelVideoCard(
                            item = item,
                            isFollowing = isFollowing,
                            onToggleFollow = onToggleFollow,
                            onAddToQueue = onAddToQueue,
                            onPlayNext = onPlayNext,
                            onDownload = {
                                downloadRequestGeneration++
                                downloadOptions = null
                                downloadOptionsLoading = false
                                downloadOptionsError = null
                                downloadTarget = item
                            },
                            onSave = { saveTarget = item },
                            onBrowseChannel = onBrowseChannel,
                            onPlay = onPlay,
                            onPlayShorts = { shortsItem ->
                                onPlayShorts(shortsItem, tabState.items, tabState.continuation, false, channelFeedUrl, "", "")
                            },
                            onOpenPlaylist = onOpenPlaylist,
                        )
                    }
                    if (tabState.continuation != null || tabState.items.size > tabState.displayLimit) {
                        item(key = "channel-load-more", span = { GridItemSpan(maxLineSpan) }) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                                if (tabState.error != null) Text(tabState.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                                Button(
                                    onClick = { viewModel.loadMore(language, pageSize, requestFailedMessage, paginationStoppedMessage) },
                                    enabled = !tabState.loading && !tabState.loadingMore,
                                ) {
                                    if (tabState.loadingMore) {
                                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    } else {
                                        Text(
                                            stringResource(
                                                if (tabState.error != null && tabState.continuation != null) R.string.retry
                                                else R.string.load_more,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    } else if (tabState.error != null) {
                        item(key = "channel-footer-error", span = { GridItemSpan(maxLineSpan) }) {
                            Text(tabState.error.orEmpty(), color = MaterialTheme.colorScheme.error)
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

@Composable
private fun ChannelVideoCard(
    item: VideoItem,
    isFollowing: (String) -> Boolean,
    onToggleFollow: (VideoItem) -> Boolean,
    onAddToQueue: (VideoItem) -> Unit,
    onPlayNext: ((VideoItem) -> Unit)? = null,
    onDownload: () -> Unit,
    onSave: () -> Unit,
    onBrowseChannel: (String) -> Unit,
    onPlay: (VideoItem) -> Unit,
    onPlayShorts: (VideoItem) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    val context = LocalContext.current
    VideoCard(
        item = item,
        isFollowing = isFollowing(item.channelId),
        onQueue = { onAddToQueue(item) },
        onDownload = onDownload,
        onSave = onSave,
        onToggleFollow = { onToggleFollow(item) },
        onChannelClick = {
            if (item.channelId.isNotBlank()) {
                val channelUrl = Uri.Builder()
                    .scheme("https")
                    .authority("www.youtube.com")
                    .appendPath("channel")
                    .appendPath(item.channelId)
                    .build()
                onBrowseChannel(channelUrl.toString())
            }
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
        onClick = when (item.kind) {
            "channel" -> {
                {
                    if (item.channelId.isNotBlank()) {
                        onBrowseChannel("https://www.youtube.com/channel/${item.channelId}")
                    }
                }
            }
            "playlist" -> {
                { onOpenPlaylist(item.url) }
            }
            "shorts" -> {
                { onPlayShorts(item) }
            }
            else -> {
                { onPlay(item) }
            }
        },
        onPlayNext = onPlayNext?.let { callback -> { callback(item) } },
        onPlayShorts = if (item.kind == "shorts") ({ onPlayShorts(item) }) else null,
    )
}

@Composable
private fun ChannelAboutContent(about: ChannelAboutInfo?) {
    val context = LocalContext.current
    val hasContent = about != null && (
        about.description.isNotBlank() ||
            about.subscriberCountText.isNotBlank() ||
            about.videoCountText.isNotBlank() ||
            about.viewCountText.isNotBlank() ||
            about.joinedDateText.isNotBlank() ||
            about.country.isNotBlank() ||
            about.canonicalChannelUrl.isNotBlank() ||
            about.links.isNotEmpty()
        )
    if (!hasContent) {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.channel_about_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val resolvedAbout = about
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (resolvedAbout.description.isNotBlank()) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.channel_about_description), style = MaterialTheme.typography.titleMedium)
                    SelectionContainer {
                        Text(resolvedAbout.description, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        val details = listOfNotNull(
            resolvedAbout.subscriberCountText.takeIf(String::isNotBlank),
            resolvedAbout.videoCountText.takeIf(String::isNotBlank),
            resolvedAbout.viewCountText.takeIf(String::isNotBlank),
            resolvedAbout.joinedDateText.takeIf(String::isNotBlank),
            resolvedAbout.country.takeIf(String::isNotBlank)?.let { "${stringResource(R.string.channel_about_country)}: $it" },
            resolvedAbout.canonicalChannelUrl.takeIf(String::isNotBlank),
        )
        if (details.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.channel_about_details), style = MaterialTheme.typography.titleMedium)
                    details.forEach { detail ->
                        SelectionContainer {
                            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (resolvedAbout.links.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.channel_about_links), style = MaterialTheme.typography.titleMedium)
                    resolvedAbout.links.forEachIndexed { index, link ->
                        if (index > 0) HorizontalDivider()
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val uri = runCatching { Uri.parse(link.url) }.getOrNull()
                                val scheme = uri?.scheme?.lowercase()
                                if (uri != null && (scheme == "http" || scheme == "https")) {
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                        .onFailure { Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show() }
                                }
                            },
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(link.title, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    link.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun currentChannelLanguage(): String {
    val configuration = LocalConfiguration.current
    val locale = if (Build.VERSION.SDK_INT >= 24) configuration.locales[0] else {
        @Suppress("DEPRECATION")
        configuration.locale
    }
    return locale.language.takeIf { it in setOf("en", "uk", "ru") } ?: "en"
}

internal const val CHANNEL_SCREEN_GRID_TEST_TAG = "lowtube-channel-screen-grid"
