package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live terminal's VT screen model: CR overwrites, cursor-addressed
 * full-screen frames (alternate screen), escape sequences split across
 * reads, ED preserving the cursor, and in-place resize.
 */
class TerminalEmulatorTest {

    @Test
    fun crOverwritesFromColumnZero() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("abc\rX")
        assertEquals("Xbc", snap.lines[0])
        assertEquals(0, snap.cursorRow)
        assertEquals(1, snap.cursorCol)
        assertFalse(snap.altScreen)
    }

    @Test
    fun altScreenFrameRestoresMainScreen() {
        val emu = TerminalEmulator(80, 24)
        emu.feed("shell$ ")
        val frame = emu.feed("\u001B[?1049hframe\u001B[2;1Hrow2")
        assertTrue(frame.altScreen)
        assertEquals(listOf("frame", "row2"), frame.lines)
        val restored = emu.feed("\u001B[?1049l")
        assertFalse(restored.altScreen)
        assertEquals(listOf("shell$"), restored.lines)
    }

    @Test
    fun eraseDisplay2ClearsWithoutMovingCursor() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("abc\u001B[2JX")
        assertEquals("   X", snap.lines[0])
        assertEquals(4, snap.cursorCol)
    }

    @Test
    fun escapeSequenceSplitAcrossFeedsStillParses() {
        val emu = TerminalEmulator(80, 24)
        assertEquals(listOf("ab"), emu.feed("ab\u001B[").lines)
        val snap = emu.feed("2;1Hcd")
        assertEquals(listOf("ab", "cd"), snap.lines)
    }

    @Test
    fun resizeKeepsMainScreenAndClampsCursor() {
        val emu = TerminalEmulator(10, 5)
        emu.feed("0123456789")
        emu.resize(5, 3)
        val snap = emu.snapshot()
        assertEquals("0123456789", snap.lines[0])
        assertEquals(4, snap.cursorCol)
        assertEquals("0123X56789", emu.feed("X").lines[0])
    }

    @Test
    fun resizeAltScreenPadsToNewHeight() {
        val emu = TerminalEmulator(80, 2)
        emu.feed("\u001B[?1049ha")
        emu.resize(80, 4)
        val snap = emu.feed("\u001B[4;1Hb")
        assertTrue(snap.altScreen)
        assertEquals(listOf("a", "", "", "b"), snap.lines)
    }

    @Test
    fun boxDrawingCharsOverwriteByCell() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("╭─╮\r│x│")
        assertEquals("│x│", snap.lines[0])
    }

    @Test
    fun fullWidthLineWrapsOnlyOnNextPrintableChar() {
        val emu = TerminalEmulator(4, 3)
        val snap = emu.feed("abcdX")
        assertEquals(listOf("abcd", "X"), snap.lines)
        assertEquals(1, snap.cursorRow)
        assertEquals(1, snap.cursorCol)
    }

    @Test
    fun fullWidthLineThenCrLfDoesNotSkipALine() {
        val emu = TerminalEmulator(4, 3)
        val snap = emu.feed("abcd\r\nX")
        assertEquals(listOf("abcd", "X"), snap.lines)
    }

    @Test
    fun cursorUpFromLastColumnOverwritesLastCellNotNextLine() {
        val emu = TerminalEmulator(4, 3)
        val snap = emu.feed("abcd\u001B[AX")
        assertEquals(listOf("abcX"), snap.lines)
        assertEquals(0, snap.cursorRow)
    }

    @Test
    fun lineFeedFromLastColumnKeepsColumnWithoutPhantomLine() {
        val emu = TerminalEmulator(4, 3)
        val snap = emu.feed("abcd\nX")
        assertEquals(listOf("abcd", "   X"), snap.lines)
    }

    @Test
    fun altScreenFullWidthRowsStayAlignedWhenRewritten() {
        val emu = TerminalEmulator(4, 2)
        emu.feed("\u001B[?1049habcd\r\nwxyz")
        val snap = emu.feed("\u001B[2;1Hhi")
        assertTrue(snap.altScreen)
        assertEquals(listOf("abcd", "hiyz"), snap.lines)
    }
}
