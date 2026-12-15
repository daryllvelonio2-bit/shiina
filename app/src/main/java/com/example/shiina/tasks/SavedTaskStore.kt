package com.example.shiina.tasks

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * A saved task template (P87–P92).
 *
 * [instructions] may contain `{{name}}` blanks (see [BlanksEngine]); [fields]
 * is the distinct blank-name list parsed from [instructions] at save time and
 * persisted alongside it. It is advisory only — [BlanksEngine.parse] on
 * [instructions] is always the authority when filling.
 */
data class SavedTask(
    val id: String,
    val title: String,
    val instructions: String,
    val fields: List<String> = emptyList(),
    val enabled: Boolean = true,
    val order: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/**
 * JSON store at `filesDir/tasks/saved-tasks.json` (explicit spec — NOT
 * SharedPreferences, NOT kotlinx): `{"tasks":[{id,title,instructions,fields,
 * enabled,order,createdAt,updatedAt}, ...]}` sorted by [SavedTask.order].
 *
 * All writes are atomic (tmp file + rename). Corrupt/missing files load as an
 * empty list and never throw. [load] re-derives [SavedTask.fields] from the
 * instructions text when the stored list disagrees, so a hand-edited or older
 * file cannot create a phantom field.
 */
object SavedTaskStore {
    const val DIR = "tasks"
    const val FILE = "saved-tasks.json"

    private val lock = Any()

    fun file(context: Context): File = File(File(context.applicationContext.filesDir, DIR), FILE)

    @Synchronized
    fun load(context: Context): List<SavedTask> = synchronized(lock) { loadLocked(file(context)) }

    /** Create (id null) or update a task. Title/instructions are trimmed; blank title falls back to the first instructions line. */
    @Synchronized
    fun save(context: Context, task: SavedTask, nowMs: Long = System.currentTimeMillis()): SavedTask {
        synchronized(lock) {
            val current = loadLocked(file(context))
            val title = task.title.trim().ifBlank { task.instructions.trim().lineSequence().firstOrNull()?.take(60).orEmpty() }
            val stored = task.copy(
                id = task.id.ifBlank { UUID.randomUUID().toString() },
                title = title,
                instructions = task.instructions.trim(),
                fields = BlanksEngine.fields(task.instructions),
                order = if (task.id.isBlank()) (current.maxOfOrNull { it.order } ?: -1) + 1 else task.order,
                createdAt = if (task.createdAt == 0L) nowMs else task.createdAt,
                updatedAt = nowMs,
            )
            val next = (current.filterNot { it.id == stored.id } + stored).sortedBy { it.order }
            persistLocked(file(context), next)
            return stored
        }
    }

    @Synchronized
    fun upsert(context: Context, title: String, instructions: String, enabled: Boolean = true): SavedTask =
        save(
            context,
            SavedTask(
                id = "",
                title = title,
                instructions = instructions,
                fields = BlanksEngine.fields(instructions),
                enabled = enabled,
            ),
        )

    @Synchronized
    fun remove(context: Context, id: String) {
        synchronized(lock) {
            val current = loadLocked(file(context)).filterNot { it.id == id }
            persistLocked(file(context), current)
        }
    }

    @Synchronized
    fun setEnabled(context: Context, id: String, enabled: Boolean, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val current = loadLocked(file(context)).map {
                if (it.id == id) it.copy(enabled = enabled, updatedAt = nowMs) else it
            }
            persistLocked(file(context), current)
        }
    }

    /** Move [id] one step toward the front ([up]=true) or back; order values are renormalised to 0..n-1. */
    @Synchronized
    fun move(context: Context, id: String, up: Boolean, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val current = loadLocked(file(context)).sortedBy { it.order }.toMutableList()
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return
            val swap = if (up) index - 1 else index + 1
            if (swap !in current.indices) return
            val tmp = current[index]
            current[index] = current[swap]
            current[swap] = tmp
            val renormalised = current.mapIndexed { i, t -> t.copy(order = i, updatedAt = nowMs) }
            persistLocked(file(context), renormalised)
        }
    }

    // --- persistence (org.json; mirrors settings/MemoryStore conventions) ---

    private fun loadLocked(target: File): List<SavedTask> = runCatching {
        if (!target.isFile) return emptyList()
        val doc = JSONObject(target.readText())
        val arr = doc.optJSONArray("tasks") ?: return emptyList()
        val out = ArrayList<SavedTask>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val instructions = o.optString("instructions")
            if (id.isBlank() || instructions.isBlank()) continue
            val parsedFields = BlanksEngine.fields(instructions)
            val storedFields = o.optJSONArray("fields")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            out += SavedTask(
                id = id,
                title = o.optString("title").ifBlank { instructions.lineSequence().firstOrNull()?.take(60).orEmpty() },
                instructions = instructions,
                fields = if (storedFields == parsedFields) parsedFields else parsedFields,
                enabled = o.optBoolean("enabled", true),
                order = o.optInt("order", i),
                createdAt = o.optLong("createdAt", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
            )
        }
        out.sortedBy { it.order }
    }.getOrDefault(emptyList())

    private fun persistLocked(target: File, tasks: List<SavedTask>) {
        val arr = JSONArray()
        tasks.sortedBy { it.order }.forEach { t ->
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("title", t.title)
                    .put("instructions", t.instructions)
                    .put("fields", JSONArray(t.fields))
                    .put("enabled", t.enabled)
                    .put("order", t.order)
                    .put("createdAt", t.createdAt)
                    .put("updatedAt", t.updatedAt),
            )
        }
        val doc = JSONObject().put("tasks", arr).toString()
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(doc)
        if (!tmp.renameTo(target)) {
            target.writeText(doc)
            tmp.delete()
        }
    }

    /** Test/host hook: parse a document without touching disk. */
    fun parseForTest(raw: String?): List<SavedTask> = runCatching {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = JSONObject(raw).optJSONArray("tasks") ?: return emptyList()
        val out = ArrayList<SavedTask>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val instructions = o.optString("instructions")
            if (id.isBlank() || instructions.isBlank()) continue
            out += SavedTask(id, o.optString("title"), instructions, BlanksEngine.fields(instructions),
                o.optBoolean("enabled", true), o.optInt("order", i), o.optLong("createdAt", 0L), o.optLong("updatedAt", 0L))
        }
        out.sortedBy { it.order }
    }.getOrDefault(emptyList())
}
