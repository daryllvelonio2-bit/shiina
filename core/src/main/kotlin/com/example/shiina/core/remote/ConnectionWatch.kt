package com.example.shiina.core.remote

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Whether the connection behind one request is still there: [awaitGone] returns when the other side
 * gave up on this call and closed the connection (or when Tailscale / adb forwarding it for the other
 * side did). Only calls that wait a long time look at it ([awaitGone] starts watching the first time it
 * is called), so an ordinary request spends no extra thread. Requests that came over a gateway have no
 * connection to watch, so they get null instead of this.
 */
class ConnectionWatch(private val begin: (ConnectionWatch) -> Unit) {
    private val gone = CompletableDeferred<Unit>()
    private val started = AtomicBoolean(false)

    val isGone: Boolean get() = gone.isCompleted

    suspend fun awaitGone() {
        if (started.compareAndSet(false, true)) begin(this)
        gone.await()
    }

    fun markGone() {
        gone.complete(Unit)
    }
}