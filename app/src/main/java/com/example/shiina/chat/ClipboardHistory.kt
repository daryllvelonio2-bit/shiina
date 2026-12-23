package com.example.shiina.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** IMP-192: recent clipboard texts kept (newest first) so the + sheet can re-paste older copies and offer quick-ask chips. Plain text prefs, capped. */
object ClipboardHistory {
    private const val PREFS = "shiina_clipboard_history"
    private const val KEY = "items"
    private const val MAX_ITEMS = 8

    /** Newest-first history (blank entries dropped). */
    fun items(context: Context): List<String> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotBlank()) out += s
        }
        return out
    }

    /** Remember [text] at the front (deduped, capped). */
    fun remember(context: Context, text: String) {
        if (text.isBlank()) return
        val merged = (listOf(text) + items(context)).distinct().take(MAX_ITEMS)
        val arr = JSONArray()
        merged.forEach { arr.put(it) }
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    /** Drops one entry by index (the + sheet's per-row remove). */
    fun removeAt(context: Context, index: Int) {
        val kept = items(context).filterIndexed { i, _ -> i != index }
        val arr = JSONArray()
        kept.forEach { arr.put(it) }
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    fun clear(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).apply()
    }
}
