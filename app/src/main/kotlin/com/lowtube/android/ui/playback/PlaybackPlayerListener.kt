package com.lowtube.android.ui.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.session.MediaController
import com.lowtube.android.AppLocale
import com.lowtube.android.R
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.PlaybackSubtitlePreferences
import com.lowtube.android.data.applyPlaybackSubtitlePreferences
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.LocalVideoSource
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.VideoItem
import com.lowtube.android.playback.AVAILABLE_VIDEO_HEIGHTS_EXTRA
import com.lowtube.android.playback.PlaybackSpeedPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

internal interface PlaybackListenerHost {
    val controller: MediaController?
    val stagedQueueEntry: QueueEntry?
    val externalAudioUri: String
    val externalSubtitleUri: String
    val pauseWatchHistory: Boolean
    val lastObservedDurationMs: Long
    val watchedVideo: VideoItem
    val historyGeneration: Long
    val subtitlePreferences: PlaybackSubtitlePreferences
    val immersiveShorts: Boolean
    val recoveryInProgress: Boolean
    val readyNotified: Boolean
    val endedHandled: Boolean
    val recoveryCompletion: CompletableDeferred<PlaybackException?>?
    val qualityRollback: QualityPlaybackRollback?
    val playbackRequestId: Long
    val qualityChangeJob: Job?
    val autoRecover: Boolean
    val recoveryAttempts: Int
    val recoveryJob: Job?
    val playbackSpeed: Float
    val playbackPreferences: PlaybackStreamPreferences

    fun updateVideoTracks(tracks: List<TrackOption>)
    fun updateStreamVideoHeights(heights: List<Int>)
    fun updateAudioTracks(tracks: List<TrackOption>)
    fun updateSubtitleTracks(tracks: List<TrackOption>)
    fun clearExternalAudio()
    fun updateWatchedVideo(video: VideoItem)
    fun consumeStagedQueueEntry(entry: QueueEntry)
    fun updateLastObservedDuration(durationMs: Long)
    fun updateRecoveryInProgress(inProgress: Boolean)
    fun updateLoading(loadingState: Boolean)
    fun updateMessage(msg: String?)
    fun updateRecoveryCompletion(pending: CompletableDeferred<PlaybackException?>?)
    fun markReadyNotified()
    fun markEndedHandled()
    fun updateShouldResumePlayback(playWhenReady: Boolean)
    fun updatePlayerPlaying(playing: Boolean, playbackState: Int)
    fun updateQualityRollback(rollback: QualityPlaybackRollback?)
    fun updateQualityChangeJob(job: Job?)
    fun restoreQualityRollback(player: Player, rollback: QualityPlaybackRollback)
    fun updateRecoveryAttempts(attempts: Int)
    fun updateRecoveryJob(job: Job?)
    fun onPipEligibility(eligible: Boolean, isShorts: Boolean)
    fun onPlaybackReady()
    fun onAdvanceQueue()
}

internal class PlaybackPlayerListener(
    private val context: Context,
    private val repository: InnerTubeSearchRepository,
    private val library: LocalLibraryRepository,
    private val playbackScope: CoroutineScope,
    private val genericTrackLabel: String,
    private val localAudioTrack: LocalAudioTrack?,
    private val localVideoSource: LocalVideoSource?,
    private val autoNext: Boolean,
    private val host: PlaybackListenerHost,
) : Player.Listener {

    override fun onTracksChanged(tracks: Tracks) {
        val active = host.controller ?: return
        host.updateVideoTracks(videoTrackOptions(tracks, genericTrackLabel))
        val heights = active.currentMediaItem?.mediaMetadata?.extras
            ?.getString(AVAILABLE_VIDEO_HEIGHTS_EXTRA)
            ?.split(',')
            ?.mapNotNull(String::toIntOrNull)
            .orEmpty()
        host.updateStreamVideoHeights(heights)
        host.updateAudioTracks(trackOptions(tracks, C.TRACK_TYPE_AUDIO, active, genericTrackLabel))
        host.updateSubtitleTracks(trackOptions(tracks, C.TRACK_TYPE_TEXT, active, genericTrackLabel))
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val staged = host.stagedQueueEntry ?: return
        if (mediaItem?.mediaId != staged.video.id) return
        val active = host.controller ?: return
        val previousAudio = host.externalAudioUri
        if (previousAudio.isNotBlank()) {
            host.clearExternalAudio()
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(previousAudio),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        val durationMs = host.lastObservedDurationMs
        if (!host.pauseWatchHistory && durationMs > 0) {
            library.recordWatchProgress(
                host.watchedVideo,
                durationMs,
                durationMs,
                complete = true,
                historyGeneration = host.historyGeneration,
            )
        }
        val previousItemCount = active.currentMediaItemIndex
        if (previousItemCount > 0) active.removeMediaItems(0, previousItemCount)
        host.updateWatchedVideo(staged.video)
        applyPlaybackSubtitlePreferences(active, host.subtitlePreferences, AppLocale.language(context))
        host.consumeStagedQueueEntry(staged)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        val active = host.controller
        val isPlaying = active?.isPlaying == true
        val isShorts = host.immersiveShorts
        host.updatePlayerPlaying(isPlaying, playbackState)
        host.onPipEligibility(
            PlaybackPictureInPicturePolicy.isEligible(
                isPlaying = isPlaying,
                playbackState = playbackState,
                hasCurrentItem = active?.currentMediaItem != null,
                hasLocalAudioTrack = localAudioTrack != null,
                audioOnly = host.playbackPreferences.audioOnly,
            ),
            isShorts,
        )
        if (playbackState == Player.STATE_READY) {
            active?.duration?.takeIf { it > 0 }?.let(host::updateLastObservedDuration)
        }
        if (playbackState == Player.STATE_READY && host.recoveryInProgress) {
            host.updateRecoveryInProgress(false)
            host.updateLoading(false)
            host.updateMessage(null)
            host.recoveryCompletion?.complete(null)
        }
        if (playbackState == Player.STATE_READY && !host.readyNotified) {
            host.markReadyNotified()
            host.onPlaybackReady()
        }
        if (playbackState == Player.STATE_ENDED) {
            if (localAudioTrack == null && !host.pauseWatchHistory) {
                active?.let { player ->
                    library.recordWatchProgress(
                        host.watchedVideo,
                        player.currentPosition.coerceAtLeast(0),
                        player.duration.coerceAtLeast(0),
                        complete = true,
                        historyGeneration = host.historyGeneration,
                    )
                }
            }
            if (ShortsPlaybackPolicy.shouldAdvanceQueueOnEnded(
                    isLocalAudio = localAudioTrack != null,
                    immersiveShorts = isShorts,
                    autoNext = autoNext,
                    endedHandled = host.endedHandled,
                )
            ) {
                host.markEndedHandled()
                host.onAdvanceQueue()
            }
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        val active = host.controller
        val playbackState = active?.playbackState ?: Player.STATE_IDLE
        host.updatePlayerPlaying(isPlaying, playbackState)
        host.onPipEligibility(
            PlaybackPictureInPicturePolicy.isEligible(
                isPlaying = isPlaying,
                playbackState = playbackState,
                hasCurrentItem = active?.currentMediaItem != null,
                hasLocalAudioTrack = localAudioTrack != null,
                audioOnly = host.playbackPreferences.audioOnly,
            ),
            host.immersiveShorts,
        )
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        host.updateShouldResumePlayback(playWhenReady)
    }

    override fun onPlayerError(error: PlaybackException) {
        host.onPipEligibility(false, host.immersiveShorts)
        host.recoveryCompletion?.let { pending ->
            if (!pending.isCompleted) {
                pending.complete(error)
                return
            }
        }
        val failedQualitySwitch = host.qualityRollback
        val activePlayer = host.controller
        val requestId = host.playbackRequestId
        val failedItemStillActive = failedQualitySwitch?.matches(activePlayer?.currentMediaItem, requestId) == true
        val switchNotYetConfirmed = failedQualitySwitch != null && activePlayer != null &&
            activePlayer.currentPosition < failedQualitySwitch.positionMs + QUALITY_SWITCH_CONFIRMATION_POSITION_MS
        val qualityClientRetry = qualitySwitchAlternateClientRetry(activePlayer?.currentMediaItem, error)
        if (failedQualitySwitch != null && activePlayer != null && failedItemStillActive &&
            switchNotYetConfirmed && qualityClientRetry != null && host.qualityChangeJob?.isActive != true
        ) {
            retryQuality(activePlayer, failedQualitySwitch, qualityClientRetry)
            return
        }
        if (failedQualitySwitch != null && activePlayer != null && failedItemStillActive && switchNotYetConfirmed) {
            host.restoreQualityRollback(activePlayer, failedQualitySwitch)
            return
        }
        if (failedQualitySwitch != null) host.updateQualityRollback(null)
        host.updateMessage(PlaybackFailureMessages.text(context, error))
        if (!PlaybackRecoveryPolicy.shouldRetryPlayerError(
                host.autoRecover,
                host.recoveryAttempts,
                error.errorCode,
                PlaybackRecoveryPolicy.httpStatusCode(error.cause),
            ) || localAudioTrack != null || localVideoSource != null || host.recoveryJob?.isActive == true
        ) return

        val activeController = host.controller ?: return
        startRecoveryLoop(activeController, error)
    }

    private suspend fun fetchAltStream(
        failedVideo: VideoItem,
        prefs: PlaybackStreamPreferences,
        retry: QualitySwitchClientRetry,
    ) = withTimeout(25_000) {
        repository.resolvePlayback(
            failedVideo,
            prefs,
            preferredVideoHeight = retry.height.takeIf { it > 0 },
            preferredClientName = retry.preferredClientName,
            excludedClientNames = retry.excludedClientNames,
        )
    }

    private fun retryQuality(
        activePlayer: MediaController,
        failedQualitySwitch: QualityPlaybackRollback,
        retry: QualitySwitchClientRetry,
    ) {
        val failedItem = activePlayer.currentMediaItem ?: return
        val failedVideo = host.watchedVideo
        val job = playbackScope.launch {
            host.updateLoading(true)
            host.updateMessage(null)
            try {
                val prefs = host.playbackPreferences
                val alternateStream = fetchAltStream(failedVideo, prefs, retry)
                if (!failedQualitySwitch.matches(activePlayer.currentMediaItem, host.playbackRequestId)) {
                    return@launch
                }
                val externalAudio = externalAudioConfiguration(failedItem)
                val externalSubtitle = host.externalSubtitleUri.takeIf(String::isNotBlank)?.let(Uri::parse)
                    ?.let { externalSubtitleConfiguration(context, it) }
                val retryItem = remoteMediaItem(
                    stream = alternateStream,
                    externalAudio = externalAudio,
                    playbackRequestId = failedQualitySwitch.playbackRequestId,
                    queueRowId = failedQualitySwitch.queueRowId,
                    externalSubtitle = externalSubtitle,
                    qualitySwitchRequested = true,
                    requestedVideoHeight = retry.height.takeIf { it > 0 },
                    qualityAlternateClientRetries = retry.nextAttempt,
                    qualityAttemptedClients = retry.excludedClientNames + alternateStream.resolverClientName,
                )
                val currentIndex = activePlayer.currentMediaItemIndex.coerceAtLeast(0)
                activePlayer.trackSelectionParameters = activePlayer.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                    .build()
                applyPlaybackStreamPreferences(activePlayer, prefs, retry.height.takeIf { it > 0 })
                host.updateWatchedVideo(alternateStream.video)
                host.updateStreamVideoHeights(alternateStream.availableVideoHeights)
                activePlayer.replaceMediaItem(currentIndex, retryItem)
                activePlayer.seekTo(currentIndex, failedQualitySwitch.positionMs)
                activePlayer.prepare()
                PlaybackSpeedPolicy.apply(activePlayer, failedQualitySwitch.speed)
                if (failedQualitySwitch.wasPlaying) activePlayer.play() else activePlayer.pause()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (failedQualitySwitch.matches(activePlayer.currentMediaItem, host.playbackRequestId)) {
                    host.restoreQualityRollback(activePlayer, failedQualitySwitch)
                }
            } finally {
                host.updateLoading(false)
                host.updateQualityChangeJob(null)
            }
        }
        host.updateQualityChangeJob(job)
    }

    private fun startRecoveryLoop(activeController: MediaController, initialError: PlaybackException) {
        var resumePositionMs = activeController.currentPosition.coerceAtLeast(0)
        val wasPlaying = activeController.playWhenReady
        host.updateRecoveryInProgress(true)
        host.updateLoading(true)
        val job = playbackScope.launch {
            var currentError: PlaybackException? = initialError
            var lastFailure: Throwable? = null
            var recovered = false
            try {
                while (host.recoveryAttempts < PlaybackRecoveryPolicy.MAX_RETRIES && currentError != null) {
                    val nextAttempt = host.recoveryAttempts + 1
                    if (!PlaybackRecoveryPolicy.shouldRetryPlayerError(
                            host.autoRecover,
                            host.recoveryAttempts,
                            currentError.errorCode,
                            PlaybackRecoveryPolicy.httpStatusCode(currentError.cause),
                        )
                    ) break
                    host.updateRecoveryAttempts(nextAttempt)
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
                    host.updateMessage(
                        context.getString(R.string.recovering_playback, nextAttempt, PlaybackRecoveryPolicy.MAX_RETRIES),
                    )
                    delay(PlaybackRecoveryPolicy.retryDelayMillis(nextAttempt))

                    val prefs = host.playbackPreferences
                    val stream = try {
                        repository.resolvePlayback(
                            host.watchedVideo,
                            prefs,
                            preferWebClient = preferWebClient,
                            preferIosClient = preferIosClient,
                            preferredVideoHeight = prefs.maxHeight.takeIf { preferWebClient || preferIosClient },
                        )
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        lastFailure = failure
                        currentError = if (PlaybackRecoveryPolicy.shouldRetryResolution(
                                host.autoRecover,
                                host.recoveryAttempts,
                                failure,
                            )
                        ) initialError else null
                        continue
                    }

                    host.updateWatchedVideo(stream.video)
                    resumePositionMs = activeController.currentPosition.coerceAtLeast(resumePositionMs)
                    val pending = CompletableDeferred<PlaybackException?>()
                    host.updateRecoveryCompletion(pending)
                    PlaybackSpeedPolicy.apply(activeController, host.playbackSpeed)
                    applyPlaybackStreamPreferences(activeController, prefs)
                    val externalAudio = externalAudioConfiguration(activeController.currentMediaItem)
                    activeController.setMediaItem(
                        remoteMediaItem(stream, externalAudio, host.playbackRequestId),
                        resumePositionMs,
                    )
                    activeController.prepare()
                    if (wasPlaying) activeController.play() else activeController.pause()
                    currentError = pending.await()
                    host.updateRecoveryCompletion(null)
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
                host.updateRecoveryCompletion(null)
                host.updateRecoveryInProgress(false)
                host.updateLoading(false)
                if (!recovered) {
                    host.updateMessage(PlaybackFailureMessages.text(context, lastFailure ?: currentError))
                }
            }
        }
        host.updateRecoveryJob(job)
    }
}
