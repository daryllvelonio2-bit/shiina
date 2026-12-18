package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Tap support on the terminal surface: the emulator tracks the mouse
 * reporting the running app requested, taps map to 1-based cells (surface
 * padding and cell size removed, clamped to the grid), and clicks encode
 * in whichever of the SGR / URXVT / legacy encodings the app selected.
 */
class TerminalTapTest {

    @Test
    fun emulatorTracksMouseModesAndEncodings() {
        val emu = TerminalEmulator(80, 24)
        assertEquals(0, emu.snapshot().mouseReport)

        val click = emu.feed("\u001B[?1000h\u001B[?1006h")
        assertEquals(1, click.mouseReport)
        assertTrue(click.sgrMouse)
        assertFalse(click.urxvtMouse)

        val drag = emu.feed("\u001B[?1002h")
        assertEquals(2, drag.mouseReport)
        assertTrue(drag.sgrMouse)

        val off = emu.feed("\u001B[?1002l")
        assertEquals(0, off.mouseReport)
        // Encoding bits are retained (apps toggle order varies); taps are
        // gated on mouseReport, so a retained encoding alone sends nothing.
        assertTrue(off.sgrMouse)
    }

    @Test
    fun encodingEnabledBeforeTrackingStillApplies() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[?1006h\u001B[?1000h")
        assertEquals(1, snap.mouseReport)
        assertTrue(snap.sgrMouse)
    }

    @Test
    fun combinedModeSequenceEnablesBothLevelAndEncoding() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[?1000;1006h")
        assertEquals(1, snap.mouseReport)
        assertTrue(snap.sgrMouse)

        val any = emu.feed("\u001B[?1003h\u001B[?1015h")
        assertEquals(3, any.mouseReport)
        assertTrue(any.urxvtMouse)
    }

    @Test
    fun fullResetClearsMouseModes() {
        val emu = TerminalEmulator(80, 24)
        emu.feed("\u001B[?1000;1006h")
        val snap = emu.feed("\u001Bc")
        assertEquals(0, snap.mouseReport)
        assertFalse(snap.sgrMouse)
    }

    @Test
    fun tapMapsToOneBasedCellPastPadding() {
        // pad 20px, cell 16x37px, 41x35 grid.
        assertEquals(1 to 1, terminalCellForTap(20f, 20f, 20f, 16f, 37f, 41, 35))
        assertEquals(2 to 3, terminalCellForTap(20f + 17f, 20f + 75f, 20f, 16f, 37f, 41, 35))
        // Inside the last cell.
        assertEquals(
            41 to 35,
            terminalCellForTap(20f + 16f * 41 - 1f, 20f + 37f * 35 - 1f, 20f, 16f, 37f, 41, 35),
        )
    }

    @Test
    fun tapOutsideGridClampsAndUnmeasuredIsNull() {
        assertEquals(1 to 1, terminalCellForTap(0f, 0f, 20f, 16f, 37f, 41, 35))
        assertEquals(41 to 35, terminalCellForTap(1e6f, 1e6f, 20f, 16f, 37f, 41, 35))
        assertNull(terminalCellForTap(100f, 100f, 20f, 0f, 37f, 41, 35))
        assertNull(terminalCellForTap(100f, 100f, 20f, 16f, 0f, 41, 35))
    }

    @Test
    fun sgrClickPressAndRelease() {
        assertEquals(
            "\u001B[<0;5;3M",
            terminalMouseSequence(0, 5, 3, true, sgr = true, urxvt = false).decodeToString(),
        )
        assertEquals(
            "\u001B[<2;5;3m",
            terminalMouseSequence(2, 5, 3, false, sgr = true, urxvt = false).decodeToString(),
        )
    }

    @Test
    fun urxvtReleaseUsesButton3() {
        assertEquals(
            "\u001B[0;5;3M",
            terminalMouseSequence(0, 5, 3, true, sgr = false, urxvt = true).decodeToString(),
        )
        assertEquals(
            "\u001B[3;5;3M",
            terminalMouseSequence(0, 5, 3, false, sgr = false, urxvt = true).decodeToString(),
        )
    }

    @Test
    fun legacyClickIsOffsetBytes() {
        val press = terminalMouseSequence(0, 1, 1, true, sgr = false, urxvt = false)
        assertEquals(listOf(27, '['.code, 'M'.code, 32, 33, 33), press.map { it.toInt() and 0xFF })
        val release = terminalMouseSequence(0, 1, 1, false, sgr = false, urxvt = false)
        assertEquals(35, release[3].toInt() and 0xFF)
    }
}
