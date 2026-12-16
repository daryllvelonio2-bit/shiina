package com.example.shiina.task

import com.example.shiina.chat.ChatLoopRunner
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.SteerCoordinator
import kotlinx.coroutines.Job
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * P24 — one task run as [TaskService] knows it: the identity the core
 * TaskCenter keys on ([keyOf] in core/run/TaskRegistry.kt) plus the live
 * host runner once the run actually begins.
 *
 * Mirrors Shiina's TaskRun identity (conversationId/goal/key/slot) reduced to
 * what Shiina's public ChatLoopRunner API exposes: the runner's own internal
 * RunId is captured from its `onRunId` callback into [runnerRunId]; [key]
 * stays the registry/notification key because ChatLoopRunner mints its id
 * internally and offers no way to inject one.
 *
 * A queued run has [runner] == null: its runner is created only when the
 * TaskCenter promotes it and [TaskRunControl.begin] runs.
 */
class TaskRun(
    val conversationId: String,
    val goal: String,
    /** Registry key: notification PendingIntents and TaskCenter.byKey() carry this. */
    val key: String = "shiina-task-${UUID.randomUUID()}",
    /** Notification-id/request-code stride slot (Shiina TaskRun.slot equivalent). */
    val slot: Int = 0,
) {
    @Volatile var runner: ChatLoopRunner? = null
        internal set

    /** The RunId ChatLoopRunner minted for this run (from its onRunId callback), once known. */
    @Volatile var runnerRunId: String? = null
        internal set

    /** Job returned by ChatLoopRunner.start; cancelling it alone does not stop the run. */
    @Volatile var job: Job? = null
        internal set

    /** Last TaskState the runner reported via onState; null before the first report. */
    @Volatile var lastState: TaskState? = null
        internal set

    /** Channel reply address for channel-originated runs (set from the start intent/item). */
    @Volatile var channelPeer: ChannelPeer? = null

    /** Wired by TaskService when the handler is registered; null for unwrapped runs (tests). */
    @Volatile var control: TaskRunControl? = null
        internal set

    /**
     * P31: this run's live [SteerCoordinator], published by
     * [TaskRunControl.begin] once the runner's handle exists (its inbox is
     * the coordinator's) and handed off unconsumed steers in
     * [TaskRunControl.finish]. Null before that, and when the service has
     * no follow-up glue wired.
     */
    @Volatile var steerCoordinator: SteerCoordinator? = null
        internal set

    internal val finishedOnce = AtomicBoolean(false)

    val isFinished: Boolean get() = finishedOnce.get()
}
