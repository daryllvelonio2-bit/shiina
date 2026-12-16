package com.example.shiina.keepalive

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import com.example.shiina.a11y.AnyAppAccessibilityService
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.core.run.TaskRelock

/**
 * P32 — app-side host for core [TaskRelock]: feeds it the live main-screen
 * interaction count (ScreenAccessibility.mainInteractionCount) and the
 * KeyguardManager lock state, and executes a LOCK decision only through a
 * host-registered [lockNow] seam.
 *
 * Lock execution (P32, Shiina parity): Shiina has NO DeviceAdmin receiver
 * (grep of Shiina main sources finds no DeviceAdmin / lockNow /
 * DevicePolicyManager at all) — its TaskRelockOps locks via the
 * accessibility service's GLOBAL_ACTION_LOCK_SCREEN and polls for keyguard
 * confirmation. Mirrored here: [create] registers [lockNow] to perform that
 * global action on the connected accessibility service and poll
 * isKeyguardLocked briefly (Shiina's RELOCK_POLL_TRIES x RELOCK_POLL_MS). No
 * service connected, or the action refused/unconfirmed, makes lockNow
 * return false and evaluation surfaces [TaskRelock.Decision.WARN] — never a
 * fake lock. evaluate() confirms the obligation only after lockNow()
 * returned true *and* the keyguard actually reads locked.
 *
 * WAIT_IDLE handling is the caller's timer job: evaluate() returns the
 * decision; the host re-evaluates after an idle wait, calling
 * [idleElapsed] with the interaction count captured before that wait
 * (core only adopts it as the new baseline when nothing interacted).
 */
class TaskRelockHost(
    private val interactions: () -> Long,
    private val locked: () -> Boolean,
) {
    private val core = TaskRelock()

    /** Host-registered locker; [create] wires Shiina's accessibility lock (see KDoc). Null = WARN path. */
    @Volatile
    var lockNow: (() -> Boolean)? = null

    /** A task-driven unlock just completed: start the relock obligation at the current count. */
    fun onUnlocked() = core.unlocked(interactions())

    fun hasObligation(): Boolean = core.hasPending()

    /** Idle wait elapsed with no decision taken yet; true when core adopted [startInteractions] as baseline. */
    fun idleElapsed(startInteractions: Long): Boolean = core.acceptIdle(startInteractions, interactions())

    /**
     * One evaluation against live counts. [runsRemain] is the host's answer
     * to "is any task still running" (e.g. TaskCenter snapshot count > 0).
     *
     * Threading: a LOCK decision runs [lockNow] on the calling thread, and
     * the [create] locker's confirmation poll Thread.sleeps on that thread
     * (bounded 20x100ms) — unavoidable in this `() -> Boolean` seam, so
     * callers must evaluate off the main thread (TaskService launches its
     * finish-path evaluation on Dispatchers.Default).
     */
    fun evaluate(runsRemain: Boolean): TaskRelock.Decision {
        val locker = lockNow
        val decision = core.decide(
            runsRemain = runsRemain,
            locked = locked(),
            interactions = interactions(),
            canLock = locker != null,
        )
        if (decision != TaskRelock.Decision.LOCK || locker == null) return decision
        val lockedNow = runCatching { locker() && locked() }.getOrDefault(false)
        if (!lockedNow) return TaskRelock.Decision.WARN
        core.confirmed()
        return TaskRelock.Decision.LOCK
    }

    fun confirmedLocked() = core.confirmed()

    companion object {
        // Shiina TaskService RELOCK_POLL_TRIES / RELOCK_POLL_MS (confirmation poll).
        private const val RELOCK_POLL_TRIES = 20
        private const val RELOCK_POLL_MS = 100L

        /** Live Android seams, with Shiina's accessibility locker registered as [lockNow] (see class KDoc). */
        fun create(context: Context): TaskRelockHost {
            val app = context.applicationContext
            val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val lockedNow: () -> Boolean = { keyguard?.isKeyguardLocked ?: false }
            val host = TaskRelockHost(
                interactions = { ScreenAccessibility.mainInteractionCount() },
                locked = lockedNow,
            )
            host.lockNow = {
                val svc = AnyAppAccessibilityService.current()
                if (svc == null) {
                    false
                } else {
                    val accepted = runCatching {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                    }.getOrDefault(false)
                    if (!accepted) {
                        false
                    } else {
                        var locked = lockedNow()
                        var tries = 0
                        while (!locked && tries < RELOCK_POLL_TRIES) {
                            try {
                                Thread.sleep(RELOCK_POLL_MS)
                            } catch (e: InterruptedException) {
                                Thread.currentThread().interrupt()
                                break
                            }
                            locked = lockedNow()
                            tries++
                        }
                        locked
                    }
                }
            }
            return host
        }
    }
}
