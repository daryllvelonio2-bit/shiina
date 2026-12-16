package com.example.shiina.core.screen.uistate

import kotlin.math.abs
import kotlin.random.Random

/**
 * Small incidental actions while dwelling (pure logic, never touches the page): while waiting to flip to the next page, people often nudge this page down a little and occasionally back up a little.
 * Only on a long enough dwell ([Limits.minWaitMs]); do 1-3 nudges ([Limits.count]), each scrolling a small slice of the viewport height ([Limits.stepFraction]),
 * mostly downward, occasionally ([Limits.upChance]) back up a little, but never back up more than was scrolled down; together at most [Limits.maxTotal] viewports,
 * and net movement at most [Limits.maxNet] viewports. Times fall inside the dwell, leaving a margin at both ends ([Limits.leadMs], [Limits.tailMs]).
 * Only scrolls the page; never moves the pointer, hovers, or taps.
 */
class IdleScroll(private val random: Random, val limits: Limits = Limits()) {
    /** Durations are in milliseconds, amounts in viewport heights. */
    data class Limits(
        val minWaitMs: Long = 3_000L,
        val count: IntRange = 1..3,
        val stepFraction: ClosedFloatingPointRange<Double> = 0.06..0.16,
        val upChance: Double = 0.25,
        val maxTotal: Double = 0.45,
        val maxNet: Double = 0.3,
        val leadMs: Long = 800L,
        val tailMs: Long = 1_200L,
        /** Minimum gap between two nudges. */
        val gapMs: Long = 700L,
    )

    /** One nudge: at [atMs] after the dwell starts, scroll [fraction] viewports (positive is downward). */
    data class Step(val atMs: Long, val fraction: Double)

    /** Which nudges to make during one [waitMs] dwell; empty when too short. */
    fun plan(waitMs: Long): List<Step> {
        val l = limits
        if (waitMs < l.minWaitMs) return emptyList()
        val room = waitMs - l.leadMs - l.tailMs
        if (room < 0) return emptyList()
        // How many nudges fit in the dwell (at least gapMs between two)
        val fits = (room / l.gapMs + 1).toInt()
        val n = random.nextInt(l.count.first, l.count.last + 1).coerceAtMost(fits).coerceAtLeast(1)
        var total = 0.0
        var net = 0.0
        val fractions = mutableListOf<Double>()
        repeat(n) { i ->
            val size = random.nextDouble(l.stepFraction.start, l.stepFraction.endInclusive)
            val up = i > 0 && net > 0 && random.nextDouble() < l.upChance
            val f = if (up) -minOf(size, net) else minOf(size, l.maxNet - net)
            if (abs(f) < MIN_STEP || total + abs(f) > l.maxTotal) return@repeat
            fractions += f
            total += abs(f)
            net += f
        }
        // Times: spread evenly over the usable span, then sorted, with no two closer than gapMs
        val times = MutableList(fractions.size) { l.leadMs + random.nextLong(0, room + 1) }.sorted().toMutableList()
        for (i in 1 until times.size) times[i] = maxOf(times[i], times[i - 1] + l.gapMs)
        return fractions.indices.mapNotNull { i -> times[i].takeIf { it <= waitMs - l.tailMs }?.let { Step(it, fractions[i]) } }
    }

    private companion object {
        /** A nudge smaller than this is skipped (scrolling that little is invisible). */
        const val MIN_STEP = 0.02
    }
}
