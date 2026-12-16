package com.example.shiina.core.proactive

/**
 * Recognizes "status displays": the same notification reposted by an app over and over, changing a few characters each time -- navigation's "turn right in 300 meters", deliveries with stops remaining, scores, countdowns.
 * They are not individual events; taking each rewording as its own item would yield hundreds of useless entries within minutes, filling triage, digests, and raw notification text alike.
 *
 * Persistent, foreground-service, non-clearable notifications, and those whose category says navigation or progress, are already excluded by [NoticeFilter]. What is handled here are those with no markings at all:
 * a maps app's navigation broadcast seen on a real device was an ordinary clearable notification with no category, silent, reposted every two or three seconds.
 * The only thing left to recognize it by is "how dense the reposts are", so only that is looked at, not which app it is or what its title says:
 * - silent notifications ([NoticeRecord.silent]): reposted to the [SILENT_POSTS]th time within one minute;
 * - audible notifications: reposted to the [LOUD_POSTS]th time within one minute (a person messaging cannot reach this density).
 * Once recognized, nothing under this key is taken, until it has been quiet for [QUIET_MS].
 *
 * Chat does not count: a conversation's notification naturally updates once per incoming message. Conversation-style ones, those with category message/email/social, and those already split in chat form
 * ([NoticeRecord.group] non-null) are not looked at. A chat app without these markings that has not been measured needs [LOUD_POSTS] entries under one key within a minute to be treated as a status display
 * (if the user set its notifications to silent, [SILENT_POSTS] entries).
 *
 * Memory only, never persisted; recognized by notification key, at most [capacity] keys remembered. Not thread-safe: use it on ProactiveRuntime's serial coroutine.
 */
class LiveUpdates(private val capacity: Int = 200) {
    enum class Verdict {
        /** Take it as usual. */
        Normal,
        /** This repost made it recognized as a status display: this one is not taken, and the few just taken under it should also be removed. */
        BecameLive,
        /** Already recognized as a status display: not taken. */
        Live,
    }

    private class Track(var lastPostedAtMs: Long = Long.MIN_VALUE, val posts: ArrayDeque<Long> = ArrayDeque(), var liveUntilMs: Long = Long.MIN_VALUE)

    private val tracks = object : LinkedHashMap<String, Track>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track>) = size > capacity
    }

    /** [record] is cleaned and split. Seeing the same post again (same post time) does not count twice. */
    fun observe(record: NoticeRecord): Verdict {
        if (conversation(record)) return Verdict.Normal
        val at = record.postedAtMs
        val t = tracks.getOrPut(record.key) { Track() }
        // The clock was turned back a lot: earlier records are incomparable, start over.
        if (at < t.lastPostedAtMs - WINDOW_MS) { t.posts.clear(); t.liveUntilMs = Long.MIN_VALUE; t.lastPostedAtMs = Long.MIN_VALUE }
        val live = at <= t.liveUntilMs
        if (at != t.lastPostedAtMs) {
            t.lastPostedAtMs = maxOf(t.lastPostedAtMs, at)
            t.posts.addLast(at)
            while (t.posts.isNotEmpty() && t.posts.first() < at - WINDOW_MS) t.posts.removeFirst()
            while (t.posts.size > LOUD_POSTS) t.posts.removeFirst()
        }
        if (live) {
            t.liveUntilMs = maxOf(t.liveUntilMs, at + QUIET_MS)
            return Verdict.Live
        }
        if (t.posts.size >= if (record.silent) SILENT_POSTS else LOUD_POSTS) {
            t.liveUntilMs = at + QUIET_MS
            return Verdict.BecameLive
        }
        return Verdict.Normal
    }

    /**
     * The user opened and dismissed the notification under this key: this ends here, and the next entry under the same key counts from scratch (re-recognized even if previously judged a status display).
     * Without this: many apps share one notification key for all pushes, and unrelated notifications the user dismissed one by one would also be counted as "the same item reposting".
     * An app retracting and reposting does not count (that is mostly reposting); only user actions call here. A real status display dismissed and then reposted is still recognized again at the same count.
     */
    fun ended(key: String) {
        tracks.remove(key)
    }

    fun clear() = tracks.clear()

    companion object {
        /** Window for counting reposts. */
        const val WINDOW_MS = 60_000L
        /** Silent notifications: counted as a status display once reposted this many times within the window. */
        const val SILENT_POSTS = 4
        /** Audible notifications: counted once reposted this many times within the window. */
        const val LOUD_POSTS = 12
        /** After being recognized as a status display, quiet for this long before resuming normal intake. */
        const val QUIET_MS = 5 * 60_000L

        private val CONVERSATION_CATEGORIES = setOf("msg", "email", "social")

        /** This is a conversation's notification (one update per incoming message is its natural form). */
        internal fun conversation(r: NoticeRecord): Boolean =
            r.conversation || r.messages.isNotEmpty() || r.group != null || r.category in CONVERSATION_CATEGORIES
    }
}
