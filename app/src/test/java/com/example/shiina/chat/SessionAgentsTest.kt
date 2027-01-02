package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SessionAgents document parsing (conversationId -> workerId bindings). */
class SessionAgentsTest {

    @Test fun parsesBindings() {
        val raw = """{"bindings":{"chat-1":"w-coder","chat-2":"w-research"}}"""
        assertEquals(mapOf("chat-1" to "w-coder", "chat-2" to "w-research"), SessionAgents.parseForTest(raw))
    }

    @Test fun blankOrCorruptLoadsEmpty() {
        assertTrue(SessionAgents.parseForTest(null).isEmpty())
        assertTrue(SessionAgents.parseForTest("").isEmpty())
        assertTrue(SessionAgents.parseForTest("not json").isEmpty())
        assertTrue(SessionAgents.parseForTest("""{"other":{}}""").isEmpty())
    }

    @Test fun blankKeysOrValuesAreDropped() {
        val raw = """{"bindings":{"":"w1","chat-1":"","chat-2":"w2"}}"""
        assertEquals(mapOf("chat-2" to "w2"), SessionAgents.parseForTest(raw))
    }
}
