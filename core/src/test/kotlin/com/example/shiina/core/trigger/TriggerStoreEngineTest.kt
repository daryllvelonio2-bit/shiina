package com.example.shiina.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** P240: MemoryTriggerStore state transitions + TriggerEngine rearm/fire/setEnabled + pure schedule helpers. */
class TriggerStoreEngineTest {

    private fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private fun recurring(nextAtMs: Long = 1_000, intervalMs: Long = 10_000) = TriggerDefinition(
        id = "t1", threadId = "c1", goal = "check prices", nextAtMs = nextAtMs, intervalMs = intervalMs,
    )

    private fun oneShot(nextAtMs: Long = 5_000) = TriggerDefinition(
        id = "once", threadId = "c1", goal = "remind me", nextAtMs = nextAtMs,
    )

    private fun window(id: String, due: Long, claimed: Long = due, state: TriggerWindowState = TriggerWindowState.Claimed) =
        TriggerWindow(triggerId = id, dueAtMs = due, claimedAtMs = claimed, state = state)

    // ---- MemoryTriggerStore ----

    @Test fun claimDueRecurringAdvancesAndCountsMissed() {
        val store = MemoryTriggerStore()
        store.upsert(recurring())
        val claimed = store.claimDue(nowMs = 25_000)
        assertEquals(1, claimed.size)
        assertEquals(1_000L, claimed.single().dueAtMs)
        assertEquals(2L, claimed.single().missedIntervals)
        assertEquals(31_000L, store.get("t1")!!.nextAtMs)
        assertTrue(store.claimDue(nowMs = 25_000).isEmpty())
    }

    @Test fun claimDueOneShotDisablesAndDoesNotReclaim() {
        val store = MemoryTriggerStore()
        store.upsert(oneShot())
        val claimed = store.claimDue(nowMs = 5_000)
        assertEquals(listOf("once"), claimed.map { it.triggerId })
        assertFalse(store.get("once")!!.enabled)
        assertTrue(store.claimDue(nowMs = 6_000).isEmpty())
    }

    @Test fun claimDueSkipsDisabledAndNotYetDue() {
        val store = MemoryTriggerStore()
        store.upsert(oneShot().copy(id = "off", enabled = false))
        store.upsert(recurring(nextAtMs = 100_000))
        assertTrue(store.claimDue(nowMs = 50_000).isEmpty())
    }

    @Test fun claimNowDoesNotMoveScheduleAndBlocksSecondClaim() {
        val store = MemoryTriggerStore()
        store.upsert(recurring())
        val w = store.claimNow("t1", nowMs = 500)
        assertEquals(500L, w!!.dueAtMs)
        assertEquals(1_000L, store.get("t1")!!.nextAtMs)
        assertNull(store.claimNow("t1", nowMs = 600))
        assertNull(store.claimNow("missing", nowMs = 600))
    }

    @Test fun markTerminalStatesAreImmutable() {
        val store = MemoryTriggerStore()
        store.upsert(recurring())
        val w = store.claimNow("t1", nowMs = 500)!!
        assertTrue(store.mark(w.key, TriggerWindowState.Delivered))
        assertFalse(store.mark(w.key, TriggerWindowState.Failed))
        assertFalse(store.mark("bogus:key", TriggerWindowState.Delivered))
        assertEquals(TriggerWindowState.Delivered, store.windows().single().state)
    }

    @Test fun retireDeliveredOneShots() {
        val store = MemoryTriggerStore()
        store.upsert(oneShot())
        val w = store.claimDue(nowMs = 5_000).single()
        assertTrue(store.mark(w.key, TriggerWindowState.Delivered))
        store.retireDeliveredOneShots()
        assertNull(store.get("once"))
        assertTrue(store.windows().isEmpty())
    }

    @Test fun removeClearsTriggerAndLedger() {
        val store = MemoryTriggerStore()
        store.upsert(recurring())
        store.claimDue(nowMs = 1_500)
        store.remove("t1")
        assertNull(store.get("t1"))
        assertTrue(store.windows().isEmpty())
    }

    @Test fun editSkipsClaimedConditionWindow() {
        val store = MemoryTriggerStore()
        val cond = recurring().copy(conditionGoal = "price dropped")
        store.upsert(cond)
        store.claimDue(nowMs = 1_500)
        assertTrue(store.edit(cond.copy(goal = "edited goal")))
        val w = store.windows().single()
        assertEquals(TriggerWindowState.Skipped, w.state)
        assertEquals(CONDITION_PLAN_EDITED, w.reason)
        assertEquals("edited goal", store.get("t1")!!.goal)
        assertFalse(store.edit(cond.copy(id = "missing")))
    }

    @Test fun editPreservesOrDropsConditionHistory() {
        val store = MemoryTriggerStore()
        store.upsert(
            recurring().copy(
                conditionGoal = "cond", lastConditionMet = true,
                baselineValue = "b", baselineAtMs = 3, lastFiredAtMs = 42,
            ),
        )
        val stored = store.get("t1")!!
        assertTrue(store.edit(stored.copy(goal = "new goal")))
        val kept = store.get("t1")!!
        assertEquals(true, kept.lastConditionMet)
        assertEquals("b", kept.baselineValue)
        assertEquals(42L, kept.lastFiredAtMs)

        assertTrue(store.edit(kept.copy(conditionGoal = "other")))
        val dropped = store.get("t1")!!
        assertNull(dropped.lastConditionMet)
        assertNull(dropped.baselineValue)
        assertNull(dropped.lastFiredAtMs)
    }

    @Test fun snapshotRoundTrips() {
        val store = MemoryTriggerStore()
        store.upsert(recurring())
        store.claimDue(nowMs = 1_500)
        val reopened = MemoryTriggerStore(store.snapshot())
        assertEquals(store.get("t1"), reopened.get("t1"))
        assertEquals(store.windows(), reopened.windows())
    }

    @Test fun recentWindowsSortedByClaimedThenDue() {
        val snap = TriggerSnapshot(
            triggers = emptyList(),
            windows = listOf(
                window("t1", due = 100, claimed = 500), window("t1", due = 300, claimed = 400),
                window("t1", due = 200, claimed = 400), window("t2", due = 999, claimed = 999),
            ),
        )
        assertEquals(listOf(100L, 300L, 200L), snap.recentWindows("t1", 10).map { it.dueAtMs })
        assertEquals(listOf(100L), snap.recentWindows("t1", 1).map { it.dueAtMs })
    }

    // ---- TriggerEngine ----

    private fun engine(
        store: MemoryTriggerStore,
        dispatched: MutableList<String>,
        alarms: MutableList<Long?> = mutableListOf(),
        idle: () -> Boolean = { true },
    ) = TriggerEngine(
        store = store,
        scheduleAlarm = { alarms += it },
        isIdle = idle,
        dispatch = { def, _ -> dispatched += def.id },
    )

    @Test fun engineFireDispatchesAndMarksDispatched() {
        val store = MemoryTriggerStore()
        store.upsert(oneShot())
        val dispatched = mutableListOf<String>()
        engine(store, dispatched).fire(nowMs = 5_000)
        assertEquals(listOf("once"), dispatched)
        assertEquals(TriggerWindowState.Dispatched, store.windows().single().state)
    }

    @Test fun engineFireSkipsIdleOnlyWhenBusy() {
        val store = MemoryTriggerStore()
        store.upsert(recurring().copy(idleOnly = true))
        val dispatched = mutableListOf<String>()
        engine(store, dispatched, idle = { false }).fire(nowMs = 1_500)
        assertTrue(dispatched.isEmpty())
        assertTrue(store.windows().isEmpty())
    }

    @Test fun engineRearmMarksClaimedUnknownAfterRestart() {
        val store = MemoryTriggerStore()
        store.upsert(recurring())
        store.claimDue(nowMs = 1_500)
        engine(store, mutableListOf()).rearm(nowMs = 2_000)
        val w = store.windows().single()
        assertEquals(TriggerWindowState.Unknown, w.state)
        assertEquals("process restarted before dispatch confirmation", w.reason)
    }

    @Test fun engineSetEnabledRefusesSlotTakenOneShot() {
        val store = MemoryTriggerStore()
        store.upsert(oneShot())
        store.claimDue(nowMs = 5_000)
        val eng = engine(store, mutableListOf())
        assertFalse(eng.setEnabled("once", enabled = true, nowMs = 6_000))
        assertFalse(store.get("once")!!.enabled)
        assertFalse(eng.setEnabled("missing", enabled = true, nowMs = 6_000))
    }

    @Test fun engineSetEnabledPauseAndResume() {
        val store = MemoryTriggerStore()
        store.upsert(recurring(nextAtMs = 100_000))
        val alarms = mutableListOf<Long?>()
        val eng = engine(store, mutableListOf(), alarms)
        assertTrue(eng.setEnabled("t1", enabled = false, nowMs = 0))
        assertFalse(store.get("t1")!!.enabled)
        assertTrue(eng.setEnabled("t1", enabled = true, nowMs = 0))
        assertTrue(store.get("t1")!!.enabled)
        assertEquals(100_000L, alarms.last())
    }

    // ---- pure helpers ----

    @Test fun failureStreakCountsBackToDelivered() {
        val windows = listOf(
            window("t1", 100, state = TriggerWindowState.Failed),
            window("t1", 200, state = TriggerWindowState.Failed),
            window("t1", 300, state = TriggerWindowState.Delivered),
            window("t1", 400, state = TriggerWindowState.Failed),
            window("t1", 500, state = TriggerWindowState.Failed),
            window("t1", 600),
        )
        assertEquals(2, failureStreakBefore(windows, "t1:600"))
        assertEquals(0, failureStreakBefore(windows, "t1:999"))
        assertEquals(2, failureStreakBefore(windows, "t1:300"))
        assertEquals(0, failureStreakBefore(windows, "t1:100"))
    }

    @Test fun failureStreakSkipsIgnoredStates() {
        val windows = listOf(
            window("t1", 100, state = TriggerWindowState.Failed),
            window("t1", 200, state = TriggerWindowState.Skipped),
            window("t1", 300, state = TriggerWindowState.Failed),
            window("t1", 400),
        )
        assertEquals(2, failureStreakBefore(windows, "t1:400"))
    }

    @Test fun normalizedCalendarTimesDedupSortsAndRejectsSeconds() {
        assertEquals(listOf("09:00", "10:00"), normalizedCalendarTimes(listOf("10:00", "09:00", "10:00")))
        assertThrows(IllegalArgumentException::class.java) { normalizedCalendarTimes(listOf("09:00:30")) }
        assertThrows(IllegalArgumentException::class.java) { normalizedCalendarTimes(emptyList()) }
    }

    @Test fun nextCalendarAtWeeklyAndDaily() {
        // 2026-12-14 is Monday; strictly-after semantics.
        assertEquals(
            ms("2026-12-14T09:00:00Z"),
            nextCalendarAt("09:00", "UTC", listOf(1), ms("2026-12-14T08:00:00Z")),
        )
        assertEquals(
            ms("2026-12-21T09:00:00Z"),
            nextCalendarAt("09:00", "UTC", listOf(1), ms("2026-12-14T09:00:00Z")),
        )
        assertEquals(
            ms("2026-12-15T09:00:00Z"),
            nextCalendarAt(listOf("09:00"), "UTC", emptyList(), ms("2026-12-14T10:00:00Z")),
        )
        assertEquals(
            ms("2026-12-14T18:00:00Z"),
            nextCalendarAt(listOf("09:00", "18:00"), "UTC", emptyList(), ms("2026-12-14T10:00:00Z")),
        )
    }

    @Test fun upcomingIntervalOneShotAndZeroCount() {
        assertEquals(listOf(1_000L, 11_000L, 21_000L), upcoming(recurring(), afterMs = 0, count = 3))
        assertEquals(listOf(21_000L, 31_000L), upcoming(recurring(), afterMs = 15_000, count = 2))
        assertEquals(listOf(5_000L), upcoming(oneShot(), afterMs = 0, count = 3))
        assertEquals(emptyList<Long>(), upcoming(recurring(), afterMs = 0, count = 0))
    }

    @Test fun slotTakenAndCanToggle() {
        val taken = listOf(window("t1", 1_000))
        val disabled = recurring().copy(enabled = false)
        assertTrue(disabled.slotTaken(taken))
        assertFalse(disabled.canToggle(taken))
        assertFalse(disabled.slotTaken(emptyList()))
        assertTrue(disabled.canToggle(emptyList()))
        assertTrue(recurring().canToggle(taken))
    }

    @Test fun rescheduledToReplacesMovedClockAndReopensRanOneShot() {
        val monday9 = ms("2026-12-14T09:00:00Z")
        val cal = TriggerDefinition(
            id = "t1", threadId = "c1", goal = "standup", nextAtMs = monday9,
            calendarTime = "09:00", calendarZone = "UTC", calendarDays = listOf(1, 2, 3, 4, 5),
        )
        val moved = cal.rescheduledTo(ms("2026-12-14T10:30:00Z"), windows = emptyList())
        assertEquals("10:30", moved.calendarTime)
        assertEquals(ms("2026-12-14T10:30:00Z"), moved.nextAtMs)
        assertTrue(moved.enabled)

        val disabledRan = cal.copy(enabled = false)
        val reopened = disabledRan.rescheduledTo(
            ms("2026-12-14T10:30:00Z"),
            windows = listOf(window("t1", monday9)),
        )
        assertTrue(reopened.enabled)

        val stillDisabled = disabledRan.rescheduledTo(ms("2026-12-14T10:30:00Z"), windows = emptyList())
        assertFalse(stillDisabled.enabled)
    }

    @Test fun reopenedIfRanAndMoved() {
        val windows = listOf(window("t1", 1_000))
        val original = recurring().copy(enabled = false)
        val moved = original.copy(nextAtMs = 2_000)
        assertTrue(moved.reopenedIfRanAndMoved(original, windows).enabled)
        assertFalse(original.reopenedIfRanAndMoved(original, windows).enabled)
        assertFalse(moved.reopenedIfRanAndMoved(original, emptyList()).enabled)
    }

    @Test fun executionAtOrAfterHonorsWindowsAndReminders() {
        val plain = recurring()
        assertEquals(123L, plain.executionAtOrAfter(123L))

        val windowed = plain.copy(
            executionWindowZone = "UTC",
            executionWindows = listOf(ExecutionWindow(540, 1020, listOf(1, 2, 3, 4, 5))),
        )
        assertEquals(
            ms("2026-12-14T09:00:00Z"),
            windowed.executionAtOrAfter(ms("2026-12-14T08:00:00Z")),
        )

        val reminder = windowed.copy(reminderText = "hi")
        assertEquals(
            ms("2026-12-14T08:00:00Z"),
            reminder.executionAtOrAfter(ms("2026-12-14T08:00:00Z")),
        )
    }

    @Test fun definitionValidation() {
        assertThrows(IllegalArgumentException::class.java) {
            TriggerDefinition(id = " ", threadId = "c1", goal = "g", nextAtMs = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TriggerDefinition(id = "t", threadId = "c1", goal = "g", nextAtMs = 0, calendarTime = "09:00")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TriggerDefinition(id = "t", threadId = "c1", goal = "g", nextAtMs = -1)
        }
    }
}
