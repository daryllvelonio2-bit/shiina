package com.example.shiina.keepalive

import com.example.shiina.a11y.AnyAppScreenPort
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.screen.uistate.ActionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * IMP-140: a stationary takeover touch at/above the long-press timeout
 * dispatches longPressXY (real hold), not an 80ms tap; a short stationary
 * touch stays a tap; swipes keep their duration. The port is a recording
 * subclass over a real [AnyAppScreenPort] (no accessibility service
 * connected, so every dispatch fails closed — but the invocation itself is
 * what is pinned here; hits increment the counters before returning).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class A11yScreenControlLongPressTest {

    private class RecordingPort : AnyAppScreenPort(RuntimeEnvironment.getApplication()) {
        var taps = 0
        var longPresses = 0
        var swipes = 0
        var lastHoldMs = -1L

        // screenSize() is open (IMP-026) so tests can pin a deterministic
        // 1000x2000 display; the no-service port fails closed before any
        // dispatch lands, but touchScreen still needs a positive size.
        override fun screenSize(): Pair<Int, Int> = 1000 to 2000

        override suspend fun tapXY(x: Int, y: Int): ActionResult { taps++; return super.tapXY(x, y) }
        override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult {
            longPresses++; lastHoldMs = holdMs; return super.longPressXY(x, y, holdMs)
        }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
            swipes++; return super.swipe(x1, y1, x2, y2, durationMs)
        }
    }

    private suspend fun control(port: RecordingPort): A11yScreenControl {
        val manual = ManualControl()
        val c = A11yScreenControl("test", manual, port)
        check(c.beginScreenControl()) { "manual control should begin" }
        return c
    }

    @Test fun heldStationaryTouchDispatchesLongPress() = runTest {
        val port = RecordingPort()
        val c = control(port)
        // No service connected: dispatch fails, but the long-press path runs.
        c.touchScreen(100, 200, 50, 100, 50, 100, durationMs = 700L, swipe = false)
        assertEquals(1, port.longPresses)
        assertEquals(700L, port.lastHoldMs)
        assertEquals(0, port.taps)
        assertEquals(0, port.swipes)
    }

    @Test fun shortStationaryTouchStaysTap() = runTest {
        val port = RecordingPort()
        val c = control(port)
        c.touchScreen(100, 200, 50, 100, 50, 100, durationMs = 80L, swipe = false)
        assertEquals(1, port.taps)
        assertEquals(0, port.longPresses)
    }

    @Test fun longSwipeIsNotLongPress() = runTest {
        val port = RecordingPort()
        val c = control(port)
        c.touchScreen(100, 200, 10, 100, 90, 100, durationMs = 700L, swipe = true)
        assertEquals(1, port.swipes)
        assertEquals(0, port.longPresses)
        assertEquals(0, port.taps)
    }

    @Test fun movedStationaryTouchIsNotLongPress() = runTest {
        val port = RecordingPort()
        val c = control(port)
        // Same duration, non-swipe, but the points differ: still a tap,
        // never a long-press at the wrong point.
        c.touchScreen(100, 200, 10, 100, 90, 100, durationMs = 700L, swipe = false)
        assertEquals(1, port.taps)
        assertEquals(0, port.longPresses)
    }

    @Test fun longPressScreenStillDispatchesLongPress() = runTest {
        val port = RecordingPort()
        val c = control(port)
        c.longPressScreen(100, 200, 50, 100, 700L)
        assertEquals(1, port.longPresses)
        assertEquals(700L, port.lastHoldMs)
    }

    @Test fun noSessionFailsClosedWithoutDispatch() = runTest {
        val port = RecordingPort()
        val c = A11yScreenControl("test", ManualControl(), port) // never begun
        assertFalse(c.touchScreen(100, 200, 50, 100, 50, 100, durationMs = 700L, swipe = false))
        assertEquals(0, port.longPresses)
        assertEquals(0, port.taps)
    }

    @Test fun staleSessionFailsClosedWithoutDispatch() = runTest {
        val port = RecordingPort()
        val c = control(port)
        c.continueAfterScreenControl()
        assertFalse(c.touchScreen(100, 200, 50, 100, 50, 100, durationMs = 700L, swipe = false))
        assertEquals(0, port.longPresses)
    }

    @Test fun handlerReturnsFalseWithoutServiceButAfterDispatch() = runTest {
        // Sanity: with no accessibility service the port reports no-service,
        // so the host maps it to false — the dispatch counters above already
        // prove the branch; here only the return shape is pinned.
        val port = RecordingPort()
        val c = control(port)
        assertTrue(c.touchScreen(100, 200, 50, 100, 50, 100, durationMs = 700L, swipe = false) == false)
    }
}
