package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PTY grid sizing for the terminal surface. Regression cover for the
 * clipped-prompt bug: rows were sized from a single glyph's trimmed
 * measured height (~18sp) instead of Body's rendered line pitch (22sp),
 * over-counting rows by ~20% so a full-screen frame's last rows
 * (opencode's prompt box) rendered below the surface and were clipped.
 *
 * Device numbers below: density 1.7 (720x1540 override), Body lineHeight
 * 22sp = 37.4px, surface padding 12dp = 20.4px. The grid now fills
 * the surface edge to edge (no spare-cell reserve), so fits are exact.
 */
class TerminalGridTest {

    private val padPx = 20.4f
    private val pitchPx = 37.4f

    @Test
    fun rowsAtRealLinePitchFitTheSurface() {
        // No IME: surface is the window minus the 80dp extra-keys bar.
        val surfacePx = 1404
        val rows = terminalRowsForHeight(surfacePx, pitchPx, padPx, fallback = 18)
        assertEquals(36, rows)
        assertTrue(rows * pitchPx + padPx * 2 <= surfacePx)
    }

    @Test
    fun rowsWithImeUpFitTheSurface() {
        val surfacePx = 920
        val rows = terminalRowsForHeight(surfacePx, pitchPx, padPx, fallback = 18)
        assertEquals(23, rows)
        assertTrue(rows * pitchPx + padPx * 2 <= surfacePx)
    }

    @Test
    fun trimmedGlyphPitchWouldOverflowAtRealPitch() {
        // The old ~31px trimmed-glyph pitch yielded 44 rows; rendered at
        // the real 37.4px pitch that frame is taller than the surface,
        // which is why the bottom rows (the prompt) disappeared.
        val surfacePx = 1404
        val rows = terminalRowsForHeight(surfacePx, 31f, padPx, fallback = 18)
        assertEquals(44, rows)
        assertTrue(rows * pitchPx + padPx * 2 > surfacePx)
    }

    @Test
    fun colsFitTheSurface() {
        // Monospace advance ~0.6em of 26.4px (15.5sp at density 1.7).
        val surfacePx = 720
        val cellPx = 15.8f
        val cols = terminalColsForWidth(surfacePx, cellPx, padPx, fallback = 39)
        assertEquals(42, cols)
        assertTrue(cols * cellPx + padPx * 2 <= surfacePx)
    }

    @Test
    fun unmeasuredSurfaceOrCellFallsBack() {
        assertEquals(18, terminalRowsForHeight(0, pitchPx, padPx, fallback = 18))
        assertEquals(18, terminalRowsForHeight(1404, 0f, padPx, fallback = 18))
        assertEquals(39, terminalColsForWidth(0, 15.8f, padPx, fallback = 39))
        assertEquals(39, terminalColsForWidth(720, 0f, padPx, fallback = 39))
    }

    @Test
    fun gridClampsToBounds() {
        assertEquals(8, terminalRowsForHeight(100, pitchPx, padPx, fallback = 18))
        assertEquals(32, terminalColsForWidth(100, 15.8f, padPx, fallback = 39))
        assertEquals(200, terminalRowsForHeight(100_000, pitchPx, padPx, fallback = 18))
        assertEquals(200, terminalColsForWidth(100_000, 15.8f, padPx, fallback = 39))
    }
}
