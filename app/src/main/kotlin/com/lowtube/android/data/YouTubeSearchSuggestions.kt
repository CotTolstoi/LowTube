package com.lowtube.android.data

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Best-effort public YouTube query suggestions; search itself remains available when this endpoint fails. */
object YouTubeSearchSuggestions {
    suspend fun load(query: String, language: String): List<String> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim().take(MAX_QUERY_LENGTH)
        if (cleanQuery.length < MIN_QUERY_LENGTH) return@withContext emptyList()

        var connection: HttpURLConnection? = null
        try {
            val country = when (language) {
                "uk" -> "UA"
                "ru" -> "RU"
                else -> "US"
            }
            val endpoint = Uri.parse(BASE_URL).buildUpon()
                .appendQueryParameter("client", "firefox")
                .appendQueryParameter("ds", "yt")
                .appendQueryParameter("hl", language)
                .appendQueryParameter("gl", country)
                .appendQueryParameter("q", cleanQuery)
                .build()
            connection = (URL(endpoint.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (connection.responseCode !in 200..299) return@withContext emptyList()
            val body = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) return@withContext emptyList()
                    output.write(buffer, 0, count)
                }
                if (output.size() == 0) return@withContext emptyList()
                String(output.toByteArray(), Charsets.UTF_8)
            }
            val suggestions = JSONArray(body).optJSONArray(1) ?: return@withContext emptyList()
            buildList {
                for (index in 0 until minOf(suggestions.length(), MAX_RESULTS * 3)) {
                    val value = suggestions.optString(index).trim().take(MAX_SUGGESTION_LENGTH)
                    if (value.isNotBlank() && !value.equals(cleanQuery, ignoreCase = true) &&
                        none { it.equals(value, ignoreCase = true) }
                    ) add(value)
                    if (size == MAX_RESULTS) break
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        } finally {
            connection?.disconnect()
        }
    }

    private const val BASE_URL = "https://suggestqueries.google.com/complete/search"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 6.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val CONNECT_TIMEOUT_MS = 2_500
    private const val READ_TIMEOUT_MS = 2_500
    private const val MIN_QUERY_LENGTH = 2
    private const val MAX_QUERY_LENGTH = 120
    private const val MAX_SUGGESTION_LENGTH = 160
    private const val MAX_RESULTS = 6
    private const val MAX_RESPONSE_BYTES = 32 * 1024
}
