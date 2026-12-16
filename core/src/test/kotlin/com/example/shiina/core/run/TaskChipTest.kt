package com.example.shiina.core.run

import com.example.shiina.core.agent.GateReason
import com.example.shiina.core.agent.RunProgress
import com.example.shiina.core.agent.TaskStage
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P31 core: collapsed task chip text by state/origin/stage; P32 gate-reason factories. */
class TaskChipTest {
    private fun running(step: Int = 2, tool: String? = "tap", narration: String? = null, reason: String? = null) =
        TaskState.Running(step = step, note = "n", tool = tool, reason = reason, narration = narration)

    @Test fun runningUsesStageThenStep() {
        assertEquals("Preparing", TaskChip.chip(RunOrigin.Ui, running(step = 0)))
        assertEquals("Preparing", TaskChip.chip(RunOrigin.Ui, running(step = 1)))
        assertEquals("Running", TaskChip.chip(RunOrigin.Ui, running(step = 2)))
        val stage = TaskStage(number = 1, total = 3, label = "Foo", detail = "somewhere")
        assertEquals("1/3 Foo", TaskChip.chip(RunOrigin.Ui, running(step = 5), stage))
    }

    @Test fun waitingStatesUseNeedsYouCopy() {
        val request = ConfirmationRequest(IrrevAction.pay, "shop", "1 item", "9.9", "com.shop")
        assertEquals("Waiting for your OK", TaskChip.chip(RunOrigin.Ui, TaskState.WaitingConfirmation(request)))
        assertEquals("Waiting for your answer", TaskChip.chip(RunOrigin.Ui, TaskState.WaitingInput("which?")))
        assertEquals("Take over", TaskChip.chip(RunOrigin.Ui, TaskState.WaitingTakeover("captcha", "solve it")))
    }

    @Test fun heldBranches() {
        assertNull(TaskChip.chip(RunOrigin.Ui, TaskState.Held(GateReason.queued("2 ahead"))))
        val seat = TaskState.Held(GateReason.waitingSeat("other is using it", "c2"))
        assertEquals("Running", TaskChip.chip(RunOrigin.Ui, seat))
        val stage = TaskStage(number = 2, total = 5, label = "Foo", detail = "d")
        assertEquals("2/5 Foo", TaskChip.chip(RunOrigin.Ui, seat, stage))
        assertEquals("Waiting for unlock", TaskChip.chip(RunOrigin.Ui, TaskState.Held(GateReason.locked())))
        assertEquals("Needs you", TaskChip.chip(RunOrigin.Ui, TaskState.Held(GateReason.userStep("pick one"))))
        assertEquals("Paused", TaskChip.chip(RunOrigin.Ui, TaskState.Held(GateReason.paused("shell down"))))
    }

    @Test fun terminalIdleAndNonUiAreNull() {
        assertNull(TaskChip.chip(RunOrigin.Ui, TaskState.Idle))
        assertNull(TaskChip.chip(RunOrigin.Ui, TaskState.Succeeded("done")))
        assertNull(TaskChip.chip(RunOrigin.Ui, TaskState.Cancelled))
        assertNull(TaskChip.chip(RunOrigin.Channel, running()))
        assertNull(TaskChip.chip(RunOrigin.Mcp, running()))
    }

    @Test fun detailPrefersStageThenProgressThenToolCopy() {
        val stage = TaskStage(number = 2, total = 5, label = "Foo", detail = "opening settings")
        assertEquals("2/5 · opening settings", TaskChip.detail(running(), stage))

        val replaying = running(step = 3).copy(progress = RunProgress.Replay(step = 1, total = 4))
        assertEquals("described", TaskChip.detail(replaying, describe = { "described" }))
        assertEquals("described", TaskChip.detail(running(step = 0), describe = { "described" }))
        assertEquals("Thinking", TaskChip.detail(running(tool = null)))

        assertEquals("Step 2: narrated", TaskChip.detail(running(narration = "narrated", reason = "why")))
        assertEquals("Step 2: why", TaskChip.detail(running(reason = "why")))
        assertEquals("Step 2: Tap", TaskChip.detail(running(tool = "tap"), toolLabel = { "Tap" }))
        assertEquals("Step 2: Running", TaskChip.detail(running(tool = "tap")))
        // Blank narration does not count; fall back to reason
        assertEquals("Step 2: why", TaskChip.detail(running(narration = "  ", reason = "why")))
    }

    @Test fun gateReasonFactories() {
        assertEquals("waiting_unlock", GateReason.WAITING_UNLOCK)
        assertTrue(GateReason.locked().waitingUnlock)
        assertEquals("paused", GateReason.paused("x").code)
        assertTrue(GateReason.paused("x").resumable)
        assertEquals("waiting_user", GateReason.userStep("x").code)
        assertTrue(GateReason.userStep("x").needsYou)
    }

    @Test fun customTextsOverrideDefaults() {
        val texts = TaskChipTexts(running = "Working")
        assertEquals("Working", TaskChip.chip(RunOrigin.Ui, running(step = 3), texts = texts))
    }
}
