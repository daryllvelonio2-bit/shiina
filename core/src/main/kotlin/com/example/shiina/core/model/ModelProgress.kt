package com.example.shiina.core.model

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Signs that one model call is still moving: [HttpSupport] records every HTTP request sent, every reply received, and every block of body bytes (streamed or not).
 * Lives in the call's coroutine context (retries, key rotation, and group failover all happen in the same coroutine and count together); read-only counting that never changes how the call runs.
 */
internal class ModelProgress : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelProgress>

    private val count = AtomicLong()
    val ticks: Long get() = count.get()

    fun tick() {
        count.incrementAndGet()
    }
}

/**
 * Run [block], cutting it off and returning null only when it made no progress at all for a whole [quietMs] milliseconds (see [ModelProgress]).
 * A call that is still moving (retrying, failing over within a group, streaming text) is waited on; only a call silent throughout -- one that would hang forever -- can be cut.
 * Callers give [quietMs] as the used model's per-request read timeout plus margin: each request itself waits at most one read timeout, so calls that used to finish are never cut.
 */
internal suspend fun <T : Any> untilQuiet(quietMs: Long, block: suspend () -> T): T? = coroutineScope {
    val progress = ModelProgress()
    val call = async(progress) { block() }
    var seen: Long
    var done: T?
    do {
        seen = progress.ticks
        done = withTimeoutOrNull(quietMs) { call.await() }
    } while (done == null && progress.ticks != seen)
    if (done == null) call.cancel()
    done
}
