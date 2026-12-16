package com.example.shiina.core.proactive

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One stretch of text a single notification (same key) displayed over time; [atMs] is that instance's post time. */
data class NoticeLine(val title: String, val text: String, val atMs: Long)

/**
 * Inbox: memory only, at most [capacity] entries, full drops the oldest; updates under the same notification key keep only the newest (moved to the newest position).
 * Some apps (for example WeChat) repost the same notification on every incoming message, changing only the body, without a conversation-style message list:
 * such notifications additionally remember, per key, the distinct texts seen over time (oldest to newest, at most [historyLimit] stretches, identical to the previous stretch not recorded), so earlier words are not overwritten.
 * Notifications carrying a message list contain the earlier messages themselves and are not recorded separately.
 * Also records two counts for the day: received (passed the whitelist) and kept (passed filtering and dedup, entered the inbox); recount from zero on a new day.
 */
class NoticeInbox(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val historyLimit: Int = HISTORY_LIMIT,
) {
    /**
     * [records] oldest to newest, each the newest state of its key; [day] is the day the counts belong to (epoch day of the local date).
     * [history] gives, per key, the texts seen over time for notifications without a message list (oldest to newest; the last stretch is the record's current text).
     */
    data class Snapshot(
        val records: List<NoticeRecord>,
        val day: Long,
        val received: Int,
        val kept: Int,
        val history: Map<String, List<NoticeLine>> = emptyMap(),
    )

    private val records = LinkedHashMap<String, NoticeRecord>()
    private val history = HashMap<String, List<NoticeLine>>()
    private var day = today()
    private var received = 0
    private var kept = 0
    private val mutable = MutableStateFlow(Snapshot(emptyList(), day, 0, 0))
    val state: StateFlow<Snapshot> = mutable.asStateFlow()

    /** A notification that passed the whitelist arrived (regardless of whether it is kept later). */
    @Synchronized fun noteReceived() {
        rollDay()
        received++
        publish()
    }

    /** Puts in one record that has been filtered and deduped. */
    @Synchronized fun add(record: NoticeRecord) {
        rollDay()
        kept++
        records.remove(record.key)
        records[record.key] = record
        remember(record)
        while (records.size > capacity) records.remove(records.keys.first())
        dropOrphanHistory()
        publish()
    }

    /** A notification the user has already seen (opened or dismissed). */
    @Synchronized fun remove(key: String) {
        history.remove(key)
        if (records.remove(key) != null) publish()
    }

    /**
     * Reconciles with the notification shade: [active] is the keys of all notifications currently in the shade; records not in it are removed (handled by the user while locked, retracted by the app,
     * timed out -- the listener was unbound during that stretch and removal callbacks were missed). Returns how many were removed. Only reconcile against a successfully read shade: unreadable is not "empty".
     */
    @Synchronized fun retainKeys(active: Set<String>): Int {
        val gone = records.keys.filter { it !in active }
        if (gone.isEmpty()) return 0
        gone.forEach { records.remove(it); history.remove(it) }
        publish()
        return gone.size
    }

    /** When an app is deselected, its records are removed together with it. */
    @Synchronized fun removePackages(keep: (String) -> Boolean) {
        if (records.values.removeAll { !keep(it.packageName) }) {
            dropOrphanHistory()
            publish()
        }
    }

    @Synchronized fun clear() {
        records.clear()
        history.clear()
        publish()
    }

    @Synchronized fun snapshot(): Snapshot {
        rollDay()
        publish()
        return mutable.value
    }

    /** Ones with a message list are not recorded separately (and previously recorded history is dropped); ones identical to the previous stretch are not recorded; keeps only the newest [historyLimit] stretches. */
    private fun remember(record: NoticeRecord) {
        if (record.messages.isNotEmpty()) {
            history.remove(record.key)
            return
        }
        val before = history[record.key].orEmpty()
        val last = before.lastOrNull()
        // Each stretch in a group carries who said it (see [NoticeRecord.said]).
        if (last != null && last.title == record.title && last.text == record.said) return
        history[record.key] = (before + NoticeLine(record.title, record.said, record.postedAtMs)).takeLast(historyLimit)
    }

    /** Keys whose record is gone (evicted when full, removed by package name): their text history is not kept either. */
    private fun dropOrphanHistory() {
        history.keys.retainAll(records.keys)
    }

    private fun today(): Long = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()

    private fun rollDay() {
        val now = today()
        if (now != day) { day = now; received = 0; kept = 0 }
    }

    private fun publish() {
        mutable.value = Snapshot(records.values.toList(), day, received, kept, HashMap(history))
    }

    companion object {
        const val DEFAULT_CAPACITY = 200
        const val HISTORY_LIMIT = 10
    }
}
