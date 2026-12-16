package com.example.shiina.settings2

import com.example.shiina.settings.KeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the P49 web-search store: the (sealed)
 * config JSON and the problem text. The file halves need Android; everything
 * tested here does not.
 */
class WebSearchStoreTest {

    private val identityCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
    }

    private val configured = StoredWebSearchConfig(
        providerWire = "exa",
        endpoint = "https://example.invalid",
        apiKey = "search-key",
    )

    @Test
    fun sealedRoundTripPreservesKeyWithoutPlaintextField() {
        val raw = webSearchConfigToJson(configured, identityCipher)
        assertFalse("sealed doc must not carry the plaintext key field", raw.contains("\"apiKey\""))
        assertTrue(raw.contains("apiKeySealed"))
        assertEquals(configured, webSearchConfigFromJson(raw, identityCipher))
    }

    @Test
    fun plaintextRoundTripAndDefaults() {
        assertEquals(configured, webSearchConfigFromJson(webSearchConfigToJson(configured, null), null))
        assertEquals(StoredWebSearchConfig(), webSearchConfigFromJson(null, identityCipher))
        assertEquals(StoredWebSearchConfig(), webSearchConfigFromJson("not json", identityCipher))
        // An unknown provider wire reads as no provider picked.
        val raw = """{"provider":"bogus","endpoint":"https://example.invalid"}"""
        assertNull(webSearchConfigFromJson(raw, null).providerWire)
    }

    @Test
    fun problemForNamesEachBlockingReason() {
        assertEquals(
            "No search provider picked.",
            WebSearchStore.problemFor(StoredWebSearchConfig(), groundingAvailable = true),
        )
        assertTrue(
            WebSearchStore.problemFor(StoredWebSearchConfig(providerWire = "searxng"), groundingAvailable = true)!!
                .contains("SearXNG"),
        )
        assertTrue(
            WebSearchStore.problemFor(StoredWebSearchConfig(providerWire = "jina"), groundingAvailable = true)!!
                .contains("Jina"),
        )
        assertTrue(
            WebSearchStore.problemFor(StoredWebSearchConfig(providerWire = "google"), groundingAvailable = false)!!
                .contains("Gemini"),
        )
        assertNull(
            WebSearchStore.problemFor(
                StoredWebSearchConfig(providerWire = "searxng", endpoint = "https://searx.example.invalid"),
                groundingAvailable = true,
            ),
        )
        // You.com works keyless (free tier), so a blank key is not a problem.
        assertNull(WebSearchStore.problemFor(StoredWebSearchConfig(providerWire = "you"), groundingAvailable = true))
    }
}
