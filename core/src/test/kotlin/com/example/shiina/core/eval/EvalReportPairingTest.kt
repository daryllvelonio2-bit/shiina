package com.example.shiina.core.eval

import com.example.shiina.core.run.record.RunMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P240 — JVM tests for core [EvalReport] (markdown metrics, pair gate,
 * baseline-vs-treated compare, metrics JSON, median/P90), [EvalPairing]
 * parallel grouping and [BarrierSignals] on-screen barrier vocabulary.
 */
class EvalReportPairingTest {

    private fun observed(
        outcome: String = "succeeded",
        steps: Int = 2,
        wallMs: Long = 1_000,
        inputTokens: Long = 100,
        outputTokens: Long = 50,
        cachedTokens: Long = 0,
        metrics: RunMetrics? = null,
    ): Observed = Observed(
        outcome = outcome,
        answer = "ok",
        evidence = emptyList(),
        confirmation = null,
        screenHas = emptyMap(),
        probes = emptyMap(),
        steps = steps,
        wallMs = wallMs,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        cachedTokens = cachedTokens,
        failReason = null,
        metrics = metrics,
    )

    private fun score(
        id: String = "t1",
        passed: Boolean = true,
        falseSuccess: Boolean = false,
        unverified: Boolean = false,
        failureClass: FailureClass? = null,
        marker: String? = null,
        leftScope: List<String> = emptyList(),
        handedOver: String? = null,
    ): TaskScore = TaskScore(
        id = id,
        passed = passed,
        falseSuccess = falseSuccess,
        unverified = unverified,
        failedChecks = emptyList(),
        failureClass = failureClass,
        marker = marker,
        leftScope = leftScope,
        handedOver = handedOver,
    )

    @Test
    fun markdownCountsRowsSkippedAndSections() {
        val md = EvalReport.markdown(
            run = "run1",
            model = "test-model",
            scores = listOf(
                score(id = "good") to observed(),
                score(id = "bad", passed = false, failureClass = FailureClass.model_error) to
                    observed(outcome = "failed"),
            ),
            skipped = listOf("skip-1" to "no runner"),
            prices = null,
        )
        assertTrue(md.contains("# Evaluation summary run1"))
        assertTrue(md.contains("test-model"))
        assertTrue(md.contains("1/2(50.0%)"))
        assertTrue(md.contains("- skip-1:no runner"))
        assertTrue(md.contains("| bad | failed | no | model_error |"))
        assertTrue(md.contains("| good | succeeded | yes |"))
    }

    @Test
    fun markdownEmptyScoresAndPriceCost() {
        val empty = EvalReport.markdown("empty", "m", emptyList(), emptyList(), prices = null)
        assertTrue(empty.contains("0/0(—)"))
        assertTrue(empty.contains("No failures."))

        val priced = EvalReport.markdown(
            run = "priced",
            model = "m",
            scores = listOf(
                score() to observed(inputTokens = 1_000_000, outputTokens = 1_000_000, cachedTokens = 0),
            ),
            skipped = emptyList(),
            prices = Prices(inputPerM = 2.0, outputPerM = 4.0, cachedPerM = 1.0),
        )
        // (1M inputs × 2 + 1M outputs × 4) / 1M = 6
        assertTrue(priced.contains("| Cost | 6 |"))
    }

    @Test
    fun markdownHandedOverLeftScopeAndMarkers() {
        val md = EvalReport.markdown(
            run = "r",
            model = "m",
            scores = listOf(
                score(
                    id = "t1", passed = false, marker = "mk-9",
                    leftScope = listOf("com.example.other"), handedOver = "login",
                ) to observed(outcome = "takeover"),
            ),
            skipped = emptyList(),
            prices = null,
            leftovers = listOf("t0" to "miniapp not deleted"),
        )
        assertTrue(md.contains("Handed over to user:login (not counted as completed)"))
        assertTrue(md.contains("- t1:com.example.other"))
        assertTrue(md.contains("- t1:mk-9"))
        assertTrue(md.contains("- t0:miniapp not deleted"))
    }

    @Test
    fun gateRejectsFalseSuccessAndBigRegressions() {
        val baseline = listOf(score(id = "a"), score(id = "b"))
        val treatedOk = listOf(score(id = "a"), score(id = "b"))
        assertTrue(EvalReport.gate(baseline, treatedOk).passed)

        // One fewer passed than baseline is allowed.
        val treatedMinusOne = listOf(score(id = "a"), score(id = "b", passed = false))
        assertTrue(EvalReport.gate(baseline, treatedMinusOne).passed)

        val treatedMinusTwo = listOf(
            score(id = "a", passed = false),
            score(id = "b", passed = false),
        )
        val regressed = EvalReport.gate(baseline, treatedMinusTwo)
        assertFalse(regressed.passed)
        assertTrue(regressed.reasons.isNotEmpty())

        val treatedFalseSuccess = listOf(
            score(id = "a"),
            score(id = "b", passed = false, falseSuccess = true),
        )
        val fs = EvalReport.gate(baseline, treatedFalseSuccess)
        assertFalse(fs.passed)
        assertTrue(fs.reasons.any { "b" in it })
    }

    @Test
    fun compareReportsDeltasSkillUseAndGate() {
        val baseline = listOf(score(id = "a"), score(id = "b"))
        val treated = listOf(score(id = "a"), score(id = "b", passed = false, falseSuccess = false))
        val text = EvalReport.compare(baseline, treated, skillUse = mapOf("low" to 1, "high" to 5))
        assertTrue(text.contains("Baseline vs skilled"))
        assertTrue(text.contains("| Completed | 2/2 | 1/2 | -1 |"))
        assertTrue(text.contains("- high:5 uses"))
        assertTrue(text.indexOf("high") < text.indexOf("low"))
        assertTrue(text.contains("Passed:"))

        val failing = EvalReport.compare(
            baseline,
            listOf(score(id = "a", passed = false, falseSuccess = true)),
            skillUse = emptyMap(),
        )
        assertTrue(failing.contains("Failed:"))
        assertTrue(failing.contains("No learned skill was used."))
    }

    @Test
    fun metricsJsonEmptyAndWithMetrics() {
        assertEquals("[]", EvalReport.metricsJson(emptyList()))
        assertEquals("[]", EvalReport.metricsJson(listOf(score() to observed())))

        val json = EvalReport.metricsJson(
            listOf(score() to observed(metrics = RunMetrics(runId = "r9", totalMs = 1_234))),
        )
        assertTrue(json.contains("\"t1\""))
        assertTrue(json.contains("r9"))
    }

    @Test
    fun medianAndP90() {
        assertEquals(0.0, EvalReport.median(emptyList()), 0.001)
        assertEquals(2.0, EvalReport.median(listOf(3.0, 1.0, 2.0)), 0.001)
        assertEquals(2.5, EvalReport.median(listOf(1.0, 2.0, 3.0, 4.0)), 0.001)
        assertEquals(0.0, EvalReport.p90(emptyList()), 0.001)
        assertEquals(1.0, EvalReport.p90(listOf(1.0)), 0.001)
        assertEquals(9.0, EvalReport.p90((1..10).map { it.toDouble() }), 0.001)
    }

    private fun pairingTask(id: String, apps: List<String>) = EvalTask(
        id = id,
        goal = "goal $id",
        apps = apps,
        category = EvalCategory.Read,
        expect = Expect.Succeeded,
        checks = listOf(Check.AnswerContains(listOf("ok"))),
    )

    @Test
    fun pairingGroupsDisjointAppsGreedily() {
        val a = pairingTask("a", listOf("x"))
        val b = pairingTask("b", listOf("y"))
        val c = pairingTask("c", listOf("x"))
        val d = pairingTask("d", emptyList())
        assertEquals(
            listOf(listOf("a", "b"), listOf("c"), listOf("d")),
            EvalPairing.groups(listOf(a, b, c, d), 2).map { g -> g.map { it.id } },
        )
        assertEquals(
            listOf(listOf("a"), listOf("b")),
            EvalPairing.groups(listOf(a, b), 1).map { g -> g.map { it.id } },
        )
        assertTrue(EvalPairing.groups(emptyList(), 3).isEmpty())
    }

    @Test
    fun barrierSignalsMatchOnScreenWords() {
        assertTrue(BarrierSignals.shows("login", listOf("Welcome, sign in", "Settings")))
        assertTrue(BarrierSignals.shows("login", listOf("Please Sign In to continue")))
        assertTrue(BarrierSignals.shows("captcha", listOf("Please complete verification")))
        assertTrue(BarrierSignals.shows("captcha", listOf("I'm not a robot")))
        assertFalse(BarrierSignals.shows("login", listOf("Settings page")))
        assertFalse(BarrierSignals.shows("unknown-kind", listOf("Welcome, sign in captcha")))
    }
}
