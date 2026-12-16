package com.example.shiina.core.model

interface ChatModel {
    val capabilities: Capabilities

    /** The model name, for records only. */
    val name: String get() = ""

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
