package com.example.shiina.a11yregression

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * IMP-198 JVM half: Robolectric renders the same Compose trees without an
 * emulator. CI runs both this (fast, in :app:testDebugUnitTest) and the
 * instrumented emulator job; the pixel diff logic is pinned here so the
 * emulator job only adds real-device pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class A11yRobolectricTest {

    private fun solid(color: Int, w: Int = 16, h: Int = 16): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(color)
        return b
    }

    @Test
    fun identicalBitmapsHaveZeroDiff() {
        val a = solid(Color.WHITE)
        val b = solid(Color.WHITE)
        assertEquals(0.0, ScreenshotGolden.diffFraction(a, b), 0.0)
        assertTrue(ScreenshotGolden.matches(a, b))
    }

    @Test
    fun differentSizesDiffIsFull() {
        val a = solid(Color.WHITE, 8, 8)
        val b = solid(Color.WHITE, 4, 4)
        assertEquals(1.0, ScreenshotGolden.diffFraction(a, b), 0.0)
        assertFalse(ScreenshotGolden.matches(a, b))
    }

    @Test
    fun onePixelChangeStaysWithinTolerance() {
        val a = solid(Color.WHITE)
        val b = solid(Color.WHITE)
        b.setPixel(0, 0, Color.BLACK)
        // 1 of 256 pixels changed: 0.4 percent, within the 1 percent gate.
        assertTrue(ScreenshotGolden.matches(a, b))
    }
}
