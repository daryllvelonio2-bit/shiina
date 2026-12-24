package com.example.shiina.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The invisible IME editor's diff: only the change streams to the shell
 * (inserted UTF-8, DEL per deleted char), so a batched IME Send such as
 * "text\n" sends the text once and then submits instead of dropping or
 * duplicating it in the prompt.
 */
class TerminalInputTest {

    @Test
    fun appendStreamsOnlyInsertedText() {
        assertArrayEquals(", hi".toByteArray(Charsets.UTF_8), inputDiffBytes("", ", hi"))
        assertArrayEquals("!".toByteArray(Charsets.UTF_8), inputDiffBytes(", hi", ", hi!"))
    }

    @Test
    fun deletionSendsOneDelPerChar() {
        assertArrayEquals(byteArrayOf(127), inputDiffBytes("abc", "ab"))
        assertArrayEquals(byteArrayOf(127, 127), inputDiffBytes("abc", "a"))
    }

    @Test
    fun deletionWithInsertSendsDelsThenInsert() {
        assertArrayEquals(
            byteArrayOf(127, 127, 'x'.code.toByte()),
            inputDiffBytes("abc", "ax"),
        )
    }

    @Test
    fun midLineInsertAtCursorTypesOnlyInsert() {
        // IMP-087: shell cursor mid-line (after a left-arrow), inserting
        // there must not re-send/DEL the suffix - readline inserts and
        // shifts the suffix right on its own.
        assertArrayEquals(
            "X".toByteArray(Charsets.UTF_8),
            inputDiffBytes("echo hello", "echo Xhello", cursorPos = 5),
        )
        assertArrayEquals(
            "X".toByteArray(Charsets.UTF_8),
            inputDiffBytes("hello", "hellXo", cursorPos = 4),
        )
    }

    @Test
    fun midLineReplaceForwardDeletesSpan() {
        // Span ahead of the cursor: walk is zero (cursor at span start),
        // forward-delete the span (ESC[3~), then type the replacement.
        val fwdDel = byteArrayOf(27, '['.code.toByte(), '3'.code.toByte(), '~'.code.toByte())
        assertArrayEquals(
            byteArrayOf(27, '['.code.toByte(), '3'.code.toByte(), '~'.code.toByte()) +
                "a".toByteArray(Charsets.UTF_8),
            inputDiffBytes("hello", "hallo", cursorPos = 1),
        )
        assertTrue(fwdDel.isNotEmpty())
    }

    @Test
    fun midLineDeleteAfterCursorForwardDeletes() {
        // Deleting text after a mid-line cursor (editor "abcd"->"ab"
        // with the cursor after "ab") forward-deletes, never DELs
        // (DEL would eat "ba", leaving "cd").
        val fwdDel = byteArrayOf(27, '['.code.toByte(), '3'.code.toByte(), '~'.code.toByte())
        assertArrayEquals(fwdDel + fwdDel, inputDiffBytes("abcd", "ab", cursorPos = 2))
    }

    @Test
    fun endOfLineStillUsesDel() {
        // IMP-087 regression guard: cursor at the span end keeps the
        // legacy DEL stream the append/backspace cases above pin.
        assertArrayEquals(
            byteArrayOf(127),
            inputDiffBytes("abcd", "acd", cursorPos = 2),
        )
    }

    @Test
    fun fontScaleStepsClampAndScale() {
        assertEquals(1f, terminalFontScaleForStep(0), 0.0001f)
        assertEquals(1.125f, terminalFontScaleForStep(1), 0.0001f)
        assertEquals(1f / 1.125f, terminalFontScaleForStep(-1), 0.0001f)
        // Clamped at both ends.
        assertEquals(terminalFontScaleForStep(TERMINAL_FONT_STEP_MAX), terminalFontScaleForStep(99), 0.0001f)
        assertEquals(terminalFontScaleForStep(TERMINAL_FONT_STEP_MIN), terminalFontScaleForStep(-99), 0.0001f)
    }

    @Test
    fun copyTextTrimsTrailingBlankRows() {
        assertEquals("echo hi\nhello_world", terminalCopyText(listOf("echo hi", "hello_world", "", "  ")))
        assertEquals("", terminalCopyText(listOf("", "   ")))
        assertEquals("a\n\nb", terminalCopyText(listOf("a", "", "b")))
    }

    @Test
    fun unchangedSendsNothing() {
        assertTrue(inputDiffBytes("hi", "hi").isEmpty())
        assertTrue(inputDiffBytes("", "").isEmpty())
    }

    @Test
    fun exactStaleSubmitIsDropped() {
        assertEquals("", termStaleSubmitSuffix("ls", "", "ls"))
    }

    @Test
    fun staleSubmitWithNewlineIsDropped() {
        assertEquals("", termStaleSubmitSuffix("ls", "", "ls\n"))
    }

    @Test
    fun staleSubmitKeepsOnlyExtraSuffix() {
        assertEquals("x", termStaleSubmitSuffix("ls", "", "lsx"))
        assertEquals("-la", termStaleSubmitSuffix("ls", "", "ls-la\n"))
    }

    @Test
    fun freshUnrelatedTypingIsNotStale() {
        assertNull(termStaleSubmitSuffix("ls", "", "pwd"))
        assertNull(termStaleSubmitSuffix("ls", "", "l"))
        // A new line already typed in the editor is real input, not stale.
        assertNull(termStaleSubmitSuffix("ls", "pw", "pwd"))
        // Nothing was submitted: everything streams.
        assertNull(termStaleSubmitSuffix("", "", "ls"))
        assertNull(termStaleSubmitSuffix("", "", "ls\n"))
    }
}
