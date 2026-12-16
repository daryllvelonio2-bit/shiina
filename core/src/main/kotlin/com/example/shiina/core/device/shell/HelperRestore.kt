package com.example.shiina.core.device.shell

/**
 * Shiina's wish to the built-in helper: whether to revive it if its own process is killed ([revive]), and whether to write Shiina's accessibility service back into the system list before reviving ([accessibility]).
 * The helper cannot read Shiina's settings; it only recognizes the last copy Shiina handed over via Binder (see [RestoreWishSender]).
 */
data class RestoreWish(val revive: Boolean, val accessibility: Boolean) {
    /** Integer transmitted over AIDL. */
    val flags: Int get() = (if (revive) REVIVE else 0) or (if (accessibility) ACCESSIBILITY else 0)

    companion object {
        const val REVIVE = 1
        const val ACCESSIBILITY = 2

        /** The helper just started and Shiina has not handed over a wish yet: do nothing. */
        val NONE = RestoreWish(revive = false, accessibility = false)

        fun fromFlags(flags: Int) = RestoreWish(flags and REVIVE != 0, flags and ACCESSIBILITY != 0)

        /**
         * On abnormal death, restore capabilities the user was still using: the capsule always visible, a task running, or the accessibility service already on.
         * The last case also restores the service authorization; it must not repair only when the resident capsule or a task is present.
         * The accessibility service is written back only when the user has not turned off "Open accessibility for me" in Shiina ([accessibilityWanted])
         * and Shiina is indeed in the system list right now ([accessibilityOn]): what the user turned off in system settings while Shiina was alive is not turned back on for them.
         */
        fun of(
            capsuleAlways: Boolean,
            taskRunning: Boolean,
            accessibilityWanted: Boolean,
            accessibilityOn: Boolean,
        ): RestoreWish {
            val revive = capsuleAlways || taskRunning || accessibilityOn
            return RestoreWish(revive, revive && accessibilityWanted && accessibilityOn)
        }
    }
}

/**
 * Shiina side: hand the wish to the helper in hand. Hand over only when the helper changed (new Binder) or the wish changed; a failed handover is not recorded and retried next time.
 * [send] returns whether it was delivered.
 */
class RestoreWishSender<T : Any>(private val send: (T, RestoreWish) -> Boolean) {
    private var shell: T? = null
    private var sent: RestoreWish? = null

    @Synchronized
    fun update(current: T?, wish: RestoreWish) {
        if (current == null) {
            shell = null
            sent = null
            return
        }
        if (current === shell && wish == sent) return
        if (send(current, wish)) {
            shell = current
            sent = wish
        } else {
            shell = null
            sent = null
        }
    }
}

/** What the helper tells Shiina at handoff: when it last revived it, how many times within the recent window, and when it last gave up for reviving too often (wall-clock ms, 0 meaning none). */
data class HelperRestoreReport(val lastRestoredAtMs: Long, val recent: Int, val gaveUpAtMs: Long) {
    val empty: Boolean get() = lastRestoredAtMs == 0L && gaveUpAtMs == 0L
}

/**
 * Helper side: when Shiina's process is gone and has not returned after [GRACE_MS], decide whether to revive it.
 * Look only at the last [RestoreWish] Shiina handed over and whether the system marks the package force-stopped; revive at most [maxAttempts] times within [windowMs], and stop when a revived process dies again immediately, waiting out the window.
 */
class HelperRestorePolicy(
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val windowMs: Long = WINDOW_MS,
) {
    enum class Decision {
        Restore,
        /** Shiina did not ask (the user explicitly quit, or no capability still in use needs restoring). */
        NotWanted,
        /** The user force-stopped Shiina in system settings; this death must not be auto-revived like an abnormal death. */
        ForceStopped,
        /** During the wait Shiina came back on its own (or is handing off). */
        AppBack,
        /** Revived too often recently: Shiina dies again as soon as it comes up; stop reviving. */
        BackedOff,
    }

    private val attempts = ArrayDeque<Long>()
    private var lastRestoredAt = 0L
    private var gaveUpAt = 0L

    @Synchronized
    fun decide(wish: RestoreWish, appBack: Boolean, now: Long, forceStopped: Boolean = false): Decision {
        if (appBack) return Decision.AppBack
        if (forceStopped) return Decision.ForceStopped
        if (!wish.revive) return Decision.NotWanted
        prune(now)
        if (attempts.size >= maxAttempts) {
            gaveUpAt = now
            return Decision.BackedOff
        }
        attempts.addLast(now)
        lastRestoredAt = now
        return Decision.Restore
    }

    @Synchronized
    fun report(now: Long): HelperRestoreReport {
        prune(now)
        return HelperRestoreReport(lastRestoredAt, attempts.size, gaveUpAt)
    }

    private fun prune(now: Long) {
        // Also clear when the clock steps backward: when things cannot be seen clearly, do not count
        while (attempts.isNotEmpty() && (now - attempts.first() >= windowMs || now < attempts.first())) attempts.removeFirst()
    }

    companion object {
        /** Wait this long after Shiina dies first: the system or user may reopen it immediately, and then the helper need not act. */
        const val GRACE_MS = 8_000L
        const val MAX_ATTEMPTS = 3
        const val WINDOW_MS = 10 * 60_000L
    }
}

/** Command to write the accessibility service back before the helper revives Shiina (stock Android settings syntax). */
object RestoreCommands {
    const val ENABLE_ACCESSIBILITY = "settings put secure accessibility_enabled 1"

    /** Append Shiina when absent from the list (other services untouched), otherwise only turn the master switch on; [current] is the verbatim `settings get` output. */
    fun accessibility(current: String?, component: String): List<String> =
        if (AccessibilityList.contains(current, component)) listOf(ENABLE_ACCESSIBILITY)
        else PermissionCommands.writeAccessibility(AccessibilityList.with(current, component))
}

/** Accessibility-service problem seen at Shiina startup: removed from the system list, or listed but never binding. */
enum class A11yLoss { Removed, Unbound }

/** The accessibility-service problem last seen at Shiina startup, and its time (wall-clock ms). */
data class A11yLossRecord(val loss: A11yLoss, val atMs: Long)

object A11yStartCheck {
    /** How long to wait for the service to connect: just-started processes usually bind within a few seconds. */
    const val CONNECT_WAIT_MS = 5_000L

    /**
     * [initial] is how things looked when Shiina just started, [connectedSoon] whether it connected within [CONNECT_WAIT_MS];
     * [expected] false (the service never connected, e.g. not set up yet) does not count as a problem.
     */
    fun loss(initial: A11yObservation, connectedSoon: Boolean, expected: Boolean): A11yLoss? = when {
        !expected || initial.connected -> null
        !initial.enabled -> A11yLoss.Removed
        !connectedSoon -> A11yLoss.Unbound
        else -> null
    }
}
