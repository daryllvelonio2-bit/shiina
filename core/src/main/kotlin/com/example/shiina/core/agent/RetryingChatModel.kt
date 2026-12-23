package com.example.shiina.core.agent

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import kotlinx.coroutines.CancellationException

/**
 * An ordered chain of models (main first, fallbacks after; a single one works), for the foreground (chat and calls): they bypass [ModelCaller],
 * and unlike [GroupPool] have no model groups or health records. Failures are handled like the task main loop: transient failures (rate limit, 5xx, network, stream break, bad in-stream frames)
 * first retry on the same model by [retry] (wait times and rate-limit cooldown all via [ModelRetry], shared with [ModelCaller]),
 * and after giving up, switch errors that permit failover to the next ([FailoverPolicy.canFailover], also when a group has nobody available). Every call starts from the main model;
 * when the main model is still in rate-limit cooldown with a wait past the switch threshold and later models need less waiting, ask the later ones first ([ModelRetry.skipCooling]);
 * when none of the later ones answer, come back and wait for the skipped model's cooldown to ask it.
 * [RetryPolicy.taskWaitBudgetMs] bounds total retry-wait time within one call.
 *
 * On switching models, strip other models' thinking content and tool-call private fields ([stripForeignPrivate]); if text already streamed out, clear it with onText("") before retrying or switching.
 */
class RetryingChatModel(
    private val models: List<ChatModel>,
    private val retry: RetryPolicy = RetryPolicy(),
) : StreamingChatModel {
    init {
        require(models.isNotEmpty()) { "RetryingChatModel requires at least one model" }
    }

    override val capabilities: Capabilities
        get() = models.first().capabilities

    override val name: String
        get() = models.first().name

    override val providerName: String
        get() = models.first().providerName

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        attempt(system, messages, tools, onText = null)

    override suspend fun completeStreaming(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
        onText: (String) -> Unit,
    ): ModelReply = attempt(system, messages, tools, onText)

    private suspend fun attempt(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: ((String) -> Unit)?): ModelReply {
        var waited = 0L
        // Retry on model at index by [ModelRetry]; on giving up, throw its last error
        suspend fun ask(index: Int): ModelReply {
            val model = models[index]
            // The main model sees the context as-is; a fallback cannot read other models' private fields, and sending them as-is is often refused outright
            val view = if (index == 0) messages else stripForeignPrivate(messages)
            val again = ModelRetry(retry, hasNext = index < models.lastIndex)
            while (true) {
                try {
                    ModelRetry.beforeSend(model)
                    return send(model, system, view, tools, onText).also { ModelRetry.succeeded(model) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onText?.invoke("")
                    val wait = (e as? ModelError)?.let { again.waitAfter(it, model, waited) } ?: throw e
                    waited += wait
                    again.pause(e as ModelError, wait)
                }
            }
        }
        var last: Throwable? = null
        val skipped = ArrayList<Int>()
        for (index in models.indices) {
            // This model is still in rate-limit cooldown past the switch threshold, and later models need less waiting: ask the later ones first
            if (ModelRetry.skipCooling(models[index], models.drop(index + 1))) {
                skipped += index
                continue
            }
            try {
                return ask(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (index == models.lastIndex || !canFailover(e)) break
            }
        }
        // None of the later ones answered: go back, wait out the skipped model's cooldown, and ask it, so every model is asked just as without skipping
        for (index in skipped) {
            try {
                return ask(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (!canFailover(e)) break
            }
        }
        throw last ?: IllegalStateException("RetryingChatModel has no models")
    }

    private suspend fun send(model: ChatModel, system: String, view: List<Message>, tools: List<ToolSpec>, onText: ((String) -> Unit)?): ModelReply =
        if (onText != null && model is StreamingChatModel) {
            model.completeStreaming(system, view, tools, onText)
        } else {
            model.complete(system, view, tools).also { r ->
                if (onText != null) {
                    r.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                        .takeIf { it.isNotEmpty() }?.let(onText)
                }
            }
        }

    private fun canFailover(e: Throwable): Boolean =
        FailoverPolicy.canFailover(e) ||
            e is ModelError.GroupExhausted ||
            e is ModelError.GroupUnavailable
}
