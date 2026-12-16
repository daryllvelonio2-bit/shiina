package com.example.shiina.core.action

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.model.Part
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.execute
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualControlExecutionTest {
    @Test fun longScriptCanBeTakenOverBetweenStepsAndOldScriptStops() = runTest {
        val firstStep = kotlinx.coroutines.CompletableDeferred<Unit>()
        val nextStep = kotlinx.coroutines.CompletableDeferred<Unit>()
        var continued = false
        val web = com.example.shiina.core.tool.ScriptWebPort { bridge ->
            bridge.call("snapshot", kotlinx.serialization.json.JsonObject(emptyMap()))
            firstStep.complete(Unit)
            nextStep.await()
            bridge.call("snapshot", kotlinx.serialization.json.JsonObject(emptyMap()))
            continued = true
            com.example.shiina.core.cap.web.ScriptRun.Done(null)
        }
        val control = ManualControl()
        val tools = toolDispatcher(FakeScreen(), web = web).also { it.manualControl = control }
        tools.execute(Part.ToolCall("nav", "web_navigate", """{"url":"https://example.com"}"""))
        val executor = ActionExecutor(tools, OperationGuards(), null, gate = {},
            recorder = ActionRecorder(com.example.shiina.core.run.record.RunSink.NONE), autonomous = true)
        val script = async {
            executor.run(Part.ToolCall("script", com.example.shiina.core.testing.WEB_SCRIPT_TOOL, """{"code":"wait"}"""), Origin.Model(1))
        }
        firstStep.await()
        assertTrue(control.begin(timeoutMs = 100))
        control.end()
        nextStep.complete(Unit)
        val result = script.await() as ActionOutcome.Ran
        assertEquals(kotlinx.serialization.json.JsonPrimitive(ManualControl.CHANGED), result.exec.content["error"])
        org.junit.Assert.assertFalse(continued)
        assertTrue(executor.run(Part.ToolCall("fresh", "web_observe", "{}"), Origin.Model(2)) is ActionOutcome.Ran)
    }

    @Test fun everyActionOriginNeedsAFreshScreenAfterManualControl() = runTest {
        for (origin in listOf(Origin.Model(1), Origin.Batch(1), Origin.Script(1), Origin.Replay)) {
            var taps = 0
            val screen = object : ScreenPort by FakeScreen() {
                override suspend fun tapXY(x: Int, y: Int): ActionResult {
                    taps++
                    return ActionResult.Ok(changed = true)
                }
            }
            val control = ManualControl()
            val tools = toolDispatcher(screen).also { it.manualControl = control }
            val recorder = ActionRecorder(object : com.example.shiina.core.run.record.RunSink {
                override fun event(e: com.example.shiina.core.run.record.RunEvent) = Unit
            })
            val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
            val tap = Part.ToolCall("tap", "phone_tap", """{"x":50,"y":50}""")
            assertTrue(control.begin())
            control.end()
            val refused = executor.run(tap, origin)
            assertTrue("$origin: $refused", refused is ActionOutcome.Refused)
            assertEquals(ManualControl.CHANGED, (refused as ActionOutcome.Refused).code)
            assertEquals(0, taps)
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            assertTrue(executor.run(tap, origin) is ActionOutcome.Ran)
            assertEquals(1, taps)
        }
    }

    // Single model steps, steps in a batch, replay and low-level MCP calls all have an overall time limit: a stuck action is handed back as action_timeout at the deadline instead of hanging the task forever
    @Test fun aHungActionTimesOutForEveryOrigin() = runTest {
        for (origin in listOf(Origin.Model(1), Origin.Batch(1), Origin.Replay, Origin.McpTool(1))) {
            val screen = object : ScreenPort by FakeScreen() {
                override suspend fun tapXY(x: Int, y: Int): ActionResult = kotlinx.coroutines.awaitCancellation()
            }
            val tools = toolDispatcher(screen)
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            val executor = ActionExecutor(tools, OperationGuards(), null, gate = {},
                recorder = ActionRecorder(com.example.shiina.core.run.record.RunSink.NONE), autonomous = true)
            val out = executor.run(Part.ToolCall("tap", "phone_tap", """{"x":50,"y":50}"""), origin)
            assertTrue("$origin: $out", out is ActionOutcome.Ran)
            assertEquals("$origin", kotlinx.serialization.json.JsonPrimitive("action_timeout"), (out as ActionOutcome.Ran).exec.content["error"])
        }
    }

    // Containers (actions inside do_each, phone_run and the like each have their own time limits) do not get an outer single-step overall limit; single-step actions do
    @Test fun containersAreNotCappedButLeafActionsAre() {
        val tools = toolDispatcher(FakeScreen())
        assertTrue(tools.boundedInside("do_each"))
        assertTrue(tools.boundedInside("phone_run"))
        assertTrue(!tools.boundedInside("phone_tap"))
        assertTrue(com.example.shiina.core.general.SpawnAgent.boundedInside)
    }
}
