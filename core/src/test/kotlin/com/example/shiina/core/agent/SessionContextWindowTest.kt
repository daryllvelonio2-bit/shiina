package com.example.shiina.core.agent

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.tool.FakeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Per-session manual context window (up to 500k): clamping/effective-window
 * rules, and that an [AgentLoop] built with an override keeps it after
 * clamping and sizes its effective window from it. Pure JVM, no I/O.
 */
class SessionContextWindowTest {

    @Test
    fun overrideClampsInto500kAndDropsNonPositive() {
        assertNull(SessionContextWindow.clampOverride(null))
        assertNull(SessionContextWindow.clampOverride(0))
        assertNull(SessionContextWindow.clampOverride(-1))
        assertEquals(1, SessionContextWindow.clampOverride(1))
        assertEquals(128_000, SessionContextWindow.clampOverride(128_000))
        assertEquals(SessionContextWindow.MAX_TOKENS, SessionContextWindow.clampOverride(500_000))
        assertEquals(SessionContextWindow.MAX_TOKENS, SessionContextWindow.clampOverride(500_001))
        assertEquals(SessionContextWindow.MAX_TOKENS, SessionContextWindow.clampOverride(Int.MAX_VALUE))
    }

    @Test
    fun effectivePrefersOverrideElseModelWindowNeverNegative() {
        assertEquals(128_000, SessionContextWindow.effective(128_000, null))
        assertEquals(0, SessionContextWindow.effective(0, null))
        assertEquals(0, SessionContextWindow.effective(-5, null))
        assertEquals(500_000, SessionContextWindow.effective(128_000, 500_000))
        assertEquals(500_000, SessionContextWindow.effective(128_000, 999_999))
        assertEquals(64_000, SessionContextWindow.effective(128_000, 64_000))
        assertEquals(128_000, SessionContextWindow.effective(128_000, 0))
    }

    /** A model declaring [tokens]; only its window matters here. */
    private fun modelWith(tokens: Int): ChatModel = object : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, contextTokens = tokens, reasoning = false)
        override suspend fun complete(
            system: String,
            messages: List<com.example.shiina.core.model.Message>,
            tools: List<com.example.shiina.core.model.ToolSpec>,
        ) = error("no call expected")
    }

    @Test
    fun loopKeepsClampedOverrideAndEffectiveWindow() {
        val tools = toolDispatcher(FakeScreen())
        val auto = AgentLoop(modelWith(128_000), tools, "BASE")
        assertNull(auto.contextWindowOverride)
        assertEquals(128_000, auto.effectiveContextTokens)

        val big = AgentLoop(modelWith(128_000), tools, "BASE", contextWindowOverride = 500_000)
        assertEquals(500_000, big.contextWindowOverride)
        assertEquals(500_000, big.effectiveContextTokens)

        val over = AgentLoop(modelWith(128_000), tools, "BASE", contextWindowOverride = 9_999_999)
        assertEquals(SessionContextWindow.MAX_TOKENS, over.contextWindowOverride)
        assertEquals(SessionContextWindow.MAX_TOKENS, over.effectiveContextTokens)

        val unknown = AgentLoop(modelWith(0), tools, "BASE", contextWindowOverride = 200_000)
        assertEquals(200_000, unknown.effectiveContextTokens)
    }
}
