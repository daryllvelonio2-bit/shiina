package com.example.shiina.core.run

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState

/**
 * The task failed because of the model, and the main model at that provider has not passed its test yet
 * ([untestedProvider] is that provider's name): append a new line after the reason pointing at that
 * provider's "Retest" ([hint] produces that sentence from the provider name). Other outcomes pass through.
 * P31 (core; called by the host at task wrap-up, the untested provider name comes from the host's provider store).
 */
object RetestHint {
    fun apply(end: TaskState, untestedProvider: String?, hint: (String) -> String): TaskState =
        if (end is TaskState.Failed && end.kind == FailKind.Model && untestedProvider != null) {
            end.copy(reason = end.reason + "\n" + hint(untestedProvider))
        } else end
}
