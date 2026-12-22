package com.example.shiina.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * One persistent worker (see docs/design-worker-sessions.md): a named
 * worker the user keeps giving jobs to. [id] is the worker's own
 * conversation id in [ConversationStore] — the transcript, workspace and
 * run records all key off it; this registry only carries the display name,
 * [description] (when Shiina should use this worker, shown to her at the
 * desk and on the Workers page), the [allowAuto] permission flag, and
 * stamps, so a worker can be renamed without touching its history.
 */
data class Worker(
    val id: String,
    val name: String,
    /** When Shiina should use this worker (e.g. "Use when coding the Shiina Kotlin app"). Blank = no guidance. */
    val description: String = "",
    /**
     * Permission for Shiina herself to send this worker a job without
     * asking first ("allow until I turn it off"). False by default: she
     * asks (one of the three choices) before every use.
     */
    val allowAuto: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/**
 * Worker registry at `filesDir/tasks/workers.json` (explicit spec — NOT
 * SharedPreferences, NOT kotlinx), mirroring
 * [com.example.shiina.tasks.SavedTaskStore]: org.json, atomic tmp+rename
 * writes, corrupt/missing files load as an empty list and never throw.
 * [create] opens the worker's conversation first and registers its id, so
 * a worker without a conversation (or a conversation without a worker)
 * never exists half-way.
 */
object WorkerStore {
    const val DIR = "tasks"
    const val FILE = "workers.json"

    private val lock = Any()

    fun file(context: Context): File = File(File(context.applicationContext.filesDir, DIR), FILE)

    @Synchronized
    fun load(context: Context): List<Worker> = synchronized(lock) { loadLocked(file(context)) }

    /**
     * A new worker: creates its conversation (titled [name], which the
     * store keeps — appends only name a conversation while it is still
     * unnamed) and registers it. Blank names fall back to "Worker".
     */
    @Synchronized
    fun create(context: Context, name: String, nowMs: Long = System.currentTimeMillis()): Worker =
        create(context, name, description = "", nowMs)

    /** A new worker as [create], carrying its [description] (when Shiina should use it). */
    @Synchronized
    fun create(context: Context, name: String, description: String, nowMs: Long = System.currentTimeMillis()): Worker {
        val clean = name.trim().ifBlank { "Worker" }
        val record = ConversationStore.of(context).create(title = clean, atMs = nowMs)
        val worker = Worker(
            id = record.id, name = clean, description = description.trim(),
            createdAt = nowMs, updatedAt = nowMs,
        )
        synchronized(lock) {
            val current = loadLocked(file(context)).filterNot { it.id == worker.id } + worker
            persistLocked(file(context), current)
        }
        return worker
    }

    /** Rename a worker (registry name and its conversation title together). */
    @Synchronized
    fun rename(context: Context, id: String, name: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = name.trim()
        if (clean.isBlank()) return false
        val changed = synchronized(lock) {
            val target = file(context)
            val current = loadLocked(target)
            if (current.none { it.id == id }) return@synchronized false
            persistLocked(target, current.map { if (it.id == id) it.copy(name = clean, updatedAt = nowMs) else it })
            true
        }
        if (changed) ConversationStore.of(context).rename(id, clean)
        return changed
    }

    /** Set (or clear, when [description] is blank) a worker's description: when Shiina should use it. */
    @Synchronized
    fun setDescription(context: Context, id: String, description: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        mutateWorker(context, id, nowMs) { it.copy(description = description.trim()) }

    /** The "allow until I turn it off" permission for [id]: [allow] true lets Shiina use the worker without asking. */
    @Synchronized
    fun setAllowAuto(context: Context, id: String, allow: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean =
        mutateWorker(context, id, nowMs) { it.copy(allowAuto = allow) }

    private fun mutateWorker(context: Context, id: String, nowMs: Long, change: (Worker) -> Worker): Boolean =
        synchronized(lock) {
            val target = file(context)
            val current = loadLocked(target)
            if (current.none { it.id == id }) return@synchronized false
            persistLocked(target, current.map { if (it.id == id) change(it).copy(updatedAt = nowMs) else it })
            true
        }

    /** Drop the registry row only; the caller deletes the conversation + queued follow-ups. */
    @Synchronized
    fun remove(context: Context, id: String) {
        synchronized(lock) {
            val target = file(context)
            persistLocked(target, loadLocked(target).filterNot { it.id == id })
        }
    }

    /** Test/host hook: parse a document without touching disk. */
    fun parseForTest(raw: String?): List<Worker> = runCatching {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = JSONObject(raw).optJSONArray("workers") ?: return emptyList()
        val out = ArrayList<Worker>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            out += Worker(
                id = id,
                name = o.optString("name").ifBlank { "Worker" },
                description = o.optString("description"),
                allowAuto = o.optBoolean("allowAuto", false),
                createdAt = o.optLong("createdAt", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
            )
        }
        out
    }.getOrDefault(emptyList())

    // --- persistence (org.json; mirrors tasks/SavedTaskStore conventions) ---

    private fun loadLocked(target: File): List<Worker> = runCatching {
        if (!target.isFile) return emptyList()
        parseForTest(target.readText())
    }.getOrDefault(emptyList())

    private fun persistLocked(target: File, workers: List<Worker>) {
        val arr = JSONArray()
        workers.forEach { w ->
            arr.put(
                JSONObject()
                    .put("id", w.id)
                    .put("name", w.name)
                    .put("description", w.description)
                    .put("allowAuto", w.allowAuto)
                    .put("createdAt", w.createdAt)
                    .put("updatedAt", w.updatedAt),
            )
        }
        val doc = JSONObject().put("workers", arr).toString()
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(doc)
        if (!tmp.renameTo(target)) {
            target.writeText(doc)
            tmp.delete()
        }
    }

    /** Stable id for tests/hosts that need one without a store round-trip. */
    fun newId(): String = UUID.randomUUID().toString()
}
