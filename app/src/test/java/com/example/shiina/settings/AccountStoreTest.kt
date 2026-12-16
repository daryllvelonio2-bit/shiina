package com.example.shiina.settings

import com.example.shiina.core.model.chatgpt.ChatGptSession
import com.example.shiina.core.model.oauth.AccountSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of P37 account storage: the (sealed) JSON
 * round-trip, the core-session mappings, and sign-out clearing tokens. The
 * SharedPreferences halves need Android; everything tested here does not.
 */
class AccountStoreTest {

    /** Identity cipher: round-trips bytes so the envelope format is exercised without a keystore. */
    private val identityCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
    }

    private val xai = StoredAccountSession(
        provider = "xai",
        accountId = "sub-1",
        label = "user@example.com",
        clientId = "client-1",
        issuer = "https://auth.x.ai",
        tokenUrl = "https://auth.x.ai/oauth2/token",
        apiBase = "https://api.x.ai/v1",
        scopes = listOf("openid", "api:access"),
        expiresAtMs = 123L,
        accessToken = "access-token",
        refreshToken = "refresh-token",
    )

    @Test
    fun sealedRoundTripPreservesTokensWithoutPlaintextFields() {
        val raw = accountsToJson(listOf(xai), identityCipher)
        assertFalse("sealed doc must not carry plaintext token fields", raw.contains("\"accessToken\""))
        assertFalse(raw.contains("\"refreshToken\""))
        assertTrue(raw.contains("accessSealed"))
        assertEquals(listOf(xai), accountsFromJson(raw, identityCipher))
    }

    @Test
    fun plaintextRoundTripAndLegacyRead() {
        assertEquals(listOf(xai), accountsFromJson(accountsToJson(listOf(xai), null), null))
        // A legacy plaintext document still opens under a cipher (read once for migration).
        assertEquals(listOf(xai), accountsFromJson(accountsToJson(listOf(xai), null), identityCipher))
        assertTrue(accountsFromJson("not json", identityCipher).isEmpty())
        assertTrue(accountsFromJson(null, identityCipher).isEmpty())
    }

    @Test
    fun signedOutClearsTokensButKeepsIdentity() {
        val out = xai.signedOut()
        assertFalse(out.signedIn)
        assertEquals("", out.accessToken)
        assertEquals("", out.refreshToken)
        assertEquals(0L, out.expiresAtMs)
        assertEquals("user@example.com", out.label)
        assertTrue(xai.signedIn)
    }

    @Test
    fun coreSessionMappingsRoundTrip() {
        val core = AccountSession(
            provider = "xai", accountId = "sub-1", label = "user@example.com",
            accessToken = "a", refreshToken = "r", expiresAtMs = 9L,
            scopes = listOf("openid"), apiBase = "https://api.x.ai/v1",
            clientId = "c", issuer = "https://auth.x.ai", tokenUrl = "https://auth.x.ai/oauth2/token",
        )
        assertEquals(core, StoredAccountSession.fromCore(core).toCoreAccountSession())

        val chatGpt = ChatGptSession(
            clientId = "cid", sub = "sub-2", email = "gpt@example.com",
            accessToken = "a", refreshToken = "r", idToken = "id", expiresAtMs = 7L,
            scopes = listOf("chatgpt.tokens.use.direct"),
        )
        val stored = StoredAccountSession.fromChatGpt(chatGpt)
        assertEquals("chatgpt", stored.provider)
        assertEquals(chatGpt, stored.toChatGptSession())
        assertTrue(stored.toChatGptSession().planUsage)
    }

    @Test
    fun openRouterKeyRecordIsSignedInWithApiBase() {
        val stored = StoredAccountSession.openRouterKey(" sk-or-v1 ")
        assertEquals("openrouter", stored.provider)
        assertEquals("sk-or-v1", stored.accessToken)
        assertEquals("https://openrouter.ai/api/v1", stored.apiBase)
        assertTrue(stored.signedIn)
    }
}
