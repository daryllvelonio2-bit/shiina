package com.example.shiina.core.secure

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.ProviderException
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * The envelope contract every secret store relies on: a sealed value round-trips,
 * carries a version marker, never exposes the plaintext it wraps, and answers
 * "not readable" (never a half value) when the bytes were touched, truncated or
 * sealed with another key.
 */
class SecretEnvelopeTest {

    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun cipher(key: SecretKey = key()) = AesGcmCipher { key }

    @Test
    fun sealedTextRoundTripsIncludingEmptyAndNonAscii() {
        val cipher = cipher()
        val values = listOf("", "sk-live-0123456789", "ключ-🔑-钥匙", "line1\nline2")

        for (value in values) {
            val sealed = SecretEnvelope.sealText(cipher, value)
            assertTrue("marked: $sealed", SecretEnvelope.isSealedText(sealed))
            assertEquals(value, SecretEnvelope.openText(cipher, sealed))
        }
    }

    @Test
    fun sealedTextCarriesTheMarkerAndNotThePlaintext() {
        val cipher = cipher()
        val sealed = SecretEnvelope.sealText(cipher, "sk-live-0123456789")

        assertTrue(sealed.startsWith(SecretEnvelope.TEXT_PREFIX))
        assertFalse(sealed.contains("sk-live"))
        // 两个密封值不会相同:GCM 的 IV 每次都随机,连空值也不例外
        assertFalse(SecretEnvelope.sealText(cipher, "") == SecretEnvelope.sealText(cipher, ""))
    }

    @Test
    fun base64OfTheEmptyPayloadIsNotASealedValue() {
        // Base64 of nothing is the empty string, so a marker with an empty payload is what a
        // truncated write would look like: there is nothing to decrypt and it must not read
        // back as a valid empty secret — it falls through to the legacy branch instead.
        val markerOnly = SecretEnvelope.TEXT_PREFIX + Base64.getEncoder().encodeToString(ByteArray(0))
        assertEquals(SecretEnvelope.TEXT_PREFIX, markerOnly)

        assertFalse(SecretEnvelope.isSealedText(markerOnly))
        assertNull(SecretEnvelope.openText(cipher(), markerOnly))
        assertNull(SecretEnvelope.openText(cipher(), null))
        assertNull(SecretEnvelope.openText(cipher(), ""))
        assertNull(SecretEnvelope.openText(cipher(), "   "))
    }

    @Test
    fun unmarkedValuesAreLegacyPlaintextNotSealedOnes() {
        assertFalse(SecretEnvelope.isSealedText("sk-live-plaintext"))
        assertNull(SecretEnvelope.openText(cipher(), "sk-live-plaintext"))

        val legacy = "[{\"text\":\"remember this\"}]".toByteArray(Charsets.UTF_8)
        assertFalse(SecretEnvelope.isSealedBytes(legacy))
        assertNull(SecretEnvelope.openBytes(cipher(), legacy))
    }

    @Test
    fun tamperedTextDoesNotOpen() {
        val cipher = cipher()
        val sealed = SecretEnvelope.sealText(cipher, "sk-live-0123456789")
        val body = sealed.substring(SecretEnvelope.TEXT_PREFIX.length).toCharArray()
        // 把中间一个 base64 字符换成另一个合法字符:密文变了,认证就不过
        val at = body.size / 2
        body[at] = if (body[at] == 'A') 'B' else 'A'

        assertNull(SecretEnvelope.openText(cipher, SecretEnvelope.TEXT_PREFIX + String(body)))
        // 坏值不影响原值
        assertEquals("sk-live-0123456789", SecretEnvelope.openText(cipher, sealed))
    }

    @Test
    fun sealedBytesRoundTripAndDetectTampering() {
        val cipher = cipher()
        val plain = "{\"items\":[\"a\"]}".toByteArray(Charsets.UTF_8)
        val sealed = SecretEnvelope.sealBytes(cipher, plain)
        val untouched = sealed.copyOf()

        assertTrue(SecretEnvelope.isSealedBytes(sealed))
        assertArrayEquals(plain, SecretEnvelope.openBytes(cipher, sealed))

        val tampered = sealed.copyOf().also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() }
        assertNull(SecretEnvelope.openBytes(cipher, tampered))

        val truncated = sealed.copyOf(sealed.size - 4)
        assertNull(SecretEnvelope.openBytes(cipher, truncated))
        // 坏值只在读的时候被拒:密封好的那份没被改动
        assertArrayEquals(untouched, sealed)
        assertArrayEquals(plain, SecretEnvelope.openBytes(cipher, sealed))
    }

    @Test
    fun aBlobFromAnotherKeyDoesNotOpen() {
        val sealedText = SecretEnvelope.sealText(cipher(key()), "sk-live-0123456789")
        val sealedBytes = SecretEnvelope.sealBytes(cipher(key()), "{\"a\":1}".toByteArray(Charsets.UTF_8))
        val other = cipher()

        assertNull(SecretEnvelope.openText(other, sealedText))
        assertNull(SecretEnvelope.openBytes(other, sealedBytes))
    }

    @Test
    fun sealingFailsClosedWhenThereIsNoUsableKey() {
        val broken = object : SecretCipher {
            override fun encrypt(plain: ByteArray): ByteArray = throw ProviderException("keystore unavailable")
            override fun decrypt(data: ByteArray): ByteArray = throw ProviderException("keystore unavailable")
        }

        val text = runCatching { SecretEnvelope.sealText(broken, "sk-live-0123456789") }
        val bytes = runCatching { SecretEnvelope.sealBytes(broken, "secret".toByteArray()) }

        assertTrue(text.isFailure)
        assertTrue(bytes.isFailure)
        // 抛异常而不是退回明文:这两处一旦写出去,就是明文落盘
        assertNull(text.getOrNull())
        assertNull(bytes.getOrNull())
    }

    @Test
    fun keystoreFailuresPropagateInsteadOfLookingLikeBrokenData() {
        val busy = object : SecretCipher {
            override fun encrypt(plain: ByteArray): ByteArray = throw ProviderException("keystore busy")
            override fun decrypt(data: ByteArray): ByteArray = throw ProviderException("keystore busy")
        }

        // 密钥库一时不可用 ≠ 内容坏了:调用方要能重试,不能把文件当坏文件挪走
        org.junit.Assert.assertThrows(ProviderException::class.java) {
            SecretEnvelope.openBytes(busy, SecretEnvelope.FILE_MAGIC + ByteArray(32))
        }
        org.junit.Assert.assertThrows(ProviderException::class.java) {
            SecretEnvelope.openText(busy, SecretEnvelope.TEXT_PREFIX + Base64.getEncoder().encodeToString(ByteArray(32)))
        }
    }

    @Test
    fun theMagicEncodesTheFormatVersion() {
        assertEquals("SH1", String(SecretEnvelope.FILE_MAGIC, Charsets.US_ASCII))
        assertEquals(1, SecretEnvelope.VERSION)
        assertEquals("shiina-enc1:", SecretEnvelope.TEXT_PREFIX)
    }
}
