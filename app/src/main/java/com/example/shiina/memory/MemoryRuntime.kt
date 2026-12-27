package com.example.shiina.memory

import android.content.Context
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemoryNote
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.core.learn.memory.MemoryStore
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.ProfileStore
import com.example.shiina.core.learn.memory.TaskMemoryStore
import com.example.shiina.core.learn.skills.SkillNote
import com.example.shiina.settings.KeystoreKeyCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** A notice shown under the result card after a run ends; attached to that Q&A by run id. */
data class RunNotes(
    val conversationId: String,
    val runId: String,
    val memoryNotes: List<MemoryNote> = emptyList(),
    val usedMemory: List<String> = emptyList(),
    val skillNotes: List<SkillNote> = emptyList(),
)

/**
 * A request to open "Memory & Skills" (P150, following Shiina's `MemoryOpen`): [draftId] is the ID of the skill draft to view;
 * [import] is a skill file shared by the system; on arrival the import page opens to preview it (see `skills/SkillImportScreen.kt`
 * 's `SkillImportRequest`). Written by the host, cleared after the skills page consumes it.
 */
data class MemoryOpen(val draftId: String? = null, val import: com.example.shiina.skills.SkillImportRequest? = null)

/** P150 counts derived from the real core memory store's items. */
data class MemoryCounts(
    val total: Int,
    /** Items waiting for the user's approval (`MemoryStatus.pending`, procedures only). */
    val pending: Int,
    val active: Int,
    val pinned: Int,
    val byKind: Map<MemoryKind, Int>,
)

/** Pure P150 count derivation over a store item list (no store access). */
fun memoryCountsOf(items: List<MemoryItem>): MemoryCounts = MemoryCounts(
    total = items.size,
    pending = items.count { it.status == MemoryStatus.pending },
    active = items.count { it.status == MemoryStatus.active },
    pinned = items.count { it.pinned },
    byKind = MemoryKind.entries.associateWith { kind -> items.count { it.kind == kind } },
)

/** P150: skill files shared into the app and queued for the import preview. */
fun pendingImportRequestCount(open: MemoryOpen?): Int = if (open?.import != null) 1 else 0

/**
 * Memory storage, toggles, and result-card notices. One instance per process, obtained via [MemoryRuntime.of]: parallel tasks share the same [MemoryStore],
 * writes are serialized by its own lock. First access to [store]/[profile]/[taskMemory] reads and decrypts from disk, so do not call them on the main thread.
 */
class MemoryRuntime(context: Context) {
    private val app = context.applicationContext

    private var file: EncryptedMemoryFile? = null
    private var storeDb: MemoryStoreDb? = null
    private var persistence: SqliteMemoryPersistence? = null
    private var store: MemoryStore? = null
    private var profile: ProfileStore? = null
    private var taskMemoryFile: TaskMemoryFile? = null
    private var taskMemory: TaskMemoryStore? = null

    /** Post-task learning runs here: it is not cancelled when the service exits. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _notes = MutableStateFlow<Map<String, RunNotes>>(emptyMap())
    /** Run id -> notice; the UI displays it under the result card accordingly. */
    val notes: StateFlow<Map<String, RunNotes>> = _notes.asStateFlow()

    private val _open = MutableStateFlow<MemoryOpen?>(null)
    /** A pending request to open the skills page (P150); it clears itself once the page opens, and can still be handled when the UI returns. */
    val openRequest: StateFlow<MemoryOpen?> = _open.asStateFlow()

    fun requestOpen(o: MemoryOpen?) { _open.value = o }

    fun publish(n: RunNotes) = _notes.update { it + (n.runId to n) }

    private val _items = MutableStateFlow<List<MemoryItem>>(emptyList())

    @Volatile private var itemsStarted = false

    /**
     * IMP-023: warm the DB-backed stores in the background once per process.
     * Construction itself reads nothing ([of] only stores the app context);
     * the expensive part is first access — [storeDb] opens SQLite (schema,
     * FTS rebuild, index reload via [MemoryStoreDb]'s init) and [store] then
     * loads Global rows (legacy migration included). That must not run on
     * the Main thread at app/chat startup, so [ShiinaApplication] calls this
     * from its deferred IO block and the chat-drawer host calls it when the
     * drawer first composes. [storeDb]/[store]/[taskMemory]/[items] stay
     * synchronous + `@Synchronized` for callers already on IO (run prep,
     * backup export, memory screens): a concurrent Main-thread warm-up and
     * IO caller race only into the same synchronized lazy init, never two
     * DB opens. Idempotent; a second call is a no-op. Failures are swallowed
     * here — the next real caller retries the same lazy init and surfaces
     * its own error.
     */
    @Volatile private var dbWarmStarted = false

    fun ensureDbWarm(): Boolean {
        if (dbWarmStarted) return false
        synchronized(this) {
            if (dbWarmStarted) return false
            dbWarmStarted = true
        }
        scope.launch(Dispatchers.IO) {
            runCatching { storeDb(); store(); taskMemory() }
        }
        return true
    }

    /**
     * Memory entries; result cards fetch notice text from it on demand. First access reads and decrypts from disk in the background, and it is empty until then;
     * afterwards it follows the store.All callers share one flow with one store collector:
     * previously every call minted a fresh flow and a fresh collector
     * coroutine (the screens call this during composition).
     */
    fun items(): StateFlow<List<MemoryItem>> {
        if (!itemsStarted) {
            synchronized(this) {
                if (!itemsStarted) {
                    itemsStarted = true
                    scope.launch(Dispatchers.IO) {
                        runCatching { store().items.collect { _items.value = it } }
                    }
                }
            }
        }
        return _items.asStateFlow()
    }

    @Synchronized fun file(): EncryptedMemoryFile =
        file ?: EncryptedMemoryFile(app.filesDir, KeystoreKeyCipher(KEY_ALIAS), System::currentTimeMillis).also { file = it }

    /** The SQLite store (P2): disk truth, metadata index in RAM. */
    @Synchronized fun storeDb(): MemoryStoreDb =
        storeDb ?: MemoryStoreDb(AndroidMemoryDb(app), System::currentTimeMillis).also { storeDb = it }

    /** The SQLite persistence backend (P2: legacy blob -> SQLite migration on first load). */
    @Synchronized fun persistence(): SqliteMemoryPersistence = persistence ?: SqliteMemoryPersistence(storeDb(), System::currentTimeMillis).also {
        it.legacyMemoryItems = { runCatching { file().load() }.getOrDefault(emptyList()) }
        it.legacyProfileLines = { profileLinesOf(runCatching { profile()?.snapshot().orEmpty() }.getOrDefault(emptyList())) }
        persistence = it
    }

    /** The store every caller uses: same API as before P2, disk truth now SQLite. */
    @Synchronized fun store(): MemoryStore =
        store ?: MemoryStore(
            persistence(), System::currentTimeMillis, { UUID.randomUUID().toString() },
        ).also { store = it }

    @Synchronized fun profile(): ProfileStore =
        profile ?: ProfileStore(FileProfileBackend(File(app.filesDir, "memory/profile.bin"), KeystoreKeyCipher(KEY_ALIAS)), ids = { UUID.randomUUID().toString() }).also { profile = it }

    @Synchronized fun taskMemoryFile(): TaskMemoryFile =
        taskMemoryFile ?: TaskMemoryFile(app.filesDir, KeystoreKeyCipher(KEY_ALIAS), System::currentTimeMillis).also { taskMemoryFile = it }

    @Synchronized fun taskMemory(): TaskMemoryStore =
        taskMemory ?: TaskMemoryStore(taskMemoryFile(), System::currentTimeMillis, { UUID.randomUUID().toString() }).also { taskMemory = it }

    /**
     * IMP-126: drop every cached in-memory memory store so the next access
     * re-reads the just-restored sealed files (a restored `memory.db` /
     * `profile.bin` / `task_memory.bin` would otherwise be overwritten by
     * the next persist from the stale RAM copy). Profile and task-memory
     * caches are rebuilt eagerly so their StateFlows carry restored rows;
     * the SQLite store is rebuilt over the restored DB the same way
     * [wipeAll] rebuilds it over an emptied one. Call off the main thread:
     * the rebuilds read/decrypt from disk.
     */
    @Synchronized fun reloadStoresForRestore() {
        storeDb = null
        persistence = null
        store = null
        profile = null
        taskMemory = null
        taskMemoryFile = null
        _items.value = emptyList()
        runCatching { store() }
        runCatching { profile() }
        runCatching { taskMemory() }
    }

    /**
     * "Clear all": delete memory, the corrupt file set aside, and task summaries; also remove memory notices from the conversation.
     * The caller runs this on a background thread (first access reads from disk).
     */
    @Synchronized fun wipeAll() {
        storeDb().clearAll()
        // Only the legacy memory blobs are removed — NOT the whole memory/
        // dir: profile.bin and memory.db live there too, and deleting the
        // DB out from under SQLite corrupts the open handle.
        file().wipe()
        profile().clearAll()
        taskMemory().clearAll()
        taskMemoryFile().wipe()
        stripMemory(null)
        // IMP-151: clear the live store instead of replacing it — the UI
        // collector captured THIS store's items flow, so swapping the
        // instance left the page showing pre-clear rows. clearAll() writes
        // the empty list through SqliteMemoryPersistence (Global is already
        // empty after storeDb().clearAll(), so save() is a no-op rewrite)
        // and publishes emptyList() to every existing collector.
        runCatching { store().clearAll() }
        _items.value = emptyList()
    }

    /** These memories were deleted ([ids] null = all): result cards no longer mention them. */
    fun stripMemory(ids: Set<String>?) {
        fun keep(id: String) = ids != null && id !in ids
        _notes.update { m -> m.mapValues { (_, n) -> n.copy(memoryNotes = n.memoryNotes.filter { keep(it.memoryId) }, usedMemory = n.usedMemory.filter(::keep)) } }
    }

    companion object {
        /**
         * Key alias shared by memory, profile, and task summaries (A43): an AES-256-GCM key in the keystore that never leaves this device,
         * so these files are also excluded from cloud backup. The alias is reused from when the old ciphertext was written, so old files can still be decrypted.
         */
        const val KEY_ALIAS = "shiina-memory"

        private val instances = mutableMapOf<Context, MemoryRuntime>()

        /**
         * The per-process instance (a singleton by applicationContext). Shiina's Application implements no Owner interface,
         * so the runtime registers itself here. Construction itself does not read disk, but first access to [store]/[profile]/[taskMemory] reads and decrypts (IO),
         * so do not call those methods on the main thread for the first time.
         */
        fun of(context: Context): MemoryRuntime {
            val appContext = context.applicationContext
            return synchronized(instances) {
                instances.getOrPut(appContext) { MemoryRuntime(appContext) }
            }
        }
    }
}
