package com.lowtube.android.ui.playback

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import com.lowtube.android.ui.theme.DarkColorScheme
import com.lowtube.android.R
import com.lowtube.android.playback.PlaybackSpeedPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale

@Composable
internal fun WatchPlayerSurface(
    controller: MediaController?,
    title: String,
    fullScreen: Boolean,
    hudVisible: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    loading: Boolean,
    message: String?,
    hasQueuedItems: Boolean,
    seekStepSeconds: Int,
    seekFeedbackDirection: Int,
    playbackSpeed: Float,
    availableVideoTracks: List<TrackOption>,
    qualityMenuVideoHeights: List<Int>,
    availableAudioTracks: List<TrackOption>,
    availableSubtitleTracks: List<TrackOption>,
    externalAudioUri: String,
    externalAudioLabel: String,
    externalSubtitleUri: String,
    audioOnly: Boolean,
    isLocalVideo: Boolean,
    qualityChangeBusy: Boolean,
    onToggleHud: () -> Unit,
    onHudInteraction: () -> Unit,
    onMenuOpenChanged: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onPreviousVideo: () -> Unit,
    onAdvanceQueue: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onPlaybackSpeedChanged: (Float) -> Unit,
    onSelectAutoQuality: () -> Unit,
    onSelectVideoTrack: (TrackOption) -> Unit,
    onSelectRemoteQuality: (Int) -> Unit,
    onSelectAutoAudio: () -> Unit,
    onSelectAudioTrack: (TrackOption) -> Unit,
    onPickExternalAudio: () -> Unit,
    onRemoveExternalAudio: () -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectAutoSubtitles: () -> Unit,
    onSelectSubtitleTrack: (TrackOption) -> Unit,
    onPickExternalSubtitle: () -> Unit,
    onRemoveExternalSubtitle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isSeekable by remember { mutableStateOf(false) }
    var isSeeking by remember { mutableStateOf(false) }
    var dragPositionMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(hudVisible) {
        if (!hudVisible) isSeeking = false
    }

    LaunchedEffect(controller, hudVisible, isPlaying) {
        val active = controller ?: run {
            positionMs = 0L
            durationMs = 0L
            isSeekable = false
            return@LaunchedEffect
        }
        fun syncOnce() {
            if (!isSeeking) positionMs = active.currentPosition.coerceAtLeast(0L)
            durationMs = active.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
            isSeekable = active.isCurrentMediaItemSeekable
        }
        syncOnce()
        while (isActive && hudVisible) {
            delay(250L)
            syncOnce()
        }
    }

    Box(modifier.background(Color.Black)) {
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
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleHud,
                ),
        )
        PlaybackSeekGestureOverlay(
            onShowControls = onToggleHud,
            onSeek = onSeek,
            modifier = Modifier.align(Alignment.Center),
            seekStepSeconds = seekStepSeconds,
        )
        if (seekFeedbackDirection != 0) {
            WatchSeekFeedbackPill(
                direction = seekFeedbackDirection,
                seekStepSeconds = seekStepSeconds,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        WatchHudOverlay(
            visible = hudVisible,
            title = title,
            fullScreen = fullScreen,
            isPlaying = isPlaying,
            isBuffering = isBuffering,
            loading = loading,
            hasQueuedItems = hasQueuedItems,
            controllerReady = controller != null,
            positionMs = if (isSeeking) dragPositionMs else positionMs,
            durationMs = durationMs,
            isSeekable = isSeekable,
            playbackSpeed = playbackSpeed,
            availableVideoTracks = availableVideoTracks,
            qualityMenuVideoHeights = qualityMenuVideoHeights,
            availableAudioTracks = availableAudioTracks,
            availableSubtitleTracks = availableSubtitleTracks,
            externalAudioUri = externalAudioUri,
            externalAudioLabel = externalAudioLabel,
            externalSubtitleUri = externalSubtitleUri,
            audioOnly = audioOnly,
            isLocalVideo = isLocalVideo,
            qualityChangeBusy = qualityChangeBusy,
            subtitlesActive = controller != null &&
                C.TRACK_TYPE_TEXT !in controller.trackSelectionParameters.disabledTrackTypes &&
                (availableSubtitleTracks.any { it.selected } || externalSubtitleUri.isNotBlank()),
            onMenuOpenChanged = onMenuOpenChanged,
            onPlayPause = {
                onHudInteraction()
                controller?.let { if (it.isPlaying) it.pause() else it.play() }
            },
            onSeekChange = { target ->
                onHudInteraction()
                isSeeking = true
                dragPositionMs = target.coerceIn(0L, durationMs)
            },
            onSeekCommit = {
                onHudInteraction()
                val target = dragPositionMs.coerceIn(0L, durationMs)
                isSeeking = false
                positionMs = target
                controller?.seekTo(target)
            },
            onPreviousVideo = {
                onHudInteraction()
                onPreviousVideo()
            },
            onAdvanceQueue = {
                onHudInteraction()
                onAdvanceQueue()
            },
            onToggleFullscreen = {
                onHudInteraction()
                onToggleFullscreen()
            },
            onPlaybackSpeedChanged = { speed ->
                onHudInteraction()
                onPlaybackSpeedChanged(speed)
                controller?.let { PlaybackSpeedPolicy.apply(it, speed) }
            },
            onSelectAutoQuality = {
                onHudInteraction()
                onSelectAutoQuality()
            },
            onSelectVideoTrack = {
                onHudInteraction()
                onSelectVideoTrack(it)
            },
            onSelectRemoteQuality = {
                onHudInteraction()
                onSelectRemoteQuality(it)
            },
            onSelectAutoAudio = {
                onHudInteraction()
                onSelectAutoAudio()
            },
            onSelectAudioTrack = {
                onHudInteraction()
                onSelectAudioTrack(it)
            },
            onPickExternalAudio = {
                onHudInteraction()
                onPickExternalAudio()
            },
            onRemoveExternalAudio = {
                onHudInteraction()
                onRemoveExternalAudio()
            },
            onDisableSubtitles = {
                onHudInteraction()
                onDisableSubtitles()
            },
            onSelectAutoSubtitles = {
                onHudInteraction()
                onSelectAutoSubtitles()
            },
            onSelectSubtitleTrack = {
                onHudInteraction()
                onSelectSubtitleTrack(it)
            },
            onPickExternalSubtitle = {
                onHudInteraction()
                onPickExternalSubtitle()
            },
            onRemoveExternalSubtitle = {
                onHudInteraction()
                onRemoveExternalSubtitle()
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (!hudVisible && (loading || isBuffering)) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        message?.let { errorText ->
            Text(
                text = errorText,
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 48.dp)
                    .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun WatchSeekFeedbackPill(
    direction: Int,
    seekStepSeconds: Int,
    modifier: Modifier = Modifier,
) {
    val label = if (seekStepSeconds == 10) {
        stringResource(if (direction < 0) R.string.seek_backward_feedback else R.string.seek_forward_feedback)
    } else {
        stringResource(
            if (direction < 0) R.string.seek_backward_feedback_seconds else R.string.seek_forward_feedback_seconds,
            seekStepSeconds,
        )
    }
    Text(
        text = label,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(20.dp))
            .padding(horizontal = 20.dp, vertical = 10.dp),
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
internal fun WatchHudOverlay(
    visible: Boolean,
    title: String,
    fullScreen: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    loading: Boolean,
    hasQueuedItems: Boolean,
    controllerReady: Boolean,
    positionMs: Long,
    durationMs: Long,
    isSeekable: Boolean,
    playbackSpeed: Float,
    availableVideoTracks: List<TrackOption>,
    qualityMenuVideoHeights: List<Int>,
    availableAudioTracks: List<TrackOption>,
    availableSubtitleTracks: List<TrackOption>,
    externalAudioUri: String,
    externalAudioLabel: String,
    externalSubtitleUri: String,
    audioOnly: Boolean,
    isLocalVideo: Boolean,
    qualityChangeBusy: Boolean,
    subtitlesActive: Boolean,
    onMenuOpenChanged: (Boolean) -> Unit,
    onPlayPause: () -> Unit,
    onSeekChange: (Long) -> Unit,
    onSeekCommit: () -> Unit,
    onPreviousVideo: () -> Unit,
    onAdvanceQueue: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onPlaybackSpeedChanged: (Float) -> Unit,
    onSelectAutoQuality: () -> Unit,
    onSelectVideoTrack: (TrackOption) -> Unit,
    onSelectRemoteQuality: (Int) -> Unit,
    onSelectAutoAudio: () -> Unit,
    onSelectAudioTrack: (TrackOption) -> Unit,
    onPickExternalAudio: () -> Unit,
    onRemoveExternalAudio: () -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectAutoSubtitles: () -> Unit,
    onSelectSubtitleTrack: (TrackOption) -> Unit,
    onPickExternalSubtitle: () -> Unit,
    onRemoveExternalSubtitle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var settingsExpanded by remember { mutableStateOf(false) }
    var settingsSection by remember { mutableStateOf("root") }

    LaunchedEffect(visible) {
        if (!visible) {
            settingsExpanded = false
            onMenuOpenChanged(false)
        }
    }

    LaunchedEffect(settingsExpanded) {
        onMenuOpenChanged(settingsExpanded)
        if (!settingsExpanded) settingsSection = "root"
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        val insetsModifier = if (fullScreen) {
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        } else {
            Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = 0.68f),
                            Color.Black.copy(alpha = 0.28f),
                            Color.Black.copy(alpha = 0.72f),
                        ),
                    ),
                )
                .then(insetsModifier)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (fullScreen) {
                    IconButton(onClick = onToggleFullscreen) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.exit_full_screen),
                            tint = Color.White,
                        )
                    }
                    Text(
                        text = title,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                IconButton(
                    enabled = controllerReady && !audioOnly,
                    onClick = {
                        when {
                            subtitlesActive -> onDisableSubtitles()
                            availableSubtitleTracks.isNotEmpty() || externalSubtitleUri.isNotBlank() -> onSelectAutoSubtitles()
                            else -> {
                                settingsSection = "subtitles"
                                settingsExpanded = true
                            }
                        }
                    },
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_closed_caption),
                        contentDescription = stringResource(R.string.subtitles_toggle),
                        tint = if (subtitlesActive) DarkColorScheme.primary else Color.White,
                    )
                }
                Box {
                    IconButton(
                        enabled = controllerReady,
                        onClick = {
                            settingsSection = "root"
                            settingsExpanded = true
                        },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_settings),
                            contentDescription = stringResource(R.string.playback_settings),
                            tint = Color.White,
                        )
                    }
                    WatchHudSettingsMenu(
                        expanded = settingsExpanded,
                        section = settingsSection,
                        onSectionChange = { settingsSection = it },
                        onDismiss = { settingsExpanded = false },
                        playbackSpeed = playbackSpeed,
                        availableVideoTracks = availableVideoTracks,
                        qualityMenuVideoHeights = qualityMenuVideoHeights,
                        availableAudioTracks = availableAudioTracks,
                        availableSubtitleTracks = availableSubtitleTracks,
                        externalAudioUri = externalAudioUri,
                        externalAudioLabel = externalAudioLabel,
                        externalSubtitleUri = externalSubtitleUri,
                        audioOnly = audioOnly,
                        isLocalVideo = isLocalVideo,
                        qualityChangeBusy = qualityChangeBusy,
                        onPlaybackSpeedChanged = onPlaybackSpeedChanged,
                        onSelectAutoQuality = onSelectAutoQuality,
                        onSelectVideoTrack = onSelectVideoTrack,
                        onSelectRemoteQuality = onSelectRemoteQuality,
                        onSelectAutoAudio = onSelectAutoAudio,
                        onSelectAudioTrack = onSelectAudioTrack,
                        onPickExternalAudio = onPickExternalAudio,
                        onRemoveExternalAudio = onRemoveExternalAudio,
                        onDisableSubtitles = onDisableSubtitles,
                        onSelectAutoSubtitles = onSelectAutoSubtitles,
                        onSelectSubtitleTrack = onSelectSubtitleTrack,
                        onPickExternalSubtitle = onPickExternalSubtitle,
                        onRemoveExternalSubtitle = onRemoveExternalSubtitle,
                    )
                }
            }

            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onPreviousVideo,
                    enabled = !loading,
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.42f)),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_previous),
                        contentDescription = stringResource(R.string.previous_video),
                        tint = Color.White,
                    )
                }
                if (loading || isBuffering) {
                    Box(
                        modifier = Modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.48f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                    }
                } else {
                    IconButton(
                        onClick = onPlayPause,
                        enabled = controllerReady,
                        modifier = Modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.48f)),
                    ) {
                        Icon(
                            painter = painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow),
                            contentDescription = stringResource(if (isPlaying) R.string.pause else R.string.play),
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onAdvanceQueue,
                    enabled = hasQueuedItems && !loading,
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.42f)),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_next),
                        contentDescription = stringResource(R.string.next_in_queue),
                        tint = if (hasQueuedItems && !loading) Color.White else Color.White.copy(alpha = 0.38f),
                    )
                }
            }

            Column(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                val seekBarLabel = stringResource(R.string.playback_seek_bar)
                val maxRange = durationMs.coerceAtLeast(1L).toFloat()
                val clampedPos = positionMs.coerceIn(0L, durationMs.coerceAtLeast(1L))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${WatchHudPolicy.formatDurationMs(positionMs)} / ${WatchHudPolicy.formatDurationMs(durationMs)}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(start = 6.dp, end = 8.dp),
                    )
                    Slider(
                        value = clampedPos.toFloat(),
                        onValueChange = { onSeekChange(it.toLong()) },
                        onValueChangeFinished = onSeekCommit,
                        valueRange = 0f..maxRange,
                        enabled = durationMs > 0L && isSeekable,
                        colors = SliderDefaults.colors(
                            thumbColor = DarkColorScheme.primary,
                            activeTrackColor = DarkColorScheme.primary,
                            inactiveTrackColor = Color.White.copy(alpha = 0.35f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp)
                            .semantics { contentDescription = seekBarLabel },
                    )
                    Spacer(Modifier.width(4.dp))
                    IconButton(
                        onClick = onToggleFullscreen,
                        modifier = Modifier.testTag(
                            if (fullScreen) PLAYBACK_FULLSCREEN_EXIT_TAG else PLAYBACK_FULLSCREEN_ENTER_TAG,
                        ),
                    ) {
                        Icon(
                            painter = painterResource(
                                if (fullScreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen,
                            ),
                            contentDescription = stringResource(
                                if (fullScreen) R.string.exit_full_screen else R.string.full_screen,
                            ),
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WatchHudSettingsMenu(
    expanded: Boolean,
    section: String,
    onSectionChange: (String) -> Unit,
    onDismiss: () -> Unit,
    playbackSpeed: Float,
    availableVideoTracks: List<TrackOption>,
    qualityMenuVideoHeights: List<Int>,
    availableAudioTracks: List<TrackOption>,
    availableSubtitleTracks: List<TrackOption>,
    externalAudioUri: String,
    externalAudioLabel: String,
    externalSubtitleUri: String,
    audioOnly: Boolean,
    isLocalVideo: Boolean,
    qualityChangeBusy: Boolean,
    onPlaybackSpeedChanged: (Float) -> Unit,
    onSelectAutoQuality: () -> Unit,
    onSelectVideoTrack: (TrackOption) -> Unit,
    onSelectRemoteQuality: (Int) -> Unit,
    onSelectAutoAudio: () -> Unit,
    onSelectAudioTrack: (TrackOption) -> Unit,
    onPickExternalAudio: () -> Unit,
    onRemoveExternalAudio: () -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectAutoSubtitles: () -> Unit,
    onSelectSubtitleTrack: (TrackOption) -> Unit,
    onPickExternalSubtitle: () -> Unit,
    onRemoveExternalSubtitle: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        when (section) {
            "root" -> {
                DropdownMenuItem(
                    text = {
                        val speedLabel = "${"%.2f".format(Locale.ROOT, playbackSpeed).trimEnd('0').trimEnd('.')}×"
                        Text("${stringResource(R.string.playback_speed)} · $speedLabel")
                    },
                    onClick = { onSectionChange("speed") },
                )
                if (isLocalVideo || !audioOnly) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.video_quality)) },
                        onClick = { onSectionChange("quality") },
                    )
                }
                if (!audioOnly) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.audio_track)) },
                        onClick = { onSectionChange("audio") },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.subtitles)) },
                        onClick = { onSectionChange("subtitles") },
                    )
                }
            }
            "speed" -> {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.back)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { onSectionChange("root") },
                )
                (1..8).map { it * 0.25f }.forEach { speed ->
                    val label = "${"%.2f".format(Locale.ROOT, speed).trimEnd('0').trimEnd('.')}×"
                    DropdownMenuItem(
                        text = { Text(label) },
                        trailingIcon = if (speed == playbackSpeed) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else null,
                        onClick = {
                            onDismiss()
                            onPlaybackSpeedChanged(speed)
                        },
                    )
                }
            }
            "quality" -> {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.back)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { onSectionChange("root") },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.track_auto)) },
                    enabled = !qualityChangeBusy,
                    onClick = {
                        onDismiss()
                        onSelectAutoQuality()
                    },
                )
                availableVideoTracks.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        trailingIcon = if (option.selected) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else null,
                        enabled = !qualityChangeBusy,
                        onClick = {
                            onDismiss()
                            onSelectVideoTrack(option)
                        },
                    )
                }
                qualityMenuVideoHeights
                    .filterNot { height -> availableVideoTracks.any { it.videoHeight == height } }
                    .forEach { height ->
                        DropdownMenuItem(
                            text = { Text("${height}p") },
                            enabled = !qualityChangeBusy,
                            onClick = {
                                onDismiss()
                                onSelectRemoteQuality(height)
                            },
                        )
                    }
            }
            "audio" -> {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.back)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { onSectionChange("root") },
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            if (externalAudioUri.isBlank()) stringResource(R.string.external_audio_choose)
                            else stringResource(R.string.external_audio_loaded_menu, externalAudioLabel),
                        )
                    },
                    onClick = {
                        onDismiss()
                        onPickExternalAudio()
                    },
                )
                if (externalAudioUri.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.external_audio_remove)) },
                        onClick = {
                            onDismiss()
                            onRemoveExternalAudio()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.track_auto)) },
                    onClick = {
                        onDismiss()
                        onSelectAutoAudio()
                    },
                )
                availableAudioTracks.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        trailingIcon = if (option.selected) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else null,
                        onClick = {
                            onDismiss()
                            onSelectAudioTrack(option)
                        },
                    )
                }
            }
            "subtitles" -> {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.back)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { onSectionChange("root") },
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (externalSubtitleUri.isBlank()) R.string.subtitles_choose_file else R.string.subtitles_loaded,
                            ),
                        )
                    },
                    onClick = {
                        onDismiss()
                        onPickExternalSubtitle()
                    },
                )
                if (externalSubtitleUri.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.subtitles_remove_file)) },
                        onClick = {
                            onDismiss()
                            onRemoveExternalSubtitle()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.subtitles_off)) },
                    onClick = {
                        onDismiss()
                        onDisableSubtitles()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.track_auto)) },
                    onClick = {
                        onDismiss()
                        onSelectAutoSubtitles()
                    },
                )
                availableSubtitleTracks.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        trailingIcon = if (option.selected) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else null,
                        onClick = {
                            onDismiss()
                            onSelectSubtitleTrack(option)
                        },
                    )
                }
            }
        }
    }
}
