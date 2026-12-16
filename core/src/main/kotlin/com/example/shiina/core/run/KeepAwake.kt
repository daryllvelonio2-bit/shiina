package com.example.shiina.core.run

import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Taking/releasing a wake lock. The implementation is the host's (PowerManager screen lock / CPU lock, built in the app task slice);
 * core defines only the shape and the take/release rules by task state. P32 (pure core; host supplies the lock).
 */
interface WakeLockPort {
    fun acquire()
    fun release()
}

/**
 * While a task runs, the screen does not turn off: hold the screen wake lock, change no system setting, and change no brightness.
 * After the screen turns off, the system discards injected touches and then locks, so the screen must not auto-off while the Agent works;
 * but when the user is not operating, the screen need not stay fully bright; at the system's timeout it dims as usual (lock selection lives in the host implementation).
 *
 * Held only while Running (including waiting for another task to finish with an app) and while queued behind another task waiting for a virtual display. While waiting for takeover/answer/continue/unlock, the screen need not stay lit for the Agent,
 * then released after keeping [GRACE_MS] (the user is probably about to handle it; do not let the screen turn off before their eyes); re-held when the task resumes running.
 * End, failure, and cancel release immediately. The lock follows the process: when the host exits abnormally, the system reclaims it automatically, with no persistence or recovery needed.
 * The user can still turn the screen off with the power key (the host implementation carries no ACQUIRE_CAUSES_WAKEUP); the task side's gate then makes the task wait for unlock.
 *
 * CPU The CPU lock uses the same rules, except keepThroughEnd: hold from start through task finish (result delivered, ledger written),
 * and likewise release after the grace period while waiting for you, so a task waiting for an answer does not hold the CPU all night.
 */
class KeepAwake(
    private val lock: WakeLockPort,
    private val scope: CoroutineScope,
    /** Still held at a terminal state (and pre-start Idle) until [close]: the CPU lock must last until the result is delivered and the ledger written; the screen lock need not. */
    private val keepThroughEnd: Boolean = false,
    private val graceMs: Long = GRACE_MS,
) {
    private var held = false
    private var pendingRelease: Job? = null
    private var closed = false

    @Synchronized
    fun onState(state: TaskState) {
        if (closed) return
        when (state) {
            is TaskState.Running -> hold()
            // Queued behind another task waiting for a virtual display: still working, needing nothing from you, so still held;
            // if released after the grace period, when that task ends and releases its share the screen might turn off on the spot, leaving only an unlock wait when screen creation resumes work.
            // Waiting for a phone seat does not count: how long it takes is uncertain (the seat holder may be waiting for your reply), so do not hold the screen for another task; after getting a seat, a dark screen goes through the normal unlock
            is TaskState.Held -> if (state.reason.queued) hold() else releaseLater()
            TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> if (keepThroughEnd) hold() else release()
            else -> releaseLater()
        }
    }

    private fun hold() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (!held) {
            lock.acquire()
            held = true
        }
    }

    private fun releaseLater() {
        if (held && pendingRelease == null) {
            pendingRelease = scope.launch {
                delay(graceMs)
                synchronized(this@KeepAwake) {
                    pendingRelease = null
                    release()
                }
            }
        }
    }

    @Synchronized
    fun release() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (held) {
            lock.release()
            held = false
        }
    }

    /** Task ended: release, and ignore any state arriving later (a late publish from a side coroutine cannot retake the lock). */
    @Synchronized
    fun close() {
        closed = true
        release()
    }

    companion object {
        const val GRACE_MS = 30_000L
    }
}

/**
 * Several tasks share one wake lock: each task takes a [lease]; the first holding acquires it, the last releasing releases it.
 * Each share records whether it took one, so duplicate acquires or releases do not over-count.
 */
class SharedWakeLock(private val lock: WakeLockPort) {
    private var count = 0

    fun lease(): WakeLockPort = object : WakeLockPort {
        private var held = false

        override fun acquire() {
            synchronized(this@SharedWakeLock) {
                if (held) return
                held = true
                if (count++ == 0) lock.acquire()
            }
        }

        override fun release() {
            synchronized(this@SharedWakeLock) {
                if (!held) return
                held = false
                if (--count == 0) lock.release()
            }
        }
    }
}
