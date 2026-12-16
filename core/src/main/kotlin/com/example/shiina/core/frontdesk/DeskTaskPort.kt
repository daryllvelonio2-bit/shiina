package com.example.shiina.core.frontdesk

import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.flow.StateFlow

/** What the front desk can do to background tasks; a task id is the task's child-conversation id. */
interface DeskTaskPort {
    /** Dispatch a new task: [words] is the user's verbatim request, [note] is the front desk's added note (both handed to the background separately), under [parentConversation]. */
    fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome

    /**
     * Dispatch a new task carrying files (a sentence the user sent with attachments from the input box): first open the child conversation (under [parentConversation]);
     * [prepare] places the files into the child conversation's workspace and gives the verbatim request for the background (user's words followed by file lines); if it returns null (files not placed)
     * or errors, delete the child conversation and do not dispatch. No note: this sentence bypasses the front-desk model. Ports without file support return Failed.
     */
    suspend fun dispatchWithFiles(parentConversation: String, prepare: suspend (child: String) -> String?): DispatchOutcome =
        DispatchOutcome.Failed("files_unsupported")

    /** Record the name given at dispatch ([DeskTaskEntry.title]) so reopening picks it back up by name; ports that do not record names do nothing. */
    fun named(taskId: String, title: String) {}

    /** This task's state; null for unknown ids. */
    fun state(taskId: String): StateFlow<TaskState>?

    /**
     * Whether run [runKey] belongs to the task this port is following; if so, returns its task id. Later runs opened in a task's child conversation
     * do not count; null when the port does not distinguish runs.
     */
    fun followedTaskOf(runKey: String): String? = null

    /** Queue position while still in the start queue (from 1); null once started or for unknown ids. */
    fun queuePosition(taskId: String): Int?

    /** Add a user sentence to a running task; returns false when not accepted. */
    fun steer(taskId: String, words: String): Boolean

    /** Answer the question the task is asking; returns false when the task is not waiting for an answer. */
    fun answer(taskId: String, words: String): Boolean

    /** Cancel a task; returns false when already finished or unknown. */
    fun cancel(taskId: String): Boolean

    /**
     * The handover note written into the task's own conversation after it finishes with [end]: for stopped tasks, how far it got before stopping; for failed ones, confirmed progress before the failure.
     * The note is written after finishing, so this waits until it is written (or cannot be) before returning; null when absent. The front desk uses it to bring the note back to its chat; the child conversation itself is not shown to the user.
     */
    suspend fun closingNote(taskId: String, end: TaskState.Terminal): String? = null
}

/** Dispatch outcome: started, queued behind others ([position] from 1), or not dispatched. */
sealed interface DispatchOutcome {
    data class Started(val taskId: String) : DispatchOutcome
    data class Queued(val taskId: String, val position: Int) : DispatchOutcome
    data class Failed(val reason: String) : DispatchOutcome
}
