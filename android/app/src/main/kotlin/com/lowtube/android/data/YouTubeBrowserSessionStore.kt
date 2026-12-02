package com.lowtube.android.data

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A narrowly scoped, imported YouTube web session. Cookie values are credentials. */
internal data class YouTubeBrowserCookie(
    val domain: String,
    val path: String,
    val name: String,
    val value: String,
    val expiresAtSeconds: Long,
    val secure: Boolean,
)

internal data class YouTubeBrowserSession(val cookies: List<YouTubeBrowserCookie>) {
    fun libraryKey(nowSeconds: Long = System.currentTimeMillis() / 1000L): String {
        val identityMaterial = matchingCookies(
            YOUTUBE_HOST,
            "/youtubei/v1/browse",
            nowSeconds,
        )
            .filter { it.name in IDENTITY_COOKIE_NAMES }
            .sortedWith(compareBy<YouTubeBrowserCookie> { it.name }.thenBy { it.domain }.thenBy { it.path })
            .joinToString("\u0000") { "${it.name}@${it.domain}${it.path}=${it.value}" }
        require(identityMaterial.isNotBlank()) { "The imported YouTube browser session has no account identity." }
        val digest = MessageDigest.getInstance("SHA-256").digest(identityMaterial.toByteArray(Charsets.UTF_8))
        return "browser:" + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    fun cookieHeader(host: String = YOUTUBE_HOST, path: String = "/", nowSeconds: Long = System.currentTimeMillis() / 1000L): String =
        matchingCookies(host, path, nowSeconds)
            .sortedWith(compareByDescending<YouTubeBrowserCookie> { it.path.length }.thenBy { it.name }.thenBy { it.domain })
            .joinToString("; ") { "${it.name}=${it.value}" }

    private fun matchingCookies(host: String, path: String, nowSeconds: Long) = cookies.asSequence()
        .filter { it.secure && (it.expiresAtSeconds == 0L || it.expiresAtSeconds > nowSeconds) }
        .filter { cookie ->
            val domain = cookie.domain.removePrefix(".")
            host == domain || (cookie.domain.startsWith('.') && host.endsWith(".$domain"))
        }
        .filter { cookiePathMatches(path, it.path) }

    private fun cookiePathMatches(requestPath: String, cookiePath: String): Boolean {
        if (requestPath == cookiePath) return true
        if (!requestPath.startsWith(cookiePath)) return false
        return cookiePath.endsWith('/') || requestPath.getOrNull(cookiePath.length) == '/'
    }

    fun authorizationHeader(
        origin: String = YOUTUBE_ORIGIN,
        path: String = "/",
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String? {
        val active = matchingCookies(YOUTUBE_HOST, path, nowSeconds)
            .sortedByDescending { it.path.length }
            .distinctBy(YouTubeBrowserCookie::name)
            .associateBy(YouTubeBrowserCookie::name)
        val candidates = listOf(
            "SAPISIDHASH" to active["SAPISID"]?.value,
            "SAPISID1PHASH" to active["__Secure-1PAPISID"]?.value,
            "SAPISID3PHASH" to active["__Secure-3PAPISID"]?.value,
        )
        return candidates.mapNotNull { (scheme, secret) ->
            if (secret.isNullOrBlank()) null else "$scheme ${nowSeconds}_${sha1Hex("$nowSeconds $secret $origin")}"
        }.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    fun isAuthenticated(nowSeconds: Long = System.currentTimeMillis() / 1000L): Boolean {
        val active = matchingCookies(YOUTUBE_HOST, "/youtubei/v1/browse", nowSeconds).toList()
        val loginPresent = active.any { it.name == "LOGIN_INFO" && it.value.isNotBlank() }
        val sapisidPresent = active.any { it.name in AUTHORIZATION_COOKIE_NAMES && it.value.isNotBlank() }
        return loginPresent && sapisidPresent
    }

    private fun sha1Hex(value: String): String = MessageDigest.getInstance("SHA-1")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    companion object {
        private val IDENTITY_COOKIE_NAMES = setOf("LOGIN_INFO", "SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID")
        private val AUTHORIZATION_COOKIE_NAMES = setOf("SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID")
        const val YOUTUBE_HOST = "www.youtube.com"
        const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    }
}

/** Parses only the YouTube authentication cookies from a Netscape cookie export. */
internal object YouTubeCookieFileParser {
    internal val allowedNames = setOf(
        "SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID",
        "SID", "HSID", "SSID", "APISID", "__Secure-1PSID", "__Secure-3PSID",
        "__Secure-1PSIDTS", "__Secure-3PSIDTS", "LOGIN_INFO",
    )
    private val cookieNamePattern = Regex("^[A-Za-z0-9_\\-]{1,96}$")
    private const val MAX_COOKIE_COUNT = 48
    private const val MAX_COOKIE_VALUE_LENGTH = 8 * 1024

    fun parse(source: String, nowSeconds: Long = System.currentTimeMillis() / 1000L): YouTubeBrowserSession {
        require(source.length <= YouTubeBrowserSessionStore.MAX_IMPORT_BYTES) { "The selected cookie file is too large." }
        val firstLine = source.lineSequence().firstOrNull().orEmpty().removePrefix("\uFEFF")
        require(firstLine == "# Netscape HTTP Cookie File" || firstLine == "# HTTP Cookie File") {
            "Choose a Netscape/Mozilla cookies.txt file exported from a browser session."
        }
        val cookies = LinkedHashMap<Triple<String, String, String>, YouTubeBrowserCookie>()
        source.lineSequence().drop(1).forEach { rawLine ->
            if (rawLine.isBlank()) return@forEach
            val line = if (rawLine.startsWith("#HttpOnly_")) rawLine.removePrefix("#HttpOnly_") else {
                if (rawLine.startsWith('#')) return@forEach
                rawLine
            }
            val fields = line.split('\t', limit = 7)
            if (fields.size != 7) return@forEach
            val rawDomain = fields[0].lowercase()
            if (rawDomain !in setOf(".youtube.com", "youtube.com")) return@forEach
            val includeSubdomains = fields[1].equals("TRUE", ignoreCase = true)
            if (rawDomain.startsWith('.') && !includeSubdomains) return@forEach
            val domain = if (includeSubdomains) ".youtube.com" else "youtube.com"
            val path = fields[2].takeIf { it.startsWith('/') && it.length <= 256 } ?: return@forEach
            val secure = fields[3].equals("TRUE", ignoreCase = true)
            if (!secure) return@forEach
            val expiry = fields[4].toLongOrNull() ?: return@forEach
            if (expiry != 0L && expiry <= nowSeconds) return@forEach
            val name = fields[5]
            val value = fields[6]
            if (name !in allowedNames || !cookieNamePattern.matches(name)) return@forEach
            if (value.isBlank() || value.length > MAX_COOKIE_VALUE_LENGTH || value.any { it.isISOControl() || it == ';' }) return@forEach
            cookies[Triple(domain, path, name)] = YouTubeBrowserCookie(domain, path, name, value, expiry, secure)
            require(cookies.size <= MAX_COOKIE_COUNT) { "The cookie file contains too many YouTube session cookies." }
        }
        val session = YouTubeBrowserSession(cookies.values.toList())
        require(session.isAuthenticated(nowSeconds)) {
            "The export has no active YouTube login cookies. Export it again from a browser signed in to YouTube."
        }
        return session
    }
}

/** Extracts supported YouTube authentication cookies from WebView CookieManager headers. */
internal object YouTubeWebViewCookieParser {
    private const val MAX_COOKIE_COUNT = 48
    private const val MAX_COOKIE_VALUE_LENGTH = 8 * 1024

    fun parse(
        cookieHeaders: List<String>,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): YouTubeBrowserSession? {
        val byName = LinkedHashMap<String, YouTubeBrowserCookie>()
        cookieHeaders.forEach { header ->
            header.split(';').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) return@forEach
                val name = pair.substring(0, eq).trim()
                if (name !in YouTubeCookieFileParser.allowedNames) return@forEach
                val value = pair.substring(eq + 1).trim()
                if (value.isBlank() || value.length > MAX_COOKIE_VALUE_LENGTH || value.any { it.isISOControl() || it == ';' }) {
                    return@forEach
                }
                if (byName.size >= MAX_COOKIE_COUNT && name !in byName) return@forEach
                byName[name] = YouTubeBrowserCookie(
                    domain = ".youtube.com",
                    path = "/",
                    name = name,
                    value = value,
                    expiresAtSeconds = 0L,
                    secure = true,
                )
            }
        }
        return YouTubeBrowserSession(byName.values.toList()).takeIf { it.isAuthenticated(nowSeconds) }
    }
}

internal interface BrowserSessionStorage {
    fun read(uri: Uri): YouTubeBrowserSession
    fun read(file: File): YouTubeBrowserSession
    fun save(session: YouTubeBrowserSession)
    fun load(): YouTubeBrowserSession?
    fun clear()
}

internal object SessionEnvelopeCodec {
    private const val MAX_COOKIE_VALUE_LENGTH = 8 * 1024
    private const val MAX_COOKIE_COUNT = 48
    private const val IV_LENGTH = 12
    private const val FORMAT_VERSION: Byte = 1
    internal const val MAX_STORED_BYTES = 64 * 1024

    fun encode(
        session: YouTubeBrowserSession,
        key: SecretKey,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): ByteArray {
        require(session.isAuthenticated(nowSeconds)) { "The YouTube browser session is no longer active." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = byteArrayOf(FORMAT_VERSION) + cipher.iv + cipher.doFinal(sessionToJson(session).toByteArray(Charsets.UTF_8))
        require(encrypted.size <= MAX_STORED_BYTES)
        return encrypted
    }

    fun decode(
        encrypted: ByteArray,
        keyProvider: () -> SecretKey,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): YouTubeBrowserSession? {
        val session = runCatching {
            require(encrypted.size > IV_LENGTH + 1 && encrypted[0] == FORMAT_VERSION)
            val iv = encrypted.copyOfRange(1, 1 + IV_LENGTH)
            val cipherText = encrypted.copyOfRange(1 + IV_LENGTH, encrypted.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(128, iv))
            sessionFromJson(String(cipher.doFinal(cipherText), Charsets.UTF_8), nowSeconds)
        }.getOrNull()
        return session?.takeIf { it.isAuthenticated(nowSeconds) }
    }

    internal fun sessionToJson(session: YouTubeBrowserSession): String = JSONObject()
        .put("version", FORMAT_VERSION.toInt())
        .put("cookies", JSONArray().apply {
            session.cookies.forEach { cookie ->
                put(JSONObject()
                    .put("domain", cookie.domain)
                    .put("path", cookie.path)
                    .put("name", cookie.name)
                    .put("value", cookie.value)
                    .put("expiry", cookie.expiresAtSeconds)
                    .put("secure", cookie.secure))
            }
        }).toString()

    internal fun sessionFromJson(source: String, nowSeconds: Long): YouTubeBrowserSession {
        val root = JSONObject(source)
        require(root.optInt("version") == FORMAT_VERSION.toInt())
        val array = root.optJSONArray("cookies") ?: throw IOException("The encrypted YouTube session is invalid.")
        require(array.length() in 1..MAX_COOKIE_COUNT)
        val cookies = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val domain = item.optString("domain")
                val name = item.optString("name")
                val value = item.optString("value")
                if (domain !in setOf(".youtube.com", "youtube.com") || name !in YouTubeCookieFileParser.allowedNames) continue
                if (value.isBlank() || value.length > MAX_COOKIE_VALUE_LENGTH) continue
                val path = item.optString("path", "/").takeIf { it.startsWith('/') && it.length <= 256 } ?: continue
                val expiry = item.optLong("expiry")
                if (expiry != 0L && expiry <= nowSeconds) continue
                add(YouTubeBrowserCookie(domain, path, name, value, expiry, item.optBoolean("secure")))
            }
        }
        val session = YouTubeBrowserSession(cookies)
        require(session.isAuthenticated(nowSeconds))
        return session
    }
}

/** Imports and stores session cookies encrypted with a non-exportable Android Keystore key. */
internal class YouTubeBrowserSessionStore(
    context: Context,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) : BrowserSessionStorage {
    private val resolver = context.applicationContext.contentResolver
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, STORE_FILE_NAME))

    override fun read(uri: Uri): YouTubeBrowserSession {
        val stream = resolver.openInputStream(uri) ?: throw IOException("The selected cookie file could not be opened.")
        return stream.use(::readAndParse)
    }

    override fun read(file: File): YouTubeBrowserSession {
        if (!file.isFile || file.length() > MAX_IMPORT_BYTES) {
            throw IOException("The temporary Windows session transfer file is missing or too large.")
        }
        return file.inputStream().use(::readAndParse)
    }

    /** Clears the raw imported credential bytes as soon as the parser has copied supported cookies. */
    private fun readAndParse(input: InputStream): YouTubeBrowserSession {
        val bytes = readBounded(input, MAX_IMPORT_BYTES)
        try {
            val source = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
            return YouTubeCookieFileParser.parse(source, nowSeconds())
        } finally {
            bytes.fill(0)
        }
    }

    override fun save(session: YouTubeBrowserSession) = saveEncrypted(session)

    override fun load(): YouTubeBrowserSession? {
        val session = runCatching {
            val encrypted = file.openRead().use { readBounded(it, MAX_STORED_BYTES) }
            SessionEnvelopeCodec.decode(encrypted, { getKey(create = false) }, nowSeconds())
        }.getOrNull()
        if (session != null) return session

        // Never leave an unusable or expired credential export persisted on the device.
        clear()
        return null
    }

    override fun clear() {
        file.delete()
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun saveEncrypted(session: YouTubeBrowserSession) {
        val encrypted = SessionEnvelopeCodec.encode(session, getKey(create = true), nowSeconds())
        val output = file.startWrite()
        try {
            output.write(encrypted)
            output.fd.sync()
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }

    private fun getKey(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) throw IOException("The encrypted YouTube session key is unavailable. Import the session again.")
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun readBounded(input: InputStream, maximumBytes: Int): ByteArray {
        val output = SensitiveByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        try {
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maximumBytes) throw IOException("The selected session file is too large.")
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally {
            buffer.fill(0)
            output.clearSensitive()
        }
    }

    private class SensitiveByteArrayOutputStream : ByteArrayOutputStream() {
        fun clearSensitive() {
            buf.fill(0)
            reset()
        }
    }

    companion object {
        const val MAX_IMPORT_BYTES = 2 * 1024 * 1024
        private const val MAX_STORED_BYTES = SessionEnvelopeCodec.MAX_STORED_BYTES
        private const val STORE_FILE_NAME = "youtube-browser-session.bin"
        private const val KEY_ALIAS = "lowtube-youtube-browser-session-v1"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
    }
}
