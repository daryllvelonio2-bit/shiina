package com.example.shiina.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** P240: plan-editor draft conversion + validation (shared by UI editor and model edits). */
class PlanEditorTest {

    private fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private val nowMs = ms("2026-12-14T08:00:00Z") // Monday 08:00 UTC

    private fun draft(
        content: String = "remind me",
        firstAt: String = "2026-12-20 09:00",
        zone: String = "UTC",
        repeat: PlanRepeat = PlanRepeat.Once,
        intervalMinutes: String = "60",
        clock: String = "09:00",
        weekdays: Set<Int> = emptySet(),
        reminder: Boolean = false,
        condition: String = "",
        cooldownMinutes: String = "",
        executionWindow: PlanExecutionWindow = PlanExecutionWindow.Anytime,
        preauthorizedCallNumber: String = "",
    ) = PlanDraft(
        content = content, firstAt = firstAt, zone = zone, repeat = repeat,
        intervalMinutes = intervalMinutes, clock = clock, weekdays = weekdays,
        reminder = reminder, condition = condition, cooldownMinutes = cooldownMinutes,
        executionWindow = executionWindow,
        preauthorizedCallNumber = preauthorizedCallNumber,
    )

    private fun reason(block: () -> Unit): PlanValidation {
        val e = assertThrows(PlanValidationException::class.java) { block() }
        return e.reason
    }

    // ---- small pure helpers ----

    @Test fun normalizedCallNumber() {
        assertEquals("+639175550123", normalizedCallNumber("+63 (917) 555-0123"))
        assertEquals("5550102030", normalizedCallNumber(" 555 010 2030 "))
        assertNull(normalizedCallNumber("abc"))
        assertNull(normalizedCallNumber("123"))
        assertNull(normalizedCallNumber(""))
    }

    @Test fun planClockEntries() {
        assertEquals(
            listOf(LocalTime.of(9, 0), LocalTime.of(18, 30)),
            planClockEntries("09:00, 18:30"),
        )
        assertEquals(
            listOf(LocalTime.of(9, 0), LocalTime.of(10, 0)),
            planClockEntries("09:00，10:00"),
        )
        assertNull(planClockEntries("bogus"))
        assertNull(planClockEntries("09:00:30"))
    }

    @Test fun normalizedClockText() {
        assertEquals(
            "09:00, 18:30",
            normalizedClockText(listOf(LocalTime.of(18, 30), LocalTime.of(9, 0), LocalTime.of(18, 30))),
        )
    }

    @Test fun parseAndFormatEditorTime() {
        assertEquals(
            LocalDateTime.of(2026, 12, 20, 9, 0),
            parsePlanEditorTime("2026-12-20 09:00", "UTC"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 20, 9, 0),
            parsePlanEditorTime("2026-12-20T09:00:00Z", "UTC"),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 20, 17, 0),
            parsePlanEditorTime("2026-12-20T09:00:00Z", "Asia/Manila"),
        )
        assertNull(parsePlanEditorTime("", "UTC"))
        assertNull(parsePlanEditorTime("junk", "UTC"))
        assertNull(parsePlanEditorTime("2026-12-20 09:00", "Not/AZone"))
        assertEquals("2026-12-20 09:00", formatPlanEditorTime(ms("2026-12-20T09:00:00Z"), "UTC"))
    }

    @Test fun newPlanDraftStartsOneHourAhead() {
        val d = newPlanDraft(ms("2026-12-14T08:30:45Z"), ZoneId.of("UTC"))
        assertEquals("2026-12-14 09:30", d.firstAt)
        assertEquals(setOf(1), d.weekdays)
        assertEquals("UTC", d.zone)
    }

    // ---- editedTrigger happy paths ----

    @Test fun editedOnceTrimsContentAndParsesTime() {
        val def = editedTrigger(draft(content = "  remind me  "), null, "n1", "c1", nowMs)
        assertEquals("n1", def.id)
        assertEquals("c1", def.threadId)
        assertEquals("remind me", def.goal)
        assertEquals(ms("2026-12-20T09:00:00Z"), def.nextAtMs)
        assertNull(def.intervalMs)
        assertNull(def.calendarTime)
    }

    @Test fun editedInterval() {
        val def = editedTrigger(
            draft(repeat = PlanRepeat.Interval, intervalMinutes = "30"), null, "n1", "c1", nowMs,
        )
        assertEquals(1_800_000L, def.intervalMs)
    }

    @Test fun editedDailyMultipleClocks() {
        val def = editedTrigger(
            draft(repeat = PlanRepeat.Daily, clock = "18:00, 09:00"), null, "n1", "c1", nowMs,
        )
        assertEquals("09:00", def.calendarTime)
        assertEquals(listOf("09:00", "18:00"), def.calendarTimes)
        assertEquals("UTC", def.calendarZone)
        assertEquals(emptyList<Int>(), def.calendarDays)
        assertEquals(ms("2026-12-14T09:00:00Z"), def.nextAtMs)
    }

    @Test fun editedWeekly() {
        val def = editedTrigger(
            draft(repeat = PlanRepeat.Weekly, clock = "09:00", weekdays = setOf(4, 2)), null, "n1", "c1", nowMs,
        )
        assertEquals(listOf(2, 4), def.calendarDays)
        assertEquals(ms("2026-12-15T09:00:00Z"), def.nextAtMs)
    }

    @Test fun editedReminderAndDeepSeekWindow() {
        val reminder = editedTrigger(draft(reminder = true, content = "water plants"), null, "n1", "c1", nowMs)
        assertEquals("water plants", reminder.reminderText)
        assertTrue(reminder.executionWindows.isEmpty())

        val offPeak = editedTrigger(
            draft(executionWindow = PlanExecutionWindow.DeepSeekOffPeak), null, "n1", "c1", nowMs,
        )
        assertEquals("UTC", offPeak.executionWindowZone)
        assertEquals(DEEPSEEK_OFF_PEAK_WINDOWS, offPeak.executionWindows)
    }

    @Test fun editedValidPreauthorizedCallNumber() {
        val def = editedTrigger(
            draft(preauthorizedCallNumber = "+1 (555) 010-2030"), null, "n1", "c1", nowMs,
        )
        assertEquals("+15550102030", def.preauthorizedCallNumber)
    }

    // ---- editedTrigger validation ----

    @Test fun validationReasons() {
        assertEquals(PlanValidation.MissingContent, reason {
            editedTrigger(draft(content = "   "), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.ContentTooLong, reason {
            editedTrigger(draft(content = "x".repeat(4001)), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.ReminderWithCondition, reason {
            editedTrigger(draft(reminder = true, condition = "when raining"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidZone, reason {
            editedTrigger(draft(zone = "Not/AZone"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.TimeNotFuture, reason {
            editedTrigger(draft(firstAt = "2026-12-14 07:00"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidFirstTime, reason {
            editedTrigger(draft(firstAt = "junk"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidInterval, reason {
            editedTrigger(draft(repeat = PlanRepeat.Interval, intervalMinutes = "0"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidInterval, reason {
            editedTrigger(draft(repeat = PlanRepeat.Interval, intervalMinutes = "abc"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidClock, reason {
            editedTrigger(draft(repeat = PlanRepeat.Daily, clock = "25:00"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidWeekdays, reason {
            editedTrigger(draft(repeat = PlanRepeat.Weekly), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidCooldown, reason {
            editedTrigger(draft(condition = "cond", cooldownMinutes = "0"), null, "n1", "c1", nowMs)
        })
        assertEquals(PlanValidation.InvalidCallNumber, reason {
            editedTrigger(draft(preauthorizedCallNumber = "abc"), null, "n1", "c1", nowMs)
        })
    }

    // ---- toPlanDraft mapping ----

    @Test fun toPlanDraftIntervalMapping() {
        val def = TriggerDefinition(
            id = "t1", threadId = "c1", goal = "check prices", nextAtMs = ms("2026-12-20T09:00:00Z"),
            intervalMs = 1_800_000, cooldownMs = 600_000,
            notifyWhen = ConditionNotify.EachTimeMet, enabled = false, idleOnly = true,
            conditionGoal = "price dropped",
        )
        val d = def.toPlanDraft()
        assertEquals(PlanRepeat.Interval, d.repeat)
        assertEquals("30", d.intervalMinutes)
        assertEquals("10", d.cooldownMinutes)
        assertEquals(ConditionNotify.EachTimeMet, d.notifyWhen)
        assertEquals(false, d.enabled)
        assertTrue(d.whenIdle)
        assertEquals("price dropped", d.condition)
        assertEquals("check prices", d.content)
    }

    @Test fun toPlanDraftWeeklyAndDeepSeekMapping() {
        val weekly = TriggerDefinition(
            id = "t1", threadId = "c1", goal = "standup", nextAtMs = ms("2026-12-15T09:00:00Z"),
            calendarTime = "09:00", calendarZone = "UTC", calendarDays = listOf(2, 4),
        )
        val wd = weekly.toPlanDraft()
        assertEquals(PlanRepeat.Weekly, wd.repeat)
        assertEquals("UTC", wd.zone)
        assertEquals(setOf(2, 4), wd.weekdays)
        assertEquals("09:00", wd.clock)

        val offPeak = TriggerDefinition(
            id = "t2", threadId = "c1", goal = "cheap run", nextAtMs = ms("2026-12-20T09:00:00Z"),
            executionWindowZone = "UTC", executionWindows = DEEPSEEK_OFF_PEAK_WINDOWS,
        )
        assertEquals(PlanExecutionWindow.DeepSeekOffPeak, offPeak.toPlanDraft().executionWindow)
    }
}
