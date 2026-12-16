package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.testing.assertAnswered
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** Tool calls carried by replies truncated by the output limit are not executed. */
class TruncatedToolCallTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private val listApps = Part.ToolCall("apps", "phone_list_apps", "{}")
    private fun loop(model: FakeModel) = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", maxSteps = 10, sink = sink)
    private fun executed() = events.filterIsInstance<RunEvent.ToolResult>().map { it.tool }

    @Test fun truncatedCallIsNotRunAndModelRetries() = runTest {
        val model = FakeModel(
            ModelReply(listOf(listApps), StopReason.MaxTokens, null),
            ModelReply(listOf(listApps), StopReason.ToolUse, null),
            answerReply("done"),
        )
        assertAnswered("done", loop(model).run("see which apps are installed"))
        val returned = model.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single()
        assertEquals("apps", returned.callId)
        assertTrue(returned.isError)
        assertTrue(ReplyCalls.TRUNCATED_CALL in returned.content)
        // Only the second, complete call actually executed
        assertEquals(listOf("phone_list_apps"), executed())
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == ReplyCalls.TRUNCATED_CALL })
    }

    @Test fun repeatedTruncationEndsTheRun() = runTest {
        val cut = ModelReply(listOf(listApps), StopReason.MaxTokens, null)
        val model = FakeModel(cut, cut, cut, answerReply("should not reach here"))
        val end = loop(model).run("see which apps are installed")
        assertEquals(3, model.requests.size)
        assertTrue(executed().isEmpty())
        assertFalse(end.toString().contains("should not reach here"))
    }
}
