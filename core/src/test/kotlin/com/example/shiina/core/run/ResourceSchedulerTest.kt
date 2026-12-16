package com.example.shiina.core.run

import com.example.shiina.core.screen.uistate.AppWait
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P26 core: app reservation lifecycle and deadlock/timeout waiting. */
class ResourceSchedulerTest {
    @Test fun reserveHolderAndRelease() {
        val s = ResourceScheduler()
        assertTrue(s.reserveApp("com.a", "task1", { true }) { true })
        assertEquals("task1", s.appHolder("com.a"))
        // another owner cannot take a held, still-used app
        assertFalse(s.reserveApp("com.a", "task2", { true }) { true })
        assertFalse(s.appFree("com.a", "task2", { true }) { true })
        // same owner re-reserving is fine; a dead holder frees it
        assertTrue(s.reserveApp("com.a", "task1", { true }) { true })
        assertTrue(s.reserveApp("com.a", "task2", { false }) { true })
        s.releaseOwner("task2")
        assertNull(s.appHolder("com.a"))
        // holder gone / app closed: stillUsed=false lets anyone take it
        assertTrue(s.reserveApp("com.a", "task1", { true }) { true })
        assertTrue(s.reserveApp("com.a", "task2", { true }) { false })
    }

    @Test fun awaitFreeImmediatelyAndTimeout() = runTest {
        val s = ResourceScheduler()
        assertEquals(AppWait.Free, s.awaitApp("com.free", "me", 1_000, holderActive = { true }, free = { true }))
        // nothing frees it and the budget is already spent: times out, never claims ownership
        assertEquals(AppWait.TimedOut, s.awaitApp("com.busy", "me", 0, holderActive = { true }, free = { false }))
        assertNull(s.appHolder("com.busy"))
    }

    @Test fun awaitWakesOnRelease() = runTest {
        val s = ResourceScheduler()
        assertTrue(s.reserveApp("com.a", "owner", { true }) { true })
        val waiting = async { s.awaitApp("com.a", "me", 60_000, holderActive = { true }, free = { s.appHolder("com.a") == null }) }
        testScheduler.runCurrent()
        s.releaseOwner("owner")
        assertEquals(AppWait.Free, waiting.await())
    }

    @Test fun mutualWaitWouldDeadlock() = runTest {
        val s = ResourceScheduler()
        assertTrue(s.reserveApp("com.a", "taskA", { true }) { true })
        assertTrue(s.reserveApp("com.b", "taskB", { true }) { true })
        // taskA waits for taskB's app (registered), then taskB waiting for taskA's app would close the cycle
        val aWaiting = async { s.awaitApp("com.b", "taskA", 60_000, holderActive = { true }, free = { s.appHolder("com.b") == null }) }
        testScheduler.runCurrent()
        assertEquals(AppWait.WouldDeadlock, s.awaitApp("com.a", "taskB", 60_000, holderActive = { true }, free = { false }))
        s.releaseOwner("taskB")
        assertEquals(AppWait.Free, aWaiting.await())
    }
}
