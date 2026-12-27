package com.example.shiina.task

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-134 — JVM tests for the withdrawn-tombstone / runToken half of
 * [PendingChatRuns]: a spec the watchdog withdrew (its 3s claim grace
 * expired, direct runner owns the goal) must never be claimable again,
 * even by a late service begin after a >3s cold start. The TaskService
 * delivery-deferral half (pendingDeliveries + stopSelfResult) needs a
 * Service instance and is not JVM-testable here.
 */
class PendingChatRuns134Test {

    private val fakeModel = object : ChatModel {
        override val capabilities: Capabilities =
            Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
        override suspend fun complete(
            system: String,
            messages: List<Message>,
            tools: List<ToolSpec>,
        ): ModelReply = ModelReply(parts = listOf(Part.Text("ok")), stopReason = StopReason.EndTurn, usage = null)
    }

    private fun spec(conversationId: String, goal: String) = ChatRunSpec(
        conversationId = conversationId,
        goal = goal,
        meteredModel = fakeModel,
        priorTurns = emptyList(),
        sandbox = null,
    )

    @Test
    fun registerMintsTokenAndClaimReturnsLiveSpec() {
        val live = spec("conv-claim", "book a flight")
        PendingChatRuns.register(live)
        assertTrue(live.runToken != 0L)
        assertFalse(PendingChatRuns.isWithdrawn(live))
        assertFalse(PendingChatRuns.isWithdrawnToken(live))
        assertSame(live, PendingChatRuns.claim("conv-claim", "book a flight"))
    }

    @Test
    fun withdrawnSpecIsNeverClaimableAgain() {
        val doomed = spec("conv-withdrawn", "send the email")
        PendingChatRuns.register(doomed)
        assertTrue(doomed.runToken != 0L)
        PendingChatRuns.withdraw(doomed)
        assertTrue(PendingChatRuns.isWithdrawn(doomed))
        assertTrue(PendingChatRuns.isWithdrawnToken(doomed))
        // A late begin (cold start past the 3s grace) claims nothing.
        assertNull(PendingChatRuns.claim("conv-withdrawn", "send the email"))
        assertNull(PendingChatRuns.claim("conv-withdrawn"))
    }

    @Test
    fun tombstoneDoesNotBlockAFollowingLiveSpec() {
        val first = spec("conv-fifo", "first goal")
        val second = spec("conv-fifo", "second goal")
        PendingChatRuns.register(first)
        PendingChatRuns.register(second)
        assertTrue(second.runToken > first.runToken)
        PendingChatRuns.withdraw(first)
        assertSame(second, PendingChatRuns.claim("conv-fifo", "second goal"))
        assertFalse(PendingChatRuns.isWithdrawnToken(second))
    }

    @Test
    fun claimDropsWithdrawnHeadInsteadOfServingIt() {
        val doomed = spec("conv-head", "doomed goal")
        val live = spec("conv-head", "live goal")
        PendingChatRuns.register(doomed)
        PendingChatRuns.register(live)
        PendingChatRuns.withdraw(doomed)
        // The withdrawn head is dropped; the live spec behind it serves.
        assertSame(live, PendingChatRuns.claim("conv-head", "live goal"))
        assertEquals(0, PendingChatRuns.claim("conv-head")?.let { 1 } ?: 0)
    }
}
