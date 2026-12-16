package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #1236: task text dispatched from a computer or triggered by automation was not spoken by the user on the spot. The first request to the model at startup must carry a source note before the verbatim text;
 * text the user said directly in conversation or over chat channels carries none. The system prompt states that limits the user stored cannot be lifted by such text.
 */
class TaskSourceTest {
    private fun end() = ModelReply(listOf(Part.ToolCall("e", "end_done", """{"message":"ok"}""")), StopReason.ToolUse, null)

    private suspend fun firstRequestKinds(origin: RunOrigin): List<ContextKind?> {
        val model = FakeModel(end())
        AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", reviewFinalAnswer = false)
            .run(RunSpec(RunId("src-$origin"), "if there is no packet, decide yourself", "t", provenance = RunProvenance(origin, Attendance.Unattended)), RunInbox())
        return model.requests.first().map { ContextBuilder.kindOf(it) }
    }

    @Test fun programAndAutomationTasksSayWhereTheyCameFrom() = runTest {
        for (origin in listOf(RunOrigin.Mcp, RunOrigin.Trigger)) {
            val kinds = firstRequestKinds(origin)
            val at = kinds.indexOf(ContextKind.TaskSource)
            assertTrue("$origin: $kinds", at >= 0)
            // Immediately followed by the task's verbatim text
            assertEquals("$origin: $kinds", null, kinds[at + 1])
        }
        for (origin in listOf(RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Child)) {
            assertTrue("$origin", ContextKind.TaskSource !in firstRequestKinds(origin))
        }
    }

    @Test fun systemPromptRanksSavedLimitsAboveForwardedTaskText() {
        val principles = Prompts.read("system/principles.md")
        assertTrue(principles.contains("standing rule"))
        assertTrue(principles.contains("do nothing in the target app"))
    }
}
