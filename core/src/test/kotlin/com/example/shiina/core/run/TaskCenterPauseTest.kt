package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-169: per-run and whole-queue pause on the core capacity queue. */
class TaskCenterPauseTest {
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

    @Test fun pausedHeadIsSkippedAndKeptInPlace() {
        val c = center(max = 1)
        val a = started(c.tryStart("c1", "a"))
        val b = queued(c.tryStart("c2", "b"))
        val d = queued(c.tryStart("c3", "d"))
        assertTrue(c.pauseQueued(b))
        assertTrue(c.isPausedQueued(b))
        assertFalse(c.pauseQueued(b)) // already held
        // Finishing a releases d (skipping the paused head b), not b.
        assertEquals(listOf(d), c.onEnded(a))
        assertEquals(listOf(b), c.queued())
        assertTrue(c.hasPausedQueued())
        // Resuming alone starts nothing while d occupies the slot; the queue keeps b.
        assertTrue(c.resumeQueued(b))
        assertFalse(c.hasPausedQueued())
        assertEquals(emptyList<FakeRun>(), c.releaseReadyQueued())
        assertEquals(listOf(b), c.queued())
        assertEquals(listOf(b), c.onEnded(d))
        assertEquals(emptyList<FakeRun>(), c.queued())
    }

    @Test fun pauseRefusesRunningAndReleased() {
        val c = center(max = 1)
        val a = started(c.tryStart("c1", "a"))
        val b = queued(c.tryStart("c2", "b"))
        assertFalse(c.pauseQueued(a)) // running
        assertFalse(c.resumeQueued(a))
        assertFalse(c.resumeQueued(b)) // not held
        assertTrue(c.pauseQueued(b))
        // Cancelling a paused queued run clears its hold too.
        assertTrue(c.cancelIfQueued(b))
        assertFalse(c.hasPausedQueued())
        assertFalse(c.pauseQueued(b))
    }

    @Test fun pausedRunStaysHeldAfterPromoteAndMove() {
        val c = center(max = 1)
        val a = started(c.tryStart("c1", "a"))
        val b = queued(c.tryStart("c2", "b"))
        val d = queued(c.tryStart("c3", "d"))
        assertTrue(c.pauseQueued(d))
        assertTrue(c.promoteQueued(d))
        assertEquals(listOf(d, b), c.queued())
        assertTrue(c.isPausedQueued(d))
        // The held head blocks nothing behind it: finishing a starts b.
        assertEquals(listOf(b), c.onEnded(a))
        assertEquals(listOf(d), c.queued())
        assertTrue(c.resumeQueued(d))
        assertEquals(listOf(d), c.onEnded(b))
    }

    @Test fun pauseAllAndResumeAllRoundTrip() {
        val c = center(max = 1)
        val a = started(c.tryStart("c1", "a"))
        val b = queued(c.tryStart("c2", "b"))
        val d = queued(c.tryStart("c3", "d"))
        assertEquals(2, c.pauseAllQueued())
        assertEquals(0, c.pauseAllQueued()) // nothing new to hold
        assertEquals(emptyList<FakeRun>(), c.onEnded(a))
        assertEquals(listOf(b, d), c.queued())
        assertEquals(2, c.resumeAllQueued())
        assertEquals(0, c.resumeAllQueued())
        assertEquals(listOf(b), c.releaseReadyQueued())
    }
}
