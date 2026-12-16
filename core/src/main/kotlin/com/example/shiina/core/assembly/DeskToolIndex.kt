package com.example.shiina.core.assembly

import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool

/**
 * The task-tool index the front desk can see: the tools one task can use, grouped by capability
 * (in the same order as [allTools]). Generated on the fly from the tool declarations, so tools
 * being added, removed, renamed, or re-described are picked up automatically; no hand-copied second copy.
 *
 * The index lives in the assembly layer: by design the front desk (core/frontdesk) does not know
 * capabilities; only here are several capabilities known at once. The caller passes this text into
 * the front-desk prompt [com.example.shiina.core.frontdesk.DeskPrompt.user].
 *
 * The tools a particular task holds are computed at startup from its own
 * [com.example.shiina.core.tool.ToolDispatcher.definitions]; the front desk has no particular task,
 * so it uses the full set at the declaration site, [allTools] (the source of definitions): this is
 * "what can be done"; which subset a given task actually gets is decided by the task's own settings.
 *
 * Each group gets only a one-sentence blurb for its entry tool (calling it brings in the whole
 * group); the rest are listed by name only: describing everything would cost three to four thousand
 * tokens, not worth carrying on every front-desk request (see the one to two thousand tokens in
 * #1092). The entry blurb is the first sentence of `prompts/entries/<tool name>.md`, the same text a
 * background task sees when that group is withheld.
 *
 * The same tool table always generates the same text: the system prompt prefix stays stable and the prompt cache is unaffected.
 */
object DeskToolIndex {
    /** This section is knowledge, not tools the front desk can call; the heading says so once more. */
    private const val HEADING = "Work tools (what a task you dispatch can use; you cannot call them yourself):"

    /** A blurb is at most this long; entry blurbs are all short, this guards against future ones growing. */
    private const val MAX_LINE_CHARS = 300

    /**
     * How each capability is worded in the index. When a capability is added, tests point out if it is
     * missing here; if it is missing anyway we fall back to the capability id, so there is always a heading.
     * Capability ids are each capability's constant (phone, web, sandbox, ...); core's own tools have none (null).
     */
    private val LABELS: Map<String?, String> = mapOf(
        null to "General (task basics: questions, memory, knowledge, web search, scheduling, Shiina itself)",
        "phone" to "Phone (apps on the phone's virtual display)",
        "web" to "Web (Shiina's built-in browser)",
        "sandbox" to "Linux sandbox (shell, files, scripts)",
        "audio" to "Audio (speech and sound files)",
        "transcribe" to "Transcription",
        "image" to "Images",
        "video" to "Video",
        "miniapp" to "Mini apps",
        "root" to "Root commands (rooted phones only)",
        "calls" to "Phone calls",
        "phonedata" to "Phone data (SMS, contacts, calendar, health, files)",
        "device_files" to "Device folders (folders the user granted)",
        "channel_owner" to "Owner chat push: WeChat / Telegram / Discord / Slack (only when the task is asked to send to the user)",
    )

    /** The whole index; generated on first use, byte-identical afterwards. Public because other modules use it. */
    val text: String by lazy { render(allTools()) }

    /** Computed fresh from [tools] (tests use a different tool table); groups follow the order in which capabilities first appear. */
    internal fun render(tools: List<AgentTool>): String {
        val groups = LinkedHashMap<String?, MutableList<AgentTool>>()
        tools.forEach { groups.getOrPut(it.capability) { mutableListOf() } += it }
        return buildString {
            append(HEADING)
            groups.forEach { (capability, members) ->
                append("\n\n").append(label(capability)).append(':')
                members.forEach { tool ->
                    append("\n- ").append(tool.name)
                    entryLine(tool)?.let { append(" — ").append(it) }
                }
            }
        }
    }

    /** Tests check that every capability has wording. */
    internal fun label(capability: String?): String = LABELS[capability] ?: capability ?: "Other"

    internal fun knownCapabilities(): Set<String?> = LABELS.keys

    /** Entry tools use their short blurb; the remaining tools are listed by name only. */
    private fun entryLine(tool: AgentTool): String? =
        if (tool.entry == null) null else firstSentence(Prompts.entry(tool.name))

    /** The first sentence; the whole text when there is no sentence-final punctuation (still capped at [MAX_LINE_CHARS]). */
    private fun firstSentence(text: String): String {
        val sentence = SENTENCE.find(text)?.groupValues?.get(1) ?: text
        val line = sentence.replace(WHITESPACE, " ").trim()
        if (line.length <= MAX_LINE_CHARS) return line
        val cut = line.takeWhole(MAX_LINE_CHARS)
        return cut.substringBeforeLast(' ', cut).trimEnd() + "…"
    }

    /** A period, question mark, or exclamation mark followed by whitespace or the end of text; a dot in a decimal or a path does not count. */
    private val SENTENCE = Regex("""^(.+?[.!?])(?:\s|$)""", RegexOption.DOT_MATCHES_ALL)
    private val WHITESPACE = Regex("""\s+""")
}
