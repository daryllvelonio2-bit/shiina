package com.example.shiina.core.run

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M36 — [awaitRunReady] is stream-driven: it suspends on the host's
 * wake-up source and re-reads readiness after each wake, never polling
 * on a timer. These tests pin: immediate return when ready, waiting
 * through wake-ups that do not satisfy the predicate, return on the
 * satisfying wake, and prompt cancellation while parked.
 */
class TaskLearningWaitTest {

    @Test
    fun returnsImmediatelyWhenAlreadyReadyWithoutSuspending() = runBlocking {
        var wakes = 0
        awaitRunReady(isReady = { true }) { wakes++ }
        assertEquals(0, wakes)
    }

    @Test
    fun waitsThroughUnsatisfiedWakesUntilReady() = runBlocking {
        var ready = false
        var wakes = 0
        awaitRunReady(isReady = { ready }) {
            wakes++
            if (wakes == 3) ready = true
        }
        assertEquals(3, wakes)
        assertTrue(ready)
    }

    @Test
    fun cancellationWhileParkedEndsTheWaitPromptly() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val waiter = async(Dispatchers.Unconfined) {
            awaitRunReady(isReady = { false }) { gate.await() }
        }
        waiter.cancelAndJoin()
        assertTrue("waiter should be cancelled", waiter.isCancelled)
    }

    @Test
    fun neverReadyWaitsIndefinitelyUntilCancelledNotPolling() = runBlocking {
        // A suspension that never resumes: the wait must park on it (no
        // busy loop). Proven by completing only via cancellation within
        // a short real-time budget, with exactly one suspension entered.
        var suspensions = 0
        val waiter = async(Dispatchers.Default) {
            awaitRunReady(isReady = { false }) {
                suspensions++
                awaitCancellation()
            }
        }
        val finished = withTimeoutOrNull(2_000) {
            try {
                waiter.await()
                false
            } catch (e: CancellationException) {
                true
            }
        }
        waiter.cancelAndJoin()
        assertEquals(1, suspensions)
        assertNull(finished)
    }

    @Test
    fun readyFlipBetweenWakesIsSeenOnNextWakeCheck() = runBlocking {
        // Readiness flips asynchronously while suspended; the wake-up
        // that follows must observe it and return without another wake.
        val wake = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Unconfined) {
            awaitRunReady(isReady = { wake.isCompleted }) { wake.await() }
        }
        wake.complete(Unit)
        job.join()
        assertTrue(job.isCompleted)
    }
}
