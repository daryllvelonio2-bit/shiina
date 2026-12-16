package com.example.shiina.core.run.record

import com.example.shiina.core.model.usage.TaskCost
import kotlinx.serialization.Serializable

/**
 * A summary of one run, computed entirely from events in its run record (pure function, see [of]); persisted so it survives event cleanup (see [RunMetricsStore]).
 * All times count from [RunEvent.TaskStarted]: preparation before it (loading knowledge, connecting to the phone) is excluded.
 *
 * - [totalMs]:- [totalMs]: start to [RunEvent.TaskEnded]; when unfinished ([ended] false), to the last event.
 * - [firstFeedbackMs]:- [firstFeedbackMs]: start to the user's first sight of actual progress on this run - the earliest truly-executed model reply arriving ([RunEvent.ModelReply.repliedAtMs],
 *     old records use its [RunEvent.atMs]): the UI then shows its progress note, task, or answer; or the earliest activity (when replay bypasses the model, the first step finishing).
 *     A reassigned light-model reply does not count (the user never sees it); when an answer streams in segments the first segment would be earlier, but it is unrecorded and does not count. Null when neither exists.
 * - [modelCalls]:- [modelCalls]: model-reply event count, i.e. main-loop request count (including reassigned light-model replies; [lightCalls] of them are the light model's);
 *   [callsWithoutUsage]   [callsWithoutUsage] of them had no usage reported by the provider. Tokens are the sum of these replies' usage ([inputTokens] includes [cachedTokens]).
 * - [allCalls] - [allCalls] etc.: all metered outer logical calls during the run ([RunEvent.ModelCalls], including side calls and outer retries);
 *   [allHttpCalls]   [allHttpCalls] is the actual HTTP request count (additionally including adapter-internal resends), null when old records lack it.
 * - [modelMs]:- [modelMs]: sum of each reply's request duration (last request sent to reply completed); earlier failed requests and backoff are recorded separately in [retryWaitMs].
 * - [observeMs] / [actMs]:- [observeMs] / [actMs]: top-level tool-call execution time (model-called, replayed), split by the activity kind given at the execution entry: read-only risk is a read
 *   (  (screen reads, web reads, element lists, screenshots, lookups...), the rest are actions (taps, typing, swipes, opening apps...). Inside an outer batch call or page script,
 *     reads among substeps count as reads and the rest as actions, without double counting; control calls with no activity (waiting, asking the user, requesting confirmation, handing to the user, saying it cannot be done) count as neither read nor action.
 *   [uiWaitMs]   [uiWaitMs] is each call's deliberate pacing pause (ToolResult.waitMs, recorded on the outer call for a batch; the name is retained from before), not an action;
 *     UI-settling time is in [settleMs].
 * - [settleMs] / [typeMs] / [paceMs] / [readMs] / [shotMs] / [ocrMs] / [gestureMs]:- [settleMs] / [typeMs] / [paceMs] / [readMs] / [shotMs] / [ocrMs] / [gestureMs]: summed over steps (substeps each record their own, no double counting) - waiting for the UI to settle or change,
 *     typing segment by segment, deliberate pacing pauses, reading the control tree, screenshots for the model, recognizing on-screen text, and the actions themselves (see [StepTiming]); all are inside read/action durations,
 *     non-overlapping, to show where time went. Zero in old records lacking them.
 * - [otherMs]:- [otherMs]: total minus model, reads, and actions; the remainder is waiting for the user, retry backoff, control calls, verification, and other overhead.
 * - [steps]:- [steps]: which main-loop round was reached (the largest step number among truly-executed replies); [observeCalls] / [actCalls] are how many reads/actions there were (including substeps).
 * - [outcome]:[RunEvent.TaskEnded.outcome],- [outcome]: [RunEvent.TaskEnded.outcome], unfinished when not ended; [failKind] is the failure category; [judged] is the outcome judged after handing over the answer.
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class RunMetrics(
    val runId: String = "",
    val goal: String = "",
    val startedAtMs: Long = 0,
    val totalMs: Long = 0,
    val ended: Boolean = false,
    val firstFeedbackMs: Long? = null,
    val modelCalls: Int = 0,
    val lightCalls: Int = 0,
    val callsWithoutUsage: Int = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val allCalls: Int? = null,
    val allHttpCalls: Int? = null,
    val allInputTokens: Long? = null,
    val allOutputTokens: Long? = null,
    val modelMs: Long = 0,
    val retryWaitMs: Long = 0,
    val observeMs: Long = 0,
    val actMs: Long = 0,
    val uiWaitMs: Long = 0,
    val settleMs: Long = 0,
    val typeMs: Long = 0,
    val paceMs: Long = 0,
    val readMs: Long = 0,
    val shotMs: Long = 0,
    val ocrMs: Long = 0,
    val gestureMs: Long = 0,
    val observeCalls: Int = 0,
    val actCalls: Int = 0,
    val steps: Int = 0,
    val outcome: String = UNFINISHED,
    val failKind: String? = null,
    val judged: String? = null,
    @kotlinx.serialization.json.JsonNames("deepSeekCost") val cost: TaskCost? = null,
) {
    val otherMs: Long get() = (totalMs - modelMs - observeMs - actMs).coerceAtLeast(0)

    /** Input plus output (cache hits included in input). */
    val tokens: Long get() = inputTokens + outputTokens

    /** Done: success was reported (including unverified), and the post-answer judgment also did not find it only partly done or impossible. */
    val succeeded: Boolean get() = outcome in SUCCESS && judged !in NOT_DONE

    /**
     * Accumulate in event order; [build] can be called any time. The run record's write thread uses it to compute while writing, without re-reading the whole record at finish.
     * Keeps only a few numbers per tool result, no raw text.
     */
    class Builder(private val runId: String = "") {
        private class Tool(val step: Int, val source: String, val callId: String?, val durationMs: Long, val waitMs: Long)

        private var goal = ""
        private var started: Long? = null
        private var last = 0L
        private var ended: RunEvent.TaskEnded? = null
        private var firstFeedback: Long? = null
        private var calls = 0
        private var light = 0
        private var noUsage = 0
        private var input = 0L
        private var output = 0L
        private var cached = 0L
        private var all: RunEvent.ModelCalls? = null
        private var modelMs = 0L
        private var retryMs = 0L
        private var steps = 0
        private var judged: String? = null
        private val tools = mutableListOf<Tool>()
        private var parts = StepTiming()
        /** ((source, step, call id) -> activity kind (observe / act). */
        private val kinds = HashMap<Triple<String, Int, String?>, String>()

        fun add(e: RunEvent) {
            last = maxOf(last, e.atMs)
            when (e) {
                is RunEvent.TaskStarted -> if (started == null) { started = e.atMs; goal = e.goal.take(GOAL_MAX) }
                is RunEvent.ModelReply -> {
                    calls++
                    if (e.role == ROLE_LIGHT || !e.acted) light++
                    if (e.inputTokens == null && e.outputTokens == null) noUsage++
                    input += e.inputTokens ?: 0
                    output += e.outputTokens ?: 0
                    cached += e.cachedTokens ?: 0
                    modelMs += e.latencyMs.coerceAtLeast(0)
                    retryMs += e.retryWaitMs.coerceAtLeast(0)
                    if (e.acted) {
                        steps = maxOf(steps, e.step)
                        feedback(e.repliedAtMs ?: e.atMs)
                    }
                }
                is RunEvent.ToolResult -> {
                    tools += Tool(e.step, e.source, e.callId, e.durationMs.coerceAtLeast(0), e.waitMs.coerceAtLeast(0))
                    e.timing?.let { parts = parts.plus(it) }
                }
                is RunEvent.Activity -> {
                    kinds[Triple(e.source, e.step, e.callId)] = e.kind
                    feedback(e.atMs)
                }
                is RunEvent.TaskEnded -> if (ended == null) ended = e
                is RunEvent.ModelCalls -> all = e
                is RunEvent.OutcomeJudged -> judged = e.outcome
                else -> Unit
            }
        }

        private fun feedback(at: Long) {
            if (firstFeedback == null || at < firstFeedback!!) firstFeedback = at
        }

        /** Null when there is no start event (the record opened but never ran). */
        fun build(): RunMetrics? {
            val start = started ?: return null
            val end = ended
            val kindOf = { t: Tool -> kinds[Triple(t.source, t.step, t.callId)] }
            val (top, nested) = tools.partition { it.source !in NESTED }
            var observe = 0L
            var act = 0L
            for (t in top) {
                val kind = kindOf(t)
                val inner = nested.filter { it.step == t.step }
                // An outer call's duration already includes substeps: reads among substeps count as reads, the rest as actions
                val innerObserve = inner.filter { kindOf(it) == OBSERVE }.sumOf { it.durationMs }.coerceAtMost(t.durationMs)
                when {
                    kind == OBSERVE -> observe += t.durationMs
                    // waitMs on the outer call is the post-substep wait for the UI by condition, not inside substeps and not an action
                    inner.isNotEmpty() -> { observe += innerObserve; act += (t.durationMs - innerObserve - t.waitMs).coerceAtLeast(0) }
                    // Pacing top-up dwell (waitMs) counts as waiting, not as an action
                    kind != null -> act += (t.durationMs - t.waitMs).coerceAtLeast(0)
                    else -> Unit
                }
            }
            val counted = kinds.values
            return RunMetrics(
                runId = runId,
                goal = goal,
                startedAtMs = start,
                totalMs = ((end?.atMs ?: last) - start).coerceAtLeast(0),
                ended = end != null,
                firstFeedbackMs = firstFeedback?.let { (it - start).coerceAtLeast(0) },
                modelCalls = calls,
                lightCalls = light,
                callsWithoutUsage = noUsage,
                inputTokens = input,
                outputTokens = output,
                cachedTokens = cached,
                allCalls = all?.calls,
                allHttpCalls = all?.httpCalls,
                allInputTokens = all?.inputTokens,
                allOutputTokens = all?.outputTokens,
                modelMs = modelMs,
                retryWaitMs = retryMs,
                observeMs = observe,
                actMs = act,
                uiWaitMs = top.sumOf { it.waitMs },
                settleMs = parts.settleMs,
                typeMs = parts.typeMs,
                paceMs = parts.paceMs,
                readMs = parts.readMs,
                shotMs = parts.shotMs,
                ocrMs = parts.ocrMs,
                gestureMs = parts.gestureMs,
                observeCalls = counted.count { it == OBSERVE },
                actCalls = counted.count { it == ACT },
                steps = steps,
                outcome = end?.outcome ?: UNFINISHED,
                failKind = end?.kind,
                judged = judged,
                cost = all?.cost,
            )
        }
    }

    companion object {
        const val UNFINISHED = "unfinished"
        const val GOAL_MAX = 80
        private const val OBSERVE = "observe"
        private const val ACT = "act"
        private const val ROLE_LIGHT = "light"
        /** A substep wrapped in an outer call: one step of a batch, or one action in a page script. */
        private val NESTED = setOf("batch", "script")
        private val SUCCESS = setOf("succeeded", "unverified")
        private val NOT_DONE = setOf("partial", "not_possible")

        /** A summary of one run; null when there is no start event. */
        fun of(events: List<RunEvent>, runId: String = ""): RunMetrics? = Builder(runId).apply { events.forEach(::add) }.build()
    }
}

/**
 * Aggregate over many runs ([of]): success rate, median duration and first-feedback time, mean round trips and tokens, and where time went (each item's share of total duration).
 * First feedback is medianed only over runs that have it; null when none ever had it.
 */
data class RunStats(
    val runs: Int,
    val succeeded: Int,
    val medianTotalMs: Long,
    val medianFirstFeedbackMs: Long?,
    val avgModelCalls: Double,
    val avgTokens: Double,
    val totalMs: Long,
    val modelMs: Long,
    val observeMs: Long,
    val actMs: Long,
    val otherMs: Long,
) {
    val successRate: Double get() = if (runs == 0) 0.0 else succeeded.toDouble() / runs

    companion object {
        fun of(runs: List<RunMetrics>): RunStats = RunStats(
            runs = runs.size,
            succeeded = runs.count { it.succeeded },
            medianTotalMs = median(runs.map { it.totalMs }) ?: 0,
            medianFirstFeedbackMs = median(runs.mapNotNull { it.firstFeedbackMs }),
            avgModelCalls = if (runs.isEmpty()) 0.0 else runs.sumOf { it.modelCalls }.toDouble() / runs.size,
            avgTokens = if (runs.isEmpty()) 0.0 else runs.sumOf { it.tokens }.toDouble() / runs.size,
            totalMs = runs.sumOf { it.totalMs },
            modelMs = runs.sumOf { it.modelMs },
            observeMs = runs.sumOf { it.observeMs },
            actMs = runs.sumOf { it.actMs },
            otherMs = runs.sumOf { it.otherMs },
        )

        /** Median; for an even count, the mean of the two middle values (rounded down). Null for an empty table. */
        fun median(xs: List<Long>): Long? {
            if (xs.isEmpty()) return null
            val s = xs.sorted()
            val m = s.size / 2
            return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
        }
    }
}
