package com.example.shiina.core.workspace

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Owner of the `files/sandbox/` tree: anyone writing into the tree first obtains permission here. One instance per process, supplied by App and passed to writers via constructor parameters.
 *
 * - [exclusive]: structural changes or wholesale deletion (install/unpack/root-filesystem swap, reset, clearing or deleting a workspace; via `SandboxDirs.exclusiveWrite` in App). No other writer holds it concurrently.
 * - [shared]: additions into the existing tree (skill sync, running commands, web downloads, attachment imports). Many may hold it at once,
 *   but it is mutually exclusive with [exclusive]: mid-reset, nobody creates directories inside (which would make the final rmdir fail with ENOTEMPTY).
 *
 * While someone waits for [exclusive], new [shared] requests queue behind it, so resets cannot starve under endless commands.
 * Re-acquiring within a coroutine chain that already holds either kind passes straight through; nested calls never deadlock themselves.
 *
 * - [lease]: a shared lease for long-lived processes (sandbox stdio MCP servers), held as long as they live, but revocable:
 *   as soon as [exclusive] gets in, all leases are revoked (holders are told to stop their processes and the permit is released immediately), never blocked for tens of minutes by one long-lived process;
 *   leaked leases cannot block a reset either. After a root-filesystem swap or workspace clear the process could not run anyway; stopping it beats letting it run on deleted directories.
 */
class SandboxTree {
    /** Must hold it to proceed: [shared] is held briefly, [exclusive] for the whole operation, so new readers wait while a writer queues. */
    private val entry = Mutex()
    /** Locked while any [shared] is in use. */
    private val noShared = Mutex()
    private val count = Mutex()
    private var holders = 0

    /** Which trees' permits this coroutine chain currently holds. */
    private class Held(val trees: Set<SandboxTree>) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Held>
    }

    private suspend fun heldTrees() = currentCoroutineContext()[Held]?.trees.orEmpty()

    suspend fun <T> exclusive(block: suspend () -> T): T {
        val held = heldTrees()
        if (this in held) return block()
        return entry.withLock {
            revokeLeases()
            noShared.withLock { withContext(Held(held + this)) { block() } }
        }
    }

    /** Registered leases (including still-queued ones); [exclusive] holding [entry] revokes them one by one. */
    private val leases = LinkedHashSet<Lease>()

    /**
     * A long-held shared permit, released on [Lease.close]. When [exclusive] needs it, [onRevoke] is called first (on an IO thread; may block waiting for process exit)
     * before the permit is released; the holder's later close still succeeds. A lease revoked while queued re-acquires after that [exclusive]; a handed-back lease was never revoked at acquisition time.
     * Anything the holder starts after acquiring a lease must re-check [Lease.revoked] itself: revocation may land exactly between acquisition and start.
     */
    suspend fun lease(onRevoke: () -> Unit): Lease {
        check(this !in heldTrees()) { "lease() must not be called while holding the tree" }
        while (true) {
            val lease = Lease(onRevoke)
            // Register before queueing: leases waiting at the gate still receive revocation, leaving no gap where a permit is held but unregistered and blocks a reset
            synchronized(leases) { leases += lease }
            val acquired = CompletableDeferred<Boolean>()
            val holder = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                try {
                    shared {
                        acquired.complete(lease.markHeld())
                        lease.released.await()
                    }
                } finally {
                    synchronized(leases) { leases -= lease }
                    acquired.complete(false)
                }
            }
            val ok = try {
                acquired.await()
            } catch (e: Throwable) {
                lease.close()
                holder.cancel()
                throw e
            }
            if (ok) return lease
        }
    }

    private suspend fun revokeLeases() {
        val all = synchronized(leases) { leases.toList() }
        if (all.isEmpty()) return
        withContext(Dispatchers.IO + NonCancellable) { for (l in all) l.revoke() }
    }

    /** See [lease]. */
    class Lease internal constructor(private val onRevoke: () -> Unit) : java.io.Closeable {
        internal val released = CompletableDeferred<Unit>()
        private var held = false

        /** Revoked by [exclusive]; after revocation the permit is already released and the holder must not write into the tree. */
        @Volatile var revoked = false
            private set

        /** Call at acquisition: returns false if already revoked before this. */
        internal fun markHeld(): Boolean = synchronized(this) { if (revoked) { released.complete(Unit); false } else { held = true; true } }

        internal fun revoke() {
            val wasHeld = synchronized(this) {
                if (revoked || released.isCompleted) return
                revoked = true
                held
            }
            // A still-queued lease needs no stopping: it queues behind this one and re-acquires afterwards
            if (wasHeld) runCatching { onRevoke() }
            released.complete(Unit)
        }

        override fun close() { released.complete(Unit) }
    }

    suspend fun <T> shared(block: suspend () -> T): T {
        val held = heldTrees()
        if (this in held) return block()
        entry.withLock { count.withLock { if (holders++ == 0) noShared.lock() } }
        try {
            return withContext(Held(held + this)) { block() }
        } finally {
            withContext(NonCancellable) { count.withLock { if (--holders == 0) noShared.unlock() } }
        }
    }
}
