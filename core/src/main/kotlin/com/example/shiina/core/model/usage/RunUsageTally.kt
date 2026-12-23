package com.example.shiina.core.model.usage

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Usage
import com.example.shiina.core.run.record.RunEvent
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Totals of metered model calls and actual HTTP requests within one run. The run puts it in its own coroutine context, and a [metered]-wrapped model adds one entry per finished call,
 * so side calls outside the main loop (intent judging, verification, vision, compaction...) and every failed retry count under this run;
 * adapter-internal compatibility resends add to actual requests but not to logical calls. Calls outside this context (post-answer outcome judging, memory extraction) do not count here,
 * though the token usage page still records them. In-memory only, thread-safe.
 */
class RunUsageTally(val tokenBudget: Long? = null, val cost: RunCost? = null) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RunUsageTally> {
        /** IMP-187: percent at which the model is told to wrap up instead of spending to the hard cap. */
        const val SOFT_PERCENT = 80
    }

    init { require(tokenBudget == null || tokenBudget > 0) }

    private val logicalCalls = AtomicInteger()
    private val calls = AtomicInteger()
    private val unreported = AtomicInteger()
    private val httpUnreported = AtomicInteger()
    private val input = AtomicLong()
    private val output = AtomicLong()
    private val cached = AtomicLong()

    /** Record one logical call and its [httpAttempts] actual requests; only a final successful reply's [usage] may book tokens. */
    fun add(usage: Usage?, httpAttempts: Int) {
        logicalCalls.incrementAndGet()
        if (usage == null) unreported.incrementAndGet()
        val attempts = httpAttempts.coerceAtLeast(0)
        calls.addAndGet(attempts)
        httpUnreported.addAndGet((attempts - if (usage == null) 0 else 1).coerceAtLeast(0))
        if (usage == null) return
        input.addAndGet(usage.inputTokens.toLong())
        output.addAndGet(usage.outputTokens.toLong())
        cached.addAndGet(usage.cachedInputTokens.toLong())
    }

    /** Reported input plus output; cache hits are already included in input and must not be added again. */
    fun totalTokens(): Long = input.get() + output.get()

    /** Called before the next actual request; at budget, wrapping-up, retries, and side calls may not keep spending. */
    fun checkBudget() {
        val limit = tokenBudget ?: return
        val used = totalTokens()
        if (used >= limit) throw ModelError.TaskBudgetExceeded(limit, used)
    }

    /** IMP-187: soft warning threshold reached (80% of the token budget). */
    fun softBudgetReached(percent: Int = SOFT_PERCENT): Boolean {
        val limit = tokenBudget ?: return false
        return totalTokens() * 100 >= limit * percent
    }

    /** Current totals, as one [RunEvent.ModelCalls] in the run record. */
    fun event(atMs: Long, cost: TaskCost? = null) = RunEvent.ModelCalls(
        atMs, logicalCalls.get(), unreported.get(), input.get(), output.get(), cached.get(), calls.get(), httpUnreported.get(), cost = cost,
    )
}
