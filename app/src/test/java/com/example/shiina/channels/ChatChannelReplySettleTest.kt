package com.example.shiina.channels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for [settledChannelReply]: which settled reply a channel turn
 * sends back once the chat goes idle. The regression being pinned: plain
 * front-desk chats (and guest turns) produce NO task card, so the old
 * card-only observer dropped them and Telegram never got the reply.
 */
class ChatChannelReplySettleTest {

    @Test
    fun deskChatReplyWithoutTaskCardIsDelivered() {
        val reply = settledChannelReply(
            baselineAssistantId = "a0",
            baselineCardId = null,
            assistants = listOf("a0" to "earlier answer", "a1" to "Hello back 👋"),
            cards = emptyList(),
            deliveredKeys = emptySet(),
        )
        assertEquals("msg:a1" to "Hello back 👋", reply)
    }

    @Test
    fun firstTurnWithNoBaselineDeliversFirstBubble() {
        val reply = settledChannelReply(
            baselineAssistantId = null,
            baselineCardId = null,
            assistants = listOf("a1" to "Hi there"),
            cards = emptyList(),
            deliveredKeys = emptySet(),
        )
        assertEquals("msg:a1" to "Hi there", reply)
    }

    @Test
    fun taskResultBubbleWinsOverEarlierDeskBubble() {
        // One desk turn: the desk bubble streams first, the task result
        // bubble lands after the card. The last new bubble is the answer.
        val reply = settledChannelReply(
            baselineAssistantId = "a0",
            baselineCardId = "c0",
            assistants = listOf("a0" to "old", "desk" to "Checking…", "result" to "Bluetooth is on."),
            cards = listOf("c0" to "Done", "c1" to "Done"),
            deliveredKeys = emptySet(),
        )
        assertEquals("msg:result" to "Bluetooth is on.", reply)
    }

    @Test
    fun nothingNewSettledYetReturnsNull() {
        // Only the pre-send bubble and card are present: no reply yet.
        val reply = settledChannelReply(
            baselineAssistantId = "a0",
            baselineCardId = "c0",
            assistants = listOf("a0" to "earlier answer"),
            cards = listOf("c0" to "Done"),
            deliveredKeys = emptySet(),
        )
        assertNull(reply)
    }

    @Test
    fun blankNewBubbleDoesNotCountAsSettledReply() {
        val reply = settledChannelReply(
            baselineAssistantId = "a0",
            baselineCardId = null,
            assistants = listOf("a0" to "earlier", "a1" to "  "),
            cards = emptyList(),
            deliveredKeys = emptySet(),
        )
        assertNull(reply)
    }

    @Test
    fun failedCardWithoutNewBubbleFallsBackToFixedLine() {
        val reply = settledChannelReply(
            baselineAssistantId = "a0",
            baselineCardId = "c0",
            assistants = listOf("a0" to "earlier"),
            cards = listOf("c0" to "Done", "c1" to "Failed"),
            deliveredKeys = emptySet(),
        )
        assertEquals("c1" to "That task didn't finish. Open Shiina to see what happened.", reply)
    }

    @Test
    fun cancelledCardWithoutNewBubbleFallsBackToFixedLine() {
        val reply = settledChannelReply(
            baselineAssistantId = null,
            baselineCardId = null,
            assistants = emptyList(),
            cards = listOf("c1" to "Cancelled"),
            deliveredKeys = emptySet(),
        )
        assertEquals("c1" to "Task cancelled.", reply)
    }

    @Test
    fun staleTerminalCardFromEarlierTurnIsNotRedelivered() {
        val reply = settledChannelReply(
            baselineAssistantId = "a0",
            baselineCardId = "c1",
            assistants = listOf("a0" to "earlier"),
            cards = listOf("c1" to "Failed"),
            deliveredKeys = emptySet(),
        )
        assertNull(reply)
    }

    @Test
    fun runningCardIsNotSettled() {
        val reply = settledChannelReply(
            baselineAssistantId = null,
            baselineCardId = null,
            assistants = emptyList(),
            cards = listOf("c1" to "Running"),
            deliveredKeys = emptySet(),
        )
        assertNull(reply)
    }

    @Test
    fun alreadyDeliveredBubbleIsSkipped() {
        val reply = settledChannelReply(
            baselineAssistantId = "a0",
            baselineCardId = null,
            assistants = listOf("a0" to "old", "a1" to "already sent"),
            cards = emptyList(),
            deliveredKeys = setOf("msg:a1"),
        )
        assertNull(reply)
    }
}

/**
 * The inbound replay loop: a channel message must start exactly one turn.
 * The gateway now acknowledges after a successful newTask (dropping the
 * journal entry), and [ChannelMessageDedupe] drops any redelivery that
 * still arrives (crash between send and ack).
 */
class ChannelMessageDedupeTest {

    @Test
    fun firstDeliveryClaimsReplayIsDropped() {
        val dedupe = ChannelMessageDedupe()
        assertTrue(dedupe.claim("tg-1-100"))
        assertFalse(dedupe.claim("tg-1-100"))
        assertTrue(dedupe.claim("tg-1-101"))
        assertFalse(dedupe.claim("tg-1-100"))
    }

    @Test
    fun oldestIdsFallOutOfTheBoundedWindow() {
        val dedupe = ChannelMessageDedupe(capacity = 2)
        assertTrue(dedupe.claim("a"))
        assertTrue(dedupe.claim("b"))
        assertTrue(dedupe.claim("c"))
        // "a" was trimmed; "c" is still remembered.
        assertTrue(dedupe.claim("a"))
        assertFalse(dedupe.claim("c"))
    }
}
