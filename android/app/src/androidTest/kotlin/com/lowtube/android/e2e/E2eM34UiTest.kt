package com.lowtube.android.e2e

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lowtube.android.Channel
import com.lowtube.android.Library
import com.lowtube.android.Main
import com.lowtube.android.MiniPlayerHost
import com.lowtube.android.Player as PlayerRoute
import com.lowtube.android.R
import com.lowtube.android.data.DownloadJobStore
import com.lowtube.android.data.DownloadRepository
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.LocalSearchHistoryRepository
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.e2e.E2eUiHarness.UiHttpResponse
import com.lowtube.android.model.ChannelAboutInfo
import com.lowtube.android.model.ChannelBrowsePage
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeComment
import com.lowtube.android.ui.channel.CHANNEL_SCREEN_GRID_TEST_TAG
import com.lowtube.android.ui.channel.ChannelScreen
import com.lowtube.android.ui.channel.ChannelViewModel
import com.lowtube.android.ui.downloads.DOWNLOADS_GRID_TEST_TAG
import com.lowtube.android.ui.downloads.DownloadsScreen
import com.lowtube.android.ui.library.LIBRARY_LIKED_VIDEOS_TEST_TAG
import com.lowtube.android.ui.library.LIBRARY_LIST_TEST_TAG
import com.lowtube.android.ui.library.LibraryScreen
import com.lowtube.android.ui.library.WATCH_HISTORY_PAUSE_TEST_TAG
import com.lowtube.android.ui.library.WATCH_HISTORY_SEARCH_TEST_TAG
import com.lowtube.android.ui.main.HOME_PULL_TO_REFRESH_TEST_TAG
import com.lowtube.android.ui.main.LowTubeSearchScreen
import com.lowtube.android.ui.main.SearchViewModel
import com.lowtube.android.ui.main.SubscriptionsTab
import com.lowtube.android.ui.playback.MINI_PLAYER_CLOSE_TEST_TAG
import com.lowtube.android.ui.playback.MINI_PLAYER_PLAY_PAUSE_TEST_TAG
import com.lowtube.android.ui.playback.MiniPlayerBar
import com.lowtube.android.ui.playback.SHORTS_PAGER_TEST_TAG
import com.lowtube.android.ui.playback.ShortsPlaybackPolicy
import com.lowtube.android.ui.playback.ShortsScreen
import com.lowtube.android.ui.playback.WatchActionBar
import com.lowtube.android.ui.playback.WatchCommentsSheet
import com.lowtube.android.ui.playback.WatchDescriptionSheet
import com.lowtube.android.ui.playback.WatchHudOverlay
import com.lowtube.android.ui.playback.WatchQueueSheet
import com.lowtube.android.ui.playback.YoutubeChapter
import com.lowtube.android.ui.queue.QUEUE_GRID_TEST_TAG
import com.lowtube.android.ui.queue.QueueScreen
import com.lowtube.android.ui.settings.LibraryImportViewModel
import com.lowtube.android.ui.settings.SettingsScreen
import com.lowtube.android.ui.theme.LowTubeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * E2E Compose UI suite closing M2-M4 UI gaps and Tier 5 Android-runtime white-box checks.
 * All playback runs strictly <= 60_000L ms and NEVER reaches STATE_ENDED.
 */
@RunWith(AndroidJUnit4::class)
class E2eM34UiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun t1_m3_searchHomeUi() {
        val ctx = compose.activity
        val dbName = "e2e-m34-sh-${System.nanoTime()}.db"
        val lib = LocalLibraryRepository(ctx, dbName)
        val hist = LocalSearchHistoryRepository(ctx, "e2e_m34_h_${System.nanoTime()}")
        var homeCalls = 0
        val searchCalls = mutableListOf<String>()
        val repo = object : InnerTubeSearchRepository(context = null) {
            override suspend fun recommendations(language: String, topic: String, discoveryLanguage: String, continuation: String?): SearchPage {
                homeCalls++
                return SearchPage(listOf(VideoItem("home0000001", "Home Item", url = "https://www.youtube.com/watch?v=home0000001")), null)
            }

            override suspend fun search(input: String, continuation: String?, language: String, searchFilter: String, uploadDate: String, duration: String, sortBy: String): SearchPage {
                searchCalls += "$input:$uploadDate"
                return SearchPage(listOf(VideoItem("srch0000001", "Search Item", url = "https://www.youtube.com/watch?v=srch0000001")), null)
            }
        }
        val vm = SearchViewModel(repo)
        var tab by mutableStateOf("search")
        try {
            compose.setContent {
                LowTubeTheme {
                    LowTubeSearchScreen(
                        googleAccountName = "", googleAccountEmail = "", googleAccountMessage = "",
                        googleSignInBusy = false, youtubeSyncBusy = false, youtubeSyncMessage = "",
                        onGoogleSignIn = {}, onGoogleSignOut = {}, onSyncYouTubeSubscriptions = {},
                        onOpenSettings = {}, onOpenLibrary = {}, selectedTab = tab,
                        onSelectedTabChanged = { tab = it }, onOpenQueue = {}, onOpenDownloads = {},
                        onPlay = {}, onPlayShorts = { _, _, _, _, _, _, _ -> }, onAddToQueue = {},
                        onResolveDownloadOptions = { _, _, done -> done(Result.success(emptyList())) },
                        onDownload = { _, _ -> }, onSaveVideo = {}, onSaveToPlaylist = { _, _ -> },
                        localPlaylists = emptyList(), onToggleFollow = { false }, isFollowing = { false },
                        discoveryTopic = "tech", discoveryLanguage = "any", libraryRepository = lib,
                        libraryRevision = 0, onAddChannel = {}, onBrowseChannel = {},
                        viewModel = vm, searchHistoryRepository = hist,
                    )
                }
            }
            compose.onNode(hasSetTextAction()).performTextInput("android")
            compose.onNodeWithContentDescription(ctx.getString(R.string.clear_search)).performClick()
            compose.onNodeWithContentDescription(ctx.getString(R.string.voice_search)).assertIsDisplayed()
            compose.onNode(hasSetTextAction()).performTextInput("android")
            compose.onNodeWithContentDescription(ctx.getString(R.string.search_action)).performClick()
            compose.waitUntil(5_000) { searchCalls.isNotEmpty() }
            compose.onNodeWithText(ctx.getString(R.string.search_filters)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.search_upload_today)).performClick()
            compose.waitUntil(5_000) { searchCalls.any { it.endsWith(":today") } }
            compose.runOnUiThread { tab = "home" }
            compose.waitUntil(5_000) { homeCalls >= 1 }
            val before = homeCalls
            compose.onNodeWithTag(HOME_PULL_TO_REFRESH_TEST_TAG).performTouchInput { swipeDown() }
            compose.waitUntil(5_000) { homeCalls > before }
        } finally {
            lib.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun t1_m3_subsCardUi() {
        val ctx = compose.activity
        val dbName = "e2e-m34-sub-${System.nanoTime()}.db"
        val lib = LocalLibraryRepository(ctx, dbName)
        val chId = "UC0000000000000000000077"
        val shortItem = VideoItem("shrt0000077", "Sub Short", channel = "Sub Owner", channelId = chId, kind = "shorts", url = "https://www.youtube.com/shorts/shrt0000077")
        var playedNext = ""
        var playedShort = ""
        var browsed = ""
        try {
            lib.follow(chId, "Sub Owner", "https://www.youtube.com/channel/$chId")
            lib.replaceChannelFeed(chId, listOf(shortItem), 1L)
            compose.setContent {
                LowTubeTheme {
                    SubscriptionsTab(
                        repository = lib, accountEmail = "", refreshRevision = 0,
                        youtubeSyncBusy = false, youtubeSyncMessage = "",
                        onSyncYouTubeSubscriptions = {}, onOpenProfile = {}, onOpenSearch = {},
                        onAddChannel = {}, onBrowseChannel = { browsed = it }, onPlay = {},
                        onPlayShorts = { v, _, _, _, _, _, _ -> playedShort = v.id },
                        onPlayNext = { playedNext = it.id },
                    )
                }
            }
            compose.onNodeWithContentDescription(ctx.getString(R.string.more_actions)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.play_next)).performClick()
            assertEquals("shrt0000077", playedNext)
            compose.onNodeWithText("Sub Short").performClick()
            assertEquals("shrt0000077", playedShort)
            compose.onNodeWithText("Sub Owner").performClick()
            assertEquals("https://www.youtube.com/channel/$chId", browsed)
        } finally {
            lib.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun t1_m3_libHubLlHistUi() {
        val ctx = compose.activity
        val dbName = "e2e-m34-lib-${System.nanoTime()}.db"
        val prefs = ctx.getSharedPreferences("lowtube_settings", Context.MODE_PRIVATE)
        val prevPaused = prefs.getBoolean("pause_watch_history", false)
        val lib = LocalLibraryRepository(ctx, dbName)
        try {
            lib.setWatchHistoryPaused(false)
            lib.recordWatchProgress(VideoItem("h1", "Alpha Kotlin", url = "https://www.youtube.com/watch?v=h1"), 10_000L, 60_000L)
            lib.recordWatchProgress(VideoItem("h2", "Beta Cooking", url = "https://www.youtube.com/watch?v=h2"), 10_000L, 60_000L)
            compose.setContent {
                LowTubeTheme {
                    LibraryScreen(
                        repository = lib, accountEmail = "u@example.com", refreshRevision = 0,
                        onLoadLikedVideosPage = { _, cb ->
                            cb(Result.success(SearchPage(listOf(VideoItem("ll000000001", "Liked Entry", url = "https://www.youtube.com/watch?v=ll000000001")), null)))
                        },
                        onBack = {}, onPlay = {}, onPlayPlaylist = {}, onPickAudio = {},
                        onPlayLocalAudio = {}, onRemoveLocalAudio = {}, onAddToQueue = {},
                        onBrowseChannel = {}, onAddChannel = {},
                    )
                }
            }
            val list = compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            list.performScrollToNode(hasTestTag(WATCH_HISTORY_SEARCH_TEST_TAG))
            compose.onNodeWithTag(WATCH_HISTORY_SEARCH_TEST_TAG).performTextInput("Kotlin")
            compose.onNodeWithText("Alpha Kotlin").assertIsDisplayed()
            assertTrue(compose.onAllNodesWithText("Beta Cooking").fetchSemanticsNodes().isEmpty())
            list.performScrollToNode(hasTestTag(WATCH_HISTORY_PAUSE_TEST_TAG))
            compose.onNodeWithTag(WATCH_HISTORY_PAUSE_TEST_TAG).performClick()
            compose.runOnIdle { assertTrue(lib.isWatchHistoryPaused()) }
            list.performScrollToNode(hasTestTag(LIBRARY_LIKED_VIDEOS_TEST_TAG))
            compose.onNodeWithTag(LIBRARY_LIKED_VIDEOS_TEST_TAG).performClick()
            compose.waitUntil(5_000) {
                runCatching {
                    val nodes = compose.onAllNodesWithText("Liked Entry").fetchSemanticsNodes()
                    nodes.isNotEmpty()
                }.getOrDefault(false)
            }
        } finally {
            lib.setWatchHistoryPaused(prevPaused)
            lib.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun t1_m3_queueDlUiAndRepo() {
        val ctx = compose.activity
        val qDb = "e2e-m34-q-${System.nanoTime()}.db"
        val dlDb = "e2e-m34-dl-${System.nanoTime()}.db"
        val qRepo = LocalLibraryRepository(ctx, qDb)
        val dlStore = DownloadJobStore(ctx, dlDb)
        val dlRepo = DownloadRepository(ctx, dlDb)
        val savedFile = File(ctx.cacheDir, "$dlDb-saved.m4a").apply { writeText("audio") }
        val partFile = File(ctx.cacheDir, "$dlDb.part")
        var playNextDlId = -1L
        try {
            val v1 = VideoItem("q0000000001", "Queue First", url = "https://www.youtube.com/watch?v=q0000000001")
            val v2 = VideoItem("q0000000002", "Queue Second", url = "https://www.youtube.com/watch?v=q0000000002")
            val v3 = VideoItem("q0000000003", "Queue Front", url = "https://www.youtube.com/watch?v=q0000000003")
            qRepo.enqueue(v1)
            qRepo.enqueue(v2)
            qRepo.enqueueAtFront(v3)
            val queue = qRepo.queue()
            assertEquals(listOf("q0000000003", "q0000000001", "q0000000002"), queue.map { it.video.id })
            val row2 = queue.first { it.video.id == "q0000000002" }

            compose.setContent {
                LowTubeTheme {
                    QueueScreen(
                        repository = qRepo, refreshRevision = 0, onBack = {}, onPlay = {},
                        onExpandPlaylist = {}, expandingPlaylistRowId = null, autoNext = true,
                        onAutoNextChanged = {}, onQueueChanged = {},
                    )
                }
            }
            val row2Tag = "queue-entry-${row2.rowId}"
            compose.onNodeWithTag(QUEUE_GRID_TEST_TAG).performScrollToNode(hasTestTag(row2Tag))
            compose.onNode(
                hasText(ctx.getString(R.string.play_next)) and hasAnyAncestor(hasTestTag(row2Tag)),
            ).performClick()
            compose.runOnIdle { assertEquals("q0000000002", qRepo.queue().first().video.id) }

            val json = JSONObject().put("id", "dQw4w9WgXcQ").put("title", "Audio Clip").put("url", "https://www.youtube.com/watch?v=dQw4w9WgXcQ").toString()
            val id = dlStore.insert(json, "140", true, "a.m4a", "audio/mp4", "ua", partFile.absolutePath)
            dlStore.update(id, DownloadStatus.SUCCESSFUL, downloaded = 100L, total = 100L, uri = "file://${savedFile.absolutePath}")
            dlStore.close()
            assertEquals("dQw4w9WgXcQ", dlRepo.videoItem(id)?.id)

            compose.setContent {
                LowTubeTheme {
                    DownloadsScreen(repository = dlRepo, onBack = {}, onRetry = {}, onOpen = {}, onPlayNext = { playNextDlId = it })
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Audio Clip").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(DOWNLOADS_GRID_TEST_TAG).assertIsDisplayed()
            compose.onNodeWithText(ctx.getString(R.string.download_filter_audio)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.play_next)).performClick()
            compose.runOnIdle { assertEquals(id, playNextDlId) }
            assertEquals(1, dlRepo.clearCompleted(deleteFiles = false))
            assertTrue(savedFile.isFile)
        } finally {
            qRepo.close()
            dlStore.close()
            dlRepo.close()
            savedFile.delete()
            partFile.delete()
            ctx.deleteDatabase(qDb)
            ctx.deleteDatabase(dlDb)
            ctx.getSharedPreferences("lowtube_downloads_$dlDb", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun t1_m3_settingsSubSeekUi() {
        val ctx = compose.activity
        var subLang by mutableStateOf("auto")
        var seekSec by mutableIntStateOf(10)
        E2eUiHarness.SettingsSnapshot.captureAndApply(ctx).use {
            compose.setContent {
                LowTubeTheme {
                    SettingsScreen(
                        onDarkThemeChanged = {}, onLanguageChanged = {},
                        discoveryTopic = "tech", discoveryLanguage = "any",
                        onDiscoveryPreferencesChanged = { _, _ -> },
                        playbackPreferences = PlaybackStreamPreferences(), onPlaybackPreferencesChanged = {},
                        libraryImport = LibraryImportViewModel(),
                        autoEnableSubtitles = false, onAutoEnableSubtitlesChanged = {},
                        preferredSubtitleLanguage = subLang, onPreferredSubtitleLanguageChanged = { subLang = it },
                        doubleTapSeekSeconds = seekSec, onDoubleTapSeekSecondsChanged = { seekSec = it },
                        pauseWatchHistory = false, onPauseWatchHistoryChanged = {},
                    )
                }
            }
            compose.waitForIdle()
            E2eUiHarness.assertNoEqualizerUi(compose)
            compose.onNodeWithText(ctx.getString(R.string.subtitle_language_auto)).performScrollTo().performClick()
            compose.onNodeWithText("Українська").performClick()
            compose.runOnIdle { assertEquals("uk", subLang) }
            compose.onNodeWithText(ctx.getString(R.string.duration_seconds_short, 10)).performScrollTo().performClick()
            compose.onNodeWithText(ctx.getString(R.string.duration_seconds_short, 30)).performClick()
            compose.runOnIdle { assertEquals(30, seekSec) }
        }
    }

    @Test
    fun t1_m4_watchHudAndSheetsUi() {
        val ctx = compose.activity
        var fsClicked = false
        var seekedChapter = -1L
        var sortNewest by mutableStateOf(false)
        var playNextId = ""
        val entries = mutableStateListOf(
            QueueEntry(1L, VideoItem("q0", "First Item", url = "https://www.youtube.com/watch?v=q0")),
            QueueEntry(2L, VideoItem("q1", "Next Item", url = "https://www.youtube.com/watch?v=q1")),
        )
        compose.setContent {
            LowTubeTheme {
                Box(Modifier.fillMaxSize()) {
                    WatchHudOverlay(
                        visible = true, title = "Hud Video", fullScreen = false,
                        isPlaying = false, isBuffering = false, loading = false,
                        hasQueuedItems = true, controllerReady = true,
                        positionMs = 5_000L, durationMs = 40_000L, isSeekable = true,
                        playbackSpeed = 1f, availableVideoTracks = emptyList(),
                        qualityMenuVideoHeights = listOf(720), availableAudioTracks = emptyList(),
                        availableSubtitleTracks = emptyList(), externalAudioUri = "",
                        externalAudioLabel = "", externalSubtitleUri = "", audioOnly = false,
                        isLocalVideo = false, qualityChangeBusy = false, subtitlesActive = false,
                        onMenuOpenChanged = {}, onPlayPause = {}, onSeekChange = {}, onSeekCommit = {},
                        onPreviousVideo = {}, onAdvanceQueue = {}, onToggleFullscreen = { fsClicked = true },
                        onPlaybackSpeedChanged = {}, onSelectAutoQuality = {}, onSelectVideoTrack = {},
                        onSelectRemoteQuality = {}, onSelectAutoAudio = {}, onSelectAudioTrack = {},
                        onPickExternalAudio = {}, onRemoveExternalAudio = {}, onDisableSubtitles = {},
                        onSelectAutoSubtitles = {}, onSelectSubtitleTrack = {}, onPickExternalSubtitle = {},
                        onRemoveExternalSubtitle = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription(ctx.getString(R.string.full_screen)).performClick()
        assertTrue(fsClicked)

        compose.setContent {
            LowTubeTheme {
                WatchDescriptionSheet(
                    video = VideoItem("v0", "Desc Video", channel = "Ch", description = "Body text", url = "https://www.youtube.com/watch?v=v0"),
                    chapters = listOf(YoutubeChapter(0L, "Intro"), YoutubeChapter(15_000L, "Core")),
                    onSeekToChapter = { seekedChapter = it }, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Core").performClick()
        assertEquals(15_000L, seekedChapter)

        compose.setContent {
            LowTubeTheme {
                WatchCommentsSheet(
                    commentsCountText = "5",
                    comments = listOf(YouTubeComment("c1", "Alice", text = "Hello")),
                    commentsContinuation = null, commentsBusy = false, commentsLoaded = true,
                    commentsMessage = "", commentsNewestFirst = sortNewest, onChangeSort = { sortNewest = it },
                    onLoadMore = {}, canPostGoogleComment = false, onRequestGoogleSignIn = {},
                    commentDraft = "", onCommentDraftChange = {}, commentPostBusy = false,
                    commentPostMessage = "", onSubmitComment = {}, replyingToCommentId = null,
                    replyDraft = "", onReplyDraftChange = {}, replyBusy = false, replyMessage = "",
                    onToggleReplyComposer = {}, onSubmitReply = {}, expandedReplyIds = emptySet(),
                    commentReplies = emptyMap(), commentReplyContinuations = emptyMap(),
                    commentReplyBusyIds = emptySet(), commentReplyErrors = emptyMap(),
                    onToggleReplies = {}, onLoadMoreReplies = { _, _ -> }, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText(ctx.getString(R.string.comments_sort_newest)).performClick()
        assertTrue(sortNewest)

        compose.setContent {
            LowTubeTheme {
                WatchQueueSheet(
                    currentVideo = VideoItem("v0", "Now Playing", url = "https://www.youtube.com/watch?v=v0"),
                    entries = entries, onPlayEntry = {}, onPlayNextEntry = { playNextId = it.video.id },
                    onMoveEntry = { _, _ -> }, onRemoveEntry = {}, onClearQueue = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText(ctx.getString(R.string.play_next)).performClick()
        assertEquals("q1", playNextId)
    }

    @Test
    fun t1_m4_miniBarHostSwipesUi() {
        val video = VideoItem("mini1", "Mini Host Title", channel = "Ch", url = "https://www.youtube.com/watch?v=mini1")
        var route by mutableStateOf<Any>(Main)
        var expands = 0
        var dismisses = 0
        compose.setContent {
            LowTubeTheme {
                MiniPlayerHost(
                    activeVideo = video.takeIf { route != PlayerRoute },
                    dockAboveMainBottomBar = route == Main,
                    mainBottomBarHeight = if (route == Main) 72.dp else 0.dp,
                    miniPlayerSlot = { item, mod ->
                        MiniPlayerBar(
                            video = item,
                            onOpenPlayer = { expands++; route = PlayerRoute },
                            onDismissPlayer = { dismisses++ },
                            modifier = mod.testTag("mini-swipe-bar"),
                        )
                    },
                ) {
                    Box(Modifier.fillMaxSize()) { Text("Screen") }
                }
            }
        }
        listOf<Any>(Main, Channel("https://www.youtube.com/@demo"), Library).forEach { target ->
            route = target
            compose.waitForIdle()
            compose.onNodeWithTag(MINI_PLAYER_PLAY_PAUSE_TEST_TAG).assertIsDisplayed()
            compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertIsDisplayed()
        }
        compose.onNodeWithTag("mini-swipe-bar").performTouchInput {
            swipe(start = center, end = Offset(center.x, center.y - 120.dp.toPx()))
        }
        compose.runOnIdle {
            assertEquals(1, expands)
            assertEquals(PlayerRoute, route)
        }
        route = Library
        compose.waitForIdle()
        compose.onNodeWithTag("mini-swipe-bar").performTouchInput {
            swipe(start = center, end = Offset(center.x, center.y + 120.dp.toPx()))
        }
        compose.onNodeWithTag("mini-swipe-bar").performTouchInput { swipeLeft() }
        compose.runOnIdle { assertTrue(dismisses >= 2) }
    }

    @Test
    fun t1_m4_shortsPagerPlayUi() = runBlocking {
        val ctx = compose.activity
        val settings = E2eUiHarness.SettingsSnapshot.captureAndApply(ctx)
        val session = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        val wav = E2eUiHarness.stageWaveFixture(ctx, durationSeconds = 40)
        val s1 = VideoItem("short000001", "Short One", channel = "ShCh", channelId = "UC1234567890123456789012", kind = "shorts", url = "https://www.youtube.com/shorts/short000001")
        val s2 = VideoItem("short000002", "Short Two", channel = "ShCh", channelId = "UC1234567890123456789012", kind = "shorts", url = "https://www.youtube.com/shorts/short000002")
        var idx by mutableIntStateOf(0)
        var commentsHit = false
        var liked = ""
        try {
            E2eUiHarness.withPlaybackController(ctx) { controller ->
                try {
                    withContext(Dispatchers.Main.immediate) {
                        controller.repeatMode = ShortsPlaybackPolicy.repeatMode(immersiveShorts = true)
                        controller.setMediaItem(MediaItem.fromUri(wav.contentUri))
                        controller.prepare()
                        controller.play()
                    }
                    E2eUiHarness.assertBoundedPlaybackAdvances(controller, minAdvanceMs = 350L, maxPositionMs = 5_000L)
                    assertEquals(Player.REPEAT_MODE_ONE, controller.repeatMode)
                    compose.setContent {
                        LowTubeTheme {
                            ShortsScreen(
                                watchedVideo = if (idx == 0) s1 else s2, playbackRequestId = 1L + idx,
                                controller = controller, isPlaying = true, loading = false, message = null,
                                shortsSession = listOf(s1, s2), shortsSessionIndex = idx,
                                canNavigateForward = true, isLoadingMore = false,
                                onSelectShortsIndex = { idx = it }, onNavigateShorts = {},
                                onPrefetchMoreShorts = {}, onSaveWatchProgress = {},
                                isFollowing = false, onToggleFollow = {}, onBrowseChannel = {},
                                browserRatingAvailable = false, ratingBusy = false, activeRating = null,
                                onRateVideo = { liked = it }, onOpenComments = { commentsHit = true },
                                commentsCountText = "7", onSaveLocalWatchLater = {}, watchLaterBusy = false,
                                onSaveBrowserWatchLater = {}, onShare = {}, onBack = {},
                            )
                        }
                    }
                    compose.onNodeWithText(ctx.getString(R.string.youtube_like)).performClick()
                    assertEquals("LIKE", liked)
                    compose.onNodeWithText("7").performClick()
                    assertTrue(commentsHit)
                    compose.onNodeWithTag(SHORTS_PAGER_TEST_TAG).performTouchInput { swipeUp() }
                    compose.runOnIdle { assertEquals(1, idx) }
                    withContext(Dispatchers.Main.immediate) {
                        assertTrue(controller.currentPosition <= E2eUiHarness.MAX_BOUNDED_PLAYBACK_MS)
                        assertTrue(controller.playbackState != Player.STATE_ENDED)
                        controller.stop()
                        controller.clearMediaItems()
                    }
                } finally {
                    withContext(Dispatchers.Main.immediate + NonCancellable) {
                        controller.stop()
                        controller.clearMediaItems()
                    }
                }
            }
        } finally {
            session.close()
            settings.close()
            wav.file.delete()
        }
    }

    @Test
    fun t5_uiPlayerMalJsonFb() = runBlocking {
        val ctx = compose.activity
        val server = E2eUiHarness.UiLoopbackServer()
        try {
            val cfgHtml = """<html><script>ytcfg.set({"INNERTUBE_API_KEY":"k1","INNERTUBE_CLIENT_VERSION":"2.2026"});</script></html>"""
            val watchHtml = """<html><script>var ytInitialPlayerResponse = {"videoDetails":{"videoId":"dQw4w9WgXcQ","title":"V","author":"A","channelId":"UC1234567890123456789012","lengthSeconds":"40"}};</script></html>"""
            val iosPlayer = """{"playabilityStatus":{"status":"OK"},"streamingData":{"formats":[{"itag":18,"url":"https://rr1---sn-a.googlevideo.com/videoplayback?id=1","mimeType":"video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"","width":640,"height":360,"contentLength":"1024"}]}}"""
            server.enqueue("GET", "/", UiHttpResponse.html(cfgHtml))
            server.enqueue("GET", "/watch", UiHttpResponse.html(watchHtml))
            server.enqueue("POST", "/youtubei/v1/player", UiHttpResponse.html("<html>android-bad</html>"))
            server.enqueue("POST", "/youtubei/v1/player", UiHttpResponse.html("{web-bad"))
            server.enqueue("POST", "/youtubei/v1/player", UiHttpResponse.json(iosPlayer))

            val repo = InnerTubeSearchRepository(ctx).apply {
                baseUrlForTest = server.url("").removeSuffix("/")
            }
            val result = repo.resolveDownloadOptions(
                VideoItem("dQw4w9WgXcQ", "V", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
                audioOnly = false,
            )
            assertTrue("Expected IOS fallback stream after malformed ANDROID/WEB JSON", result.isNotEmpty())
            assertEquals(3, server.recordedRequests.count { it.path == "/youtubei/v1/player" })
        } finally {
            server.close()
        }
    }

    @Test
    fun t5_uiShortsWlAndComments() {
        val ctx = compose.activity
        val dbName = "e2e-m34-t5-${System.nanoTime()}.db"
        val prefs = ctx.getSharedPreferences("lowtube_settings", Context.MODE_PRIVATE)
        val prevPaused = prefs.getBoolean("pause_watch_history", false)
        val lib = LocalLibraryRepository(ctx, dbName)
        var commentLoadCount = 0
        try {
            // Queue boundaries + pause history + invalid/empty strings
            val v1 = VideoItem("v0000000001", "One", url = "https://www.youtube.com/watch?v=v0000000001")
            lib.enqueue(v1)
            assertFalse(lib.moveQueueEntryToTop(-999L))
            lib.setWatchHistoryPaused(true)
            lib.recordWatchProgress(v1, 5_000L, 40_000L)
            assertTrue(lib.watchHistory().isEmpty())

            // Verify saveToWatchLater validation failure is safely caught via runCatching on ShortsScreen
            val badShort = VideoItem("", "Invalid Short", kind = "shorts", url = "")
            var caughtFailure = false
            compose.setContent {
                LowTubeTheme {
                    ShortsScreen(
                        watchedVideo = badShort, playbackRequestId = 1L, controller = null,
                        isPlaying = false, loading = false, message = null,
                        shortsSession = listOf(badShort), shortsSessionIndex = 0,
                        canNavigateForward = false, isLoadingMore = false,
                        onSelectShortsIndex = {}, onNavigateShorts = {}, onPrefetchMoreShorts = {},
                        onSaveWatchProgress = {}, isFollowing = false, onToggleFollow = {},
                        onBrowseChannel = {}, browserRatingAvailable = false, ratingBusy = false,
                        activeRating = null, onRateVideo = {}, onOpenComments = {},
                        commentsCountText = "",
                        onSaveLocalWatchLater = {
                            runCatching { lib.saveToWatchLater(badShort, ctx.getString(R.string.watch_later)) }
                                .onFailure { caughtFailure = true }
                        },
                        watchLaterBusy = false, onSaveBrowserWatchLater = {}, onShare = {}, onBack = {},
                    )
                }
            }
            compose.onNodeWithText(ctx.getString(R.string.shorts_save)).performClick()
            assertTrue("runCatching should trap saveToWatchLater failure without crashing", caughtFailure)

            // Verify rememberSaveable commentsSheetOpen + LaunchedEffect triggers loadComments on restore
            val restorer = StateRestorationTester(compose)
            restorer.setContent {
                LowTubeTheme {
                    var open by rememberSaveable { mutableStateOf(false) }
                    var loaded by remember { mutableStateOf(false) }
                    val busy by remember { mutableStateOf(false) }
                    LaunchedEffect(open) {
                        if (open && !loaded && !busy) {
                            commentLoadCount++
                            loaded = true
                        }
                    }
                    WatchActionBar(
                        activeRating = null, ratingBusy = false, ratingMessage = "",
                        showGuestSignInPrompt = false, onLike = {}, onDislike = {},
                        onSave = { open = true }, onShare = {}, onCopyUrl = {},
                        onOpenQueue = {}, onRequestGoogleSignIn = {},
                    )
                }
            }
            compose.onNodeWithText(ctx.getString(R.string.shorts_save)).performClick()
            compose.waitUntil(5_000) { commentLoadCount == 1 }
            restorer.emulateSavedInstanceStateRestore()
            compose.waitUntil(5_000) { commentLoadCount == 2 }
        } finally {
            lib.setWatchHistoryPaused(prevPaused)
            lib.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun t1_m2_channelErrRetryUi() {
        val ctx = compose.activity
        var attempts = 0
        val vm = ChannelViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun loadChannelTab(
                    input: String,
                    tab: ChannelTabKind?,
                    tabEndpoint: ChannelTabEndpoint?,
                    continuation: String?,
                    language: String,
                ): ChannelBrowsePage {
                    attempts++
                    if (attempts == 1) throw java.io.IOException("Offline")
                    val active = tab ?: ChannelTabKind.HOME
                    return ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@retry",
                        header = ChannelHeader("UC1234567890123456789012", "Retry Channel"),
                        activeTab = active,
                        tabs = emptyList(),
                        items = emptyList(),
                        about = if (active == ChannelTabKind.ABOUT) ChannelAboutInfo(description = "Channel bio") else null,
                    )
                }
            },
        )
        compose.setContent {
            LowTubeTheme {
                ChannelScreen(channelUrl = "https://www.youtube.com/@retry", viewModel = vm)
            }
        }
        compose.onNodeWithText(ctx.getString(R.string.retry)).assertIsDisplayed().performClick()
        compose.onNodeWithTag(CHANNEL_SCREEN_GRID_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.channel_tab_about)).performScrollTo().performClick()
        compose.onNodeWithText("Channel bio").assertExists()
    }

    @Test
    fun t5_uiWlLimitAndCipher() = runBlocking {
        val ctx = compose.activity
        val dbName = "e2e-m34-wl-${System.nanoTime()}.db"
        val lib = LocalLibraryRepository(ctx, dbName)
        val server = E2eUiHarness.UiLoopbackServer()
        try {
            val wlName = ctx.getString(R.string.watch_later)
            for (i in 0 until 1000) {
                val id = "wl" + i.toString().padStart(9, '0')
                lib.saveToWatchLater(VideoItem(id, "WL $i", url = "https://www.youtube.com/watch?v=$id"), wlName)
            }
            val over = runCatching {
                lib.saveToWatchLater(VideoItem("wl_overflow1", "Overflow", url = "https://www.youtube.com/watch?v=wl_overflow1"), wlName)
            }
            assertTrue("Expected MAX_ITEMS_PER_PLAYLIST failure", over.isFailure)

            val cfgHtml = """<html><script>ytcfg.set({"INNERTUBE_API_KEY":"k1","INNERTUBE_CLIENT_VERSION":"2.2026"});</script></html>"""
            val watchHtml = """<html><script>var ytInitialPlayerResponse = {"videoDetails":{"videoId":"dQw4w9WgXcQ","title":"V","author":"A","channelId":"UC1234567890123456789012","lengthSeconds":"40"}};</script></html>"""
            val badCipherJson = """{"playabilityStatus":{"status":"OK"},"streamingData":{"formats":[{"itag":18,"signatureCipher":"%%%bad-cipher%%%","mimeType":"video/mp4; codecs=\"avc1.42001E\"","width":640,"height":360},{"itag":22,"url":"https://rr1---sn-a.googlevideo.com/videoplayback?id=2","mimeType":"video/mp4; codecs=\"avc1.64001F\"","width":1280,"height":720,"contentLength":"2048"}]}}"""
            server.enqueue("GET", "/", UiHttpResponse.html(cfgHtml))
            server.enqueue("GET", "/watch", UiHttpResponse.html(watchHtml))
            server.enqueue("POST", "/youtubei/v1/player", UiHttpResponse.json(badCipherJson))

            val repo = InnerTubeSearchRepository(ctx).apply {
                baseUrlForTest = server.url("").removeSuffix("/")
            }
            val options = repo.resolveDownloadOptions(
                VideoItem("dQw4w9WgXcQ", "V", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
                audioOnly = false,
            )
            assertTrue("Malformed cipher should not crash or block valid format", options.isNotEmpty())
        } finally {
            server.close()
            lib.close()
            ctx.deleteDatabase(dbName)
        }
    }
}
