package com.lowtube.android.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import android.widget.Toast
import coil3.compose.AsyncImage
import com.lowtube.android.R
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalSubscriptionFeedRepository
import com.lowtube.android.data.SubscriptionFeedCooldownException
import com.lowtube.android.data.SubscriptionFeedRefresh
import com.lowtube.android.AppLocale
import com.lowtube.android.model.LocalPlaylist
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.WatchHistoryEntry
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.SearchPage
import com.lowtube.android.ui.main.channelBrowseUrl
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    repository: LocalLibraryRepository,
    accountEmail: String,
    sessionIdentity: String = accountEmail,
    refreshRevision: Int,
    feedRefreshPreset: Int = 1,
    youtubePlaylists: List<YouTubePlaylist> = emptyList(),
    youtubePlaylistsBusy: Boolean = false,
    youtubePlaylistsMessage: String = "",
    onCreateYouTubePlaylist: (String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { _, callback ->
        callback(Result.failure(IllegalStateException("YouTube playlist creation is unavailable.")))
    },
    onDeleteYouTubePlaylist: (String, (Result<Unit>) -> Unit) -> Unit = { _, callback ->
        callback(Result.failure(IllegalStateException("YouTube playlist deletion is unavailable.")))
    },
    onRenameYouTubePlaylist: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { _, _, callback ->
        callback(Result.failure(IllegalStateException("YouTube playlist renaming is unavailable.")))
    },
    onSetYouTubePlaylistPrivacy: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { _, _, callback ->
        callback(Result.failure(IllegalStateException("YouTube playlist visibility controls are unavailable.")))
    },
    onRemoveYouTubePlaylistItem: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, callback ->
        callback(Result.failure(IllegalStateException("Removing YouTube playlist items is unavailable.")))
    },
    onMoveYouTubePlaylistItem: (String, String, String, Int, (Result<Unit>) -> Unit) -> Unit = { _, _, _, _, callback ->
        callback(Result.failure(IllegalStateException("Reordering YouTube playlist items is unavailable.")))
    },
    onLoadBrowserWatchLaterPage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { _, callback ->
        callback(Result.failure(IllegalStateException("YouTube Watch later is unavailable.")))
    },
    onLoadYouTubePlaylists: () -> Unit = {},
    onLoadYouTubePlaylistVideos: (String, (Result<List<VideoItem>>) -> Unit) -> Unit = { _, callback ->
        callback(Result.failure(IllegalStateException("YouTube playlist access is unavailable.")))
    },
    onBack: () -> Unit,
    onPlay: (VideoItem) -> Unit,
    onPlayPlaylist: (List<VideoItem>) -> Unit,
    onPickAudio: () -> Unit,
    onPlayLocalAudio: (LocalAudioTrack) -> Unit,
    onRemoveLocalAudio: (LocalAudioTrack) -> Unit,
    onAddToQueue: (List<VideoItem>) -> Unit,
    onBrowseChannel: (String) -> Unit,
    onAddChannel: (String) -> Unit,
    pauseWatchHistory: Boolean? = null,
    onPauseWatchHistoryChanged: ((Boolean) -> Unit)? = null,
    onLoadLikedVideosPage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { _, callback ->
        callback(Result.failure(IllegalStateException("YouTube Liked videos is unavailable.")))
    },
    onOpenQueue: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    queueCount: Int = 0,
    downloadsCount: Int = 0,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalogue = remember(repository, context) { InnerTubeSearchRepository(context.applicationContext) }
    val feedRepository = remember(repository, catalogue) { LocalSubscriptionFeedRepository(repository, catalogue) }
    var refresh by remember(refreshRevision) { mutableIntStateOf(refreshRevision) }
    val playlists = remember(refresh) { repository.playlists() }
    val sortedPlaylists = remember(playlists) {
        val watchLater = playlists.filter { it.id == LocalLibraryRepository.WATCH_LATER_ID }
        val others = playlists.filterNot { it.id == LocalLibraryRepository.WATCH_LATER_ID }
        watchLater + others
    }
    val channels = remember(refresh, accountEmail) { repository.channels(accountEmail) }
    val channelIds = remember(channels) { channels.mapTo(HashSet()) { it.id } }
    val history = remember(refresh) { repository.watchHistory() }
    val localAudioTracks = remember(refresh) { repository.localAudioTracks() }
    val subscriptionVideos = remember(refresh, channelIds, accountEmail) { feedRepository.cached(accountEmail).filter { it.channelId in channelIds } }
    val accountConnected = accountEmail.isNotBlank() || sessionIdentity.isNotBlank()
    var selectedHubSection by rememberSaveable { mutableStateOf("all") }
    var localHistoryPaused by remember(repository) { mutableStateOf(repository.isWatchHistoryPaused()) }
    val effectiveHistoryPaused = pauseWatchHistory ?: localHistoryPaused
    var historyQuery by rememberSaveable { mutableStateOf("") }
    val trimmedHistoryQuery = historyQuery.trim()
    val filteredHistory = remember(history, trimmedHistoryQuery) {
        if (trimmedHistoryQuery.isEmpty()) history
        else history.filter { entry ->
            entry.video.title.contains(trimmedHistoryQuery, ignoreCase = true) ||
                entry.video.channel.contains(trimmedHistoryQuery, ignoreCase = true)
        }
    }
    var likedVideosNotice by remember { mutableStateOf<String?>(null) }
    var youtubePlaylistLoadRequestId by remember { mutableIntStateOf(0) }
    val likedVideosTitle = stringResource(R.string.liked_videos)
    var selectedFeedChannelId by rememberSaveable { mutableStateOf("") }
    var selectedFeedKind by rememberSaveable { mutableStateOf("all") }
    var feedChannelMenuExpanded by remember { mutableStateOf(false) }
    val selectedFeedChannel = channels.firstOrNull { it.id == selectedFeedChannelId }
    val visibleSubscriptionVideos = remember(subscriptionVideos, selectedFeedChannelId, selectedFeedKind) {
        subscriptionVideos.filter {
            (selectedFeedChannelId.isBlank() || it.channelId == selectedFeedChannelId) &&
                (selectedFeedKind == "all" || it.kind == selectedFeedKind)
        }
    }
    var feedJob by remember { mutableStateOf<Job?>(null) }
    var feedRefreshResult by remember { mutableStateOf<SubscriptionFeedRefresh?>(null) }
    var feedRefreshFailed by remember { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = playlists.firstOrNull { it.id == selectedId }
    val videos = remember(refresh, selectedId) { selectedId?.let(repository::videos).orEmpty() }
    var editTarget by remember { mutableStateOf<LocalPlaylist?>(null) }
    var editName by remember { mutableStateOf("") }
    var showEditDialog by remember { mutableStateOf(false) }
    var showCreateYouTubePlaylistDialog by remember { mutableStateOf(false) }
    var createYouTubePlaylistName by remember { mutableStateOf("") }
    var createYouTubePlaylistError by remember { mutableStateOf<String?>(null) }
    var deleteYouTubePlaylistTarget by remember { mutableStateOf<YouTubePlaylist?>(null) }
    var deleteYouTubePlaylistError by remember { mutableStateOf<String?>(null) }
    var renameYouTubePlaylistTarget by remember { mutableStateOf<YouTubePlaylist?>(null) }
    var renameYouTubePlaylistName by remember { mutableStateOf("") }
    var renameYouTubePlaylistError by remember { mutableStateOf<String?>(null) }
    var youtubePlaylistActionsExpanded by remember { mutableStateOf("") }
    var playlistVisibilityTarget by remember { mutableStateOf<YouTubePlaylist?>(null) }
    var playlistVisibilityChoice by remember { mutableStateOf("") }
    var playlistVisibilityError by remember { mutableStateOf<String?>(null) }
    var showAddChannelDialog by remember { mutableStateOf(false) }
    var channelInput by remember { mutableStateOf("") }
    var showAddVideoUrlDialog by remember { mutableStateOf(false) }
    var videoUrlInput by remember { mutableStateOf("") }
    var addVideoPlaylistId by remember { mutableStateOf<String?>(null) }
    var videoUrlError by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<LocalPlaylist?>(null) }
    var confirmHistoryClear by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedYouTubePlaylist by remember { mutableStateOf<YouTubePlaylist?>(null) }
    var youtubePlaylistVideos by remember { mutableStateOf(emptyList<VideoItem>()) }
    var youtubePlaylistVideosBusy by remember { mutableStateOf(false) }
    var youtubePlaylistVideosMessage by remember { mutableStateOf("") }
    var youtubePlaylistContinuation by remember { mutableStateOf<String?>(null) }
    var removeYouTubePlaylistItemTarget by remember { mutableStateOf<Pair<YouTubePlaylist, VideoItem>?>(null) }
    var removeYouTubePlaylistItemError by remember { mutableStateOf<String?>(null) }
    val availableYouTubePlaylistVideos = remember(youtubePlaylistVideos) {
        youtubePlaylistVideos.filter { it.kind != "unavailable" }
    }

    fun clearSelectedYouTubePlaylist() {
        youtubePlaylistLoadRequestId++
        selectedYouTubePlaylist = null
        youtubePlaylistVideos = emptyList()
        youtubePlaylistVideosBusy = false
        youtubePlaylistVideosMessage = ""
        youtubePlaylistContinuation = null
    }

    LaunchedEffect(accountEmail, sessionIdentity) {
        clearSelectedYouTubePlaylist()
        likedVideosNotice = null
    }

    fun openYouTubePlaylist(playlist: YouTubePlaylist) {
        val requestId = ++youtubePlaylistLoadRequestId
        selectedId = null
        selectedYouTubePlaylist = playlist
        if (selectedHubSection !in setOf("all", "playlists")) {
            selectedHubSection = "playlists"
        }
        youtubePlaylistVideos = emptyList()
        youtubePlaylistVideosMessage = ""
        youtubePlaylistContinuation = null
        youtubePlaylistVideosBusy = true
        val onPageResult: (Result<SearchPage>) -> Unit = { result ->
            if (requestId == youtubePlaylistLoadRequestId && selectedYouTubePlaylist?.id == playlist.id) {
                youtubePlaylistVideosBusy = false
                result.onSuccess { page ->
                    youtubePlaylistVideos = page.items.distinctBy { it.id }
                    youtubePlaylistContinuation = page.continuation
                }.onFailure { failure ->
                    youtubePlaylistVideosMessage = failure.message ?: context.getString(R.string.youtube_playlist_open_failed)
                }
            }
        }
        when (playlist.id) {
            "WL" -> onLoadBrowserWatchLaterPage(null, onPageResult)
            "LL" -> onLoadLikedVideosPage(null, onPageResult)
            else -> onLoadYouTubePlaylistVideos(playlist.id) { result ->
                if (requestId == youtubePlaylistLoadRequestId && selectedYouTubePlaylist?.id == playlist.id) {
                    youtubePlaylistVideosBusy = false
                    result.onSuccess { youtubePlaylistVideos = it }
                        .onFailure { failure ->
                            youtubePlaylistVideosMessage = failure.message ?: context.getString(R.string.youtube_playlist_open_failed)
                        }
                }
            }
        }
    }

    fun loadNextYouTubePlaylistPage() {
        val playlist = selectedYouTubePlaylist ?: return
        val continuation = youtubePlaylistContinuation ?: return
        if (youtubePlaylistVideosBusy || (playlist.id != "WL" && playlist.id != "LL")) return
        val requestId = youtubePlaylistLoadRequestId
        youtubePlaylistVideosBusy = true
        youtubePlaylistVideosMessage = ""
        val onPageResult: (Result<SearchPage>) -> Unit = { result ->
            if (requestId == youtubePlaylistLoadRequestId && selectedYouTubePlaylist?.id == playlist.id) {
                youtubePlaylistVideosBusy = false
                result.onSuccess { page ->
                    youtubePlaylistVideos = (youtubePlaylistVideos + page.items).distinctBy { it.id }
                    youtubePlaylistContinuation = page.continuation
                }.onFailure { failure ->
                    youtubePlaylistVideosMessage = failure.message ?: context.getString(R.string.youtube_playlist_open_failed)
                }
            }
        }
        when (playlist.id) {
            "WL" -> onLoadBrowserWatchLaterPage(continuation, onPageResult)
            "LL" -> onLoadLikedVideosPage(continuation, onPageResult)
        }
    }

    fun moveYouTubePlaylistVideo(playlist: YouTubePlaylist, video: VideoItem, newPosition: Int) {
        if (youtubePlaylistsBusy || youtubePlaylistVideosBusy || !playlist.id.startsWith("PL") ||
            video.playlistItemId.isBlank() || video.playlistPosition < 0 || video.kind == "unavailable") return
        onMoveYouTubePlaylistItem(playlist.id, video.playlistItemId, video.id, newPosition) { result ->
            result.onSuccess {
                val fromPosition = youtubePlaylistVideos.indexOfFirst { it.playlistItemId == video.playlistItemId }
                if (fromPosition >= 0 && newPosition in youtubePlaylistVideos.indices) {
                    val reordered = youtubePlaylistVideos.toMutableList()
                    val moved = reordered.removeAt(fromPosition)
                    reordered.add(newPosition, moved)
                    youtubePlaylistVideos = reordered.mapIndexed { index, item -> item.copy(playlistPosition = index) }
                }
                Toast.makeText(context, R.string.youtube_playlist_order_updated, Toast.LENGTH_SHORT).show()
            }.onFailure { failure ->
                Toast.makeText(context, failure.message ?: context.getString(R.string.youtube_playlists_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.library)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.back)) } },
            actions = { TextButton(onClick = { editTarget = null; editName = ""; error = null; showEditDialog = true }) { Text(stringResource(R.string.new_playlist)) } },
        )
    }) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val windowConfiguration = LocalConfiguration.current
        val density = LocalDensity.current
        val availableWidthDp = maxWidth.value * density.density / (windowConfiguration.densityDpi / 160f)
        val useTwoPane = availableWidthDp >= 800f
        Row(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(if (useTwoPane) 0.42f else 1f).fillMaxHeight().testTag(LIBRARY_LIST_TEST_TAG),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "hub-quick-access") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.library_quick_access), style = MaterialTheme.typography.titleLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            modifier = Modifier.testTag(LIBRARY_LIKED_VIDEOS_TEST_TAG),
                            enabled = !youtubePlaylistVideosBusy && !youtubePlaylistsBusy,
                            onClick = {
                                if (accountConnected) {
                                    likedVideosNotice = null
                                    openYouTubePlaylist(YouTubePlaylist("LL", likedVideosTitle, -1))
                                } else {
                                    likedVideosNotice = context.getString(R.string.liked_videos_sign_in_required)
                                }
                            },
                        ) {
                            Icon(painterResource(R.drawable.ic_thumb_up), contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(likedVideosTitle)
                        }
                        val watchLaterLocal = playlists.firstOrNull { it.id == LocalLibraryRepository.WATCH_LATER_ID }
                        val watchLaterYt = youtubePlaylists.firstOrNull { it.id == "WL" }
                        OutlinedButton(
                            enabled = watchLaterLocal != null || (!youtubePlaylistVideosBusy && !youtubePlaylistsBusy),
                            onClick = {
                                when {
                                    watchLaterLocal != null -> {
                                        clearSelectedYouTubePlaylist()
                                        selectedId = watchLaterLocal.id
                                        if (selectedHubSection !in setOf("all", "playlists")) {
                                            selectedHubSection = "playlists"
                                        }
                                    }
                                    watchLaterYt != null -> openYouTubePlaylist(watchLaterYt)
                                    else -> selectedHubSection = "playlists"
                                }
                            },
                        ) {
                            Text(stringResource(R.string.watch_later))
                        }
                        OutlinedButton(onClick = onOpenQueue) {
                            val queueLabel = stringResource(R.string.watch_queue)
                            Text(if (queueCount > 0) "$queueLabel ($queueCount)" else queueLabel)
                        }
                        OutlinedButton(onClick = onOpenDownloads) {
                            val downloadsLabel = stringResource(R.string.downloads)
                            Text(if (downloadsCount > 0) "$downloadsLabel ($downloadsCount)" else downloadsLabel)
                        }
                        OutlinedButton(onClick = { selectedHubSection = "subscriptions" }) {
                            Text(stringResource(R.string.subscriptions_summary_count, channels.size))
                        }
                    }
                    likedVideosNotice?.let { notice ->
                        Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            "all" to R.string.library_tab_all,
                            "history" to R.string.library_tab_history,
                            "playlists" to R.string.library_tab_playlists,
                            "subscriptions" to R.string.library_tab_subscriptions,
                            "audio" to R.string.library_tab_audio,
                        ).forEach { (section, label) ->
                            FilterChip(
                                selected = selectedHubSection == section,
                                onClick = { selectedHubSection = section },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                }
            }

            if (selectedHubSection == "all" || selectedHubSection == "history") {
                item(key = "watch-history-header") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.watch_history), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                            if (history.isNotEmpty()) TextButton(
                                modifier = Modifier.testTag(WATCH_HISTORY_CLEAR_ACTION_TEST_TAG),
                                onClick = { confirmHistoryClear = true },
                            ) { Text(stringResource(R.string.clear_history)) }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.pause_watch_history), modifier = Modifier.weight(1f))
                            Switch(
                                checked = effectiveHistoryPaused,
                                modifier = Modifier.testTag(WATCH_HISTORY_PAUSE_TEST_TAG),
                                onCheckedChange = { paused ->
                                    repository.setWatchHistoryPaused(paused)
                                    localHistoryPaused = paused
                                    onPauseWatchHistoryChanged?.invoke(paused)
                                },
                            )
                        }
                        if (effectiveHistoryPaused) {
                            Text(
                                stringResource(R.string.watch_history_paused_notice),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (history.isNotEmpty() || historyQuery.isNotBlank()) {
                            OutlinedTextField(
                                value = historyQuery,
                                onValueChange = { historyQuery = it },
                                modifier = Modifier.fillMaxWidth().testTag(WATCH_HISTORY_SEARCH_TEST_TAG),
                                singleLine = true,
                                label = { Text(stringResource(R.string.search_history_hint)) },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_nav_search), contentDescription = null)
                                },
                                trailingIcon = if (historyQuery.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { historyQuery = "" }) {
                                            Icon(
                                                painterResource(R.drawable.ic_close),
                                                contentDescription = stringResource(R.string.clear_search),
                                            )
                                        }
                                    }
                                } else null,
                            )
                        }
                    }
                }
                if (history.isEmpty()) item(key = "history-empty") {
                    Text(stringResource(R.string.history_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (filteredHistory.isEmpty()) item(key = "history-search-empty") {
                    Text(stringResource(R.string.history_search_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(filteredHistory, key = { "history:${it.video.id}" }) { entry ->
                    WatchHistoryRow(entry, onPlay = { onPlay(entry.video) }) {
                        repository.clearWatchedProgress(entry.video.id)
                        refresh++
                    }
                }
            }

            if (selectedHubSection == "all" || selectedHubSection == "playlists") {
                item(key = "local-playlists-header") {
                    Text(stringResource(R.string.local_playlists), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                }
                if (sortedPlaylists.isEmpty()) item(key = "local-playlists-empty") {
                    Text(stringResource(R.string.library_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(sortedPlaylists, key = { "playlist:${it.id}" }) { playlist ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            clearSelectedYouTubePlaylist()
                            selectedId = playlist.id
                        },
                        colors = androidx.compose.material3.CardDefaults.cardColors(
                            containerColor = if (playlist.id == selectedId) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(playlist.name, style = MaterialTheme.typography.titleMedium)
                            if (playlist.id == selectedId) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { editTarget = playlist; editName = playlist.name; error = null; showEditDialog = true }) { Text(stringResource(R.string.rename)) }
                                    TextButton(onClick = { deleteTarget = playlist }) { Text(stringResource(R.string.delete)) }
                                }
                            }
                        }
                    }
                }

                item(key = "youtube-playlists-header") {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.youtube_playlists), style = MaterialTheme.typography.titleLarge)
                            if (youtubePlaylistsMessage.isNotBlank()) {
                                Text(youtubePlaylistsMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (accountConnected) {
                                TextButton(
                                    onClick = {
                                        createYouTubePlaylistName = ""
                                        createYouTubePlaylistError = null
                                        showCreateYouTubePlaylistDialog = true
                                    },
                                    enabled = !youtubePlaylistsBusy,
                                ) { Text(stringResource(R.string.create_youtube_playlist)) }
                            }
                            TextButton(onClick = onLoadYouTubePlaylists, enabled = !youtubePlaylistsBusy) {
                                Text(stringResource(if (youtubePlaylistsBusy) R.string.loading_youtube_playlists else R.string.load_youtube_playlists))
                            }
                        }
                    }
                }
                items(youtubePlaylists, key = { "youtube-playlist:${it.id}" }) { playlist ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(playlist.title, style = MaterialTheme.typography.titleMedium)
                                if (playlist.videoCount >= 0) Text(stringResource(R.string.youtube_playlist_video_count, playlist.videoCount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = { openYouTubePlaylist(playlist) },
                                    enabled = !youtubePlaylistVideosBusy && !youtubePlaylistsBusy,
                                ) {
                                    Text(stringResource(if (youtubePlaylistVideosBusy) R.string.loading_youtube_playlists else R.string.open_youtube_playlist))
                                }
                                if (accountConnected && playlist.id.startsWith("PL")) {
                                    Box {
                                        TextButton(
                                            onClick = { youtubePlaylistActionsExpanded = playlist.id },
                                            enabled = !youtubePlaylistsBusy,
                                        ) { Text(stringResource(R.string.manage_youtube_playlist)) }
                                        DropdownMenu(
                                            expanded = youtubePlaylistActionsExpanded == playlist.id,
                                            onDismissRequest = { youtubePlaylistActionsExpanded = "" },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.rename_youtube_playlist)) },
                                                onClick = {
                                                    youtubePlaylistActionsExpanded = ""
                                                    renameYouTubePlaylistTarget = playlist
                                                    renameYouTubePlaylistName = playlist.title
                                                    renameYouTubePlaylistError = null
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.change_youtube_playlist_visibility)) },
                                                onClick = {
                                                    youtubePlaylistActionsExpanded = ""
                                                    playlistVisibilityTarget = playlist
                                                    playlistVisibilityChoice = playlist.privacyStatus.ifBlank { "private" }
                                                    playlistVisibilityError = null
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.delete)) },
                                                onClick = {
                                                    youtubePlaylistActionsExpanded = ""
                                                    deleteYouTubePlaylistTarget = playlist
                                                    deleteYouTubePlaylistError = null
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (!useTwoPane) selectedYouTubePlaylist?.let { playlist ->
                    item(key = "youtube-playlist-content:${playlist.id}") {
                        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(playlist.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                                TextButton(onClick = { clearSelectedYouTubePlaylist() }) {
                                    Text(stringResource(R.string.close))
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { onPlayPlaylist(availableYouTubePlaylistVideos) }, enabled = availableYouTubePlaylistVideos.isNotEmpty()) {
                                    Text(stringResource(R.string.play_all))
                                }
                                TextButton(onClick = { onAddToQueue(availableYouTubePlaylistVideos) }, enabled = availableYouTubePlaylistVideos.isNotEmpty()) {
                                    Text(stringResource(R.string.add_playlist_to_queue))
                                }
                            }
                        }
                    }
                    if (youtubePlaylistVideosBusy) item(key = "youtube-playlist-loading:${playlist.id}") {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (youtubePlaylistVideosMessage.isNotBlank()) item(key = "youtube-playlist-error:${playlist.id}") {
                        Text(youtubePlaylistVideosMessage, color = MaterialTheme.colorScheme.error)
                    }
                    if (!youtubePlaylistVideosBusy && youtubePlaylistVideos.isEmpty() && youtubePlaylistVideosMessage.isBlank()) {
                        item(key = "youtube-playlist-empty:${playlist.id}") {
                            Text(stringResource(R.string.youtube_playlist_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(youtubePlaylistVideos, key = { "youtube-playlist-video:${playlist.id}:${it.playlistItemId.ifBlank { it.id }}" }) { video ->
                        val canRemove = accountConnected && playlist.id.startsWith("PL") && video.playlistItemId.isNotBlank()
                        val canMove = canRemove && video.playlistPosition >= 0 && video.kind != "unavailable"
                        YouTubePlaylistVideoRow(
                            video,
                            onPlay = { onPlay(video) },
                            onQueue = { onAddToQueue(listOf(video)) },
                            onRemove = if (canRemove) {
                                { removeYouTubePlaylistItemTarget = playlist to video; removeYouTubePlaylistItemError = null }
                            } else null,
                            onMoveUp = if (canMove && video.playlistPosition > 0) {
                                { moveYouTubePlaylistVideo(playlist, video, video.playlistPosition - 1) }
                            } else null,
                            onMoveDown = if (canMove && video.playlistPosition < youtubePlaylistVideos.lastIndex) {
                                { moveYouTubePlaylistVideo(playlist, video, video.playlistPosition + 1) }
                            } else null,
                        )
                    }
                    if ((playlist.id == "WL" || playlist.id == "LL") && youtubePlaylistContinuation != null) item(key = "youtube-watch-later-more:${playlist.id}") {
                        TextButton(onClick = ::loadNextYouTubePlaylistPage, enabled = !youtubePlaylistVideosBusy) {
                            Text(stringResource(if (youtubePlaylistVideosBusy) R.string.loading_youtube_playlists else R.string.load_more))
                        }
                    }
                }

                if (!useTwoPane) selected?.let { playlist ->
                    item(key = "local-playlist-content:${playlist.id}") {
                        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                            Text(playlist.name, style = MaterialTheme.typography.titleLarge)
                            TextButton(onClick = {
                                addVideoPlaylistId = playlist.id
                                videoUrlInput = ""
                                videoUrlError = null
                                showAddVideoUrlDialog = true
                            }) { Text(stringResource(R.string.add_video_url)) }
                            if (videos.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { onPlayPlaylist(videos) }) { Text(stringResource(R.string.play_all)) }
                                    TextButton(onClick = { onAddToQueue(videos) }) { Text(stringResource(R.string.add_playlist_to_queue)) }
                                }
                            }
                        }
                    }
                    if (videos.isEmpty()) item(key = "local-playlist-empty:${playlist.id}") {
                        Text(stringResource(R.string.playlist_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(videos.indices.toList(), key = { "${playlist.id}:$it:${videos[it].id}" }) { index ->
                        val video = videos[index]
                        LibraryVideoRow(
                            video = video,
                            onPlay = { onPlay(video) },
                            onMoveUp = { if (repository.moveVideo(playlist.id, video.id, -1)) refresh++ },
                            onMoveDown = { if (repository.moveVideo(playlist.id, video.id, 1)) refresh++ },
                            onRemove = { if (repository.removeVideo(playlist.id, video.id)) refresh++ },
                        )
                    }
                }
            }

            if (selectedHubSection == "all" || selectedHubSection == "subscriptions") {
                item(key = "local-subscriptions-header") {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.local_subscriptions), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = { channelInput = ""; showAddChannelDialog = true }) { Text(stringResource(R.string.add_channel)) }
                    }
                }
                if (channels.isEmpty()) item(key = "local-subscriptions-empty") {
                    Text(stringResource(R.string.subscriptions_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(channels, key = { "channel:${it.id}" }) { channel ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(channel.title.ifBlank { channel.id }, style = MaterialTheme.typography.titleMedium)
                                    Text(channel.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (channel.fromYouTubeAccount) {
                                    Text(stringResource(R.string.youtube_account_subscription), style = MaterialTheme.typography.bodySmall)
                                } else {
                                    TextButton(onClick = {
                                        repository.unfollow(channel.id)
                                        if (selectedFeedChannelId == channel.id) selectedFeedChannelId = ""
                                        refresh++
                                    }) { Text(stringResource(R.string.unfollow)) }
                                }
                            }

                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                listOf(
                                    "video" to R.string.filter_videos,
                                    "shorts" to R.string.filter_shorts,
                                    "live" to R.string.filter_live,
                                    "playlist" to R.string.filter_playlists,
                                ).forEach { (kind, label) ->
                                    TextButton(modifier = Modifier.testTag("library-channel-tab-$kind"), onClick = {
                                        channelBrowseUrl(channel.url, kind)?.let(onBrowseChannel)
                                    }) { Text(stringResource(label)) }
                                }
                            }
                        }
                    }
                }
                if (channels.isNotEmpty()) {
                    item(key = "subscription-feed-header") {
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.subscription_feed), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            TextButton(
                                enabled = true,
                                onClick = {
                                    if (feedJob?.isActive == true) feedJob?.cancel()
                                    else {
                                        feedRefreshResult = null
                                        feedRefreshFailed = null
                                        feedJob = scope.launch {
                                            try {
                                                val result = feedRepository.refreshBatch(AppLocale.language(context), feedRefreshPreset, accountEmail)
                                                feedRefreshResult = result
                                                if (result.retryInSeconds > 0) {
                                                    feedRefreshFailed = context.getString(R.string.feed_refresh_paused, result.retryInSeconds)
                                                }
                                                refresh++
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (paused: SubscriptionFeedCooldownException) {
                                                feedRefreshFailed = context.getString(R.string.feed_refresh_paused, paused.seconds)
                                            } catch (_: Exception) {
                                                feedRefreshFailed = context.getString(R.string.feed_refresh_failed)
                                            } finally {
                                                feedJob = null
                                            }
                                        }
                                    }
                                },
                            ) { Text(stringResource(if (feedJob?.isActive == true) R.string.cancel else R.string.refresh_feed)) }
                        }
                    }
                    item(key = "subscription-feed-channel-filter") {
                        Box {
                            TextButton(onClick = { feedChannelMenuExpanded = true }) {
                                Text(stringResource(R.string.channel_filter, selectedFeedChannel?.title ?: stringResource(R.string.all_channels)))
                            }
                            DropdownMenu(expanded = feedChannelMenuExpanded, onDismissRequest = { feedChannelMenuExpanded = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.all_channels)) },
                                    onClick = { selectedFeedChannelId = ""; feedChannelMenuExpanded = false },
                                )
                                channels.forEach { channel ->
                                    DropdownMenuItem(
                                        text = { Text(channel.title.ifBlank { channel.id }) },
                                        onClick = { selectedFeedChannelId = channel.id; feedChannelMenuExpanded = false },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "subscription-feed-kind-filter") {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "all" to R.string.filter_all,
                                "video" to R.string.filter_videos,
                                "shorts" to R.string.filter_shorts,
                                "live" to R.string.filter_live,
                            ).forEach { (kind, label) ->
                                FilterChip(
                                    selected = selectedFeedKind == kind,
                                    onClick = { selectedFeedKind = kind },
                                    label = { Text(stringResource(label)) },
                                )
                            }
                        }
                    }
                    if (feedJob?.isActive == true) item(key = "subscription-feed-loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    feedRefreshFailed?.let { message -> item(key = "subscription-feed-error") { Text(message, color = MaterialTheme.colorScheme.error) } }
                    feedRefreshResult?.let { result ->
                        item(key = "subscription-feed-summary") {
                            Text(
                                stringResource(R.string.feed_refresh_summary, result.refreshedChannels, result.failedChannels.size, result.remainingChannels, result.browseFallbackChannels),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        result.failureDetails.firstOrNull()?.let { detail ->
                            item(key = "subscription-feed-detail") { Text(stringResource(R.string.feed_failure_detail, detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    if (visibleSubscriptionVideos.isEmpty()) {
                        item(key = "subscription-feed-empty") {
                            Text(
                                stringResource(
                                    if (selectedFeedChannelId.isNotBlank() || selectedFeedKind != "all") R.string.subscription_feed_filtered_empty
                                    else R.string.subscription_feed_empty,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(visibleSubscriptionVideos, key = { "subscription-feed:${it.id}" }) { video ->
                        val feedThumb = VideoThumbnailPolicy.resolve(video)
                        Card(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (feedThumb.isNotBlank()) {
                                    AsyncImage(
                                        model = feedThumb,
                                        contentDescription = null,
                                        modifier = Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop,
                                    )
                                } else {
                                    Box(Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(video.title, style = MaterialTheme.typography.titleSmall)
                                    if (video.channel.isNotBlank()) Text(video.channel, style = MaterialTheme.typography.bodySmall)
                                    if (video.published.isNotBlank()) Text(video.published, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Column {
                                    TextButton(onClick = { onPlay(video) }) { Text(stringResource(R.string.play)) }
                                    TextButton(onClick = { onAddToQueue(listOf(video)) }) { Text(stringResource(R.string.add_to_queue)) }
                                }
                            }
                        }
                    }
                }
            }

            if (selectedHubSection == "all" || selectedHubSection == "audio") {
                item(key = "local-audio-header") {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.local_audio), style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = onPickAudio) { Text(stringResource(R.string.add_audio_files)) }
                    }
                }
                if (localAudioTracks.isEmpty()) item(key = "local-audio-empty") {
                    Text(stringResource(R.string.local_audio_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(localAudioTracks, key = { "local-audio:${it.uri}" }) { track ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { onPlayLocalAudio(track) }) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(track.title, style = MaterialTheme.typography.titleMedium)
                                Text(track.mimeType, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { onRemoveLocalAudio(track) }) { Text(stringResource(R.string.remove_audio)) }
                        }
                    }
                }
            }
            if (error != null) item(key = "library-error") { Text(error.orEmpty(), color = MaterialTheme.colorScheme.error) }
        }
        if (useTwoPane) {
            VerticalDivider(Modifier.fillMaxHeight())
            LibrarySelectionPane(
                playlist = selected,
                playlistVideos = videos,
                youtubePlaylist = selectedYouTubePlaylist,
                youtubePlaylistVideos = youtubePlaylistVideos,
                youtubePlaylistVideosBusy = youtubePlaylistVideosBusy,
                youtubePlaylistVideosMessage = youtubePlaylistVideosMessage,
                youtubePlaylistContinuation = youtubePlaylistContinuation,
                canManageYouTubePlaylistItems = accountConnected,
                onRequestRemoveYouTubePlaylistItem = { playlist, video ->
                    removeYouTubePlaylistItemTarget = playlist to video
                    removeYouTubePlaylistItemError = null
                },
                onMoveYouTubePlaylistItem = ::moveYouTubePlaylistVideo,
                onLoadMoreWatchLater = ::loadNextYouTubePlaylistPage,
                onCloseYouTubePlaylist = { clearSelectedYouTubePlaylist() },
                onPlayPlaylist = onPlayPlaylist,
                onAddToQueue = onAddToQueue,
                onAddVideoUrl = { playlistId ->
                    addVideoPlaylistId = playlistId
                    videoUrlInput = ""
                    videoUrlError = null
                    showAddVideoUrlDialog = true
                },
                onMoveVideo = { playlistId, video, delta -> if (repository.moveVideo(playlistId, video.id, delta)) refresh++ },
                onRemoveVideo = { playlistId, video -> if (repository.removeVideo(playlistId, video.id)) refresh++ },
                onPlayVideo = onPlay,
                modifier = Modifier.weight(0.58f).fillMaxHeight().testTag(LIBRARY_DETAIL_PANE_TEST_TAG),
            )
        }
        }
        }
    }

    if (showEditDialog) {
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text(stringResource(if (editTarget == null) R.string.new_playlist else R.string.rename_playlist)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editName, onValueChange = { editName = it; error = null }, label = { Text(stringResource(R.string.playlist_name)) }, singleLine = true)
                    if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(onClick = {
                    try {
                        if (editTarget == null) {
                            selectedId = repository.createPlaylist(editName)
                            clearSelectedYouTubePlaylist()
                            if (selectedHubSection !in setOf("all", "playlists")) {
                                selectedHubSection = "playlists"
                            }
                        }
                        else repository.renamePlaylist(editTarget!!.id, editName)
                        editTarget = null
                        showEditDialog = false
                        error = null
                        refresh++
                    } catch (failure: Exception) { error = failure.message ?: "Could not save playlist." }
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { editTarget = null; showEditDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (showCreateYouTubePlaylistDialog) {
        AlertDialog(
            onDismissRequest = { if (!youtubePlaylistsBusy) showCreateYouTubePlaylistDialog = false },
            title = { Text(stringResource(R.string.create_youtube_playlist)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.youtube_playlist_private_default), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = createYouTubePlaylistName,
                        onValueChange = { createYouTubePlaylistName = it.take(300); createYouTubePlaylistError = null },
                        label = { Text(stringResource(R.string.playlist_name)) },
                        singleLine = true,
                    )
                    createYouTubePlaylistError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(
                    enabled = createYouTubePlaylistName.isNotBlank() && !youtubePlaylistsBusy,
                    onClick = {
                        onCreateYouTubePlaylist(createYouTubePlaylistName.trim()) { result ->
                            result.onSuccess {
                                showCreateYouTubePlaylistDialog = false
                                createYouTubePlaylistName = ""
                                createYouTubePlaylistError = null
                                Toast.makeText(context, R.string.youtube_playlist_created_toast, Toast.LENGTH_SHORT).show()
                            }.onFailure { failure ->
                                createYouTubePlaylistError = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                            }
                        }
                    },
                ) {
                    if (youtubePlaylistsBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateYouTubePlaylistDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    playlistVisibilityTarget?.let { playlist ->
        val choices = listOf("private", "unlisted", "public")
        AlertDialog(
            onDismissRequest = { if (!youtubePlaylistsBusy) playlistVisibilityTarget = null },
            title = { Text(stringResource(R.string.change_youtube_playlist_visibility)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.youtube_playlist_visibility_help))
                    choices.forEach { choice ->
                        Row(
                            Modifier.fillMaxWidth().clickable { playlistVisibilityChoice = choice },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = playlistVisibilityChoice == choice,
                                onClick = { playlistVisibilityChoice = choice },
                            )
                            Text(stringResource(when (choice) {
                                "public" -> R.string.youtube_visibility_public
                                "unlisted" -> R.string.youtube_visibility_unlisted
                                else -> R.string.youtube_visibility_private
                            }))
                        }
                    }
                    playlistVisibilityError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = playlistVisibilityChoice in choices && playlistVisibilityChoice != playlist.privacyStatus && !youtubePlaylistsBusy,
                    onClick = {
                        onSetYouTubePlaylistPrivacy(playlist, playlistVisibilityChoice) { result ->
                            result.onSuccess { updated ->
                                if (selectedYouTubePlaylist?.id == updated.id) selectedYouTubePlaylist = updated
                                playlistVisibilityTarget = null
                                playlistVisibilityError = null
                                Toast.makeText(context, R.string.youtube_playlist_visibility_updated, Toast.LENGTH_SHORT).show()
                            }.onFailure { failure ->
                                playlistVisibilityError = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                            }
                        }
                    },
                ) {
                    if (youtubePlaylistsBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.save))
                }
            },
            dismissButton = { TextButton(onClick = { playlistVisibilityTarget = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    removeYouTubePlaylistItemTarget?.let { (playlist, video) ->
        AlertDialog(
            onDismissRequest = { if (!youtubePlaylistsBusy) removeYouTubePlaylistItemTarget = null },
            title = { Text(stringResource(R.string.remove_youtube_playlist_item_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.remove_youtube_playlist_item_confirmation, video.title, playlist.title))
                    removeYouTubePlaylistItemError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !youtubePlaylistsBusy,
                    onClick = {
                        onRemoveYouTubePlaylistItem(playlist.id, video.playlistItemId) { result ->
                            result.onSuccess {
                                youtubePlaylistVideos = youtubePlaylistVideos.filterNot { it.playlistItemId == video.playlistItemId }
                                selectedYouTubePlaylist = selectedYouTubePlaylist?.let { selected ->
                                    if (selected.id == playlist.id && selected.videoCount >= 0) {
                                        selected.copy(videoCount = (selected.videoCount - 1).coerceAtLeast(0))
                                    } else selected
                                }
                                removeYouTubePlaylistItemTarget = null
                                removeYouTubePlaylistItemError = null
                                Toast.makeText(context, R.string.youtube_playlist_item_removed, Toast.LENGTH_SHORT).show()
                            }.onFailure { failure ->
                                removeYouTubePlaylistItemError = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                            }
                        }
                    },
                ) {
                    if (youtubePlaylistsBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { removeYouTubePlaylistItemTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    renameYouTubePlaylistTarget?.let { playlist ->
        AlertDialog(
            onDismissRequest = { if (!youtubePlaylistsBusy) renameYouTubePlaylistTarget = null },
            title = { Text(stringResource(R.string.rename_youtube_playlist_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = renameYouTubePlaylistName,
                        onValueChange = { renameYouTubePlaylistName = it.take(300); renameYouTubePlaylistError = null },
                        label = { Text(stringResource(R.string.playlist_name)) },
                        singleLine = true,
                    )
                    renameYouTubePlaylistError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = renameYouTubePlaylistName.isNotBlank() && !youtubePlaylistsBusy,
                    onClick = {
                        onRenameYouTubePlaylist(playlist, renameYouTubePlaylistName.trim()) { result ->
                            result.onSuccess { renamed ->
                                if (selectedYouTubePlaylist?.id == renamed.id) selectedYouTubePlaylist = renamed
                                renameYouTubePlaylistTarget = null
                                renameYouTubePlaylistError = null
                                Toast.makeText(context, R.string.youtube_playlist_renamed, Toast.LENGTH_SHORT).show()
                            }.onFailure { failure ->
                                renameYouTubePlaylistError = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                            }
                        }
                    },
                ) {
                    if (youtubePlaylistsBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { renameYouTubePlaylistTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    deleteYouTubePlaylistTarget?.let { playlist ->
        AlertDialog(
            onDismissRequest = { if (!youtubePlaylistsBusy) deleteYouTubePlaylistTarget = null },
            title = { Text(stringResource(R.string.delete_youtube_playlist_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.delete_youtube_playlist_confirmation, playlist.title))
                    deleteYouTubePlaylistError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !youtubePlaylistsBusy,
                    onClick = {
                        onDeleteYouTubePlaylist(playlist.id) { result ->
                            result.onSuccess {
                                if (selectedYouTubePlaylist?.id == playlist.id) {
                                    clearSelectedYouTubePlaylist()
                                }
                                deleteYouTubePlaylistTarget = null
                                deleteYouTubePlaylistError = null
                                Toast.makeText(context, R.string.youtube_playlist_deleted, Toast.LENGTH_SHORT).show()
                            }.onFailure { failure ->
                                deleteYouTubePlaylistError = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                            }
                        }
                    },
                ) {
                    if (youtubePlaylistsBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteYouTubePlaylistTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (showAddVideoUrlDialog) {
        AlertDialog(
            onDismissRequest = { showAddVideoUrlDialog = false },
            title = { Text(stringResource(R.string.add_video_url)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.add_video_url_help), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = videoUrlInput,
                        onValueChange = { videoUrlInput = it.take(2048); videoUrlError = null },
                        label = { Text(stringResource(R.string.video_url_label)) },
                        singleLine = true,
                    )
                    if (videoUrlError != null) Text(videoUrlError.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val video = catalogue.videoFromUrl(videoUrlInput)
                    val playlistId = addVideoPlaylistId
                    if (video == null) {
                        videoUrlError = context.getString(R.string.invalid_video_url)
                    } else if (playlistId == null) {
                        videoUrlError = context.getString(R.string.playlist_no_longer_available)
                    } else {
                        runCatching { repository.addVideo(playlistId, video) }
                            .onSuccess {
                                showAddVideoUrlDialog = false
                                addVideoPlaylistId = null
                                videoUrlError = null
                                refresh++
                            }
                            .onFailure { videoUrlError = it.message ?: context.getString(R.string.action_failed) }
                    }
                }, enabled = videoUrlInput.isNotBlank()) { Text(stringResource(R.string.add_video)) }
            },
            dismissButton = { TextButton(onClick = { showAddVideoUrlDialog = false; addVideoPlaylistId = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (showAddChannelDialog) {
        AlertDialog(
            onDismissRequest = { showAddChannelDialog = false },
            title = { Text(stringResource(R.string.add_channel)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.add_channel_help), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = channelInput,
                        onValueChange = { channelInput = it.take(2048) },
                        label = { Text(stringResource(R.string.channel_url_or_handle)) },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val value = channelInput.trim()
                    if (value.isNotEmpty()) {
                        showAddChannelDialog = false
                        onAddChannel(value)
                    }
                }, enabled = channelInput.isNotBlank()) { Text(stringResource(R.string.add_channel)) }
            },
            dismissButton = { TextButton(onClick = { showAddChannelDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.delete_playlist)) },
            text = { Text(stringResource(R.string.delete_playlist_confirm, target.name)) },
            confirmButton = {
                Button(onClick = {
                    repository.deletePlaylist(target.id)
                    if (selectedId == target.id) selectedId = null
                    deleteTarget = null
                    refresh++
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (confirmHistoryClear) {
        AlertDialog(
            onDismissRequest = { confirmHistoryClear = false },
            title = { Text(stringResource(R.string.clear_history)) },
            text = { Text(stringResource(R.string.clear_history_confirm)) },
            confirmButton = {
                Button(
                    modifier = Modifier.testTag(WATCH_HISTORY_CLEAR_CONFIRM_TEST_TAG),
                    onClick = { repository.clearWatchHistory(); historyQuery = ""; confirmHistoryClear = false; refresh++ },
                ) { Text(stringResource(R.string.clear_history)) }
            },
            dismissButton = { TextButton(onClick = { confirmHistoryClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun LibrarySelectionPane(
    playlist: LocalPlaylist?,
    playlistVideos: List<VideoItem>,
    youtubePlaylist: YouTubePlaylist?,
    youtubePlaylistVideos: List<VideoItem>,
    youtubePlaylistVideosBusy: Boolean,
    youtubePlaylistVideosMessage: String,
    youtubePlaylistContinuation: String?,
    canManageYouTubePlaylistItems: Boolean,
    onRequestRemoveYouTubePlaylistItem: (YouTubePlaylist, VideoItem) -> Unit,
    onMoveYouTubePlaylistItem: (YouTubePlaylist, VideoItem, Int) -> Unit,
    onLoadMoreWatchLater: () -> Unit,
    onCloseYouTubePlaylist: () -> Unit,
    onPlayPlaylist: (List<VideoItem>) -> Unit,
    onAddToQueue: (List<VideoItem>) -> Unit,
    onAddVideoUrl: (String) -> Unit,
    onMoveVideo: (String, VideoItem, Int) -> Unit,
    onRemoveVideo: (String, VideoItem) -> Unit,
    onPlayVideo: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        playlist != null -> LazyColumn(
            modifier = modifier,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column(Modifier.fillMaxWidth()) {
                    Text(playlist.name, style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { onAddVideoUrl(playlist.id) }) { Text(stringResource(R.string.add_video_url)) }
                    if (playlistVideos.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { onPlayPlaylist(playlistVideos) }) { Text(stringResource(R.string.play_all)) }
                            TextButton(onClick = { onAddToQueue(playlistVideos) }) { Text(stringResource(R.string.add_playlist_to_queue)) }
                        }
                    }
                }
            }
            if (playlistVideos.isEmpty()) item {
                Text(stringResource(R.string.playlist_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(playlistVideos.indices.toList(), key = { "${playlist.id}:$it:${playlistVideos[it].id}" }) { index ->
                val video = playlistVideos[index]
                LibraryVideoRow(
                    video = video,
                    onPlay = { onPlayVideo(video) },
                    onMoveUp = { onMoveVideo(playlist.id, video, -1) },
                    onMoveDown = { onMoveVideo(playlist.id, video, 1) },
                    onRemove = { onRemoveVideo(playlist.id, video) },
                )
            }
        }

        youtubePlaylist != null -> LazyColumn(
            modifier = modifier,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(youtubePlaylist.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = onCloseYouTubePlaylist) { Text(stringResource(R.string.close)) }
                    }
                    if (youtubePlaylist.videoCount >= 0) Text(stringResource(R.string.youtube_playlist_video_count, youtubePlaylist.videoCount), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onPlayPlaylist(youtubePlaylistVideos.filter { it.kind != "unavailable" }) }, enabled = youtubePlaylistVideos.any { it.kind != "unavailable" }) {
                            Text(stringResource(R.string.play_all))
                        }
                        TextButton(onClick = { onAddToQueue(youtubePlaylistVideos.filter { it.kind != "unavailable" }) }, enabled = youtubePlaylistVideos.any { it.kind != "unavailable" }) {
                            Text(stringResource(R.string.add_playlist_to_queue))
                        }
                    }
                }
            }
            if (youtubePlaylistVideosBusy) item { androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (youtubePlaylistVideosMessage.isNotBlank()) item {
                Text(youtubePlaylistVideosMessage, color = MaterialTheme.colorScheme.error)
            }
            if (!youtubePlaylistVideosBusy && youtubePlaylistVideos.isEmpty() && youtubePlaylistVideosMessage.isBlank()) item {
                Text(stringResource(R.string.youtube_playlist_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(youtubePlaylistVideos, key = { "youtube-playlist-video:${youtubePlaylist.id}:${it.playlistItemId.ifBlank { it.id }}" }) { video ->
                val canRemove = canManageYouTubePlaylistItems && youtubePlaylist.id.startsWith("PL") && video.playlistItemId.isNotBlank()
                val canMove = canRemove && video.playlistPosition >= 0 && video.kind != "unavailable"
                YouTubePlaylistVideoRow(
                    video,
                    onPlay = { onPlayVideo(video) },
                    onQueue = { onAddToQueue(listOf(video)) },
                    onRemove = if (canRemove) {
                        { onRequestRemoveYouTubePlaylistItem(youtubePlaylist, video) }
                    } else null,
                    onMoveUp = if (canMove && video.playlistPosition > 0) {
                        { onMoveYouTubePlaylistItem(youtubePlaylist, video, video.playlistPosition - 1) }
                    } else null,
                    onMoveDown = if (canMove && video.playlistPosition < youtubePlaylistVideos.lastIndex) {
                        { onMoveYouTubePlaylistItem(youtubePlaylist, video, video.playlistPosition + 1) }
                    } else null,
                )
            }
            if ((youtubePlaylist.id == "WL" || youtubePlaylist.id == "LL") && youtubePlaylistContinuation != null) item {
                TextButton(onClick = onLoadMoreWatchLater, enabled = !youtubePlaylistVideosBusy) {
                    Text(stringResource(if (youtubePlaylistVideosBusy) R.string.loading_youtube_playlists else R.string.load_more))
                }
            }
        }

        else -> Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.select_library_playlist), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LibraryVideoRow(video: VideoItem, onPlay: () -> Unit, onMoveUp: () -> Unit, onMoveDown: () -> Unit, onRemove: () -> Unit) {
    val moveUpDescription = stringResource(R.string.move_video_up_accessibility, video.title)
    val moveDownDescription = stringResource(R.string.move_video_down_accessibility, video.title)
    val removeDescription = stringResource(R.string.remove_video_from_playlist_accessibility, video.title)
    val thumbnailUrl = VideoThumbnailPolicy.resolve(video)
    Card(Modifier.fillMaxWidth().clickable(onClick = onPlay)) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (thumbnailUrl.isNotBlank()) {
                AsyncImage(
                    model = thumbnailUrl,
                    contentDescription = null,
                    modifier = Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
            }
            Column(Modifier.weight(1f)) {
                Text(video.title, style = MaterialTheme.typography.titleSmall)
                if (video.channel.isNotBlank()) Text(video.channel, style = MaterialTheme.typography.bodySmall)
                if (video.duration.isNotBlank() && video.duration != "—") {
                    Text(video.duration, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column {
                TextButton(onClick = onPlay) { Text(stringResource(R.string.play)) }
                IconButton(onClick = onMoveUp) {
                    Icon(painterResource(R.drawable.ic_arrow_upward), contentDescription = moveUpDescription)
                }
                IconButton(onClick = onMoveDown) {
                    Icon(painterResource(R.drawable.ic_arrow_downward), contentDescription = moveDownDescription)
                }
                TextButton(onClick = onRemove, modifier = Modifier.semantics { contentDescription = removeDescription }) { Text(stringResource(R.string.remove)) }
            }
        }
    }
}

@Composable
private fun WatchHistoryRow(entry: WatchHistoryEntry, onPlay: () -> Unit, onRemove: () -> Unit) {
    val thumbnailUrl = VideoThumbnailPolicy.resolve(entry.video)
    val progress = when {
        entry.complete -> 1f
        entry.durationMs > 0 -> (entry.positionMs.toFloat() / entry.durationMs).coerceIn(0f, 1f)
        else -> 0f
    }
    val progressText = when {
        entry.complete -> stringResource(R.string.watched)
        entry.durationMs > 0 -> "${(entry.positionMs * 100 / entry.durationMs).coerceIn(0, 99)}% · ${entry.video.duration}"
        else -> "${entry.positionMs / 1000}s"
    }
    Card(Modifier.fillMaxWidth().clickable(onClick = onPlay)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(128.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = thumbnailUrl,
                        contentDescription = entry.video.title,
                        modifier = Modifier.fillMaxWidth().height(72.dp),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(Modifier.fillMaxWidth().height(72.dp).background(MaterialTheme.colorScheme.surfaceVariant))
                }
                if (entry.durationMs > 0 || entry.complete) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(entry.video.title, style = MaterialTheme.typography.titleSmall)
                if (entry.video.channel.isNotBlank()) Text(entry.video.channel, style = MaterialTheme.typography.bodySmall)
                Text(progressText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(
                modifier = Modifier.testTag("watch-history-remove-${entry.video.id}"),
                onClick = onRemove,
            ) { Text(stringResource(R.string.remove)) }
        }
    }
}

@Composable
private fun YouTubePlaylistVideoRow(
    video: VideoItem,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onRemove: (() -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    val unavailable = video.kind == "unavailable"
    val thumbnailUrl = if (unavailable) "" else VideoThumbnailPolicy.resolve(video)
    Card(Modifier.fillMaxWidth().then(if (unavailable) Modifier else Modifier.clickable(onClick = onPlay))) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!unavailable) {
                if (thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = thumbnailUrl,
                        contentDescription = null,
                        modifier = Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(video.title.ifBlank { stringResource(R.string.video_unavailable) }, style = MaterialTheme.typography.titleSmall)
                if (unavailable) Text(stringResource(R.string.video_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    if (video.channel.isNotBlank()) Text(video.channel, style = MaterialTheme.typography.bodySmall)
                    if (video.duration.isNotBlank() && video.duration != "—") {
                        Text(video.duration, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (unavailable) {
                Column {
                    Text(stringResource(R.string.video_unavailable), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    onRemove?.let { TextButton(onClick = it) { Text(stringResource(R.string.remove)) } }
                }
            } else {
                Column {
                    if (onMoveUp != null || onMoveDown != null) {
                        Row {
                            onMoveUp?.let {
                                TextButton(onClick = it) {
                                    Icon(painterResource(R.drawable.ic_arrow_upward), contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.move_up))
                                }
                            }
                            onMoveDown?.let {
                                TextButton(onClick = it) {
                                    Icon(painterResource(R.drawable.ic_arrow_downward), contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.move_down))
                                }
                            }
                        }
                    }
                    TextButton(onClick = onPlay) { Text(stringResource(R.string.play)) }
                    TextButton(onClick = onQueue) { Text(stringResource(R.string.add_to_queue)) }
                    onRemove?.let { TextButton(onClick = it) { Text(stringResource(R.string.remove)) } }
                }
            }
        }
    }
}

internal const val LIBRARY_LIST_TEST_TAG = "lowtube-library-list"
internal const val LIBRARY_DETAIL_PANE_TEST_TAG = "lowtube-library-detail-pane"
internal const val LIBRARY_LIKED_VIDEOS_TEST_TAG = "lowtube-library-liked-videos"
internal const val WATCH_HISTORY_PAUSE_TEST_TAG = "lowtube-watch-history-pause"
internal const val WATCH_HISTORY_SEARCH_TEST_TAG = "lowtube-watch-history-search"
internal const val WATCH_HISTORY_CLEAR_ACTION_TEST_TAG = "lowtube-watch-history-clear-action"
internal const val WATCH_HISTORY_CLEAR_CONFIRM_TEST_TAG = "lowtube-watch-history-clear-confirm"
