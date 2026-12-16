package com.example.shiina.core.remote

import com.example.shiina.core.agent.TaskState

/**
 * Read-only entry point used by the Web console. Kept separate from [RemoteTasks]: the task entry only recognises tasks handed over by the computer,
 * while this sees conversations on the phone and tasks currently running, read on the App side from the existing conversation store and task center, without keeping another copy.
 */
interface RemoteCompanion {
    /** Most recent conversation first; conversations with no content are not listed. */
    fun conversations(limit: Int): List<RemoteConversation>

    /** Turns of one conversation; returns null if the conversation does not exist. A [from] less than 0 means take the last chunk. */
    fun conversation(id: String, from: Int, limit: Int): RemoteConversationPage?

    /** Tasks running now, queued, or waiting for the user, including those started on the phone. */
    fun running(): List<RemoteRunning>

    companion object {
        const val DEFAULT_LIST = 20
        const val MAX_LIST = 50
        const val DEFAULT_PAGE = 8
        const val MAX_PAGE = 10
        /** Used as the `from` for turn pagination to mean "take the last chunk". */
        const val TAIL = -1
        // At most 10 turns per page, with a per-turn total cap of about 35 KB (estimated at 3 bytes per UTF-16 unit for CJK),
        // so a whole page stays within the relay single-frame limit of 1 MiB; truncated fields are marked by truncated.
        const val MAX_USER_TEXT = 2_000
        const val MAX_OUTCOME = 4_000
        const val MAX_NOTE = 500
        const val MAX_STEER = 500
        const val MAX_STEERS = 10
        const val MAX_TITLE = 200
        const val MAX_GOAL = 1_000
        const val MAX_PROGRESS = 500
        const val MAX_RUNNING = 20
    }
}

data class RemoteConversation(
    val id: String,
    val title: String,
    val updatedAtMs: Long,
    val pinnedAtMs: Long? = null,
    val turnCount: Int = 0,
)

data class RemoteConversationPage(
    val id: String,
    val title: String,
    val total: Int,
    val from: Int,
    val turns: List<RemoteTurn>,
)

/** One conversation turn; over-long fields are truncated and marked [truncated]. */
data class RemoteTurn(
    val index: Int,
    val userText: String,
    val outcome: String,
    val status: String,
    val note: String? = null,
    val runId: String? = null,
    val steers: List<String> = emptyList(),
    val truncated: Boolean = false,
)

/** A task currently running, with status wording taken from [RemoteStatus]. */
data class RemoteRunning(
    val conversationId: String,
    val goal: String,
    val status: String,
    val runId: String? = null,
    val step: Int? = null,
    val progress: String? = null,
    val question: String? = null,
    val options: List<String> = emptyList(),
    val needsYou: Boolean = false,
    val truncated: Boolean = false,
)

/** When truncating text, preserve surrogate pairs (emoji are never cut in half); if truncated, append an ellipsis at the end. */
object RemoteText {
    data class Clipped(val text: String, val truncated: Boolean)

    fun clip(text: String, max: Int): Clipped {
        if (text.length <= max) return Clipped(text, false)
        var end = max.coerceAtLeast(0)
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) end -= 1
        return Clipped(text.substring(0, end) + "…", true)
    }
}

/**
 * Translates phone task status into console wording. A pure function in core: the App only provides the conversation ID, goal and current status,
 * and how the status is read and how much is truncated is defined in only this one place, so the Web end and any future clients do not each say something different.
 */
object RemoteRunningView {
    fun of(conversationId: String, goal: String, state: TaskState, runId: String? = null): RemoteRunning {
        val status = RemoteStatus.of(state)
        var step: Int? = null
        var progress: String? = null
        var question: String? = null
        var options: List<String> = emptyList()
        var needsYou = false
        when (state) {
            is TaskState.Running -> {
                step = state.step
                progress = state.narration ?: state.reason ?: state.note
            }
            is TaskState.Held -> {
                progress = state.reason.why.ifBlank { state.reason.code }
                needsYou = state.reason.needsYou
            }
            is TaskState.WaitingInput -> {
                question = state.prompt
                options = state.options.orEmpty()
                needsYou = true
            }
            is TaskState.WaitingConfirmation -> {
                progress = state.request.app
                needsYou = true
            }
            is TaskState.WaitingTakeover -> {
                progress = state.message.ifBlank { state.reason }
                needsYou = true
            }
            TaskState.Idle -> Unit
            is TaskState.Terminal -> Unit
        }
        val shownGoal = RemoteText.clip(goal, RemoteCompanion.MAX_GOAL)
        val shownProgress = progress?.let { RemoteText.clip(it, RemoteCompanion.MAX_PROGRESS) }
        val shownQuestion = question?.let { RemoteText.clip(it, RemoteCompanion.MAX_PROGRESS) }
        return RemoteRunning(
            conversationId = conversationId,
            goal = shownGoal.text,
            status = status,
            runId = runId,
            step = step,
            progress = shownProgress?.text,
            question = shownQuestion?.text,
            options = options.take(RemoteCompanion.MAX_STEERS),
            needsYou = needsYou,
            truncated = shownGoal.truncated || shownProgress?.truncated == true || shownQuestion?.truncated == true,
        )
    }
}
