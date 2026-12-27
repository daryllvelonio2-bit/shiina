package com.example.shiina.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-183 pure-logic tests: timeline, catch-up counts, fire labels. */
class PlanTimelineTest {

    private fun def(
        id: String,
        nextAtMs: Long,
        intervalMs: Long? = null,
        enabled: Boolean = true,
        policy: CatchUpPolicy? = null,
    ) = TriggerDefinition(
        id = id,
        threadId = "local",
        goal = "goal-$id",
        nextAtMs = nextAtMs,
        intervalMs = intervalMs,
        enabled = enabled,
        catchUpPolicyId = policy?.id,
    )

    @Test fun timelineSortsEnabledSoonestFirstAndCountsOverdue() {
        val now = 1_000_000L
        val soon = def("soon", now + 200_000, intervalMs = 60_000)
        val later = def("later", now + 600_000, intervalMs = 60_000)
        val overdue = def("overdue", now - 130_000, intervalMs = 60_000)
        val paused = def("paused", now + 1_000, enabled = false)
        val timeline = plansTimeline(listOf(later, overdue, soon, paused), now, count = 2)
        // Overdue has the earliest upcoming (its next slot after now via upcoming()).
        assertEquals("overdue", timeline.first().definition.id)
        assertEquals(3L, timeline.first().overdueSlots)
        // Disabled last, single raw time, no overdue claim.
        assertEquals("paused", timeline.last().definition.id)
        assertEquals(0L, timeline.last().overdueSlots)
        // Soon entry carries its own next fires.
        assertTrue(timeline.any { it.definition.id == "soon" && it.upcomingMs.size == 2 })
    }

    @Test fun catchUpCountsFollowPolicy() {
        val now = 1_000_000L
        val overdue = def("o", now - 130_000, intervalMs = 60_000)
        // 2 full intervals past + current slot = 3 missed slots.
        assertEquals(1, catchUpRunCount(overdue, now, CatchUpPolicy.CATCH_UP_ONCE))
        assertEquals(0, catchUpRunCount(overdue, now, CatchUpPolicy.SKIP_MISSED))
        assertEquals(3, catchUpRunCount(overdue, now, CatchUpPolicy.RUN_EACH))
        // Replay is capped.
        val ancient = def("a", 0, intervalMs = 1_000)
        assertEquals(24, catchUpRunCount(ancient, now, CatchUpPolicy.RUN_EACH))
        // Not overdue / disabled: nothing to catch up.
        val future = def("f", now + 1, intervalMs = 60_000)
        assertEquals(0, catchUpRunCount(future, now, CatchUpPolicy.RUN_EACH))
        assertEquals(0, catchUpRunCount(overdue.copy(enabled = false), now, CatchUpPolicy.RUN_EACH))
        // One-shot overdue: each policy replays at most the single slot.
        val oneShot = def("one", now - 5, intervalMs = null)
        assertEquals(1, catchUpRunCount(oneShot, now, CatchUpPolicy.RUN_EACH))
    }

    @Test fun policyIdsRoundTrip() {
        for (p in CatchUpPolicy.entries) {
            assertEquals(p, CatchUpPolicy.fromId(p.id))
        }
        assertEquals(CatchUpPolicy.CATCH_UP_ONCE, CatchUpPolicy.fromId(null))
        assertEquals(CatchUpPolicy.CATCH_UP_ONCE, CatchUpPolicy.fromId("nonsense"))
    }

    @Test fun fireLabelsDistinguishTodayTomorrowAndLater() {
        val zone = java.time.ZoneId.of("UTC")
        val today = java.time.Instant.parse("2026-01-05T09:00:00Z").toEpochMilli()
        assertEquals("Today 09:00", planFireLabel(today, today, zone))
        val tomorrow = today + 86_400_000L
        assertEquals("Tomorrow 09:00", planFireLabel(tomorrow, today, zone))
        val later = today + 3 * 86_400_000L
        assertTrue(planFireLabel(later, today, zone).endsWith("09:00"))
    }

    @Test fun overdueCountsCalendarSlots() {
        val mon = java.time.Instant.parse("2026-01-05T09:00:00Z").toEpochMilli()
        val daily = def("daily", mon).copy(calendarTime = "09:00", calendarZone = "UTC")
        // Thu 10:00: Mon/Tue/Wed/Thu 09:00 = 4 missed.
        val thu = java.time.Instant.parse("2026-01-08T10:00:00Z").toEpochMilli()
        assertEquals(4L, overdueSlotCount(daily, thu))
        assertEquals(0L, overdueSlotCount(daily, mon - 1))
        // One-shot counts exactly its stored slot once due.
        assertEquals(1L, overdueSlotCount(def("one", mon), mon + 1))
    }

    @Test fun dryRunValidatesScheduleAndConditionWithoutFiring() = kotlinx.coroutines.runBlocking {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.Instant.parse("2026-01-05T08:00:00Z").toEpochMilli()
        val daily = def("d", now + 3_600_000, intervalMs = 86_400_000L)
            .copy(conditionGoal = "always true")
        var checks = 0
        val met = dryRunPlan(daily, now, zone, check = {
            checks++
            ConditionOutcome.Checked(met = true, evidence = "ok")
        })
        assertTrue(met.scheduleOk)
        assertEquals(5, met.upcomingMs.size)
        assertTrue(met.condition is ConditionOutcome.Checked)
        assertEquals(1, checks)
        // Not due yet, so wouldFireNow stays false even with a met condition.
        assertTrue(!met.wouldFireNow)
        // Due now + condition met on a fresh (never-met) plan fires.
        val dueNow = def("due", now).copy(conditionGoal = "always true")
        val would = dryRunPlan(dueNow, now, zone, check = {
            ConditionOutcome.Checked(met = true, evidence = "ok")
        })
        assertTrue(would.wouldFireNow)
        // Condition error never fires.
        val err = dryRunPlan(dueNow, now, zone, check = {
            ConditionOutcome.Error("boom")
        })
        assertTrue(!err.wouldFireNow)
        // Broken schedule fails validation and computes no fires.
        val broken = def("b", now + 1_000).copy(calendarTime = "09:00", calendarZone = "Mars/Nowhere", calendarDays = listOf(1, 2, 3, 4, 5, 6, 7))
        val bad = dryRunPlan(broken, now, zone, check = null)
        assertTrue(!bad.scheduleOk)
        assertTrue(bad.upcomingMs.isEmpty())
        // No condition: condition slot stays null, schedule still validated.
        val plain = dryRunPlan(daily.copy(conditionGoal = null), now, zone, check = null)
        assertTrue(plain.scheduleOk)
        assertTrue(plain.condition == null)
    }

    @Test fun missedSlotTimesListRealSlotsCapped() {
        val now = 1_000_000L
        // Interval: every 60s step from the stored slot, oldest first.
        val interval = def("i", now - 130_000, intervalMs = 60_000)
        assertEquals(
            listOf(now - 130_000, now - 70_000, now - 10_000),
            missedSlotTimes(interval, now),
        )
        // Cap matches catchUpRunCount's RUN_EACH ceiling (24).
        val ancient = def("a", 0, intervalMs = 1_000)
        assertEquals(24, missedSlotTimes(ancient, now).size)
        // Calendar: real daily slots.
        val mon = java.time.Instant.parse("2026-01-05T09:00:00Z").toEpochMilli()
        val daily = def("daily", mon).copy(calendarTime = "09:00", calendarZone = "UTC")
        val thu = java.time.Instant.parse("2026-01-08T10:00:00Z").toEpochMilli()
        assertEquals(
            listOf(
                java.time.Instant.parse("2026-01-05T09:00:00Z").toEpochMilli(),
                java.time.Instant.parse("2026-01-06T09:00:00Z").toEpochMilli(),
                java.time.Instant.parse("2026-01-07T09:00:00Z").toEpochMilli(),
                java.time.Instant.parse("2026-01-08T09:00:00Z").toEpochMilli(),
            ),
            missedSlotTimes(daily, thu),
        )
        // One-shot: exactly its stored slot. Future/disabled: none.
        assertEquals(listOf(mon), missedSlotTimes(def("one", mon), mon + 5))
        assertTrue(missedSlotTimes(def("f", now + 1, intervalMs = 60_000), now).isEmpty())
        assertTrue(missedSlotTimes(interval.copy(enabled = false), now).isEmpty())
    }

    @Test fun skipMissedAdvanceMovesRepeatingAndDisablesOneShot() {
        val now = 1_000_000L
        val skip = CatchUpPolicy.SKIP_MISSED
        // Repeating interval plan: advances to the next future slot.
        val interval = def("i", now - 130_000, intervalMs = 60_000, policy = skip)
        val nextInterval = skipMissedAdvance(interval, now)
        assertEquals(now + 50_000, nextInterval?.nextAtMs)
        assertEquals(true, nextInterval?.enabled)
        // Repeating calendar plan: advances to the next future day slot.
        val mon = java.time.Instant.parse("2026-01-05T09:00:00Z").toEpochMilli()
        val daily = def("daily", mon, policy = skip).copy(calendarTime = "09:00", calendarZone = "UTC")
        val thu = java.time.Instant.parse("2026-01-08T10:00:00Z").toEpochMilli()
        val nextDaily = skipMissedAdvance(daily, thu)
        assertEquals(java.time.Instant.parse("2026-01-09T09:00:00Z").toEpochMilli(), nextDaily?.nextAtMs)
        // One-shot: no future slot exists — disable, never run late.
        val oneShot = def("one", now - 5, policy = skip)
        val skipped = skipMissedAdvance(oneShot, now)
        assertEquals(false, skipped?.enabled)
        assertEquals(now - 5, skipped?.nextAtMs)
        // Nothing to skip: not overdue, disabled, or a non-skip policy.
        assertEquals(null, skipMissedAdvance(def("f", now + 1_000, policy = skip), now))
        assertEquals(null, skipMissedAdvance(interval.copy(enabled = false), now))
        assertEquals(null, skipMissedAdvance(def("o", now - 130_000, intervalMs = 60_000), now))
    }

    @Test fun dryRunSkipMissedNeverWouldFire() = kotlinx.coroutines.runBlocking {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.Instant.parse("2026-01-05T10:00:00Z").toEpochMilli()
        val mon9 = java.time.Instant.parse("2026-01-05T09:00:00Z").toEpochMilli()
        // Overdue SKIP_MISSED with a met condition: still never fires now.
        val skipDue = def("s", mon9, policy = CatchUpPolicy.SKIP_MISSED)
            .copy(conditionGoal = "always true")
        val dry = dryRunPlan(skipDue, now, zone, check = {
            ConditionOutcome.Checked(met = true, evidence = "ok")
        })
        assertTrue(dry.scheduleOk)
        assertTrue(!dry.wouldFireNow)
        // Same plan under RUN_EACH/CatchUpOnce would fire (condition met).
        val eachDue = skipDue.copy(catchUpPolicyId = CatchUpPolicy.RUN_EACH.id)
        val dryEach = dryRunPlan(eachDue, now, zone, check = {
            ConditionOutcome.Checked(met = true, evidence = "ok")
        })
        assertTrue(dryEach.wouldFireNow)
    }
}
