package com.example.shiina.keepalive

import com.example.shiina.core.run.TaskRelock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for [TaskRelockHost]'s decision seams (P32): interaction count
 * and lock state are injected fakes, so no android.jar stub method runs.
 * The Android factory (ScreenAccessibility/KeyguardManager reads) is
 * harness-only; core TaskRelock rules themselves are covered in :core.
 */
class TaskRelockHostTest {

    private class Fixture {
        var interactions = 10L
        var locked = false
        val host = TaskRelockHost(interactions = { interactions }, locked = { locked })
    }

    @Test
    fun noObligationEvaluatesNone() {
        val f = Fixture()
        assertFalse(f.host.hasObligation())
        assertEquals(TaskRelock.Decision.NONE, f.host.evaluate(runsRemain = false))
    }

    @Test
    fun unlockStartsObligationAndRunsRemainWaits() {
        val f = Fixture()
        f.host.onUnlocked()
        assertTrue(f.host.hasObligation())
        assertEquals(TaskRelock.Decision.WAIT, f.host.evaluate(runsRemain = true))
    }

    @Test
    fun userInteractionAfterUnlockWaitsIdle() {
        val f = Fixture()
        f.host.onUnlocked()
        f.interactions = 11L
        // Core checks !canLock (WARN) before the idle check, so WAIT_IDLE needs a
        // registered locker; the locker itself is not invoked for WAIT_IDLE.
        f.host.lockNow = { true }
        assertEquals(TaskRelock.Decision.WAIT_IDLE, f.host.evaluate(runsRemain = false))
    }

    @Test
    fun dueRelockWithoutLockerWarnsAndKeepsObligation() {
        val f = Fixture()
        f.host.onUnlocked()
        // No lockNow seam registered: canLock=false reaches core.
        assertEquals(TaskRelock.Decision.WARN, f.host.evaluate(runsRemain = false))
        assertTrue(f.host.hasObligation())
    }

    @Test
    fun registeredLockerLocksAndClearsObligation() {
        val f = Fixture()
        f.host.onUnlocked()
        f.host.lockNow = { f.locked = true; true }
        assertEquals(TaskRelock.Decision.LOCK, f.host.evaluate(runsRemain = false))
        assertFalse(f.host.hasObligation())
    }

    @Test
    fun failingLockerWarnsAndKeepsObligation() {
        val f = Fixture()
        f.host.onUnlocked()
        f.host.lockNow = { false }
        assertEquals(TaskRelock.Decision.WARN, f.host.evaluate(runsRemain = false))
        assertTrue(f.host.hasObligation())
    }

    @Test
    fun lockerClaimingSuccessWithoutReadingLockedWarns() {
        val f = Fixture()
        f.host.onUnlocked()
        f.host.lockNow = { true } // but keyguard still reads unlocked
        assertEquals(TaskRelock.Decision.WARN, f.host.evaluate(runsRemain = false))
        assertTrue(f.host.hasObligation())
    }

    @Test
    fun alreadyLockedClearsObligationWithoutLocking() {
        val f = Fixture()
        f.host.onUnlocked()
        f.locked = true
        var lockerCalled = false
        f.host.lockNow = { lockerCalled = true; true }
        assertEquals(TaskRelock.Decision.NONE, f.host.evaluate(runsRemain = false))
        assertFalse(lockerCalled)
        assertFalse(f.host.hasObligation())
    }

    @Test
    fun idleElapsedAdoptsBaselineOnlyWhenUnchanged() {
        val f = Fixture()
        f.host.onUnlocked()
        assertTrue(f.host.idleElapsed(startInteractions = 10L))
        assertEquals(TaskRelock.Decision.WARN, f.host.evaluate(runsRemain = false))

        val g = Fixture()
        g.host.onUnlocked()
        g.interactions = 12L
        // As above: WAIT_IDLE is only reached when canLock (a locker is registered).
        g.host.lockNow = { true }
        assertFalse(g.host.idleElapsed(startInteractions = 10L))
        assertEquals(TaskRelock.Decision.WAIT_IDLE, g.host.evaluate(runsRemain = false))
    }
}
