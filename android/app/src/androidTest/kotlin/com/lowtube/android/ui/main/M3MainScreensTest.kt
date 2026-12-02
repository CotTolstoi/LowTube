package com.lowtube.android.ui.main

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.lowtube.android.R
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.LocalSearchHistoryRepository
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.ui.theme.LowTubeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private class StubSearchRepo : InnerTubeSearchRepository(context = null) {
    val searchCalls = mutableListOf<List<String?>>()
    var homeCalls = 0

    override suspend fun recommendations(
        language: String,
        topic: String,
        discoveryLanguage: String,
        continuation: String?,
    ): SearchPage {
        homeCalls++
        return SearchPage(
            items = listOf(
                VideoItem(
                    id = "home0000001",
                    title = "Home Video",
                    channel = "Home Channel",
                    channelId = "UC0000000000000000000001",
                    url = "https://www.youtube.com/watch?v=home0000001",
                ),
            ),
            continuation = null,
        )
    }

    override suspend fun search(
        input: String,
        continuation: String?,
        language: String,
        searchFilter: String,
        uploadDate: String,
        duration: String,
        sortBy: String,
    ): SearchPage {
        searchCalls += listOf(input, searchFilter, uploadDate, duration, sortBy)
        return SearchPage(
            items = listOf(
                VideoItem(
                    id = "srch0000001",
                    title = "Search Result",
                    channel = "Search Channel",
                    channelId = "UC0000000000000000000002",
                    url = "https://www.youtube.com/watch?v=srch0000001",
                ),
            ),
            continuation = null,
        )
    }
}

class M3MainScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun searchClearFiltersAndHomePullRefresh() {
        val ctx = compose.activity
        val dbName = "m3-main-${System.nanoTime()}.db"
        val library = LocalLibraryRepository(ctx, dbName)
        val historyRepo = LocalSearchHistoryRepository(ctx, "m3_hist_${System.nanoTime()}")
        val repo = StubSearchRepo()
        val vm = SearchViewModel(repo)
        var tab by mutableStateOf("search")

        try {
            compose.setContent {
                LowTubeTheme {
                    LowTubeSearchScreen(
                        googleAccountName = "",
                        googleAccountEmail = "",
                        googleAccountMessage = "",
                        googleSignInBusy = false,
                        youtubeSyncBusy = false,
                        youtubeSyncMessage = "",
                        onGoogleSignIn = {},
                        onGoogleSignOut = {},
                        onSyncYouTubeSubscriptions = {},
                        onOpenSettings = {},
                        onOpenLibrary = {},
                        selectedTab = tab,
                        onSelectedTabChanged = { tab = it },
                        onOpenQueue = {},
                        onOpenDownloads = {},
                        onPlay = {},
                        onPlayShorts = { _, _, _, _, _, _, _ -> },
                        onAddToQueue = {},
                        onResolveDownloadOptions = { _, _, done -> done(Result.success(emptyList())) },
                        onDownload = { _, _ -> },
                        onSaveVideo = {},
                        onSaveToPlaylist = { _, _ -> },
                        localPlaylists = emptyList(),
                        onToggleFollow = { false },
                        isFollowing = { false },
                        discoveryTopic = "science and technology",
                        discoveryLanguage = "any",
                        libraryRepository = library,
                        libraryRevision = 0,
                        onAddChannel = {},
                        onBrowseChannel = {},
                        viewModel = vm,
                        searchHistoryRepository = historyRepo,
                    )
                }
            }

            // Single OutlinedTextField (hasSetTextAction)
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(1)
            compose.onNode(hasSetTextAction()).performTextInput("compose")
            compose.onNodeWithContentDescription(ctx.getString(R.string.clear_search)).assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription(ctx.getString(R.string.voice_search)).assertIsDisplayed()

            // Search and toggle refinement filter
            compose.onNode(hasSetTextAction()).performTextInput("compose")
            compose.onNodeWithContentDescription(ctx.getString(R.string.search_action)).performClick()
            compose.waitUntil(5_000) { repo.searchCalls.isNotEmpty() }

            compose.onNodeWithText(ctx.getString(R.string.search_filters)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.search_upload_today)).performClick()
            compose.waitUntil(5_000) { repo.searchCalls.size >= 2 }
            assertEquals("today", repo.searchCalls.last()[2])

            // Home pull-to-refresh
            compose.runOnUiThread { tab = "home" }
            compose.waitUntil(5_000) { repo.homeCalls >= 1 }
            val callsBefore = repo.homeCalls
            compose.onNodeWithTag(HOME_PULL_TO_REFRESH_TEST_TAG).performTouchInput { swipeDown() }
            compose.waitUntil(5_000) { repo.homeCalls > callsBefore }
        } finally {
            library.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun subsUsesVideoCardPlayNextAndShorts() {
        val ctx = compose.activity
        val dbName = "m3-subs-${System.nanoTime()}.db"
        val library = LocalLibraryRepository(ctx, dbName)
        val channelId = "UC0000000000000000000099"
        val shortItem = VideoItem(
            id = "shrt0000001",
            title = "Short Clip",
            channel = "Subs Creator",
            channelId = channelId,
            kind = "shorts",
            url = "https://www.youtube.com/shorts/shrt0000001",
        )
        var playedNext: VideoItem? = null
        var playedShort: VideoItem? = null
        var browsedChannel: String? = null

        try {
            library.follow(channelId, "Subs Creator", "https://www.youtube.com/channel/$channelId")
            library.replaceChannelFeed(channelId, listOf(shortItem), 1L)

            compose.setContent {
                LowTubeTheme {
                    SubscriptionsTab(
                        repository = library,
                        accountEmail = "",
                        refreshRevision = 0,
                        youtubeSyncBusy = false,
                        youtubeSyncMessage = "",
                        onSyncYouTubeSubscriptions = {},
                        onOpenProfile = {},
                        onOpenSearch = {},
                        onAddChannel = {},
                        onBrowseChannel = { browsedChannel = it },
                        onPlay = {},
                        onPlayShorts = { v, _, _, _, _, _, _ -> playedShort = v },
                        onPlayNext = { playedNext = it },
                    )
                }
            }

            compose.onNodeWithText("Short Clip").assertIsDisplayed()
            compose.onNodeWithContentDescription(ctx.getString(R.string.more_actions)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.play_next)).performClick()
            assertEquals("shrt0000001", playedNext?.id)

            compose.onNodeWithText("Short Clip").performClick()
            assertEquals("shrt0000001", playedShort?.id)

            compose.onNodeWithText("Subs Creator").performClick()
            assertEquals("https://www.youtube.com/channel/$channelId", browsedChannel)
        } finally {
            library.close()
            ctx.deleteDatabase(dbName)
        }
    }
}
