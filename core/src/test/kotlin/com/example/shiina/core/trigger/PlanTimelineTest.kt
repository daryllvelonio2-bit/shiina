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
}
