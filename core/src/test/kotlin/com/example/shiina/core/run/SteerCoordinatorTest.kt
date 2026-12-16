package com.example.shiina.core.run

import com.example.shiina.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P27: steer notes track received/joined/next/cancelled from the real inbox; remote steer is current-task only. */
class SteerCoordinatorTest {
    @Test fun steerReceivedThenJoinedWithInterruptedText() {
        val inbox = RunInbox()
        val c = SteerCoordinator(inbox)
        c.steer("add milk", "m1")
        assertEquals(SteerState.Received, c.notes.value.single().state)
        c.onInterrupted("partial reply")
        c.onSteerReceived("m1")
        val n = c.notes.value.single()
        assertEquals(SteerState.Joined, n.state)
        assertEquals("partial reply", n.interrupted)
        assertEquals(listOf("add milk"), c.joinedSteers())
        assertEquals(listOf("partial reply"), c.joinedInterrupted())
        assertEquals(listOf(""), c.joinedFinished())
    }

    @Test fun withdrawOnlyWhileQueued() {
        val inbox = RunInbox()
        val c = SteerCoordinator(inbox)
        c.steer("hi", "m1")
        assertTrue(c.withdrawSteer("m1"))
        assertEquals(SteerState.Withdrawn, c.notes.value.single().state)
        assertEquals(false, c.withdrawSteer("m1"))
    }

    @Test fun handoffGoesToNextUnlessCancelled() {
        val deferred = mutableListOf<Pair<String, String>>()
        val inbox = RunInbox()
        val c = SteerCoordinator(inbox, deferNext = { t, id -> deferred += t to id })
        c.steer("later please", "m9")
        c.handoffUnconsumed(cancelled = false)
        assertEquals(SteerState.Next, c.notes.value.single().state)
        assertEquals(listOf("later please" to "m9"), deferred)

        val inbox2 = RunInbox()
        val c2 = SteerCoordinator(inbox2, deferNext = { t, id -> deferred += t to id })
        c2.steer("drop me", "m10")
        c2.handoffUnconsumed(cancelled = true)
        assertEquals(SteerState.Cancelled, c2.notes.value.single().state)
        assertEquals(1, deferred.size)
    }

    @Test fun remoteSteerNeedsRunningMcpLoop() {
        val inbox = RunInbox()
        var external: String? = null
        var state: TaskState? = TaskState.Running(1, "working")
        val c = SteerCoordinator(inbox, mcpExternalId = { external }, loopState = { state })
        assertNull(c.steerRemote("from pc")) // no external id yet
        external = "ext-1"
        val id = c.steerRemote("from pc")
        assertTrue(id != null)
        assertEquals(true, c.notes.value.single().remote)
        // remote notes cannot be withdrawn from the phone path
        assertEquals(false, c.withdrawSteer(id!!))
        state = TaskState.Idle
        assertNull(c.steerRemote("too late"))
        assertEquals("joined", remoteSteerStatus(c.notes.value.single().copy(state = SteerState.Joined)))
        assertEquals("received", remoteSteerStatus(c.notes.value.single(), finished = false))
        assertEquals("not_applied", remoteSteerStatus(c.notes.value.single(), finished = true))
    }
}
