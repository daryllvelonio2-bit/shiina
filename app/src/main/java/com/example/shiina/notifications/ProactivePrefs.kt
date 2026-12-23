package com.example.shiina.notifications

import android.content.Context
import android.content.SharedPreferences

/**
 * P191/P193 app-side small proactive state (Shiina `ProactivePrefs`, trimmed to
 * what this wave wires): enabled-at / last-locked watermarks (the same two
 * [CatchUpWatermarksStore] already reads — this class is now their writer),
 * the dedup table (notice-key hashes + times only, never notification text
 * or raw keys), auto-pick flags, unsaved "do not read" revokes, and today's
 * hint-talk conversation (id + epoch day only).
 *
 * Inbox and triage results stay in memory only, exactly like Shiina.
 */
class ProactivePrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var enabledAtMs: Long
        get() = prefs.getLong(ENABLED_AT, 0L)
        set(v) { prefs.edit().putLong(ENABLED_AT, v).apply() }

    var lastLockedAtMs: Long
        get() = prefs.getLong(LAST_LOCKED_AT, 0L)
        set(v) { prefs.edit().putLong(LAST_LOCKED_AT, v).apply() }

    var dedup: String?
        get() = prefs.getString(DEDUP, null)
        set(v) { prefs.edit().putString(DEDUP, v).apply() }

    fun clearDedup() { prefs.edit().remove(DEDUP).apply() }

    var appsEdited: Boolean
        get() = prefs.getBoolean(APPS_EDITED, false)
        set(v) { prefs.edit().putBoolean(APPS_EDITED, v).apply() }

    /** The list is still the automatic pick (user never edited it). */
    var appsAuto: Boolean
        get() = prefs.getBoolean(APPS_AUTO, false)
        set(v) { prefs.edit().putBoolean(APPS_AUTO, v).apply() }

    /** "Do not read" edits whose list write failed, applied first at start. */
    var allowRevoked: Set<String>
        get() = prefs.getStringSet(ALLOW_REVOKED, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(ALLOW_REVOKED, HashSet(v)).commit() }

    /** IMP-030: the apps-edited/apps-auto pair in one editor (one apply)
     *  instead of the two single-key applies ProactiveRuntime fired together. */
    fun setAppsEditedAndAuto(edited: Boolean, auto: Boolean) {
        prefs.edit().putBoolean(APPS_EDITED, edited).putBoolean(APPS_AUTO, auto).apply()
    }

    /** Today's hint-talk conversation: id + epoch day it was opened. */
    var hintTalk: Pair<String, Long>?
        get() {
            val id = prefs.getString(HINT_TALK_ID, null) ?: return null
            return id to prefs.getLong(HINT_TALK_DAY, Long.MIN_VALUE)
        }
        set(v) {
            val e = prefs.edit()
            if (v == null) e.remove(HINT_TALK_ID).remove(HINT_TALK_DAY)
            else e.putString(HINT_TALK_ID, v.first).putLong(HINT_TALK_DAY, v.second)
            e.apply()
        }

    companion object {
        const val FILE = "proactive"
        private const val ENABLED_AT = "enabled_at_ms"
        private const val LAST_LOCKED_AT = "last_locked_at_ms"
        private const val DEDUP = "dedup_v2"
        private const val APPS_EDITED = "apps_edited"
        private const val APPS_AUTO = "apps_auto"
        private const val ALLOW_REVOKED = "allow_revoked"
        private const val HINT_TALK_ID = "hint_talk_id"
        private const val HINT_TALK_DAY = "hint_talk_day"
    }
}
