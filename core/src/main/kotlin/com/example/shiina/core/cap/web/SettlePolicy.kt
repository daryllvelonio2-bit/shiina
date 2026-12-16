package com.example.shiina.core.cap.web

import kotlinx.coroutines.delay

/**
 * How long to wait after a web action. Waiting for a quiet page is as before ([domQuiet] with the old cap [domCapMs]; a continuously changing page waits out that cap, unreported);
 * the network is another condition: only while requests this action sent are still in flight ([networkBusy]) does waiting continue, at most [netCapMs] in total from the action's start,
 * and after requests end, look once more for a quiet page in the remaining time. When the network is idle anyway, the wait is the same as with no network record.
 * Returns whether the network quietened within the cap (true when the network was not waited on).
 */
object SettlePolicy {
    suspend fun settle(
        clock: () -> Long,
        domQuiet: suspend (capMs: Long) -> Boolean,
        networkBusy: () -> Boolean,
        domCapMs: Long,
        netCapMs: Long,
        pollMs: Long,
    ): Boolean {
        val deadline = clock() + netCapMs
        domQuiet(domCapMs)
        if (!networkBusy()) return true
        while (networkBusy()) {
            if (clock() >= deadline) return false
            delay(pollMs)
        }
        val left = deadline - clock()
        if (left > 0) domQuiet(minOf(left, domCapMs))
        return true
    }

    /**
     * Before reading a page, wait for the body text to stabilize (not just a quiet page: lazy loading and batched rendering make the DOM quiet for a while, then move again).
     * Every [intervalMs], take the body's (length, digest); [stableIntervals] consecutive matches with the previous sample count as stable;
     * with still no text at all, [emptyIntervals] consecutive samples are required (the page is probably still loading). Still unstable at [capMs] returns false; no sample obtainable also returns false.
     */
    suspend fun contentStable(
        clock: () -> Long,
        sample: suspend () -> Pair<Int, Int>?,
        intervalMs: Long,
        stableIntervals: Int,
        emptyIntervals: Int,
        capMs: Long,
    ): Boolean {
        val deadline = clock() + capMs
        var last = sample() ?: return false
        var same = 0
        while (true) {
            if (clock() + intervalMs > deadline) return false
            delay(intervalMs)
            val now = sample() ?: return false
            same = if (now == last) same + 1 else 0
            last = now
            if (same >= if (now.first == 0) emptyIntervals else stableIntervals) return true
        }
    }
}
