package com.example.shiina.settings

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.GroupMember
import com.example.shiina.core.model.GroupStrategy
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.Usage
import com.example.shiina.core.model.usage.PriceTable
import com.example.shiina.core.model.usage.Rates
import com.example.shiina.core.model.usage.Tariff
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

class LatencyBenchmarkTest {

    private fun provider(name: String) = StoredProvider(name = name, baseUrl = "", apiKey = "k", models = listOf("m1"))

    private fun reply() = ModelReply(parts = listOf(com.example.shiina.core.model.Part.Text("ok")), stopReason = StopReason.EndTurn, usage = null)

    private class Fake(val fail: Boolean = false) : ChatModel {
        override val capabilities: Capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
        override val name: String = "m1"
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            if (fail) throw IllegalStateException("boom")
            return ModelReply(parts = listOf(com.example.shiina.core.model.Part.Text("ok")), stopReason = StopReason.EndTurn, usage = null)
        }
    }

    private class FakeStream : StreamingChatModel {
        override val capabilities: Capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
        override val name: String = "m1"
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
            ModelReply(parts = listOf(com.example.shiina.core.model.Part.Text("ok")), stopReason = StopReason.EndTurn, usage = null)
        override suspend fun completeStreaming(
            system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
        ): ModelReply {
            onText("")
            onText("o")
            onText("ok")
            return ModelReply(parts = listOf(com.example.shiina.core.model.Part.Text("ok")), stopReason = StopReason.EndTurn, usage = null)
        }
    }

    @Test
    fun suggestOrderPutsFastestOkFirstAndFailuresLast() {
        val slow = FallbackChainBuilder.Measured(provider("a"), "slow", ttftMs = 900)
        val fast = FallbackChainBuilder.Measured(provider("b"), "fast", ttftMs = 120)
        val bad = FallbackChainBuilder.Measured(provider("c"), "bad", error = "rejected")
        val ordered = FallbackChainBuilder.suggestOrder(listOf(slow, bad, fast))
        assertEquals(listOf("fast", "slow", "bad"), ordered.map { it.model })
        assertEquals(listOf("fast", "slow"), FallbackChainBuilder.orderedPairs(listOf(slow, bad, fast)).map { it.second })
    }

    @Test
    fun groupFromMeasuredDisablesFailures() {
        val g = FallbackChainBuilder.groupFromMeasured(
            "auto-fallback", "Auto",
            listOf(
                FallbackChainBuilder.Measured(provider("a"), "m", ttftMs = 50),
                FallbackChainBuilder.Measured(provider("b"), "n", error = "x"),
            ),
        )
        assertEquals(2, g.members.size)
        assertTrue(g.members[0].enabled)
        assertFalse(g.members[1].enabled)
        assertTrue(g.members[0].configId.contains("m"))
    }

    @Test
    fun measureRecordsFailureWithoutThrowing() = runBlocking {
        val m = LatencyBenchmark.measure(provider("a"), "m1", build = { _, _ -> Fake(fail = true) })
        assertFalse(m.ok)
        assertTrue(m.error!!.isNotBlank())
    }

    @Test
    fun measureStreamingUsesFirstTextTime() = runBlocking {
        var clock = 1_000L
        val m = LatencyBenchmark.measure(
            provider("a"), "m1",
            build = { _, _ -> FakeStream() },
            nowMs = { clock += 10L; clock },
        )
        assertTrue(m.ok)
        assertTrue((m.ttftMs ?: -1) >= 0L)
    }

    @Test
    fun candidatesExcludeMissingKeysAndSandboxLocal() {
        val noKey = StoredProvider(name = "paid", baseUrl = "https://example.invalid/v1", apiKey = "", models = listOf("m1", ""))
        val keyed = StoredProvider(name = "keyed", baseUrl = "https://example.invalid/v1", apiKey = "k", models = listOf("m1"))
        val sandboxLocal = ProviderModelFactory.localProvider().copy(
            name = "Sandbox local",
            kind = ProviderModelFactory.LOCAL_TRANSPORT_SANDBOX,
            models = listOf("llama3.1"),
        )
        val free = StoredProvider(
            name = ProviderModelFactory.FREE_PROVIDER_NAME,
            baseUrl = "",
            apiKey = "",
            models = listOf("free-model"),
            kind = ProviderModelFactory.KIND_ZEN_FREE,
        )
        val result = FallbackChainBuilder.candidates(listOf(noKey, keyed, sandboxLocal, free))
        assertEquals(false, result.first { it.provider.name == "paid" && it.model == "m1" }.available)
        assertTrue(result.first { it.provider.name == "paid" && it.model == "m1" }.excludedReason!!.contains("No API key"))
        assertEquals(false, result.first { it.provider.name == "paid" && it.model.isBlank() }.available)
        assertTrue(result.first { it.provider.name == "keyed" }.available)
        assertFalse(result.first { it.provider.name == "Sandbox local" }.available)
        assertTrue(result.first { it.provider.name == ProviderModelFactory.FREE_PROVIDER_NAME }.available)
    }

    @Test
    fun cheapestFirstPutsPricedBeforeUnknownAndCheaperFirst() {
        val unknownFast = FallbackChainBuilder.Measured(provider("u"), "unknown", ttftMs = 80)
        val expensive = FallbackChainBuilder.Measured(provider("a"), "exp", ttftMs = 500, costEstimate = 0.02, costCurrency = "USD")
        val cheap = FallbackChainBuilder.Measured(provider("b"), "cheap", ttftMs = 900, costEstimate = 0.001, costCurrency = "USD")
        val ordered = FallbackChainBuilder.suggestOrder(listOf(unknownFast, expensive, cheap), FallbackChainBuilder.ChainMode.CheapestFirst)
        assertEquals(listOf("cheap", "exp", "unknown"), ordered.map { it.model })
    }

    @Test
    fun groupFromMeasuredCarriesCostRanksOnlyForPricedMembers() {
        val g = FallbackChainBuilder.groupFromMeasured(
            "auto-fallback", "Auto",
            listOf(
                FallbackChainBuilder.Measured(provider("a"), "exp", ttftMs = 100, costEstimate = 0.02, costCurrency = "USD"),
                FallbackChainBuilder.Measured(provider("b"), "cheap", ttftMs = 300, costEstimate = 0.001, costCurrency = "USD"),
                FallbackChainBuilder.Measured(provider("c"), "unknown", ttftMs = 50),
            ),
            FallbackChainBuilder.ChainMode.CheapestFirst,
        )
        assertEquals("cheap", g.members.first { it.costRank == 0 }.configId.substringAfterLast('/'))
        assertEquals(1, g.members.first { it.configId.endsWith("exp") }.costRank)
        assertNull(g.members.first { it.configId.endsWith("unknown") }.costRank)
    }

    @Test
    fun picksForGroupResolvesSavedMembersOnly() {
        val a = StoredProvider(name = "a", baseUrl = "https://a.invalid", apiKey = "k", models = listOf("m1", "m2"))
        val b = StoredProvider(name = "b", baseUrl = "https://b.invalid", apiKey = "k", models = listOf("n1"))
        val group = ModelGroup(
            id = "g1", name = "G",
            members = listOf(
                GroupMember(configId = "a/m1", priority = 2, enabled = false),
                GroupMember(configId = "b/n1", priority = 0),
                GroupMember(configId = "gone/model", priority = 1),
                GroupMember(configId = "a/missing", priority = 3),
                GroupMember(configId = "noslash", priority = 4),
            ),
        )
        val picks = FallbackChainBuilder.picksForGroup(group, listOf(a, b))
        assertEquals(listOf("b/n1", "a/m1"), picks.map { "${it.first.name}/${it.second}" })
    }

    @Test
    fun picksForGroupMatchesRuntimeResolverFormsAndDedups() {
        // RoleChoices.resolveMember also accepts a bare saved model name
        // and a saved provider name (its first saved model). A group
        // saved in those forms must bench the same members the runtime
        // pool would use; equal picks collapse so no model is probed
        // (and billed) twice. "noslash" matches nothing and stays out.
        val a = StoredProvider(name = "a", baseUrl = "https://a.invalid", apiKey = "k", models = listOf("m1", "m2"))
        val b = StoredProvider(name = "b", baseUrl = "https://b.invalid", apiKey = "k", models = listOf("n1"))
        val group = ModelGroup(
            id = "g1", name = "G",
            members = listOf(
                GroupMember(configId = "m2", priority = 2),
                GroupMember(configId = "b", priority = 0),
                GroupMember(configId = "b/n1", priority = 1),
                GroupMember(configId = "noslash", priority = 3),
            ),
        )
        val picks = FallbackChainBuilder.picksForGroup(group, listOf(a, b))
        assertEquals(listOf("b/n1", "a/m2"), picks.map { "${it.first.name}/${it.second}" })
    }

    @Test
    fun reorderGroupAppliesProbeToBareModelMembers() {
        // A bare-model member measured as its resolved pick must take
        // the result (enabled + suggested order), not stay unmeasured.
        val a = StoredProvider(name = "a", baseUrl = "https://a.invalid", apiKey = "k", models = listOf("m1"))
        val b = StoredProvider(name = "b", baseUrl = "https://b.invalid", apiKey = "k", models = listOf("n1"))
        val group = ModelGroup(
            id = "g1", name = "G",
            members = listOf(
                GroupMember(configId = "m1", priority = 0),
                GroupMember(configId = "b/n1", priority = 1),
            ),
        )
        val reordered = FallbackChainBuilder.reorderGroup(
            group,
            listOf(
                FallbackChainBuilder.Measured(provider("a"), "m1", ttftMs = 900),
                FallbackChainBuilder.Measured(provider("b"), "n1", ttftMs = 100),
            ),
            FallbackChainBuilder.ChainMode.FastestFirst,
            listOf(a, b),
        )
        assertEquals(listOf("b/n1", "m1"), reordered.members.map { it.configId })
        assertEquals(listOf(true, true), reordered.members.map { it.enabled })
    }

    @Test
    fun reorderGroupPutsAnsweredFirstAndDisablesFailures() {
        val group = ModelGroup(
            id = "g1", name = "G",
            strategy = GroupStrategy.Weighted,
            sticky = false,
            members = listOf(
                GroupMember(configId = "a/slow", priority = 0, weight = 5),
                GroupMember(configId = "b/bad", priority = 1, enabled = true),
                GroupMember(configId = "c/unmeasured", priority = 2, enabled = true),
                GroupMember(configId = "d/off-unmeasured", priority = 3, enabled = false),
                GroupMember(configId = "e/fast", priority = 4, weight = 9),
            ),
        )
        val reordered = FallbackChainBuilder.reorderGroup(
            group,
            listOf(
                FallbackChainBuilder.Measured(provider("a"), "slow", ttftMs = 900),
                FallbackChainBuilder.Measured(provider("b"), "bad", error = "rejected"),
                FallbackChainBuilder.Measured(provider("e"), "fast", ttftMs = 100),
            ),
        )
        assertEquals("g1", reordered.id)
        assertEquals(GroupStrategy.Weighted, reordered.strategy)
        assertFalse(reordered.sticky)
        assertEquals(
            listOf("e/fast", "a/slow", "b/bad", "c/unmeasured", "d/off-unmeasured"),
            reordered.members.map { it.configId },
        )
        assertEquals(listOf(0, 1, 2, 3, 4), reordered.members.map { it.priority })
        assertEquals(listOf(true, true, false, true, false), reordered.members.map { it.enabled })
        assertEquals(9, reordered.members[0].weight)
        assertEquals(5, reordered.members[1].weight)
    }

    @Test
    fun reorderGroupCarriesCostRanksForPricedMembers() {
        val group = ModelGroup(
            id = "g1", name = "G",
            members = listOf(
                GroupMember(configId = "a/exp", priority = 0),
                GroupMember(configId = "b/cheap", priority = 1),
                GroupMember(configId = "c/unknown", priority = 2),
            ),
        )
        val reordered = FallbackChainBuilder.reorderGroup(
            group,
            listOf(
                FallbackChainBuilder.Measured(provider("a"), "exp", ttftMs = 100, costEstimate = 0.02, costCurrency = "USD"),
                FallbackChainBuilder.Measured(provider("b"), "cheap", ttftMs = 300, costEstimate = 0.001, costCurrency = "USD"),
                FallbackChainBuilder.Measured(provider("c"), "unknown", ttftMs = 50),
            ),
        )
        assertEquals(0, reordered.members.first { it.configId == "b/cheap" }.costRank)
        assertEquals(1, reordered.members.first { it.configId == "a/exp" }.costRank)
        assertNull(reordered.members.first { it.configId == "c/unknown" }.costRank)
    }

    @Test
    fun measureTimesOutInsteadOfHanging() = runBlocking {
        val slow = object : ChatModel {
            override val capabilities: Capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
            override val name: String = "m1"
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                delay(10_000)
                return ModelReply(parts = listOf(com.example.shiina.core.model.Part.Text("ok")), stopReason = StopReason.EndTurn, usage = null)
            }
        }
        val m = LatencyBenchmark.measure(provider("a"), "m1", build = { _, _ -> slow }, timeoutMs = 50)
        assertFalse(m.ok)
        assertTrue(m.timedOut)
        assertTrue(m.error!!.contains("No answer"))
    }

    @Test
    fun measurePricesProbeUsageThroughTariff() = runBlocking {
        val tariff = object : Tariff {
            override val id = "fake"
            override val currency = "USD"
            override fun matches(baseUrl: String) = true
            override fun bucket(time: Instant) = 0
            override fun source(http: okhttp3.OkHttpClient) = com.example.shiina.core.model.usage.PriceSource { null }
        }
        val rates = Rates(BigDecimal.ONE, BigDecimal.ONE, BigDecimal("2"))
        val table = PriceTable { model, _ -> if (model == "m1") rates to rates else null }
        val withUsage = object : ChatModel {
            override val capabilities: Capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
            override val name: String = "m1"
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                ModelReply(
                    parts = listOf(com.example.shiina.core.model.Part.Text("ok")),
                    stopReason = StopReason.EndTurn,
                    usage = Usage(inputTokens = 10, outputTokens = 5),
                )
        }
        val m = LatencyBenchmark.measure(
            provider("a"), "m1",
            build = { _, _ -> withUsage },
            tariff = tariff,
            priceTable = table,
            nowInstant = { Instant.EPOCH },
        )
        assertTrue(m.ok)
        assertEquals(10L, m.usageInputTokens)
        assertEquals(5L, m.usageOutputTokens)
        assertEquals(0.00002, m.costEstimate!!, 0.0000001)
        assertEquals("USD", m.costCurrency)
    }

    @Test
    fun measureWithoutTariffLeavesCostUnknown() = runBlocking {
        val m = LatencyBenchmark.measure(provider("a"), "m1", build = { _, _ -> Fake() })
        assertTrue(m.ok)
        assertNull(m.costEstimate)
        assertNull(m.costCurrency)
    }
}
