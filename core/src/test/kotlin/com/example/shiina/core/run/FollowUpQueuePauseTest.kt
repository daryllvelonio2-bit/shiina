package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-169: per-item and queue-wide pause on the durable follow-up queue. */
class FollowUpQueuePauseTest {
    private fun item(id: String, conv: String = "c1", paused: Boolean = false) =
        QueuedFollowUp(id, conv, "do $id", paused = paused)

    @Test fun claimSkipsPausedItemsUntilResumed() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2", paused = true)); q.add(item("3"))
        // The paused middle item is skipped; the head claims first.
        assertEquals(listOf("1"), q.claimNext(isFree = { true }, onlyConversation = "c1").map { it.id })
        assertTrue(q.resumeItem("2"))
        // Item 2 now heads the pending order ahead of 3, but 1 is claimed.
        assertEquals(listOf("2"), q.claimNext(isFree = { true }, onlyConversation = "c1").map { it.id })
    }

    @Test fun pauseItemRefusesClaimedMissingAndRepeat() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2"))
        assertFalse(q.pauseItem("missing"))
        assertTrue(q.pauseItem("1"))
        assertFalse(q.pauseItem("1")) // already held
        assertFalse(q.resumeItem("2")) // not held
        // The held head is skipped, so 2 is the one claimed.
        assertEquals(listOf("2"), q.claimNext(isFree = { true }, onlyConversation = "c1").map { it.id })
        assertFalse(q.pauseItem("2")) // claimed: already starting
    }

    @Test fun queueWideHoldBlocksEveryClaimUntilResumed() {
        val store = MemoryFollowUpQueueStore()
        val q = FollowUpQueue(store)
        q.add(item("1")); q.add(item("2", conv = "c2"))
        assertTrue(q.pauseAll())
        assertTrue(q.pausedAll.value)
        assertEquals(emptyList<QueuedFollowUp>(), q.claimNext(isFree = { true }))
        assertFalse(q.pauseAll()) // already held
        assertTrue(q.resumeAll())
        assertFalse(q.resumeAll())
        assertEquals(listOf("1", "2"), q.claimNext(isFree = { true }).map { it.id })
        // The hold survives a store round trip (process restart).
        val reopened = FollowUpQueue(store)
        assertFalse(reopened.pausedAll.value)
        assertTrue(reopened.pauseAll())
        assertTrue(FollowUpQueue(store).pausedAll.value)
    }

    @Test fun pausedFlagSurvivesFileStoreRoundTrip() {
        val dir = java.nio.file.Files.createTempDirectory("followup-pause")
        val file = dir.resolve("queue.json").toFile()
        val store = FileFollowUpQueueStore(file)
        val q = FollowUpQueue(store)
        q.add(item("1", paused = true)); q.add(item("2"))
        assertTrue(q.pauseAll())
        val reloaded = FollowUpQueue(FileFollowUpQueueStore(file))
        assertTrue(reloaded.pausedAll.value)
        assertEquals(listOf(true, false), reloaded.changes.value.map { it.paused })
        assertEquals(emptyList<QueuedFollowUp>(), reloaded.claimNext(isFree = { true }))
        assertTrue(reloaded.resumeAll())
        assertTrue(reloaded.resumeItem("1"))
        val again = FollowUpQueue(FileFollowUpQueueStore(file))
        assertFalse(again.pausedAll.value)
        assertEquals(listOf(false, false), again.changes.value.map { it.paused })
    }
}
