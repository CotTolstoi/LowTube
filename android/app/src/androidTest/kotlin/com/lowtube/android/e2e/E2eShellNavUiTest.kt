package com.lowtube.android.e2e

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lowtube.android.AppLocale
import com.lowtube.android.Channel
import com.lowtube.android.MainActivity
import com.lowtube.android.MiniPlayerHost
import com.lowtube.android.Player
import com.lowtube.android.R
import com.lowtube.android.model.ChannelAboutInfo
import com.lowtube.android.model.ChannelBrowsePage
import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.ui.channel.ChannelScreen
import com.lowtube.android.ui.channel.ChannelViewModel
import com.lowtube.android.ui.playback.MINI_PLAYER_CLOSE_TEST_TAG
import com.lowtube.android.ui.playback.MiniPlayerBar
import com.lowtube.android.data.AccountMessageStore
import com.lowtube.android.data.AccountSessionDependencies
import com.lowtube.android.data.AccountSubscriptionStore
import com.lowtube.android.data.AuthTokenResult
import com.lowtube.android.data.BrowserSessionStorage
import com.lowtube.android.data.DownloadStreamPreferences
import com.lowtube.android.data.FirstRunSetupPreferences
import com.lowtube.android.data.FirstRunSetupSelection
import com.lowtube.android.data.GoogleAccountProfile
import com.lowtube.android.data.GoogleAuthGateway
import com.lowtube.android.data.GoogleSignInResult
import com.lowtube.android.data.InMemoryAccountPreferencesStore
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalSearchHistoryRepository
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.SearchHistoryPolicy
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.model.ChannelHeader
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.ui.main.CHANNEL_HEADER_TEST_TAG
import com.lowtube.android.ui.main.ChannelHeaderCard
import com.lowtube.android.ui.main.ForYouMixer
import com.lowtube.android.ui.main.LowTubeSearchScreen
import com.lowtube.android.ui.main.SUBSCRIPTIONS_CATEGORY_FILTER_TEST_TAG
import com.lowtube.android.ui.main.SUBSCRIPTIONS_CHANNEL_FILTER_TEST_TAG
import com.lowtube.android.ui.main.SearchViewModel
import com.lowtube.android.ui.main.SubscriptionsTab
import com.lowtube.android.ui.main.VideoCard
import com.lowtube.android.ui.main.channelBrowseTab
import com.lowtube.android.ui.main.channelBrowseUrl
import com.lowtube.android.ui.onboarding.FIRST_RUN_DOWNLOAD_FPS30_TAG
import com.lowtube.android.ui.onboarding.FIRST_RUN_FINISH_TAG
import com.lowtube.android.ui.onboarding.FIRST_RUN_PLAYBACK_H264_TAG
import com.lowtube.android.ui.onboarding.FIRST_RUN_SKIP_TAG
import com.lowtube.android.ui.onboarding.FirstRunSetupScreen
import com.lowtube.android.ui.settings.LibraryImportViewModel
import com.lowtube.android.ui.settings.SettingsScreen
import com.lowtube.android.ui.theme.LowTubeTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * Opaque-box Compose UI & Instrumentation E2E suite for Shell, Navigation,
 * Onboarding, Search, Home, Subscriptions, Channel Browse, VideoCard, and Theme/Locale.
 */
@RunWith(AndroidJUnit4::class)
class E2eShellNavUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun stubVideo(
        id: String = "dQw4w9WgXcQ",
        title: String = "Video $id",
        channel: String = "Science Channel",
        channelId: String = "UC1234567890123456789012",
        kind: String = "video",
        duration: String = "4:20",
    ) = VideoItem(
        id = id,
        title = title,
        channel = channel,
        channelId = channelId,
        published = "1 day ago",
        duration = duration,
        kind = kind,
        url = "https://www.youtube.com/watch?v=$id",
    )

    private fun stubRepo(
        onRecommend: suspend (String, String, String, String?) -> SearchPage = { _, _, _, _ ->
            SearchPage(emptyList(), null)
        },
    ): InnerTubeSearchRepository = object : InnerTubeSearchRepository(context = null) {
        override suspend fun recommendations(
            language: String,
            topic: String,
            discoveryLanguage: String,
            continuation: String?,
        ): SearchPage = onRecommend(language, topic, discoveryLanguage, continuation)
    }

    @Test
    fun t1_f01_tabsAndMoreMenu() {
        val ctx = compose.activity
        val historyName = "e2e_shell_${UUID.randomUUID()}"
        val historyRepo = LocalSearchHistoryRepository(ctx, historyName)
        val viewModel = SearchViewModel(
            stubRepo { _, topic, _, _ ->
                SearchPage(listOf(stubVideo("rec00000001", "Stub $topic pick")), null)
            },
        )
        var selectedTab by mutableStateOf("search")
        var showSettings by mutableStateOf(false)
        val settings = E2eUiHarness.SettingsSnapshot.captureAndApply(ctx)
        val session = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        val libEnv = E2eUiHarness.openLibrary(ctx)
        try {
            compose.setContent {
                LowTubeTheme {
                    if (showSettings) {
                        SettingsScreen(
                            onDarkThemeChanged = {},
                            onLanguageChanged = {},
                            discoveryTopic = "science and technology",
                            discoveryLanguage = "any",
                            onDiscoveryPreferencesChanged = { _, _ -> },
                            playbackPreferences = PlaybackStreamPreferences(),
                            onPlaybackPreferencesChanged = {},
                            onPageSizeChanged = {},
                            libraryImport = LibraryImportViewModel(),
                            onBack = { showSettings = false },
                        )
                    } else {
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
                            onOpenSettings = { showSettings = true },
                            onOpenLibrary = {},
                            selectedTab = selectedTab,
                            onSelectedTabChanged = { selectedTab = it },
                            miniPlayerVideo = null,
                            onOpenMiniPlayer = {},
                            onOpenQueue = {},
                            onOpenDownloads = {},
                            onPlay = {},
                            onPlayShorts = { _, _, _, _, _, _, _ -> },
                            onAddToQueue = {},
                            onResolveDownloadOptions = { _, _, cb -> cb(Result.success(emptyList())) },
                            onDownload = { _, _ -> },
                            onSaveVideo = {},
                            onSaveToPlaylist = { _, _ -> },
                            localPlaylists = emptyList(),
                            channelBrowseRequest = null,
                            onChannelBrowseConsumed = {},
                            onToggleFollow = { false },
                            isFollowing = { false },
                            discoveryTopic = "science and technology",
                            discoveryLanguage = "any",
                            libraryRepository = libEnv.repository,
                            libraryRevision = 0,
                            onAddChannel = {},
                            onBrowseChannel = {},
                            viewModel = viewModel,
                            searchHistoryRepository = historyRepo,
                        )
                    }
                }
            }
            compose.waitForIdle()
            val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            val tabs = listOf(
                R.string.recommendations_tab,
                R.string.subscriptions_tab,
                R.string.profile,
            )
            tabs.forEach { labelId ->
                val node = hasText(ctx.getString(labelId)) and tabRole
                compose.onNode(node).performClick()
                compose.waitForIdle()
                compose.onNode(node).assertIsSelected()
            }
            E2eUiHarness.assertNoEqualizerUi(compose)

            // Select Home ("For You"), verify search bar is present, open More menu, verify all 5 destinations, navigate to Settings & back
            compose.onNode(hasText(ctx.getString(R.string.recommendations_tab)) and tabRole).performClick()
            compose.onNode(hasSetTextAction()).assertExists()
            compose.onNodeWithText(ctx.getString(R.string.more_menu), substring = true).performClick()
            compose.onNodeWithText(ctx.getString(R.string.library)).assertExists()
            compose.onNodeWithText(ctx.getString(R.string.watch_queue)).assertExists()
            compose.onNodeWithText(ctx.getString(R.string.downloads)).assertExists()
            compose.onNodeWithText(ctx.getString(R.string.decoder_benchmark)).assertExists()
            compose.onNodeWithText(ctx.getString(R.string.settings)).performClick()
            compose.waitForIdle()
            E2eUiHarness.assertNoEqualizerUi(compose)

            compose.onNodeWithContentDescription(ctx.getString(R.string.back)).performClick()
            compose.waitForIdle()
            compose.onNode(hasText(ctx.getString(R.string.recommendations_tab)) and tabRole).assertIsSelected()
        } finally {
            E2eUiHarness.clearSearchHistory(ctx, historyName)
            libEnv.close()
            session.close()
            settings.close()
        }
    }

    @Test
    fun t1_f02_firstRunApply() {
        val ctx = compose.activity
        var applied: FirstRunSetupSelection? = null
        var previewedScale = 1.0f
        var signInClicked = false
        E2eUiHarness.SettingsSnapshot.captureAndApply(ctx).use {
            compose.setContent {
                LowTubeTheme {
                    FirstRunSetupScreen(
                        language = "en",
                        uiScale = 1.0f,
                        darkTheme = true,
                        playbackPreferences = PlaybackStreamPreferences(),
                        downloadPreferences = DownloadStreamPreferences(),
                        googleSignInConfigured = true,
                        onGoogleSignIn = { signInClicked = true },
                        onPreviewUiScale = { previewedScale = it },
                        onApply = { applied = it },
                        onSkip = {},
                    )
                }
            }
            compose.onNodeWithText(ctx.getString(R.string.account_sign_in))
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            compose.onNodeWithText("Українська").performScrollTo().performClick()
            compose.onNodeWithText("115%").performScrollTo().performClick()
            compose.onNodeWithTag(FIRST_RUN_PLAYBACK_H264_TAG).performScrollTo().performClick()
            compose.onNodeWithTag(FIRST_RUN_DOWNLOAD_FPS30_TAG).performScrollTo().performClick()
            compose.onNodeWithTag(FIRST_RUN_FINISH_TAG).performClick()

            compose.runOnIdle {
                assertTrue(signInClicked)
                assertEquals(1.15f, previewedScale)
                val sel = applied
                assertNotNull(sel)
                assertEquals("uk", sel!!.language)
                assertEquals(1.15f, sel.uiScale)
                assertFalse(sel.playback.h264Only)
                assertTrue(sel.downloads.fps30Only)

                val prefs = ctx.getSharedPreferences("lowtube_settings", Context.MODE_PRIVATE)
                FirstRunSetupPreferences.save(prefs, sel)
                assertTrue(prefs.getBoolean("first_run_complete", false))
                assertEquals("uk", prefs.getString("language", ""))
            }
        }
    }

    @Test
    fun t2_f02_firstRunSkip() {
        val ctx = compose.activity
        var skipped = false
        var appliedCalled = false
        compose.setContent {
            LowTubeTheme {
                FirstRunSetupScreen(
                    language = "en",
                    uiScale = 1.0f,
                    darkTheme = true,
                    playbackPreferences = PlaybackStreamPreferences(),
                    downloadPreferences = DownloadStreamPreferences(),
                    onPreviewUiScale = {},
                    onApply = { appliedCalled = true },
                    onSkip = { skipped = true },
                )
            }
        }
        compose.onNodeWithTag(FIRST_RUN_SKIP_TAG).performClick()
        compose.runOnIdle {
            assertTrue(skipped)
            assertFalse(appliedCalled)
        }
    }

    @Test
    fun t1_f03_searchHistoryFilters() {
        val ctx = compose.activity
        val historyName = "e2e_search_${UUID.randomUUID()}"
        val historyRepo = LocalSearchHistoryRepository(ctx, historyName)
        historyRepo.record("quantum computing")
        val viewModel = SearchViewModel(stubRepo())
        E2eUiHarness.openLibrary(ctx).use { libEnv ->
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
                            selectedTab = "search",
                            onSelectedTabChanged = {},
                            miniPlayerVideo = null,
                            onOpenMiniPlayer = {},
                            onOpenQueue = {},
                            onOpenDownloads = {},
                            onPlay = {},
                            onPlayShorts = { _, _, _, _, _, _, _ -> },
                            onAddToQueue = {},
                            onResolveDownloadOptions = { _, _, cb -> cb(Result.success(emptyList())) },
                            onDownload = { _, _ -> },
                            onSaveVideo = {},
                            onSaveToPlaylist = { _, _ -> },
                            localPlaylists = emptyList(),
                            channelBrowseRequest = null,
                            onChannelBrowseConsumed = {},
                            onToggleFollow = { false },
                            isFollowing = { false },
                            discoveryTopic = "science and technology",
                            discoveryLanguage = "any",
                            libraryRepository = libEnv.repository,
                            libraryRevision = 0,
                            onAddChannel = {},
                            onBrowseChannel = {},
                            viewModel = viewModel,
                            searchHistoryRepository = historyRepo,
                        )
                    }
                }
                // Empty search error
                compose.runOnIdle { viewModel.search("", language = "en", emptySearchMessage = ctx.getString(R.string.search_empty_query)) }
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.search_empty_query))

                // Verify filter chips, focus field to see recent history & clear
                compose.onNodeWithText(ctx.getString(R.string.filter_videos)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_shorts)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_live)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_playlists)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_channels)).assertExists()

                compose.onNode(hasSetTextAction()).performClick()
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.recent_searches))
                E2eUiHarness.waitForText(compose, "quantum computing", substring = true)
                compose.onNodeWithText(ctx.getString(R.string.clear_recent_searches)).performClick()
                compose.runOnIdle {
                    assertTrue(historyRepo.recent().isEmpty())
                }
            } finally {
                E2eUiHarness.clearSearchHistory(ctx, historyName)
            }
        }
    }

    @Test
    fun t2_f03_e01_urlNotSaved() {
        val ctx = compose.activity
        val historyName = "e2e_e01_${UUID.randomUUID()}"
        val historyRepo = LocalSearchHistoryRepository(ctx, historyName)
        try {
            val urls = listOf(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "youtu.be/dQw4w9WgXcQ",
                "youtube.com/@LowStream",
            )
            urls.forEach { link ->
                assertTrue("Expected link classification for $link", SearchHistoryPolicy.isLink(link))
                historyRepo.record(link)
            }
            assertTrue("Links must never enter search history", historyRepo.recent().isEmpty())

            historyRepo.record("apollo 11")
            assertEquals(listOf("apollo 11"), historyRepo.recent())
        } finally {
            E2eUiHarness.clearSearchHistory(ctx, historyName)
        }
    }

    @Test
    fun t1_f04_forYouAndTopicChips() {
        val ctx = compose.activity
        val stubExplore = listOf(stubVideo("home0000001", "Explore Quantum Talk", kind = "video"))
        val stubFollowed = listOf(stubVideo("sub00000001", "Followed Lab Update", kind = "video"))
        val mixed = ForYouMixer.blend(stubExplore, stubFollowed, explorePerFollowed = 3)
        assertTrue(mixed.any { it.id == "home0000001" } && mixed.any { it.id == "sub00000001" })

        val viewModel = SearchViewModel(
            stubRepo { _, topic, _, _ ->
                SearchPage(listOf(stubVideo("rec00000001", "General $topic pick")), null)
            },
        )
        E2eUiHarness.openLibrary(ctx).use { libEnv ->
            E2eUiHarness.SettingsSnapshot.captureAndApply(ctx).use {
                compose.setContent {
                    LowTubeTheme {
                        LowTubeSearchScreen(
                            googleAccountName = "E2E",
                            googleAccountEmail = "e2e@example.com",
                            googleAccountMessage = "",
                            googleSignInBusy = false,
                            youtubeSyncBusy = false,
                            youtubeSyncMessage = "",
                            onRequestYouTubeHomePage = { _, cb ->
                                cb(Result.success(SearchPage(listOf(stubVideo("pers0000001", "Personalized Feed Video")), null)))
                            },
                            onGoogleSignIn = {},
                            onGoogleSignOut = {},
                            onSyncYouTubeSubscriptions = {},
                            onOpenSettings = {},
                            onOpenLibrary = {},
                            selectedTab = "home",
                            onSelectedTabChanged = {},
                            miniPlayerVideo = null,
                            onOpenMiniPlayer = {},
                            onOpenQueue = {},
                            onOpenDownloads = {},
                            onPlay = {},
                            onPlayShorts = { _, _, _, _, _, _, _ -> },
                            onAddToQueue = {},
                            onResolveDownloadOptions = { _, _, cb -> cb(Result.success(emptyList())) },
                            onDownload = { _, _ -> },
                            onSaveVideo = {},
                            onSaveToPlaylist = { _, _ -> },
                            localPlaylists = emptyList(),
                            channelBrowseRequest = null,
                            onChannelBrowseConsumed = {},
                            onToggleFollow = { false },
                            isFollowing = { false },
                            discoveryTopic = "science and technology",
                            discoveryLanguage = "any",
                            libraryRepository = libEnv.repository,
                            libraryRevision = 0,
                            onAddChannel = {},
                            onBrowseChannel = {},
                            viewModel = viewModel,
                        )
                    }
                }
                E2eUiHarness.waitForText(compose, "Personalized Feed Video")
                compose.onNodeWithText(ctx.getString(R.string.feed_topic_for_you)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.feed_topic_music)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.feed_topic_gaming)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.feed_topic_news)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.feed_topic_sports)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_all)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_videos)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_shorts)).assertExists()
                compose.onNodeWithText(ctx.getString(R.string.filter_live)).assertExists()
            }
        }
    }

    @Test
    fun t2_f04_e02_homeFallback() {
        val ctx = compose.activity
        val viewModel = SearchViewModel(
            stubRepo { _, _, _, _ ->
                SearchPage(listOf(stubVideo("fb000000001", "General Fallback Pick")), null)
            },
        )
        E2eUiHarness.openLibrary(ctx).use { libEnv ->
            E2eUiHarness.SettingsSnapshot.captureAndApply(ctx).use {
                compose.setContent {
                    LowTubeTheme {
                        LowTubeSearchScreen(
                            googleAccountName = "E2E",
                            googleAccountEmail = "e2e@example.com",
                            googleAccountMessage = "",
                            googleSignInBusy = false,
                            youtubeSyncBusy = false,
                            youtubeSyncMessage = "",
                            onRequestYouTubeHomePage = { _, cb ->
                                cb(Result.failure(IOException("Private home unavailable")))
                            },
                            onGoogleSignIn = {},
                            onGoogleSignOut = {},
                            onSyncYouTubeSubscriptions = {},
                            onOpenSettings = {},
                            onOpenLibrary = {},
                            selectedTab = "home",
                            onSelectedTabChanged = {},
                            miniPlayerVideo = null,
                            onOpenMiniPlayer = {},
                            onOpenQueue = {},
                            onOpenDownloads = {},
                            onPlay = {},
                            onPlayShorts = { _, _, _, _, _, _, _ -> },
                            onAddToQueue = {},
                            onResolveDownloadOptions = { _, _, cb -> cb(Result.success(emptyList())) },
                            onDownload = { _, _ -> },
                            onSaveVideo = {},
                            onSaveToPlaylist = { _, _ -> },
                            localPlaylists = emptyList(),
                            channelBrowseRequest = null,
                            onChannelBrowseConsumed = {},
                            onToggleFollow = { false },
                            isFollowing = { false },
                            discoveryTopic = "science and technology",
                            discoveryLanguage = "any",
                            libraryRepository = libEnv.repository,
                            libraryRevision = 0,
                            onAddChannel = {},
                            onBrowseChannel = {},
                            viewModel = viewModel,
                        )
                    }
                }
                E2eUiHarness.waitForText(compose, "General Fallback Pick")
                E2eUiHarness.waitForText(compose, ctx.getString(R.string.recommendations_general_fallback))
            }
        }
    }

    @Test
    fun t1_f05_subsFilterAndManage() {
        val ctx = compose.activity
        val ch1 = "UC" + "a".repeat(22)
        val ch2 = "UC" + "b".repeat(22)
        val addedChannels = mutableListOf<String>()
        var playedId = ""
        E2eUiHarness.openLibrary(ctx).use { libEnv ->
            val repo = libEnv.repository
            repo.follow(ch1, "Astro Lab", "https://www.youtube.com/channel/$ch1")
            repo.follow(ch2, "Sound Craft", "https://www.youtube.com/channel/$ch2")
            repo.setChannelCategory(ch1, "Physics")
            repo.replaceChannelFeed(
                ch1,
                listOf(stubVideo("astro000001", "Nebula Imaging", "Astro Lab", ch1, kind = "video")),
                1L,
            )
            repo.replaceChannelFeed(
                ch2,
                listOf(stubVideo("sound000001", "Synth Short", "Sound Craft", ch2, kind = "shorts")),
                2L,
            )

            compose.setContent {
                LowTubeTheme {
                    SubscriptionsTab(
                        repository = repo,
                        accountEmail = "",
                        refreshRevision = 0,
                        youtubeSyncBusy = false,
                        youtubeSyncMessage = "",
                        onSyncYouTubeSubscriptions = {},
                        onOpenProfile = {},
                        onOpenSearch = {},
                        onAddChannel = { addedChannels.add(it) },
                        onBrowseChannel = {},
                        onPlay = { playedId = it.id },
                    )
                }
            }
            E2eUiHarness.waitForText(compose, "Nebula Imaging")
            E2eUiHarness.waitForText(compose, "Synth Short")

            compose.onNodeWithTag(SUBSCRIPTIONS_CATEGORY_FILTER_TEST_TAG).assertExists()
            compose.onNodeWithTag(SUBSCRIPTIONS_CHANNEL_FILTER_TEST_TAG).assertExists()
            compose.onNodeWithText("Physics", useUnmergedTree = true).performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Nebula Imaging").assertExists()
            assertTrue(compose.onAllNodesWithText("Synth Short").fetchSemanticsNodes().isEmpty())

            compose.onNodeWithText("Nebula Imaging").performClick()
            assertEquals("astro000001", playedId)

            compose.onNodeWithText(ctx.getString(R.string.add_channel)).performClick()
            compose.onNodeWithText(ctx.getString(R.string.channel_url_or_handle)).performTextInput("@NewScience")
            compose.onNode(
                hasAnyAncestor(isDialog()) and
                    hasText(ctx.getString(R.string.add_channel)) and
                    hasClickAction(),
            ).performClick()
            assertEquals(listOf("@NewScience"), addedChannels)
        }
    }

    @Test
    fun t1_f06_channelHeaderAndTabs() {
        val ctx = compose.activity
        var following by mutableStateOf(false)
        compose.setContent {
            LowTubeTheme {
                ChannelHeaderCard(
                    header = ChannelHeader(
                        channelId = "UC1234567890123456789012",
                        title = "Deep Science",
                        subscriberCountText = "900K subscribers",
                        description = "Experiments and engineering.",
                    ),
                    isFollowing = following,
                    onToggleFollow = { following = !following },
                )
            }
        }
        compose.onNodeWithTag(CHANNEL_HEADER_TEST_TAG).assertExists()
        compose.onNodeWithText("Deep Science").assertExists()
        compose.onNodeWithText("900K subscribers").assertExists()
        compose.onNodeWithText(ctx.getString(R.string.follow)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(ctx.getString(R.string.followed)).assertExists()

        val base = "https://www.youtube.com/channel/UC1234567890123456789012"
        assertEquals("shorts", channelBrowseTab("$base/shorts")?.kind)
        assertEquals("live", channelBrowseTab("$base/streams")?.kind)
        assertEquals("playlist", channelBrowseTab("$base/playlists")?.kind)
        assertEquals("$base/videos", channelBrowseUrl(base, "video"))
        assertEquals("$base/shorts", channelBrowseUrl(base, "shorts"))
        assertEquals("$base/streams", channelBrowseUrl(base, "live"))
        assertEquals("$base/playlists", channelBrowseUrl(base, "playlist"))
        assertNull(channelBrowseUrl("https://evil.example/channel/UC1234567890123456789012"))
    }

    @Test
    fun t1_f07_videoCardAndE05() {
        val ctx = compose.activity
        var queued = false
        var saved = false
        var shared = false
        var channelClicks = 0
        var unavailableClicked = false
        val normal = stubVideo("vc000000001", "Card Normal", kind = "video", duration = "12:34")
        val unavailable = stubVideo("vc000000002", "Deleted Video", kind = "unavailable")

        compose.setContent {
            LowTubeTheme {
                androidx.compose.foundation.layout.Column {
                    VideoCard(
                        item = normal,
                        isFollowing = false,
                        onQueue = { queued = true },
                        onDownload = {},
                        onSave = { saved = true },
                        onToggleFollow = { true },
                        onChannelClick = { channelClicks++ },
                        onShare = { shared = true },
                        onClick = {},
                    )
                    VideoCard(
                        item = unavailable,
                        isFollowing = false,
                        onQueue = { unavailableClicked = true },
                        onDownload = {},
                        onSave = {},
                        onToggleFollow = { false },
                        onChannelClick = {},
                        onShare = {},
                        onClick = { unavailableClicked = true },
                    )
                }
            }
        }
        compose.onNodeWithText("12:34").assertExists()
        compose.onNodeWithText(ctx.getString(R.string.video_unavailable)).assertExists()

        // E05: clicking unavailable card must not trigger onClick
        compose.onNodeWithText("Deleted Video").performClick()
        assertFalse(unavailableClicked)

        // Overflow actions on normal card
        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(ctx.getString(R.string.more_actions)),
            ),
        )[0].performClick()
        compose.onNodeWithText(ctx.getString(R.string.add_to_queue)).performClick()
        assertTrue(queued)

        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(ctx.getString(R.string.more_actions)),
            ),
        )[0].performClick()
        compose.onNodeWithText(ctx.getString(R.string.copy_url)).performClick()
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(normal.url, clipboard.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString())

        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(ctx.getString(R.string.more_actions)),
            ),
        )[0].performClick()
        compose.onNodeWithText(ctx.getString(R.string.save_for_later)).performClick()
        assertTrue(saved)

        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(ctx.getString(R.string.more_actions)),
            ),
        )[0].performClick()
        compose.onNodeWithText(ctx.getString(R.string.share_link)).performClick()
        assertTrue(shared)

        compose.onAllNodesWithText(normal.channel)[0].performClick()
        assertEquals(1, channelClicks)

        // E05: unavailable card overflow hides add_to_queue / save_for_later
        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(ctx.getString(R.string.more_actions)),
            ),
        )[1].performClick()
        compose.onNodeWithText(ctx.getString(R.string.add_to_queue)).assertDoesNotExist()
        compose.onNodeWithText(ctx.getString(R.string.save_for_later)).assertDoesNotExist()
    }

    @Test
    fun t1_f19_localeThemeAndNoEq() {
        val ctx = compose.activity
        val previousLocale = Locale.getDefault()
        E2eUiHarness.SettingsSnapshot.captureAndApply(ctx).use {
            try {
                val expectedByLang = mapOf(
                    "en" to "For you",
                    "uk" to "Для вас",
                    "ru" to "Для вас",
                )
                expectedByLang.forEach { (lang, expected) ->
                    AppLocale.setLanguage(ctx, lang)
                    val wrapped = AppLocale.wrap(ctx)
                    assertEquals(expected, wrapped.getString(R.string.recommendations_tab))
                    assertTrue(wrapped.getString(R.string.video_unavailable).isNotBlank())
                }

                var darkPrimary: Color? = null
                var darkBg: Color? = null
                var lightPrimary: Color? = null
                var lightBg: Color? = null
                var darkMode by mutableStateOf(true)
                compose.setContent {
                    LowTubeTheme(darkTheme = darkMode) {
                        if (darkMode) {
                            darkPrimary = MaterialTheme.colorScheme.primary
                            darkBg = MaterialTheme.colorScheme.background
                        } else {
                            lightPrimary = MaterialTheme.colorScheme.primary
                            lightBg = MaterialTheme.colorScheme.background
                        }
                        FirstRunSetupScreen(
                            language = "en",
                            uiScale = 1.0f,
                            darkTheme = darkMode,
                            playbackPreferences = PlaybackStreamPreferences(),
                            downloadPreferences = DownloadStreamPreferences(),
                            onPreviewUiScale = {},
                            onApply = {},
                            onSkip = {},
                        )
                    }
                }
                compose.waitForIdle()
                assertEquals(Color(0xFFFF3040), darkPrimary)
                assertEquals(Color(0xFF0F0F0F), darkBg)
                E2eUiHarness.assertNoEqualizerUi(compose)

                darkMode = false
                compose.waitForIdle()
                assertEquals(Color(0xFFCC0000), lightPrimary)
                assertEquals(Color(0xFFFFFFFF), lightBg)
                assertTrue(lightBg != null && lightBg != darkBg)
                E2eUiHarness.assertNoEqualizerUi(compose)
            } finally {
                Locale.setDefault(previousLocale)
            }
        }
    }

    @Test
    fun t1_f06_channelScreenTabs() {
        val ctx = compose.activity
        val longDesc = "Channel E2E description " + "L".repeat(600)
        val vm = ChannelViewModel(
            object : InnerTubeSearchRepository(context = null) {
                override suspend fun loadChannelTab(
                    input: String,
                    tab: ChannelTabKind?,
                    tabEndpoint: ChannelTabEndpoint?,
                    continuation: String?,
                    language: String,
                ): ChannelBrowsePage {
                    val active = tab ?: ChannelTabKind.HOME
                    return ChannelBrowsePage(
                        channelId = "UC1234567890123456789012",
                        canonicalUrl = "https://www.youtube.com/@e2ech",
                        header = ChannelHeader("UC1234567890123456789012", "E2E Channel", subscriberCountText = "99K"),
                        activeTab = active,
                        tabs = emptyList(),
                        items = emptyList(),
                        about = if (active == ChannelTabKind.ABOUT) ChannelAboutInfo(description = longDesc, country = "Ukraine") else null,
                    )
                }
            },
        )
        compose.setContent {
            LowTubeTheme {
                ChannelScreen(channelUrl = "https://www.youtube.com/@e2ech", viewModel = vm)
            }
        }
        compose.onNodeWithTag(CHANNEL_HEADER_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.channel_tab_about)).performScrollTo().performClick()
        compose.onNodeWithText(longDesc).assertExists()
        E2eUiHarness.assertNoEqualizerUi(compose)
    }

    @Test
    fun t1_f14_miniPlayerHost() {
        val sample = VideoItem("miniE2e0001", "Host E2E Video", channel = "E2E", url = "https://www.youtube.com/watch?v=miniE2e0001")
        var currentRoute by mutableStateOf<Any>(Channel("https://www.youtube.com/@e2ech"))
        compose.setContent {
            LowTubeTheme {
                MiniPlayerHost(
                    activeVideo = sample.takeIf { currentRoute != Player },
                    dockAboveMainBottomBar = false,
                    mainBottomBarHeight = androidx.compose.ui.unit.Dp.Hairline,
                    miniPlayerSlot = { video, mod -> MiniPlayerBar(video = video, onOpenPlayer = {}, modifier = mod) },
                ) {
                    androidx.compose.material3.Text("HostBody")
                }
            }
        }
        compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertIsDisplayed()
        currentRoute = Player
        compose.waitForIdle()
        compose.onNodeWithTag(MINI_PLAYER_CLOSE_TEST_TAG).assertDoesNotExist()
    }
}

@RunWith(AndroidJUnit4::class)
class E2eMainIntentUiTest {
    private var server: E2eUiHarness.UiLoopbackServer? = null
    private var settingsSnapshot: E2eUiHarness.SettingsSnapshot? = null
    private var sessionSnapshot: E2eUiHarness.PlaybackSessionSnapshot? = null

    private val prepRule = object : TestWatcher() {
        override fun starting(description: Description) {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val srv = E2eUiHarness.UiLoopbackServer().also { server = it }
            AccountSessionDependencies.testOverride = mainTestAccountDeps(srv)
            settingsSnapshot = E2eUiHarness.SettingsSnapshot.captureAndApply(ctx) {
                putBoolean("first_run_complete", true)
            }
            sessionSnapshot = E2eUiHarness.PlaybackSessionSnapshot.captureAndClear(ctx)
        }

        override fun finished(description: Description) {
            AccountSessionDependencies.testOverride = null
            runCatching { sessionSnapshot?.close() }
            runCatching { settingsSnapshot?.close() }
            runCatching { server?.close() }
            sessionSnapshot = null
            settingsSnapshot = null
            server = null
        }
    }

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(prepRule).around(compose)

    @Test
    fun t2_f01_externalIntents() {
        val ctx = compose.activity
        val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.waitForIdle()

        val malicious = listOf(
            "https://evil-youtube.com/watch?v=dQw4w9WgXcQ",
            "https://user@youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com:8443/watch?v=dQw4w9WgXcQ",
            "javascript:alert(1)",
        )
        ctx.runOnUiThread {
            malicious.forEach { bad ->
                ctx.acceptExternalYoutubeIntent(Intent(Intent.ACTION_VIEW, Uri.parse(bad)))
            }
        }
        compose.waitForIdle()
        malicious.forEach { bad ->
            assertTrue(
                "Malicious URL must be rejected: $bad",
                compose.onAllNodesWithText(bad).fetchSemanticsNodes().isEmpty(),
            )
        }
        compose.onNode(hasText(ctx.getString(R.string.recommendations_tab)) and tabRole).assertIsSelected()

        val validPlaylist = "https://www.youtube.com/playlist?list=PL12345678901234567890"
        ctx.runOnUiThread {
            ctx.acceptExternalYoutubeIntent(Intent(Intent.ACTION_VIEW, Uri.parse(validPlaylist)))
        }
        E2eUiHarness.waitForText(compose, validPlaylist, timeoutMs = 10_000L)
        compose.onNode(hasText(ctx.getString(R.string.recommendations_tab)) and tabRole).assertIsSelected()
        compose.onNodeWithText(ctx.getString(R.string.add_playlist_to_queue_action)).assertExists()

        val sharedWatch = "https://youtu.be/aqz-KE-bpKQ"
        ctx.runOnUiThread {
            ctx.acceptExternalYoutubeIntent(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Watch $sharedWatch")
                },
            )
        }
        E2eUiHarness.waitForText(compose, sharedWatch, timeoutMs = 10_000L)
        compose.onNode(hasText(ctx.getString(R.string.recommendations_tab)) and tabRole).assertIsSelected()
        compose.onNodeWithText(ctx.getString(R.string.add_playlist_to_queue_action)).assertDoesNotExist()
    }
}

private fun mainTestAccountDeps(server: E2eUiHarness.UiLoopbackServer): AccountSessionDependencies {
    val gateway = object : GoogleAuthGateway {
        override suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean) =
            GoogleSignInResult.Success(
                GoogleAccountProfile("sub-1", "ui-e2e@example.com", "UI E2E", ""),
            )

        override suspend fun authorizeYouTubeScope(scope: String) = AuthTokenResult.Success("tok-1")
        override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?) =
            AuthTokenResult.Success("tok-1")

        override suspend fun signOut(currentEmail: String?) {}
    }
    val browserStore = object : BrowserSessionStorage {
        var stored: YouTubeBrowserSession? = null
        override fun read(uri: Uri) = stored ?: throw IOException("empty")
        override fun read(file: File) = stored ?: throw IOException("empty")
        override fun save(session: YouTubeBrowserSession) {
            stored = session
        }

        override fun load() = stored
        override fun clear() {
            stored = null
        }
    }
    val msgStore = object : AccountMessageStore {
        var value = ""
        override fun load() = value
        override fun save(message: String) {
            value = message
        }
    }
    val subStore = object : AccountSubscriptionStore {
        override fun replaceYouTubeAccountSubscriptions(
            accountEmail: String,
            subscriptions: List<YouTubeSubscription>,
            syncedAt: Long,
        ) {}

        override fun setYouTubeAccountSubscription(
            accountEmail: String,
            channelId: String,
            title: String,
            subscribed: Boolean,
            syncedAt: Long,
        ) {}

        override fun clearYouTubeAccountSubscriptions(accountEmail: String) {}
    }
    return AccountSessionDependencies(
        authGateway = gateway,
        dataApiRepo = YouTubeDataApiRepository(server.baseUrl()),
        accountHistoryRepo = YouTubeAccountHistoryRepository(server.baseUrl()),
        browserSessionStore = browserStore,
        messageStore = msgStore,
        preferencesStore = InMemoryAccountPreferencesStore(),
        subscriptionStore = subStore,
        googleSignInConfigured = true,
    )
}
