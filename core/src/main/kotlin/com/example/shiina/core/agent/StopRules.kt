package com.example.shiina.core.agent

import com.example.shiina.core.safety.guard.GuardCode
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.tool.Outcome
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stop rules: when a task ends and with which outcome (giving up, guard stop, model error, no answer, steps exhausted). Success is not here:
 * a reply without tool calls is the answer, delivered by the loop after review. Pure function; user-facing outcome notes are never sent to the model.
 */
internal object StopRules {
    /** After one action executes: end per a give-up; otherwise stop when the guard ([stop], screen guard or a no-screen tool's guard) stops it. Null when neither, and continue. */
    fun afterAction(outcome: Outcome?, stop: GuardVerdict?): TaskState? = when (outcome) {
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stop?.let(::guard)
    }

    /** The last turn after steps ran out called a tool (only end_not_done was offered): end per the give-up, otherwise count as steps exhausted. */
    fun afterFinalTurn(outcome: Outcome?, maxSteps: Int): TaskState = when (outcome) {
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stepLimit(maxSteps)
    }

    fun stepLimit(maxSteps: Int) = FailureTexts.failed(FailureCode.StepLimit(maxSteps), FailKind.StepLimit)

    /** When the closing request itself fails or still produces no result, settle the outcome by the reason that triggered closing, never falsely reporting steps exhausted. */
    fun closeoutFailed(reason: Closeout, maxSteps: Int): TaskState.Failed = when (reason) {
        Closeout.StepLimit -> stepLimit(maxSteps)
        Closeout.Completed -> FailureTexts.failed(FailureCode.CloseoutNoResult, FailKind.Model)
        Closeout.NoNewData -> FailureTexts.failed(FailureCode.NoNewData(NewDataTracker.LIMIT), FailKind.Guard)
    }

    /** Reminded once, and the model still replied empty (or was truncated by the output limit again). */
    fun noAnswer() = FailureTexts.failed(FailureCode.NoAnswer, FailKind.Model)

    /** Sent back once, and the model's tool call came back as text again (see [LeakedToolCall]): never deliver the raw marker as an answer. */
    fun toolCallAsText() = FailureTexts.failed(FailureCode.ToolCallAsText, FailKind.Model)

    /** Model call failed (retries exhausted, or retries cannot help). */
    fun modelFailed(e: Throwable): TaskState.Failed = when (e) {
        is ModelError.TaskBudgetExceeded, is ModelError.MonthlyBudgetExceeded,
        is ModelError.TaskCostBudgetExceeded, is ModelError.ProactiveBudgetExceeded ->
            FailureTexts.failed(FailureCode.of(e), FailKind.TokenLimit)
        is ModelError -> FailureTexts.failed(FailureCode.of(e), FailKind.Model)
        else -> FailureTexts.failed(FailureCode.ModelException(e.message ?: e::class.simpleName.orEmpty()), FailKind.Model)
    }

    fun guard(v: GuardVerdict): TaskState.Failed {
        val why = when (v.code) {
            GuardCode.NoProgress -> if (v.evidence["treeBlind"] == JsonPrimitive(true)) GuardWhy.NoProgressUnresponsive else GuardWhy.NoProgress
            GuardCode.SameState, GuardCode.StateCycle, GuardCode.NoNewState -> GuardWhy.Circling
            GuardCode.ReadLoop -> GuardWhy.ReadLoop
            GuardCode.TooManyFailures -> GuardWhy.TooManyFailures
            GuardCode.SandboxLoop -> GuardWhy.SandboxLoop
        }
        return FailureTexts.failed(FailureCode.GuardStop(v.code, why), FailKind.Guard)
    }
}
