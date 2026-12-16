package com.example.shiina.core.action

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.execute
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class DeniedPaymentScreen(private val label: String) : ScreenPort by FakeScreen() {
    var taps = 0
    private val shown = ScreenSnapshot("s1", "com.example.shop", listOf(
        UiElement("@e1", "Button", label, 500, 500, listOf(100, 400, 900, 600), null, true, false, false),
    ), 1080, 2400)
    override suspend fun snapshot() = shown
    override suspend fun peek() = shown
    override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { taps++ }
    override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok(changed = true).also { taps++ }
}

class UnavailableApprovalTest {
    private val provenance = RunProvenance(RunOrigin.Mcp, Attendance.Unattended)
    private fun reply(id: String, name: String, args: String = "{}") =
        ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)

    @Test fun remoteDenialPreservesTargetAndReportsTheUnexecutedCall() = runTest {
        val screen = DeniedPaymentScreen("Confirm payment")
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("observe", "phone_observe", "{}"))
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val executor = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {},
            recorder = ActionRecorder(sink), provenance = provenance)
        var reported: JsonObject? = null
        val result = executor.run(Part.ToolCall("tap", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""),
            Origin.Model(1), object : FollowUp { override fun refused(content: JsonObject) { reported = content } })
        assertTrue(result is ActionOutcome.Refused)
        val refusal = result as ActionOutcome.Refused
        assertEquals("approval_unavailable", refusal.code)
        assertEquals("Confirm payment", refusal.hit?.matched)
        assertEquals(refusal.content, reported)
        assertEquals("approval_unavailable", reported!!["error"]!!.jsonPrimitive.content)
        assertEquals("false", reported!!["executed"]!!.jsonPrimitive.content)
        assertEquals(0, screen.taps)
        assertEquals(1, events.filterIsInstance<RunEvent.Approval>().size)
        assertEquals(1, events.filterIsInstance<RunEvent.ToolResult>().size)
    }

    @Test fun remoteLoopCanExplainDenialWithoutCrashingOrExecutingIt() = runTest {
        // A combined accessibility label with an explicit total is still a paid action.
        // Preserve that decision here: this regression only repairs its delivery.
        for (label in listOf("Confirm payment", "Study notes\nTotal 2.99 yuan\nDelete\nEdit")) {
            val screen = DeniedPaymentScreen(label)
            val message = "The action was not run; the phone owner must handle it."
            val model = FakeModel(
                reply("observe", "phone_observe"),
                reply("tap", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""),
                reply("stop", "end_not_done", """{"message":"$message"}"""),
            )
            val loop = AgentLoop(model, toolDispatcher(screen), "BASE", confirmations = ConfirmationGate(),
                reviewFinalAnswer = false)
            val state = loop.run(RunSpec(RunId("remote-denial"), "Inspect the target", "test", provenance = provenance), RunInbox())
            assertEquals(TaskState.Failed(message, FailKind.GaveUp), state)
            assertEquals(0, screen.taps)
            val returned = model.requests[2].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single()
            val content = Json.parseToJsonElement(returned.content).jsonObject
            assertEquals("approval_unavailable", content["error"]!!.jsonPrimitive.content)
            assertEquals("false", content["executed"]!!.jsonPrimitive.content)
            assertTrue(returned.isError)
        }
    }
}
