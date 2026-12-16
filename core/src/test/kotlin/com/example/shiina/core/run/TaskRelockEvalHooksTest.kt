package com.example.shiina.core.run

import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P32 core subset: TaskRelock obligation, unlock authorisation, EvalHooks auto-answer/decision. */
class TaskRelockEvalHooksTest {
    @Test fun relockDecisions() {
        val r = TaskRelock()
        assertEquals(TaskRelock.Decision.NONE, r.decide(false, locked = false, interactions = 0, canLock = true))
        r.unlocked(10)
        assertTrue(r.hasPending())
        assertEquals(TaskRelock.Decision.WAIT, r.decide(runsRemain = true, locked = false, interactions = 10, canLock = true))
        assertEquals(TaskRelock.Decision.WAIT_IDLE, r.decide(false, locked = false, interactions = 11, canLock = true))
        assertEquals(TaskRelock.Decision.WARN, r.decide(false, locked = false, interactions = 10, canLock = false))
        assertEquals(TaskRelock.Decision.LOCK, r.decide(false, locked = false, interactions = 10, canLock = true))
        // locked clears the obligation
        assertEquals(TaskRelock.Decision.NONE, r.decide(false, locked = true, interactions = 99, canLock = true))
        assertFalse(r.hasPending())
        // second unlock does not move the baseline
        r.unlocked(5); r.unlocked(50)
        assertEquals(TaskRelock.Decision.LOCK, r.decide(false, locked = false, interactions = 5, canLock = true))
        r.confirmed(); assertFalse(r.hasPending())
    }

    @Test fun acceptIdleOnlyWhenUnchanged() {
        val r = TaskRelock(); r.unlocked(7)
        assertFalse(r.acceptIdle(7, 8))
        assertTrue(r.acceptIdle(7, 7))
    }

    @Test fun unlockAuthorizationByOrigin() {
        val peer = ChannelPeer("telegram", "owner", "t1")
        assertTrue(taskUnlockAuthorization(RunOrigin.Trigger, null, channelUnlock = { null })!!.invoke())
        assertNull(taskUnlockAuthorization(RunOrigin.Child, null, channelUnlock = { null }))
        assertNull(taskUnlockAuthorization(RunOrigin.Ui, null, localUnlockEnabled = { false }, channelUnlock = { null }))
        assertTrue(taskUnlockAuthorization(RunOrigin.Ui, null, localUnlockEnabled = { true }, channelUnlock = { null })!!.invoke())
        assertNull(taskUnlockAuthorization(RunOrigin.Mcp, null, remoteUnlockEnabled = { false }, channelUnlock = { null }))
        // channel: only when that channel supports unlock for this peer
        assertNull(taskUnlockAuthorization(RunOrigin.Channel, peer, channelUnlock = { null }))
        assertNull(taskUnlockAuthorization(RunOrigin.Channel, peer, channelUnlock = { { false } }))
        assertTrue(taskUnlockAuthorization(RunOrigin.Channel, peer, channelUnlock = { { true } })!!.invoke())
    }

    @Test fun evalHooksAnswerAndDecision() {
        val h = EvalHooks()
        h.autoAnswer = { prompt, _ -> if (prompt == "q?") " a " else "" }
        assertEquals("a", h.answerFor(TaskState.WaitingInput("q?")))
        assertNull(h.answerFor(TaskState.WaitingInput("other")))
        assertNull(h.answerFor(TaskState.Idle))
        val req = ConfirmationRequest(IrrevAction.send, "Bob", "hi", null, "com.example.chat")
        h.autoDecideConfirmation = { false }
        assertEquals(false, h.decisionFor(TaskState.WaitingConfirmation(req)))
        assertNull(h.decisionFor(TaskState.Idle))
        h.reset()
        assertNull(h.answerFor(TaskState.WaitingInput("q?")))
        assertEquals("cancel", h.onTakeover)
        assertTrue(EvalHooksHolder.current is EvalHooks)
    }
}
