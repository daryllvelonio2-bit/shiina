package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SGR colour/attributes, scroll regions, insert mode, wide characters and
 * terminal-query replies in the VT screen model, plus the pure key/paste
 * sequence builders the terminal surface uses.
 */
class TerminalColorTest {

    @Test
    fun sgrBasicColourAndReset() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[31mred\u001B[0mplain")
        assertEquals("redplain", snap.lines[0])
        assertEquals(0xFFAA0000.toInt(), snap.cells[0][0].style.fg)
        assertNull(snap.cells[0][3].style.fg)
        assertFalse(snap.cells[0][0].style.bold)
    }

    @Test
    fun sgrAttributesAndTheirClears() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[1;2;3;4;9mAB\u001B[22;23;24;29mC")
        val a = snap.cells[0][0].style
        assertTrue(a.bold)
        assertTrue(a.dim)
        assertTrue(a.italic)
        assertTrue(a.underline)
        assertTrue(a.strike)
        val c = snap.cells[0][2].style
        assertFalse(c.bold)
        assertFalse(c.dim)
        assertFalse(c.italic)
        assertFalse(c.underline)
        assertFalse(c.strike)
    }

    @Test
    fun sgrBrightForegroundAndBackground() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[91;103mX")
        assertEquals(0xFFFF5555.toInt(), snap.cells[0][0].style.fg)
        assertEquals(0xFFFFFF55.toInt(), snap.cells[0][0].style.bg)
    }

    @Test
    fun sgrDefaultColourCodes() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[31;41mA\u001B[39;49mB")
        assertNull(snap.cells[0][1].style.fg)
        assertNull(snap.cells[0][1].style.bg)
    }

    @Test
    fun sgr256ColourSemicolonForm() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[38;5;196mA\u001B[48;5;240mB")
        assertEquals(0xFFFF0000.toInt(), snap.cells[0][0].style.fg)
        assertEquals(ansi256Color(240), snap.cells[0][1].style.bg)
    }

    @Test
    fun sgrRgbSemicolonAndColonForms() {
        val emu = TerminalEmulator(80, 24)
        val semi = emu.feed("\u001B[38;2;10;20;30mA")
        assertEquals(0xFF0A141E.toInt(), semi.cells[0][0].style.fg)
        val colon = emu.feed("\u001B[38:2::40:50:60mB")
        assertEquals(0xFF28323C.toInt(), colon.cells[0][1].style.fg)
        val colonBg = emu.feed("\u001B[48:2:1:2:3mC")
        assertEquals(0xFF010203.toInt(), colonBg.cells[0][2].style.bg)
    }

    @Test
    fun ansi256PaletteEnds() {
        assertEquals(0xFF000000.toInt(), ansi256Color(16))
        assertEquals(0xFFFFFFFF.toInt(), ansi256Color(231))
        assertEquals(0xFF080808.toInt(), ansi256Color(232))
        assertEquals(0xFFEEEEEE.toInt(), ansi256Color(255))
    }

    @Test
    fun erasedCellsCarryCurrentBackground() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[41mab\u001B[2K")
        assertEquals(2, snap.cells[0].size)
        assertEquals(" ", snap.cells[0][0].ch)
        assertEquals(0xFFAA0000.toInt(), snap.cells[0][0].style.bg)
        assertNull(snap.cells[0][0].style.fg)
    }

    @Test
    fun eraseDisplayCellsCarryCurrentBackground() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[42mab\u001B[2J")
        assertEquals(0xFF00AA00.toInt(), snap.cells[0][0].style.bg)
    }

    @Test
    fun saveAndRestoreCursorRestoresStyle() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\u001B[31mA\u001B[s\u001B[32mB\u001B[uC")
        assertEquals("AC", snap.lines[0])
        assertEquals(0xFFAA0000.toInt(), snap.cells[0][1].style.fg)
    }

    @Test
    fun cursorVisibilityAppKeysAndBracketedPasteModes() {
        val emu = TerminalEmulator(80, 24)
        assertTrue(emu.feed("\u001B[?25l").cursorVisible.not())
        assertTrue(emu.feed("\u001B[?25h").cursorVisible)
        val snap = emu.feed("\u001B[?1h\u001B[?2004h")
        assertTrue(snap.appCursorKeys)
        assertTrue(snap.bracketedPaste)
        val off = emu.feed("\u001B[?1l\u001B[?2004l")
        assertFalse(off.appCursorKeys)
        assertFalse(off.bracketedPaste)
    }

    @Test
    fun autowrapOffOverwritesLastCell() {
        val emu = TerminalEmulator(4, 3)
        val snap = emu.feed("\u001B[?7labcdX")
        assertEquals(listOf("abcX"), snap.lines)
        assertEquals(0, snap.cursorRow)
    }

    @Test
    fun insertModeShiftsLineRight() {
        val emu = TerminalEmulator(10, 3)
        emu.feed("abc\r")
        val snap = emu.feed("\u001B[4hX")
        assertEquals("Xabc", snap.lines[0])
        val overwritten = emu.feed("\u001B[4l\rY")
        assertEquals("Yabc", overwritten.lines[0])
    }

    @Test
    fun scrollRegionScrollsOnlyItsRows() {
        val emu = TerminalEmulator(10, 5)
        emu.feed("\u001B[?1049htop\u001B[2;1Ha\u001B[3;1Hb\u001B[4;1Hbot")
        emu.feed("\u001B[2;3r")
        val snap = emu.feed("x\r\ny\r\nz")
        assertEquals(listOf("top", "y", "z", "bot"), snap.lines)
    }

    @Test
    fun wideCharOccupiesTwoCells() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("a\u6F22b")
        assertEquals("a\u6F22b", snap.lines[0])
        assertEquals(4, snap.cells[0].size)
        assertEquals(2, snap.cells[0][1].width)
        assertEquals("\u6F22", snap.cells[0][1].ch)
        assertEquals(0, snap.cells[0][2].width)
        assertEquals("", snap.cells[0][2].ch)
        assertEquals(4, snap.cursorCol)
    }

    @Test
    fun wideCharAtRightEdgeWrapsWhole() {
        val emu = TerminalEmulator(4, 3)
        val snap = emu.feed("abc\u6F22")
        assertEquals(listOf("abc", "\u6F22"), snap.lines)
        assertEquals(1, snap.cursorRow)
        assertEquals(2, snap.cursorCol)
    }

    @Test
    fun combiningCharFoldsIntoBaseCell() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("e\u0301x")
        assertEquals("e\u0301x", snap.lines[0])
        assertEquals("e\u0301", snap.cells[0][0].ch)
        assertEquals(2, snap.cursorCol)
    }

    @Test
    fun surrogatePairEmojiIsOneWideCell() {
        val emu = TerminalEmulator(80, 24)
        val snap = emu.feed("\uD83D\uDE00x")
        assertEquals("\uD83D\uDE00x", snap.lines[0])
        assertEquals(2, snap.cells[0][0].width)
        assertEquals(3, snap.cursorCol)
    }

    @Test
    fun overwritingWideCharBlanksItsPartner() {
        val emu = TerminalEmulator(80, 24)
        emu.feed("\u6F22B")
        val snap = emu.feed("\u001B[1;1Ha")
        assertEquals("a B", snap.lines[0])
    }

    @Test
    fun terminalQueriesAreAnswered() {
        val emu = TerminalEmulator(80, 24)
        emu.feed("ab")
        emu.feed("\u001B[6n")
        assertEquals(listOf("\u001B[1;3R"), emu.drainResponses())
        emu.feed("\u001B[5n")
        assertEquals(listOf("\u001B[0n"), emu.drainResponses())
        emu.feed("\u001B[c")
        assertEquals(listOf("\u001B[?62;22c"), emu.drainResponses())
        emu.feed("\u001B[>c")
        assertEquals(listOf("\u001B[>0;277;0c"), emu.drainResponses())
        emu.feed("\u001B[18t")
        assertEquals(listOf("\u001B[8;24;80t"), emu.drainResponses())
        assertTrue(emu.drainResponses().isEmpty())
    }

    @Test
    fun repeatLastChar() {
        val emu = TerminalEmulator(80, 24)
        assertEquals("aaaa", emu.feed("a\u001B[3b").lines[0])
    }

    @Test
    fun cursorKeySequencesFollowAppMode() {
        assertEquals("\u001B[A", terminalCursorKey('A', appCursorKeys = false).decodeToString())
        assertEquals("\u001BOA", terminalCursorKey('A', appCursorKeys = true).decodeToString())
        assertEquals("\u001BOH", terminalCursorKey('H', appCursorKeys = true).decodeToString())
        assertEquals("\u001B[H", terminalCursorKey('H', appCursorKeys = false).decodeToString())
        assertEquals("\u001B[F", terminalCursorKey('F', appCursorKeys = false).decodeToString())
    }

    @Test
    fun functionKeySequences() {
        assertEquals("\u001BOP", terminalFunctionKeySequence(1).decodeToString())
        assertEquals("\u001B[15~", terminalFunctionKeySequence(5).decodeToString())
        assertEquals("\u001B[21~", terminalFunctionKeySequence(10).decodeToString())
        assertEquals("\u001B[24~", terminalFunctionKeySequence(12).decodeToString())
        assertEquals("", terminalFunctionKeySequence(13).decodeToString())
    }

    @Test
    fun bracketedPasteWrapsAndStripsClosingMarker() {
        assertEquals(
            "\u001B[200~a\nb\u001B[201~",
            terminalPasteSequence("a\nb", enabled = true).decodeToString(),
        )
        assertEquals("a\nb", terminalPasteSequence("a\nb", enabled = false).decodeToString())
        assertEquals(
            "\u001B[200~ab\u001B[201~",
            terminalPasteSequence("a\u001B[201~b", enabled = true).decodeToString(),
        )
    }

    @Test
    fun insertedTextDiff() {
        assertEquals("x\ny", termInsertedText("ab", "abx\ny"))
        assertEquals("x", termInsertedText("abc", "axc"))
        assertEquals("", termInsertedText("abc", "abc"))
    }

    @Test
    fun charWidths() {
        assertEquals(1, terminalCharWidth('a'.code))
        assertEquals(2, terminalCharWidth(0x6F22))
        assertEquals(0, terminalCharWidth(0x0301))
        assertEquals(2, terminalCharWidth(0x1F600))
        assertEquals(1, terminalCharWidth(0x2502))
    }
}
