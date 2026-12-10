package com.lowtube.android.ui.playback

import android.content.ComponentName
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil3.compose.AsyncImage
import com.lowtube.android.R
import com.lowtube.android.model.VideoItem
import com.lowtube.android.playback.PlaybackService
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

internal enum class MiniPlayerSwipeAction { NONE, EXPAND, DISMISS }

internal object MiniPlayerSwipePolicy {
    const val VERTICAL_THRESHOLD_DP = 48f
    const val HORIZONTAL_DISMISS_DP = 96f

    fun resolveSwipeAction(
        offsetX: Float,
        offsetY: Float,
        horizontalDismissPx: Float,
        verticalThresholdPx: Float,
    ): MiniPlayerSwipeAction = when {
        offsetY <= -verticalThresholdPx -> MiniPlayerSwipeAction.EXPAND
        offsetY >= verticalThresholdPx -> MiniPlayerSwipeAction.DISMISS
        abs(offsetX) >= horizontalDismissPx -> MiniPlayerSwipeAction.DISMISS
        else -> MiniPlayerSwipeAction.NONE
    }

    fun resolveGestureRelease(
        axisLocked: Int,
        totalDx: Float,
        totalDy: Float,
        horizontalDismissPx: Float,
        verticalThresholdPx: Float,
        cancelled: Boolean,
    ): MiniPlayerSwipeAction {
        if (cancelled || axisLocked == 0) return MiniPlayerSwipeAction.NONE
        val finalDx = if (axisLocked == 1) totalDx else 0f
        val finalDy = if (axisLocked == 2) {
            totalDy.coerceIn(-verticalThresholdPx * 1.6f, verticalThresholdPx * 1.6f)
        } else {
            0f
        }
        return resolveSwipeAction(
            offsetX = finalDx,
            offsetY = finalDy,
            horizontalDismissPx = horizontalDismissPx,
            verticalThresholdPx = verticalThresholdPx,
        )
    }
}

/** Compact controls shown above the main navigation while the full player is in the back stack. */
@Composable
internal fun MiniPlayerBar(
    video: VideoItem,
    onOpenPlayer: () -> Unit,
    onDismissPlayer: () -> Unit = {},
    modifier: Modifier = Modifier,
    sharedController: MediaController? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var internalController by remember { mutableStateOf<MediaController?>(null) }
    val activeController = sharedController ?: internalController
    var isPlaying by remember { mutableStateOf(false) }
    var playbackProgress by remember { mutableFloatStateOf(0f) }
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }

    val controllerFuture = remember(context, sharedController == null) {
        if (sharedController != null) null
        else MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        ).buildAsync()
    }

    DisposableEffect(controllerFuture) {
        val future = controllerFuture ?: return@DisposableEffect onDispose { }
        var disposed = false
        future.addListener(
            {
                if (disposed) return@addListener
                runCatching { future.get() }.onSuccess {
                    if (!disposed) internalController = it
                }
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            disposed = true
            internalController = null
            MediaController.releaseFuture(future)
        }
    }

    DisposableEffect(activeController) {
        val current = activeController ?: return@DisposableEffect onDispose { isPlaying = false }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isPlaying = current.isPlaying
            }
        }
        current.addListener(listener)
        isPlaying = current.isPlaying
        onDispose { current.removeListener(listener) }
    }

    LaunchedEffect(activeController, isPlaying) {
        val current = activeController ?: run {
            playbackProgress = 0f
            return@LaunchedEffect
        }
        fun updateProgress() {
            val duration = current.duration
            playbackProgress = if (duration > 0L && duration != C.TIME_UNSET) {
                (current.currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            } else 0f
        }
        updateProgress()
        while (isPlaying) {
            delay(PROGRESS_UPDATE_INTERVAL_MS)
            updateProgress()
        }
    }

    val verticalThresholdPx = with(density) { MiniPlayerSwipePolicy.VERTICAL_THRESHOLD_DP.dp.toPx() }
    val horizontalDismissPx = with(density) { MiniPlayerSwipePolicy.HORIZONTAL_DISMISS_DP.dp.toPx() }
    val latestActiveController by rememberUpdatedState(activeController)
    val latestOnOpenPlayer by rememberUpdatedState(onOpenPlayer)
    val latestOnDismissPlayer by rememberUpdatedState(onDismissPlayer)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .graphicsLayer {
                translationX = offsetX.value
                translationY = offsetY.value
                val dismissRatio = maxOf(
                    abs(offsetX.value) / horizontalDismissPx.coerceAtLeast(1f),
                    (offsetY.value / verticalThresholdPx.coerceAtLeast(1f)).coerceAtLeast(0f),
                )
                alpha = (1f - dismissRatio * 0.45f).coerceIn(0.35f, 1f)
            }
            .pointerInput(video.id, verticalThresholdPx, horizontalDismissPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val pointerId = down.id
                    var totalDx = 0f
                    var totalDy = 0f
                    var axisLocked = 0 // 0 = undecided, 1 = horizontal, 2 = vertical
                    var gestureCancelled = false
                    val touchSlop = viewConfiguration.touchSlop
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId }
                            if (change == null) {
                                gestureCancelled = true
                                break
                            }
                            if (!change.pressed) {
                                if (event.type != PointerEventType.Release || change.isConsumed || !change.changedToUp()) {
                                    gestureCancelled = true
                                } else if (axisLocked != 0) {
                                    change.consume()
                                }
                                break
                            }
                            if (change.isConsumed) {
                                gestureCancelled = true
                                break
                            }
                            val delta = change.positionChange()
                            totalDx += delta.x
                            totalDy += delta.y
                            if (axisLocked == 0) {
                                if (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop) {
                                    axisLocked = if (abs(totalDx) > abs(totalDy)) 1 else 2
                                }
                            }
                            if (axisLocked == 1) {
                                change.consume()
                                scope.launch { offsetX.snapTo(totalDx) }
                            } else if (axisLocked == 2) {
                                change.consume()
                                val clampedY = totalDy.coerceIn(-verticalThresholdPx * 1.6f, verticalThresholdPx * 1.6f)
                                scope.launch { offsetY.snapTo(clampedY) }
                            }
                        }
                        if (axisLocked != 0) {
                            when (MiniPlayerSwipePolicy.resolveGestureRelease(
                                axisLocked = axisLocked,
                                totalDx = totalDx,
                                totalDy = totalDy,
                                horizontalDismissPx = horizontalDismissPx,
                                verticalThresholdPx = verticalThresholdPx,
                                cancelled = gestureCancelled,
                            )) {
                                MiniPlayerSwipeAction.EXPAND -> latestOnOpenPlayer()
                                MiniPlayerSwipeAction.DISMISS -> dismissMiniPlayer(latestActiveController, latestOnDismissPlayer)
                                MiniPlayerSwipeAction.NONE -> Unit
                            }
                        }
                    } finally {
                        if (axisLocked != 0) {
                            scope.launch {
                                offsetX.snapTo(0f)
                                offsetY.snapTo(0f)
                            }
                        }
                    }
                }
            },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            onClickLabel = stringResource(R.string.mini_player_open),
                            onClick = onOpenPlayer,
                        )
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AsyncImage(
                        model = VideoThumbnailPolicy.resolve(video),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 64.dp, height = 36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = video.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (video.channel.isNotBlank()) {
                            Text(
                                text = video.channel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { activeController?.let { if (it.isPlaying) it.pause() else it.play() } },
                    enabled = activeController != null,
                    modifier = Modifier.testTag(MINI_PLAYER_PLAY_PAUSE_TEST_TAG),
                ) {
                    Icon(
                        painter = painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow),
                        contentDescription = stringResource(
                            if (isPlaying) R.string.mini_player_pause else R.string.mini_player_play,
                        ),
                    )
                }
                IconButton(
                    onClick = { dismissMiniPlayer(activeController, onDismissPlayer) },
                    modifier = Modifier.testTag(MINI_PLAYER_CLOSE_TEST_TAG),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.mini_player_close),
                    )
                }
            }
            LinearProgressIndicator(
                progress = { playbackProgress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

private fun dismissMiniPlayer(controller: MediaController?, onDismissPlayer: () -> Unit) {
    controller?.let { active ->
        active.repeatMode = Player.REPEAT_MODE_OFF
        active.pause()
        active.stop()
        active.clearMediaItems()
    }
    onDismissPlayer()
}

private const val PROGRESS_UPDATE_INTERVAL_MS = 500L
internal const val MINI_PLAYER_PLAY_PAUSE_TEST_TAG = "lowtube-mini-player-play-pause"
internal const val MINI_PLAYER_CLOSE_TEST_TAG = "lowtube-mini-player-close"
