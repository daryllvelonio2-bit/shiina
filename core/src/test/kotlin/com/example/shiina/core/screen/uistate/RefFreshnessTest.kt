package com.example.shiina.core.screen.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-140 pure core checks: ref freshness, bounds resolution, wheel overshoot direction. */
class RefFreshnessTest {

    private fun el(ref: String, bounds: List<Int> = listOf(10, 20, 30, 40)) = UiElement(
        ref = ref, role = "button", name = "OK", centerX = 20, centerY = 30,
        bounds = bounds, resourceId = null, clickable = true, editable = false, scrollable = false,
    )

    @Test fun freshOnlyForCurrentNonBlankSnapshotId() {
        assertTrue(ActionResult.refIsFresh("snap-2", "snap-2"))
        assertFalse(ActionResult.refIsFresh("snap-2", "snap-1"))
        assertFalse(ActionResult.refIsFresh("snap-2", null))
        assertFalse(ActionResult.refIsFresh("snap-2", ""))
        assertFalse(ActionResult.refIsFresh("snap-2", "   "))
        assertFalse(ActionResult.refIsFresh("", ""))
    }

    @Test fun boundsResolveOnlyWhenFresh() {
        val elements = listOf(el("e1"), el("e2", listOf(50, 60, 70, 80)))
        assertEquals(listOf(10, 20, 30, 40), ActionResult.resolveRefBounds(elements, "s2", "e1", "s2"))
        assertNull(ActionResult.resolveRefBounds(elements, "s2", "e1", "s1"))
        assertNull(ActionResult.resolveRefBounds(elements, "s2", "e1", null))
        assertNull(ActionResult.resolveRefBounds(elements, "s2", "e1", ""))
        assertNull(ActionResult.resolveRefBounds(elements, "s2", "e9", "s2"))
    }

    @Test fun wheelPassedTargetFollowsSteppingDirection() {
        // Stepping up (down=true): passed means strictly above target.
        assertFalse(ActionResult.wheelPassedTarget(19.0, 20.0, down = true))
        assertFalse(ActionResult.wheelPassedTarget(20.0, 20.0, down = true))
        assertTrue(ActionResult.wheelPassedTarget(21.0, 20.0, down = true))
        // Stepping down: passed means strictly below target.
        assertFalse(ActionResult.wheelPassedTarget(21.0, 20.0, down = false))
        assertFalse(ActionResult.wheelPassedTarget(20.0, 20.0, down = false))
        assertTrue(ActionResult.wheelPassedTarget(19.0, 20.0, down = false))
    }
}
