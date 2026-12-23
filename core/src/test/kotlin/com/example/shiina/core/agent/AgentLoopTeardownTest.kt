package com.example.shiina.core.agent

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.assembly.toolDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Teardown wiring: the outcome is judged after the answer is handed over ([OutcomeJudge]→[RunEvent.OutcomeJudged]), and the account is
 * written after a user stop ([StopSummary]→[AgentLoop.stopSummaryText] + the stop_summary event). Pure JVM, fake model script replay.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopTeardownTest {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c-${idSeq++}", name, args)
    private fun tools(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
    private fun finish(answer: String = "done") = answerReply(answer)

    private companion object { var idSeq = 0 }

    private fun loop(
        model: ChatModel, judge: OutcomeJudge? = null, stop: StopSummary? = null,
        sink: RunSink = RunSink.NONE,
    ) = AgentLoop(
        model, toolDispatcher(FakeScreen()), "BASE", 60,
        sink = sink, outcomeJudge = judge, stopSummaryWriter = stop,
    )

    /** Judged only after acting: one tool call, then the answer; the judge replies done and the result goes into the run record. */
    @Test fun handsOnSuccessIsJudgedAndRecorded() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val judgeModel = FakeModel(answerReply("""{"outcome":"done","reason":""}"""))
        val l = loop(
            FakeModel(tools(call("phone_list_apps")), finish("installed these")),
            judge = OutcomeJudge(judgeModel), sink = sink,
        )
        val end = l.run("see what is installed")
        assertTrue(end is TaskState.Succeeded)
        val judged = events.filterIsInstance<RunEvent.OutcomeJudged>()
        assertEquals(listOf("done"), judged.map { it.outcome })
        assertEquals(RunOutcome.Done, RunOutcome.recorded(events))
        // TaskEnded is recorded at loop end, before the judging that follows the handed-over answer.
        val endIdx = events.indexOfFirst { it is RunEvent.TaskEnded }
        val judgedIdx = events.indexOfFirst { it is RunEvent.OutcomeJudged }
        assertTrue(endIdx >= 0 && judgedIdx > endIdx)
    }

    /** A pure chat (no tool call) is not judged: the judge model is never asked. */
    @Test fun chatOnlyRunIsNotJudged() = runTest {
        val judgeModel = FakeModel(answerReply("""{"outcome":"done"}"""))
        val l = loop(FakeModel(finish("small talk")), judge = OutcomeJudge(judgeModel))
        l.run("hello")
        assertEquals(0, judgeModel.requests.size)
    }

    /** A verdict the judge cannot read becomes _unknown_ and leaves the answer already handed over alone. */
    @Test fun unreadableVerdictLeavesUnknown() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val l = loop(
            FakeModel(tools(call("phone_list_apps")), finish("done")),
            judge = OutcomeJudge(FakeModel(answerReply("hmm")), FakeModel(answerReply("ok"))),
            sink = sink,
        )
        val end = l.run("look")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(listOf("unknown"), events.filterIsInstance<RunEvent.OutcomeJudged>().map { it.outcome })
    }

    /** With no judge configured (null by default) the answer is handed over as before and no OutcomeJudged is recorded. */
    @Test fun noJudgeConfiguredKeepsOldBehavior() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val l = loop(FakeModel(tools(call("phone_list_apps")), finish("done")), sink = sink)
        assertTrue(l.run("look") is TaskState.Succeeded)
        assertTrue(events.none { it is RunEvent.OutcomeJudged })
    }

    /** A stop writes the account: text only after acting, plus one stop_summary event (StopSummary.plain builds it in code, no model asked). */
    @Test fun cancelAfterActingWritesStopSummary() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        // The first round really calls phone_list_apps (producing an Activity), the second hangs waiting for the cancel.
        val base = FakeModel(tools(call("phone_list_apps")))
        val scripted = object : ChatModel {
            override val capabilities get() = base.capabilities
            private var first = true
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                if (first) { first = false; base.complete(system, messages, tools) } else awaitCancellation()
        }
        val l = loop(scripted, stop = StopSummary(null), sink = sink)
        val run = async { l.run("see what is installed") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertNotNull(l.stopSummaryText)
        assertTrue(events.any { it is RunEvent.State && it.name == AgentLoop.STOP_SUMMARY_STATE })
    }

    /** IMP-158: after cancellation, buildStopSummary runs under NonCancellable so the model-written account is produced (not just the plain fallback). */
    @Test fun cancelAfterActingWritesModelStopSummary() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val base = FakeModel(tools(call("phone_list_apps")))
        val scripted = object : ChatModel {
            override val capabilities get() = base.capabilities
            private var first = true
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                if (first) { first = false; base.complete(system, messages, tools) } else awaitCancellation()
        }
        val writer = FakeModel(answerReply("Model account: opened the app list."))
        val l = loop(scripted, stop = StopSummary(writer), sink = sink)
        val run = async { l.run("see what is installed") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals("Model account: opened the app list.", l.stopSummaryText)
        assertEquals(1, writer.requests.size)
    }

    /** Stopped before doing anything: nothing to account for, the text is null. */
    @Test fun cancelBeforeAnythingHasNoSummary() = runTest {
        val hang = object : ChatModel {
            override val capabilities = Capabilities(true, 1000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = awaitCancellation()
        }
        val l = loop(hang, stop = StopSummary(null))
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertNull(l.stopSummaryText)
    }
}