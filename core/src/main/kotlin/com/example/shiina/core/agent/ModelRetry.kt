package com.example.shiina.core.agent

import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.net.RateLimitGovernor
import kotlinx.coroutines.delay

/**
 * Whether a transient failure on the same model within one call should be retried, and for how long. Shared by the task main loop ([ModelCaller]) and the foreground ([RetryingChatModel]),
 * instead of each writing its own.
 *
 * - A rate limit (429) goes into process-level cooldown ([RateLimitGovernor]); other tasks, the foreground, and subagents wait together; [beforeSend] waits it out before the next send instead of sleeping separately.
 *   When more members or fallbacks can be switched to ([hasNext]), give only one chance, and when Retry-After exceeds [RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS] hand over and switch directly;
 *   at the start of the next call, when this model still needs that much cooldown and later models need less, switch first ([skipCooling]).
 * - Other transient failures (5xx, network, stream break, bad in-stream frames, proxy unreachable) back off by [RetryPolicy.delayFor], waited out via [pause].
 * - All bounded by [RetryPolicy.taskWaitBudgetMs]: the caller passes how long this round has already waited.
 */
internal class ModelRetry(
    private val policy: RetryPolicy,
    private val maxRetries: Int = policy.maxRetries,
    private val hasNext: Boolean = false,
) {
    /** How many times this call has already retried on this model. */
    var retries = 0
        private set

    /** Milliseconds to wait before retrying after [e]; null when not retrying (not transient, or retry/wait caps reached). [waited] is time already waited for retries this round. */
    fun waitAfter(e: ModelError, model: String, waited: Long): Long? {
        val wait = if (e is ModelError.RateLimited) {
            val wait = RateLimitGovernor.reportRateLimited(model, e.retryAfterMs)
            val withinRetryLimit = retries < maxRetries && (!hasNext || retries < RATE_LIMIT_FAILOVER_RETRIES)
            val withinWaitLimit = !hasNext || wait <= RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS
            if (!withinRetryLimit || !withinWaitLimit || waited + wait > policy.taskWaitBudgetMs) return null
            wait
        } else {
            policy.delayFor(e, retries, waited, maxRetries) ?: return null
        }
        retries += 1
        return wait
    }

    /** [waitAfter] keyed by the model's (provider, model) governor key (IMP-159). */
    fun waitAfter(e: ModelError, model: ChatModel, waited: Long): Long? =
        waitAfter(e, model.rateLimitKey, waited)

    /** Wait the time [waitAfter] gives: rate-limit cooldown is waited by [beforeSend] before the next send, here only other backoffs wait. Cancelling ends this. */
    suspend fun pause(e: ModelError, wait: Long) {
        if (e !is ModelError.RateLimited) delay(wait)
    }

    companion object {
        /** When more group members or fallbacks can be switched to, give the current model only one 429 retry chance, avoiding burning the wait budget in a single model's cooldown. */
        private const val RATE_LIMIT_FAILOVER_RETRIES = 1
        /** When more group members or fallbacks can be switched to, switch directly past this Retry-After. */
        private const val RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS = 5_000L

        /**
         * [model]'s cooldown still exceeds [RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS], and among its [later] models some cool down within that: do not wait for it, ask the later ones first.
         * When every later cooldown is longer, do not skip, lest we switch to waiting even longer.
         */
        fun skipCooling(model: String, later: List<String>): Boolean =
            RateLimitGovernor.remainingMs(model) > RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS &&
                later.any { RateLimitGovernor.remainingMs(it) <= RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS }

        /** [skipCooling] over models, keyed by each model's (provider, model) governor key (IMP-159). */
        fun skipCooling(model: ChatModel, later: List<ChatModel>): Boolean =
            skipCooling(model.rateLimitKey, later.map { it.rateLimitKey })

        /** Before sending: if this model hit a 429, wait out the global cooldown window (immediate return when not cooling). */
        suspend fun beforeSend(model: String) = RateLimitGovernor.awaitClear(model)

        /** [beforeSend] keyed by the model's (provider, model) governor key (IMP-159). */
        suspend fun beforeSend(model: ChatModel) = beforeSend(model.rateLimitKey)

        /** Request succeeded: clear this model's cooldown. */
        fun succeeded(model: String) = RateLimitGovernor.reportSuccess(model)

        /** [succeeded] keyed by the model's (provider, model) governor key (IMP-159). */
        fun succeeded(model: ChatModel) = succeeded(model.rateLimitKey)
    }
}
