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

/** P32 core: 锁按任务状态拿放——在干活时持有,等你要处理时宽限后放开,结束立即释放。 */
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
        // 还没开始(Idle)且没持有时不乱放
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
        // 宽限期内任务继续跑:重新持有,取消挂起的释放
        keep.onState(running())
        assertTrue(lock.held)
        keep.onState(TaskState.WaitingInput("again?"))
        keep.onState(running())
        advanceTimeBy(KeepAwake.GRACE_MS * 2)
        runCurrent()
        assertTrue(lock.held)
        keep.close()
        assertFalse(lock.held)
        // close 之后迟到的状态发布不能重新拿锁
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
