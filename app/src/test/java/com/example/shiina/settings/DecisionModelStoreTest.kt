package com.example.shiina.settings

import com.example.shiina.core.model.decision.DecisionConfig
import com.example.shiina.core.model.decision.DecisionProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of P38 decision-model storage: the (sealed)
 * JSON round-trip and the usability problem text. The SharedPreferences
 * halves need Android; everything tested here does not.
 */
class DecisionModelStoreTest {

    private val identityCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
    }

    private val ready = StoredDecisionConfig(
        enabled = true,
        endpoint = DecisionConfig.TYPE_SAFE_ENDPOINT,
        model = DecisionConfig.TYPE_SAFE_MODEL,
        protocol = DecisionProtocol.SystemOne,
        apiKey = "decision-key",
    )

    @Test
    fun sealedRoundTripPreservesKeyWithoutPlaintextField() {
        val raw = decisionConfigToJson(ready, identityCipher)
        assertFalse("sealed doc must not carry the plaintext key field", raw.contains("\"apiKey\""))
        assertTrue(raw.contains("apiKeySealed"))
        assertEquals(ready, decisionConfigFromJson(raw, identityCipher))
    }

    @Test
    fun plaintextRoundTripAndDefaults() {
        assertEquals(ready, decisionConfigFromJson(decisionConfigToJson(ready, null), null))
        assertEquals(StoredDecisionConfig(), decisionConfigFromJson(null, identityCipher))
        assertEquals(StoredDecisionConfig(), decisionConfigFromJson("not json", identityCipher))
        // Unknown protocol falls back to the inferred one for the endpoint/model.
        val raw = """{"enabled":true,"endpoint":"https://example.invalid/v1/systemone","model":"m","protocol":"Nope","apiKey":"k"}"""
        assertEquals(DecisionProtocol.SystemOne, decisionConfigFromJson(raw, null).protocol)
    }

    @Test
    fun legacyPlaintextReadsUnderCipherAndResealsWithoutPlaintextField() {
        // Pre-P236 document: plaintext `apiKey` is the migration source.
        val legacy = decisionConfigToJson(ready, null)
        assertTrue(hasLegacyDecisionApiKey(legacy))
        val parsed = decisionConfigFromJson(legacy, identityCipher)
        assertEquals(ready, parsed)
        // The load-time migration rewrites via decisionConfigToJson(config, cipher):
        // the rewritten document carries no plaintext field and opens back.
        val resealed = decisionConfigToJson(parsed, identityCipher)
        assertFalse("migrated doc must not carry the plaintext key field", resealed.contains("\"apiKey\""))
        assertFalse(hasLegacyDecisionApiKey(resealed))
        assertEquals(ready, decisionConfigFromJson(resealed, identityCipher))
        assertFalse(hasLegacyDecisionApiKey(null))
        assertFalse(hasLegacyDecisionApiKey(""))
        assertFalse(hasLegacyDecisionApiKey("not json"))
        assertFalse(hasLegacyDecisionApiKey(decisionConfigToJson(ready, identityCipher)))
    }

    @Test
    fun sealedFieldWinsOverLegacyAndUnopenableSealedReadsEmpty() {
        val raw = """{"enabled":true,"endpoint":"${DecisionConfig.TYPE_SAFE_ENDPOINT}","model":"${DecisionConfig.TYPE_SAFE_MODEL}","protocol":"SystemOne","apiKeySealed":"shiina-enc1:!!!not-base64","apiKey":"stale-plain"}"""
        // A sealed value that does not open reads empty, never the stale plaintext.
        assertEquals("", decisionConfigFromJson(raw, identityCipher).apiKey)
        assertTrue(hasLegacyDecisionApiKey(raw))
    }

    @Test
    fun problemNamesEachBlockingReason() {
        assertEquals("Decision model is off.", DecisionModelStore.problem(ready.copy(enabled = false)))
        assertEquals("Add the decision-model API key.", DecisionModelStore.problem(ready.copy(apiKey = "")))
        assertEquals("Enter the decision model id.", DecisionModelStore.problem(ready.copy(model = "")))
        assertTrue(
            DecisionModelStore.problem(ready.copy(endpoint = "http://example.com/x"))!!.contains("https"),
        )
        assertNull(DecisionModelStore.problem(ready))
    }

    @Test
    fun coreConfigMappingDropsTheKey() {
        val core = ready.toCoreConfig()
        assertEquals(ready.endpoint, core.endpoint)
        assertEquals(ready.model, core.model)
        assertEquals(ready.protocol, core.protocol)
        assertEquals(ready, StoredDecisionConfig.fromCore(core, ready.apiKey))
    }
}
