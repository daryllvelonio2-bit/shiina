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
class RunUsageTally(
    val tokenBudget: Long? = null,
    val cost: RunCost? = null,
    /** IMP-187: per-run cost cap (tariff currency, high estimate end); null = none. */
    val costBudget: String? = null,
    /**
     * IMP-187: monthly tokens already booked before this run (from the usage
     * ledger), plus this run's own tokens, compared against [monthlyTokenBudget]
     * before every call. Null [monthlyTokenBudget] = no monthly cap.
     */
    val monthlyTokensBefore: Long = 0,
    val monthlyTokenBudget: Long? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RunUsageTally> {
        /** IMP-187: percent at which the model is told to wrap up instead of spending to the hard cap. */
        const val SOFT_PERCENT = 80
    }

    init {
        require(tokenBudget == null || tokenBudget > 0)
        require(monthlyTokenBudget == null || monthlyTokenBudget > 0)
        require(costBudget == null || costBudget.toBigDecimalOrNull()?.signum()?.let { it > 0 } == true)
    }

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
        // IMP-187: new usage makes any cached cost estimate stale.
        invalidateCostEstimate()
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

    /** IMP-187: combined monthly tokens (ledger before this run + this run so far). */
    fun monthlyTokens(): Long = monthlyTokensBefore + totalTokens()

    /** IMP-187: 80% of the monthly cap reached, so a long run is told to wrap up. */
    fun softMonthlyReached(percent: Int = SOFT_PERCENT): Boolean {
        val limit = monthlyTokenBudget ?: return false
        return monthlyTokens() * 100 >= limit * percent
    }

    /**
     * IMP-187: cached cost estimate for the soft/hard checks. The estimate
     * needs price tables, which are fetched over the network, so it is
     * computed lazily: [tables] returns each tariff's table (null when
     * unavailable) and the result is cached for the run. Null when no
     * tariffed provider was used or the cap's currency differs.
     *
     * The cache is invalidated whenever usage is booked ([add] below), so
     * successive checks re-priced with the fresh tables see the run's new
     * calls; the tables themselves are cached by the price source, so this
     * only recomputes arithmetic, never a network fetch by itself.
     */
    @Volatile private var cachedEstimate: TaskCost? = null
    @Volatile private var estimateComputed: Boolean = false

    fun costEstimate(tables: Map<String, PriceTable?>): TaskCost? {
        if (estimateComputed) return cachedEstimate
        val runCost = cost ?: return null
        if (runCost.tariffsWithUsage().isEmpty()) return null
        val estimate = runCost.estimate(tables)
        estimateComputed = true
        cachedEstimate = estimate
        return estimate
    }

    /** IMP-187: drop the cached cost estimate (new usage was booked). */
    fun invalidateCostEstimate() {
        cachedEstimate = null
        estimateComputed = false
    }

    /**
     * IMP-187: soft cost threshold (80% of the cost cap, high end). False
     * when the cap is unset, no estimate exists yet, or the estimate's
     * currency is not the cap's currency.
     */
    fun softCostReached(tables: Map<String, PriceTable?>): Boolean {
        val limit = costBudget ?: return false
        val estimate = costEstimate(tables) ?: return false
        val high = estimate.max?.toBigDecimalOrNull() ?: return false
        val cap = limit.toBigDecimalOrNull() ?: return false
        return high * 100.toBigDecimal() >= cap * SOFT_PERCENT.toBigDecimal()
    }

    /**
     * IMP-187: hard monthly cap — throws [ModelError.MonthlyBudgetExceeded]
     * once booked month tokens reach the cap. Called by metered models
     * before every request (see [checkBudget]).
     */
    fun checkMonthly() {
        val limit = monthlyTokenBudget ?: return
        val used = monthlyTokens()
        if (used >= limit) throw ModelError.MonthlyBudgetExceeded(limit, used)
    }

    /**
     * IMP-187: hard per-run cost cap against the high end of the estimate.
     * Throws [ModelError.TaskCostBudgetExceeded]. A partial estimate (some
     * calls uncounted) can only trip the cap when the counted part alone
     * already exceeds it, which is exactly the high-end comparison.
     */
    fun checkCost(tables: Map<String, PriceTable?>) {
        val limit = costBudget ?: return
        val estimate = costEstimate(tables) ?: return
        val high = estimate.max?.toBigDecimalOrNull() ?: return
        val cap = limit.toBigDecimalOrNull() ?: return
        if (high >= cap) throw ModelError.TaskCostBudgetExceeded(limit, estimate.max.orEmpty(), estimate.currency)
    }

    /** Current totals, as one [RunEvent.ModelCalls] in the run record. */
    fun event(atMs: Long, cost: TaskCost? = null) = RunEvent.ModelCalls(
        atMs, logicalCalls.get(), unreported.get(), input.get(), output.get(), cached.get(), calls.get(), httpUnreported.get(), cost = cost,
    )
}
