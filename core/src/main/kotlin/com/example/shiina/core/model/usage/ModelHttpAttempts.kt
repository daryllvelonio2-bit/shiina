package com.example.shiina.core.model.usage

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * How many inference requests one logical model call actually handed to the HTTP client.
 * Adapter-internal compatibility retries and outer retries pass the same counting point; it lives only in the current call's coroutine context and never accumulates across calls.
 */
internal class ModelHttpAttempts(
    /** Called before the second and later requests within one logical call (parameter: how many already sent); throwing means do not send. */
    private val beforeRetry: ((started: Int) -> Unit)? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelHttpAttempts>

    private val count = AtomicInteger()
    val started: Int get() = count.get()

    fun start() {
        count.get().let { if (it > 0) beforeRetry?.invoke(it) }
        count.incrementAndGet()
    }
}
