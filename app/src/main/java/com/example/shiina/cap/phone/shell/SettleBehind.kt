package com.example.shiina.cap.phone.shell

/**
 * Tasks moved behind the main screen at teardown: wait until they truly retreat out of the user's sight (pure logic, no system APIs, unit-tested directly).
 *
 * After moving, the system plays a TO_BACK transition (during which TaskInfo.isVisible stays true, so one visible reading must not count as failure):
 * look every [POLL_MS]; settle once all are invisible; every [REORDER_EVERY_MS] re-send still-visible ones to the very back;
 * anything still visible at [TIMEOUT_MS] must not remain in front of the user and goes to the fallback ([Plan.Done.fallback]): move it back to Shiina's display and close it with that display, or close it directly if it cannot move back
 * (the same route as a task that became audible after moving), recorded as not kept. Tasks no longer on the main screen (taken by another task, or already closed) are left alone and do not count as kept.
 */
object SettleBehind {
    const val TIMEOUT_MS = 2_000L
    const val REORDER_EVERY_MS = 750L
    const val POLL_MS = 100L

    /** A moved task's current state: [onMain] still on the main screen; [visible] visible on the main screen (when isVisible is unreadable the caller supplies 'is it the main screen's top'). */
    data class Seen(val id: Int, val onMain: Boolean, val visible: Boolean)

    sealed interface Plan {
        /** Still transitioning: [reorder] lists this round's tasks to re-send to the back (may be empty); [gone] is no longer followed; look again after [POLL_MS]. */
        data class Wait(val reorder: Set<Int>, val gone: Set<Int>) : Plan

        /** Settled: [kept] stays behind the main screen; [fallback] timed out still visible and takes the fallback; [gone] no longer on the main screen. */
        data class Done(val kept: Set<Int>, val fallback: Set<Int>, val gone: Set<Int>) : Plan
    }

    /**
     * What to do this round. [moved] is the tasks still followed, [seen] their current states (unlisted ones count as gone from the main screen),
     * [elapsedMs] how long since waiting began, [sinceReorderMs] how long since the last re-send to the back (null when never re-sent).
     */
    fun plan(moved: Set<Int>, seen: List<Seen>, elapsedMs: Long, sinceReorderMs: Long?): Plan {
        val byId = seen.associateBy { it.id }
        val gone = moved.filterTo(LinkedHashSet()) { byId[it]?.onMain != true }
        val front = moved.filterTo(LinkedHashSet()) { byId[it]?.let { s -> s.onMain && s.visible } == true }
        val behind = moved - gone - front
        if (front.isEmpty()) return Plan.Done(behind, emptySet(), gone)
        if (elapsedMs >= TIMEOUT_MS) return Plan.Done(behind, front, gone)
        val due = sinceReorderMs == null || sinceReorderMs >= REORDER_EVERY_MS
        return Plan.Wait(if (due) front else emptySet(), gone)
    }

    /**
     * After waiting, decide once more back under the lock (waiting holds no lock, so tasks may have been taken meanwhile). [moved] is everything that was moved,
     * [fallback] those still visible at timeout, [seen] the main screen's current state: ones no longer on the main screen no longer count as kept; the fallback applies only to the timed-out ones still visible now;
     * ones that had retreated behind but are visible again now were opened by the user themselves and stay untouched.
     */
    fun closeOut(moved: Set<Int>, fallback: Set<Int>, seen: List<Seen>): Plan.Done {
        val byId = seen.associateBy { it.id }
        val gone = moved.filterTo(LinkedHashSet()) { byId[it]?.onMain != true }
        val front = (fallback intersect moved).filterTo(LinkedHashSet()) { byId[it]?.let { s -> s.onMain && s.visible } == true }
        return Plan.Done(moved - gone - front, front, gone)
    }
}
