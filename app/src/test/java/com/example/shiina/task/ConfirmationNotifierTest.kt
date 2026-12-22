package com.example.shiina.task

import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Stale-tap guard seams: identity is per WaitingConfirmation instance. */
class ConfirmationNotifierTest {

    private fun waiting() = TaskState.WaitingConfirmation(
        ConfirmationRequest(action = IrrevAction.send, target = "x", content = "hi", amount = null, app = "com.example")
    )

    @Test
    fun requestKeyIsStablePerInstanceAndUniqueAcrossInstances() {
        val a = waiting()
        val b = waiting()
        assertEquals(ConfirmationNotifier.requestKey(a), ConfirmationNotifier.requestKey(a))
        assertNotEquals(ConfirmationNotifier.requestKey(a), ConfirmationNotifier.requestKey(b))
    }

    @Test
    fun intentDataUniquelyEncodesKeyApproveAndTaskWide() {
        val k = 42
        assertEquals("shiina-confirm://request/42/approve", ConfirmationNotifier.intentData(k, approve = true))
        assertEquals("shiina-confirm://request/42/approve-task", ConfirmationNotifier.intentData(k, approve = true, forTask = true))
        assertEquals("shiina-confirm://request/42/decline", ConfirmationNotifier.intentData(k, approve = false))
        assertNotEquals(
            ConfirmationNotifier.intentData(k, approve = true),
            ConfirmationNotifier.intentData(k + 1, approve = true),
        )
    }
}
