package com.example.shiina.core.model.usage

import com.example.shiina.core.model.Usage
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

class ProviderPricingTest {
    @Test fun officialProviderTablesPriceKnownFamiliesAndRejectUnknownModels() = runTest {
        val http = OkHttpClient()
        suspend fun table(t: Tariff): PriceTable? = t.source(http).table()

        val openai = table(OpenAiTariff)
        assertEquals(Rates(BigDecimal("0.125"), BigDecimal("1.25"), BigDecimal("10.00")), openai?.rates("gpt-5.4", 0)?.first)
        assertEquals(Rates(BigDecimal("0.025"), BigDecimal("0.25"), BigDecimal("2.00")), openai?.rates("gpt-5-mini", 0)?.first)
        assertEquals(Rates(BigDecimal("0.025"), BigDecimal("0.10"), BigDecimal("0.40")), openai?.rates("gpt-4.1-nano", 0)?.first)
        assertEquals(Rates(BigDecimal("0.50"), BigDecimal("2.00"), BigDecimal("8.00")), openai?.rates("gpt-4.1", 0)?.first)
        assertNull(openai?.rates("not-an-openai-model", 0))

        val anthropic = table(AnthropicTariff)
        assertEquals(Rates(BigDecimal("0.50"), BigDecimal("5.00"), BigDecimal("25.00")), anthropic?.rates("claude-opus-4-5", 0)?.first)
        assertEquals(Rates(BigDecimal("0.30"), BigDecimal("3.00"), BigDecimal("15.00")), anthropic?.rates("claude-sonnet-5", 0)?.first)
        assertEquals(Rates(BigDecimal("0.10"), BigDecimal("1.00"), BigDecimal("5.00")), anthropic?.rates("claude-haiku-4-5", 0)?.first)
        assertNull(anthropic?.rates("gpt-5", 0))

        val gemini = table(GeminiTariff)
        assertEquals(Rates(BigDecimal("0.3125"), BigDecimal("1.25"), BigDecimal("10.00")), gemini?.rates("gemini-2.5-pro", 0)?.first)
        assertEquals(Rates(BigDecimal("0.075"), BigDecimal("0.30"), BigDecimal("2.50")), gemini?.rates("gemini-2.5-flash", 0)?.first)
        assertEquals(Rates(BigDecimal("0.025"), BigDecimal("0.10"), BigDecimal("0.40")), gemini?.rates("gemini-2.5-flash-lite", 0)?.first)
        assertNull(gemini?.rates("gemini-embedding-001", 0))

        val xai = table(XaiTariff)
        assertEquals(Rates(BigDecimal("0.75"), BigDecimal("3.00"), BigDecimal("15.00")), xai?.rates("grok-4.5", 0)?.first)
        assertEquals(Rates(BigDecimal("0.075"), BigDecimal("0.30"), BigDecimal("0.50")), xai?.rates("grok-3-mini", 0)?.first)
        assertNull(xai?.rates("grok-imagine-image", 0))

        val openrouter = table(OpenRouterTariff)
        assertNotNull(openrouter?.rates("openai/gpt-5.4", 0))
        assertNotNull(openrouter?.rates("anthropic/claude-sonnet-5", 0))
        assertNotNull(openrouter?.rates("google/gemini-2.5-flash", 0))
        assertEquals(
            Rates(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
            openrouter?.rates("openai/gpt-5.4:free", 0)?.first,
        )
        assertNull(openrouter?.rates("unknown-vendor/model", 0))
    }

    @Test fun taskCostTotalsAcrossProvidersInOneCurrencyAndMarksUnpricedPartial() = runTest {
        val http = OkHttpClient()
        val tables = Tariffs.all.associate { it.id to it.source(http).table() }
        val cost = RunCost()
        val at = Instant.parse("2026-11-02T01:00:00Z")
        cost.add(OpenAiTariff, "gpt-5", at, Usage(inputTokens = 1_000_000, outputTokens = 500_000, cachedInputTokens = 200_000), 1)
        cost.add(AnthropicTariff, "claude-sonnet-5", at, Usage(inputTokens = 1_000_000, outputTokens = 200_000), 1)
        cost.add(XaiTariff, "grok-4.5", at, Usage(inputTokens = 1_000_000, outputTokens = 100_000), 1)
        // 6.025 (OpenAI) + 6.0 (Anthropic) + 4.5 (xAI) = 16.525
        val estimate = cost.estimate(tables)
        assertEquals(TaskCost("16.525", "16.525", currency = "USD"), estimate)
        assertFalse(estimate!!.partial)
        assertEquals(setOf("openai", "anthropic", "xai"), cost.tariffsWithUsage())

        // Unknown model: estimate stays partial and counts only what a table priced.
        val family = RunCost()
        family.add(OpenAiTariff, "gpt-5", at, Usage(1_000_000, 100_000, 0), 1)
        family.add(OpenAiTariff, "not-a-model", at, Usage(1_000_000, 100_000, 0), 1)
        val partial = family.estimate(tables)!!
        assertEquals("2.25", partial.min)
        assertTrue(partial.partial)

        // Mixing CNY (DeepSeek) and USD (OpenAI) in one task stays partial and keeps only the first currency.
        val mixed = RunCost()
        mixed.add(OpenAiTariff, "gpt-5", at, Usage(1_000_000, 0, 0), 1)
        mixed.add(DeepSeekTariff, "deepseek-flash", at, Usage(1_000_000, 0, 0), 1)
        val mixedEstimate = mixed.estimate(tables)!!
        assertEquals("1.25", mixedEstimate.min)
        assertTrue(mixedEstimate.partial)
    }
}
