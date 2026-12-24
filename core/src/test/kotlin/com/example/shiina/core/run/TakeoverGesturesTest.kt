package com.example.shiina.core.run

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** IMP-181: pure takeover-gesture math (scaling, stroke timing, swipe duration). */
class TakeoverGesturesTest {
    @Test fun scalesPreviewPointToInputPixels() {
        assertEquals(0 to 0, takeoverPoint(0f, 0f, 100f, 200f, 1200, 1920))
        assertEquals(600 to 960, takeoverPoint(50f, 100f, 100f, 200f, 1200, 1920))
        assertEquals(1199 to 1919, takeoverPoint(100f, 200f, 100f, 200f, 1200, 1920))
    }

    @Test fun clampsOutOfRangePreviewPointInsideInput() {
        assertEquals(0 to 1919, takeoverPoint(-5f, 250f, 100f, 200f, 1200, 1920))
    }

    @Test fun rejectsBadSizes() {
        assertThrows(IllegalArgumentException::class.java) {
            takeoverPoint(0f, 0f, 0f, 100f, 100, 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            takeoverPoint(0f, 0f, 100f, 100f, 0, 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            takeoverFractionPoint(0.5f, 0.5f, 100, 0)
        }
    }

    @Test fun scalesFractionToInputPixels() {
        assertEquals(600 to 960, takeoverFractionPoint(0.5f, 0.5f, 1200, 1920))
        assertEquals(1199 to 1919, takeoverFractionPoint(1f, 1f, 1200, 1920))
        assertEquals(0 to 0, takeoverFractionPoint(-0.25f, -1f, 1200, 1920))
    }

    @Test fun strokeSpacesTimesFromZero() {
        val (xs, ys, times) = takeoverStroke(
            listOf(0f to 0f, 50f to 100f, 100f to 200f),
            previewWidth = 100f, previewHeight = 200f,
            inputWidth = 1200, inputHeight = 1920,
        )
        assertArrayEquals(intArrayOf(0, 600, 1199), xs)
        assertArrayEquals(intArrayOf(0, 960, 1919), ys)
        assertArrayEquals(longArrayOf(0L, 50L, 100L), times)
    }

    @Test fun singlePointDragIsNoStroke() {
        val (xs, ys, times) = takeoverStroke(
            listOf(10f to 10f),
            previewWidth = 100f, previewHeight = 100f,
            inputWidth = 1200, inputHeight = 1920,
        )
        assertEquals(0, xs.size)
        assertEquals(0, ys.size)
        assertEquals(0, times.size)
    }

    @Test fun swipeDurationScalesWithVelocity() {
        // 0.5 of a 1000px-wide input = 500px; at 1000px/s that is 500ms.
        val ms = takeoverSwipeDurationMs(
            fractionX1 = 0f, fractionY1 = 0f, fractionX2 = 0.5f, fractionY2 = 0f,
            inputWidth = 1000, inputHeight = 1000,
            velocityPxPerSec = 1000f, defaultMs = 400L,
        )
        assertEquals(500L, ms)
    }

    @Test fun swipeDurationClampsToPortBounds() {
        // A very fast flick estimates below the floor; a very slow drag
        // above the ceiling — both dispatch in the ports' own range.
        val fast = takeoverSwipeDurationMs(
            fractionX1 = 0f, fractionY1 = 0f, fractionX2 = 0.1f, fractionY2 = 0f,
            inputWidth = 1000, inputHeight = 1000,
            velocityPxPerSec = 100_000f, defaultMs = 400L,
        )
        val slow = takeoverSwipeDurationMs(
            fractionX1 = 0f, fractionY1 = 0f, fractionX2 = 1f, fractionY2 = 0f,
            inputWidth = 1000, inputHeight = 1000,
            velocityPxPerSec = 2f, defaultMs = 400L,
        )
        assertEquals(TAKEOVER_SWIPE_MIN_MS, fast)
        assertEquals(TAKEOVER_SWIPE_MAX_MS, slow)
    }

    @Test fun swipeDurationFallsBackToDefaultWithoutVelocity() {
        val idle = takeoverSwipeDurationMs(
            fractionX1 = 0f, fractionY1 = 0f, fractionX2 = 0.5f, fractionY2 = 0f,
            inputWidth = 1000, inputHeight = 1000,
            velocityPxPerSec = 0f, defaultMs = 400L,
        )
        val outOfRangeDefault = takeoverSwipeDurationMs(
            fractionX1 = 0f, fractionY1 = 0f, fractionX2 = 0.5f, fractionY2 = 0f,
            inputWidth = 1000, inputHeight = 1000,
            velocityPxPerSec = 0f, defaultMs = 99_999L,
        )
        assertEquals(400L, idle)
        assertEquals(TAKEOVER_SWIPE_MAX_MS, outOfRangeDefault)
    }
}
