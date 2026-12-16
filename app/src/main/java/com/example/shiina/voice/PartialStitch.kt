package com.example.shiina.voice

import kotlin.math.abs
import kotlin.math.floor

/**
 * When a long stretch is spoken and the recognition service only decodes the most recent part (the decoding window), stitch successive partial results into the full text so far. Pure logic.
 *
 * [carried] [carried] is text already retained, [tail] is the part still changing; the UI joins the two directly. When a new result arrives as the window slides forward::
 * 1. 1. First find where the start of the new result lands in the displayed text: compare only letters and digits (punctuation, spaces, and case do not count),),
 *    take the first [LOOK] characters of the new result and try each position; the position with the most matches wins (allowing individual characters to be rewritten), and on a tie take the one closest to the time-estimated position;;
 *    if matches are under half, or fewer than 3, treat as not found and fall back to the time-proportioned estimate.
 * 2. 2. In the overlapping part, keep the displayed text for the first [HOLD] characters: the start of the new result is at the front of the window, where prior context was cut off, so it is most likely decoded wrong or duplicated;;
 *    the same text had preceding context in the previous result, so it is more trustworthy. Switch to the new result only after finding [RUN] consecutive matching characters ahead
 *    ((the two may be offset by up to [SLACK] characters; do not switch in the middle of an English word or number). If no match is found within [REACH] characters, replace the whole result from the window start with the new result.
 *
 * Used only for the press-and-hold preview; final text does not go through here.
 */
internal class PartialStitch {
    /** Text already retained: normally only appended to; when the new result does not align with the displayed text, or no matching stretch is found in the overlap, fall back to the window start. */
    var carried = ""
        private set

    /** The part still changing. */
    var tail = ""
        private set

    /** Position where the previous result's window start landed in [carried] + [tail]. */
    private var anchor = 0
    private var lastStart = 0L
    private var lastDuration = 0L
    private var seen = false

    /** Switched to a new stretch (the previous stretch was settled in full): start over, do not align with the previous stretch. */
    fun reset() {
        carried = ""; tail = ""; anchor = 0; lastStart = 0; lastDuration = 0; seen = false
    }

    /** A partial result [partial]; its window runs from [startMs] to [durationMs] (reusing the previous result's when missing); empty ones do not count. */
    fun feed(partial: String, startMs: Long?, durationMs: Long?) {
        if (partial.isEmpty()) return
        val start = startMs ?: lastStart
        if (seen && (start > lastStart || carried.isNotEmpty())) merge(partial, start)
        else { tail = partial; anchor = carried.length }
        seen = true
        lastStart = start
        lastDuration = durationMs ?: lastDuration
    }

    private fun merge(next: String, start: Long) {
        val shown = carried + tail
        val old = letters(shown)
        val new = letters(next)
        val from = old.indexOfFirst { it.index >= anchor }.let { if (it < 0) old.size else it }
        val span = lastDuration - lastStart
        val estimate = if (span > 0) from + (old.size - from) * ((start - lastStart).toDouble() / span) else from.toDouble()

        var at = -1
        var atScore = 0
        var atDistance = 0.0
        val look = minOf(LOOK, new.size)
        for (k in from until old.size) {
            val n = minOf(look, old.size - k)
            if (n < 2) break
            var score = 0
            for (i in 0 until n) if (old[k + i].char == new[i].char) score++
            if (score < minOf(3, n) || 2 * score < n) continue
            val distance = abs(k - estimate)
            if (at < 0 || score > atScore || (score == atScore && distance < atDistance)) { at = k; atScore = score; atDistance = distance }
        }
        if (at < 0) {
            // No match: estimate the window start by time proportion
            val k = floor(estimate + 0.5).toInt().coerceIn(from, old.size)
            val cut = if (k < old.size) old[k].index else shown.length
            carried = shown.substring(0, cut); tail = next; anchor = cut
            return
        }
        val cut = old[at].index
        for (j in HOLD until HOLD + REACH) {
            for (shift in SHIFTS) {
                val i = at + j + shift
                if (i < at || i + RUN > old.size || j + RUN > new.size) continue
                if ((0 until RUN).any { old[i + it].char != new[j + it].char }) continue
                if (midWord(shown, old[i].index) || midWord(next, new[j].index)) continue
                carried = shown.substring(0, old[i].index); tail = next.substring(new[j].index); anchor = cut
                return
            }
        }
        carried = shown.substring(0, cut); tail = next; anchor = cut
    }

    private class Letter(val index: Int, val char: Char)

    private fun letters(text: String): List<Letter> =
        text.withIndex().filter { it.value.isLetterOrDigit() }.map { Letter(it.index, it.value.lowercaseChar()) }

    /** [index] Whether [index] is in the middle of an English word or number (the previous character is also a letter or digit). */
    private fun midWord(text: String, index: Int): Boolean = index > 0 && latin(text[index]) && latin(text[index - 1])

    private fun latin(c: Char) = c.code < 128 && c.isLetterOrDigit()

    companion object {
        /** Use this many leading characters of the new result to match positions. */
        const val LOOK = 12

        /** Keep the displayed text for this many leading characters of the overlap. */
        const val HOLD = 8

        /** Within this many following characters, look for a stretch where both results agree. */
        const val REACH = 12

        /** Switch only after this many consecutive matching characters. */
        const val RUN = 2

        /** The two results may be offset by at most this many characters. */
        const val SLACK = 2

        private val SHIFTS = (-SLACK..SLACK).sortedBy { abs(it) }
    }
}
