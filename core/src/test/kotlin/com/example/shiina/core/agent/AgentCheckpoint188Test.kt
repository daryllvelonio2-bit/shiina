package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import org.junit.Assert.assertEquals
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
}
