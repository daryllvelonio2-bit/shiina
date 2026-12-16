package com.example.shiina.core.agent

import com.example.shiina.core.net.ProxyFailure
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelErrors
import kotlin.random.Random

/**
 * Whether a model call's transient failure should be retried, and how long to wait. Transient failures: rate limit (429), server errors (5xx), unreachable / broken connection / timeout,
 * a streamed reply whose connection dropped before finishing (the reply is not yet in history and no tool ran, so resending is safe).
 * Other errors (Key, quota, model name, content refused, other 4xx, unparseable) stay the same on retry and are not retried; context-too-long is handled by compaction.
 * When a rate limit carries Retry-After, wait by it (capped); otherwise exponential backoff with jitter, at most [maxRetries] retries per call.
 * Total retry-wait time within one task is capped at [taskWaitBudgetMs] (5 minutes by default, just a safety net): once used up, further errors are delivered without waiting.
 * Pure function: jitter comes from [jitter] (0..1), fixed values in tests.
 */
class RetryPolicy(
    val maxRetries: Int = 3,
    private val baseMs: Long = 1_000,
    private val maxBackoffMs: Long = 8_000,
    private val retryAfterCapMs: Long = 30_000,
    /** Cap on all retry waiting summed within one task. */
    val taskWaitBudgetMs: Long = 5 * 60_000,
    private val jitter: () -> Double = { Random.nextDouble() },
) {
    init {
        require(maxRetries >= 0 && baseMs > 0 && maxBackoffMs >= baseMs && retryAfterCapMs >= MIN_RETRY_AFTER_MS && taskWaitBudgetMs >= 0)
    }

    /**
     * After this call already retried [retriesSoFar] times it hit [e] again, and this task has waited [waitedInTaskMs] for retries: returns milliseconds to wait before retrying;
     * null when retrying is wrong (not transient, retry count reached, or this wait would exceed the task wait cap).
     * [maxRetries] may be temporarily lowered within this call (when a next group member exists, each member is tried only once).
     */
    fun delayFor(e: Throwable, retriesSoFar: Int, waitedInTaskMs: Long = 0, maxRetries: Int = this.maxRetries): Long? {
        if (retriesSoFar >= maxRetries || !transient(e)) return null
        val wait = (e as? ModelError.RateLimited)?.retryAfterMs?.coerceIn(MIN_RETRY_AFTER_MS, retryAfterCapMs) ?: run {
            val ceiling = minOf(maxBackoffMs, baseMs shl minOf(retriesSoFar, 20))
            // Half fixed, half random: several tasks failing together will not collide again at the same instant
            ceiling / 2 + (ceiling / 2 * jitter().coerceIn(0.0, 1.0)).toLong()
        }
        return wait.takeIf { waitedInTaskMs + it <= taskWaitBudgetMs }
    }

    companion object {
        private const val MIN_RETRY_AFTER_MS = 1_000L

        /** No retry: deliver the error (a lightweight-model error sends this step straight to the main model). */
        val NONE = RetryPolicy(maxRetries = 0)

        /** A transient failure; resending the same request shortly may succeed. */
        fun transient(e: Throwable): Boolean = ModelErrors.transient(e)

        /** Name of this failure in the run record. */
        fun label(e: Throwable): String = when (e) {
            is ModelError.RateLimited -> "rate_limited"
            is ModelError.Network -> "network"
            is ModelError.StreamCut -> "stream_cut"
            is ModelError.BadResponse -> if (e.inStream) "stream_bad_response" else "BadResponse"
            is ModelError.Server -> "server_${e.status}"
            is ModelError.Proxy -> if (e.failure == ProxyFailure.Unreachable) "proxy_unreachable" else "proxy_auth"
            else -> e::class.simpleName.orEmpty()
        }
    }
}
