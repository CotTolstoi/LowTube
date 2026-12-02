package com.lowtube.android.data

import android.content.Context
import android.net.Uri
import com.lowtube.android.model.YouTubeSubscription
import com.lowtube.android.ui.main.isAllowedYouTubeLoginHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class AccountCtrlTest {
    @get:Rule
    val server = LocalHttpRule()

    private class FakeAuthGateway : GoogleAuthGateway {
        val signInCalls = CopyOnWriteArrayList<Boolean>()
        val signOutEmails = CopyOnWriteArrayList<String?>()
        var onSignIn: suspend (Boolean) -> GoogleSignInResult = {
            GoogleSignInResult.NoCredential
        }
        var onAuthorize: suspend (String, String?) -> AuthTokenResult = { _, _ ->
            AuthTokenResult.Success("tok-default")
        }
        var onRevoke: suspend (String?) -> Unit = {}

        override suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean): GoogleSignInResult {
            signInCalls.add(filterByAuthorized)
            return onSignIn(filterByAuthorized)
        }

        override suspend fun authorizeYouTubeScope(scope: String): AuthTokenResult =
            authorizeYouTubeScope(scope, null)

        override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?): AuthTokenResult =
            onAuthorize(scope, accountEmail)

        override suspend fun signOut(currentEmail: String?) {
            signOutEmails.add(currentEmail)
            onRevoke(currentEmail)
        }
    }

    private class FakeBrowserStore(private val nowSec: Long = 1_700_000_000L) : BrowserSessionStorage {
        var stored: YouTubeBrowserSession? = null
        var clearedCount = 0

        override fun read(uri: Uri): YouTubeBrowserSession = throw UnsupportedOperationException()

        override fun read(file: File): YouTubeBrowserSession =
            YouTubeCookieFileParser.parse(file.readText(), nowSec)

        override fun save(session: YouTubeBrowserSession) {
            stored = session
        }

        override fun load(): YouTubeBrowserSession? = stored

        override fun clear() {
            stored = null
            clearedCount++
        }
    }

    private class FakeMessageStore : AccountMessageStore {
        var value: String = ""
        override fun load(): String = value
        override fun save(message: String) {
            value = message
        }
    }

    private class FakeSubscriptionStore : AccountSubscriptionStore {
        val byOwner = LinkedHashMap<String, List<YouTubeSubscription>>()
        val clearedKeys = CopyOnWriteArrayList<String>()

        override fun replaceYouTubeAccountSubscriptions(
            accountEmail: String,
            subscriptions: List<YouTubeSubscription>,
            syncedAt: Long,
        ) {
            byOwner[accountEmail] = subscriptions
        }

        override fun setYouTubeAccountSubscription(
            accountEmail: String,
            channelId: String,
            title: String,
            subscribed: Boolean,
            syncedAt: Long,
        ) {
            val current = byOwner[accountEmail].orEmpty().filterNot { it.channelId == channelId }
            byOwner[accountEmail] = if (subscribed) current + YouTubeSubscription(channelId, title) else current
        }

        override fun clearYouTubeAccountSubscriptions(accountEmail: String) {
            byOwner.remove(accountEmail)
            clearedKeys.add(accountEmail)
        }
    }

    private fun createController(
        gateway: FakeAuthGateway = FakeAuthGateway(),
        browserStore: FakeBrowserStore = FakeBrowserStore(),
        msgStore: FakeMessageStore = FakeMessageStore(),
        prefsStore: InMemoryAccountPreferencesStore = InMemoryAccountPreferencesStore(),
        subStore: FakeSubscriptionStore = FakeSubscriptionStore(),
        nowSec: Long = 1_700_000_000L,
    ): AccountSessionController {
        val dataApi = YouTubeDataApiRepository(server.baseUrl())
        val historyApi = YouTubeAccountHistoryRepository(
            baseUrl = server.baseUrl(),
            client = OkHttpClient.Builder().followRedirects(false).build(),
            pageParser = InnerTubeSearchRepository(context = null),
            nowMs = { nowSec * 1000L },
        )
        return AccountSessionController(
            authGateway = gateway,
            dataApiRepo = dataApi,
            accountHistoryRepo = historyApi,
            browserSessionStore = browserStore,
            libraryRepo = subStore,
            messageStore = msgStore,
            preferencesStore = prefsStore,
            googleSignInConfigured = true,
            ioDispatcher = Dispatchers.IO,
            nowSeconds = { nowSec },
        )
    }

    @Test
    fun guestToGoogleSignInAndProfile() = runBlocking {
        val gateway = FakeAuthGateway().apply {
            onSignIn = { authorized ->
                if (authorized) GoogleSignInResult.NoCredential
                else GoogleSignInResult.Success(
                    GoogleAccountProfile(
                        subject = "user@example.com",
                        email = "user@example.com",
                        displayName = "Alice",
                        pictureUrl = "https://lh3.googleusercontent.com/a/alice",
                    ),
                )
            }
        }
        val prefs = InMemoryAccountPreferencesStore()
        val msgStore = FakeMessageStore()
        val ctrl = createController(gateway = gateway, prefsStore = prefs, msgStore = msgStore)

        val result = ctrl.signInWithGoogle()
        assertTrue(result.isSuccess)
        assertEquals(listOf(true, false), gateway.signInCalls)
        val state = ctrl.state.value
        assertEquals("user@example.com", state.googleEmail)
        assertEquals("Alice", state.googleDisplayName)
        assertEquals("user@example.com", state.activeLibraryAccountKey)
        assertFalse(state.googleSignInBusy)
        assertEquals("user@example.com", prefs.getString("google_account_email"))
        assertTrue(msgStore.load().isNotBlank())
    }

    @Test
    fun signInCancelledAndNoCredential() = runBlocking {
        val gateway = FakeAuthGateway().apply {
            onSignIn = { GoogleSignInResult.Cancelled }
        }
        val ctrl = createController(gateway = gateway)
        assertTrue(ctrl.signInWithGoogle().isFailure)
        assertFalse(ctrl.state.value.googleSignInBusy)
        assertTrue(ctrl.state.value.statusNotice.orEmpty().contains("cancel", ignoreCase = true))

        gateway.onSignIn = { GoogleSignInResult.NoCredential }
        assertTrue(ctrl.signInWithGoogle().isFailure)
        assertFalse(ctrl.state.value.googleSignInBusy)
        assertTrue(ctrl.state.value.statusNotice.orEmpty().contains("Google account", ignoreCase = true))
    }

    @Test
    fun authScopeConsentResolution() = runBlocking {
        val ch = "UC" + "r".repeat(22)
        val gateway = FakeAuthGateway().apply {
            onSignIn = {
                GoogleSignInResult.Success(GoogleAccountProfile("u@example.com", "u@example.com", "U"))
            }
            onAuthorize = { _, _ ->
                AuthTokenResult.ResolutionRequired(
                    launcher = { AuthTokenResult.Success("resolved-tok") },
                )
            }
        }
        val subStore = FakeSubscriptionStore()
        val ctrl = createController(gateway = gateway, subStore = subStore)
        ctrl.signInWithGoogle()

        server.enqueue(body = """{"items":[{"snippet":{"title":"Chan R","resourceId":{"channelId":"$ch"}}}]}""")
        val ok = ctrl.syncAccountSubscriptions()
        assertTrue(ok.isSuccess)
        assertEquals(1, subStore.byOwner["u@example.com"]?.size)

        gateway.onAuthorize = { _, _ ->
            AuthTokenResult.ResolutionRequired(
                launcher = { AuthTokenResult.Cancelled("diag-cancelled-details") },
            )
        }
        val failRes = ctrl.syncAccountSubscriptions()
        assertTrue(failRes.isFailure)
        assertEquals("diag-cancelled-details", ctrl.state.value.authDiagnostics)
    }

    @Test
    fun browserSessionImportAndVerify() = runBlocking {
        val nowSec = 1_700_000_000L
        val futureSec = nowSec + 86_400L
        val tempFile = File.createTempFile("lt-cookies", ".txt")
        tempFile.writeText(
            "# Netscape HTTP Cookie File\n" +
                ".youtube.com\tTRUE\t/\tTRUE\t$futureSec\tLOGIN_INFO\tli-1\n" +
                ".youtube.com\tTRUE\t/\tTRUE\t$futureSec\tSAPISID\tsa-1\n",
        )
        server.handler = { req ->
            when (req.path) {
                "/" -> LocalHttpResponse(
                    200,
                    """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","LOGGED_IN":true});</script></html>""",
                    "text/html",
                )
                "/youtubei/v1/browse" -> LocalHttpResponse(200, """{"contents":{"browseResultsRenderer":{"contents":[]}}}""")
                else -> LocalHttpResponse(404, "{}")
            }
        }
        val browserStore = FakeBrowserStore(nowSec)
        val ctrl = createController(browserStore = browserStore, nowSec = nowSec)
        val res = ctrl.importBrowserCookies(transferFile = tempFile)
        assertTrue(res.isSuccess)
        assertFalse(tempFile.exists())
        assertTrue(ctrl.state.value.browserSessionConnected)
        assertTrue(ctrl.state.value.activeLibraryAccountKey.orEmpty().startsWith("browser:"))
        assertEquals(ctrl.state.value.browserLibraryKey, res.getOrThrow())
    }

    @Test
    fun concurrentScopedOpsDoNotBlock() = runBlocking {
        val ch = "UC" + "c".repeat(22)
        val homeStarted = CompletableDeferred<Unit>()
        val subsStarted = CompletableDeferred<Unit>()
        val releaseBoth = CompletableDeferred<Unit>()
        val bothActiveObserved = AtomicBoolean(false)

        val gateway = FakeAuthGateway().apply {
            onSignIn = { GoogleSignInResult.Success(GoogleAccountProfile("u@example.com", "u@example.com", "U")) }
            onAuthorize = { scope, _ ->
                if (scope == PlayServicesGoogleAuthGateway.YOUTUBE_READONLY_SCOPE) {
                    AuthTokenResult.Success("tok")
                } else {
                    AuthTokenResult.Success("tok")
                }
            }
        }
        val ctrl = createController(gateway = gateway)
        ctrl.signInWithGoogle()

        server.handler = { req ->
            when (req.path) {
                "/" -> LocalHttpResponse(
                    200,
                    """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","LOGGED_IN":true});</script></html>""",
                    "text/html",
                )
                "/youtubei/v1/browse" -> {
                    homeStarted.complete(Unit)
                    runBlocking { withTimeout(5_000) { releaseBoth.await() } }
                    LocalHttpResponse(200, """{"contents":{"browseResultsRenderer":{"contents":[]}}}""")
                }
                "/youtube/v3/subscriptions" -> {
                    subsStarted.complete(Unit)
                    runBlocking { withTimeout(5_000) { releaseBoth.await() } }
                    LocalHttpResponse(200, """{"items":[{"snippet":{"title":"Chan","resourceId":{"channelId":"$ch"}}}]}""")
                }
                else -> LocalHttpResponse(404, "{}")
            }
        }

        val homeJob = async(Dispatchers.Default) { ctrl.loadPersonalizedHome() }
        val subsJob = async(Dispatchers.Default) { ctrl.syncAccountSubscriptions() }
        withTimeout(5_000) {
            homeStarted.await()
            subsStarted.await()
        }
        val ops = ctrl.state.value.activeOperations
        bothActiveObserved.set(AccountOperationKey.HOME in ops && AccountOperationKey.SUBSCRIPTIONS in ops)

        val duplicateHome = ctrl.loadPersonalizedHome()
        assertTrue(duplicateHome.isFailure)

        releaseBoth.complete(Unit)
        assertTrue(withTimeout(5_000) { homeJob.await() }.isSuccess)
        assertTrue(withTimeout(5_000) { subsJob.await() }.isSuccess)
        assertTrue(bothActiveObserved.get())
        assertTrue(ctrl.state.value.activeOperations.isEmpty())
    }

    @Test
    fun accountSwitchCancelsStaleSync() = runBlocking {
        val ch = "UC" + "s".repeat(22)
        val syncEntered = CompletableDeferred<Unit>()
        val releaseOldSync = CompletableDeferred<Unit>()
        val subStore = FakeSubscriptionStore()
        var currentUser = "a@example.com"
        val gateway = FakeAuthGateway().apply {
            onSignIn = {
                GoogleSignInResult.Success(GoogleAccountProfile(currentUser, currentUser, currentUser))
            }
            onAuthorize = { _, email ->
                if (email == "a@example.com") {
                    syncEntered.complete(Unit)
                    releaseOldSync.await()
                }
                AuthTokenResult.Success("tok-$email")
            }
        }
        server.enqueue(body = """{"items":[{"snippet":{"title":"Old Chan","resourceId":{"channelId":"$ch"}}}]}""")

        val ctrl = createController(gateway = gateway, subStore = subStore)
        ctrl.signInWithGoogle()
        val genBefore = ctrl.currentGeneration

        val oldSync = async(Dispatchers.Default) { ctrl.syncAccountSubscriptions() }
        withTimeout(5_000) { syncEntered.await() }

        currentUser = "b@example.com"
        ctrl.signInWithGoogle()
        assertTrue(ctrl.currentGeneration > genBefore)

        releaseOldSync.complete(Unit)
        val oldResult = withTimeout(5_000) { oldSync.await() }
        assertTrue(oldResult.isFailure)
        assertNull(subStore.byOwner["a@example.com"])
    }

    @Test
    fun signOutClearsGoogleAndBrowserKeys() = runBlocking {
        val nowSec = 1_700_000_000L
        val futureSec = nowSec + 86_400L
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "li-2", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sa-2", futureSec, true),
            ),
        )
        val browserKey = session.libraryKey(nowSec)
        val browserStore = FakeBrowserStore(nowSec).apply { stored = session }
        val msgStore = FakeMessageStore()
        val prefsStore = InMemoryAccountPreferencesStore(
            mapOf(
                "google_account_email" to "u@example.com",
                "google_account_name" to "User",
            ),
        )
        val subStore = FakeSubscriptionStore()
        subStore.byOwner["u@example.com"] = listOf(YouTubeSubscription("UC" + "1".repeat(22), "G Chan"))
        subStore.byOwner[browserKey] = listOf(YouTubeSubscription("UC" + "2".repeat(22), "B Chan"))

        val dataApi = YouTubeDataApiRepository(server.baseUrl())
        val gateway = FakeAuthGateway().apply {
            onRevoke = { email ->
                if (email != null) dataApi.revokeAccess("rev-token-$email")
            }
        }
        server.enqueue(statusCode = 200, body = "")

        val ctrl = AccountSessionController(
            authGateway = gateway,
            dataApiRepo = dataApi,
            accountHistoryRepo = YouTubeAccountHistoryRepository(server.baseUrl(), nowMs = { nowSec * 1000L }),
            browserSessionStore = browserStore,
            libraryRepo = subStore,
            messageStore = msgStore,
            preferencesStore = prefsStore,
            ioDispatcher = Dispatchers.IO,
            nowSeconds = { nowSec },
        )

        assertEquals("u@example.com", ctrl.state.value.googleEmail)
        assertTrue(ctrl.state.value.browserSessionConnected)

        ctrl.signOut()

        assertTrue(subStore.clearedKeys.contains("u@example.com"))
        assertTrue(subStore.clearedKeys.contains(browserKey))
        assertTrue(browserStore.clearedCount > 0)
        assertNull(browserStore.load())
        assertEquals("", msgStore.load())
        assertEquals("", prefsStore.getString("google_account_email"))
        assertNull(ctrl.state.value.activeLibraryAccountKey)
        assertEquals("/revoke", server.requests.single().path)
    }

    @Test
    fun likedVideosAndBrowserExpiry() = runBlocking {
        val nowSec = 1_700_000_000L
        val futureSec = nowSec + 86_400L
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "li-3", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sa-3", futureSec, true),
            ),
        )
        val browserStore = FakeBrowserStore(nowSec).apply { stored = session }
        val ctrl = createController(browserStore = browserStore, nowSec = nowSec)

        server.enqueue(
            contentType = "text/html",
            body = """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","LOGGED_IN":true});</script></html>""",
        )
        server.enqueue(
            body = """{"contents":{"browseResultsRenderer":{"contents":[{"playlistVideoRenderer":{"videoId":"dQw4w9WgXcQ","title":{"simpleText":"Liked Browser"}}}]}}}""",
        )
        val liked = ctrl.loadLikedVideos()
        assertTrue(liked.isSuccess)
        assertEquals("Liked Browser", liked.getOrThrow().items.single().title)

        server.reset()
        server.enqueue(
            contentType = "text/html",
            body = """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","LOGGED_IN":true});</script></html>""",
        )
        server.enqueue(statusCode = 401, body = "{}")
        val expired = ctrl.loadWatchLater()
        assertTrue(expired.isFailure)
        assertFalse(ctrl.state.value.browserSessionConnected)
        assertNull(ctrl.state.value.activeLibraryAccountKey)
    }

    @Test
    fun normalizeGoogleWebClientIdCollapsesDuplicateSuffix() {
        assertEquals(
            "262766295435-d2i7l9n5dt4j84h0fstbc3ojtnor36b9.apps.googleusercontent.com",
            normalizeGoogleWebClientId(
                "  262766295435-d2i7l9n5dt4j84h0fstbc3ojtnor36b9.apps.googleusercontent.com.apps.googleusercontent.com  ",
            ),
        )
        assertEquals(
            "262766295435-d2i7l9n5dt4j84h0fstbc3ojtnor36b9.apps.googleusercontent.com",
            normalizeGoogleWebClientId(
                "262766295435-d2i7l9n5dt4j84h0fstbc3ojtnor36b9.apps.googleusercontent.com",
            ),
        )
        assertEquals("", normalizeGoogleWebClientId("   "))
    }

    @Test
    fun webViewCookieParserExtractsOnlyAllowedAuthCookies() {
        val parsed = YouTubeWebViewCookieParser.parse(
            listOf(
                "VISITOR_INFO1_LIVE=ignore; LOGIN_INFO=login-val; PREF=tz=UTC",
                "SAPISID=sapi-1; __Secure-1PAPISID=sapi-2; SID=sid-1",
            ),
        )
        assertNotNull(parsed)
        val names = parsed!!.cookies.map { it.name }.toSet()
        assertEquals(setOf("LOGIN_INFO", "SAPISID", "__Secure-1PAPISID", "SID"), names)
        assertTrue(parsed.isAuthenticated())

        assertNull(YouTubeWebViewCookieParser.parse(listOf("LOGIN_INFO=only-login; VISITOR_INFO1_LIVE=x")))
        assertNull(YouTubeWebViewCookieParser.parse(listOf("SAPISID=only-sapisid")))
    }

    @Test
    fun loadPersonalizedHomePrefersBrowserSessionWhenBothConnected() = runBlocking {
        val nowSec = 1_700_000_000L
        val futureSec = nowSec + 86_400L
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "li-home", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sa-home", futureSec, true),
            ),
        )
        val browserStore = FakeBrowserStore(nowSec).apply { stored = session }
        var oauthAuthorizeCalls = 0
        val gateway = FakeAuthGateway().apply {
            onSignIn = { GoogleSignInResult.Success(GoogleAccountProfile("u@example.com", "u@example.com", "U")) }
            onAuthorize = { _, _ ->
                oauthAuthorizeCalls++
                error("OAuth should not be called for personalized home when browser session is connected")
            }
        }
        val ctrl = createController(gateway = gateway, browserStore = browserStore, nowSec = nowSec)
        ctrl.signInWithGoogle()

        server.enqueue(
            contentType = "text/html",
            body = """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","LOGGED_IN":true});</script></html>""",
        )
        server.enqueue(
            body = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"richGridRenderer":{"contents":[{"richItemRenderer":{"content":{"videoRenderer":{"videoId":"dQw4w9WgXcQ","title":{"runs":[{"text":"Browser Home Pick"}]}}}}}]}}}}]}}}""",
        )

        val homeResult = ctrl.loadPersonalizedHome()
        assertTrue(homeResult.isSuccess)
        assertEquals("Browser Home Pick", homeResult.getOrThrow().items.single().title)
        assertEquals(0, oauthAuthorizeCalls)
    }

    @Test
    fun loginHostAllowlistAcceptsRegionalGoogleAndRejectsUnsafeUrls() {
        assertTrue(isAllowedYouTubeLoginHost("https://accounts.google.com/ServiceLogin"))
        assertTrue(isAllowedYouTubeLoginHost("https://accounts.google.com.ua/ServiceLogin?hl=uk"))
        assertTrue(isAllowedYouTubeLoginHost("https://accounts.google.co.uk/CheckCookie"))
        assertTrue(isAllowedYouTubeLoginHost("https://www.youtube.com/signin"))
        assertTrue(isAllowedYouTubeLoginHost("https://m.youtube.com/"))
        assertFalse(isAllowedYouTubeLoginHost("http://www.youtube.com/"))
        assertFalse(isAllowedYouTubeLoginHost("https://evil.example.com/"))
    }

    @Test
    fun browserSessionConfigurationIsCachedAcrossHomeContinuations() = runBlocking {
        val nowSec = 1_700_000_000L
        val futureSec = nowSec + 86_400L
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "li-cache", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sa-cache", futureSec, true),
            ),
        )
        val browserStore = FakeBrowserStore(nowSec).apply { stored = session }
        var configFetchCount = 0
        server.handler = { req ->
            when {
                req.path == "/" -> {
                    configFetchCount++
                    LocalHttpResponse(
                        200,
                        """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","LOGGED_IN":true,"VISITOR_DATA":"vis-1"});</script></html>""",
                        "text/html",
                    )
                }
                req.path == "/youtubei/v1/browse" -> {
                    LocalHttpResponse(
                        200,
                        """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"richGridRenderer":{"contents":[{"richItemRenderer":{"content":{"videoRenderer":{"videoId":"dQw4w9WgXcQ","title":{"runs":[{"text":"Home Pick"}]}}}}}]}}}}]}}}""",
                    )
                }
                else -> LocalHttpResponse(404, "{}")
            }
        }
        val ctrl = createController(browserStore = browserStore, nowSec = nowSec)

        assertTrue(ctrl.loadPersonalizedHome(pageToken = null).isSuccess)
        assertTrue(ctrl.loadPersonalizedHome(pageToken = "cont-2").isSuccess)
        assertEquals(1, configFetchCount)
    }

    @Test
    fun browserSessionHandlesPlaylistCreateRenameDeleteAddAndComment() = runBlocking {
        val nowSec = 1_700_000_000L
        val futureSec = nowSec + 86_400L
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "li-pl", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sa-pl", futureSec, true),
            ),
        )
        val browserStore = FakeBrowserStore(nowSec).apply { stored = session }
        val ctrl = createController(browserStore = browserStore, nowSec = nowSec)

        server.handler = { req ->
            when (req.path) {
                "/" -> LocalHttpResponse(
                    200,
                    """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261119.01.00","INNERTUBE_API_KEY":"AIza0123456789abcdefghijklmnopqrstuv","LOGGED_IN":true});</script></html>""",
                    "text/html",
                )
                "/youtubei/v1/playlist/create" -> LocalHttpResponse(200, """{"playlistId":"PL1234567890abcdef"}""")
                "/youtubei/v1/browse/edit_playlist" -> LocalHttpResponse(200, """{"status":"STATUS_SUCCEEDED"}""")
                "/youtubei/v1/playlist/delete" -> LocalHttpResponse(200, """{}""")
                "/youtubei/v1/next" -> LocalHttpResponse(
                    200,
                    """{"engagementPanels":[{"createCommentEndpoint":{"createCommentParams":"cp-token-1"}}]}""",
                )
                "/youtubei/v1/comment/create_comment" -> LocalHttpResponse(200, """{}""")
                else -> LocalHttpResponse(404, "{}")
            }
        }

        val created = ctrl.createPlaylist("Browser Picks")
        assertTrue(created.isSuccess)
        val playlist = created.getOrThrow()
        assertEquals("PL1234567890abcdef", playlist.id)

        assertTrue(ctrl.renamePlaylist(playlist, "Renamed Picks").isSuccess)
        assertTrue(ctrl.addToPlaylist(playlist.id, "dQw4w9WgXcQ").isSuccess)
        assertTrue(ctrl.deletePlaylist(playlist.id).isSuccess)
        assertTrue(ctrl.postComment("dQw4w9WgXcQ", "UC" + "a".repeat(22), "Nice video").isSuccess)
    }
}
