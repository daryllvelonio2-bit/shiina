package com.example.shiina.core.model.decision

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A [DecisionModel] backed by a plain chat model (the provider-backed
 * decision pick, Models › Decision model): the bounded choice is asked as
 * one structured prompt and the reply must be a single JSON object
 * `{"choice":"<id>","probability":0..1}` (plus `"applicable":0..1` when an
 * applicability question was supplied). Anything else — no object, an
 * unknown id, an out-of-range probability — is [DecisionError.InvalidResponse],
 * so callers keep their documented fallbacks (decision routing keeps the
 * light/main path; Auto confirmations fall back to Ask).
 */
class ChatDecisionModel(private val model: ChatModel) : DecisionModel {

    override suspend fun choose(
        state: kotlinx.serialization.json.JsonElement,
        instructions: String,
        options: Map<String, String>,
        applicability: String?,
    ): DecisionChoice {
        if (instructions.isBlank() || options.isEmpty() || applicability?.isBlank() == true) {
            throw DecisionError.InvalidRequest()
        }
        val reply = try {
            model.complete(
                SYSTEM_PROMPT,
                listOf(
                    Message(
                        com.example.shiina.core.model.Role.User,
                        listOf(Part.Text(prompt(state, instructions, options, applicability))),
                        Author.Shiina,
                    ),
                ),
                emptyList(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: DecisionError) {
            throw e
        } catch (_: Exception) {
            throw DecisionError.Network()
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parseChatDecision(text, options, applicability != null)
    }

    companion object {
        const val SYSTEM_PROMPT =
            "You are a bounded decision model. Choose exactly one of the supplied option ids " +
                "and reply with only one JSON object: {\"choice\":\"<id>\",\"probability\":<0..1>}. " +
                "Probability is your calibrated confidence in that choice. When an applicability " +
                "question is supplied, also include \"applicable\":<0..1>. No other text."

        fun prompt(
            state: kotlinx.serialization.json.JsonElement,
            instructions: String,
            options: Map<String, String>,
            applicability: String?,
        ): String = buildString {
            append("State:\n").append(state.toString()).append("\n\n")
            append("Instructions: ").append(instructions).append("\n\nOptions:\n")
            options.forEach { (id, description) -> append("- ").append(id).append(": ").append(description).append('\n') }
            if (applicability != null) append("\nApplicability: ").append(applicability).append('\n')
            append("\nReply with only the JSON object described.")
        }
    }
}

/**
 * Parses a chat reply into a [DecisionChoice]: the first flat JSON object in
 * [text] must carry `choice` (one of [options]) and `probability` in 0..1;
 * `applicable` in 0..1 is required exactly when [needsApplicability].
 * Throws [DecisionError.InvalidResponse] on anything else. Pure.
 */
fun parseChatDecision(text: String, options: Map<String, String>, needsApplicability: Boolean): DecisionChoice {
    val obj = firstJsonObject(text) ?: throw DecisionError.InvalidResponse()
    val choicePrimitive = obj["choice"] as? kotlinx.serialization.json.JsonPrimitive
    val choice = choicePrimitive?.takeIf { it.isString }?.content?.takeIf { it in options }
        ?: throw DecisionError.InvalidResponse()
    val probability = (obj["probability"] as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull
        ?.takeIf { it.isFinite() && it in 0.0..1.0 } ?: throw DecisionError.InvalidResponse()
    val applicable = if (needsApplicability) {
        (obj["applicable"] as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull
            ?.takeIf { it.isFinite() && it in 0.0..1.0 } ?: throw DecisionError.InvalidResponse()
    } else {
        (obj["applicable"] as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull
            ?.takeIf { it.isFinite() && it in 0.0..1.0 }
    }
    return DecisionChoice(choice, probability, applicable)
}

/** The first balanced `{...}` span of [text] that parses as a JSON object, or null. Pure. */
fun firstJsonObject(text: String): JsonObject? {
    var depth = 0
    var start = -1
    var inString = false
    var escaped = false
    for (i in text.indices) {
        val c = text[i]
        if (inString) {
            if (escaped) escaped = false
            else if (c == '\\') escaped = true
            else if (c == '"') inString = false
            continue
        }
        when (c) {
            '"' -> inString = true
            '{' -> {
                if (depth == 0) start = i
                depth++
            }
            '}' -> {
                if (depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        val parsed = runCatching { Json.parseToJsonElement(text.substring(start, i + 1)).jsonObject }.getOrNull()
                        if (parsed != null) return parsed
                        start = -1
                    }
                }
            }
        }
    }
    return null
}
