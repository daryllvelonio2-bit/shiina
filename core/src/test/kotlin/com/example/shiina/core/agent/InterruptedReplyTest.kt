package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.testing.InterruptibleStream
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.testing.fakeModel
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When an interjection cancels the streaming request, the text the user already saw is recorded into history ahead of the interjection;
 * when the reply finishes just before the interjection arrives, the finished part is pinned above the interjection (the UI does not lose it).
 */
class InterruptedReplyTest {
    private fun spec() = RunSpec(RunId("r1"), "check today's weather", "thread-1")
    private val steerText = "Change it to tomorrow's weather"

    private class Events : RunSink {
        val interrupted = mutableListOf<String>()
        override fun event(e: RunEvent) {
            if (e is RunEvent.State && e.name == "reply_interrupted") interrupted += e.detail
        }
    }

    /** Run once: the first request streams [chunks] then stalls, an interjection lands, and the model answers afterwards. Returns the messages the second request saw. */
    private suspend fun kotlinx.coroutines.test.TestScope.steerDuring(
        chunks: List<String>, events: Events = Events(), streamReplies: Boolean = true,
    ): List<Message> {
        val inner = fakeModel("main") { answer("Cloudy tomorrow.") }
        val model = InterruptibleStream(inner, chunks)
        val inbox = RunInbox()
        val running = async {
            AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", streamReplies = streamReplies, sink = events).run(spec(), inbox)
        }
        model.entered.await()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("m1", steerText)))
        val end = running.await()
        assertTrue(model.cancelled)
        assertTrue(end is TaskState.Succeeded)
        assertEquals(1, inner.requests.size)
        return inner.requests[0].messages
    }

    private fun List<Message>.shiinaTexts() =
        filter { it.role == Role.Assistant && it.author == Author.Shiina }.map { m -> m.parts.filterIsInstance<Part.Text>().joinToString("") { it.text } }

    @Test fun keepsTheTextTheUserSawRightBeforeTheSteer() = runTest {
        val events = Events()
        val messages = steerDuring(listOf("OK, let me first", "OK, let me check today's weather "), events)
        val kept = messages.indexOfLast { it.role == Role.Assistant }
        assertEquals(listOf("OK, let me check today's weather"), messages.shiinaTexts())
        assertEquals(listOf(Part.Text("OK, let me check today's weather")), messages[kept].parts)
        val next = messages[kept + 1]
        assertEquals(Author.User, next.author)
        assertEquals("${AgentLoop.STEER_MARKER}\n$steerText", (next.parts.first() as Part.Text).text)
        assertEquals(listOf("OK, let me check today's weather"), events.interrupted)
    }

    @Test fun nothingIsKeptWhenNoTextWasShown() = runTest {
        val events = Events()
        val messages = steerDuring(emptyList(), events)
        assertTrue(messages.shiinaTexts().isEmpty())
        assertTrue(events.interrupted.isEmpty())
    }

    @Test fun textClearedByARetryIsNotKept() = runTest {
        val events = Events()
        val messages = steerDuring(listOf("Let me take a look first", ""), events)
        assertTrue(messages.shiinaTexts().isEmpty())
        assertTrue(events.interrupted.isEmpty())
    }

    @Test fun nothingIsKeptWhenRepliesAreNotStreamedToTheScreen() = runTest {
        val events = Events()
        val messages = steerDuring(listOf("OK, let me check today's weather"), events, streamReplies = false)
        assertTrue(messages.shiinaTexts().isEmpty())
        assertTrue(events.interrupted.isEmpty())
    }

    @Test fun aModelThatDoesNotStreamLeavesNothingBehind() = runTest {
        val entered = CompletableDeferred<Unit>()
        val requests = mutableListOf<List<Message>>()
        val model = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                requests += messages
                if (requests.size == 1) { entered.complete(Unit); awaitCancellation() }
                return answerReply("Cloudy tomorrow.")
            }
        }
        val inbox = RunInbox()
        val running = async { AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", streamReplies = true).run(spec(), inbox) }
        entered.await()
        inbox.send(RunInput.Steer("m1", steerText))
        running.await()
        assertTrue(requests[1].shiinaTexts().isEmpty())
    }

    private class AllStates : RunSink {
        val states = mutableListOf<Pair<String, String>>()
        override fun event(e: RunEvent) { if (e is RunEvent.State) states += e.name to e.detail }
        fun detail(name: String) = states.filter { it.first == name }.map { it.second }
    }

    // The reply finished just as the interjection arrived: the reply is recorded into history as usual, the finished part (full text, untruncated) goes to the UI pinned above the interjection, and it does not count as interrupted
    @Test fun aReplyThatFinishedJustBeforeTheSteerIsKeptOnScreen() = runTest {
        val full = "Sunny today, high of 25 degrees, windy in the evening."
        val inbox = RunInbox()
        val all = AllStates()
        val sink = object : RunSink {
            override fun event(e: RunEvent) {
                all.event(e)
                if (e is RunEvent.ModelReply && e.step == 1) runBlocking { inbox.send(RunInput.Steer("late", steerText)) }
            }
        }
        val model = FakeModel(answerReply(full), answerReply("Cloudy tomorrow."))
        val end = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", streamReplies = true, sink = sink).run(spec(), inbox)
        assertEquals("Cloudy tomorrow.", (end as TaskState.Succeeded).answer)
        assertEquals(listOf(full), model.requests[1].shiinaTexts())
        assertEquals(listOf(full), all.detail("reply_finished_before_steer"))
        assertTrue(all.detail("reply_interrupted").isEmpty())
        assertEquals(listOf("reply_finished_before_steer", "steer_received"),
            all.states.map { it.first }.filter { it == "reply_finished_before_steer" || it == "steer_received" })
    }

    // When no text was ever shown (no streaming display), there is nothing to pin and the interjection attaches as usual
    @Test fun nothingIsAttachedWhenTheFinishedReplyWasNotShown() = runTest {
        val inbox = RunInbox()
        val all = AllStates()
        val sink = object : RunSink {
            override fun event(e: RunEvent) {
                all.event(e)
                if (e is RunEvent.ModelReply && e.step == 1) runBlocking { inbox.send(RunInput.Steer("late", steerText)) }
            }
        }
        val model = FakeModel(answerReply("Sunny today."), answerReply("Cloudy tomorrow."))
        AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink).run(spec(), inbox)
        assertEquals(2, model.requests.size)
        assertTrue(all.detail("reply_finished_before_steer").isEmpty())
        assertEquals(1, all.detail("steer_received").size)
    }
}
