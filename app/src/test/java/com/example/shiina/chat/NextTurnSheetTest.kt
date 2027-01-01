package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM tests for the modular model-picker sheet (Add provider → providers →
 * models → effort popup): step transitions, the six effort levels, short
 * context labels, and provider-grouped options.
 */
class NextTurnSheetTest {

    @Test
    fun pickingAProviderThenAModelOpensTheEffortStep() {
        assertEquals(NextTurnStep.Providers, NextTurnStep.valueOf("Providers"))
        assertEquals(NextTurnStep.Models, NextTurnStep.valueOf("Models"))
        assertEquals(NextTurnStep.Effort, NextTurnStep.valueOf("Effort"))
        assertEquals(NextTurnStep.Models, nextTurnStepAfterProviderPick(NextTurnStep.Providers))
        assertEquals(NextTurnStep.Effort, nextTurnStepAfterModelPick(NextTurnStep.Models))
        assertEquals(NextTurnStep.Effort, nextTurnStepAfterModelPick(NextTurnStep.Providers))
    }

    @Test
    fun effortStepOffersExactlyTheSixLevelsInOrder() {
        assertEquals(
            listOf("minimal", "low", "medium", "high", "xhigh", "max"),
            sheetEffortLevels,
        )
        assertEquals(
            listOf("Minimal", "Low", "Medium", "High", "XHigh", "Max"),
            sheetEffortLevels.map { thinkingEffortLabel(it) },
        )
    }

    @Test
    fun contextWindowShortLabelFormatsCleanRows() {
        assertNull(contextWindowShortLabel(0))
        assertNull(contextWindowShortLabel(-1))
        assertEquals("32k", contextWindowShortLabel(32_000))
        assertEquals("200k", contextWindowShortLabel(200_000))
        assertEquals("256k", contextWindowShortLabel(256_000))
        assertEquals("1M", contextWindowShortLabel(1_000_000))
        assertEquals("1500", contextWindowShortLabel(1500))
    }

    @Test
    fun modelOptionCarriesContextTokens() {
        val option = ModelOption(model = "m1", provider = "From sandbox", contextTokens = 200_000)
        assertEquals(200_000, option.contextTokens)
        assertEquals(0, ModelOption(model = "m2", provider = "From x").contextTokens)
    }

    @Test
    fun providerOptionGroupsModelsUnderOneProvider() {
        val provider = ProviderOption(
            name = "NVIDIA NIM",
            models = listOf(
                ModelOption("meta/llama-3.3-70b-instruct", "From NVIDIA NIM", 128_000),
                ModelOption("deepseek-ai/deepseek-v3.2", "From NVIDIA NIM", 128_000),
            ),
        )
        assertEquals("NVIDIA NIM", provider.name)
        assertEquals(2, provider.models.size)
        assertEquals("128k", contextWindowShortLabel(provider.models.first().contextTokens))
    }
}
