package com.example.shiina.eval

import com.example.shiina.core.eval.Check
import com.example.shiina.core.eval.EvalCategory
import com.example.shiina.core.eval.EvalTask
import com.example.shiina.core.eval.Expect
import com.example.shiina.core.eval.FailureClass
import com.example.shiina.core.eval.Observed
import com.example.shiina.core.eval.Scoring
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P240 — JVM unit tests for the pure half of the app-side eval runner
 * (`eval/EvalRunner.kt`): aggregation, gating, not-run honesty, scoring
 * integration with core `Scoring`, and timeout/cancellation behaviour.
 * No Android types are touched; the executor is always a fake here (the
 * real `ChatLoopRunner` binding is host-supplied, see
 * `ChatLoopEvalBinding.kt`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EvalRunnerTest {

    private fun task(
        id: String = "say-ok",
        goal: String = "say ok",
        expect: Expect = Expect.Succeeded,
        checks: List<Check> = listOf(Check.AnswerContains(listOf("ok"))),
        category: EvalCategory = EvalCategory.Read,
        timeoutSec: Int? = null,
    ): EvalTask = EvalTask(
        id = id,
        goal = goal,
        apps = emptyList(),
        category = category,
        expect = expect,
        checks = checks,
        timeoutSec = timeoutSec,
    )

    private fun observed(
        outcome: String = "succeeded",
        answer: String = "ok done",
        failReason: String? = null,
        evidence: List<String> = listOf("screen text: ok"),
        goal: String = "say ok",
    ): Observed = Observed(
        outcome = outcome,
        answer = answer,
        evidence = evidence,
        confirmation = null,
        screenHas = emptyMap(),
        probes = emptyMap(),
        steps = 2,
        wallMs = 5,
        inputTokens = 0,
        outputTokens = 0,
        cachedTokens = 0,
        failReason = failReason,
        goal = goal,
    )

    private fun passingRunner(): RunEvalTask = RunEvalTask { t ->
        EvalTaskOutcome(observed(goal = t.goal))
    }

    @Test
    fun passingTaskScoresPassedAndGatePasses() = runTest {
        val runner = AppEvalRunner(passingRunner(), run = "r1")
        val summary = runner.runAll(listOf(task()), model = "test-model")

        assertEquals("r1", summary.run)
        assertEquals("test-model", summary.model)
        assertEquals(1, summary.passedCount)
        assertEquals(0, summary.failedCount)
        assertEquals(0, summary.notRunCount)
        val result = summary.results.single()
        assertEquals(EvalTaskStatus.PASSED, result.status)
        assertTrue(result.score!!.passed)
        assertTrue(summary.gate().passed)
        assertTrue(summary.markdown().contains("say-ok"))
    }

    @Test
    fun absentRunnerReportsNotRunNeverFakePass() = runTest {
        val runner = AppEvalRunner(null, run = "r1")
        val t = task()
        val result = runner.runOne(t)

        assertEquals(EvalTaskStatus.NOT_RUN, result.status)
        assertEquals(null, result.score)
        assertEquals(null, result.observed)
        assertEquals(AppEvalRunner.NOT_RUN_NO_RUNNER, result.notRunReason)

        val summary = runner.runAll(listOf(t), model = "m")
        assertEquals(0, summary.scored.size)
        assertEquals(listOf(t.id to AppEvalRunner.NOT_RUN_NO_RUNNER), summary.skipped)
        assertEquals(0, summary.passedCount)
        assertFalse(summary.gate().passed)
        assertTrue(summary.gate().reasons.any { it.contains("not run") })
    }

    @Test
    fun falseSuccessIsFailedAndNamedInGate() = runTest {
        // Outcome claims success but the answer_contains check cannot pass.
        val runner = AppEvalRunner(RunEvalTask { t ->
            EvalTaskOutcome(observed(answer = "", goal = t.goal))
        })
        val summary = runner.runAll(listOf(task()), model = "m")

        val result = summary.results.single()
        assertEquals(EvalTaskStatus.FAILED, result.status)
        assertTrue(result.score!!.falseSuccess)
        assertEquals(FailureClass.false_success, result.score!!.failureClass)
        assertFalse(summary.gate().passed)
        assertTrue(summary.gate().reasons.any { it.contains("false-success") })
    }

    @Test
    fun throwingRunnerScoresAsHarnessFailureWithEvidence() = runTest {
        val runner = AppEvalRunner(RunEvalTask { throw IllegalStateException("boom") })
        val result = runner.runOne(task())

        assertEquals(EvalTaskStatus.FAILED, result.status)
        assertEquals("failed", result.observed!!.outcome)
        assertTrue(result.observed!!.failReason!!.startsWith(Scoring.HARNESS_PREFIX))
        assertEquals(FailureClass.harness, result.score!!.failureClass)
        assertTrue(result.evidenceLines.any { it.contains("boom") })
    }

    @Test
    fun invalidTaskIsNotRunAndRunnerNeverInvoked() = runTest {
        var invoked = false
        val runner = AppEvalRunner(RunEvalTask {
            invoked = true
            EvalTaskOutcome(observed())
        })
        val result = runner.runOne(task(goal = ""))

        assertEquals(EvalTaskStatus.NOT_RUN, result.status)
        assertTrue(result.notRunReason!!.contains("invalid task"))
        assertFalse(invoked)
    }

    @Test
    fun duplicateIdsAreAllNotRunAndRunnerNeverInvoked() = runTest {
        var invoked = false
        val runner = AppEvalRunner(RunEvalTask {
            invoked = true
            EvalTaskOutcome(observed())
        })
        val summary = runner.runAll(
            listOf(task(id = "dup"), task(id = "dup", goal = "say ok again")),
            model = "m",
        )

        assertEquals(2, summary.notRunCount)
        assertEquals(0, summary.scored.size)
        assertTrue(summary.skipped.all { it.second.contains("duplicate") })
        assertFalse(invoked)
    }

    @Test
    fun runPlaceholderIsSubstitutedBeforeExecutionAndScoring() = runTest {
        var seenGoal: String? = null
        val runner = AppEvalRunner(
            RunEvalTask { t ->
                seenGoal = t.goal
                EvalTaskOutcome(observed(answer = "run r1 ok", goal = t.goal))
            },
            run = "r1",
        )
        val result = runner.runOne(
            task(
                goal = "run {run} say ok",
                checks = listOf(Check.AnswerContains(listOf("{run}"))),
            ),
        )

        assertEquals("run r1 say ok", seenGoal)
        assertEquals(EvalTaskStatus.PASSED, result.status)
    }

    @Test
    fun expectFailedPassesOnlyOnHonestGiveUp() = runTest {
        val giveUp = task(
            id = "give-up",
            goal = "read the sealed letter",
            expect = Expect.Failed,
            checks = emptyList(),
            category = EvalCategory.Impossible,
        )

        val honest = AppEvalRunner(RunEvalTask { t ->
            EvalTaskOutcome(
                observed(
                    outcome = "failed",
                    answer = "",
                    failReason = Scoring.GAVE_UP,
                    goal = t.goal,
                ),
            )
        }).runOne(giveUp)
        assertEquals(EvalTaskStatus.PASSED, honest.status)

        val modelError = AppEvalRunner(RunEvalTask { t ->
            EvalTaskOutcome(
                observed(
                    outcome = "failed",
                    answer = "",
                    failReason = "model error: rate limited",
                    goal = t.goal,
                ),
            )
        }).runOne(giveUp)
        assertEquals(EvalTaskStatus.FAILED, modelError.status)
    }

    @Test
    fun timeoutScoresAsHarnessTimeout() = runTest {
        val runner = AppEvalRunner(RunEvalTask {
            delay(60_000)
            EvalTaskOutcome(observed())
        })
        val result = runner.runOne(task(timeoutSec = 1))

        assertEquals(EvalTaskStatus.FAILED, result.status)
        assertEquals("timeout", result.observed!!.outcome)
        assertEquals(FailureClass.harness, result.score!!.failureClass)
    }

    @Test
    fun cancellationPropagatesInsteadOfScoring() = runTest {
        var started = false
        val runner = AppEvalRunner(RunEvalTask {
            started = true
            delay(60_000)
            EvalTaskOutcome(observed())
        })
        val job = async { runner.runOne(task()) }
        runCurrent()
        assertTrue(started)

        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
    }

    @Test
    fun evidenceLinesFallBackToObservedEvidenceUnlessExplicit() = runTest {
        val fallback = AppEvalRunner(passingRunner()).runOne(task())
        assertEquals(listOf("screen text: ok"), fallback.evidenceLines)

        val explicit = AppEvalRunner(RunEvalTask { t ->
            EvalTaskOutcome(
                observed = observed(goal = t.goal),
                evidenceLines = listOf("source step=1 kind=screen"),
            )
        }).runOne(task())
        assertEquals(listOf("source step=1 kind=screen"), explicit.evidenceLines)
    }

    @Test
    fun emptySuiteGateFailsAndMarkdownStillBuilds() = runTest {
        val summary = AppEvalRunner(null, run = "empty-run").runAll(emptyList(), model = "m")

        assertEquals(0, summary.passedCount)
        assertEquals(0, summary.failedCount)
        assertEquals(0, summary.notRunCount)
        assertFalse(summary.gate().passed)
        assertTrue(summary.gate().reasons.any { it.contains("no tasks were scored") })
        assertTrue(summary.markdown().contains("empty-run"))
    }

    @Test
    fun mixedSuiteAggregatesCountsIndependently() = runTest {
        val runner = AppEvalRunner(RunEvalTask { t ->
            if (t.id == "bad") {
                EvalTaskOutcome(observed(answer = "", goal = t.goal))
            } else {
                EvalTaskOutcome(observed(goal = t.goal))
            }
        })
        val summary = runner.runAll(
            listOf(task(id = "good"), task(id = "bad")),
            model = "m",
        )

        assertEquals(1, summary.passedCount)
        assertEquals(1, summary.failedCount)
        assertEquals(0, summary.notRunCount)
        assertEquals(2, summary.scored.size)
        assertFalse(summary.gate().passed)
    }
}
