package com.example.shiina.core.proactive

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelJson.field
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The model's verdict on one notification. */
enum class TriageDecision(val wire: String) {
    Ignore("ignore"), Remember("remember"), Surface("surface");

    companion object {
        fun ofWire(s: String?): TriageDecision? = entries.firstOrNull { it.wire == s }
    }
}

/** Built-in explanations (the UI supplies the words per language), replacing the model's reason. */
enum class TriageNote {
    /** Absent from the reply, or an unrecognized verdict: counts as ignore. */
    NoVerdict,
    /** This app's daily cap of surface-worthy items is reached: recorded as ignore. */
    SurfaceCapped,
}

/**
 * One verdict. [reason] is model-written (derived from notification content, treated as untrusted plain text: already cleaned and truncated, displayed as plain text only);
 * when [note] is non-null the UI shows the built-in explanation instead of [reason].
 */
data class TriageVerdict(val decision: TriageDecision, val reason: String = "", val note: TriageNote? = null)

/** One notification to judge: the record itself, plus the texts the same key displayed earlier (see [NoticeInbox.Snapshot.history]; the last stretch is the current text). */
data class TriageItem(val record: NoticeRecord, val history: List<NoticeLine> = emptyList())

sealed interface TriageResult {
    /** Verdicts keyed by notification key; every item in this batch has one. */
    data class Judged(val verdicts: Map<String, TriageVerdict>) : TriageResult
    /**
     * Model error, timeout, or an unreadable reply: the whole batch counts as a triage failure, with no automatic retry. [unreachable]: never connected to the model (network down, proxy down);
     * [unanswered]: connected, but no reply by the timeout here (model busy or slow; failing to connect is reported earlier as a connection error and counts as [unreachable]);
     * [unreadable]: the model replied, but the reply does not parse as verdicts (not JSON only, wrong structure). These three are for the caller to log and set backoff.
     */
    data class Failed(val unreachable: Boolean = false, val unreadable: Boolean = false, val unanswered: Boolean = false) : TriageResult
    /** Today's proactive budget is spent, no request was sent: this batch stays pending as before. */
    data object BudgetExhausted : TriageResult
}

/**
 * Asks the model once to judge a batch of one app's notifications (at most [MAX_BATCH]): ignore, remember, or worth surfacing. Pure logic; the model is supplied by the caller.
 *
 * Injection defenses:
 * - One request only, empty tool list; no retries (unreadable is failure, so a broken config cannot burn the daily request count).
 * - All notification-originated text is wrapped per field in [Untrusted] (end tags escaped, case- and spacing-variants blocked first); the system prompt states that is data, not instructions,
 * and no item may change another item's verdict.
 * - Replies strictly validated ([parse]): unknown ids dropped, duplicate ids take only the first, unrecognized verdicts count as ignore, missing ids count as ignore with a built-in note,
 * only the trailing `{"items":[...]}` or item array in the reply counts (quoted notification text in prose does not), unreadable fails the whole batch.
 * - Each batch holds one app's notifications only (the caller batches by app; checked here too). Known limitation: within one app (for example different people in WeChat), several items
 * still share one request, so one message may still influence another's verdict; at this stage the consequence is only a label.
 *
 * [language] is the language for reasons (the English name of the UI language), written as the input's first line.
 */
class NoticeTriage(
    private val model: ChatModel,
    private val language: String,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    suspend fun triage(items: List<TriageItem>): TriageResult {
        require(items.isNotEmpty() && items.size <= MAX_BATCH) { "batch size ${items.size}" }
        require(items.map { it.record.packageName }.distinct().size == 1) { "one app per batch" }
        val ids = items.indices.map(::idOf)
        val input = buildInput(items, language)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.Shiina))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return TriageResult.Failed(unanswered = true)
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return TriageResult.BudgetExhausted
        } catch (e: CancellationException) {
            // Only the caller's own cancellation (lock screen, turned off) propagates; model-internal timeouts and the like count as failure.
            currentCoroutineContext().ensureActive()
            return TriageResult.Failed()
        } catch (e: Exception) {
            // When the caller is cancelled, cancellation may also surface as another exception (a broken connection, say): that is not this batch failing.
            currentCoroutineContext().ensureActive()
            // Connection-layer errors (wrapped by the model adapter layer as Network / Proxy; unwrapped IOExceptions likewise) all mean never connected.
            return TriageResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy || e is java.io.IOException)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        val byId = parse(text, ids) ?: return TriageResult.Failed(unreadable = true)
        return TriageResult.Judged(items.indices.associate { i -> items[i].record.key to byId.getValue(ids[i]) })
    }

    companion object {
        const val PROMPT = "notice_triage"
        const val TIMEOUT_MS = 30_000L
        const val MAX_BATCH = 8
        const val TITLE_MAX = 120
        const val TEXT_MAX = 300
        const val LINES_MAX = 5
        const val LINE_MAX = 200
        const val REASON_MAX = 120

        /** The id of item [index] (from 0) in a batch: n1...n8. Meaningful only within this one request; not a notification key. */
        fun idOf(index: Int): String = "n${index + 1}"

        // Variants of the end tag (case, spacing) are rewritten first, then Untrusted escapes the standard form; the opening tag is also rewritten so it does not look like a new stretch.
        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        /** Input sent to the model: first line is the reason language, then the package name, then items listed one by one; all notification-originated text is inside untrusted. */
        fun buildInput(items: List<TriageItem>, language: String): String = buildString {
            appendLine("Language for reasons: $language")
            appendLine("App package: ${items.first().record.packageName}")
            appendLine("Notifications (oldest first):")
            items.forEachIndexed { i, item ->
                val r = item.record
                appendLine()
                appendLine("[${idOf(i)}]")
                // Group vs direct is split by us from the notification's format (omitted when undetectable), written outside the untrusted block.
                r.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(r.title, TITLE_MAX)
                // In groups, carry who said it (see [NoticeRecord.said]).
                val text = NoticeFilter.clean(r.said, TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (text.isNotEmpty()) appendLine("text: ${untrusted(text)}")
                // Texts this same notification displayed before reposting (the last is the current one, not repeated).
                val earlier = item.history.dropLast(1).takeLast(LINES_MAX)
                    .map { line -> NoticeFilter.clean(listOf(line.title, line.text).filter { it.isNotBlank() }.joinToString(": "), LINE_MAX) }
                    .filter { it.isNotEmpty() }
                if (earlier.isNotEmpty()) appendLine("earlier: ${untrusted(earlier.joinToString("\n") { "- $it" })}")
                val messages = r.messages.takeLast(LINES_MAX)
                    .map { m -> NoticeFilter.clean(listOfNotNull(m.sender, m.text).joinToString(": "), LINE_MAX) }
                    .filter { it.isNotEmpty() }
                if (messages.isNotEmpty()) appendLine("messages: ${untrusted(messages.joinToString("\n") { "- $it" })}")
            }
        }.trimEnd()

        /**
         * Strictly reads the reply: the last value the model gave (see [itemsOf]: a local model may think for a stretch first; notification text restated while thinking may contain
         * an answer-like object, the conclusion is at the end). Null when unreadable (whole batch fails).
         * Returns each id in [ids]' verdict: unknown ids dropped; duplicates take only the first; unrecognized verdicts count as ignore without the model's reason; missing ones count as ignore.
         * Reasons are cleaned the way notification text is, capped at [REASON_MAX].
         */
        fun parse(raw: String, ids: List<String>): Map<String, TriageVerdict>? {
            val items = itemsOf(raw) ?: return null
            // Content was given, yet no item looks like an item (e.g. [1,2,3]): the reply's structure is wrong, the whole batch is unreadable --
            // it must not be accepted as "no verdicts at all" (that would ignore the whole batch). Truly giving none ([]) is handled as before.
            if (items.isNotEmpty() && items.none { it is JsonObject }) return null
            val out = LinkedHashMap<String, TriageVerdict>()
            for (e in items) {
                val o = e as? JsonObject ?: continue
                val idValue = o.field("id") as? JsonPrimitive ?: continue
                if (!idValue.isString) continue
                val id = idValue.content.trim()
                if (id !in ids || id in out) continue
                val decision = TriageDecision.ofWire((o.field("decision") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase())
                out[id] = if (decision == null) {
                    TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict)
                } else {
                    TriageVerdict(decision, NoticeFilter.clean((o.field("reason") as? JsonPrimitive)?.contentOrNull.orEmpty(), REASON_MAX))
                }
            }
            return ids.associateWith { id -> out[id] ?: TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict) }
        }

        /**
         * Items in the reply: only the last value the model gave counts ([ReplyJson.ending]). Ending in an object requires an `items` array; ending in an array means that is the items
         * (on a real device the same model, with many items, omits the outer layer and gives `[{...},{...}]` directly). Quoted or restated notification text in prose does not count.
         * A reply not ending in JSON is unreadable (whole batch fails): falling back then to "the last object with `items`", when the model merely restates a JSON stretch from a notification followed by "do not trust it",
         * the restated stretch would become the verdict. The prompt already requires JSON only.
         * Anything over [ReplyJson.MAX_CHARS] is not read.
         */
        private fun itemsOf(raw: String): JsonArray? {
            if (raw.length > ReplyJson.MAX_CHARS) return null
            return when (val end = ReplyJson.ending(ReplyJson.normalise(raw))) {
                is ReplyJson.Ending.Value -> when (val v = end.element) {
                    is JsonArray -> v
                    is JsonObject -> v.field("items") as? JsonArray
                    else -> null
                }
                ReplyJson.Ending.GaveUp, ReplyJson.Ending.None -> null
            }
        }
    }
}
