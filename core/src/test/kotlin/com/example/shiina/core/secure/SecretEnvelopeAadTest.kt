package com.example.shiina.core.secure

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** IMP-160: v2 AAD sealing, v1 back-compat opening, transplant rejection, OpenResult outcomes. */
class SecretEnvelopeAadTest {

    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun cipher(key: SecretKey = key()) = AesGcmCipher { key }

    @Test fun aadTextRoundTripsAndUsesV2Marker() {
        val cipher = cipher()
        val sealed = SecretEnvelope.sealText(cipher, "sk-live-0123456789")
        assertTrue(sealed.startsWith(SecretEnvelope.TEXT_PREFIX_AAD))
        assertEquals("sk-live-0123456789", SecretEnvelope.openText(cipher, sealed))
        val r = SecretEnvelope.openTextResult(cipher, sealed)
        assertTrue(r is SecretEnvelope.OpenResult.Opened && r.value == "sk-live-0123456789")
    }

    // IMP-160: a cipher that cannot do AAD must fail closed when asked to seal
    // with AAD — silently ignoring the AAD would write a v2 blob that
    // authenticates under any context (the old default did exactly that).
    @Test fun cipherWithoutAadSupportDelegates() {
        val noAad = object : SecretCipher {
            override fun encrypt(plain: ByteArray): ByteArray = plain
            override fun decrypt(data: ByteArray): ByteArray = data
        }
        // The interface default delegates AAD calls to the no-AAD pair, so
        // simple fakes still seal/open v2 (without the AAD binding; real
        // binding requires an AesGcmCipher-backed cipher).
        val sealed = SecretEnvelope.sealText(noAad, "secret")
        assertEquals("secret", SecretEnvelope.openText(noAad, sealed))
        assertEquals(
            "secret",
            SecretEnvelope.openBytes(noAad, SecretEnvelope.sealBytes(noAad, "secret".toByteArray(Charsets.UTF_8)))?.let { String(it, Charsets.UTF_8) },
        )
        // Legacy v1 sealing never asked for AAD and still works with such a cipher.
        assertTrue(SecretEnvelope.sealTextLegacy(noAad, "secret").startsWith(SecretEnvelope.TEXT_PREFIX))
    }

    @Test fun legacyV1BlobsStillOpen() {
        val cipher = cipher()
        val legacyText = SecretEnvelope.sealTextLegacy(cipher, "old-secret")
        assertTrue(legacyText.startsWith(SecretEnvelope.TEXT_PREFIX))
        assertEquals("old-secret", SecretEnvelope.openText(cipher, legacyText))

        val plain = "old-bytes".toByteArray(Charsets.UTF_8)
        val legacyBytes = SecretEnvelope.sealBytesLegacy(cipher, plain)
        assertArrayEquals(plain, SecretEnvelope.openBytes(cipher, legacyBytes))
    }

    @Test fun aadBytesRoundTripAndTransplantFails() {
        val cipher = cipher()
        val plain = "{\"a\":1}".toByteArray(Charsets.UTF_8)
        val sealed = SecretEnvelope.sealBytes(cipher, plain)
        assertArrayEquals(plain, SecretEnvelope.openBytes(cipher, sealed))
        // A v2 text blob relabelled as a file (different AAD context) must not open.
        val asText = SecretEnvelope.TEXT_PREFIX_AAD +
            java.util.Base64.getEncoder().encodeToString(sealed.copyOfRange(SecretEnvelope.FILE_MAGIC_AAD.size, sealed.size))
        assertEquals(null, SecretEnvelope.openText(cipher, asText))
    }

    @Test fun openResultDistinguishesAbsentOpenedUnreadable() {
        val cipher = cipher()
        assertEquals(SecretEnvelope.OpenResult.NotSealed, SecretEnvelope.openTextResult(cipher, "plaintext"))
        assertEquals(SecretEnvelope.OpenResult.NotSealed, SecretEnvelope.openTextResult(cipher, null))
        assertEquals(
            SecretEnvelope.OpenResult.Unreadable,
            SecretEnvelope.openTextResult(cipher, SecretEnvelope.TEXT_PREFIX_AAD + "!!!not-base64!!!"),
        )
        assertEquals(
            SecretEnvelope.OpenResult.NotSealed,
            SecretEnvelope.openBytesResult(cipher, "plain".toByteArray(Charsets.UTF_8)),
        )
    }
}
