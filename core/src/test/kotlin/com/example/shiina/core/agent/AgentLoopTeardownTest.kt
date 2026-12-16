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
 * 收尾接线:回答交出后判结局([OutcomeJudge]→[RunEvent.OutcomeJudged])、用户停止后拼交代
 * ([StopSummary]→[AgentLoop.stopSummaryText]+stop_summary 事件)。纯 JVM,假模型脚本回放。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopTeardownTest {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c-${idSeq++}", name, args)
    private fun tools(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
    private fun finish(answer: String = "好了") = answerReply(answer)

    private companion object { var idSeq = 0 }

    private fun loop(
        model: ChatModel, judge: OutcomeJudge? = null, stop: StopSummary? = null,
        sink: RunSink = RunSink.NONE,
    ) = AgentLoop(
        model, toolDispatcher(FakeScreen()), "BASE", 60,
        sink = sink, outcomeJudge = judge, stopSummaryWriter = stop,
    )

    /** 动过手才判:先调一个工具再交回答,判官回 done,结果记进运行记录。 */
    @Test fun handsOnSuccessIsJudgedAndRecorded() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val judgeModel = FakeModel(answerReply("""{"outcome":"done","reason":""}"""))
        val l = loop(
            FakeModel(tools(call("phone_list_apps")), finish("装了这些")),
            judge = OutcomeJudge(judgeModel), sink = sink,
        )
        val end = l.run("看看装了什么")
        assertTrue(end is TaskState.Succeeded)
        val judged = events.filterIsInstance<RunEvent.OutcomeJudged>()
        assertEquals(listOf("done"), judged.map { it.outcome })
        assertEquals(RunOutcome.Done, RunOutcome.recorded(events))
    }

    /** 纯问答(没调工具)不判结局:判官模型一次也不被问。 */
    @Test fun chatOnlyRunIsNotJudged() = runTest {
        val judgeModel = FakeModel(answerReply("""{"outcome":"done"}"""))
        val l = loop(FakeModel(finish("闲聊")), judge = OutcomeJudge(judgeModel))
        l.run("你好")
        assertEquals(0, judgeModel.requests.size)
    }

    /** 判官读不懂回_unknown_,不影响已交出的回答。 */
    @Test fun unreadableVerdictLeavesUnknown() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val l = loop(
            FakeModel(tools(call("phone_list_apps")), finish("好了")),
            judge = OutcomeJudge(FakeModel(answerReply("嗯")), FakeModel(answerReply("好的"))),
            sink = sink,
        )
        val end = l.run("看看")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(listOf("unknown"), events.filterIsInstance<RunEvent.OutcomeJudged>().map { it.outcome })
    }

    /** 没给判官(默认 null)照旧交回答,不记 OutcomeJudged。 */
    @Test fun noJudgeConfiguredKeepsOldBehavior() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val l = loop(FakeModel(tools(call("phone_list_apps")), finish("好了")), sink = sink)
        assertTrue(l.run("看看") is TaskState.Succeeded)
        assertTrue(events.none { it is RunEvent.OutcomeJudged })
    }

    /** 停的时候拼交代:做了事才有交代文本,并记一条 stop_summary 事件(StopSummary.plain 代码拼,不问模型)。 */
    @Test fun cancelAfterActingWritesStopSummary() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        // 第一轮真调 phone_list_apps(产生 Activity),第二轮挂住等取消。
        val base = FakeModel(tools(call("phone_list_apps")))
        val scripted = object : ChatModel {
            override val capabilities get() = base.capabilities
            private var first = true
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
                if (first) { first = false; base.complete(system, messages, tools) } else awaitCancellation()
        }
        val l = loop(scripted, stop = StopSummary(null), sink = sink)
        val run = async { l.run("看看装了什么") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertNotNull(l.stopSummaryText)
        assertTrue(events.any { it is RunEvent.State && it.name == AgentLoop.STOP_SUMMARY_STATE })
    }

    /** 没做过事就停:没什么可交代,文本为 null。 */
    @Test fun cancelBeforeAnythingHasNoSummary() = runTest {
        val hang = object : ChatModel {
            override val capabilities = Capabilities(true, false, 1000, false)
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
