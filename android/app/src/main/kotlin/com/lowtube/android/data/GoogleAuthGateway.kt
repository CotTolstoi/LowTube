package com.lowtube.android.data

import android.accounts.Account
import android.content.Context
import android.content.IntentSender
import android.util.Patterns
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.lowtube.android.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

sealed interface GoogleSignInResult {
    data class Success(val profile: GoogleAccountProfile) : GoogleSignInResult
    data object Cancelled : GoogleSignInResult
    data object NoCredential : GoogleSignInResult
    data class Error(val message: String, val cause: Throwable? = null) : GoogleSignInResult
}

sealed interface AuthTokenResult {
    data class Success(val accessToken: String) : AuthTokenResult
    data class ResolutionRequired(
        val intentSender: IntentSender? = null,
        val launcher: (suspend () -> AuthTokenResult)? = null,
    ) : AuthTokenResult
    data class Cancelled(val diagnostics: String) : AuthTokenResult
    data class Error(val message: String, val cause: Throwable? = null) : AuthTokenResult
}

interface GoogleAuthGateway {
    suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean): GoogleSignInResult
    suspend fun authorizeYouTubeScope(scope: String): AuthTokenResult
    suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?): AuthTokenResult =
        authorizeYouTubeScope(scope)
    suspend fun signOut(currentEmail: String?)
}

class PlayServicesGoogleAuthGateway(
    private val appContext: Context,
    private val webClientIdProvider: () -> String = {
        appContext.getString(R.string.google_web_client_id).trim()
    },
    private val currentAccountEmailProvider: () -> String = { "" },
    private val revokeAccessToken: suspend (String) -> Unit = {},
    private val resolutionLauncher: (suspend (IntentSender) -> AuthTokenResult)? = null,
) : GoogleAuthGateway {
    override suspend fun signIn(activityContext: Context?, filterByAuthorized: Boolean): GoogleSignInResult {
        val webClientId = normalizeGoogleWebClientId(webClientIdProvider())
        if (webClientId.isBlank()) {
            return GoogleSignInResult.Error(appContext.getString(R.string.account_oauth_not_configured))
        }
        val credentialContext = activityContext ?: appContext
        return try {
            val credentialManager = CredentialManager.create(credentialContext)
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(
                    GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(filterByAuthorized)
                        .setServerClientId(webClientId)
                        .setAutoSelectEnabled(filterByAuthorized)
                        .build(),
                )
                .build()
            val response = credentialManager.getCredential(credentialContext, request)
            if (response.credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                return GoogleSignInResult.Error(appContext.getString(R.string.account_sign_in_failed))
            }
            val credential = GoogleIdTokenCredential.createFrom(response.credential.data)
            val email = credential.id.trim().take(MAX_EMAIL_LENGTH)
            if (email.isBlank() || !Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                return GoogleSignInResult.Error(appContext.getString(R.string.account_sign_in_failed))
            }
            GoogleSignInResult.Success(
                GoogleAccountProfile(
                    subject = email,
                    email = email,
                    displayName = credential.displayName.orEmpty().trim().take(MAX_DISPLAY_NAME_LENGTH)
                        .ifBlank { email.substringBefore('@') },
                    pictureUrl = GoogleProfileAvatarPolicy.validate(credential.profilePictureUri?.toString().orEmpty()),
                ),
            )
        } catch (_: GetCredentialCancellationException) {
            GoogleSignInResult.Cancelled
        } catch (_: NoCredentialException) {
            GoogleSignInResult.NoCredential
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val message = if (normalizeGoogleWebClientId(webClientIdProvider()).isBlank()) {
                appContext.getString(R.string.account_oauth_not_configured)
            } else {
                accountAuthorizationError(appContext, failure)
            }
            GoogleSignInResult.Error(message, failure)
        }
    }

    override suspend fun authorizeYouTubeScope(scope: String): AuthTokenResult =
        authorizeYouTubeScope(scope, currentAccountEmailProvider())

    override suspend fun authorizeYouTubeScope(scope: String, accountEmail: String?): AuthTokenResult {
        val email = accountEmail?.trim().orEmpty().ifBlank { currentAccountEmailProvider().trim() }
        if (email.isBlank()) {
            return AuthTokenResult.Error("Sign in with Google before accessing YouTube account data.")
        }
        return suspendCancellableCoroutine { continuation ->
            val request = AuthorizationRequest.builder()
                .setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
                .setRequestedScopes(listOf(Scope(scope)))
                .build()
            Identity.getAuthorizationClient(appContext).authorize(request)
                .addOnSuccessListener { authorization ->
                    if (!continuation.isActive) return@addOnSuccessListener
                    if (authorization.hasResolution()) {
                        val pendingIntent = authorization.pendingIntent
                        if (pendingIntent == null) {
                            continuation.resume(AuthTokenResult.Error("Google did not return a YouTube permission request."))
                        } else {
                            val sender = pendingIntent.intentSender
                            continuation.resume(
                                AuthTokenResult.ResolutionRequired(
                                    intentSender = sender,
                                    launcher = resolutionLauncher?.let { launch -> { launch(sender) } },
                                ),
                            )
                        }
                    } else {
                        val token = authorization.accessToken.orEmpty()
                        if (token.isBlank()) {
                            continuation.resume(AuthTokenResult.Error("Google returned no YouTube access token."))
                        } else {
                            continuation.resume(AuthTokenResult.Success(token))
                        }
                    }
                }
                .addOnFailureListener { failure ->
                    if (!continuation.isActive) return@addOnFailureListener
                    val apiException = findAuthorizationApiException(failure)
                    if (apiException?.statusCode == CommonStatusCodes.CANCELED) {
                        continuation.resume(AuthTokenResult.Cancelled(googleAuthorizationCancelledMessage(appContext, failure)))
                    } else {
                        continuation.resume(AuthTokenResult.Error(accountAuthorizationError(appContext, failure), failure))
                    }
                }
        }
    }

    override suspend fun signOut(currentEmail: String?) {
        runCatching { CredentialManager.create(appContext).clearCredentialState(ClearCredentialStateRequest()) }
        val email = currentEmail?.trim().orEmpty()
        if (email.isBlank()) return
        val silentToken = suspendCancellableCoroutine<String?> { continuation ->
            val request = AuthorizationRequest.builder()
                .setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
                .setRequestedScopes(
                    listOf(
                        Scope(OPENID_SCOPE),
                        Scope(EMAIL_SCOPE),
                        Scope(PROFILE_SCOPE),
                        Scope(YOUTUBE_READONLY_SCOPE),
                    ),
                )
                .build()
            Identity.getAuthorizationClient(appContext).authorize(request)
                .addOnSuccessListener { authorization ->
                    if (!continuation.isActive) return@addOnSuccessListener
                    val token = authorization.accessToken.orEmpty()
                    continuation.resume(if (!authorization.hasResolution() && token.isNotBlank()) token else null)
                }
                .addOnFailureListener {
                    if (continuation.isActive) continuation.resume(null)
                }
        }
        if (!silentToken.isNullOrBlank()) {
            runCatching { revokeAccessToken(silentToken) }
        }
    }

    companion object {
        const val OPENID_SCOPE = "openid"
        const val EMAIL_SCOPE = "email"
        const val PROFILE_SCOPE = "profile"
        const val YOUTUBE_READONLY_SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
        const val YOUTUBE_MANAGE_SCOPE = "https://www.googleapis.com/auth/youtube"
        const val YOUTUBE_COMMENT_SCOPE = "https://www.googleapis.com/auth/youtube.force-ssl"
        private const val GOOGLE_ACCOUNT_TYPE = "com.google"
        private const val MAX_EMAIL_LENGTH = 320
        private const val MAX_DISPLAY_NAME_LENGTH = 256
    }
}

internal fun normalizeGoogleWebClientId(raw: String): String {
    var normalized = raw.trim()
    val doubleSuffix = GOOGLE_CLIENT_ID_SUFFIX + GOOGLE_CLIENT_ID_SUFFIX
    while (normalized.endsWith(doubleSuffix, ignoreCase = true)) {
        normalized = normalized.dropLast(GOOGLE_CLIENT_ID_SUFFIX.length)
    }
    return normalized
}

internal fun accountAuthorizationError(context: Context, failure: Throwable): String {
    val apiFailure = findAuthorizationApiException(failure)
    return when (apiFailure?.statusCode) {
        CommonStatusCodes.DEVELOPER_ERROR -> context.getString(R.string.account_oauth_not_configured)
        CommonStatusCodes.CANCELED -> googleAuthorizationCancelledMessage(context, failure)
        else -> if (apiFailure != null) {
            val details = GoogleAuthorizationDiagnostics.collect(context)
            context.getString(
                R.string.account_sign_in_status_failed,
                CommonStatusCodes.getStatusCodeString(apiFailure.statusCode),
                apiFailure.statusCode,
                details.provider,
                details.providerVersion.ifBlank { "unknown" },
                context.getString(
                    if (details.authorizationApiAvailable) R.string.account_authorization_api_available
                    else R.string.account_authorization_api_not_detected,
                ),
            )
        } else if (failure is GetCredentialException) {
            val details = GoogleAuthorizationDiagnostics.collect(context)
            val detail = failure.errorMessage?.toString().orEmpty()
                .replace(Regex("[\\r\\n\\t]+"), " ")
                .trim()
                .take(MAX_CREDENTIAL_ERROR_DETAIL_LENGTH)
            val errorType = failure::class.java.simpleName.ifBlank { "GetCredentialException" }
            val detailPart = if (detail.isNotBlank()) ": $detail" else ""
            context.getString(R.string.account_sign_in_failed) +
                " ($errorType$detailPart; ${details.provider} ${details.providerVersion.ifBlank { "unknown" }}; " +
                "pkg=${details.packageName}; sha1=${details.signingSha1})"
        } else {
            context.getString(R.string.account_sign_in_failed)
        }
    }
}

internal fun findAuthorizationApiException(failure: Throwable?): ApiException? {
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

internal fun googleAuthorizationCancelledMessage(context: Context, failure: Throwable?): String {
    val details = GoogleAuthorizationDiagnostics.collect(context)
    val result = findAuthorizationApiException(failure)?.let { "ApiException ${it.statusCode}" } ?: "RESULT_CANCELED"
    val message = if (details.provider.equals("microG", ignoreCase = true)) {
        R.string.account_authorization_cancelled_microg_diagnostic
    } else {
        R.string.account_authorization_cancelled_diagnostic
    }
    return context.getString(
        message,
        result,
        details.provider,
        details.providerVersion.ifBlank { "unknown" },
        context.getString(
            if (details.authorizationApiAvailable) R.string.account_authorization_api_available
            else R.string.account_authorization_api_not_detected,
        ),
        details.packageName,
        details.signingSha1,
    )
}

private const val MAX_AUTHORIZATION_CAUSE_DEPTH = 8
private const val GOOGLE_CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"
private const val MAX_CREDENTIAL_ERROR_DETAIL_LENGTH = 160
