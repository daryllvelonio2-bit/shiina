package com.example.shiina.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ModelFactsTest {
    @Test fun fillsOnlyWhatTheListLeftOut() {
        val filled = ModelFacts.fill("https://api.deepseek.com/", ListedModel("deepseek-flash", vision = false))
        assertEquals(1_048_576, filled.contextTokens)
        assertEquals(true, filled.toolCalls)
        // What the provider's list says is used as the list says
        assertEquals(false, filled.vision)
    }

    /** Bailian Token Plan uses its own address, and model facts can also be filled in by address. */
    @Test fun tokenPlanAddressHasItsOwnFacts() {
        val filled = ModelFacts.fill("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1", ListedModel("qwen3.7-plus"))
        assertEquals(1_000_000, filled.contextTokens)
        assertEquals(true, filled.toolCalls)
    }

    @Test fun vendorPrefixAndUnknownModels() {
        assertEquals(1_000_000, ModelFacts.fill("https://api.anthropic.com", ListedModel("anthropic/claude-fable-5")).contextTokens)
        val unknown = ListedModel("not-a-real-model")
        assertSame(unknown, ModelFacts.fill("https://api.deepseek.com", unknown))
        val elsewhere = ListedModel("deepseek-flash")
        assertSame(elsewhere, ModelFacts.fill("https://example.com/v1", elsewhere))
    }

    /** Providers that cannot list models: when this address exists in the built-in facts, take the whole thing as the model list; addresses that do not exist are null. */
    @Test fun listedGivesTheBuiltInModelsOfAnAddress() {
        val ark = ModelFacts.listed("https://ark.cn-beijing.volces.com/api/v3/")
        org.junit.Assert.assertTrue(!ark.isNullOrEmpty())
        org.junit.Assert.assertNull(ModelFacts.listed("https://relay.example.com/v1"))
    }

    /** Evidence for fallback gating: address-keyed facts first, else by-id consensus across providers; unknown is null. */
    @Test fun visionAndToolsEvidence() {
        val custom = "https://example.com/v1"
        assertEquals(true, ModelFacts.visionOf(custom, "z-ai/glm-5.3-flash"))
        assertEquals(true, ModelFacts.toolsOf(custom, "z-ai/glm-5.3-flash"))
        assertEquals(true, ModelFacts.visionOf(custom, "google/gemma-3-4b-it"))
        assertEquals(false, ModelFacts.toolsOf(custom, "google/gemma-3-4b-it"))
        assertEquals(null, ModelFacts.visionOf(custom, "fastino/gliner2-pii"))
        assertEquals(null, ModelFacts.toolsOf(custom, "bigcode/starcoder2-15b"))
        assertEquals(true, ModelFacts.visionOf("https://api.deepseek.com", "deepseek-flash"))
        assertEquals(true, ModelFacts.toolsOf("https://api.deepseek.com", "deepseek-flash"))
    }
}
