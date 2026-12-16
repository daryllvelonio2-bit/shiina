package com.example.shiina.core.testing

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation

/**
 * Wraps [inner] with streaming output to test steer interruption: the first request sends [chunks] in turn (each is the full visible text so far,
 * an empty string means restart and clear), then pauses until cancelled; that request is not recorded in [inner]. Later requests reply per [inner]'s script, sending the whole text at once.
 */
class InterruptibleStream(private val inner: FakeChatModel, private val chunks: List<String>) : StreamingChatModel {
    override val name: String get() = inner.name
    override val capabilities: Capabilities get() = inner.capabilities
    /** The first request has finished sending [chunks] and is paused. */
    val entered = CompletableDeferred<Unit>()
    /** The first request was cancelled. */
    var cancelled = false
        private set
    private var first = true

    /** When asked non-streaming (the UI shows no live text), the first request likewise pauses, just without sending any text. */
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        if (first) {
            first = false
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled = true }
        }
        return inner.complete(system, messages, tools)
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        if (first) {
            first = false
            chunks.forEach(onText)
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled = true }
        }
        return inner.complete(system, messages, tools).also { reply ->
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
        }
    }
}
