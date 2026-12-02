package com.lowtube.android

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.Identity
import com.lowtube.android.data.AccountOperationKey
import com.lowtube.android.data.AccountSessionController
import com.lowtube.android.data.AccountSessionDependencies
import com.lowtube.android.data.AuthTokenResult
import com.lowtube.android.data.DownloadStreamPreferences
import com.lowtube.android.data.FirstRunSetupPreferences
import com.lowtube.android.data.LocalAccountSessionController
import com.lowtube.android.data.LocalLibraryRepository
import com.lowtube.android.data.PlaybackDecoderMode
import com.lowtube.android.data.PlaybackStreamPreferences
import com.lowtube.android.data.UiScaleOptions
import com.lowtube.android.data.accountAuthorizationError
import com.lowtube.android.data.googleAuthorizationCancelledMessage
import com.lowtube.android.ui.main.YouTubeBrowserLoginDialog
import com.lowtube.android.ui.onboarding.FirstRunSetupScreen
import com.lowtube.android.ui.playback.PlaybackPictureInPicturePolicy
import com.lowtube.android.ui.theme.LowTubeTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class MainActivity : ComponentActivity() {
  private var openDownloadsRequested by mutableStateOf(false)
  private var darkTheme by mutableStateOf(true)
  private var uiScale by mutableStateOf(UiScaleOptions.DEFAULT)
  private var firstRunComplete by mutableStateOf(false)
  private var externalYoutubeUrl by mutableStateOf<String?>(null)
  private var externalYoutubeRequestId by mutableIntStateOf(0)
  private var navigationBackHandler: (() -> Boolean)? = null
  private var pictureInPictureAspectRatio = Rational(16, 9)
  private var pictureInPictureEligible = false
  private var inPictureInPictureMode by mutableStateOf(false)
  private var showBrowserLoginDialog by mutableStateOf(false)

  private var ownedLibraryRepository: LocalLibraryRepository? = null
  private lateinit var accountController: AccountSessionController

  private val resolutionMutex = Mutex()
  private var pendingAuthorizationResolution: CompletableDeferred<AuthTokenResult>? = null

  private val youtubeCookieFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) {
      lifecycleScope.launch { accountController.importBrowserCookies(uri = uri) }
    }
  }

  private val youtubeAuthorizationLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
    val deferred = pendingAuthorizationResolution
    pendingAuthorizationResolution = null
    if (deferred == null) return@registerForActivityResult
    if (result.resultCode != RESULT_OK) {
      deferred.complete(AuthTokenResult.Cancelled(googleAuthorizationCancelledMessage(this, null)))
      return@registerForActivityResult
    }
    try {
      val data = result.data ?: throw IllegalStateException("YouTube authorization returned no result.")
      val authorization = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)
      val token = authorization.accessToken.orEmpty()
      if (token.isBlank()) {
        deferred.complete(AuthTokenResult.Error("Google returned no YouTube access token."))
      } else {
        deferred.complete(AuthTokenResult.Success(token))
      }
    } catch (failure: Exception) {
      deferred.complete(AuthTokenResult.Error(accountAuthorizationError(this, failure), failure))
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
    val dependencies = AccountSessionDependencies.testOverride
    val subscriptionStore = dependencies?.subscriptionStore ?: LocalLibraryRepository(applicationContext).also {
      ownedLibraryRepository = it
    }
    accountController = AccountSessionController.create(
      context = this,
      subscriptionStore = subscriptionStore,
      dependencies = dependencies,
      resolutionLauncher = ::resolveAuthorizationIntentSender,
    )
    darkTheme = preferences.getBoolean("dark_theme", true)
    uiScale = UiScaleOptions.normalize(preferences.getFloat("ui_scale", UiScaleOptions.DEFAULT))
    firstRunComplete = preferences.getBoolean("first_run_complete", false)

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
      val accountState by accountController.state.collectAsStateWithLifecycle()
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
      CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalAccountSessionController provides accountController,
      ) {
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
                  decoderMode = PlaybackDecoderMode.fromStoredValue(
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
                googleAccountName = accountState.googleDisplayName,
                googleAccountEmail = accountState.googleEmail,
                googleAccountMessage = accountState.statusNotice.orEmpty(),
                googleSignInConfigured = accountState.googleSignInConfigured,
                googleSignInBusy = accountState.googleSignInBusy,
                youtubeSyncBusy = AccountOperationKey.SUBSCRIPTIONS in accountState.activeOperations,
                youtubeMessage = accountState.firstRunYouTubeMessage,
                onGoogleSignIn = {
                  lifecycleScope.launch { accountController.signInWithGoogle(this@MainActivity) }
                },
                onGoogleSignOut = {
                  lifecycleScope.launch { accountController.signOut() }
                },
                onConnectYouTube = {
                  accountController.clearFirstRunMessage()
                  lifecycleScope.launch {
                    val result = accountController.syncAccountSubscriptions(AppLocale.language(this@MainActivity))
                    accountController.setFirstRunMessage(
                      result.fold(
                        onSuccess = { subscriptions -> getString(R.string.onboarding_youtube_connected, subscriptions.size) },
                        onFailure = { getString(R.string.onboarding_youtube_connect_failed) },
                      ),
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
              onGoogleSignIn = {
                lifecycleScope.launch { accountController.signInWithGoogle(this@MainActivity) }
              },
              onImportYouTubeBrowserSession = ::selectYouTubeBrowserSession,
              onGoogleSignOut = {
                lifecycleScope.launch { accountController.signOut() }
              },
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
              accountController = accountController,
            )
            if (showBrowserLoginDialog) {
              YouTubeBrowserLoginDialog(
                onSessionCaptured = { session -> accountController.importBrowserSession(session) },
                onImportFromFile = {
                  showBrowserLoginDialog = false
                  openYouTubeCookieFilePicker()
                },
                onDismiss = { showBrowserLoginDialog = false },
              )
            }
          }
        }
      }
    }
  }

  override fun onDestroy() {
    pendingAuthorizationResolution?.complete(AuthTokenResult.Cancelled("Activity destroyed during authorization."))
    pendingAuthorizationResolution = null
    ownedLibraryRepository?.close()
    ownedLibraryRepository = null
    super.onDestroy()
  }

  private suspend fun resolveAuthorizationIntentSender(intentSender: IntentSender): AuthTokenResult =
    resolutionMutex.withLock {
      val deferred = CompletableDeferred<AuthTokenResult>()
      pendingAuthorizationResolution = deferred
      try {
        youtubeAuthorizationLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
      } catch (failure: Exception) {
        if (pendingAuthorizationResolution === deferred) pendingAuthorizationResolution = null
        return@withLock AuthTokenResult.Error("Could not open the YouTube permission request.", failure)
      }
      deferred.await()
    }

  private fun selectYouTubeBrowserSession() {
    if (accountController.state.value.googleSignInBusy) return
    val transferFile = File(filesDir, WINDOWS_SESSION_TRANSFER_FILE_NAME)
    if (transferFile.isFile) {
      lifecycleScope.launch { accountController.importBrowserCookies(transferFile = transferFile) }
      return
    }
    showBrowserLoginDialog = true
  }

  private fun openYouTubeCookieFilePicker() {
    try {
      youtubeCookieFileLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
    } catch (_: Exception) {
      lifecycleScope.launch { accountController.reportBrowserImportFailed() }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    acceptExternalYoutubeIntent(intent)
    if (intent.action == ACTION_OPEN_DOWNLOADS) openDownloadsRequested = true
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

  companion object {
    internal const val ACTION_OPEN_DOWNLOADS = "com.lowtube.android.OPEN_DOWNLOADS"
    private val YOUTUBE_LINK_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val PLAYLIST_ID = Regex("^[A-Za-z0-9_-]{10,200}$")
    private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val SHARED_URL = Regex("""https?://[^\s<>\"']{1,2048}""", RegexOption.IGNORE_CASE)
    private const val MAX_SHARED_TEXT_LENGTH = 16 * 1024
    private const val MAX_SHARED_URLS = 8
    private const val WINDOWS_SESSION_TRANSFER_FILE_NAME = "LowTube-session-import.cookies.txt"
  }
}
