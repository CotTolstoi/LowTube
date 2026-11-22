package com.lowtube.android.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.EOFException
import java.io.IOException
import javax.net.ssl.SSLProtocolException

/**
 * Sends finite HTTP byte ranges to Google Video Server. Some YouTube stream URLs reject
 * open-ended requests even though the same resource accepts bounded Range requests.
 */
internal class GoogleVideoRangeDataSource(
    private val httpFactory: HttpDataSource.Factory,
) : DataSource {
    private val transferListeners = mutableListOf<TransferListener>()
    private var request: DataSpec? = null
    private var activeSource: HttpDataSource? = null
    private var activeChunkRemaining = 0L
    private var logicalPosition = 0L
    private var logicalRemaining = C.LENGTH_UNSET.toLong()
    private var totalLength = C.LENGTH_UNSET.toLong()
    private var passthrough = false
    private var tlsRangeRetryUsed = false

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners += transferListener
        activeSource?.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        close()
        request = dataSpec
        logicalPosition = dataSpec.position
        logicalRemaining = dataSpec.length
        totalLength = C.LENGTH_UNSET.toLong()
        passthrough = !isGoogleVideo(dataSpec.uri)
        if (passthrough) {
            val source = createHttpSource()
            activeSource = source
            return source.open(dataSpec)
        }

        openNextChunk()
        if (logicalRemaining != C.LENGTH_UNSET.toLong()) return logicalRemaining
        return if (totalLength != C.LENGTH_UNSET.toLong()) {
            (totalLength - dataSpec.position).coerceAtLeast(0L)
        } else {
            activeChunkRemaining
        }
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (logicalRemaining == 0L) return C.RESULT_END_OF_INPUT
        while (true) {
            val source = activeSource ?: return C.RESULT_END_OF_INPUT
            val maxRead = if (passthrough) length else minOf(length.toLong(), activeChunkRemaining).toInt()
            if (maxRead <= 0) {
                closeActiveSource()
                if (logicalRemaining == 0L) return C.RESULT_END_OF_INPUT
                openNextChunk()
                continue
            }

            val bytesRead = try {
                source.read(buffer, offset, maxRead)
            } catch (failure: IOException) {
                if (!passthrough && !tlsRangeRetryUsed && failure.hasSslProtocolException()) {
                    tlsRangeRetryUsed = true
                    closeActiveSourceIgnoringFailure()
                    openNextChunk(forceConnectionClose = true)
                    continue
                }
                throw failure
            }
            if (bytesRead == C.RESULT_END_OF_INPUT) {
                if (passthrough) return C.RESULT_END_OF_INPUT
                if (activeChunkRemaining > 0L) throw EOFException("Google Video Server ended a byte range early.")
                closeActiveSource()
                if (logicalRemaining == 0L) return C.RESULT_END_OF_INPUT
                openNextChunk()
                continue
            }
            if (bytesRead > 0) {
                if (!passthrough) {
                    logicalPosition += bytesRead
                    activeChunkRemaining -= bytesRead
                }
                if (logicalRemaining != C.LENGTH_UNSET.toLong()) {
                    logicalRemaining = (logicalRemaining - bytesRead).coerceAtLeast(0L)
                }
            }
            return bytesRead
        }
    }

    override fun getUri(): Uri? = activeSource?.uri ?: request?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = activeSource?.responseHeaders.orEmpty()

    @Throws(IOException::class)
    override fun close() {
        closeActiveSource()
        request = null
        logicalRemaining = C.LENGTH_UNSET.toLong()
        totalLength = C.LENGTH_UNSET.toLong()
        passthrough = false
    }

    @Throws(IOException::class)
    private fun openNextChunk(forceConnectionClose: Boolean = false) {
        val original = request ?: throw IOException("No active Google Video Server request.")
        if (logicalRemaining == 0L) return
        if (!forceConnectionClose) tlsRangeRetryUsed = false
        val chunkLength = if (logicalRemaining == C.LENGTH_UNSET.toLong()) {
            MAX_RANGE_BYTES
        } else {
            minOf(MAX_RANGE_BYTES, logicalRemaining)
        }
        val chunk = DataSpec.Builder()
            .setUri(original.uri)
            .setHttpMethod(original.httpMethod)
            .setHttpBody(original.httpBody)
            .setHttpRequestHeaders(
                if (forceConnectionClose) {
                    original.httpRequestHeaders.filterKeys { !it.equals("Connection", ignoreCase = true) } + ("Connection" to "close")
                } else {
                    original.httpRequestHeaders
                },
            )
            .setPosition(logicalPosition)
            .setLength(chunkLength)
            .setKey(original.key)
            .setFlags(original.flags)
            .build()
        val source = createHttpSource()
        activeSource = source
        val openedLength = try {
            source.open(chunk)
        } catch (failure: IOException) {
            if (!forceConnectionClose && failure.hasSslProtocolException()) {
                closeActiveSourceIgnoringFailure()
                tlsRangeRetryUsed = true
                openNextChunk(forceConnectionClose = true)
                return
            }
            closeActiveSourceIgnoringFailure()
            throw failure
        }
        val status = source.responseCode
        if (status == 200 && logicalPosition == 0L) {
            // Some CDN responses ignore a Range at byte zero but still return the whole file.
            passthrough = true
            activeChunkRemaining = openedLength.takeIf { it >= 0L } ?: Long.MAX_VALUE
            if (logicalRemaining == C.LENGTH_UNSET.toLong() && openedLength >= 0L) {
                logicalRemaining = openedLength
            }
            return
        }
        if (status != 206) {
            closeActiveSource()
            throw IOException("Google Video Server did not accept a bounded Range request (HTTP $status).")
        }

        val range = source.responseHeaders.entries
            .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull()
        val parsedRange = CONTENT_RANGE.matchEntire(range.orEmpty())
        val rangeStart = parsedRange?.groupValues?.getOrNull(1)?.toLongOrNull()
        val rangeEnd = parsedRange?.groupValues?.getOrNull(2)?.toLongOrNull()
        val rangeTotal = parsedRange?.groupValues?.getOrNull(3)?.toLongOrNull()
        if (rangeStart != logicalPosition || rangeEnd == null || rangeEnd < rangeStart) {
            closeActiveSource()
            throw IOException("Google Video Server returned an invalid Content-Range header.")
        }
        totalLength = rangeTotal ?: totalLength
        activeChunkRemaining = (rangeEnd - rangeStart + 1L).coerceAtMost(chunkLength)
        if (logicalRemaining == C.LENGTH_UNSET.toLong() && totalLength != C.LENGTH_UNSET.toLong()) {
            logicalRemaining = (totalLength - logicalPosition).coerceAtLeast(0L)
        }
    }

    private fun createHttpSource(): HttpDataSource = httpFactory.createDataSource().also { source ->
        transferListeners.forEach(source::addTransferListener)
    }

    @Throws(IOException::class)
    private fun closeActiveSource() {
        val source = activeSource ?: return
        activeSource = null
        activeChunkRemaining = 0L
        source.close()
    }

    private fun closeActiveSourceIgnoringFailure() {
        runCatching { closeActiveSource() }
    }

    private fun Throwable.hasSslProtocolException(): Boolean {
        var current: Throwable? = this
        repeat(MAX_CAUSE_DEPTH) {
            if (current is SSLProtocolException) return true
            current = current?.cause
        }
        return false
    }

    private fun isGoogleVideo(uri: Uri): Boolean {
        val host = uri.host?.lowercase().orEmpty()
        return uri.scheme == "https" && (host == "googlevideo.com" || host.endsWith(".googlevideo.com"))
    }

    internal class Factory(
        private val httpFactory: HttpDataSource.Factory,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = GoogleVideoRangeDataSource(httpFactory)
    }

    private companion object {
        const val MAX_RANGE_BYTES = 1_048_576L
        const val MAX_CAUSE_DEPTH = 8
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)
    }
}
