package com.example.shiina.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TextCutTest {
    private val emoji = "🎉"
    private val loneHigh = 0xD83C.toChar().toString()

    @Test fun aCutInsideAnEmojiStepsBackOneUnit() {
        assertEquals("ab", "ab$emoji tail".takeWhole(3))
        assertEquals("ab$emoji ", "ab$emoji tail".takeWhole(5))
    }

    /** When stepping back would empty it (limit 1, starts with an emoji) do not step back: this one place is still half a character, but the caller will not get an empty string. */
    @Test fun aOneUnitCutIsLeftAlone() {
        assertEquals(loneHigh, emoji.takeWhole(1))
    }

    @Test fun everythingElseIsTake() {
        val s = "a$emoji b"
        for (max in 0..s.length + 3) {
            val expected = if (max == 2) "a" else s.take(max)
            assertEquals("max=$max", expected, s.takeWhole(max))
        }
        assertEquals("", "".takeWhole(5))
        // If what follows the cut is not a low surrogate (text that was malformed to begin with): as usual, do not trim more
        assertEquals("a$loneHigh", "a$loneHigh".takeWhole(5))
        assertEquals("a$loneHigh", "a${loneHigh}b".takeWhole(2))
    }

    @Test fun wholeEndCountsFromTheGivenStart() {
        val s = "xx ab$emoji tail"
        assertEquals(5, s.wholeEnd(3, 3))
        assertEquals(s.length, s.wholeEnd(3, 100))
        assertEquals(s.length, s.wholeEnd(s.length, 1))
    }

    @Test fun takeLastWholeStepsForwardOutOfAnEmoji() {
        assertEquals(" tail", "ab$emoji tail".takeLastWhole(6))
        assertEquals("$emoji tail", "ab$emoji tail".takeLastWhole(7))
        assertEquals("", "ab".takeLastWhole(0))
        assertEquals("ab", "ab".takeLastWhole(5))
    }
}
