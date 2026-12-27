package com.example.shiina.core.model

/**
 * IMP-189: a [StreamingChatModel] over [LocalLlmTransport].
 *
 * Plain-text chat against a local server (Ollama native `/api/chat` on the
 * default loopback address, OpenAI-compatible streaming elsewhere).
 * Tool calls and vision are not interpreted here: [capabilities] already
 * declares no tool support when the factory builds this model, and the
 * transport maps history to plain text parts only. When a caller asks
 * for tools anyway, they are ignored rather than faked — the reply is
 * still the server's real text.
 *
 * Failures surface as [ModelError]s (network for a missing loopback
 * server, the shared HTTP mapping for server errors, bad-response for an
 * unreadable/empty reply, stream-cut for a truncated stream), never as
 * an invented answer — so the caller's retry and failover machinery
 * treats a local server exactly like any other provider. Older
 * [LocalLlmTransport.LocalTransportException]s are also mapped where they
 * still arise (probe paths), via [ProviderModelFactory.probeReason] in
 * the app layer.
 */
class LocalChatModel(
    private val transport: LocalLlmTransport,
    private val model: String,
    override val capabilities: Capabilities,
    override val providerName: String = "Local / On-device",
) : StreamingChatModel {
    override val name: String get() = model

    override suspend fun complete(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
    ): ModelReply {
        val text = transport.completeChat(system, messages, model)
        return ModelReply(
            parts = if (text.isBlank()) emptyList() else listOf(Part.Text(text)),
            stopReason = StopReason.EndTurn,
            usage = null,
        )
    }

    override suspend fun completeStreaming(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
        onText: (String) -> Unit,
    ): ModelReply {
        val text = transport.completeChat(system, messages, model, onText)
        return ModelReply(
            parts = if (text.isBlank()) emptyList() else listOf(Part.Text(text)),
            stopReason = StopReason.EndTurn,
            usage = null,
        )
    }
}
