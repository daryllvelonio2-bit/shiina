package com.example.shiina.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SseFramerTest {
    private fun frame(body: String): List<String> {
        val framer = SseFramer()
        val out = body.lineSequence().mapNotNull { framer.feed(it) }.toMutableList()
        framer.flush()?.let { out += it }
        return out
    }

    /** Events whose data is blank carry no content, so the framing layer does not hand them out; both the streaming read and the whole-SSE-reply paths go through here. */
    @Test fun blankDataEventsAreNotEmitted() {
        val body = "data: a\n\ndata:\n\ndata: \n\ndata:\ndata:\n\nevent: ping\ndata:  \n\ndata: b\n\ndata:"
        assertEquals(listOf("a", "b"), frame(body))
    }

    /** The stall watchdog only recognises `data:` lines with content: blank events are keep-alives, not data. */
    @Test fun onlyDataLinesWithContentCarryData() {
        val content = listOf("data: a", "data:  a", "data:{}", "data: [DONE]", "data:\t{}")
        val keepAlive = listOf("data:", "data: ", "data:  ", "data:\t", "", " ", ": OPENROUTER PROCESSING", "event: ping", "id: 7", "retry: 100")
        content.forEach { assertTrue("'$it' has content", SseFramer.carriesData(it)) }
        keepAlive.forEach { assertFalse("'$it' has no content", SseFramer.carriesData(it)) }
    }

    @Test fun multiLineDataIsJoinedAndKept() {
        assertEquals(listOf("x\ny", "[DONE]"), frame("data: x\ndata: y\n\n: keep-alive\n\ndata: [DONE]\n\n"))
    }
}
