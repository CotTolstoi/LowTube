package com.lowtube.android.ui.playback

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.UnknownHostException

/** Bounded counterpart of Windows AutoRecover: at most two fresh-link retries per item session. */
internal object PlaybackRecoveryPolicy {
    const val MAX_RETRIES = 2

    fun shouldRetryResolution(autoRecover: Boolean, retriesUsed: Int, failure: Throwable): Boolean =
        autoRecover && retriesUsed in 0 until MAX_RETRIES &&
            (isTransientResolutionFailure(failure) || isForbiddenResolutionFailure(failure))

    fun shouldRetryPlayerError(
        autoRecover: Boolean,
        retriesUsed: Int,
        errorCode: Int,
        httpStatusCode: Int? = null,
    ): Boolean {
        if (!autoRecover || retriesUsed !in 0 until MAX_RETRIES) return false
        return when (errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> httpStatusCode?.let {
                isTransientHttpStatus(it) || (it == HTTP_FORBIDDEN && retriesUsed < MAX_RETRIES)
            } == true
            else -> errorCode in RETRYABLE_PLAYER_ERRORS
        }
    }

    /** Retry a client-bound 403 with WEB first, then IOS first on the second bounded retry. */
    fun shouldPreferWebClientOnRetry(errorCode: Int, httpStatusCode: Int?, retriesUsed: Int): Boolean =
        errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
            httpStatusCode == HTTP_FORBIDDEN && retriesUsed == 0

    fun shouldPreferIosClientOnRetry(errorCode: Int, httpStatusCode: Int?, retriesUsed: Int): Boolean =
        errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
            httpStatusCode == HTTP_FORBIDDEN && retriesUsed == 1

    fun httpStatusCode(failure: Throwable?): Int? {
        var current = failure
        repeat(MAX_CAUSE_DEPTH) {
            if (current is HttpDataSource.InvalidResponseCodeException) return current.responseCode
            current = current?.cause
        }
        return null
    }

    private fun isTransientHttpStatus(statusCode: Int): Boolean = statusCode == 408 || statusCode in 500..599

    fun retryDelayMillis(nextAttempt: Int): Long = when (nextAttempt) {
        1 -> 1_000L
        2 -> 3_000L
        else -> 0L
    }

    private fun isTransientResolutionFailure(failure: Throwable): Boolean {
        var current: Throwable? = failure
        repeat(MAX_CAUSE_DEPTH) {
            when (current) {
                is InterruptedIOException, is UnknownHostException, is ConnectException, is SocketException -> return true
            }
            val message = current?.message.orEmpty()
            if (TRANSIENT_RESOLUTION_MESSAGE.containsMatchIn(message)) return true
            current = current?.cause
        }
        return false
    }

    private fun isForbiddenResolutionFailure(failure: Throwable): Boolean {
        var current: Throwable? = failure
        repeat(MAX_CAUSE_DEPTH) {
            if (current is HttpDataSource.InvalidResponseCodeException && current.responseCode == HTTP_FORBIDDEN) return true
            if (FORBIDDEN_RESOLUTION_MESSAGE.containsMatchIn(current?.message.orEmpty())) return true
            current = current?.cause
        }
        return false
    }

    private val RETRYABLE_PLAYER_ERRORS = setOf(
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    )
    private val TRANSIENT_RESOLUTION_MESSAGE = Regex(
        "(?i)(?:HTTP\\s+(?:408|5\\d{2})\\b|temporarily unavailable|timed? ?out|connection (?:reset|closed|refused)|network is unreachable)",
    )
    private val FORBIDDEN_RESOLUTION_MESSAGE = Regex("(?i)\\bHTTP\\s+403\\b")
    private const val MAX_CAUSE_DEPTH = 12
    private const val HTTP_FORBIDDEN = 403
}
