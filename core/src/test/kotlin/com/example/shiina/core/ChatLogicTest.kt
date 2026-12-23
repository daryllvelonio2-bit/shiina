package com.example.shiina.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatLogicTest {
    @Test fun greetingByHour() {
        assertEquals("Good morning", ChatLogic.greetingForHour(7))
        assertEquals("Good afternoon", ChatLogic.greetingForHour(15))
        assertEquals("Good evening", ChatLogic.greetingForHour(20))
        assertEquals("Up late", ChatLogic.greetingForHour(2))
    }

    @Test fun placeholders() {
        assertEquals("What should Shiina do?", ChatLogic.placeholder(false, false, false, false))
        assertEquals("Say something more…", ChatLogic.placeholder(true, false, false, false))
        assertEquals("Add or change details…", ChatLogic.placeholder(true, true, false, false))
        assertEquals("Type, or hold to talk", ChatLogic.placeholder(false, false, false, true))
    }

    @Test fun timeMark() {
        fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
            java.util.Calendar.getInstance().apply {
                set(year, month - 1, day, hour, minute, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis

        val now = at(2026, 12, 15, 1, 0)
        assertEquals("12:33 am", ChatLogic.formatTimeMark(at(2026, 12, 15, 0, 33), now))
        assertEquals("12:05 pm", ChatLogic.formatTimeMark(at(2026, 12, 15, 12, 5), now))
        assertEquals("Yesterday 9:30 pm", ChatLogic.formatTimeMark(at(2026, 12, 14, 21, 30), now))
        assertEquals("Dec 2 12:33 am", ChatLogic.formatTimeMark(at(2026, 12, 2, 0, 33), now))
    }

    @Test fun timeMark24Hour() {
        fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
            java.util.Calendar.getInstance().apply {
                set(year, month - 1, day, hour, minute, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
        val now = at(2026, 12, 15, 23, 0)
        // IMP-040: 24-hour marks when the clock-format choice asks for it.
        assertEquals("00:33", ChatLogic.formatTimeMark(at(2026, 12, 15, 0, 33), now, use24Hour = true))
        assertEquals("13:05", ChatLogic.formatTimeMark(at(2026, 12, 15, 13, 5), now, use24Hour = true))
        assertEquals("Yesterday 21:30", ChatLogic.formatTimeMark(at(2026, 12, 14, 21, 30), now, use24Hour = true))
    }

    @Test fun clock() {
        assertEquals("0:24", ChatLogic.formatClock(24))
        assertEquals("12:05", ChatLogic.formatClock(725))
        assertEquals("1:02:03", ChatLogic.formatClock(3723))
    }
}
