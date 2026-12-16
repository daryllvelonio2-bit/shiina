package com.example.shiina.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** P240: execution-window validity + next-opening math (2026-12-14 is a Monday, 16th a Wednesday). */
class ExecutionWindowTest {

    private fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private val weekdays9to5 = listOf(ExecutionWindow(9 * 60, 17 * 60, listOf(1, 2, 3, 4, 5)))

    @Test fun validity() {
        assertTrue(isValidExecutionWindow(ExecutionWindow(540, 1020)))
        assertTrue(isValidExecutionWindow(ExecutionWindow(0, 1440)))
        assertTrue(isValidExecutionWindow(ExecutionWindow(1320, 120))) // overnight
        assertTrue(isValidExecutionWindow(ExecutionWindow(540, 1020, listOf(1, 7))))
        assertFalse(isValidExecutionWindow(ExecutionWindow(540, 540)))
        assertFalse(isValidExecutionWindow(ExecutionWindow(1440, 1500)))
        assertFalse(isValidExecutionWindow(ExecutionWindow(0, 1441)))
        assertFalse(isValidExecutionWindow(ExecutionWindow(540, 1020, listOf(3, 1)))) // unsorted
        assertFalse(isValidExecutionWindow(ExecutionWindow(540, 1020, listOf(2, 2)))) // duplicate
        assertFalse(isValidExecutionWindow(ExecutionWindow(540, 1020, listOf(8))))
        assertFalse(isValidExecutionWindow(ExecutionWindow(-1, 1020)))
    }

    @Test fun beforeOpeningSnapsToOpening() {
        assertEquals(
            ms("2026-12-14T09:00:00Z"),
            nextExecutionWindowAt(weekdays9to5, "UTC", ms("2026-12-14T08:00:00Z")),
        )
    }

    @Test fun insideWindowIsItself() {
        val at = ms("2026-12-14T10:00:00Z")
        assertEquals(at, nextExecutionWindowAt(weekdays9to5, "UTC", at))
        assertTrue(isWithinExecutionWindow(weekdays9to5, "UTC", at))
    }

    @Test fun atCloseRollsToNextWeekday() {
        assertEquals(
            ms("2026-12-21T09:00:00Z"),
            nextExecutionWindowAt(weekdays9to5, "UTC", ms("2026-12-18T17:00:00Z")),
        )
    }

    @Test fun weekendRollsToMonday() {
        assertEquals(
            ms("2026-12-21T09:00:00Z"),
            nextExecutionWindowAt(weekdays9to5, "UTC", ms("2026-12-19T10:00:00Z")),
        )
        assertFalse(isWithinExecutionWindow(weekdays9to5, "UTC", ms("2026-12-19T10:00:00Z")))
        assertFalse(isWithinExecutionWindow(weekdays9to5, "UTC", ms("2026-12-14T08:00:00Z")))
    }

    @Test fun overnightWindowSpansMidnight() {
        val overnight = listOf(ExecutionWindow(22 * 60, 2 * 60))
        val late = ms("2026-12-14T23:00:00Z")
        assertEquals(late, nextExecutionWindowAt(overnight, "UTC", late))
        val early = ms("2026-12-14T01:00:00Z") // opened previous evening
        assertEquals(early, nextExecutionWindowAt(overnight, "UTC", early))
        assertEquals(
            ms("2026-12-14T22:00:00Z"),
            nextExecutionWindowAt(overnight, "UTC", ms("2026-12-14T03:00:00Z")),
        )
    }

    @Test fun emptyOrInvalidWindowsThrow() {
        assertThrows(IllegalArgumentException::class.java) {
            nextExecutionWindowAt(emptyList(), "UTC", 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            nextExecutionWindowAt(listOf(ExecutionWindow(540, 540)), "UTC", 0L)
        }
        assertFalse(isWithinExecutionWindow(emptyList(), "UTC", 0L))
    }

    @Test fun customWindowAndFormatting() {
        assertEquals(ExecutionWindow(570, 1440), customExecutionWindow("09:30", "24:00"))
        assertEquals(ExecutionWindow(1320, 120), customExecutionWindow("22:00", "02:00"))
        assertThrows(IllegalArgumentException::class.java) { customExecutionWindow("09:00", "09:00") }
        assertEquals("24:00", formatExecutionWindowMinute(1440))
        assertEquals("00:00", formatExecutionWindowMinute(0))
        assertEquals("09:30", formatExecutionWindowMinute(570))
    }

    @Test fun deepseekOffPeakWindowsAreValid() {
        assertTrue(DEEPSEEK_OFF_PEAK_WINDOWS.all(::isValidExecutionWindow))
        assertEquals("UTC", DEEPSEEK_OFF_PEAK_ZONE)
    }
}
