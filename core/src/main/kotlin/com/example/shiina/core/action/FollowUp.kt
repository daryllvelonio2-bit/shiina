package com.example.shiina.core.action

import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.tool.ToolExecution
import kotlinx.serialization.json.JsonObject

/** The few hooks a caller inserts into the execution entry point (model single steps only): the outcome of waiting for the user, and final processing before handing to the model. */
interface FollowUp {
    /** After execution, before the guard check: replace the wait-for-user outcome (confirmation, follow-up question, takeover) with the final result; returning null cancels the task here. */
    suspend fun resolve(exec: ToolExecution): ToolExecution? = exec

    /** After the guard check, before recording: return the final result and the content handed to the model (also recorded in the run record). */
    suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented = Presented(exec, exec.content)

    /** Blocked by a confirmation gate: after the explanation is handed to the model, before it is recorded in the run record. */
    fun refused(content: JsonObject) {}

    /**
     * A step not on screen that the tool declares must be asked about ([request] is the declaration shown to the user): ask the user on the spot and return the user's decision (ok is true on consent,
     * consent is recorded in the confirmation gate); null if no person can be asked (this step is then not done). When [taskWide], the card also offers "allow the same kind for the rest of this task" (see [Risk.taskWide]).
     */
    suspend fun approve(request: ConfirmationRequest, taskWide: Boolean = false): ToolExecution? = null

    companion object {
        val NONE = object : FollowUp {}
    }
}

data class Presented(val exec: ToolExecution, val content: JsonObject)
