package com.example.shiina.task

import com.example.shiina.core.run.ParallelLimit
import com.example.shiina.core.run.StartResult
import com.example.shiina.core.run.TaskCenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P24 — JVM tests for [TaskCenterState.snapshot] over a real core
 * [TaskCenter]<[TaskRun]> (memory store, no Android runtime calls: runs
 * are never begun, so no runner exists and phases read Preparing/Queued
 * from queued-ness alone, exactly as the snapshot code derives them).
 * Core queue/promotion rules themselves are covered in :core TaskCenterTest.
 */
class TaskCenterStateTest {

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
    fun emptyCenterSnapshotsZero() {
        val state = TaskCenterState.snapshot(center(max = 1))
        assertEquals(0, state.runningCount)
        assertEquals(0, state.queuedCount)
        assertTrue(state.runs.isEmpty())
    }

    @Test
    fun runningAndQueuedRunsSnapshotWithPhases() {
        val c = center(max = 1)
        val first = (c.tryStart("c1", "goal a") as StartResult.Started<TaskRun>).run
        val second = (c.tryStart("c2", "goal b") as StartResult.Queued<TaskRun>).run

        val state = TaskCenterState.snapshot(c)
        assertEquals(1, state.runningCount)
        assertEquals(1, state.queuedCount)
        assertEquals(listOf(first.key, second.key), state.runs.map { it.runKey })
        assertEquals(listOf("c1", "c2"), state.runs.map { it.conversationId })
        assertEquals(listOf("Preparing", "Queued"), state.runs.map { it.phase })
        assertEquals(listOf(false, true), state.runs.map { it.queued })
        assertEquals(listOf(null, null), state.runs.map { it.runnerRunId })
    }

    @Test
    fun promotedRunLeavesQueueInSnapshot() {
        val c = center(max = 1)
        val first = (c.tryStart("c1", "goal a") as StartResult.Started<TaskRun>).run
        c.tryStart("c2", "goal b")

        c.onEnded(first)
        val state = TaskCenterState.snapshot(c)
        assertEquals(1, state.runningCount)
        assertEquals(0, state.queuedCount)
        assertEquals(listOf("c2"), state.runs.map { it.conversationId })
        assertEquals(listOf("Preparing"), state.runs.map { it.phase })
    }
}
