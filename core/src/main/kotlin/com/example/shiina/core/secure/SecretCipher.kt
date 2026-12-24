package com.example.shiina.core.secure

/**
 * Authenticated encryption with a key that never leaves the device — the one
 * primitive behind every secret Shiina keeps at rest (provider API keys, memory,
 * task memory, profile).
 *
 * The two halves are deliberately symmetric so a caller can swap the key source
 * without touching storage code (the app hands in an AndroidKeyStore key, JVM
 * tests hand in a throwaway in-memory one):
 *
 * - [encrypt] returns one self-contained blob (IV included) and must **fail
 *   closed**: when there is no usable key it throws, and a caller that cannot
 *   encrypt must not fall back to writing plaintext.
 * - [decrypt] throws when the blob was truncated, tampered with or written by
 *   another key; it never returns a partially readable value.
 */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(data: ByteArray): ByteArray

    /**
     * Encrypt with additional authenticated data (IMP-160): [aad] is bound
     * into the authentication tag but is not stored in the blob, so a blob
     * sealed for one context cannot be spliced into another. A cipher that
     * supports AAD overrides both halves ([AesGcmCipher] does, and every
     * production cipher delegates to it). The default **fails closed**:
     * silently ignoring [aad] would write a v2 blob that authenticates under
     * any context, defeating the binding. Callers that seal WITH aad must
     * never fall back to the no-aad form on failure.
     */
    fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray =
        throw UnsupportedOperationException("this cipher does not support AAD")

    /** Decrypt a blob sealed with [aad]; see [encrypt]. Fails closed like it. */
    fun decrypt(data: ByteArray, aad: ByteArray): ByteArray =
        throw UnsupportedOperationException("this cipher does not support AAD")
}
