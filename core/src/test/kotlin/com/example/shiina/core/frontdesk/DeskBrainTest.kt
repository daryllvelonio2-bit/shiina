package com.example.shiina.core.frontdesk

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.testing.fakeModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A front desk that says it is on something but called no tool has dispatched
 * nothing, so the user would wait for nothing. [LlmBrain.run] sends that reply
 * back once with [LlmBrain.NOT_STARTED_NOTE] and the work is started in the same
 * turn; the check runs once per user turn, never for a note or a late result.
 */
class DeskBrainTest {
    /** Collects what the brain said and answers every tool call the way a live session would. */
    private class FakeReply : ReplyContext {
        val said = StringBuilder()
        val calls = mutableListOf<String>()

        override suspend fun say(delta: String) {
            said.append(delta)
        }

        override suspend fun callTool(name: String, arguments: JsonObject): JsonObject {
            calls += name
            return buildJsonObject { put("task_id", "t1") }
        }
    }

    private fun userTools() = DeskTools.specs(DeskToolSet.User).map { LlmBrain.toolSpec(it) }

    private fun text(message: com.example.shiina.core.model.Message): String =
        message.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }

    @Test
    fun aPromiseWithoutADispatchIsRetractedAndStartedInTheSameTurn() = runBlocking {
        val desk = fakeModel("desk") {
            answer("On it — checking the weather for tomorrow right now.")
            call(DeskTools.DISPATCH, "words" to "what is the weather tomorrow", "title" to "Weather")
            answer("Tomorrow is sunny all day.")
        }
        val judge = fakeModel("judge") { answer("STARTED_NOTHING\n") }
        val brain = LlmBrain(desk, "system", userTools(), judge = judge)
        val ctx = FakeReply()

        brain.reply("what is the weather tomorrow", ctx)

        // The judge saw the user's words and the reply, once.
        assertEquals(1, judge.requests.size)
        val judged = judge.requests.single().messages.filter { it.role == Role.User }.joinToString("\n") { text(it) }
        assertTrue(judged, judged.contains("what is the weather tomorrow"))
        assertTrue(judged, judged.contains("On it — checking the weather for tomorrow right now."))
        // The brain was sent back with the note, and the work started in this same turn.
        assertEquals(3, desk.requests.size)
        assertTrue(text(desk.requests[1].messages.last()).startsWith("[not started]"))
        assertTrue(text(desk.requests[1].messages.last()).contains("called no tool"))
        assertEquals(listOf(DeskTools.DISPATCH), ctx.calls)
        // Both replies reached the user; the second one is the whole turn's reply (see front_desk_text).
        assertTrue(ctx.said.toString().startsWith("On it — checking the weather for tomorrow right now."))
        assertTrue(ctx.said.toString().endsWith("Tomorrow is sunny all day."))
    }

    @Test
    fun aReplyThatAsksTheUserSomethingIsLeftAsItIs() = runBlocking {
        val desk = fakeModel("desk") { answer("What should the message say?") }
        val judge = fakeModel("judge") { answer("FINE") }
        val brain = LlmBrain(desk, "system", userTools(), judge = judge)
        val ctx = FakeReply()

        brain.reply("send Mom a message", ctx)

        assertEquals(1, judge.requests.size)
        assertEquals(1, desk.requests.size)
        assertTrue(ctx.calls.isEmpty())
        assertEquals("What should the message say?", ctx.said.toString())
        assertFalse(ctx.said.toString().contains("not started"))
    }

    @Test
    fun aReplyThatAlreadyCalledAToolIsNeverSentBack() = runBlocking {
        val desk = fakeModel("desk") {
            call(DeskTools.DISPATCH, "words" to "send Mom a message", "title" to "Message")
            answer("Sent.")
        }
        val judge = fakeModel("judge") { answer("STARTED_NOTHING") }
        val brain = LlmBrain(desk, "system", userTools(), judge = judge)
        val ctx = FakeReply()

        brain.reply("send Mom a message", ctx)

        assertTrue("a turn that dispatched is not judged", judge.requests.isEmpty())
        assertEquals(2, desk.requests.size)
        assertEquals(listOf(DeskTools.DISPATCH), ctx.calls)
    }

    /** A notice from a running task is not the user speaking: it never starts anything on its own. */
    @Test
    fun aNoticeIsNeverSentBackToStartWork() = runBlocking {
        val desk = fakeModel("desk") { answer("Noted — I will tell you as soon as it finishes.") }
        val judge = fakeModel("judge") { answer("STARTED_NOTHING") }
        val brain = LlmBrain(desk, "system", userTools(), judge = judge)
        val ctx = FakeReply()

        brain.notice("the task is still running", ctx)

        assertTrue(judge.requests.isEmpty())
        assertEquals(1, desk.requests.size)
        assertTrue(text(desk.requests.single().messages.last()).startsWith(LlmBrain.UPDATE_PREFIX))
        assertTrue(ctx.calls.isEmpty())
    }

    /** With no way to start work there is nothing to check: the reply is not judged at all. */
    @Test
    fun aDeskWithoutTheDispatchToolNeverJudges() = runBlocking {
        val desk = fakeModel("desk") { answer("I will look into that right away.") }
        val judge = fakeModel("judge") { answer("STARTED_NOTHING") }
        val brain = LlmBrain(desk, "system", emptyList(), judge = judge)
        val ctx = FakeReply()

        brain.reply("find me a coffee shop", ctx)

        assertTrue(judge.requests.isEmpty())
        assertEquals(1, desk.requests.size)
    }

    /** A judgement that fails keeps the reply as it is: a broken judge never blocks an answer. */
    @Test
    fun aFailedJudgementLeavesTheReplyAlone() = runBlocking {
        val desk = fakeModel("desk") { answer("I'll take care of it.") }
        val judge = fakeModel("judge") { serverError() }
        val brain = LlmBrain(desk, "system", userTools(), judge = judge, log = {})
        val ctx = FakeReply()

        brain.reply("clear the notifications", ctx)

        assertEquals(1, desk.requests.size)
        assertTrue(ctx.calls.isEmpty())
        assertEquals("I'll take care of it.", ctx.said.toString())
    }

    /**
     * Two rounds of one turn land in one bubble: the second round's opening
     * follows the first round's close, so a separator sits between them —
     * "…now." + "Still …" reads "…now. Still …", never "…now.Still …".
     */
    @Test
    fun roundsOfOneTurnAreSeparatedByASpace() = runBlocking {
        val desk = fakeModel("desk") {
            reply {
                text("Got it — opening Calculator for you now.")
                call(DeskTools.DISPATCH, "words" to "Open Calculator", "title" to "Calculator")
            }
            answer("Still opening Calculator for you.")
        }
        val ctx = FakeReply()

        LlmBrain(desk, "system", userTools()).reply("Open Calculator", ctx)

        assertTrue(ctx.said.toString().endsWith(" Still opening Calculator for you."))
        assertFalse(ctx.said.toString().contains(".Still"))
    }

    /** A single-round reply is spoken exactly as written, with nothing prepended. */
    @Test
    fun aSingleRoundReplyGetsNoSeparator() = runBlocking {
        val desk = fakeModel("desk") { answer("Hi! How can I help you today?") }
        val judge = fakeModel("judge") { answer("FINE") }
        val ctx = FakeReply()

        LlmBrain(desk, "system", userTools(), judge = judge).reply("Hi", ctx)

        assertEquals("Hi! How can I help you today?", ctx.said.toString())
    }

    /**
     * IMP-157: within one streaming round, 1–3 char cumulative updates must
     * glue into words ("Hel"+"lo, world" — never "Hel lo…"). Only the first
     * spoken delta of a later round may be separated by a space.
     */
    @Test
    fun streamedChunksWithinARoundGlueWithoutSpaces() = runBlocking {
        val streaming = object : StreamingChatModel {
            override val capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
            private var round = 0
            override suspend fun completeStreaming(
                system: String, messages: List<com.example.shiina.core.model.Message>,
                tools: List<ToolSpec>, onText: (String) -> Unit,
            ): ModelReply {
                round++
                return if (round == 1) {
                    listOf("H", "He", "Hel", "Hell", "Hello").forEach(onText)
                    ModelReply(
                        listOf(Part.Text("Hello"), Part.ToolCall("c1", DeskTools.DISPATCH, "{}")),
                        StopReason.ToolUse, null,
                    )
                } else {
                    listOf(", wor", ", world").forEach(onText)
                    ModelReply(listOf(Part.Text(", world")), StopReason.EndTurn, null)
                }
            }
            override suspend fun complete(
                system: String, messages: List<com.example.shiina.core.model.Message>, tools: List<ToolSpec>,
            ): ModelReply = error("streaming should be used")
        }
        val ctx = FakeReply()

        LlmBrain(streaming, "system", userTools()).reply("Open Calculator", ctx)

        val said = ctx.said.toString()
        assertFalse("mid-word space inserted: $said", said.contains("Hel lo"))
        assertFalse("mid-word space inserted: $said", said.contains("H ell"))
        assertTrue(said.startsWith("Hello"))
        assertTrue(said.endsWith(", world"))
        // Round boundary followed a period-less word, so one separator space
        // is allowed between rounds — "Hello , world" would be wrong only if
        // the space landed inside "world"; merging round 2's leading comma
        // must not introduce "Hello ,".
        assertFalse("separator before comma: $said", said.contains("Hello ,"))
    }

    /**
     * IMP-157: exhausting maxToolRounds on tool calls runs one final
     * tools=emptyList() completion, so a closing reply is guaranteed.
     */
    @Test
    fun toolRoundsExhaustedRunsOneFinalToolsEmptyCompletion() = runBlocking {
        val seenToolCounts = mutableListOf<Int>()
        val desk = object : com.example.shiina.core.model.ChatModel {
            override val capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(
                system: String, messages: List<com.example.shiina.core.model.Message>, tools: List<ToolSpec>,
            ): ModelReply {
                seenToolCounts += tools.size
                return if (tools.isEmpty()) {
                    ModelReply(listOf(Part.Text("Closing summary.")), StopReason.EndTurn, null)
                } else {
                    ModelReply(
                        listOf(Part.ToolCall("c${seenToolCounts.size}", DeskTools.DISPATCH, "{}")),
                        StopReason.ToolUse, null,
                    )
                }
            }
        }
        val ctx = FakeReply()

        LlmBrain(desk, "system", userTools(), maxToolRounds = 4).reply("Do it", ctx)

        assertEquals(listOf(6, 6, 6, 6, 0), seenToolCounts)
        assertTrue(ctx.said.toString().contains("Closing summary."))
        assertEquals(4, ctx.calls.size)
    }
}
