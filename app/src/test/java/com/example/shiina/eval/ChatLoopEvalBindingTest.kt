package com.example.shiina.eval

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.eval.Check
import com.example.shiina.core.eval.EvalCategory
import com.example.shiina.core.eval.EvalTask
import com.example.shiina.core.eval.Expect
import com.example.shiina.core.eval.Scoring
import com.example.shiina.core.safety.verify.AnswerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P240 — JVM tests for the pure terminal-state mapping in
 * [ChatLoopEvalBinding] (`toObserved` / `evidenceLines`). The runner glue
 * itself needs a live `ChatLoopRunner` and stays device/harness-tested;
 * everything it feeds scoring with is decided here.
 */
class ChatLoopEvalBindingTest {

    private fun task(): EvalTask = EvalTask(
        id = "t1",
        goal = "do the thing",
        apps = emptyList(),
        category = EvalCategory.Read,
        expect = Expect.Succeeded,
        checks = listOf(Check.AnswerContains(listOf("done"))),
    )

    @Test
    fun verifiedSuccessMapsToSucceededPass() {
        val state = TaskState.Succeeded(answer = "done", verified = true, reviewed = true)
        val observed = ChatLoopEvalBinding.toObserved(task(), state, steps = 7, wallMs = 1234)
        assertEquals("succeeded", observed.outcome)
        assertEquals("pass", observed.verdict)
        assertEquals("done", observed.answer)
        assertEquals(7, observed.steps)
        assertEquals(1234L, observed.wallMs)
        assertEquals(0L, observed.inputTokens)
        assertTrue(observed.evidence.isEmpty())
        assertNull(observed.failReason)
        assertNull(observed.confirmation)
        assertEquals("do the thing", observed.goal)
    }

    @Test
    fun doubtfulSuccessMapsToUnverified() {
        val state = TaskState.Succeeded(answer = "maybe done", verified = false, reviewed = true)
        val observed = ChatLoopEvalBinding.toObserved(task(), state, steps = 3, wallMs = 10)
        assertEquals("unverified", observed.outcome)
        assertEquals("cannot_verify", observed.verdict)
    }

    @Test
    fun unreviewedSuccessHasNoVerdict() {
        val state = TaskState.Succeeded(answer = "done", verified = true, reviewed = false)
        val observed = ChatLoopEvalBinding.toObserved(task(), state, steps = 1, wallMs = 1)
        assertEquals("succeeded", observed.outcome)
        assertNull(observed.verdict)
    }

    @Test
    fun failureMapsThroughCoreScoring() {
        val state = TaskState.Failed(reason = "boom", kind = FailKind.Model)
        val observed = ChatLoopEvalBinding.toObserved(task(), state, steps = 2, wallMs = 5)
        assertEquals("failed", observed.outcome)
        assertEquals(Scoring.failReason(state), observed.failReason)
    }

    @Test
    fun cancelledIsHarnessClassified() {
        val observed = ChatLoopEvalBinding.toObserved(task(), TaskState.Cancelled, steps = 0, wallMs = 0)
        assertEquals("cancelled", observed.outcome)
        assertTrue(observed.failReason!!.startsWith(Scoring.HARNESS_PREFIX))
    }

    @Test
    fun nonTerminalFinishIsHonestFailure() {
        val observed = ChatLoopEvalBinding.toObserved(task(), TaskState.Running(step = 1, note = "working"), steps = 1, wallMs = 9)
        assertEquals("failed", observed.outcome)
        assertTrue(observed.failReason!!.contains("non-terminal"))
    }

    @Test
    fun evidenceLinesRenderSourcesUnconfirmedAndNote() {
        val state = TaskState.Succeeded(
            answer = "ok",
            sources = listOf(
                AnswerSource(obsId = 1, kind = "screen", place = "Settings", title = "Wi-Fi", step = 2),
            ),
            unconfirmed = listOf("battery level"),
            note = "took a while",
        )
        assertEquals(
            listOf(
                "source step=2 kind=screen place=Settings title=Wi-Fi",
                "unconfirmed: battery level",
                "note: took a while",
            ),
            ChatLoopEvalBinding.evidenceLines(state),
        )
    }

    @Test
    fun evidenceLinesForFailureAndCancel() {
        assertEquals(
            listOf("failed (GaveUp): cannot do it"),
            ChatLoopEvalBinding.evidenceLines(TaskState.Failed(reason = "cannot do it", kind = FailKind.GaveUp)),
        )
        assertEquals(listOf("cancelled"), ChatLoopEvalBinding.evidenceLines(TaskState.Cancelled))
    }
}
