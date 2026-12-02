package com.lowtube.android.data

import android.content.Context
import android.content.SharedPreferences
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
    val googleDisplayName: String = "",
    val googleEmail: String = "",
    val googlePictureUrl: String = "",
    val browserSessionConnected: Boolean = false,
    val browserSessionLabel: String = "",
    val browserLibraryKey: String = "",
    val googleSignInConfigured: Boolean = false,
    val googleSignInBusy: Boolean = false,
    val activeOperations: Set<AccountOperationKey> = emptySet(),
    val statusNotice: String? = null,
    val authDiagnostics: String? = null,
    val firstRunYouTubeMessage: String = "",
) {
    val activeLibraryAccountKey: String?
        get() = when {
            googleEmail.isNotBlank() -> googleEmail
            browserSessionConnected && browserLibraryKey.isNotBlank() -> browserLibraryKey
            else -> null
        }
}

interface AccountMessageStore {
    fun load(): String
    fun save(message: String)
}

interface AccountPreferencesStore {
    fun getString(key: String, default: String = ""): String
    fun putAccountProfile(name: String, email: String, avatarUrl: String)
    fun clearAccountProfile()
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

class SharedPreferencesAccountPreferencesStore(
    private val preferences: SharedPreferences,
) : AccountPreferencesStore {
    override fun getString(key: String, default: String): String =
        preferences.getString(key, default).orEmpty()

    override fun putAccountProfile(name: String, email: String, avatarUrl: String) {
        preferences.edit()
            .putString(KEY_ACCOUNT_NAME, name)
            .putString(KEY_ACCOUNT_EMAIL, email)
            .putString(KEY_ACCOUNT_AVATAR_URL, avatarUrl)
            .apply()
    }

    override fun clearAccountProfile() {
        preferences.edit()
            .remove(KEY_ACCOUNT_NAME)
            .remove(KEY_ACCOUNT_EMAIL)
            .remove(KEY_ACCOUNT_AVATAR_URL)
            .apply()
    }

    companion object {
        const val KEY_ACCOUNT_NAME = "google_account_name"
        const val KEY_ACCOUNT_EMAIL = "google_account_email"
        const val KEY_ACCOUNT_AVATAR_URL = "google_account_avatar_url"
    }
}

class InMemoryAccountPreferencesStore(
    initialValues: Map<String, String> = emptyMap(),
) : AccountPreferencesStore {
    private val values = initialValues.toMutableMap()

    override fun getString(key: String, default: String): String = values[key] ?: default

    override fun putAccountProfile(name: String, email: String, avatarUrl: String) {
        values[SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_NAME] = name
        values[SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL] = email
        values[SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_AVATAR_URL] = avatarUrl
    }

    override fun clearAccountProfile() {
        values.remove(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_NAME)
        values.remove(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL)
        values.remove(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_AVATAR_URL)
    }
}

data class AccountStrings(
    val profileLocalNote: String = "Signed in locally on this device.",
    val signInCancelled: String = "Google sign-in was cancelled.",
    val signInNoCredential: String = "No Google account was selected or available on this device.",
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
    profileLocalNote = context.getString(R.string.account_profile_local_note),
    signInCancelled = context.getString(R.string.account_sign_in_cancelled),
    signInNoCredential = context.getString(R.string.account_sign_in_no_credential),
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
    val authGateway: GoogleAuthGateway? = null,
    val dataApiRepo: YouTubeDataApiRepository? = null,
    internal val accountHistoryRepo: YouTubeAccountHistoryRepository? = null,
    internal val browserSessionStore: BrowserSessionStorage? = null,
    val messageStore: AccountMessageStore? = null,
    val preferencesStore: AccountPreferencesStore? = null,
    val subscriptionStore: AccountSubscriptionStore? = null,
    val googleSignInConfigured: Boolean? = null,
    val controllerFactory: ((Context, AccountSubscriptionStore) -> AccountSessionController)? = null,
) {
    constructor(
        authGateway: GoogleAuthGateway? = null,
        dataApiRepo: YouTubeDataApiRepository? = null,
        messageStore: AccountMessageStore? = null,
        preferencesStore: AccountPreferencesStore? = null,
        subscriptionStore: AccountSubscriptionStore? = null,
        googleSignInConfigured: Boolean? = null,
        controllerFactory: ((Context, AccountSubscriptionStore) -> AccountSessionController)? = null,
    ) : this(
        authGateway = authGateway,
        dataApiRepo = dataApiRepo,
        accountHistoryRepo = null,
        browserSessionStore = null,
        messageStore = messageStore,
        preferencesStore = preferencesStore,
        subscriptionStore = subscriptionStore,
        googleSignInConfigured = googleSignInConfigured,
        controllerFactory = controllerFactory,
    )

    companion object {
        @Volatile
        var testOverride: AccountSessionDependencies? = null
    }
}

val LocalAccountSessionController = staticCompositionLocalOf<AccountSessionController?> { null }

class AccountSessionController internal constructor(
    private val authGateway: GoogleAuthGateway,
    private val dataApiRepo: YouTubeDataApiRepository,
    private val accountHistoryRepo: YouTubeAccountHistoryRepository,
    private val browserSessionStore: BrowserSessionStorage,
    private val libraryRepo: AccountSubscriptionStore,
    private val messageStore: AccountMessageStore,
    private val preferencesStore: AccountPreferencesStore = InMemoryAccountPreferencesStore(),
    private val stringsProvider: () -> AccountStrings = { AccountStrings() },
    private val languageProvider: () -> String = { "en" },
    googleSignInConfigured: Boolean = false,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    private val resolutionHandler: (suspend (AuthTokenResult.ResolutionRequired) -> AuthTokenResult)? = null,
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
        val restoredEmail = preferencesStore.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL)
        val restoredName = preferencesStore.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_NAME)
        val restoredAvatar = GoogleProfileAvatarPolicy.validate(
            preferencesStore.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_AVATAR_URL),
        )
        val restoredMessage = messageStore.load().takeIf(String::isNotBlank)
        val strings = stringsProvider()
        val initialDisplayName = if (restoredEmail.isNotBlank()) {
            restoredName
        } else if (restoredBrowserSession != null) {
            restoredName.ifBlank { strings.browserSessionName }
        } else {
            restoredName
        }
        mutableState = MutableStateFlow(
            AccountSessionState(
                googleDisplayName = initialDisplayName,
                googleEmail = restoredEmail,
                googlePictureUrl = restoredAvatar,
                browserSessionConnected = restoredBrowserSession != null,
                browserSessionLabel = if (restoredBrowserSession != null) strings.browserSessionName else "",
                browserLibraryKey = restoredBrowserKey,
                googleSignInConfigured = googleSignInConfigured,
                statusNotice = restoredMessage,
            ),
        )
        state = mutableState.asStateFlow()
    }

    internal val currentGeneration: Long
        get() = sessionGeneration

    suspend fun signInWithGoogle(activityContext: Context? = null): Result<GoogleAccountProfile> {
        val callerJob = currentCoroutineContext()[Job]
        var authJob: Job? = null
        var requestGeneration = -1L
        val started = stateMutex.withLock {
            if (mutableState.value.googleSignInBusy) return@withLock false
            requestGeneration = sessionGeneration
            authJob = Job(callerJob).also { activeAuthJob = it }
            mutableState.value = mutableState.value.copy(
                googleSignInBusy = true,
                statusNotice = null,
                authDiagnostics = null,
            )
            true
        }
        if (!started) return Result.failure(IllegalStateException("Google sign-in is already in progress."))
        val strings = stringsProvider()
        return try {
            val result = withContext(authJob!!) {
                val firstAttempt = authGateway.signIn(activityContext, filterByAuthorized = true)
                if (firstAttempt is GoogleSignInResult.NoCredential) {
                    authGateway.signIn(activityContext, filterByAuthorized = false)
                } else {
                    firstAttempt
                }
            }
            when (result) {
                is GoogleSignInResult.Success -> {
                    val validatedAvatar = GoogleProfileAvatarPolicy.validate(result.profile.pictureUrl)
                    val profile = result.profile.copy(pictureUrl = validatedAvatar)
                    stateMutex.withLock {
                        if (sessionGeneration != requestGeneration) {
                            return@withLock Result.failure(IllegalStateException("Sign-out interrupted the sign-in request."))
                        }
                        val current = mutableState.value
                        val accountChanged = (current.googleEmail.isNotBlank() &&
                            !current.googleEmail.equals(profile.email, ignoreCase = true)) ||
                            (current.googleEmail.isBlank() && current.browserSessionConnected)
                        if (accountChanged) {
                            cancelActiveOperationsLocked(excludeJob = authJob)
                        }
                        storageMutex.withLock {
                            preferencesStore.putAccountProfile(profile.displayName, profile.email, validatedAvatar)
                            messageStore.save(strings.profileLocalNote)
                        }
                        mutableState.value = mutableState.value.copy(
                            googleDisplayName = profile.displayName,
                            googleEmail = profile.email,
                            googlePictureUrl = validatedAvatar,
                            googleSignInBusy = false,
                            statusNotice = strings.profileLocalNote,
                            authDiagnostics = null,
                            firstRunYouTubeMessage = if (accountChanged) "" else current.firstRunYouTubeMessage,
                        )
                        Result.success(profile)
                    }
                }
                GoogleSignInResult.Cancelled -> {
                    updateStatusNoticeIfGeneration(requestGeneration, strings.signInCancelled)
                    Result.failure(IllegalStateException(strings.signInCancelled))
                }
                GoogleSignInResult.NoCredential -> {
                    updateStatusNoticeIfGeneration(requestGeneration, strings.signInNoCredential)
                    Result.failure(IllegalStateException(strings.signInNoCredential))
                }
                is GoogleSignInResult.Error -> {
                    updateStatusNoticeIfGeneration(requestGeneration, result.message, diagnostics = result.message)
                    Result.failure(result.cause ?: IllegalStateException(result.message))
                }
            }
        } catch (cancelled: CancellationException) {
            if (callerJob?.isCancelled == true) throw cancelled
            Result.failure(IllegalStateException("Sign-out interrupted the sign-in request."))
        } finally {
            authJob?.cancel()
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (activeAuthJob === authJob) {
                        activeAuthJob = null
                        if (mutableState.value.googleSignInBusy) {
                            mutableState.value = mutableState.value.copy(googleSignInBusy = false)
                        }
                    }
                }
            }
        }
    }

    suspend fun importBrowserCookies(uri: Uri? = null, transferFile: File? = null): Result<String> {
        if (uri == null && transferFile == null) {
            return Result.failure(IllegalArgumentException("No cookie source was provided."))
        }
        val callerJob = currentCoroutineContext()[Job]
        var authJob: Job? = null
        var requestGeneration = -1L
        val started = stateMutex.withLock {
            if (mutableState.value.googleSignInBusy) return@withLock false
            requestGeneration = sessionGeneration
            authJob = Job(callerJob).also { activeAuthJob = it }
            mutableState.value = mutableState.value.copy(
                googleSignInBusy = true,
                statusNotice = null,
                authDiagnostics = null,
            )
            true
        }
        if (!started) return Result.failure(IllegalStateException("Another sign-in or import is already in progress."))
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
            updateStatusNoticeIfGeneration(requestGeneration, message, diagnostics = failure.message)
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
                        if (mutableState.value.googleSignInBusy) {
                            mutableState.value = mutableState.value.copy(googleSignInBusy = false)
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
            if (mutableState.value.googleSignInBusy) return@withLock false
            requestGeneration = sessionGeneration
            authJob = Job(callerJob).also { activeAuthJob = it }
            mutableState.value = mutableState.value.copy(googleSignInBusy = true, statusNotice = null, authDiagnostics = null)
            true
        }
        if (!started) return Result.failure(IllegalStateException("Another sign-in or import is already in progress."))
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
            updateStatusNoticeIfGeneration(requestGeneration, strings.browserSessionVerifyFailed, diagnostics = failure.message)
            Result.failure(failure)
        } finally {
            authJob?.cancel()
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (activeAuthJob === authJob) {
                        activeAuthJob = null
                        if (mutableState.value.googleSignInBusy) {
                            mutableState.value = mutableState.value.copy(googleSignInBusy = false)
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
            if (previousBrowserKeyToClear.isNotBlank() && current.googleEmail.isBlank()) {
                cancelActiveOperationsLocked(excludeJob = excludeJob)
            }
            mutableState.value = current.copy(
                browserSessionConnected = true,
                browserSessionLabel = strings.browserSessionName,
                browserLibraryKey = importedLibraryKey,
                googleDisplayName = if (current.googleEmail.isBlank()) strings.browserSessionName else current.googleDisplayName,
                statusNotice = notice,
                authDiagnostics = null,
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
        val emailToRevoke: String?
        stateMutex.withLock {
            val current = mutableState.value
            keysToClear = listOfNotNull(
                current.googleEmail.takeIf(String::isNotBlank),
                current.browserLibraryKey.takeIf(String::isNotBlank),
                current.activeLibraryAccountKey?.takeIf(String::isNotBlank),
            ).map(String::trim).filter(String::isNotBlank).distinct()
            emailToRevoke = current.googleEmail.takeIf(String::isNotBlank)
            cancelActiveOperationsLocked()
            mutableState.value = AccountSessionState(
                googleSignInConfigured = current.googleSignInConfigured,
            )
            withContext(ioDispatcher + NonCancellable) {
                storageMutex.withLock {
                    runCatching { browserSessionStore.clear() }
                    runCatching { messageStore.save("") }
                    runCatching { preferencesStore.clearAccountProfile() }
                    keysToClear.forEach { key ->
                        runCatching { libraryRepo.clearYouTubeAccountSubscriptions(key) }
                    }
                }
            }
        }
        withContext(ioDispatcher) {
            runCatching { authGateway.signOut(emailToRevoke) }
        }
    }

    suspend fun loadPersonalizedHome(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runAccountOperation(
        operationKey = AccountOperationKey.HOME,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE,
        requireIdentityMessage = "Sign in with Google or import a YouTube browser session for personalized Home.",
        preferBrowser = true,
        googleBlock = { token -> accountHistoryRepo.home(token, pageToken, language) },
        browserBlock = { session -> accountHistoryRepo.home(session, pageToken, language) },
    )

    suspend fun syncAccountSubscriptions(
        language: String = languageProvider(),
    ): Result<List<YouTubeSubscription>> = runAccountOperation(
        operationKey = AccountOperationKey.SUBSCRIPTIONS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE,
        requireIdentityMessage = "Sign in with Google or import a YouTube browser session before syncing subscriptions.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.subscriptions(token) },
        browserBlock = { session -> accountHistoryRepo.subscriptions(session, language) },
        onSuccessLocked = { ownerKey, subscriptions ->
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    libraryRepo.replaceYouTubeAccountSubscriptions(ownerKey, subscriptions)
                }
            }
        },
    )

    suspend fun changeSubscription(
        channelId: String,
        subscribe: Boolean,
        title: String = channelId,
        language: String = languageProvider(),
    ): Result<Unit> = runAccountOperation(
        operationKey = AccountOperationKey.SUBSCRIPTIONS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
        requireIdentityMessage = "Sign in with Google or import a YouTube browser session before changing subscriptions.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.setSubscription(token, channelId, subscribe) },
        browserBlock = { session -> accountHistoryRepo.changeSubscription(session, channelId, subscribe, language) },
        onSuccessLocked = { ownerKey, _ ->
            withContext(ioDispatcher) {
                storageMutex.withLock {
                    libraryRepo.setYouTubeAccountSubscription(ownerKey, channelId, title.ifBlank { channelId }, subscribe)
                }
            }
        },
    )

    suspend fun loadAccountPlaylists(
        language: String = languageProvider(),
    ): Result<List<YouTubePlaylist>> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE,
        requireIdentityMessage = "Sign in with Google or import an active YouTube browser session to read playlists.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.userPlaylists(token) },
        browserBlock = { session -> accountHistoryRepo.playlists(session, language) },
    )

    suspend fun loadPlaylistVideos(
        playlistId: String,
        language: String = languageProvider(),
    ): Result<List<VideoItem>> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE,
        requireIdentityMessage = "Sign in with Google or import an active YouTube browser session to read playlists.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.playlistVideos(token, playlistId) },
        browserBlock = { session -> accountHistoryRepo.playlistVideos(session, playlistId, language) },
    )

    suspend fun createPlaylist(title: String, language: String = languageProvider()): Result<YouTubePlaylist> =
        runAccountOperation(
            operationKey = AccountOperationKey.PLAYLISTS,
            googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
            requireIdentityMessage = "Sign in to YouTube with a browser session before creating a YouTube playlist.",
            preferBrowser = true,
            googleBlock = { token -> dataApiRepo.createPrivatePlaylist(token, title) },
            browserBlock = { session -> accountHistoryRepo.createPlaylist(session, title, language) },
        )

    suspend fun renamePlaylist(
        playlist: YouTubePlaylist,
        title: String,
        language: String = languageProvider(),
    ): Result<YouTubePlaylist> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
        requireIdentityMessage = "Sign in to YouTube with a browser session before renaming a YouTube playlist.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.renamePlaylist(token, playlist, title) },
        browserBlock = { session -> accountHistoryRepo.renamePlaylist(session, playlist, title, language) },
    )

    suspend fun setPlaylistPrivacy(
        playlist: YouTubePlaylist,
        privacyStatus: String,
        language: String = languageProvider(),
    ): Result<YouTubePlaylist> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
        requireIdentityMessage = "Sign in to YouTube with a browser session before changing a YouTube playlist's visibility.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.setPlaylistPrivacy(token, playlist, privacyStatus) },
        browserBlock = { session -> accountHistoryRepo.setPlaylistPrivacy(session, playlist, privacyStatus, language) },
    )

    suspend fun deletePlaylist(playlistId: String, language: String = languageProvider()): Result<Unit> =
        runAccountOperation(
            operationKey = AccountOperationKey.PLAYLISTS,
            googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
            requireIdentityMessage = "Sign in to YouTube with a browser session before deleting a YouTube playlist.",
            preferBrowser = true,
            googleBlock = { token -> dataApiRepo.deletePlaylist(token, playlistId) },
            browserBlock = { session -> accountHistoryRepo.deletePlaylist(session, playlistId, language) },
        )

    suspend fun addToPlaylist(
        playlistId: String,
        videoId: String,
        language: String = languageProvider(),
    ): Result<Unit> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
        requireIdentityMessage = "Sign in to YouTube with a browser session before changing a YouTube playlist.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.addVideoToPlaylist(token, playlistId, videoId) },
        browserBlock = { session -> accountHistoryRepo.addToPlaylist(session, playlistId, videoId, language) },
    )

    suspend fun removeFromPlaylist(
        playlistId: String,
        playlistItemId: String,
        language: String = languageProvider(),
    ): Result<Unit> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
        requireIdentityMessage = "Sign in to YouTube with a browser session before removing an item from a YouTube playlist.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.removePlaylistItem(token, playlistId, playlistItemId) },
        browserBlock = { session -> accountHistoryRepo.removeFromPlaylist(session, playlistId, playlistItemId, language) },
    )

    suspend fun movePlaylistItem(
        playlistId: String,
        playlistItemId: String,
        videoId: String,
        newPosition: Int,
        language: String = languageProvider(),
    ): Result<Unit> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
        requireIdentityMessage = "Sign in to YouTube with a browser session before reordering a YouTube playlist.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.movePlaylistItem(token, playlistId, playlistItemId, videoId, newPosition) },
        browserBlock = { session -> accountHistoryRepo.movePlaylistItem(session, playlistId, playlistItemId, videoId, newPosition, language) },
    )

    suspend fun loadWatchLater(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runBrowserOnlyOperation(
        operationKey = AccountOperationKey.WATCH_LATER,
        requireBrowserMessage = "Import an active YouTube browser session to read Watch later.",
    ) { session -> accountHistoryRepo.watchLater(session, pageToken, language) }

    suspend fun editWatchLater(
        videoId: String,
        add: Boolean,
        language: String = languageProvider(),
    ): Result<Unit> = runBrowserOnlyOperation(
        operationKey = AccountOperationKey.WATCH_LATER,
        requireBrowserMessage = "Import an active YouTube browser session to update Watch later.",
    ) { session -> accountHistoryRepo.editWatchLater(session, videoId, add, language) }

    suspend fun loadLikedVideos(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runAccountOperation(
        operationKey = AccountOperationKey.PLAYLISTS,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE,
        requireIdentityMessage = "Sign in with Google or import a YouTube browser session to read Liked videos.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.likedVideos(token, pageToken) },
        browserBlock = { session -> accountHistoryRepo.likedVideos(session, pageToken, language) },
    )

    suspend fun loadHistory(
        pageToken: String? = null,
        language: String = languageProvider(),
    ): Result<SearchPage> = runAccountOperation(
        operationKey = AccountOperationKey.HISTORY,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE,
        requireIdentityMessage = "Connect a Google account or import an active YouTube browser session.",
        preferBrowser = true,
        googleBlock = { token -> accountHistoryRepo.page(token, pageToken, language) },
        browserBlock = { session -> accountHistoryRepo.page(session, pageToken, language) },
    )

    suspend fun rateVideo(
        videoId: String,
        rating: String,
        language: String = languageProvider(),
    ): Result<Unit> = runAccountOperation(
        operationKey = AccountOperationKey.RATE,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_MANAGE_SCOPE,
        requireIdentityMessage = "Sign in with Google or import an active YouTube browser session before rating videos.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.rateVideo(token, videoId, rating) },
        browserBlock = { session -> accountHistoryRepo.rateVideo(session, videoId, rating, language) },
    )

    suspend fun postComment(
        videoId: String,
        channelId: String,
        text: String,
        language: String = languageProvider(),
    ): Result<Unit> = runAccountOperation(
        operationKey = AccountOperationKey.COMMENT,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_COMMENT_SCOPE,
        requireIdentityMessage = "Sign in to YouTube with a browser session before commenting.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.postVideoComment(token, videoId, channelId, text) },
        browserBlock = { session -> accountHistoryRepo.postComment(session, videoId, text, language) },
    )

    suspend fun postReply(
        parentId: String,
        text: String,
        language: String = languageProvider(),
    ): Result<Unit> = runAccountOperation(
        operationKey = AccountOperationKey.COMMENT,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_COMMENT_SCOPE,
        requireIdentityMessage = "Sign in to YouTube with a browser session before replying.",
        preferBrowser = true,
        googleBlock = { token -> dataApiRepo.postCommentReply(token, parentId, text) },
        browserBlock = { session -> accountHistoryRepo.postReply(session, parentId, text, language) },
    )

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
            if (current.browserSessionConnected && current.googleEmail.isBlank() &&
                current.browserLibraryKey == expectedLibraryKey
            ) {
                cancelActiveOperationsLocked(excludeJob = excludeJob)
                mutableState.value = current.copy(
                    browserSessionConnected = false,
                    browserSessionLabel = "",
                    browserLibraryKey = "",
                    googleDisplayName = "",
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

    fun clearFirstRunMessage() {
        mutableState.value = mutableState.value.copy(firstRunYouTubeMessage = "")
    }

    fun setFirstRunMessage(message: String) {
        mutableState.value = mutableState.value.copy(firstRunYouTubeMessage = message)
    }

    internal suspend fun reportBrowserImportFailed() {
        updateStatusNoticeIfGeneration(sessionGeneration, stringsProvider().browserSessionImportFailed)
    }

    private suspend fun <T> runGoogleOnlyOperation(
        operationKey: AccountOperationKey,
        googleScope: String,
        requireGoogleMessage: String,
        block: suspend (String) -> T,
    ): Result<T> = runAccountOperation(
        operationKey = operationKey,
        googleScope = googleScope,
        requireIdentityMessage = requireGoogleMessage,
        googleOnly = true,
        googleBlock = block,
        browserBlock = { throw IllegalStateException(requireGoogleMessage) },
    )

    private suspend fun <T> runBrowserOnlyOperation(
        operationKey: AccountOperationKey,
        requireBrowserMessage: String,
        block: suspend (YouTubeBrowserSession) -> T,
    ): Result<T> = runAccountOperation(
        operationKey = operationKey,
        googleScope = PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE,
        requireIdentityMessage = requireBrowserMessage,
        browserOnly = true,
        googleBlock = { throw IllegalStateException(requireBrowserMessage) },
        browserBlock = block,
    )

    private suspend fun <T> runAccountOperation(
        operationKey: AccountOperationKey,
        googleScope: String,
        requireIdentityMessage: String,
        googleOnly: Boolean = false,
        browserOnly: Boolean = false,
        preferBrowser: Boolean = false,
        googleBlock: suspend (String) -> T,
        browserBlock: suspend (YouTubeBrowserSession) -> T,
        onSuccessLocked: (suspend (ownerKey: String, value: T) -> Unit)? = null,
    ): Result<T> {
        val callerJob = currentCoroutineContext()[Job]
        val opJob: Job
        val snapshot: AccountSessionState
        val requestGeneration: Long
        val useGoogle: Boolean
        val expectedOwnerKey: String

        stateMutex.withLock {
            snapshot = mutableState.value
            if (operationKey in snapshot.activeOperations) {
                return Result.failure(IllegalStateException("This YouTube account request is already in progress."))
            }
            val hasGoogle = snapshot.googleEmail.isNotBlank()
            val hasBrowser = snapshot.browserSessionConnected && snapshot.browserLibraryKey.isNotBlank()
            useGoogle = when {
                browserOnly -> false
                googleOnly -> hasGoogle
                preferBrowser && hasBrowser -> false
                hasGoogle -> true
                else -> false
            }
            if (googleOnly && !hasGoogle) {
                return Result.failure(IllegalStateException(requireIdentityMessage))
            }
            if (browserOnly && (hasGoogle || !hasBrowser)) {
                return Result.failure(IllegalStateException(requireIdentityMessage))
            }
            if (!useGoogle && !hasBrowser) {
                return Result.failure(IllegalStateException(requireIdentityMessage))
            }
            expectedOwnerKey = if (useGoogle) snapshot.googleEmail else snapshot.browserLibraryKey
            requestGeneration = sessionGeneration
            opJob = Job(callerJob)
            activeJobs[operationKey] = opJob
            mutableState.value = snapshot.copy(activeOperations = snapshot.activeOperations + operationKey)
        }

        try {
            val outcome: Result<T> = try {
                withContext(opJob) {
                    if (useGoogle) {
                        val tokenResult = resolveScopeToken(googleScope, expectedOwnerKey)
                        when (tokenResult) {
                            is AuthTokenResult.Success -> runCatching {
                                withContext(ioDispatcher) { googleBlock(tokenResult.accessToken) }
                            }
                            is AuthTokenResult.Cancelled -> {
                                stateMutex.withLock {
                                    if (sessionGeneration == requestGeneration) {
                                        mutableState.value = mutableState.value.copy(authDiagnostics = tokenResult.diagnostics)
                                    }
                                }
                                Result.failure(IllegalStateException("YouTube permission request was cancelled."))
                            }
                            is AuthTokenResult.Error -> {
                                Result.failure(tokenResult.cause ?: IllegalStateException(tokenResult.message))
                            }
                            is AuthTokenResult.ResolutionRequired -> {
                                Result.failure(IllegalStateException("YouTube permission resolution was not completed."))
                            }
                        }
                    } else {
                        val result = runCatching {
                            val session = withContext(ioDispatcher) {
                                storageMutex.withLock { browserSessionStore.load() }
                            }
                                ?: throw YouTubeBrowserSessionExpiredException()
                            if (session.libraryKey(nowSeconds()) != expectedOwnerKey) {
                                throw IllegalStateException("The imported YouTube session changed. Try again.")
                            }
                            withContext(ioDispatcher) { browserBlock(session) }
                        }
                        result.exceptionOrNull()?.let { failure ->
                            if (sessionGeneration == requestGeneration && failure is YouTubeBrowserSessionExpiredException) {
                                expireBrowserSessionIfRejectedInternal(expectedOwnerKey, failure, excludeJob = opJob)
                            }
                        }
                        result
                    }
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
                val stillValid = sessionGeneration == requestGeneration && (
                    if (useGoogle) mutableState.value.googleEmail.equals(expectedOwnerKey, ignoreCase = true)
                    else mutableState.value.browserSessionConnected && mutableState.value.browserLibraryKey == expectedOwnerKey
                )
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

    private suspend fun resolveScopeToken(scope: String, accountEmail: String): AuthTokenResult {
        val initial = authGateway.authorizeYouTubeScope(scope, accountEmail)
        if (initial !is AuthTokenResult.ResolutionRequired) return initial
        return initial.launcher?.invoke()
            ?: resolutionHandler?.invoke(initial)
            ?: AuthTokenResult.Cancelled("YouTube permission resolution is unavailable.")
    }

    private suspend fun updateStatusNoticeIfGeneration(
        requestGeneration: Long,
        message: String,
        diagnostics: String? = null,
    ) {
        stateMutex.withLock {
            if (sessionGeneration != requestGeneration) return
            storageMutex.withLock { messageStore.save(message) }
            mutableState.value = mutableState.value.copy(
                statusNotice = message.takeIf(String::isNotBlank),
                authDiagnostics = diagnostics ?: mutableState.value.authDiagnostics,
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
            resolutionLauncher: (suspend (android.content.IntentSender) -> AuthTokenResult)? = null,
        ): AccountSessionController {
            dependencies?.controllerFactory?.let { factory ->
                return factory(context, subscriptionStore)
            }
            val appContext = context.applicationContext
            val preferences = appContext.getSharedPreferences("lowtube_settings", Context.MODE_PRIVATE)
            val dataApi = dependencies?.dataApiRepo ?: YouTubeDataApiRepository()
            val historyApi = dependencies?.accountHistoryRepo ?: YouTubeAccountHistoryRepository()
            val prefsStore = dependencies?.preferencesStore ?: SharedPreferencesAccountPreferencesStore(preferences)
            val msgStore = dependencies?.messageStore ?: GoogleAccountMessageStore(appContext)
            val browserStore = dependencies?.browserSessionStore ?: YouTubeBrowserSessionStore(appContext)
            if (dependencies == null &&
                prefsStore.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL).isNotBlank()
            ) {
                prefsStore.clearAccountProfile()
            }
            val authGateway = dependencies?.authGateway ?: PlayServicesGoogleAuthGateway(
                appContext = appContext,
                currentAccountEmailProvider = {
                    prefsStore.getString(SharedPreferencesAccountPreferencesStore.KEY_ACCOUNT_EMAIL)
                },
                revokeAccessToken = { token -> dataApi.revokeAccess(token) },
                resolutionLauncher = resolutionLauncher,
            )
            val configured = dependencies?.googleSignInConfigured ?: false
            return AccountSessionController(
                authGateway = authGateway,
                dataApiRepo = dataApi,
                accountHistoryRepo = historyApi,
                browserSessionStore = browserStore,
                libraryRepo = dependencies?.subscriptionStore ?: subscriptionStore,
                messageStore = msgStore,
                preferencesStore = prefsStore,
                stringsProvider = { androidAccountStrings(appContext) },
                languageProvider = { com.lowtube.android.AppLocale.language(appContext) },
                googleSignInConfigured = configured,
                resolutionHandler = { resolution ->
                    if (resolutionLauncher != null && resolution.intentSender != null) {
                        resolutionLauncher(resolution.intentSender)
                    } else {
                        AuthTokenResult.Cancelled("YouTube permission resolution is unavailable.")
                    }
                },
            )
        }
    }
}
