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

    /**
     * IMP-164 pure search helpers (no Android types beyond the inputs):
     * which visible turns match [query] (pinned turns stay visible), the
     * next match after [current], and whether a turn contains the query.
     */
    fun matches(text: String, query: String): Boolean {
        val q = query.trim().lowercase()
        return q.isEmpty() || text.lowercase().contains(q)
    }

    /** Visible indices whose text matches a plain text list; pinned stays. Pure.

     * Matching visible indices when pairs are (id, text) handled below.

Matching visible indices when pairs are (id, text): pinned ids always
     * included even when their text does not match. Pure. */
    fun matchingIndices(
        texts: List<Pair<String, String>>,
        query: String,
        pinnedIds: Set<String>,
    ): List<Int> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return texts.mapIndexedNotNull { index, (id, text) ->
            // texts are (messageId, text) pairs in visible order.
            if (id in pinnedIds || text.lowercase().contains(q)) index else null
        }
    }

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
}
