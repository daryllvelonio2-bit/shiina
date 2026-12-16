package com.example.shiina.core.run

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.GateReason
import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P32 core: the lock is taken and released by task state - held while working, released after a grace period while waiting for you to handle something, released immediately at the end. */
class KeepAwakeTest {
    private class FakeLock : WakeLockPort {
        var acquires = 0
        var releases = 0
        var held = false
        override fun acquire() { acquires++; held = true }
        override fun release() { releases++; held = false }
    }

    private fun running() = TaskState.Running(1, "working")

    @Test fun runningHoldsOnceAndTerminalReleasesImmediately() = runTest {
        val lock = FakeLock()
        val keep = KeepAwake(lock, this)
        keep.onState(running())
        keep.onState(running())
        assertEquals(1, lock.acquires)
        assertTrue(lock.held)
        keep.onState(TaskState.Succeeded("done"))
        assertFalse(lock.held)
        assertEquals(1, lock.releases)
        // Not started yet (Idle) and not held: do not release anything
        keep.onState(TaskState.Idle)
        assertEquals(1, lock.releases)
    }

    @Test fun waitingForYouReleasesOnlyAfterGrace() = runTest {
        val lock = FakeLock()
        val keep = KeepAwake(lock, this)
        keep.onState(running())
        keep.onState(TaskState.WaitingInput("which one?"))
        advanceTimeBy(KeepAwake.GRACE_MS - 1)
        runCurrent()
        assertTrue(lock.held)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(lock.held)
        // The task keeps running within the grace period: retake, cancelling the pending release
        keep.onState(running())
        assertTrue(lock.held)
        keep.onState(TaskState.WaitingInput("again?"))
        keep.onState(running())
        advanceTimeBy(KeepAwake.GRACE_MS * 2)
        runCurrent()
        assertTrue(lock.held)
        keep.close()
        assertFalse(lock.held)
        // A late state publish after close must not retake the lock
        keep.onState(running())
        assertFalse(lock.held)
    }

    @Test fun queuedHoldsButSeatWaitReleasesAfterGrace() = runTest {
        val lock = FakeLock()
        val keep = KeepAwake(lock, this)
        keep.onState(TaskState.Held(GateReason.queued("waiting to start")))
        assertTrue(lock.held)
        keep.onState(TaskState.Held(GateReason.waitingSeat("Chat 1 is using the phone", "c1")))
        advanceTimeBy(KeepAwake.GRACE_MS)
        runCurrent()
        assertFalse(lock.held)
    }

    @Test fun keepThroughEndHoldsPastTerminalUntilClose() = runTest {
        val lock = FakeLock()
        val keep = KeepAwake(lock, this, keepThroughEnd = true)
        keep.onState(running())
        keep.onState(TaskState.Failed("boom", FailKind.Model))
        assertTrue(lock.held)
        keep.close()
        assertFalse(lock.held)
    }

    @Test fun sharedLockReleasesOnlyWithLastLease() {
        val lock = FakeLock()
        val shared = SharedWakeLock(lock)
        val a = shared.lease()
        val b = shared.lease()
        a.acquire(); a.acquire()
        b.acquire()
        assertEquals(1, lock.acquires)
        a.release(); a.release()
        assertTrue(lock.held)
        b.release()
        assertFalse(lock.held)
        assertEquals(1, lock.releases)
    }
}
