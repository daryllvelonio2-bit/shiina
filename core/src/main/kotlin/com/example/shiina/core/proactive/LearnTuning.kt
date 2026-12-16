package com.example.shiina.core.proactive

/**
 * All tunable numbers for "learning from notifications", gathered here. All provisional: get them on a real device first to see whether what accumulates looks right, then adjust.
 */
object LearnTuning {
    // ---- Collection and sending ----
    /** At most this many events kept in memory (when full, drop the oldest already-digested ones first). */
    const val BUFFER_CAP = 200
    /** At most this many items per batch (one app only, oldest sent first). */
    const val BATCH_MAX = 12
    /** When an app accumulates this many undigested items, it is due to send. */
    const val DUE_COUNT = 12
    /** Or when its oldest undigested item has been waiting this long (only checked when something happens, no timer). */
    const val DUE_AGE_MS = 30 * 60_000L
    /** How long one request may wait at most. */
    const val TIMEOUT_MS = 30_000L
    /**
     * How long to pause after a batch fails to digest, before sending the next: lengthened step by step by consecutive failure count, then held at the last step (same durations as triage).
     * No timer: after the pause expires it still waits for the next event before being checked.
     */
    val FAILURE_HOLD_MS: List<Long> = listOf(2 * 60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L)

    /** How long to pause after the [failures]-th consecutive failure (counting from 1). */
    fun failureHoldMs(failures: Int): Long = FAILURE_HOLD_MS[(failures - 1).coerceIn(0, FAILURE_HOLD_MS.lastIndex)]

    /** Notification titles and bodies sent to the model are each capped at these lengths. */
    const val TITLE_MAX = 120
    const val TEXT_MAX = 200
    /**
     * The same text of the same notification (same key), quiet for this long before reappearing, counts as a new occurrence. Chat apps repost the same notification verbatim on every incoming message,
     * which does not count as new; but the same sentence arriving again the next day (a daily greeting, a fixed service reminder) is a new occurrence, and topics and contacts accumulate "days appeared" from it.
     * Half a day: far longer than the interval at which one notification is repeatedly reposted, yet shorter than "once a day". The digestion buffer counts from the most recent appearance (endlessly reposted ones do not count);
     * raw notification text counts from the last time it was recorded (there is nowhere to record "most recent appearance").
     */
    const val REPEAT_WINDOW_MS = 12 * 3_600_000L
    /** Of one notification's message list, at most this many newly-seen ones go to digestion (newest preferred). */
    const val NEW_LINES_MAX = 5

    // ---- Reply validation ----
    /** At most this many existing topics shown to the model in one request (by strength x retention, high to low). */
    const val EXISTING_MAX = 30
    /** At most this many entries accepted from one reply. */
    const val SIGNALS_MAX = 8
    /** Maximum topic-name length (UTF-16 units). */
    const val LABEL_MAX = 24

    // ---- Topic pool ----
    /** At most this many distinct days recorded per app (newest kept). */
    const val DAYS_PER_APP = 60
    /** At most this many apps' evidence per topic (beyond that, drop the app unseen longest). */
    const val APPS_PER_TOPIC = 20
    /** How much strength one user opening adds. */
    const val OPENED_BONUS = 0.5
    /** How much strength one user dismissal subtracts (strength never below 0). */
    const val DISMISSED_PENALTY = 0.25
    /** Forgetting timescale: S = this many days x (1 + strength); the more often corroborated, the slower the forgetting (the Ebbinghaus / MemoryBank idea). */
    const val STABILITY_DAYS = 7.0
    /** Retention exp(-dt / S) below this is dropped at the next maintenance. */
    const val FORGET_BELOW = 0.1
    /** At most this many topics in the pool; beyond that drop lowest strength x retention first. */
    const val POOL_CAP = 300
    /** Appeared on at least this many distinct days to count as "established". */
    const val ESTABLISHED_DAYS = 2

    // ---- Contacts and relationships ----
    /**
     * How contact identity is computed (see [ContactIdentity]): conversation name only. Verified on a real device: the notification key is not one-per-conversation -- some chat apps' notification ids
     * increment upward, so the same group gets a new key after a while; computing with the key included would add a contact per key change for the same group, and none would ever accumulate enough days.
     */
    val CONTACT_ID = ContactIdStrategy.Title
    /** At most this many contacts accepted from one reply. */
    const val CONTACTS_MAX = 6
    /** Maximum display-name length (UTF-16 units). */
    const val CONTACT_NAME_MAX = 40
    /** At most this many distinct days recorded per contact (newest kept; each type and relationship vote is likewise recorded per day and keeps only this many). */
    const val CONTACT_DAYS = 60
    /** At most this many topics linked per contact (beyond that, drop the earliest linked). */
    const val CONTACT_TOPICS = 12
    /** Appeared on at least this many distinct days to count as an "established" contact. */
    const val CONTACT_ESTABLISHED_DAYS = 3
    /** To display a guessed relationship, it must have been voted on at least this many distinct days. */
    const val RELATION_MIN_DAYS = 2
    /** At most this many contacts kept; beyond that drop lowest strength x retention first (user-set relationships are never dropped). */
    const val CONTACT_CAP = 300
    /** At most this many topic names recorded after deletion as "never record again" (beyond that, drop the earliest). */
    const val TOPIC_BLOCKED_CAP = 500
    /** At most this many merged topic names recorded (beyond that, drop the earliest; see [TopicPool.merge]). */
    const val TOPIC_MERGED_CAP = 500
    /** At most this many "never record again" identity ids recorded (beyond that, drop the earliest). */
    const val CONTACT_BLOCKED_CAP = 500

    // ---- Day-message digests: level 1, span digests ----
    /** At most this many stretches of notification raw text per batch (one app only, oldest sent first). Larger than a topic-learning batch: only a few sentences are needed here. */
    const val NOTES_BATCH_MAX = 20
    /** When an app accumulates this many undigested stretches, it is due to send. */
    const val NOTES_DUE_COUNT = 20
    /** Or when its oldest stretch has been waiting this long (only checked when something happens, no timer). */
    const val NOTES_DUE_AGE_MS = 2 * 3_600_000L
    /** At most this many sentences accepted from one reply. */
    const val NOTES_MAX = 10
    /** Maximum sentence length (UTF-16 units). On a real device 120 was too short: a group discussion was left as merely "chatting about something", with who said what and what the conclusion was lost. */
    const val NOTE_MAX = 240
    /** How many days span digests are kept (needed until weekly digests are made). */
    const val NOTES_KEEP_DAYS = 8L

    // ---- Day-message digests: level 2, daily digests ----
    /** At most this many span-digest sentences in one request (beyond that only the newest this many). */
    const val DAY_NOTES_MAX = 60
    /** At most this many sentences in a daily digest, each at most this long. */
    const val DAY_LINES_MAX = 15
    const val DAY_LINE_MAX = 300
    /**
     * Maximum length of one copy's overview sentence (day, week, month): mainly CJK text at [BRIEF_MAX_CJK] characters; other scripts' words take several letters each,
     * relaxed to [BRIEF_MAX]. Truncated when longer.
     */
    const val BRIEF_MAX_CJK = 50
    const val BRIEF_MAX = 120
    /** How many days daily digests are kept (needed by week and month digests). */
    const val DAYS_KEEP = 35L
    /**
     * When today has not ended yet, when the "up to now" daily digest is made automatically (the user need not tap): sentences newly written since the previous copy at least
     * [TODAY_AUTO_MIN_NOTES], and either already [TODAY_AUTO_READY_NOTES] of them, or the earliest of them has waited
     * [TODAY_AUTO_WAIT_MS]; and at least [TODAY_AUTO_INTERVAL_MS] since the previous copy (three or four times a day at most, not spending budget on repeated rewrites).
     * Like everything else, only glimpsed when something happens; no timer.
     */
    const val TODAY_AUTO_MIN_NOTES = 2
    const val TODAY_AUTO_READY_NOTES = 5
    const val TODAY_AUTO_WAIT_MS = 2 * 3_600_000L
    const val TODAY_AUTO_INTERVAL_MS = 4 * 3_600_000L
    /** At most this many tries per process for the same day's daily digest (do not keep trying when replies stay unreadable). */
    const val DAY_TRIES_MAX = 3

    // ---- Day-message digests: level 3 (week), level 4 (month) ----
    /** At most this many characters of lower-level sentences combined in one request; beyond that copies take turns, each keeping its earlier-ranked ones. */
    const val SPAN_INPUT_CHARS = 16_000
    /** At most this many sentences in week/month digests, each at most this long. */
    const val SPAN_LINES_MAX = 20
    const val SPAN_LINE_MAX = 300
    /** How long a week/month digest request waits: input is far longer than other batches; 30 seconds is not enough for a slower model to finish reading. */
    const val SPAN_TIMEOUT_MS = 90_000L
    /** How many days weekly digests are kept (26 weeks). */
    const val WEEKS_KEEP_DAYS = 182L
    /** How many days monthly digests are kept (two years). */
    const val MONTHS_KEEP_DAYS = 730L
    /** At most this many tries per process for the same week's (month's) digest. */
    const val SPAN_TRIES_MAX = 3

    const val DAY_MS = 86_400_000L
}
