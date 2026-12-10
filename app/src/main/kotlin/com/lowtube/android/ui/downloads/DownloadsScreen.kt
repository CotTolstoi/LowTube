package com.lowtube.android.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.lowtube.android.R
import com.lowtube.android.data.DownloadRepository
import com.lowtube.android.model.DownloadRecord
import com.lowtube.android.model.DownloadStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val DOWNLOADS_GRID_TEST_TAG = "downloads-adaptive-grid"

internal fun filterDownloadRecords(
    records: List<DownloadRecord>,
    statusFilter: String,
    mediaFilter: String,
): List<DownloadRecord> = records.filter { record ->
    val matchesStatus = when (statusFilter) {
        "active" -> record.status == DownloadStatus.PENDING ||
            record.status == DownloadStatus.RUNNING ||
            record.status == DownloadStatus.PAUSED
        "completed" -> record.status == DownloadStatus.SUCCESSFUL
        "failed" -> record.status == DownloadStatus.FAILED ||
            record.status == DownloadStatus.CANCELLED
        else -> true
    }
    val matchesMedia = when (mediaFilter) {
        "video" -> record.mimeType.startsWith("video/", ignoreCase = true)
        "audio" -> record.mimeType.startsWith("audio/", ignoreCase = true)
        else -> true
    }
    matchesStatus && matchesMedia
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen(
    repository: DownloadRepository,
    onBack: () -> Unit,
    onRetry: (Long) -> Unit,
    retryingIds: Set<Long> = emptySet(),
    onPlayInLowTube: (Long) -> Unit = {},
    onOpen: (Long) -> Unit,
    onAddToQueue: (Long) -> Unit = {},
    onPlayNext: (Long) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var loadFailed by remember(repository) { mutableStateOf(false) }
    var resumeChecked by remember(repository) { mutableStateOf(false) }
    var statusFilter by rememberSaveable { mutableStateOf("all") }
    var mediaFilter by rememberSaveable { mutableStateOf("all") }
    var confirmClearCompleted by remember { mutableStateOf(false) }
    val loadedRecords by produceState<List<DownloadRecord>?>(null, repository, refresh) {
        try {
            val records = withContext(Dispatchers.IO) {
                repository.records().also {
                    if (!resumeChecked) repository.resumePending()
                }
            }
            resumeChecked = true
            value = records
            loadFailed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    val records = loadedRecords.orEmpty()
    val filteredRecords = remember(records, statusFilter, mediaFilter) {
        filterDownloadRecords(records, statusFilter, mediaFilter)
    }
    val hasCompletedDownloads = records.any { it.status == DownloadStatus.SUCCESSFUL }
    LaunchedEffect(retryingIds) { refresh++ }
    val hasActiveDownloads = records.any { it.status == DownloadStatus.PENDING || it.status == DownloadStatus.RUNNING }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (loadedRecords != null || loadFailed) refresh++
    }
    LaunchedEffect(lifecycle, hasActiveDownloads, loadFailed) {
        if (hasActiveDownloads && !loadFailed) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(1_500)
                    refresh++
                }
            }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.downloads)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.back)) } },
                actions = {
                    if (hasCompletedDownloads) {
                        TextButton(onClick = { confirmClearCompleted = true }) {
                            Text(stringResource(R.string.clear_completed_downloads))
                        }
                    }
                    TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.refresh)) }
                },
            )
        },
    ) { padding ->
        if (loadFailed) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) {
                Text(stringResource(R.string.downloads_read_failed), color = MaterialTheme.colorScheme.error)
                Button(onClick = { refresh++ }) { Text(stringResource(R.string.retry)) }
            }
        } else if (loadedRecords == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(padding))
        } else if (records.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) {
                Text(stringResource(R.string.downloads_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        "all" to R.string.filter_all,
                        "active" to R.string.download_filter_active,
                        "completed" to R.string.download_filter_completed,
                        "failed" to R.string.download_filter_failed,
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = statusFilter == value,
                            onClick = { statusFilter = value },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        "all" to R.string.download_filter_all_media,
                        "video" to R.string.download_video,
                        "audio" to R.string.download_filter_audio,
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = mediaFilter == value,
                            onClick = { mediaFilter = value },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
                if (filteredRecords.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.downloads_filtered_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 360.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag(DOWNLOADS_GRID_TEST_TAG),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(filteredRecords, key = { it.id }) { record ->
                            DownloadRow(
                                record,
                                modifier = Modifier.testTag("download-entry-${record.id}"),
                                onRemove = {
                                    if (record.status == DownloadStatus.RUNNING || record.status == DownloadStatus.PENDING) repository.cancel(record.id)
                                    else repository.remove(record.id)
                                    refresh++
                                },
                                retrying = record.id in retryingIds,
                                onPlayInLowTube = { onPlayInLowTube(record.id) },
                                onOpen = { onOpen(record.id) },
                                onRetry = { onRetry(record.id) },
                                onAddToQueue = { onAddToQueue(record.id) },
                                onPlayNext = { onPlayNext(record.id) },
                            )
                        }
                    }
                }
            }
        }
    }
    if (confirmClearCompleted) {
        AlertDialog(
            onDismissRequest = { confirmClearCompleted = false },
            title = { Text(stringResource(R.string.clear_completed_downloads)) },
            text = { Text(stringResource(R.string.clear_completed_downloads_confirm)) },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { repository.clearCompleted(deleteFiles = false) }
                        confirmClearCompleted = false
                        refresh++
                    }
                }) { Text(stringResource(R.string.clear_completed_downloads)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearCompleted = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadRow(
    record: DownloadRecord,
    retrying: Boolean,
    modifier: Modifier = Modifier,
    onPlayInLowTube: () -> Unit = {},
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
    onAddToQueue: () -> Unit = {},
    onPlayNext: () -> Unit = {},
) {
    val status = when (record.status) {
        DownloadStatus.PENDING -> stringResource(R.string.download_pending)
        DownloadStatus.RUNNING -> stringResource(R.string.download_running)
        DownloadStatus.PAUSED -> stringResource(R.string.download_paused)
        DownloadStatus.SUCCESSFUL -> stringResource(R.string.download_complete)
        DownloadStatus.CANCELLED -> stringResource(R.string.download_cancelled)
        else -> stringResource(R.string.download_failed)
    }
    val format = when (record.mimeType) {
        "video/mp4" -> stringResource(R.string.download_format_video_mp4)
        "video/webm" -> stringResource(R.string.download_format_video_webm)
        "audio/mp4" -> stringResource(R.string.download_format_audio_m4a)
        "audio/webm" -> stringResource(R.string.download_format_audio_webm)
        "audio/mpeg" -> stringResource(R.string.download_format_audio_mp3)
        else -> record.mimeType
    }
    val progress = if (record.totalBytes > 0) record.downloadedBytes.toFloat() / record.totalBytes.toFloat() else null
    val isPlayableMedia = record.mimeType.startsWith("video/", ignoreCase = true) ||
        record.mimeType.startsWith("audio/", ignoreCase = true)
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(112.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    if (record.thumbnailUrl.isNotBlank()) {
                        AsyncImage(
                            model = record.thumbnailUrl,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(record.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                    Text(format, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (progress != null && record.status != DownloadStatus.SUCCESSFUL) {
                val boundedProgress = progress.coerceIn(0f, 1f)
                val percentage = (boundedProgress * 100).toInt()
                LinearProgressIndicator(progress = { boundedProgress }, modifier = Modifier.fillMaxWidth())
                Text(
                    "$percentage% • ${formatBytes(record.downloadedBytes)} / ${formatBytes(record.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (record.status == DownloadStatus.RUNNING || record.status == DownloadStatus.PENDING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (record.status == DownloadStatus.FAILED) {
                Text(stringResource(R.string.download_error_code, record.reason), style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (record.status == DownloadStatus.SUCCESSFUL) {
                    if (isPlayableMedia) {
                        TextButton(onClick = onPlayInLowTube) { Text(stringResource(R.string.play_download_in_lowtube)) }
                        TextButton(onClick = onAddToQueue) { Text(stringResource(R.string.add_to_queue)) }
                        TextButton(onClick = onPlayNext) { Text(stringResource(R.string.play_next)) }
                    }
                    TextButton(onClick = onOpen) { Text(stringResource(R.string.open_download)) }
                }
                if (record.status == DownloadStatus.FAILED || record.status == DownloadStatus.CANCELLED || record.status == DownloadStatus.PAUSED) {
                    TextButton(onClick = onRetry, enabled = !retrying) { Text(stringResource(R.string.retry)) }
                }
                TextButton(onClick = onRemove) {
                    Text(stringResource(if (record.status == DownloadStatus.SUCCESSFUL || record.status == DownloadStatus.FAILED || record.status == DownloadStatus.CANCELLED || record.status == DownloadStatus.PAUSED) R.string.remove else R.string.cancel_download))
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    if (safeBytes < 1024L) return "$safeBytes B"
    val units = arrayOf("KiB", "MiB", "GiB", "TiB", "PiB", "EiB")
    var scaled = safeBytes.toDouble()
    var unitIndex = -1
    do {
        scaled /= 1024.0
        unitIndex++
    } while (scaled >= 1024.0 && unitIndex < units.lastIndex)
    return String.format(java.util.Locale.ROOT, "%.1f %s", scaled, units[unitIndex])
}
