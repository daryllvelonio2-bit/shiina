package com.example.shiina.core.run.record

import com.example.shiina.core.model.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CHAT-DEBUG: [RunEvent.ModelReply.thinking] back-compat, round-trip, redaction/clipping. */
class RunEventThinkingTest {

    @Test
    fun oldLineWithoutThinkingDecodesNull() {
        val line = """{"type":"model_reply","atMs":1,"step":2,"text":"hi","tool":null,"argsJson":null,"inputTokens":null,"outputTokens":null,"cachedTokens":null}"""
        val event = RunEvent.decode(line) as RunEvent.ModelReply
        assertEquals("hi", event.text)
        assertNull(event.thinking)
    }

    @Test
    fun thinkingRoundTrips() {
        val event = RunEvent.ModelReply(1, 2, "hi", null, null, null, null, null, thinking = "secret plan")
        val back = RunEvent.decode(RunEvent.encode(event)) as RunEvent.ModelReply
        assertEquals("secret plan", back.thinking)
    }

    @Test
    fun thinkingTextRedactsClipsAndSkipsBlankOrOpaqueOnly() {
        assertNull(RunEvent.thinkingText(listOf(Part.Text("x"))))
        assertNull(RunEvent.thinkingText(listOf(Part.Thinking("", opaque = "sig"))))
        assertEquals(
            "a *** b",
            RunEvent.thinkingText(listOf(Part.Thinking("a sk-1234567890123456 b"))),
        )
        val clipped = RunEvent.thinkingText(listOf(Part.Thinking("x".repeat(21_000))))!!
        assertTrue(clipped.length < 21_000)
        assertTrue(clipped.endsWith("chars)"))
    }
}
