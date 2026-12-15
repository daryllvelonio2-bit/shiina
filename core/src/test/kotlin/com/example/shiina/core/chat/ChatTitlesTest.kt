package com.example.shiina.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTitlesTest {

    @Test
    fun autoTitleCollapsesWhitespace() {
        assertEquals("Plan a trip", ChatTitles.autoTitle("   Plan\n  a\ttrip  "))
        assertEquals("", ChatTitles.autoTitle("   "))
        assertEquals("", ChatTitles.autoTitle("anything", max = 0))
    }

    @Test
    fun autoTitleKeepsShortTextWhole() {
        assertEquals("Play anime on Anilab2", ChatTitles.autoTitle("Play anime on Anilab2"))
        assertEquals("x".repeat(ChatTitles.MAX_TITLE), ChatTitles.autoTitle("x".repeat(ChatTitles.MAX_TITLE)))
    }

    @Test
    fun autoTitleBreaksOnAWordBoundaryWithinTheCap() {
        val title = ChatTitles.autoTitle("aaaa bbbb cccc dddd eeee ffff gggg hhhh", max = 20)
        assertEquals("aaaa bbbb cccc dddd…", title)
        assertTrue(title.length <= 20 + 1)
        assertTrue(!title.endsWith(" …"))
    }

    @Test
    fun autoTitleHardCutsAWordWithNoBreak() {
        val title = ChatTitles.autoTitle("a".repeat(60))
        assertEquals("a".repeat(ChatTitles.MAX_TITLE) + "…", title)
        assertEquals(ChatTitles.MAX_TITLE + 1, title.length)
    }

    @Test
    fun relativeTimeStepsFromTodayToDate() {
        fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
            java.util.Calendar.getInstance().apply {
                set(year, month - 1, day, hour, minute, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis

        val now = at(2026, 12, 15, 17, 0)
        assertEquals("Today 12:33", ChatTitles.relativeTime(at(2026, 12, 15, 12, 33), now))
        assertEquals("Today 09:05", ChatTitles.relativeTime(at(2026, 12, 15, 9, 5), now))
        assertEquals("Yesterday", ChatTitles.relativeTime(at(2026, 12, 14, 21, 30), now))
        assertEquals("Sat", ChatTitles.relativeTime(at(2026, 12, 12, 8, 0), now))
        assertEquals("3 Mar", ChatTitles.relativeTime(at(2026, 3, 3, 8, 0), now))
        assertEquals("3 Mar 2025", ChatTitles.relativeTime(at(2025, 3, 3, 8, 0), now))
    }
}
