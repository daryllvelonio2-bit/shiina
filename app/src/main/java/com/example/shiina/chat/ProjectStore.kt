package com.example.shiina.chat

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.example.shiina.core.chat.ProjectRecord
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Shiina's project store: the drawer projects — id, name, env vars,
 * createdAt — plus which conversations belong to each project, in one
 * app-private file (`projects/shiina-projects.json`, org.json like the
 * rest of the :app stores). The canonical record shape lives in :core
 * ([ProjectRecord] / `ProjectCodec`); this class owns the file, the lock
 * and the change notifications.
 *
 * Conversation membership is stored here, not on the conversation record:
 * removing a project moves its conversations back to ungrouped (they are
 * never deleted), and deleting a conversation removes its id from every
 * project. Writes are atomic (temp file + rename) on the single-thread
 * IO writer (IMP-013) — sealing + fsync never run on the caller thread;
 * only the synchronous [persistNow] flush (backup/restore, on IO) writes
 * inline, the same rule as `ConversationStore`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectStore private constructor(context: Context) {
    private val app = context.applicationContext
    private val file = File(File(app.filesDir, DIR), FILE)
    private val tmp = File(file.parentFile, "$FILE.tmp")
    private val main = Handler(Looper.getMainLooper())

    private val lock = Any()
    // IMP-133: see ConversationStore — the shared .tmp write is serialized
    // under [writeLock] with a monotonic [generation] stamped per persist.
    private val writeLock = Any()
    private var generation = 0L
    private var loaded = false
    private val projects = LinkedHashMap<String, ProjectRecord>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    // IMP-013: dedicated single-threaded IO writer
    // (Dispatchers.IO.limitedParallelism(1)) — see ConversationStore.
    // Keystore AES sealing + fsync run only on this writer, never on the
    // caller (Main drawer rename/create); rapid mutations coalesce into
    // one trailing write and superseded snapshots are dropped by the
    // [generation] guard under [writeLock].
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val persistPending = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Called on the main thread after every change that alters what the drawer lists. */
    fun observe(listener: () -> Unit) { listeners += listener }

    fun unobserve(listener: () -> Unit) { listeners -= listener }

    /** Every project, oldest first (creation order). */
    fun list(): List<ProjectRecord> = synchronized(lock) {
        ensureLoaded()
        projects.values.toList()
    }

    fun find(id: String?): ProjectRecord? = synchronized(lock) {
        ensureLoaded()
        id?.let { projects[it] }
    }

    /** Ids of the conversations in [projectId] (empty for an unknown project). */
    fun conversationIds(projectId: String): List<String> = find(projectId)?.conversationIds.orEmpty()

    /** The project [conversationId] belongs to, if any (a conversation is in at most one). */
    fun projectOf(conversationId: String): String? = synchronized(lock) {
        ensureLoaded()
        projects.values.firstOrNull { conversationId in it.conversationIds }?.id
    }

    /** Creates a project; a blank name is refused (returns null) and nothing is stored. */
    fun create(name: String, atMs: Long = System.currentTimeMillis()): ProjectRecord? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        val record = ProjectRecord(
            id = UUID.randomUUID().toString(), name = clean, createdAtMs = atMs,
        )
        mutate { it[record.id] = record; true }
        return record
    }

    /** False when nothing changed (no such project, blank name, same name). */
    fun rename(id: String, name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        return mutate { map ->
            val current = map[id] ?: return@mutate false
            if (current.name == clean) return@mutate false
            map[id] = current.copy(name = clean)
            true
        }
    }

    /** Replaces the project's env vars wholesale (the env dialog's saved map). */
    fun setEnv(id: String, env: Map<String, String>): Boolean = mutate { map ->
        val current = map[id] ?: return@mutate false
        if (current.env == env) return@mutate false
        map[id] = current.copy(env = env)
        true
    }

    /**
     * Deletes the project only. Its conversations move to ungrouped (they
     * stop belonging to any project and stay in the conversation store).
     */
    fun delete(id: String): Boolean = mutate { it.remove(id) != null }

    /** Puts [conversationId] in [projectId], taking it out of any other project first. */
    fun assign(conversationId: String, projectId: String?): Boolean = mutate { map ->
        var changed = false
        for ((pid, project) in map) {
            if (conversationId in project.conversationIds && pid != projectId) {
                map[pid] = project.copy(conversationIds = project.conversationIds - conversationId)
                changed = true
            }
        }
        if (projectId != null) {
            val target = map[projectId] ?: return@mutate changed
            if (conversationId !in target.conversationIds) {
                map[projectId] = target.copy(conversationIds = target.conversationIds + conversationId)
                changed = true
            }
        }
        changed
    }

    /** Drops [conversationId] from every project (after it is deleted). */
    fun unassign(conversationId: String) {
        mutate { map ->
            var changed = false
            for ((pid, project) in map) {
                if (conversationId in project.conversationIds) {
                    map[pid] = project.copy(conversationIds = project.conversationIds - conversationId)
                    changed = true
                }
            }
            changed
        }
    }

    private fun mutate(change: (LinkedHashMap<String, ProjectRecord>) -> Boolean): Boolean {
        val changed = synchronized(lock) {
            ensureLoaded()
            change(projects)
        }
        if (changed) {
            persistAsync()
            notifyChanged()
        }
        return changed
    }

    private fun notifyChanged() {
        main.post { for (listener in listeners) runCatching { listener() } }
    }

    /**
     * IMP-013: schedule at most one writer on the single-thread IO scope.
     * Rapid mutations while it runs only re-set [persistPending]; the
     * running writer loops and writes the newest snapshot (sealed on the
     * writer thread), so a burst costs one extra fsync, not one per
     * mutation. The flag is cleared before each write so a mutation
     * during the write re-arms the loop.
     */
    private fun persistAsync() {
        val first = persistPending.compareAndSet(false, true)
        if (!first) return
        ioScope.launch {
            while (persistPending.getAndSet(false)) {
                val snapshot = synchronized(lock) {
                    ensureLoaded()
                    generation++
                    projects.values.toList() to generation
                }
                val (snap, gen) = snapshot
                persistSealed(snap, gen)
            }
        }
    }

    /**
     * Writes the whole file now, synchronously on the caller (the
     * backup/restore flush on IO; turn mutations go through
     * [persistAsync]). Failures are swallowed: the in-memory copy stays
     * authoritative for this process.
     */
    fun persistNow() {
        val snapshot = synchronized(lock) {
            ensureLoaded()
            generation++
            projects.values.toList() to generation
        }
        val (snap, gen) = snapshot
        persistSealed(snap, gen)
    }

    /**
     * IMP-133 + IMP-013: seal, then the temp write + fsync rename run
     * under [writeLock] so racing persists never share the .tmp file;
     * re-check [generation] inside the lock so a snapshot superseded by
     * a newer persist is dropped instead of overwriting the newest
     * bytes. Sealing happens before the lock (it is the long Keystore
     * step, on the writer thread for async writes).
     */
    private fun persistSealed(snap: List<ProjectRecord>, gen: Long) {
        val sealed = encodeSealed(snap, KeystoreKeyCipher(DEFAULT_KEY_ALIAS)) ?: return
        synchronized(writeLock) {
            if (gen < generation) return
            runCatching {
                file.parentFile?.mkdirs()
                AtomicFiles.write(file, sealed.toByteArray(Charsets.UTF_8), durable = true, temp = tmp)
            }
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = runCatching { file.readText() }.getOrNull() ?: return
        val decoded = decode(raw, KeystoreKeyCipher(DEFAULT_KEY_ALIAS))
        for (record in decoded) projects[record.id] = record
        // IMP-133: a non-blank file that decoded to nothing is corrupt —
        // quarantine it before the next persist overwrites it empty. A
        // file that still parses as the store document but lists zero
        // projects is a legitimately empty store, not corruption.
        if (decoded.isEmpty() && raw.isNotBlank() && !looksLikeEmptyStore(raw)) quarantineUnreadable()
    }

    /** True when [raw] still parses as the store document with an empty
     *  `projects` array (a legitimately emptied store) as opposed to
     *  bytes that never were one. */
    private fun looksLikeEmptyStore(raw: String): Boolean {
        val arr = runCatching { JSONObject(raw.trim()).optJSONArray("projects") }.getOrNull() ?: return false
        return arr.length() == 0
    }

    /** Best-effort copy of an undecodable projects file beside the live
     *  one. Never throws. */
    private fun quarantineUnreadable() {
        runCatching {
            if (!file.isFile) return
            val dest = File(file.parentFile, "$FILE.corrupt-${System.currentTimeMillis()}")
            if (!dest.exists()) file.copyTo(dest, overwrite = false)
        }
    }

    companion object {
        private const val DIR = "projects"
        private const val FILE = "shiina-projects.json"

        @Volatile private var instance: ProjectStore? = null

        /** The process-wide store. */
        fun of(context: Context): ProjectStore =
            instance ?: synchronized(this) {
                instance ?: ProjectStore(context).also { instance = it }
            }

        internal fun encode(list: List<ProjectRecord>): String {
            val arr = JSONArray()
            for (p in list) {
                val env = JSONObject()
                for ((k, v) in p.env) env.put(k, v)
                val ids = JSONArray()
                for (id in p.conversationIds) ids.put(id)
                arr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("createdAtMs", p.createdAtMs)
                        .put("env", env)
                        .put("conversationIds", ids),
                )
            }
            return JSONObject().put("projects", arr).toString()
        }

        internal fun decode(raw: String): List<ProjectRecord> {
            val root = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("projects") ?: return emptyList()
            val out = mutableListOf<ProjectRecord>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isEmpty()) continue
                val envObj = o.optJSONObject("env")
                val env = LinkedHashMap<String, String>()
                if (envObj != null) {
                    val keys = envObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        env[k] = envObj.optString(k)
                    }
                }
                val idsArr = o.optJSONArray("conversationIds")
                val ids = mutableListOf<String>()
                if (idsArr != null) for (j in 0 until idsArr.length()) idsArr.optString(j).takeIf { it.isNotEmpty() }?.let { ids += it }
                out += ProjectRecord(
                    id = id,
                    name = o.optString("name"),
                    createdAtMs = o.optLong("createdAtMs", 0L),
                    env = env,
                    conversationIds = ids,
                )
            }
            return out
        }

        /** P236: like [encode] but every env value sealed; null when any seal fails (fail-closed: caller writes nothing). */
        internal fun encodeSealed(list: List<ProjectRecord>, cipher: KeyCipher): String? {
            val arr = JSONArray()
            for (p in list) {
                val env = JSONObject()
                for ((k, v) in p.env) {
                    val sealed = runCatching { SecretEnvelope.sealText(cipher, v) }.getOrNull() ?: return null
                    env.put(k, sealed)
                }
                val ids = JSONArray()
                for (id in p.conversationIds) ids.put(id)
                arr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("createdAtMs", p.createdAtMs)
                        .put("envSealed", env)
                        .put("conversationIds", ids),
                )
            }
            return JSONObject().put("projects", arr).toString()
        }

        /** Sealed-wins decode: `envSealed` values opened with [cipher]; legacy plaintext `env` read once when no sealed field exists (next persist reseals and drops it). */
        internal fun decode(raw: String, cipher: KeyCipher): List<ProjectRecord> {
            val root = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return emptyList()
            val arr = root.optJSONArray("projects") ?: return emptyList()
            val out = mutableListOf<ProjectRecord>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isEmpty()) continue
                val env = LinkedHashMap<String, String>()
                val sealedObj = o.optJSONObject("envSealed")
                val envObj = o.optJSONObject("env")
                if (sealedObj != null) {
                    val keys = sealedObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        env[k] = SecretEnvelope.openText(cipher, sealedObj.optString(k)) ?: ""
                    }
                } else if (envObj != null) {
                    val keys = envObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        env[k] = envObj.optString(k)
                    }
                }
                val idsArr = o.optJSONArray("conversationIds")
                val ids = mutableListOf<String>()
                if (idsArr != null) for (j in 0 until idsArr.length()) idsArr.optString(j).takeIf { it.isNotEmpty() }?.let { ids += it }
                out += ProjectRecord(
                    id = id,
                    name = o.optString("name"),
                    createdAtMs = o.optLong("createdAtMs", 0L),
                    env = env,
                    conversationIds = ids,
                )
            }
            return out
        }
    }
}
