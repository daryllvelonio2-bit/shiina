package com.example.shiina.chat

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.chat.ChatTitles
import com.example.shiina.core.chat.ConversationCodec
import com.example.shiina.core.chat.ConversationFile
import com.example.shiina.core.chat.ConversationIndex
import com.example.shiina.core.chat.ConversationRecord
import com.example.shiina.core.learn.memory.MemoryNote
import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Shiina's conversation store: every conversation the drawer lists — id, title,
 * createdAt, updatedAt, archived, pinned — together with the turns each one
 * holds, in one app-private file (`conversations/shiina-chat.json`).
 *
 * The pure half lives in :core ([ConversationIndex] bookkeeping,
 * [ConversationCodec] file format, [ChatTitles] naming/times); this class owns
 * the file, the lock, the change notifications and the process-wide instance
 * the drawer and the chat state share, so both read the same loaded index.
 * Writes are atomic (temp file + rename) and happen on the single-thread
 * IO writer (IMP-013); reads hit memory.
 * Nothing is seeded here — a fresh install has no conversations at all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationStore private constructor(context: Context) {
    private val app = context.applicationContext
    private val file = File(File(app.filesDir, DIR), FILE)
    private val tmp = File(file.parentFile, "$FILE.tmp")
    private val main = Handler(Looper.getMainLooper())

    private val lock = Any()
    // IMP-133: serialize the .tmp write + atomic rename so two concurrent
    // persistNow() calls cannot interleave on the shared temp file (the
    // snapshot under [lock] alone left the write itself racy). [generation]
    // is bumped under [lock] on every persist; under [writeLock] a snapshot
    // whose generation is no longer the latest is dropped instead of
    // overwriting the newest bytes (IMP-013 stale-write guard).
    private val writeLock = Any()
    private var generation = 0L
    private var loaded = false
    private var index = ConversationIndex()
    private var lastOpenedId: String? = null
    // IMP-025: cached drawer list snapshot. Rebuilt lazily after any
    // mutation under [lock]; drawer opens re-read no file IO and reuse
    // this same list instance until the store changes.
    private var cachedList: List<ConversationRecord>? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    // IMP-013: dedicated single-threaded IO writer
    // (Dispatchers.IO.limitedParallelism(1)). persistAsync() never encodes,
    // fsyncs, or (for projects) seals on the caller's thread — rename/pin/
    // switch on Main only flips [persistPending] and launches at most one
    // writer. If mutations land while a write is in flight the writer loops
    // and writes the newest snapshot instead of queueing one fsync per
    // mutation (coalescing); a snapshot already superseded by a newer
    // persistNow() never overwrites it ([generation] guard under
    // [writeLock]).
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val persistPending = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Called on the main thread after every change that alters what the drawer lists. */
    fun observe(listener: () -> Unit) { listeners += listener }

    fun unobserve(listener: () -> Unit) { listeners -= listener }

    /** Reads the file once, then answers from memory. Call off the main thread the first time. */
    fun load(): List<ConversationRecord> = synchronized(lock) {
        ensureLoaded()
        cachedListSnapshotLocked()
    }

    /** Drawer rows: pinned first, then newest change. Cached (IMP-025):
     *  repeated drawer opens return the same snapshot until a mutation
     *  invalidates it — no file IO after the first load. */
    fun list(): List<ConversationRecord> = load()

    private fun cachedListSnapshotLocked(): List<ConversationRecord> {
        cachedList?.let { return it }
        return index.list().also { cachedList = it }
    }

    private fun invalidateListCacheLocked() {
        cachedList = null
    }

    /**
     * Drops the in-memory index and re-reads the on-disk file. Used after a
     * backup restore replaced the file underneath us, so the next persist
     * writes the restored data instead of overwriting it.
     */
    fun reloadFromDiskForRestore() {
        synchronized(lock) {
            loaded = false
            index = ConversationIndex()
            lastOpenedId = null
            cachedList = null
            ensureLoaded()
        }
        notifyChanged()
    }

    fun find(id: String?): ConversationRecord? = synchronized(lock) {
        ensureLoaded()
        index.find(id)
    }

    fun turns(id: String?): List<Turn> = synchronized(lock) {
        ensureLoaded()
        index.turns(id)
    }

    /** The conversation the page was last in, so a restart opens it again (null before the first one). */
    fun lastOpened(): String? = synchronized(lock) {
        ensureLoaded()
        lastOpenedId
    }

    fun rememberOpened(id: String?) {
        val changed = synchronized(lock) {
            ensureLoaded()
            if (lastOpenedId == id) false else { lastOpenedId = id; true }
        }
        if (changed) persistAsync()
    }

    /** A new, empty conversation — the only thing that starts one with no turns. */
    fun create(title: String = ChatTitles.NEW_TITLE, atMs: Long = System.currentTimeMillis()): ConversationRecord {
        val record = synchronized(lock) {
            ensureLoaded()
            index.create(id = UUID.randomUUID().toString(), title = title, atMs = atMs).also {
                invalidateListCacheLocked()
            }
        }
        persistAsync()
        notifyChanged()
        return record
    }

    fun rename(id: String, title: String): Boolean = mutate { it.rename(id, title) }

    fun delete(id: String): Boolean {
        val deleted = mutate { it.delete(id) }
        // IMP-164/IMP-165: a deleted conversation's message pins and
        // alternative-branch index die with it, on every delete path
        // (drawer, worker page, branch undo) — clearing only in the drawer
        // let the worker-page delete orphan both.
        if (deleted) {
            ChatPins.forget(app, id)
            TurnAltStore.forget(app, id)
        }
        return deleted
    }

    fun setArchived(id: String, archived: Boolean): Boolean = mutate { it.setArchived(id, archived) }

    fun archive(id: String): Boolean = setArchived(id, true)

    fun unarchive(id: String): Boolean = setArchived(id, false)

    fun setPinned(id: String, pinned: Boolean): Boolean = mutate { it.setPinned(id, pinned) }

    fun pin(id: String): Boolean = setPinned(id, true)

    fun unpin(id: String): Boolean = setPinned(id, false)

    /**
     * One more stored turn on [id]: it moves the conversation's updatedAt to the
     * turn's own time and names the conversation from the first user message it
     * ever held (max [ChatTitles.MAX_TITLE] characters).
     */
    fun appendTurn(id: String, turn: Turn, nowMs: Long = System.currentTimeMillis()): Boolean =
        mutate { it.appendTurn(id, turn, nowMs) }

    /**
     * P86: import a whole conversation under a fixed [id] (the retired
     * personal-assistant history, see PersonalHistoryImport). False when
     * [id] already exists (never overwrites) or [turns] is empty. The new
     * row's created/updated stamps come from the turns themselves.
     */
    fun importConversation(id: String, turns: List<Turn>): Boolean {
        if (turns.isEmpty()) return false
        val changed = synchronized(lock) {
            ensureLoaded()
            if (index.find(id) != null) return@synchronized false
            val stamps = turns.mapNotNull { it.atMs }
            val createdAt = stamps.minOrNull() ?: System.currentTimeMillis()
            val title = ChatTitles
                .autoTitle(turns.firstOrNull { it.userText.isNotBlank() }?.userText.orEmpty())
                .ifBlank { ChatTitles.NEW_TITLE }
            index.create(id = id, title = title, atMs = createdAt)
            for (turn in turns) index.appendTurn(id, turn, turn.atMs ?: createdAt)
            invalidateListCacheLocked()
            true
        }
        if (changed) {
            persistAsync()
            notifyChanged()
        }
        return changed
    }

    /**
     * Removes the LAST stored turn of [id] matching [match] (P56 withdraw of a
     * still-queued optimistic bubble). False when nothing matches.
     * Core [ConversationIndex] has no removeTurn, so the store rebuilds the
     * record list without that turn and swaps the whole index (the same
     * whole-index swap ensureLoaded/importLegacy already do).
     */
    fun removeTurnAt(id: String, match: (Turn) -> Boolean): Boolean {
        val changed = synchronized(lock) {
            ensureLoaded()
            val record = index.find(id) ?: return@synchronized false
            val at = record.turns.indexOfLast(match)
            if (at < 0) return@synchronized false
            val rest = record.turns.toMutableList().apply { removeAt(at) }
            val kept = record.copy(turns = rest, updatedAtMs = rest.lastOrNull()?.atMs ?: record.updatedAtMs)
            val all = index.all().map { if (it.id == id) kept else it }
            index = ConversationIndex(all)
            invalidateListCacheLocked()
            true
        }
        if (changed) {
            persistAsync()
            notifyChanged()
        }
        return changed
    }

    /** Replaces one stored turn in place (post-run notes, IMP-165 in-place edit). */
    fun replaceTurn(id: String, at: Int, turn: Turn): Boolean = mutate { it.replaceTurn(id, at, turn) }

    /** Re-derives the title from the first user message (no-op once it is named). */
    fun updateTitle(id: String): Boolean = mutate { it.updateTitle(id) }

    /** Conversations whose title or message text contains [query]; blank returns every row. */
    fun search(query: String): List<ConversationRecord> = synchronized(lock) {
        ensureLoaded()
        index.search(query)
    }

    /** Attaches post-run memory notes to the report turn of [taskId] (Shiina: notes ride the stored turn). */
    fun updateNotes(taskId: String, notes: List<MemoryNote>) {
        mutate { index ->
            var target: Pair<String, Int>? = null
            for (record in index.all()) {
                val at = record.turns.indexOfLast { it.status == DeskTurn.REPORT_STATUS && taskId in it.deskTasks }
                if (at >= 0) target = record.id to at
            }
            val (id, at) = target ?: return@mutate false
            val turn = index.turns(id)[at]
            if (turn.memoryNotes == notes) return@mutate false
            index.replaceTurn(id, at, turn.copy(memoryNotes = notes))
        }
    }

    private fun mutate(change: (ConversationIndex) -> Boolean): Boolean {
        val changed = synchronized(lock) {
            ensureLoaded()
            val result = change(index)
            if (result) invalidateListCacheLocked()
            result
        }
        if (changed) {
            // IMP-013: never fsync on the caller (Main on rename/pin/switch).
            // The single-thread writer coalesces rapid mutations: a burst
            // while a write is in flight collapses into one trailing write
            // of the newest snapshot. Async loss on abrupt process death
            // matches the already-async create/rememberOpened paths; the
            // backup/restore flush stays synchronous via persistNow().
            persistAsync()
            notifyChanged()
        }
        return changed
    }

    private fun notifyChanged() {
        // Listeners touch Compose state, so they run on the main thread.
        main.post { for (listener in listeners) runCatching { listener() } }
    }

    /**
     * Writes the whole index now, synchronously on the caller. The backup/
     * restore flush calls this on IO; turn mutations go through
     * [persistAsync] and never reach here on the Main thread. Failures are
     * swallowed: the in-memory copy stays authoritative for this process.
     */
    fun persistNow() {
        val snapshot = synchronized(lock) {
            generation++
            ConversationFile(lastOpenedId = lastOpenedId, conversations = index.all()) to generation
        }
        val (fileSnapshot, gen) = snapshot
        persistSnapshot(fileSnapshot, gen)
    }

    /**
     * IMP-133 + IMP-013: the encode + temp write + fsync rename run under
     * [writeLock] so racing persists never share the .tmp file, and a
     * snapshot superseded by a newer [generation] is dropped instead of
     * overwriting the newest bytes (a writer snapshot taken before a
     * backup/restore [persistNow] must not land after it).
     */
    private fun persistSnapshot(fileSnapshot: ConversationFile, gen: Long) {
        synchronized(writeLock) {
            if (gen < generation) return
            runCatching {
                file.parentFile?.mkdirs()
                AtomicFiles.write(file, ConversationCodec.encode(fileSnapshot).toByteArray(Charsets.UTF_8), durable = true, temp = tmp)
            }.onFailure { DiagLog.warn(TAG, "persist failed (gen=$gen): ${it.message}") }
        }
    }

    /**
     * IMP-013: schedule at most one writer on the single-thread IO scope.
     * Rapid mutations while it runs only re-set [persistPending]; the
     * running writer loops and writes the newest snapshot, so a burst
     * costs one extra fsync, not one per mutation. The flag is cleared
     * before each write so a mutation during the write re-arms the loop.
     */
    private fun persistAsync() {
        val first = persistPending.compareAndSet(false, true)
        if (!first) return
        ioScope.launch {
            while (persistPending.getAndSet(false)) {
                val snapshot = synchronized(lock) {
                    generation++
                    ConversationFile(lastOpenedId = lastOpenedId, conversations = index.all()) to generation
                }
                val (fileSnapshot, gen) = snapshot
                persistSnapshot(fileSnapshot, gen)
            }
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = runCatching { file.readText() }.getOrNull() ?: return
        ConversationCodec.decode(raw)?.let { stored ->
            index = ConversationIndex(stored.conversations)
            lastOpenedId = stored.lastOpenedId?.takeIf { index.find(it) != null }
            return
        }
        // An older build kept one conversation as a bare array of turns. Keep
        // those real turns, give them the row they never had; invent nothing.
        val legacy = ConversationCodec.decodeLegacyTurns(raw)
        if (!legacy.isNullOrEmpty()) {
            importLegacy(legacy)
            return
        }
        // IMP-017/133: neither the current document nor the legacy array
        // decoded. A blank file (zero-created / truncated-to-empty) holds
        // nothing to recover — only quarantine non-blank bytes before any
        // later persist can overwrite them with an empty store, so a
        // truncated or foreign write is recoverable instead of silently lost.
        if (raw.isNotBlank()) quarantineUnreadable()
    }

    /** Best-effort copy of an undecodable store file beside the live one.
     *  Never throws; the in-memory empty index stays authoritative. */
    private fun quarantineUnreadable() {
        runCatching {
            if (!file.isFile) return
            val stamp = System.currentTimeMillis()
            val dest = File(file.parentFile, "$FILE.corrupt-$stamp")
            if (!dest.exists()) file.copyTo(dest, overwrite = false)
        }
    }

    private fun importLegacy(turns: List<Turn>) {
        val stamps = turns.mapNotNull { it.atMs }
        val at = stamps.maxOrNull() ?: file.lastModified()
        val title = ChatTitles
            .autoTitle(turns.firstOrNull { it.userText.isNotBlank() }?.userText.orEmpty())
            .ifBlank { ChatTitles.NEW_TITLE }
        val made = index.create(id = UUID.randomUUID().toString(), title = title, atMs = stamps.minOrNull() ?: at)
        for (turn in turns) index.appendTurn(made.id, turn, at)
        persistAsync()
    }

    companion object {
        private const val TAG = "ConversationStore"
        private const val DIR = "conversations"
        private const val FILE = "shiina-chat.json"

        @Volatile private var instance: ConversationStore? = null

        /** The process-wide store: the drawer and the chat state share one loaded index. */
        fun of(context: Context): ConversationStore =
            instance ?: synchronized(this) {
                instance ?: ConversationStore(context).also { instance = it }
            }
    }
}
