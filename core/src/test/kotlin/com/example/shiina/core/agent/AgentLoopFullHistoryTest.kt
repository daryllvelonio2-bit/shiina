package com.example.shiina.core.agent

import com.example.shiina.core.learn.memory.finishReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.testing.TOOLS
import com.example.shiina.core.assembly.toolDispatcher

/**
 * Persistent worker sessions (`RunSpec.fullHistory`): the whole stored
 * transcript reaches the model at the opening of the next job; the default
 * path keeps the historical 5-turn / 2,500-token window.
 */
class AgentLoopFullHistoryTest {
    private fun transcript(turns: Int): List<Turn> =
        (1..turns).map { Turn("Job $it words", "Result $it done.", "succeeded") }

    private fun spec(id: String, goal: String, prior: List<Turn>, full: Boolean) = RunSpec(
        id = RunId(id), goal = goal, threadId = "worker-1", priorTurns = prior, fullHistory = full,
    )

    // One scripted finish, repeated for any extra calls (stage plan / review), so the run
    // terminates on the first answer; reviewFinalAnswer is off like the product chat path.
    private fun loop(model: FakeModel) = AgentLoop(model, toolDispatcher(FakeScreen()), "B", reviewFinalAnswer = false)

    @Test fun fullHistoryJobSeesEveryEarlierJob() {
        val model = FakeModel(finishReply, repeatLast = true)
        runBlocking {
            loop(model)
                .run(spec("run-2", "Job 12 words again", transcript(11), full = true), RunInbox())
        }
        val msgs = model.requests.first().withoutRuntime().map { it.plainText() }
        assertTrue(msgs[0].startsWith(Conversation.HEADER))
        // The first job is 11 turns back: outside the default window, present when full.
        assertTrue("Job 1 words" in msgs[0])
        assertTrue("Job 11 words" in msgs[0])
        assertTrue("Result 11 done." in msgs[0])
        assertEquals("Job 12 words again", msgs[1])
    }

    @Test fun defaultJobKeepsTheHistoricalWindow() {
        val model = FakeModel(finishReply, repeatLast = true)
        runBlocking {
            loop(model)
                .run(spec("run-2", "Job 12 words again", transcript(11), full = false), RunInbox())
        }
        val msgs = model.requests.first().withoutRuntime().map { it.plainText() }
        assertTrue(msgs[0].startsWith(Conversation.HEADER))
        assertFalse("Job 1 words" in msgs[0])
        assertTrue("Job 11 words" in msgs[0])
        assertEquals("Job 12 words again", msgs[1])
    }

    @Test fun fullHistorySurvivesTheOpeningBudget() {
        // A transcript far larger than the 8,000-token opening budget still arrives whole.
        val prior = (1..8).map { Turn("Job $it words", "Result $it. ".repeat(400), "succeeded") }
        val model = FakeModel(finishReply, repeatLast = true)
        runBlocking {
            loop(model)
                .run(spec("run-9", "Continue", prior, full = true), RunInbox())
        }
        val first = model.requests.first().withoutRuntime().first()
        val body = ContextBuilder.bodyOf(first)!!
        assertTrue((1..8).all { "Job $it words" in body })
        assertTrue((1..8).all { "Result $it." in body })
        assertFalse("…" in body)
    }
}
