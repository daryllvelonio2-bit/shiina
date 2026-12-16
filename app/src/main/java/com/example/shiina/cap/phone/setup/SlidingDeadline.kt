package com.example.shiina.cap.phone.setup

import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A deadline that can be pushed forward: [lengthMs] counted from the last [extend]. [PairingCoordinator] uses it to bound how long it watches pairing,
 * and every time the user returns to pairing (taps 'Go to wireless debugging', or leaves the guide page stopped at the pairing step) it recounts from then.
 */
class SlidingDeadline(private val lengthMs: Long, private val now: () -> Long) {
    @Volatile private var until = 0L

    fun extend() {
        until = now() + lengthMs
    }

    /** Wait for [job] to finish; the deadline may be extended while waiting. True when finished, false when the deadline came first. */
    suspend fun await(job: Job): Boolean {
        while (true) {
            val left = until - now()
            if (left <= 0) return false
            if (withTimeoutOrNull(left) { job.join() } != null) return true
        }
    }
}
