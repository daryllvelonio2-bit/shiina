package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.StopReason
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
}
