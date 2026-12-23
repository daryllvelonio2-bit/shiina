package com.example.shiina.core.model

interface ChatModel {
    val capabilities: Capabilities

    /** The model name, for records only. */
    val name: String get() = ""

    /**
     * Provider identity for rate-limit keying (IMP-159): the same model name
     * served by two providers (for example "gpt-4o" on two gateways) must
     * not share one 429 cooldown. Empty (the default) keys the governor by
     * the bare model name, exactly as before.
     */
    val providerName: String get() = ""

    /** Governor key: "provider|model" when a provider is known, else the bare model name. */
    val rateLimitKey: String get() = if (providerName.isBlank()) name else "$providerName\u0000$name"

    /** Throws [ModelError] on failure. */
    suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply
}

/** A model that supports streamed text; implementations that do not keep using [ChatModel.complete]. */
interface StreamingChatModel : ChatModel {
    /** [onText] receives the full visible text generated so far in this request; it excludes the model's private thinking and tool arguments. */
    suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply
}
