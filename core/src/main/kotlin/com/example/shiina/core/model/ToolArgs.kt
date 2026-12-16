package com.example.shiina.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Tool-call arguments replayed from history to the model all go through here. Model-supplied arguments may not be a valid JSON object (truncated, extra text, an array, ...),
 * and replaying them verbatim would get the next request rejected with a server 400, deadlocking the task; all four adapters replace them with an empty object `{}` instead.
 * The model was already told the arguments were bad, in this step's tool result.
 */
internal object ToolArgs {
    /** Arguments as a JSON object (Anthropic `input`, Gemini `args`). */
    fun obj(argsJson: String): JsonObject =
        runCatching { Json.parseToJsonElement(argsJson).jsonObject }.getOrDefault(JsonObject(emptyMap()))

    /** Arguments as a JSON string (OpenAI-compatible and Responses `arguments`): a valid object goes as-is, otherwise `{}`. */
    fun wire(argsJson: String): String =
        if (runCatching { Json.parseToJsonElement(argsJson).jsonObject }.isSuccess) argsJson else "{}"
}
