package com.example.shiina.core.frontdesk

import com.example.shiina.core.agent.TaskState

/** A change in a background task worth the front desk knowing about; [taskId] is the task's id. */
sealed interface DeskEvent {
    val taskId: String

    /** Started running (including reaching the front of the queue). */
    data class Started(override val taskId: String) : DeskEvent
    /** Queued behind other tasks; [position] starts at 1 and counts how many tasks are ahead. */
    data class Queued(override val taskId: String, val position: Int) : DeskEvent
    /** One line on what it is doing, with details stripped and truncated. */
    data class Progress(override val taskId: String, val line: String) : DeskEvent
    /** The task is asking the user a question; [options] non-empty means a choice among them. */
    data class NeedsAnswer(override val taskId: String, val prompt: String, val options: List<String>?) : DeskEvent
    /** Needs the user to act on the phone (confirm, take over, or satisfy a prerequisite). */
    data class NeedsAction(override val taskId: String, val kind: ActionKind) : DeskEvent
    /** The background task finished and gave an answer; [answer] is the full original text (clipped again to [DESK_RESULT_MAX_CHARS] chars when handed to the model and when read aloud). */
    data class Succeeded(override val taskId: String, val answer: String) : DeskEvent
    /** Did not succeed; [progress] is written after finishing, recording progress confirmed done before the failure, or null when there is none. */
    data class Failed(override val taskId: String, val reason: String, val progress: String? = null) : DeskEvent
    /** Was stopped; [note] is written after finishing, explaining how far it got before stopping, in the original words; null when nothing was done or nothing was written. */
    data class Cancelled(override val taskId: String, val note: String? = null) : DeskEvent
}

/** The kinds of things that need the user to act: agree to an irreversible operation, take over the phone, or satisfy a prerequisite. */
enum class ActionKind { Confirm, Takeover, Prerequisite }

object DeskEvents {
    /**
     * Classifies a task state change from [previous] to [next] as a front-desk event; null when
     * nothing changed or this change does not need the front desk to know. [previous] null means
     * this task is seen for the first time. Queuing is not judged from state: only the dispatcher
     * knows the position, and it supplies [DeskEvent.Queued].
     */
    fun classify(taskId: String, previous: TaskState?, next: TaskState): DeskEvent? {
        if (previous == next) return null
        return when (next) {
            TaskState.Idle -> null
            is TaskState.Running -> when {
                previous == null || previous == TaskState.Idle || (previous is TaskState.Held && previous.reason.queued) ->
                    DeskEvent.Started(taskId)
                previous is TaskState.Running -> progressLine(previous.narration, next.narration)?.let { DeskEvent.Progress(taskId, it) }
                else -> null
            }
            is TaskState.WaitingInput -> DeskEvent.NeedsAnswer(taskId, next.prompt, next.options)
            is TaskState.WaitingConfirmation -> DeskEvent.NeedsAction(taskId, ActionKind.Confirm)
            is TaskState.WaitingTakeover -> DeskEvent.NeedsAction(taskId, ActionKind.Takeover)
            is TaskState.Held -> if (next.reason.needsYou) DeskEvent.NeedsAction(taskId, ActionKind.Prerequisite) else null
            is TaskState.Succeeded -> DeskEvent.Succeeded(taskId, next.answer)
            is TaskState.Failed -> DeskEvent.Failed(taskId, next.reason)
            TaskState.Cancelled -> DeskEvent.Cancelled(taskId)
        }
    }

    /** Only counts as new progress when the cleaned progress text is non-empty and differs from the previous cleaned line (differences only in coordinates or quoted details do not count). */
    private fun progressLine(before: String?, after: String?): String? {
        val line = deskLine(after) ?: return null
        return line.takeIf { it != deskLine(before) }
    }
}
