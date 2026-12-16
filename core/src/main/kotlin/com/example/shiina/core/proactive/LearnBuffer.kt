package com.example.shiina.core.proactive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the user did with this system notification: seen by us from the system (the listener's removal reason), not written in the notification. */
enum class LearnOutcome {
    /** Still in the notification shade, or swept away by "clear all" (says nothing). */
    None,
    /** Opened. */
    Opened,
    /** Dismissed individually. */
    Dismissed,
}

/**
 * A notification kept awaiting digestion. [title] and [text] are cleaned notification text (third-party-written, untrusted); once digested ([state] Done) they are cleared,
 * leaving only which topics it was put into ([topics]), so later openings/dismissals still count toward those topics.
 * [sig] is this key's text fingerprint at the time (first 8 bytes of SHA-256; the text is cleared once digested, so only it can be compared); the same text under the same key
 * within [LearnTuning.REPEAT_WINDOW_MS] is recorded only once.
 */
data class LearnEvent(
    val seq: Long,
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val outcome: LearnOutcome = LearnOutcome.None,
    val state: State = State.Pending,
    val topics: Set<String> = emptySet(),
    val sig: Long = 0,
    /** Whether this notification came from a group chat (true) or a direct message (false); null when undetectable (see [NoticeRecord.group]). Split by us from the notification's format, not said by the model. */
    val group: Boolean? = null,
    /** When this text most recently appeared (verbatim reposts count): only after a long enough gap does reappearance count as new (see [LearnTuning.REPEAT_WINDOW_MS]). */
    val seenAtMs: Long = postedAtMs,
    /** [title] is the speaker, not the conversation name (see [NoticeRecord.titleIsSpeaker]): do not use it to identify contacts. */
    val titleIsSpeaker: Boolean = false,
) {
    enum class State { Pending, Sending, Done }
}

/**
 * Event buffer for digestion: memory only (gone with the process, acceptable: digestion is statistical accumulation anyway), managed separately from the inbox --
 * events here remain after inbox records are opened or dismissed. At most [capacity] entries; when full, drop the oldest digested ones first, then the oldest pending ones (in-flight ones are not dropped).
 * Not thread-safe: all calls happen on ProactiveRuntime's serial coroutine; the UI only reads [state].
 */
class LearnBuffer(private val capacity: Int = LearnTuning.BUFFER_CAP) {
    /** Numbers for the UI: total kept, and how many of them are pending. */
    data class Summary(val total: Int = 0, val pending: Int = 0)

    private val events = ArrayList<LearnEvent>()
    /** Keys just recognized as status displays whose events were already removed (see [forgetKey]): their opening/dismissal does not look backward. */
    private val withdrawn = HashSet<String>()
    private var seq = 0L
    private val mutable = MutableStateFlow(Summary())
    val state: StateFlow<Summary> = mutable.asStateFlow()

    /**
     * The inbox took in one (already cleaned). The same title and body under the same key within [LearnTuning.REPEAT_WINDOW_MS] is recorded only once
     * (longer gaps are new occurrences, such as the same sentence again the next day); all-empty ones are not recorded. Returns true when recorded.
     *
     * [newMessages] is the newly-seen messages in this notification's message list (conversation-style notifications; see [NoticeDedup.admit]): when present,
     * the text used for digestion is them (oldest to newest, newest kept when it does not all fit), not the notification's body -- the body is often empty, or only the last sentence,
     * so judging by the body alone would miss the earlier sentences accumulated while locked. Triage and raw notification text also look at the message list.
     */
    fun capture(record: NoticeRecord, newMessages: List<NoticeMessage> = emptyList()): Boolean {
        val title = NoticeFilter.clean(record.title, LearnTuning.TITLE_MAX)
        val text = NoticeFilter.clean(if (newMessages.isEmpty()) record.said else lines(newMessages), LearnTuning.TEXT_MAX)
        if (title.isEmpty() && text.isEmpty()) return false
        val sig = fingerprint(title + "\u0000" + text)
        // The same text: a quick reappearance is merely a repost (an unattended notification reposted repeatedly by its app cannot count once per half day); just note "appeared again just now";
        // reappearance after a long enough quiet stretch is the new occurrence.
        val i = events.indexOfLast { it.key == record.key && it.sig == sig }
        if (i >= 0 && kotlin.math.abs(record.postedAtMs - events[i].seenAtMs) < LearnTuning.REPEAT_WINDOW_MS) {
            events[i] = events[i].copy(seenAtMs = maxOf(events[i].seenAtMs, record.postedAtMs))
            return false
        }
        withdrawn.remove(record.key)
        events += LearnEvent(
            ++seq, record.key, record.packageName, record.postedAtMs, title, text, sig = sig, group = record.group,
            titleIsSpeaker = record.titleIsSpeaker,
        )
        evict()
        publish()
        return true
    }

    /** Joins several messages into one sentence (with who said it, oldest to newest): at most [LearnTuning.NEW_LINES_MAX] messages, at most [LearnTuning.TEXT_MAX] characters in total, newest kept when it does not fit. */
    private fun lines(messages: List<NoticeMessage>): String {
        val picked = ArrayList<String>()
        var chars = 0
        for (m in messages.asReversed()) {
            if (picked.size >= LearnTuning.NEW_LINES_MAX) break
            val line = NoticeFilter.clean(listOfNotNull(m.sender, m.text).joinToString(": "), LearnTuning.TEXT_MAX)
            if (line.isEmpty()) continue
            val cost = line.length + if (picked.isEmpty()) 0 else LINE_BREAK.length
            if (picked.isNotEmpty() && chars + cost > LearnTuning.TEXT_MAX) break
            picked += line
            chars += cost
        }
        return picked.asReversed().joinToString(LINE_BREAK)
    }

    /**
     * The system says this notification was opened/dismissed: record it on this key's newest event (the user tapped the text now in the shade), only once.
     * When that one was already digested, return the topics it was put into (the caller backfills them onto the topic pool); otherwise return empty.
     */
    fun outcome(key: String, outcome: LearnOutcome): Set<String> {
        // What was handled is a status display: its events are already removed, and looking backward would only find an older, unrelated notification under the same key and charge this opening/dismissal to that topic.
        if (withdrawn.remove(key)) return emptySet()
        if (outcome == LearnOutcome.None) return emptySet()
        val i = events.indexOfLast { it.key == key }
        if (i < 0) return emptySet()
        val e = events[i]
        if (e.outcome != LearnOutcome.None) return emptySet()
        events[i] = e.copy(outcome = outcome)
        return if (e.state == LearnEvent.State.Done) e.topics else emptySet()
    }

    /**
     * Which app is due sending now: only pending ones among apps recognized by [eligible]; accumulating [LearnTuning.DUE_COUNT] items, or the oldest item aging past
     * [LearnTuning.DUE_AGE_MS], makes it due. When several are due, send the oldest first. Null when none is due.
     */
    fun due(nowMs: Long, eligible: (String) -> Boolean): String? = events
        .filter { it.state == LearnEvent.State.Pending && eligible(it.packageName) }
        .groupBy { it.packageName }
        .filter { (_, list) -> list.size >= LearnTuning.DUE_COUNT || nowMs - list.minOf { it.postedAtMs } >= LearnTuning.DUE_AGE_MS }
        .minByOrNull { (_, list) -> list.minOf { it.postedAtMs } }
        ?.key

    val pendingCount: Int get() = events.count { it.state == LearnEvent.State.Pending }

    /**
     * This key is actually a repeatedly reposted status display (see [LiveUpdates]): remove the items it took in since [sinceMs] that have not yet been sent for digestion.
     * Earlier ones and the in-flight batch are untouched (the in-flight batch is cancelled by the caller first). Returns true when anything was removed.
     * This notification being opened/dismissed afterwards does not count as feedback for any topic (see [outcome]), until a new item arrives under this key.
     */
    fun forgetKey(key: String, sinceMs: Long): Boolean {
        withdrawn += key
        // Only remove this stretch of reposts: many apps share one notification key for all pushes, and an earlier normal notification under the same key must not be dropped along with it.
        val gone = events.removeAll { it.key == key && it.state == LearnEvent.State.Pending && it.postedAtMs >= sinceMs }
        if (gone) publish()
        return gone
    }

    /** Opens a batch: at most [LearnTuning.BATCH_MAX] of this app's oldest pending items, marked in-flight. */
    fun begin(packageName: String): List<LearnEvent> {
        check(events.none { it.state == LearnEvent.State.Sending }) { "a batch is already in flight" }
        val picked = events.filter { it.state == LearnEvent.State.Pending && it.packageName == packageName }
            .sortedWith(compareBy({ it.postedAtMs }, { it.seq }))
            .take(LearnTuning.BATCH_MAX)
            .map { it.seq }.toSet()
        events.replaceAll { if (it.seq in picked) it.copy(state = LearnEvent.State.Sending) else it }
        publish()
        return sending()
    }

    /** The current form of the in-flight batch (opening/dismissal may have arrived after sending), in sending order. */
    fun sending(): List<LearnEvent> = events.filter { it.state == LearnEvent.State.Sending }
        .sortedWith(compareBy({ it.postedAtMs }, { it.seq }))

    /** This batch was not sent (lock-screen cancellation, budget spent, toggle changed): back to pending as before. */
    fun abort() {
        events.replaceAll { if (it.state == LearnEvent.State.Sending) it.copy(state = LearnEvent.State.Pending) else it }
        publish()
    }

    /** This batch failed (timeout, model error, unreadable reply): dropped, never retried. Returns how many were dropped. */
    fun fail(): Int {
        val before = events.size
        events.removeAll { it.state == LearnEvent.State.Sending }
        publish()
        return before - events.size
    }

    /** This batch finished digesting: record by seq which topics each item was put into, and clear the text. */
    fun finish(topicsBySeq: Map<Long, Set<String>>) {
        events.replaceAll {
            if (it.state != LearnEvent.State.Sending) it
            else it.copy(state = LearnEvent.State.Done, title = "", text = "", topics = topicsBySeq[it.seq].orEmpty())
        }
        publish()
    }

    /** Topic [from] was merged by the user into [into]: events pointing at it now point at that one (later openings/dismissals count toward it). */
    fun remapTopic(from: String, into: String) {
        events.replaceAll { if (from in it.topics) it.copy(topics = it.topics - from + into) else it }
    }

    /** A topic was deleted: events no longer point at it. */
    fun forgetTopics(ids: Set<String>) {
        if (ids.isEmpty()) return
        events.replaceAll { if (it.topics.any(ids::contains)) it.copy(topics = it.topics - ids) else it }
    }

    /** Events of apps no longer taken in (deselected, excluded from digestion) are removed together; the in-flight batch is untouched (cancelled by the caller first). */
    fun purge(keep: (String) -> Boolean) {
        if (events.removeAll { it.state != LearnEvent.State.Sending && !keep(it.packageName) }) publish()
    }

    fun clear() {
        events.clear()
        publish()
    }

    private fun evict() {
        while (events.size > capacity) {
            val i = events.indexOfFirst { it.state == LearnEvent.State.Done }
                .takeIf { it >= 0 } ?: events.indexOfFirst { it.state == LearnEvent.State.Pending }
            if (i < 0) break
            events.removeAt(i)
        }
    }

    private fun publish() {
        mutable.value = Summary(events.size, pendingCount)
    }

    private companion object {
        /** Separator between two messages when joined into one sentence (cleaning collapses newlines to spaces, so no newline is used). */
        const val LINE_BREAK = " / "

        /** A text fingerprint: the first 8 bytes of SHA-256 (with a 32-bit hashCode, two different sentences like "Aa" and "BB" would collide). Memory only. */
        fun fingerprint(s: String): Long {
            val d = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            var out = 0L
            for (i in 0 until 8) out = (out shl 8) or (d[i].toLong() and 0xff)
            return out
        }
    }
}
