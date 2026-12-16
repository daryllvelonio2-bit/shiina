package com.example.shiina.core.cap.web.cdp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import com.example.shiina.core.screen.uistate.Pace
import kotlin.random.Random

/**
 * Cadence for DevTools mouse and keyboard: move along a small arc then press, hold a while then release, varying gaps between keys, wheel turning notch by notch.
 * Every duration and amplitude has bounds ([Limits]), so one action's total duration is bounded. [Instant] adds no pauses and no intermediate points
 * (the event sequence is as without cadence; tests and callers needing no cadence use it).
 */
class InputPacing(private val random: Random?, val limits: Limits = Limits()) {
    /**
     * Bounds. Durations in milliseconds, distances in CSS pixels.
     * [approachPx]: how far from the target to start moving when the pointer position is unknown; [bowFraction] / [maxBowPx]: the trajectory's maximum deviation from straight (relative / absolute);
     * [maxKeyedChars]: text longer than this goes to the input whole (like a paste) instead of key by key.
     */
    data class Limits(
        val moveSteps: IntRange = 4..9,
        val moveStepMs: LongRange = 8L..22L,
        val approachPx: IntRange = 60..180,
        val bowFraction: Double = 0.12,
        val maxBowPx: Double = 40.0,
        val dwellMs: LongRange = 40L..120L,
        val pressMs: LongRange = 50L..120L,
        val keyHoldMs: LongRange = 25L..70L,
        val keyGapMs: LongRange = 35L..120L,
        val modifierGapMs: LongRange = 15L..45L,
        val wheelNotchPx: Double = 53.0,
        val maxNotches: Int = 12,
        val wheelGapMs: LongRange = 25L..70L,
        val maxKeyedChars: Int = 30,
    )

    /** Cadenced (not [Instant]). */
    val paced: Boolean get() = random != null

    fun dwell(): Long = pick(limits.dwellMs)
    fun press(): Long = pick(limits.pressMs)
    fun keyHold(): Long = pick(limits.keyHoldMs)
    fun keyGap(): Long = pick(limits.keyGapMs)
    fun modifierGap(): Long = pick(limits.modifierGapMs)
    fun moveStep(): Long = pick(limits.moveStepMs)
    fun wheelGap(): Long = pick(limits.wheelGapMs)

    private fun pick(r: LongRange): Long = random?.let { Pace.pick(it, r) } ?: 0L

    /**
     * Start point when the pointer position is unknown: somewhere [Limits.approachPx] from the target (coordinates at least 0). With [Instant] it is the target itself.
     */
    fun origin(x: Double, y: Double): Pair<Double, Double> {
        val r = random ?: return x to y
        val dist = Pace.pick(r, limits.approachPx).toDouble()
        val angle = r.nextDouble(0.0, 2 * PI)
        return (x + dist * cos(angle)).coerceAtLeast(0.0) to (y + dist * sin(angle)).coerceAtLeast(0.0)
    }

    /**
     * Intermediate points from [from] to [to] (start excluded, last exactly the end): a quadratic Bezier arc, slow at both ends, fast in the middle.
     * With [Instant], or a distance under 3 pixels, only the end point.
     */
    fun path(from: Pair<Double, Double>, to: Pair<Double, Double>): List<Pair<Double, Double>> {
        val r = random ?: return listOf(to)
        val (x0, y0) = from
        val (x1, y1) = to
        val dist = hypot(x1 - x0, y1 - y0)
        if (dist < 3.0) return listOf(to)
        val n = Pace.pick(r, limits.moveSteps)
        val c = Pace.control(from, to, Pace.bow(r, dist, limits.bowFraction, limits.maxBowPx))
        return (1..n).map { i -> if (i == n) to else Pace.bezier(from, c, to, Pace.ease(i.toDouble() / n)) }
    }

    /**
     * Split scroll distance [distance] (positive is down) into wheel notches summing exactly to [distance]: each notch [Limits.wheelNotchPx],
     * the last notch the remainder; more than [Limits.maxNotches] notches become [Limits.maxNotches] equal parts instead (each larger, total duration therefore bounded).
     * With [Instant], scroll all at once. 0 is an empty list.
     */
    fun notches(distance: Double): List<Double> {
        if (distance == 0.0) return emptyList()
        if (random == null) return listOf(distance)
        val sign = if (distance < 0) -1.0 else 1.0
        val total = abs(distance)
        val count = ceil(total / limits.wheelNotchPx - 1e-9).toInt().coerceAtLeast(1)
        if (count > limits.maxNotches) return List(limits.maxNotches) { sign * total / limits.maxNotches }
        return List(count) { i -> sign * if (i < count - 1) limits.wheelNotchPx else total - limits.wheelNotchPx * (count - 1) }
    }

    companion object {
        /** No pauses, no intermediate points. */
        val Instant = InputPacing(null)

        /** Human-hand cadence; [random] may take a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = InputPacing(random, limits)
    }
}
