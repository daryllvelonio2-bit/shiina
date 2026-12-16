package com.example.shiina.core.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One unified way to recognize "content refused": providers phrase it differently, in streamed and non-streamed replies, whole replies and error frames alike, and everything here becomes [ModelError.ContentRefused].
 * A refused reply is discarded even when it carries a stretch of text or a call: that is a cut-off half-thing, neither fit to hand out as an answer nor to execute; an empty reply likewise must not be treated as "said nothing" and re-asked.
 *
 * - Gemini: `promptFeedback.blockReason`, or a candidate's `finishReason` is one of [GEMINI_FINISHES] (same set for chat, image, and speech).
 * - Chat Completions: `finish_reason = content_filter`, or a `refusal` in the message / delta; an HTTP error or error-frame code is one of [ERROR_CODES].
 * - Anthropic: `stop_reason = refusal`.
 * - Responses: a `refusal` block in the output, or `incomplete_details.reason = content_filter`.
 */
object Refusal {
    val GEMINI_FINISHES = setOf("SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY")
    const val CHAT_FINISH = "content_filter"
    const val ANTHROPIC_STOP = "refusal"
    /** Error codes with which OpenAI-compatible endpoints (including Azure) report refused content, via HTTP 400 or an error frame. */
    val ERROR_CODES = setOf("content_filter", "content_policy_violation")

    /** The prompt was blocked in a Gemini reply (whole reply or one frame): `promptFeedback.blockReason`. */
    fun geminiBlocked(root: JsonObject): Boolean =
        ((root["promptFeedback"] as? JsonObject)?.get("blockReason") as? JsonPrimitive)?.contentOrNull != null

    /** Throws [ModelError.ContentRefused] when [refused] is true. */
    fun check(refused: Boolean) {
        if (refused) throw ModelError.ContentRefused()
    }
}
