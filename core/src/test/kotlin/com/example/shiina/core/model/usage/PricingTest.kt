package com.example.shiina.core.model.usage

import com.example.shiina.core.model.Usage
import com.example.shiina.core.run.record.ConversationTokens
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunMetrics
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PricingTest {
    @Test fun calculatesCachePricesAndOnlyShowsARangeInPossiblePeakWindows() {
        val usage = Usage(1_000_000, 1_000_000, 500_000)
        val cost = RunCost()
        // Beijing time Monday 09:00, 12:00 and Sunday 09:00: only the first is in a possible peak window.
        cost.add(DeepSeekTariff, "deepseek-flash", Instant.parse("2026-11-02T01:00:00Z"), usage, 1)
        cost.add(DeepSeekTariff, "deepseek-flash", Instant.parse("2026-11-02T04:00:00Z"), usage, 1)
        cost.add(DeepSeekTariff, "deepseek-v4-flash", Instant.parse("2026-11-01T01:00:00Z"), usage, 1)
        assertEquals(setOf("deepseek"), cost.tariffsWithUsage())
        assertEquals(TaskCost("12", "16"), cost.estimate(mapOf("deepseek" to checkNotNull(DeepSeekPriceTable.parse(markdown)))))
    }

    @Test fun marksUnpricedRequestsAndMissingUsageWithoutCountingThemAsFree() {
        val table = mapOf("deepseek" to checkNotNull(DeepSeekPriceTable.parse(markdown)))
        val cost = RunCost()
        // A provider with no price table: do not charge, and do not treat it as free either
        cost.add(null, "gpt-x", time, Usage(100, 100), 1)
        assertNull(cost.estimate(table))
        cost.add(DeepSeekTariff, "deepseek-unknown", time, Usage(100, 100), 1)
        assertEquals(TaskCost(partial = true), cost.estimate(table))
        cost.add(DeepSeekTariff, "deepseek-flash", time, Usage(1_000_000, 1_000_000, 500_000), 2)
        cost.add(DeepSeekTariff, "deepseek-flash", time, null, 1)
        assertEquals(TaskCost("4", "4", partial = true), cost.estimate(table))
        assertEquals(TaskCost(partial = true), cost.estimate(mapOf("deepseek" to null)))
    }

    @Test fun failsClosedOnChangedTableOrTariffPolicyAndRejectsRelays() {
        assertNull(DeepSeekPriceTable.parse(markdown.replace("14:00", "15:00")))
        assertNull(DeepSeekPriceTable.parse(markdown.replace("0.20 yuan", "USD 0.20")))
        assertNull(DeepSeekPriceTable.parse(markdown.lineSequence().filterNot { "off-peak | 3 yuan" in it }.joinToString("\n")))
        assertTrue(DeepSeekPriceTable.isOfficialEndpoint("https://api.deepseek.com/v1/"))
        assertEquals(DeepSeekTariff, Tariffs.forEndpoint("https://api.deepseek.com/v1"))
        assertEquals(OpenAiTariff, Tariffs.forEndpoint("https://api.openai.com/v1"))
        assertEquals(AnthropicTariff, Tariffs.forEndpoint("https://api.anthropic.com"))
        assertEquals(GeminiTariff, Tariffs.forEndpoint("https://generativelanguage.googleapis.com"))
        assertEquals(XaiTariff, Tariffs.forEndpoint("https://api.x.ai/v1"))
        assertEquals(OpenRouterTariff, Tariffs.forEndpoint("https://openrouter.ai/api/v1"))
        // Relays and lookalike hosts never inherit an official tariff's prices.
        assertNull(Tariffs.forEndpoint("https://api.openai.com.evil.example/v1"))
        assertNull(Tariffs.forEndpoint("http://api.openai.com/v1"))
        assertNull(Tariffs.forEndpoint("https://api.openai.com:8443/v1"))
        assertNull(Tariffs.forEndpoint("https://relay.example.com/openai/v1"))
        assertFalse(DeepSeekPriceTable.isOfficialEndpoint("https://api.deepseek.com.example.test/v1"))
        assertFalse(DeepSeekPriceTable.isOfficialEndpoint("https://api.deepseek.com/v1?proxy=1"))
    }

    @Test fun cachesVerifiedPricesAndSendsNoAuthorization() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(markdown))
            server.enqueue(MockResponse().setBody("<html>temporarily unavailable</html>"))
            server.enqueue(MockResponse().setResponseCode(503))
            var now = time
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build()
            val cache = DeepSeekPriceCache(http) { now }
            val first = checkNotNull(cache.prices())
            val request = server.takeRequest()
            assertEquals("/zh-cn/quick_start/pricing.md", request.path)
            assertNull(request.getHeader("Authorization"))
            assertEquals(first, cache.prices())
            now = time.plusSeconds(3_601)
            assertEquals(first, cache.prices())
            assertEquals(first, cache.prices())
            assertEquals(2, server.requestCount)
            now = time.plusSeconds(86_400)
            assertNull(cache.prices())
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun preservesOptionalCostInRunRecordsAndAlignsTheDisplayedTokens() {
        val tally = RunUsageTally()
        tally.add(Usage(10, 5), 1)
        tally.add(Usage(4, 2), 1)
        val cost = TaskCost("0.1", "0.2")
        val event = tally.event(10, cost)
        val decoded = RunEvent.decode(RunEvent.encode(event)) as RunEvent.ModelCalls
        assertEquals(cost, decoded.cost)
        val metrics = checkNotNull(RunMetrics.of(listOf(
            RunEvent.TaskStarted(0, "check the weather", "deepseek-flash"),
            RunEvent.ModelReply(5, 1, "", null, null, 10, 5, 0, 4),
            decoded,
        )))
        assertEquals(cost, metrics.cost)
        assertEquals(15L, ConversationTokens.turn(metrics))
        assertEquals(21L, ConversationTokens.turn(metrics, includeSideCalls = true))
        assertNull((RunEvent.decode(RunEvent.encode(tally.event(10))) as RunEvent.ModelCalls).cost)
        // Records from before the rename (deepSeekCost / minCny / maxCny) still decode as before
        val old = """{"type":"model_calls","atMs":1,"calls":1,"unreported":0,"inputTokens":1,"outputTokens":1,"cachedTokens":0,"deepSeekCost":{"minCny":"0.1","maxCny":"0.2"}}"""
        assertEquals(TaskCost("0.1", "0.2", currency = "CNY"), (RunEvent.decode(old) as RunEvent.ModelCalls).cost)
    }

    private val time = Instant.parse("2026-11-01T01:00:00Z")
    private val markdown = """
        | model | model | model | deepseek-flash(1) | deepseek-v4-pro |
        | --- | --- | --- | --- | --- |
        | price(2) | million tokens input / (cache hit) | off-peak | 0.20 yuan | 0.80 yuan |
        | price(2) | million tokens input / (cache hit) | peak | 0.40 yuan | 1.60 yuan |
        | price(2) | million tokens input / (cache miss) | off-peak | 1.80 yuan | 3 yuan |
        | price(2) | million tokens input / (cache miss) | peak | 3.60 yuan | 6 yuan |
        | price(2) | million tokens output | off-peak | 3 yuan | 8 yuan |
        | price(2) | million tokens output | peak | 6 yuan | 16 yuan |

        (1) The old name `deepseek-v4-flash` is billed at Flash prices.
        (2) Beijing time Monday to Friday (excluding Chinese statutory holidays) 9:00 - 12:00, 14:00 - 18:00 are peak hours.
    """.trimIndent()
}
