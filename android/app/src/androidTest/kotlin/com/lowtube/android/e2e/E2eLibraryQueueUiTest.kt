package com.lowtube.android.e2e

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lowtube.android.R
import com.lowtube.android.benchmark.DecoderBenchmarkEngine
import com.lowtube.android.benchmark.DecoderBenchmarkScreen
import com.lowtube.android.data.AccountMessageStore
import com.lowtube.android.data.AccountSessionController
import com.lowtube.android.data.AuthTokenResult
import com.lowtube.android.data.BrowserSessionStorage
import com.lowtube.android.data.DownloadStreamPreferences
import com.lowtube.android.data.GoogleAccountProfile
import com.lowtube.android.data.GoogleAuthGateway
import com.lowtube.android.data.GoogleSignInResult
import com.lowtube.android.data.InMemoryAccountPreferencesStore
import com.lowtube.android.data.LocalLibraryTransferRepository
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeCookieFileParser
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.e2e.E2eUiHarness.UiHttpResponse
import com.lowtube.android.model.DownloadStatus
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.ui.downloads.DOWNLOADS_GRID_TEST_TAG
import com.lowtube.android.ui.downloads.DownloadsScreen
import com.lowtube.android.ui.library.LIBRARY_DETAIL_PANE_TEST_TAG
import com.lowtube.android.ui.library.LIBRARY_LIST_TEST_TAG
import com.lowtube.android.ui.library.LibraryScreen
import com.lowtube.android.ui.library.WATCH_HISTORY_CLEAR_ACTION_TEST_TAG
import com.lowtube.android.ui.library.WATCH_HISTORY_CLEAR_CONFIRM_TEST_TAG
import com.lowtube.android.ui.main.ProfileTab
import com.lowtube.android.ui.queue.QUEUE_GRID_TEST_TAG
import com.lowtube.android.ui.queue.QueueScreen
import com.lowtube.android.ui.settings.LibraryImportViewModel
import com.lowtube.android.ui.settings.SettingsScreen
import com.lowtube.android.ui.theme.LowTubeTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * Opaque-box Compose UI & Instrumentation E2E suite for Library, Queue,
 * Downloads, Settings (NO EQ), Decoder Benchmark, and isolated R3 Account flows.
 */
@RunWith(AndroidJUnit4::class)
class E2eLibraryQueueUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun sampleVideo(
        id: String,
        title: String = "Video $id",
        kind: String = "video",
        playlistItemId: String = "",
        playlistPosition: Int = -1,
    ) = VideoItem(
        id = id,
        title = title,
        channel = "E2E Channel",
        channelId = "UC1234567890123456789012",
        duration = "3:21",
        kind = kind,
        url = "https://www.youtube.com/watch?v=$id",
        playlistItemId = playlistItemId,
        playlistPosition = playlistPosition,
    )

    private class FakeAuth(
        var email: String = "e2e@example.com",
        var name: String = "E2E User",
    ) : GoogleAuthGateway {
        override suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean) =
            GoogleSignInResult.Success(GoogleAccountProfile("sub-$email", email, name, ""))

        override suspend fun authorizeYouTubeScope(scope: String) = AuthTokenResult.Success("tok-$email")
        override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?) =
            AuthTokenResult.Success("tok-${accountEmail ?: email}")

        override suspend fun signOut(currentEmail: String?) {}
    }

    private class FakeBrowserStore : BrowserSessionStorage {
        var stored: YouTubeBrowserSession? = null
        override fun read(uri: Uri) = stored ?: throw IOException("missing")
        override fun read(file: File) = stored ?: throw IOException("missing")
        override fun save(session: YouTubeBrowserSession) {
            stored = session
        }

        override fun load() = stored
        override fun clear() {
            stored = null
        }
    }

    private class FakeMsgStore : AccountMessageStore {
        var msg = ""
        override fun load() = msg
        override fun save(message: String) {
            msg = message
        }
    }

    private fun scrollLibraryDetailTo(matcher: SemanticsMatcher) {
        val detailNodes = compose.onAllNodesWithTag(LIBRARY_DETAIL_PANE_TEST_TAG).fetchSemanticsNodes()
        val containerTag = if (detailNodes.isNotEmpty()) LIBRARY_DETAIL_PANE_TEST_TAG else LIBRARY_LIST_TEST_TAG
        compose.onNodeWithTag(containerTag).performScrollToNode(matcher)
    }

    @Test
    fun t1_f08_localPlaylistCrudPlay() {
        val ctx = compose.activity
        val playedLists = mutableListOf<List<VideoItem>>()
        E2eUiHarness.openLibrary(ctx).use { env ->
            val repo = env.repository
            compose.setContent {
                LowTubeTheme {
                    LibraryScreen(
                        repository = repo,
                        accountEmail = "",
                        refreshRevision = 0,
                        onBack = {},
                        onPlay = {},
                        onPlayPlaylist = { playedLists.add(it) },
                        onPickAudio = {},
                        onPlayLocalAudio = {},
                        onRemoveLocalAudio = {},
                        onAddToQueue = {},
                        onBrowseChannel = {},
                        onAddChannel = {},
                    )
                }
            }
            // Create local playlist
            compose.onNodeWithText(ctx.getString(R.string.new_playlist)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.playlist_name)).performTextInput("E2E Mix")
            compose.onNodeWithText(ctx.getString(R.string.save)).performClick()
            compose.waitForIdle()
            val pl = repo.playlists().single()
            assertEquals("E2E Mix", pl.name)

            // Open playlist, test invalid URL rejection, add 2 valid videos, reorder, play all
            compose.onAllNodesWithText("E2E Mix")[0].performClick()
            scrollLibraryDetailTo(hasText(ctx.getString(R.string.add_video_url)))
            compose.onNodeWithText(ctx.getString(R.string.add_video_url)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.video_url_label))
                .performTextInput("https://www.youtube.com/playlist?list=PL12345678901234567890")
            compose.onNodeWithText(ctx.getString(R.string.add_video)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.invalid_video_url)).assertExists()

            val urlField = compose.onNodeWithText(ctx.getString(R.string.video_url_label))
            urlField.performTextClearance()
            urlField.performTextInput("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
            compose.onNodeWithText(ctx.getString(R.string.add_video)).performClick()
            compose.waitForIdle()

            repo.addVideo(pl.id, sampleVideo("dQw4w9WgXcQ", "Second Mix Video"))
            compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG).performScrollToNode(hasText("E2E Mix"))
            compose.onNodeWithText(ctx.getString(R.string.rename)).performClick()
            val renameField = compose.onNodeWithText(ctx.getString(R.string.playlist_name))
            renameField.performTextClearance()
            renameField.performTextInput("E2E Mix Renamed")
            compose.onNodeWithText(ctx.getString(R.string.save)).performClick()
            compose.waitForIdle()
            assertEquals("E2E Mix Renamed", repo.playlists().single().name)

            val moveDown = ctx.getString(
                R.string.move_video_down_accessibility,
                "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
            )
            scrollLibraryDetailTo(hasContentDescription(moveDown))
            compose.onNodeWithContentDescription(moveDown).performClick()
            compose.waitForIdle()
            assertEquals(listOf("dQw4w9WgXcQ", "aqz-KE-bpKQ"), repo.videos(pl.id).map { it.id })

            scrollLibraryDetailTo(hasText(ctx.getString(R.string.play_all)))
            compose.onNodeWithText(ctx.getString(R.string.play_all)).performClick()
            assertEquals(listOf("dQw4w9WgXcQ", "aqz-KE-bpKQ"), playedLists.single().map { it.id })

            // Delete playlist
            val list = compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            list.performScrollToNode(hasText("E2E Mix Renamed"))
            compose.onAllNodesWithText("E2E Mix Renamed")[0].performClick()
            list.performScrollToNode(hasText(ctx.getString(R.string.delete)))
            compose.onNodeWithText(ctx.getString(R.string.delete)).performClick()
            compose.onNode(
                hasAnyAncestor(isDialog()) and
                    hasText(ctx.getString(R.string.delete)) and
                    hasClickAction(),
            ).performClick()
            compose.waitForIdle()
            assertTrue(repo.playlists().isEmpty())
        }
    }

    @Test
    fun t1_f08_historyAndLocalAudio() {
        val ctx = compose.activity
        var playedAudioTitle = ""
        var removedAudioTitle = ""
        E2eUiHarness.stageWaveFixture(ctx).use { wave ->
            E2eUiHarness.openLibrary(ctx).use { env ->
                val repo = env.repository
                val v1 = sampleVideo("hist0000001", "History Item One")
                val v2 = sampleVideo("hist0000002", "History Item Two")
                repo.recordWatchProgress(v1, 5_000L, 60_000L)
                repo.recordWatchProgress(v2, 10_000L, 60_000L)
                assertTrue(repo.saveLocalAudioTrack(wave.contentUri.toString(), "Local Wave", "audio/wav"))
                val savedTrack = repo.localAudioTracks().single()

                compose.setContent {
                    LowTubeTheme {
                        LibraryScreen(
                            repository = repo,
                            accountEmail = "",
                            refreshRevision = 0,
                            onBack = {},
                            onPlay = {},
                            onPlayPlaylist = {},
                            onPickAudio = {},
                            onPlayLocalAudio = { playedAudioTitle = it.title },
                            onRemoveLocalAudio = { removedAudioTitle = it.title },
                            onAddToQueue = {},
                            onBrowseChannel = {},
                            onAddChannel = {},
                        )
                    }
                }
                val list = compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
                list.performScrollToNode(hasText(savedTrack.title))
                compose.onNodeWithText(savedTrack.title).assertExists().performClick()
                assertEquals("Local Wave", playedAudioTitle)

                list.performScrollToNode(hasText(v1.title))
                compose.onNodeWithTag("watch-history-remove-${v1.id}").performClick()
                compose.waitForIdle()
                assertEquals(listOf(v2.id), repo.watchHistory().map { it.video.id })

                list.performScrollToNode(hasTestTag(WATCH_HISTORY_CLEAR_ACTION_TEST_TAG))
                compose.onNodeWithTag(WATCH_HISTORY_CLEAR_ACTION_TEST_TAG).performClick()
                compose.onNodeWithTag(WATCH_HISTORY_CLEAR_CONFIRM_TEST_TAG).performClick()
                compose.waitForIdle()
                assertTrue(repo.watchHistory().isEmpty())

                list.performScrollToNode(hasText(savedTrack.title))
                compose.onNodeWithText(ctx.getString(R.string.remove_audio)).performClick()
                assertEquals("Local Wave", removedAudioTitle)
            }
        }
    }

    @Test
    fun t2_f08_e04_ytPlaylistsAndGuard() {
        val ctx = compose.activity
        val pl = YouTubePlaylist("PL1234567890", "Remote PL", 2, privacyStatus = "private")
        val wl = YouTubePlaylist("WL", "Watch Later", 1, privacyStatus = "private")
        val plItem1 = sampleVideo("plvid000001", "PL Video 1", playlistItemId = "UExfSVRFTS0x", playlistPosition = 0)
        val plItem2 = sampleVideo("plvid000002", "Unavailable PL Item", kind = "unavailable", playlistItemId = "UExfSVRFTS0y", playlistPosition = 1)
        val plItem3 = sampleVideo("plvid000003", "PL Video 2", playlistItemId = "UExfSVRFTS0z", playlistPosition = 2)
        var moveAttempts = 0

        E2eUiHarness.openLibrary(ctx).use { env ->
            compose.setContent {
                LowTubeTheme {
                    LibraryScreen(
                        repository = env.repository,
                        accountEmail = "e2e@example.com",
                        refreshRevision = 0,
                        youtubePlaylists = listOf(pl, wl),
                        onLoadYouTubePlaylistVideos = { id, cb ->
                            if (id == pl.id) cb(Result.success(listOf(plItem1, plItem2, plItem3)))
                            else cb(Result.success(emptyList()))
                        },
                        onLoadBrowserWatchLaterPage = { token, cb ->
                            if (token == null) {
                                cb(Result.success(SearchPage(listOf(sampleVideo("wlvid000001", "WL Item 1")), "wl-next")))
                            } else {
                                cb(Result.success(SearchPage(listOf(sampleVideo("wlvid000002", "WL Item 2")), null)))
                            }
                        },
                        onMoveYouTubePlaylistItem = { _, _, _, _, cb ->
                            moveAttempts++
                            cb(Result.failure(IOException("Manual sort required for this playlist.")))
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
            // E04: Only 1 "More" (manage_youtube_playlist) button exists (for PL, NOT WL)
            val list = compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            list.performScrollToNode(hasText("Remote PL"))
            assertEquals(1, compose.onAllNodesWithText(ctx.getString(R.string.manage_youtube_playlist)).fetchSemanticsNodes().size)

            // Open PL and check unavailable item & manualSortRequired handling
            val openText = ctx.getString(R.string.open_youtube_playlist)
            compose.onAllNodesWithText(openText)[0].performClick()
            E2eUiHarness.waitForText(compose, "PL Video 1")
            scrollLibraryDetailTo(hasText("Unavailable PL Item"))
            assertTrue(compose.onAllNodesWithText(ctx.getString(R.string.video_unavailable)).fetchSemanticsNodes().isNotEmpty())

            // Trigger Move down on PL Video 1 -> hits manualSortRequired failure cleanly without reordering
            scrollLibraryDetailTo(hasText("PL Video 1"))
            compose.onAllNodesWithText(ctx.getString(R.string.move_down))[0].performClick()
            compose.waitForIdle()
            assertEquals(1, moveAttempts)
            scrollLibraryDetailTo(hasText("PL Video 2"))
            val top1 = compose.onNodeWithText("PL Video 1").getBoundsInRoot().top
            val top2 = compose.onNodeWithText("PL Video 2").getBoundsInRoot().top
            assertTrue("PL Video 1 must remain before PL Video 2 on failed reorder", top1 < top2)

            // Open WL and verify Load more pagination
            list.performScrollToNode(hasText("Watch Later"))
            val openNodes = compose.onAllNodesWithText(openText).fetchSemanticsNodes()
            assertTrue(openNodes.isNotEmpty())
            compose.onAllNodesWithText(openText)[openNodes.lastIndex].performClick()
            E2eUiHarness.waitForText(compose, "WL Item 1")
            scrollLibraryDetailTo(hasText(ctx.getString(R.string.load_more)))
            compose.onNodeWithText(ctx.getString(R.string.load_more)).performClick()
            E2eUiHarness.waitForText(compose, "WL Item 2")
        }
    }

    @Test
    fun t1_f09_queueCrudExpandClear() {
        val ctx = compose.activity
        E2eUiHarness.openLibrary(ctx).use { env ->
            val repo = env.repository
            repo.enqueue(sampleVideo("q0000000001", "Queue First"))
            repo.enqueueAll(listOf(sampleVideo("q0000000002", "Queue Second")))
            repo.enqueueAllAtFront(listOf(sampleVideo("q0000000000", "Queue Front")))
            repo.enqueue(sampleVideo("PLqueue0001", "Queue Playlist Marker", kind = "playlist"))
            assertEquals(listOf("q0000000000", "q0000000001", "q0000000002", "PLqueue0001"), repo.queue().map { it.video.id })

            var autoNext by mutableStateOf(true)
            var revision by mutableIntStateOf(0)
            compose.setContent {
                LowTubeTheme {
                    QueueScreen(
                        repository = repo,
                        refreshRevision = revision,
                        onBack = {},
                        onPlay = {},
                        onExpandPlaylist = { marker ->
                            repo.expandQueuedPlaylist(
                                marker.rowId,
                                listOf(sampleVideo("q0000000003", "Expanded Track")),
                                null,
                            )
                            revision++
                        },
                        expandingPlaylistRowId = null,
                        autoNext = autoNext,
                        onAutoNextChanged = { autoNext = it },
                    )
                }
            }
            val grid = compose.onNodeWithTag(QUEUE_GRID_TEST_TAG)
            grid.assertExists()
            val frontRow = repo.queue().first()
            compose.onNodeWithTag("queue-entry-${frontRow.rowId}").assertExists()

            // Expand playlist marker
            grid.performScrollToNode(hasText(ctx.getString(R.string.load_playlist_page)))
            compose.onNodeWithText(ctx.getString(R.string.load_playlist_page)).performClick()
            E2eUiHarness.waitForText(compose, "Expanded Track")

            // Move first entry down and verify persistence
            grid.performScrollToNode(hasTestTag("queue-entry-${frontRow.rowId}"))
            compose.onAllNodesWithContentDescription(ctx.getString(R.string.move_down))[0].performClick()
            compose.waitForIdle()
            assertEquals("q0000000001", repo.queue().first().video.id)

            // Clear queue with confirmation dialog
            compose.onNodeWithText(ctx.getString(R.string.clear_queue)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.clear_queue_confirm)).assertExists()
            compose.onNode(
                hasAnyAncestor(isDialog()) and
                    hasText(ctx.getString(R.string.clear_queue)) and
                    hasClickAction(),
            ).performClick()
            compose.waitForIdle()
            assertTrue(repo.queue().isEmpty())
            compose.onNodeWithText(ctx.getString(R.string.queue_empty)).assertExists()
        }
    }

    @Test
    fun t1_f10_downloadsUiAndE08() {
        val ctx = compose.activity
        var retriedId = -1L
        var playedInLowTubeId = -1L
        E2eUiHarness.stageAssetFixture(ctx).use { webm ->
            E2eUiHarness.openDownloads(ctx).use { dlEnv ->
                val videoJson = JSONObject()
                    .put("id", "dlvid000001")
                    .put("title", "Paused Video Job")
                    .put("url", "https://www.youtube.com/watch?v=dlvid000001")
                    .toString()
                val pausedId = dlEnv.jobStore.insert(
                    videoJson, "fmt-1", false, "paused.mp4", "video/mp4", "ua",
                    File(ctx.cacheDir, "${dlEnv.dbName}.part").absolutePath,
                )
                dlEnv.jobStore.update(pausedId, DownloadStatus.PAUSED, downloaded = 32L, total = 64L)

                val doneJson = JSONObject()
                    .put("id", "dlvid000002")
                    .put("title", "Completed Offline Video")
                    .put("url", "https://www.youtube.com/watch?v=dlvid000002")
                    .toString()
                val doneId = dlEnv.jobStore.insert(
                    doneJson, "fmt-2", false, "done.webm", "video/webm", "ua",
                    File(ctx.cacheDir, "${dlEnv.dbName}-done.part").absolutePath,
                )
                dlEnv.jobStore.update(
                    doneId,
                    DownloadStatus.SUCCESSFUL,
                    downloaded = webm.bytes.size.toLong(),
                    total = webm.bytes.size.toLong(),
                    uri = webm.contentUri.toString(),
                )

                compose.setContent {
                    LowTubeTheme {
                        DownloadsScreen(
                            repository = dlEnv.repository,
                            onBack = {},
                            onRetry = { retriedId = it },
                            onPlayInLowTube = { playedInLowTubeId = it },
                            onOpen = {},
                        )
                    }
                }
                compose.onNodeWithTag(DOWNLOADS_GRID_TEST_TAG).assertExists()
                E2eUiHarness.waitForText(compose, "Paused Video Job")
                compose.onNodeWithText("50% • 32 B / 64 B").assertIsDisplayed()
                compose.onNode(
                    hasAnyAncestor(hasTestTag("download-entry-$pausedId")) and
                        hasText(ctx.getString(R.string.retry)) and
                        hasClickAction(),
                ).performClick()
                assertEquals(pausedId, retriedId)

                E2eUiHarness.waitForText(compose, "Completed Offline Video")
                compose.onNode(
                    hasAnyAncestor(hasTestTag("download-entry-$doneId")) and
                        hasText(ctx.getString(R.string.play_download_in_lowtube)) and
                        hasClickAction(),
                ).performClick()
                assertEquals(doneId, playedInLowTubeId)

                // Remove paused job (created_at DESC sorts doneId before pausedId)
                compose.onNode(
                    hasAnyAncestor(hasTestTag("download-entry-$pausedId")) and
                        hasText(ctx.getString(R.string.remove)) and
                        hasClickAction(),
                ).performClick()
                compose.waitUntil(5_000L) {
                    compose.onAllNodesWithText("Paused Video Job").fetchSemanticsNodes().isEmpty()
                }
                compose.onNodeWithText("Completed Offline Video").assertExists()
                assertEquals(listOf(doneId), dlEnv.repository.records().map { it.id })
            }
        }
    }

    @Test
    fun t1_f11_settingsPrefsAndNoEq() {
        val ctx = compose.activity
        var darkChanged: Boolean? = null
        var pageSizeChanged = -1
        E2eUiHarness.SettingsSnapshot.captureAndApply(ctx).use {
            compose.setContent {
                LowTubeTheme {
                    SettingsScreen(
                        onDarkThemeChanged = { darkChanged = it },
                        onLanguageChanged = {},
                        discoveryTopic = "science and technology",
                        discoveryLanguage = "any",
                        onDiscoveryPreferencesChanged = { _, _ -> },
                        playbackPreferences = PlaybackStreamPreferences(),
                        onPlaybackPreferencesChanged = {},
                        onPageSizeChanged = { pageSizeChanged = it },
                        libraryImport = LibraryImportViewModel(),
                    )
                }
            }
            compose.waitForIdle()
            E2eUiHarness.assertNoEqualizerUi(compose)

            compose.onNodeWithText(ctx.getString(R.string.dark_theme)).performScrollTo().assertIsDisplayed()
            compose.onAllNodes(isToggleable())[0].performScrollTo().performClick()
            compose.runOnIdle { assertEquals(false, darkChanged) }

            val pageField = compose.onNodeWithText(ctx.getString(R.string.page_size)).performScrollTo()
            pageField.performClick()
            pageField.performTextClearance()
            pageField.performTextInput("35")
            assertEquals(35, pageSizeChanged)

            compose.onNodeWithText(ctx.getString(R.string.copy_diagnostic_report))
                .performScrollTo()
                .performClick()
            E2eUiHarness.waitForText(compose, ctx.getString(R.string.diagnostic_report_copied))
            val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
            assertTrue(clip.contains("LowTube Android diagnostics"))
            assertFalse(clip.contains("https://"))
            assertFalse(clip.contains("@"))

            val emptyBackup = LocalLibraryTransferRepository.Snapshot(emptyList(), emptyList(), emptyList())
            assertEquals(0, emptyBackup.playlists.size)
        }
    }

    @Test
    fun t1_f17_benchmarkInitialNoEq() {
        val ctx = compose.activity
        compose.setContent {
            LowTubeTheme {
                DecoderBenchmarkScreen(onBack = {})
            }
        }
        compose.onNodeWithText(ctx.getString(R.string.decoder_benchmark)).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.decoder_benchmark_select_video)).assertIsEnabled()
        compose.onNodeWithText(ctx.getString(R.string.decoder_benchmark_run)).assertIsNotEnabled()
        compose.onNodeWithText(ctx.getString(R.string.decoder_benchmark_compare)).assertIsNotEnabled()
        compose.onNodeWithText(ctx.getString(R.string.decoder_benchmark_export)).assertDoesNotExist()
        compose.onNodeWithText(ctx.getString(R.string.duration_seconds_short, 15)).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.duration_seconds_short, 60)).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.duration_seconds_short, 120)).assertExists()
        if (!DecoderBenchmarkEngine.isHardwareProfileAvailable()) {
            compose.onNodeWithText(ctx.getString(R.string.decoder_benchmark_hardware_profile)).assertIsNotEnabled()
        }
        E2eUiHarness.assertNoEqualizerUi(compose)
    }

    @Test
    fun t1_f18_r3GoogleAuthAndPl() = runBlocking {
        val ctx = compose.activity
        val server = E2eUiHarness.UiLoopbackServer()
        val auth = FakeAuth(email = "r3@example.com", name = "R3 User")
        val browserStore = FakeBrowserStore()
        val msgStore = FakeMsgStore()

        server.setHandler("GET", "/youtube/v3/playlists") {
            UiHttpResponse.json(
                """{"items":[{"id":"PLr3000000001","snippet":{"title":"Cloud Favorites"},"contentDetails":{"itemCount":2},"status":{"privacyStatus":"private"}}]}""",
            )
        }
        server.setHandler("POST", "/youtube/v3/playlists") {
            UiHttpResponse.json(
                """{"id":"PLr3000000002","snippet":{"title":"Created In R3"},"contentDetails":{"itemCount":0},"status":{"privacyStatus":"private"}}""",
            )
        }
        server.setHandler("GET", "/youtube/v3/subscriptions") {
            UiHttpResponse.json(
                """{"items":[{"snippet":{"title":"Synced Channel","resourceId":{"channelId":"UC1234567890123456789012"}}}]}""",
            )
        }

        E2eUiHarness.openLibrary(ctx).use { libEnv ->
            try {
                val controller = AccountSessionController(
                    authGateway = auth,
                    dataApiRepo = YouTubeDataApiRepository(server.baseUrl()),
                    accountHistoryRepo = YouTubeAccountHistoryRepository(server.baseUrl()),
                    browserSessionStore = browserStore,
                    libraryRepo = libEnv.repository,
                    messageStore = msgStore,
                    preferencesStore = InMemoryAccountPreferencesStore(),
                    googleSignInConfigured = true,
                )
                assertTrue(controller.signInWithGoogle().isSuccess)
                assertTrue(controller.syncAccountSubscriptions().isSuccess)
                val playlists = controller.loadAccountPlaylists().getOrThrow()
                val created = controller.createPlaylist("Created In R3").getOrThrow()
                assertEquals(1, playlists.size)
                assertEquals("PLr3000000002", created.id)

                compose.setContent {
                    val state by controller.state.collectAsStateWithLifecycle()
                    LowTubeTheme {
                        ProfileTab(
                            accountName = state.googleDisplayName,
                            accountEmail = state.googleEmail,
                            accountMessage = state.statusNotice.orEmpty(),
                            googleSignInConfigured = state.googleSignInConfigured,
                            signInBusy = state.googleSignInBusy,
                            onSignIn = {},
                            onSignOut = {},
                        )
                    }
                }
                E2eUiHarness.waitForText(compose, "R3 User")
                E2eUiHarness.waitForText(compose, "r3@example.com")

                controller.signOut()
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.account_guest))
                assertTrue(libEnv.repository.channels("r3@example.com").isEmpty())
            } finally {
                server.close()
            }
        }
    }

    @Test
    fun t1_f18_r3BrowserAndE10() = runBlocking {
        val ctx = compose.activity
        val server = E2eUiHarness.UiLoopbackServer()
        val nowSec = System.currentTimeMillis() / 1000L
        val exp = nowSec + 3_600L
        val cookiesTxt = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	$exp	LOGIN_INFO	e2e-login-info
            .youtube.com	TRUE	/	TRUE	$exp	SAPISID	e2e-sapisid-token
            .youtube.com	TRUE	/	TRUE	$exp	SID	e2e-sid-token
        """.trimIndent()
        val session = YouTubeCookieFileParser.parse(cookiesTxt, nowSec)
        val browserStore = FakeBrowserStore()

        val ytCfgHtml = """
            <html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","VISITOR_DATA":"v1","SESSION_INDEX":"0","LOGGED_IN":true});</script></html>
        """.trimIndent()
        val browseOk = """
            {"contents":{"browseResultsRenderer":{"contents":[{"videoRenderer":{"videoId":"aqz-KE-bpKQ","title":{"simpleText":"Cookie WL Video"},"ownerText":{"runs":[{"text":"Channel"}]},"lengthText":{"simpleText":"1:00"},"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/aqz-KE-bpKQ/hqdefault.jpg"}]}}}]}}}
        """.trimIndent()

        server.setHandler("GET", "/") { UiHttpResponse.html(ytCfgHtml) }
        server.enqueue("POST", "/youtubei/v1/browse", UiHttpResponse.json(browseOk)) // verify
        server.enqueue("POST", "/youtubei/v1/browse", UiHttpResponse.json(browseOk)) // watchLater
        server.enqueue("POST", "/youtubei/v1/browse", UiHttpResponse.json("""{"error":"unauthorized"}""", status = 401)) // E10

        E2eUiHarness.openLibrary(ctx).use { libEnv ->
            try {
                val controller = AccountSessionController(
                    authGateway = FakeAuth(),
                    dataApiRepo = YouTubeDataApiRepository(server.baseUrl()),
                    accountHistoryRepo = YouTubeAccountHistoryRepository(server.baseUrl()),
                    browserSessionStore = browserStore,
                    libraryRepo = libEnv.repository,
                    messageStore = FakeMsgStore(),
                    preferencesStore = InMemoryAccountPreferencesStore(),
                    googleSignInConfigured = false,
                )
                assertTrue(controller.importBrowserSession(session).isSuccess)
                val wlPage = controller.loadWatchLater().getOrThrow()
                assertEquals("aqz-KE-bpKQ", wlPage.items.single().id)

                compose.setContent {
                    val state by controller.state.collectAsStateWithLifecycle()
                    LowTubeTheme {
                        ProfileTab(
                            accountName = state.googleDisplayName,
                            accountEmail = state.googleEmail,
                            accountMessage = state.statusNotice.orEmpty(),
                            browserSessionConnected = state.browserSessionConnected,
                            signInBusy = state.googleSignInBusy,
                            onSignIn = {},
                            onSignOut = {},
                        )
                    }
                }
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.account_browser_session_name))

                // E10: 401 expires browser session and clears stored cookies
                val expiredResult = controller.loadWatchLater()
                assertTrue(expiredResult.isFailure)
                compose.waitUntil(5_000L) { !controller.state.value.browserSessionConnected }
                assertEquals(null, browserStore.load())
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.account_guest))
            } finally {
                server.close()
            }
        }
    }

    @Test
    fun t2_f18_r3SwitchIsolatesE11() = runBlocking {
        val ctx = compose.activity
        val server = E2eUiHarness.UiLoopbackServer()
        val auth = FakeAuth(email = "first@example.com", name = "First User")
        server.setHandler("GET", "/youtube/v3/subscriptions") {
            val channelId = if (auth.email == "first@example.com") {
                "UC1234567890123456789012"
            } else {
                "UC2234567890123456789012"
            }
            UiHttpResponse.json(
                """{"items":[{"snippet":{"title":"Sub for ${auth.email}","resourceId":{"channelId":"$channelId"}}}]}""",
            )
        }
        E2eUiHarness.openLibrary(ctx).use { libEnv ->
            try {
                val controller = AccountSessionController(
                    authGateway = auth,
                    dataApiRepo = YouTubeDataApiRepository(server.baseUrl()),
                    accountHistoryRepo = YouTubeAccountHistoryRepository(server.baseUrl()),
                    browserSessionStore = FakeBrowserStore(),
                    libraryRepo = libEnv.repository,
                    messageStore = FakeMsgStore(),
                    preferencesStore = InMemoryAccountPreferencesStore(),
                    googleSignInConfigured = true,
                )
                compose.setContent {
                    val state by controller.state.collectAsStateWithLifecycle()
                    LowTubeTheme {
                        ProfileTab(
                            accountName = state.googleDisplayName,
                            accountEmail = state.googleEmail,
                            accountMessage = state.statusNotice.orEmpty(),
                            googleSignInConfigured = state.googleSignInConfigured,
                            signInBusy = state.googleSignInBusy,
                            onSignIn = {},
                            onSignOut = {},
                        )
                    }
                }

                assertTrue(controller.signInWithGoogle().isSuccess)
                assertTrue(controller.syncAccountSubscriptions().isSuccess)
                E2eUiHarness.waitForText(compose, "First User")
                E2eUiHarness.waitForText(compose, "first@example.com")
                assertEquals(1, libEnv.repository.channels("first@example.com").size)

                // Switch to second account -> clears first on signOut and isolates second
                controller.signOut()
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.account_guest))
                assertTrue(libEnv.repository.channels("first@example.com").isEmpty())

                auth.email = "second@example.com"
                auth.name = "Second User"
                assertTrue(controller.signInWithGoogle().isSuccess)
                assertTrue(controller.syncAccountSubscriptions().isSuccess)
                E2eUiHarness.waitForText(compose, "Second User")
                E2eUiHarness.waitForText(compose, "second@example.com")
                assertTrue(compose.onAllNodesWithText("first@example.com").fetchSemanticsNodes().isEmpty())
                assertEquals("second@example.com", controller.state.value.googleEmail)
                assertTrue(libEnv.repository.channels("first@example.com").isEmpty())
                assertEquals(1, libEnv.repository.channels("second@example.com").size)
            } finally {
                server.close()
            }
        }
    }
}
