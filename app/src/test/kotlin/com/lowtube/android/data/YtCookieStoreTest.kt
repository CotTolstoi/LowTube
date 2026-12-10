package com.lowtube.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.KeyGenerator

class YtCookieStoreTest {
    private val nowSec = 1_700_000_000L
    private val futureSec = nowSec + 86_400L

    @Test
    fun parsesNetscapeAndFiltersAllowlist() {
        val raw = "\uFEFF" + """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	$futureSec	LOGIN_INFO	login-abc
            #HttpOnly_.youtube.com	TRUE	/	TRUE	$futureSec	SAPISID	sapi-xyz
            youtube.com	FALSE	/	TRUE	$futureSec	__Secure-1PAPISID	1p-secret
            .youtube.com	TRUE	/	TRUE	$futureSec	UNKNOWN_TRACKER	drop-me
            .youtube.com	TRUE	/	FALSE	$futureSec	SID	drop-insecure
            .youtube.com	TRUE	/	TRUE	${nowSec - 10}	HSID	drop-expired
            .youtube.com	TRUE	/	TRUE	$futureSec	SSID	bad;value
            .notyoutube.com	TRUE	/	TRUE	$futureSec	APISID	drop-host
        """.trimIndent()

        val session = YouTubeCookieFileParser.parse(raw, nowSec)
        val names = session.cookies.map { it.name }.toSet()
        assertEquals(setOf("LOGIN_INFO", "SAPISID", "__Secure-1PAPISID"), names)
        assertTrue(session.isAuthenticated(nowSec))
    }

    @Test
    fun generatesSapisidHashAndCookieHeader() {
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "login1", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "root-secret", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/youtubei/v1", "SAPISID", "api-secret", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "__Secure-1PAPISID", "1p-secret", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "__Secure-3PAPISID", "3p-secret", futureSec, true),
            ),
        )

        val auth = session.authorizationHeader(path = "/youtubei/v1/browse", nowSeconds = nowSec)!!
        val expectedSapi = sha1("$nowSec api-secret https://www.youtube.com")
        val expected1p = sha1("$nowSec 1p-secret https://www.youtube.com")
        val expected3p = sha1("$nowSec 3p-secret https://www.youtube.com")
        assertTrue(auth.contains("SAPISIDHASH ${nowSec}_$expectedSapi"))
        assertTrue(auth.contains("SAPISID1PHASH ${nowSec}_$expected1p"))
        assertTrue(auth.contains("SAPISID3PHASH ${nowSec}_$expected3p"))

        val cookieHdr = session.cookieHeader(path = "/youtubei/v1/browse", nowSeconds = nowSec)
        assertTrue(cookieHdr.startsWith("SAPISID=api-secret;"))

        val key1 = session.libraryKey(nowSec)
        val key2 = session.libraryKey(nowSec)
        assertEquals(key1, key2)
        assertTrue(key1.startsWith("browser:"))
        assertEquals(40, key1.length)
    }

    @Test
    fun rejectsMissingIdentityOrExpired() {
        val noLogin = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t$futureSec\tSAPISID\tsapi"
        try {
            YouTubeCookieFileParser.parse(noLogin, nowSec)
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }

        val noSapisid = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t$futureSec\tLOGIN_INFO\tli"
        try {
            YouTubeCookieFileParser.parse(noSapisid, nowSec)
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }

        val expiringSession = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "li", nowSec + 5, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sa", nowSec + 5, true),
            ),
        )
        assertTrue(expiringSession.isAuthenticated(nowSec))
        assertFalse(expiringSession.isAuthenticated(nowSec + 5))
    }

    @Test
    fun corruptOrExpiredEnvelopeClears() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val session = YouTubeBrowserSession(
            listOf(
                YouTubeBrowserCookie(".youtube.com", "/", "LOGIN_INFO", "li-1", futureSec, true),
                YouTubeBrowserCookie(".youtube.com", "/", "SAPISID", "sa-1", futureSec, true),
            ),
        )

        val encoded = SessionEnvelopeCodec.encode(session, key, nowSec)
        val decoded = SessionEnvelopeCodec.decode(encoded, { key }, nowSec)
        assertNotNull(decoded)
        assertEquals(session.libraryKey(nowSec), decoded!!.libraryKey(nowSec))

        assertNull(SessionEnvelopeCodec.decode(encoded.copyOf(8), { key }, nowSec))

        val wrongVersion = encoded.copyOf().apply { this[0] = 99 }
        assertNull(SessionEnvelopeCodec.decode(wrongVersion, { key }, nowSec))

        val tampered = encoded.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        assertNull(SessionEnvelopeCodec.decode(tampered, { key }, nowSec))

        assertNull(SessionEnvelopeCodec.decode(encoded, { key }, futureSec + 1))
    }

    private fun sha1(value: String): String = MessageDigest.getInstance("SHA-1")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
