package com.example.shiina.mcpbridge

import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.AesGcmKeyCipher
import com.example.shiina.settings.KeyCipher
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * JVM tests for the pure codec half of [McpServerStore] (P200–P203):
 * [McpServerStore.fromJson] with an injected in-memory AES-GCM cipher — the
 * same cipher the AndroidKeyStore path uses, with a JVM-generated key, so
 * sealing round-trips honestly without faking Android.
 *
 * The Context/file halves ([McpServerStore.load]/[McpServerStore.saveAll]
 * and friends) construct the real KeystoreKeyCipher and need a device;
 * they are harness-only (see .verify/eval-harness.md).
 *
 * Writing direction note: the store has no public toJson (it seals inline
 * in saveAll), so fixtures here are sealed with [SecretEnvelope] directly
 * in exactly the on-disk shape saveAll produces.
 */
class McpServerStoreTest {

    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun cipher(key: SecretKey = key()): KeyCipher = AesGcmKeyCipher { key }

    private fun sealed(cipher: KeyCipher, plain: String): String =
        SecretEnvelope.sealText(cipher, plain)

    private fun doc(entry: JSONObject): String = JSONObject().put("servers", org.json.JSONArray().put(entry)).toString()

    @Test
    fun fromJsonRoundTripsHeadersTokenAndProbeFields() {
        val c = cipher()
        val raw = doc(
            JSONObject()
                .put("id", "srv-1")
                .put("name", "Filesystem")
                .put("transport", "sse")
                .put("endpoint", "https://example.com/mcp")
                .put("enabled", false)
                .put(
                    "headersSealed",
                    JSONObject().put("Authorization", sealed(c, "Bearer abc-token")),
                )
                .put("oauthAccessTokenSealed", sealed(c, "oauth-secret"))
                .put("oauthExpiresAtMs", 123_456L)
                .put("lastProbeAtMs", 111L)
                .put("lastProbeResult", "handshake OK"),
        )

        val parsed = McpServerStore.fromJson(raw, c)
        assertEquals(1, parsed.size)
        val server = parsed.single()
        assertEquals("srv-1", server.id)
        assertEquals("Filesystem", server.name)
        assertEquals("sse", server.transport)
        assertEquals("https://example.com/mcp", server.endpoint)
        assertEquals(false, server.enabled)
        assertEquals(mapOf("Authorization" to "Bearer abc-token"), server.headerValues)
        assertEquals("oauth-secret", server.oauthAccessToken)
        assertEquals(123_456L, server.oauthExpiresAtMs)
        assertEquals(111L, server.lastProbeAtMs)
        assertEquals("handshake OK", server.lastProbeResult)
    }

    @Test
    fun fromJsonDefaultsNameTransportEnabledAndNullables() {
        val raw = doc(
            JSONObject().put("id", "srv-2").put("endpoint", "http://localhost:3000/mcp"),
        )
        val server = McpServerStore.fromJson(raw, cipher()).single()
        assertEquals("http://localhost:3000/mcp", server.name)
        assertEquals("http", server.transport)
        assertTrue(server.enabled)
        assertTrue(server.headerValues.isEmpty())
        assertNull(server.oauthAccessToken)
        assertNull(server.oauthExpiresAtMs)
        assertNull(server.lastProbeAtMs)
        assertNull(server.lastProbeResult)
    }

    @Test
    fun fromJsonSkipsEntriesWithoutIdOrEndpoint() {
        val arr = org.json.JSONArray()
            .put(JSONObject().put("id", "").put("endpoint", "https://x.example"))
            .put(JSONObject().put("id", "srv").put("endpoint", ""))
            .put(JSONObject().put("id", "ok").put("endpoint", "https://ok.example"))
            .put("not an object")
        val raw = JSONObject().put("servers", arr).toString()
        assertEquals(listOf("ok"), McpServerStore.fromJson(raw, cipher()).map { it.id })
    }

    @Test
    fun fromJsonReturnsEmptyForGarbage() {
        assertTrue(McpServerStore.fromJson("", cipher()).isEmpty())
        assertTrue(McpServerStore.fromJson("not json", cipher()).isEmpty())
        assertTrue(McpServerStore.fromJson("{}", cipher()).isEmpty())
    }

    @Test
    fun unopenableSecretsReadAsAbsentNeverPlaintext() {
        val c = cipher()
        val wrongKey = cipher()
        val raw = doc(
            JSONObject()
                .put("id", "srv-3")
                .put("endpoint", "https://example.com/mcp")
                .put(
                    "headersSealed",
                    JSONObject()
                        .put("Authorization", sealed(wrongKey, "Bearer foreign"))
                        .put("X-Plain", "literal-plaintext"),
                )
                .put("oauthAccessTokenSealed", sealed(wrongKey, "foreign-token")),
        )
        val server = McpServerStore.fromJson(raw, c).single()
        // Sealed with another key: does not authenticate here -> absent.
        // Stored literal plaintext: openText answers null -> absent. Neither
        // ever surfaces as a usable value.
        assertTrue(server.headerValues.isEmpty())
        assertNull(server.oauthAccessToken)
    }

    @Test
    fun defaultConfigValuesMatchTheHttpTransport() {
        val server = McpServerConfig(id = "x", name = "X", endpoint = "https://example.com")
        assertEquals("http", server.transport)
        assertTrue(server.enabled)
        assertTrue(server.headerValues.isEmpty())
        assertNull(server.lastProbeAtMs)
        assertNull(server.oauthAccessToken)
    }

    @Test
    fun probeOutcomeDefaultsCarryNoToolCount() {
        val outcome = McpProbeOutcome(ok = false, detail = "No endpoint configured.")
        assertFalse(outcome.ok)
        assertEquals(null, outcome.toolCount)
    }
}
