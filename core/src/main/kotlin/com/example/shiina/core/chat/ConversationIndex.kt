package com.example.shiina.core.chat

import com.example.shiina.core.agent.AttachmentLines
import com.example.shiina.core.agent.Turn

/**
 * The drawer's conversation bookkeeping — create, rename, archive, pin,
 * delete, append a turn, auto-name from the first user message, and search
 * over titles and message text. In memory and Android-free; `ConversationStore`
 * in :app owns the file, the locking and the change notifications.
 */
class ConversationIndex(initial: List<ConversationRecord> = emptyList()) {
    private val records = LinkedHashMap<String, ConversationRecord>()

    init {
        for (r in initial) records[r.id] = r
    }

    /** Drawer order: pinned first, then most recently changed. */
    fun list(): List<ConversationRecord> = order(records.values)

    /** Every conversation in insertion order (what the file keeps). */
    fun all(): List<ConversationRecord> = records.values.toList()

    fun find(id: String?): ConversationRecord? = id?.let { records[it] }

    fun create(id: String, title: String = ChatTitles.NEW_TITLE, atMs: Long): ConversationRecord {
        val record = ConversationRecord(id = id, title = title, createdAtMs = atMs, updatedAtMs = atMs)
        records[id] = record
        return record
    }

    /** False when nothing changed (no such conversation, blank name, same name). */
    fun rename(id: String, title: String): Boolean {
        val current = records[id] ?: return false
        val name = title.trim()
        if (name.isEmpty() || name == current.title) return false
        records[id] = current.copy(title = name)
        return true
    }

    fun delete(id: String): Boolean = records.remove(id) != null

    fun setArchived(id: String, archived: Boolean): Boolean = update(id) { it.copy(archived = archived) }

    fun setPinned(id: String, pinned: Boolean): Boolean = update(id) { it.copy(pinned = pinned) }

    fun turns(id: String?): List<Turn> = find(id)?.turns.orEmpty()

    /**
     * One more turn on [id]: appends it, moves the conversation's stamp to the
     * turn's own time (never backwards), and names it from that turn when it
     * is still unnamed.
     */
    fun appendTurn(id: String, turn: Turn, nowMs: Long): Boolean {
        val current = records[id] ?: return false
        records[id] = current.copy(
            title = namedFor(current.title, turn),
            updatedAtMs = maxOf(current.updatedAtMs, turn.atMs ?: nowMs),
            turns = current.turns + turn,
        )
        return true
    }

    /** Replaces one stored turn in place (memory notes are attached after the run). */
    fun replaceTurn(id: String, at: Int, turn: Turn): Boolean {
        val current = records[id] ?: return false
        if (at !in current.turns.indices) return false
        records[id] = current.copy(turns = current.turns.mapIndexed { i, t -> if (i == at) turn else t })
        return true
    }

    /** Names the conversation from its first user message; false when it is already named. */
    fun updateTitle(id: String): Boolean {
        val current = records[id] ?: return false
        val auto = ChatTitles.autoTitle(AttachmentLines.words(current.turns.firstOrNull { it.userText.isNotBlank() }?.userText.orEmpty()))
        if (auto.isEmpty() || auto == current.title) return false
        records[id] = current.copy(title = auto)
        return true
    }

    /** [query] against titles and message text (user words and answers); blank returns every row. */
    fun search(query: String): List<ConversationRecord> {
        val q = query.trim()
        if (q.isEmpty()) return list()
        return order(records.values.filter { matches(it, q) })
    }

    private fun update(id: String, change: (ConversationRecord) -> ConversationRecord): Boolean {
        val current = records[id] ?: return false
        val next = change(current)
        if (next == current) return false
        records[id] = next
        return true
    }

    private fun namedFor(title: String, turn: Turn): String {
        if (title.isNotBlank() && title != ChatTitles.NEW_TITLE) return title
        // Attachment: lines are storage, not words: an image-only first message
        // names nothing (the "New chat" title stands) instead of its file path.
        return ChatTitles.autoTitle(AttachmentLines.words(turn.userText)).ifBlank { title }
    }

    companion object {
        /** Pinned first, then newest change; stable for equal stamps. */
        fun order(records: Collection<ConversationRecord>): List<ConversationRecord> =
            records.sortedWith(
                compareByDescending<ConversationRecord> { it.pinned }
                    .thenByDescending { it.updatedAtMs }
                    .thenByDescending { it.createdAtMs },
            )

        fun matches(record: ConversationRecord, query: String): Boolean =
            record.title.contains(query, ignoreCase = true) ||
                record.turns.any {
                    it.userText.contains(query, ignoreCase = true) || it.outcome.contains(query, ignoreCase = true)
                }
    }
}
