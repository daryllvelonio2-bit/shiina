package com.example.shiina.keepalive

import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.KeepAwake as CoreKeepAwake
import com.example.shiina.core.run.WakeLockPort
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for [TaskWakeLocks]' shared-lease wiring over fake ports
 * (P32): core's reboot-by-state policy itself is covered in :core
 * (KeepAwakeTest); here we pin the app glue — two runs share one physical
 * lock, terminal states release the screen lock at once, the CPU lock
 * holds through the end until close, and the grace release fires.
 */
class TaskWakeLocksTest {

    private class FakePort : WakeLockPort {
        var acquires = 0
        var releases = 0
        override fun acquire() { acquires++ }
        override fun release() { releases++ }
    }

    @Test
    fun runningHoldsBothLocksAndTerminalReleasesScreenOnly() = runTest {
        val screen = FakePort()
        val cpu = FakePort()
        val run = TaskWakeLocks(screen, cpu, this).newRun()

        run.onState(TaskState.Running(1, "working"))
        assertEquals(1, screen.acquires)
        assertEquals(1, cpu.acquires)

        run.onState(TaskState.Succeeded("done"))
        assertEquals(1, screen.releases)
        assertEquals(0, cpu.releases) // CPU holds through end (keepThroughEnd)

        run.close()
        assertEquals(1, cpu.releases)
    }

    @Test
    fun twoRunsShareOnePhysicalLock() = runTest {
        val screen = FakePort()
        val cpu = FakePort()
        val locks = TaskWakeLocks(screen, cpu, this)
        val first = locks.newRun()
        val second = locks.newRun()

        first.onState(TaskState.Running(1, "a"))
        second.onState(TaskState.Running(1, "b"))
        assertEquals(1, screen.acquires)

        first.close()
        assertEquals(0, screen.releases) // second lease still holds
        second.close()
        assertEquals(1, screen.releases)
        assertEquals(1, cpu.releases)
    }

    @Test
    fun waitingForInputReleasesAfterGrace() = runTest {
        val screen = FakePort()
        val cpu = FakePort()
        val run = TaskWakeLocks(screen, cpu, this).newRun()

        run.onState(TaskState.Running(1, "working"))
        run.onState(TaskState.WaitingInput("Which one?"))
        advanceTimeBy(CoreKeepAwake.GRACE_MS - 1)
        runCurrent()
        assertEquals(0, screen.releases)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, screen.releases)
        assertEquals(1, cpu.releases)
    }
}
