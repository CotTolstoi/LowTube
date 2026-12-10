package com.lowtube.android.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.lowtube.android.R
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.ui.main.VideoThumbnailPolicy

internal const val QUEUE_GRID_TEST_TAG = "queue-adaptive-grid"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    repository: LocalLibraryRepository,
    refreshRevision: Int,
    onBack: () -> Unit,
    onPlay: (QueueEntry) -> Unit,
    onExpandPlaylist: (QueueEntry) -> Unit,
    expandingPlaylistRowId: Long?,
    autoNext: Boolean,
    onAutoNextChanged: (Boolean) -> Unit,
    onQueueChanged: () -> Unit = {},
) {
    var refresh by remember(refreshRevision) { mutableIntStateOf(refreshRevision) }
    val entries = remember(refresh) { repository.queue() }
    var confirmClear by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.watch_queue)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.back)) } },
                actions = { if (entries.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.clear_queue)) } },
            )
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.automatically_play_next),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    Switch(checked = autoNext, onCheckedChange = onAutoNextChanged)
                }
                Text(stringResource(R.string.queue_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 360.dp),
                modifier = Modifier.fillMaxSize().padding(padding).testTag(QUEUE_GRID_TEST_TAG),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "auto-next", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.automatically_play_next),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                        )
                        Switch(checked = autoNext, onCheckedChange = onAutoNextChanged)
                    }
                }
                itemsIndexed(entries, key = { _, entry -> entry.rowId }, contentType = { _, _ -> "queue-entry" }) { index, entry ->
                    QueueRow(
                        entry = entry,
                        canPlayNext = index > 0 && entry.video.kind != "playlist",
                        onPlay = { onPlay(entry) },
                        onPlayNext = {
                            if (repository.moveQueueEntryToTop(entry.rowId)) {
                                refresh++
                                onQueueChanged()
                            }
                        },
                        onExpandPlaylist = { onExpandPlaylist(entry) },
                        expanding = expandingPlaylistRowId == entry.rowId,
                        onMoveUp = {
                            repository.moveQueueEntry(entry.rowId, -1)
                            refresh++
                            onQueueChanged()
                        },
                        onMoveDown = {
                            repository.moveQueueEntry(entry.rowId, 1)
                            refresh++
                            onQueueChanged()
                        },
                        onRemove = {
                            if (repository.removeQueueEntry(entry.rowId)) {
                                refresh++
                                onQueueChanged()
                            }
                        },
                    )
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.clear_queue)) },
            text = { Text(stringResource(R.string.clear_queue_confirm)) },
            confirmButton = {
                Button(onClick = {
                    repository.clearQueue()
                    confirmClear = false
                    refresh++
                    onQueueChanged()
                }) { Text(stringResource(R.string.clear_queue)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueRow(
    entry: QueueEntry,
    canPlayNext: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onExpandPlaylist: () -> Unit,
    expanding: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val thumbnailUrl = VideoThumbnailPolicy.resolve(entry.video)
    val badge = when (entry.video.kind) {
        "shorts" -> stringResource(R.string.filter_shorts)
        "live" -> stringResource(R.string.filter_live)
        "playlist" -> null
        else -> entry.video.duration.takeIf { it.isNotBlank() && it != "—" }
    }
    Card(Modifier.fillMaxWidth().testTag("queue-entry-${entry.rowId}")) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    if (thumbnailUrl.isNotBlank()) {
                        AsyncImage(
                            model = thumbnailUrl,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    if (!badge.isNullOrBlank()) {
                        Text(
                            text = badge,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.78f))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(entry.video.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                    val detail = if (entry.video.kind == "playlist") stringResource(R.string.playlist) else entry.video.channel
                    if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (entry.video.kind != "playlist") TextButton(onClick = onPlay) { Text(stringResource(R.string.play)) }
                else TextButton(onClick = onExpandPlaylist, enabled = !expanding) {
                    Text(stringResource(if (expanding) R.string.expanding_playlist else R.string.load_playlist_page))
                }
                if (canPlayNext) {
                    TextButton(onClick = onPlayNext) {
                        Icon(painterResource(R.drawable.ic_playlist_play), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.play_next))
                    }
                }
                IconButton(onClick = onMoveUp) {
                    Icon(painterResource(R.drawable.ic_arrow_upward), contentDescription = stringResource(R.string.move_up))
                }
                IconButton(onClick = onMoveDown) {
                    Icon(painterResource(R.drawable.ic_arrow_downward), contentDescription = stringResource(R.string.move_down))
                }
                TextButton(onClick = onRemove) { Text(stringResource(R.string.remove)) }
            }
        }
    }
}
