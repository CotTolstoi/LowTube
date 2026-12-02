package com.lowtube.android.data

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import com.lowtube.android.R
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.model.YouTubeSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class AccountOperationKey {
    HOME,
    SUBSCRIPTIONS,
    PLAYLISTS,
    HISTORY,
    WATCH_LATER,
    RATE,
    COMMENT,
}

data class AccountSessionState(
    val browserSessionConnected: Boolean = false,
    val browserSessionLabel: String = "",
    val browserLibraryKey: String = "",
    val sessionImportBusy: Boolean = false,
    val activeOperations: Set<AccountOperationKey> = emptySet(),
    val statusNotice: String? = null,
) {
    val activeLibraryAccountKey: String?
        get() = if (browserSessionConnected && browserLibraryKey.isNotBlank()) browserLibraryKey else null
}

interface AccountMessageStore {
    fun load(): String
    fun save(message: String)
}

interface AccountSubscriptionStore {
    fun replaceYouTubeAccountSubscriptions(
        accountEmail: String,
        subscriptions: List<YouTubeSubscription>,
        syncedAt: Long = System.currentTimeMillis(),
    )

    fun setYouTubeAccountSubscription(
        accountEmail: String,
        channelId: String,
        title: String,
        subscribed: Boolean,
        syncedAt: Long = System.currentTimeMillis(),
    )

    fun clearYouTubeAccountSubscriptions(accountEmail: String)
}

data class AccountStrings(
    val browserSessionName: String = "YouTube browser session",
    val browserSessionConnected: String = "YouTube verified the browser session and encrypted it on this device.",
    val browserSessionConnectedTransferRemains: String = "YouTube session connected, but the temporary PC transfer file remains.",
    val browserSessionImportFailed: String = "The browser session could not be imported.",
    val browserSessionFileFailed: String = "Could not read this file as a supported YouTube cookies.txt export.",
    val browserSessionVerifyFailed: String = "YouTube did not confirm this browser session.",
    val browserSessionStoreFailed: String = "The session was verified but could not be saved securely on this device.",
    val browserSessionTransferWarning: String = "The temporary PC transfer file remains in LowStream storage.",
    val browserSessionExpired: String = "YouTube no longer accepts this browser session. Import a fresh cookies.txt export.",
)

internal fun androidAccountStrings(context: Context): AccountStrings = AccountStrings(
    browserSessionName = context.getString(R.string.account_browser_session_name),
    browserSessionConnected = context.getString(R.string.account_browser_session_connected),
    browserSessionConnectedTransferRemains = context.getString(R.string.account_browser_session_connected_transfer_file_remains),
    browserSessionImportFailed = context.getString(R.string.account_browser_session_import_failed),
    browserSessionFileFailed = context.getString(R.string.account_browser_session_file_failed),
    browserSessionVerifyFailed = context.getString(R.string.account_browser_session_verify_failed),
    browserSessionStoreFailed = context.getString(R.string.account_browser_session_store_failed),
    browserSessionTransferWarning = context.getString(R.string.account_browser_session_transfer_file_warning),
    browserSessionExpired = context.getString(R.string.account_browser_session_expired),
)

class AccountSessionDependencies internal constructor(
    internal val accountHistoryRepo: YouTubeAccountHistoryRepository? = null,
    internal val browserSessionStore: BrowserSessionStorage? = null,
    val messageStore: AccountMessageStore? = null,
    val subscriptionStore: AccountSubscriptionStore? = null,
    val controllerFactory: ((Context, AccountSubscriptionStore) -> AccountSessionController)? = null,
) {
    constructor(
        messageStore: AccountMessageStore? = null,
        subscriptionStore: AccountSubscriptionStore? = null,
        controllerFactory: ((Context, AccountSubscriptionStore) -> AccountSessionController)? = null,
    ) : this(
        accountHistoryRepo = null,
        browserSessionStore = null,
        messageStore = messageStore,
        subscriptionStore = subscriptionStore,
        controllerFactory = controllerFactory,
    )

    companion object {
        @Volatile
        var testOverride: AccountSessionDependencies? = null
    }
}

val LocalAccountSessionController = staticCompositionLocalOf<AccountSessionController?> { null }

class AccountSessionController internal constructor(
    private val accountHistoryRepo: YouTubeAccountHistoryRepository,
    private val browserSessionStore: BrowserSessionStorage,
    private val libraryRepo: AccountSubscriptionStore,
    private val messageStore: AccountMessageStore,
    private val stringsProvider: () -> AccountStrings = { AccountStrings() },
    private val languageProvider: () -> String = { "en" },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private val stateMutex = Mutex()
    private val storageMutex = Mutex()
    private val activeJobs = mutableMapOf<AccountOperationKey, Job>()
    private var activeAuthJob: Job? = null
    @Volatile
    private var sessionGeneration: Long = 0L

    private val mutableState: MutableStateFlow<AccountSessionState>
    val state: StateFlow<AccountSessionState>

    init {
        val now = nowSeconds()
        val loadedBrowserSession = runCatching { browserSessionStore.load() }.getOrNull()
        val loadedBrowserKey = loadedBrowserSession?.let { runCatching { it.libraryKey(now) }.getOrNull() }.orEmpty()
        val hasValidBrowserSession = loadedBrowserSession != null &&
            loadedBrowserKey.isNotBlank() &&
            runCatching { loadedBrowserSession.isAuthenticated(now) }.getOrDefault(false)
        if (loadedBrowserSession != null && !hasValidBrowserSession) {
            runCatching { browserSessionStore.clear() }
        }
        val restoredBrowserSession = if (hasValidBrowserSession) loadedBrowserSession else null
        val restoredBrowserKey = if (hasValidBrowserSession) loadedBrowserKey else ""
        val restoredMessage = messageStore.load().takeIf(String::isNotBlank)
        val strings = stringsProvider()
        mutableState = MutableStateFlow(
            AccountSessionState(
                browserSessionConnected = restoredBrowserSession != null,
                browserSessionLabel = if (restoredBrowserSession != null) strings.browserSessionName else "",
                browserLibraryKey = restoredBrowserKey,
                statusNotice = restoredMessage,
            ),
        )
        state = mutableState.asStateFlow()
    }

    internal val currentGeneration: Long
        get() = sessionGeneration

    suspend fun importBrowserCookies(uri: Uri? = null, transferFile: File? = null): Result<String> {
        if (uri == null && transferFile == null) {
            return Result.failure(IllegalArgumentException("No cookie source was provided."))
        }
        val callerJob = currentCoroutineContext()[Job]
        var authJob: Job? = null
        var requestGeneration = -1L
        val started = stateMutex.withLock {
            if (mutableState.value.sessionImportBusy) return@withLock false
            requestGeneration = sessionGeneration
            authJob = Job(callerJob).also { activeAuthJob = it }
            mutableState.value = mutableState.value.copy(
                sessionImportBusy = true,
                statusNotice = null,
            )
            true
        }
        if (!started) return Result.failure(IllegalStateException("A browser session import is already in progress."))
        val strings = stringsProvider()
        var failureMessage = strings.browserSessionFileFailed
        var importSucceeded = false
        return try {
            withContext(authJob!!) {
                val session = withContext(ioDispatcher) {
                    transferFile?.let(browserSessionStore::read) ?: browserSessionStore.read(requireNotNull(uri))
                }
                failureMessage = strings.browserSessionVerifyFailed
                val accepted = accountHistoryRepo.verify(session)
                if (!accepted) throw IllegalStateException(strings.browserSessionVerifyFailed)
                failureMessage = strings.browserSessionStoreFailed
                val result = applyVerifiedBrowserSession(
                    session = session,
                    transferFileRemoved = transferFile?.let(::deleteTransferFile) ?: true,
                    requestGeneration = requestGeneration,
                    excludeJob = authJob,
                )
                importSucceeded = result.isSuccess
                result
            }
        } catch (cancelled: CancellationException) {
            if (callerJob?.isCancelled == true) throw cancelled
            Result.failure(IllegalStateException("Sign-out interrupted the browser session import."))
        } catch (failure: Exception) {
            val message = failureMessage
            updateStatusNoticeIfGeneration(requestGeneration, message)
            Result.failure(failure)
        } finally {
            authJob?.cancel()
            withContext(NonCancellable) {
                if (transferFile != null && !importSucceeded) {
                    val removed = deleteTransferFile(transferFile)
                    if (!removed) {
                        stateMutex.withLock {
                            if (sessionGeneration == requestGeneration) {
                                val existing = mutableState.value.statusNotice.orEmpty()
                                val combined = if (existing.isBlank()) strings.browserSessionTransferWarning else "$existing\n${strings.browserSessionTransferWarning}"
                                storageMutex.withLock { messageStore.save(combined) }
                                mutableState.value = mutableState.value.copy(statusNotice = combined)
                            }
                        }
                    }
                }
                stateMutex.withLock {
                    if (activeAuthJob === authJob) {
                        activeAuthJob = null
                        if (mutableState.value.sessionImportBusy) {
                            mutableState.value = mutableState.value.copy(sessionImportBusy = false)
                        }
                    }
                }
            }
        }
    }

    internal suspend fun importBrowserSession(session: YouTubeBrowserSession): Result<String> {
        val strings = stringsProvider()
        val callerJob = currentCoroutineContext()[Job]
        var authJob: Job? = null
        var requestGeneration = -1L
        val started = stateMutex.withLock {
            if (mutableState.value.sessionImportBusy) return@withLock false
            requestGeneration = sessionGeneration
            authJob = Job(callerJob).also { activeAuthJob = it }
            mutableState.value = mutableState.value.copy(sessionImportBusy = true, statusNotice = null)
            true
        }
        if (!started) return Result.failure(IllegalStateException("A browser session import is already in progress."))
        return try {
            withContext(authJob!!) {
                val accepted = accountHistoryRepo.verify(session)
                if (!accepted) throw IllegalStateException(strings.browserSessionVerifyFailed)
                applyVerifiedBrowserSession(
                    session = session,
                    transferFileRemoved = true,
                    requestGeneration = requestGeneration,
                    excludeJob = authJob,
                )
            }
        } catch (cancelled: CancellationException) {
            if (callerJob?.isCancelled == true) throw cancelled
            Result.failure(IllegalStateException("Sign-out interrupted the browser session import."))
        } catch (failure: Exception) {
            updateStatusNoticeIfGeneration(requestGeneration, strings.browserSessionVerifyFailed)
            Result.failure(failure)
        } finally {
            authJob?.cancel()
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (activeAuthJob === authJob) {
                        activeAuthJob = null
                        if (mutableState.value.sessionImportBusy) {
                            mutableState.value = mutableState.value.copy(sessionImportBusy = false)
                        }
                    }
                }
            }
        }
    }

    private suspend fun applyVerifiedBrowserSession(
        session: YouTubeBrowserSession,
        transferFileRemoved: Boolean,
        requestGeneration: Long,
        excludeJob: Job? = null,
    ): Result<String> {
        val strings = stringsProvider()
        val importedLibraryKey = session.libraryKey(nowSeconds())
        val notice = if (transferFileRemoved) strings.browserSessionConnected else strings.browserSessionConnectedTransferRemains
        val applied = stateMutex.withLock {
            if (sessionGeneration != requestGeneration) {
                return@withLock false
            }
            val current = mutableState.value
            val previousBrowserKeyToClear = current.browserLibraryKey
                .takeIf { it.isNotBlank() && it != importedLibraryKey }
                .orEmpty()
            withContext(ioDispatcher + NonCancellable) {
                storageMutex.withLock {
                    browserSessionStore.save(session)
                    if (previousBrowserKeyToClear.isNotBlank()) {
                        runCatching { libraryRepo.clearYouTubeAccountSubscriptions(previousBrowserKeyToClear) }
                    }
                    messageStore.save(notice)
                }
            }
            if (previousBrowserKeyToClear.isNotBlank()) {
                cancelActiveOperationsLocked(excludeJob = excludeJob)
            }
            mutableState.value = current.copy(
                browserSessionConnected = true,
                browserSessionLabel = strings.browserSessionName,
                browserLibraryKey = importedLibraryKey,
                statusNotice = notice,
            )
            true
        }
        if (!applied) {
            return Result.failure(IllegalStateException("Sign-out interrupted the browser session import."))
        }
        return Result.success(importedLibraryKey)
    }

    suspend fun signOut() {
        val keysToClear: List<String>
        stateMutex.withLock {
            val current = mutableState.value
            keysToClear = listOfNotNull(
                current.browserLibraryKey.takeIf(String::isNotBlank),
                current.activeLibraryAccountKey?.takeIf(String::isNotBlank),
            ).map(String::trim).filter(String::isNotBlank).distinct()
            cancelActiveOperationsLocked()
            mutableState.value = AccountSessionState()
            withContext(ioDispatcher + NonCancellable) {
                storageMutex.withLock {
                    runCatching { browserSessionStore.clear() }
                    runCatching { messageStore.save("") }
                    keysToClear.forEach { key ->
                        runCatching { libraryRepo.clearYouTubeAccountSubscriptions(key) }
                    }
                }
            }
        }
    }

    suspend fun loadPersonalizedHome(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runBrowserOperation(
        operationKey = AccountOperationKey.HOME,
        requireBrowserMessage = "Import a YouTube browser session for personalized Home.",
    ) { session -> accountHistoryRepo.home(session, pageToken, language) }

    suspend fun syncAccountSubscriptions(
        language: String = languageProvider(),
    ): Result<List<YouTubeSubscription>> = runBrowserOperation(
        operationKey = AccountOperationKey.SUBSCRIPTIONS,
        requireBrowserMessage = "Import a YouTube browser session before syncing subscriptions.",
        onSuccessLocked = { ownerKey, subscriptions ->
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    libraryRepo.replaceYouTubeAccountSubscriptions(ownerKey, subscriptions)
                }
            }
        },
    ) { session -> accountHistoryRepo.subscriptions(session, language) }

    suspend fun changeSubscription(
        channelId: String,
        subscribe: Boolean,
        title: String = channelId,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.SUBSCRIPTIONS,
        requireBrowserMessage = "Import a YouTube browser session before changing subscriptions.",
        onSuccessLocked = { ownerKey, _ ->
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    libraryRepo.setYouTubeAccountSubscription(ownerKey, channelId, title.ifBlank { channelId }, subscribe)
                }
            }
        },
    ) { session -> accountHistoryRepo.changeSubscription(session, channelId, subscribe, language) }

    suspend fun loadAccountPlaylists(
        language: String = languageProvider(),
    ): Result<List<YouTubePlaylist>> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Import an active YouTube browser session to read playlists.",
    ) { session -> accountHistoryRepo.playlists(session, language) }

    suspend fun loadPlaylistVideos(
        playlistId: String,
        language: String = languageProvider(),
    ): Result<List<VideoItem>> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Import an active YouTube browser session to read playlists.",
    ) { session -> accountHistoryRepo.playlistVideos(session, playlistId, language) }

    suspend fun createPlaylist(title: String, language: String = languageProvider()): Result<YouTubePlaylist> =
        runBrowserOperation(
            operationKey = AccountOperationKey.PLAYLISTS,
            requireBrowserMessage = "Sign in to YouTube with a browser session before creating a YouTube playlist.",
        ) { session -> accountHistoryRepo.createPlaylist(session, title, language) }

    suspend fun renamePlaylist(
        playlist: YouTubePlaylist,
        title: String,
        language: String = languageProvider(),
    ): Result<YouTubePlaylist> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Sign in to YouTube with a browser session before renaming a YouTube playlist.",
    ) { session -> accountHistoryRepo.renamePlaylist(session, playlist, title, language) }

    suspend fun setPlaylistPrivacy(
        playlist: YouTubePlaylist,
        privacyStatus: String,
        language: String = languageProvider(),
    ): Result<YouTubePlaylist> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Sign in to YouTube with a browser session before changing a YouTube playlist's visibility.",
    ) { session -> accountHistoryRepo.setPlaylistPrivacy(session, playlist, privacyStatus, language) }

    suspend fun deletePlaylist(playlistId: String, language: String = languageProvider()): Result<Unit> =
        runBrowserOperation(
            operationKey = AccountOperationKey.PLAYLISTS,
            requireBrowserMessage = "Sign in to YouTube with a browser session before deleting a YouTube playlist.",
        ) { session -> accountHistoryRepo.deletePlaylist(session, playlistId, language) }

    suspend fun addToPlaylist(
        playlistId: String,
        videoId: String,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Sign in to YouTube with a browser session before changing a YouTube playlist.",
    ) { session -> accountHistoryRepo.addToPlaylist(session, playlistId, videoId, language) }

    suspend fun removeFromPlaylist(
        playlistId: String,
        playlistItemId: String,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Sign in to YouTube with a browser session before removing an item from a YouTube playlist.",
    ) { session -> accountHistoryRepo.removeFromPlaylist(session, playlistId, playlistItemId, language) }

    suspend fun movePlaylistItem(
        playlistId: String,
        playlistItemId: String,
        videoId: String,
        newPosition: Int,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Sign in to YouTube with a browser session before reordering a YouTube playlist.",
    ) { session -> accountHistoryRepo.movePlaylistItem(session, playlistId, playlistItemId, videoId, newPosition, language) }

    suspend fun loadWatchLater(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runBrowserOperation(
        operationKey = AccountOperationKey.WATCH_LATER,
        requireBrowserMessage = "Import an active YouTube browser session to read Watch later.",
    ) { session -> accountHistoryRepo.watchLater(session, pageToken, language) }

    suspend fun editWatchLater(
        videoId: String,
        add: Boolean,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.WATCH_LATER,
        requireBrowserMessage = "Import an active YouTube browser session to update Watch later.",
    ) { session -> accountHistoryRepo.editWatchLater(session, videoId, add, language) }

    suspend fun loadLikedVideos(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runBrowserOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        requireBrowserMessage = "Import a YouTube browser session to read Liked videos.",
    ) { session -> accountHistoryRepo.likedVideos(session, pageToken, language) }

    suspend fun loadHistory(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runBrowserOperation(
        operationKey = AccountOperationKey.HISTORY,
        requireBrowserMessage = "Import an active YouTube browser session.",
    ) { session -> accountHistoryRepo.page(session, pageToken, language) }

    suspend fun rateVideo(
        videoId: String,
        rating: String,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.RATE,
        requireBrowserMessage = "Import an active YouTube browser session before rating videos.",
    ) { session -> accountHistoryRepo.rateVideo(session, videoId, rating, language) }

    suspend fun postComment(
        videoId: String,
        @Suppress("UNUSED_PARAMETER") channelId: String,
        text: String,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.COMMENT,
        requireBrowserMessage = "Sign in to YouTube with a browser session before commenting.",
    ) { session -> accountHistoryRepo.postComment(session, videoId, text, language) }

    suspend fun postReply(
        parentId: String,
        text: String,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOperation(
        operationKey = AccountOperationKey.COMMENT,
        requireBrowserMessage = "Sign in to YouTube with a browser session before replying.",
    ) { session -> accountHistoryRepo.postReply(session, parentId, text, language) }

    suspend fun expireBrowserSessionIfRejected(expectedLibraryKey: String, failure: Throwable?) {
        expireBrowserSessionIfRejectedInternal(expectedLibraryKey, failure, excludeJob = null)
    }

    private suspend fun expireBrowserSessionIfRejectedInternal(
        expectedLibraryKey: String,
        failure: Throwable?,
        excludeJob: Job?,
    ) {
        if (failure !is YouTubeBrowserSessionExpiredException) return
        val strings = stringsProvider()
        stateMutex.withLock {
            val current = mutableState.value
            if (current.browserSessionConnected && current.browserLibraryKey == expectedLibraryKey) {
                cancelActiveOperationsLocked(excludeJob = excludeJob)
                mutableState.value = current.copy(
                    browserSessionConnected = false,
                    browserSessionLabel = "",
                    browserLibraryKey = "",
                    statusNotice = strings.browserSessionExpired,
                )
                withContext(ioDispatcher + NonCancellable) {
                    storageMutex.withLock {
                        runCatching { browserSessionStore.clear() }
                        runCatching { messageStore.save(strings.browserSessionExpired) }
                    }
                }
            }
        }
    }

    internal suspend fun reportBrowserImportFailed() {
        updateStatusNoticeIfGeneration(sessionGeneration, stringsProvider().browserSessionImportFailed)
    }

    private suspend fun <T> runBrowserOperation(
        operationKey: AccountOperationKey,
        requireBrowserMessage: String,
        onSuccessLocked: (suspend (ownerKey: String, value: T) -> Unit)? = null,
        block: suspend (YouTubeBrowserSession) -> T,
    ): Result<T> {
        val callerJob = currentCoroutineContext()[Job]
        val opJob: Job
        val snapshot: AccountSessionState
        val requestGeneration: Long
        val expectedOwnerKey: String

        stateMutex.withLock {
            snapshot = mutableState.value
            if (operationKey in snapshot.activeOperations) {
                return Result.failure(IllegalStateException("This YouTube account request is already in progress."))
            }
            val hasBrowser = snapshot.browserSessionConnected && snapshot.browserLibraryKey.isNotBlank()
            if (!hasBrowser) {
                return Result.failure(IllegalStateException(requireBrowserMessage))
            }
            expectedOwnerKey = snapshot.browserLibraryKey
            requestGeneration = sessionGeneration
            opJob = Job(callerJob)
            activeJobs[operationKey] = opJob
            mutableState.value = snapshot.copy(activeOperations = snapshot.activeOperations + operationKey)
        }

        try {
            val outcome: Result<T> = try {
                withContext(opJob) {
                    val result = runCatching {
                        val session = withContext(ioDispatcher) {
                            storageMutex.withLock { browserSessionStore.load() }
                        }
                            ?: throw YouTubeBrowserSessionExpiredException()
                        if (session.libraryKey(nowSeconds()) != expectedOwnerKey) {
                            throw IllegalStateException("The imported YouTube session changed. Try again.")
                        }
                        withContext(ioDispatcher) { block(session) }
                    }
                    result.exceptionOrNull()?.let { failure ->
                        if (sessionGeneration == requestGeneration && failure is YouTubeBrowserSessionExpiredException) {
                            expireBrowserSessionIfRejectedInternal(expectedOwnerKey, failure, excludeJob = opJob)
                        }
                    }
                    result
                }
            } catch (cancelled: CancellationException) {
                if (callerJob?.isCancelled == true) throw cancelled
                Result.failure(IllegalStateException("The YouTube account changed before the request finished."))
            }

            if (outcome.isFailure && outcome.exceptionOrNull() is CancellationException) {
                val cancelled = outcome.exceptionOrNull() as CancellationException
                if (callerJob?.isCancelled == true) throw cancelled
            }

            return stateMutex.withLock {
                val stillValid = sessionGeneration == requestGeneration &&
                    mutableState.value.browserSessionConnected &&
                    mutableState.value.browserLibraryKey == expectedOwnerKey
                if (!stillValid) {
                    Result.failure(IllegalStateException("The YouTube account changed before the request finished."))
                } else {
                    outcome.onSuccess { value ->
                        onSuccessLocked?.invoke(expectedOwnerKey, value)
                    }
                    outcome
                }
            }
        } finally {
            opJob.cancel()
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (activeJobs[operationKey] === opJob) {
                        activeJobs.remove(operationKey)
                    }
                    if (sessionGeneration == requestGeneration) {
                        mutableState.value = mutableState.value.copy(
                            activeOperations = mutableState.value.activeOperations - operationKey,
                        )
                    }
                }
            }
        }
    }

    private suspend fun updateStatusNoticeIfGeneration(
        requestGeneration: Long,
        message: String,
    ) {
        stateMutex.withLock {
            if (sessionGeneration != requestGeneration) return
            storageMutex.withLock { messageStore.save(message) }
            mutableState.value = mutableState.value.copy(
                statusNotice = message.takeIf(String::isNotBlank),
            )
        }
    }

    private fun cancelActiveOperationsLocked(excludeJob: Job? = null) {
        sessionGeneration++
        if (activeAuthJob !== excludeJob) {
            activeAuthJob?.cancel()
            activeAuthJob = null
        }
        activeJobs.values.forEach { job ->
            if (job !== excludeJob) job.cancel()
        }
        activeJobs.clear()
        mutableState.value = mutableState.value.copy(activeOperations = emptySet())
    }

    private fun deleteTransferFile(file: File): Boolean =
        runCatching { !file.exists() || file.delete() }.getOrDefault(false)

    companion object {
        fun create(
            context: Context,
            subscriptionStore: AccountSubscriptionStore,
            dependencies: AccountSessionDependencies? = AccountSessionDependencies.testOverride,
        ): AccountSessionController {
            dependencies?.controllerFactory?.let { factory ->
                return factory(context, subscriptionStore)
            }
            val appContext = context.applicationContext
            val historyApi = dependencies?.accountHistoryRepo ?: YouTubeAccountHistoryRepository()
            val msgStore = dependencies?.messageStore ?: GoogleAccountMessageStore(appContext)
            val browserStore = dependencies?.browserSessionStore ?: YouTubeBrowserSessionStore(appContext)
            return AccountSessionController(
                accountHistoryRepo = historyApi,
                browserSessionStore = browserStore,
                libraryRepo = dependencies?.subscriptionStore ?: subscriptionStore,
                messageStore = msgStore,
                stringsProvider = { androidAccountStrings(appContext) },
                languageProvider = { com.lowtube.android.AppLocale.language(appContext) },
            )
        }
    }
}
