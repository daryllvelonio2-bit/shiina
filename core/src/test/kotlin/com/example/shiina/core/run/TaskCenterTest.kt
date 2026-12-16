package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P24 core: TaskCenter queueing, dedup and promotion on end (R is a plain fake). */
class TaskCenterTest {
    private data class FakeRun(val key: String, val conv: String)

    private fun center(max: Int, store: RunStore = MemoryRunStore(), followUps: FollowUpQueue = FollowUpQueue()): TaskCenter<FakeRun> {
        var seq = 0
        return TaskCenter(
            limit = { ParallelLimit(max, null) },
            conversationOf = { it.conv },
            keyOf = { it.key },
            store = store,
            followUps = followUps,
            create = { conv, _ -> FakeRun("run-${seq++}", conv) },
        )
    }

    private fun started(result: StartResult<FakeRun>): FakeRun = (result as StartResult.Started).run

    @Test fun capacityQueuesThenPromotesOnEnd() {
        val c = center(max = 1)
        val a = started(c.tryStart("c1", "goal a"))
        val queued = c.tryStart("c2", "goal b") as StartResult.Queued
        assertEquals(1, queued.position)
        assertTrue(c.isQueued(queued.run))
        assertEquals(RunPhase.Queued, c.store.get(RunId(queued.run.key))!!.phase)

        val promoted = c.onEnded(a)
        assertEquals(listOf(queued.run), promoted)
        assertFalse(c.isQueued(queued.run))
        assertEquals(RunPhase.Preparing, c.store.get(RunId(queued.run.key))!!.phase)
        assertEquals(queued.run, c.byConversation("c2"))
    }

    @Test fun sameConversationRejectedUnlessQueueAllowed() {
        val c = center(max = 4)
        started(c.tryStart("c1", "goal"))
        assertEquals(StartResult.AlreadyRunningInConversation, c.tryStart("c1", "again"))
        val queued = c.tryStart("c1", "again", queueInConversation = true) as StartResult.Queued
        assertEquals(1, queued.position)
    }

    @Test fun duplicateChannelMessageAndFollowUpAreDeduped() {
        val store = MemoryRunStore()
        store.save(StoredRun(RunId("old"), "c9", "g", RunPhase.Ended,
            channelPeer = ChannelPeer("telegram", "owner", "t1"), channelMessageId = "m1", followUpId = "f1"))
        val followUps = FollowUpQueue()
        followUps.add(QueuedFollowUp("f1", "c1", "hi"))
        val c = center(max = 4, store = store, followUps = followUps)
        assertEquals(StartResult.DuplicateChannelMessage,
            c.tryStart("c1", "g", channelPeer = ChannelPeer("telegram", "owner", "t1"), channelMessageId = "m1"))
        assertEquals(StartResult.DuplicateFollowUp,
            c.tryStart("c1", "g", followUp = QueuedFollowUp("f1", "c1", "hi")))
        assertFalse(followUps.containsId("f1")) // the stale queue entry is dropped with the duplicate
    }

    @Test fun cancelQueuedAndLifecycleMarks() {
        val c = center(max = 1)
        val a = started(c.tryStart("c1", "a"))
        val b = (c.tryStart("c2", "b") as StartResult.Queued).run
        assertTrue(c.cancelIfQueued(b))
        assertFalse(c.cancelIfQueued(b))
        assertFalse(c.cancelIfQueued(a)) // already running: the run itself must cancel
        assertEquals(RunPhase.Ended, c.store.get(RunId(b.key))!!.phase)

        c.markRunning(a)
        assertEquals(RunPhase.Running, c.store.get(RunId(a.key))!!.phase)
        c.markResult(a, "done", deliveryId = "d1", successful = true)
        val after = c.store.get(RunId(a.key))!!
        assertEquals(RunPhase.Aftercare, after.phase)
        assertEquals("done", after.reply)
        c.markDelivered(a)
        assertEquals(RunPhase.Ended, c.store.get(RunId(a.key))!!.phase)
    }

    @Test fun deferOrStartAndTakeReady() {
        val c = center(max = 4)
        // conversation free: caller may start now, nothing is queued
        assertTrue(c.deferOrStart("c1", "later", "f1"))
        assertTrue(c.followUps.changes.value.isEmpty())
        started(c.tryStart("c1", "now"))
        // busy: the words are durably queued instead
        assertFalse(c.deferOrStart("c1", "later", "f1"))
        assertEquals(listOf("f1"), c.followUps.pendingFor("c1").map { it.id })
        // still busy: not claimable yet; after the run ends it is
        assertTrue(c.takeReady("c1").isEmpty())
        val a = c.byConversation("c1")!!
        c.onEnded(a)
        assertEquals(listOf("f1"), c.takeReady("c1").map { it.id })
        assertTrue(c.cancelFollowUp("never-existed").not())
    }
}
