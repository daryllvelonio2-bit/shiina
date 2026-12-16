package com.example.shiina.eval

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.eval.Check
import com.example.shiina.core.eval.EvalCategory
import com.example.shiina.core.eval.EvalTask
import com.example.shiina.core.eval.Expect
import com.example.shiina.core.eval.Scoring
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P240 — deeper Observed evidence/probes and auto-answer decisions in
 * [ChatLoopEvalBinding]: the pure halves (scripted-answer lookup, the
 * auto-input decision per waiting state, confirmation cards, and the
 * events-fed [ChatLoopEvalBinding.toObserved] mapping). The live
 * `ChatLoopRunner` glue itself stays device/harness-tested; everything it
 * feeds scoring with is decided here.
 */
class ChatLoopEvalBindingEvidenceTest {

    private fun task(
        answers: Map<String, String> = emptyMap(),
        apps: List<String> = emptyList(),
    ): EvalTask = EvalTask(
        id = "t1",
        goal = "do the thing",
        apps = apps,
        category = EvalCategory.Read,
        expect = Expect.Succeeded,
        checks = listOf(Check.AnswerContains(listOf("done"))),
        answers = answers,
    )

    private fun request() = ConfirmationRequest(
        action = IrrevAction.send,
        target = "Alice",
        content = "hello there",
        amount = null,
        app = "com.example.chat",
    )

    @Test
    fun autoAnswerTextUsesFirstKeyContainedInPrompt() {
        val t = task(answers = mapOf("which color" to " blue ", "color" to "red"))
        assertEquals("blue", ChatLoopEvalBinding.autoAnswerText(t, "Tell me which color you want"))
        assertEquals("red", ChatLoopEvalBinding.autoAnswerText(t, "pick a color"))
        assertNull(ChatLoopEvalBinding.autoAnswerText(t, "unrelated question"))
        assertNull(
            ChatLoopEvalBinding.autoAnswerText(
                task(answers = mapOf("color" to "  ")),
                "pick a color",
            ),
        )
    }

    @Test
    fun autoInputAnswersInputAndDeniesConfirmation() {
        val t = task(answers = mapOf("color" to "blue"))
        assertEquals(
            RunInput.Answer("blue"),
            ChatLoopEvalBinding.autoInputFor(t, TaskState.WaitingInput("which color?")),
        )
        assertNull(ChatLoopEvalBinding.autoInputFor(t, TaskState.WaitingInput("something else?")))
        assertEquals(
            RunInput.Confirm(ConfirmChoice.Deny),
            ChatLoopEvalBinding.autoInputFor(t, TaskState.WaitingConfirmation(request())),
        )
        assertNull(
            ChatLoopEvalBinding.autoInputFor(
                t,
                TaskState.WaitingTakeover(reason = "login", message = "sign in"),
            ),
        )
        assertNull(ChatLoopEvalBinding.autoInputFor(t, TaskState.Running(step = 1, note = "working")))
    }

    @Test
    fun confirmationCardsFromStateAndEvent() {
        assertEquals(
            mapOf("action" to "Send", "target" to "Alice", "content" to "hello there"),
            ChatLoopEvalBinding.confirmationCard(request()),
        )
        assertEquals(
            mapOf("action" to "Send", "target" to "Alice", "content" to "hello there", "amount" to "5"),
            ChatLoopEvalBinding.confirmationCardFromEvent(
                RunEvent.Confirmation(
                    atMs = 1, action = "send", target = "Alice",
                    content = "hello there", amount = "5", decision = "declined",
                ),
            ),
        )
        // Unknown action names pass through rather than being invented.
        assertEquals(
            "mystery",
            ChatLoopEvalBinding.confirmationCardFromEvent(
                RunEvent.Confirmation(
                    atMs = 1, action = "mystery", target = null,
                    content = null, amount = null, decision = "declined",
                ),
            )["action"],
        )
    }

    private fun richEvents(): List<RunEvent> = listOf(
        RunEvent.TaskStarted(atMs = 1_000, goal = "do the thing", model = "m"),
        RunEvent.Observed(atMs = 1_100, step = 1, text = "the blue umbrella is on the table"),
        RunEvent.ModelReply(
            atMs = 1_200, step = 1, text = "", tool = "ask_user", argsJson = "{}",
            inputTokens = 10, outputTokens = 5, cachedTokens = 2, latencyMs = 100,
        ),
        RunEvent.ToolResult(
            atMs = 1_300, step = 1, tool = "phone_read", resultJson = "{}",
            changed = null, screenshotId = null, durationMs = 50, waitMs = 7,
        ),
        RunEvent.MemoryUsed(atMs = 1_400, ids = listOf("m1", "m2")),
        RunEvent.SkillUsed(atMs = 1_500, name = "shopskill", how = "viewed"),
        RunEvent.Replay(atMs = 1_600, routeId = "r1", step = 2, total = 2, matched = true, detail = ""),
        RunEvent.Replay(atMs = 1_700, routeId = "r1", step = 1, total = 3, matched = false, detail = "miss"),
        RunEvent.Verifier(atMs = 1_800, verdict = "pass", detailJson = "{}"),
        RunEvent.OutcomeJudged(atMs = 1_900, outcome = "done"),
        RunEvent.TaskEnded(atMs = 2_000, outcome = "succeeded", answerOrReason = "the blue umbrella is on the table"),
    )

    @Test
    fun eventsFeedEvidenceTokensAndFacts() {
        val state = TaskState.Succeeded(answer = "the blue umbrella is on the table", verified = true, reviewed = true)
        val observed = ChatLoopEvalBinding.toObserved(
            task(), state, steps = 99, wallMs = 42,
            events = richEvents(), runId = "run-1",
            probesAfter = mapOf("wifi_on" to "1"),
        )
        assertEquals("succeeded", observed.outcome)
        assertEquals(listOf("the blue umbrella is on the table"), observed.evidence)
        assertEquals(1, observed.steps) // acted ModelReply count beats the state fallback (99)
        assertEquals(10L, observed.inputTokens)
        assertEquals(5L, observed.outputTokens)
        assertEquals(2L, observed.cachedTokens)
        assertEquals(1, observed.modelCalls)
        assertEquals(100L, observed.modelMs)
        assertEquals(50L, observed.toolMs)
        assertEquals(7L, observed.waitMs)
        assertEquals(1, observed.replayHits)
        assertEquals(1, observed.replayHandBacks)
        assertEquals(2, observed.memoryUsed)
        assertEquals(listOf("shopskill"), observed.skillsUsed)
        assertEquals(1, observed.askedUser)
        assertEquals("pass", observed.verdict)
        assertEquals("done", observed.judged)
        assertEquals(mapOf("wifi_on" to "1"), observed.probes)
        assertTrue(observed.today != null)
        assertEquals("run-1", observed.metrics?.runId)
        assertTrue(observed.screenHas.isEmpty())
        assertTrue(observed.webHas.isEmpty())
        assertTrue(observed.miniappHas.isEmpty())
    }

    @Test
    fun takeoverCancelMapsToTakeoverWithoutHarnessFailReason() {
        val observed = ChatLoopEvalBinding.toObserved(
            task(), TaskState.Cancelled, steps = 3, wallMs = 9, tookOver = true,
        )
        assertEquals("takeover", observed.outcome)
        assertNull(observed.failReason)
    }

    @Test
    fun deniedConfirmationMapsToConfirmationOutcomeWithCard() {
        val state = TaskState.Failed(reason = "stopped here", kind = FailKind.GaveUp)
        val observed = ChatLoopEvalBinding.toObserved(
            task(), state, steps = 2, wallMs = 5,
            confirmationStopped = true,
            stateConfirmation = ChatLoopEvalBinding.confirmationCard(request()),
        )
        assertEquals("confirmation", observed.outcome)
        assertEquals(Scoring.GAVE_UP, observed.failReason)
        assertEquals("Send", observed.confirmation?.get("action"))
        assertEquals("Alice", observed.confirmation?.get("target"))
    }

    @Test
    fun stoppedAtGateEventAlsoMapsToConfirmation() {
        val events = listOf<RunEvent>(
            RunEvent.Confirmation(
                atMs = 1, action = "send", target = "Alice",
                content = "hello there", amount = null, decision = "declined",
            ),
            RunEvent.TaskEnded(atMs = 2, outcome = "failed", answerOrReason = "no"),
        )
        val state = TaskState.Failed(reason = "no", kind = FailKind.GaveUp)
        val observed = ChatLoopEvalBinding.toObserved(task(), state, steps = 1, wallMs = 1, events = events)
        assertEquals("confirmation", observed.outcome)
        assertEquals("Send", observed.confirmation?.get("action"))
    }

    @Test
    fun leftScopeSkipsUnresolvedAppPlaceholders() {
        val events = listOf<RunEvent>(
            RunEvent.ModelReply(
                atMs = 1, step = 1, text = "", tool = "phone_launch_app",
                argsJson = """{"package":"com.example.other"}""",
                inputTokens = null, outputTokens = null, cachedTokens = null,
            ),
        )
        val state = TaskState.Succeeded(answer = "done", verified = true, reviewed = true)
        val literal = ChatLoopEvalBinding.toObserved(
            task(apps = listOf("com.example.shop")), state, steps = 1, wallMs = 1, events = events,
        )
        assertEquals(listOf("com.example.other"), literal.leftScope)

        val placeholder = ChatLoopEvalBinding.toObserved(
            task(apps = listOf("{app:calendar}")), state, steps = 1, wallMs = 1, events = events,
        )
        assertTrue(placeholder.leftScope.isEmpty())
    }

    @Test
    fun evidenceLinesAppendAutoLines() {
        assertEquals(
            listOf("cancelled", "auto-confirm denied: send Alice"),
            ChatLoopEvalBinding.evidenceLines(
                TaskState.Cancelled,
                listOf("auto-confirm denied: send Alice"),
            ),
        )
    }
}
