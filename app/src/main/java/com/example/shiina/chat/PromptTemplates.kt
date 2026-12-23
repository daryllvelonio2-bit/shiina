package com.example.shiina.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * One user-defined prompt template (IMP-167): a named, reusable draft
 * snippet the composer can quick-insert.
 *
 * [name] is the slash query the user types after the leading slash (for
 * example "summarise" for ` /summarise`); it is stored without the slash and
 * without spaces. [body] is the text spliced into the draft when the
 * template is picked. [enabled] hides the template from the palette without
 * deleting it.
 */
data class PromptTemplate(
    val id: String,
    val name: String,
    val body: String,
    val enabled: Boolean = true,
    val order: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/**
 * JSON store for prompt templates at `filesDir/chat/prompt-templates.json`,
 * following the same conventions as `tasks/SavedTaskStore` (the other
 * `filesDir` JSON store): a `{"templates":[...]}` document, atomic writes
 * (tmp file plus rename), and a defensive load that reads a missing,
 * blank or corrupt file as an empty list and never throws.
 *
 * The pure codec ([toJson] / [fromJson]) and the name normalisation live on
 * this object so the JVM tests can exercise them without Android.
 */
object PromptTemplates {
    const val DIR = "chat"
    const val FILE = "prompt-templates.json"

    private val lock = Any()

    fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR), FILE)

    @Synchronized
    fun load(context: Context): List<PromptTemplate> =
        synchronized(lock) { loadLocked(file(context)) }

    /** Enabled templates only, in stored order — the list the palette shows. */
    @Synchronized
    fun enabled(context: Context): List<PromptTemplate> =
        load(context).filter { it.enabled }

    /** Create (blank id) or update a template; returns the stored copy. */
    @Synchronized
    fun save(
        context: Context,
        template: PromptTemplate,
        nowMs: Long = System.currentTimeMillis(),
    ): PromptTemplate {
        synchronized(lock) {
            val current = loadLocked(file(context))
            val stored = template.copy(
                id = template.id.ifBlank { UUID.randomUUID().toString() },
                name = normaliseName(template.name),
                body = template.body.trim(),
                order = if (template.id.isBlank()) {
                    (current.maxOfOrNull { it.order } ?: -1) + 1
                } else {
                    template.order
                },
                createdAt = if (template.createdAt == 0L) nowMs else template.createdAt,
                updatedAt = nowMs,
            )
            val next = (current.filterNot { it.id == stored.id } + stored).sortedBy { it.order }
            persistLocked(file(context), next)
            return stored
        }
    }

    /** Convenience create for the editor dialogs: a fresh template from a name and body. */
    @Synchronized
    fun add(context: Context, name: String, body: String): PromptTemplate =
        save(context, PromptTemplate(id = "", name = name, body = body))

    /**
     * Drops the template with [id], if any. A blank id is ignored so the
     * caller can always call this with a maybe-unsaved entry.
     */
    @Synchronized
    fun remove(context: Context, id: String) {
        if (id.isBlank()) return
        synchronized(lock) {
            val current = loadLocked(file(context)).filterNot { it.id == id }
            persistLocked(file(context), current)
        }
    }

    /** Flips the enabled flag for [id], if any. */
    @Synchronized
    fun setEnabled(
        context: Context,
        id: String,
        enabled: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (id.isBlank()) return
        synchronized(lock) {
            val current = loadLocked(file(context)).map {
                if (it.id == id) it.copy(enabled = enabled, updatedAt = nowMs) else it
            }
            persistLocked(file(context), current)
        }
    }

    // --- persistence (org.json; mirrors tasks/SavedTaskStore conventions) ---

    private fun loadLocked(target: File): List<PromptTemplate> = runCatching {
        if (!target.isFile) return emptyList()
        fromJson(target.readText())
    }.getOrDefault(emptyList())

    private fun persistLocked(target: File, templates: List<PromptTemplate>) {
        val doc = toJson(templates)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(doc)
        if (!tmp.renameTo(target)) {
            target.writeText(doc)
            tmp.delete()
        }
    }

    // ---- Pure helpers (no Android, covered by JVM tests) ----

    /**
     * The slash-query name as stored: trimmed, lowercased, leading slash
     * dropped, and cut at the first whitespace so "My Template" can never
     * store a space. A blank name stays blank; callers that offer a save
     * button disable it instead.
     */
    fun normaliseName(raw: String): String =
        raw.trim().removePrefix("/").trim()
            .takeWhile { !it.isWhitespace() }
            .lowercase()

    /** Serializes [templates] into the `{"templates":[...]}` document. */
    fun toJson(templates: List<PromptTemplate>): String {
        val arr = JSONArray()
        templates.sortedBy { it.order }.forEach { t ->
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("name", t.name)
                    .put("body", t.body)
                    .put("enabled", t.enabled)
                    .put("order", t.order)
                    .put("createdAt", t.createdAt)
                    .put("updatedAt", t.updatedAt),
            )
        }
        return JSONObject().put("templates", arr).toString()
    }

    /**
     * Parses a persisted document. Defensive by design: null, blank and
     * garbage input read as an empty list, entries with a blank id, name or
     * body are skipped, and this never throws.
     */
    fun fromJson(raw: String?): List<PromptTemplate> = runCatching {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = JSONObject(raw).optJSONArray("templates") ?: return emptyList()
        val out = ArrayList<PromptTemplate>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val name = normaliseName(o.optString("name"))
            val body = o.optString("body")
            if (id.isBlank() || name.isBlank() || body.isBlank()) continue
            out += PromptTemplate(
                id = id,
                name = name,
                body = body,
                enabled = o.optBoolean("enabled", true),
                order = o.optInt("order", i),
                createdAt = o.optLong("createdAt", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
            )
        }
        out.sortedBy { it.order }
    }.getOrDefault(emptyList())
}
