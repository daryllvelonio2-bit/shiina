package com.example.shiina.core.learn.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One change; [undoToken] passed to [MemoryStore.undo] restores the state before the change. */
sealed interface Change {
    val undoToken: String

    data class Added(val item: MemoryItem, override val undoToken: String) : Change
    data class Updated(val item: MemoryItem, val before: MemoryItem, override val undoToken: String) : Change
    data class Forgot(val before: MemoryItem, override val undoToken: String) : Change
}

/** Whole-file read/write; encrypted storage is implemented in the app layer. */
interface MemoryPersistence {
    fun load(): List<MemoryItem>
    fun save(items: List<MemoryItem>)
}

/** [code]: `sensitive` (only automatic extraction that the user did not ask to remember touches this) | `too_long` | `memory_full` | `not_found` | `duplicate_id` | `unavailable` (the memory file cannot currently be read). */
class MemoryRejected(val code: String) : Exception(code)

/**
 * The only write entry point for memory. All write methods share one lock: writes from parallel tasks are serialised.
 * Writes the user did not ask for (automatic extraction) pass [SensitiveFilter] before being stored; what the user personally asked to remember or change ([userAsked]) is stored as-is -- the user's request is itself the basis.
 * Every change is written to disk in full; undo tokens keep only the most recent [UNDO_KEEP] in memory.
 */
class MemoryStore(
    private val persistence: MemoryPersistence,
    val clock: () -> Long,
    private val ids: () -> String,
    val limit: Int = 500,
    /**
     * When the user asks Shiina to remember something whose content contains specific values the user never said: false (the default) rejects it; true stores it, with the source recorded as `inferred`
     * (see [MemorySource]). Controlled by the switch in "Memory and skills", read fresh on every save.
     */
    val inferenceAllowed: () -> Boolean = { false },
) {
    private val lock = Any()
    // When the file cannot be read (the keystore is temporarily unavailable), treat it as empty for use but never write: writing would overwrite the real memory file with an empty table
    @Volatile private var loaded = false
    private val _items = MutableStateFlow(tryLoad() ?: emptyList())
    val items: StateFlow<List<MemoryItem>> = _items.asStateFlow()

    /** Whether the memory file was read this time; when false, writes are refused (`unavailable`) and [reloadIfNeeded] retries next time. */
    val available: Boolean get() = loaded

    /** If it was not read before, read it again (called at the start of each task and before each write); returns true when read. */
    fun reloadIfNeeded(): Boolean = synchronized(lock) {
        if (loaded) return true
        val got = tryLoad() ?: return false
        _items.value = got
        true
    }

    // Procedures (the user personally asked for "always do it this way") no longer wait for approval: ones previously stored as pending are treated as active on read
    private fun tryLoad(): List<MemoryItem>? = try {
        persistence.load().map { if (it.status == MemoryStatus.pending) it.copy(status = MemoryStatus.active) else it }.also { loaded = true }
    } catch (e: Exception) {
        null
    }

    // Insertion order is oldest-to-newest; when over capacity, drop the oldest
    private val undos = LinkedHashMap<String, Change>()

    fun add(kind: MemoryKind, content: String, keywords: List<String>, source: MemorySource, userAsked: Boolean = false): Result<Change.Added> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val text = clean(content)
        val kws = cleanKeywords(keywords)
        check(text, kws, source, userAsked)?.let { return Result.failure(it) }
        if (_items.value.size >= limit) return Result.failure(MemoryRejected("memory_full"))
        val now = clock()
        val id = ids()
        if (_items.value.any { it.id == id }) return Result.failure(MemoryRejected("duplicate_id"))
        val item = MemoryItem(
            id = id, kind = kind, content = text, keywords = kws, source = source,
            status = MemoryStatus.active,
            createdAt = now, updatedAt = now,
        )
        commit(_items.value + item)
        Result.success(remember { Change.Added(item, it) })
    }

    /**
     * When [keywords]/[source] are null the original value is kept; when the content changes, [MemoryItem.replaces] records what it was before. [userAsked] is as in [add].
     */
    fun update(id: String, content: String, keywords: List<String>?, source: MemorySource?, userAsked: Boolean = false): Result<Change.Updated> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val matches = _items.value.filter { it.id == id }
        if (matches.size > 1) return Result.failure(MemoryRejected("duplicate_id"))
        val before = matches.singleOrNull() ?: return Result.failure(MemoryRejected("not_found"))
        val text = clean(content)
        val kws = keywords?.let(::cleanKeywords) ?: before.keywords
        val src = source ?: before.source
        check(text, kws, src, userAsked)?.let { return Result.failure(it) }
        val item = before.copy(
            content = text, keywords = kws, source = src, updatedAt = clock(),
            // If edited again while still pending, replaces is still the last approved version (null for a brand-new entry): "do not" returns only to the approved content
            replaces = when {
                before.status == MemoryStatus.pending -> before.replaces
                text != before.content -> before.content
                else -> before.replaces
            },
        )
        commit(_items.value.map { if (it.id == id) item else it })
        Result.success(remember { Change.Updated(item, before, it) })
    }

    fun forget(id: String): Result<Change.Forgot> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val matches = _items.value.filter { it.id == id }
        if (matches.size > 1) return Result.failure(MemoryRejected("duplicate_id"))
        val before = matches.singleOrNull() ?: return Result.failure(MemoryRejected("not_found"))
        commit(_items.value.filter { it.id != id })
        Result.success(remember { Change.Forgot(before, it) })
    }

    /**
     * An unknown, expired or already-used token -> false. Undo only happens while the entry is still as this change left it (changed or forgotten since -> false),
     * so later changes are not wiped along with it; for an addition the same applies: if the entry was changed after being added, it is not deleted wholesale. A failed write throws, and the token is kept for a retry.
     */
    fun undo(token: String): Boolean = synchronized(lock) {
        val change = undos[token] ?: return false
        val cur = _items.value
        val next = when (change) {
            is Change.Added -> {
                // If changed again after being added (approved, then edited by the model into pending, or edited in settings), do not delete: deleting would wipe those changes
                // together with the originally approved procedure; only the same fields as for [Change.Updated] are checked
                val now = cur.find { it.id == change.item.id }
                if (now != null && (now.content != change.item.content || now.keywords != change.item.keywords || now.source != change.item.source)) return false
                cur.filter { it.id != change.item.id }
            }
            is Change.Updated -> {
                // Only the fields this change touched are checked; later use counts and pinning do not count as "changed again", and are preserved on restore
                val now = cur.find { it.id == change.item.id }
                if (now == null || now.content != change.item.content || now.keywords != change.item.keywords || now.source != change.item.source) return false
                val restored = change.before.copy(useCount = now.useCount, lastUsedAt = now.lastUsedAt, pinned = now.pinned)
                cur.map { if (it.id == restored.id) restored else it }
            }
            is Change.Forgot -> cur.filter { it.id != change.before.id } + change.before
        }
        commit(next)
        undos.remove(token)
        true
    }

    fun setPinned(id: String, pinned: Boolean): Unit = synchronized(lock) {
        if (!loaded) return
        val cur = _items.value
        if (cur.none { it.id == id }) return
        commit(cur.map { if (it.id == id) it.copy(pinned = pinned) else it })
    }

    fun markUsed(ids: List<String>): Unit = synchronized(lock) {
        if (ids.isEmpty() || !loaded) return
        val set = ids.toSet()
        val now = clock()
        commit(_items.value.map { if (it.id in set) it.copy(useCount = it.useCount + 1, lastUsedAt = now) else it })
    }

    /** The user wants everything cleared: an unreadable original file is overwritten with an empty table too -- that is exactly what the user asked for. */
    fun clearAll(): Unit = synchronized(lock) {
        undos.clear()
        loaded = true
        commit(emptyList())
    }

    private fun check(content: String, keywords: List<String>, source: MemorySource, userAsked: Boolean): MemoryRejected? {
        if (content.isEmpty() || content.length > MAX_CONTENT) return MemoryRejected("too_long")
        if (userAsked) return null
        val texts = listOf(content) + keywords + listOfNotNull(source.quote)
        if (texts.any { SensitiveFilter.hit(it) != null }) return MemoryRejected("sensitive")
        return null
    }

    private fun cleanKeywords(keywords: List<String>) =
        keywords.map(::clean).filter { it.isNotEmpty() }.distinct().take(MAX_KEYWORDS)

    private fun commit(next: List<MemoryItem>) {
        // Fallback: no write may ever happen before the original file was read
        check(loaded) { "memory not loaded" }
        persistence.save(next)
        _items.value = next
    }

    private fun <C : Change> remember(make: (String) -> C): C {
        val change = make(ids())
        undos[change.undoToken] = change
        while (undos.size > UNDO_KEEP) undos.remove(undos.keys.first())
        return change
    }

    companion object {
        const val MAX_CONTENT = 200
        const val MAX_KEYWORDS = 8
        const val UNDO_KEEP = 50
        private val WHITESPACE = Regex("\\s+")

        // Newlines and runs of whitespace are collapsed to one space: the memory block numbers lines, so content must not contain newlines
        private fun clean(content: String) = WHITESPACE.replace(content.trim(), " ")

        /** The character count in the input box is counted as stored ([clean] applied), so it matches what can actually be stored. */
        fun storedLength(content: String): Int = clean(content).length
    }
}
