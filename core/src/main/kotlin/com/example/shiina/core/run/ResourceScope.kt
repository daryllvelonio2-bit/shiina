package com.example.shiina.core.run

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * A set of system resources that live and die together (virtual screens, web displays, etc.): created via
 * [acquire] and registered the moment they are built, released in reverse registration order on [close].
 * "Build it, hand it back to the caller, then record it in a field" has a suspension point in between; if
 * the task is cancelled right there, nobody remembers to release what was built. Registering in the same
 * stretch of code that builds it leaves no such gap. Usable from any thread; each resource is released
 * exactly once, and [close] may be called repeatedly.
 */
class ResourceScope {
    private class Entry(val context: CoroutineContext, val release: suspend () -> Unit)

    private val lock = Any()
    private val entries = ArrayList<Entry>()
    private var closed = false

    /**
     * Calls [create] in [context], registers the resource immediately once built, and calls [release] in
     * [context] again at teardown. Even if the task is cancelled after building (the cancellation is thrown
     * on hand-back), the resource already belongs to the scope. One built after the scope closed is released
     * at once and [IllegalStateException] is thrown.
     */
    suspend fun <T> acquire(context: CoroutineContext, release: (T) -> Unit, create: suspend () -> T): T =
        withContext(context) {
            val made = create()
            val owned = synchronized(lock) { if (!closed) entries += Entry(context) { release(made) }; !closed }
            if (!owned) {
                release(made)
                throw IllegalStateException("resource scope already closed")
            }
            made
        }

    /**
     * IMP-135: register a teardown callback that runs (in registration
     * order, reverse of creation) when this scope closes — e.g. finishing a
     * child trace archive and discarding a child's virtual-port marks.
     * Run exactly once, in [close], under [NonCancellable]; a callback
     * registered after close runs immediately.
     */
    fun onClose(release: suspend () -> Unit) {
        val owned = synchronized(lock) { if (!closed) entries += Entry(kotlin.coroutines.EmptyCoroutineContext) { release() }; !closed }
        // Late registration (scope already closing): run now, blocking.
        // close() drains registered entries under NonCancellable; a late
        // callback can only run here, and onClose callers are teardown
        // paths where a bounded block beats a leaked resource.
        if (!owned) kotlinx.coroutines.runBlocking { release() }
    }

    /** Releases everything in reverse registration order; one failure does not affect the rest, and the first error is thrown afterwards. Not interrupted by cancellation. */
    suspend fun close() {
        val todo = synchronized(lock) {
            closed = true
            entries.asReversed().toList().also { entries.clear() }
        }
        var failure: Throwable? = null
        for (e in todo) {
            try {
                withContext(e.context + NonCancellable) { e.release() }
            } catch (t: Throwable) {
                failure?.addSuppressed(t) ?: run { failure = t }
            }
        }
        failure?.let { throw it }
    }
}
