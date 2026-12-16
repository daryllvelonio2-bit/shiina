package com.example.shiina.core.secure

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** `IV ‖ ciphertext ‖ tag`, a fresh IV per call, and nothing readable out of a damaged blob. */
class AesGcmCipherTest {

    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    /** One fixed key per cipher, like the keystore alias: a cipher that generated a key per call could not read its own output. */
    private fun cipher(key: SecretKey = key()) = AesGcmCipher { key }

    @Test
    fun roundTripsBytesIncludingEmpty() {
        val cipher = cipher()
        assertArrayEquals(ByteArray(0), cipher.decrypt(cipher.encrypt(ByteArray(0))))
        val plain = "sk-live-0123456789 ✅".toByteArray(Charsets.UTF_8)
        assertArrayEquals(plain, cipher.decrypt(cipher.encrypt(plain)))
    }

    @Test
    fun everySealCarriesItsOwnIv() {
        val cipher = cipher()
        val plain = "same value twice".toByteArray(Charsets.UTF_8)
        val first = cipher.encrypt(plain)
        val second = cipher.encrypt(plain)

        assertFalse(first.contentEquals(second)) // Each encryption uses a fresh IV, so the same plaintext never yields the same ciphertext.
        // The IV is inside the ciphertext (first 12 bytes); nothing needs storing externally.
        assertFalse(first.copyOfRange(AesGcmCipher.IV_BYTES, first.size).contentEquals(plain))
    }

    @Test
    fun tamperingWithTheBlobIsRejected() {
        val cipher = cipher()
        val sealed = cipher.encrypt("remember this".toByteArray(Charsets.UTF_8))
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }

        org.junit.Assert.assertThrows(AEADBadTagException::class.java) { cipher.decrypt(tampered) }
        assertArrayEquals("remember this".toByteArray(Charsets.UTF_8), cipher.decrypt(sealed))
    }

    @Test
    fun shortBlobsAreRejectedInsteadOfDecoded() {
        val cipher = cipher()
        for (size in 0..AesGcmCipher.IV_BYTES) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { cipher.decrypt(ByteArray(size)) }
        }
    }

    @Test
    fun aBlobFromAnotherKeyIsRejected() {
        val sealed = cipher().encrypt("remember this".toByteArray(Charsets.UTF_8))
        org.junit.Assert.assertThrows(AEADBadTagException::class.java) { cipher().decrypt(sealed) }
    }

    @Test
    fun theIvLengthTheEnvelopeAssumesIsTwelve() {
        assertEquals(12, AesGcmCipher.IV_BYTES)
        assertEquals("AES/GCM/NoPadding", AesGcmCipher.TRANSFORMATION)
    }
}
