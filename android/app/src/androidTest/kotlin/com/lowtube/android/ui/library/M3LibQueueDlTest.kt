package com.lowtube.android.ui.library

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.lowtube.android.R
import com.lowtube.android.data.DownloadJobStore
import com.lowtube.android.data.DownloadRepository
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.ui.downloads.DOWNLOADS_GRID_TEST_TAG
import com.lowtube.android.ui.downloads.DownloadsScreen
import com.lowtube.android.ui.queue.QUEUE_GRID_TEST_TAG
import com.lowtube.android.ui.queue.QueueScreen
import com.lowtube.android.ui.theme.LowTubeTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class M3LibQueueDlTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun scrollLibraryDetailTo(matcher: SemanticsMatcher) {
        val detailNodes = compose.onAllNodesWithTag(LIBRARY_DETAIL_PANE_TEST_TAG).fetchSemanticsNodes()
        val containerTag = if (detailNodes.isNotEmpty()) LIBRARY_DETAIL_PANE_TEST_TAG else LIBRARY_LIST_TEST_TAG
        compose.onNodeWithTag(containerTag).performScrollToNode(matcher)
    }

    @Test
    fun repoFrontQueueAndPause() {
        val ctx = compose.activity
        val dbName = "m3-repo-${System.nanoTime()}.db"
        val prefs = ctx.getSharedPreferences("lowtube_settings", Context.MODE_PRIVATE)
        val prevPaused = prefs.getBoolean("pause_watch_history", false)
        val repo = LocalLibraryRepository(ctx, dbName)

        try {
            val v1 = VideoItem(id = "vid00000001", title = "First", url = "https://www.youtube.com/watch?v=vid00000001")
            val v2 = VideoItem(id = "vid00000002", title = "Second", url = "https://www.youtube.com/watch?v=vid00000002")
            val v3 = VideoItem(id = "vid00000003", title = "Front", url = "https://www.youtube.com/watch?v=vid00000003")

            repo.enqueue(v1)
            repo.enqueue(v2)
            repo.enqueueAtFront(v3)
            assertEquals(listOf("vid00000003", "vid00000001", "vid00000002"), repo.queue().map { it.video.id })

            val secondRowId = repo.queue().last().rowId
            assertTrue(repo.moveQueueEntryToTop(secondRowId))
            assertEquals(listOf("vid00000002", "vid00000003", "vid00000001"), repo.queue().map { it.video.id })

            repo.setWatchHistoryPaused(true)
            assertTrue(repo.isWatchHistoryPaused())
            repo.recordWatchProgress(v1, 20_000L, 60_000L)
            assertTrue(repo.watchHistory().isEmpty())

            repo.setWatchHistoryPaused(false)
            assertFalse(repo.isWatchHistoryPaused())
            repo.recordWatchProgress(v1, 20_000L, 60_000L)
            assertEquals(listOf("vid00000001"), repo.watchHistory().map { it.video.id })
        } finally {
            repo.setWatchHistoryPaused(prevPaused)
            repo.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun repoClearCompletedKeepsFile() {
        val ctx = compose.activity
        val dbName = "m3-dlrepo-${System.nanoTime()}.db"
        val partial = File(ctx.cacheDir, "$dbName.part")
        val savedMedia = File(ctx.cacheDir, "$dbName-saved.mp4").apply { writeText("media") }
        val store = DownloadJobStore(ctx, dbName)
        val repo = DownloadRepository(ctx, dbName)

        try {
            val videoJson = JSONObject()
                .put("id", "dQw4w9WgXcQ")
                .put("title", "Downloaded Clip")
                .put("channel", "Clip Channel")
                .put("url", "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
                .toString()
            val doneId = store.insert(videoJson, "18", false, "clip.mp4", "video/mp4", "ua", partial.absolutePath)
            store.update(doneId, DownloadStatus.SUCCESSFUL, downloaded = 100L, total = 100L, uri = "file://${savedMedia.absolutePath}")
            store.close()

            val rec = repo.records().single()
            assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", rec.thumbnailUrl)
            assertEquals("dQw4w9WgXcQ", repo.videoItem(doneId)?.id)

            assertEquals(1, repo.clearCompleted(deleteFiles = false))
            assertTrue(repo.records().isEmpty())
            assertTrue("Saved media file must remain on disk", savedMedia.isFile)
        } finally {
            store.close()
            repo.close()
            partial.delete()
            savedMedia.delete()
            ctx.deleteDatabase(dbName)
            ctx.getSharedPreferences("lowtube_downloads_$dbName", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun hubLikedVideosAndHistorySearch() {
        val ctx = compose.activity
        val dbName = "m3-lib-${System.nanoTime()}.db"
        val prefs = ctx.getSharedPreferences("lowtube_settings", Context.MODE_PRIVATE)
        val prevPaused = prefs.getBoolean("pause_watch_history", false)
        val repo = LocalLibraryRepository(ctx, dbName)
        var revision by mutableIntStateOf(0)

        try {
            repo.setWatchHistoryPaused(false)
            repo.recordWatchProgress(
                VideoItem(id = "his00000001", title = "Kotlin Coroutines", channel = "Tech", url = "https://www.youtube.com/watch?v=his00000001"),
                15_000L,
                60_000L,
            )
            repo.recordWatchProgress(
                VideoItem(id = "his00000002", title = "Baking Bread", channel = "Kitchen", url = "https://www.youtube.com/watch?v=his00000002"),
                15_000L,
                60_000L,
            )

            compose.setContent {
                LowTubeTheme {
                    LibraryScreen(
                        repository = repo,
                        accountEmail = "user@example.com",
                        refreshRevision = revision,
                        onLoadLikedVideosPage = { token, cb ->
                            if (token == null) {
                                cb(Result.success(SearchPage(listOf(VideoItem(id = "ll000000001", title = "Liked One", url = "https://www.youtube.com/watch?v=ll000000001")), "ll-next")))
                            } else {
                                cb(Result.success(SearchPage(listOf(VideoItem(id = "ll000000002", title = "Liked Two", url = "https://www.youtube.com/watch?v=ll000000002")), null)))
                            }
                        },
                        onBack = {},
                        onPlay = {},
                        onPlayPlaylist = {},
                        onPickAudio = {},
                        onPlayLocalAudio = {},
                        onRemoveLocalAudio = {},
                        onAddToQueue = {},
                        onBrowseChannel = {},
                        onAddChannel = {},
                    )
                }
            }

            // Watch history search
            val list = compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            list.performScrollToNode(hasTestTag(WATCH_HISTORY_SEARCH_TEST_TAG))
            compose.onNodeWithTag(WATCH_HISTORY_SEARCH_TEST_TAG).performTextInput("Coroutines")
            compose.onNodeWithText("Kotlin Coroutines").assertIsDisplayed()
            assertTrue(compose.onAllNodesWithText("Baking Bread").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithContentDescription(ctx.getString(R.string.clear_search)).performClick()
            compose.onNodeWithText("Baking Bread").assertIsDisplayed()

            // Toggle pause watch history
            list.performScrollToNode(hasTestTag(WATCH_HISTORY_PAUSE_TEST_TAG))
            compose.onNodeWithTag(WATCH_HISTORY_PAUSE_TEST_TAG).performClick()
            compose.runOnIdle { assertTrue(repo.isWatchHistoryPaused()) }

            // Switch to History section chip, then open Liked videos (LL) via Quick-Access and verify visibility + pagination
            list.performScrollToNode(hasTestTag(LIBRARY_LIKED_VIDEOS_TEST_TAG))
            compose.onNodeWithText(ctx.getString(R.string.library_tab_history)).performScrollTo().performClick()
            list.performScrollToNode(hasTestTag(LIBRARY_LIKED_VIDEOS_TEST_TAG))
            compose.onNodeWithTag(LIBRARY_LIKED_VIDEOS_TEST_TAG).performClick()
            compose.waitUntil(5_000) {
                runCatching {
                    scrollLibraryDetailTo(hasText("Liked One"))
                    true
                }.getOrDefault(false)
            }
            scrollLibraryDetailTo(hasText("Liked One"))
            compose.onNodeWithText("Liked One").assertIsDisplayed()
            assertEquals(0, compose.onAllNodesWithText(ctx.getString(R.string.manage_youtube_playlist)).fetchSemanticsNodes().size)
            scrollLibraryDetailTo(hasText(ctx.getString(R.string.load_more)))
            compose.onNodeWithText(ctx.getString(R.string.load_more)).performClick()
            compose.waitUntil(5_000) {
                runCatching {
                    scrollLibraryDetailTo(hasText("Liked Two"))
                    true
                }.getOrDefault(false)
            }
            scrollLibraryDetailTo(hasText("Liked Two"))
            compose.onNodeWithText("Liked Two").assertIsDisplayed()
        } finally {
            repo.setWatchHistoryPaused(prevPaused)
            repo.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun queuePlayNextAndDownloadsFilter() {
        val ctx = compose.activity
        val qDb = "m3-q-${System.nanoTime()}.db"
        val dlDb = "m3-dl-${System.nanoTime()}.db"
        val qRepo = LocalLibraryRepository(ctx, qDb)
        val dlStore = DownloadJobStore(ctx, dlDb)
        val dlRepo = DownloadRepository(ctx, dlDb)
        var queueChanges = 0
        var queuedFromDl = -1L

        try {
            qRepo.enqueue(VideoItem(id = "q0000000001", title = "Queue Alpha", duration = "3:20", url = "https://www.youtube.com/watch?v=q0000000001"))
            qRepo.enqueue(VideoItem(id = "q0000000002", title = "Queue Beta", duration = "4:10", url = "https://www.youtube.com/watch?v=q0000000002"))

            compose.setContent {
                LowTubeTheme {
                    QueueScreen(
                        repository = qRepo,
                        refreshRevision = 0,
                        onBack = {},
                        onPlay = {},
                        onExpandPlaylist = {},
                        expandingPlaylistRowId = null,
                        autoNext = true,
                        onAutoNextChanged = {},
                        onQueueChanged = { queueChanges++ },
                    )
                }
            }
            compose.onNodeWithTag(QUEUE_GRID_TEST_TAG).performScrollToNode(hasText("Queue Beta"))
            compose.onNodeWithText(ctx.getString(R.string.play_next)).performClick()
            compose.runOnIdle {
                assertEquals(listOf("q0000000002", "q0000000001"), qRepo.queue().map { it.video.id })
                assertEquals(1, queueChanges)
            }

            // Verify Downloads filters + Play next action
            val part1 = File(ctx.cacheDir, "$dlDb-1.part")
            val part2 = File(ctx.cacheDir, "$dlDb-2.part")
            val json1 = JSONObject().put("id", "dl000000001").put("title", "Audio Item").put("url", "https://www.youtube.com/watch?v=dl000000001").toString()
            val json2 = JSONObject().put("id", "dl000000002").put("title", "Failed Video").put("url", "https://www.youtube.com/watch?v=dl000000002").toString()
            val id1 = dlStore.insert(json1, "140", true, "a.m4a", "audio/mp4", "ua", part1.absolutePath)
            dlStore.update(id1, DownloadStatus.SUCCESSFUL, downloaded = 50L, total = 50L, uri = "content://downloads/1")
            val id2 = dlStore.insert(json2, "18", false, "v.mp4", "video/mp4", "ua", part2.absolutePath)
            dlStore.update(id2, DownloadStatus.FAILED, reason = "403")
            dlStore.close()

            compose.setContent {
                LowTubeTheme {
                    DownloadsScreen(
                        repository = dlRepo,
                        onBack = {},
                        onRetry = {},
                        onOpen = {},
                        onPlayNext = { queuedFromDl = it },
                    )
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Audio Item").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(DOWNLOADS_GRID_TEST_TAG).assertIsDisplayed()
            compose.onNodeWithText(ctx.getString(R.string.download_filter_audio)).performClick()
            compose.onNodeWithText("Audio Item").assertIsDisplayed()
            assertTrue(compose.onAllNodesWithText("Failed Video").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithText(ctx.getString(R.string.play_next)).performClick()
            compose.runOnIdle { assertEquals(id1, queuedFromDl) }
        } finally {
            qRepo.close()
            dlStore.close()
            dlRepo.close()
            ctx.deleteDatabase(qDb)
            ctx.deleteDatabase(dlDb)
            ctx.getSharedPreferences("lowtube_downloads_$dlDb", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun ytLoadCancelAndNewPl() {
        val ctx = compose.activity
        val dbName = "m3-lib-fix-${System.nanoTime()}.db"
        val repo = LocalLibraryRepository(ctx, dbName)
        var wlCalls = 0
        var llCallback: ((Result<SearchPage>) -> Unit)? = null

        try {
            compose.setContent {
                LowTubeTheme {
                    LibraryScreen(
                        repository = repo,
                        accountEmail = "",
                        sessionIdentity = "browser-session",
                        refreshRevision = 0,
                        youtubePlaylists = listOf(YouTubePlaylist("WL", ctx.getString(R.string.youtube_watch_later_playlist), -1)),
                        onLoadLikedVideosPage = { _, cb -> llCallback = cb },
                        onLoadBrowserWatchLaterPage = { _, _ -> wlCalls++ },
                        onBack = {},
                        onPlay = {},
                        onPlayPlaylist = {},
                        onPickAudio = {},
                        onPlayLocalAudio = {},
                        onRemoveLocalAudio = {},
                        onAddToQueue = {},
                        onBrowseChannel = {},
                        onAddChannel = {},
                    )
                }
            }

            val list = compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            list.performScrollToNode(hasTestTag(LIBRARY_LIKED_VIDEOS_TEST_TAG))
            compose.onNodeWithTag(LIBRARY_LIKED_VIDEOS_TEST_TAG).performClick()
            compose.onNodeWithTag(LIBRARY_LIKED_VIDEOS_TEST_TAG).assertIsNotEnabled()
            compose.onNodeWithText(ctx.getString(R.string.watch_later)).assertIsNotEnabled()
            assertEquals(0, wlCalls)

            scrollLibraryDetailTo(hasText(ctx.getString(R.string.close)))
            compose.onNodeWithText(ctx.getString(R.string.close)).performClick()
            list.performScrollToNode(hasTestTag(LIBRARY_LIKED_VIDEOS_TEST_TAG))
            compose.onNodeWithTag(LIBRARY_LIKED_VIDEOS_TEST_TAG).assertIsEnabled()
            compose.onNodeWithText(ctx.getString(R.string.watch_later)).assertIsEnabled()
            compose.runOnIdle {
                llCallback?.invoke(
                    Result.success(
                        SearchPage(
                            listOf(VideoItem(id = "ll000000009", title = "Stale Liked", url = "https://www.youtube.com/watch?v=ll000000009")),
                            null,
                        ),
                    ),
                )
            }
            assertTrue(compose.onAllNodesWithText("Stale Liked").fetchSemanticsNodes().isEmpty())

            compose.onNodeWithText(ctx.getString(R.string.library_tab_history)).performScrollTo().performClick()
            compose.onNodeWithText(ctx.getString(R.string.new_playlist)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.playlist_name)).performTextInput("Focus Mix")
            compose.onNodeWithText(ctx.getString(R.string.save)).performClick()
            scrollLibraryDetailTo(hasText(ctx.getString(R.string.add_video_url)))
            compose.onNodeWithText(ctx.getString(R.string.add_video_url)).assertIsDisplayed()
        } finally {
            repo.close()
            ctx.deleteDatabase(dbName)
        }
    }
}
