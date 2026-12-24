package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-169: queue-manager reorder/promote over the durable follow-up queue. */
class FollowUpQueueReorderTest {
    private fun item(id: String, conv: String = "c1") = QueuedFollowUp(id, conv, "do $id")

    @Test fun moveSwapsOnePendingNeighbourWithinConversation() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2")); q.add(item("3"))
        assertTrue(q.move("2", -1))
        assertEquals(listOf("2", "1", "3"), q.pendingFor("c1").map { it.id })
        assertTrue(q.move("2", 1))
        assertEquals(listOf("1", "2", "3"), q.pendingFor("c1").map { it.id })
        assertTrue(q.move("1", 1))
        assertEquals(listOf("2", "1", "3"), q.pendingFor("c1").map { it.id })
    }

    @Test fun moveRefusesEdgesMissingAndClaimed() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2"))
        assertFalse(q.move("1", -1)) // already first
        assertFalse(q.move("2", 1)) // already last
        assertFalse(q.move("missing", -1))
        assertFalse(q.move("1", 0))
        q.claimNext(isFree = { true }, onlyConversation = "c1")
        assertFalse(q.move("1", 1)) // claimed: already starting
    }

    @Test fun promotePutsItemAtHeadOfItsConversationOnly() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2")); q.add(item("3"))
        q.add(item("x", conv = "c2"))
        assertTrue(q.promote("3"))
        assertEquals(listOf("3", "1", "2"), q.pendingFor("c1").map { it.id })
        assertEquals(listOf("x"), q.pendingFor("c2").map { it.id })
        assertFalse(q.promote("3")) // already head
        assertFalse(q.promote("missing"))
    }

    @Test fun movedPausedItemKeepsItsHold() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2")); q.add(item("3"))
        assertTrue(q.pauseItem("3"))
        assertTrue(q.move("3", -1))
        val pending = q.pendingFor("c1")
        assertEquals(listOf("1", "3", "2"), pending.map { it.id })
        assertEquals(listOf(false, true, false), pending.map { it.paused })
        assertTrue(q.promote("3"))
        assertEquals(listOf("3", "1", "2"), q.pendingFor("c1").map { it.id })
        // A paused head is skipped, so the lane's first claim is item 1.
        assertEquals(listOf("1"), q.claimNext(isFree = { true }, onlyConversation = "c1").map { it.id })
    }

    @Test fun moveDoesNotCrossConversations() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2", conv = "c2")); q.add(item("3"))
        // "1" is first in c1; moving later swaps with "3", never with c2's item.
        assertTrue(q.move("1", 1))
        assertEquals(listOf("3", "1"), q.pendingFor("c1").map { it.id })
        assertEquals(listOf("2"), q.pendingFor("c2").map { it.id })
    }
}
