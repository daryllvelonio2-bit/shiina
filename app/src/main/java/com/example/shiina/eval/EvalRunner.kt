package com.example.shiina.eval

import com.example.shiina.core.eval.EvalReport
import com.example.shiina.core.eval.EvalTask
import com.example.shiina.core.eval.EvalTasks
import com.example.shiina.core.eval.Observed
import com.example.shiina.core.eval.Prices
import com.example.shiina.core.eval.Scoring
import com.example.shiina.core.eval.TaskScore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * P240 — app-side eval runner: binds core eval task definitions
 * (`core/eval/EvalTask`) to a caller-supplied task executor and aggregates
 * the results into a core-compatible report (`core/eval/EvalReport`).
 *
 * This file is the pure half: no `android.*` imports, no `chat.*` imports,
 * so it is unit-testable on the JVM (`app/src/test/.../eval/`). The
 * Android/chat-bound half that actually drives `ChatLoopRunner` lives in
 * `ChatLoopEvalBinding.kt` in this package; the one host binding that
 * supplies it from `ChatLoopRunner` is named there and in the task report.
 *
 * Honesty rules, enforced here rather than by convention:
 * - A task with no runner bound is reported NOT_RUN (and lands in the
 *   report's skipped list), never as a pass.
 * - A task that fails core validation (`EvalTasks.validate`), or whose id
 *   is duplicated in the suite, is NOT_RUN; the runner is never invoked.
 * - A runner that throws (or exceeds the task's `timeoutSec`, when set) is
 *   scored as a failed task whose fail reason starts with
 *   `Scoring.HARNESS_PREFIX`, so core `Scoring` classes it `harness`
 *   instead of blaming the agent.
 * - Cancellation is never swallowed: `CancellationException` propagates.
 * - Tasks run strictly sequentially. Parallel eval would contend for the
 *   single phone seat the chat loop takes, so it is deliberately absent.
 */

/**
 * Executes one (already substituted) eval task and returns what was
 * observed. The real implementation (host-supplied, see
 * `ChatLoopEvalBinding`) drives the live chat loop; tests supply fakes.
 */
fun interface RunEvalTask {
    suspend operator fun invoke(task: EvalTask): EvalTaskOutcome
}

/**
 * One executed task's raw outcome, before scoring.
 *
 * [evidenceLines] are human-readable provenance lines for the report
 * (source descriptors, failure detail). When empty, the runner falls back
 * to [Observed.evidence]. Lines are never synthesized from nothing: an
 * executor that has no evidence returns an empty list and says so by
 * omission, which scores grounded checks as failed in core `Scoring`.
 */
data class EvalTaskOutcome(
    val observed: Observed,
    val evidenceLines: List<String> = emptyList(),
)

enum class EvalTaskStatus { PASSED, FAILED, NOT_RUN }

/**
 * One task's final result. Invariant: a NOT_RUN result has no [score] and
 * no [observed] (it was not executed, so there is nothing to score); a
 * scored result always has both and a null [notRunReason].
 */
data class EvalTaskResult(
    val task: EvalTask,
    val score: TaskScore?,
    val observed: Observed?,
    val evidenceLines: List<String>,
    val notRunReason: String?,
) {
    init {
        require((score == null) == (observed == null)) {
            "scored results must carry both score and observed; not-run results neither"
        }
        require(notRunReason == null || (score == null && observed == null)) {
            "not-run results must not carry a score or observed facts"
        }
    }

    val status: EvalTaskStatus
        get() = when {
            notRunReason != null -> EvalTaskStatus.NOT_RUN
            score?.passed == true -> EvalTaskStatus.PASSED
            else -> EvalTaskStatus.FAILED
        }
}

/**
 * Aggregated suite result, shaped exactly for core `EvalReport.markdown`:
 * [scored] feeds its scores list, [skipped] its skipped list. NOT_RUN
 * tasks appear only in [skipped] — they never inflate or deflate counts.
 */
data class EvalRunSummary(
    val run: String,
    val model: String,
    val results: List<EvalTaskResult>,
) {
    /** (score, observed) pairs for every executed task, in suite order. */
    val scored: List<Pair<TaskScore, Observed>> = results.mapNotNull { r ->
        val s = r.score
        val o = r.observed
        if (s != null && o != null) s to o else null
    }

    /** (task id, why) for every task that did not run. */
    val skipped: List<Pair<String, String>> = results.mapNotNull { r ->
        r.notRunReason?.let { r.task.id to it }
    }

    val passedCount: Int = results.count { it.status == EvalTaskStatus.PASSED }
    val failedCount: Int = results.count { it.status == EvalTaskStatus.FAILED }
    val notRunCount: Int = results.count { it.status == EvalTaskStatus.NOT_RUN }

    /**
     * Suite gate (distinct from core `EvalReport.gate`, which compares a
     * baseline/treated pair): the suite passes only if at least one task
     * was scored, nothing was left not-run, no scored task failed, and no
     * scored task is a false success. [EvalReport.Gate.passed] is false
     * with each unmet condition named in [EvalReport.Gate.reasons].
     */
    fun gate(): EvalReport.Gate {
        val reasons = mutableListOf<String>()
        if (scored.isEmpty()) reasons += "no tasks were scored"
        if (notRunCount > 0) {
            reasons += "$notRunCount task(s) not run: ${skipped.joinToString(", ") { it.first }}"
        }
        val failedIds = results.filter { it.status == EvalTaskStatus.FAILED }.map { it.task.id }
        if (failedIds.isNotEmpty()) reasons += "failed tasks: ${failedIds.joinToString(", ")}"
        val falseSuccessIds = scored.filter { it.first.falseSuccess }.map { it.first.id }
        if (falseSuccessIds.isNotEmpty()) {
            reasons += "false-success tasks: ${falseSuccessIds.joinToString(", ")}"
        }
        return EvalReport.Gate(passed = reasons.isEmpty(), reasons = reasons)
    }

    /** Core eval report markdown for this suite (see `EvalReport.markdown`). */
    fun markdown(prices: Prices? = null, flags: String = "none"): String =
        EvalReport.markdown(
            run = run,
            model = model,
            scores = scored,
            skipped = skipped,
            prices = prices,
            flags = flags,
        )
}

/**
 * Runs core [EvalTask]s through [runEvalTask] (null = no executor bound,
 * the honest default state before the host binding lands) and aggregates
 * an [EvalRunSummary].
 *
 * Before invoking the executor each task is validated with
 * `EvalTasks.validate` and rewritten with `EvalTasks.substitute`
 * ({run} plus [probes], the pre-run probe values) so the executor sees —
 * and scoring judges — the same task text. Probe *execution* (device
 * shell commands) is the host executor's concern; values not present in
 * [probes] are left literal by core substitution and will fail their
 * checks honestly rather than pass.
 *
 * @param run run name substituted for `{run}` in goals/checks/markers.
 * @param probes placeholder name -> value for `{probe:<name>}`.
 */
class AppEvalRunner(
    private val runEvalTask: RunEvalTask?,
    private val run: String = "eval",
    private val probes: Map<String, String> = emptyMap(),
) {
    /**
     * Runs [tasks] sequentially against [model] (recorded in the summary;
     * passed to the executor only via the summary, the executor already
     * knows its model). Task ids duplicated within the suite are NOT_RUN:
     * core reports pair scores with observations by position, and duplicate
     * ids would silently corrupt that pairing.
     */
    suspend fun runAll(tasks: List<EvalTask>, model: String): EvalRunSummary {
        val duplicatedIds = tasks.groupingBy { it.id }.eachCount()
            .filterValues { it > 1 }.keys
        val results = tasks.map { task ->
            if (task.id in duplicatedIds) {
                notRun(task, "duplicate task id \"${task.id}\" in suite")
            } else {
                runOne(task)
            }
        }
        return EvalRunSummary(run = run, model = model, results = results)
    }

    /** Runs (or honestly declines to run) a single task. */
    suspend fun runOne(task: EvalTask): EvalTaskResult {
        val errors = EvalTasks.validate(task)
        if (errors.isNotEmpty()) {
            return notRun(task, "invalid task: " + errors.joinToString("; "))
        }
        val runner = runEvalTask ?: return notRun(task, NOT_RUN_NO_RUNNER)

        val effective = EvalTasks.substitute(task, run, probes)
        val startedNs = System.nanoTime()
        fun elapsedMs(): Long = ((System.nanoTime() - startedNs) / 1_000_000).coerceAtLeast(0L)

        val outcome = try {
            val timeoutMs = effective.timeoutSec?.let { it * 1_000L }
            if (timeoutMs != null) {
                withTimeout(timeoutMs) { runner(effective) }
            } else {
                runner(effective)
            }
        } catch (e: TimeoutCancellationException) {
            val observed = harnessObserved(
                task = effective,
                outcome = "timeout",
                failReason = "${Scoring.HARNESS_PREFIX}timeout after ${effective.timeoutSec}s",
                wallMs = elapsedMs(),
            )
            return scored(
                task = effective,
                observed = observed,
                evidenceLines = listOf("timed out after ${effective.timeoutSec}s"),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val detail = e.message ?: e.javaClass.simpleName
            val observed = harnessObserved(
                task = effective,
                outcome = "failed",
                failReason = "${Scoring.HARNESS_PREFIX}runner threw: $detail",
                wallMs = elapsedMs(),
            )
            return scored(
                task = effective,
                observed = observed,
                evidenceLines = listOf("runner threw: $detail"),
            )
        }

        val evidence = outcome.evidenceLines.ifEmpty { outcome.observed.evidence }
        return scored(task = effective, observed = outcome.observed, evidenceLines = evidence)
    }

    private fun scored(task: EvalTask, observed: Observed, evidenceLines: List<String>): EvalTaskResult =
        EvalTaskResult(
            task = task,
            score = Scoring.score(task, observed),
            observed = observed,
            evidenceLines = evidenceLines,
            notRunReason = null,
        )

    private fun notRun(task: EvalTask, reason: String): EvalTaskResult = EvalTaskResult(
        task = task,
        score = null,
        observed = null,
        evidenceLines = listOf(reason),
        notRunReason = reason,
    )

    private fun harnessObserved(
        task: EvalTask,
        outcome: String,
        failReason: String,
        wallMs: Long,
    ): Observed = Observed(
        outcome = outcome,
        answer = "",
        evidence = emptyList(),
        confirmation = null,
        screenHas = emptyMap(),
        probes = emptyMap(),
        steps = 0,
        wallMs = wallMs,
        inputTokens = 0,
        outputTokens = 0,
        cachedTokens = 0,
        failReason = failReason,
        goal = task.goal,
    )

    companion object {
        /** Skipped-line reason (core report's Skipped section) when no executor is bound. */
        const val NOT_RUN_NO_RUNNER =
            "runner absent (no RunEvalTask bound); not run, not passed"
    }
}
