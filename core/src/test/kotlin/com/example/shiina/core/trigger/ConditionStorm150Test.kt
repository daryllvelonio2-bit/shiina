package com.example.shiina.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-150 core semantics the app alarm path relies on:
 * - a busy `idleOnly` plan re-arms at now + [TriggerEngine]'s idle-retry
 *   (60s default) instead of a past-due time — the app floors every arm
 *   at now+60s, so a single retry alarm is expected, never a 0ms loop;
 * - a conditional plan whose check reports not-met does not fire:
 *   [TriggerDefinition.afterCheck] keeps `fire=false` and records
 *   [CONDITION_NOT_MET]; a met first check fires once, a repeat met
 *   check does not (BecomesMet).
 */
class ConditionStorm150Test {

    private fun idleOnly(nextAtMs: Long = 1_000) = TriggerDefinition(
        id = "idle", threadId = "c1", goal = "g", nextAtMs = nextAtMs, idleOnly = true,
    )

    private fun conditional(nextAtMs: Long = 1_000) = TriggerDefinition(
        id = "cond", threadId = "c1", goal = "g", nextAtMs = nextAtMs,
        conditionGoal = "price below 100",
    )

    @Test fun busyIdleOnlyRearmsOneRetryNotPastDue() {
        val store = MemoryTriggerStore()
        store.upsert(idleOnly())
        val armed = mutableListOf<Long?>()
        val engine = TriggerEngine(
            store = store,
            scheduleAlarm = { armed += it },
            isIdle = { false },
            dispatch = { _, _ -> error("busy idleOnly must not dispatch") },
        )
        engine.rearm(nowMs = 5_000)
        // Single retry arm at now + 60s idle retry; never <= now.
        assertEquals(listOf(65_000L), armed)
    }

    @Test fun idleIdleOnlyArmsAtDueTime() {
        val store = MemoryTriggerStore()
        store.upsert(idleOnly(nextAtMs = 100_000))
        val armed = mutableListOf<Long?>()
        val engine = TriggerEngine(
            store = store,
            scheduleAlarm = { armed += it },
            isIdle = { true },
            dispatch = { _, _ -> },
        )
        engine.rearm(nowMs = 5_000)
        assertEquals(listOf(100_000L), armed)
    }

    @Test fun busyIdleOnlyFireClaimsNothingAndRearmsRetry() {
        val store = MemoryTriggerStore()
        store.upsert(idleOnly())
        val armed = mutableListOf<Long?>()
        val dispatched = mutableListOf<String>()
        val engine = TriggerEngine(
            store = store,
            scheduleAlarm = { armed += it },
            isIdle = { false },
            dispatch = { def, _ -> dispatched += def.id },
        )
        engine.fire(nowMs = 5_000)
        assertTrue(dispatched.isEmpty())
        assertEquals(listOf(65_000L), armed)
    }

    @Test fun conditionNotMetDoesNotFireAndRecordsReason() {
        val def = conditional()
        val decision = def.afterCheck(
            ConditionOutcome.Checked(met = false, evidence = "still 120", value = "120"),
            nowMs = 2_000,
        )
        assertFalse(decision.fire)
        assertEquals(CONDITION_NOT_MET, decision.reason)
        assertEquals(false, decision.next.lastConditionMet)
        assertEquals("120", decision.next.lastValue)
    }

    @Test fun conditionMetFiresOnceThenBecomesMetStaysQuiet() {
        val def = conditional()
        val first = def.afterCheck(
            ConditionOutcome.Checked(met = true, evidence = "now 99", value = "99"),
            nowMs = 2_000,
        )
        assertTrue(first.fire)
        assertEquals(true, first.next.lastConditionMet)
        assertEquals("99", first.next.baselineValue)

        val repeat = first.next.afterCheck(
            ConditionOutcome.Checked(met = true, evidence = "still 99", value = "99"),
            nowMs = 3_000,
        )
        assertFalse(repeat.fire)
        assertEquals(CONDITION_UNCHANGED, repeat.reason)
    }

    @Test fun conditionErrorIsNeverNotMet() {
        // An unreadable/failed check surfaces as Error, not Checked(false):
        // the app must not treat it as "condition unmet" (nor fire).
        val outcome = ConditionOutcome.parse("not json at all")
        assertTrue(outcome is ConditionOutcome.Error)
    }

    @Test fun rezoneMovesCalendarZoneAndRearms() {
        val store = MemoryTriggerStore()
        store.upsert(
            TriggerDefinition(
                id = "cal", threadId = "c1", goal = "g", nextAtMs = 1_000,
                calendarTime = "09:00", calendarZone = "Asia/Manila",
            ),
        )
        val armed = mutableListOf<Long?>()
        val engine = TriggerEngine(
            store = store,
            scheduleAlarm = { armed += it },
            dispatch = { _, _ -> },
        )
        engine.rezone(nowMs = 1_000, fromZone = "Asia/Manila", toZone = java.time.ZoneId.of("America/New_York"))
        val moved = store.get("cal")!!
        assertEquals("America/New_York", moved.calendarZone)
        assertTrue(armed.isNotEmpty())
        assertTrue(armed.single()!! > 1_000L)
    }
}
