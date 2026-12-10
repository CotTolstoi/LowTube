package com.lowtube.android.ui.main

import android.annotation.SuppressLint
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lowtube.android.R
import com.lowtube.android.data.YouTubeBrowserSession
import com.lowtube.android.data.YouTubeWebViewCookieParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val LOG_TAG = "LowTubeBrowserLogin"
private const val YOUTUBE_WEB_LOGIN_URL =
    "https://accounts.google.com/ServiceLogin?service=youtube&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26next%3Dhttps%253A%252F%252Fwww.youtube.com%252F"

private val ALLOWED_LOGIN_SUFFIXES = listOf(
    "youtube.com",
    "google.com",
    "gstatic.com",
    "googleapis.com",
    "googleusercontent.com",
)
private val REGIONAL_GOOGLE_HOST = Regex("^(?:[a-z0-9-]+\\.)*google\\.[a-z]{2,3}(?:\\.[a-z]{2})?$")
private val SESSION_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com")
private val WATCHED_AUTH_COOKIE_NAMES = setOf("LOGIN_INFO", "SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID")

private fun parseHttpsHost(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    val schemeAndHost = runCatching {
        val parsed = java.net.URI(trimmed)
        parsed.scheme?.let { scheme -> scheme to parsed.host }
    }.getOrNull() ?: runCatching {
        val parsed = Uri.parse(trimmed)
        parsed.scheme?.let { scheme -> scheme to parsed.host }
    }.getOrNull() ?: return null
    val (scheme, rawHost) = schemeAndHost
    if (!scheme.equals("https", ignoreCase = true)) return null
    return rawHost?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf(String::isNotBlank)
}

internal fun isAllowedYouTubeLoginHost(rawUrl: String): Boolean {
    val host = parseHttpsHost(rawUrl) ?: return false
    if (REGIONAL_GOOGLE_HOST.matches(host)) return true
    return ALLOWED_LOGIN_SUFFIXES.any { suffix -> host == suffix || host.endsWith(".$suffix") }
}

internal fun isYouTubeSessionHost(rawUrl: String): Boolean {
    val host = parseHttpsHost(rawUrl) ?: return false
    return host in SESSION_HOSTS
}

private fun presentYouTubeAuthCookieNames(headers: List<String>): Set<String> = buildSet {
    headers.forEach { header ->
        header.split(';').forEach { pair ->
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val name = pair.substring(0, eq).trim()
                val value = pair.substring(eq + 1).trim()
                if (name in WATCHED_AUTH_COOKIE_NAMES && value.isNotBlank()) add(name)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun YouTubeBrowserLoginDialog(
    onSessionCaptured: suspend (YouTubeBrowserSession) -> Result<String>,
    onImportFromFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var verifying by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var nudgedToYouTubeHome by remember { mutableStateOf(false) }
    var lastObservedUrl by remember { mutableStateOf(YOUTUBE_WEB_LOGIN_URL) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val verifyFailedFallback = stringResource(R.string.account_browser_session_verify_failed)
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun tryCaptureSession(sourceUrl: String?, forceCheck: Boolean = false) {
        if (verifying || completed) return
        val onYouTubeHost = !sourceUrl.isNullOrBlank() && isYouTubeSessionHost(sourceUrl)
        if (!forceCheck && !onYouTubeHost) return
        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        val headers = listOfNotNull(
            cookieManager.getCookie("https://www.youtube.com"),
            cookieManager.getCookie("https://m.youtube.com"),
            cookieManager.getCookie("https://youtube.com"),
        )
        val presentNames = presentYouTubeAuthCookieNames(headers)
        if (presentNames.isNotEmpty() || onYouTubeHost) {
            val host = runCatching { Uri.parse(sourceUrl.orEmpty()).host }.getOrNull().orEmpty()
            Log.d(LOG_TAG, "check host=$host force=$forceCheck presentCookies=${presentNames.sorted()}")
        }
        val session = YouTubeWebViewCookieParser.parse(headers)
        if (session == null) {
            val hasSapisid = "SAPISID" in presentNames ||
                "__Secure-3PAPISID" in presentNames ||
                "__Secure-1PAPISID" in presentNames
            if (hasSapisid && "LOGIN_INFO" !in presentNames && !nudgedToYouTubeHome) {
                nudgedToYouTubeHome = true
                Log.d(LOG_TAG, "SAPISID present without LOGIN_INFO; loading https://www.youtube.com/")
                webViewRef?.loadUrl("https://www.youtube.com/")
            }
            return
        }
        verifying = true
        errorMessage = null
        Log.d(LOG_TAG, "Captured authenticated YouTube WebView cookies; verifying session")
        scope.launch {
            val result = onSessionCaptured(session)
            if (result.isSuccess) {
                Log.d(LOG_TAG, "Browser session verified and encrypted")
                completed = true
                verifying = false
                cookieManager.removeAllCookies(null)
                cookieManager.flush()
                onDismiss()
            } else {
                Log.w(LOG_TAG, "Browser session verification failed: ${result.exceptionOrNull()?.message}")
                verifying = false
                errorMessage = result.exceptionOrNull()?.message ?: verifyFailedFallback
            }
        }
    }

    LaunchedEffect(verifying, completed) {
        while (!completed) {
            delay(1_000L)
            if (!verifying && !completed) {
                tryCaptureSession(lastObservedUrl, forceCheck = true)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.account_browser_auto_login_title)) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.cancel),
                            )
                        }
                    },
                    actions = {
                        TextButton(onClick = onImportFromFile) {
                            Text(stringResource(R.string.account_browser_session_import_file))
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(Modifier.fillMaxSize().padding(innerPadding)) {
                Text(
                    text = stringResource(R.string.account_browser_auto_login_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                )
                if (verifying) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                errorMessage?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { context ->
                        WebView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = settings.userAgentString.replace("; wv", "")
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val target = request?.url?.toString().orEmpty()
                                    if (target.isBlank()) return false
                                    val allowed = isAllowedYouTubeLoginHost(target)
                                    if (!allowed) {
                                        Log.w(LOG_TAG, "Blocked navigation host=${Uri.parse(target).host}")
                                    } else {
                                        lastObservedUrl = target
                                    }
                                    return !allowed
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    if (!url.isNullOrBlank()) lastObservedUrl = url
                                    tryCaptureSession(url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    if (!url.isNullOrBlank()) lastObservedUrl = url
                                    tryCaptureSession(url)
                                }
                            }
                            loadUrl(YOUTUBE_WEB_LOGIN_URL)
                            webViewRef = this
                        }
                    },
                )
            }
        }
    }
}
