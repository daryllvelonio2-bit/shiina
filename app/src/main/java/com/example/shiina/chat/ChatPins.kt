package com.example.shiina.chat

import android.content.Context
import org.json.JSONObject

/**
 * IMP-164 — persisted message bookmarks/pins for one conversation.
 * Stored in SharedPreferences `shiina_chat_pins` as messageId → pinnedAtMs.
 * Pins are per-conversation display state only; they never affect the
 * model context or the persisted conversation file.
 */
object ChatPins {
    private const val PREFS = "shiina_chat_pins"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(conversationId: String) = "pins:$conversationId"

    fun load(context: Context, conversationId: String): Set<String> {
        val raw = prefs(context).getString(key(conversationId), null) ?: return emptySet()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().toSet()
        }.getOrDefault(emptySet())
    }

    fun toggle(context: Context, conversationId: String, messageId: String): Boolean {
        val current = load(context, conversationId).toMutableSet()
        val nowPinned = if (messageId in current) {
            current.remove(messageId); false
        } else {
            current.add(messageId); true
        }
        val obj = JSONObject()
        current.forEach { obj.put(it, System.currentTimeMillis()) }
        prefs(context).edit().putString(key(conversationId), obj.toString()).apply()
        return nowPinned
    }

    fun isPinned(context: Context, conversationId: String, messageId: String): Boolean =
        messageId in load(context, conversationId)

    /** IMP-164: drops a deleted conversation's pins so they never outlive it. */
    fun forget(context: Context, conversationId: String) {
        prefs(context).edit().remove(key(conversationId)).apply()
    }

    /**
     * IMP-164 pure search helpers (no Android types beyond the inputs):
     * which visible turns match [query] (pinned turns stay visible), the
     * next match after [current], and whether a turn contains the query.
     */
    fun matches(text: String, query: String): Boolean {
        val q = query.trim().lowercase()
        return q.isEmpty() || text.lowercase().contains(q)
    }

    /**
     * Visible indices (in the given order) whose text contains [query],
     * case-insensitive. A blank query matches nothing; pinned ids do NOT
     * count as text matches here, so this is the number the search bar shows.
     */
    fun matchingIndices(
        texts: List<Pair<String, String>>,
        query: String,
        pinnedIds: Set<String>,
    ): List<Int> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return texts.mapIndexedNotNull { index, entry ->
            // texts are (messageId, text) pairs in visible order.
            if (entry.second.lowercase().contains(q)) index else null
        }
    }

    /**
     * Whether one row id (message or task) survives the search filter:
     * pinned messages always stay visible, everything else must match the
     * query; a blank query shows every row. Pure.
     */
    fun isVisible(id: String, text: String, query: String, pinnedIds: Set<String>): Boolean {
        if (query.trim().isEmpty()) return true
        if (id in pinnedIds) return true
        return text.lowercase().contains(query.trim().lowercase())
    }

    /**
     * Whether one row id (message or task) survives the pinned-only filter:
     * only pinned messages stay visible (a blank search query does not
     * widen it back). Pure.
     */
    fun isPinnedVisible(id: String, pinnedIds: Set<String>): Boolean = id in pinnedIds

    /** Next match strictly after [current], wrapping at the end; -1 when none. Pure. */
    fun nextMatch(matches: List<Int>, current: Int): Int {
        if (matches.isEmpty()) return -1
        return matches.firstOrNull { it > current } ?: matches.first()
    }

    /** Previous match strictly before [current], wrapping at the start; -1 when none. Pure. */
    fun prevMatch(matches: List<Int>, current: Int): Int {
        if (matches.isEmpty()) return -1
        return matches.lastOrNull { it < current } ?: matches.last()
    }

    /** All indices whose text matches [query] (case-insensitive); blank query matches nothing. Pure. */
    fun findMatches(texts: List<String>, query: String): List<Int> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return texts.mapIndexedNotNull { i, text -> if (text.lowercase().contains(q)) i else null }
    }

    /**
     * IMP-164: character ranges of [query] inside [text] (case-insensitive,
     * non-overlapping, left to right) — the spans the UI highlights with
     * the search accent. Blank query or no hit yields an empty list. Pure.
     */
    fun matchRanges(text: String, query: String): List<IntRange> {
        val q = query.trim()
        if (q.isEmpty() || text.isEmpty()) return emptyList()
        val haystack = text.lowercase()
        val needle = q.lowercase()
        val out = mutableListOf<IntRange>()
        var at = 0
        while (true) {
            val hit = haystack.indexOf(needle, at)
            if (hit < 0) break
            out += hit..(hit + needle.length - 1)
            at = hit + needle.length
        }
        return out
    }

    /** Indices visible under [query]: matches plus pinned indices (by position), ascending. Blank query shows all. Pure. */
    fun visibleIndices(texts: List<String>, query: String, pinnedIds: Set<Int>): List<Int> {
        if (query.trim().isEmpty()) return texts.indices.toList()
        val matched = findMatches(texts, query).toMutableSet()
        matched += pinnedIds.filter { it in texts.indices }
        return matched.sorted()
    }

    /** Earliest index in [pinnedIds] present in [texts]; -1 when none. Pure. */
    fun firstPinnedIndex(texts: List<String>, pinnedIds: Set<Int>): Int =
        pinnedIds.filter { it in texts.indices }.minOrNull() ?: -1

    /** 1-based position of [current] inside [matches] for the "i of n" label; 0 when not a match. Pure. */
    fun matchPosition(matches: List<Int>, current: Int): Int {
        val at = matches.indexOf(current)
        return if (at < 0) 0 else at + 1
    }
}
