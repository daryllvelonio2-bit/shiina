package com.example.shiina.task

import com.example.shiina.core.run.ParallelLimit
import com.example.shiina.core.run.StartResult
import com.example.shiina.core.run.TaskCenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P24 — derived queries on [TaskCenterState]: idleness and per-conversation
 * lookup are computed from the snapshot's own rows (never re-read from the
 * center), so a host holding a snapshot cannot drift from what it renders.
 * Queue/promotion mechanics themselves are covered by TaskCenterStateTest
 * and core TaskCenterTest.
 */
class TaskCenterStateQueriesTest {

    private fun center(max: Int): TaskCenter<TaskRun> {
        var seq = 0
        return TaskCenter(
            limit = { ParallelLimit(max, null) },
            conversationOf = { it.conversationId },
            keyOf = { it.key },
            create = { conv, goal -> TaskRun(conv, goal, key = "run-${seq++}") },
        )
    }

    @Test
    fun emptySnapshotIsIdleAndHasNoConversationRun() {
        val state = TaskCenterState.snapshot(center(max = 1))
        assertTrue(state.isIdle)
        assertNull(state.runForConversation("c1"))
        assertTrue(state.queuedForConversation("c1").isEmpty())
    }

    @Test
    fun runningSnapshotIsNotIdleAndFindsItsConversation() {
        val c = center(max = 2)
        val first = (c.tryStart("c1", "goal a") as StartResult.Started<TaskRun>).run

        val state = TaskCenterState.snapshot(c)
        assertEquals(false, state.isIdle)
        assertEquals(first.key, state.runForConversation("c1")?.runKey)
        assertEquals(false, state.runForConversation("c1")?.queued)
        assertNull(state.runForConversation("missing"))
        assertTrue(state.queuedForConversation("c1").isEmpty())
    }

    @Test
    fun queuedSameConversationRunIsReportedAsQueuedForThatConversation() {
        val c = center(max = 2)
        val first = (c.tryStart("c1", "goal a") as StartResult.Started<TaskRun>).run
        val second = c.tryStart("c1", "goal b", queueInConversation = true)
        assertTrue(second is StartResult.Queued<TaskRun>)

        val state = TaskCenterState.snapshot(c)
        // Running row precedes the queued row for the same conversation.
        assertEquals(first.key, state.runForConversation("c1")?.runKey)
        val queued = state.queuedForConversation("c1")
        assertEquals(1, queued.size)
        assertEquals(true, queued.single().queued)
        assertEquals("goal b", queued.single().goal)
    }
}
