package com.example.shiina.core.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-195 — bundle redaction: credential shapes, JSON-colon pairs and
 * one-time codes never survive; plain prose and log structure stay intact.
 */
class BundleRedactorTest {

    @Test
    fun jsonColonPairsAreRedacted() {
        val out = BundleRedactor.redact("""{"token": "abc123XYZsecret", "event": "boot"}""")
        assertFalse(out.contains("abc123XYZsecret"))
        assertTrue(out.contains(BundleRedactor.MASK))
        assertTrue(out.contains("\"event\": \"boot\""))
    }

    @Test
    fun apiKeyJsonPairIsRedacted() {
        val out = BundleRedactor.redact("""{"api_key": "sk-live-1234567890"}""")
        assertFalse(out.contains("sk-live-1234567890"))
        assertTrue(out.contains(BundleRedactor.MASK))
    }

    @Test
    fun botTokenShapesAreRedacted() {
        val bare = BundleRedactor.redact("bot token: 123456789:AAEabcdefghijklmnopqrstuvwxyz01234 end")
        assertFalse(bare.contains("123456789:AAEabcdefghijklmnopqrstuvwxyz01234"))
        val json = BundleRedactor.redact("""{"bot_token": "123456789:AAEabcdefghijklmnopqrstuvwxyz01234"}""")
        assertFalse(json.contains("123456789:AAEabcdefghijklmnopqrstuvwxyz01234"))
    }

    @Test
    fun oneTimeCodeNearCodeWordIsRedacted() {
        val out = BundleRedactor.redact("Your verification code is 482913")
        assertFalse(out.contains("482913"))
    }

    @Test
    fun otpKeyValueIsRedacted() {
        val out = BundleRedactor.redact("""{"otp": "482913"}""")
        assertFalse(out.contains("482913"))
        assertTrue(BundleRedactor.redact("otp=482913").contains(BundleRedactor.MASK))
    }

    @Test
    fun jwtIsRedacted() {
        val jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        val out = BundleRedactor.redact("auth=$jwt")
        assertFalse(out.contains(jwt))
        assertTrue(out.contains(BundleRedactor.MASK))
    }

    @Test
    fun plainTextIsUnchanged() {
        assertEquals("plain line keep me", BundleRedactor.redact("plain line keep me"))
        assertEquals(
            "hunter2 password policy meeting",
            BundleRedactor.redact("hunter2 password policy meeting"),
        )
        assertEquals(
            """{"event": "boot success", "atMs": 123}""",
            BundleRedactor.redact("""{"event": "boot success", "atMs": 123}"""),
        )
    }
}
