package com.example.shiina.core.run

import com.example.shiina.core.agent.TaskStage
import com.example.shiina.core.agent.TaskState

/**
 * Short collapsed task prompt/notification copy (the pure-core version of Shiina's `taskChip`/`chipDetail`).
 * Copy is injected via [TaskChipTexts]: by default Shiina's English strings as-is; the host overrides from language resources.
 * [TaskChip.detail] The tool-name wording ([toolLabel]) and state descriptions ([describe]) in [TaskChip.detail] are also given by the host -
 * core does not know the tool catalog or notification styles. P31 (core).
 */
data class TaskChipTexts(
    val waitingApproval: String = "Waiting for your OK",
    val waitingAnswer: String = "Waiting for your answer",
    val takeOver: String = "Take over",
    val waitingUnlock: String = "Waiting for unlock",
    val needsYou: String = "Needs you",
    val paused: String = "Paused",
    val running: String = "Running",
    val preparing: String = "Preparing",
    val thinking: String = "Thinking",
    val stepNote: (step: Int, text: String) -> String = { step, text -> "Step $step: $text" },
)

object TaskChip {
    /** When collapsed, show first whatever needs the user; while running, show the current major phase. */
    fun chip(
        origin: RunOrigin, state: TaskState, stage: TaskStage? = null,
        texts: TaskChipTexts = TaskChipTexts(),
    ): String? {
        if (origin != RunOrigin.Ui) return null
        return when (state) {
            is TaskState.WaitingConfirmation -> texts.waitingApproval
            is TaskState.WaitingInput -> texts.waitingAnswer
            is TaskState.WaitingTakeover -> texts.takeOver
            is TaskState.Held -> when {
                state.reason.queued -> null
                // Still working while waiting for a phone seat: same as running
                state.reason.waitingSeat -> stage?.compact ?: texts.running
                state.reason.waitingUnlock -> texts.waitingUnlock
                state.reason.needsYou -> texts.needsYou
                else -> texts.paused
            }
            TaskState.Idle, is TaskState.Terminal -> null
            is TaskState.Running -> stage?.compact ?: if (state.step <= 1) texts.preparing else texts.running
        }
    }

    /** Without narration, the expanded card still makes the current action clear; while waiting for the model, do not reuse the previous step's tool name. */
    fun detail(
        state: TaskState.Running, stage: TaskStage? = null,
        texts: TaskChipTexts = TaskChipTexts(),
        toolLabel: (String) -> String? = { null },
        describe: (TaskState.Running) -> String = { "" },
    ): String {
        if (stage != null) return "${stage.ordinal} · ${stage.detail}"
        val tool = state.tool
        return when {
            state.progress != null || state.step == 0 -> describe(state)
            tool == null -> texts.thinking
            else -> texts.stepNote(state.step, state.narration?.takeIf { it.isNotBlank() }
                ?: state.reason?.takeIf { it.isNotBlank() } ?: toolLabel(tool) ?: texts.running)
        }
    }
}
