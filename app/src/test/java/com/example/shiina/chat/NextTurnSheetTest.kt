package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM tests for the redesigned model-picker sheet (clean list → effort):
 * picking a model opens the effort step, the effort step offers exactly
 * Minimal/Low/Medium/High/XHigh/Max, and context windows render short.
 */
class NextTurnSheetTest {

    @Test
    fun pickingAModelOpensTheEffortStep() {
        assertEquals(NextTurnStep.Models, NextTurnStep.valueOf("Models"))
        assertEquals(NextTurnStep.Effort, nextTurnStepAfterPick(NextTurnStep.Models))
        assertEquals(NextTurnStep.Effort, nextTurnStepAfterPick(NextTurnStep.Effort))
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
}
