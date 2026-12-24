package com.example.shiina.keepalive

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellableContinuation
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
 * (`ShiinaApplication` deferred block). Concurrent waiters share a
 * single dispatcher installed over whatever handler preceded the
 * first waiter, so an existing consumer keeps receiving events; the
 * dispatcher is removed again when the last waiter leaves, and if the
 * watcher has not been started yet it is started here (idempotent).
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
     * Concurrent waiters share one installed dispatcher (see
     * [installDispatcher]): each waiter registers its continuation in
     * [waiters] and the dispatcher resumes and drops exactly the
     * registrations it wakes, so a waiter finishing out of order only
     * ever removes itself — the handler installed before the first
     * waiter (the pre-existing consumer) is restored only when the
     * last waiter leaves, never a finished waiter's stale chain.
     *
     * Registration order matters for the cancellation path:
     * [CancellableContinuation.invokeOnCancellation] is registered
     * only after the waiter is added, so a cancellation racing the
     * registration cannot be missed — cancellation disposes the
     * suspension and [removeWaiter] then drops the registration.
     */
    private suspend fun awaitNextUnlock(app: Context) {
        // Start the watcher if startup has not reached it yet; the
        // registration is idempotent and the previous handler is
        // preserved by the dispatcher install below.
        runCatching { DeviceStateWatcher.start(app) }
        suspendCancellableCoroutine<Unit> { continuation ->
            installDispatcher()
            synchronized(lock) { waiters.add(continuation) }
            continuation.invokeOnCancellation { removeWaiter(continuation) }
            // Close the race: an unlock that landed between the caller's
            // live check and this subscription would otherwise wait for
            // the next USER_PRESENT. Re-check now that we are subscribed;
            // if already unlocked, wake at once (still removing only
            // this registration, so no other waiter is disturbed).
            if (continuation.isActive && DeviceStateWatcher.readState(app).let { !it.keyguardLocked && !it.deviceLocked }) {
                removeWaiter(continuation)
                continuation.resume(Unit)
            }
        }
    }

    /** Guards [waiters], [dispatcherInstalled] and [previousHandler]. */
    private val lock = Any()

    /** Live waiter continuations, in registration order. Guarded by [lock]. */
    private val waiters = mutableListOf<CancellableContinuation<Unit>>()

    /** Handler captured when the dispatcher was installed. Guarded by [lock]. */
    private var previousHandler: ((DeviceStateWatcher.State, String?) -> Unit)? = null

    /** True while [dispatcher] is the installed [DeviceStateWatcher.onStateChanged]. Guarded by [lock]. */
    private var dispatcherInstalled = false

    /**
     * The single shared handler installed while any waiter is
     * suspended. Forwards every event to the handler captured at
     * install time (the pre-existing consumer), then — on an unlock
     * wake — resumes every still-active waiter and clears the
     * registry. Resuming outside [lock] avoids re-entrant
     * registration from resumed coroutines while the lock is held.
     */
    private val dispatcher: (DeviceStateWatcher.State, String?) -> Unit = { state, action ->
        val previous = synchronized(lock) { previousHandler }
        previous?.invoke(state, action)
        if (isUnlockWakeAction(action)) {
            val woken = synchronized(lock) {
                val active = waiters.filter { it.isActive }
                waiters.clear()
                // Last waiter(s) leaving via wake: restore the captured
                // handler now (the cancellation path in removeWaiter
                // cannot, they are already resumed and gone).
                if (active.isNotEmpty() && dispatcherInstalled) {
                    if (DeviceStateWatcher.onStateChanged === dispatcher) {
                        DeviceStateWatcher.onStateChanged = previousHandler
                    }
                    previousHandler = null
                    dispatcherInstalled = false
                }
                active
            }
            if (woken.isNotEmpty()) {
                woken.forEach { it.resume(Unit) }
            }
        }
    }

    /**
     * Installs [dispatcher] as the device-state handler the first
     * time a suspension starts, capturing whatever handler preceded
     * it. Later concurrent waiters reuse the installed dispatcher, so
     * the chain never grows per waiter.
     */
    private fun installDispatcher() {
        synchronized(lock) {
            if (dispatcherInstalled) return
            previousHandler = DeviceStateWatcher.onStateChanged
            DeviceStateWatcher.onStateChanged = dispatcher
            dispatcherInstalled = true
        }
    }

    /**
     * Drops [continuation]'s registration; when the last waiter
     * leaves, restores the handler captured at install time — but
     * only if the dispatcher is still the installed handler, so a
     * handler installed over it meanwhile is never clobbered.
     */
    private fun removeWaiter(continuation: CancellableContinuation<Unit>) {
        synchronized(lock) {
            waiters.remove(continuation)
            if (waiters.isEmpty() && dispatcherInstalled) {
                if (DeviceStateWatcher.onStateChanged === dispatcher) {
                    DeviceStateWatcher.onStateChanged = previousHandler
                }
                previousHandler = null
                dispatcherInstalled = false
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
