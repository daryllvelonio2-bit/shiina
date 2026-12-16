package com.example.shiina.core.proactive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One "worth reminding" item: what the record looked like and the model's reason when judged [TriageDecision.Surface]. All text comes from the notification (and the model); displayed as plain text only.
 * [seen] means the user opened the reminder and it has already been written into the reminder conversation.
 */
data class NoticeHint(
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val reason: String,
    val seen: Boolean = false,
)

/** The user's reaction to reminders, counted per app (memory only, currently display-only, affects no behavior). */
data class HintFeedback(
    /** Opened while the reminder was still there (saw it). */
    val seen: Int = 0,
    /** Opened or dismissed that notification in the notification shade before opening the reminder. */
    val dismissedUnseen: Int = 0,
)

/**
 * Those that are "worth reminding about and not yet seen": pure logic, memory only, touches nothing beyond notifications.
 *
 * Fed by [sync] with inbox records and triage results (only ones whose post time matches and that were judged worth reminding about count); [list] is the reminders still in the inbox (newest first, at most [limit]),
 * [unseen] is how many of them have not been seen yet (the count on the capsule).
 * - Opening a reminder ([markSeen]): items written into the reminder conversation are marked seen and the count returns to zero; they stay in [list] (used by the count on the proactive capability page).
 * - A record disappears from the inbox (the user opened or dismissed the notification, the app is deselected, the feature is turned off): its reminder disappears with it; ones the user opened or dismissed are first noted via [dismissed].
 * - Triage off ([sync]'s triageOn false): the list is cleared; the seen-up-to record is kept, so already-seen ones do not reappear when re-enabled.
 * - Feedback counts ([State.feedback]) follow the process and are not cleared when the feature is turned off (currently only two numbers shown on the proactive capability page).
 * - The same key judged worth reminding about again: after being seen, it only counts as new if the notification's post time is newer than the seen one.
 * - The notification updated and the new version has not been judged yet (or triage failed): keep the original item for now; remove it once judged not worth reminding about.
 * - Beyond [limit] items, the oldest are evicted without counting, and do not reappear afterwards (unless that notification updates again and is judged worth reminding about again).
 */
class NoticeHints(private val limit: Int = LIMIT) {
    data class State(val list: List<NoticeHint> = emptyList(), val feedback: Map<String, HintFeedback> = emptyMap()) {
        val unseen: Int get() = list.count { !it.seen }
        val seenTotal: Int get() = feedback.values.sumOf { it.seen }
        val dismissedUnseenTotal: Int get() = feedback.values.sumOf { it.dismissedUnseen }
    }

    private val items = HashMap<String, NoticeHint>()
    /** The post time of the seen instance per key: the same key no newer than it no longer counts as a new reminder. */
    private val acked = HashMap<String, Long>()
    private val feedback = HashMap<String, HintFeedback>()
    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()

    /** Inbox and triage results changed: [marks] is keyed by notification key, and only counts when the post time matches the record. */
    @Synchronized fun sync(records: List<NoticeRecord>, marks: Map<String, TriageMark>, triageOn: Boolean) {
        val byKey = records.associateBy { it.key }
        items.keys.retainAll(byKey.keys)
        acked.keys.retainAll(byKey.keys)
        if (!triageOn) {
            items.clear()
            publish()
            return
        }
        for (r in records) {
            val mark = marks[r.key]?.takeIf { it.postedAtMs == r.postedAtMs }
            val verdict = (mark as? TriageMark.Done)?.verdict
            val old = items[r.key]
            if (verdict == null) continue // Not judged yet or failed: keep the original item (if any) for now.
            if (verdict.decision != TriageDecision.Surface) {
                items.remove(r.key)
                continue
            }
            if (old != null && old.postedAtMs >= r.postedAtMs) continue
            if ((acked[r.key] ?: Long.MIN_VALUE) >= r.postedAtMs) continue
            items[r.key] = NoticeHint(r.key, r.packageName, r.postedAtMs, r.title, r.said, verdict.reason)
        }
        trim()
        publish()
    }

    /** The user opened or dismissed this notification in the notification shade (the inbox removes it right after): if not yet seen, note one "handled without seeing". */
    @Synchronized fun dismissed(key: String) {
        val h = items.remove(key) ?: return
        if (!h.seen) bump(h.packageName) { it.copy(dismissedUnseen = it.dismissedUnseen + 1) }
        acked.remove(key)
        publish()
    }

    /** This notification should not have been taken after all (recognized as a repeatedly reposted status display, see [LiveUpdates]): remove the reminder. Not user-handled, so no "handled without seeing" note. */
    @Synchronized fun withdraw(key: String) {
        if (items.remove(key) == null) return
        acked.remove(key)
        publish()
    }

    /**
     * The user opened the reminder and [shown] items have been written into the reminder conversation: mark them seen. Only key and post time both matching count --
     * if the same notification updated during writing and a new reminder arrived, those have not been shown to the user yet and still count as unseen.
     */
    @Synchronized fun markSeen(shown: List<NoticeHint>) {
        var changed = false
        for (s in shown) {
            val h = items[s.key] ?: continue
            if (h.seen || h.postedAtMs != s.postedAtMs) continue
            items[s.key] = h.copy(seen = true)
            acked[s.key] = maxOf(acked[s.key] ?: Long.MIN_VALUE, h.postedAtMs)
            bump(h.packageName) { it.copy(seen = it.seen + 1) }
            changed = true
        }
        if (changed) publish()
    }

    /** Keeps only the newest [limit] items (by post time); evicted ones count as expired and are marked handled (they do not reappear unless that notification updates again). */
    private fun trim() {
        if (items.size <= limit) return
        items.values.sortedByDescending { it.postedAtMs }.drop(limit).forEach {
            items.remove(it.key)
            acked[it.key] = maxOf(acked[it.key] ?: Long.MIN_VALUE, it.postedAtMs)
        }
    }

    private inline fun bump(pkg: String, f: (HintFeedback) -> HintFeedback) {
        feedback[pkg] = f(feedback[pkg] ?: HintFeedback())
    }

    private fun publish() {
        mutable.value = State(items.values.sortedByDescending { it.postedAtMs }, HashMap(feedback))
    }

    companion object {
        const val LIMIT = 50
    }
}
