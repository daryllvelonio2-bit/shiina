package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-169: capacity-queue reorder/promote on the core TaskCenter. */
class TaskCenterReorderTest {
    private data class FakeRun(val key: String, val conv: String)

    private fun center(max: Int): TaskCenter<FakeRun> {
        var seq = 0
        return TaskCenter(
            limit = { ParallelLimit(max, null) },
            conversationOf = { it.conv },
            keyOf = { it.key },
            store = MemoryRunStore(),
            followUps = FollowUpQueue(),
            create = { conv, _ -> FakeRun("run-${seq++}", conv) },
        )
    }

    private fun started(result: StartResult<FakeRun>): FakeRun = (result as StartResult.Started).run
    private fun queued(result: StartResult<FakeRun>): FakeRun = (result as StartResult.Queued).run

    @Test fun moveAndPromoteQueuedRuns() {
        val c = center(max = 1)
        started(c.tryStart("c1", "a"))
        val b = queued(c.tryStart("c2", "b"))
        val d = queued(c.tryStart("c3", "d"))
        assertEquals(listOf(b, d), c.queued())

        assertTrue(c.moveQueued(d, -1))
        assertEquals(listOf(d, b), c.queued())
        assertTrue(c.moveQueued(d, 1))
        assertEquals(listOf(b, d), c.queued())

        assertTrue(c.promoteQueued(d))
        assertEquals(listOf(d, b), c.queued())
        assertFalse(c.promoteQueued(d)) // already head
    }

    @Test fun moveRefusesRunningAndOutOfBounds() {
        val c = center(max = 1)
        val a = started(c.tryStart("c1", "a"))
        val b = queued(c.tryStart("c2", "b"))
        assertFalse(c.moveQueued(a, -1)) // running, not queued
        assertFalse(c.moveQueued(b, -1)) // already head
        assertFalse(c.moveQueued(b, 0))
        assertFalse(c.promoteQueued(a)) // running
    }
}
