package com.example.shiina.core.proactive

import com.example.shiina.core.model.ModelJson.field
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Shared reading for each level of day/message digests: the model's reply is a list of sentences, each must point to the input entries it is based on (ids from this request); sentences that cannot be traced are dropped;
 * if any cited id is not from this request, the whole sentence is dropped.
 * Only the JSON value at the end of the reply is recognized ([ReplyJson]): `{"<key>":[...]}` or a bare array; other forms and overlong replies cannot be read.
 * Each sentence's text is cleaned the same way as notification text and capped at [maxLen] (URLs, tracking numbers, and phone numbers are kept as-is);
 * sentences that fail the sensitive-information check ([LearnText.sensitive]: passwords, verification codes, card numbers, and similar, plus login codes under other names) are dropped entirely.
 */
internal object CitedLines {
    /**
     * [brief]: one overview sentence given alongside the sentences in the reply (only present in the `{"<key>":[...],"brief":"..."}` form; used by day, week, and month digests).
     * It points to no input, so it is kept only when it describes exactly the sentences that were kept: if no sentence was kept, or some sentence was dropped for lacking a basis or failing the sensitive check
     * and the like ([NoteDrop.OverLimit] does not count -- that is merely writing too many), the overview may still carry dropped content, so drop it. Null when absent or invalid.
     */
    class Parsed(val lines: List<NoteSignal>, val dropped: Map<NoteDrop, Int>, val brief: String? = null)

    /**
     * [idPrefix] plus a sequence number is an input entry's id (`e1`..., `s1`...), [count] of them in total; at most [maxItems] sentences are accepted at once. Null when unreadable.
     */
    fun parse(raw: String, key: String, idPrefix: String, count: Int, maxItems: Int, maxLen: Int): Parsed? {
        if (raw.length > ReplyJson.MAX_CHARS) return null
        var rawBrief: String? = null
        val items = when (val end = ReplyJson.ending(ReplyJson.normalise(raw))) {
            is ReplyJson.Ending.Value -> when (val v = end.element) {
                is JsonArray -> v
                is JsonObject -> {
                    rawBrief = (v.field("brief") as? JsonPrimitive)?.takeIf { it.isString }?.content
                    v.field(key) as? JsonArray ?: return null
                }
                else -> return null
            }
            else -> return null
        }
        // Content was given, yet not a single item is an object (e.g. [1,2,3]): the reply's structure is wrong and unreadable -- must not be accepted as "no sentences written"
        // (on the span-digest side, a batch with no sentences written marks the raw text as done).
        if (items.isNotEmpty() && items.none { it is JsonObject }) return null
        val dropped = LinkedHashMap<NoteDrop, Int>()
        fun drop(d: NoteDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
        val out = ArrayList<NoteSignal>()
        items.forEachIndexed { i, e ->
            if (i >= maxItems) return@forEachIndexed drop(NoteDrop.OverLimit)
            val o = e as? JsonObject ?: return@forEachIndexed drop(NoteDrop.Malformed)
            val ids = (o.field("ids") as? JsonArray).orEmpty()
                .map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.let { id -> index(id, idPrefix, count) } }
            // Cited an id that is not in this request: part of this sentence has no basis, so drop the whole sentence (do not just strike that id).
            if (ids.any { it == null }) return@forEachIndexed drop(NoteDrop.UnknownId)
            val valid = ids.filterNotNull().distinct()
            if (valid.isEmpty()) return@forEachIndexed drop(NoteDrop.NoIds)
            val rawText = (o.field("text") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val full = NoticeFilter.clean(rawText, 1_000)
            if (full.isEmpty()) return@forEachIndexed drop(NoteDrop.Malformed)
            if (LearnText.sensitive(full)) return@forEachIndexed drop(NoteDrop.Sensitive)
            val text = NoticeFilter.cap(full, maxLen).trim()
            if (text.isEmpty()) return@forEachIndexed drop(NoteDrop.Malformed)
            out += NoteSignal(valid, text)
        }
        val clean = out.isNotEmpty() && dropped.keys.all { it == NoteDrop.OverLimit }
        return Parsed(out, dropped, if (clean) rawBrief?.let(LearnText::brief) else null)
    }

    fun id(prefix: String, index: Int): String = "$prefix${index + 1}"

    private fun index(id: String, prefix: String, count: Int): Int? {
        if (!id.startsWith(prefix)) return null
        val n = id.substring(prefix.length).toIntOrNull() ?: return null
        return (n - 1).takeIf { it in 0 until count && id(prefix, it) == id }
    }
}
