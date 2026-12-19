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
