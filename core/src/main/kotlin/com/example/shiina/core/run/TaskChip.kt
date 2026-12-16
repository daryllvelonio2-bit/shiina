package com.example.shiina.core.run

import com.example.shiina.core.agent.TaskStage
import com.example.shiina.core.agent.TaskState

/**
 * 收起的任务提示/通知短文案(Mika `taskChip`/`chipDetail` 的纯核心版)。
 * 文案走 [TaskChipTexts] 注入:默认是 Mika 英文串的原样;宿主按语言资源覆盖。
 * [TaskChip.detail] 的工具名说法([toolLabel])和状态描述([describe])也由宿主给 ——
 * 核心不认识工具目录和通知样式。P31 (core).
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
    /** 收起时优先显示需要用户处理的事项，运行中显示当前大阶段。 */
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
                // 等手机座位仍在干活:和运行中一样
                state.reason.waitingSeat -> stage?.compact ?: texts.running
                state.reason.waitingUnlock -> texts.waitingUnlock
                state.reason.needsYou -> texts.needsYou
                else -> texts.paused
            }
            TaskState.Idle, is TaskState.Terminal -> null
            is TaskState.Running -> stage?.compact ?: if (state.step <= 1) texts.preparing else texts.running
        }
    }

    /** 没有旁白时展开卡片也能看懂当前动作；等模型时不沿用上一步的工具名。 */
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
