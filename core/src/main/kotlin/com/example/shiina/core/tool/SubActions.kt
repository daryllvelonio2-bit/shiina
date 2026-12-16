package com.example.shiina.core.tool

import com.example.shiina.core.model.Part

/**
 * One action inside a tool that does not touch the UI itself (page scripts) is handed back to the loop to
 * execute: guards, the lock-screen gate, the irreversibility check, and run recording all behave exactly as
 * when the model calls the tool on its own. When it is blocked and not executed, the result's error is
 * confirmation_required / guard_stopped / target_unresolved and executed is false.
 */
fun interface SubActions {
    suspend fun run(call: Part.ToolCall): ToolExecution
}
