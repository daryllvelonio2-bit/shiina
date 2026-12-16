package com.example.shiina.core.agent

/**
 * Tool calls leaked into reply text: some inference services occasionally fail to parse the model's tool call, and the call comes back verbatim as text.
 * Such a reply is not an answer and must not be handed to the user.
 *
 * Only common tool-call markers are recognised, and a Shiina tool name (whole word) must appear after the marker: merely discussing these formats in an answer does not count.
 * Judge only; never parse or execute calls found in text.
 */
internal object LeakedToolCall {
    /** Markers commonly used when the model writes tool calls. */
    private val MARKERS = listOf(
        "<tool_call>", "<function=",
        "<|python_tag|>",
        "[TOOL_CALLS]",
        "<|tool▁calls▁begin|>", "<|tool▁call▁begin|>",
        "<|tool_calls_section_begin|>", "<|tool_call_begin|>",
    )

    /**
     * When [text] leaks a call to a tool in [toolNames], return that tool name; null otherwise.
     * Only tool names appearing after the first call marker count, taking the earliest: tool-named words like wait or find before the marker do not count.
     */
    fun find(text: String, toolNames: Collection<String>): String? {
        val start = MARKERS.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull() ?: return null
        return toolNames.filter { it.isNotEmpty() }
            .mapNotNull { name -> wholeWord(name).find(text, start)?.let { name to it.range.first } }
            .minByOrNull { it.second }?.first
    }

    private fun wholeWord(name: String) = Regex("(?<![A-Za-z0-9_])" + Regex.escape(name) + "(?![A-Za-z0-9_])")
}
