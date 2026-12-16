package com.example.shiina.core.run

import com.example.shiina.core.screen.uistate.AppWait
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.locks.ReentrantLock

/**
 * Shared in-process resources (pure-core subset): app occupancy and waiting between tasks, and the clipboard lock.
 * Shiina's version also carries a web tab budget and a takeover queue; those stay
 * host-owned (there is no TabBudget/TakeoverQueue in :core), so they are
 * deliberately absent here rather than faked. P26.
 */
class ResourceScheduler(
    /** Lock for clipboard read/write mutual exclusion (held by the host while giving/taking the clipboard). */
    val clipboard: ReentrantLock = ReentrantLock(true),
) {
    /** App(App (package name, another user's written as "package@user") -> the task holding it. */
    private val apps = HashMap<String, String>()
    /** Tasks waiting for another task to release an app -> the app they wait for. */
    private val waiting = HashMap<String, String>()
    /** When a task releases its app, add one: waiting tasks re-check at once instead of waiting for the next poll. */
    private val released = MutableStateFlow(0L)

    /** Occupancy and checking are under the same lock; takeover is allowed when the app was released or closed by another task. */
    @Synchronized
    fun reserveApp(packageName: String, owner: String, holderActive: (String) -> Boolean, stillUsed: () -> Boolean): Boolean {
        if (!appFree(packageName, owner, holderActive, stillUsed)) return false
        apps[packageName] = owner
        return true
    }

    /** [owner] Whether [owner] can now take [packageName]: nobody holds it, it holds it itself, or the holding task is gone or no longer uses it ([stillUsed] false). Check only, do not take. */
    @Synchronized
    fun appFree(packageName: String, owner: String, holderActive: (String) -> Boolean, stillUsed: () -> Boolean): Boolean {
        val holder = apps[packageName]
        return holder == null || holder == owner || !holderActive(holder) || !stillUsed()
    }

    @Synchronized fun releaseOwner(owner: String) {
        waiting.remove(owner)
        if (apps.values.removeAll { it == owner }) released.value++
    }

    @Synchronized fun appHolder(packageName: String): String? = apps[packageName]

    /**
     * [owner] [owner] waits for [packageName] to be released, at most [timeoutMs]. [free] is the caller's full judgment (besides registration, it also looks at other screens),
     * checked every [pollMs], and immediately again when a task releases an app. Wait only, do not take: once free, the caller takes and opens it itself.
     *
     * Mutually waiting tasks do not wait: when the holding task (following "who waits for whose app" down the chain) finally waits for an app in [owner]'s hands,
     * return [AppWait.WouldDeadlock]; checking and registering share one lock, so of two tasks starting to wait at once, the later one sees the earlier.
     * [holderActive] [holderActive] tells whether the holding task is still there (absent ones do not count as holding).
     */
    suspend fun awaitApp(
        packageName: String, owner: String, timeoutMs: Long,
        holderActive: (String) -> Boolean, free: suspend () -> Boolean, pollMs: Long = POLL_MS,
    ): AppWait {
        if (!startWaiting(owner, packageName, holderActive)) return AppWait.WouldDeadlock
        try {
            return withTimeoutOrNull(timeoutMs) {
                while (!free()) {
                    val seen = released.value
                    withTimeoutOrNull(pollMs) { released.first { it != seen } }
                }
                AppWait.Free
            } ?: AppWait.TimedOut
        } finally {
            stopWaiting(owner)
        }
    }

    @Synchronized private fun startWaiting(owner: String, packageName: String, holderActive: (String) -> Boolean): Boolean {
        if (wouldDeadlock(owner, packageName, holderActive)) return false
        waiting[owner] = packageName
        return true
    }

    @Synchronized private fun stopWaiting(owner: String) {
        waiting.remove(owner)
    }

    /** From [packageName]'s holder, follow "which app of whose it waits for" downward; looping back to [owner] means mutual waiting. */
    private fun wouldDeadlock(owner: String, packageName: String, holderActive: (String) -> Boolean): Boolean {
        fun holderOf(pkg: String) = apps[pkg]?.takeIf(holderActive)
        var holder = holderOf(packageName)?.takeIf { it != owner } ?: return false
        val seen = HashSet<String>()
        while (seen.add(holder)) {
            val next = holderOf(waiting[holder] ?: return false) ?: return false
            if (next == owner) return true
            holder = next
        }
        return false
    }

    private companion object {
        /** An app closing itself on another screen does not notify here: re-check after this interval. */
        const val POLL_MS = 1_000L
    }
}
