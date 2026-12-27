package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** P32 core subset: preview → input coordinate scaling for the takeover screen control. */
class ScreenControlTest {
    @Test fun scalesPreviewToInputPixels() {
        assertEquals(0 to 0, controlPoint(0, 0, 100, 100, 1000, 500))
        assertEquals(500 to 250, controlPoint(50, 50, 100, 100, 1000, 500))
        assertEquals(990 to 495, controlPoint(99, 99, 100, 100, 1000, 500))
        // same size: identity
        assertEquals(3 to 7, controlPoint(3, 7, 1080, 2400, 1080, 2400))
    }

    @Test fun longPressThresholdSplitsTapFromHold() {
        // Hold just below the timeout is a tap; at/above it is a long-press.
        // The 700ms takeover hold from the IMP-140 test line is a long-press.
        assertEquals(false, isLongPress(LONG_PRESS_TIMEOUT_MS - 1))
        assertEquals(true, isLongPress(LONG_PRESS_TIMEOUT_MS))
        assertEquals(true, isLongPress(700L))
        assertEquals(false, isLongPress(0L))
        assertEquals(true, isLongPress(250L, longPressTimeoutMs = 250L))
    }

    @Test fun rejectsBadSizesAndOutOfRangePoints() {
        assertThrows(IllegalArgumentException::class.java) { controlPoint(0, 0, 0, 100, 100, 100) }
        assertThrows(IllegalArgumentException::class.java) { controlPoint(0, 0, 100, 100, 100, 0) }
        assertThrows(IllegalArgumentException::class.java) { controlPoint(100, 0, 100, 100, 100, 100) }
        assertThrows(IllegalArgumentException::class.java) { controlPoint(0, -1, 100, 100, 100, 100) }
    }

    @Test fun longPressDefaultsToHeldTouch() = kotlinx.coroutines.runBlocking {
        // Polish (P32 decision): hosts without a real long-press override
        // still get a held touch through the default interface method.
        var held: Long = -1
        val control = object : ScreenControl {
            override val key = "k"
            override val manualControl = ManualControl()
            override suspend fun beginScreenControl() = true
            override suspend fun continueAfterScreenControl() {}
            override suspend fun resizeScreen(width: Int, height: Int) = false
            override suspend fun touchScreen(
                width: Int, height: Int, x1: Int, y1: Int, x2: Int, y2: Int,
                durationMs: Long, swipe: Boolean,
            ): Boolean { held = durationMs; return true }
            override suspend fun screenBack(width: Int, height: Int) = false
            override suspend fun screenText(width: Int, height: Int, text: String) = false
        }
        assertEquals(true, control.longPressScreen(100, 100, 10, 10, 800L))
        assertEquals(800L, held)
    }
}
