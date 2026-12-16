package com.example.shiina.core.frontdesk

import com.example.shiina.core.agent.TaskState

/**
 * Which task events the front desk should proactively speak: always speak start, queued, needs user answer or action, and finish (a task that starts immediately at dispatch does not report start; [FrontDesk] filters that out); a user-cancelled task is spoken only when there is a handover note (bringing the note back to chat);
 * Progress is not spoken within [progressQuietMs] of the last report for the same task, to avoid nagging; when the user asks about progress, the front desk answers from the task board instead of relying on this gate.
 * Returning true from [shouldReport] counts as reported this time; the timer restarts from this moment.
 */
class ReportPolicy(private val clock: () -> Long, private val progressQuietMs: Long = 90_000) {
    private val lastReportAt = HashMap<String, Long>()

    @Synchronized
    fun shouldReport(event: DeskEvent): Boolean {
        val report = when (event) {
            // Stopped by the user: bring it back to chat only with a handover note (what was done before stopping); otherwise stay silent
            is DeskEvent.Cancelled -> event.note != null
            is DeskEvent.Progress -> quietPassed(event.taskId)
            else -> true
        }
        when (event) {
            is DeskEvent.Succeeded, is DeskEvent.Failed, is DeskEvent.Cancelled -> forget(event.taskId)
            else -> if (report) lastReportAt[event.taskId] = clock()
        }
        return report
    }

    private fun quietPassed(taskId: String): Boolean {
        val last = lastReportAt[taskId] ?: return true
        return clock() - last >= progressQuietMs
    }

    /** A finished task will have no more progress; clear its record. */
    private fun forget(taskId: String) {
        lastReportAt -= taskId
    }

    companion object {
        /**
         * When no entry is connected (nobody is viewing this conversation) and the report can only go through the fallback: post notifications for done, failed, and precondition-unmet outcomes, but not for user-stopped tasks;
         * Start, queued, and progress are not posted, to avoid disturbing the user (the fallback decides which lines to write in the conversation). Tasks needing a user answer, confirmation, or takeover are also only written back to the conversation: the task itself posts the notification with the reply box and the
         * confirm/takeover buttons; posting it again from the front desk would duplicate the same thing; precondition tasks do not send a separate reminder, so the front desk posts it.
         */
        fun notifies(event: DeskEvent): Boolean = when (event) {
            is DeskEvent.Started, is DeskEvent.Queued, is DeskEvent.Progress -> false
            is DeskEvent.NeedsAnswer -> false
            is DeskEvent.NeedsAction -> event.kind == ActionKind.Prerequisite
            is DeskEvent.Succeeded, is DeskEvent.Failed -> true
            // Stopped by the user: the handover note is only written back to the conversation, no separate notification
            is DeskEvent.Cancelled -> false
        }

        /** Whether the front desk speaks the outcome when a followed task finishes with [end]: user-cancelled tasks are not spoken, all others are (consistent with [shouldReport]). */
        fun saysEnding(end: TaskState.Terminal): Boolean = end != TaskState.Cancelled
    }
}
