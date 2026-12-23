package com.example.shiina.keepalive

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.os.PowerManager
import com.example.shiina.core.run.WakeLockPort

/**
 * P32 — app-side KeepAwake: a plain partial WakeLock the host holds while a
 * task must not let the CPU sleep (WAKE_LOCK is declared in the manifest).
 *
 * Honest scope: a PARTIAL_WAKE_LOCK keeps the CPU awake with the screen off;
 * it does not hold the screen on (screen-on needs a window flag or a
 * reflexive wake lock, which burns the display during background tasks).
 * Wake locks are battery-expensive: prefer a timeout — every acquire here
 * takes one by default, and release is idempotent. The lock is not
 * reference-counted: acquire() while held is a no-op, so nested holders
 * must agree on one owner per task rather than stacking counts.
 *
 * Implements core [WakeLockPort] (Shiina's CpuWakeLock role): core
 * `KeepAwake.onState` policy acquires/releases through the no-arg port;
 * those acquisitions use the 6h safety cap below (normal release is by
 * task state, the cap only bounds a leaked hold), while explicit
 * `acquire(timeoutMs)` callers keep their own timeout. Wiring per run
 * lives in [TaskWakeLocks] (this file's companion glue in WakeLocks.kt).
 */
class KeepAwake(context: Context, tag: String = DEFAULT_TAG) : WakeLockPort {

    private val power: PowerManager? =
        context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val wakeLock: PowerManager.WakeLock? by lazy {
        power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)?.apply {
            setReferenceCounted(false)
        }
    }

    @Synchronized
    fun acquire(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean {
        val lock = wakeLock ?: run {
            DiagLog.warn(TAG, "no PowerManager; KeepAwake unavailable")
            return false
        }
        return runCatching {
            if (!lock.isHeld) lock.acquire(timeoutMs.coerceAtLeast(1L))
            true
        }.getOrElse {
            DiagLog.warn(TAG, "wake lock acquire failed", it)
            false
        }
    }

    /** Core [WakeLockPort] acquire: 6h safety cap (Shiina CpuWakeLock parity); task state releases long before it. */
    override fun acquire() {
        acquire(MAX_HOLD_MS)
    }

    @Synchronized
    override fun release() {
        val lock = wakeLock ?: return
        runCatching { if (lock.isHeld) lock.release() }
            .onFailure { DiagLog.warn(TAG, "wake lock release failed", it) }
    }

    @Synchronized
    fun isHeld(): Boolean = runCatching { wakeLock?.isHeld == true }.getOrDefault(false)

    companion object {
        private const val TAG = "ShiinaKeepAwake"
        const val DEFAULT_TAG = "shiina:task"
        const val DEFAULT_TIMEOUT_MS = 10 * 60 * 1_000L
        /** Safety cap for port acquisitions (leaked holds expire here; task state normally releases first). */
        const val MAX_HOLD_MS = 6 * 60 * 60 * 1_000L
    }
}
