package com.example.shiina.core.safety.guard

import com.example.shiina.core.model.Part
import kotlinx.serialization.json.JsonObject

/** Guard for tools that do not touch the screen (sandbox and the like), one per task; the screen guard ignores these tools. */
interface OffScreenGuard {
    /** The stop verdict; null when not stopped. */
    val stop: GuardVerdict?

    /** The result that replaces execution once this kind of tool's quota is used up; null while quota remains. */
    fun exhausted(tool: String): JsonObject?

    /** Adjusts the call against the remaining quota before execution; returned unchanged when no adjustment is needed. */
    fun capTimeout(call: Part.ToolCall, args: JsonObject): Part.ToolCall

    /** The verdict after execution. */
    fun result(tool: String, args: JsonObject, content: JsonObject): List<GuardVerdict>
}
