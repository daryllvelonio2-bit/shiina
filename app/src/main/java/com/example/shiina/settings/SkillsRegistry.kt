package com.example.shiina.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * One locally registered skill. [pendingReview] marks a newly added skill that
 * the user has not approved yet; [enabled] controls whether it is active.
 */
data class SkillEntry(
    val name: String,
    val description: String = "",
    val enabled: Boolean = true,
    val pendingReview: Boolean = false,
)

/**
 * Persisted skills in SharedPreferences, following the same pattern as
 * ProviderStore / MemoryStore: a small JSON document under one key, written
 * with apply(). The pure JSON codec and display helpers live on this object so
 * the JVM tests can exercise them without Android (top-level `toJson` /
 * `fromJson` / `countLabel` names are already taken by MemoryStore).
 */
object SkillsRegistry {
    private const val PREFS = "shiina_skills"
    private const val KEY_SKILLS = "skills_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<SkillEntry> =
        fromJson(prefs(context).getString(KEY_SKILLS, null))

    /**
     * Registers a skill, starting in the pending-review state. Blank names are
     * ignored: the returned entry is still well formed but is not written, so
     * it never shows up in [load] or [count].
     */
    fun add(context: Context, name: String, description: String): SkillEntry? {
        if (name.isBlank()) return null
        val entry = SkillEntry(
            name = name.trim(),
            description = description.trim(),
            enabled = true,
            pendingReview = true,
        )
        persist(context, upsert(load(context), entry))
        return entry
    }

    /** Drops the named skill (case-insensitively), if any, and persists the shorter list. */
    fun remove(context: Context, name: String) {
        if (name.isBlank()) return
        persist(context, load(context).filterNot { it.name.equals(name, ignoreCase = true) })
    }

    /** Flips the enabled flag for the named skill, if any. */
    fun setEnabled(context: Context, name: String, enabled: Boolean) {
        update(context, name) { it.copy(enabled = enabled) }
    }

    /** Approves the named skill, clearing its pending-review flag. */
    fun approve(context: Context, name: String) {
        update(context, name) { it.copy(pendingReview = false) }
    }

    fun pendingCount(context: Context): Int = load(context).count { it.pendingReview }

    fun count(context: Context): Int = load(context).size

    private fun update(context: Context, name: String, transform: (SkillEntry) -> SkillEntry) {
        if (name.isBlank()) return
        persist(context, load(context).map {
            if (it.name.equals(name, ignoreCase = true)) transform(it) else it
        })
    }

    private fun persist(context: Context, skills: List<SkillEntry>) {
        prefs(context).edit().putString(KEY_SKILLS, toJson(skills)).apply()
    }

    /** Adding an already-registered name replaces its entry rather than duplicating it. */
    private fun upsert(skills: List<SkillEntry>, entry: SkillEntry): List<SkillEntry> =
        skills.filterNot { it.name.equals(entry.name, ignoreCase = true) } + entry

    // ---- Pure helpers (no Android, covered by JVM tests) ----

    /** Serializes [skills] into the single JSON document persisted by [SkillsRegistry]. */
    fun toJson(skills: List<SkillEntry>): String {
        val arr = JSONArray()
        skills.forEach { s ->
            arr.put(
                JSONObject()
                    .put("name", s.name)
                    .put("description", s.description)
                    .put("enabled", s.enabled)
                    .put("pendingReview", s.pendingReview)
            )
        }
        return arr.toString()
    }

    /**
     * Parses the persisted JSON document. Defensive by design: null/blank/
     * garbage input and malformed entries are skipped, and this never throws.
     */
    fun fromJson(raw: String?): List<SkillEntry> = runCatching {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val entry = runCatching {
                    val o = arr.getJSONObject(i)
                    val name = o.optString("name")
                    if (name.isBlank()) return@runCatching null
                    SkillEntry(
                        name = name,
                        description = o.optString("description"),
                        enabled = o.optBoolean("enabled", true),
                        pendingReview = o.optBoolean("pendingReview", false),
                    )
                }.getOrNull()
                if (entry != null) add(entry)
            }
        }
    }.getOrDefault(emptyList())

    /** "0 to review" / "1 to review" / "N to review" — the Settings home label. */
    fun reviewLabel(pending: Int): String = when {
        pending <= 0 -> "0 to review"
        pending == 1 -> "1 to review"
        else -> "$pending to review"
    }

    /** Turns a skill file name such as "deep-research.md" into "deep research". */
    fun displayName(name: String): String {
        val trimmed = name.trim()
        val withoutExtension =
            if (trimmed.endsWith(".md", ignoreCase = true)) trimmed.dropLast(3) else trimmed
        return withoutExtension.replace('-', ' ').trim()
    }
}
