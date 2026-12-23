package com.example.shiina.core.secure

import java.util.Base64
import javax.crypto.AEADBadTagException

/**
 * The envelope that marks a value as ours-and-encrypted, so a storage layer can
 * tell three cases apart without guessing: a value this build sealed, a value an
 * older build stored as plaintext, and bytes that are simply unreadable.
 *
 * ```
 * preferences / JSON fields :  "shiina-enc1:" + Base64(IV ‖ ciphertext ‖ tag)        (legacy, no AAD)
 *                              "shiina-enc2:" + Base64(IV ‖ ciphertext ‖ tag)        (IMP-160 AAD)
 * files                     :  "SH1"         +      IV ‖ ciphertext ‖ tag            (legacy, no AAD)
 *                              "SH2"         +      IV ‖ ciphertext ‖ tag            (IMP-160 AAD)
 * ```
 *
 * The version sits in the marker, so a second format would be a new prefix and a
 * new magic rather than a guess about the payload. The marker is also what makes
 * the one-time migration in the stores idempotent: plaintext carries no marker,
 * is read once as-is, and is rewritten through [sealBytes]/[sealText]; a sealed
 * value never carries the legacy shape back.
 *
 * IMP-160 AAD: version 2 binds a context string into the GCM tag ([aadText] /
 * [aadBytes]). The AAD bytes are derived deterministically from the marker
 * itself, never stored, so a v2 blob transplanted into another field or file
 * fails authentication instead of opening under the wrong context. Version 1
 * blobs (written before AAD existed) still open: [openText]/[openBytes] try the
 * v2 form when the marker says so and the v1 form otherwise, and the v2 seal
 * functions are the default writes from now on.
 *
 * Nothing here invents a key. [sealText] and [sealBytes] throw when [cipher]
 * cannot encrypt — a caller that cannot seal must not fall back to plaintext —
 * and the openers answer `null` for a value that is not sealed or does not
 * authenticate, while a key-store failure (locked keystore, busy provider) keeps
 * propagating so callers can retry later instead of mistaking it for a corrupt
 * file. [openTextResult]/[openBytesResult] additionally distinguish "not
 * sealed" from "sealed but unreadable" for callers that must not silently
 * treat a corrupt secret as absent.
 */
object SecretEnvelope {
    /** Legacy envelope version (no AAD); part of both legacy markers. Kept readable forever. */
    const val VERSION: Int = 1

    /** Current envelope version: GCM with AAD bound to the marker context. */
    const val VERSION_AAD: Int = 2

    /** Marker in front of a sealed preference / JSON value. */
    const val TEXT_PREFIX: String = "shiina-enc$VERSION:"

    /** Marker in front of an AAD-sealed preference / JSON value (IMP-160). */
    const val TEXT_PREFIX_AAD: String = "shiina-enc$VERSION_AAD:"

    /** Marker in front of a sealed file. */
    val FILE_MAGIC: ByteArray = "SH$VERSION".toByteArray(Charsets.US_ASCII)

    /** Marker in front of an AAD-sealed file (IMP-160). */
    val FILE_MAGIC_AAD: ByteArray = "SH$VERSION_AAD".toByteArray(Charsets.US_ASCII)

    /** AAD context for text values: derived from the v2 marker, never stored separately. */
    private val aadTextBytes: ByteArray = TEXT_PREFIX_AAD.toByteArray(Charsets.UTF_8)

    /** AAD context for file values: derived from the v2 magic, never stored separately. */
    private val aadBytesBytes: ByteArray = "SH$VERSION_AAD".toByteArray(Charsets.US_ASCII)

    /** Outcome of opening a sealed value (IMP-160): distinguishes absent, legacy, and unreadable. */
    sealed interface OpenResult<out T> {
        /** Nothing sealed was there (absent, blank, or legacy plaintext without a marker). */
        data object NotSealed : OpenResult<Nothing>
        /** The value opened; [value] is the plaintext. */
        data class Opened<T>(val value: T) : OpenResult<T>
        /** A sealed marker was present but the value did not authenticate (tampered, wrong key, or truncated). */
        data object Unreadable : OpenResult<Nothing>
    }

    // --- values in preferences and JSON documents -------------------------------

    /** Sealed form of [plain] (IMP-160 v2 with AAD); throws when [cipher] has no usable key. */
    fun sealText(cipher: SecretCipher, plain: String): String =
        TEXT_PREFIX_AAD + Base64.getEncoder().encodeToString(
            cipher.encrypt(plain.toByteArray(Charsets.UTF_8), aadTextBytes),
        )

    /** Legacy (v1, no-AAD) sealed form; kept for tests and for writing fixtures of old blobs. */
    fun sealTextLegacy(cipher: SecretCipher, plain: String): String =
        TEXT_PREFIX + Base64.getEncoder().encodeToString(cipher.encrypt(plain.toByteArray(Charsets.UTF_8)))

    /**
     * True for a value written by [sealText] or [sealTextLegacy]. The marker alone
     * (base64 of an empty payload is the empty string) is **not** a sealed value:
     * there would be nothing to decrypt, and treating it as readable would be a
     * silent empty secret. Such a value falls through to the legacy path like any
     * other unmarked string.
     */
    fun isSealedText(raw: String?): Boolean =
        raw != null && raw.length > TEXT_PREFIX.length && (raw.startsWith(TEXT_PREFIX) || raw.startsWith(TEXT_PREFIX_AAD))

    /**
     * Plaintext of a sealed value, or null when [raw] is absent, unmarked
     * (plaintext written by an older build) or does not authenticate. A key-store
     * failure propagates — see the class note. Back-compatible: v1 blobs written
     * without AAD open exactly as before.
     */
    fun openText(cipher: SecretCipher, raw: String?): String? =
        when (val r = openTextResult(cipher, raw)) {
            is OpenResult.Opened -> r.value
            else -> null
        }

    /** [openText] with the three-way outcome (IMP-160): absent vs opened vs unreadable. */
    fun openTextResult(cipher: SecretCipher, raw: String?): OpenResult<String> {
        if (!isSealedText(raw)) return OpenResult.NotSealed
        val value = raw ?: return OpenResult.NotSealed
        val aad = value.startsWith(TEXT_PREFIX_AAD)
        val prefix = if (aad) TEXT_PREFIX_AAD else TEXT_PREFIX
        val blob = try {
            Base64.getDecoder().decode(value.substring(prefix.length))
        } catch (e: IllegalArgumentException) {
            return OpenResult.Unreadable // marker matches but base64 is bad: treat as unreadable, not as plaintext
        }
        val plain = openRaw(cipher, blob, if (aad) aadTextBytes else null)
            ?: return OpenResult.Unreadable
        return OpenResult.Opened(plain.toString(Charsets.UTF_8))
    }

    // --- files -------------------------------------------------------------------

    /** Sealed form of [plain] (IMP-160 v2 with AAD); throws when [cipher] has no usable key. */
    fun sealBytes(cipher: SecretCipher, plain: ByteArray): ByteArray =
        FILE_MAGIC_AAD + cipher.encrypt(plain, aadBytesBytes)

    /** Legacy (v1, no-AAD) sealed form; kept for tests and for writing fixtures of old blobs. */
    fun sealBytesLegacy(cipher: SecretCipher, plain: ByteArray): ByteArray =
        FILE_MAGIC + cipher.encrypt(plain)

    /** True for a file this build wrote (either version). Unmarked bytes are an older file (plaintext or pre-envelope ciphertext). */
    fun isSealedBytes(data: ByteArray): Boolean =
        (data.size > FILE_MAGIC.size && FILE_MAGIC.indices.all { data[it] == FILE_MAGIC[it] }) ||
            (data.size > FILE_MAGIC_AAD.size && FILE_MAGIC_AAD.indices.all { data[it] == FILE_MAGIC_AAD[it] })

    /**
     * Content of a sealed file, or null when [data] is unmarked or does not
     * authenticate (truncated, tampered, or written by another key) — callers
     * treat that as a broken file: keep the bytes, start from empty. A key-store
     * failure propagates. Back-compatible: v1 files written without AAD open
     * exactly as before.
     */
    fun openBytes(cipher: SecretCipher, data: ByteArray): ByteArray? =
        when (val r = openBytesResult(cipher, data)) {
            is OpenResult.Opened -> r.value
            else -> null
        }

    /** [openBytes] with the three-way outcome (IMP-160). */
    fun openBytesResult(cipher: SecretCipher, data: ByteArray): OpenResult<ByteArray> {
        if (!isSealedBytes(data)) return OpenResult.NotSealed
        val aad = data.size > FILE_MAGIC_AAD.size &&
            FILE_MAGIC_AAD.indices.all { data[it] == FILE_MAGIC_AAD[it] }
        val magic = if (aad) FILE_MAGIC_AAD else FILE_MAGIC
        val plain = openRaw(cipher, data.copyOfRange(magic.size, data.size), if (aad) aadBytesBytes else null)
            ?: return OpenResult.Unreadable
        return OpenResult.Opened(plain)
    }

    /** One decryption: authentication/short-blob failures are "not ours", anything else is a real failure. */
    private fun openRaw(cipher: SecretCipher, blob: ByteArray, aad: ByteArray?): ByteArray? = try {
        if (aad == null) cipher.decrypt(blob) else cipher.decrypt(blob, aad)
    } catch (e: AEADBadTagException) {
        null // authentication failed: tampered with, wrong key, or never written by us at all
    } catch (e: IllegalArgumentException) {
        null // too short to look like ciphertext
    }
}
