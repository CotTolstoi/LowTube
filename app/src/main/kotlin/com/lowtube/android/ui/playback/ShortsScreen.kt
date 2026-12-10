package com.lowtube.android.ui.playback

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.lowtube.android.R
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import com.lowtube.android.ui.theme.DarkColorScheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal const val SHORTS_PAGER_TEST_TAG = "lowtube-shorts-pager"

internal object ShortsOverlayColors {
    val activeAccent: Color = DarkColorScheme.primary
    val followControl: Color = Color.White
}

internal object ShortsPlaybackPolicy {
    fun isImmersiveShorts(videoKind: String, hasLocalAudio: Boolean, audioOnly: Boolean): Boolean =
        videoKind == "shorts" && !hasLocalAudio && !audioOnly

    fun repeatMode(immersiveShorts: Boolean): Int =
        if (immersiveShorts) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

    fun shouldAdvanceQueueOnEnded(
        isLocalAudio: Boolean,
        immersiveShorts: Boolean,
        autoNext: Boolean,
        endedHandled: Boolean,
    ): Boolean = !isLocalAudio && !immersiveShorts && autoNext && !endedHandled

    fun shouldPrefetchMoreShorts(
        currentPage: Int,
        itemCount: Int,
        hasMoreShorts: Boolean,
        isLoadingMore: Boolean,
        hasError: Boolean = false,
    ): Boolean = hasMoreShorts && !isLoadingMore && !hasError && itemCount > 0 &&
        currentPage >= (itemCount - 2).coerceAtLeast(0)

    fun ensureTargetShortInSession(video: VideoItem, results: List<VideoItem>): List<VideoItem> {
        val filtered = results.filter { it.kind == "shorts" }.distinctBy { it.id }
        return if (filtered.any { it.id == video.id }) filtered else listOf(video) + filtered
    }

    fun isProgrammaticPageSyncPending(
        playbackRequestId: Long,
        lastSyncedRequestId: Long,
        resolvedIndex: Int,
        lastSyncedResolvedIndex: Int,
        currentPage: Int,
        settledPage: Int,
    ): Boolean =
        (playbackRequestId != lastSyncedRequestId || resolvedIndex != lastSyncedResolvedIndex) &&
            (currentPage != resolvedIndex || settledPage != resolvedIndex)
}

@Composable
internal fun ShortsScreen(
    watchedVideo: VideoItem,
    playbackRequestId: Long,
    controller: MediaController?,
    isPlaying: Boolean,
    loading: Boolean,
    message: String?,
    shortsSession: List<VideoItem>,
    shortsSessionIndex: Int,
    canNavigateForward: Boolean,
    isLoadingMore: Boolean,
    onSelectShortsIndex: (Int) -> Unit,
    onNavigateShorts: (Int) -> Unit,
    onPrefetchMoreShorts: () -> Unit,
    onSaveWatchProgress: () -> Unit,
    isFollowing: Boolean,
    onToggleFollow: () -> Unit,
    onBrowseChannel: (String) -> Unit,
    browserRatingAvailable: Boolean,
    ratingBusy: Boolean,
    activeRating: String?,
    onRateVideo: (String) -> Unit,
    onOpenComments: () -> Unit,
    commentsCountText: String,
    onSaveLocalWatchLater: () -> Unit,
    watchLaterBusy: Boolean,
    onSaveBrowserWatchLater: () -> Unit,
    onShare: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    canNavigateBack: Boolean = false,
    hasMoreShorts: Boolean = canNavigateForward,
    continuationError: Boolean = false,
    onRetryMoreShorts: () -> Unit = { onNavigateShorts(1) },
) {
    val items = remember(shortsSession, watchedVideo) {
        if (shortsSession.isNotEmpty()) shortsSession else listOf(watchedVideo)
    }
    val legacyBackwardSentinel = shortsSession.isEmpty() && canNavigateBack
    val backwardOffset = if (legacyBackwardSentinel) 1 else 0
    val showForwardSentinel = if (shortsSession.isNotEmpty()) hasMoreShorts else canNavigateForward
    val totalPages = backwardOffset + items.size + if (showForwardSentinel) 1 else 0
    val resolvedIndex = if (shortsSession.isNotEmpty() && shortsSessionIndex in shortsSession.indices) {
        shortsSessionIndex
    } else {
        backwardOffset
    }
    val pagerState = rememberPagerState(initialPage = resolvedIndex) { totalPages }
    var lastDispatchedPage by remember { mutableIntStateOf(resolvedIndex) }
    var lastSyncedRequestId by remember { mutableLongStateOf(playbackRequestId) }
    var lastSyncedResolvedIndex by remember { mutableIntStateOf(resolvedIndex) }
    val pendingProgrammaticSync = ShortsPlaybackPolicy.isProgrammaticPageSyncPending(
        playbackRequestId = playbackRequestId,
        lastSyncedRequestId = lastSyncedRequestId,
        resolvedIndex = resolvedIndex,
        lastSyncedResolvedIndex = lastSyncedResolvedIndex,
        currentPage = pagerState.currentPage,
        settledPage = pagerState.settledPage,
    )
    var tapIndicatorSeq by remember(watchedVideo.id, playbackRequestId) { mutableIntStateOf(0) }
    var showTapIndicator by remember(watchedVideo.id, playbackRequestId) { mutableStateOf(false) }
    var shortsProgress by remember(watchedVideo.id, playbackRequestId) { mutableFloatStateOf(0f) }

    LaunchedEffect(playbackRequestId, resolvedIndex) {
        try {
            if (pagerState.currentPage != resolvedIndex && resolvedIndex in 0 until totalPages) {
                pagerState.scrollToPage(resolvedIndex)
            }
        } finally {
            if (isActive) {
                lastDispatchedPage = pagerState.settledPage
                lastSyncedRequestId = playbackRequestId
                lastSyncedResolvedIndex = resolvedIndex
            }
        }
    }

    LaunchedEffect(pagerState.settledPage, items.size, pendingProgrammaticSync) {
        if (pendingProgrammaticSync) return@LaunchedEffect
        val settled = pagerState.settledPage
        val needsSessionSync = shortsSession.isNotEmpty() && settled in shortsSession.indices && settled != resolvedIndex
        if (settled == lastDispatchedPage && !needsSessionSync) return@LaunchedEffect
        lastDispatchedPage = settled
        if (needsSessionSync) {
            onSaveWatchProgress()
            onSelectShortsIndex(settled)
        } else if (settled != resolvedIndex) {
            onSaveWatchProgress()
            when {
                shortsSession.isNotEmpty() && settled in shortsSession.indices -> onSelectShortsIndex(settled)
                settled >= backwardOffset + items.size && showForwardSentinel -> onNavigateShorts(1)
                shortsSession.isEmpty() && settled < resolvedIndex && canNavigateBack -> onNavigateShorts(-1)
            }
        }
    }

    LaunchedEffect(pagerState.currentPage, items.size, hasMoreShorts, isLoadingMore, continuationError) {
        if (shortsSession.isNotEmpty() && ShortsPlaybackPolicy.shouldPrefetchMoreShorts(
                currentPage = pagerState.currentPage,
                itemCount = items.size,
                hasMoreShorts = hasMoreShorts,
                isLoadingMore = isLoadingMore,
                hasError = continuationError,
            )
        ) {
            onPrefetchMoreShorts()
        }
    }

    LaunchedEffect(tapIndicatorSeq) {
        if (tapIndicatorSeq == 0) return@LaunchedEffect
        val seq = tapIndicatorSeq
        showTapIndicator = true
        delay(600L)
        if (tapIndicatorSeq == seq) showTapIndicator = false
    }

    LaunchedEffect(controller, isPlaying, watchedVideo.id, playbackRequestId) {
        val active = controller ?: return@LaunchedEffect
        fun updateProgress() {
            val duration = active.duration
            shortsProgress = if (duration > 0L && duration != C.TIME_UNSET) {
                (active.currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            } else 0f
        }
        updateProgress()
        while (isActive && isPlaying) {
            delay(250L)
            updateProgress()
        }
    }

    val playPauseLabel = stringResource(R.string.shorts_play_pause)
    val canBrowseChannel = YOUTUBE_CHANNEL_ID_REGEX.matches(watchedVideo.channelId)

    Box(modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize().testTag(SHORTS_PAGER_TEST_TAG),
            key = { page ->
                val idx = page - backwardOffset
                when {
                    idx in items.indices -> "short:${items[idx].id}:$idx"
                    page < backwardOffset -> "short-prev-sentinel"
                    else -> "short-sentinel"
                }
            },
        ) { page ->
            val itemIndex = page - backwardOffset
            val pageItem = items.getOrNull(itemIndex)
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                if (pageItem != null && page == pagerState.currentPage) {
                    if (controller != null) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { viewContext: Context ->
                                PlayerView(viewContext).apply {
                                    player = controller
                                    useController = false
                                }
                            },
                            update = { view ->
                                view.player = controller
                                view.useController = false
                            },
                            onRelease = { view ->
                                view.player = null
                            },
                        )
                    } else {
                        val thumb = VideoThumbnailPolicy.resolve(pageItem)
                        if (thumb.isNotBlank()) {
                            AsyncImage(
                                model = thumb,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .semantics { contentDescription = playPauseLabel }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                controller?.let { active ->
                                    if (active.isPlaying) active.pause() else active.play()
                                    tapIndicatorSeq++
                                }
                            },
                    )
                    if (!loading && (showTapIndicator || (controller != null && !isPlaying))) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.52f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow),
                                contentDescription = playPauseLabel,
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                } else if (pageItem != null) {
                    val thumb = VideoThumbnailPolicy.resolve(pageItem)
                    if (thumb.isNotBlank()) {
                        AsyncImage(
                            model = thumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else if (page >= backwardOffset + items.size && continuationError && !isLoadingMore) {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.shorts_load_failed),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        TextButton(onClick = onRetryMoreShorts) {
                            Text(text = stringResource(R.string.retry), color = Color.White)
                        }
                    }
                } else {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }

        IconButton(
            onClick = onBack,
            modifier = Modifier.align(Alignment.TopStart).padding(top = 12.dp, start = 8.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_arrow_back),
                contentDescription = stringResource(R.string.back),
                tint = Color.White,
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                    ),
                )
                .padding(start = 16.dp, end = 92.dp, top = 36.dp, bottom = 20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .then(
                                if (canBrowseChannel) {
                                    Modifier.clickable(onClickLabel = stringResource(R.string.shorts_open_channel)) {
                                        onBrowseChannel("https://www.youtube.com/channel/${watchedVideo.channelId}")
                                    }
                                } else Modifier,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (watchedVideo.channelAvatarUrl.isNotBlank()) {
                            AsyncImage(
                                model = watchedVideo.channelAvatarUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(32.dp).clip(CircleShape),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_nav_profile),
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Text(
                            text = watchedVideo.channel,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (canBrowseChannel) {
                        ChannelFollowControl(
                            isFollowing = isFollowing,
                            onClick = onToggleFollow,
                            contentColor = ShortsOverlayColors.followControl,
                        )
                    }
                }
                Text(
                    text = watchedVideo.title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 8.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ShortsActionButton(
                iconRes = R.drawable.ic_thumb_up,
                label = stringResource(if (activeRating == "LIKE") R.string.youtube_liked else R.string.youtube_like),
                active = activeRating == "LIKE",
                enabled = !ratingBusy,
                onClick = { onRateVideo("LIKE") },
            )
            ShortsActionButton(
                iconRes = R.drawable.ic_thumb_down,
                label = stringResource(if (activeRating == "DISLIKE") R.string.youtube_disliked else R.string.youtube_dislike),
                active = activeRating == "DISLIKE",
                enabled = !ratingBusy,
                onClick = { onRateVideo("DISLIKE") },
            )
            ShortsActionButton(
                iconRes = R.drawable.ic_comment,
                label = commentsCountText.ifBlank { stringResource(R.string.youtube_comments) },
                onClick = onOpenComments,
            )
            ShortsActionButton(
                iconRes = R.drawable.ic_playlist_add,
                label = stringResource(R.string.shorts_save),
                onClick = onSaveLocalWatchLater,
            )
            if (browserRatingAvailable) {
                ShortsActionButton(
                    iconRes = R.drawable.ic_playlist_play,
                    label = stringResource(R.string.youtube_watch_later),
                    enabled = !watchLaterBusy,
                    onClick = onSaveBrowserWatchLater,
                )
            }
            ShortsActionButton(
                iconRes = R.drawable.ic_share,
                label = stringResource(R.string.share_link),
                onClick = onShare,
            )
        }

        LinearProgressIndicator(
            progress = { shortsProgress },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
            color = ShortsOverlayColors.activeAccent,
            trackColor = Color.White.copy(alpha = 0.25f),
        )

        if (loading || isLoadingMore) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        message?.let { errorText ->
            Text(
                text = errorText,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 48.dp, vertical = 16.dp)
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
internal fun ShortsActionButton(
    @DrawableRes iconRes: Int,
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tint = if (active) ShortsOverlayColors.activeAccent else Color.White
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(26.dp),
            )
            Text(
                text = label,
                color = tint,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
