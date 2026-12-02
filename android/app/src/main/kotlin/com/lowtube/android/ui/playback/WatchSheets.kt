package com.lowtube.android.ui.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.lowtube.android.R
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeComment
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import java.text.DateFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
internal fun WatchActionBar(
    activeRating: String?,
    ratingBusy: Boolean,
    ratingMessage: String,
    showGuestSignInPrompt: Boolean,
    onLike: () -> Unit,
    onDislike: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onCopyUrl: () -> Unit,
    onOpenQueue: () -> Unit,
    onRequestGoogleSignIn: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val likeSelected = activeRating == "LIKE"
            val dislikeSelected = activeRating == "DISLIKE"
            FilterChip(
                selected = likeSelected,
                enabled = !ratingBusy,
                onClick = onLike,
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_thumb_up),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = {
                    Text(stringResource(if (likeSelected) R.string.youtube_liked else R.string.youtube_like))
                },
            )
            FilterChip(
                selected = dislikeSelected,
                enabled = !ratingBusy,
                onClick = onDislike,
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_thumb_down),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = {
                    Text(stringResource(if (dislikeSelected) R.string.youtube_disliked else R.string.youtube_dislike))
                },
            )
            FilterChip(
                selected = false,
                onClick = onSave,
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_playlist_add),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = { Text(stringResource(R.string.shorts_save)) },
            )
            FilterChip(
                selected = false,
                onClick = onShare,
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_share),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = { Text(stringResource(R.string.share_link)) },
            )
            TextButton(onClick = onCopyUrl) {
                Text(stringResource(R.string.copy_url))
            }
            FilterChip(
                selected = false,
                onClick = onOpenQueue,
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_playlist_play),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = { Text(stringResource(R.string.watch_queue)) },
            )
            if (ratingBusy) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        if (ratingMessage.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = ratingMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (showGuestSignInPrompt && onRequestGoogleSignIn != null) {
                    TextButton(onClick = onRequestGoogleSignIn) {
                        Text(stringResource(R.string.account_sign_in))
                    }
                }
            }
        }
    }
}

@Composable
internal fun WatchChannelRow(
    channelName: String,
    avatarUrl: String,
    subscriberCountText: String,
    canBrowseChannel: Boolean,
    isFollowing: Boolean,
    onBrowseChannel: () -> Unit,
    onToggleFollow: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .then(if (canBrowseChannel) Modifier.clickable(onClick = onBrowseChannel) else Modifier)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (avatarUrl.isNotBlank()) {
                AsyncImage(
                    model = avatarUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(36.dp).clip(CircleShape),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_nav_profile),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = channelName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subscriberCountText.isNotBlank()) {
                    Text(
                        text = subscriberCountText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (canBrowseChannel) {
            ChannelFollowControl(isFollowing = isFollowing, onClick = onToggleFollow)
        }
    }
}

@Composable
internal fun rememberViewsAndDateLabel(viewCount: Long, published: String): String {
    val publishedLabel = remember(published) {
        if (published.isBlank()) "" else {
            runCatching {
                SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(published)
                    ?.let(DateFormat.getDateInstance(DateFormat.MEDIUM)::format)
            }.getOrNull() ?: published
        }
    }
    val viewCountLabel = remember(viewCount) {
        if (viewCount > 0L) NumberFormat.getIntegerInstance(Locale.getDefault()).format(viewCount) else ""
    }
    return when {
        viewCount > 0L && publishedLabel.isNotBlank() -> stringResource(R.string.video_views_and_date, viewCountLabel, publishedLabel)
        viewCount > 0L -> stringResource(R.string.video_views_count, viewCountLabel)
        publishedLabel.isNotBlank() -> stringResource(R.string.video_published_date, publishedLabel)
        else -> ""
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchDescriptionSheet(
    video: VideoItem,
    chapters: List<YoutubeChapter>,
    onSeekToChapter: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val metaLabel = rememberViewsAndDateLabel(video.viewCount, video.published)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("watch_description_sheet"),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.description_title), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            DescBody(video, metaLabel, chapters, onSeekToChapter, onDismiss)
        }
    }
}

@Composable
private fun DescBody(
    video: VideoItem,
    metaLabel: String,
    chapters: List<YoutubeChapter>,
    onSeekToChapter: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(video.title, style = MaterialTheme.typography.titleMedium)
                if (video.channel.isNotBlank()) {
                    Text(video.channel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (metaLabel.isNotBlank()) {
                    Text(metaLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (chapters.isNotEmpty()) {
            item(key = "chapters-title") {
                Text(stringResource(R.string.video_chapters), style = MaterialTheme.typography.titleSmall)
            }
            items(chapters, key = { ch -> "ch-${ch.positionMs}-${ch.title}" }) { chapter ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().clickable {
                        onSeekToChapter(chapter.positionMs)
                        onDismiss()
                    },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = chapter.timestamp,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = chapter.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        if (video.description.isNotBlank()) {
            item(key = "description-body") {
                SelectionContainer {
                    Text(video.description, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchCommentsSheet(
    commentsCountText: String,
    comments: List<YouTubeComment>,
    commentsContinuation: String?,
    commentsBusy: Boolean,
    commentsLoaded: Boolean,
    commentsMessage: String,
    commentsNewestFirst: Boolean,
    onChangeSort: (Boolean) -> Unit,
    onLoadMore: () -> Unit,
    canPostGoogleComment: Boolean,
    onRequestGoogleSignIn: (() -> Unit)?,
    commentDraft: String,
    onCommentDraftChange: (String) -> Unit,
    commentPostBusy: Boolean,
    commentPostMessage: String,
    onSubmitComment: () -> Unit,
    replyingToCommentId: String?,
    replyDraft: String,
    onReplyDraftChange: (String) -> Unit,
    replyBusy: Boolean,
    replyMessage: String,
    onToggleReplyComposer: (String) -> Unit,
    onSubmitReply: (String) -> Unit,
    expandedReplyIds: Set<String>,
    commentReplies: Map<String, List<YouTubeComment>>,
    commentReplyContinuations: Map<String, String?>,
    commentReplyBusyIds: Set<String>,
    commentReplyErrors: Map<String, String>,
    onToggleReplies: (YouTubeComment) -> Unit,
    onLoadMoreReplies: (YouTubeComment, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("watch_comments_sheet"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.youtube_comments), style = MaterialTheme.typography.titleLarge)
                    if (commentsCountText.isNotBlank()) {
                        Text(commentsCountText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !commentsNewestFirst,
                    onClick = { if (commentsNewestFirst && !commentsBusy) onChangeSort(false) },
                    label = { Text(stringResource(R.string.comments_sort_top)) },
                )
                FilterChip(
                    selected = commentsNewestFirst,
                    onClick = { if (!commentsNewestFirst && !commentsBusy) onChangeSort(true) },
                    label = { Text(stringResource(R.string.comments_sort_newest)) },
                )
            }
            if (canPostGoogleComment) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = commentDraft,
                        onValueChange = { onCommentDraftChange(it.take(10_000)) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !commentPostBusy,
                        label = { Text(stringResource(R.string.youtube_comment_write)) },
                        placeholder = { Text(stringResource(R.string.youtube_comment_placeholder)) },
                        minLines = 1,
                        maxLines = 4,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (commentPostBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        TextButton(
                            enabled = commentDraft.isNotBlank() && !commentPostBusy,
                            onClick = onSubmitComment,
                        ) { Text(stringResource(R.string.youtube_comment_send)) }
                    }
                    if (commentPostMessage.isNotBlank()) {
                        Text(commentPostMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.youtube_comment_sign_in_prompt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (onRequestGoogleSignIn != null) {
                            TextButton(onClick = onRequestGoogleSignIn) {
                                Text(stringResource(R.string.account_sign_in))
                            }
                        }
                    }
                }
            }
            HorizontalDivider()
            if (commentsBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (commentsMessage.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(commentsMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onLoadMore, enabled = !commentsBusy) { Text(stringResource(R.string.retry)) }
                }
            }
            CommentsList(
                comments = comments,
                commentsContinuation = commentsContinuation,
                commentsBusy = commentsBusy,
                commentsLoaded = commentsLoaded,
                commentsMessage = commentsMessage,
                onLoadMore = onLoadMore,
                canPostGoogleComment = canPostGoogleComment,
                replyingToCommentId = replyingToCommentId,
                replyDraft = replyDraft,
                onReplyDraftChange = onReplyDraftChange,
                replyBusy = replyBusy,
                replyMessage = replyMessage,
                onToggleReplyComposer = onToggleReplyComposer,
                onSubmitReply = onSubmitReply,
                expandedReplyIds = expandedReplyIds,
                commentReplies = commentReplies,
                commentReplyContinuations = commentReplyContinuations,
                commentReplyBusyIds = commentReplyBusyIds,
                commentReplyErrors = commentReplyErrors,
                onToggleReplies = onToggleReplies,
                onLoadMoreReplies = onLoadMoreReplies,
            )
        }
    }
}

@Composable
private fun CommentsList(
    comments: List<YouTubeComment>,
    commentsContinuation: String?,
    commentsBusy: Boolean,
    commentsLoaded: Boolean,
    commentsMessage: String,
    onLoadMore: () -> Unit,
    canPostGoogleComment: Boolean,
    replyingToCommentId: String?,
    replyDraft: String,
    onReplyDraftChange: (String) -> Unit,
    replyBusy: Boolean,
    replyMessage: String,
    onToggleReplyComposer: (String) -> Unit,
    onSubmitReply: (String) -> Unit,
    expandedReplyIds: Set<String>,
    commentReplies: Map<String, List<YouTubeComment>>,
    commentReplyContinuations: Map<String, String?>,
    commentReplyBusyIds: Set<String>,
    commentReplyErrors: Map<String, String>,
    onToggleReplies: (YouTubeComment) -> Unit,
    onLoadMoreReplies: (YouTubeComment, String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (commentsLoaded && comments.isEmpty() && commentsMessage.isBlank()) {
            item(key = "comments-empty") {
                Text(stringResource(R.string.youtube_comments_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(comments, key = { it.id }) { comment ->
            val loadedReplies = commentReplies[comment.id].orEmpty()
            val replyContinuation = commentReplyContinuations.getOrElse(comment.id) { comment.replyContinuation }
            WatchCommentThreadItem(
                comment = comment,
                canPostGoogleComment = canPostGoogleComment,
                replying = replyingToCommentId == comment.id,
                replyDraft = replyDraft,
                onReplyDraftChange = onReplyDraftChange,
                replyBusy = replyBusy,
                replyMessage = replyMessage,
                onToggleReplyComposer = { onToggleReplyComposer(comment.id) },
                onSubmitReply = { onSubmitReply(comment.id) },
                repliesExpanded = comment.id in expandedReplyIds,
                loadedReplies = loadedReplies,
                replyContinuation = replyContinuation,
                replyLoading = comment.id in commentReplyBusyIds,
                replyError = commentReplyErrors[comment.id],
                onToggleReplies = { onToggleReplies(comment) },
                onLoadMoreReplies = { token -> onLoadMoreReplies(comment, token) },
            )
        }
        if (commentsContinuation != null) {
            item(key = "comments-load-more") {
                TextButton(
                    onClick = onLoadMore,
                    enabled = !commentsBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(if (commentsBusy) R.string.comments_loading else R.string.load_more_comments))
                }
            }
        }
    }
}

@Composable
internal fun WatchCommentThreadItem(
    comment: YouTubeComment,
    canPostGoogleComment: Boolean,
    replying: Boolean,
    replyDraft: String,
    onReplyDraftChange: (String) -> Unit,
    replyBusy: Boolean,
    replyMessage: String,
    onToggleReplyComposer: () -> Unit,
    onSubmitReply: () -> Unit,
    repliesExpanded: Boolean,
    loadedReplies: List<YouTubeComment>,
    replyContinuation: String?,
    replyLoading: Boolean,
    replyError: String?,
    onToggleReplies: () -> Unit,
    onLoadMoreReplies: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (comment.authorAvatarUrl.isNotBlank()) {
            AsyncImage(
                model = comment.authorAvatarUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(36.dp).clip(CircleShape),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(comment.author.ifBlank { stringResource(R.string.youtube_comment_author) }, style = MaterialTheme.typography.labelLarge)
                if (comment.published.isNotBlank()) {
                    Text(comment.published, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (comment.pinned) {
                Text(stringResource(R.string.youtube_pinned_comment), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(comment.text, style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (comment.likeCount.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(
                            painter = painterResource(R.drawable.ic_thumb_up),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(comment.likeCount, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (canPostGoogleComment && comment.id.matches(Regex("^[A-Za-z0-9_-]{1,256}$"))) {
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        onClick = onToggleReplyComposer,
                    ) { Text(stringResource(R.string.youtube_comment_reply)) }
                }
            }
            if (replying && canPostGoogleComment) {
                OutlinedTextField(
                    value = replyDraft,
                    onValueChange = { onReplyDraftChange(it.take(10_000)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !replyBusy,
                    label = { Text(stringResource(R.string.youtube_comment_write_reply)) },
                    placeholder = { Text(stringResource(R.string.youtube_comment_reply_placeholder)) },
                    minLines = 1,
                    maxLines = 4,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (replyBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    TextButton(
                        enabled = replyDraft.isNotBlank() && !replyBusy,
                        onClick = onSubmitReply,
                    ) { Text(stringResource(R.string.youtube_comment_reply_send)) }
                }
                if (replyMessage.isNotBlank()) {
                    Text(replyMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (comment.replyContinuation != null || loadedReplies.isNotEmpty()) {
                TextButton(
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                    onClick = onToggleReplies,
                ) {
                    Text(stringResource(if (repliesExpanded) R.string.youtube_comment_hide_replies else R.string.youtube_comment_view_replies))
                }
                if (repliesExpanded) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        loadedReplies.forEach { reply ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(reply.author.ifBlank { stringResource(R.string.youtube_comment_author) }, style = MaterialTheme.typography.labelLarge)
                                    if (reply.published.isNotBlank()) {
                                        Text(reply.published, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Text(reply.text, style = MaterialTheme.typography.bodyMedium)
                                if (reply.likeCount.isNotBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_thumb_up),
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(reply.likeCount, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        if (replyLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        replyError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (replyContinuation != null && !replyLoading) {
                            TextButton(onClick = { onLoadMoreReplies(replyContinuation) }) {
                                Text(stringResource(R.string.youtube_comment_load_more_replies))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchQueueSheet(
    currentVideo: VideoItem,
    entries: List<QueueEntry>,
    onPlayEntry: (QueueEntry) -> Unit,
    onPlayNextEntry: (QueueEntry) -> Unit,
    onMoveEntry: (QueueEntry, Int) -> Unit,
    onRemoveEntry: (QueueEntry) -> Unit,
    onClearQueue: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("watch_queue_sheet"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (entries.isEmpty()) stringResource(R.string.watch_queue)
                    else stringResource(R.string.watch_queue_count, entries.size),
                    style = MaterialTheme.typography.titleLarge,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (entries.isNotEmpty()) {
                        TextButton(onClick = onClearQueue) { Text(stringResource(R.string.clear_queue)) }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.now_playing_in_queue), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(currentVideo.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (currentVideo.channel.isNotBlank()) {
                        Text(currentVideo.channel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
            if (entries.isEmpty()) {
                Text(stringResource(R.string.queue_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                QueueList(
                    entries = entries,
                    onPlayEntry = onPlayEntry,
                    onPlayNextEntry = onPlayNextEntry,
                    onMoveEntry = onMoveEntry,
                    onRemoveEntry = onRemoveEntry,
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun QueueList(
    entries: List<QueueEntry>,
    onPlayEntry: (QueueEntry) -> Unit,
    onPlayNextEntry: (QueueEntry) -> Unit,
    onMoveEntry: (QueueEntry, Int) -> Unit,
    onRemoveEntry: (QueueEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(entries, key = { _, entry -> entry.rowId }) { index, entry ->
            WatchQueueSheetRow(
                entry = entry,
                canPlayNext = index > 0 && entry.video.kind != "playlist",
                onPlay = {
                    onPlayEntry(entry)
                    onDismiss()
                },
                onPlayNext = { onPlayNextEntry(entry) },
                onMoveUp = { onMoveEntry(entry, -1) },
                onMoveDown = { onMoveEntry(entry, 1) },
                onRemove = { onRemoveEntry(entry) },
            )
        }
    }
}

@Composable
internal fun WatchQueueSheetRow(
    entry: QueueEntry,
    canPlayNext: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (entry.video.kind != "playlist") Modifier.clickable(onClick = onPlay) else Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(96.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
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
                        .padding(3.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.78f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.video.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (entry.video.channel.isNotBlank()) {
                Text(entry.video.channel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (canPlayNext) {
                TextButton(
                    onClick = onPlayNext,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.play_next), style = MaterialTheme.typography.labelSmall) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMoveUp, modifier = Modifier.size(34.dp)) {
                Icon(painterResource(R.drawable.ic_arrow_upward), contentDescription = stringResource(R.string.move_up), modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onMoveDown, modifier = Modifier.size(34.dp)) {
                Icon(painterResource(R.drawable.ic_arrow_downward), contentDescription = stringResource(R.string.move_down), modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.remove), modifier = Modifier.size(18.dp))
            }
        }
    }
}
