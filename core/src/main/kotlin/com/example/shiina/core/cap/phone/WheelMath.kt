package com.example.shiina.core.cap.phone

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Wheel-picker (time, date, region, step-by-step pickers) math, independent of how turning happens: recognize values, compute direction and steps, estimate step height.
 * The port turns into place in one tool call per this math, sparing the model step-by-step inspection.
 *
 * "Forward" means values advance (the item below rotates to the middle, numbers usually grow); read-back values correct whether they truly grow.
 */
object WheelMath {
    private val ONLY_NUMBER = Regex("""^-?\d{1,6}$""")
    private val LEADING_NUMBER = Regex("""^\D{0,3}?(\d{1,6})(?!\d)""")
    private val DIGITS = Regex("""(?<!\d)\d{1,6}(?!\d)""")
    /** Punctuation in an item's text separating the value from status words ("selected"...) and units. */
    private val SEPARATORS = Regex("""[,;:|/()\[\]<>·•]+""")

    /** For text comparison: strip whitespace, fold fullwidth digits to ASCII, ignore case. */
    fun normalize(s: String): String = buildString {
        for (c in s.trim()) when {
            c.isWhitespace() -> Unit
            c in '0'..'9' -> append('0' + (c - '0'))
            else -> append(c.lowercaseChar())
        }
    }

    /**
     * Integer in the displayed text:"09" -> 9, "9h" / "9 o'clock" -> 9, "2026" -> 2026, "week 3" -> 3;
     * Accessibility names often carry status words around the value("Selected, 21", "21 (selected)"),A single number in the whole text is it.
     * With several numbers, take the first near the start (null when preceded by over three characters); no digits means null.
     */
    fun number(s: String?): Int? {
        val t = s?.let(::normalize)?.ifEmpty { null } ?: return null
        if (ONLY_NUMBER.matches(t)) return t.toIntOrNull()
        DIGITS.findAll(t).toList().singleOrNull()?.let { return it.value.toIntOrNull() }
        return LEADING_NUMBER.find(t)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** Parts split on punctuation (already [normalize]d): "Selected, 21" -> [Selected, 21]. */
    fun segments(s: String): List<String> = normalize(s).split(SEPARATORS).filter { it.isNotEmpty() }

    /**
     * Value reported to the model: with status words in the name keep only the value part ("Selected, 21" -> "21");
     * Without a unique digit-bearing part, keep as-is (never guess which part of a text value is the status word).
     */
    fun clean(label: String?): String? {
        val t = label?.trim()?.ifEmpty { null } ?: return null
        val parts = t.split(SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return t
        return parts.filter { p -> p.any { it.isDigit() || it in '0'..'9' } }.singleOrNull() ?: t
    }

    /** The target itself is a number ("9", "09", "2026"), not text containing digits. */
    fun numericTarget(target: String): Int? = normalize(target).takeIf(ONLY_NUMBER::matches)?.toIntOrNull()

    /**
     * Whether the wheel currently shows the wanted [target]: pure-number targets compare numerically ("09" is "9", "40m" is "40",
     * "Selected, 21" is "21"); otherwise equal text, or the display (or a punctuation-split part) starts/ends with the target ("Beijing City" for "Beijing").
     */
    fun matches(shown: String?, target: String): Boolean {
        val s = shown?.let(::normalize)?.ifEmpty { null } ?: return false
        val t = normalize(target).ifEmpty { return false }
        numericTarget(target)?.let { return number(s) == it }
        fun affix(x: String) = x == t || x.startsWith(t) || x.endsWith(t)
        return affix(s) || segments(s).any(::affix)
    }

    /**
     * Estimate cycle length from visible items top to bottom: one "drop downward" in the numbers (...58 59 00 01...), cycle length = max before the break - min after it + 1;
     * No discernible cycle (all increasing, non-numeric, too few items) means null.
     */
    fun modulus(visible: List<String>): Int? {
        val n = visible.map { number(it) ?: return null }
        if (n.size < 2) return null
        val drops = (1 until n.size).filter { n[it] < n[it - 1] }
        if (drops.size != 1) return null
        val i = drops.single()
        return (n.subList(0, i).max() - n.subList(i, n.size).min() + 1).takeIf { it >= 2 }
    }

    /** Steps from [current] to [target] toward larger values (negative toward smaller): with known cycle length [modulus], take the nearer side. */
    fun distance(current: Int, target: Int, modulus: Int?): Int {
        val d = target - current
        if (modulus == null || modulus < 2) return d
        val m = ((d % modulus) + modulus) % modulus
        return if (m <= modulus / 2) m else m - modulus
    }

    /** Steps taken from [before] to [after] (with known cycle length, 59->0 is +1, not -59); non-numbers mean null. */
    fun moved(before: String?, after: String?, modulus: Int?): Int? {
        val b = number(before) ?: return null
        val a = number(after) ?: return null
        return distance(b, a, modulus)
    }

    /** Step height: median spacing between adjacent item centers; under two items or tiny spacing means null. */
    fun itemHeight(centers: List<Int>): Int? {
        val sorted = centers.sorted()
        val gaps = (1 until sorted.size).map { sorted[it] - sorted[it - 1] }.filter { it > 2 }
        if (gaps.isEmpty()) return null
        return gaps.sorted()[gaps.size / 2]
    }

    /**
     * The selected item: if exactly one is marked selected ([Item.selected], accessibility isSelected) it is that one; when items carry their own heights,
     * it is the item whose own top/bottom range covers the center line [centerY] (none covering means -1: the middle step was not reported; never substitute neighbors);
     * otherwise find the one on the center line via [selected].
     */
    fun selectedIndex(items: List<Item>, centerY: Int, itemHeight: Int?): Int {
        items.indices.filter { items[it].selected }.singleOrNull()?.let { return it }
        if (items.isNotEmpty() && items.all { it.height > 0 }) {
            return items.indices.filter { abs(items[it].centerY - centerY) * 2 <= items[it].height }
                .minByOrNull { abs(items[it].centerY - centerY) } ?: -1
        }
        return selected(items.map { it.centerY }, centerY, itemHeight)
    }

    /**
     * When the center-line step is unreported (some wheels report only the steps above/below) and both neighboring steps are numbers, the middle step's text:
     * a difference of 2 means the number between; a larger gap only recognizes wraparound interfaces (between 59 and 1 is 0, between 22 and 0 is 23, between 12 and 2 is 1,
     * between 11 and 1 is 12, between 1 and 59 is 0). For a 1-12 hour wheel with the 12 step unreported, neighbors are 11 and 1 and must not become 0 via "smaller side minus one"
     * (0 is not on this wheel); reversed order (1 above, 11 below) is also 12. Format follows the item above (units; zero-pad if either neighbor does); underivable means null.
     */
    fun between(above: String, below: String): String? {
        val a = number(above) ?: return null
        val b = number(below) ?: return null
        val mid = when {
            abs(b - a) == 2 -> (a + b) / 2
            // 1-12: between 11 and 1 is 12. Must precede "smaller side minus one", or it wrongly becomes 0.
            (a == 11 && b == 1) || (a == 1 && b == 11) -> 12
            b < a && b <= 2 -> if (b >= 1) b - 1 else a + 1
            a < b && a <= 2 -> if (a >= 1) a - 1 else b + 1
            else -> return null
        }
        if (mid < 0) return null
        val token = DIGITS.find(above.trim())?.value ?: return null
        val other = DIGITS.find(below.trim())?.value.orEmpty()
        // Zero-padded wheels (a neighbor starting with 0, e.g. 09, 01) still pad to the same width.
        val padded = listOf(token, other).any { it.length > 1 && it.startsWith('0') }
        return above.trim().replaceFirst(token, if (padded) mid.toString().padStart(token.length, '0') else mid.toString())
    }

    /**
     * The run of visible items, top to bottom, consecutive with item [anchor] at similar spacing: titles/buttons above/below the wheel in the same block do not count.
     * Step height comes from its spacing to the neighboring items above/below (the smaller). Under three items or no estimable height returns the list as-is.
     */
    fun column(items: List<Item>, anchor: Int): List<Item> {
        if (items.size < 3 || anchor !in items.indices) return items
        val near = listOfNotNull(
            items.getOrNull(anchor - 1)?.let { items[anchor].centerY - it.centerY },
            items.getOrNull(anchor + 1)?.let { it.centerY - items[anchor].centerY },
        ).filter { it > 2 }
        val h = near.minOrNull() ?: return items
        fun even(gap: Int) = gap > h * 0.4 && gap < h * 1.8
        var lo = anchor
        var hi = anchor
        while (lo > 0 && even(items[lo].centerY - items[lo - 1].centerY)) lo--
        while (hi < items.lastIndex && even(items[hi + 1].centerY - items[hi].centerY)) hi++
        return items.subList(lo, hi + 1)
    }

    /** Index of the item on the center line [centerY]: the one whose center is nearest the line; over half a step away (none centered) means -1. */
    fun selected(centers: List<Int>, centerY: Int, itemHeight: Int?): Int {
        val best = centers.indices.minByOrNull { abs(centers[it] - centerY) } ?: return -1
        if (itemHeight != null && abs(centers[best] - centerY) > itemHeight * 0.75) return -1
        return best
    }

    /**
     * Steps forward needed to reach it (negative backward): position difference when the target is among the visible items (items below are forward); numeric difference when target and selected are both numbers
     * (take the nearer side when a cycle is discernible, else the previously seen [knownModulus]; forward means decreasing when [increasingForward] is false);
     * Otherwise (text list, target not in view) null.
     */
    fun stepsTo(visible: List<String>, selectedIndex: Int, target: String, increasingForward: Boolean = true, knownModulus: Int? = null): Int? {
        if (selectedIndex !in visible.indices) return null
        visible.indexOfFirst { matches(it, target) }.takeIf { it >= 0 }?.let { return it - selectedIndex }
        val t = numericTarget(target) ?: return null
        val cur = number(visible[selectedIndex]) ?: return null
        val d = distance(cur, t, modulus(visible) ?: knownModulus)
        return if (increasingForward) d else -d
    }

    /**
     * Drag distance for [steps] steps (pixels, positive = finger drags up = forward), one step = [itemHeight]; one drag at most [maxDrag], split beyond that.
     * Returns each drag's distance.
     */
    fun drags(steps: Int, itemHeight: Int, maxDrag: Int): List<Int> {
        if (steps == 0 || itemHeight <= 0) return emptyList()
        val perDrag = (maxDrag / itemHeight).coerceAtLeast(1)
        val sign = if (steps > 0) 1 else -1
        val out = mutableListOf<Int>()
        var left = abs(steps)
        while (left > 0) {
            val n = minOf(left, perDrag)
            out += sign * n * itemHeight
            left -= n
        }
        return out
    }

    /** A visible wheel item: text and center (pixels); [selected] marked selected by accessibility; [height] its own height (0 if unknown). */
    data class Item(val text: String, val centerX: Int, val centerY: Int, val selected: Boolean = false, val height: Int = 0)

    /**
     * Whether a vertically scrollable container looks like a wheel picker, erring toward misses over false positives: three to nine items, each a short value (at most [MAX_ITEM_CHARS] characters), all distinct,
     * all centered horizontally in the container (within 15% of width), evenly spaced top to bottom (largest gap under 1.5x the smallest).
     * Left-aligned short labels on settings pages and chat lists do not qualify.
     */
    fun looksLikeWheel(items: List<Item>, left: Int, right: Int): Boolean {
        if (items.size !in 3..9 || right <= left) return false
        val texts = items.map { normalize(it.text) }
        if (texts.any { it.isEmpty() || it.length > MAX_ITEM_CHARS } || texts.toSet().size != texts.size) return false
        val mid = (left + right) / 2.0
        if (items.any { abs(it.centerX - mid) > (right - left) * 0.15 }) return false
        val ys = items.map { it.centerY }
        if (ys.zipWithNext().any { (a, b) -> b <= a }) return false
        val gaps = ys.zipWithNext { a, b -> b - a }
        return gaps.max() < gaps.min() * 1.5
    }

    private const val MAX_ITEM_CHARS = 8

    /** Dragging [dragged] px actually moved [moved] steps: the real step height; no movement means null. */
    fun calibrated(dragged: Int, moved: Int): Int? =
        if (moved == 0) null else abs((dragged.toDouble() / moved).roundToInt()).takeIf { it > 2 }
}

/**
 * Next step when turning a wheel via accessibility "scroll forward/backward": after each batch feed the read-back value; it says how many more scrolls which way, or stop.
 * One scroll may move more than one step (a list scrolls a page at once), so recompute from the read-back value after every batch:
 * - Numeric target: direction and count from the numeric difference; on first read-back learn whether "forward" grows or shrinks; a stuck value means this end is reached and the target is out of range, stop;
 *   overshooting the target repeatedly (each scroll jumps multiple steps, cannot land precisely) also stops, leaving calibration to dragging.
 * - Text target: position difference when in view; otherwise scan forward step by step, reverse at the end, stop after both ends are reached.
 */
class WheelSteps(private val target: String, private val cap: Int = 80, private val burst: Int = 5) {
    sealed interface Step {
        data object Done : Step
        /** Scroll [count] times toward [forward]. */
        data class Act(val forward: Boolean, val count: Int) : Step
        /**
         * Stop: [reason] is at_end (end reached, target not this way), not_moving (cyclic wheel not moving), cap (too many scrolls),
         * overshoot (cannot land precisely), unknown_value (value unreadable).
         */
        data class Stop(val reason: String) : Step
    }

    /** Scrolls so far. */
    var actions: Int = 0
        private set
    private val numeric = WheelMath.numericTarget(target)
    private var increasingForward = true
    private var calibrated = false
    private var modulus: Int? = null
    private var last: String? = null
    private var lastAct: Step.Act? = null
    private var reversals = 0
    private var scanForward = true
    private var scanReversed = false

    /** After the last batch: the currently selected value [current] and visible items [visible] (top to bottom). Before the first scroll on the first call. */
    fun next(current: String?, visible: List<String> = emptyList()): Step {
        if (WheelMath.matches(current, target)) return Step.Done
        if (current == null) return Step.Stop("unknown_value")
        WheelMath.modulus(visible)?.let { modulus = it }
        val prev = lastAct
        val unchanged = prev != null && current == last
        if (actions >= cap) return Step.Stop("cap")
        if (numeric != null && WheelMath.number(current) != null) {
            if (prev != null) {
                // Value stuck: a cyclic wheel has no end, so this scroll simply had no effect, not an end reached.
                if (unchanged) return Step.Stop(if (modulus != null) "not_moving" else "at_end")
                val moved = WheelMath.moved(last, current, modulus)
                if (!calibrated && moved != null && moved != 0) {
                    calibrated = true
                    if ((moved > 0) != prev.forward) increasingForward = false
                }
            }
            val d = WheelMath.distance(WheelMath.number(current)!!, numeric, modulus).let { if (increasingForward) it else -it }
            val forward = d > 0
            val turned = prev != null && forward != prev.forward
            if (turned && ++reversals > 3) return Step.Stop("overshoot")
            // Just overshot the target and heading back: go one step at a time.
            val n = if (turned) 1 else minOf(abs(d), burst)
            return act(forward, n.coerceAtMost(cap - actions), current)
        }
        val sel = visible.indexOfFirst { it == current }
        val at = visible.indexOfFirst { WheelMath.matches(it, target) }
        if (sel >= 0 && at >= 0) return act(at > sel, minOf(abs(at - sel), burst, cap - actions), current)
        if (unchanged) {
            if (scanReversed) return Step.Stop("at_end")
            scanReversed = true
            scanForward = !scanForward
        }
        return act(scanForward, 1, current)
    }

    private fun act(forward: Boolean, count: Int, current: String?): Step {
        val a = Step.Act(forward, count.coerceAtLeast(1))
        last = current
        lastAct = a
        actions += a.count
        return a
    }
}

/**
 * Next step when turning a wheel by dragging (app-drawn wheels that cannot accessibility-scroll): after each drag feed back this column; it says how many more steps and how to drag, or stop.
 * - Step count per [WheelMath.stepsTo] (numeric difference for numbers, nearer side for discernible cycles, remembering previously seen cycle lengths); on first movement learn whether "drag up"
 *   grows or shrinks values, calibrating step height by steps actually moved.
 * - A drag that leaves the value stuck is not an end: only a non-cyclic wheel with no more items ahead counts as at_end; otherwise the drag had no effect,
 *   retry at a different speed next time (drag farther when only one step away), reporting not_moving after [maxStill] consecutive stuck drags.
 * - Text list, target not in view: sweep one way past the visible items, reverse at the end, stop after both ends.
 */
class WheelDrags(private val target: String, rowHeight: Int, private val maxMoves: Int = 5, private val maxStill: Int = 3) {
    sealed interface Step {
        data object Done : Step
        /** Drag [steps] steps (positive = finger up = forward), distance times [boost]; [slow] drags slowly without fling, otherwise flicks. */
        data class Drag(val steps: Int, val boost: Double, val slow: Boolean) : Step
        /** Stop: [reason] is at_end, not_moving, not_reached (several turns without arriving, or numerically arrived but no such value), unknown_value. */
        data class Stop(val reason: String) : Step
    }

    /** Step height (pixels): estimated from visible items first, calibrated by steps actually moved once turning. */
    var itemHeight: Int = rowHeight.coerceAtLeast(1)
        private set
    private val numeric = WheelMath.numericTarget(target)
    private var started = false
    private var increasingForward = true
    private var directionKnown = false
    private var modulus: Int? = null
    private var last: String? = null
    private var lastDrag: Step.Drag? = null
    private var lastScanning = false
    private var scanForward = true
    private var scanReversed = false
    private var moves = 0
    private var still = 0

    /**
     * After the last drag: this column's items top to bottom [items], their center Y coordinates [centers], selected index [selected] (-1 if not found),
     * and pixels the finger actually travelled [dragged] (up positive; 0 before any drag on the first call).
     */
    fun next(items: List<String>, selected: Int, centers: List<Int> = emptyList(), dragged: Int = 0): Step {
        val current = items.getOrNull(selected)
        if (WheelMath.matches(current, target)) return Step.Done
        if (items.isEmpty()) return Step.Stop("unknown_value")
        if (!started) {
            started = true
            WheelMath.itemHeight(centers)?.let { itemHeight = it }
        }
        WheelMath.modulus(items)?.let { modulus = it }
        val prev = lastDrag
        if (prev != null) {
            if (current != last) {
                still = 0
                moves++
                val moved = WheelMath.moved(last, current, modulus)
                if (moved != null && moved != 0) {
                    if (!directionKnown && numeric != null) {
                        directionKnown = true
                        if ((moved > 0) != (dragged > 0)) increasingForward = false
                    }
                    WheelMath.calibrated(dragged, moved)?.let { itemHeight = it }
                }
            } else if (atEnd(items, selected, forward = prev.steps > 0)) {
                if (!lastScanning || scanReversed) return Step.Stop("at_end")
                scanReversed = true
                scanForward = !scanForward
            } else {
                still++
            }
        }
        if (still >= maxStill) return Step.Stop("not_moving")
        if (moves >= maxMoves) return Step.Stop("not_reached")
        val planned = WheelMath.stepsTo(items, selected, target, increasingForward, modulus)
        // Numerically arrived yet unmatched: this value is not on the wheel (e.g. looking for 75 in 0-59).
        if (planned == 0) return Step.Stop("not_reached")
        lastScanning = planned == null
        val steps = planned ?: ((items.size - 1).coerceAtLeast(1) * if (scanForward) 1 else -1)
        last = current
        // Last drag had no effect: retry at a different speed; one-step drags are short, drag farther (many-step drags unchanged, lest combined motion overshoot and skew calibration).
        val boost = if (abs(steps) <= 1) 1.0 + BOOST * still else 1.0
        return Step.Drag(steps, boost, slow = still % 2 == 0).also { lastDrag = it }
    }

    /** No discernible cycle, and no items remain ahead (forward is downward). */
    private fun atEnd(items: List<String>, selected: Int, forward: Boolean): Boolean {
        if (modulus != null || items.size < 2 || selected !in items.indices) return false
        return if (forward) selected == items.lastIndex else selected == 0
    }

    private companion object {
        const val BOOST = 0.6
    }
}
