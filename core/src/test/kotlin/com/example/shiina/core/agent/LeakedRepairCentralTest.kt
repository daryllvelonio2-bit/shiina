package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.LeakedToolMarkup
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P18: leaked tool-call markup is repaired for every adapter at the ModelCaller choke point,
 *  not only by OpenAI-compat adapters. */
class LeakedRepairCentralTest {
    private class Scripted(private val reply: ModelReply) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 32_000, reasoning = false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = reply
    }

    private val history = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))

    private fun caller(model: ChatModel) =
        ModelCaller(model, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, RetryPolicy.NONE, {}, { 0 }).also { it.reset("") }

    @Test fun toolCallBlockBecomesToolCall() = runTest {
        val model = Scripted(ModelReply(
            listOf(Part.Text("""checking <tool_call>{"name":"wait","arguments":{"seconds":1}}</tool_call>""")),
            StopReason.EndTurn, null))
        val reply = caller(model).ask(history, emptyList(), step = 1)
        val calls = reply.parts.filterIsInstance<Part.ToolCall>()
        assertEquals(1, calls.size)
        assertEquals("wait", calls[0].name)
        assertEquals(StopReason.ToolUse, reply.stopReason)
        assertTrue(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.contains("tool_call").not())
    }

    @Test fun normalReplyUnchanged() = runTest {
        val plain = ModelReply(listOf(Part.Text("plain answer")), StopReason.EndTurn, null)
        val reply = caller(Scripted(plain)).ask(history, emptyList(), step = 1)
        assertEquals(plain, reply)
    }

    @Test fun unrepairableBlockLeftForLeakedCheck() = runTest {
        // Not valid JSON inside the block: repair leaves it; AgentLoop's LeakedToolCall then nudges once.
        val model = Scripted(ModelReply(
            listOf(Part.Text("<tool_call>not json</tool_call>")), StopReason.EndTurn, null))
        val reply = caller(model).ask(history, emptyList(), step = 1)
        assertEquals(0, reply.parts.filterIsInstance<Part.ToolCall>().size)
        assertEquals(LeakedToolMarkup.scan("<tool_call>not json</tool_call>").text,
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
    }
}
