package com.lowtube.android.ui.playback

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.lowtube.android.AppLocale
import com.lowtube.android.R
import com.lowtube.android.data.DoubleTapSeekOptions
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.PlaybackSubtitlePreferences
import com.lowtube.android.data.applyPlaybackSubtitlePreferences
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.LocalPlaylist
import com.lowtube.android.model.LocalVideoSource
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.ResolvedVideoStream
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeComment
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.playback.AVAILABLE_VIDEO_HEIGHTS_EXTRA
import com.lowtube.android.playback.PlaybackArtworkPolicy
import com.lowtube.android.playback.PlaybackDecoderDiagnostics
import com.lowtube.android.playback.PlaybackService
import com.lowtube.android.playback.PlaybackSpeedPolicy
import com.lowtube.android.ui.main.SaveToPlaylistDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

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
    onBrowseChannel: (String) -> Unit = {},
    onBack: () -> Unit,
    canNavigateShortsBack: Boolean = false,
    canNavigateShortsForward: Boolean = false,
    hasMoreShorts: Boolean = canNavigateShortsForward,
    shortsContinuationError: Boolean = false,
    isLoadingMoreShorts: Boolean = false,
    onNavigateShorts: (Int) -> Unit = {},
    onRetryMoreShorts: () -> Unit = { onNavigateShorts(1) },
    inPictureInPictureMode: Boolean = false,
    onPictureInPictureEligibilityChanged: (Boolean, Boolean) -> Unit = { _, _ -> },
    doubleTapSeekSeconds: Int = DoubleTapSeekOptions.DEFAULT_SECONDS,
    autoEnableSubtitles: Boolean = false,
    preferredSubtitleLanguage: String = PlaybackSubtitlePreferences.DEFAULT_LANGUAGE,
    pauseWatchHistory: Boolean = false,
    shortsSession: List<VideoItem> = emptyList(),
    shortsSessionIndex: Int = -1,
    onSelectShortsIndex: (Int) -> Unit = {},
    onPrefetchMoreShorts: () -> Unit = {},
    queueRevision: Int = 0,
    onQueueChanged: () -> Unit = {},
    onPlayQueueEntry: (QueueEntry) -> Unit = {},
    onPlayNext: ((VideoItem) -> Unit)? = null,
    googleAccountEmail: String = "",
    youtubeWatchLaterBusy: Boolean = false,
    localPlaylists: List<LocalPlaylist> = emptyList(),
    youtubeAccountPlaylists: List<YouTubePlaylist> = emptyList(),
    youtubeAccountPlaylistsBusy: Boolean = false,
    onLoadYouTubeAccountPlaylists: () -> Unit = {},
    onSaveToLocalPlaylist: (VideoItem, String) -> Unit = { _, _ -> },
    onAddVideoToYouTubePlaylist: (VideoItem, String) -> Unit = { _, _ -> },
    onRequestGoogleSignIn: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val latestPauseWatchHistory by rememberUpdatedState(pauseWatchHistory)
    val subtitlePreferences = remember(autoEnableSubtitles, preferredSubtitleLanguage) {
        PlaybackSubtitlePreferences.fromStoredValues(autoEnableSubtitles, preferredSubtitleLanguage)
    }
    val latestSubtitlePreferences by rememberUpdatedState(subtitlePreferences)
    val normalizedSeekStepSeconds = DoubleTapSeekOptions.normalize(doubleTapSeekSeconds)
    val hostActivity = context as? Activity
    val originalRequestedOrientation = remember(hostActivity) {
        hostActivity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val repository = remember(context) { InnerTubeSearchRepository(context.applicationContext) }
    val decoderPreferences = remember(context) {
        context.getSharedPreferences(PlaybackDecoderDiagnostics.PREFERENCES_NAME, Context.MODE_PRIVATE)
    }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var seekFeedbackDirection by remember(video.id, playbackRequestId) { mutableIntStateOf(0) }
    var seekFeedbackSequence by remember(video.id, playbackRequestId) { mutableIntStateOf(0) }
    var hudVisible by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(true) }
    var hudInteractionSeq by remember(video.id, playbackRequestId) { mutableIntStateOf(0) }
    var hudMenuOpen by remember { mutableStateOf(false) }
    var decoderSnapshot by remember(video.id, playbackRequestId) { mutableStateOf(PlaybackDecoderDiagnostics.read(decoderPreferences)) }
    var message by remember { mutableStateOf<String?>(null) }
    var activeRating by rememberSaveable(video.id, playbackRequestId) { mutableStateOf<String?>(null) }
    var ratingBusy by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var ratingMessage by remember(video.id, playbackRequestId) { mutableStateOf("") }
    var showGuestRatingPrompt by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var watchLaterBusy by remember(video.id, playbackRequestId) { mutableStateOf(false) }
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
    var channelSubscriberCount by remember(video.id, playbackRequestId) { mutableStateOf("") }
    val chapters = remember(watchedVideo.description) { YoutubeChapterParser.parse(watchedVideo.description) }
    var descriptionSheetOpen by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var commentsSheetOpen by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var queueSheetOpen by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var savePlaylistDialogOpen by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var localQueueRefreshTick by remember { mutableIntStateOf(0) }
    var commentsNewestFirst by rememberSaveable(video.id, playbackRequestId) { mutableStateOf(false) }
    var comments by remember(video.id, playbackRequestId) { mutableStateOf(emptyList<YouTubeComment>()) }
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
    var commentReplies by remember(video.id, playbackRequestId) { mutableStateOf(emptyMap<String, List<YouTubeComment>>()) }
    var commentReplyContinuations by remember(video.id, playbackRequestId) { mutableStateOf(emptyMap<String, String?>()) }
    var commentReplyBusyIds by remember(video.id, playbackRequestId) { mutableStateOf(emptySet<String>()) }
    var commentReplyErrors by remember(video.id, playbackRequestId) { mutableStateOf(emptyMap<String, String>()) }
    val historyGeneration = remember(library, video.id, playbackRequestId) { library.watchHistoryGeneration }
    var displayedFollowState by remember(video.id, playbackRequestId) { mutableStateOf(isFollowing) }
    var readyNotified by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var endedHandled by remember(video.id, playbackRequestId) { mutableStateOf(false) }
    var recoveryAttempts by remember(video.id, playbackRequestId, localAudioTrack?.uri) { mutableIntStateOf(0) }
    var recoveryInProgress by remember(video.id, playbackRequestId, localAudioTrack?.uri) { mutableStateOf(false) }
    var recoveryJob by remember(video.id, playbackRequestId, localAudioTrack?.uri) { mutableStateOf<Job?>(null) }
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

    val latestAutoRecover by rememberUpdatedState(autoRecover)
    val latestAutoNext by rememberUpdatedState(autoNext)
    val latestPreloadNext by rememberUpdatedState(preloadNext)
    val latestHasQueuedItems by rememberUpdatedState(hasQueuedItems)
    val latestResolveNextQueueEntry by rememberUpdatedState(onResolveNextQueueEntry)
    val latestIsQueueHead by rememberUpdatedState(onIsQueueHead)
    val latestOnPreloadedStarted by rememberUpdatedState(onPreloadedQueueEntryStarted)
    val latestPlaybackSpeed by rememberUpdatedState(playbackSpeed)
    val latestPlaybackPreferences by rememberUpdatedState(playbackPreferences)
    val latestOnPlaybackReady by rememberUpdatedState(onPlaybackReady)
    val latestOnAdvanceQueue by rememberUpdatedState(onAdvanceQueue)

    val immersiveShorts = ShortsPlaybackPolicy.isImmersiveShorts(
        videoKind = video.kind,
        hasLocalAudio = localAudioTrack != null,
        audioOnly = playbackPreferences.audioOnly,
    )
    val canUseVideoFullscreen = !immersiveShorts && localAudioTrack == null &&
        (localVideoSource != null || !playbackPreferences.audioOnly)
    val latestImmersiveShorts by rememberUpdatedState(immersiveShorts)

    LaunchedEffect(canUseVideoFullscreen) {
        if (!canUseVideoFullscreen) fullScreen = false
    }

    LaunchedEffect(hudVisible, isPlaying, hudInteractionSeq, hudMenuOpen) {
        if (WatchHudPolicy.shouldAutoHide(hudVisible, isPlaying, hudMenuOpen)) {
            delay(WatchHudPolicy.AUTO_HIDE_DELAY_MS)
            hudVisible = false
        }
    }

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

    LaunchedEffect(commentsSheetOpen, watchedVideo.id) {
        if (commentsSheetOpen && !commentsLoaded && !commentsBusy) {
            loadComments()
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
                if (continuation == null) {
                    page.channelHeader?.let { header ->
                        if (watchedVideo.channelAvatarUrl.isBlank() && header.avatarUrl.isNotBlank()) {
                            watchedVideo = watchedVideo.copy(channelAvatarUrl = header.avatarUrl)
                        }
                        if (header.subscriberCountText.isNotBlank()) {
                            channelSubscriberCount = header.subscriberCountText
                        }
                    }
                }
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

    fun loadCommentReplies(comment: YouTubeComment, continuation: String? = null) {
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

    LaunchedEffect(hostActivity, fullScreen, canUseVideoFullscreen) {
        val activity = hostActivity ?: return@LaunchedEffect
        val enabled = fullScreen && canUseVideoFullscreen
        activity.requestedOrientation = if (enabled) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else originalRequestedOrientation
        val insets = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (enabled) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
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

    val listenerHost = remember {
        object : PlaybackListenerHost {
            override val controller get() = controller
            override val stagedQueueEntry get() = stagedQueueEntry
            override val externalAudioUri get() = externalAudioUri
            override val externalSubtitleUri get() = externalSubtitleUri
            override val pauseWatchHistory get() = latestPauseWatchHistory
            override val lastObservedDurationMs get() = lastObservedDurationMs
            override val watchedVideo get() = watchedVideo
            override val historyGeneration get() = historyGeneration
            override val subtitlePreferences get() = latestSubtitlePreferences
            override val immersiveShorts get() = latestImmersiveShorts
            override val recoveryInProgress get() = recoveryInProgress
            override val readyNotified get() = readyNotified
            override val endedHandled get() = endedHandled
            override val recoveryCompletion get() = recoveryCompletion
            override val qualityRollback get() = qualityRollback
            override val playbackRequestId get() = latestPlaybackRequestId
            override val qualityChangeJob get() = qualityChangeJob
            override val autoRecover get() = latestAutoRecover
            override val recoveryAttempts get() = recoveryAttempts
            override val recoveryJob get() = recoveryJob
            override val playbackSpeed get() = latestPlaybackSpeed
            override val playbackPreferences get() = latestPlaybackPreferences

            override fun updateVideoTracks(tracks: List<TrackOption>) { availableVideoTracks = tracks }
            override fun updateStreamVideoHeights(heights: List<Int>) { availableStreamVideoHeights = heights }
            override fun updateAudioTracks(tracks: List<TrackOption>) { availableAudioTracks = tracks }
            override fun updateSubtitleTracks(tracks: List<TrackOption>) { availableSubtitleTracks = tracks }
            override fun clearExternalAudio() {
                externalAudioUri = ""
                externalAudioLabel = ""
            }
            override fun updateWatchedVideo(video: VideoItem) { watchedVideo = video }
            override fun consumeStagedQueueEntry(entry: QueueEntry) {
                stagedQueueEntry = null
                stagedQueueJob?.cancel()
                stagedQueueJob = null
                preloadAttemptedVideoId = null
                latestOnPreloadedStarted(entry)
            }
            override fun updateLastObservedDuration(durationMs: Long) { lastObservedDurationMs = durationMs }
            override fun updateRecoveryInProgress(inProgress: Boolean) { recoveryInProgress = inProgress }
            override fun updateLoading(loadingState: Boolean) { loading = loadingState }
            override fun updateMessage(msg: String?) { message = msg }
            override fun updateRecoveryCompletion(pending: CompletableDeferred<PlaybackException?>?) { recoveryCompletion = pending }
            override fun markReadyNotified() { readyNotified = true }
            override fun markEndedHandled() { endedHandled = true }
            override fun updateShouldResumePlayback(playWhenReady: Boolean) { shouldResumePlayback = playWhenReady }
            override fun updatePlayerPlaying(playing: Boolean, playbackState: Int) {
                isPlaying = playing
                isBuffering = playbackState == Player.STATE_BUFFERING
            }
            override fun updateQualityRollback(rollback: QualityPlaybackRollback?) { qualityRollback = rollback }
            override fun updateQualityChangeJob(job: Job?) { qualityChangeJob = job }
            override fun restoreQualityRollback(player: Player, rollback: QualityPlaybackRollback) =
                restoreQualityRollback(player, rollback)
            override fun updateRecoveryAttempts(attempts: Int) { recoveryAttempts = attempts }
            override fun updateRecoveryJob(job: Job?) { recoveryJob = job }
            override fun onPipEligibility(eligible: Boolean, isShorts: Boolean) =
                onPictureInPictureEligibilityChanged(eligible, isShorts)
            override fun onPlaybackReady() = latestOnPlaybackReady()
            override fun onAdvanceQueue() = latestOnAdvanceQueue()
        }
    }

    val errorListener = remember(
        video.id,
        playbackRequestId,
        localAudioTrack?.uri,
        localVideoSource?.uri,
        playbackPreferences.audioOnly,
        autoNext,
        onPlaybackReady,
        onAdvanceQueue,
        onPreloadedQueueEntryStarted,
    ) {
        PlaybackPlayerListener(
            context = context,
            repository = repository,
            library = library,
            playbackScope = playbackScope,
            genericTrackLabel = genericTrackLabel,
            localAudioTrack = localAudioTrack,
            localVideoSource = localVideoSource,
            autoNext = autoNext,
            host = listenerHost,
        )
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

    LaunchedEffect(controller, immersiveShorts) {
        controller?.repeatMode = ShortsPlaybackPolicy.repeatMode(immersiveShorts)
    }

    DisposableEffect(controller, errorListener) {
        controller?.let { active ->
            active.addListener(errorListener)
            // A controller may attach after MediaSession has already prepared the current item.
            // In that case onTracksChanged is not guaranteed to run again, leaving quality and
            // audio menus empty until the next item transition.
            errorListener.onTracksChanged(active.currentTracks)
            isPlaying = active.isPlaying
            isBuffering = active.playbackState == Player.STATE_BUFFERING
        }
        onDispose {
            controller?.removeListener(errorListener)
        }
    }

    fun saveCurrentWatchProgress(active: Player) {
        if (latestPauseWatchHistory ||
            localAudioTrack != null ||
            watchedVideo.id != video.id ||
            active.currentMediaItem?.mediaId != video.id ||
            active.playbackState == Player.STATE_ENDED
        ) return
        val position = active.currentPosition
        if (position > 0) {
            library.recordWatchProgress(
                watchedVideo,
                position,
                active.duration.coerceAtLeast(0),
                historyGeneration = historyGeneration,
            )
        }
    }

    suspend fun saveCurrentWatchProgressOffMain(active: Player) {
        if (latestPauseWatchHistory ||
            localAudioTrack != null ||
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
                activeController.repeatMode = ShortsPlaybackPolicy.repeatMode(immersiveShorts)
                PlaybackSpeedPolicy.apply(activeController, playbackSpeed)
                applyPlaybackSubtitlePreferences(activeController, subtitlePreferences, AppLocale.language(context))
                loading = false
                readyNotified = true
                shouldResumePlayback = activeController.playWhenReady
                isPlaying = activeController.isPlaying
                isBuffering = activeController.playbackState == Player.STATE_BUFFERING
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
            applyPlaybackSubtitlePreferences(activeController, subtitlePreferences, AppLocale.language(context))
            activeController.repeatMode = ShortsPlaybackPolicy.repeatMode(immersiveShorts)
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
        val queuedEntry = resolveNextQueueEntrySafely(latestResolveNextQueueEntry) ?: return@LaunchedEffect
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

    LaunchedEffect(controller, video.id, playbackRequestId, autoNext, preloadNext, localAudioTrack?.uri, immersiveShorts) {
        val activeController = controller ?: return@LaunchedEffect
        if (!autoNext || !preloadNext || localAudioTrack != null || immersiveShorts) {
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
            val buffering = activeController.playWhenReady && activeController.playbackState == Player.STATE_BUFFERING
            if (buffering) {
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
                    enabled = latestPreloadNext && !latestImmersiveShorts,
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

    val rateVideoAction: (String) -> Unit = { requested ->
        if (!browserRatingAvailable && !googleRatingAvailable) {
            showGuestRatingPrompt = true
            ratingMessage = context.getString(R.string.youtube_rate_sign_in_required)
            if (immersiveShorts) {
                Toast.makeText(context, ratingMessage, Toast.LENGTH_SHORT).show()
            }
        } else if (!ratingBusy && !watchLaterBusy) {
            showGuestRatingPrompt = false
            ratingBusy = true
            ratingMessage = ""
            onRateYouTubeVideo(watchedVideo.id, requested) { result ->
                ratingBusy = false
                result.onSuccess {
                    activeRating = if (activeRating == requested) null else requested
                    ratingMessage = context.getString(R.string.youtube_rating_saved)
                    if (immersiveShorts) {
                        Toast.makeText(context, ratingMessage, Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { failure ->
                    ratingMessage = failure.message ?: context.getString(R.string.youtube_rating_failed)
                    if (immersiveShorts) {
                        Toast.makeText(context, ratingMessage, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val shareVideoAction: () -> Unit = {
        val shareUrl = if (watchedVideo.kind == "shorts") watchedVideo.url.ifBlank { "https://www.youtube.com/shorts/${watchedVideo.id}" }
        else "https://www.youtube.com/watch?v=${watchedVideo.id}"
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareUrl)
        }
        context.startActivity(Intent.createChooser(share, context.getString(R.string.share_link)))
    }

    val copyUrlAction: () -> Unit = {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                context.getString(R.string.copy_url),
                playbackClipboardUrl(watchedVideo),
            ),
        )
        Toast.makeText(context, R.string.url_copied, Toast.LENGTH_SHORT).show()
    }

    val removeExternalAudioAction: () -> Unit = {
        if (replaceExternalAudio(controller, null)) {
            val previous = externalAudioUri
            externalAudioUri = ""
            externalAudioLabel = ""
            message = null
            runCatching {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            message = context.getString(R.string.subtitles_player_unavailable)
        }
    }

    val removeExternalSubtitleAction: () -> Unit = {
        if (replaceExternalSubtitle(controller, null)) {
            val previous = externalSubtitleUri
            externalSubtitleUri = ""
            message = null
            runCatching {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            message = context.getString(R.string.subtitles_player_unavailable)
        }
    }

    val updateSpeedAction: (Float) -> Unit = { speed ->
        onPlaybackSpeedChanged(speed)
        controller?.let { PlaybackSpeedPolicy.apply(it, speed) }
    }

    val selectAutoQualityAction: () -> Unit = {
        if (localVideoSource != null) {
            controller?.let { active ->
                active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                    .build()
            }
        } else {
            selectRemoteQuality(null)
        }
    }

    if (inPictureInPictureMode) {
        Box(Modifier.fillMaxSize()) {
            if (!playbackPreferences.audioOnly && localAudioTrack == null) controller?.let { activeController ->
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { viewContext: Context -> PlayerView(viewContext).apply { player = activeController; useController = false } },
                    update = { it.player = activeController; it.useController = false },
                    onRelease = { view -> view.player = null },
                )
            }
        }
        return
    }

    Scaffold(topBar = {
        if (!immersiveShorts && !fullScreen) TopAppBar(
            title = { Text(stringResource(R.string.now_playing)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.back))
                }
            },
        )
    }) { padding ->
        if (fullScreen && canUseVideoFullscreen) {
            WatchPlayerSurface(
                controller = controller,
                title = watchedVideo.title,
                fullScreen = true,
                hudVisible = hudVisible,
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                loading = loading,
                message = message,
                hasQueuedItems = hasQueuedItems,
                seekStepSeconds = normalizedSeekStepSeconds,
                seekFeedbackDirection = seekFeedbackDirection,
                playbackSpeed = playbackSpeed,
                availableVideoTracks = availableVideoTracks,
                qualityMenuVideoHeights = qualityMenuVideoHeights,
                availableAudioTracks = availableAudioTracks,
                availableSubtitleTracks = availableSubtitleTracks,
                externalAudioUri = externalAudioUri,
                externalAudioLabel = externalAudioLabel,
                externalSubtitleUri = externalSubtitleUri,
                audioOnly = playbackPreferences.audioOnly,
                isLocalVideo = localVideoSource != null,
                qualityChangeBusy = qualityChangeJob?.isActive == true,
                onToggleHud = {
                    hudVisible = !hudVisible
                    if (hudVisible) hudInteractionSeq++
                },
                onHudInteraction = { hudInteractionSeq++ },
                onMenuOpenChanged = { hudMenuOpen = it },
                onSeek = seekBy,
                onPreviousVideo = onPreviousVideo,
                onAdvanceQueue = onAdvanceQueue,
                onToggleFullscreen = { fullScreen = false },
                onPlaybackSpeedChanged = updateSpeedAction,
                onSelectAutoQuality = selectAutoQualityAction,
                onSelectVideoTrack = { updateTrackOverride(controller, C.TRACK_TYPE_VIDEO, it) },
                onSelectRemoteQuality = { selectRemoteQuality(it) },
                onSelectAutoAudio = { updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, null) },
                onSelectAudioTrack = { updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, it) },
                onPickExternalAudio = { audioPicker.launch(arrayOf("audio/*", "application/octet-stream")) },
                onRemoveExternalAudio = removeExternalAudioAction,
                onDisableSubtitles = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null, disable = true) },
                onSelectAutoSubtitles = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null) },
                onSelectSubtitleTrack = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, it) },
                onPickExternalSubtitle = { subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream")) },
                onRemoveExternalSubtitle = removeExternalSubtitleAction,
                modifier = Modifier.fillMaxSize(),
            )
            return@Scaffold
        }

        if (immersiveShorts) {
            ShortsScreen(
                watchedVideo = watchedVideo,
                playbackRequestId = playbackRequestId,
                controller = controller,
                isPlaying = isPlaying,
                loading = loading,
                message = message,
                shortsSession = shortsSession,
                shortsSessionIndex = shortsSessionIndex,
                canNavigateBack = canNavigateShortsBack,
                canNavigateForward = canNavigateShortsForward,
                hasMoreShorts = hasMoreShorts,
                continuationError = shortsContinuationError,
                isLoadingMore = isLoadingMoreShorts,
                onSelectShortsIndex = onSelectShortsIndex,
                onNavigateShorts = onNavigateShorts,
                onRetryMoreShorts = onRetryMoreShorts,
                onPrefetchMoreShorts = onPrefetchMoreShorts,
                onSaveWatchProgress = { controller?.let(::saveCurrentWatchProgress) },
                isFollowing = displayedFollowState,
                onToggleFollow = { displayedFollowState = onToggleFollow(watchedVideo) },
                onBrowseChannel = onBrowseChannel,
                browserRatingAvailable = browserRatingAvailable,
                ratingBusy = ratingBusy,
                activeRating = activeRating,
                onRateVideo = rateVideoAction,
                onOpenComments = {
                    commentsSheetOpen = true
                    if (!commentsLoaded) loadComments()
                },
                commentsCountText = commentsCountText,
                onSaveLocalWatchLater = {
                    runCatching {
                        library.saveToWatchLater(watchedVideo, context.getString(R.string.watch_later))
                    }.onSuccess {
                        Toast.makeText(context, R.string.saved_to_watch_later, Toast.LENGTH_SHORT).show()
                    }.onFailure { failure ->
                        Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                    }
                },
                watchLaterBusy = watchLaterBusy,
                onSaveBrowserWatchLater = {
                    watchLaterBusy = true
                    onSaveBrowserYouTubeWatchLater(watchedVideo.id) { result ->
                        watchLaterBusy = false
                        result.onSuccess {
                            Toast.makeText(context, R.string.saved_to_youtube_watch_later, Toast.LENGTH_SHORT).show()
                        }.onFailure { failure ->
                            Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onShare = shareVideoAction,
                onBack = onBack,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        } else {
            AdaptivePlaybackLayout(
                hasVideoPane = localAudioTrack == null && (localVideoSource != null || !playbackPreferences.audioOnly),
                modifier = Modifier.fillMaxSize().padding(padding),
                videoPane = {
                    if ((localVideoSource != null || !playbackPreferences.audioOnly) && localAudioTrack == null) {
                        WatchPlayerSurface(
                            controller = controller,
                            title = watchedVideo.title,
                            fullScreen = false,
                            hudVisible = hudVisible,
                            isPlaying = isPlaying,
                            isBuffering = isBuffering,
                            loading = loading,
                            message = null,
                            hasQueuedItems = hasQueuedItems,
                            seekStepSeconds = normalizedSeekStepSeconds,
                            seekFeedbackDirection = seekFeedbackDirection,
                            playbackSpeed = playbackSpeed,
                            availableVideoTracks = availableVideoTracks,
                            qualityMenuVideoHeights = qualityMenuVideoHeights,
                            availableAudioTracks = availableAudioTracks,
                            availableSubtitleTracks = availableSubtitleTracks,
                            externalAudioUri = externalAudioUri,
                            externalAudioLabel = externalAudioLabel,
                            externalSubtitleUri = externalSubtitleUri,
                            audioOnly = playbackPreferences.audioOnly,
                            isLocalVideo = localVideoSource != null,
                            qualityChangeBusy = qualityChangeJob?.isActive == true,
                            onToggleHud = {
                                hudVisible = !hudVisible
                                if (hudVisible) hudInteractionSeq++
                            },
                            onHudInteraction = { hudInteractionSeq++ },
                            onMenuOpenChanged = { hudMenuOpen = it },
                            onSeek = seekBy,
                            onPreviousVideo = onPreviousVideo,
                            onAdvanceQueue = onAdvanceQueue,
                            onToggleFullscreen = { fullScreen = true },
                            onPlaybackSpeedChanged = updateSpeedAction,
                            onSelectAutoQuality = selectAutoQualityAction,
                            onSelectVideoTrack = { updateTrackOverride(controller, C.TRACK_TYPE_VIDEO, it) },
                            onSelectRemoteQuality = { selectRemoteQuality(it) },
                            onSelectAutoAudio = { updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, null) },
                            onSelectAudioTrack = { updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, it) },
                            onPickExternalAudio = { audioPicker.launch(arrayOf("audio/*", "application/octet-stream")) },
                            onRemoveExternalAudio = removeExternalAudioAction,
                            onDisableSubtitles = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null, disable = true) },
                            onSelectAutoSubtitles = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null) },
                            onSelectSubtitleTrack = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, it) },
                            onPickExternalSubtitle = { subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream")) },
                            onRemoveExternalSubtitle = removeExternalSubtitleAction,
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                        )
                    }
                },
                detailsPane = {
                    WatchDetailsPane(
                        watchedVideo = watchedVideo,
                        channelSubscriberCount = channelSubscriberCount,
                        chapters = chapters,
                        localAudioTrack = localAudioTrack,
                        localVideoSource = localVideoSource,
                        audioOnly = playbackPreferences.audioOnly,
                        activeRating = activeRating,
                        ratingBusy = ratingBusy,
                        ratingMessage = ratingMessage,
                        showGuestRatingPrompt = showGuestRatingPrompt,
                        isFollowing = displayedFollowState,
                        hasQueuedItems = hasQueuedItems,
                        loading = loading,
                        controllerReady = controller != null,
                        canStartOver = controller?.currentMediaItem?.mediaId == watchedVideo.id,
                        message = message,
                        playbackSpeed = playbackSpeed,
                        decoderSnapshot = decoderSnapshot,
                        availableVideoTracks = availableVideoTracks,
                        qualityMenuVideoHeights = qualityMenuVideoHeights,
                        availableAudioTracks = availableAudioTracks,
                        availableSubtitleTracks = availableSubtitleTracks,
                        externalAudioUri = externalAudioUri,
                        externalAudioLabel = externalAudioLabel,
                        externalSubtitleUri = externalSubtitleUri,
                        qualityChangeBusy = qualityChangeJob?.isActive == true,
                        commentsCountText = commentsCountText,
                        relatedVideos = relatedVideos,
                        relatedVideosContinuation = relatedVideosContinuation,
                        relatedVideosLoading = relatedVideosLoading,
                        relatedVideosLoaded = relatedVideosLoaded,
                        relatedVideosMessage = relatedVideosMessage,
                        onLike = { rateVideoAction("LIKE") },
                        onDislike = { rateVideoAction("DISLIKE") },
                        onSave = { savePlaylistDialogOpen = true },
                        onShare = shareVideoAction,
                        onCopyUrl = copyUrlAction,
                        onOpenQueue = { queueSheetOpen = true },
                        onOpenDescription = { descriptionSheetOpen = true },
                        onOpenComments = {
                            commentsSheetOpen = true
                            if (!commentsLoaded) loadComments()
                        },
                        onRequestGoogleSignIn = onRequestGoogleSignIn,
                        onBrowseChannel = onBrowseChannel,
                        onToggleFollow = { displayedFollowState = onToggleFollow(watchedVideo) },
                        onSeekToChapter = { controller?.seekTo(it) },
                        onPreviousVideo = onPreviousVideo,
                        onAdvanceQueue = onAdvanceQueue,
                        onStartOver = {
                            val targetId = watchedVideo.id
                            controller?.takeIf { it.currentMediaItem?.mediaId == targetId }?.let { active ->
                                library.resetWatchProgress(targetId)
                                active.seekTo(0L)
                                message = null
                            }
                        },
                        onPlaybackSpeedChanged = updateSpeedAction,
                        onSelectAutoQuality = selectAutoQualityAction,
                        onSelectVideoTrack = { updateTrackOverride(controller, C.TRACK_TYPE_VIDEO, it) },
                        onSelectRemoteQuality = { selectRemoteQuality(it) },
                        onSelectAutoAudio = { updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, null) },
                        onSelectAudioTrack = { updateTrackOverride(controller, C.TRACK_TYPE_AUDIO, it) },
                        onPickExternalAudio = { audioPicker.launch(arrayOf("audio/*", "application/octet-stream")) },
                        onRemoveExternalAudio = removeExternalAudioAction,
                        onDisableSubtitles = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null, disable = true) },
                        onSelectAutoSubtitles = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, null) },
                        onSelectSubtitleTrack = { updateTrackOverride(controller, C.TRACK_TYPE_TEXT, it) },
                        onPickExternalSubtitle = { subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream")) },
                        onRemoveExternalSubtitle = removeExternalSubtitleAction,
                        onPlayRelatedVideo = onPlayRelatedVideo,
                        onAddRelatedVideoToQueue = onAddRelatedVideoToQueue,
                        onPlayNextRelatedVideo = { item ->
                            if (onPlayNext != null) {
                                onPlayNext(item)
                                localQueueRefreshTick++
                            } else {
                                runCatching { library.enqueueAtFront(item) }
                                    .onSuccess {
                                        localQueueRefreshTick++
                                        onQueueChanged()
                                    }
                            }
                        },
                        onSaveRelatedVideoToWatchLater = onSaveRelatedVideoToWatchLater,
                        onLoadMoreRelatedVideos = { loadRelatedVideos(it) },
                    )
                },
            )
        }
    }

    if (descriptionSheetOpen) {
        WatchDescriptionSheet(
            video = watchedVideo,
            chapters = chapters,
            onSeekToChapter = { controller?.seekTo(it) },
            onDismiss = { descriptionSheetOpen = false },
        )
    }

    if (commentsSheetOpen) {
        val canPostGoogleComment = (googleRatingAvailable || browserRatingAvailable) && YOUTUBE_CHANNEL_ID_REGEX.matches(watchedVideo.channelId)
        WatchCommentsSheet(
            commentsCountText = commentsCountText,
            comments = comments,
            commentsContinuation = commentsContinuation,
            commentsBusy = commentsBusy,
            commentsLoaded = commentsLoaded,
            commentsMessage = commentsMessage,
            commentsNewestFirst = commentsNewestFirst,
            onChangeSort = { newest ->
                commentsNewestFirst = newest
                comments = emptyList()
                commentsContinuation = null
                commentsLoaded = false
                loadComments()
            },
            onLoadMore = { loadComments(commentsContinuation) },
            canPostGoogleComment = canPostGoogleComment,
            onRequestGoogleSignIn = onRequestGoogleSignIn,
            commentDraft = commentDraft,
            onCommentDraftChange = {
                commentDraft = it
                commentPostMessage = ""
            },
            commentPostBusy = commentPostBusy,
            commentPostMessage = commentPostMessage,
            onSubmitComment = submit@{
                val submitted = commentDraft.trim()
                if (submitted.isBlank() || commentPostBusy) return@submit
                commentPostBusy = true
                commentPostMessage = ""
                onPostGoogleYouTubeComment(watchedVideo.id, watchedVideo.channelId, submitted) { result ->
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
            replyingToCommentId = replyingToCommentId,
            replyDraft = replyDraft,
            onReplyDraftChange = {
                replyDraft = it
                replyMessage = ""
            },
            replyBusy = replyBusy,
            replyMessage = replyMessage,
            onToggleReplyComposer = { commentId ->
                replyingToCommentId = if (replyingToCommentId == commentId) null else commentId
                replyDraft = ""
                replyMessage = ""
            },
            onSubmitReply = replySubmit@{ commentId ->
                val submitted = replyDraft.trim()
                if (submitted.isBlank() || replyBusy) return@replySubmit
                replyBusy = true
                replyMessage = ""
                onReplyGoogleYouTubeComment(commentId, submitted) { result ->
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
            expandedReplyIds = expandedCommentReplyIds,
            commentReplies = commentReplies,
            commentReplyContinuations = commentReplyContinuations,
            commentReplyBusyIds = commentReplyBusyIds,
            commentReplyErrors = commentReplyErrors,
            onToggleReplies = { comment ->
                if (comment.id in expandedCommentReplyIds) {
                    expandedCommentReplyIds = expandedCommentReplyIds - comment.id
                } else {
                    expandedCommentReplyIds = expandedCommentReplyIds + comment.id
                    if (comment.id !in commentReplies && comment.replyContinuation != null) {
                        loadCommentReplies(comment, comment.replyContinuation)
                    }
                }
            },
            onLoadMoreReplies = { comment, token -> loadCommentReplies(comment, token) },
            onDismiss = { commentsSheetOpen = false },
        )
    }

    if (queueSheetOpen) {
        val entries = remember(library, queueRevision, localQueueRefreshTick) { library.queue() }
        WatchQueueSheet(
            currentVideo = watchedVideo,
            entries = entries,
            onPlayEntry = { entry ->
                queueSheetOpen = false
                onPlayQueueEntry(entry)
            },
            onPlayNextEntry = { entry ->
                library.moveQueueEntryToTop(entry.rowId)
                localQueueRefreshTick++
                onQueueChanged()
            },
            onMoveEntry = { entry, delta ->
                library.moveQueueEntry(entry.rowId, delta)
                localQueueRefreshTick++
                onQueueChanged()
            },
            onRemoveEntry = { entry ->
                library.removeQueueEntry(entry.rowId)
                localQueueRefreshTick++
                onQueueChanged()
            },
            onClearQueue = {
                library.clearQueue()
                localQueueRefreshTick++
                onQueueChanged()
            },
            onDismiss = { queueSheetOpen = false },
        )
    }

    if (savePlaylistDialogOpen) {
        val effectivePlaylists = remember(library, localPlaylists, localQueueRefreshTick) {
            localPlaylists.ifEmpty { library.playlists() }
        }
        SaveToPlaylistDialog(
            video = watchedVideo,
            localPlaylists = effectivePlaylists,
            googleAccountEmail = googleAccountEmail,
            youtubeBrowserSessionConnected = browserRatingAvailable,
            youtubeWatchLaterBusy = youtubeWatchLaterBusy,
            youtubeAccountPlaylists = youtubeAccountPlaylists,
            youtubeAccountPlaylistsBusy = youtubeAccountPlaylistsBusy,
            onLoadYouTubeAccountPlaylists = onLoadYouTubeAccountPlaylists,
            onSaveVideo = {
                savePlaylistDialogOpen = false
                runCatching { library.saveToWatchLater(watchedVideo, context.getString(R.string.watch_later)) }
                    .onSuccess { Toast.makeText(context, R.string.saved_to_watch_later, Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
            },
            onSaveToYouTubeWatchLater = {
                savePlaylistDialogOpen = false
                watchLaterBusy = true
                onSaveBrowserYouTubeWatchLater(watchedVideo.id) { result ->
                    watchLaterBusy = false
                    result.onSuccess {
                        Toast.makeText(context, R.string.saved_to_youtube_watch_later, Toast.LENGTH_SHORT).show()
                    }.onFailure { failure ->
                        Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                    }
                }
            },
            onSaveToPlaylist = { playlistId ->
                savePlaylistDialogOpen = false
                if (localPlaylists.isNotEmpty()) {
                    onSaveToLocalPlaylist(watchedVideo, playlistId)
                } else {
                    runCatching { library.addVideo(playlistId, watchedVideo) }
                        .onSuccess { Toast.makeText(context, R.string.saved_to_playlist, Toast.LENGTH_SHORT).show() }
                        .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                }
            },
            onAddVideoToYouTubePlaylist = { playlistId ->
                savePlaylistDialogOpen = false
                onAddVideoToYouTubePlaylist(watchedVideo, playlistId)
            },
            onDismiss = { savePlaylistDialogOpen = false },
        )
    }
}

internal fun playbackClipboardUrl(video: VideoItem): String =
    if (video.kind == "shorts") "https://www.youtube.com/shorts/${video.id}"
    else "https://www.youtube.com/watch?v=${video.id}"

internal suspend fun resolveNextQueueEntrySafely(
    resolver: suspend () -> QueueEntry?,
): QueueEntry? = try {
    resolver()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
