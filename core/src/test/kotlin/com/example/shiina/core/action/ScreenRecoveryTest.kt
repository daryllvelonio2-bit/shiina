package com.example.shiina.core.action

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.safety.gate.ScreenRecoveryRequired
import com.example.shiina.core.safety.gate.TargetAppRestoreFailed
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.model.Part
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An action prepared but not yet executed after a lock-screen cycle is no longer executed: the model receives an explanatory result and re-reads the screen before deciding the next step. */
class ScreenRecoveryTest {
    @Test fun lockedMidRunDoesNotExecutePendingTap() = runTest {
        val content = tapBlockedBy(ScreenRecoveryRequired())
        assertEquals(JsonPrimitive("screen_changed_during_lock"), content["error"])
    }

    @Test fun targetRestoreFailureLeavesPendingTapUnexecuted() = runTest {
        val content = tapBlockedBy(TargetAppRestoreFailed("com.chat", "Could not reopen com.chat."))
        assertEquals(JsonPrimitive("target_app_restore_failed"), content["error"])
        assertEquals(JsonPrimitive("com.chat"), content["package"])
        assertEquals(JsonPrimitive(true), content["recoverable"])
        assertEquals(JsonPrimitive(false), content["counts_as_failure"])
    }

    private suspend fun tapBlockedBy(failure: Exception): JsonObject {
        var taps = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun tapXY(x: Int, y: Int): ActionResult {
                taps++
                return ActionResult.Ok(changed = true)
            }
        }
        val tools = toolDispatcher(screen)
        val executor = ActionExecutor(tools, OperationGuards(), null,
            gate = { throw failure }, recorder = ActionRecorder(RunSink.NONE), autonomous = true)
        val result = executor.run(Part.ToolCall("tap", "phone_tap", """{"x":10,"y":20}"""), Origin.Model(1))
        assertTrue(result is ActionOutcome.Ran)
        val content = (result as ActionOutcome.Ran).content
        assertEquals(JsonPrimitive(false), content["executed"])
        assertEquals(0, taps)
        return content
    }
}
