package com.example.shiina.task

import com.example.shiina.core.run.TaskCenter

/** One run's row in a [TaskCenterState] snapshot; every field is read from the TaskCenter/runner. */
data class TaskRunSnapshot(
    val runKey: String,
    val conversationId: String,
    val goal: String,
    /** Phase string from TaskRunControl.phaseString (handle.phase / runner state / queued-ness). */
    val phase: String,
    val queued: Boolean,
    /** ChatLoopRunner's own minted RunId, once its onRunId callback has fired; null before. */
    val runnerRunId: String?,
    /** IMP-169: true when the queue manager has this queued run held back; it will not start until resumed. */
    val paused: Boolean = false,
)

/**
 * P24 — snapshot data over the core TaskCenter<TaskRun> (Shiina's
 * TaskCenterState reduced to counts + per-run phase strings, as specified
 * for Shiina: no shown-run/media/takeover flows are invented here).
 *
 * Derived fresh by [snapshot] from `center.running()`/`center.queued()` and
 * each run's runner state; nothing is cached or guessed.
 */
data class TaskCenterState(
    val runningCount: Int,
    val queuedCount: Int,
    val runs: List<TaskRunSnapshot>,
) {
    /** True when no run is running or queued — the derived idleness hosts check before starting/draining. */
    val isIdle: Boolean get() = runs.isEmpty()

    /** The live (running or queued) run for [conversationId], if any; running entries precede queued ones. */
    fun runForConversation(conversationId: String): TaskRunSnapshot? =
        runs.firstOrNull { it.conversationId == conversationId }

    /** All queued runs for [conversationId], in snapshot order (running first, then queued). */
    fun queuedForConversation(conversationId: String): List<TaskRunSnapshot> =
        runs.filter { it.conversationId == conversationId && it.queued }

    companion object {
        fun snapshot(center: TaskCenter<TaskRun>): TaskCenterState {
            val running = center.running()
            val queued = center.queued()
            val queuedKeys = queued.map { it.key }.toSet()
            return TaskCenterState(
                runningCount = running.size,
                queuedCount = queued.size,
                runs = (running + queued).map { run ->
                    val isQueued = run.key in queuedKeys
                    TaskRunSnapshot(
                        runKey = run.key,
                        conversationId = run.conversationId,
                        goal = run.goal,
                        phase = run.handlerPhase(isQueued),
                        queued = isQueued,
                        runnerRunId = run.runnerRunId,
                        paused = isQueued && center.isPausedQueued(run),
                    )
                },
            )
        }
    }
}

/**
 * Phase label without a TaskRunControl reference (snapshot() may be called
 * on runs the service has not wrapped, e.g. in tests): queued-ness and the
 * runner's handle phase / current state, read directly.
 */
private fun TaskRun.handlerPhase(queued: Boolean): String {
    control?.let { return it.phaseString(queued) }
    if (isFinished) return "Ended"
    if (queued) return "Queued"
    val phase = runner?.handle?.phase?.value
    if (phase != null) return phase.javaClass.simpleName
    return runner?.currentState()?.javaClass?.simpleName ?: "Preparing"
}
