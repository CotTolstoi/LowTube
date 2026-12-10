package com.lowtube.android.ui.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.LocalVideoSource
import com.lowtube.android.model.VideoItem
import com.lowtube.android.playback.PlaybackDecoderDiagnostics
import com.lowtube.android.playback.VideoDecoderSnapshot
import com.lowtube.android.ui.main.VideoThumbnailPolicy
import java.util.Locale

@Composable
internal fun ChannelFollowControl(
    isFollowing: Boolean,
    contentColor: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
    ) {
        Text(stringResource(if (isFollowing) R.string.followed else R.string.follow))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WatchDetailsPane(
    watchedVideo: VideoItem,
    channelSubscriberCount: String,
    chapters: List<YoutubeChapter>,
    localAudioTrack: LocalAudioTrack?,
    localVideoSource: LocalVideoSource?,
    audioOnly: Boolean,
    activeRating: String?,
    ratingBusy: Boolean,
    ratingMessage: String,
    showGuestRatingPrompt: Boolean,
    isFollowing: Boolean,
    hasQueuedItems: Boolean,
    loading: Boolean,
    controllerReady: Boolean,
    canStartOver: Boolean,
    message: String?,
    playbackSpeed: Float,
    decoderSnapshot: VideoDecoderSnapshot,
    availableVideoTracks: List<TrackOption>,
    qualityMenuVideoHeights: List<Int>,
    availableAudioTracks: List<TrackOption>,
    availableSubtitleTracks: List<TrackOption>,
    externalAudioUri: String,
    externalAudioLabel: String,
    externalSubtitleUri: String,
    qualityChangeBusy: Boolean,
    commentsCountText: String,
    relatedVideos: List<VideoItem>,
    relatedVideosContinuation: String?,
    relatedVideosLoading: Boolean,
    relatedVideosLoaded: Boolean,
    relatedVideosMessage: String,
    onLike: () -> Unit,
    onDislike: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onCopyUrl: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenDescription: () -> Unit,
    onOpenComments: () -> Unit,
    onRequestSessionSignIn: (() -> Unit)?,
    onBrowseChannel: (String) -> Unit,
    onToggleFollow: () -> Unit,
    onSeekToChapter: (Long) -> Unit,
    onPreviousVideo: () -> Unit,
    onAdvanceQueue: () -> Unit,
    onStartOver: () -> Unit,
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
    onPlayRelatedVideo: (VideoItem) -> Unit,
    onAddRelatedVideoToQueue: (VideoItem) -> Unit,
    onPlayNextRelatedVideo: (VideoItem) -> Unit,
    onSaveRelatedVideoToWatchLater: (VideoItem) -> Unit,
    onLoadMoreRelatedVideos: (String?) -> Unit,
) {
    var speedMenuExpanded by remember { mutableStateOf(false) }
    var qualityMenuExpanded by remember { mutableStateOf(false) }
    var audioMenuExpanded by remember { mutableStateOf(false) }
    var subtitleMenuExpanded by remember { mutableStateOf(false) }

    val isRegularYouTubeVideo = localAudioTrack == null && YOUTUBE_COMMENT_VIDEO_ID.matches(watchedVideo.id)

    if ((audioOnly && localVideoSource == null) || localAudioTrack != null) {
        Text(stringResource(R.string.audio_only_playback), style = MaterialTheme.typography.titleMedium)
    }
    Text(watchedVideo.title, style = MaterialTheme.typography.titleLarge)

    if (isRegularYouTubeVideo) {
        WatchActionBar(
            activeRating = activeRating,
            ratingBusy = ratingBusy,
            ratingMessage = ratingMessage,
            showGuestSignInPrompt = showGuestRatingPrompt,
            onLike = onLike,
            onDislike = onDislike,
            onSave = onSave,
            onShare = onShare,
            onCopyUrl = onCopyUrl,
            onOpenQueue = onOpenQueue,
            onRequestSessionSignIn = onRequestSessionSignIn,
        )
    }

    if (watchedVideo.channel.isNotBlank()) {
        val canBrowseChannel = localAudioTrack == null && YOUTUBE_CHANNEL_ID_REGEX.matches(watchedVideo.channelId)
        WatchChannelRow(
            channelName = watchedVideo.channel,
            avatarUrl = watchedVideo.channelAvatarUrl,
            subscriberCountText = channelSubscriberCount,
            canBrowseChannel = canBrowseChannel,
            isFollowing = isFollowing,
            onBrowseChannel = { onBrowseChannel("https://www.youtube.com/channel/${watchedVideo.channelId}") },
            onToggleFollow = onToggleFollow,
        )
    }

    val viewsAndDate = rememberViewsAndDateLabel(watchedVideo.viewCount, watchedVideo.published)
    if (localAudioTrack == null && (viewsAndDate.isNotBlank() || watchedVideo.description.isNotBlank())) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenDescription),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (viewsAndDate.isNotBlank()) {
                    Text(viewsAndDate, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (watchedVideo.description.isNotBlank()) {
                    Text(
                        text = watchedVideo.description,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.show_more),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }

    if (localAudioTrack == null && chapters.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.video_chapters), style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                chapters.forEach { chapter ->
                    AssistChip(
                        onClick = { onSeekToChapter(chapter.positionMs) },
                        label = {
                            Text(
                                "${chapter.timestamp}  ${chapter.title}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
    }

    if (isRegularYouTubeVideo) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenComments),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.youtube_comments), style = MaterialTheme.typography.titleMedium)
                    if (commentsCountText.isNotBlank()) {
                        Text(commentsCountText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(stringResource(R.string.show_comments), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }

    if (localAudioTrack == null) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(onClick = onPreviousVideo, enabled = !loading) { Text(stringResource(R.string.previous_video)) }
            if (hasQueuedItems) {
                TextButton(onClick = onAdvanceQueue, enabled = !loading) { Text(stringResource(R.string.next_in_queue)) }
            }
            TextButton(
                modifier = Modifier.testTag(PLAYBACK_START_OVER_TEST_TAG),
                enabled = !loading && canStartOver,
                onClick = onStartOver,
            ) { Text(stringResource(R.string.start_over)) }
        }
    }

    if (localAudioTrack == null && (localVideoSource != null || !audioOnly)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.playback_diagnostics), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(
                    R.string.video_decoder_name,
                    decoderSnapshot.name.ifBlank { stringResource(R.string.video_decoder_waiting) },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (decoderSnapshot.inputFormat.isNotBlank()) {
                Text(stringResource(R.string.video_input_format, decoderSnapshot.inputFormat), style = MaterialTheme.typography.bodySmall)
            }
            val hardwareStatus = when (decoderSnapshot.hardwareStatus) {
                PlaybackDecoderDiagnostics.HARDWARE_STATUS_HARDWARE -> R.string.video_hardware_yes
                PlaybackDecoderDiagnostics.HARDWARE_STATUS_SOFTWARE -> R.string.video_hardware_no
                else -> R.string.video_hardware_unknown
            }
            Text(stringResource(R.string.video_hardware_status, stringResource(hardwareStatus)), style = MaterialTheme.typography.bodySmall)
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.playback_speed), style = MaterialTheme.typography.bodyLarge)
        Box {
            TextButton(onClick = { speedMenuExpanded = true }) {
                Text("${"%.2f".format(Locale.ROOT, playbackSpeed).trimEnd('0').trimEnd('.')}×")
            }
            DropdownMenu(expanded = speedMenuExpanded, onDismissRequest = { speedMenuExpanded = false }) {
                (1..8).map { it * 0.25f }.forEach { speed ->
                    DropdownMenuItem(
                        text = { Text("${"%.2f".format(Locale.ROOT, speed).trimEnd('0').trimEnd('.')}×") },
                        onClick = {
                            speedMenuExpanded = false
                            onPlaybackSpeedChanged(speed)
                        },
                    )
                }
            }
        }
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (localAudioTrack == null && (localVideoSource != null || !audioOnly)) {
            Box {
                TextButton(onClick = { qualityMenuExpanded = true }, enabled = controllerReady) {
                    Text(stringResource(R.string.video_quality))
                }
                DropdownMenu(expanded = qualityMenuExpanded, onDismissRequest = { qualityMenuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.track_auto)) },
                        enabled = controllerReady && !qualityChangeBusy,
                        onClick = {
                            qualityMenuExpanded = false
                            onSelectAutoQuality()
                        },
                    )
                    availableVideoTracks.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.label) },
                            trailingIcon = if (option.selected) {
                                { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(18.dp)) }
                            } else null,
                            enabled = controllerReady && !qualityChangeBusy,
                            onClick = {
                                qualityMenuExpanded = false
                                onSelectVideoTrack(option)
                            },
                        )
                    }
                    qualityMenuVideoHeights
                        .filterNot { height -> availableVideoTracks.any { it.videoHeight == height } }
                        .forEach { height ->
                            DropdownMenuItem(
                                text = { Text("${height}p") },
                                enabled = controllerReady && !qualityChangeBusy,
                                onClick = {
                                    qualityMenuExpanded = false
                                    onSelectRemoteQuality(height)
                                },
                            )
                        }
                }
            }
        }
        Box {
            TextButton(
                onClick = { audioMenuExpanded = true },
                enabled = controllerReady && localAudioTrack == null && !audioOnly,
            ) {
                Text(stringResource(R.string.audio_track))
            }
            DropdownMenu(expanded = audioMenuExpanded, onDismissRequest = { audioMenuExpanded = false }) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (externalAudioUri.isBlank()) stringResource(R.string.external_audio_choose)
                            else stringResource(R.string.external_audio_loaded_menu, externalAudioLabel),
                        )
                    },
                    enabled = controllerReady && localAudioTrack == null && !audioOnly,
                    onClick = {
                        audioMenuExpanded = false
                        onPickExternalAudio()
                    },
                )
                if (externalAudioUri.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.external_audio_remove)) },
                        onClick = {
                            audioMenuExpanded = false
                            onRemoveExternalAudio()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.track_auto)) },
                    onClick = {
                        audioMenuExpanded = false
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
                            audioMenuExpanded = false
                            onSelectAudioTrack(option)
                        },
                    )
                }
            }
        }
        Box {
            TextButton(
                onClick = { subtitleMenuExpanded = true },
                enabled = controllerReady && localAudioTrack == null && !audioOnly,
            ) {
                Text(stringResource(R.string.subtitles))
            }
            DropdownMenu(expanded = subtitleMenuExpanded, onDismissRequest = { subtitleMenuExpanded = false }) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (externalSubtitleUri.isBlank()) R.string.subtitles_choose_file else R.string.subtitles_loaded,
                            ),
                        )
                    },
                    enabled = controllerReady && localAudioTrack == null,
                    onClick = {
                        subtitleMenuExpanded = false
                        onPickExternalSubtitle()
                    },
                )
                if (externalSubtitleUri.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.subtitles_remove_file)) },
                        onClick = {
                            subtitleMenuExpanded = false
                            onRemoveExternalSubtitle()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.subtitles_off)) },
                    onClick = {
                        subtitleMenuExpanded = false
                        onDisableSubtitles()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.track_auto)) },
                    onClick = {
                        subtitleMenuExpanded = false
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
                            subtitleMenuExpanded = false
                            onSelectSubtitleTrack(option)
                        },
                    )
                }
            }
        }
    }

    if (loading || !controllerReady) {
        CircularProgressIndicator()
        Text(stringResource(R.string.resolving_stream))
    }
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    if (isRegularYouTubeVideo) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(10.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.related_videos), style = MaterialTheme.typography.titleMedium)
            if (relatedVideosLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (relatedVideosMessage.isNotBlank()) {
                Text(relatedVideosMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { onLoadMoreRelatedVideos(relatedVideosContinuation) }, enabled = !relatedVideosLoading) {
                    Text(stringResource(R.string.retry))
                }
            }
            if (relatedVideosLoaded && relatedVideos.isEmpty() && relatedVideosMessage.isBlank()) {
                Text(stringResource(R.string.related_videos_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            relatedVideos.forEach { item ->
                WatchRelatedVideoRow(
                    item = item,
                    onPlay = { onPlayRelatedVideo(item) },
                    onAddToQueue = { onAddRelatedVideoToQueue(item) },
                    onPlayNext = { onPlayNextRelatedVideo(item) },
                    onSaveWatchLater = { onSaveRelatedVideoToWatchLater(item) },
                )
            }
            relatedVideosContinuation?.let { continuation ->
                TextButton(
                    onClick = { onLoadMoreRelatedVideos(continuation) },
                    enabled = !relatedVideosLoading,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(stringResource(if (relatedVideosLoading) R.string.comments_loading else R.string.related_videos_load_more))
                }
            }
        }
    }
}

@Composable
private fun WatchRelatedVideoRow(
    item: VideoItem,
    onPlay: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlayNext: () -> Unit,
    onSaveWatchLater: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = VideoThumbnailPolicy.resolve(item),
            contentDescription = null,
            modifier = Modifier
                .weight(0.9f)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Crop,
        )
        Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(item.channel, item.duration).filter(String::isNotBlank).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onAddToQueue,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.add_to_queue), style = MaterialTheme.typography.labelSmall) }
                TextButton(
                    onClick = onPlayNext,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.play_next), style = MaterialTheme.typography.labelSmall) }
                TextButton(
                    onClick = onSaveWatchLater,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.watch_later), style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}
