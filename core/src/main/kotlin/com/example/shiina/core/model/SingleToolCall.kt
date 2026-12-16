package com.example.shiina.core.model

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The caller runs only the first tool call per turn (the task main loop; the rest get `parallel_tool_call_skipped`): put in the coroutine context,
 * and adapters on supporting protocols ask to disable parallel tool calls, so the model does not waste calls that will never run.
 * Chat Completions and Responses send `parallel_tool_calls: false`, Anthropic sends `tool_choice.disable_parallel_tool_use`;
 * Gemini has no such switch. Sent only on requests with tools.
 * Callers that run every call in a turn (front desk, personal assistant, etc.) do not set it; parallelism stays allowed.
 */
internal class SingleToolCall : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SingleToolCall> {
        suspend fun active(): Boolean = currentCoroutineContext()[Key] != null
    }
}
