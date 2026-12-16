package com.example.shiina.core.agent

import com.example.shiina.core.tool.Verb

/**
 * Detecting one-by-one work: when the "open detail -> act -> back" motif in the recent verb sequence repeats in full [REPEATS] times, suggest do_each once.
 * Shape only, never content; failures and non-screen verbs break the pattern; the model using do_each itself disarms it. Pure state machine, one instance per task.
 */
internal class EachLoopDetector {
    private val seq = ArrayDeque<Verb>()
    private var fired = false
    private var disarmed = false

    fun reset() = seq.clear()

    /** Feed one turn's verb ([ok] = this turn succeeded); return true when a reminder is due (at most once per task). */
    fun feed(verb: Verb?, ok: Boolean): Boolean {
        if (verb == Verb.DoEach) disarmed = true
        if (verb == null || !ok || verb !in COUNTED) { reset(); return false }
        seq.addLast(verb)
        while (seq.size > WINDOW) seq.removeFirst()
        if (fired || disarmed) return false
        if (!repeating()) return false
        fired = true
        return true
    }

    /** The latest [REPEATS]x l verbs are l-periodic, the motif contains exactly one Back and at least one Tap (the open-detail -> act -> back signature). */
    private fun repeating(): Boolean {
        for (l in 2..MAX_MOTIF) {
            if (seq.size < REPEATS * l) continue
            val window = seq.toList().takeLast(REPEATS * l)
            val motif = window.take(l)
            if (window.chunked(l).any { it != motif }) continue
            if (motif.count { it == Verb.Back } == 1 && Verb.Tap in motif) return true
        }
        return false
    }

    companion object {
        const val REPEATS = 3
        const val MAX_MOTIF = 5
        const val WINDOW = REPEATS * MAX_MOTIF
        private val COUNTED = setOf(
            Verb.Observe, Verb.ListElements, Verb.Tap, Verb.TypeText, Verb.ClearText,
            Verb.Scroll, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.Wait, Verb.WaitFor,
        )
    }
}
