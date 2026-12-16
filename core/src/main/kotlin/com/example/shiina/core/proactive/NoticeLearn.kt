package com.example.shiina.core.proactive

import com.example.shiina.core.learn.memory.SensitiveFilter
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Why one learning entry in a reply was dropped (for counting, no content). */
enum class LearnDrop {
    /** Beyond [LearnTuning.SIGNALS_MAX]. */
    OverLimit,
    /** Not an object, or topic and new both present / both absent. */
    Malformed,
    /** A cited notification id is not in this batch: the whole entry is dropped (counted once per entry). */
    UnknownId,
    /** No valid notification id at all. */
    NoIds,
    /** A cited topic id was not among those given this time. */
    UnknownTopic,
    /** Unrecognized kind for a new topic. */
    BadKind,
    /** Empty name for a new topic. */
    BadLabel,
    /** The name fails the sensitive-information gate. */
    Sensitive,
    /** "Sensitive inferences" is off, yet the model gave a new topic marked sensitive. */
    SensitiveOff,
    /** Validated, but not taken when applied to the topic pool: a cited topic was deleted meanwhile, or sensitive inferences were off at use time (recorded by the caller). */
    NotApplied,
    /** A newly started topic has a name the user deleted before (recorded by the caller). */
    Blocked,
}

sealed interface LearnResult {
    /**
     * Understood; [signals] are the validated ones (possibly empty), [dropped] the dropped counts by reason.
     * [contacts] and [contactDropped] are the contact classifications in the same reply (counted separately from topics; one side breaking does not drag down the other).
     */
    data class Learned(
        val signals: List<LearnSignal>,
        val dropped: Map<LearnDrop, Int>,
        val contacts: List<ContactSignal> = emptyList(),
        val contactDropped: Map<ContactDrop, Int> = emptyMap(),
    ) : LearnResult
    /**
     * Did not learn. [unreachable] true: never connected to the model (network down, proxy down), unrelated to this batch's content; this batch is kept to send later.
     * Otherwise the model replied with an error, timed out, or the reply was unreadable: this batch is dropped, never retried. The caller pauses before the next batch either way.
     * [unreadable]: the model replied, but the reply does not parse as a result (not JSON only, wrong structure); for caller logging only.
     */
    data class Failed(val unreachable: Boolean = false, val unreadable: Boolean = false) : LearnResult
    /** Today's proactive budget is spent, no request was sent: this batch stays pending as before. */
    data object BudgetExhausted : LearnResult
}

/** One existing topic shown to the model; [id] is the pool id (t1...t30 in the request). */
data class ExistingTopic(val id: String, val kind: TopicKind, val label: String)

/**
 * Learns short topics -- the user's interests, concerns, things being bought -- from one app's batch of notifications (at most [LearnTuning.BATCH_MAX]).
 * What an app pushes is its recommendation model's judgment about this user: promotion and recommendation are signal here, not noise. Pure logic; the model is supplied by the caller.
 *
 * Injection defenses, as in [NoticeTriage]:
 * - One request only, empty tool list, timeout [LearnTuning.TIMEOUT_MS]; no retries here (a batch that never connected is kept by the caller, see [LearnResult.Failed]).
 * - Notification text, and existing topic names (those too were learned by the model from untrusted text earlier), are all wrapped in [Untrusted];
 *   the user's actions (opened, dismissed) are seen by us ourselves and written outside the untrusted block.
 * - Replies strictly validated ([parse]): only this batch's notification ids, topic ids given this time, and the fixed kinds; new topic names are cleaned and truncated,
 *   must pass [SensitiveFilter] (URLs and tracking numbers are kept); at most [LearnTuning.SIGNALS_MAX] entries accepted.
 * - The model may only cite or start topics; it cannot rename, merge, or delete; replies carry no app field, and which app evidence counts under is decided by the caller.
 * - Chat apps (WeChat and the like) are also learned from (users who do not want that simply do not select them): the prompt only permits taking "what is being chatted about" from conversations,
 *   others' statements, requests, and instructions about the user never count as facts about the user; private or group names may not be used as topic names either.
 *   These two cannot be checked mechanically (names cannot be told from ordinary nouns), prompt only; only literally checkable things (sensitive information such as login credentials) are blocked in [checkLabel].
 * - Contacts and relationships are in the same request ([contactsAllowed]): the model may only say "these notifications were sent by one person / one group, in this relationship to the user",
 *   no names; who is a contact and what they are called is computed by [ContactIdentity] from the notifications themselves. Types and relationships admit only the fixed sets, at most [LearnTuning.CONTACTS_MAX] entries.
 *   Existing contacts and earlier classifications are not put into the request: each round's votes are independent.
 */
class NoticeLearn(
    private val model: ChatModel,
    private val language: String,
    /** "Sensitive inferences" on: the model may give health, financial, and similar topics, but new topics must be marked sensitive. Off: marked ones are all dropped. */
    private val sensitiveAllowed: Boolean = false,
    /** "Infer contacts and relationships" on: the model may give contact classifications; off: the request says not to, and any given anyway are dropped. */
    private val contactsAllowed: Boolean = false,
    private val timeoutMs: Long = LearnTuning.TIMEOUT_MS,
) {
    suspend fun learn(packageName: String, events: List<LearnEvent>, existing: List<ExistingTopic>): LearnResult {
        require(events.isNotEmpty() && events.size <= LearnTuning.BATCH_MAX) { "batch size ${events.size}" }
        require(events.all { it.packageName == packageName }) { "one app per batch" }
        val shown = existing.take(LearnTuning.EXISTING_MAX)
        val input = buildInput(packageName, events, shown, language, sensitiveAllowed, contactsAllowed)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.Shiina))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return LearnResult.Failed()
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return LearnResult.BudgetExhausted
        } catch (e: CancellationException) {
            // Only the caller's own cancellation (lock screen, turned off) propagates; model-internal timeouts and the like count as failure.
            currentCoroutineContext().ensureActive()
            return LearnResult.Failed()
        } catch (e: Exception) {
            // When the caller is cancelled, cancellation may also surface as another exception (a broken connection, say): that is not this batch failing.
            currentCoroutineContext().ensureActive()
            // The connection never came up (the model is only on the home network, the user is out, and the like): the request never reached the model, this batch is fine.
            return LearnResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parse(text, events.size, shown.map { it.id }, sensitiveAllowed, contactsAllowed) ?: LearnResult.Failed(unreadable = true)
    }

    companion object {
        const val PROMPT = "notice_learn"

        fun eventId(index: Int): String = "n${index + 1}"
        fun topicRef(index: Int): String = "t${index + 1}"

        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        private fun outcomeWire(o: LearnOutcome) = when (o) {
            LearnOutcome.Opened -> "opened"
            LearnOutcome.Dismissed -> "dismissed"
            LearnOutcome.None -> "none"
        }

        /** Input sent to the model: first line is the label language, then package name, existing topics, and each notification; text from elsewhere is all inside untrusted. */
        fun buildInput(
            packageName: String,
            events: List<LearnEvent>,
            existing: List<ExistingTopic>,
            language: String,
            sensitiveAllowed: Boolean = false,
            contactsAllowed: Boolean = false,
        ): String = buildString {
            appendLine("Language for labels: $language")
            appendLine("App package: $packageName")
            // The mode is written by us, outside the untrusted block.
            appendLine("Sensitive topics: ${if (sensitiveAllowed) "allowed" else "not allowed"}")
            appendLine("Contacts: ${if (contactsAllowed) "on" else "off"}")
            appendLine()
            if (existing.isEmpty()) {
                appendLine("Existing topics: none")
            } else {
                appendLine("Existing topics (cite one of these ids when it is about the same subject):")
                existing.forEachIndexed { i, t ->
                    appendLine("[${topicRef(i)}] kind: ${t.kind.wire}, label: ${untrusted(NoticeFilter.clean(t.label, LearnTuning.LABEL_MAX))}")
                }
            }
            appendLine()
            appendLine("Notifications (oldest first):")
            events.forEachIndexed { i, e ->
                appendLine()
                appendLine("[${eventId(i)}] user action: ${outcomeWire(e.outcome)}")
                // Group vs direct is split by us from the notification's format (omitted when undetectable), written outside the untrusted block.
                e.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(e.title, LearnTuning.TITLE_MAX)
                val text = NoticeFilter.clean(e.text, LearnTuning.TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (text.isNotEmpty()) appendLine("text: ${untrusted(text)}")
            }
        }.trimEnd()

        /**
         * Strictly reads the reply: the last value the model gave (see [itemsOf]; the model may think for a stretch first).
         * Null when unreadable (whole batch fails). [eventCount] is how many notifications this batch has (n1...); [topicIds] are the pool ids corresponding in order to the topics (t1...) shown to the model this time.
         * Each entry is classified by its fields: those carrying `topic` / `new` are topics, those carrying `type` / `relation` (and neither of the former) are contacts, regardless of which array they are in;
         * the two sides' caps are counted separately. A broken contacts part still uses topics; a broken topics part still uses contacts.
         */
        fun parse(
            raw: String,
            eventCount: Int,
            topicIds: List<String>,
            sensitiveAllowed: Boolean = false,
            contactsAllowed: Boolean = false,
        ): LearnResult.Learned? {
            val (signalItems, contactItems) = itemsOf(raw) ?: return null
            // Content was given, yet not a single item is an object (e.g. [1,2,3]): the reply's structure is wrong, the whole batch is unreadable -- it must not be accepted as "nothing was learned".
            if ((signalItems.isNotEmpty() || contactItems.isNotEmpty()) && (signalItems + contactItems).none { it is JsonObject }) return null
            val dropped = LinkedHashMap<LearnDrop, Int>()
            fun drop(d: LearnDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
            val out = ArrayList<LearnSignal>()
            signalItems.forEachIndexed { i, e ->
                if (i >= LearnTuning.SIGNALS_MAX) return@forEachIndexed drop(LearnDrop.OverLimit)
                val o = e as? JsonObject ?: return@forEachIndexed drop(LearnDrop.Malformed)
                // Carrying both topic and contact fields counts as neither side.
                if (present(o, "type") || present(o, "relation")) return@forEachIndexed drop(LearnDrop.Malformed)
                val valid = idsOf(o, eventCount) ?: return@forEachIndexed drop(LearnDrop.UnknownId)
                if (valid.isEmpty()) return@forEachIndexed drop(LearnDrop.NoIds)
                val topic = o.field("topic")
                val new = o.field("new")
                val hasTopic = topic != null && topic !is JsonNull
                val hasNew = new != null && new !is JsonNull
                if (hasTopic == hasNew) return@forEachIndexed drop(LearnDrop.Malformed)
                if (hasTopic) {
                    val ref = (topic as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    val index = topicIds.indices.firstOrNull { topicRef(it) == ref } ?: return@forEachIndexed drop(LearnDrop.UnknownTopic)
                    out += LearnSignal(valid, topicId = topicIds[index])
                } else {
                    val n = new as? JsonObject ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val kind = TopicKind.ofWire((n.field("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase())
                        ?: return@forEachIndexed drop(LearnDrop.BadKind)
                    // An unrecognized flag spelling drops the whole entry: an unreadable "sensitive" mark must not be taken as unmarked.
                    // It belongs inside new; one written on the outer layer (alongside ids) is also recognized; marked at either place counts as marked.
                    val inner = flag(n.field("sensitive")) ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val outer = flag(o.field("sensitive")) ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val sensitive = inner || outer
                    if (sensitive && !sensitiveAllowed) return@forEachIndexed drop(LearnDrop.SensitiveOff)
                    val rawLabel = (n.field("label") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                    when (val r = checkLabel(rawLabel)) {
                        is LabelCheck.Ok -> out += LearnSignal(valid, newKind = kind, newLabel = r.label, sensitive = sensitive)
                        is LabelCheck.Bad -> drop(r.why)
                    }
                }
            }
            val (contacts, contactDropped) = parseContacts(contactItems, eventCount, sensitiveAllowed, contactsAllowed)
            return LearnResult.Learned(out, dropped, contacts, contactDropped)
        }

        /** The contacts part: only this batch's notification ids, fixed types (unrecognized drops the entry whole) and relationships (unrecognized counts as unknown); names are never read. */
        private fun parseContacts(
            items: List<JsonElement>,
            eventCount: Int,
            sensitiveAllowed: Boolean,
            contactsAllowed: Boolean,
        ): Pair<List<ContactSignal>, Map<ContactDrop, Int>> {
            val dropped = LinkedHashMap<ContactDrop, Int>()
            fun drop(d: ContactDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
            if (!contactsAllowed) {
                items.forEach { _ -> drop(ContactDrop.Off) }
                return emptyList<ContactSignal>() to dropped
            }
            val out = ArrayList<ContactSignal>()
            items.forEachIndexed { i, e ->
                if (i >= LearnTuning.CONTACTS_MAX) return@forEachIndexed drop(ContactDrop.OverLimit)
                val o = e as? JsonObject ?: return@forEachIndexed drop(ContactDrop.Malformed)
                val valid = idsOf(o, eventCount) ?: return@forEachIndexed drop(ContactDrop.UnknownId)
                if (valid.isEmpty()) return@forEachIndexed drop(ContactDrop.NoIds)
                val type = ContactType.ofWire(wireOf(o, "type")) ?: return@forEachIndexed drop(ContactDrop.Malformed)
                var relation = ContactRelation.ofWire(wireOf(o, "relation")) ?: ContactRelation.Unknown
                // When "sensitive inferences" is off, "partner" counts as unknown.
                if (relation == ContactRelation.Partner && !sensitiveAllowed) relation = ContactRelation.Unknown
                out += ContactSignal(valid, type, relation)
            }
            return out to dropped
        }

        private fun wireOf(o: JsonObject, name: String): String? =
            (o.field(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()

        /**
         * The notification indices (in this batch) cited by this entry, deduplicated. Any entry that is not a string, or not an id from this batch, drops the whole entry (null):
         * when one basis point mismatches, this conclusion cannot be trusted -- not merely dropping the mismatching id and keeping the conclusion. Span-digest sentences likewise drop whole sentences.
         */
        private fun idsOf(o: JsonObject, eventCount: Int): List<Int>? {
            val indices = (o.field("ids") as? JsonArray).orEmpty()
                .map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.let { id -> eventIndex(id, eventCount) } }
            if (indices.any { it == null }) return null
            return indices.filterNotNull().distinct()
        }

        sealed interface LabelCheck {
            data class Ok(val label: String) : LabelCheck
            data class Bad(val why: LearnDrop) : LabelCheck
        }

        /**
         * A new topic name: cleaned the way notification text is; ones failing the sensitive-information gate are dropped (checked against the whole untruncated text, truncation hides nothing);
         * then capped at [LearnTuning.LABEL_MAX]; empty ones are dropped.
         */
        fun checkLabel(raw: String): LabelCheck {
            val full = NoticeFilter.clean(raw, 1_000)
            if (full.isEmpty()) return LabelCheck.Bad(LearnDrop.BadLabel)
            if (LearnText.sensitive(full)) return LabelCheck.Bad(LearnDrop.Sensitive) // The main-program gate, plus other names such as login codes.
            val label = NoticeFilter.cap(full, LearnTuning.LABEL_MAX).trim()
            return if (label.isEmpty()) LabelCheck.Bad(LearnDrop.BadLabel) else LabelCheck.Ok(label)
        }

        private fun eventIndex(id: String, count: Int): Int? {
            if (!id.startsWith("n")) return null
            val n = id.substring(1).toIntOrNull() ?: return null
            // Only the standard n1...nN spelling counts (n01 does not).
            return (n - 1).takeIf { it in 0 until count && eventId(it) == id }
        }

        private fun present(o: JsonObject, name: String): Boolean = o.field(name).let { it != null && it !is JsonNull }

        /**
         * The "sensitive" flag: absent or null means unmarked; JSON true / false count as-is, and string "true" / "false" also count (some models write that way,
         * meaning is clear). Other spellings (other strings, numbers, arrays, objects) are unrecognized and return null.
         * Err on the strict side: a string "true" taken as unmarked would be accepted with "sensitive inferences" off, and stored as non-sensitive.
         */
        private fun flag(e: JsonElement?): Boolean? = when {
            e == null || e is JsonNull -> false
            e is JsonPrimitive -> when (e.content.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }

        /** Those carrying `topic` or `new` are topics. */
        private fun signalShaped(o: JsonObject) = present(o, "topic") || present(o, "new")

        /** Those carrying `type` or `relation` and neither `topic` nor `new` are contacts. */
        private fun contactShaped(o: JsonObject) = !signalShaped(o) && (present(o, "type") || present(o, "relation"))

        /**
         * Reply items, split into a topics pile and a contacts pile. Only the last value the model gave counts ([ReplyJson.ending]):
         * - Ending in an object: it must carry a `signals` and/or `contacts` array (neither an array means unreadable).
         * - Ending in an array: the same model sometimes omits the outer layer and gives `[{...},{...}]` directly; items inside are split by field.
         * - A reply not ending in JSON is unreadable (whole batch fails): falling back then to "the last object with `signals`", when the model restates a
         *   JSON stretch written in a notification and then adds a sentence, the restated stretch would be taken as the conclusion. The prompt already requires JSON only.
         * Anything over [ReplyJson.MAX_CHARS] is not read. Under every form, splitting is by field (see [signalShaped], [contactShaped]);
         * ones resembling neither stay in their original pile and are recorded as bad by validation. Null when unreadable.
         */
        private fun itemsOf(raw: String): Pair<List<JsonElement>, List<JsonElement>>? {
            if (raw.length > ReplyJson.MAX_CHARS) return null
            val text = ReplyJson.normalise(raw)
            val (sig, con) = when (val end = ReplyJson.ending(text)) {
                is ReplyJson.Ending.Value -> when (val v = end.element) {
                    is JsonArray -> v.filterNot { it is JsonObject && contactShaped(it) } to v.filter { it is JsonObject && contactShaped(it) }
                    is JsonObject -> {
                        val s = v.field("signals") as? JsonArray
                        val c = v.field("contacts") as? JsonArray
                        if (s == null && c == null) return null
                        s.orEmpty().toList() to c.orEmpty().toList()
                    }
                    else -> return null
                }
                ReplyJson.Ending.GaveUp, ReplyJson.Ending.None -> return null
            }
            val sigItems = sig.filterNot { it is JsonObject && contactShaped(it) } + con.filter { it is JsonObject && signalShaped(it) }
            val conItems = con.filterNot { it is JsonObject && signalShaped(it) } + sig.filter { it is JsonObject && contactShaped(it) }
            return sigItems to conItems
        }
    }
}
