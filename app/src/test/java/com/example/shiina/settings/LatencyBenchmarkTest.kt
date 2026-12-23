package com.example.shiina.settings

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
