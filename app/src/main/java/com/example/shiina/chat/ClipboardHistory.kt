package com.example.shiina.chat

import android.content.Context
import org.json.JSONArray

/**
 * IMP-192: recent clipboard texts (newest first) so the + sheet can re-paste
 * older copies and offer quick-ask chips about them.
 *
 * Secret-safe by construction: anything that looks like an API key, a bearer
 * token, a card or PIN number, a password-carrying assignment, or a private
 * key block is never persisted, and the per-entry char cap keeps one huge
 * copy from bloating the store. History is plain app-private prefs, capped
 * at [MAX_ITEMS], deduplicated, and user-clearable from the sheet.
 */
object ClipboardHistory {
    private const val PREFS = "shiina_clipboard_history"
    private const val KEY = "items"
    const val MAX_ITEMS = 8
    const val MAX_CHARS = 8_000

    // Patterns for values that must never be written to disk. Deliberately
    // coarse: a false positive only costs one history slot.
    private val SECRET_PATTERNS = listOf(
        Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        Regex("(?i)\\bbearer\\s+[A-Za-z0-9._-]{12,}"),
        Regex("(?i)\\b(api[_-]?key|secret|token|password|passwd|pwd)\\b\\s*(?:[:=]|is)\\s*\\S{6,}"),
        Regex("(?i)sk-[A-Za-z0-9_-]{16,}"),
        Regex("(?i)gh[pousr]_[A-Za-z0-9]{16,}"),
        Regex("\\bAKIA[A-Z0-9]{16}\\b"),
        Regex("\\b\\d{13,19}\\b"),
        Regex("\\b\\d{3}-\\d{2}-\\d{4}\\b"),
        Regex("(?i)\\b(?:card|pin|cvv)\\b[^\\n]{0,24}?\\b\\d[\\d -]{5,}\\d\\b"),
    )

    /** True when [text] looks like a credential, card/PIN number, or private key — never persisted. */
    fun looksLikeSecret(text: String): Boolean =
        text.isNotBlank() && SECRET_PATTERNS.any { it.containsMatchIn(text) }

    /** True when [text] may be remembered: non-blank and not secret-looking. */
    fun isSafeToRemember(text: String): Boolean =
        text.isNotBlank() && !looksLikeSecret(text)

    /**
     * Pure merge used by [remember] and unit tests: [text] first, then the
     * existing entries, duplicates dropped, capped at [MAX_ITEMS]. Unsafe
     * (blank or secret-looking) texts are dropped before merging too, so a
     * store written by an older build is cleaned on the next remember.
     */
    fun merge(newest: String, existing: List<String>): List<String> {
        val cleanExisting = existing.filter { isSafeToRemember(it) }.distinct()
        if (!isSafeToRemember(newest)) return cleanExisting.take(MAX_ITEMS)
        return (listOf(newest) + cleanExisting).distinct().take(MAX_ITEMS)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Newest-first history (blank or secret-looking entries dropped). */
    fun items(context: Context): List<String> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (isSafeToRemember(s)) out += s
        }
        return out
    }

    /** Remember [text] at the front (deduped, capped, secret-safe). */
    fun remember(context: Context, text: String) {
        if (!isSafeToRemember(text)) return
        val merged = merge(text.take(MAX_CHARS), items(context))
        val arr = JSONArray()
        merged.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    /** Drops one entry by index (the + sheet's per-row remove). */
    fun removeAt(context: Context, index: Int) {
        val kept = items(context).filterIndexed { i, _ -> i != index }
        persist(context, kept)
    }

    /** Removes every copy of [text] (the + sheet's per-row remove when indices shift). */
    fun removeText(context: Context, text: String) {
        val kept = items(context).filter { it != text }
        persist(context, kept)
    }

    /** User-clearable: wipes the whole history. */
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).apply()
    }

    private fun persist(context: Context, kept: List<String>) {
        val arr = JSONArray()
        kept.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }
}
