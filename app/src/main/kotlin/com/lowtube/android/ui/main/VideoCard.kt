package com.lowtube.android.ui.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import com.lowtube.android.R
import com.lowtube.android.model.VideoItem
import java.text.NumberFormat
import java.util.Locale

internal fun resolveVideoCardAction(
    item: VideoItem,
    onClick: (() -> Unit)?,
    onPlayShorts: (() -> Unit)?,
): (() -> Unit)? = when {
    item.kind == "unavailable" -> null
    item.kind == "shorts" && onPlayShorts != null -> onPlayShorts
    else -> onClick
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
    onPlayNext: (() -> Unit)? = null,
    onPlayShorts: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val thumbnailUrl = VideoThumbnailPolicy.resolve(item)
    val channelResult = item.kind == "channel"
    val unavailable = item.kind == "unavailable"
    val effectiveClick = resolveVideoCardAction(item, onClick, onPlayShorts)
    var followed by remember(item.channelId) { mutableStateOf(isFollowing) }
    var moreActionsExpanded by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(isFollowing) { followed = isFollowing }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(if (effectiveClick == null || unavailable) Modifier else Modifier.clickable(onClick = effectiveClick)),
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
                        Icon(
                            painter = painterResource(R.drawable.ic_more_vert),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = moreActionsExpanded,
                        onDismissRequest = { moreActionsExpanded = false },
                    ) {
                        if (!unavailable && !channelResult) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.add_to_queue)) },
                                onClick = { moreActionsExpanded = false; onQueue() },
                            )
                            if (onPlayNext != null && item.kind != "playlist") {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.play_next)) },
                                    onClick = { moreActionsExpanded = false; onPlayNext() },
                                )
                            }
                        }
                        if (item.kind != "playlist" && !unavailable && !channelResult) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.download)) },
                                onClick = { moreActionsExpanded = false; onDownload() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.save_for_later)) },
                                onClick = { moreActionsExpanded = false; onSave() },
                            )
                        }
                        if (item.channelId.isNotBlank() && !unavailable) {
                            DropdownMenuItem(
                                text = { Text(stringResource(if (followed) R.string.followed else R.string.follow)) },
                                onClick = { moreActionsExpanded = false; followed = onToggleFollow() },
                            )
                        }
                        DropdownMenuItem(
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
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.copy_url)) },
                            onClick = {
                                moreActionsExpanded = false
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText(item.title, item.url))
                                Toast.makeText(context, R.string.url_copied, Toast.LENGTH_SHORT).show()
                            },
                        )
                        DropdownMenuItem(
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

internal fun shareVideoItem(context: Context, item: VideoItem) {
    runCatching {
        context.startActivity(
            Intent.createChooser(
                createShareIntent(item),
                context.getString(R.string.share_link),
            ),
        )
    }.onFailure { Toast.makeText(context, R.string.action_failed, Toast.LENGTH_SHORT).show() }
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
    val host = uri.host?.lowercase(Locale.ROOT)
    return uri.scheme == "https" &&
        host in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be") &&
        uri.userInfo == null &&
        (uri.port == -1 || uri.port == 443)
}
