package com.lowtube.android

import android.widget.Toast
import android.Manifest
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.SideEffect
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import androidx.media3.common.Player as Media3Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.lowtube.android.ui.main.LowTubeSearchScreen
import com.lowtube.android.ui.settings.SettingsScreen
import com.lowtube.android.ui.settings.LibraryImportViewModel
import com.lowtube.android.data.AccountOperationKey
import com.lowtube.android.data.AccountSessionController
import com.lowtube.android.data.AccountSessionState
import com.lowtube.android.data.LocalAccountSessionController
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.LocalAudioAvailability
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.PlaybackBufferPreferences
import com.lowtube.android.data.PlaybackSessionStore
import com.lowtube.android.data.DownloadStreamPreferences
import com.lowtube.android.data.UiScaleOptions
import com.lowtube.android.data.DownloadRepository
import com.lowtube.android.data.InnerTubeSearchRepository
import com.lowtube.android.data.LocalSubscriptionFeedRepository
import com.lowtube.android.data.YouTubeAccountHistoryHttpException
import com.lowtube.android.data.SubscriptionFeedRefreshScheduler
import com.lowtube.android.playback.PlaybackService
import com.lowtube.android.downloads.DownloadDestination
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.QueueEntry
import com.lowtube.android.model.DownloadFormatOption
import com.lowtube.android.model.LocalAudioTrack
import com.lowtube.android.model.LocalVideoSource
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.SearchPage
import com.lowtube.android.ui.library.LibraryScreen
import com.lowtube.android.ui.queue.QueueScreen
import com.lowtube.android.ui.downloads.DownloadsScreen
import com.lowtube.android.ui.downloads.DownloadRetryViewModel
import com.lowtube.android.ui.playback.PlaybackScreen
import com.lowtube.android.ui.playback.PRELOADED_QUEUE_ROW_ID_EXTRA
import com.lowtube.android.ui.playback.MAX_SHORTS_SESSION_ITEMS
import com.lowtube.android.ui.playback.loadShortsContinuation
import com.lowtube.android.benchmark.DecoderBenchmarkScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_YOUTUBE_HISTORY_PAGES = 64

@Composable
fun MainNavigation(
    googleAccountName: String = "",
    googleAccountEmail: String = "",
    googleAccountAvatarUrl: String = "",
    googleAccountMessage: String = "",
    youtubeBrowserSessionConnected: Boolean = false,
    googleSignInConfigured: Boolean = false,
    youtubeBrowserLibraryKey: String = "",
    googleSignInBusy: Boolean = false,
    youtubeSyncBusy: Boolean = false,
    onGoogleSignIn: (() -> Unit)? = null,
    onImportYouTubeBrowserSession: () -> Unit = {},
    onGoogleSignOut: () -> Unit = {},
    onRequestYouTubeSync: ((Result<List<YouTubeSubscription>>) -> Unit) -> Unit = { completion ->
        completion(Result.failure(IllegalStateException("YouTube subscription sync is unavailable.")))
    },
    onRequestYouTubePlaylists: ((Result<List<YouTubePlaylist>>) -> Unit) -> Unit = { completion ->
        completion(Result.failure(IllegalStateException("YouTube playlists are unavailable.")))
    },
    onCreateYouTubePlaylist: (String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("YouTube playlist creation is unavailable.")))
    },
    onDeleteYouTubePlaylist: (String, (Result<Unit>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("YouTube playlist deletion is unavailable.")))
    },
    onRenameYouTubePlaylist: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { _, _, completion ->
        completion(Result.failure(IllegalStateException("YouTube playlist renaming is unavailable.")))
    },
    onSetYouTubePlaylistPrivacy: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { _, _, completion ->
        completion(Result.failure(IllegalStateException("YouTube playlist visibility controls are unavailable.")))
    },
    onRemoveYouTubePlaylistItem: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, completion ->
        completion(Result.failure(IllegalStateException("Removing YouTube playlist items is unavailable.")))
    },
    onMoveYouTubePlaylistItem: (String, String, String, Int, (Result<Unit>) -> Unit) -> Unit = { _, _, _, _, completion ->
        completion(Result.failure(IllegalStateException("Reordering YouTube playlist items is unavailable.")))
    },
    onAddYouTubePlaylistItem: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, completion ->
        completion(Result.failure(IllegalStateException("YouTube playlist edits are unavailable.")))
    },
    onRequestYouTubePlaylistVideos: (String, (Result<List<VideoItem>>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("YouTube playlist videos are unavailable.")))
    },
    onRequestYouTubeHistoryPage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("YouTube history is unavailable.")))
    },
    onRequestYouTubeHomePage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("Google account recommendations are unavailable.")))
    },
    onBrowserSessionExpired: (String) -> Unit = {},
    onRequestYouTubeCookieHistoryPage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("Browser session history is unavailable.")))
    },
    onRequestBrowserYouTubeWatchLaterPage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { _, completion ->
        completion(Result.failure(IllegalStateException("Browser session Watch later is unavailable.")))
    },
    onRequestBrowserYouTubeSubscriptions: ((Result<List<YouTubeSubscription>>) -> Unit) -> Unit = { completion ->
        completion(Result.failure(IllegalStateException("Browser session subscriptions are unavailable.")))
    },
    onChangeYouTubeSubscription: (String, Boolean, (Result<Unit>) -> Unit) -> Unit = { _, _, completion ->
        completion(Result.failure(IllegalStateException("YouTube subscription changes are unavailable.")))
    },
    onChangeBrowserYouTubeSubscription: (String, Boolean, String, (Result<Unit>) -> Unit) -> Unit = { _, _, _, completion ->
        completion(Result.failure(IllegalStateException("Browser session subscription changes are unavailable.")))
    },
    onEditBrowserYouTubeWatchLater: (String, String, Boolean, (Result<Unit>) -> Unit) -> Unit = { _, _, _, completion ->
        completion(Result.failure(IllegalStateException("Browser session Watch later actions are unavailable.")))
    },
    onRateBrowserYouTubeVideo: (String, String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, _, completion ->
        completion(Result.failure(IllegalStateException("Browser session video ratings are unavailable.")))
    },
    onRateGoogleYouTubeVideo: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, completion ->
        completion(Result.failure(IllegalStateException("Google account video ratings are unavailable.")))
    },
    onPostGoogleYouTubeComment: (String, String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, _, completion ->
        completion(Result.failure(IllegalStateException("Google account comments are unavailable.")))
    },
    onReplyGoogleYouTubeComment: (String, String, (Result<Unit>) -> Unit) -> Unit = { _, _, completion ->
        completion(Result.failure(IllegalStateException("Google account comment replies are unavailable.")))
    },
    onDarkThemeChanged: (Boolean) -> Unit = {},
    onLanguageChanged: (String) -> Unit = {},
    uiScale: Float = UiScaleOptions.DEFAULT,
    onUiScaleChanged: (Float) -> Unit = {},
    onStartFirstRunSetup: () -> Unit = {},
    onBackHandlerChanged: ((() -> Boolean) -> Unit) = {},
    externalYoutubeUrl: String? = null,
    openDownloadsRequested: Boolean = false,
    onOpenDownloadsConsumed: () -> Unit = {},
    externalYoutubeRequestId: Int = 0,
    onExternalYoutubeUrlConsumed: (Int) -> Unit = {},
    inPictureInPictureMode: Boolean = false,
    onPictureInPictureEligibilityChanged: (Boolean, Boolean) -> Unit = { _, _ -> },
    accountController: AccountSessionController? = LocalAccountSessionController.current,
) {
    val context = LocalContext.current
    val library = remember(context) { LocalLibraryRepository(context.applicationContext) }
    val catalogue = remember(context) { InnerTubeSearchRepository(context.applicationContext) }
    val downloads = remember(context) { DownloadRepository(context) }
    val downloadRetryViewModel: DownloadRetryViewModel = viewModel()
    val retryingDownloadIds by downloadRetryViewModel.retryingIds.collectAsStateWithLifecycle()
    val playbackSessionStore = remember(context) { PlaybackSessionStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val preferences = remember(context) { context.getSharedPreferences("lowtube_settings", android.content.Context.MODE_PRIVATE) }
    val controllerState: AccountSessionState? = accountController?.state?.collectAsStateWithLifecycle()?.value
    val activeAccountName = controllerState?.googleDisplayName ?: googleAccountName
    val activeAccountEmail = controllerState?.googleEmail ?: googleAccountEmail
    val activeAccountAvatarUrl = controllerState?.googlePictureUrl ?: googleAccountAvatarUrl
    val activeAccountMessage = controllerState?.statusNotice ?: googleAccountMessage
    val activeBrowserSessionConnected = controllerState?.browserSessionConnected ?: youtubeBrowserSessionConnected
    val activeGoogleSignInConfigured = controllerState?.googleSignInConfigured ?: googleSignInConfigured
    val activeBrowserLibraryKey = controllerState?.browserLibraryKey ?: youtubeBrowserLibraryKey
    val activeGoogleSignInBusy = controllerState?.googleSignInBusy ?: googleSignInBusy
    val activeOperations = controllerState?.activeOperations ?: if (youtubeSyncBusy) AccountOperationKey.entries.toSet() else emptySet()
    val subscriptionsOpBusy = AccountOperationKey.SUBSCRIPTIONS in activeOperations
    val playlistsOpBusy = AccountOperationKey.PLAYLISTS in activeOperations
    val historyOpBusy = AccountOperationKey.HISTORY in activeOperations
    val watchLaterOpBusy = AccountOperationKey.WATCH_LATER in activeOperations
    val currentGoogleAccountEmail by rememberUpdatedState(activeAccountEmail)
    val currentBrowserSessionConnected by rememberUpdatedState(activeBrowserSessionConnected)
    val youtubeLibraryAccountKey = remember(activeAccountEmail, activeBrowserSessionConnected, activeBrowserLibraryKey) {
        activeAccountEmail.ifBlank { if (activeBrowserSessionConnected) activeBrowserLibraryKey else "" }
    }
    val currentYoutubeLibraryAccountKey by rememberUpdatedState(youtubeLibraryAccountKey)
    val effectiveOnGoogleSignIn: () -> Unit = onGoogleSignIn ?: {
        if (accountController != null) {
            scope.launch { accountController.signInWithGoogle(context) }
        }
    }
    val effectiveOnRequestYouTubeHomePage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { continuation, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.loadPersonalizedHome(continuation, AppLocale.language(context))) }
        } else {
            onRequestYouTubeHomePage(continuation, completion)
        }
    }
    val effectiveOnRequestYouTubePlaylists: ((Result<List<YouTubePlaylist>>) -> Unit) -> Unit = { completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.loadAccountPlaylists(AppLocale.language(context))) }
        } else {
            onRequestYouTubePlaylists(completion)
        }
    }
    val effectiveOnCreateYouTubePlaylist: (String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { title, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.createPlaylist(title)) }
        } else {
            onCreateYouTubePlaylist(title, completion)
        }
    }
    val effectiveOnDeleteYouTubePlaylist: (String, (Result<Unit>) -> Unit) -> Unit = { playlistId, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.deletePlaylist(playlistId)) }
        } else {
            onDeleteYouTubePlaylist(playlistId, completion)
        }
    }
    val effectiveOnRenameYouTubePlaylist: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { playlist, title, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.renamePlaylist(playlist, title)) }
        } else {
            onRenameYouTubePlaylist(playlist, title, completion)
        }
    }
    val effectiveOnSetYouTubePlaylistPrivacy: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { playlist, privacy, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.setPlaylistPrivacy(playlist, privacy)) }
        } else {
            onSetYouTubePlaylistPrivacy(playlist, privacy, completion)
        }
    }
    val effectiveOnRemoveYouTubePlaylistItem: (String, String, (Result<Unit>) -> Unit) -> Unit = { playlistId, itemId, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.removeFromPlaylist(playlistId, itemId)) }
        } else {
            onRemoveYouTubePlaylistItem(playlistId, itemId, completion)
        }
    }
    val effectiveOnMoveYouTubePlaylistItem: (String, String, String, Int, (Result<Unit>) -> Unit) -> Unit = { playlistId, itemId, videoId, newPos, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.movePlaylistItem(playlistId, itemId, videoId, newPos)) }
        } else {
            onMoveYouTubePlaylistItem(playlistId, itemId, videoId, newPos, completion)
        }
    }
    val effectiveOnAddYouTubePlaylistItem: (String, String, (Result<Unit>) -> Unit) -> Unit = { playlistId, videoId, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.addToPlaylist(playlistId, videoId)) }
        } else {
            onAddYouTubePlaylistItem(playlistId, videoId, completion)
        }
    }
    val effectiveOnRequestYouTubePlaylistVideos: (String, (Result<List<VideoItem>>) -> Unit) -> Unit = { playlistId, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.loadPlaylistVideos(playlistId, AppLocale.language(context))) }
        } else {
            onRequestYouTubePlaylistVideos(playlistId, completion)
        }
    }
    val effectiveOnRequestWatchLaterPage: (String?, (Result<SearchPage>) -> Unit) -> Unit = { continuation, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.loadWatchLater(continuation, AppLocale.language(context))) }
        } else {
            onRequestBrowserYouTubeWatchLaterPage(continuation, completion)
        }
    }
    val effectiveOnEditWatchLater: (String, String, Boolean, (Result<Unit>) -> Unit) -> Unit = { videoId, expectedKey, add, completion ->
        if (accountController != null) {
            if (currentYoutubeLibraryAccountKey != expectedKey) {
                completion(Result.failure(IllegalStateException("The imported YouTube session changed. Try again.")))
            } else {
                scope.launch { completion(accountController.editWatchLater(videoId, add, AppLocale.language(context))) }
            }
        } else {
            onEditBrowserYouTubeWatchLater(videoId, expectedKey, add, completion)
        }
    }
    val effectiveOnRateVideo: (String, String, (Result<Unit>) -> Unit) -> Unit = { videoId, rating, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.rateVideo(videoId, rating, AppLocale.language(context))) }
        } else if (activeAccountEmail.isNotBlank()) {
            onRateGoogleYouTubeVideo(videoId, rating, completion)
        } else {
            onRateBrowserYouTubeVideo(videoId, rating, youtubeLibraryAccountKey, completion)
        }
    }
    val effectiveOnPostComment: (String, String, String, (Result<Unit>) -> Unit) -> Unit = { videoId, channelId, text, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.postComment(videoId, channelId, text)) }
        } else {
            onPostGoogleYouTubeComment(videoId, channelId, text, completion)
        }
    }
    val effectiveOnReplyComment: (String, String, (Result<Unit>) -> Unit) -> Unit = { parentId, text, completion ->
        if (accountController != null) {
            scope.launch { completion(accountController.postReply(parentId, text)) }
        } else {
            onReplyGoogleYouTubeComment(parentId, text, completion)
        }
    }
    val effectiveOnBrowserSessionExpired: (String) -> Unit = { expectedKey ->
        if (accountController != null) {
            scope.launch { accountController.expireBrowserSessionIfRejected(expectedKey, com.lowtube.android.data.YouTubeBrowserSessionExpiredException()) }
        } else {
            onBrowserSessionExpired(expectedKey)
        }
    }
    DisposableEffect(library) {
        library.localizeWatchLater(context.getString(R.string.watch_later))
        onDispose { library.close() }
    }
    var libraryRevision by remember(library) { mutableIntStateOf(0) }
    LaunchedEffect(library) {
        SubscriptionFeedRefreshScheduler.refreshUpdates.collect { libraryRevision++ }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, library) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) libraryRevision++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var pendingYouTubeSubscriptionChanges by remember(library) { mutableStateOf(emptyMap<String, Boolean>()) }
    var previousAccountLibraryKey by remember(library) { mutableStateOf(youtubeLibraryAccountKey) }
    LaunchedEffect(library, youtubeLibraryAccountKey) {
        if (!previousAccountLibraryKey.equals(youtubeLibraryAccountKey, ignoreCase = true)) {
            libraryRevision++
        }
        previousAccountLibraryKey = youtubeLibraryAccountKey
    }
    var queueRevision by remember(library) { mutableIntStateOf(0) }
    var expandingQueueRowId by remember(library) { mutableStateOf<Long?>(null) }
    var followedChannels by remember(library) { mutableStateOf(library.localChannels().map { it.id }.toSet()) }
    val youtubeFollowedChannels = remember(library, libraryRevision, youtubeLibraryAccountKey) {
        library.channels(youtubeLibraryAccountKey).filter { it.fromYouTubeAccount }.map { it.id }.toSet()
    }
    val toggleFollowChannel: (VideoItem) -> Boolean = { video ->
        if (activeAccountEmail.isNotBlank()) {
            val channelId = video.channelId
            val pending = pendingYouTubeSubscriptionChanges[channelId]
            if (pending != null) {
                pending || channelId in followedChannels
            } else {
                val current = channelId in youtubeFollowedChannels
                val requested = !current
                pendingYouTubeSubscriptionChanges = pendingYouTubeSubscriptionChanges + (channelId to requested)
                val completeToggle: (Result<Unit>) -> Unit = { result ->
                    result.onSuccess {
                        if (accountController == null) {
                            runCatching {
                                library.setYouTubeAccountSubscription(
                                    activeAccountEmail,
                                    channelId,
                                    video.channel.ifBlank { channelId },
                                    requested,
                                )
                            }
                                .onSuccess { libraryRevision++ }
                                .onFailure { Toast.makeText(context, R.string.youtube_subscription_change_failed, Toast.LENGTH_LONG).show() }
                        } else {
                            libraryRevision++
                        }
                    }.onFailure { failure ->
                        if (failure.message?.contains("cancel", ignoreCase = true) != true) {
                            Toast.makeText(context, R.string.youtube_subscription_change_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                    pendingYouTubeSubscriptionChanges = pendingYouTubeSubscriptionChanges - channelId
                }
                if (accountController != null) {
                    scope.launch {
                        completeToggle(
                            accountController.changeSubscription(
                                channelId = channelId,
                                subscribe = requested,
                                title = video.channel.ifBlank { channelId },
                                language = AppLocale.language(context),
                            ),
                        )
                    }
                } else {
                    onChangeYouTubeSubscription(channelId, requested, completeToggle)
                }
                requested || channelId in followedChannels
            }
        } else if (currentBrowserSessionConnected && currentYoutubeLibraryAccountKey.isNotBlank()) {
            val channelId = video.channelId
            val pending = pendingYouTubeSubscriptionChanges[channelId]
            if (pending != null) {
                pending || channelId in followedChannels
            } else {
                val requested = channelId !in youtubeFollowedChannels
                val owner = currentYoutubeLibraryAccountKey
                pendingYouTubeSubscriptionChanges = pendingYouTubeSubscriptionChanges + (channelId to requested)
                val completeToggle: (Result<Unit>) -> Unit = { result ->
                    result.onSuccess {
                        if (accountController == null) {
                            runCatching {
                                library.setYouTubeAccountSubscription(
                                    owner,
                                    channelId,
                                    video.channel.ifBlank { channelId },
                                    requested,
                                )
                            }
                                .onSuccess { libraryRevision++ }
                                .onFailure { Toast.makeText(context, R.string.youtube_subscription_change_failed, Toast.LENGTH_LONG).show() }
                        } else {
                            libraryRevision++
                        }
                    }.onFailure { failure ->
                        Toast.makeText(context, failure.message ?: context.getString(R.string.youtube_subscription_change_failed), Toast.LENGTH_LONG).show()
                    }
                    pendingYouTubeSubscriptionChanges = pendingYouTubeSubscriptionChanges - channelId
                }
                if (accountController != null) {
                    scope.launch {
                        completeToggle(
                            accountController.changeSubscription(
                                channelId = channelId,
                                subscribe = requested,
                                title = video.channel.ifBlank { channelId },
                                language = AppLocale.language(context),
                            ),
                        )
                    }
                } else {
                    onChangeBrowserYouTubeSubscription(channelId, requested, owner, completeToggle)
                }
                requested || channelId in followedChannels
            }
        } else {
            runCatching {
                val nowFollowing = if (video.channelId in followedChannels) {
                    library.unfollow(video.channelId)
                    followedChannels = followedChannels - video.channelId
                    false
                } else {
                    library.follow(video.channelId, video.channel, "https://www.youtube.com/channel/${video.channelId}")
                    followedChannels = followedChannels + video.channelId
                    true
                }
                libraryRevision++
                nowFollowing
            }.onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                .getOrDefault(video.channelId in followedChannels)
        }
    }
    var youtubeSyncMessage by remember(activeAccountEmail, activeBrowserSessionConnected, activeBrowserLibraryKey) {
        mutableStateOf("")
    }
    var youtubeFeedRefreshBusy by remember(activeAccountEmail, activeBrowserSessionConnected, activeBrowserLibraryKey) {
        mutableStateOf(false)
    }
    var youtubeFeedRefreshJob by remember { mutableStateOf<Job?>(null) }
    var youtubePlaylists by remember { mutableStateOf(emptyList<YouTubePlaylist>()) }
    var youtubePlaylistsMessage by remember { mutableStateOf("") }
    var youtubePlaylistsBusy by remember { mutableStateOf(false) }
    var youtubeHistoryItems by remember { mutableStateOf(emptyList<VideoItem>()) }
    var youtubeHistoryContinuation by remember { mutableStateOf<String?>(null) }
    var youtubeHistoryMessage by remember { mutableStateOf("") }
    var youtubeHistoryBusy by remember { mutableStateOf(false) }
    var youtubeHistoryPageCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(activeAccountEmail, activeBrowserSessionConnected, activeBrowserLibraryKey) {
        youtubeFeedRefreshJob?.cancel()
        youtubeFeedRefreshJob = null
        youtubePlaylists = emptyList()
        youtubePlaylistsMessage = ""
        youtubePlaylistsBusy = false
        youtubeHistoryItems = emptyList()
        youtubeHistoryContinuation = null
        youtubeHistoryMessage = ""
        youtubeHistoryBusy = false
        youtubeHistoryPageCount = 0
    }
    val loadYouTubeHistory: (Boolean) -> Unit = { reload ->
        if (activeAccountEmail.isBlank() && !activeBrowserSessionConnected) {
            youtubeHistoryMessage = context.getString(R.string.youtube_history_sign_in_required)
        } else if (!youtubeHistoryBusy && !historyOpBusy) {
            val continuation = if (reload) null else youtubeHistoryContinuation
            if (reload || continuation != null) {
                val requestedAccount = activeAccountEmail
                val requestedBrowserSession = activeAccountEmail.isBlank() && activeBrowserSessionConnected
                val requestedBrowserLibraryKey = if (requestedBrowserSession) youtubeLibraryAccountKey else ""
                youtubeHistoryBusy = true
                youtubeHistoryMessage = ""
                val requestHistoryPage: (((Result<SearchPage>) -> Unit) -> Unit) = if (accountController != null) {
                    { completion -> scope.launch { completion(accountController.loadHistory(continuation, AppLocale.language(context))) } }
                } else if (requestedBrowserSession) {
                    { completion -> onRequestYouTubeCookieHistoryPage(continuation, completion) }
                } else {
                    { completion -> onRequestYouTubeHistoryPage(continuation, completion) }
                }
                requestHistoryPage { result ->
                    youtubeHistoryBusy = false
                    val sameIdentity = if (requestedBrowserSession) {
                        currentBrowserSessionConnected && currentGoogleAccountEmail.isBlank() &&
                            currentYoutubeLibraryAccountKey == requestedBrowserLibraryKey
                    } else currentGoogleAccountEmail.equals(requestedAccount, ignoreCase = true)
                    if (!sameIdentity) {
                        youtubeHistoryItems = emptyList()
                        youtubeHistoryContinuation = null
                        youtubeHistoryMessage = ""
                        youtubeHistoryPageCount = 0
                    } else {
                        result.onSuccess { page ->
                            youtubeHistoryItems = if (continuation == null) page.items else
                                (youtubeHistoryItems + page.items).distinctBy { it.kind + ":" + it.id }
                            youtubeHistoryContinuation = page.continuation
                            youtubeHistoryPageCount = if (continuation == null) 1 else youtubeHistoryPageCount + 1
                            youtubeHistoryMessage = if (youtubeHistoryItems.isEmpty()) {
                                context.getString(R.string.youtube_history_empty)
                            } else {
                                context.getString(R.string.youtube_history_loaded, youtubeHistoryItems.size)
                            }
                        }.onFailure { failure ->
                            val message = when ((failure as? YouTubeAccountHistoryHttpException)?.statusCode) {
                                400, 401, 403 -> R.string.youtube_history_authorization_failed
                                429, 503 -> R.string.youtube_history_rate_limited
                                else -> R.string.youtube_history_failed
                            }
                            youtubeHistoryMessage = context.getString(message)
                        }
                    }
                }
            }
        }
    }
    val restoredPlaybackSession = remember(library, playbackSessionStore) {
        playbackSessionStore.load()?.let { session ->
            val stillQueued = session.queueRowId?.let { rowId -> library.queue().any { it.rowId == rowId } } == true
            session.copy(queueRowId = session.queueRowId.takeIf { stillQueued })
        }
    }
    var selectedVideo by rememberSaveable(stateSaver = videoItemSaver) { mutableStateOf(restoredPlaybackSession?.video) }
    var shortsSession by remember { mutableStateOf(emptyList<VideoItem>()) }
    var shortsSessionIndex by remember { mutableIntStateOf(-1) }
    var shortsContinuation by remember { mutableStateOf<String?>(null) }
    var shortsIsHome by remember { mutableStateOf(false) }
    var homeUsingPersonalizedSource by remember { mutableStateOf(false) }
    val currentHomeUsingPersonalizedSource by rememberUpdatedState(homeUsingPersonalizedSource)
    var shortsUsePersonalizedHome by remember { mutableStateOf(false) }
    var shortsHomeAccountKey by remember { mutableStateOf("") }
    var shortsQuery by remember { mutableStateOf("") }
    var shortsHomeTopic by remember { mutableStateOf("science and technology") }
    var shortsDiscoveryLanguage by remember { mutableStateOf("any") }
    var shortsLoadingMore by remember { mutableStateOf(false) }
    var shortsLoadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var shortsGeneration by remember { mutableIntStateOf(0) }
    var selectedLocalAudio by rememberSaveable(stateSaver = localAudioTrackSaver) {
        mutableStateOf(restoredPlaybackSession?.localAudioTrack)
    }
    var selectedLocalVideoSource by remember { mutableStateOf(restoredPlaybackSession?.localVideoSource) }
    var selectedQueueRowId by rememberSaveable { mutableStateOf(restoredPlaybackSession?.queueRowId) }
    var playbackRequestId by rememberSaveable { mutableLongStateOf(0L) }
    var advancingQueue by remember { mutableStateOf(false) }
    var pendingDownload by remember { mutableStateOf<VideoItem?>(null) }
    var pendingDownloadOption by remember { mutableStateOf<DownloadFormatOption?>(null) }
    var browseChannelRequest by remember { mutableStateOf<String?>(null) }
    var discoveryTopic by remember(context) { mutableStateOf(preferences.getString("discovery_topic", "science and technology") ?: "science and technology") }
    var discoveryLanguage by remember(context) { mutableStateOf(preferences.getString("discovery_language", "any") ?: "any") }
    var playbackPreferences by remember(context) {
        val preferences = context.getSharedPreferences("lowtube_settings", android.content.Context.MODE_PRIVATE)
        mutableStateOf(
            PlaybackStreamPreferences(
                maxHeight = preferences.getInt("playback_height", 720),
                h264Only = preferences.getBoolean("playback_h264", true),
                fps30Only = preferences.getBoolean("playback_fps30", true),
                audioOnly = preferences.getBoolean("playback_audio_only", false),
                decoderMode = com.lowtube.android.data.PlaybackDecoderMode.fromStoredValue(
                    preferences.getString("playback_decoder_mode", "auto"),
                ),
            ),
        )
    }
    var playbackBufferPreferences by remember(context) {
        mutableStateOf(
            PlaybackBufferPreferences.fromStoredValues(
                maximumSeconds = preferences.getInt("playback_buffer_seconds", PlaybackBufferPreferences.DEFAULT_MAXIMUM_SECONDS),
                memoryLimitMiB = preferences.getInt("playback_buffer_mib", PlaybackBufferPreferences.DEFAULT_MEMORY_LIMIT_MIB),
                backBufferMiB = preferences.getInt("playback_back_buffer_mib", PlaybackBufferPreferences.DEFAULT_BACK_BUFFER_MIB),
                startupSeconds = preferences.getInt("playback_start_buffer_seconds", PlaybackBufferPreferences.DEFAULT_STARTUP_SECONDS),
            ),
        )
    }
    var downloadPreferences by remember(context) {
        mutableStateOf(
            DownloadStreamPreferences(
                maxHeight = preferences.getInt("download_height", 720),
                h264Only = preferences.getBoolean("download_h264", true),
                fps30Only = preferences.getBoolean("download_fps30", false),
                limitKiB = preferences.getInt("download_limit_kib", 0),
                audioBitrateKbps = preferences.getInt("download_audio_bitrate", DownloadStreamPreferences.DEFAULT_AUDIO_BITRATE_KBPS),
            ),
        )
    }
    var playbackSpeed by remember(context) {
        mutableStateOf(
            context.getSharedPreferences("lowtube_settings", android.content.Context.MODE_PRIVATE)
                .getFloat("playback_speed", 1f).coerceIn(0.25f, 2f),
        )
    }
    var resumePlayback by remember(context) { mutableStateOf(preferences.getBoolean("resume_playback", true)) }
    var autoRecover by remember(context) { mutableStateOf(preferences.getBoolean("auto_recover", true)) }
    var autoNext by remember(context) { mutableStateOf(preferences.getBoolean("playback_auto_next", true)) }
    var preloadNext by remember(context) { mutableStateOf(preferences.getBoolean("playback_preload_next", true)) }
    var feedRefreshPreset by remember(context) { mutableIntStateOf(preferences.getInt("feed_refresh_preset", 1).coerceIn(0, 2)) }
    var pageSize by remember(context) { mutableIntStateOf(preferences.getInt("page_size", 25).coerceIn(1, 250)) }
    LaunchedEffect(selectedVideo, selectedQueueRowId, selectedLocalAudio, selectedLocalVideoSource) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            playbackSessionStore.save(selectedVideo, selectedQueueRowId, selectedLocalAudio, selectedLocalVideoSource)
        }
    }
    LaunchedEffect(library, libraryRevision, feedRefreshPreset) {
        val hasSubscriptions = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            library.hasAnySubscriptions()
        }
        SubscriptionFeedRefreshScheduler.synchronize(context.applicationContext, feedRefreshPreset, hasSubscriptions)
    }
    var mainTab by rememberSaveable { mutableStateOf("home") }
    var returnMainTab by rememberSaveable { mutableStateOf("home") }
    val hasQueuedItems = remember(library, queueRevision) { library.queue().isNotEmpty() }
    val queueHeadRowId = remember(library, queueRevision) { library.queue().firstOrNull()?.rowId }
    val peekNextQueueEntry: suspend () -> QueueEntry? = peek@{
        var expandedPages = 0
        while (expandedPages < 3) {
            val next = library.queue().firstOrNull() ?: return@peek null
            if (next.video.kind != "playlist") return@peek next
            val page = catalogue.search(
                next.video.url,
                continuation = next.continuation.ifBlank { null },
                language = AppLocale.language(context),
            )
            library.expandQueuedPlaylist(next.rowId, page.items, page.continuation)
            queueRevision++
            expandedPages++
        }
        library.queue().firstOrNull()?.takeIf { it.video.kind != "playlist" }
    }
    val backStack = rememberNavBackStack(Main)
    val advanceQueuedPlayback: () -> Unit = advance@{
        if (advancingQueue) return@advance
        advancingQueue = true
        scope.launch {
            try {
                var expandedPages = 0
                while (expandedPages < 3) {
                    val next = library.queue().firstOrNull() ?: break
                    if (next.video.kind == "playlist") {
                        val page = catalogue.search(
                            next.video.url,
                            continuation = next.continuation.ifBlank { null },
                            language = AppLocale.language(context),
                        )
                        library.expandQueuedPlaylist(next.rowId, page.items, page.continuation)
                        queueRevision++
                        expandedPages++
                        continue
                    }
                    selectedQueueRowId = next.rowId
                    selectedLocalAudio = null
                    selectedLocalVideoSource = null
                    selectedVideo = next.video
                    playbackRequestId++
                    break
                }
            } catch (failure: Exception) {
                Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
            } finally {
                advancingQueue = false
            }
        }
    }
    val sessionControllerFuture = remember(context, selectedVideo != null) {
        if (selectedVideo == null) null else MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        ).buildAsync()
    }
    DisposableEffect(sessionControllerFuture) {
        val activeFuture = sessionControllerFuture ?: return@DisposableEffect onDispose { }
        var connectedController: MediaController? = null
        var queueTransitionListener: Media3Player.Listener? = null
        activeFuture.addListener(
            {
                val activeController = runCatching { activeFuture.get() }.getOrNull() ?: return@addListener
                connectedController = activeController
                val listener = object : Media3Player.Listener {
                    override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                        val item = mediaItem ?: return
                        // Capture controller state on its application looper before launching IO work.
                        if (activeController.currentMediaItem?.mediaId != item.mediaId) return
                        val rowId = item.mediaMetadata.extras?.getLong(PRELOADED_QUEUE_ROW_ID_EXTRA, 0L) ?: 0L
                        if (rowId <= 0L) return
                        scope.launch {
                            val queuedEntry = withContext(Dispatchers.IO) {
                                library.queue().firstOrNull { it.rowId == rowId && it.video.id == item.mediaId }
                            } ?: return@launch
                            val removed = withContext(Dispatchers.IO) { library.removeQueueEntry(rowId) }
                            if (!removed) return@launch
                            shortsSession = emptyList()
                            shortsSessionIndex = -1
                            selectedQueueRowId = null
                            selectedLocalAudio = null
                            selectedLocalVideoSource = null
                            selectedVideo = queuedEntry.video
                            queueRevision++
                        }
                    }
                }
                queueTransitionListener = listener
                activeController.addListener(listener)
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            queueTransitionListener?.let { connectedController?.removeListener(it) }
            MediaController.releaseFuture(activeFuture)
        }
    }
    val startDownload: (VideoItem, DownloadFormatOption) -> Unit = { video, option ->
        scope.launch {
            runCatching { downloads.enqueue(video, option) }
                .onSuccess { Toast.makeText(context, R.string.download_started, Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.download_failed), Toast.LENGTH_LONG).show() }
        }
    }
    val storagePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        val video = pendingDownload
        val option = pendingDownloadOption
        pendingDownload = null
        pendingDownloadOption = null
        val granted = permissions[Manifest.permission.READ_EXTERNAL_STORAGE] == true &&
            permissions[Manifest.permission.WRITE_EXTERNAL_STORAGE] == true
        if (granted && video != null && option != null) startDownload(video, option)
        else if (!granted) Toast.makeText(context, R.string.storage_permission_required, Toast.LENGTH_LONG).show()
    }
    val beginDownload: (VideoItem, DownloadFormatOption) -> Unit = { video, option ->
        val needsLegacyStoragePermissions = Build.VERSION.SDK_INT <= 28 &&
            DownloadDestination.selectedTreeUri(context) == null && (
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            )
        if (needsLegacyStoragePermissions) {
            pendingDownload = video
            pendingDownloadOption = option
            storagePermissionLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        } else startDownload(video, option)
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val video = pendingDownload
        val option = pendingDownloadOption
        pendingDownload = null
        pendingDownloadOption = null
        if (!granted) Toast.makeText(context, R.string.download_notifications_disabled, Toast.LENGTH_LONG).show()
        if (video != null && option != null) beginDownload(video, option)
    }
    val requestDownload: (VideoItem, DownloadFormatOption) -> Unit = { video, option ->
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownload = video
            pendingDownloadOption = option
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else beginDownload(video, option)
    }
    val localAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        var added = 0
        var skipped = 0
        for (uri in uris.distinct()) {
            val metadata = readPickedAudioMetadata(context, uri)
            if (metadata == null) {
                skipped++
                continue
            }
            val alreadyPersisted = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
            val canPersist = alreadyPersisted || runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            }.getOrDefault(false)
            if (!canPersist) {
                skipped++
                continue
            }
            val saved = runCatching { library.saveLocalAudioTrack(uri.toString(), metadata.title, metadata.mimeType) }.getOrDefault(false)
            if (saved) added++ else {
                skipped++
                if (!alreadyPersisted) runCatching {
                    context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }
        if (added > 0) libraryRevision++
        Toast.makeText(context, context.getString(R.string.audio_import_result, added, skipped), Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(openDownloadsRequested) {
        if (openDownloadsRequested) {
            if (backStack.lastOrNull() != Downloads) backStack.add(Downloads)
            onOpenDownloadsConsumed()
        }
    }
    val libraryImport = viewModel<LibraryImportViewModel>()
    val popBackStackEntry: () -> Unit = {
        val removed = backStack.removeLastOrNull()
        if (removed == Settings) libraryImport.clear()
        if (removed == Player) {
            // Playback persists watch progress while it is disposed. Refresh the library
            // after this navigation turn so the History screen reads the saved row.
            scope.launch {
                kotlinx.coroutines.yield()
                libraryRevision++
            }
        }
    }
    LaunchedEffect(externalYoutubeRequestId, externalYoutubeUrl) {
        val url = externalYoutubeUrl?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        while (backStack.size > 1) popBackStackEntry()
        mainTab = "search"
        browseChannelRequest = url
        onExternalYoutubeUrlConsumed(externalYoutubeRequestId)
    }
    val navigateBack: () -> Unit = {
        if (backStack.size > 1) {
            popBackStackEntry()
            if (backStack.lastOrNull() == Main && mainTab in setOf("settings", "library")) {
                mainTab = returnMainTab
            }
        }
    }
    SideEffect {
        onBackHandlerChanged {
            if (backStack.size > 1) { navigateBack(); true } else false
        }
    }
    val localPlaylists = remember(library, libraryRevision, backStack.size) { library.playlists() }
    val loadYouTubePlaylists: () -> Unit = {
        if (!youtubePlaylistsBusy && !playlistsOpBusy) {
            val requestedEmail = activeAccountEmail
            val requestedBrowserSession = activeAccountEmail.isBlank() && activeBrowserSessionConnected
            val requestedBrowserLibraryKey = if (requestedBrowserSession) youtubeLibraryAccountKey else ""
            youtubePlaylistsBusy = true
            youtubePlaylistsMessage = ""
            effectiveOnRequestYouTubePlaylists { result ->
                youtubePlaylistsBusy = false
                val sameIdentity = if (requestedBrowserSession) {
                    currentBrowserSessionConnected && currentGoogleAccountEmail.isBlank() &&
                        currentYoutubeLibraryAccountKey == requestedBrowserLibraryKey
                } else currentGoogleAccountEmail.equals(requestedEmail, ignoreCase = true)
                if (sameIdentity) {
                    result.onSuccess { playlists ->
                        youtubePlaylists = playlists
                        youtubePlaylistsMessage = context.getString(R.string.youtube_playlists_loaded, playlists.size)
                    }.onFailure { failure ->
                        youtubePlaylistsMessage = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                    }
                } else {
                    youtubePlaylists = emptyList()
                    youtubePlaylistsMessage = context.getString(R.string.youtube_playlists_failed)
                }
            }
        }
    }
    val createYouTubePlaylist: (String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { title, completion ->
        if (activeAccountEmail.isBlank() || youtubePlaylistsBusy || playlistsOpBusy) {
            completion(Result.failure(IllegalStateException("Sign in with Google and wait for current YouTube account requests to finish.")))
        } else {
            val requestedEmail = activeAccountEmail
            youtubePlaylistsBusy = true
            youtubePlaylistsMessage = ""
            effectiveOnCreateYouTubePlaylist(title) { result ->
                youtubePlaylistsBusy = false
                if (currentGoogleAccountEmail.equals(requestedEmail, ignoreCase = true)) {
                    result.onSuccess { playlist ->
                        youtubePlaylists = (youtubePlaylists + playlist).distinctBy { it.id }
                        youtubePlaylistsMessage = context.getString(R.string.youtube_playlist_created, playlist.title)
                        completion(Result.success(playlist))
                    }.onFailure { failure ->
                        youtubePlaylistsMessage = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                        completion(Result.failure(failure))
                    }
                } else {
                    completion(Result.failure(IllegalStateException("The Google account changed before the playlist was created.")))
                }
            }
        }
    }
    val deleteYouTubePlaylist: (String, (Result<Unit>) -> Unit) -> Unit = { playlistId, completion ->
        if (activeAccountEmail.isBlank() || youtubePlaylistsBusy || playlistsOpBusy) {
            completion(Result.failure(IllegalStateException("Sign in with Google and wait for current YouTube account requests to finish.")))
        } else {
            val requestedEmail = activeAccountEmail
            youtubePlaylistsBusy = true
            youtubePlaylistsMessage = ""
            effectiveOnDeleteYouTubePlaylist(playlistId) { result ->
                youtubePlaylistsBusy = false
                if (currentGoogleAccountEmail.equals(requestedEmail, ignoreCase = true)) {
                    result.onSuccess {
                        youtubePlaylists = youtubePlaylists.filterNot { it.id == playlistId }
                        youtubePlaylistsMessage = context.getString(R.string.youtube_playlist_deleted)
                        completion(Result.success(Unit))
                    }.onFailure { failure ->
                        youtubePlaylistsMessage = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                        completion(Result.failure(failure))
                    }
                } else {
                    completion(Result.failure(IllegalStateException("The Google account changed before the playlist was deleted.")))
                }
            }
        }
    }
    val renameYouTubePlaylist: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { playlist, title, completion ->
        if (activeAccountEmail.isBlank() || youtubePlaylistsBusy || playlistsOpBusy) {
            completion(Result.failure(IllegalStateException("Sign in with Google and wait for current YouTube account requests to finish.")))
        } else if (!playlist.id.startsWith("PL")) {
            completion(Result.failure(IllegalArgumentException("Only user-created YouTube playlists can be renamed.")))
        } else {
            val requestedEmail = activeAccountEmail
            youtubePlaylistsBusy = true
            youtubePlaylistsMessage = ""
            effectiveOnRenameYouTubePlaylist(playlist, title) { result ->
                youtubePlaylistsBusy = false
                if (currentGoogleAccountEmail.equals(requestedEmail, ignoreCase = true)) {
                    result.onSuccess { renamed ->
                        youtubePlaylists = youtubePlaylists.map { if (it.id == renamed.id) renamed else it }
                        youtubePlaylistsMessage = context.getString(R.string.youtube_playlist_renamed)
                        completion(Result.success(renamed))
                    }.onFailure { failure ->
                        youtubePlaylistsMessage = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                        completion(Result.failure(failure))
                    }
                } else {
                    completion(Result.failure(IllegalStateException("The Google account changed before the playlist was renamed.")))
                }
            }
        }
    }
    val setYouTubePlaylistPrivacy: (YouTubePlaylist, String, (Result<YouTubePlaylist>) -> Unit) -> Unit = { playlist, privacyStatus, completion ->
        if (activeAccountEmail.isBlank() || youtubePlaylistsBusy || playlistsOpBusy) {
            completion(Result.failure(IllegalStateException("Sign in with Google and wait for current YouTube account requests to finish.")))
        } else if (!playlist.id.startsWith("PL") || privacyStatus !in setOf("private", "unlisted", "public")) {
            completion(Result.failure(IllegalArgumentException("Choose a valid visibility for a user-created YouTube playlist.")))
        } else {
            val requestedEmail = activeAccountEmail
            youtubePlaylistsBusy = true
            youtubePlaylistsMessage = ""
            effectiveOnSetYouTubePlaylistPrivacy(playlist, privacyStatus) { result ->
                youtubePlaylistsBusy = false
                if (currentGoogleAccountEmail.equals(requestedEmail, ignoreCase = true)) {
                    result.onSuccess { updated ->
                        youtubePlaylists = youtubePlaylists.map { if (it.id == updated.id) updated else it }
                        youtubePlaylistsMessage = context.getString(R.string.youtube_playlist_visibility_updated)
                        completion(Result.success(updated))
                    }.onFailure { failure ->
                        youtubePlaylistsMessage = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                        completion(Result.failure(failure))
                    }
                } else {
                    completion(Result.failure(IllegalStateException("The Google account changed before the playlist visibility changed.")))
                }
            }
        }
    }
    val removeYouTubePlaylistItem: (String, String, (Result<Unit>) -> Unit) -> Unit = { playlistId, playlistItemId, completion ->
        if (activeAccountEmail.isBlank() || youtubePlaylistsBusy || playlistsOpBusy) {
            completion(Result.failure(IllegalStateException("Sign in with Google and wait for current YouTube account requests to finish.")))
        } else if (!playlistId.startsWith("PL")) {
            completion(Result.failure(IllegalArgumentException("Only items in user-created YouTube playlists can be removed.")))
        } else {
            val requestedEmail = activeAccountEmail
            youtubePlaylistsBusy = true
            youtubePlaylistsMessage = ""
            effectiveOnRemoveYouTubePlaylistItem(playlistId, playlistItemId) { result ->
                youtubePlaylistsBusy = false
                if (currentGoogleAccountEmail.equals(requestedEmail, ignoreCase = true)) {
                    result.onSuccess {
                        youtubePlaylists = youtubePlaylists.map { playlist ->
                            if (playlist.id == playlistId && playlist.videoCount >= 0) playlist.copy(videoCount = (playlist.videoCount - 1).coerceAtLeast(0))
                            else playlist
                        }
                        youtubePlaylistsMessage = context.getString(R.string.youtube_playlist_item_removed)
                        completion(Result.success(Unit))
                    }.onFailure { failure ->
                        youtubePlaylistsMessage = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                        completion(Result.failure(failure))
                    }
                } else {
                    completion(Result.failure(IllegalStateException("The Google account changed before the playlist item was removed.")))
                }
            }
        }
    }
    val moveYouTubePlaylistItem: (String, String, String, Int, (Result<Unit>) -> Unit) -> Unit = { playlistId, playlistItemId, videoId, newPosition, completion ->
        if (activeAccountEmail.isBlank() || youtubePlaylistsBusy || playlistsOpBusy) {
            completion(Result.failure(IllegalStateException("Sign in with Google and wait for current YouTube account requests to finish.")))
        } else if (!playlistId.startsWith("PL") || newPosition < 0) {
            completion(Result.failure(IllegalArgumentException("Choose a valid position in a user-created YouTube playlist.")))
        } else {
            val requestedEmail = activeAccountEmail
            youtubePlaylistsBusy = true
            youtubePlaylistsMessage = ""
            effectiveOnMoveYouTubePlaylistItem(playlistId, playlistItemId, videoId, newPosition) { result ->
                youtubePlaylistsBusy = false
                if (currentGoogleAccountEmail.equals(requestedEmail, ignoreCase = true)) {
                    result.onSuccess {
                        youtubePlaylistsMessage = context.getString(R.string.youtube_playlist_order_updated)
                        completion(Result.success(Unit))
                    }.onFailure { failure ->
                        youtubePlaylistsMessage = failure.message ?: context.getString(R.string.youtube_playlists_failed)
                        completion(Result.failure(failure))
                    }
                } else {
                    completion(Result.failure(IllegalStateException("The Google account changed before the playlist order changed.")))
                }
            }
        }
    }
    val addChannel: (String) -> Unit = { input ->
        scope.launch {
            runCatching { catalogue.resolveChannel(input, AppLocale.language(context)) }
                .onSuccess { channel ->
                    runCatching { library.follow(channel.id, channel.title, channel.url) }
                        .onSuccess {
                            followedChannels = followedChannels + channel.id
                            libraryRevision++
                            Toast.makeText(context, R.string.channel_added, Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                }
                .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
        }
    }
    NavDisplay(
        backStack = backStack,
        onBack = navigateBack,
        entryProvider = entryProvider {
            entry<Main> {
                LowTubeSearchScreen(
                    googleAccountName = activeAccountName,
                    googleAccountEmail = activeAccountEmail,
                    youtubeAccountPlaylists = youtubePlaylists,
                    youtubeAccountPlaylistsBusy = youtubePlaylistsBusy || playlistsOpBusy,
                    onLoadYouTubeAccountPlaylists = loadYouTubePlaylists,
                    onAddVideoToYouTubePlaylist = { video, playlistId ->
                        effectiveOnAddYouTubePlaylistItem(playlistId, video.id) { result ->
                            result.onSuccess {
                                Toast.makeText(context, R.string.saved_to_youtube_playlist, Toast.LENGTH_SHORT).show()
                            }.onFailure { failure ->
                                Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    youtubeLibraryAccountKey = youtubeLibraryAccountKey,
                    googleAccountAvatarUrl = activeAccountAvatarUrl,
                    googleAccountMessage = activeAccountMessage,
                    youtubeBrowserSessionConnected = activeBrowserSessionConnected,
                    googleSignInConfigured = activeGoogleSignInConfigured,
                    googleSignInBusy = activeGoogleSignInBusy,
                    youtubeWatchLaterBusy = watchLaterOpBusy,
                    onHomePersonalizedSourceChanged = { homeUsingPersonalizedSource = it },
                    onGoogleSignIn = effectiveOnGoogleSignIn,
                    onImportYouTubeBrowserSession = onImportYouTubeBrowserSession,
                    onGoogleSignOut = {
                        youtubeFeedRefreshJob?.cancel()
                        youtubeFeedRefreshJob = null
                        youtubeFeedRefreshBusy = false
                        youtubeSyncMessage = ""
                        youtubeHistoryItems = emptyList()
                        youtubeHistoryContinuation = null
                        youtubeHistoryMessage = ""
                        youtubeHistoryPageCount = 0
                        if (accountController != null) {
                            scope.launch {
                                accountController.signOut()
                                libraryRevision++
                            }
                        } else {
                            listOf(activeAccountEmail, activeBrowserLibraryKey, youtubeLibraryAccountKey)
                                .filter(String::isNotBlank)
                                .distinct()
                                .forEach(library::clearYouTubeAccountSubscriptions)
                            libraryRevision++
                            onGoogleSignOut()
                        }
                    },
                    youtubeSyncBusy = subscriptionsOpBusy || youtubeFeedRefreshBusy,
                    youtubeSyncMessage = youtubeSyncMessage,
                    onSyncYouTubeSubscriptions = {
                        youtubeSyncMessage = ""
                        val browserSessionSync = currentGoogleAccountEmail.isBlank() && currentBrowserSessionConnected
                        val requestedOwner = if (browserSessionSync) currentYoutubeLibraryAccountKey else currentGoogleAccountEmail
                        val completeSync: (Result<List<YouTubeSubscription>>) -> Unit = complete@{ result ->
                            val sameIdentity = if (browserSessionSync) {
                                currentGoogleAccountEmail.isBlank() && currentBrowserSessionConnected &&
                                    currentYoutubeLibraryAccountKey == requestedOwner
                            } else currentGoogleAccountEmail.equals(requestedOwner, ignoreCase = true)
                            if (!sameIdentity) {
                                return@complete
                            }
                            result.onSuccess { subscriptions ->
                                val persisted = if (accountController != null) {
                                    Result.success(Unit)
                                } else {
                                    runCatching { library.replaceYouTubeAccountSubscriptions(requestedOwner, subscriptions) }
                                }
                                persisted
                                    .onSuccess {
                                        libraryRevision++
                                        youtubeFeedRefreshBusy = true
                                        youtubeSyncMessage = context.getString(R.string.youtube_sync_feed_loading, subscriptions.size)
                                        youtubeFeedRefreshJob = scope.launch {
                                            val identityStillMatches = {
                                                if (browserSessionSync) {
                                                    currentGoogleAccountEmail.isBlank() && currentBrowserSessionConnected &&
                                                        currentYoutubeLibraryAccountKey == requestedOwner
                                                } else currentGoogleAccountEmail.equals(requestedOwner, ignoreCase = true)
                                            }
                                            try {
                                                val feedRepository = LocalSubscriptionFeedRepository(
                                                    library,
                                                    InnerTubeSearchRepository(context.applicationContext),
                                                )
                                                val feed = feedRepository.refreshBatch(
                                                    AppLocale.language(context),
                                                    feedRefreshPreset,
                                                    requestedOwner,
                                                )
                                                if (identityStillMatches()) {
                                                    libraryRevision++
                                                    youtubeSyncMessage = context.getString(
                                                        R.string.youtube_sync_feed_success,
                                                        subscriptions.size,
                                                        feed.refreshedChannels,
                                                        feed.failedChannels.size,
                                                        feed.remainingChannels,
                                                    )
                                                }
                                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                if (identityStillMatches()) {
                                                    youtubeSyncMessage = context.getString(
                                                        R.string.youtube_sync_feed_failed,
                                                        subscriptions.size,
                                                    )
                                                }
                                            } finally {
                                                if (youtubeFeedRefreshJob == currentCoroutineContext()[Job]) {
                                                    youtubeFeedRefreshJob = null
                                                    if (identityStillMatches()) youtubeFeedRefreshBusy = false
                                                }
                                            }
                                        }
                                    }
                                    .onFailure { youtubeSyncMessage = it.message ?: context.getString(R.string.youtube_sync_failed) }
                            }.onFailure { youtubeSyncMessage = it.message ?: context.getString(R.string.youtube_sync_failed) }
                        }
                        if (accountController != null) {
                            scope.launch { completeSync(accountController.syncAccountSubscriptions(AppLocale.language(context))) }
                        } else if (browserSessionSync) {
                            onRequestBrowserYouTubeSubscriptions(completeSync)
                        } else {
                            onRequestYouTubeSync(completeSync)
                        }
                    },
                    youtubeHistoryItems = youtubeHistoryItems,
                    youtubeHistoryBusy = youtubeHistoryBusy || historyOpBusy,
                    youtubeHistoryMessage = youtubeHistoryMessage,
                    youtubeHistoryHasMore = youtubeHistoryContinuation != null && youtubeHistoryPageCount < MAX_YOUTUBE_HISTORY_PAGES,
                    onLoadYouTubeHistory = loadYouTubeHistory,
                    onRequestYouTubeHomePage = effectiveOnRequestYouTubeHomePage,
                    onBrowserSessionExpired = effectiveOnBrowserSessionExpired,
                    onOpenSettings = { tab -> returnMainTab = tab; backStack.add(Settings) },
                    onOpenLibrary = { tab -> returnMainTab = tab; backStack.add(Library) },
                    selectedTab = mainTab,
                    onSelectedTabChanged = { mainTab = it },
                    miniPlayerVideo = selectedVideo.takeIf { backStack.lastOrNull() == Main },
                    onOpenMiniPlayer = { if (selectedVideo != null) backStack.add(Player) },
                    onDismissMiniPlayer = {
                        selectedVideo = null
                        selectedQueueRowId = null
                        selectedLocalAudio = null
                        selectedLocalVideoSource = null
                        playbackSessionStore.clear()
                    },
                    onOpenQueue = { backStack.add(Queue) },
                    onOpenDownloads = { backStack.add(Downloads) },
                    onOpenDecoderBenchmark = { backStack.add(DecoderBenchmark) },
                    onPlay = { video ->
                        shortsSession = emptyList()
                        shortsSessionIndex = -1
                        selectedQueueRowId = null
                        selectedLocalAudio = null
                        selectedLocalVideoSource = null
                        selectedVideo = video
                        playbackRequestId++
                        backStack.add(Player)
                    },
                    onPlayShorts = { video, results, continuation, isHome, query, homeTopic, feedLanguage ->
                        shortsLoadJob?.cancel()
                        shortsGeneration++
                        shortsLoadingMore = false
                        shortsSession = results.filter { it.kind == "shorts" }
                        shortsSessionIndex = shortsSession.indexOfFirst { it.id == video.id }
                        shortsContinuation = continuation
                        shortsIsHome = isHome
                        shortsUsePersonalizedHome = isHome && currentHomeUsingPersonalizedSource && currentYoutubeLibraryAccountKey.isNotBlank()
                        shortsHomeAccountKey = if (shortsUsePersonalizedHome) currentYoutubeLibraryAccountKey else ""
                        shortsQuery = query
                        shortsHomeTopic = homeTopic
                        shortsDiscoveryLanguage = feedLanguage
                        selectedQueueRowId = null
                        selectedLocalAudio = null
                        selectedLocalVideoSource = null
                        selectedVideo = video
                        playbackRequestId++
                        backStack.add(Player)
                    },
                    onResolveDownloadOptions = { video, audioOnly, callback ->
                        scope.launch {
                            callback(runCatching { downloads.options(video, downloadPreferences, audioOnly) })
                        }
                    },
                    onDownload = requestDownload,
                    channelBrowseRequest = browseChannelRequest,
                    onChannelBrowseConsumed = { browseChannelRequest = null },
                    localPlaylists = localPlaylists,
                    onAddToQueue = { video ->
                        runCatching { library.enqueue(video) }
                            .onSuccess {
                                queueRevision++
                                Toast.makeText(context, R.string.added_to_queue, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                    onSaveVideo = { video ->
                        runCatching { library.saveToWatchLater(video, context.getString(R.string.watch_later)) }
                            .onSuccess {
                                libraryRevision++
                                Toast.makeText(context, R.string.saved_to_watch_later, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                    onSaveToYouTubeWatchLater = { video ->
                        effectiveOnEditWatchLater(video.id, youtubeLibraryAccountKey, true) { result ->
                            result.onSuccess {
                                Toast.makeText(context, R.string.saved_to_youtube_watch_later, Toast.LENGTH_SHORT).show()
                            }.onFailure { failure ->
                                Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    onSaveToPlaylist = { video, playlistId ->
                        runCatching { library.addVideo(playlistId, video) }
                            .onSuccess {
                                libraryRevision++
                                Toast.makeText(context, R.string.saved_to_playlist, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                    onToggleFollow = toggleFollowChannel,
                    isFollowing = { channelId ->
                        channelId in followedChannels || (pendingYouTubeSubscriptionChanges[channelId] ?: (channelId in youtubeFollowedChannels))
                    },
                    discoveryTopic = discoveryTopic,
                    discoveryLanguage = discoveryLanguage,
                    feedRefreshPreset = feedRefreshPreset,
                    pageSize = pageSize,
                    libraryRepository = library,
                    libraryRevision = libraryRevision,
                    onAddChannel = addChannel,
                    onBrowseChannel = { browseChannelRequest = it },
                )
            }
            entry<Settings> {
                SettingsScreen(
                    libraryImport = libraryImport,
                    onDarkThemeChanged = onDarkThemeChanged,
                    onLanguageChanged = onLanguageChanged,
                    uiScale = uiScale,
                    onUiScaleChanged = onUiScaleChanged,
                    onStartFirstRunSetup = onStartFirstRunSetup,
                    onBack = navigateBack,
                    discoveryTopic = discoveryTopic,
                    discoveryLanguage = discoveryLanguage,
                    feedRefreshPreset = feedRefreshPreset,
                    pageSize = pageSize,
                    onFeedRefreshPresetChanged = { preset ->
                        feedRefreshPreset = preset.coerceIn(0, 2)
                        preferences.edit().putInt("feed_refresh_preset", feedRefreshPreset).apply()
                    },
                    onPageSizeChanged = { value ->
                        pageSize = value.coerceIn(1, 250)
                        preferences.edit().putInt("page_size", pageSize).apply()
                    },
                    onDiscoveryPreferencesChanged = { topic, language ->
                        discoveryTopic = topic.take(200)
                        discoveryLanguage = language
                        preferences.edit()
                            .putString("discovery_topic", discoveryTopic)
                            .putString("discovery_language", discoveryLanguage)
                            .apply()
                    },
                    playbackPreferences = playbackPreferences,
                    playbackBufferPreferences = playbackBufferPreferences,
                    onPlaybackBufferPreferencesChanged = { updated ->
                        playbackBufferPreferences = updated
                        preferences.edit()
                            .putInt("playback_buffer_seconds", updated.maximumSeconds)
                            .putInt("playback_buffer_mib", updated.memoryLimitMiB)
                            .putInt("playback_back_buffer_mib", updated.backBufferMiB)
                            .putInt("playback_start_buffer_seconds", updated.startupSeconds)
                            .apply()
                    },
                    onPlaybackPreferencesChanged = { updated ->
                        playbackPreferences = updated
                        context.getSharedPreferences("lowtube_settings", android.content.Context.MODE_PRIVATE).edit()
                            .putInt("playback_height", updated.maxHeight)
                            .putBoolean("playback_h264", updated.h264Only)
                            .putBoolean("playback_fps30", updated.fps30Only)
                            .putBoolean("playback_audio_only", updated.audioOnly)
                            .putString("playback_decoder_mode", updated.decoderMode.transferValue)
                            .apply()
                    },
                    downloadPreferences = downloadPreferences,
                    onDownloadPreferencesChanged = { updated ->
                        downloadPreferences = updated
                        preferences.edit()
                            .putInt("download_height", updated.maxHeight)
                            .putBoolean("download_h264", updated.h264Only)
                            .putBoolean("download_fps30", updated.fps30Only)
                            .putInt("download_limit_kib", updated.limitKiB)
                            .putInt("download_audio_bitrate", updated.audioBitrateKbps)
                            .apply()
                    },
                    resumePlayback = resumePlayback,
                    onResumePlaybackChanged = { enabled ->
                        resumePlayback = enabled
                        preferences.edit().putBoolean("resume_playback", enabled).apply()
                    },
                    autoRecover = autoRecover,
                    onAutoRecoverChanged = { enabled ->
                        autoRecover = enabled
                        preferences.edit().putBoolean("auto_recover", enabled).apply()
                    },
                    autoNext = autoNext,
                    onAutoNextChanged = { enabled ->
                        autoNext = enabled
                        preferences.edit().putBoolean("playback_auto_next", enabled).apply()
                    },
                    preloadNext = preloadNext,
                    onPreloadNextChanged = { enabled ->
                        preloadNext = enabled
                        preferences.edit().putBoolean("playback_preload_next", enabled).apply()
                    },
                    downloadRepository = downloads,
                    localLibraryRepository = library,
                    onLocalLibraryChanged = { libraryRevision++ },
                )
            }
            entry<Library> {
                LibraryScreen(
                    repository = library,
                    accountEmail = activeAccountEmail,
                    sessionIdentity = if (currentGoogleAccountEmail.isBlank()) activeBrowserLibraryKey else currentGoogleAccountEmail,
                    refreshRevision = libraryRevision,
                    feedRefreshPreset = feedRefreshPreset,
                    youtubePlaylists = if (currentGoogleAccountEmail.isBlank() && activeBrowserSessionConnected) {
                        listOf(YouTubePlaylist("WL", context.getString(R.string.youtube_watch_later_playlist), -1)) + youtubePlaylists.filterNot { it.id == "WL" }
                    } else youtubePlaylists,
                    youtubePlaylistsBusy = youtubePlaylistsBusy || playlistsOpBusy,
                    youtubePlaylistsMessage = youtubePlaylistsMessage,
                        onCreateYouTubePlaylist = createYouTubePlaylist,
                    onDeleteYouTubePlaylist = deleteYouTubePlaylist,
                    onRenameYouTubePlaylist = renameYouTubePlaylist,
                    onSetYouTubePlaylistPrivacy = setYouTubePlaylistPrivacy,
                    onRemoveYouTubePlaylistItem = removeYouTubePlaylistItem,
                    onMoveYouTubePlaylistItem = moveYouTubePlaylistItem,
                    onLoadBrowserWatchLaterPage = { continuation, callback ->
                        if (watchLaterOpBusy) callback(Result.failure(IllegalStateException("Another YouTube Watch later request is already in progress.")))
                        else if (currentGoogleAccountEmail.isBlank() && activeBrowserSessionConnected) {
                            effectiveOnRequestWatchLaterPage(continuation, callback)
                        } else callback(Result.failure(IllegalStateException("Import an active YouTube browser session to read Watch later.")))
                    },
                    onLoadYouTubePlaylistVideos = { playlistId, callback ->
                        if (playlistsOpBusy) callback(Result.failure(IllegalStateException("Another YouTube playlist request is already in progress.")))
                        else effectiveOnRequestYouTubePlaylistVideos(playlistId, callback)
                    },
                    onLoadYouTubePlaylists = {
                        loadYouTubePlaylists()
                    },
                    onBack = navigateBack,
                    onPlay = { video ->
                        shortsSession = emptyList()
                        shortsSessionIndex = -1
                        selectedQueueRowId = null
                        selectedLocalAudio = null
                        selectedLocalVideoSource = null
                        selectedVideo = video
                        playbackRequestId++
                        backStack.add(Player)
                    },
                    onPlayPlaylist = { videos ->
                        val first = videos.firstOrNull()
                        if (first != null) {
                            runCatching { library.enqueueAllAtFront(videos.drop(1)) }
                                .onSuccess {
                                    queueRevision++
                                    selectedQueueRowId = null
                                    selectedLocalAudio = null
                                    selectedLocalVideoSource = null
                                    shortsSession = emptyList()
                                    shortsSessionIndex = -1
                                    selectedVideo = first
                                    playbackRequestId++
                                    backStack.add(Player)
                                }
                                .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                        }
                    },
                    onPickAudio = { localAudioPicker.launch(arrayOf("audio/*")) },
                    onPlayLocalAudio = { track ->
                        scope.launch {
                            val readable = withContext(Dispatchers.IO) {
                                LocalAudioAvailability.canRead(context, track.uri)
                            }
                            if (!readable) {
                                Toast.makeText(context, R.string.local_audio_unavailable, Toast.LENGTH_LONG).show()
                                return@launch
                            }
                            shortsSession = emptyList()
                            shortsSessionIndex = -1
                            selectedQueueRowId = null
                            selectedLocalAudio = track
                            selectedLocalVideoSource = null
                            selectedVideo = VideoItem(
                                id = "local:${track.uri}",
                                title = track.title,
                                kind = "local-audio",
                                url = track.uri,
                            )
                            playbackRequestId++
                            backStack.add(Player)
                        }
                    },
                    onRemoveLocalAudio = { track ->
                        val removed = library.removeLocalAudioTrack(track.uri)
                        if (removed) {
                            libraryRevision++
                            runCatching {
                                context.contentResolver.releasePersistableUriPermission(
                                    Uri.parse(track.uri),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                )
                            }
                        } else Toast.makeText(context, R.string.audio_remove_not_found, Toast.LENGTH_SHORT).show()
                    },
                    onAddToQueue = { videos ->
                        runCatching { library.enqueueAll(videos) }
                            .onSuccess {
                                queueRevision++
                                Toast.makeText(context, R.string.playlist_added_to_queue, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                    onBrowseChannel = { url ->
                        browseChannelRequest = url
                        navigateBack()
                    },
                    onAddChannel = addChannel,
                )
            }
            entry<Queue> {
                QueueScreen(
                    repository = library,
                    refreshRevision = queueRevision,
                    onBack = navigateBack,
                    onPlay = { entry ->
                        shortsSession = emptyList()
                        shortsSessionIndex = -1
                        selectedQueueRowId = entry.rowId
                        selectedLocalAudio = null
                        selectedLocalVideoSource = null
                        selectedVideo = entry.video
                        playbackRequestId++
                        backStack.add(Player)
                    },
                    onExpandPlaylist = { entry ->
                        if (expandingQueueRowId == null) {
                            expandingQueueRowId = entry.rowId
                            scope.launch {
                                try {
                                val page = catalogue.search(
                                    entry.video.url,
                                    continuation = entry.continuation.ifBlank { null },
                                    language = AppLocale.language(context),
                                )
                                library.expandQueuedPlaylist(entry.rowId, page.items, page.continuation)
                                    queueRevision++
                                    val message = if (entry.continuation.isBlank()) R.string.playlist_page_added else R.string.playlist_next_page_added
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                    }
                                } catch (failure: Exception) {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                                        Toast.makeText(context, failure.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show()
                                    }
                                } finally {
                                    expandingQueueRowId = null
                                }
                            }
                        }
                    },
                    expandingPlaylistRowId = expandingQueueRowId,
                    autoNext = autoNext,
                    onAutoNextChanged = { enabled ->
                        autoNext = enabled
                        preferences.edit().putBoolean("playback_auto_next", enabled).apply()
                    },
                )
            }
            entry<Downloads> {
                DownloadsScreen(
                    repository = downloads,
                    onBack = navigateBack,
                    retryingIds = retryingDownloadIds,
                    onRetry = { id -> downloadRetryViewModel.retry(downloads, id, downloadPreferences) },
                    onPlayInLowTube = { id ->
                        val audio = runCatching { downloads.playableAudio(id) }.getOrNull()
                        if (audio != null) {
                            shortsSession = emptyList()
                            shortsSessionIndex = -1
                            selectedQueueRowId = null
                            selectedLocalAudio = audio
                            selectedLocalVideoSource = null
                            selectedVideo = VideoItem(
                                id = "local:${audio.uri}",
                                title = audio.title,
                                kind = "downloaded-audio",
                                url = audio.uri,
                            )
                            playbackRequestId++
                            backStack.add(Player)
                        } else runCatching { downloads.playableVideo(id) }
                            .onSuccess { downloaded ->
                                shortsSession = emptyList()
                                shortsSessionIndex = -1
                                selectedQueueRowId = null
                                selectedLocalAudio = null
                                selectedVideo = downloaded.video
                                selectedLocalVideoSource = downloaded.source
                                playbackRequestId++
                                backStack.add(Player)
                            }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                    onOpen = { id ->
                        runCatching { downloads.open(id) }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                )
            }
            entry<DecoderBenchmark> {
                DecoderBenchmarkScreen(onBack = navigateBack)
            }
            entry<Player> {
                val video = selectedVideo
                if (video == null) popBackStackEntry()
                else PlaybackScreen(
                    video = video,
                    playbackRequestId = playbackRequestId,
                    browserRatingAvailable = activeBrowserSessionConnected && activeAccountEmail.isBlank(),
                    googleRatingAvailable = activeAccountEmail.isNotBlank(),
                    onRateYouTubeVideo = effectiveOnRateVideo,
                    onPostGoogleYouTubeComment = effectiveOnPostComment,
                    onReplyGoogleYouTubeComment = effectiveOnReplyComment,
                    onSaveBrowserYouTubeWatchLater = { videoId, completion ->
                        effectiveOnEditWatchLater(videoId, youtubeLibraryAccountKey, true, completion)
                    },
                    isFollowing = video.channelId in followedChannels || (pendingYouTubeSubscriptionChanges[video.channelId] ?: (video.channelId in youtubeFollowedChannels)),
                    onToggleFollow = toggleFollowChannel,
                    localAudioTrack = selectedLocalAudio,
                    localVideoSource = selectedLocalVideoSource,
                    library = library,
                    playbackPreferences = playbackPreferences,
                    playbackSpeed = playbackSpeed,
                    resumePlayback = resumePlayback,
                    autoRecover = autoRecover,
                    autoNext = autoNext,
                    preloadNext = preloadNext,
                    hasQueuedItems = hasQueuedItems,
                    queueHeadRowId = queueHeadRowId,
                    onResolveNextQueueEntry = peekNextQueueEntry,
                    onIsQueueHead = { rowId -> library.queue().firstOrNull()?.rowId == rowId },
                    onPreloadedQueueEntryStarted = { entry ->
                        shortsSession = emptyList()
                        shortsSessionIndex = -1
                        library.removeQueueEntry(entry.rowId)
                        selectedQueueRowId = null
                        selectedLocalAudio = null
                        selectedLocalVideoSource = null
                        selectedVideo = entry.video
                        queueRevision++
                    },
                    onPlaybackReady = {
                        selectedQueueRowId?.let { rowId ->
                            library.removeQueueEntry(rowId)
                            selectedQueueRowId = null
                            queueRevision++
                        }
                    },
                    onAdvanceQueue = advanceQueuedPlayback,
                    onPreviousVideo = {
                        val requestId = playbackRequestId
                        scope.launch {
                            val previous = withContext(Dispatchers.IO) { library.previousWatchedVideo(video.id) }
                            if (backStack.lastOrNull() != Player || playbackRequestId != requestId ||
                                selectedVideo?.id != video.id
                            ) return@launch
                            if (previous == null) {
                                Toast.makeText(context, R.string.no_previous_video, Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            shortsSession = emptyList()
                            shortsSessionIndex = -1
                            selectedQueueRowId = null
                            selectedLocalAudio = null
                            selectedLocalVideoSource = null
                            selectedVideo = previous
                            playbackRequestId++
                        }
                    },
                    onPlayRelatedVideo = { related ->
                        shortsSession = emptyList()
                        shortsSessionIndex = -1
                        selectedQueueRowId = null
                        selectedLocalAudio = null
                        selectedLocalVideoSource = null
                        selectedVideo = related
                        playbackRequestId++
                    },
                    onAddRelatedVideoToQueue = { related ->
                        runCatching { library.enqueue(related) }
                            .onSuccess {
                                queueRevision++
                                Toast.makeText(context, R.string.added_to_queue, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                    onSaveRelatedVideoToWatchLater = { related ->
                        runCatching { library.saveToWatchLater(related, context.getString(R.string.watch_later)) }
                            .onSuccess {
                                libraryRevision++
                                Toast.makeText(context, R.string.saved_to_watch_later, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { Toast.makeText(context, it.message ?: context.getString(R.string.action_failed), Toast.LENGTH_LONG).show() }
                    },
                    onPlaybackSpeedChanged = { updated ->
                        playbackSpeed = updated.coerceIn(0.25f, 2f)
                        context.getSharedPreferences("lowtube_settings", android.content.Context.MODE_PRIVATE).edit()
                            .putFloat("playback_speed", playbackSpeed)
                            .apply()
                    },
                    onBack = navigateBack,
                    canNavigateShortsBack = video.kind == "shorts" && shortsSessionIndex > 0,
                    canNavigateShortsForward = video.kind == "shorts" &&
                        (shortsSessionIndex in 0 until shortsSession.lastIndex || shortsContinuation != null),
                    isLoadingMoreShorts = shortsLoadingMore,
                    onNavigateShorts = { direction ->
                        val targetIndex = shortsSessionIndex + direction
                        val target = shortsSession.getOrNull(targetIndex)
                        if (target != null && target.kind == "shorts") {
                            selectedQueueRowId = null
                            selectedLocalAudio = null
                            selectedLocalVideoSource = null
                            selectedVideo = target
                            shortsSessionIndex = targetIndex
                            playbackRequestId++
                        } else if (direction > 0 && shortsContinuation != null && !shortsLoadingMore &&
                            shortsSession.size < MAX_SHORTS_SESSION_ITEMS
                        ) {
                            val requestGeneration = shortsGeneration
                            val requestPlaybackId = playbackRequestId
                            shortsLoadingMore = true
                            shortsLoadJob = scope.launch {
                                try {
                                    val result = loadShortsContinuation(
                                        currentItems = shortsSession,
                                        initialContinuation = shortsContinuation,
                                    ) { continuation ->
                                        if (shortsIsHome) {
                                            val activeKey = currentYoutubeLibraryAccountKey
                                            if (shortsUsePersonalizedHome && shortsHomeAccountKey.isNotBlank() &&
                                                shortsHomeAccountKey == activeKey && accountController != null
                                            ) {
                                                accountController.loadPersonalizedHome(continuation, AppLocale.language(context))
                                                    .getOrElse { failure ->
                                                        if (failure is CancellationException) throw failure
                                                        shortsUsePersonalizedHome = false
                                                        catalogue.recommendations(
                                                            language = AppLocale.language(context),
                                                            topic = shortsHomeTopic,
                                                            discoveryLanguage = shortsDiscoveryLanguage,
                                                            continuation = null,
                                                        )
                                                    }
                                            } else {
                                                val safeContinuation = if (shortsUsePersonalizedHome) null else continuation
                                                shortsUsePersonalizedHome = false
                                                catalogue.recommendations(
                                                    language = AppLocale.language(context),
                                                    topic = shortsHomeTopic,
                                                    discoveryLanguage = shortsDiscoveryLanguage,
                                                    continuation = safeContinuation,
                                                )
                                            }
                                        } else {
                                            catalogue.search(
                                                input = shortsQuery,
                                                continuation = continuation,
                                                language = AppLocale.language(context),
                                            )
                                        }
                                    }
                                    if (requestGeneration == shortsGeneration && requestPlaybackId == playbackRequestId &&
                                        selectedVideo?.kind == "shorts"
                                    ) {
                                        shortsContinuation = result.continuation
                                        if (result.items.isNotEmpty()) {
                                            val firstIndex = shortsSession.size
                                            val appended = result.items
                                            shortsSession = shortsSession + appended
                                            shortsSessionIndex = firstIndex
                                            selectedVideo = appended.first()
                                            playbackRequestId++
                                        } else if (result.continuation == null) {
                                            Toast.makeText(context, R.string.shorts_no_more, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    if (requestGeneration == shortsGeneration) {
                                        Toast.makeText(context, R.string.shorts_load_failed, Toast.LENGTH_LONG).show()
                                    }
                                } finally {
                                    if (requestGeneration == shortsGeneration) {
                                        shortsLoadingMore = false
                                        shortsLoadJob = null
                                    }
                                }
                            }
                        }
                    },
                    inPictureInPictureMode = inPictureInPictureMode,
                    onPictureInPictureEligibilityChanged = onPictureInPictureEligibilityChanged,
                )
            }
        },
    )
}

private val videoItemSaver = mapSaver<VideoItem?>(
    save = { video ->
        if (video == null) emptyMap()
        else mapOf(
            "id" to video.id,
            "title" to video.title,
            "channel" to video.channel,
            "channelId" to video.channelId,
            "published" to video.published,
            "duration" to video.duration,
            "kind" to video.kind,
            "liveStatus" to video.liveStatus,
            "thumbnailUrl" to video.thumbnailUrl,
            "url" to video.url,
            "publishedAtMs" to video.publishedAtMs,
            "channelAvatarUrl" to video.channelAvatarUrl,
        )
    },
    restore = { saved ->
        if (saved.isEmpty()) null
        else VideoItem(
            id = saved["id"] as String,
            title = saved["title"] as String,
            channel = saved["channel"] as String,
            channelId = saved["channelId"] as String,
            published = saved["published"] as String,
            duration = saved["duration"] as String,
            kind = saved["kind"] as String,
            liveStatus = saved["liveStatus"] as String,
            thumbnailUrl = saved["thumbnailUrl"] as String,
            url = saved["url"] as String,
            publishedAtMs = saved["publishedAtMs"] as Long,
            channelAvatarUrl = saved["channelAvatarUrl"] as? String ?: "",
        )
    },
)

private val localAudioTrackSaver = mapSaver<LocalAudioTrack?>(
    save = { track ->
        if (track == null) emptyMap()
        else mapOf(
            "uri" to track.uri,
            "title" to track.title,
            "mimeType" to track.mimeType,
            "addedAt" to track.addedAt,
        )
    },
    restore = { saved ->
        if (saved.isEmpty()) null
        else LocalAudioTrack(
            uri = saved["uri"] as String,
            title = saved["title"] as String,
            mimeType = saved["mimeType"] as String,
            addedAt = saved["addedAt"] as Long,
        )
    },
)

private data class PickedAudioMetadata(val title: String, val mimeType: String)

private fun readPickedAudioMetadata(context: Context, uri: Uri): PickedAudioMetadata? {
    if (uri.scheme != "content") return null
    val displayName = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        }
    }.getOrNull()?.takeIf(String::isNotBlank) ?: uri.lastPathSegment.orEmpty()
    val resolvedMime = context.contentResolver.getType(uri)
        ?.takeIf { it.startsWith("audio/", ignoreCase = true) }
        ?: displayName.substringAfterLast('.', "").let { extension -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase()) }
            ?.takeIf { it.startsWith("audio/", ignoreCase = true) }
        ?: return null
    return PickedAudioMetadata(displayName.take(512), resolvedMime)
}
