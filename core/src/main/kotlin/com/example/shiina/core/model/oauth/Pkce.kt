package com.example.shiina.core.model.oauth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Random values for PKCE (RFC 7636) and callback checking. Freshly generated per sign-in, never persisted.
 * The verifier is 32 random bytes in base64url (43 characters, inside the spec-required 43-128 range, all in the allowed character set).
 */
object Pkce {
    private val random = SecureRandom()

    /** A new verifier (code_verifier). */
    fun verifier(bytes: Int = 32): String = randomString(bytes)

    /** S256: the verifier's SHA-256, base64url without padding. */
    fun challenge(verifier: String): String =
        b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** The random string (state) echoed back in the callback to recognize this sign-in attempt. */
    fun state(): String = randomString(24)

    private fun randomString(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).let(::b64url)

    private fun b64url(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
}
