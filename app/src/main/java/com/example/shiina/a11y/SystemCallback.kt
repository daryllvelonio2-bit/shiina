package com.example.shiina.a11y

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Wait for one system callback, at most [timeoutMs]: deliver its value when it arrives; if it does not arrive by the deadline, stop waiting and return null.
 * System notifications are not guaranteed to arrive (service rebound after dispatch, target virtual display gone); without this cap the caller would hang at this step forever.
 * [start] initiates it; its [complete] returning false means we are no longer waiting (past the deadline or coroutine cancelled), and the caller cleans up the late result accordingly.
 * On coroutine cancellation it still ends as cancelled, without waiting for the deadline. Pure logic, no Android classes; tests use a virtual clock.
 */
suspend fun <T> awaitSystemCallback(timeoutMs: Long, start: (complete: (T) -> Boolean) -> Unit): T? =
    withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            start { value ->
                if (cont.isActive) {
                    cont.resume(value)
                    true
                } else {
                    false
                }
            }
        }
    }

/** Extra margin beyond when the system should reply: notifications run on the service main thread and lag when the UI stalls. */
const val SYSTEM_CALLBACK_GRACE_MS = 5_000L

/** Waiting for a gesture result must outlast the whole gesture: the latest-ending stroke (start offset + duration), plus [SYSTEM_CALLBACK_GRACE_MS]. */
fun gestureResultWaitMs(strokes: List<Pair<Long, Long>>): Long =
    (strokes.maxOfOrNull { (startAt, duration) -> startAt + duration } ?: 0L) + SYSTEM_CALLBACK_GRACE_MS
