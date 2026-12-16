package com.example.shiina.core.secure

import java.util.Base64
import javax.crypto.AEADBadTagException

/**
 * The envelope that marks a value as ours-and-encrypted, so a storage layer can
 * tell three cases apart without guessing: a value this build sealed, a value an
 * older build stored as plaintext, and bytes that are simply unreadable.
 *
 * ```
 * preferences / JSON fields :  "shiina-enc1:" + Base64(IV ‖ ciphertext ‖ tag)
 * files                     :  "SH1"         +      IV ‖ ciphertext ‖ tag
 * ```
 *
 * The version sits in the marker, so a second format would be a new prefix and a
 * new magic rather than a guess about the payload. The marker is also what makes
 * the one-time migration in the stores idempotent: plaintext carries no marker,
 * is read once as-is, and is rewritten through [sealBytes]/[sealText]; a sealed
 * value never carries the legacy shape back.
 *
 * Nothing here invents a key. [sealText] and [sealBytes] throw when [cipher]
 * cannot encrypt — a caller that cannot seal must not fall back to plaintext —
 * and the openers answer `null` for a value that is not sealed or does not
 * authenticate, while a key-store failure (locked keystore, busy provider) keeps
 * propagating so callers can retry later instead of mistaking it for a corrupt
 * file.
 */
object SecretEnvelope {
    /** Envelope version; part of both markers. */
    const val VERSION: Int = 1

    /** Marker in front of a sealed preference / JSON value. */
    const val TEXT_PREFIX: String = "shiina-enc$VERSION:"

    /** Marker in front of a sealed file. */
    val FILE_MAGIC: ByteArray = "SH$VERSION".toByteArray(Charsets.US_ASCII)

    // --- values in preferences and JSON documents -------------------------------

    /** Sealed form of [plain]; throws when [cipher] has no usable key. */
    fun sealText(cipher: SecretCipher, plain: String): String =
        TEXT_PREFIX + Base64.getEncoder().encodeToString(cipher.encrypt(plain.toByteArray(Charsets.UTF_8)))

    /**
     * True for a value written by [sealText]. The marker alone (base64 of an empty
     * payload is the empty string) is **not** a sealed value: there would be
     * nothing to decrypt, and treating it as readable would be a silent empty
     * secret. Such a value falls through to the legacy path like any other
     * unmarked string.
     */
    fun isSealedText(raw: String?): Boolean =
        raw != null && raw.length > TEXT_PREFIX.length && raw.startsWith(TEXT_PREFIX)

    /**
     * Plaintext of a sealed value, or null when [raw] is absent, unmarked
     * (plaintext written by an older build) or does not authenticate. A key-store
     * failure propagates — see the class note.
     */
    fun openText(cipher: SecretCipher, raw: String?): String? {
        if (!isSealedText(raw)) return null
        val value = raw ?: return null
        val blob = try {
            Base64.getDecoder().decode(value.substring(TEXT_PREFIX.length))
        } catch (e: IllegalArgumentException) {
            return null // marker matches but base64 is bad: treat as unreadable, not as plaintext
        }
        return open(cipher, blob)?.toString(Charsets.UTF_8)
    }

    // --- files -------------------------------------------------------------------

    /** Sealed form of [plain]; throws when [cipher] has no usable key. */
    fun sealBytes(cipher: SecretCipher, plain: ByteArray): ByteArray = FILE_MAGIC + cipher.encrypt(plain)

    /** True for a file this build wrote. Unmarked bytes are an older file (plaintext or pre-envelope ciphertext). */
    fun isSealedBytes(data: ByteArray): Boolean =
        data.size > FILE_MAGIC.size && FILE_MAGIC.indices.all { data[it] == FILE_MAGIC[it] }

    /**
     * Content of a sealed file, or null when [data] is unmarked or does not
     * authenticate (truncated, tampered, or written by another key) — callers
     * treat that as a broken file: keep the bytes, start from empty. A key-store
     * failure propagates.
     */
    fun openBytes(cipher: SecretCipher, data: ByteArray): ByteArray? {
        if (!isSealedBytes(data)) return null
        return open(cipher, data.copyOfRange(FILE_MAGIC.size, data.size))
    }

    /** One decryption: authentication/short-blob failures are "not ours", anything else is a real failure. */
    private fun open(cipher: SecretCipher, blob: ByteArray): ByteArray? = try {
        cipher.decrypt(blob)
    } catch (e: AEADBadTagException) {
        null // authentication failed: tampered with, wrong key, or never written by us at all
    } catch (e: IllegalArgumentException) {
        null // too short to look like ciphertext
    }
}
