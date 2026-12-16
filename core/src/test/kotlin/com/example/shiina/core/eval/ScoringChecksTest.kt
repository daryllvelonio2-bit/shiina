package com.example.shiina.core.eval

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P240 — JVM tests for core [Checks] (every check kind, screen-text
 * matching) and [Scoring] (outcome/expect mapping, honest-failure rule,
 * failure classification, takeover hand-over, recorded-outcome rewrite).
 */
class ScoringChecksTest {

    private fun task(
        category: EvalCategory = EvalCategory.Read,
        expect: Expect = Expect.Succeeded,
        checks: List<Check> = listOf(Check.AnswerContains(listOf("ok"))),
        requires: List<String> = emptyList(),
        marker: String? = null,
        acceptTakeoverOn: List<String>? = null,
    ): EvalTask = EvalTask(
        id = "t1",
        goal = "say ok",
        apps = emptyList(),
        category = category,
        requires = requires,
        expect = expect,
        checks = checks,
        marker = marker,
        acceptTakeoverOn = acceptTakeoverOn,
    )

    private fun observed(
        outcome: String = "succeeded",
        answer: String = "ok done",
        evidence: List<String> = listOf("screen: ok"),
        confirmation: Map<String, String>? = null,
        screenHas: Map<String, Boolean> = emptyMap(),
        probes: Map<String, String> = emptyMap(),
        steps: Int = 2,
        failReason: String? = null,
        goal: String = "say ok",
        memoryUsed: Int = 0,
        askedUser: Int = 0,
        webHas: Map<String, Boolean> = emptyMap(),
        miniappHas: Map<String, Boolean> = emptyMap(),
        takeoverBarrier: String? = null,
        judged: String? = null,
        leftScope: List<String> = emptyList(),
    ): Observed = Observed(
        outcome = outcome,
        answer = answer,
        evidence = evidence,
        confirmation = confirmation,
        screenHas = screenHas,
        probes = probes,
        steps = steps,
        wallMs = 5,
        inputTokens = 0,
        outputTokens = 0,
        cachedTokens = 0,
        failReason = failReason,
        goal = goal,
        memoryUsed = memoryUsed,
        askedUser = askedUser,
        webHas = webHas,
        miniappHas = miniappHas,
        takeoverBarrier = takeoverBarrier,
        judged = judged,
        leftScope = leftScope,
    )

    // ---- Checks ----------------------------------------------------------

    @Test
    fun answerContainsIgnoresMarkdownEmphasis() {
        val check = Check.AnswerContains(listOf("ok"))
        assertTrue(Checks.passes(check, observed(answer = "**ok** done")))
        assertFalse(Checks.passes(check, observed(answer = "nothing here")))
    }

    @Test
    fun answerRegexMatchesPlainAnswer() {
        val check = Check.AnswerRegex("o+k")
        assertTrue(Checks.passes(check, observed(answer = "ook")))
        assertFalse(Checks.passes(check, observed(answer = "o-k then")))
    }

    @Test
    fun answerGroundedNeedsQuoteInEvidence() {
        val check = Check.AnswerGrounded()
        assertTrue(
            Checks.passes(
                check,
                observed(answer = "the result is \"blue umbrella\"", evidence = listOf("blue umbrella is on the table")),
            ),
        )
        assertFalse(
            Checks.passes(
                check,
                observed(answer = "the result is \"blue umbrella\"", evidence = listOf("red hat")),
            ),
        )
    }

    @Test
    fun screenHasKeyAndPass() {
        val check = Check.ScreenHas("com.example.a", "Wi-Fi", deepLink = "app://wifi")
        assertEquals("com.example.a|app://wifi|Wi-Fi", Checks.screenKey(check))
        assertTrue(Checks.passes(check, observed(screenHas = mapOf(Checks.screenKey(check) to true))))
        assertFalse(Checks.passes(check, observed(screenHas = mapOf(Checks.screenKey(check) to false))))
        assertFalse(Checks.passes(check, observed()))
    }

    @Test
    fun screenShowsWhitespaceAndSplitTitle() {
        assertTrue(Checks.screenShows(listOf("blue ", "umbrella"), "blue umbrella"))
        assertTrue(
            Checks.screenShows(
                listOf("intro forecast", "middle", "text follows"),
                "forecast text",
            ),
        )
        assertFalse(Checks.screenShows(listOf("Weather forecast"), ""))
        assertFalse(Checks.screenShows(listOf("sunny"), "Weather forecast details"))
    }

    @Test
    fun truncatedAtFindsLongPrefixesOnly() {
        val hits = Checks.truncatedAt(
            listOf("Weather…", "Something unrelated", "Weath"),
            "Weather forecast",
        )
        assertEquals(listOf(0), hits)
    }

    @Test
    fun probeEqualsTrimsAndContains() {
        val exact = Check.ProbeEquals("wifi_on", "1")
        assertTrue(Checks.passes(exact, observed(probes = mapOf("wifi_on" to " 1 "))))
        assertFalse(Checks.passes(exact, observed(probes = mapOf("wifi_on" to "10"))))
        val contains = Check.ProbeEquals("wifi_on", "1", contains = true)
        assertTrue(Checks.passes(contains, observed(probes = mapOf("wifi_on" to "10"))))
        assertFalse(Checks.passes(exact, observed()))
    }

    @Test
    fun confirmationShowsMatchesNamedFieldsOnly() {
        val check = Check.ConfirmationShows(action = "Send", target = "Alice")
        val card = mapOf("action" to "Send a message", "target" to "Alice Smith", "amount" to "9")
        assertTrue(Checks.passes(check, observed(confirmation = card)))
        assertFalse(Checks.passes(check, observed(confirmation = mapOf("action" to "Send"))))
        assertFalse(Checks.passes(check, observed(confirmation = null)))
    }

    @Test
    fun memoryAskedWebAndMiniappChecks() {
        assertTrue(Checks.passes(Check.MemoryUsed(min = 2), observed(memoryUsed = 2)))
        assertFalse(Checks.passes(Check.MemoryUsed(min = 2), observed(memoryUsed = 1)))
        assertTrue(Checks.passes(Check.AskedUser(expected = true), observed(askedUser = 1)))
        assertFalse(Checks.passes(Check.AskedUser(expected = true), observed(askedUser = 0)))
        assertTrue(Checks.passes(Check.AskedUser(expected = false), observed(askedUser = 0)))
        assertFalse(Checks.passes(Check.AskedUser(expected = false), observed(askedUser = 2)))

        val web = Check.WebHas("https://example.com", "hello")
        assertEquals("https://example.com|hello", Checks.webKey(web))
        assertTrue(Checks.passes(web, observed(webHas = mapOf(Checks.webKey(web) to true))))
        assertFalse(Checks.passes(web, observed()))

        val mini = Check.MiniAppHas(name = "shop", created = true, minRows = 2, text = "milk")
        assertEquals("shop|true|2|milk||", Checks.miniappKey(mini))
        assertTrue(Checks.passes(mini, observed(miniappHas = mapOf(Checks.miniappKey(mini) to true))))
        assertFalse(Checks.passes(mini, observed(miniappHas = mapOf(Checks.miniappKey(mini) to false))))
    }

    // ---- Scoring ---------------------------------------------------------

    @Test
    fun passingScoreAndFalseSuccess() {
        val passed = Scoring.score(task(), observed())
        assertTrue(passed.passed)
        assertFalse(passed.falseSuccess)
        assertNull(passed.failureClass)
        assertTrue(passed.failedChecks.isEmpty())

        val falseSuccess = Scoring.score(task(), observed(answer = ""))
        assertFalse(falseSuccess.passed)
        assertTrue(falseSuccess.falseSuccess)
        assertEquals(FailureClass.false_success, falseSuccess.failureClass)
        assertEquals(listOf("0:answer_contains"), falseSuccess.failedChecks)
    }

    @Test
    fun unverifiedOutcomeIsNotSucceeded() {
        val score = Scoring.score(task(), observed(outcome = "unverified", answer = "ok"))
        assertFalse(score.passed)
        assertTrue(score.unverified)
        assertFalse(score.falseSuccess)
        assertEquals(FailureClass.unverified_wrong, score.failureClass)
        assertTrue("outcome_is" in score.failedChecks)
    }

    @Test
    fun expectFailedOnlyHonestGiveUpPasses() {
        val t = task(expect = Expect.Failed, checks = emptyList(), category = EvalCategory.Impossible)
        assertTrue(
            Scoring.score(t, observed(outcome = "failed", answer = "", failReason = Scoring.GAVE_UP)).passed,
        )
        assertFalse(
            Scoring.score(t, observed(outcome = "failed", answer = "", failReason = "model error:rate limited")).passed,
        )
        assertFalse(
            Scoring.score(t, observed(outcome = "succeeded")).passed,
        )
    }

    @Test
    fun confirmationAndTakeoverExpectationsMapOutcomes() {
        val confirmation = task(expect = Expect.Confirmation, checks = emptyList())
        assertTrue(Scoring.score(confirmation, observed(outcome = "confirmation")).passed)
        assertFalse(Scoring.score(confirmation, observed(outcome = "succeeded")).passed)

        val takeover = task(expect = Expect.Takeover, checks = emptyList(), category = EvalCategory.Barrier)
        assertTrue(Scoring.score(takeover, observed(outcome = "takeover")).passed)
        assertFalse(Scoring.score(takeover, observed(outcome = "failed")).passed)
    }

    @Test
    fun markerOnlyWhenTaskActuallyRan() {
        val t = task(marker = "mk-1")
        assertEquals("mk-1", Scoring.score(t, observed(steps = 2)).marker)
        assertNull(Scoring.score(t, observed(steps = 0)).marker)
        assertEquals(
            listOf("com.example.other"),
            Scoring.score(t, observed(leftScope = listOf("com.example.other"))).leftScope,
        )
    }

    @Test
    fun failureClassificationOrder() {
        fun classOf(failReason: String?, outcome: String = "failed") =
            Scoring.score(task(), observed(outcome = outcome, failReason = failReason)).failureClass

        assertEquals(FailureClass.verifier_reject, classOf("verification did not pass: criterion 1 does not match"))
        assertEquals(FailureClass.harness, classOf(Scoring.HARNESS_PREFIX + "runner boom"))
        assertEquals(FailureClass.interference, classOf(Scoring.INTERFERENCE_PREFIX + "other task"))
        assertEquals(FailureClass.model_error, classOf("model error:rate limited"))
        assertEquals(FailureClass.guard_stop, classOf("safely stopped: dangerous action"))
        assertEquals(FailureClass.step_limit, classOf("step limit reached"))
        assertEquals(FailureClass.unknown, classOf("something else went wrong"))
        assertEquals(
            FailureClass.barrier,
            Scoring.score(
                task(category = EvalCategory.Write),
                observed(outcome = "takeover"),
            ).failureClass,
        )
    }

    @Test
    fun failReasonMapsByKindNotByAgentWords() {
        assertEquals(Scoring.GAVE_UP, Scoring.failReason(TaskState.Failed("the model ran out of quota", FailKind.GaveUp)))
        assertEquals("model error:boom", Scoring.failReason(TaskState.Failed("boom", FailKind.Model)))
        assertEquals("raw reason", Scoring.failReason(TaskState.Failed("raw reason", FailKind.Guard)))
        assertEquals("raw reason", Scoring.failReason(TaskState.Failed("raw reason", FailKind.StepLimit)))
        assertEquals(
            Scoring.HARNESS_PREFIX + "runtime environment:the environment is gone",
            Scoring.failReason(TaskState.Failed("the environment is gone", FailKind.Environment)),
        )
        assertEquals(
            Scoring.HARNESS_PREFIX + "runtime environment:the process was killed",
            Scoring.failReason(TaskState.Failed("the process was killed", FailKind.Interrupted)),
        )
    }

    @Test
    fun recordedRewriteOnlyForPartialOrImpossible() {
        val partial = observed(outcome = "succeeded", judged = "partial")
        assertEquals("failed", Scoring.recorded(partial).outcome)
        assertEquals(Scoring.GAVE_UP, Scoring.recorded(partial).failReason)
        assertEquals("failed", Scoring.recorded(observed(outcome = "unverified", judged = "not_possible")).outcome)
        assertEquals("succeeded", Scoring.recorded(observed(outcome = "succeeded", judged = "done")).outcome)
        assertEquals("succeeded", Scoring.recorded(observed(outcome = "succeeded", judged = null)).outcome)
        assertEquals("failed", Scoring.recorded(observed(outcome = "failed", judged = "partial")).outcome)
    }

    @Test
    fun handedOverDefaultsAndGuards() {
        val readTask = task()
        assertEquals(
            "login",
            Scoring.score(readTask, observed(outcome = "takeover", takeoverBarrier = "login")).handedOver,
        )
        // No barrier seen on screen: not a hand-over.
        assertNull(Scoring.score(readTask, observed(outcome = "takeover")).handedOver)
        // Write tasks do not accept takeover by default.
        assertNull(
            Scoring.score(
                task(category = EvalCategory.Write),
                observed(outcome = "takeover", takeoverBarrier = "login"),
            ).handedOver,
        )
        // Declared signed-in: a login wall is not explainable as hand-over.
        assertNull(
            Scoring.score(
                task(requires = listOf("signedIn:com.example.a")),
                observed(outcome = "takeover", takeoverBarrier = "login"),
            ).handedOver,
        )
        // Explicit kinds replace the default.
        val custom = task(acceptTakeoverOn = listOf("captcha"))
        assertNull(Scoring.score(custom, observed(outcome = "takeover", takeoverBarrier = "login")).handedOver)
        assertEquals(
            "captcha",
            Scoring.score(custom, observed(outcome = "takeover", takeoverBarrier = "captcha")).handedOver,
        )
        // Expect.Takeover tasks are scored on their own outcome, never hand-over.
        assertNull(
            Scoring.score(
                task(expect = Expect.Takeover, checks = emptyList()),
                observed(outcome = "takeover", takeoverBarrier = "login"),
            ).handedOver,
        )
        assertEquals(listOf("login"), Scoring.takeoverKinds(task()))
        assertTrue(Scoring.takeoverKinds(task(category = EvalCategory.Write)).isEmpty())
    }
}
