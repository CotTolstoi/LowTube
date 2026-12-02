package com.lowtube.android.ui.playback

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lowtube.android.R
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeComment
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WatchSheetsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun actionBarGuestPromptAndSignedInState() {
        val ctx = compose.activity
        var activeRating by mutableStateOf<String?>(null)
        var msg by mutableStateOf("")
        var guestPrompt by mutableStateOf(false)
        var signInClicked = false
        var signedIn by mutableStateOf(false)

        compose.setContent {
            LowTubeTheme {
                WatchActionBar(
                    activeRating = activeRating,
                    ratingBusy = false,
                    ratingMessage = msg,
                    showGuestSignInPrompt = guestPrompt,
                    onLike = {
                        if (!signedIn) {
                            guestPrompt = true
                            msg = ctx.getString(R.string.youtube_rate_sign_in_required)
                        } else {
                            activeRating = if (activeRating == "LIKE") null else "LIKE"
                        }
                    },
                    onDislike = { activeRating = if (activeRating == "DISLIKE") null else "DISLIKE" },
                    onSave = {},
                    onShare = {},
                    onCopyUrl = {},
                    onOpenQueue = {},
                    onRequestGoogleSignIn = { signInClicked = true },
                )
            }
        }

        compose.onNodeWithText(ctx.getString(R.string.youtube_like)).performClick()
        compose.onNodeWithText(ctx.getString(R.string.youtube_rate_sign_in_required)).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.account_sign_in)).performClick()
        assertTrue(signInClicked)

        signedIn = true
        guestPrompt = false
        msg = ""
        compose.waitForIdle()
        compose.onNodeWithText(ctx.getString(R.string.youtube_like)).performClick()
        compose.onNodeWithText(ctx.getString(R.string.youtube_liked)).assertExists()
    }

    @Test
    fun channelRowShowsSubsAndBrowses() {
        val ctx = compose.activity
        var browsed = false
        var followed by mutableStateOf(false)
        compose.setContent {
            LowTubeTheme {
                WatchChannelRow(
                    channelName = "Demo Creator",
                    avatarUrl = "",
                    subscriberCountText = "420K subscribers",
                    canBrowseChannel = true,
                    isFollowing = followed,
                    onBrowseChannel = { browsed = true },
                    onToggleFollow = { followed = !followed },
                )
            }
        }
        compose.onNodeWithText("420K subscribers").assertExists()
        compose.onNodeWithText("Demo Creator").performClick()
        assertTrue(browsed)
        compose.onNodeWithText(ctx.getString(R.string.follow)).performClick()
        compose.onNodeWithText(ctx.getString(R.string.followed)).assertExists()
    }

    @Test
    fun descriptionSheetSeeksChapter() {
        var seekMs = -1L
        var dismissed = false
        val video = VideoItem(
            id = "desc0000001",
            title = "Sheet Fixture Video",
            channel = "Demo Creator",
            description = "Full selectable description body",
            url = "https://www.youtube.com/watch?v=desc0000001",
        )
        val chapters = listOf(
            YoutubeChapter(0L, "Intro"),
            YoutubeChapter(15_000L, "Deep Dive"),
        )
        compose.setContent {
            LowTubeTheme {
                WatchDescriptionSheet(
                    video = video,
                    chapters = chapters,
                    onSeekToChapter = { seekMs = it },
                    onDismiss = { dismissed = true },
                )
            }
        }
        compose.onNodeWithTag("watch_description_sheet").assertExists()
        compose.onNodeWithText("Full selectable description body").assertExists()
        compose.onNodeWithText("Deep Dive").performClick()
        assertEquals(15_000L, seekMs)
        assertTrue(dismissed)
    }

    @Test
    fun commentsSheetSwitchesSortAndShowsGuestPrompt() {
        val ctx = compose.activity
        var newest by mutableStateOf(false)
        compose.setContent {
            LowTubeTheme {
                WatchCommentsSheet(
                    commentsCountText = "12",
                    comments = listOf(YouTubeComment(id = "c1", author = "Alice", text = "Great video")),
                    commentsContinuation = null,
                    commentsBusy = false,
                    commentsLoaded = true,
                    commentsMessage = "",
                    commentsNewestFirst = newest,
                    onChangeSort = { newest = it },
                    onLoadMore = {},
                    canPostGoogleComment = false,
                    onRequestGoogleSignIn = {},
                    commentDraft = "",
                    onCommentDraftChange = {},
                    commentPostBusy = false,
                    commentPostMessage = "",
                    onSubmitComment = {},
                    replyingToCommentId = null,
                    replyDraft = "",
                    onReplyDraftChange = {},
                    replyBusy = false,
                    replyMessage = "",
                    onToggleReplyComposer = {},
                    onSubmitReply = {},
                    expandedReplyIds = emptySet(),
                    commentReplies = emptyMap(),
                    commentReplyContinuations = emptyMap(),
                    commentReplyBusyIds = emptySet(),
                    commentReplyErrors = emptyMap(),
                    onToggleReplies = {},
                    onLoadMoreReplies = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithTag("watch_comments_sheet").assertExists()
        compose.onNodeWithText(ctx.getString(R.string.youtube_comment_sign_in_prompt)).assertExists()
        compose.onNodeWithText("Great video").assertExists()
        compose.onNodeWithText(ctx.getString(R.string.comments_sort_newest)).performClick()
        assertTrue(newest)
    }

    @Test
    fun queueSheetReordersPlaysNextAndRemoves() {
        val ctx = compose.activity
        val current = VideoItem("v0", "Now Playing Title", channel = "Ch0", url = "https://www.youtube.com/watch?v=v0")
        val entries = mutableStateListOf(
            QueueEntry(1L, VideoItem("v1", "Queued One", channel = "Ch1", duration = "3:20", url = "https://www.youtube.com/watch?v=v1")),
            QueueEntry(2L, VideoItem("v2", "Queued Two", channel = "Ch2", duration = "4:10", url = "https://www.youtube.com/watch?v=v2")),
        )
        var playedId = ""
        var playNextId = ""

        compose.setContent {
            LowTubeTheme {
                WatchQueueSheet(
                    currentVideo = current,
                    entries = entries,
                    onPlayEntry = { playedId = it.video.id },
                    onPlayNextEntry = { playNextId = it.video.id },
                    onMoveEntry = { _, _ -> },
                    onRemoveEntry = { target -> entries.removeAll { it.rowId == target.rowId } },
                    onClearQueue = { entries.clear() },
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithTag("watch_queue_sheet").assertExists()
        compose.onNodeWithText("Now Playing Title").assertExists()
        compose.onNodeWithText(ctx.getString(R.string.play_next)).performClick()
        assertEquals("v2", playNextId)
        compose.onNodeWithText("Queued One").performClick()
        assertEquals("v1", playedId)
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(ctx.getString(R.string.remove)))[0].performClick()
        compose.waitForIdle()
        assertEquals(1, entries.size)
    }

    @Test
    fun hudControlsAndFullscreenToggleWork() {
        val ctx = compose.activity
        var fullScreen by mutableStateOf(false)
        var settingsSpeed by mutableStateOf(1f)
        compose.setContent {
            LowTubeTheme {
                WatchHudOverlay(
                    visible = true,
                    title = "HUD Video Title",
                    fullScreen = fullScreen,
                    isPlaying = false,
                    isBuffering = false,
                    loading = false,
                    hasQueuedItems = true,
                    controllerReady = true,
                    positionMs = 15_000L,
                    durationMs = 90_000L,
                    isSeekable = true,
                    playbackSpeed = settingsSpeed,
                    availableVideoTracks = emptyList(),
                    qualityMenuVideoHeights = listOf(720, 360),
                    availableAudioTracks = emptyList(),
                    availableSubtitleTracks = emptyList(),
                    externalAudioUri = "",
                    externalAudioLabel = "",
                    externalSubtitleUri = "",
                    audioOnly = false,
                    isLocalVideo = false,
                    qualityChangeBusy = false,
                    subtitlesActive = false,
                    onMenuOpenChanged = {},
                    onPlayPause = {},
                    onSeekChange = {},
                    onSeekCommit = {},
                    onPreviousVideo = {},
                    onAdvanceQueue = {},
                    onToggleFullscreen = { fullScreen = !fullScreen },
                    onPlaybackSpeedChanged = { settingsSpeed = it },
                    onSelectAutoQuality = {},
                    onSelectVideoTrack = {},
                    onSelectRemoteQuality = {},
                    onSelectAutoAudio = {},
                    onSelectAudioTrack = {},
                    onPickExternalAudio = {},
                    onRemoveExternalAudio = {},
                    onDisableSubtitles = {},
                    onSelectAutoSubtitles = {},
                    onSelectSubtitleTrack = {},
                    onPickExternalSubtitle = {},
                    onRemoveExternalSubtitle = {},
                )
            }
        }
        compose.onNodeWithContentDescription(ctx.getString(R.string.play)).assertExists()
        compose.onNodeWithContentDescription(ctx.getString(R.string.subtitles_toggle)).assertExists()
        compose.onNodeWithContentDescription(ctx.getString(R.string.playback_seek_bar)).assertExists()
        compose.onNodeWithText("0:15 / 1:30").assertExists()
        compose.onNodeWithTag(PLAYBACK_FULLSCREEN_ENTER_TAG).performClick()
        compose.waitForIdle()
        assertTrue(fullScreen)
        compose.onNodeWithTag(PLAYBACK_FULLSCREEN_EXIT_TAG).assertExists()
        compose.onNodeWithText("HUD Video Title").assertExists()
        compose.onNodeWithContentDescription(ctx.getString(R.string.playback_settings)).performClick()
        compose.onNodeWithText(ctx.getString(R.string.video_quality)).assertExists()
    }
}
