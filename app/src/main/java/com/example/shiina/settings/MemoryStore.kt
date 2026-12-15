package com.example.shiina.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One on-device memory item: a unique id, the text the user saved, a coarse
 * kind ("note" by default) and the creation time in epoch millis.
 */
data class MemoryItem(
    val id: String,
    val text: String,
    val kind: String = "note",
    val createdAt: Long = 0L,
)

/**
 * On-device memory store in SharedPreferences, following the same pattern as
 * ProviderStore / ThemeStore: a small JSON document under one key, written with
 * apply(). Everything is local to the device; nothing leaves it.
 */
object MemoryStore {
    private const val PREFS = "shiina_memory"
    private const val KEY_ITEMS = "items_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<MemoryItem> = parseMemory(prefs(context).getString(KEY_ITEMS, null))

    /**
     * Creates and returns a [MemoryItem] carrying [text]. Blank text is ignored:
     * the returned item is still well formed (fresh id, kind and timestamp) but
     * is simply not written to SharedPreferences, so it never shows up in
     * [load]/[count]. Non-blank text is appended to the saved list.
     */
    fun add(context: Context, text: String, kind: String = "note"): MemoryItem {
        val item = MemoryItem(
            id = UUID.randomUUID().toString(),
            text = text,
            kind = kind,
            createdAt = System.currentTimeMillis(),
        )
        if (text.isBlank()) return item
        persist(context, load(context) + item)
        return item
    }

    /** Drops the item with this id, if any, and persists the shorter list. */
    fun remove(context: Context, id: String) {
        if (id.isBlank()) return
        persist(context, load(context).filterNot { it.id == id })
    }

    /** Removes every saved item. */
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ITEMS).apply()
    }

    fun count(context: Context): Int = load(context).size

    private fun persist(context: Context, items: List<MemoryItem>) {
        prefs(context).edit().putString(KEY_ITEMS, toJson(items)).apply()
    }
}

/** Serializes [items] into the single JSON document persisted by [MemoryStore]. */
fun toJson(items: List<MemoryItem>): String {
    val arr = JSONArray()
    items.forEach { item ->
        arr.put(
            JSONObject()
                .put("id", item.id)
                .put("text", item.text)
                .put("kind", item.kind)
                .put("createdAt", item.createdAt)
        )
    }
    return arr.toString()
}

/**
 * Parses the persisted JSON document. Defensive by design: null/blank/garbage
 * input and malformed entries are skipped, and this never throws.
 */
/** Parses the persisted memory JSON. Renamed from `fromJson` to avoid a JVM clash with SettingsPrefs.fromJson. */
fun parseMemory(raw: String?): List<MemoryItem> = runCatching {
    if (raw.isNullOrBlank()) return emptyList()
    val arr = JSONArray(raw)
    buildList {
        for (i in 0 until arr.length()) {
            val item = runCatching {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val text = o.optString("text")
                if (id.isBlank() || text.isBlank()) return@runCatching null
                MemoryItem(
                    id = id,
                    text = text,
                    kind = o.optString("kind").ifBlank { "note" },
                    createdAt = o.optLong("createdAt", 0L),
                )
            }.getOrNull()
            if (item != null) add(item)
        }
    }
}.getOrDefault(emptyList())

/** "12 items" / "1 item" / "0 items" — the Settings home label. */
fun countLabel(n: Int): String = "$n ${if (n == 1) "item" else "items"}"

/** Truncates [text] to at most [max] chars on a word boundary, with an ellipsis. */
fun snippet(text: String, max: Int = 60): String {
    if (text.length <= max) return text
    val clipped = text.substring(0, max)
    val cut = clipped.lastIndexOf(' ')
    return (if (cut > 0) clipped.substring(0, cut) else clipped).trimEnd() + "…"
}

/** Human label for a memory kind, capitalizing unknown kinds. */
fun kindLabel(kind: String): String = when (kind.lowercase()) {
    "note" -> "Note"
    "fact" -> "Fact"
    "skill" -> "Skill"
    else -> kind.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}
