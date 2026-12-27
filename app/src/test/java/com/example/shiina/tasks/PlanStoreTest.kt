package com.example.shiina.tasks

import com.example.shiina.core.trigger.TriggerDefinition
import com.example.shiina.core.trigger.TriggerWindow
import com.example.shiina.core.trigger.TriggerWindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure half of [PlanStore] (P181–P188): the [Plan] view,
 * overdue/catch-up maths, the "when" label and window-derived history.
 *
 * [PlanStore] file I/O needs an Android `Context`, so persistence is not
 * exercised here; [TriggerDefinition] is the serializable core type and is
 * constructed directly. `planWhenLabel` calendar/daily strings are asserted
 * only where they do not depend on the JVM default time zone: the paused
 * and overdue branches, and the interval/once lines that carry the
 * formatted clock (asserted structurally).
 */
class PlanStoreTest {

    private fun definition(
        enabled: Boolean = true,
        nextAtMs: Long = 1_700_000_000_000L,
        intervalMs: Long? = null,
        calendarTime: String? = null,
        calendarZone: String? = null,
        calendarDays: List<Int> = emptyList(),
        reminderText: String? = null,
        catchUpPolicyId: String? = null,
    ) = TriggerDefinition(
        id = "plan-1",
        threadId = "thread-1",
        goal = "Water the plants",
        nextAtMs = nextAtMs,
        intervalMs = intervalMs,
        enabled = enabled,
        reminderText = reminderText,
        calendarTime = calendarTime,
        calendarZone = calendarZone,
        calendarDays = calendarDays,
        catchUpPolicyId = catchUpPolicyId,
    )

    private fun plan(def: TriggerDefinition, history: List<PlanRunRecord> = emptyList()) =
        Plan(def, history)

    // ------------------------------------------------------------- Plan view

    @Test
    fun planViewExposesIdTitleAndWhat() {
        val plain = plan(definition())
        assertEquals("plan-1", plain.id)
        assertEquals("Water the plants", plain.title)
        assertEquals("Water the plants", plain.what)
        assertTrue(plain.isEnabled)
        assertEquals(1_700_000_000_000L, plain.nextRunMs)
        assertEquals(null, plain.lastResult)
    }

    @Test
    fun reminderTextWinsAsTheRowTitle() {
        val p = plan(definition(reminderText = "Call Ana back"))
        assertEquals("Call Ana back", p.title)
        assertEquals("Water the plants", p.what)
        val blankReminder = plan(definition(reminderText = ""))
        // Empty string is non-null, so the (empty) reminder is the title by
        // the Elvis rule in Plan.title — locked in here as current behaviour.
        assertEquals("", blankReminder.title)
    }

    @Test
    fun oneTimeRequiresNoIntervalAndNoCalendarSlot() {
        assertTrue(plan(definition()).isOneTime)
        assertFalse(plan(definition(intervalMs = 3_600_000L)).isOneTime)
        assertFalse(
            plan(definition(calendarTime = "09:00", calendarZone = "UTC")).isOneTime,
        )
    }

    @Test
    fun groupIsDisabledThenOneTimeThenEnabled() {
        assertEquals(PlanGroup.Disabled, plan(definition(enabled = false)).group)
        assertEquals(PlanGroup.OneTime, plan(definition()).group)
        assertEquals(PlanGroup.Enabled, plan(definition(intervalMs = 60_000L)).group)
        assertEquals(
            PlanGroup.Enabled,
            plan(definition(calendarTime = "09:00", calendarZone = "UTC")).group,
        )
        // Disabled wins even for a repeating plan.
        assertEquals(
            PlanGroup.Disabled,
            plan(definition(enabled = false, intervalMs = 60_000L)).group,
        )
    }

    @Test
    fun lastResultIsTheNewestStoredHistoryEntry() {
        val older = PlanRunRecord(atMs = 100L, status = "delivered")
        val newer = PlanRunRecord(atMs = 200L, status = "failed", summary = "boom")
        val p = Plan(definition(), listOf(newer, older))
        assertEquals(newer, p.lastResult)
    }

    // ----------------------------------------------------------- due state

    @Test
    fun futurePlanIsScheduledNotOverdue() {
        val due = planDueState(plan(definition(nextAtMs = 5_000L)), nowMs = 4_999L)
        assertFalse(due.overdue)
        assertEquals(0L, due.overdueByMs)
        assertEquals(0L, due.missedSlots)
        assertEquals("Scheduled", due.label)
    }

    @Test
    fun disabledPlanIsPausedEvenWhenPastDue() {
        val due = planDueState(plan(definition(enabled = false, nextAtMs = 1_000L)), nowMs = 9_000L)
        assertFalse(due.overdue)
        assertEquals("Paused", due.label)
    }

    @Test
    fun intervalPlanCountsMissedSlotsAndLabelsCatchUpOnce() {
        val now = 1_000_000L + 10 * 60_000L
        val due = planDueState(
            plan(definition(nextAtMs = 1_000_000L, intervalMs = 60_000L)),
            nowMs = now,
        )
        assertTrue(due.overdue)
        assertEquals(600_000L, due.overdueByMs)
        // IMP-183: slots at +0..+10 intervals are all <= now: 11 missed.
        assertEquals(11L, due.missedSlots)
        assertEquals("Overdue — 11 missed · will catch up once", due.label)
    }

    @Test
    fun overdueLabelFollowsCatchUpPolicy() {
        val now = 1_000_000L + 10 * 60_000L
        val skip = planDueState(
            plan(definition(nextAtMs = 1_000_000L, intervalMs = 60_000L, catchUpPolicyId = "skip")),
            nowMs = now,
        )
        assertEquals("Overdue — 11 missed · will be skipped", skip.label)
        val each = planDueState(
            plan(definition(nextAtMs = 1_000_000L, intervalMs = 60_000L, catchUpPolicyId = "each")),
            nowMs = now,
        )
        assertEquals("Overdue — 11 missed · will run each missed", each.label)
    }

    @Test
    fun intervalPlanLessThanOneIntervalLateIsDueNow() {
        val due = planDueState(
            plan(definition(nextAtMs = 1_000_000L, intervalMs = 3_600_000L)),
            nowMs = 1_030_000L,
        )
        assertTrue(due.overdue)
        // IMP-183: the stored slot itself is missed (1), even though no
        // full interval elapsed; still the "Due now" plain label.
        assertEquals(1L, due.missedSlots)
        assertEquals("Due now", due.label)
    }

    @Test
    fun oneTimePlanOverdueByMinutesGetsAMinuteLabel() {
        val due = planDueState(plan(definition(nextAtMs = 1_000_000L)), nowMs = 1_000_000L + 5 * 60_000L)
        assertTrue(due.overdue)
        // IMP-183: one missed slot, reported as minutes like before.
        assertEquals(1L, due.missedSlots)
        assertEquals("Overdue by 5 min", due.label)
    }

    @Test
    fun oneShotSkipLabelSaysItWillBeSkippedNotDueNow() {
        // IMP-183: a one-shot SKIP_MISSED plan overdue by minutes must say
        // it will be skipped (skipMissedAdvance disables it on wake),
        // never the misleading "Due now" / "Overdue by N min".
        val due = planDueState(
            plan(definition(nextAtMs = 1_000_000L, catchUpPolicyId = "skip")),
            nowMs = 1_000_000L + 5 * 60_000L,
        )
        assertTrue(due.overdue)
        assertEquals(1L, due.missedSlots)
        assertEquals("Overdue — 1 missed · will be skipped", due.label)
    }

    @Test
    fun calendarPlanReportsOneMissedSlotInsideTwoHours() {
        val due = planDueState(
            plan(definition(nextAtMs = 1_000_000L, calendarTime = "09:00", calendarZone = "UTC")),
            nowMs = 1_000_000L + 2 * 3_600_000L,
        )
        assertTrue(due.overdue)
        assertEquals(1L, due.missedSlots)
        assertEquals("Overdue — 1 missed · will catch up once", due.label)
    }

    @Test
    fun calendarPlanCountsEveryMissedDay() {
        // Daily 09:00 UTC, nextAt Monday 09:00, now Thursday 10:00 UTC:
        // Mon/Tue/Wed/Thu 09:00 slots are all missed (4).
        val mon = java.time.Instant.parse("2026-01-05T09:00:00Z").toEpochMilli()
        val thu = java.time.Instant.parse("2026-01-08T10:00:00Z").toEpochMilli()
        val due = planDueState(
            plan(definition(nextAtMs = mon, calendarTime = "09:00", calendarZone = "UTC")),
            nowMs = thu,
        )
        assertTrue(due.overdue)
        assertEquals(4L, due.missedSlots)
        assertEquals("Overdue — 4 missed · will catch up once", due.label)
    }

    // ------------------------------------------------------------ when line

    @Test
    fun whenLabelForPausedPlanIsZoneIndependent() {
        // nextAtMs <= 0 renders "—" in every zone, so this is exact.
        val label = planWhenLabel(plan(definition(enabled = false, nextAtMs = 0L)), nowMs = 0L)
        assertEquals("Paused · was —", label)
    }

    @Test
    fun whenLabelOverdueUsesTheDueLabel() {
        val label = planWhenLabel(
            plan(definition(nextAtMs = 1_000_000L, intervalMs = 60_000L)),
            nowMs = 1_000_000L + 3 * 60_000L,
        )
        assertEquals("Overdue — 4 missed · will catch up once", label)
    }

    @Test
    fun whenLabelForIntervalAndOncePlansCarriesTheFormattedClock() {
        val every = planWhenLabel(
            plan(definition(nextAtMs = 9_000_000L, intervalMs = 90 * 60_000L, calendarZone = "UTC")),
            nowMs = 0L,
        )
        assertTrue(every.startsWith("Every 90 min · next "))
        val once = planWhenLabel(plan(definition(nextAtMs = 9_000_000L)), nowMs = 0L)
        assertTrue(once.startsWith("Once · "))
    }

    @Test
    fun weekdayShortCoversMondayToSunday() {
        assertEquals("Mon", weekdayShort(1))
        assertEquals("Tue", weekdayShort(2))
        assertEquals("Wed", weekdayShort(3))
        assertEquals("Thu", weekdayShort(4))
        assertEquals("Fri", weekdayShort(5))
        assertEquals("Sat", weekdayShort(6))
        assertEquals("Sun", weekdayShort(7))
        assertEquals("?0", weekdayShort(0))
        assertEquals("?8", weekdayShort(8))
    }

    @Test
    fun formatPlanTimeRendersNothingForNonPositiveInstants() {
        assertEquals("—", formatPlanTime(0L, "UTC"))
        assertEquals("—", formatPlanTime(-1L, "UTC"))
    }

    @Test
    fun formatPlanTimeHonoursAnExplicitZone() {
        // 1_700_000_000_000 ms = 2023-11-14T22:13:20Z.
        assertEquals("2023-11-14 22:13", formatPlanTime(1_700_000_000_000L, "UTC"))
        assertEquals("2023-11-15 06:13", formatPlanTime(1_700_000_000_000L, "Asia/Manila"))
    }

    @Test
    fun formatPlanTimeFallsBackToTheSystemZoneForBadZoneIds() {
        // A bogus zone id must not throw; the system-zone rendering is used.
        val rendered = formatPlanTime(1_700_000_000_000L, "Not/AZone")
        assertEquals(16, rendered.length)
    }

    // ------------------------------------------------------- window history

    @Test
    fun historyFromWindowsIsNewestFirstCappedAndLowercased() {
        val windows = (1..12).map { i ->
            TriggerWindow(
                triggerId = "plan-1",
                dueAtMs = i * 100L,
                claimedAtMs = i * 100L,
                state = TriggerWindowState.Delivered,
                reason = "reason-$i",
            )
        } + TriggerWindow(
            triggerId = "other-plan",
            dueAtMs = 99_999L,
            claimedAtMs = 99_999L,
            state = TriggerWindowState.Failed,
            reason = "not mine",
        )
        val history = PlanStore.historyFromWindows(windows, "plan-1")
        assertEquals(10, history.size)
        assertEquals(1_200L, history.first().atMs)
        assertEquals("delivered", history.first().status)
        assertEquals("reason-12", history.first().summary)
        assertEquals("plan-1:1200", history.first().windowKey)
        assertTrue(history.none { it.status == "failed" })
    }

    @Test
    fun historyFromWindowsIsEmptyForAnUnknownPlan() {
        assertTrue(PlanStore.historyFromWindows(emptyList(), "plan-1").isEmpty())
    }

    @Test
    fun historyFromWindowsKeepsNullReasonAsEmptySummary() {
        val windows = listOf(
            TriggerWindow("plan-1", dueAtMs = 5L, claimedAtMs = 5L, state = TriggerWindowState.Skipped),
        )
        val history = PlanStore.historyFromWindows(windows, "plan-1")
        assertEquals("", history.single().summary)
        assertEquals("skipped", history.single().status)
    }
}
