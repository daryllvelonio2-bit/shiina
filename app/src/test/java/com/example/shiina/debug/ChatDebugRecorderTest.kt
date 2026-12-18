package com.example.shiina.debug

import com.example.shiina.core.model.Part
import com.example.shiina.core.run.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** CHAT-DEBUG: pure line builders + append of [ChatDebugRecorder] (no Context). */
class ChatDebugRecorderTest {

    @Test
    fun sanitizeFileStemBlocksTraversalAndBlank() {
        val stem = ChatDebugRecorder.sanitizeFileStem("../etc/passwd")
        assertFalse(stem.contains("/"))
        assertFalse(stem.contains(".."))
        assertEquals("shiina-chat", ChatDebugRecorder.sanitizeFileStem(null))
        assertEquals("shiina-chat", ChatDebugRecorder.sanitizeFileStem(" "))
        assertEquals("conv-1", ChatDebugRecorder.sanitizeFileStem("conv-1"))
    }

    @Test
    fun userLineRedactsKeysAndClips() {
        val line = ChatDebugRecorder.userLine("c1", "hi sk-1234567890123456", atMs = 7)
        assertTrue(line.contains("\"kind\":\"user\""))
        assertTrue(line.contains("\"agent\":\"user\""))
        assertFalse(line.contains("sk-1234567890123456"))
        val long = ChatDebugRecorder.userLine("c1", "x".repeat(25_000), atMs = 7)
        assertTrue(long.length < 25_000)
        assertTrue(long.contains("truncated"))
    }

    @Test
    fun deskRoundLineCarriesTextThinkingToolsNotOpaqueOrImageBytes() {
        val line = ChatDebugRecorder.deskRoundLine(
            conversationId = "c1",
            atMs = 9,
            round = 2,
            phase = "reply",
            parts = listOf(
                Part.Thinking("the plan", opaque = "SIGSECRET"),
                Part.Text("On it"),
                Part.ToolCall("call-1", "dispatch_task", """{"goal":"hi"}"""),
                Part.Image(pngBase64 = "AAAAIMAGEBYTES"),
                Part.ToolResult("call-1", """{"status":"started"}""", isError = false),
            ),
        )
        assertTrue(line.contains("\"agent\":\"desk\""))
        assertTrue(line.contains("\"round\":2"))
        assertTrue(line.contains("the plan"))
        assertTrue(line.contains("On it"))
        assertTrue(line.contains("dispatch_task"))
        assertTrue(line.contains("started"))
        assertTrue(line.contains("\"imageCount\":1"))
        assertFalse(line.contains("SIGSECRET"))
        assertFalse(line.contains("AAAAIMAGEBYTES"))
    }

    @Test
    fun prettyLineRendersUserDeskAndWorker() {
        val user = ChatDebugRecorder.prettyLine(ChatDebugRecorder.userLine("c1", "hello there", atMs = 1_700_000_000_000))
        assertTrue(user.startsWith("YOU"))
        assertTrue(user.contains("hello there"))

        val deskLine = ChatDebugRecorder.deskRoundLine(
            "c1", 1_700_000_000_000, 1, "reply",
            listOf(
                Part.Thinking("desk plan"),
                Part.Text("On it"),
                Part.ToolCall("call-9", "dispatch_task", """{"goal":"hi"}"""),
            ),
        )
        val desk = ChatDebugRecorder.prettyLine(deskLine)
        assertTrue(desk.startsWith("DESK"))
        assertTrue(desk.contains("thinking: desk plan"))
        assertTrue(desk.contains("text: On it"))
        assertTrue(desk.contains("tool: dispatch_task"))

        val workerLine = ChatDebugRecorder.runEventLine(
            "c1",
            RunEvent.encode(
                RunEvent.ModelReply(
                    1_700_000_000_000, 3, "working", "phone_tap", "{}",
                    10, 5, 0, thinking = "worker plan",
                ),
            ),
            1_700_000_000_000,
        )
        val worker = ChatDebugRecorder.prettyLine(workerLine)
        assertTrue(worker.startsWith("WORKER"))
        assertTrue(worker.contains("model_reply"))
        assertTrue(worker.contains("step=3"))
        assertTrue(worker.contains("thinking: worker plan"))
        assertTrue(worker.contains("text: working"))
        assertTrue(worker.contains("phone_tap"))

        // Unparseable lines never throw; the viewer shows the raw prefix.
        assertEquals("not json {{{", ChatDebugRecorder.prettyLine("not json {{{"))
    }

    @Test
    fun listAndReadTranscriptFilesForViewer() {
        val dir = Files.createTempDirectory("chat-debug-list").toFile()
        val older = File(dir, "older.jsonl").apply { writeText("one\ntwo\nthree\n"); setLastModified(1_000L) }
        val newer = File(dir, "newer.jsonl").apply { writeText("alpha\n\nbeta\n"); setLastModified(2_000L) }
        File(dir, "ignore.txt").writeText("nope")

        val files = ChatDebugRecorder.listTranscriptFiles(dir)
        assertEquals(listOf(newer, older), files)
        assertEquals(listOf("two", "three"), ChatDebugRecorder.readTranscriptLines(older, maxLines = 2))
        assertEquals(listOf("alpha", "beta"), ChatDebugRecorder.readTranscriptLines(newer))
        assertEquals(emptyList<String>(), ChatDebugRecorder.readTranscriptLines(File(dir, "missing.jsonl")))
    }

    @Test
    fun appendLinePushesToLiveLines() {
        val dir = Files.createTempDirectory("chat-debug-live").toFile()
        val file = File(dir, "live.jsonl")
        val marker = "live-push-marker-42"
        ChatDebugRecorder.appendLine(file, ChatDebugRecorder.userLine("liveconv", marker, atMs = 5))
        assertTrue(ChatDebugRecorder.liveLines.value.any { it.contains(marker) })
    }

    @Test
    fun appendLineWritesInOrder() {
        val dir = Files.createTempDirectory("chat-debug-test").toFile()
        val file = File(dir, "c1.jsonl")
        ChatDebugRecorder.appendLine(file, ChatDebugRecorder.userLine("c1", "one", atMs = 1))
        ChatDebugRecorder.appendLine(file, ChatDebugRecorder.userLine("c1", "two", atMs = 2, kind = "steer"))
        val lines = file.readLines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("one"))
        assertTrue(lines[1].contains("\"kind\":\"steer\""))
        assertTrue(lines[1].contains("two"))
    }
}
