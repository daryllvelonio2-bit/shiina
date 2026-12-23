package com.example.shiina.core.screen.vision

import com.example.shiina.core.agent.FailoverPolicy
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role

/**
 * Have a vision model look at an image and answer a question. Built only when settings contain a model that can see images;
 * the caller is responsible for never passing protected-page or payment-page pictures in.
 *
 * A general multi-level waterfall chain is now supported:
 * when the primary vision model hits 429, 503, timeouts or quota exhaustion, it automatically and smoothly switches to a backup vision model, keeping tasks uninterrupted and never blind.
 */
class VisionService(
    private val model: ChatModel,
    val ops: ImageOps,
    private val fallbacks: List<ChatModel> = emptyList(),
    private val onModelSwitch: ((from: ChatModel, to: ChatModel, error: ModelError) -> Unit)? = null,
) {
    /** Build the complete vision waterfall linked list. */
    constructor(
        models: List<ChatModel>,
        ops: ImageOps,
        onModelSwitch: ((from: ChatModel, to: ChatModel, error: ModelError) -> Unit)? = null,
    ) : this(models.first(), ops, models.drop(1), onModelSwitch)

    /** The vision model chain: primary model + all backups. */
    val chain: List<ChatModel> = listOf(model) + fallbacks

    /** When the answering model is not distinguished, a location can only be promised trustworthy once the whole chain has been verified. */
    val groundingVerified: Boolean get() = chain.all { it.capabilities.groundingVerified }

    data class Answer(val text: String, val groundingVerified: Boolean)

    /**
     * One call without tools.
     * When the primary vision model throws [ModelError], if the chain contains backup models, switch automatically and continue.
     * IMP-159: switching is gated by [FailoverPolicy] — a budget error
     * (task/proactive budget) or any error the policy refuses to fail over
     * on (content refusal, context too long, a malformed request) is
     * rethrown at once instead of looping through every backup and
     * burning each one's budget on the same doomed call.
     */
    suspend fun ask(system: String, text: String, images: List<ByteArray>): String =
        askWithGrounding(system, text, images).text

    /** Trustworthiness is returned with this answer; concurrent or later re-checks cannot change the model attribution of the coordinates. */
    suspend fun askWithGrounding(system: String, text: String, images: List<ByteArray>): Answer {
        val parts = listOf(Part.Text(text)) + images.map { ModelImage.part(it, ops) }
        val messages = listOf(Message(Role.User, parts, Author.Shiina))
        var lastError: ModelError? = null

        for (i in chain.indices) {
            val candidate = chain[i]
            try {
                val reply = candidate.complete(system, messages, emptyList())
                val answer = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                if (answer.isBlank()) throw ModelError.BadResponse("The vision model gave no answer")
                return Answer(answer, candidate.capabilities.groundingVerified)
            } catch (e: ModelError) {
                lastError = e
                val next = chain.getOrNull(i + 1)
                if (next != null && FailoverPolicy.canFailover(e)) {
                    onModelSwitch?.invoke(candidate, next, e)
                    continue
                }
                throw e
            }
        }
        throw lastError ?: ModelError.BadResponse("The vision model gave no answer")
    }
}
