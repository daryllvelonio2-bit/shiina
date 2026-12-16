package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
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
 *
 * Memory text is private user data (P236), so the on-device document seals
 * every item's `text` with the AndroidKeyStore key [DEFAULT_KEY_ALIAS] via
 * [SecretEnvelope] (`textSealed`), exactly like [ProviderStore]'s keys. The
 * first load of a pre-P236 plaintext document opens the legacy `text` field,
 * rewrites the whole document sealed once (commit) and drops the plaintext
 * field for good. Fails closed: a seal failure writes nothing, and a sealed
 * value that does not open reads as a dropped item, never as plaintext. The
 * no-cipher helpers keep the plaintext shape for JVM tests only.
 */
object MemoryStore {
    private const val PREFS = "shiina_memory"
    private const val KEY_ITEMS = "items_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    fun load(context: Context): List<MemoryItem> {
        val raw = prefs(context).getString(KEY_ITEMS, null)
        val items = parseMemory(raw, cipher())
        if (hasLegacyText(raw)) migrateToSealed(context, items)
        return items
    }

    /** True when [raw] still carries any pre-P236 plaintext `text` field. */
    private fun hasLegacyText(raw: String?): Boolean = !raw.isNullOrBlank() && runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).any { i ->
            val o = arr.optJSONObject(i)
            o != null && o.has("text")
        }
    }.getOrDefault(false)

    /** One-time P236 migration: rewrite a legacy-plaintext document sealed, via commit. */
    private fun migrateToSealed(context: Context, items: List<MemoryItem>) {
        runCatching { toJson(items, cipher()) }.getOrNull()?.let { sealed ->
            prefs(context).edit().putString(KEY_ITEMS, sealed).commit()
        }
    }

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
        // Fail closed: sealing is done before prefs are touched; a keystore
        // failure leaves the previous document in place, never plaintext.
        runCatching { toJson(items, cipher()) }.getOrNull()?.let { sealed ->
            prefs(context).edit().putString(KEY_ITEMS, sealed).apply()
        }
    }
}

/** Serializes [items] into the single JSON document persisted by [MemoryStore]. */
fun toJson(items: List<MemoryItem>): String = toJson(items, null)

/**
 * Serializes [items]; with [cipher] each item's text is written only as
 * `textSealed` and never under the plaintext `text` name. Pure.
 */
fun toJson(items: List<MemoryItem>, cipher: KeyCipher?): String {
    val arr = JSONArray()
    items.forEach { item ->
        val o = JSONObject()
            .put("id", item.id)
            .put("kind", item.kind)
            .put("createdAt", item.createdAt)
        if (cipher == null) {
            o.put("text", item.text)
        } else {
            o.put("textSealed", item.text.takeIf { it.isNotBlank() }?.let { SecretEnvelope.sealText(cipher, it) } ?: "")
        }
        arr.put(o)
    }
    return arr.toString()
}

/**
 * Parses the persisted JSON document. Defensive by design: null/blank/garbage
 * input and malformed entries are skipped, and this never throws.
 */
/** Parses the persisted memory JSON. Renamed from `fromJson` to avoid a JVM clash with SettingsPrefs.fromJson. */
fun parseMemory(raw: String?): List<MemoryItem> = parseMemory(raw, null)

/**
 * Parses the persisted memory JSON. With [cipher], `textSealed` wins and
 * opens via [SecretEnvelope] (a value that does not open drops the item,
 * never reads as plaintext); a plaintext `text` is read only as the
 * one-time migration source. Without [cipher] the plaintext shape is read
 * (JVM tests). Pure.
 */
fun parseMemory(raw: String?, cipher: KeyCipher?): List<MemoryItem> = runCatching {
    if (raw.isNullOrBlank()) return emptyList()
    val arr = JSONArray(raw)
    buildList {
        for (i in 0 until arr.length()) {
            val item = runCatching {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val text = when {
                    cipher == null -> o.optString("text")
                    o.has("textSealed") ->
                        runCatching { SecretEnvelope.openText(cipher, o.optString("textSealed")) }.getOrNull().orEmpty()
                    else -> o.optString("text") // legacy plaintext, read once for migration
                }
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
