package com.example.shiina.keepalive

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.os.PowerManager
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.SharedWakeLock
import com.example.shiina.core.run.WakeLockPort
import com.example.shiina.core.run.KeepAwake as CoreKeepAwake
import kotlinx.coroutines.CoroutineScope

/**
 * P32 — the Android screen wake lock (Shiina's ScreenWakeLock role): keeps the
 * (main) screen from extinguishing while a task works, so injected touches
 * are not dropped and the device does not fall to the keyguard between
 * steps. SCREEN_DIM_WAKE_LOCK holds the screen on but lets the system dim
 * it after its idle timeout and restore full brightness on touch; it is
 * deprecated in favour of window flags, but a background task has no
 * window of its own and a foreground-service-held dim lock still works.
 * No ACQUIRE_CAUSES_WAKEUP: the power key still turns the screen off, and
 * the task then waits for unlock through the normal gates. The 6h acquire
 * timeout is only a leak safety cap — task state releases long before it.
 */
class ScreenWakeLock(context: Context, tag: String = DEFAULT_TAG) : WakeLockPort {

    @Suppress("DEPRECATION") // SCREEN_DIM_WAKE_LOCK: deprecated for window flags, still the background-task level (Shiina parity)
    private val wakeLock: PowerManager.WakeLock? by lazy {
        val power = context.applicationContext
            .getSystemService(Context.POWER_SERVICE) as? PowerManager
        power?.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, tag)?.apply {
            setReferenceCounted(false)
        }
    }

    override fun acquire() {
        val lock = wakeLock ?: run {
            DiagLog.warn(TAG, "no PowerManager; screen wake lock unavailable")
            return
        }
        runCatching {
            if (!lock.isHeld) lock.acquire(MAX_HOLD_MS)
        }.onFailure { DiagLog.warn(TAG, "screen wake lock acquire failed", it) }
    }

    override fun release() {
        val lock = wakeLock ?: return
        runCatching { if (lock.isHeld) lock.release() }
            .onFailure { DiagLog.warn(TAG, "screen wake lock release failed", it) }
    }

    companion object {
        private const val TAG = "ShiinaScreenWake"
        const val DEFAULT_TAG = "shiina:task-screen"
        const val MAX_HOLD_MS = 6 * 60 * 60 * 1_000L
    }
}

/**
 * P32 — per-run wake-lock glue: binds core [CoreKeepAwake] policy (hold
 * while running/queued, grace-release while waiting on the user, release
 * at terminal) to the two Android locks, shared across concurrent runs
 * through core [SharedWakeLock] leases (first lease acquires, last
 * releases).
 *
 * - Screen lock: `keepThroughEnd = false` — terminal states release at
 *   once (the user is about to read the result on the phone).
 * - CPU lock (this package's [KeepAwake], a partial wake lock):
 *   `keepThroughEnd = true` — held from start until [RunWakeLocks.close],
 *   i.e. through result delivery/bookkeeping at run end.
 *
 * Host wiring (ChatLoopRunner, chat-owned — see the slice report snippet):
 * construct once per process with [create], call [newRun] beside the
 * per-run ManualControl, feed every TaskState to [RunWakeLocks.onState]
 * next to the existing `onState(state)` publish, and [RunWakeLocks.close]
 * on every terminal/cancel path.
 */
class TaskWakeLocks(
    screenPort: WakeLockPort,
    cpuPort: WakeLockPort,
    private val scope: CoroutineScope,
) {
    private val sharedScreen = SharedWakeLock(screenPort)
    private val sharedCpu = SharedWakeLock(cpuPort)

    /** One run's pair of core KeepAwake policies over fresh shared leases. */
    inner class RunWakeLocks {
        private val screen = CoreKeepAwake(sharedScreen.lease(), scope, keepThroughEnd = false)
        private val cpu = CoreKeepAwake(sharedCpu.lease(), scope, keepThroughEnd = true)

        fun onState(state: TaskState) {
            screen.onState(state)
            cpu.onState(state)
        }

        /** Terminal/cancel cleanup: releases both even when CPU holds through end. Idempotent via core. */
        fun close() {
            screen.close()
            cpu.close()
        }
    }

    fun newRun(): RunWakeLocks = RunWakeLocks()

    companion object {
        /** Live Android ports: screen-dim lock + this package's partial CPU lock. */
        fun create(context: Context, scope: CoroutineScope): TaskWakeLocks {
            val app = context.applicationContext
            return TaskWakeLocks(ScreenWakeLock(app), KeepAwake(app), scope)
        }
    }
}
