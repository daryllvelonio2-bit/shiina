package com.example.shiina.core.safety.guard

/**
 * Operation-guard decision rules. Every rule looks at the same facts: what action was done and on which target (the two together form the action signature [actionSignature]),
 * the action's actual effect, and which state the UI reached afterwards; [OperationGuards] keeps the counts from these facts, and this file only turns counts into the level to give. Pure functions.
 *
 * When walking into a dead end, warn first (nudge): say where it is stuck, and offer three ways out (take an obviously different route, ask the user, hand over what exists and say what is missing).
 * Only the last level of each ladder stops; it is just the final safety net, its threshold far beyond the warnings; the few looping rules are capped by this task's step budget (see [lateStop]):
 *
 * | Signal | Warn | Stop (safety net) |
 * |---|---|---|
 * | Same action + same target repeated (within the last [LOOP_WINDOW]) | 3, 6 | 12 |
 * | Same, diagnostic screen-reading tools (counted per tool) | 6, 9 | 15 |
 * | Action had no effect (effect no_effect, or the UI unchanged afterwards), consecutive | 3, 6, 9 | 12 |
 * | Re-read with nothing new while the page was unchanged | 5, 8 | 12 |
 * | Consecutive failures (ways out attached from the 4th) | 2, 4 | 8 |
 * | Unrecoverable failure | 1 | 3 |
 * | Returned to the same state (looping is covered by the loop rule, not repeated here) | 3, 6 | 1/4 of step budget (at least 10) |
 * | Looping among two or three states (whole rounds) | 3, 4 | 1/5 of step budget (at least 6) |
 * | N consecutive actions never reached any new state | 8, 16 | 1/2 of step budget (at least 24) |
 *
 * When the task's step budget is unknown, compute from [DEFAULT_BUDGET].
 */
internal object GuardRules {
    /** Which level of its ladder a count has reached: [threshold] is that level's threshold. */
    data class Rung(val threshold: Int, val severity: Severity)

    /** How many recent actions a repeated action looks back over. */
    const val LOOP_WINDOW = 16

    /** Steps assumed when the task's step budget is unknown. */
    const val DEFAULT_BUDGET = 60

    /** Ladder for repeated actions: warn, warn again, stop. Diagnostic screen-reading tools repeat often by nature, so their threshold is higher. */
    fun repeatLadder(diagnostic: Boolean): List<Int> = if (diagnostic) listOf(6, 9, 15) else listOf(3, 6, 12)

    /** Ladder for actions having no effect. */
    val NO_EFFECT_LADDER = listOf(3, 6, 9, 12)

    /** Ladder for re-reading an unchanged page. */
    val REREAD_LADDER = listOf(5, 8, 12)

    /** Ladder for consecutive failures; unrecoverable failures use [UNRECOVERABLE_LADDER] separately. */
    val FAILURE_LADDER = listOf(2, 4, 8)
    val UNRECOVERABLE_LADDER = listOf(1, 3)

    /** From this consecutive failure on, warnings carry ways out. */
    const val FAILURE_WAYS_OUT = 4

    /** At most this many states form one loop. */
    const val MAX_CYCLE = 3

    /** Ladder for returning to the same state ([budget] is the task's step budget). */
    fun sameStateLadder(budget: Int?) = listOf(3, 6, lateStop(budget, 4, 10))

    /** Ladder for looping (whole rounds). */
    fun cycleLadder(budget: Int?) = listOf(3, 4, lateStop(budget, 5, 6))

    /** Ladder for the count of consecutive actions that never reached a new state. */
    fun noNewStateLadder(budget: Int?) = listOf(8, 16, lateStop(budget, 2, 24))

    /** Safety-net threshold: 1/[divisor] of the step budget, at least [floor] (must sit far beyond the warnings). */
    fun lateStop(budget: Int?, divisor: Int, floor: Int): Int = maxOf(floor, (budget ?: DEFAULT_BUDGET) / divisor)

    /**
     * Which level of ladder [ladder] (ascending, last level stops) count [count] has reached. Null before the first level, or when this level (already warned to [warnedAt]) was already warned about;
     * at the top level with [canStop] it stops, otherwise it warns.
     */
    fun climb(count: Int, ladder: List<Int>, warnedAt: Int, canStop: Boolean): Rung? {
        val threshold = ladder.lastOrNull { count >= it } ?: return null
        if (threshold <= warnedAt) return null
        return Rung(threshold, if (threshold == ladder.last() && canStop) Severity.Stop else Severity.Warn)
    }

    /** The tail loops among [period] distinct states: [length] is the tail length matching one round, [rounds] how many whole rounds it walked. */
    data class Cycle(val period: Int, val length: Int) {
        val rounds: Int get() = length / period
    }

    /**
     * Whether the distinct states visited in sequence (adjacent ones differ) loop among 2-[MAX_CYCLE] states at the tail: A B A B is 2 rounds of 2,
     * A B C A B C is 2 rounds of 3. Null when not even one step repeats; when several round lengths fit, take the longest walked.
     */
    fun cycle(trail: List<Long>): Cycle? {
        var best: Cycle? = null
        for (p in 2..MAX_CYCLE) {
            if (trail.size < p + 1) continue
            if (trail.takeLast(p).toSet().size != p) continue
            var len = p
            var i = trail.size - 1
            while (i - p >= 0 && trail[i] == trail[i - p]) { len++; i-- }
            if (len > p && (best == null || len > best.length)) best = Cycle(p, len)
        }
        return best
    }

    /** The level to give for [consecutive] consecutive failures, [unrecoverable] of them unrecoverable; null when below every threshold. */
    fun failures(consecutive: Int, unrecoverable: Int): Severity? = when {
        consecutive >= FAILURE_LADDER.last() || unrecoverable >= UNRECOVERABLE_LADDER.last() -> Severity.Stop
        consecutive >= FAILURE_LADDER.first() || unrecoverable >= UNRECOVERABLE_LADDER.first() -> Severity.Warn
        else -> null
    }
}
