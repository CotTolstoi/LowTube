package com.lowtube.android.ui.main

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.lowtube.android.AppLocale
import com.lowtube.android.R
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.LocalSubscriptionFeedRepository
import com.lowtube.android.data.SubscriptionFeedCooldownException
import com.lowtube.android.model.SavedChannel
import com.lowtube.android.model.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val SUBSCRIPTIONS_CHANNEL_FILTER_TEST_TAG = "subscriptions-channel-filter"
internal const val SUBSCRIPTIONS_CATEGORY_FILTER_TEST_TAG = "subscriptions-category-filter"
internal const val SUBSCRIPTIONS_FEED_GRID_TEST_TAG = "subscriptions-adaptive-grid"
internal const val PROFILE_TWO_PANE_TEST_TAG = "profile-two-pane"
internal const val PROFILE_ACCOUNT_PANE_TEST_TAG = "profile-account-pane"
internal const val PROFILE_HISTORY_PANE_TEST_TAG = "profile-history-pane"

internal fun filterSubscriptionsFeed(
    videos: List<VideoItem>,
    selectedChannel: String,
    selectedCategory: String,
    selectedKind: String,
    categoryByChannel: Map<String, String>,
): List<VideoItem> = videos.filter {
    (selectedChannel.isBlank() || it.channelId == selectedChannel) &&
        (selectedCategory.isBlank() || categoryByChannel[it.channelId] == selectedCategory) &&
        (selectedKind == "all" || it.kind == selectedKind)
}

@Composable
internal fun SubscriptionsTab(
    repository: LocalLibraryRepository,
    accountEmail: String,
    refreshRevision: Int,
    feedRefreshPreset: Int = 1,
    youtubeSyncBusy: Boolean,
    youtubeSyncMessage: String,
    onSyncYouTubeSubscriptions: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenSearch: () -> Unit,
    onAddChannel: (String) -> Unit,
    onBrowseChannel: (String) -> Unit,
    onPlay: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
    onPlayShorts: (VideoItem, List<VideoItem>, String?, Boolean, String, String, String) -> Unit = { video, _, _, _, _, _, _ ->
        onPlay(video)
    },
    onAddToQueue: (VideoItem) -> Unit = {},
    onPlayNext: ((VideoItem) -> Unit)? = null,
    onDownload: (VideoItem) -> Unit = {},
    onSave: (VideoItem) -> Unit = {},
    onToggleFollow: (VideoItem) -> Boolean = { false },
    isFollowing: (String) -> Boolean = { true },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedRepository = remember(repository, context) {
        LocalSubscriptionFeedRepository(repository, InnerTubeSearchRepository(context.applicationContext))
    }
    var localRevision by remember { mutableIntStateOf(0) }
    val revision = refreshRevision + localRevision
    val channels = remember(repository, revision, accountEmail) { repository.channels(accountEmail) }
    val channelIds = remember(channels) { channels.mapTo(HashSet()) { it.id } }
    val categories = remember(channels) { channels.map { it.category.trim() }.filter(String::isNotEmpty).distinct().sortedBy(String::lowercase) }
    val categoryByChannel = remember(channels) { channels.associate { it.id to it.category.trim() } }
    val videos = remember(feedRepository, revision, channelIds, accountEmail) { feedRepository.cached(accountEmail).filter { it.channelId in channelIds } }
    val channelAvatarById = remember(videos) {
        videos.asSequence().filter { it.channelAvatarUrl.isNotBlank() }
            .associate { it.channelId to it.channelAvatarUrl }
    }
    var selectedChannel by rememberSaveable(accountEmail) { mutableStateOf("") }
    var selectedCategory by rememberSaveable(accountEmail) { mutableStateOf("") }
    var selectedKind by rememberSaveable { mutableStateOf("all") }
    var addChannelDialog by remember { mutableStateOf(false) }
    var channelInput by remember { mutableStateOf("") }
    var categoryTarget by remember(accountEmail) { mutableStateOf<SavedChannel?>(null) }
    var categoryInput by remember { mutableStateOf("") }
    var removeChannelTarget by remember(accountEmail) { mutableStateOf<SavedChannel?>(null) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }
    var refreshMessage by remember { mutableStateOf<String?>(null) }
    var refreshFailed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(channelIds, categories, categoryByChannel) {
        if (selectedChannel !in channelIds) selectedChannel = ""
        if (selectedCategory !in categories) selectedCategory = ""
        if (selectedChannel.isNotBlank() && selectedCategory.isNotBlank() &&
            categoryByChannel[selectedChannel] != selectedCategory
        ) selectedChannel = ""
        if (categoryTarget?.id !in channelIds) categoryTarget = null
    }
    LaunchedEffect(accountEmail) {
        refreshJob?.cancel()
        refreshJob = null
        refreshMessage = null
        refreshFailed = null
    }
    val visibleVideos = remember(videos, selectedChannel, selectedCategory, selectedKind, categoryByChannel) {
        filterSubscriptionsFeed(videos, selectedChannel, selectedCategory, selectedKind, categoryByChannel)
    }
    fun saveChannelCategory(channel: SavedChannel, category: String) {
        runCatching { repository.setChannelCategory(channel.id, category, accountEmail) }
            .onSuccess {
                localRevision++
                selectedCategory = ""
                categoryTarget = null
                Toast.makeText(context, R.string.channel_category_saved, Toast.LENGTH_SHORT).show()
            }
            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.subscription_feed), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { channelInput = ""; addChannelDialog = true }) {
                Text(stringResource(R.string.add_channel))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                modifier = Modifier.weight(1f),
                enabled = !youtubeSyncBusy,
                onClick = if (accountEmail.isBlank()) onOpenProfile else onSyncYouTubeSubscriptions,
            ) {
                if (youtubeSyncBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text(stringResource(if (accountEmail.isBlank()) R.string.connect_youtube_account else R.string.sync_youtube_subscriptions))
            }
            Button(
                modifier = Modifier.weight(1f),
                enabled = refreshJob?.isActive != true && channels.isNotEmpty(),
                onClick = {
                    refreshMessage = null
                    refreshFailed = null
                    refreshJob = scope.launch {
                        try {
                            val result = feedRepository.refreshBatch(AppLocale.language(context), feedRefreshPreset, accountEmail)
                            refreshMessage = context.getString(
                                R.string.feed_refresh_summary,
                                result.refreshedChannels,
                                result.failedChannels.size,
                                result.remainingChannels,
                                result.browseFallbackChannels,
                            )
                            if (result.retryInSeconds > 0) {
                                refreshFailed = context.getString(R.string.feed_refresh_paused, result.retryInSeconds)
                            }
                            localRevision++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (paused: SubscriptionFeedCooldownException) {
                            refreshFailed = context.getString(R.string.feed_refresh_paused, paused.seconds)
                        } catch (_: Exception) {
                            refreshFailed = context.getString(R.string.feed_refresh_failed)
                        } finally {
                            refreshJob = null
                        }
                    }
                },
            ) {
                if (refreshJob?.isActive == true) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text(stringResource(R.string.refresh_feed))
            }
            if (refreshJob?.isActive == true) {
                TextButton(onClick = { refreshJob?.cancel() }) { Text(stringResource(R.string.cancel)) }
            }
        }
        if (accountEmail.isBlank()) {
            Text(stringResource(R.string.youtube_account_required), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (youtubeSyncMessage.isNotBlank()) {
            Text(youtubeSyncMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        refreshMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        refreshFailed?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        LazyRow(
            Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag(SUBSCRIPTIONS_CHANNEL_FILTER_TEST_TAG),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                FilterChip(
                    selected = selectedChannel.isBlank(),
                    onClick = { selectedChannel = "" },
                    label = { Text(stringResource(R.string.all_channels)) },
                )
            }
            items(channels, key = { it.id }) { channel ->
                FilterChip(
                    selected = selectedChannel == channel.id,
                    onClick = {
                        selectedChannel = if (selectedChannel == channel.id) "" else channel.id
                        if (selectedChannel.isNotBlank() && selectedCategory.isNotBlank() &&
                            categoryByChannel[channel.id] != selectedCategory
                        ) selectedCategory = ""
                    },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val avatar = channelAvatarById[channel.id]
                            if (avatar.isNullOrBlank()) {
                                Box(
                                    Modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(channel.title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "•", style = MaterialTheme.typography.labelSmall)
                                }
                            } else {
                                AsyncImage(
                                    model = avatar,
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp).clip(CircleShape),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                            Text(channel.title.ifBlank { channel.id }, maxLines = 1)
                        }
                    },
                )
            }
        }
        val selectedCategoryChannel = channels.firstOrNull { it.id == selectedChannel }
        if (selectedCategoryChannel != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    categoryInput = selectedCategoryChannel.category
                    categoryTarget = selectedCategoryChannel
                }) { Text(stringResource(R.string.edit_channel_category)) }
                if (!selectedCategoryChannel.fromYouTubeAccount) {
                    TextButton(onClick = { removeChannelTarget = selectedCategoryChannel }) {
                        Text(stringResource(R.string.remove_local_channel))
                    }
                }
            }
        }
        if (categories.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag(SUBSCRIPTIONS_CATEGORY_FILTER_TEST_TAG),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilterChip(
                        selected = selectedCategory.isBlank(),
                        onClick = { selectedCategory = "" },
                        label = { Text(stringResource(R.string.all_categories)) },
                    )
                }
                items(categories, key = { it }) { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = {
                            selectedCategory = if (selectedCategory == category) "" else category
                            if (selectedChannel.isNotBlank() && selectedCategory.isNotBlank() &&
                                categoryByChannel[selectedChannel] != selectedCategory
                            ) selectedChannel = ""
                        },
                        label = { Text(category, maxLines = 1) },
                    )
                }
            }
        }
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
                    selected = selectedKind == kind,
                    onClick = { selectedKind = kind },
                    label = { Text(stringResource(label)) },
                )
            }
        }

        if (channels.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(stringResource(R.string.subscriptions_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onOpenSearch, modifier = Modifier.padding(top = 12.dp)) {
                    Text(stringResource(R.string.find_channels))
                }
                TextButton(onClick = { channelInput = ""; addChannelDialog = true }) {
                    Text(stringResource(R.string.add_channel))
                }
            }
        } else if (videos.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.subscription_feed_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (visibleVideos.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.subscription_feed_filtered_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 360.dp),
                modifier = Modifier.fillMaxSize().testTag(SUBSCRIPTIONS_FEED_GRID_TEST_TAG),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(visibleVideos, key = { it.channelId + ":" + it.id }) { video ->
                    val cardItem = if (video.channelAvatarUrl.isNotBlank()) {
                        video
                    } else {
                        video.copy(channelAvatarUrl = channelAvatarById[video.channelId].orEmpty())
                    }
                    VideoCard(
                        item = cardItem,
                        isFollowing = isFollowing(cardItem.channelId),
                        onQueue = { onAddToQueue(cardItem) },
                        onPlayNext = onPlayNext?.let { callback -> { callback(cardItem) } },
                        onDownload = { onDownload(cardItem) },
                        onSave = { onSave(cardItem) },
                        onToggleFollow = { onToggleFollow(cardItem) },
                        onChannelClick = {
                            if (cardItem.channelId.isNotBlank()) {
                                onBrowseChannel("https://www.youtube.com/channel/${cardItem.channelId}")
                            }
                        },
                        onShare = { shareVideoItem(context, cardItem) },
                        onPlayShorts = { onPlayShorts(cardItem, visibleVideos, null, false, "", "", "") },
                        onClick = { onPlay(cardItem) },
                    )
                }
            }
        }
    }

    if (addChannelDialog) {
        AlertDialog(
            onDismissRequest = { addChannelDialog = false },
            title = { Text(stringResource(R.string.add_channel)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.add_channel_help))
                    OutlinedTextField(
                        value = channelInput,
                        onValueChange = { channelInput = it },
                        label = { Text(stringResource(R.string.channel_url_or_handle)) },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = channelInput.isNotBlank(),
                    onClick = { val input = channelInput.trim(); addChannelDialog = false; onAddChannel(input) },
                ) { Text(stringResource(R.string.add_channel)) }
            },
            dismissButton = { TextButton(onClick = { addChannelDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    categoryTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { categoryTarget = null },
            title = { Text(stringResource(R.string.category_for_channel, target.title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.channel_category_hint))
                    OutlinedTextField(
                        value = categoryInput,
                        onValueChange = { categoryInput = it.take(64) },
                        label = { Text(stringResource(R.string.category_name)) },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    saveChannelCategory(target, categoryInput)
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { saveChannelCategory(target, "") }) { Text(stringResource(R.string.remove_category)) }
                    TextButton(onClick = { categoryTarget = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    removeChannelTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeChannelTarget = null },
            title = { Text(stringResource(R.string.remove_local_channel_title)) },
            text = { Text(stringResource(R.string.remove_local_channel_confirmation, target.title)) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { repository.unfollow(target.id) }
                        .onSuccess {
                            localRevision++
                            selectedChannel = ""
                            removeChannelTarget = null
                            Toast.makeText(context, R.string.local_channel_removed, Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                }) { Text(stringResource(R.string.remove_local_channel)) }
            },
            dismissButton = {
                TextButton(onClick = { removeChannelTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfileTab(
    accountName: String,
    accountEmail: String,
    accountAvatarUrl: String = "",
    accountMessage: String,
    browserSessionConnected: Boolean = false,
    googleSignInConfigured: Boolean = false,
    signInBusy: Boolean,
    youtubeHistoryItems: List<VideoItem> = emptyList(),
    youtubeHistoryBusy: Boolean = false,
    youtubeHistoryMessage: String = "",
    youtubeHistoryHasMore: Boolean = false,
    onLoadYouTubeHistory: (Boolean) -> Unit = {},
    onPlayHistoryVideo: (VideoItem) -> Unit = {},
    onSignIn: () -> Unit,
    onImportYouTubeBrowserSession: () -> Unit = {},
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenLibrary: (() -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    onOpenDownloads: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val accountConnected = accountEmail.isNotBlank() || browserSessionConnected
    var showBrowserSessionGuide by remember { mutableStateOf(false) }
    var youtubeHistoryQuery by rememberSaveable(accountEmail, browserSessionConnected) { mutableStateOf("") }
    val trimmedHistoryQuery = youtubeHistoryQuery.trim()
    val filteredYouTubeHistory = remember(youtubeHistoryItems, trimmedHistoryQuery) {
        if (trimmedHistoryQuery.isEmpty()) youtubeHistoryItems
        else youtubeHistoryItems.filter { video ->
            video.title.contains(trimmedHistoryQuery, ignoreCase = true) ||
                video.channel.contains(trimmedHistoryQuery, ignoreCase = true)
        }
    }
    val accountCard: @Composable () -> Unit = {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.google_account), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(if (browserSessionConnected) R.string.account_browser_session_name else R.string.account_guest),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        stringResource(
                            if (browserSessionConnected) R.string.account_browser_session_help
                            else R.string.account_browser_auto_login_hint,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (accountMessage.isNotBlank()) {
                        Text(accountMessage, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(context.getString(R.string.google_account), accountMessage))
                            Toast.makeText(context, R.string.account_message_copied, Toast.LENGTH_SHORT).show()
                        }) { Text(stringResource(R.string.copy_account_message)) }
                    }
                    Button(enabled = !signInBusy, onClick = onImportYouTubeBrowserSession) {
                        if (signInBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text(stringResource(R.string.account_browser_session_import))
                    }
                    TextButton(enabled = !signInBusy, onClick = { showBrowserSessionGuide = true }) {
                        Text(stringResource(R.string.account_browser_session_how_to))
                    }
                    if (accountEmail.isNotBlank() || browserSessionConnected) TextButton(onClick = onSignOut) {
                        Text(stringResource(R.string.account_sign_out))
                    }
                }
            }
    }
    val historyCard: @Composable () -> Unit = {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.youtube_history_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.youtube_history_experimental), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!accountConnected) {
                        Text(stringResource(R.string.youtube_history_sign_in_required), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = accountConnected && !youtubeHistoryBusy, onClick = { onLoadYouTubeHistory(true) }) {
                            if (youtubeHistoryBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Text(stringResource(R.string.youtube_history_refresh))
                        }
                        if (youtubeHistoryHasMore) {
                            TextButton(enabled = !youtubeHistoryBusy, onClick = { onLoadYouTubeHistory(false) }) {
                                Text(stringResource(R.string.load_more))
                            }
                        }
                    }
                    if (youtubeHistoryMessage.isNotBlank()) {
                        Text(youtubeHistoryMessage, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (youtubeHistoryItems.isNotEmpty() || youtubeHistoryQuery.isNotBlank()) {
                        OutlinedTextField(
                            value = youtubeHistoryQuery,
                            onValueChange = { youtubeHistoryQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text(stringResource(R.string.search_history_hint)) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_nav_search),
                                    contentDescription = null,
                                )
                            },
                            trailingIcon = if (youtubeHistoryQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { youtubeHistoryQuery = "" }) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_close),
                                            contentDescription = stringResource(R.string.clear_search),
                                        )
                                    }
                                }
                            } else null,
                        )
                    }
                    if (youtubeHistoryItems.isNotEmpty() && filteredYouTubeHistory.isEmpty()) {
                        Text(
                            stringResource(R.string.youtube_history_search_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (filteredYouTubeHistory.isNotEmpty()) {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                            items(filteredYouTubeHistory, key = { "youtube-history:${it.kind}:${it.id}" }) { video ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AsyncImage(
                                        model = video.thumbnailUrl,
                                        contentDescription = null,
                                        modifier = Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop,
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(video.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                        if (video.channel.isNotBlank()) Text(video.channel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(video.published, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    TextButton(onClick = { onPlayHistoryVideo(video) }) { Text(stringResource(R.string.play)) }
                                }
                            }
                        }
                    }
                }
            }
    }
    val youQuickLinksCard: (@Composable () -> Unit)? = if (onOpenLibrary != null || onOpenQueue != null || onOpenDownloads != null) {
        {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.library_quick_access), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        onOpenLibrary?.let { openLibrary ->
                            TextButton(onClick = openLibrary) { Text(stringResource(R.string.library)) }
                        }
                        onOpenQueue?.let { openQueue ->
                            TextButton(onClick = openQueue) { Text(stringResource(R.string.watch_queue)) }
                        }
                        onOpenDownloads?.let { openDownloads ->
                            TextButton(onClick = openDownloads) { Text(stringResource(R.string.downloads)) }
                        }
                    }
                }
            }
        }
    } else null
    val supportedLinksCard: @Composable () -> Unit = {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.supported_links), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.supported_links_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(
                        onClick = {
                            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS
                            } else {
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                            }
                            val intent = Intent(action, Uri.fromParts("package", context.packageName, null))
                            runCatching { context.startActivity(intent) }
                                .onFailure { Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show() }
                        },
                    ) { Text(stringResource(R.string.open_link_settings)) }
                }
            }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (maxWidth >= 800.dp) {
            Row(
                Modifier.width(maxWidth.coerceAtMost(1280.dp))
                    .fillMaxHeight()
                    .align(Alignment.TopCenter)
                    .padding(16.dp)
                    .testTag(PROFILE_TWO_PANE_TEST_TAG),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
                        .testTag(PROFILE_ACCOUNT_PANE_TEST_TAG),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    accountCard()
                    youQuickLinksCard?.invoke()
                    supportedLinksCard()
                }
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
                        .testTag(PROFILE_HISTORY_PANE_TEST_TAG),
                ) {
                    historyCard()
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize()
                    .align(Alignment.TopCenter).padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { accountCard() }
                if (youQuickLinksCard != null) item { youQuickLinksCard() }
                item { historyCard() }
                item { supportedLinksCard() }
            }
        }
    }
    if (showBrowserSessionGuide) {
        AlertDialog(
            onDismissRequest = { showBrowserSessionGuide = false },
            title = { Text(stringResource(R.string.account_browser_session_guide_title)) },
            text = { Text(stringResource(R.string.account_browser_session_guide_body)) },
            confirmButton = {
                TextButton(
                    enabled = !signInBusy,
                    onClick = {
                        showBrowserSessionGuide = false
                        onImportYouTubeBrowserSession()
                    },
                ) { Text(stringResource(R.string.account_browser_session_import)) }
            },
            dismissButton = {
                TextButton(onClick = { showBrowserSessionGuide = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
