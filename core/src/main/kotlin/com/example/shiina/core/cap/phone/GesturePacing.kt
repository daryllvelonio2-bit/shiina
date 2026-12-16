package com.example.shiina.core.cap.phone

import com.example.shiina.core.screen.uistate.DOUBLE_TAP_GAP_MS
import com.example.shiina.core.screen.uistate.Pace
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Phone gesture pacing: a pause before the finger lands, varied tap press durations, landing slightly off the element center (always inside it),
 * swipes along a slight arc, accelerating then decelerating, with duration jittered around the given value. All durations and amplitudes are bounded ([Limits]), so one action's total time is bounded.
 * [Instant] adds no pauses, offsets, or arcs; durations match the old behavior (tap press [TAP_MS], double-tap gap [DOUBLE_TAP_GAP_MS], swipes straight at constant speed for the given duration).
 */
class GesturePacing(private val random: Random?, val limits: Limits = Limits()) {
    /**
     * Bounds. Durations are milliseconds, distances are pixels.
     * [approachMs]: pause before the finger lands; [pressMs]: single-tap press; [doublePressMs] / [doubleGapMs]: each double-tap press and the gap between taps
     * (the system needs 40-300 ms between double taps); [jitterFraction] / [maxJitterPx] / [minJitterSpanPx]: how far a tap on an element may deviate from center
     * at most this fraction of the element's width (height) and this many pixels, with no offset along a dimension narrower than [minJitterSpanPx]; [pointJitterPx]: offset for coordinate taps;
     * [durationJitter]: relative swipe-duration jitter; [holdStretch]: an in-place press (start/end nearly coincident, e.g. long press) only lengthens, never shortens, by at most this fraction;
     * [stillPx]: start/end closer than this counts as in-place; [bowFraction] / [maxBowPx]: maximum deviation of the arc from the straight line;
     * [sampleMs]: time between adjacent points while moving; [maxPoints]: maximum points in one stroke;
     * [dragMs]: swipes at least this long count as slow drags, decelerating to a stop with no fling on release; shorter ones count as fast swipes ending at [flingEndSpeed]x the average speed
     * (matching the old constant-speed release velocity, so scroll distance is unchanged).
     */
    data class Limits(
        val approachMs: LongRange = 30L..120L,
        val pressMs: LongRange = 50L..120L,
        val doublePressMs: LongRange = 40L..90L,
        val doubleGapMs: LongRange = 80L..140L,
        val jitterFraction: Double = 0.2,
        val maxJitterPx: Int = 12,
        val minJitterSpanPx: Int = 24,
        val pointJitterPx: Int = 3,
        val durationJitter: Double = 0.08,
        val holdStretch: Double = 0.12,
        val stillPx: Double = 3.0,
        val bowFraction: Double = 0.06,
        val maxBowPx: Double = 30.0,
        val sampleMs: LongRange = 8L..16L,
        val maxPoints: Int = 600,
        val dragMs: Long = 800L,
        val flingEndSpeed: ClosedFloatingPointRange<Double> = 0.9..1.0,
    )

    /** One point in a stroke: at [t] ms after landing the finger is at ([x],[y]). */
    data class Point(val x: Double, val y: Double, val t: Long)

    /** One stroke: points from press to lift (first t is 0, last is the lift time and position). */
    data class Stroke(val points: List<Point>) {
        val durationMs: Long get() = points.last().t
    }

    /** Has pacing (not [Instant]). */
    val paced: Boolean get() = random != null

    fun approach(): Long = pick(limits.approachMs, 0L)
    fun press(): Long = pick(limits.pressMs, TAP_MS)
    fun doublePress(): Long = pick(limits.doublePressMs, TAP_MS)
    fun doubleGap(): Long = pick(limits.doubleGapMs, DOUBLE_TAP_GAP_MS)

    private fun pick(r: LongRange, instant: Long): Long = random?.let { Pace.pick(it, r) } ?: instant

    /**
     * Landing point for tapping an element ([left],[top])--([right],[bottom]) (right/bottom exclusive): near the center (rounded like Rect.centerX/centerY),
     * deviating at most [Limits.jitterFraction] of width (height) and [Limits.maxJitterPx], biased toward the center; narrow dimensions get no offset. The point always lands inside the element.
     */
    fun within(left: Int, top: Int, right: Int, bottom: Int): Pair<Int, Int> {
        val cx = (left + right) shr 1
        val cy = (top + bottom) shr 1
        val r = random ?: return cx to cy
        fun reach(span: Int) = if (span < limits.minJitterSpanPx) 0 else minOf((span * limits.jitterFraction).toInt(), limits.maxJitterPx)
        return (cx + offset(r, reach(right - left))).coerceIn(left, maxOf(left, right - 1)) to
            (cy + offset(r, reach(bottom - top))).coerceIn(top, maxOf(top, bottom - 1))
    }

    /** Landing point for coordinate taps: within [Limits.pointJitterPx] of the given point (under 1dp, never drifting onto another control); coordinates are at least 0. */
    fun near(x: Int, y: Int): Pair<Int, Int> {
        val r = random ?: return x to y
        return (x + offset(r, limits.pointJitterPx)).coerceAtLeast(0) to (y + offset(r, limits.pointJitterPx)).coerceAtLeast(0)
    }

    // Sum of two uniforms (triangular distribution): clustered near the center, never beyond +/-reach.
    private fun offset(r: Random, reach: Int): Int =
        if (reach <= 0) 0 else ((r.nextDouble() + r.nextDouble() - 1.0) * reach).roundToInt().coerceIn(-reach, reach)

    /** Duration of a multi-finger gesture (not point-planned via [stroke]): the given value jittered by [Limits.durationJitter]. */
    fun duration(durationMs: Long): Long {
        val r = random ?: return durationMs
        return (durationMs * (1 + r.nextDouble(-limits.durationJitter, limits.durationJitter))).roundToLong().coerceAtLeast(1)
    }

    /**
     * One finger along [path] (at least two points) for about [durationMs]. Start and end are fixed; with [bow] true, two points join via a slight arc
     * (two-point paths only; multi-point paths are caller-drawn and followed as-is). With [bounds] (width, height) given, points clamp on-screen.
     * Near-coincident start/end means an in-place press: only start and end points, duration only lengthens (long presses stay long).
     * [Instant]: points are just [path], time spread at constant speed by path length, total exactly [durationMs].
     */
    fun stroke(path: List<Pair<Double, Double>>, durationMs: Long, bow: Boolean = false, bounds: Pair<Int, Int>? = null): Stroke {
        require(path.size >= 2) { "a stroke needs at least two points" }
        val total = durationMs.coerceAtLeast(1)
        val r = random ?: return Stroke(uniform(path, total))
        val start = path.first()
        val end = path.last()
        val length = lengthOf(path)
        if (length < limits.stillPx) {
            val hold = (total * (1 + r.nextDouble(0.0, limits.holdStretch))).roundToLong()
            return Stroke(listOf(Point(start.first, start.second, 0), Point(end.first, end.second, hold)))
        }
        val t = (total * (1 + r.nextDouble(-limits.durationJitter, limits.durationJitter))).roundToLong().coerceAtLeast(1)
        val shape = if (bow && path.size == 2) {
            val c = Pace.control(start, end, Pace.bow(r, length, limits.bowFraction, limits.maxBowPx))
            (0..CURVE_SEGMENTS).map { Pace.bezier(start, c, end, it.toDouble() / CURVE_SEGMENTS) }
        } else path
        val endSpeed = if (t >= limits.dragMs) 0.0 else r.nextDouble(limits.flingEndSpeed.start, limits.flingEndSpeed.endInclusive)
        val step = Pace.pick(r, limits.sampleMs).coerceAtLeast(1)
        val n = ceil(t.toDouble() / step).toInt().coerceIn(1, limits.maxPoints - 1)
        val cum = cumulative(shape)
        val points = (0..n).map { i ->
            val tm = if (i == n) t else (t * i.toDouble() / n).roundToLong()
            val (x, y) = when (i) {
                0 -> start
                n -> end
                else -> at(shape, cum, cum.last() * progress(i.toDouble() / n, endSpeed))
            }
            Point(x, y, tm)
        }
        return Stroke(if (bounds == null) points else points.map { it.copy(x = it.x.coerceIn(0.0, bounds.first - 1.0), y = it.y.coerceIn(0.0, bounds.second - 1.0)) })
    }

    companion object {
        /** Tap press duration without pacing. */
        const val TAP_MS = 50L

        /** The arc is split into this many segments, then sampled by time. */
        private const val CURVE_SEGMENTS = 32

        /** No pauses, offsets, or arcs. */
        val Instant = GesturePacing(null)

        /** Human-like pacing; [random] may use a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = GesturePacing(random, limits)

        /**
         * Fraction of the path covered at time [u] (0..1): cubic Hermite, start speed 0, end speed [endSpeed]x the average speed (monotonic over 0..3).
         * [endSpeed] 0 means slow at both ends, fast in the middle, settling before lift; 1 means release speed equals constant speed.
         */
        internal fun progress(u: Double, endSpeed: Double): Double {
            val u2 = u * u
            val u3 = u2 * u
            return (-2 * u3 + 3 * u2) + endSpeed * (u3 - u2)
        }

        private fun lengthOf(path: List<Pair<Double, Double>>): Double = cumulative(path).last()

        private fun cumulative(path: List<Pair<Double, Double>>): DoubleArray {
            val out = DoubleArray(path.size)
            for (i in 1 until path.size) out[i] = out[i - 1] + hypot(path[i].first - path[i - 1].first, path[i].second - path[i - 1].second)
            return out
        }

        /** Position after travelling [s] along the polyline. */
        private fun at(path: List<Pair<Double, Double>>, cum: DoubleArray, s: Double): Pair<Double, Double> {
            var i = 1
            while (i < path.size - 1 && cum[i] < s) i++
            val seg = cum[i] - cum[i - 1]
            val f = if (seg <= 0) 1.0 else ((s - cum[i - 1]) / seg).coerceIn(0.0, 1.0)
            val (x0, y0) = path[i - 1]
            val (x1, y1) = path[i]
            return x0 + (x1 - x0) * f to y0 + (y1 - y0) * f
        }

        /** An unpaced stroke: the given points, with time spread evenly by distance (as the system walks a path at constant speed). */
        private fun uniform(path: List<Pair<Double, Double>>, total: Long): List<Point> {
            val cum = cumulative(path)
            val length = cum.last()
            return path.mapIndexed { i, (x, y) ->
                val t = when {
                    i == path.lastIndex -> total
                    length <= 0 -> 0L
                    else -> (total * cum[i] / length).roundToLong()
                }
                Point(x, y, t)
            }
        }
    }
}
