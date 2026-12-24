package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.model.ModelReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentCheckpoint188Test {
    private fun cp(step: Int) = agentCheckpoint(
        runId = "run-1",
        conversationId = "chat-1",
        goal = "do the thing",
        step = step,
        history = listOf(
            Message(Role.User, listOf(Part.Text("do the thing")), Author.User),
            Message(Role.Assistant, listOf(Part.Text("step one done")), Author.Shiina),
        ),
        atMs = 42L,
        note = "step one done",
    )

    @Test fun roundTripAndResumeHistory() {
        val dir = Files.createTempDirectory("ckpt188").toFile()
        val saved = AgentCheckpointCodec.save(checkpointDir(dir, "run-1"), cp(3))
        assertNotNull(saved)
        val loaded = AgentCheckpointCodec.load(checkpointDir(dir, "run-1"))
        assertNotNull(loaded)
        assertEquals(3, loaded!!.step)
        assertEquals("Resume from step 3", loaded.resumeLabel())
        val resumed = resumedHistory(loaded)
        assertEquals(3, resumed.size)
        assertTrue((resumed.last().parts.single() as Part.Text).text.contains("step 3"))
        AgentCheckpointCodec.clear(checkpointDir(dir, "run-1"))
        assertNull(AgentCheckpointCodec.load(checkpointDir(dir, "run-1")))
    }

    @Test fun corruptCheckpointLoadsNull() {
        val dir = Files.createTempDirectory("ckpt188b").toFile()
        checkpointDir(dir, "run-1").mkdirs()
        File(checkpointDir(dir, "run-1"), AgentCheckpoint.FILE).writeText("not json")
        assertNull(AgentCheckpointCodec.load(checkpointDir(dir, "run-1")))
        assertNull(AgentCheckpointCodec.load(File(dir, "missing")))
    }

    private fun spec(id: String = "r1") = RunSpec(RunId(id), "do the thing", "chat-1")

    private fun observeNext(): ModelReply =
        ModelReply(listOf(Part.ToolCall("c-observe", "phone_observe", "{}")), StopReason.ToolUse, null)

    private fun runLoop(
        model: com.example.shiina.core.model.ChatModel,
        base: File?,
        resumed: AgentCheckpoint? = null,
        events: MutableList<RunEvent> = mutableListOf(),
    ): TaskState = kotlinx.coroutines.runBlocking {
        AgentLoop(
            model, toolDispatcher(FakeScreen()), "BASE",
            checkpointDir = base,
            resumeFrom = resumed,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } },
        ).run(spec(), RunInbox())
    }

    @Test fun checkpointWrittenPerStepAndSeedsResume() {
        val base = Files.createTempDirectory("ckpt188loop").toFile()
        val model = FakeModel(observeNext(), answerReply("all done"))
        val end = runLoop(model, base)
        assertTrue(end is TaskState.Succeeded)
        // The terminal end retired the checkpoint file.
        assertNull(AgentCheckpointCodec.load(checkpointDir(base, "r1")))

        // A fresh loop resuming from a stored checkpoint starts with that
        // history: the first request the model sees carries the stored
        // messages plus the resume note, not a re-prepared opening.
        val stored = agentCheckpoint(
            runId = "r1", conversationId = "chat-1", goal = "do the thing", step = 1,
            history = listOf(
                Message(Role.User, listOf(Part.Text("do the thing")), Author.User),
                Message(Role.Assistant, listOf(Part.ToolResult("c-observe", "screen seen", isError = false)), Author.Shiina),
            ),
            atMs = 1L,
        )
        val resumeModel = FakeModel(answerReply("resumed done"))
        val events = mutableListOf<RunEvent>()
        val resumeEnd = runLoop(resumeModel, base, resumed = stored, events = events)
        assertTrue(resumeEnd is TaskState.Succeeded)
        assertEquals(1, resumeModel.requests.size)
        val first = resumeModel.requests.single()
        assertTrue(first.any { m -> m.parts.filterIsInstance<Part.Text>().any { it.text.contains("step 1 done") } || m.parts.filterIsInstance<Part.ToolResult>().any { it.content == "screen seen" } })
        assertTrue((resumeEnd as TaskState.Succeeded).answer == "resumed done")
        assertTrue(events.any { it is RunEvent.State && it.name == "checkpoint_resumed" && it.detail == "1" })
    }

    @Test fun resumedRunRetiresOldCheckpointFile() {
        // IMP-188: the resumed run runs under a fresh run id, so the
        // terminal clear (keyed by the new id) cannot retire the
        // interrupted run's file — consuming the checkpoint must.
        val base = Files.createTempDirectory("ckpt188retire").toFile()
        val stored = agentCheckpoint(
            runId = "r1", conversationId = "chat-1", goal = "do the thing", step = 1,
            history = listOf(
                Message(Role.User, listOf(Part.Text("do the thing")), Author.User),
                Message(Role.Assistant, listOf(Part.Text("step 1 done")), Author.Shiina),
            ),
            atMs = 1L,
        )
        assertNotNull(AgentCheckpointCodec.save(checkpointDir(base, "r1"), stored))
        val model = FakeModel(answerReply("resumed done"))
        val events = mutableListOf<RunEvent>()
        // A fresh loop under a NEW run id resumes from r1's checkpoint.
        val end = kotlinx.coroutines.runBlocking {
            AgentLoop(
                model, toolDispatcher(FakeScreen()), "BASE",
                checkpointDir = base,
                resumeFrom = stored,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } },
            ).run(spec("r2"), RunInbox())
        }
        assertTrue(end is TaskState.Succeeded)
        assertTrue(events.any { it is RunEvent.State && it.name == "checkpoint_resumed" && it.detail == "1" })
        // Neither the consumed checkpoint nor the fresh run's own remains.
        assertNull(AgentCheckpointCodec.load(checkpointDir(base, "r1")))
        assertNull(AgentCheckpointCodec.load(checkpointDir(base, "r2")))
    }

    @Test fun checkpointPastBudgetIsIgnored() {
        val base = Files.createTempDirectory("ckpt188stale").toFile()
        val stored = agentCheckpoint(
            runId = "r1", conversationId = "chat-1", goal = "do the thing", step = 999_999,
            history = listOf(Message(Role.User, listOf(Part.Text("do the thing")), Author.User)),
            atMs = 1L,
        )
        val model = FakeModel(answerReply("fresh done"))
        val events = mutableListOf<RunEvent>()
        val end = runLoop(model, base, resumed = stored, events = events)
        assertTrue(end is TaskState.Succeeded)
        assertTrue(events.any { it is RunEvent.State && it.name == "checkpoint_ignored" })
        assertFalse(events.any { it is RunEvent.State && it.name == "checkpoint_resumed" })
    }

    // IMP-188 (verify): the legacy run(task) entry has no RunSpec, so it
    // never wrote checkpoints before; it now synthesizes a run id and
    // persists (and the terminal end retires the file again).
    @Test fun legacyEntryWritesAndRetiresCheckpoint() {
        val base = Files.createTempDirectory("ckpt188legacy").toFile()
        val end = kotlinx.coroutines.runBlocking {
            AgentLoop(
                FakeModel(observeNext(), answerReply("all done")), toolDispatcher(FakeScreen()), "BASE",
                checkpointDir = base,
            ).run("do the thing")
        }
        assertTrue(end is TaskState.Succeeded)
        val left = base.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }
        assertTrue("legacy entry left a checkpoint behind: $left", left.isEmpty())
    }

    // IMP-188 (verify): a tool round that completes the plan ends via
    // finalTurn, bypassing run()'s post-step checkpoint; the loop now
    // checkpoints that round first, so a kill during the closing turn
    // still resumes after it. A delegating spy records the checkpoint
    // visible on disk at each model call (FakeModel itself only serves
    // scripted replies verbatim).
    @Test fun completedToolRoundCheckpointsBeforeFinalTurn() {
        val base = Files.createTempDirectory("ckpt188final").toFile()
        val seen = mutableListOf<AgentCheckpoint?>()
        val inner = FakeModel(
            ModelReply(
                listOf(
                    Part.Text("<task_progress>{\"criteria\":[\"done\"],\"metric\":{\"name\":\"m\",\"done\":1,\"total\":1}}</task_progress> observing"),
                    Part.ToolCall("c-observe", "phone_observe", "{}"),
                ),
                StopReason.ToolUse, null,
            ),
            answerReply("all done"),
        )
        val spy = object : com.example.shiina.core.model.ChatModel by inner {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                seen += AgentCheckpointCodec.load(checkpointDir(base, "r-final"))
                return inner.complete(system, messages, tools)
            }
        }
        val end = kotlinx.coroutines.runBlocking {
            AgentLoop(spy, toolDispatcher(FakeScreen()), "BASE", checkpointDir = base)
                .run(spec("r-final"), RunInbox())
        }
        assertTrue(end is TaskState.Succeeded)
        // Call 1 (the observing step) saw no checkpoint; the closing
        // turn (call 2) saw step 1's — written before finalTurn ran.
        assertEquals(2, seen.size)
        assertNull(seen[0])
        assertNotNull("completed round before finalTurn left no checkpoint", seen[1])
        assertEquals(1, seen[1]!!.step)
        // And the terminal end retired it again.
        assertNull(AgentCheckpointCodec.load(checkpointDir(base, "r-final")))
    }

    // IMP-188 (verify): the desk dispatch goal may carry the user's words
    // inside a quoted earlier result and/or a note suffix; the resume
    // match must still claim it (and never across conversations).
    @Test fun resumeSendMatchingCoversQuoteAndNoteShapes() {
        val stored = cp(4)
        assertTrue(stored.matchesResumeSend("chat-1", "do the thing"))
        assertTrue(stored.matchesResumeSend("chat-1", "do the thing\n\nsome note"))
        assertTrue(stored.matchesResumeSend("chat-1", "> [Quoting your earlier reply]\n> a result\n\ndo the thing"))
        assertTrue(stored.matchesResumeSend("chat-1", "> [Quoting my earlier message]\n> do the thing\n\nmore"))
        assertFalse(stored.matchesResumeSend("chat-1", "a different task"))
        assertFalse(stored.matchesResumeSend("other-chat", "do the thing"))
        assertFalse(stored.matchesResumeSend(null, "do the thing"))
    }

    // IMP-188 (verify): a checkpoint stamped past this loop's budget is
    // ignored AND its file cleared, so the card stops offering it.
    @Test fun ignoredCheckpointFileIsCleared() {
        val base = Files.createTempDirectory("ckpt188ignored").toFile()
        val stored = agentCheckpoint(
            runId = "r1", conversationId = "chat-1", goal = "do the thing", step = 999_999,
            history = listOf(Message(Role.User, listOf(Part.Text("do the thing")), Author.User)),
            atMs = 1L,
        )
        assertNotNull(AgentCheckpointCodec.save(checkpointDir(base, "r1"), stored))
        val end = runLoop(FakeModel(answerReply("fresh done")), base, resumed = stored)
        assertTrue(end is TaskState.Succeeded)
        assertNull(AgentCheckpointCodec.load(checkpointDir(base, "r1")))
    }
}
