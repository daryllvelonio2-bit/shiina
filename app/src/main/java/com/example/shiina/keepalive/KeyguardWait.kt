package com.example.shiina.keepalive

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * M36 — stream-driven unlock wait for gated runs, replacing the old
 * 500 ms keyguard poll in `chat/ChatLoopRunner`'s gate.
 *
 * [awaitUnlocked] suspends until the device is actually unlocked,
 * woken by the device-state stream ([DeviceStateWatcher]'s
 * `ACTION_USER_PRESENT` broadcast) instead of a timer. Every wake-up
 * re-reads the live keyguard state; a wake-up that does not clear the
 * lock simply waits for the next one. No timers, no polling, and
 * cancellation completes the suspension immediately.
 *
 * The wake-up source is [DeviceStateWatcher.onStateChanged], the
 * existing process-wide watcher started at app startup
 * (`ShiinaApplication` deferred block). Waiters chain onto whatever
 * handler was installed before them, so an existing consumer keeps
 * receiving events; if the watcher has not been started yet it is
 * started here (idempotent) and the previous handler is preserved.
 *
 * Race safety: the live lock state is re-checked before suspending
 * and after every wake, so an unlock that landed between the check
 * and the subscription is still seen on the next wake check instead
 * of being missed.
 */
object KeyguardWait {

    /** True when [action] is the user-unlocked broadcast. Pure; unit-tested. */
    fun isUnlockWakeAction(action: String?): Boolean =
        action == Intent.ACTION_USER_PRESENT

    /**
     * Suspend until [isLocked] reads false, woken only by unlock
     * signals from [context]'s device-state watcher. Returns at once
     * when already unlocked.
     */
    suspend fun awaitUnlocked(
        context: Context,
        isLocked: () -> Boolean,
    ) {
        if (!isLocked()) return
        val app = context.applicationContext
        com.example.shiina.core.run.awaitRunReady(
            isReady = { !isLocked() },
            suspendUntil = { awaitNextUnlock(app) },
        )
    }

    /**
     * One suspension that resumes on the next `USER_PRESENT` wake-up.
     * The handler chains to whatever was installed before this waiter
     * and is removed again on cancellation or wake, so concurrent
     * waiters and any pre-existing consumer keep working.
     */
    private suspend fun awaitNextUnlock(app: Context) {
        // Start the watcher if startup has not reached it yet; the
        // registration is idempotent and the previous handler is
        // preserved by the chaining below.
        runCatching { DeviceStateWatcher.start(app) }
        suspendCancellableCoroutine<Unit> { continuation ->
            val previous = DeviceStateWatcher.onStateChanged
            lateinit var chained: (DeviceStateWatcher.State, String?) -> Unit
            chained = { state, action ->
                // Preserve any handler installed before this waiter.
                previous?.invoke(state, action)
                if (isUnlockWakeAction(action) && continuation.isActive) {
                    if (DeviceStateWatcher.onStateChanged === chained) {
                        DeviceStateWatcher.onStateChanged = previous
                    }
                    continuation.resume(Unit)
                }
            }
            DeviceStateWatcher.onStateChanged = chained
            // Close the race: an unlock that landed between the caller's
            // live check and this subscription would otherwise wait for
            // the next USER_PRESENT. Re-check now that we are subscribed;
            // if already unlocked, wake at once (still via the chain
            // restore, so no handler leaks).
            if (continuation.isActive && DeviceStateWatcher.readState(app).let { !it.keyguardLocked && !it.deviceLocked }) {
                if (DeviceStateWatcher.onStateChanged === chained) {
                    DeviceStateWatcher.onStateChanged = previous
                }
                continuation.resume(Unit)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                if (DeviceStateWatcher.onStateChanged === chained) {
                    DeviceStateWatcher.onStateChanged = previous
                }
            }
        }
    }
}

/**
 * Top-level convenience used by `chat/ChatLoopRunner`'s gate lambda,
 * which closes over its run [Context]: suspend until [isLocked] is
 * false, driven by the device-state unlock stream. Cancellation
 * propagates from the suspension.
 */
suspend fun awaitUnlocked(
    context: Context,
    isLocked: () -> Boolean,
) = KeyguardWait.awaitUnlocked(context, isLocked)
