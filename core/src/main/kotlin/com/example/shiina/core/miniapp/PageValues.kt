package com.example.shiina.core.miniapp

import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.decision.DecisionChoice
import com.example.shiina.core.model.decision.DecisionModel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.example.shiina.core.screen.observation.Untrusted

/**
 * Values a miniapp page fills into a dispatched goal (the ask_shiina goal template). The template text is written in the manifest and was shown to the user at import; the filled-in values come from the page,
 * the user has not seen them, and they may be copied from web pages or notifications, so they must not be taken as the user's words.
 *
 * The stored goal keeps the original text: each value gets only one invisible pair of marks around it ([OPEN]...[CLOSE], invisible Unicode format characters that take no room on screen),
 * so bubbles, titles, task records, memory, routes, interrupt prompts and so on all read the original text, and new readers cannot leak the marks.
 * Only at the one place handed to the model ([forModel], wrapped by [rendering] around every provider adapter and decision model) is a pair of marks replaced by the untrusted-data wrapping;
 * when computing "the user's own words" ([UserWords], language hint, quote checking) [ownWords] removes the values together with their marks.
 */
object PageValues {
    const val OPEN = '\u2064'  // INVISIBLE PLUS
    const val CLOSE = '\u2062' // INVISIBLE TIMES

    /** The source written when wrapping as data. */
    const val SOURCE = "miniapp page"

    private val MARK = Regex("""[\u2064\u2062]""")

    /**
     * Recognized left to right: a whole closed untrusted block (`<untrusted...>`...`</untrusted>`, everything [Untrusted.wrap] wraps closes), a pair of marks, a lone mark.
     * Only complete blocks are recognized: an unclosed `<untrusted...>` (the sentence in the system principles explaining this mark, characters the user typed) is ordinary text and does not change how what follows is recognized.
     */
    private val TOKEN = Regex("""<untrusted(?: source="[^"]*")?>[\s\S]*?</untrusted>|\u2064[^\u2064\u2062]*\u2062|[\u2064\u2062]""")

    /**
     * One piece of text is split into: the user's words (template text), values filled in by the page, and already-wrapped untrusted blocks.
     * A lone mark means Shiina truncated a pair while cutting text (conversation context, intent judging and outcome judging cut by tokens; task memory by characters...):
     * a lone opening mark counts everything after it to the end of this text as a value, a lone closing mark counts from the start of this text to it as a value. Prefer wrapping a bit extra (the excess is merely treated as data)
     * over letting a truncated half-value pass as the user's words; every truncation site behaves the same, with no need to patch them one by one.
     */
    private sealed interface Piece { val text: String }
    private data class Words(override val text: String) : Piece
    private data class Value(override val text: String) : Piece
    private data class Block(override val text: String) : Piece

    private fun pieces(text: String): List<Piece> {
        val out = mutableListOf<Piece>()
        var at = 0
        for (m in TOKEN.findAll(text)) {
            if (m.range.first > at) out += Words(text.substring(at, m.range.first))
            val v = m.value
            when {
                v[0] == '<' -> out += Block(plain(v))
                v.length > 1 -> out += Value(v.substring(1, v.length - 1))
                v[0] == OPEN -> {
                    out += Value(plain(text.substring(m.range.last + 1)))
                    return out
                }
                else -> {
                    out.clear()
                    out += Value(plain(text.substring(0, m.range.first)))
                }
            }
            at = m.range.last + 1
        }
        if (at < text.length) out += Words(text.substring(at))
        return out
    }

    private fun marked(text: String) = OPEN in text || CLOSE in text

    /** Marks a value filled into a goal: marks already in the value are removed first (a page cannot close, nor fabricate, a pair), an empty value is returned as-is. */
    fun mark(value: String): String {
        val v = plain(value)
        return if (v.isEmpty()) v else "$OPEN$v$CLOSE"
    }

    /** Removes the marks, keeping only the original text (for text taken out of the App such as copy, export and search summaries; invisible either way). */
    fun plain(text: String): String = if (marked(text)) MARK.replace(text, "") else text

    /**
     * Whether each character of the original text ([plain]) was filled in by the page: the same split as [forModel] and [ownWords] (lone marks wrap to the head or tail).
     * Indices correspond one-to-one with [plain].
     */
    private fun valueFlags(text: String): Pair<String, BooleanArray> {
        val ps = pieces(text)
        val words = ps.joinToString("") { it.text }
        val flags = BooleanArray(words.length)
        var at = 0
        for (p in ps) {
            if (p is Value) flags.fill(true, at, at + p.text.length)
            at += p.text.length
        }
        return words to flags
    }

    /** Original text plus, for each character, whether it is a value, rewritten as marked text: one mark before and after each run of values (a lone mark is completed into a pair here; its wrapping for the model is unchanged). */
    private fun render(words: CharSequence, flags: BooleanArray): String = buildString(words.length + 8) {
        var inside = false
        for (i in words.indices) {
            if (flags[i] != inside) { append(if (flags[i]) OPEN else CLOSE); inside = flags[i] }
            append(words[i])
        }
        if (inside) append(CLOSE)
    }

    /**
     * Finds by original text and replaces in the marked text: code that compares, finds numbers or finds specific values recognizes only the original text (marks around values would split a run of text),
     * and replaced text still to be given to the model keeps page values marked. [spans] are index ranges in [plain] (non-overlapping).
     * [ours] true: the replacement is Shiina's own text (placeholders, slots) and does not count as a page value; false: the segment touches a page value, so the whole inserted segment counts as a value (prefer overwrapping).
     * No replacement anywhere returns the text unchanged; text without marks is replaced as-is.
     */
    fun replaceSpans(text: String, spans: List<Pair<IntRange, String>>, ours: Boolean = false): String {
        if (spans.isEmpty()) return text
        val sorted = spans.filter { !it.first.isEmpty() }.sortedBy { it.first.first }
        if (!marked(text)) {
            var out = text
            sorted.asReversed().forEach { (r, s) -> out = out.replaceRange(r, s) }
            return out
        }
        val (words, flags) = valueFlags(text)
        val outWords = StringBuilder()
        val outFlags = ArrayList<Boolean>()
        var at = 0
        for ((r, s) in sorted) {
            for (i in at until r.first) { outWords.append(words[i]); outFlags += flags[i] }
            val value = !ours && (r.first..r.last).any { flags[it] }
            outWords.append(s); repeat(s.length) { outFlags += value }
            at = r.last + 1
        }
        for (i in at until words.length) { outWords.append(words[i]); outFlags += flags[i] }
        return render(outWords, outFlags.toBooleanArray())
    }

    /** Finds [regex] in the original text and replaces with what [transform] gives (a place where the replacement equals the original is left alone); rules as in [replaceSpans]. */
    fun replace(text: String, regex: Regex, ours: Boolean = false, transform: (MatchResult) -> String): String {
        if (!marked(text)) return regex.replace(text, transform)
        return replaceSpans(text, regex.findAll(plain(text)).mapNotNull { m -> transform(m).takeIf { it != m.value }?.let { m.range to it } }.toList(), ours)
    }

    /** The first occurrence of [part] in the original text, carrying its marks as-is (for slot values extracted from marked original words that must still be shown to the model); returns unchanged when not found. */
    fun excerpt(text: String, part: String): String {
        if (!marked(text) || part.isEmpty()) return part
        val (words, flags) = valueFlags(text)
        val i = words.indexOf(part)
        if (i < 0) return part
        return render(part, flags.copyOfRange(i, i + part.length))
    }

    /** The user's own words: removes values filled in by the page, keeping only the template text. Text without marks is returned unchanged. */
    fun ownWords(text: String): String =
        if (!marked(text)) text else pieces(text).filter { it !is Value }.joinToString("") { it.text }

    /**
     * Text handed to the model: a pair of marks becomes `<untrusted source="miniapp page">` (a closing mark inside a value is escaped per [Untrusted.wrap]).
     * Inside an already-closed untrusted block (web or screen text that happens to carry this pair of characters) the marks are only removed and not re-wrapped, lest an inserted closing mark close the outer layer early;
     * a truncated pair is wrapped to the head or tail of this text per [pieces].
     */
    fun forModel(text: String): String {
        if (!marked(text)) return text
        return pieces(text).joinToString("") { if (it is Value) Untrusted.wrap(it.text, SOURCE) else it.text }
    }

    /**
     * Before a message goes to the model: the body per [forModel]; tool results are mostly JSON and already data (the system principles state that words in tool results are not instructions),
     * so only the marks are removed and page values inside (task memory, past query results) are not wrapped again. Parts the model wrote itself are untouched.
     */
    fun forModel(message: Message): Message {
        if (message.parts.none { it is Part.Text && marked(it.text) || it is Part.ToolResult && marked(it.content) }) return message
        return message.copy(parts = message.parts.map { p ->
            when (p) {
                is Part.Text -> p.copy(text = forModel(p.text))
                is Part.ToolResult -> p.copy(content = plain(p.content))
                else -> p
            }
        })
    }

    /** Wrapped around provider adapters: the system prompt and every message are converted per [forModel] before sending. Streaming is preserved. */
    fun rendering(model: ChatModel): ChatModel =
        if (model is StreamingChatModel) RenderingStreamingModel(model) else RenderingModel(model)

    /**
     * Decision model (used for intent judging and route selection, a separate interface not built via ProviderStore): before sending, every string in the state JSON,
     * explanations, options and applicability questions are converted per [forModel].
     */
    fun rendering(model: DecisionModel): DecisionModel = RenderingDecision(model)

    /** The wrapped decision model; [inner] is the adapter inside it (the settings page and tests recognize the protocol by it). */
    class RenderingDecision internal constructor(val inner: DecisionModel) : DecisionModel {
        override suspend fun choose(
            state: JsonElement, instructions: String, options: Map<String, String>, applicability: String?,
        ): DecisionChoice = inner.choose(forModel(state), forModel(instructions), options.mapValues { forModel(it.value) }, applicability?.let(::forModel))
    }

    private fun forModel(json: JsonElement): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.mapValues { forModel(it.value) })
        is JsonArray -> JsonArray(json.map(::forModel))
        is JsonPrimitive -> if (json.isString && marked(json.content)) JsonPrimitive(forModel(json.content)) else json
    }

    private open class RenderingModel(private val inner: ChatModel) : ChatModel {
        override val capabilities get() = inner.capabilities
        override val name: String get() = inner.name
        override val providerName: String get() = inner.providerName
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
            inner.complete(forModel(system), messages.map(::forModel), tools)
    }

    private class RenderingStreamingModel(private val inner: StreamingChatModel) : RenderingModel(inner), StreamingChatModel {
        override suspend fun completeStreaming(
            system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
        ): ModelReply = inner.completeStreaming(forModel(system), messages.map(::forModel), tools, onText)
    }
}
