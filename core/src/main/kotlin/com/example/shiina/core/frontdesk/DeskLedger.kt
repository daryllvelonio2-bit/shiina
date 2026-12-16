package com.example.shiina.core.frontdesk

/** A task dispatched by the front desk: [words] is the user's original words at dispatch time, [at] is the dispatch time. */
data class DeskTaskEntry(val taskId: String, val title: String, val words: String, val at: Long)

/** Tasks the front desk has dispatched in this conversation, in dispatch order; used to prevent duplicate dispatch and to check task numbers. Thread-safe. */
class DeskLedger {
    private val entries = mutableListOf<DeskTaskEntry>()

    @Synchronized
    fun add(entry: DeskTaskEntry) {
        entries += entry
    }

    @Synchronized
    fun all(): List<DeskTaskEntry> = entries.toList()

    @Synchronized
    fun get(taskId: String): DeskTaskEntry? = entries.firstOrNull { it.taskId == taskId }

    /** The most recent task dispatched at or after [since] with the same verbatim wording (ignoring leading/trailing whitespace); null when there is none. */
    @Synchronized
    fun find(words: String, since: Long): DeskTaskEntry? {
        val key = words.trim()
        return entries.lastOrNull { it.at >= since && it.words.trim() == key }
    }
}
