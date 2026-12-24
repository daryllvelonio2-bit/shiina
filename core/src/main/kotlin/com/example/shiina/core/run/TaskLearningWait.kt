package com.example.shiina.core.run

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * M36 — pure, stream-driven wait for a gated run (task learning / run
 * teardown): suspend until [isReady] reports the run may proceed,
 * instead of polling it on a timer.
 *
 * [suspendUntil] is the host's wake-up source: it suspends until the
 * next run-stream event (an event arrival, a terminal state, an unlock
 * broadcast) and then returns so this helper can re-check [isReady]
 * live. A wake-up that does not make [isReady] true simply waits for
 * the next one — readiness is always re-read, never assumed from the
 * wake-up. Cancellation is observed between wake-ups and propagates
 * out of [suspendUntil] when the host honours it.
 *
 * Pure JVM: no Android types, no timers, no `delay`. Callers that have
 * no event source may pass a suspension that never returns (until
 * cancelled); the loop then parks on that suspension instead of
 * busy-waiting.
 */
suspend fun awaitRunReady(
    isReady: () -> Boolean,
    suspendUntil: suspend () -> Unit,
) {
    while (!isReady()) {
        if (!currentCoroutineContext().isActive) return
        suspendUntil()
    }
}
