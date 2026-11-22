package com.lowtube.android.ui.playback

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.text.DateFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Locale
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.MimeTypes.VIDEO_H264
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.lowtube.android.R
import com.lowtube.android.AppLocale
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.LocalVideoSource
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.ResolvedVideoStream
import com.lowtube.android.model.VideoItem
import com.lowtube.android.playback.PlaybackService
import com.lowtube.android.playback.PlaybackDecoderDiagnostics
import com.lowtube.android.playback.PlaybackArtworkPolicy
import com.lowtube.android.playback.PlaybackSpeedPolicy
import com.lowtube.android.playback.EXTERNAL_AUDIO_LABEL
import com.lowtube.android.playback.EXTERNAL_AUDIO_MIME_TYPE
import com.lowtube.android.playback.EXTERNAL_AUDIO_URI
import com.lowtube.android.playback.COMPANION_AUDIO_URI
import com.lowtube.android.playback.COMPANION_AUDIO_MIME_TYPE
import com.lowtube.android.playback.COMPANION_AUDIO_USER_AGENT
import com.lowtube.android.playback.AVAILABLE_VIDEO_HEIGHTS_EXTRA
import com.lowtube.android.playback.PLAYBACK_USER_AGENT_EXTRA
import com.lowtube.android.playback.PLAYBACK_RESOLVER_CLIENT_EXTRA
import com.lowtube.android.playback.youtubeCaptionConfigurations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

private val YOUTUBE_COMMENT_VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
private const val QUALITY_SWITCH_CONFIRMATION_POSITION_MS = 3_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackScreen(
    video: VideoItem,
    playbackRequestId: Long,
    browserRatingAvailable: Boolean = false,
    googleRatingAvailable: Boolean = false,
    onRateYouTubeVideo: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, done ->
        done(Result.failure(IllegalStateException("Import an active YouTube browser session first.")))
    },
    onSaveBrowserYouTubeWatchLater: (String, (Result<Unit>) -> Unit) -> Unit = { _, done ->
        done(Result.failure(IllegalStateException("Import an active YouTube browser session first.")))
    },
    onPostGoogleYouTubeComment: (String, String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, _, done ->
        done(Result.failure(IllegalStateException("Sign in with Google before commenting.")))
    },
    onReplyGoogleYouTubeComment: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, done ->
        done(Result.failure(IllegalStateException("Sign in with Google before replying.")))
    },
    isFollowing: Boolean,
    onToggleFollow: (VideoItem) -> Boolean,
    localAudioTrack: LocalAudioTrack?,
    localVideoSource: LocalVideoSource? = null,
    library: LocalLibraryRepository,
    playbackPreferences: PlaybackStreamPreferences,
    playbackSpeed: Float,
    resumePlayback: Boolean,
    autoRecover: Boolean = true,
    preloadNext: Boolean,
    onPlaybackSpeedChanged: (Float) -> Unit,
    autoNext: Boolean,
    hasQueuedItems: Boolean,
    queueHeadRowId: Long?,
    onResolveNextQueueEntry: suspend () -> QueueEntry?,
    onIsQueueHead: (Long) -> Boolean,
    onPreloadedQueueEntryStarted: (QueueEntry) -> Unit,
    onPlaybackReady: () -> Unit,
    onAdvanceQueue: () -> Unit,
    onPreviousVideo: () -> Unit,
    onPlayRelatedVideo: (VideoItem) -> Unit = {},
    onAddRelatedVideoToQueue: (VideoItem) -> Unit = {},
    onSaveRelatedVideoToWatchLater: (VideoItem) -> Unit = {},
    onBack: () -> Unit,
    canNavigateShortsBack: Boolean = false,
    canNavigateShortsForward: Boolean = false,
    isLoadingMoreShorts: Boolean = false,
    onNavigateShorts: (Int) -> Unit = {},
    inPictureInPictureMode: Boolean = false,
    onPictureInPictureEligibilityChanged: (Boolean, Boolean) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val hostActivity = context as? Activity
    val originalRequestedOrientation = remember(hostActivity) {
        hostActivity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val repository = remember(context) { InnerTubeSearchRepository(context.applicationContext) }
    val decoderPreferences = remember(context) {
        context.getSharedPreferences(PlaybackDecoderDiagnostics.PREFERENCES_NAME, Context.MODE_PRIVATE)
    }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var videoPlayerView by remember(video.id, playbackRequestId) { mutableStateOf<PlayerView?>(null) }
    var seekFeedbackDirection by remember(video.id, playbackRequestId) { mutableIntStateOf(0) }
    var seekFeedbackSequence by remember(video.id, playbackRequestId) { mutableIntStateOf(0) }
    var decoderSnapshot by remember(video.id, playbackRequestId) { mutableStateOf(PlaybackDecoderDiagnostics.read(decoderPreferences)) }
    var message by remember { mutableStateOf<String?>(null) }
    var ratingBusy by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var ratingMessage by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var watchLaterBusy by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var watchLaterMessage by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var speedMenuExpanded by remember { mutableStateOf(false) }
    var qualityMenuExpanded by remember { mutableStateOf(false) }
    var audioMenuExpanded by remember { mutableStateOf(false) }
    var subtitleMenuExpanded by remember { mutableStateOf(false) }
    var fullScreen by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var externalAudioUri by rememberSaveable(video.id, localAudioTrack?.uri) { mutableStateOf("") }
    var externalAudioLabel by rememberSaveable(video.id, localAudioTrack?.uri) { mutableStateOf("") }
    var externalSubtitleUri by rememberSaveable(video.id, localAudioTrack?.uri) { mutableStateOf("") }
    var availableVideoTracks by remember { mutableStateOf(emptyList<TrackOption>()) }
    var availableStreamVideoHeights by remember { mutableStateOf(emptyList<Int>()) }
    var availableAudioTracks by remember { mutableStateOf(emptyList<TrackOption>()) }
    var availableSubtitleTracks by remember { mutableStateOf(emptyList<TrackOption>()) }
    val currentItemVideoHeights = controller?.currentMediaItem?.mediaMetadata?.extras
        ?.getString(AVAILABLE_VIDEO_HEIGHTS_EXTRA)
        ?.split(',')
        ?.mapNotNull(String::toIntOrNull)
        .orEmpty()
    val qualityMenuVideoHeights = availableStreamVideoHeights.ifEmpty { currentItemVideoHeights }
    var qualityRollback by remember { mutableStateOf<QualityPlaybackRollback?>(null) }
    var loading by remember(video.id, playbackRequestId) { mutableStateOf(true) }
    var shouldResumePlayback by rememberSaveable(video.id, playbackRequestId, localAudioTrack?.uri) { mutableStateOf(true) }
    var watchedVideo by remember(video.id, playbackRequestId) { mutableStateOf(video) }
    val chapters = remember(watchedVideo.description) { YoutubeChapterParser.parse(watchedVideo.description) }
    var descriptionExpanded by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var commentsExpanded by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var commentsNewestFirst by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var comments by remember(video.id, playbackRequestId) { mutableStateOf(emptyList<com.lowtube.android.model.YouTubeComment>()) }
    var commentsContinuation by remember(video.id, playbackRequestId) { mutableStateOf<String?>(null) }
    var commentsCountText by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var commentsBusy by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var commentsLoaded by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var commentsMessage by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var relatedVideos by remember(video.id, playbackRequestId) { mutableStateOf(emptyList<VideoItem>()) }
    var relatedVideosContinuation by remember(video.id, playbackRequestId) { mutableStateOf<String?>(null) }
    var relatedVideosLoading by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var relatedVideosLoaded by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var relatedVideosMessage by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var commentDraft by rememberSaveable(video.id, playbackRequestId) { mutableStateOf("") }
    var commentPostBusy by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var commentPostMessage by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var replyingToCommentId by remember(video.id, playbackRequestId) { mutableStateOf<String?>(null) }
    var replyDraft by rememberSaveable(video.id, playbackRequestId) { mutableStateOf("") }
    var replyBusy by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var replyMessage by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var expandedCommentReplyIds by remember(video.id, playbackRequestId) { mutableStateOf(emptySet<String>()) }
    var commentReplies by remember(video.id, playbackRequestId) { mutableStateOf(emptyMap<String, List<com.lowtube.android.model.YouTubeComment>>()) }
    var commentReplyContinuations by remember(video.id, playbackRequestId) { mutableStateOf(emptyMap<String, String?>()) }
    var commentReplyBusyIds by remember(video.id, playbackRequestId) { mutableStateOf(emptySet<String>()) }
    var commentReplyErrors by remember(video.id, playbackRequestId) { mutableStateOf(emptyMap<String, String>()) }
    val historyGeneration = remember(library, video.id, playbackRequestId) { library.watchHistoryGeneration }
    var displayedFollowState by remember(video.id, playbackRequestId) { mutableStateOf(isFollowing) }
    var readyNotified by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var endedHandled by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var recoveryAttempts by remember(video.id, playbackRequestId, localAudioTrack?.uri) { mutableStateOf(0) }
    var recoveryInProgress by remember(video.id, playbackRequestId, localAudioTrack?.uri) { mutableStateOf(false) }
    var recoveryJob by remember(video.id, playbackRequestId, localAudioTrack?.uri) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var recoveryCompletion by remember(video.id, playbackRequestId, localAudioTrack?.uri) {
        mutableStateOf<CompletableDeferred<PlaybackException?>?>(null)
    }
    var preloadAttemptedVideoId by remember { mutableStateOf<String?>(null) }
    var stagedQueueEntry by remember { mutableStateOf<QueueEntry?>(null) }
    var stagedQueueJob by remember { mutableStateOf<Job?>(null) }
    var qualityChangeJob by remember { mutableStateOf<Job?>(null) }
    var resolvingQueueRowId by remember { mutableStateOf<Long?>(null) }
    var lastObservedDurationMs by remember(video.id, playbackRequestId) { mutableStateOf(0L) }
    val latestPlaybackRequestId by rememberUpdatedState(playbackRequestId)
    val playbackScope = rememberCoroutineScope()
    LaunchedEffect(qualityRollback) {
        val pending = qualityRollback ?: return@LaunchedEffect
        while (qualityRollback == pending) {
            delay(250)
            val active = controller
            val sameItem = pending.matches(active?.currentMediaItem, latestPlaybackRequestId)
            val playbackConfirmed = active != null && sameItem && active.isPlaying &&
                active.currentPosition >= pending.positionMs + QUALITY_SWITCH_CONFIRMATION_POSITION_MS
            if (!sameItem || playbackConfirmed) {
                if (qualityRollback == pending) qualityRollback = null
                break
            }
        }
    }
    fun loadComments(continuation: String? = null) {
        if (commentsBusy || localAudioTrack != null || watchedVideo.kind == "local-audio") return
        commentsBusy = true
        commentsMessage = ""
        playbackScope.launch {
            try {
                val page = repository.commentsPage(watchedVideo.id, continuation, AppLocale.language(context), commentsNewestFirst)
                comments = if (continuation == null) page.items else (comments + page.items).distinctBy { it.id }
                commentsContinuation = page.continuation
                commentsCountText = page.countText.ifBlank { commentsCountText }
                commentsLoaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                commentsMessage = failure.message ?: context.getString(R.string.youtube_comments_failed)
            } finally {
                commentsBusy = false
            }
        }
    }
    fun loadRelatedVideos(continuation: String? = null) {
        if (relatedVideosLoading || localAudioTrack != null || !YOUTUBE_COMMENT_VIDEO_ID.matches(video.id)) return
        relatedVideosLoading = true
        relatedVideosMessage = ""
        playbackScope.launch {
            try {
                val page = repository.relatedVideosPage(video.id, continuation, AppLocale.language(context))
                relatedVideos = (if (continuation == null) emptyList() else relatedVideos) + page.items
                relatedVideos = relatedVideos.distinctBy { it.kind + ":" + it.id }
                relatedVideosContinuation = page.continuation
                relatedVideosLoaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                relatedVideosMessage = failure.message ?: context.getString(R.string.related_videos_failed)
            } finally {
                relatedVideosLoading = false
            }
        }
    }
    LaunchedEffect(video.id, playbackRequestId, localAudioTrack?.uri) {
        if (localAudioTrack != null || !YOUTUBE_COMMENT_VIDEO_ID.matches(video.id)) return@LaunchedEffect
        loadRelatedVideos()
    }
    fun loadCommentReplies(comment: com.lowtube.android.model.YouTubeComment, continuation: String? = null) {
        val token = continuation ?: comment.replyContinuation ?: return
        if (comment.id in commentReplyBusyIds) return
        commentReplyBusyIds = commentReplyBusyIds + comment.id
        commentReplyErrors = commentReplyErrors - comment.id
        playbackScope.launch {
            try {
                val page = repository.commentsPage(watchedVideo.id, token, AppLocale.language(context), commentsNewestFirst)
                val existing = commentReplies[comment.id].orEmpty()
                commentReplies = commentReplies + (comment.id to (existing + page.items).distinctBy { it.id })
                commentReplyContinuations = commentReplyContinuations + (comment.id to page.continuation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                commentReplyErrors = commentReplyErrors + (comment.id to (failure.message ?: context.getString(R.string.youtube_comment_replies_failed)))
            } finally {
                commentReplyBusyIds = commentReplyBusyIds - comment.id
            }
        }
    }
    LaunchedEffect(isFollowing, video.id, playbackRequestId) {
        displayedFollowState = isFollowing
    }
    val latestAutoRecover by rememberUpdatedState(autoRecover)
    val latestAutoNext by rememberUpdatedState(autoNext)
    val latestPreloadNext by rememberUpdatedState(preloadNext)
    val latestHasQueuedItems by rememberUpdatedState(hasQueuedItems)
    val immersiveShorts = video.kind == "shorts" && localAudioTrack == null && !playbackPreferences.audioOnly
    val canUseVideoFullscreen = !immersiveShorts && localAudioTrack == null &&
        (localVideoSource != null || !playbackPreferences.audioOnly)

    LaunchedEffect(hostActivity, fullScreen, canUseVideoFullscreen) {
        val activity = hostActivity ?: return@LaunchedEffect
        val enabled = fullScreen && canUseVideoFullscreen
        activity.requestedOrientation = if (enabled) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else originalRequestedOrientation
        val insets = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (enabled) {
            insets.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(hostActivity) {
        onDispose {
            hostActivity?.requestedOrientation = originalRequestedOrientation
            hostActivity?.let { activity ->
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    BackHandler(enabled = fullScreen) { fullScreen = false }

    val seekBy: (Long) -> Unit = { offsetMs ->
        val activeController = controller
        if (activeController != null && activeController.isCurrentMediaItemSeekable) {
            val target = PlaybackSeekPolicy.target(
                currentPositionMs = activeController.currentPosition,
                durationMs = activeController.duration,
                offsetMs = offsetMs,
            )
            if (target != null) {
                activeController.seekTo(target)
                seekFeedbackDirection = if (offsetMs < 0L) -1 else 1
                seekFeedbackSequence++
            }
        }
    }

    LaunchedEffect(seekFeedbackSequence) {
        if (seekFeedbackSequence == 0) return@LaunchedEffect
        val sequence = seekFeedbackSequence
        delay(650)
        if (seekFeedbackSequence == sequence) seekFeedbackDirection = 0
    }

    DisposableEffect(decoderPreferences) {
        val mainHandler = Handler(Looper.getMainLooper())
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { preferences, _ ->
            val snapshot = PlaybackDecoderDiagnostics.read(preferences)
            mainHandler.post { decoderSnapshot = snapshot }
        }
        decoderPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { decoderPreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val latestResolveNextQueueEntry by rememberUpdatedState(onResolveNextQueueEntry)
    val latestIsQueueHead by rememberUpdatedState(onIsQueueHead)
    val latestOnPreloadedStarted by rememberUpdatedState(onPreloadedQueueEntryStarted)
    val latestPlaybackSpeed by rememberUpdatedState(playbackSpeed)
    val latestPlaybackPreferences by rememberUpdatedState(playbackPreferences)
    val genericTrackLabel = stringResource(R.string.track_generic)
    fun selectRemoteQuality(height: Int?) {
        val active = controller ?: return
        if (localAudioTrack != null || localVideoSource != null || qualityChangeJob?.isActive == true) return
        qualityChangeJob = playbackScope.launch {
            val current = active.currentMediaItem ?: return@launch
            val currentExtras = current.mediaMetadata.extras
            val requestId = currentExtras?.getLong(PLAYBACK_REQUEST_ID_EXTRA)
                ?.takeIf { currentExtras.containsKey(PLAYBACK_REQUEST_ID_EXTRA) }
                ?: latestPlaybackRequestId
            val queueRowId = currentExtras?.getLong(PRELOADED_QUEUE_ROW_ID_EXTRA)
                ?.takeIf { currentExtras.containsKey(PRELOADED_QUEUE_ROW_ID_EXTRA) }
            try {
                message = null
                val stream = withTimeout(25_000) {
                    repository.resolvePlayback(watchedVideo, latestPlaybackPreferences, preferredVideoHeight = height)
                }
                val externalAudio = externalAudioConfiguration(current)
                val externalSubtitle = externalSubtitleUri.takeIf(String::isNotBlank)?.let(Uri::parse)
                    ?.let { externalSubtitleConfiguration(context, it) }
                val wasPlaying = active.playWhenReady
                val resumePosition = active.currentPosition.coerceAtLeast(0L)
                val previousSpeed = active.playbackParameters.speed
                val updated = remoteMediaItem(
                    stream = stream,
                    externalAudio = externalAudio,
                    playbackRequestId = requestId,
                    queueRowId = queueRowId,
                    externalSubtitle = externalSubtitle,
                    qualitySwitchRequested = true,
                    requestedVideoHeight = height,
                )
                active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                    .build()
                applyPlaybackStreamPreferences(active, latestPlaybackPreferences, height)
                watchedVideo = stream.video
                availableStreamVideoHeights = stream.availableVideoHeights
                val currentIndex = active.currentMediaItemIndex.coerceAtLeast(0)
                qualityRollback = pendingQualityRollback(
                    existing = qualityRollback,
                    currentItem = current,
                    currentRequestId = requestId,
                    currentPositionMs = resumePosition,
                    isPlaying = active.isPlaying,
                ) ?: QualityPlaybackRollback(
                    mediaItem = current,
                    mediaId = current.mediaId,
                    positionMs = resumePosition,
                    wasPlaying = wasPlaying,
                    speed = previousSpeed,
                    playbackRequestId = requestId,
                    queueRowId = queueRowId,
                )
                active.replaceMediaItem(currentIndex, updated)
                active.seekTo(currentIndex, resumePosition)
                active.prepare()
                PlaybackSpeedPolicy.apply(active, previousSpeed)
                if (wasPlaying) active.play() else active.pause()
                message = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = failure.message ?: context.getString(R.string.playback_failed)
            } finally {
                qualityChangeJob = null
            }
        }
    }
    fun restoreQualityRollback(activePlayer: Player, rollback: QualityPlaybackRollback) {
        qualityRollback = null
        val currentIndex = activePlayer.currentMediaItemIndex.coerceAtLeast(0)
        activePlayer.replaceMediaItem(currentIndex, rollback.mediaItem)
        activePlayer.seekTo(currentIndex, rollback.positionMs)
        activePlayer.prepare()
        PlaybackSpeedPolicy.apply(activePlayer, rollback.speed)
        if (rollback.wasPlaying) activePlayer.play() else activePlayer.pause()
        message = context.getString(R.string.video_quality_switch_failed)
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val configuration = externalAudioConfiguration(context, uri)
        if (configuration == null) {
            message = context.getString(R.string.external_audio_unsupported)
            return@rememberLauncherForActivityResult
        }
        val alreadyPersisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        val canPersist = alreadyPersisted || runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
        if (!canPersist) {
            message = context.getString(R.string.subtitles_permission_error)
            return@rememberLauncherForActivityResult
        }
        if (!replaceExternalAudio(controller, configuration)) {
            if (!alreadyPersisted) runCatching {
                context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            message = context.getString(R.string.subtitles_player_unavailable)
            return@rememberLauncherForActivityResult
        }
        val previous = externalAudioUri
        externalAudioUri = uri.toString()
        externalAudioLabel = configuration.label
        message = context.getString(R.string.external_audio_loaded, configuration.label)
        if (previous.isNotBlank() && previous != uri.toString()) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val configuration = externalSubtitleConfiguration(context, uri)
        if (configuration == null) {
            message = context.getString(R.string.subtitles_unsupported_file)
            return@rememberLauncherForActivityResult
        }
        val alreadyPersisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        val canPersist = alreadyPersisted || runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
        if (!canPersist) {
            message = context.getString(R.string.subtitles_permission_error)
            return@rememberLauncherForActivityResult
        }
        if (!replaceExternalSubtitle(controller, configuration)) {
            if (!alreadyPersisted) runCatching {
                context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            message = context.getString(R.string.subtitles_player_unavailable)
            return@rememberLauncherForActivityResult
        }
        val previous = externalSubtitleUri
        externalSubtitleUri = uri.toString()
        message = context.getString(R.string.subtitles_loaded)
        if (previous.isNotBlank() && previous != uri.toString()) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(previous),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }
    val errorListener = remember(video.id, playbackRequestId, localAudioTrack?.uri, localVideoSource?.uri, playbackPreferences.audioOnly, autoNext, onPlaybackReady, onAdvanceQueue, onPreloadedQueueEntryStarted) {
        object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val active = controller ?: return
                availableVideoTracks = videoTrackOptions(tracks, genericTrackLabel)
                availableStreamVideoHeights = active.currentMediaItem?.mediaMetadata?.extras
                    ?.getString(AVAILABLE_VIDEO_HEIGHTS_EXTRA)
                    ?.split(',')
                    ?.mapNotNull(String::toIntOrNull)
                    .orEmpty()
                availableAudioTracks = trackOptions(tracks, C.TRACK_TYPE_AUDIO, active, genericTrackLabel)
                availableSubtitleTracks = trackOptions(tracks, C.TRACK_TYPE_TEXT, active, genericTrackLabel)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val staged = stagedQueueEntry ?: return
                if (mediaItem?.mediaId != staged.video.id) return
                val active = controller ?: return
                if (externalAudioUri.isNotBlank()) {
                    val previousAudio = externalAudioUri
                    externalAudioUri = ""
                    externalAudioLabel = ""
                    runCatching {
                        context.contentResolver.releasePersistableUriPermission(
                            Uri.parse(previousAudio), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                }
                if (lastObservedDurationMs > 0) {
                    library.recordWatchProgress(watchedVideo, lastObservedDurationMs, lastObservedDurationMs,
                        complete = true, historyGeneration = historyGeneration)
                }
                val previousItemCount = active.currentMediaItemIndex
                if (previousItemCount > 0) active.removeMediaItems(0, previousItemCount)
                watchedVideo = staged.video
                stagedQueueEntry = null
                stagedQueueJob?.cancel()
                stagedQueueJob = null
                preloadAttemptedVideoId = null
                latestOnPreloadedStarted(staged)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                onPictureInPictureEligibilityChanged(
                    PlaybackPictureInPicturePolicy.isEligible(
                        isPlaying = controller?.isPlaying == true,
                        playbackState = playbackState,
                        hasCurrentItem = controller?.currentMediaItem != null,
                        hasLocalAudioTrack = localAudioTrack != null,
                        audioOnly = playbackPreferences.audioOnly,
                    ),
                    immersiveShorts,
                )
                if (playbackState == Player.STATE_READY) {
                    controller?.duration?.takeIf { it > 0 }?.let { lastObservedDurationMs = it }
                }
                if (playbackState == Player.STATE_READY && recoveryInProgress) {
                    recoveryInProgress = false
                    loading = false
                    message = null
                    recoveryCompletion?.complete(null)
                }
                if (playbackState == Player.STATE_READY && !readyNotified) {
                    readyNotified = true
                    onPlaybackReady()
                }
                if (playbackState == Player.STATE_ENDED) {
                    if (localAudioTrack == null) controller?.let { active ->
                        library.recordWatchProgress(
                            watchedVideo,
                            active.currentPosition.coerceAtLeast(0),
                            active.duration.coerceAtLeast(0),
                            complete = true,
                            historyGeneration = historyGeneration,
                        )
                    }
                    if (localAudioTrack == null && autoNext && !endedHandled) {
                        endedHandled = true
                        onAdvanceQueue()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val active = controller
                onPictureInPictureEligibilityChanged(
                    PlaybackPictureInPicturePolicy.isEligible(
                        isPlaying = isPlaying,
                        playbackState = active?.playbackState ?: Player.STATE_IDLE,
                        hasCurrentItem = active?.currentMediaItem != null,
                        hasLocalAudioTrack = localAudioTrack != null,
                        audioOnly = playbackPreferences.audioOnly,
                    ),
                    immersiveShorts,
                )
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                shouldResumePlayback = playWhenReady
            }

            override fun onPlayerError(error: PlaybackException) {
                onPictureInPictureEligibilityChanged(false, immersiveShorts)
                recoveryCompletion?.let { pending ->
                    if (!pending.isCompleted) {
                        pending.complete(error)
                        return
                    }
                }
                val failedQualitySwitch = qualityRollback
                val activePlayer = controller
                val failedItemStillActive = failedQualitySwitch?.matches(
                    activePlayer?.currentMediaItem,
                    latestPlaybackRequestId,
                ) == true
                val switchNotYetConfirmed = failedQualitySwitch != null && activePlayer != null &&
                    activePlayer.currentPosition < failedQualitySwitch.positionMs + QUALITY_SWITCH_CONFIRMATION_POSITION_MS
                val qualityClientRetry = qualitySwitchAlternateClientRetry(
                    activePlayer?.currentMediaItem,
                    error,
                )
                if (failedQualitySwitch != null && activePlayer != null && failedItemStillActive &&
                    switchNotYetConfirmed && qualityClientRetry != null &&
                    qualityChangeJob?.isActive != true
                ) {
                    val failedItem = activePlayer.currentMediaItem ?: return
                    val failedVideo = watchedVideo
                    qualityChangeJob = playbackScope.launch {
                        loading = true
                        message = null
                        try {
                            val alternateStream = withTimeout(25_000) {
                                repository.resolvePlayback(
                                    failedVideo,
                                    latestPlaybackPreferences,
                                    preferredVideoHeight = qualityClientRetry.height.takeIf { it > 0 },
                                    preferredClientName = qualityClientRetry.preferredClientName,
                                    excludedClientNames = qualityClientRetry.excludedClientNames,
                                )
                            }
                            if (!failedQualitySwitch.matches(activePlayer.currentMediaItem, latestPlaybackRequestId)) {
                                return@launch
                            }
                            val externalAudio = externalAudioConfiguration(failedItem)
                            val externalSubtitle = externalSubtitleUri.takeIf(String::isNotBlank)?.let(Uri::parse)
                                ?.let { externalSubtitleConfiguration(context, it) }
                            val retryItem = remoteMediaItem(
                                stream = alternateStream,
                                externalAudio = externalAudio,
                                playbackRequestId = failedQualitySwitch.playbackRequestId,
                                queueRowId = failedQualitySwitch.queueRowId,
                                externalSubtitle = externalSubtitle,
                                qualitySwitchRequested = true,
                                requestedVideoHeight = qualityClientRetry.height.takeIf { it > 0 },
                                qualityAlternateClientRetries = qualityClientRetry.nextAttempt,
                                qualityAttemptedClients = qualityClientRetry.excludedClientNames + alternateStream.resolverClientName,
                            )
                            val currentIndex = activePlayer.currentMediaItemIndex.coerceAtLeast(0)
                            activePlayer.trackSelectionParameters = activePlayer.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                                .build()
                            applyPlaybackStreamPreferences(
                                activePlayer,
                                latestPlaybackPreferences,
                                qualityClientRetry.height.takeIf { it > 0 },
                            )
                            watchedVideo = alternateStream.video
                            availableStreamVideoHeights = alternateStream.availableVideoHeights
                            activePlayer.replaceMediaItem(currentIndex, retryItem)
                            activePlayer.seekTo(currentIndex, failedQualitySwitch.positionMs)
                            activePlayer.prepare()
                            PlaybackSpeedPolicy.apply(activePlayer, failedQualitySwitch.speed)
                            if (failedQualitySwitch.wasPlaying) activePlayer.play() else activePlayer.pause()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (failedQualitySwitch.matches(activePlayer.currentMediaItem, latestPlaybackRequestId)) {
                                restoreQualityRollback(activePlayer, failedQualitySwitch)
                            }
                        } finally {
                            loading = false
                            qualityChangeJob = null
                        }
                    }
                    return
                }
                if (failedQualitySwitch != null && activePlayer != null && failedItemStillActive && switchNotYetConfirmed) {
                    restoreQualityRollback(activePlayer, failedQualitySwitch)
                    return
                }
                if (failedQualitySwitch != null) qualityRollback = null
                message = PlaybackFailureMessages.text(context, error)
                if (!PlaybackRecoveryPolicy.shouldRetryPlayerError(
                        latestAutoRecover,
                        recoveryAttempts,
                        error.errorCode,
                        PlaybackRecoveryPolicy.httpStatusCode(error.cause),
                ) || localAudioTrack != null || localVideoSource != null || recoveryJob?.isActive == true
                ) return

                val activeController = controller ?: return
                var resumePositionMs = activeController.currentPosition.coerceAtLeast(0)
                val wasPlaying = activeController.playWhenReady
                recoveryInProgress = true
                loading = true
                recoveryJob = playbackScope.launch {
                    var currentError: PlaybackException? = error
                    var lastFailure: Throwable? = null
                    var recovered = false
                    try {
                        while (recoveryAttempts < PlaybackRecoveryPolicy.MAX_RETRIES && currentError != null) {
                            val nextAttempt = recoveryAttempts + 1
                            if (!PlaybackRecoveryPolicy.shouldRetryPlayerError(
                                    latestAutoRecover,
                                    recoveryAttempts,
                                    currentError.errorCode,
                                    PlaybackRecoveryPolicy.httpStatusCode(currentError.cause),
                                )
                            ) break
                            recoveryAttempts = nextAttempt
                            val failedHttpStatus = PlaybackRecoveryPolicy.httpStatusCode(currentError.cause)
                            val preferWebClient = PlaybackRecoveryPolicy.shouldPreferWebClientOnRetry(
                                currentError.errorCode,
                                failedHttpStatus,
                                nextAttempt - 1,
                            )
                            val preferIosClient = PlaybackRecoveryPolicy.shouldPreferIosClientOnRetry(
                                currentError.errorCode,
                                failedHttpStatus,
                                nextAttempt - 1,
                            )
                            message = context.getString(
                                R.string.recovering_playback,
                                nextAttempt,
                                PlaybackRecoveryPolicy.MAX_RETRIES,
                            )
                            delay(PlaybackRecoveryPolicy.retryDelayMillis(nextAttempt))

                            val stream = try {
                                repository.resolvePlayback(
                                    watchedVideo,
                                    latestPlaybackPreferences,
                                    preferWebClient = preferWebClient,
                                    preferIosClient = preferIosClient,
                                    preferredVideoHeight = latestPlaybackPreferences.maxHeight.takeIf {
                                        preferWebClient || preferIosClient
                                    },
                                )
                            } catch (failure: Exception) {
                                if (failure is CancellationException) throw failure
                                lastFailure = failure
                                currentError = null
                                if (PlaybackRecoveryPolicy.shouldRetryResolution(
                                        latestAutoRecover,
                                        recoveryAttempts,
                                        failure,
                                    )
                                ) {
                                    // A fresh-link resolution can consume the next bounded attempt.
                                    currentError = error
                                }
                                continue
                            }

                            watchedVideo = stream.video
                            resumePositionMs = activeController.currentPosition.coerceAtLeast(resumePositionMs)
                            val pending = CompletableDeferred<PlaybackException?>()
                            recoveryCompletion = pending
                            PlaybackSpeedPolicy.apply(activeController, latestPlaybackSpeed)
                            applyPlaybackStreamPreferences(activeController, latestPlaybackPreferences)
                            val externalAudio = externalAudioConfiguration(activeController.currentMediaItem)
                            activeController.setMediaItem(
                                remoteMediaItem(stream, externalAudio, latestPlaybackRequestId),
                                resumePositionMs,
                            )
                            activeController.prepare()
                            if (wasPlaying) activeController.play() else activeController.pause()
                            currentError = pending.await()
                            recoveryCompletion = null
                            if (currentError == null) {
                                recovered = true
                                break
                            }
                            resumePositionMs = activeController.currentPosition.coerceAtLeast(resumePositionMs)
                        }
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        lastFailure = failure
                    } finally {
                        recoveryCompletion = null
                        recoveryInProgress = false
                        loading = false
                        if (!recovered) {
                            message = PlaybackFailureMessages.text(context, lastFailure ?: currentError)
                        }
                    }
                }
            }
        }
    }
    val controllerFuture = remember(context) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        MediaController.Builder(context, token).buildAsync()
    }

    DisposableEffect(controllerFuture) {
        controllerFuture.addListener(
            {
                runCatching { controllerFuture.get() }
                    .onFailure { message = PlaybackFailureMessages.text(context, it); loading = false }
                    .onSuccess { controller = it }
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            MediaController.releaseFuture(controllerFuture)
        }
    }

    DisposableEffect(controller, errorListener) {
        controller?.let { active ->
            active.addListener(errorListener)
            // A controller may attach after MediaSession has already prepared the current item.
            // In that case onTracksChanged is not guaranteed to run again, leaving quality and
            // audio menus empty until the next item transition.
            errorListener.onTracksChanged(active.currentTracks)
        }
        onDispose {
            controller?.removeListener(errorListener)
        }
    }

    fun saveCurrentWatchProgress(active: Player) {
        if (localAudioTrack != null ||
            watchedVideo.id != video.id ||
            active.currentMediaItem?.mediaId != video.id ||
            active.playbackState == Player.STATE_ENDED
        ) return
        val position = active.currentPosition
        if (position > 0) {
            library.recordWatchProgress(watchedVideo, position, active.duration.coerceAtLeast(0),
                historyGeneration = historyGeneration)
        }
    }

    suspend fun saveCurrentWatchProgressOffMain(active: Player) {
        if (localAudioTrack != null ||
            watchedVideo.id != video.id ||
            active.currentMediaItem?.mediaId != video.id ||
            active.playbackState == Player.STATE_ENDED
        ) return
        val position = active.currentPosition
        if (position <= 0L) return
        val progressVideo = watchedVideo
        val duration = active.duration.coerceAtLeast(0L)
        val generation = historyGeneration
        withContext(Dispatchers.IO) {
            library.recordWatchProgress(
                progressVideo,
                position,
                duration,
                historyGeneration = generation,
            )
        }
    }

    DisposableEffect(controller, video.id, playbackRequestId, localAudioTrack?.uri, localVideoSource?.uri) {
        onDispose {
            onPictureInPictureEligibilityChanged(false, immersiveShorts)
            recoveryJob?.cancel()
            recoveryCompletion?.cancel()
            controller?.let { active ->
                stagedQueueJob?.cancel()
                stagedQueueJob = null
                // The MediaSession outlives this screen. Keep an already prepared next item in
                // the service playlist so AutoNext can still work while the user browses.
                stagedQueueEntry = null
                resolvingQueueRowId = null
                saveCurrentWatchProgress(active)
            }
        }
    }

    LaunchedEffect(controller, video.id, playbackRequestId, localAudioTrack?.uri, localVideoSource?.uri, resumePlayback) {
        val activeController = controller ?: return@LaunchedEffect
        loading = true
        message = null
        try {
            val currentMediaItem = activeController.currentMediaItem
            if (PlaybackRequestPolicy.shouldReuseCurrentItem(
                    currentMediaId = currentMediaItem?.mediaId,
                    currentRequestId = PlaybackRequestPolicy.requestId(currentMediaItem?.mediaMetadata?.extras),
                    requestedMediaId = video.id,
                    requestedRequestId = playbackRequestId,
                    playbackState = activeController.playbackState,
                )
            ) {
                watchedVideo = video
                availableStreamVideoHeights = currentMediaItem?.mediaMetadata?.extras
                    ?.getString(AVAILABLE_VIDEO_HEIGHTS_EXTRA)
                    ?.split(',')
                    ?.mapNotNull(String::toIntOrNull)
                    .orEmpty()
                PlaybackSpeedPolicy.apply(activeController, playbackSpeed)
                loading = false
                readyNotified = true
                shouldResumePlayback = activeController.playWhenReady
                onPlaybackReady()
                return@LaunchedEffect
            }
            var stream: ResolvedVideoStream? = null
            var resolutionRetries = 0
            PlaybackDecoderDiagnostics.clear(context)
            if (localAudioTrack == null && localVideoSource == null) {
                while (stream == null) {
                    stream = try {
                        repository.resolvePlayback(video, playbackPreferences)
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        if (!PlaybackRecoveryPolicy.shouldRetryResolution(autoRecover, resolutionRetries, failure)) {
                            throw failure
                        }
                        resolutionRetries++
                        message = context.getString(
                            R.string.recovering_playback,
                            resolutionRetries,
                            PlaybackRecoveryPolicy.MAX_RETRIES,
                        )
                        delay(PlaybackRecoveryPolicy.retryDelayMillis(resolutionRetries))
                        null
                    }
                }
                message = null
            }
            if (stream != null) {
                watchedVideo = stream.video
                availableStreamVideoHeights = stream.availableVideoHeights
                applyPlaybackStreamPreferences(activeController, playbackPreferences)
            }
            PlaybackSpeedPolicy.apply(activeController, playbackSpeed)
            val item = if (localAudioTrack != null) {
                val metadata = MediaMetadata.Builder().setTitle(localAudioTrack.title)
                    .setExtras(Bundle().apply { putLong(PLAYBACK_REQUEST_ID_EXTRA, playbackRequestId) }).build()
                MediaItem.Builder().setUri(localAudioTrack.uri).setMimeType(localAudioTrack.mimeType)
                    .setMediaMetadata(metadata).build()
            } else if (localVideoSource != null) {
                val metadataBuilder = MediaMetadata.Builder().setTitle(video.title).setArtist(video.channel)
                    .setExtras(Bundle().apply { putLong(PLAYBACK_REQUEST_ID_EXTRA, playbackRequestId) })
                PlaybackArtworkPolicy.resolve(video)?.let { metadataBuilder.setArtworkUri(Uri.parse(it)) }
                val metadata = metadataBuilder.build()
                MediaItem.Builder().setMediaId(video.id)
                    .setUri(localVideoSource.uri)
                    .setMimeType(localVideoSource.mimeType)
                    .setMediaMetadata(metadata)
                    .build()
            } else remoteMediaItem(
                stream!!,
                externalAudioUri.takeIf(String::isNotBlank)?.let(Uri::parse)?.let { externalAudioConfiguration(context, it) },
                playbackRequestId,
            )
            val resumePositionMs = PlaybackResumePolicy.position(resumePlayback, localAudioTrack != null) {
                library.resumePositionMs(video.id)
            }
            activeController.setMediaItem(item, resumePositionMs)
            activeController.prepare()
            if (shouldResumePlayback) activeController.play() else activeController.pause()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            message = PlaybackFailureMessages.text(context, failure)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(video.id, playbackRequestId) {
        preloadAttemptedVideoId = null
    }

    LaunchedEffect(controller, video.id, playbackRequestId) {
        val activeController = controller ?: return@LaunchedEffect
        val upcomingIndex = activeController.currentMediaItemIndex + 1
        if (upcomingIndex !in 0 until activeController.mediaItemCount) return@LaunchedEffect
        val upcomingItem = activeController.getMediaItemAt(upcomingIndex)
        val rowId = upcomingItem.mediaMetadata.extras?.getLong(PRELOADED_QUEUE_ROW_ID_EXTRA, 0L) ?: 0L
        if (rowId <= 0L) return@LaunchedEffect
        val queuedEntry = latestResolveNextQueueEntry() ?: return@LaunchedEffect
        if (queuedEntry.rowId == rowId && queuedEntry.video.id == upcomingItem.mediaId) {
            stagedQueueEntry = queuedEntry
            preloadAttemptedVideoId = video.id
        }
    }

    LaunchedEffect(controller, video.id, playbackRequestId, queueHeadRowId) {
        val activeController = controller ?: return@LaunchedEffect
        val staged = stagedQueueEntry
        if (staged != null && staged.rowId != queueHeadRowId) {
            removeFutureMediaItem(activeController, staged.video.id)
            stagedQueueEntry = null
            preloadAttemptedVideoId = video.id
        }
        val resolving = resolvingQueueRowId
        if (resolving != null && resolving != queueHeadRowId) {
            stagedQueueJob?.cancel()
            stagedQueueJob = null
            resolvingQueueRowId = null
            preloadAttemptedVideoId = video.id
        }
    }

    LaunchedEffect(controller, video.id, playbackRequestId, autoNext, preloadNext, localAudioTrack?.uri) {
        val activeController = controller ?: return@LaunchedEffect
        if (!autoNext || !preloadNext || localAudioTrack != null) {
            stagedQueueJob?.cancel()
            stagedQueueJob = null
            resolvingQueueRowId = null
            stagedQueueEntry?.let { removeFutureMediaItem(activeController, it.video.id) }
            stagedQueueEntry = null
            return@LaunchedEffect
        }
    }

    LaunchedEffect(controller, video.id, playbackRequestId, localAudioTrack?.uri) {
        val activeController = controller ?: return@LaunchedEffect
        if (localAudioTrack != null) return@LaunchedEffect
        while (isActive) {
            delay(1_000)
            val isBuffering = activeController.playWhenReady && activeController.playbackState == Player.STATE_BUFFERING
            if (isBuffering) {
                val hadPreparation = stagedQueueEntry != null || stagedQueueJob?.isActive == true
                stagedQueueJob?.cancel()
                stagedQueueJob = null
                resolvingQueueRowId = null
                stagedQueueEntry?.let { removeFutureMediaItem(activeController, it.video.id) }
                stagedQueueEntry = null
                if (hadPreparation) preloadAttemptedVideoId = video.id
                continue
            }
            val staged = stagedQueueEntry
            if (staged != null && activeController.mediaItemCount <= activeController.currentMediaItemIndex + 1) {
                stagedQueueEntry = null
                preloadAttemptedVideoId = video.id
            }
            val durationMs = activeController.duration.coerceAtLeast(0)
            if (durationMs > 0) lastObservedDurationMs = durationMs
            val remainingMs = if (durationMs > 0) durationMs - activeController.currentPosition.coerceAtLeast(0) else 0
            if (!PlaybackPreloadPolicy.shouldStart(
                    enabled = latestPreloadNext,
                    autoNext = latestAutoNext,
                    hasQueuedItem = latestHasQueuedItems,
                    isLocalAudio = false,
                    isLive = video.kind == "live" || video.liveStatus in setOf("is_live", "is_upcoming"),
                    isPlaying = activeController.isPlaying && activeController.currentMediaItem?.mediaId == video.id,
                    isBuffering = activeController.playbackState == Player.STATE_BUFFERING,
                    remainingMs = remainingMs,
                    attemptedForCurrentItem = preloadAttemptedVideoId == video.id,
                ) || stagedQueueEntry != null || stagedQueueJob?.isActive == true
            ) continue

            preloadAttemptedVideoId = video.id
            val job = playbackScope.launch {
                var candidate: QueueEntry? = null
                val ownJob = currentCoroutineContext()[Job]
                try {
                    candidate = latestResolveNextQueueEntry() ?: return@launch
                    resolvingQueueRowId = candidate.rowId
                    if (!latestIsQueueHead(candidate.rowId)) return@launch
                    val stream = withTimeout(25_000) {
                        repository.resolvePlayback(candidate.video, latestPlaybackPreferences)
                    }
                    if (!latestAutoNext || !latestPreloadNext || !latestIsQueueHead(candidate.rowId)) return@launch
                    if (activeController.currentMediaItem?.mediaId != video.id || !activeController.isPlaying ||
                        activeController.playbackState == Player.STATE_BUFFERING
                    ) return@launch
                    if (activeController.mediaItemCount > activeController.currentMediaItemIndex + 1) {
                        activeController.removeMediaItems(activeController.currentMediaItemIndex + 1, activeController.mediaItemCount)
                    }
                    activeController.addMediaItem(
                        remoteMediaItem(
                            stream,
                            playbackRequestId = latestPlaybackRequestId,
                            queueRowId = candidate.rowId,
                        ),
                    )
                    stagedQueueEntry = candidate
                    Log.i("LowTubePlayback", "next queue item prepared")
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    Log.i("LowTubePlayback", "next queue preparation skipped: ${failure.javaClass.simpleName}")
                } finally {
                    if (stagedQueueJob === ownJob) stagedQueueJob = null
                    if (candidate == null || resolvingQueueRowId == candidate.rowId) resolvingQueueRowId = null
                }
            }
            stagedQueueJob = job
        }
    }

    LaunchedEffect(controller, video.id, playbackRequestId, localAudioTrack?.uri) {
        val activeController = controller ?: return@LaunchedEffect
        if (localAudioTrack != null) return@LaunchedEffect
        while (true) {
            delay(3_000)
            if (activeController.playbackState == Player.STATE_READY) {
                saveCurrentWatchProgressOffMain(activeController)
            }
        }
    }

    if (inPictureInPictureMode) {
        Box(Modifier.fillMaxSize()) {
            if (!playbackPreferences.audioOnly && localAudioTrack == null) controller?.let { activeController ->
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { viewContext: Context -> PlayerView(viewContext).apply { player = activeController; useController = true } },
                    update = { it.player = activeController },
                )
            }
        }
        return
    }

    Scaffold(topBar = {
        if (!immersiveShorts && !fullScreen) TopAppBar(
            title = { Text(stringResource(R.string.now_playing)) },
            navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.back)) } },
            actions = {
                if (canUseVideoFullscreen) {
                    TextButton(
                        onClick = { fullScreen = true },
                        modifier = Modifier.testTag(PLAYBACK_FULLSCREEN_ENTER_TAG),
                    ) { Text(stringResource(R.string.full_screen)) }
                }
            },
        )
    }) { padding ->
        if (fullScreen && canUseVideoFullscreen) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                controller?.let { activeController ->
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { viewContext: Context -> PlayerView(viewContext).apply { player = activeController; useController = true } },
                        update = { it.player = activeController },
                    )
                }
                TextButton(
                    onClick = { fullScreen = false },
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.62f)).testTag(PLAYBACK_FULLSCREEN_EXIT_TAG),
                ) { Text(stringResource(R.string.exit_full_screen), color = Color.White) }
                if (loading) CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                message?.let { Text(it, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp), color = Color.White) }
            }
            return@Scaffold
        }
        if (immersiveShorts) {
            Box(Modifier.fillMaxSize().background(Color.Black).padding(padding)) {
                var verticalDrag by remember(video.id, playbackRequestId) { mutableStateOf(0f) }
                val swipeThresholdPx = with(androidx.compose.ui.platform.LocalDensity.current) { 72.dp.toPx() }
                controller?.let { activeController ->
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { viewContext: Context -> PlayerView(viewContext).apply { player = activeController; useController = true } },
                        update = { it.player = activeController },
                    )
                }
                Box(
                    Modifier.fillMaxSize().pointerInput(
                        video.id, playbackRequestId, canNavigateShortsBack, canNavigateShortsForward,
                    ) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                when {
                                    verticalDrag <= -swipeThresholdPx && canNavigateShortsForward -> {
                                        controller?.let { saveCurrentWatchProgress(it) }
                                        onNavigateShorts(1)
                                    }
                                    verticalDrag >= swipeThresholdPx && canNavigateShortsBack -> {
                                        controller?.let { saveCurrentWatchProgress(it) }
                                        onNavigateShorts(-1)
                                    }
                                }
                                verticalDrag = 0f
                            },
                            onVerticalDrag = { change, dragAmount ->
                                verticalDrag += dragAmount
                                change.consume()
                            },
                        )
                    },
                )
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.TopStart).padding(top = 12.dp, start = 8.dp),
                ) { Text(stringResource(R.string.back), color = Color.White) }
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 112.dp),
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (watchedVideo.channelId.matches(Regex("UC[a-zA-Z0-9_-]{22}"))) {
                        ChannelFollowControl(isFollowing = displayedFollowState) {
                            displayedFollowState = onToggleFollow(watchedVideo)
                        }
                    }
                    TextButton(onClick = {
                        library.saveToWatchLater(watchedVideo)
                        android.widget.Toast.makeText(context, R.string.saved_to_watch_later, android.widget.Toast.LENGTH_SHORT).show()
                    }) { Text(stringResource(R.string.shorts_save), color = Color.White) }
                    if (browserRatingAvailable) {
                        TextButton(
                            enabled = !watchLaterBusy,
                            onClick = {
                                watchLaterBusy = true
                                onSaveBrowserYouTubeWatchLater(watchedVideo.id) { result ->
                                    watchLaterBusy = false
                                    result.onSuccess {
                                        android.widget.Toast.makeText(context, R.string.saved_to_youtube_watch_later, android.widget.Toast.LENGTH_SHORT).show()
                                    }.onFailure { failure ->
                                        android.widget.Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), android.widget.Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                        ) { Text(stringResource(R.string.youtube_watch_later), color = Color.White) }
                    }
                    TextButton(onClick = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, watchedVideo.url)
                        }
                        context.startActivity(Intent.createChooser(share, context.getString(R.string.share_link)))
                    }) { Text(stringResource(R.string.share_link), color = Color.White) }
                }
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.align(Alignment.BottomStart).padding(end = 176.dp, bottom = 80.dp).fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.88f)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(watchedVideo.channel, color = Color.White, style = MaterialTheme.typography.titleSmall)
                    Text(
                        watchedVideo.title,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (loading || isLoadingMoreShorts) CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                message?.let { Text(it, modifier = Modifier.align(Alignment.TopCenter).padding(16.dp), color = Color.White) }
            }
            return@Scaffold
        }
        AdaptivePlaybackLayout(
            hasVideoPane = localAudioTrack == null && (localVideoSource != null || !playbackPreferences.audioOnly),
            modifier = Modifier.fillMaxSize().padding(padding),
            videoPane = {
                if ((localVideoSource != null || !playbackPreferences.audioOnly) && localAudioTrack == null) controller?.let { activeController ->
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { viewContext: Context ->
                                PlayerView(viewContext).apply {
                                    player = activeController
                                    useController = true
                                    videoPlayerView = this
                                }
                            },
                            update = {
                                it.player = activeController
                                videoPlayerView = it
                            },
                        )
                        if (!immersiveShorts) {
                            PlaybackSeekGestureOverlay(
                                onShowControls = { videoPlayerView?.showController() },
                                onSeek = seekBy,
                                modifier = Modifier.align(Alignment.Center),
                            )
                            if (seekFeedbackDirection != 0) {
                                Text(
                                    text = stringResource(
                                        if (seekFeedbackDirection < 0) R.string.seek_backward_feedback
                                        else R.string.seek_forward_feedback,
                                    ),
                                    modifier = Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.72f))
                                        .padding(horizontal = 20.dp, vertical = 12.dp),
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            }
                        }
                    }
                }
            },
            detailsPane = {
                if ((playbackPreferences.audioOnly && localVideoSource == null) || localAudioTrack != null) {
                    Text(stringResource(R.string.audio_only_playback), style = MaterialTheme.typography.titleMedium)
                }
                Text(watchedVideo.title, style = MaterialTheme.typography.titleLarge)
                if (localAudioTrack == null && YOUTUBE_COMMENT_VIDEO_ID.matches(watchedVideo.id)) {
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, "https://www.youtube.com/watch?v=${watchedVideo.id}")
                            }
                            context.startActivity(Intent.createChooser(share, context.getString(R.string.share_link)))
                        }) { Text(stringResource(R.string.share_link)) }
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    context.getString(R.string.copy_url),
                                    "https://www.youtube.com/watch?v=${watchedVideo.id}",
                                ),
                            )
                            android.widget.Toast.makeText(context, R.string.url_copied, android.widget.Toast.LENGTH_SHORT).show()
                        }) { Text(stringResource(R.string.copy_url)) }
                        TextButton(onClick = {
                            runCatching { library.saveToWatchLater(watchedVideo) }
                                .onSuccess {
                                    android.widget.Toast.makeText(context, R.string.saved_to_watch_later, android.widget.Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { failure ->
                                    android.widget.Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), android.widget.Toast.LENGTH_LONG).show()
                                }
                        }) { Text(stringResource(R.string.shorts_save)) }
                    }
                }
                if ((browserRatingAvailable || googleRatingAvailable) && localAudioTrack == null && YOUTUBE_COMMENT_VIDEO_ID.matches(watchedVideo.id)) {
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            enabled = !ratingBusy && !watchLaterBusy,
                            onClick = {
                                ratingBusy = true
                                ratingMessage = ""
                                onRateYouTubeVideo(watchedVideo.id, "LIKE") { result ->
                                    ratingBusy = false
                                    ratingMessage = result.fold(
                                        { context.getString(R.string.youtube_rating_saved) },
                                        { it.message ?: context.getString(R.string.youtube_rating_failed) },
                                    )
                                }
                            },
                        ) { Text(stringResource(R.string.youtube_like)) }
                        TextButton(
                            enabled = !ratingBusy && !watchLaterBusy,
                            onClick = {
                                ratingBusy = true
                                ratingMessage = ""
                                onRateYouTubeVideo(watchedVideo.id, "DISLIKE") { result ->
                                    ratingBusy = false
                                    ratingMessage = result.fold(
                                        { context.getString(R.string.youtube_rating_saved) },
                                        { it.message ?: context.getString(R.string.youtube_rating_failed) },
                                    )
                                }
                            },
                        ) { Text(stringResource(R.string.youtube_dislike)) }
                        if (browserRatingAvailable) {
                            TextButton(
                                enabled = !ratingBusy && !watchLaterBusy,
                                onClick = {
                                    watchLaterBusy = true
                                    watchLaterMessage = ""
                                    onSaveBrowserYouTubeWatchLater(watchedVideo.id) { result ->
                                        watchLaterBusy = false
                                        watchLaterMessage = result.fold(
                                            { context.getString(R.string.saved_to_youtube_watch_later) },
                                            { it.message ?: context.getString(R.string.action_failed) },
                                        )
                                    }
                                },
                            ) { Text(stringResource(R.string.youtube_watch_later)) }
                        }
                        if (ratingBusy || watchLaterBusy) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    if (ratingMessage.isNotBlank()) {
                        Text(ratingMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (watchLaterMessage.isNotBlank()) {
                        Text(watchLaterMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (localAudioTrack == null && (watchedVideo.viewCount > 0 || watchedVideo.published.isNotBlank())) {
                    val publishedLabel = remember(watchedVideo.published) {
                        runCatching {
                            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(watchedVideo.published)
                                ?.let(DateFormat.getDateInstance(DateFormat.MEDIUM)::format)
                        }.getOrNull() ?: watchedVideo.published
                    }
                    val viewCountLabel = remember(watchedVideo.viewCount) {
                        NumberFormat.getIntegerInstance(Locale.getDefault()).format(watchedVideo.viewCount)
                    }
                    Text(
                        when {
                            watchedVideo.viewCount > 0 && publishedLabel.isNotBlank() -> stringResource(R.string.video_views_and_date, viewCountLabel, publishedLabel)
                            watchedVideo.viewCount > 0 -> stringResource(R.string.video_views_count, viewCountLabel)
                            else -> stringResource(R.string.video_published_date, publishedLabel)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (watchedVideo.channel.isNotBlank()) {
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(watchedVideo.channel, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        if (localAudioTrack == null && watchedVideo.channelId.matches(Regex("UC[a-zA-Z0-9_-]{22}"))) {
                            ChannelFollowControl(isFollowing = displayedFollowState) {
                                displayedFollowState = onToggleFollow(watchedVideo)
                            }
                        }
                    }
                }
                if (localAudioTrack == null && chapters.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(stringResource(R.string.video_chapters), style = MaterialTheme.typography.titleSmall)
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            chapters.forEach { chapter ->
                                AssistChip(
                                    onClick = { controller?.seekTo(chapter.positionMs) },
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
                if (localAudioTrack == null && watchedVideo.description.isNotBlank()) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            watchedVideo.description,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (descriptionExpanded) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = { descriptionExpanded = !descriptionExpanded }) {
                            Text(stringResource(if (descriptionExpanded) R.string.show_less else R.string.show_more))
                        }
                    }
                }
                if (localAudioTrack == null && YOUTUBE_COMMENT_VIDEO_ID.matches(watchedVideo.id)) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(stringResource(R.string.related_videos), style = MaterialTheme.typography.titleMedium)
                        if (relatedVideosLoading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (relatedVideosMessage.isNotBlank()) {
                            Text(relatedVideosMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { loadRelatedVideos(relatedVideosContinuation) }, enabled = !relatedVideosLoading) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                        if (relatedVideosLoaded && relatedVideos.isEmpty() && relatedVideosMessage.isBlank()) {
                            Text(stringResource(R.string.related_videos_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        relatedVideos.forEach { item ->
                            androidx.compose.foundation.layout.Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { onPlayRelatedVideo(item) }
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AsyncImage(
                                    model = item.thumbnailUrl,
                                    contentDescription = null,
                                    modifier = Modifier.weight(0.9f).aspectRatio(16f / 9f)
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)),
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
                                    androidx.compose.foundation.layout.Row(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TextButton(
                                            onClick = { onAddRelatedVideoToQueue(item) },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        ) { Text(stringResource(R.string.add_to_queue), style = MaterialTheme.typography.labelSmall) }
                                        TextButton(
                                            onClick = { onSaveRelatedVideoToWatchLater(item) },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        ) { Text(stringResource(R.string.watch_later), style = MaterialTheme.typography.labelSmall) }
                                    }
                                }
                            }
                        }
                        relatedVideosContinuation?.let { continuation ->
                            TextButton(
                                onClick = { loadRelatedVideos(continuation) },
                                enabled = !relatedVideosLoading,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(stringResource(if (relatedVideosLoading) R.string.comments_loading else R.string.related_videos_load_more))
                            }
                        }
                    }
                }
                if (localAudioTrack == null && YOUTUBE_COMMENT_VIDEO_ID.matches(watchedVideo.id)) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.youtube_comments), style = MaterialTheme.typography.titleMedium)
                                if (commentsCountText.isNotBlank()) {
                                    Text(commentsCountText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            TextButton(onClick = {
                                if (commentsExpanded) commentsExpanded = false else {
                                    commentsExpanded = true
                                    if (!commentsLoaded) loadComments()
                                }
                            }) {
                                Text(stringResource(if (commentsExpanded) R.string.hide_comments else R.string.show_comments))
                            }
                        }
                        if (commentsExpanded) {
                            if (googleRatingAvailable && watchedVideo.channelId.matches(Regex("^UC[A-Za-z0-9_-]{22}$"))) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    androidx.compose.material3.OutlinedTextField(
                                        value = commentDraft,
                                        onValueChange = { commentDraft = it.take(10000); commentPostMessage = "" },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !commentPostBusy,
                                        label = { Text(stringResource(R.string.youtube_comment_write)) },
                                        placeholder = { Text(stringResource(R.string.youtube_comment_placeholder)) },
                                        minLines = 2,
                                        maxLines = 5,
                                    )
                                    androidx.compose.foundation.layout.Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (commentPostBusy) CircularProgressIndicator(Modifier.size(20.dp))
                                        TextButton(
                                            enabled = commentDraft.isNotBlank() && !commentPostBusy,
                                            onClick = {
                                                val submittedText = commentDraft.trim()
                                                if (submittedText.isBlank() || commentPostBusy) return@TextButton
                                                commentPostBusy = true
                                                commentPostMessage = ""
                                                onPostGoogleYouTubeComment(watchedVideo.id, watchedVideo.channelId, submittedText) { result ->
                                                    result.onSuccess {
                                                        commentDraft = ""
                                                        commentPostMessage = context.getString(R.string.youtube_comment_sent)
                                                        comments = emptyList()
                                                        commentsContinuation = null
                                                        commentsLoaded = false
                                                        if (!commentsBusy) loadComments()
                                                    }.onFailure { failure ->
                                                        commentPostMessage = failure.message ?: context.getString(R.string.youtube_comment_failed)
                                                    }
                                                    commentPostBusy = false
                                                }
                                            },
                                        ) { Text(stringResource(R.string.youtube_comment_send)) }
                                    }
                                    if (commentPostMessage.isNotBlank()) {
                                        Text(
                                            commentPostMessage,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (commentPostMessage == context.getString(R.string.youtube_comment_sent)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = !commentsNewestFirst,
                                    onClick = {
                                        if (commentsNewestFirst && !commentsBusy) {
                                            commentsNewestFirst = false
                                            comments = emptyList()
                                            commentsContinuation = null
                                            commentsLoaded = false
                                            loadComments()
                                        }
                                    },
                                    label = { Text(stringResource(R.string.comments_sort_top)) },
                                )
                                FilterChip(
                                    selected = commentsNewestFirst,
                                    onClick = {
                                        if (!commentsNewestFirst && !commentsBusy) {
                                            commentsNewestFirst = true
                                            comments = emptyList()
                                            commentsContinuation = null
                                            commentsLoaded = false
                                            loadComments()
                                        }
                                    },
                                    label = { Text(stringResource(R.string.comments_sort_newest)) },
                                )
                            }
                            if (commentsBusy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (commentsMessage.isNotBlank()) Text(commentsMessage, color = MaterialTheme.colorScheme.error)
                            if (commentsLoaded && comments.isEmpty() && commentsMessage.isBlank()) {
                                Text(stringResource(R.string.youtube_comments_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            comments.forEach { comment ->
                                androidx.compose.foundation.layout.Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    if (comment.authorAvatarUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = comment.authorAvatarUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(38.dp).clip(CircleShape),
                                        )
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(comment.author.ifBlank { stringResource(R.string.youtube_comment_author) }, style = MaterialTheme.typography.labelLarge)
                                            if (comment.published.isNotBlank()) Text(comment.published, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (comment.pinned) Text(stringResource(R.string.youtube_pinned_comment), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                        Text(comment.text, style = MaterialTheme.typography.bodyMedium)
                                        if (comment.likeCount.isNotBlank()) Text("♥ ${comment.likeCount}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        val loadedReplies = commentReplies[comment.id].orEmpty()
                                        val replyContinuation = commentReplyContinuations.getOrElse(comment.id) { comment.replyContinuation }
                                        if (comment.replyContinuation != null || loadedReplies.isNotEmpty()) {
                                            TextButton(
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                                onClick = {
                                                    if (comment.id in expandedCommentReplyIds) {
                                                        expandedCommentReplyIds = expandedCommentReplyIds - comment.id
                                                    } else {
                                                        expandedCommentReplyIds = expandedCommentReplyIds + comment.id
                                                        if (loadedReplies.isEmpty()) loadCommentReplies(comment)
                                                    }
                                                },
                                            ) {
                                                Text(stringResource(if (comment.id in expandedCommentReplyIds) R.string.youtube_comment_hide_replies else R.string.youtube_comment_view_replies))
                                            }
                                            if (comment.id in expandedCommentReplyIds) {
                                                Column(
                                                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    loadedReplies.forEach { reply ->
                                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                Text(reply.author.ifBlank { stringResource(R.string.youtube_comment_author) }, style = MaterialTheme.typography.labelLarge)
                                                                if (reply.published.isNotBlank()) Text(reply.published, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                            }
                                                            Text(reply.text, style = MaterialTheme.typography.bodyMedium)
                                                            if (reply.likeCount.isNotBlank()) Text("♥ ${reply.likeCount}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                        }
                                                    }
                                                    if (comment.id in commentReplyBusyIds) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                                                    commentReplyErrors[comment.id]?.let { error -> Text(error, color = MaterialTheme.colorScheme.error) }
                                                    if (replyContinuation != null && comment.id !in commentReplyBusyIds) {
                                                        TextButton(onClick = { loadCommentReplies(comment, replyContinuation) }) {
                                                            Text(stringResource(R.string.youtube_comment_load_more_replies))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        if (googleRatingAvailable && comment.id.matches(Regex("^[A-Za-z0-9_-]{1,256}$"))) {
                                            TextButton(
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                                onClick = {
                                                    replyingToCommentId = if (replyingToCommentId == comment.id) null else comment.id
                                                    replyDraft = ""
                                                    replyMessage = ""
                                                },
                                            ) { Text(stringResource(R.string.youtube_comment_reply)) }
                                            if (replyingToCommentId == comment.id) {
                                                androidx.compose.material3.OutlinedTextField(
                                                    value = replyDraft,
                                                    onValueChange = { replyDraft = it.take(10000); replyMessage = "" },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    enabled = !replyBusy,
                                                    label = { Text(stringResource(R.string.youtube_comment_write_reply)) },
                                                    placeholder = { Text(stringResource(R.string.youtube_comment_reply_placeholder)) },
                                                    minLines = 1,
                                                    maxLines = 4,
                                                )
                                                androidx.compose.foundation.layout.Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.End,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (replyBusy) CircularProgressIndicator(Modifier.size(18.dp))
                                                    TextButton(
                                                        enabled = replyDraft.isNotBlank() && !replyBusy,
                                                        onClick = {
                                                            val submittedText = replyDraft.trim()
                                                            if (submittedText.isBlank() || replyBusy) return@TextButton
                                                            replyBusy = true
                                                            replyMessage = ""
                                                            onReplyGoogleYouTubeComment(comment.id, submittedText) { result ->
                                                                result.onSuccess {
                                                                    replyDraft = ""
                                                                    replyMessage = context.getString(R.string.youtube_comment_reply_sent)
                                                                    comments = emptyList()
                                                                    commentsContinuation = null
                                                                    commentsLoaded = false
                                                                    if (!commentsBusy) loadComments()
                                                                }.onFailure { failure ->
                                                                    replyMessage = failure.message ?: context.getString(R.string.youtube_comment_reply_failed)
                                                                }
                                                                replyBusy = false
                                                            }
                                                        },
                                                    ) { Text(stringResource(R.string.youtube_comment_reply_send)) }
                                                }
                                                if (replyMessage.isNotBlank()) {
                                                    Text(
                                                        replyMessage,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (replyMessage == context.getString(R.string.youtube_comment_reply_sent)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (commentsContinuation != null) {
                                TextButton(onClick = { loadComments(commentsContinuation) }, enabled = !commentsBusy) {
                                    Text(stringResource(if (commentsBusy) R.string.comments_loading else R.string.load_more_comments))
                                }
                            }
                        }
                    }
                }
                if (localAudioTrack == null) androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onPreviousVideo, enabled = !loading) { Text(stringResource(R.string.previous_video)) }
                    if (hasQueuedItems) TextButton(onClick = onAdvanceQueue, enabled = !loading) { Text(stringResource(R.string.next_in_queue)) }
                    TextButton(
                        modifier = Modifier.testTag(PLAYBACK_START_OVER_TEST_TAG),
                        enabled = !loading && controller?.currentMediaItem?.mediaId == watchedVideo.id,
                        onClick = {
                            val targetId = watchedVideo.id
                            controller?.takeIf { it.currentMediaItem?.mediaId == targetId }?.let { active ->
                                library.resetWatchProgress(targetId)
                                active.seekTo(0L)
                                message = null
                            }
                        },
                    ) { Text(stringResource(R.string.start_over)) }
                }
                if (localAudioTrack == null && (localVideoSource != null || !playbackPreferences.audioOnly)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.playback_diagnostics), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(
                                R.string.video_decoder_name,
                                decoderSnapshot.name.ifBlank { context.getString(R.string.video_decoder_waiting) },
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
                androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(stringResource(R.string.playback_speed), style = MaterialTheme.typography.bodyLarge)
                    androidx.compose.foundation.layout.Box {
                        TextButton(onClick = { speedMenuExpanded = true }) {
                            Text("${"%.2f".format(java.util.Locale.ROOT, playbackSpeed).trimEnd('0').trimEnd('.')}×")
                        }
                        DropdownMenu(expanded = speedMenuExpanded, onDismissRequest = { speedMenuExpanded = false }) {
                            (1..8).map { it * 0.25f }.forEach { speed ->
                                DropdownMenuItem(
                                    text = { Text("${"%.2f".format(java.util.Locale.ROOT, speed).trimEnd('0').trimEnd('.')}×") },
                                    onClick = {
                                        speedMenuExpanded = false
                                        onPlaybackSpeedChanged(speed)
                                        controller?.let { PlaybackSpeedPolicy.apply(it, speed) }
                                    },
                                )
                            }
                        }
                    }
                }
                androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (localAudioTrack == null && (localVideoSource != null || !playbackPreferences.audioOnly)) {
                        androidx.compose.foundation.layout.Box {
                            TextButton(
                                onClick = { qualityMenuExpanded = true },
                                enabled = controller != null,
                            ) {
                                Text(stringResource(R.string.video_quality))
                            }
                            DropdownMenu(expanded = qualityMenuExpanded, onDismissRequest = { qualityMenuExpanded = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.track_auto)) },
                                    enabled = controller != null && qualityChangeJob?.isActive != true,
                                    onClick = {
                                        qualityMenuExpanded = false
                                        if (localVideoSource != null) controller?.let { active ->
                                            active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                                                .build()
                                        } else selectRemoteQuality(null)
                                    },
                                )
                                availableVideoTracks.forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text(option.label) },
                                        enabled = controller != null && qualityChangeJob?.isActive != true,
                                        onClick = {
                                            qualityMenuExpanded = false
                                            updateTrackOverride(controller, C.TRACK_TYPE_VIDEO, option)
                                        },
                                    )
                                }
                                qualityMenuVideoHeights
                                    .filterNot { height -> availableVideoTracks.any { it.videoHeight == height } }
                                    .forEach { height ->
                                        DropdownMenuItem(
                                            text = { Text("${height}p") },
                                            enabled = controller != null && qualityChangeJob?.isActive != true,
                                            onClick = {
                                                qualityMenuExpanded = false
                                                selectRemoteQuality(height)
                                            },
                                        )
                                    }
                            }
                        }
                    }
                    androidx.compose.foundation.layout.Box {
                        TextButton(
                            onClick = { audioMenuExpanded = true },
                            enabled = controller != null && localAudioTrack == null && !playbackPreferences.audioOnly,
                        ) {
                            Text(stringResource(R.string.audio_track))
                        }
                        DropdownMenu(expanded = audioMenuExpanded, onDismissRequest = { audioMenuExpanded = false }) {
                            DropdownMenuItem(
                                text = {
                                    if (externalAudioUri.isBlank()) Text(stringResource(R.string.external_audio_choose))
                                    else Text(stringResource(R.string.external_audio_loaded_menu, externalAudioLabel))
                                },
                                enabled = controller != null && localAudioTrack == null && !playbackPreferences.audioOnly,
                                onClick = {
                                    audioMenuExpanded = false
                                    audioPicker.launch(arrayOf("audio/*", "application/octet-stream"))
                                },
                            )
                            if (externalAudioUri.isNotBlank()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.external_audio_remove)) },
                                    onClick = {
                                        audioMenuExpanded = false
                                        if (replaceExternalAudio(controller, null)) {
                                            val previous = externalAudioUri
                                            externalAudioUri = ""
                                            externalAudioLabel = ""
                                            message = null
                                            runCatching {
                                                context.contentResolver.releasePersistableUriPermission(
                                                    Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                                )
                                            }
                                        } else message = context.getString(R.string.subtitles_player_unavailable)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.track_auto)) },
                                onClick = {
                                    audioMenuExpanded = false
                                    updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, null)
                                },
                            )
                            availableAudioTracks.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label) },
                                    onClick = {
                                        audioMenuExpanded = false
                                        updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, option)
                                    },
                                )
                            }
                        }
                    }
                    androidx.compose.foundation.layout.Box {
                        TextButton(
                            onClick = { subtitleMenuExpanded = true },
                            enabled = controller != null && localAudioTrack == null && !playbackPreferences.audioOnly,
                        ) {
                            Text(stringResource(R.string.subtitles))
                        }
                        DropdownMenu(expanded = subtitleMenuExpanded, onDismissRequest = { subtitleMenuExpanded = false }) {
                            DropdownMenuItem(
                                text = {
                                    Text(stringResource(
                                        if (externalSubtitleUri.isBlank()) R.string.subtitles_choose_file
                                        else R.string.subtitles_loaded,
                                    ))
                                },
                                enabled = controller != null && localAudioTrack == null,
                                onClick = {
                                    subtitleMenuExpanded = false
                                    subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream"))
                                },
                            )
                            if (externalSubtitleUri.isNotBlank()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.subtitles_remove_file)) },
                                    onClick = {
                                        subtitleMenuExpanded = false
                                        if (replaceExternalSubtitle(controller, null)) {
                                            val previous = externalSubtitleUri
                                            externalSubtitleUri = ""
                                            message = null
                                            runCatching {
                                                context.contentResolver.releasePersistableUriPermission(
                                                    Uri.parse(previous),
                                                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                                )
                                            }
                                        } else message = context.getString(R.string.subtitles_player_unavailable)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.subtitles_off)) },
                                onClick = {
                                    subtitleMenuExpanded = false
                                    updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null, disable = true)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.track_auto)) },
                                onClick = {
                                    subtitleMenuExpanded = false
                                    updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null)
                                },
                            )
                            availableSubtitleTracks.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label) },
                                    onClick = {
                                        subtitleMenuExpanded = false
                                        updateTrackOverride(controller, C.TRACK_TYPE_TEXT, option)
                                    },
                                )
                            }
                        }
                    }
                }
                if (loading || controller == null) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.resolving_stream))
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

@Composable
internal fun ChannelFollowControl(isFollowing: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(stringResource(if (isFollowing) R.string.followed else R.string.follow))
    }
}

internal data class TrackOption(
    val group: androidx.media3.common.TrackGroup,
    val index: Int,
    val label: String,
    val videoHeight: Int = 0,
)

internal data class QualityPlaybackRollback(
    val mediaItem: MediaItem,
    val mediaId: String,
    val positionMs: Long,
    val wasPlaying: Boolean,
    val speed: Float,
    val playbackRequestId: Long,
    val queueRowId: Long?,
)

private const val QUALITY_SWITCH_REQUESTED_EXTRA = "com.lowtube.android.playback.quality_switch_requested"
private const val QUALITY_SWITCH_HEIGHT_EXTRA = "com.lowtube.android.playback.quality_switch_height"
private const val QUALITY_ALTERNATE_CLIENT_RETRIES_EXTRA = "com.lowtube.android.playback.quality_alternate_client_retries"
private const val QUALITY_ATTEMPTED_CLIENTS_EXTRA = "com.lowtube.android.playback.quality_attempted_clients"

internal data class QualitySwitchClientRetry(
    val preferredClientName: String,
    val excludedClientNames: Set<String>,
    val height: Int,
    val nextAttempt: Int,
)

internal fun qualitySwitchAlternateClientRetry(mediaItem: MediaItem?, error: PlaybackException): QualitySwitchClientRetry? {
    if (PlaybackRecoveryPolicy.httpStatusCode(error.cause) != 403) return null
    val extras = mediaItem?.mediaMetadata?.extras ?: return null
    if (!extras.getBoolean(QUALITY_SWITCH_REQUESTED_EXTRA)) return null
    val attemptsUsed = extras.getInt(QUALITY_ALTERNATE_CLIENT_RETRIES_EXTRA, 0)
    val height = extras.getInt(QUALITY_SWITCH_HEIGHT_EXTRA, -1).takeIf { it >= 0 } ?: return null
    val attemptedClients = extras.getString(QUALITY_ATTEMPTED_CLIENTS_EXTRA).orEmpty()
        .split(',')
        .map(String::trim)
        .filter(String::isNotBlank)
        .toSet()
    val currentClient = extras.getString(PLAYBACK_RESOLVER_CLIENT_EXTRA).orEmpty()
    return qualitySwitchAlternateClientRetry(attemptsUsed, height, 403, currentClient, attemptedClients)
}

internal fun qualitySwitchAlternateClientRetry(
    attemptsUsed: Int,
    height: Int,
    httpStatusCode: Int?,
    currentClientName: String = "",
    attemptedClientNames: Set<String> = emptySet(),
): QualitySwitchClientRetry? {
    if (httpStatusCode != 403 || attemptsUsed !in 0..1 || height < 0) return null
    val currentClient = currentClientName.trim().uppercase(Locale.ROOT)
    val excludedClients = buildSet {
        addAll(attemptedClientNames)
        currentClient.takeIf(String::isNotBlank)?.let(::add)
    }.filterKnownPlaybackClients()
    val preferenceOrder = when (currentClient) {
        "ANDROID", "ANDROID_VR" -> listOf("WEB", "IOS", "MWEB", "WATCH_PAGE")
        "WEB" -> listOf("IOS", "ANDROID", "ANDROID_VR", "MWEB", "WATCH_PAGE")
        "IOS" -> listOf("ANDROID", "WEB", "ANDROID_VR", "MWEB", "WATCH_PAGE")
        "MWEB", "WATCH_PAGE" -> listOf("IOS", "ANDROID", "WEB", "ANDROID_VR")
        else -> if (attemptsUsed == 0) listOf("WEB", "IOS", "ANDROID", "ANDROID_VR", "MWEB", "WATCH_PAGE")
            else listOf("IOS", "ANDROID", "WEB", "ANDROID_VR", "MWEB", "WATCH_PAGE")
    }
    val preferredClient = preferenceOrder.firstOrNull { it !in excludedClients } ?: return null
    return QualitySwitchClientRetry(
        preferredClientName = preferredClient,
        excludedClientNames = excludedClients,
        height = height,
        nextAttempt = attemptsUsed + 1,
    )
}

private fun Set<String>.filterKnownPlaybackClients(): Set<String> = filterTo(LinkedHashSet()) {
    it in setOf("ANDROID", "ANDROID_VR", "WEB", "IOS", "MWEB", "WATCH_PAGE")
}

internal fun QualityPlaybackRollback.matches(mediaItem: MediaItem?, currentRequestId: Long): Boolean {
    if (mediaItem == null || mediaItem.mediaId != mediaId) return false
    val extras = mediaItem.mediaMetadata.extras
    val itemRequestId = extras?.getLong(PLAYBACK_REQUEST_ID_EXTRA)
        ?.takeIf { extras.containsKey(PLAYBACK_REQUEST_ID_EXTRA) } ?: currentRequestId
    val itemQueueRowId = extras?.getLong(PRELOADED_QUEUE_ROW_ID_EXTRA)
        ?.takeIf { extras.containsKey(PRELOADED_QUEUE_ROW_ID_EXTRA) }
    return itemRequestId == playbackRequestId && itemQueueRowId == queueRowId
}

internal fun pendingQualityRollback(
    existing: QualityPlaybackRollback?,
    currentItem: MediaItem?,
    currentRequestId: Long,
    currentPositionMs: Long,
    isPlaying: Boolean,
): QualityPlaybackRollback? = existing?.takeIf {
    it.matches(currentItem, currentRequestId) &&
        (!isPlaying || currentPositionMs < it.positionMs + QUALITY_SWITCH_CONFIRMATION_POSITION_MS)
}

internal fun videoTrackOptions(tracks: Tracks, genericTrackLabel: String): List<TrackOption> {
    data class Candidate(
        val group: androidx.media3.common.TrackGroup,
        val index: Int,
        val height: Int,
        val frameRate: Float,
        val baseLabel: String,
        val codecLabel: String,
        val selected: Boolean,
    )

    val candidates = tracks.groups.flatMap { group ->
        if (group.type != C.TRACK_TYPE_VIDEO) return@flatMap emptyList()
        (0 until group.length).mapNotNull { index ->
            if (!group.isTrackSupported(index)) return@mapNotNull null
            val format = group.getTrackFormat(index)
            val height = format.height.coerceAtLeast(0)
            val frameRate = format.frameRate.takeIf { it.isFinite() && it > 0f } ?: 0f
            val quality = if (height > 0) "${height}p" else format.label?.takeIf(String::isNotBlank)
                ?: "$genericTrackLabel ${index + 1}"
            val fps = frameRate.roundToInt().takeIf { it > 30 }
            val baseLabel = if (fps == null) quality else "$quality $fps fps"
            val codecLabel = when (format.codecs.orEmpty().substringBefore('.').lowercase(Locale.ROOT)) {
                "avc1" -> "H.264"
                "vp09" -> "VP9"
                "av01" -> "AV1"
                else -> format.codecs?.substringBefore('.')?.takeIf(String::isNotBlank).orEmpty()
            }
            Candidate(group.mediaTrackGroup, index, height, frameRate, baseLabel, codecLabel, group.isTrackSelected(index))
        }
    }
    val repeatedLabels = candidates.groupingBy(Candidate::baseLabel).eachCount()
    return candidates
        .sortedWith(compareByDescending<Candidate> { it.height }.thenByDescending { it.frameRate }.thenBy { it.codecLabel })
        .map { candidate ->
            val codecSuffix = if (repeatedLabels[candidate.baseLabel] ?: 0 > 1 && candidate.codecLabel.isNotBlank()) {
                " · ${candidate.codecLabel}"
            } else ""
            val selectedSuffix = if (candidate.selected) " ✓" else ""
            TrackOption(candidate.group, candidate.index, candidate.baseLabel + codecSuffix + selectedSuffix, candidate.height)
        }
        .distinctBy { it.group to it.index }
}

internal fun remoteMediaItem(
    stream: ResolvedVideoStream,
    externalAudio: ExternalAudioConfiguration? = null,
    playbackRequestId: Long? = null,
    queueRowId: Long? = null,
    externalSubtitle: MediaItem.SubtitleConfiguration? = null,
    qualitySwitchRequested: Boolean = false,
    requestedVideoHeight: Int? = null,
    qualityAlternateClientRetries: Int = 0,
    qualityAttemptedClients: Set<String> = emptySet(),
): MediaItem {
    val metadataBuilder = MediaMetadata.Builder()
        .setTitle(stream.video.title)
        .setArtist(stream.video.channel)
    PlaybackArtworkPolicy.resolve(stream.video)?.let { metadataBuilder.setArtworkUri(Uri.parse(it)) }
    val metadata = metadataBuilder.build()
    val withExternalAudio = if (externalAudio == null) metadata else metadataWithExternalAudio(metadata, externalAudio)
    val identityMetadata = metadataWithQueueIdentity(withExternalAudio, playbackRequestId, queueRowId)
    val itemMetadata = if (stream.availableVideoHeights.isEmpty() && stream.userAgent.isBlank() && stream.companionAudio == null &&
        stream.resolverClientName.isBlank() && !qualitySwitchRequested
    ) identityMetadata else {
        val extras = Bundle(identityMetadata.extras ?: Bundle()).apply {
            if (stream.availableVideoHeights.isNotEmpty()) {
                putString(AVAILABLE_VIDEO_HEIGHTS_EXTRA, stream.availableVideoHeights.joinToString(","))
            }
            stream.userAgent.takeIf(String::isNotBlank)?.let { putString(PLAYBACK_USER_AGENT_EXTRA, it) }
            stream.resolverClientName.takeIf(String::isNotBlank)?.let { putString(PLAYBACK_RESOLVER_CLIENT_EXTRA, it) }
            stream.companionAudio?.let { audio ->
                putString(COMPANION_AUDIO_URI, audio.uri)
                putString(COMPANION_AUDIO_MIME_TYPE, audio.mimeType)
                putString(COMPANION_AUDIO_USER_AGENT, audio.userAgent)
            }
            if (qualitySwitchRequested) {
                putBoolean(QUALITY_SWITCH_REQUESTED_EXTRA, true)
                putInt(QUALITY_SWITCH_HEIGHT_EXTRA, requestedVideoHeight ?: 0)
                putInt(QUALITY_ALTERNATE_CLIENT_RETRIES_EXTRA, qualityAlternateClientRetries.coerceIn(0, 2))
                val attemptedClients = (qualityAttemptedClients + stream.resolverClientName)
                    .filterKnownPlaybackClients()
                putString(QUALITY_ATTEMPTED_CLIENTS_EXTRA, attemptedClients.joinToString(","))
            }
        }
        identityMetadata.buildUpon().setExtras(extras).build()
    }
    val builder = MediaItem.Builder()
        .setMediaId(stream.video.id)
        .setUri(stream.uri)
        .setMediaMetadata(itemMetadata)
        .setSubtitleConfigurations(youtubeCaptionConfigurations(stream.youtubeCaptionTracks) + listOfNotNull(externalSubtitle))
    if (stream.isAudioOnly) {
        builder.setMimeType(stream.mimeType)
    } else if (stream.isDashManifest || stream.mimeType.contains("dash", ignoreCase = true)) {
        builder.setMimeType(MimeTypes.APPLICATION_MPD)
    } else if (stream.isHlsManifest || stream.mimeType.contains("mpegurl", ignoreCase = true)) {
        builder.setMimeType(MimeTypes.APPLICATION_M3U8)
    }
    return builder.build()
}

private fun metadataWithQueueIdentity(metadata: MediaMetadata, requestId: Long?, queueRowId: Long?): MediaMetadata {
    if (requestId == null && queueRowId == null) return metadata
    val extras = Bundle(metadata.extras ?: Bundle()).apply {
        requestId?.let { putLong(PLAYBACK_REQUEST_ID_EXTRA, it) }
        queueRowId?.let { putLong(PRELOADED_QUEUE_ROW_ID_EXTRA, it) }
    }
    return metadata.buildUpon().setExtras(extras).build()
}

internal const val PRELOADED_QUEUE_ROW_ID_EXTRA = "com.lowtube.android.playback.PRELOADED_QUEUE_ROW_ID"

internal data class ExternalAudioConfiguration(
    val uri: Uri,
    val mimeType: String?,
    val label: String,
)

internal fun externalAudioConfiguration(context: Context, uri: Uri): ExternalAudioConfiguration? {
    if (uri.scheme != "content") return null
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        }
    }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment.orEmpty() }
    val inferredMime = context.contentResolver.getType(uri)?.takeIf { it.startsWith("audio/") }
        ?: when (name.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "3gp", "3gpp" -> "audio/3gpp"
            else -> null
        }
    val hasAudioMime = context.contentResolver.getType(uri)?.startsWith("audio/") == true
    if (inferredMime == null && !hasAudioMime && name.substringAfterLast('.', "").lowercase() !in
        setOf("mp3", "m4a", "mp4", "aac", "wav", "ogg", "oga", "opus", "flac", "3gp", "3gpp")
    ) return null
    return ExternalAudioConfiguration(uri, inferredMime, name.take(256).ifBlank { uri.lastPathSegment.orEmpty() })
}

private fun externalAudioConfiguration(mediaItem: MediaItem?): ExternalAudioConfiguration? {
    val extras = mediaItem?.mediaMetadata?.extras ?: return null
    val rawUri = extras.getString(EXTERNAL_AUDIO_URI).orEmpty()
    val uri = runCatching { Uri.parse(rawUri) }.getOrNull()?.takeIf { it.scheme == "content" } ?: return null
    return ExternalAudioConfiguration(
        uri = uri,
        mimeType = extras.getString(EXTERNAL_AUDIO_MIME_TYPE),
        label = extras.getString(EXTERNAL_AUDIO_LABEL).orEmpty().ifBlank { uri.lastPathSegment.orEmpty() },
    )
}

private fun metadataWithExternalAudio(
    metadata: MediaMetadata,
    configuration: ExternalAudioConfiguration,
): MediaMetadata {
    val extras = Bundle(metadata.extras ?: Bundle()).apply {
        putString(EXTERNAL_AUDIO_URI, configuration.uri.toString())
        putString(EXTERNAL_AUDIO_MIME_TYPE, configuration.mimeType)
        putString(EXTERNAL_AUDIO_LABEL, configuration.label)
    }
    return metadata.buildUpon().setExtras(extras).build()
}

internal fun replaceExternalAudio(
    player: Player?,
    configuration: ExternalAudioConfiguration?,
): Boolean {
    val active = player ?: return false
    val current = active.currentMediaItem ?: return false
    val updatedMetadata = if (configuration == null) {
        val extras = Bundle(current.mediaMetadata.extras ?: Bundle()).apply {
            remove(EXTERNAL_AUDIO_URI)
            remove(EXTERNAL_AUDIO_MIME_TYPE)
            remove(EXTERNAL_AUDIO_LABEL)
        }
        current.mediaMetadata.buildUpon().setExtras(extras).build()
    } else metadataWithExternalAudio(current.mediaMetadata, configuration)
    val updated = current.buildUpon().setMediaMetadata(updatedMetadata).build()
    val position = active.currentPosition.coerceAtLeast(0)
    val resume = active.playWhenReady
    active.setMediaItem(updated, position)
    active.prepare()
    if (resume) active.play() else active.pause()
    active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
        .build()
    return true
}

internal fun externalSubtitleConfiguration(context: Context, uri: Uri): MediaItem.SubtitleConfiguration? {
    if (uri.scheme != "content") return null
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        }
    }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment.orEmpty() }
    val extension = name.substringAfterLast('.', "").lowercase()
    val mimeType = when {
        extension == "vtt" -> MimeTypes.TEXT_VTT
        extension == "srt" -> MimeTypes.APPLICATION_SUBRIP
        context.contentResolver.getType(uri)?.equals(MimeTypes.TEXT_VTT, ignoreCase = true) == true -> MimeTypes.TEXT_VTT
        context.contentResolver.getType(uri)?.contains("subrip", ignoreCase = true) == true -> MimeTypes.APPLICATION_SUBRIP
        else -> return null
    }
    return MediaItem.SubtitleConfiguration.Builder(uri)
        .setMimeType(mimeType)
        .setLanguage(java.util.Locale.getDefault().language.takeIf(String::isNotBlank) ?: "und")
        .setLabel(name.take(256))
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
}

internal fun replaceExternalSubtitle(
    player: Player?,
    subtitle: MediaItem.SubtitleConfiguration?,
): Boolean {
    val active = player ?: return false
    val current = active.currentMediaItem ?: return false
    val local = current.localConfiguration ?: return false
    val existing = local.subtitleConfigurations.filterNot { it.uri.scheme == "content" }
    val configurations = if (subtitle == null) existing else existing + subtitle
    val updated = current.buildUpon().setSubtitleConfigurations(configurations).build()
    val position = active.currentPosition.coerceAtLeast(0)
    val resume = active.playWhenReady
    active.setMediaItem(updated, position)
    active.prepare()
    if (resume) active.play() else active.pause()
    active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .build()
    return true
}

private fun removeFutureMediaItem(player: Player, mediaId: String) {
    if (mediaId.isBlank()) return
    val firstFutureIndex = player.currentMediaItemIndex + 1
    for (index in player.mediaItemCount - 1 downTo firstFutureIndex) {
        if (player.getMediaItemAt(index).mediaId == mediaId) {
            player.removeMediaItems(index, index + 1)
        }
    }
}

private fun applyPlaybackStreamPreferences(
    player: Player,
    preferences: PlaybackStreamPreferences,
    requestedHeight: Int? = null,
) {
    val trackParameters = player.trackSelectionParameters.buildUpon()
        .setMaxVideoSize(Int.MAX_VALUE, minOf(preferences.maxHeight, requestedHeight ?: preferences.maxHeight))
    if (preferences.fps30Only) trackParameters.setMaxVideoFrameRate(30)
    if (preferences.h264Only) trackParameters.setPreferredVideoMimeType(VIDEO_H264)
    player.trackSelectionParameters = trackParameters.build()
}

internal fun trackOptions(tracks: Tracks, type: Int, player: Player, genericTrackLabel: String): List<TrackOption> =
    tracks.groups.flatMap { group ->
        if (group.type != type) return@flatMap emptyList()
        (0 until group.length).mapNotNull { index ->
            if (!group.isTrackSupported(index)) return@mapNotNull null
            val format = group.getTrackFormat(index)
            val language = format.language?.takeUnless { it == "und" }.orEmpty()
            val label = format.label?.takeIf(String::isNotBlank)
                ?: language.takeIf(String::isNotBlank)
                ?: format.codecs?.takeIf(String::isNotBlank)
                ?: "$genericTrackLabel ${index + 1}"
            TrackOption(group.mediaTrackGroup, index, if (group.isTrackSelected(index)) "$label ✓" else label)
        }
    }.distinctBy { it.group to it.index }

internal fun updateTrackOverride(player: Player?, type: Int, option: TrackOption?, disable: Boolean = false) {
    player ?: return
    val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
    if (option != null) builder.setOverrideForType(TrackSelectionOverride(option.group, listOf(option.index)))
    if (disable) builder.setTrackTypeDisabled(type, true) else builder.setTrackTypeDisabled(type, false)
    player.trackSelectionParameters = builder.build()
}

internal const val PLAYBACK_START_OVER_TEST_TAG = "lowtube-playback-start-over"
internal const val PLAYBACK_FULLSCREEN_ENTER_TAG = "lowtube-playback-fullscreen-enter"
internal const val PLAYBACK_FULLSCREEN_EXIT_TAG = "lowtube-playback-fullscreen-exit"
