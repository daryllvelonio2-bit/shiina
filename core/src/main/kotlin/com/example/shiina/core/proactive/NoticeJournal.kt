package com.example.shiina.core.proactive

import kotlinx.serialization.Serializable

/**
 * One stretch of notification text that was received. [title] is the conversation name (person or group, or a "payment received" notice and the like), [sender] is who is speaking in a group (null when absent),
 * [text] is the message. All text was written by other apps and other people.
 *
 * [keyId] is the notification key's hash ([NoticeDedup.idOf], irreversible), [sig] is this stretch's content fingerprint, [styled] says it came from a conversation-style notification:
 * these three only serve to recognize "whether this stretch of this notification has been recorded", and still work after a restart once stored.
 */
@Serializable
data class NoticeEntry(
    val packageName: String,
    val atMs: Long,
    val title: String,
    val sender: String? = null,
    val text: String,
    val keyId: String = "",
    val sig: Int = 0,
    val styled: Boolean = false,
    /** This stretch has already had a span digest made (level 1, see [NoticeNotes]); failed digests also count as done and are not sent again. */
    val noted: Boolean = false,
    /** Group chat (true), direct message (false), null when undetectable (see [NoticeRecord.group]). */
    val group: Boolean? = null,
)

/**
 * What the stored notification journal looks like: [sinceMs] is when this copy started recording, [entries] oldest to newest;
 * [cutMs] is the time of the newest stretch among those evicted because the count was full (0 when nothing was ever evicted).
 */
@Serializable
data class NoticeJournalData(val version: Int = 1, val sinceMs: Long, val entries: List<NoticeEntry> = emptyList(), val cutMs: Long = 0)

/**
 * Notification journal (level 0 of the day-message digest): every stretch of notification text taken in is recorded by time (already past whitelist, filtering, dedup, cleaning, and splitting).
 * Unlike [NoticeInbox], entries remain here after the user opens or dismisses a notification -- "what was received today" reads from here.
 *
 * Pure logic, not thread-safe (use it on ProactiveRuntime's serial coroutine). Whether and when to persist is the caller's decision ([data] gives the form to store; passing it back at construction continues from last time). Notifications are not read while locked (after unlock only what still remains in the shade can be caught up), so [sinceMs] records when this copy started,
 * and readers must make clear "from when, possibly incomplete".
 *
 * Keeps only the newest [keepMs] ([expire]; someone must call it even when no new notification arrives), at most [capacity] entries, full drops the oldest.
 *
 * Identical content within the same notification is recorded only once: conversation-style notifications carry the earlier messages on every repost, recognized by (who said it, text, time);
 * other notifications (WeChat, QQ repost the same notification on every incoming message) are recognized by conversation name, speaker, and body, and are not recorded when identical to this notification's previous record.
 * The recognition basis ([NoticeEntry.keyId], [NoticeEntry.sig]) is stored with the entry, so after a restart the same notification reposted unchanged is not recorded again.
 */
class NoticeJournal(
    data: NoticeJournalData? = null,
    private val capacity: Int = CAPACITY,
    private val keepMs: Long = KEEP_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = ArrayDeque<NoticeEntry>()

    /** When this copy started recording (first built, or the time of the last [clear]). */
    var sinceMs: Long = data?.sinceMs ?: clock()
        private set

    /** Time of the newest stretch among those evicted because the count was full; 0 when nothing was ever evicted. */
    private var cutMs: Long = data?.cutMs ?: 0L

    /** From when this copy is complete: the recording start time, or after the evicted entries when the count overflowed and evicted old ones. */
    val completeSinceMs: Long get() = maxOf(sinceMs, cutMs)

    /**
     * Whether the copy read in contained expired entries (already removed from memory at construction). If so they still remain in the file:
     * the reader must persist right away, otherwise [expire] will never again report "changed" later and the expired raw text stays in the file forever.
     */
    val expiredOnLoad: Boolean

    init {
        expiredOnLoad = if (data != null) {
            entries.addAll(data.entries)
            expire()
        } else false
    }

    val size: Int get() = entries.size

    fun data(): NoticeJournalData = NoticeJournalData(sinceMs = sinceMs, entries = entries.toList(), cutMs = cutMs)

    /** Records the new content of one already-cleaned, split record. Returns how many stretches were newly recorded. */
    fun add(record: NoticeRecord): Int {
        val keyId = NoticeDedup.idOf(record.key)
        var added = 0
        if (record.messages.isNotEmpty()) {
            val seen = entries.filterTo(ArrayList()) { it.styled && it.keyId == keyId }
            for (m in record.messages) {
                if (m.text.isBlank()) continue
                val sig = listOf(m.sender, m.text, m.atMs).hashCode()
                // The fingerprint is only 32 bits, so two different sentences can collide: on collision compare the raw text again (the journal keeps raw text); only truly identical counts as recorded.
                if (seen.any { it.sig == sig && it.sender == m.sender && it.text == m.text }) continue
                entries += NoticeEntry(
                    // A message's own time is filled in by the posting app: when absent use the notification's post time, and times later than the notification (mistaken, or deliberately future-dated) also count as the notification's,
                    // otherwise it would never expire and would be counted into some future day.
                    record.packageName, m.atMs.takeIf { NoticeDedup.trusted(it, record.postedAtMs) }?.coerceAtMost(record.postedAtMs) ?: record.postedAtMs, record.title, m.sender, m.text,
                    keyId = keyId, sig = sig, styled = true, group = record.group,
                )
                seen += entries.last()
                added++
            }
        } else if (record.title.isNotBlank() || record.text.isNotBlank()) {
            val sig = listOf(record.title, record.sender, record.text).hashCode()
            val last = entries.lastOrNull { !it.styled && it.keyId == keyId }
            // Identical to this notification's previous record: do not record (apps that repost the same notification unchanged on every incoming message). "Identical" requires truly identical raw text (the fingerprint is only 32 bits),
            // and not long ago: one from over half a day ago is a new occurrence (the same sentence sent again the next day) and must be recorded, otherwise that day's digest has none of it.
            val repeat = last != null && last.sig == sig && last.title == record.title && last.sender == record.sender &&
                last.text == record.text && record.postedAtMs - last.atMs < LearnTuning.REPEAT_WINDOW_MS
            if (!repeat) {
                entries += NoticeEntry(
                    record.packageName, record.postedAtMs, record.title, record.sender, record.text, keyId = keyId, sig = sig, group = record.group,
                )
                added++
            }
        }
        if (added > 0) {
            expire()
            while (entries.size > capacity) cutMs = maxOf(cutMs, entries.removeFirst().atMs)
        }
        return added
    }

    /** From [fromMs] (inclusive) to [toMs] (exclusive), oldest to newest. */
    fun between(fromMs: Long, toMs: Long): List<NoticeEntry> = entries.filter { it.atMs in fromMs until toMs }.sortedBy { it.atMs }

    /**
     * Which notifications a span-digest sentence ([DigestNote]) was written from: it records only app, conversation name, and start/end times, not which stretches -- so this gives
     * this app's notifications between [fromMs] and [toMs] (both inclusive); when [title] is non-null, only that conversation's (the conversation name is computed from the title the same way as when storing sentences, see [ContactIdentity.displayName]). May include a few more stretches than were actually used (unreferenced ones from the same period). Oldest to newest.
     */
    fun around(packageName: String, title: String?, fromMs: Long, toMs: Long): List<NoticeEntry> = entries
        .filter { it.packageName == packageName && it.atMs in fromMs..toMs && (title == null || ContactIdentity.displayName(it.title) == title) }
        .sortedBy { it.atMs }

    // ---- Span digests (level 1) need: which ones have not been digested yet ----

    /** How many stretches have not been digested yet. */
    val pendingCount: Int get() = entries.count { !it.noted }

    /**
     * Which app to digest now: among apps recognized by [eligible], only ones with undigested stretches; accumulating [dueCount] stretches, or the oldest stretch aging past [dueAgeMs], makes it due.
     * When several are due, do the oldest one first. Null when none is due. No timers: the caller asks when something happens.
     */
    fun due(nowMs: Long, eligible: (String) -> Boolean, dueCount: Int, dueAgeMs: Long): String? = entries
        .filter { !it.noted && eligible(it.packageName) }
        .groupBy { it.packageName }
        .filter { (_, list) -> list.size >= dueCount || nowMs - list.minOf { it.atMs } >= dueAgeMs }
        .minByOrNull { (_, list) -> list.minOf { it.atMs } }
        ?.key

    /** Whether any undigested stretches remain (among apps recognized by [eligible]) between [fromMs] (inclusive) and [toMs] (exclusive): if so, that period's daily digest waits. */
    fun hasPending(fromMs: Long, toMs: Long, eligible: (String) -> Boolean): Boolean =
        entries.any { !it.noted && it.atMs in fromMs until toMs && eligible(it.packageName) }

    /** This app's undigested stretches, oldest to newest, at most [limit]. */
    fun pending(packageName: String, limit: Int): List<NoticeEntry> =
        entries.filter { !it.noted && it.packageName == packageName }.sortedBy { it.atMs }.take(limit)

    /** [done] stretches have had span digests made (success or failure both count). Returns true when something changed. */
    fun markNoted(done: List<NoticeEntry>): Boolean {
        if (done.isEmpty()) return false
        val ids = done.mapTo(HashSet()) { identity(it) }
        var changed = false
        for (i in entries.indices) {
            val e = entries[i]
            if (!e.noted && identity(e) in ids) {
                entries[i] = e.copy(noted = true)
                changed = true
            }
        }
        return changed
    }

    private fun identity(e: NoticeEntry) = listOf(e.packageName, e.keyId, e.sig, e.atMs, e.styled)

    /** Removes those past the retention period. Returns true when anything was removed. Not only called on new notifications: expired ones must be deleted even with no new notifications. */
    fun expire(): Boolean = removeBefore(clock() - keepMs)

    /** Removes those before [beforeMs] (past retention, a day already fully digested). Returns true when anything was removed. */
    fun removeBefore(beforeMs: Long): Boolean = entries.removeAll { it.atMs < beforeMs }

    /** When an app is no longer digested (deselected, disabled, excluded from digestion, its records cleared), its records are removed together with it. Returns true when anything was removed. */
    fun removePackages(keep: (String) -> Boolean): Boolean = entries.removeAll { !keep(it.packageName) }

    /**
     * This key ([keyId] is the notification key's hash) is actually a repeatedly reposted status display (see [LiveUpdates]): remove the stretches it recorded since [sinceMs] that have not yet had span digests.
     * Earlier ones (past normal notifications under the same key) and already-digested ones are untouched (their sentences are already written; raw text stays as their basis). Returns true when anything was removed.
     */
    fun removeKey(keyId: String, sinceMs: Long, untilMs: Long = Long.MAX_VALUE): Boolean =
        entries.removeAll { it.keyId == keyId && !it.noted && it.atMs in sinceMs..untilMs }

    /** Which apps' notification raw text is currently kept (package names only, no content). */
    fun packages(): Set<String> = entries.mapTo(LinkedHashSet()) { it.packageName }

    /** Clears everything and starts recording again from now. */
    fun clear() {
        entries.clear()
        sinceMs = clock()
        cutMs = 0L
    }

    companion object {
        const val CAPACITY = 2_000
        /** How long raw text is kept: today and yesterday. */
        const val KEEP_MS = 48 * 3_600_000L
    }
}
