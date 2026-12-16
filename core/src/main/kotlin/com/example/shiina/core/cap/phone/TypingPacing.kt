package com.example.shiina.core.cap.phone

import com.example.shiina.core.screen.uistate.Pace
import com.example.shiina.core.screen.uistate.TextField
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Typing pace into input boxes (pure logic, never touches the box): people type character by character, and CJK text commits word by word through the IME,
 * with varying gaps between characters and occasional pauses after punctuation and spaces. [plan] lays text out as growing prefixes with the wait before each;
 * The last chunk is always the full text.
 *
 * - each Latin letter, digit, and punctuation waits a random span in [Limits.latinMs]; each CJK character waits [Limits.cjkMs],
 *   with consecutive runs ([Limits.cjkGroup]) committing together;
 * - after each chunk there is a chance ([Limits.pauseChance], doubled after punctuation/spaces) to pause [Limits.pauseMs] more;
 * - with much text, characters merge into chunks, at most [Limits.maxSteps]; past [Limits.maxTotalMs] each chunk scales down, so long messages never type for minutes.
 * - A character is never split: surrogate pairs, combining marks, variation selectors, and ZWJ emoji sequences count as one with the preceding character.
 *
 * [Instant] writes the whole text at once with no waiting ("fast", tests, and paceless callers use it).
 */
class TypingPacing(private val random: Random?, val limits: Limits = Limits()) {
    /** Durations are in milliseconds. */
    data class Limits(
        val latinMs: LongRange = 60L..170L,
        val cjkMs: LongRange = 160L..380L,
        val cjkGroup: IntRange = 1..3,
        val pauseChance: Double = 0.05,
        val pauseMs: LongRange = 300L..900L,
        val maxSteps: Int = 40,
        val maxTotalMs: Long = 6_000L,
    ) {
        companion object {
            /** Browsing-capped apps (and all apps under "human"): type slower, pause more, long messages at most 12 seconds. */
            val CAREFUL = Limits(
                latinMs = 90L..230L, cjkMs = 220L..520L, pauseChance = 0.1, pauseMs = 500L..1_400L, maxSteps = 60, maxTotalMs = 12_000L,
            )
        }
    }

    /** One chunk: after waiting [delayMs], the box holds the first [end] UTF-16 units of the full text. */
    data class Step(val end: Int, val delayMs: Long)

    /** Has pacing (not [Instant]). */
    val paced: Boolean get() = random != null

    /** Lay [text] out in chunks; [Instant] and empty text yield a single chunk (full text, no wait). */
    fun plan(text: String): List<Step> {
        val r = random ?: return listOf(Step(text.length, 0))
        val units = units(text)
        if (units.size <= 1) return listOf(Step(text.length, Pace.pick(r, limits.latinMs)))
        val per = ceil(units.size.toDouble() / limits.maxSteps).toInt().coerceAtLeast(1)
        val steps = mutableListOf<Step>()
        var i = 0
        while (i < units.size) {
            // CJK text commits word by word through the IME (consecutive runs, never crossing into other scripts); with much text, at least per characters per chunk.
            val group = if (isCjk(text, units[i])) {
                val want = Pace.pick(r, limits.cjkGroup)
                var k = 1
                while (k < want && i + k < units.size && isCjk(text, units[i + k])) k++
                k
            } else 1
            val upto = minOf(i + maxOf(group, per), units.size)
            var wait = 0L
            for (j in i until upto) wait += Pace.pick(r, if (isCjk(text, units[j])) limits.cjkMs else limits.latinMs)
            val end = if (upto == units.size) text.length else units[upto]
            val last = text.codePointBefore(end)
            val boundary = Character.isWhitespace(last) || isPunctuation(last)
            if (r.nextDouble() < limits.pauseChance * (if (boundary) 2 else 1)) wait += Pace.pick(r, limits.pauseMs)
            steps += Step(end, wait)
            i = upto
        }
        val total = steps.sumOf { it.delayMs }
        if (total <= limits.maxTotalMs) return steps
        val scale = limits.maxTotalMs.toDouble() / total
        return steps.map { it.copy(delayMs = (it.delayMs * scale).roundToLong()) }
    }

    /**
     * Pacing for this box: password boxes ([secret]) are unchunked (the original is unreadable, partial text unverifiable); web boxes that only accept pasted input ([web])
     * are unchunked too (typed text never reaches the app). Both use one-shot writes ([Instant]) as before; everything else follows this pacing.
     */
    fun forField(web: Boolean, secret: Boolean): TypingPacing = if (web || secret) Instant else this

    /**
     * Write [text] prefixes into [field] chunk by chunk per [plan], leaving the full-text chunk to the caller (whole write plus read-back verification as before), returning after the last chunk's pause.
     * After the first chunk, read back and verify: if the box rejects partial text (mismatch or unreadable) or the write fails, stop at once, return false, and the caller writes the full text in one shot as before.
     * All prefixes written returns true; unchunked ([Instant], single character) writes nothing and returns false.
     */
    suspend fun leadIn(field: TextField, text: String, sleep: suspend (Long) -> Unit = { delay(it) }): Boolean {
        val steps = plan(text)
        if (steps.size < 2) return false
        for ((k, s) in steps.dropLast(1).withIndex()) {
            sleep(s.delayMs)
            val prefix = text.substring(0, s.end)
            if (!field.write(prefix)) return false
            if (k == 0) {
                val back = field.read() ?: return false
                if (back.filterNot { it.isWhitespace() } != prefix.filterNot { it.isWhitespace() }) return false
            }
        }
        sleep(steps.last().delayMs)
        return true
    }

    companion object {
        /** Write the full text at once. */
        val Instant = TypingPacing(null)

        /** Human-like typing pace; [random] may use a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = TypingPacing(random, limits)

        /** Start index of each character in [text] (UTF-16 index): surrogate pairs, combining marks, variation selectors, and ZWJ sequences count as one with the preceding character. */
        internal fun units(text: String): List<Int> {
            val out = mutableListOf<Int>()
            var i = 0
            var joinNext = false
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val attach = out.isNotEmpty() && (joinNext || attaches(cp))
                if (!attach) out += i
                joinNext = cp == ZWJ
                i += Character.charCount(cp)
            }
            return out
        }

        private const val ZWJ = 0x200D

        private fun attaches(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt() -> true
            else -> cp == ZWJ || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF
        }

        private fun isCjk(text: String, at: Int): Boolean = when (Character.UnicodeScript.of(text.codePointAt(at))) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
            else -> false
        }

        private fun isPunctuation(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt() -> true
            else -> false
        }
    }
}
