package com.lowtube.android

import android.os.Bundle
import android.os.Build
import android.content.res.Configuration
import android.app.PictureInPictureParams
import android.util.Rational
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.accounts.Account
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.lowtube.android.data.GoogleAccountProfile
import com.lowtube.android.data.GoogleAccountMessageStore
import com.lowtube.android.data.GoogleAuthorizationDiagnostics
import com.lowtube.android.data.GoogleProfileAvatarPolicy
import com.lowtube.android.data.DownloadStreamPreferences
import com.lowtube.android.data.FirstRunSetupPreferences
import com.lowtube.android.data.YouTubeDataApiRepository
import com.lowtube.android.data.YouTubeAccountHistoryRepository
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeBrowserSessionStore
import com.lowtube.android.data.YouTubeBrowserSessionExpiredException
import com.lowtube.android.model.SearchPage
import com.lowtube.android.model.VideoItem
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.model.YouTubePlaylist
import com.lowtube.android.data.PlaybackStreamPreferences
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import com.lowtube.android.ui.theme.LowTubeTheme
import com.lowtube.android.data.UiScaleOptions
import com.lowtube.android.ui.playback.PlaybackPictureInPicturePolicy
import com.lowtube.android.ui.onboarding.FirstRunSetupScreen

class MainActivity : ComponentActivity() {
  private var openDownloadsRequested by mutableStateOf(false)
  private data class YoutubeSubscriptionChange(
    val accountEmail: String,
    val channelId: String,
    val subscribe: Boolean,
    val generation: Int,
    val completion: (Result<Unit>) -> Unit,
  )

  private var darkTheme by mutableStateOf(true)
  private var uiScale by mutableStateOf(UiScaleOptions.DEFAULT)
  private var firstRunComplete by mutableStateOf(false)
  private var externalYoutubeUrl by mutableStateOf<String?>(null)
  private var externalYoutubeRequestId by mutableIntStateOf(0)
  private var navigationBackHandler: (() -> Boolean)? = null
  private var pictureInPictureAspectRatio = Rational(16, 9)
  private var googleAccountName by mutableStateOf("")
  private var googleAccountEmail by mutableStateOf("")
  private var googleAccountAvatarUrl by mutableStateOf("")
  private var googleAccountMessage by mutableStateOf("")
  private var firstRunYouTubeMessage by mutableStateOf("")
  private var googleAccountMessageStore: GoogleAccountMessageStore? = null
  private var youtubeBrowserSessionStore: YouTubeBrowserSessionStore? = null
  private var youtubeBrowserSessionConnected by mutableStateOf(false)
  private var youtubeBrowserLibraryKey by mutableStateOf("")
  private var googleSignInBusy by mutableStateOf(false)
  private var youtubeSyncBusy by mutableStateOf(false)
  private var pictureInPictureEligible = false
  private var inPictureInPictureMode by mutableStateOf(false)
  private var pendingYoutubeSync: ((Result<List<YouTubeSubscription>>) -> Unit)? = null
  private var pendingYoutubeReadAuthorization: ((Result<AuthorizationResult>) -> Unit)? = null
  private var pendingYoutubeSubscriptionChange: YoutubeSubscriptionChange? = null
  private var pendingYoutubeAccountEmail = ""
  private var youtubeSyncGeneration = 0
  private val youtubeDataApi = YouTubeDataApiRepository()
  private val youtubeAccountHistoryApi = YouTubeAccountHistoryRepository()
  private val youtubeCookieFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) importYouTubeBrowserSession(uri)
  }
  private val youtubeAuthorizationLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
    val subscriptionChange = pendingYoutubeSubscriptionChange
    if (subscriptionChange != null) {
      pendingYoutubeSubscriptionChange = null
      if (result.resultCode != RESULT_OK) {
        youtubeSyncBusy = false
        subscriptionChange.completion(Result.failure(IllegalStateException("YouTube permission request was cancelled.")))
        return@registerForActivityResult
      }
      try {
        val data = result.data ?: throw IllegalStateException("YouTube authorization returned no result.")
        val authorization = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)
        useYoutubeSubscriptionAuthorization(authorization, subscriptionChange)
      } catch (failure: Exception) {
        youtubeSyncBusy = false
        subscriptionChange.completion(Result.failure(IllegalStateException(accountAuthorizationError(failure))))
      }
      return@registerForActivityResult
    }
    val readAuthorization = pendingYoutubeReadAuthorization
    if (readAuthorization != null) {
      pendingYoutubeReadAuthorization = null
      if (result.resultCode != RESULT_OK) {
        readAuthorization(Result.failure(IllegalStateException("YouTube permission request was cancelled.")))
      } else {
        try {
          val data = result.data ?: throw IllegalStateException("YouTube authorization returned no result.")
          readAuthorization(Result.success(Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)))
        } catch (failure: Exception) {
          readAuthorization(Result.failure(IllegalStateException(accountAuthorizationError(failure))))
        }
      }
      return@registerForActivityResult
    }
    val completion = pendingYoutubeSync
    pendingYoutubeSync = null
    if (completion == null) return@registerForActivityResult
    if (result.resultCode != RESULT_OK) {
      youtubeSyncBusy = false
      completion(Result.failure(IllegalStateException("YouTube permission request was cancelled.")))
      return@registerForActivityResult
    }
    try {
      val data = result.data ?: throw IllegalStateException("YouTube authorization returned no result.")
      val authorization = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)
      useYoutubeAuthorization(authorization, completion)
    } catch (failure: Exception) {
      youtubeSyncBusy = false
      completion(Result.failure(IllegalStateException(accountAuthorizationError(failure))))
    }
  }

  override fun attachBaseContext(newBase: Context) {
    super.attachBaseContext(AppLocale.wrap(newBase))
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    acceptExternalYoutubeIntent(intent)
    openDownloadsRequested = intent?.action == ACTION_OPEN_DOWNLOADS
    val preferences = getSharedPreferences("lowtube_settings", MODE_PRIVATE)
    googleAccountMessageStore = GoogleAccountMessageStore(this)
    youtubeBrowserSessionStore = YouTubeBrowserSessionStore(this)
    val restoredBrowserSession = youtubeBrowserSessionStore?.load()
    youtubeBrowserSessionConnected = restoredBrowserSession != null
    youtubeBrowserLibraryKey = restoredBrowserSession?.libraryKey().orEmpty()
    googleAccountMessage = googleAccountMessageStore?.load().orEmpty()
    darkTheme = preferences.getBoolean("dark_theme", true)
    uiScale = UiScaleOptions.normalize(preferences.getFloat("ui_scale", UiScaleOptions.DEFAULT))
    firstRunComplete = preferences.getBoolean("first_run_complete", false)
    googleAccountName = preferences.getString("google_account_name", "").orEmpty()
    googleAccountEmail = preferences.getString("google_account_email", "").orEmpty()
    googleAccountAvatarUrl = GoogleProfileAvatarPolicy.validate(preferences.getString("google_account_avatar_url", "").orEmpty())

    enableEdgeToEdge()
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        if (navigationBackHandler?.invoke() != true) {
          isEnabled = false
          onBackPressedDispatcher.onBackPressed()
          isEnabled = true
        }
      }
    })
    setContent {
      SideEffect {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = !darkTheme
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
      }
      val baseDensity = LocalDensity.current
      val scaledDensity = remember(baseDensity, uiScale) {
        Density(
          density = baseDensity.density * uiScale,
          // Scaled density already applies the UI zoom to text measured in sp.
          fontScale = baseDensity.fontScale,
        )
      }
      CompositionLocalProvider(LocalDensity provides scaledDensity) {
        LowTubeTheme(darkTheme = darkTheme) {
          Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (!firstRunComplete) {
              FirstRunSetupScreen(
                language = AppLocale.language(this),
                uiScale = uiScale,
                darkTheme = darkTheme,
                playbackPreferences = PlaybackStreamPreferences(
                  maxHeight = preferences.getInt("playback_height", 720),
                  h264Only = preferences.getBoolean("playback_h264", true),
                  fps30Only = preferences.getBoolean("playback_fps30", true),
                  audioOnly = preferences.getBoolean("playback_audio_only", false),
                  decoderMode = com.lowtube.android.data.PlaybackDecoderMode.fromStoredValue(
                    preferences.getString("playback_decoder_mode", "auto"),
                  ),
                ),
                downloadPreferences = DownloadStreamPreferences(
                  maxHeight = preferences.getInt("download_height", 720),
                  h264Only = preferences.getBoolean("download_h264", true),
                  fps30Only = preferences.getBoolean("download_fps30", false),
                  audioBitrateKbps = preferences.getInt(
                    "download_audio_bitrate",
                    DownloadStreamPreferences.DEFAULT_AUDIO_BITRATE_KBPS,
                  ),
                ),
                googleAccountName = googleAccountName,
                googleAccountEmail = googleAccountEmail,
                googleAccountMessage = googleAccountMessage,
                googleSignInConfigured = resources.getBoolean(R.bool.google_sign_in_configured),
                googleSignInBusy = googleSignInBusy,
                youtubeSyncBusy = youtubeSyncBusy,
                youtubeMessage = firstRunYouTubeMessage,
                onGoogleSignIn = ::signInWithGoogle,
                onGoogleSignOut = ::signOutGoogle,
                onConnectYouTube = {
                  firstRunYouTubeMessage = ""
                  syncYouTubeSubscriptions { result ->
                    firstRunYouTubeMessage = result.fold(
                      onSuccess = { subscriptions -> getString(R.string.onboarding_youtube_connected, subscriptions.size) },
                      onFailure = { getString(R.string.onboarding_youtube_connect_failed) },
                    )
                  }
                },
                onPreviewUiScale = { uiScale = it },
                onApply = { selection ->
                  FirstRunSetupPreferences.save(preferences, selection)
                  AppLocale.setLanguage(this, selection.language)
                  firstRunComplete = true
                  darkTheme = selection.darkTheme
                  uiScale = selection.uiScale
                  recreate()
                },
                onSkip = {
                  getSharedPreferences("lowtube_settings", MODE_PRIVATE).edit().putBoolean("first_run_complete", true).apply()
                  uiScale = UiScaleOptions.normalize(
                    getSharedPreferences("lowtube_settings", MODE_PRIVATE).getFloat("ui_scale", UiScaleOptions.DEFAULT),
                  )
                  firstRunComplete = true
                },
              )
            } else MainNavigation(
            googleAccountName = googleAccountName,
            googleAccountEmail = googleAccountEmail,
            googleAccountAvatarUrl = googleAccountAvatarUrl,
            googleAccountMessage = googleAccountMessage,
            youtubeBrowserSessionConnected = youtubeBrowserSessionConnected,
            googleSignInConfigured = resources.getBoolean(R.bool.google_sign_in_configured),
            youtubeBrowserLibraryKey = youtubeBrowserLibraryKey,
            googleSignInBusy = googleSignInBusy,
            youtubeSyncBusy = youtubeSyncBusy,
            onGoogleSignIn = ::signInWithGoogle,
            onImportYouTubeBrowserSession = ::selectYouTubeBrowserSession,
            onGoogleSignOut = ::signOutGoogle,
            onRequestYouTubeSync = ::syncYouTubeSubscriptions,
            onRequestYouTubePlaylists = ::loadYouTubePlaylists,
            onCreateYouTubePlaylist = ::createYouTubePlaylist,
            onDeleteYouTubePlaylist = ::deleteYouTubePlaylist,
            onRenameYouTubePlaylist = ::renameYouTubePlaylist,
            onSetYouTubePlaylistPrivacy = ::setYouTubePlaylistPrivacy,
            onRemoveYouTubePlaylistItem = ::removeYouTubePlaylistItem,
            onMoveYouTubePlaylistItem = ::moveYouTubePlaylistItem,
            onAddYouTubePlaylistItem = ::addYouTubePlaylistItem,
            onRequestYouTubePlaylistVideos = ::loadYouTubePlaylistVideos,
            onRequestYouTubeHistoryPage = ::loadYouTubeHistoryPage,
            onRequestYouTubeHomePage = ::loadYouTubeHomePage,
            onBrowserSessionExpired = { expectedLibraryKey ->
              expireBrowserSessionIfRejected(expectedLibraryKey, YouTubeBrowserSessionExpiredException())
            },
            onRequestYouTubeCookieHistoryPage = ::loadYouTubeCookieHistoryPage,
            onRequestBrowserYouTubeWatchLaterPage = ::loadYouTubeCookieWatchLaterPage,
            onRequestBrowserYouTubeSubscriptions = ::loadYouTubeCookieSubscriptions,
            onChangeYouTubeSubscription = ::changeYouTubeSubscription,
            onChangeBrowserYouTubeSubscription = ::changeBrowserYouTubeSubscription,
            onEditBrowserYouTubeWatchLater = ::editBrowserYouTubeWatchLater,
            onRateBrowserYouTubeVideo = ::rateBrowserYouTubeVideo,
            onRateGoogleYouTubeVideo = ::rateGoogleYouTubeVideo,
            onPostGoogleYouTubeComment = ::postGoogleYouTubeComment,
            onReplyGoogleYouTubeComment = ::replyGoogleYouTubeComment,
            onDarkThemeChanged = { enabled ->
              darkTheme = enabled
              getSharedPreferences("lowtube_settings", MODE_PRIVATE).edit().putBoolean("dark_theme", enabled).apply()
            },
            onLanguageChanged = { language ->
              AppLocale.setLanguage(this, language)
              recreate()
            },
            uiScale = uiScale,
            onUiScaleChanged = { scale ->
              val normalized = UiScaleOptions.normalize(scale)
              uiScale = normalized
              getSharedPreferences("lowtube_settings", MODE_PRIVATE).edit().putFloat("ui_scale", normalized).apply()
            },
            onStartFirstRunSetup = {
              getSharedPreferences("lowtube_settings", MODE_PRIVATE).edit().putBoolean("first_run_complete", false).apply()
              firstRunComplete = false
            },
            onBackHandlerChanged = { handler -> navigationBackHandler = handler },
            inPictureInPictureMode = inPictureInPictureMode,
            onPictureInPictureEligibilityChanged = ::setPictureInPictureEligibility,
            externalYoutubeUrl = externalYoutubeUrl,
            openDownloadsRequested = openDownloadsRequested,
            onOpenDownloadsConsumed = {
              openDownloadsRequested = false
              if (intent?.action == ACTION_OPEN_DOWNLOADS) intent.action = null
            },
            externalYoutubeRequestId = externalYoutubeRequestId,
            onExternalYoutubeUrlConsumed = { requestId ->
              if (requestId == externalYoutubeRequestId) externalYoutubeUrl = null
            },
            )
          }
        }
      }
    }
  }

  override fun onNewIntent(newIntent: Intent) {
    super.onNewIntent(newIntent)
    setIntent(newIntent)
    acceptExternalYoutubeIntent(newIntent)
    if (newIntent.action == ACTION_OPEN_DOWNLOADS) openDownloadsRequested = true
  }

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && pictureInPictureEligible) {
      enterPictureInPictureMode(pictureInPictureParams())
    }
  }

  override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
    inPictureInPictureMode = isInPictureInPictureMode
  }

  private fun setPictureInPictureEligibility(eligible: Boolean, isShorts: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val aspectRatio = PlaybackPictureInPicturePolicy.aspectRatio(isShorts)
    val requestedRatio = Rational(aspectRatio.width, aspectRatio.height)
    if (pictureInPictureEligible == eligible && pictureInPictureAspectRatio == requestedRatio) return
    pictureInPictureEligible = eligible
    pictureInPictureAspectRatio = requestedRatio
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      setPictureInPictureParams(
        PictureInPictureParams.Builder()
          .setAspectRatio(pictureInPictureAspectRatio)
          .setAutoEnterEnabled(eligible)
          .build(),
      )
    }
  }

  private fun pictureInPictureParams(): PictureInPictureParams =
    PictureInPictureParams.Builder().setAspectRatio(pictureInPictureAspectRatio).build()

  internal fun acceptExternalYoutubeIntent(incoming: Intent?) {
    if (incoming == null) return
    val candidates = when (incoming.action) {
      Intent.ACTION_VIEW -> listOfNotNull(incoming.data)
      Intent.ACTION_SEND -> {
        if (incoming.type?.substringBefore(';') != "text/plain") return
        val sharedText = incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
          ?.take(MAX_SHARED_TEXT_LENGTH) ?: return
        SHARED_URL.findAll(sharedText).take(MAX_SHARED_URLS).mapNotNull { match ->
          val value = match.value.trimEnd('.', ',', ';', '!', ')', ']', '}', '"', '\'')
          runCatching { Uri.parse(value) }.getOrNull()
        }.toList()
      }
      else -> return
    }
    val accepted = candidates.firstNotNullOfOrNull { uri ->
      val scheme = uri.scheme?.lowercase() ?: return@firstNotNullOfOrNull null
      val host = uri.host?.lowercase() ?: return@firstNotNullOfOrNull null
      if (scheme !in setOf("https", "http")) return@firstNotNullOfOrNull null
      if (host !in YOUTUBE_LINK_HOSTS || uri.userInfo != null) return@firstNotNullOfOrNull null
      val authority = uri.authority?.lowercase() ?: return@firstNotNullOfOrNull null
      val defaultPort = if (scheme == "https") 443 else 80
      if (authority != host && authority != "$host:$defaultPort") return@firstNotNullOfOrNull null
      if (!isSupportedYoutubeLink(uri, host)) return@firstNotNullOfOrNull null
      uri.buildUpon().scheme("https").encodedAuthority(host).build().toString()
    } ?: return

    externalYoutubeUrl = accepted
    externalYoutubeRequestId++
  }

  private fun isSupportedYoutubeLink(uri: Uri, host: String): Boolean {
    val segments = uri.pathSegments
    val videoId = when {
      host == "youtu.be" -> uri.lastPathSegment
      uri.path == "/watch" -> uri.getQueryParameter("v")
      segments.size >= 2 && segments[0] in setOf("shorts", "live", "embed") -> segments[1]
      else -> null
    }
    if (videoId != null) return VIDEO_ID.matches(videoId)

    if (uri.path == "/playlist") {
      return PLAYLIST_ID.matches(uri.getQueryParameter("list").orEmpty())
    }
    return when {
      segments.size >= 2 && segments[0] == "channel" -> CHANNEL_ID.matches(segments[1])
      segments.size >= 2 && segments[0] in setOf("c", "user") -> segments[1].isNotBlank()
      segments.firstOrNull()?.startsWith("@") == true -> segments[0].length > 1
      else -> false
    }
  }

  private fun signInWithGoogle() {
    if (googleSignInBusy) return

    googleSignInBusy = true
    updateGoogleAccountMessage("")
    lifecycleScope.launch {
      try {
        val webClientId = getString(R.string.google_web_client_id).trim()
        check(webClientId.isNotBlank()) { "Google sign-in is not configured in this build." }
        val credentialManager = CredentialManager.create(this@MainActivity)
        val authorizedRequest = GetCredentialRequest.Builder()
          .addCredentialOption(
            GetGoogleIdOption.Builder()
              .setFilterByAuthorizedAccounts(true)
              .setServerClientId(webClientId)
              .setAutoSelectEnabled(true)
              .build(),
          )
          .build()
        val response = try {
          credentialManager.getCredential(this@MainActivity, authorizedRequest)
        } catch (_: NoCredentialException) {
          // First-time sign-in still offers any Google account when no previously
          // authorized credential is available for automatic selection.
          val allAccountsRequest = GetCredentialRequest.Builder()
            .addCredentialOption(
              GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(webClientId)
                .setAutoSelectEnabled(false)
                .build(),
            )
            .build()
          credentialManager.getCredential(this@MainActivity, allAccountsRequest)
        }
        if (response.credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
          throw IllegalStateException("Google returned an unsupported sign-in credential.")
        }
        val credential = GoogleIdTokenCredential.createFrom(response.credential.data)
        val email = credential.id.trim().take(320)
        if (email.isBlank() || !android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
          throw IllegalStateException("Google returned an incomplete sign-in credential.")
        }
        // Profile UI needs no ID token; only the Google credential's local display fields are retained.
        applyGoogleProfile(
          GoogleAccountProfile(
            subject = email,
            email = email,
            displayName = credential.displayName.orEmpty().trim().take(256).ifBlank { email.substringBefore('@') },
            pictureUrl = GoogleProfileAvatarPolicy.validate(credential.profilePictureUri?.toString().orEmpty()),
          ),
        )
      } catch (cancelled: GetCredentialCancellationException) {
        updateGoogleAccountMessage(getString(R.string.account_sign_in_cancelled))
      } catch (_: NoCredentialException) {
        updateGoogleAccountMessage(getString(R.string.account_sign_in_no_credential))
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        updateGoogleAccountMessage(if (getString(R.string.google_web_client_id).isBlank()) {
          getString(R.string.account_oauth_not_configured)
        } else {
          accountAuthorizationError(failure)
        })
      } finally {
        googleSignInBusy = false
      }
    }
  }

  private fun selectYouTubeBrowserSession() {
    if (googleSignInBusy) return
    val transferFile = windowsSessionTransferFile()
    if (transferFile.isFile) {
      importWindowsSessionTransfer(transferFile)
      return
    }
    try {
      youtubeCookieFileLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
    } catch (_: Exception) {
      updateGoogleAccountMessage(getString(R.string.account_browser_session_import_failed))
    }
  }

  private fun windowsSessionTransferFile(): java.io.File = java.io.File(filesDir, WINDOWS_SESSION_TRANSFER_FILE_NAME)

  private fun importWindowsSessionTransfer(file: java.io.File) = importYouTubeBrowserSession(uri = null, transferFile = file)

  private fun importYouTubeBrowserSession(uri: Uri) = importYouTubeBrowserSession(uri, transferFile = null)

  private fun importYouTubeBrowserSession(uri: Uri?, transferFile: java.io.File?) {
    if (uri == null && transferFile == null) return
    if (googleSignInBusy) return
    googleSignInBusy = true
    updateGoogleAccountMessage("")
    lifecycleScope.launch {
      var failureMessage = R.string.account_browser_session_file_failed
      var transferFileRemoved = transferFile == null
      var importSucceeded = false
      try {
        val store = youtubeBrowserSessionStore ?: throw IllegalStateException("Session storage is unavailable.")
        val session = withContext(Dispatchers.IO) {
          transferFile?.let(store::read) ?: store.read(requireNotNull(uri))
        }
        failureMessage = R.string.account_browser_session_verify_failed
        val accepted = youtubeAccountHistoryApi.verify(session)
        if (!accepted) throw IllegalStateException("YouTube did not confirm a signed-in browser session.")
        failureMessage = R.string.account_browser_session_store_failed
        withContext(Dispatchers.IO) { store.save(session) }
        val importedLibraryKey = session.libraryKey()
        if (googleAccountEmail.isBlank() && importedLibraryKey != youtubeBrowserLibraryKey) {
          youtubeSyncGeneration++
          youtubeSyncBusy = false
        }
        youtubeBrowserSessionConnected = true
        youtubeBrowserLibraryKey = importedLibraryKey
        if (googleAccountEmail.isBlank()) googleAccountName = getString(R.string.account_browser_session_name)
        transferFileRemoved = transferFile?.let(::deleteWindowsSessionTransfer) ?: true
        importSucceeded = true
        updateGoogleAccountMessage(getString(
          if (transferFileRemoved) R.string.account_browser_session_connected
          else R.string.account_browser_session_connected_transfer_file_remains,
        ))
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        updateGoogleAccountMessage(getString(failureMessage))
      } finally {
        if (transferFile != null && !importSucceeded) {
          transferFileRemoved = deleteWindowsSessionTransfer(transferFile)
          if (!transferFileRemoved) {
            updateGoogleAccountMessage(
              "${googleAccountMessage}\n${getString(R.string.account_browser_session_transfer_file_warning)}",
            )
          }
        }
        googleSignInBusy = false
      }
    }
  }

  /** Removes the app-private one-time transfer file after import or verification failure. */
  private fun deleteWindowsSessionTransfer(file: java.io.File): Boolean =
    runCatching { !file.exists() || file.delete() }.getOrDefault(false)

  private fun applyGoogleProfile(profile: GoogleAccountProfile) {
    if (googleAccountEmail.isNotBlank() && !googleAccountEmail.equals(profile.email, ignoreCase = true)) {
      firstRunYouTubeMessage = ""
      youtubeSyncGeneration++
      pendingYoutubeSync = null
      pendingYoutubeReadAuthorization = null
      pendingYoutubeAccountEmail = ""
      youtubeSyncBusy = false
    }
    googleAccountName = profile.displayName
    googleAccountEmail = profile.email
    googleAccountAvatarUrl = GoogleProfileAvatarPolicy.validate(profile.pictureUrl)
    getSharedPreferences("lowtube_settings", MODE_PRIVATE).edit()
      .putString("google_account_name", googleAccountName)
      .putString("google_account_email", googleAccountEmail)
      .putString("google_account_avatar_url", googleAccountAvatarUrl)
      .apply()
    updateGoogleAccountMessage(getString(R.string.account_profile_local_note))
  }

  private fun updateGoogleAccountMessage(message: String) {
    googleAccountMessage = message
    googleAccountMessageStore?.save(message)
  }

  private fun accountAuthorizationError(failure: Throwable): String {
    val apiFailure = findAuthorizationApiException(failure)
    return when (apiFailure?.statusCode) {
      CommonStatusCodes.DEVELOPER_ERROR -> getString(R.string.account_oauth_not_configured)
      CommonStatusCodes.CANCELED -> googleAuthorizationCancelledMessage(failure)
      else -> if (apiFailure != null) {
        val details = GoogleAuthorizationDiagnostics.collect(this)
        getString(
          R.string.account_sign_in_status_failed,
          CommonStatusCodes.getStatusCodeString(apiFailure.statusCode),
          apiFailure.statusCode,
          details.provider,
          details.providerVersion.ifBlank { "unknown" },
          getString(if (details.authorizationApiAvailable) R.string.account_authorization_api_available else R.string.account_authorization_api_not_detected),
        )
      } else {
        getString(R.string.account_sign_in_failed)
      }
    }
  }

  private fun findAuthorizationApiException(failure: Throwable?): ApiException? {
    var current = failure
    val seen = HashSet<Throwable>()
    repeat(MAX_AUTHORIZATION_CAUSE_DEPTH) {
      val cause = current ?: return null
      if (!seen.add(cause)) return null
      if (cause is ApiException) return cause
      current = cause.cause
    }
    return null
  }

  private fun googleAuthorizationCancelledMessage(failure: Throwable?): String {
    val details = GoogleAuthorizationDiagnostics.collect(this)
    val result = findAuthorizationApiException(failure)?.let { "ApiException ${it.statusCode}" } ?: "RESULT_CANCELED"
    val message = if (details.provider.equals("microG", ignoreCase = true)) {
      R.string.account_authorization_cancelled_microg_diagnostic
    } else {
      R.string.account_authorization_cancelled_diagnostic
    }
    return getString(
      message,
      result,
      details.provider,
      details.providerVersion.ifBlank { "unknown" },
      getString(if (details.authorizationApiAvailable) R.string.account_authorization_api_available else R.string.account_authorization_api_not_detected),
      details.packageName,
      details.signingSha1,
    )
  }

  private fun googleAccountSelectionCancelledMessage(resultCode: Int): String {
    val details = GoogleAuthorizationDiagnostics.collect(this)
    return getString(
      R.string.account_picker_cancelled_diagnostic,
      resultCode,
      details.provider,
      details.providerVersion.ifBlank { "unknown" },
      getString(if (details.authorizationApiAvailable) R.string.account_authorization_api_available else R.string.account_authorization_api_not_detected),
    )
  }

  private fun expireBrowserSessionIfRejected(expectedLibraryKey: String, failure: Throwable?) {
    if (failure !is YouTubeBrowserSessionExpiredException ||
      !youtubeBrowserSessionConnected || googleAccountEmail.isNotBlank() ||
      youtubeBrowserLibraryKey != expectedLibraryKey
    ) return

    youtubeBrowserSessionStore?.clear()
    youtubeBrowserSessionConnected = false
    youtubeBrowserLibraryKey = ""
    googleAccountName = ""
    updateGoogleAccountMessage(getString(R.string.account_browser_session_expired))
  }

  private fun signOutGoogle() {
    val email = googleAccountEmail
    googleAccountName = ""
    googleAccountEmail = ""
    googleAccountAvatarUrl = ""
    firstRunYouTubeMessage = ""
    youtubeBrowserSessionConnected = false
    youtubeBrowserLibraryKey = ""
    youtubeBrowserSessionStore?.clear()
    updateGoogleAccountMessage("")
    youtubeSyncBusy = false
    youtubeSyncGeneration++
    pendingYoutubeSync = null
    pendingYoutubeReadAuthorization?.invoke(Result.failure(IllegalStateException("Google account signed out during YouTube data access.")))
    pendingYoutubeReadAuthorization = null
    pendingYoutubeSubscriptionChange?.completion(Result.failure(IllegalStateException("Google account changed during the subscription update.")))
    pendingYoutubeSubscriptionChange = null
    pendingYoutubeAccountEmail = ""
    getSharedPreferences("lowtube_settings", MODE_PRIVATE).edit()
      .remove("google_account_name")
      .remove("google_account_email")
      .remove("google_account_avatar_url")
      .apply()
    if (email.isNotBlank()) {
      lifecycleScope.launch {
        runCatching { CredentialManager.create(this@MainActivity).clearCredentialState(ClearCredentialStateRequest()) }
      }
      val request = AuthorizationRequest.builder()
        .setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
        .setRequestedScopes(listOf(Scope(OPENID_SCOPE), Scope(EMAIL_SCOPE), Scope(PROFILE_SCOPE), Scope(YOUTUBE_READONLY_SCOPE)))
        .build()
      Identity.getAuthorizationClient(this).authorize(request)
        .addOnSuccessListener { authorization ->
          val token = authorization.accessToken.orEmpty()
          if (!authorization.hasResolution() && token.isNotBlank()) {
            lifecycleScope.launch(Dispatchers.IO) { runCatching { youtubeDataApi.revokeAccess(token) } }
          }
        }
    }
  }

  private fun syncYouTubeSubscriptions(completion: (Result<List<YouTubeSubscription>>) -> Unit) {
    val email = googleAccountEmail
    if (email.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before syncing YouTube subscriptions.")))
      return
    }
    if (youtubeSyncBusy) {
      completion(Result.failure(IllegalStateException("Another YouTube account request is already in progress.")))
      return
    }
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    pendingYoutubeAccountEmail = email
    val guardedCompletion: (Result<List<YouTubeSubscription>>) -> Unit = { result ->
      if (generation == youtubeSyncGeneration) {
        youtubeSyncBusy = false
        pendingYoutubeAccountEmail = ""
        if (googleAccountEmail.equals(email, ignoreCase = true)) completion(result)
        else completion(Result.failure(IllegalStateException("The Google account changed before sync finished.")))
      }
    }
    val request = AuthorizationRequest.builder()
      .setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
      .setRequestedScopes(listOf(Scope(YOUTUBE_READONLY_SCOPE)))
      .build()
    Identity.getAuthorizationClient(this).authorize(request)
      .addOnSuccessListener { authorization ->
        if (generation == youtubeSyncGeneration && googleAccountEmail.equals(email, ignoreCase = true)) {
          useYoutubeAuthorization(authorization, guardedCompletion)
        }
      }
      .addOnFailureListener {
        guardedCompletion(Result.failure(IllegalStateException("Google could not authorize YouTube access. Try again.")))
      }
  }

  private fun loadYouTubePlaylists(completion: (Result<List<YouTubePlaylist>>) -> Unit) {
    if (googleAccountEmail.isBlank() && youtubeBrowserSessionConnected) {
      loadYouTubeCookiePlaylists(completion)
    } else {
      requestYouTubeReadData(youtubeDataApi::userPlaylists, completion)
    }
  }

  private fun addYouTubePlaylistItem(
    playlistId: String,
    videoId: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before changing a YouTube playlist.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.addVideoToPlaylist(accessToken, playlistId, videoId) },
      completion,
    )
  }

  private fun removeYouTubePlaylistItem(
    playlistId: String,
    playlistItemId: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before removing an item from a YouTube playlist.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.removePlaylistItem(accessToken, playlistId, playlistItemId) },
      completion,
    )
  }

  private fun moveYouTubePlaylistItem(
    playlistId: String,
    playlistItemId: String,
    videoId: String,
    newPosition: Int,
    completion: (Result<Unit>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before reordering a YouTube playlist.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.movePlaylistItem(accessToken, playlistId, playlistItemId, videoId, newPosition) },
      completion,
    )
  }

  private fun createYouTubePlaylist(
    title: String,
    completion: (Result<YouTubePlaylist>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before creating a YouTube playlist.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.createPrivatePlaylist(accessToken, title) },
      completion,
    )
  }

  private fun deleteYouTubePlaylist(
    playlistId: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before deleting a YouTube playlist.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.deletePlaylist(accessToken, playlistId) },
      completion,
    )
  }

  private fun renameYouTubePlaylist(
    playlist: YouTubePlaylist,
    title: String,
    completion: (Result<YouTubePlaylist>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before renaming a YouTube playlist.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.renamePlaylist(accessToken, playlist, title) },
      completion,
    )
  }

  private fun setYouTubePlaylistPrivacy(
    playlist: YouTubePlaylist,
    privacyStatus: String,
    completion: (Result<YouTubePlaylist>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before changing a YouTube playlist's visibility.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.setPlaylistPrivacy(accessToken, playlist, privacyStatus) },
      completion,
    )
  }

  private fun loadYouTubePlaylistVideos(
    playlistId: String,
    completion: (Result<List<VideoItem>>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank() && youtubeBrowserSessionConnected) {
      loadYouTubeCookiePlaylistVideos(playlistId, completion)
    } else {
      requestYouTubeReadData({ accessToken -> youtubeDataApi.playlistVideos(accessToken, playlistId) }, completion)
    }
  }

  private fun loadYouTubeCookiePlaylists(completion: (Result<List<YouTubePlaylist>>) -> Unit) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy || googleAccountEmail.isNotBlank()) {
      completion(Result.failure(IllegalStateException("Import an active YouTube browser session to read playlists.")))
      return
    }
    val expectedLibraryKey = youtubeBrowserLibraryKey
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.playlists(session, AppLocale.language(this@MainActivity))
      }
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      youtubeSyncBusy = false
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) {
        completion(result)
      } else {
        completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
      }
    }
  }

  private fun loadYouTubeCookiePlaylistVideos(
    playlistId: String,
    completion: (Result<List<VideoItem>>) -> Unit,
  ) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy || googleAccountEmail.isNotBlank()) {
      completion(Result.failure(IllegalStateException("Import an active YouTube browser session to read playlists.")))
      return
    }
    val expectedLibraryKey = youtubeBrowserLibraryKey
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.playlistVideos(session, playlistId, AppLocale.language(this@MainActivity))
      }
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      youtubeSyncBusy = false
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) {
        completion(result)
      } else {
        completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
      }
    }
  }

  private fun loadYouTubeHistoryPage(
    continuation: String?,
    completion: (Result<SearchPage>) -> Unit,
  ) {
    requestYouTubeReadData(
      { accessToken -> youtubeAccountHistoryApi.page(accessToken, continuation, AppLocale.language(this)) },
      completion,
    )
  }

  private fun loadYouTubeHomePage(
    continuation: String?,
    completion: (Result<SearchPage>) -> Unit,
  ) {
    requestYouTubeReadData(
      { accessToken -> youtubeAccountHistoryApi.home(accessToken, continuation, AppLocale.language(this)) },
      completion,
    )
  }

  private fun loadYouTubeCookieHistoryPage(
    continuation: String?,
    completion: (Result<SearchPage>) -> Unit,
  ) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy || googleAccountEmail.isNotBlank()) {
      completion(Result.failure(IllegalStateException("Import an active YouTube browser session to read account history.")))
      return
    }
    val expectedLibraryKey = youtubeBrowserLibraryKey
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.page(session, continuation, AppLocale.language(this@MainActivity))
      }
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      youtubeSyncBusy = false
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) {
        completion(result)
      } else {
        completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
      }
    }
  }

  private fun loadYouTubeCookieWatchLaterPage(
    continuation: String?,
    completion: (Result<SearchPage>) -> Unit,
  ) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy || googleAccountEmail.isNotBlank()) {
      completion(Result.failure(IllegalStateException("Import an active YouTube browser session to read Watch later.")))
      return
    }
    val expectedLibraryKey = youtubeBrowserLibraryKey
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.watchLater(session, continuation, AppLocale.language(this@MainActivity))
      }
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      youtubeSyncBusy = false
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) {
        completion(result)
      } else {
        completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
      }
    }
  }

  private fun loadYouTubeCookieSubscriptions(
    completion: (Result<List<YouTubeSubscription>>) -> Unit,
  ) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy || googleAccountEmail.isNotBlank()) {
      completion(Result.failure(IllegalStateException("Import an active YouTube browser session to sync subscriptions.")))
      return
    }
    val expectedLibraryKey = youtubeBrowserLibraryKey
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.subscriptions(session, AppLocale.language(this@MainActivity))
      }
      if (generation == youtubeSyncGeneration) youtubeSyncBusy = false
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) completion(result)
      else completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
    }
  }

  private fun changeBrowserYouTubeSubscription(
    channelId: String,
    subscribed: Boolean,
    expectedLibraryKey: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy ||
      googleAccountEmail.isNotBlank() || youtubeBrowserLibraryKey != expectedLibraryKey
    ) {
      completion(Result.failure(IllegalStateException("The imported YouTube session changed or is busy. Try again.")))
      return
    }
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.changeSubscription(session, channelId, subscribed, AppLocale.language(this@MainActivity))
      }
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      youtubeSyncBusy = false
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) {
        completion(result)
      } else {
        completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
      }
    }
  }

  private fun editBrowserYouTubeWatchLater(
    videoId: String,
    expectedLibraryKey: String,
    add: Boolean,
    completion: (Result<Unit>) -> Unit,
  ) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy ||
      googleAccountEmail.isNotBlank() || youtubeBrowserLibraryKey != expectedLibraryKey
    ) {
      completion(Result.failure(IllegalStateException("The imported YouTube session changed or is busy. Try again.")))
      return
    }
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.editWatchLater(session, videoId, add, AppLocale.language(this@MainActivity))
      }
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      youtubeSyncBusy = false
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) {
        completion(result)
      } else {
        completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
      }
    }
  }

  private fun rateBrowserYouTubeVideo(
    videoId: String,
    requested: String,
    expectedLibraryKey: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    val store = youtubeBrowserSessionStore
    if (!youtubeBrowserSessionConnected || store == null || youtubeSyncBusy ||
      googleAccountEmail.isNotBlank() || youtubeBrowserLibraryKey != expectedLibraryKey
    ) {
      completion(Result.failure(IllegalStateException("Import an active YouTube browser session before rating videos.")))
      return
    }
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    lifecycleScope.launch {
      val result = runCatching {
        val session = withContext(Dispatchers.IO) { store.load() }
            ?: throw YouTubeBrowserSessionExpiredException()
        if (session.libraryKey() != expectedLibraryKey) {
          throw IllegalStateException("The imported YouTube session changed. Try again.")
        }
        youtubeAccountHistoryApi.rateVideo(session, videoId, requested, AppLocale.language(this@MainActivity))
      }
      if (generation != youtubeSyncGeneration) return@launch
      expireBrowserSessionIfRejected(expectedLibraryKey, result.exceptionOrNull())
      youtubeSyncBusy = false
      if (youtubeBrowserSessionConnected && googleAccountEmail.isBlank() && youtubeBrowserLibraryKey == expectedLibraryKey) {
        completion(result)
      } else {
        completion(Result.failure(IllegalStateException("The YouTube browser session was disconnected.")))
      }
    }
  }

  private fun rateGoogleYouTubeVideo(
    videoId: String,
    requested: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before rating videos.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_MANAGE_SCOPE,
      { accessToken -> youtubeDataApi.rateVideo(accessToken, videoId, requested) },
      completion,
    )
  }

  private fun postGoogleYouTubeComment(
    videoId: String,
    channelId: String,
    text: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before commenting.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_COMMENT_SCOPE,
      { accessToken -> youtubeDataApi.postVideoComment(accessToken, videoId, channelId, text) },
      completion,
    )
  }

  private fun replyGoogleYouTubeComment(
    parentId: String,
    text: String,
    completion: (Result<Unit>) -> Unit,
  ) {
    if (googleAccountEmail.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before replying.")))
      return
    }
    requestYouTubeAuthorizedData(
      YOUTUBE_COMMENT_SCOPE,
      { accessToken -> youtubeDataApi.postCommentReply(accessToken, parentId, text) },
      completion,
    )
  }

  private fun <T> requestYouTubeReadData(
    fetch: suspend (String) -> T,
    completion: (Result<T>) -> Unit,
  ) = requestYouTubeAuthorizedData(YOUTUBE_READONLY_SCOPE, fetch, completion)

  private fun <T> requestYouTubeAuthorizedData(
    scope: String,
    fetch: suspend (String) -> T,
    completion: (Result<T>) -> Unit,
  ) {
    val email = googleAccountEmail
    if (email.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before accessing YouTube account data.")))
      return
    }
    if (youtubeSyncBusy) {
      completion(Result.failure(IllegalStateException("Another YouTube account request is already in progress.")))
      return
    }
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    pendingYoutubeAccountEmail = email
    val guardedCompletion: (Result<T>) -> Unit = { result ->
      if (generation == youtubeSyncGeneration) {
        youtubeSyncBusy = false
        pendingYoutubeAccountEmail = ""
        if (googleAccountEmail.equals(email, ignoreCase = true)) completion(result)
        else completion(Result.failure(IllegalStateException("The Google account changed during YouTube data access.")))
      }
    }

    fun useAuthorization(authorization: AuthorizationResult) {
      if (generation != youtubeSyncGeneration || !googleAccountEmail.equals(email, ignoreCase = true)) return
      if (authorization.hasResolution()) {
        val pendingIntent = authorization.pendingIntent
        if (pendingIntent == null) {
          guardedCompletion(Result.failure(IllegalStateException("Google did not return a YouTube permission request.")))
          return
        }
        pendingYoutubeReadAuthorization = { result ->
          result.onSuccess(::useAuthorization)
            .onFailure { failure -> guardedCompletion(Result.failure(failure)) }
        }
        try {
          youtubeAuthorizationLauncher.launch(IntentSenderRequest.Builder(pendingIntent).build())
        } catch (_: Exception) {
          pendingYoutubeReadAuthorization = null
          guardedCompletion(Result.failure(IllegalStateException("Could not open the YouTube permission request.")))
        }
        return
      }

      val accessToken = authorization.accessToken.orEmpty()
      if (accessToken.isBlank()) {
        guardedCompletion(Result.failure(IllegalStateException("Google returned no YouTube access token.")))
        return
      }
      lifecycleScope.launch {
        val result = try {
          Result.success(withContext(Dispatchers.IO) { fetch(accessToken) })
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: Exception) {
          Result.failure(failure)
        }
        guardedCompletion(result)
      }
    }

    val request = AuthorizationRequest.builder()
      .setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
      .setRequestedScopes(listOf(Scope(scope)))
      .build()
    Identity.getAuthorizationClient(this).authorize(request)
      .addOnSuccessListener(::useAuthorization)
      .addOnFailureListener { failure -> guardedCompletion(Result.failure(IllegalStateException(accountAuthorizationError(failure)))) }
  }

  private fun changeYouTubeSubscription(
    channelId: String,
    subscribe: Boolean,
    completion: (Result<Unit>) -> Unit,
  ) {
    val email = googleAccountEmail
    if (email.isBlank()) {
      completion(Result.failure(IllegalStateException("Sign in with Google before changing YouTube subscriptions.")))
      return
    }
    if (youtubeSyncBusy) {
      completion(Result.failure(IllegalStateException("A YouTube account request is already in progress.")))
      return
    }
    youtubeSyncBusy = true
    val generation = ++youtubeSyncGeneration
    pendingYoutubeAccountEmail = email
    val change = YoutubeSubscriptionChange(email, channelId, subscribe, generation, completion)
    val request = AuthorizationRequest.builder()
      .setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
      .setRequestedScopes(listOf(Scope(YOUTUBE_MANAGE_SCOPE)))
      .build()
    Identity.getAuthorizationClient(this).authorize(request)
      .addOnSuccessListener { authorization ->
        if (generation == youtubeSyncGeneration && googleAccountEmail.equals(email, ignoreCase = true)) {
          useYoutubeSubscriptionAuthorization(authorization, change)
        } else {
          youtubeSyncBusy = false
          completion(Result.failure(IllegalStateException("The Google account changed before the subscription update.")))
        }
      }
      .addOnFailureListener { failure ->
        if (generation == youtubeSyncGeneration) youtubeSyncBusy = false
        completion(Result.failure(IllegalStateException(accountAuthorizationError(failure))))
      }
  }

  private fun useYoutubeSubscriptionAuthorization(
    authorization: AuthorizationResult,
    change: YoutubeSubscriptionChange,
  ) {
    if (change.generation != youtubeSyncGeneration || !googleAccountEmail.equals(change.accountEmail, ignoreCase = true)) {
      youtubeSyncBusy = false
      change.completion(Result.failure(IllegalStateException("The Google account changed before the subscription update.")))
      return
    }
    if (authorization.hasResolution()) {
      val pendingIntent = authorization.pendingIntent
      if (pendingIntent == null) {
        youtubeSyncBusy = false
        change.completion(Result.failure(IllegalStateException("Google did not return a YouTube permission request.")))
        return
      }
      pendingYoutubeSubscriptionChange = change
      try {
        youtubeAuthorizationLauncher.launch(IntentSenderRequest.Builder(pendingIntent).build())
      } catch (_: Exception) {
        pendingYoutubeSubscriptionChange = null
        youtubeSyncBusy = false
        change.completion(Result.failure(IllegalStateException("Could not open the YouTube permission request.")))
      }
      return
    }
    val accessToken = authorization.accessToken.orEmpty()
    if (accessToken.isBlank()) {
      youtubeSyncBusy = false
      change.completion(Result.failure(IllegalStateException("Google returned no YouTube access token.")))
      return
    }
    lifecycleScope.launch {
      val result = try {
        Result.success(withContext(Dispatchers.IO) {
          youtubeDataApi.setSubscription(accessToken, change.channelId, change.subscribe)
          Unit
        })
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        Result.failure(failure)
      } finally {
        youtubeSyncBusy = false
      }
      if (change.generation == youtubeSyncGeneration && googleAccountEmail.equals(change.accountEmail, ignoreCase = true)) {
        change.completion(result)
      } else {
        change.completion(Result.failure(IllegalStateException("The Google account changed before the subscription update completed.")))
      }
    }
  }

  private fun useYoutubeAuthorization(
    authorization: AuthorizationResult,
    completion: (Result<List<YouTubeSubscription>>) -> Unit,
  ) {
    if (pendingYoutubeAccountEmail.isBlank() || !googleAccountEmail.equals(pendingYoutubeAccountEmail, ignoreCase = true)) {
      completion(Result.failure(IllegalStateException("The Google account changed before sync finished.")))
      return
    }
    if (authorization.hasResolution()) {
      val pendingIntent = authorization.pendingIntent
      if (pendingIntent == null) {
        youtubeSyncBusy = false
        completion(Result.failure(IllegalStateException("Google did not return a YouTube permission request.")))
        return
      }
      pendingYoutubeSync = completion
      try {
        youtubeAuthorizationLauncher.launch(IntentSenderRequest.Builder(pendingIntent).build())
      } catch (_: Exception) {
        pendingYoutubeSync = null
        youtubeSyncBusy = false
        completion(Result.failure(IllegalStateException("Could not open the YouTube permission request.")))
      }
      return
    }

    val accessToken = authorization.accessToken.orEmpty()
    if (accessToken.isBlank()) {
      youtubeSyncBusy = false
      completion(Result.failure(IllegalStateException("Google returned no YouTube access token.")))
      return
    }
    lifecycleScope.launch {
      val result = try {
        Result.success(withContext(Dispatchers.IO) { youtubeDataApi.subscriptions(accessToken) })
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        Result.failure(failure)
      } finally {
        youtubeSyncBusy = false
      }
      completion(result)
    }
  }

  companion object {
    internal const val ACTION_OPEN_DOWNLOADS = "com.lowtube.android.OPEN_DOWNLOADS"
    private const val OPENID_SCOPE = "openid"
    private const val EMAIL_SCOPE = "email"
    private const val PROFILE_SCOPE = "profile"
    private const val YOUTUBE_READONLY_SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
    private const val YOUTUBE_MANAGE_SCOPE = "https://www.googleapis.com/auth/youtube"
    private const val YOUTUBE_COMMENT_SCOPE = "https://www.googleapis.com/auth/youtube.force-ssl"
    private const val GOOGLE_ACCOUNT_TYPE = "com.google"
    private val YOUTUBE_LINK_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val PLAYLIST_ID = Regex("^[A-Za-z0-9_-]{10,200}$")
    private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val SHARED_URL = Regex("""https?://[^\s<>\"']{1,2048}""", RegexOption.IGNORE_CASE)
    private const val MAX_SHARED_TEXT_LENGTH = 16 * 1024
    private const val MAX_SHARED_URLS = 8
    private const val MAX_AUTHORIZATION_CAUSE_DEPTH = 8
    private const val WINDOWS_SESSION_TRANSFER_FILE_NAME = "LowTube-session-import.cookies.txt"
  }
}
