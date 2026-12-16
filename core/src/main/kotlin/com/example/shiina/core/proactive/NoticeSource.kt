package com.example.shiina.core.proactive

import java.time.ZoneId

/**
 * Source for tasks to read notifications (read-only): the original text and span digests of the last two days of notifications, plus stored digests for each day, week, and month (kept longer than raw text; monthly digests kept for two years). Provided by the app (see ProactiveRuntime): only present when the proactive capability is on;
 * when not provided, the notification-reading tool does not appear. Only apps selected by the user are included.
 */
interface NoticeSource {
    val zone: ZoneId

    /** What time it is now ("today" and "yesterday" are computed from it together with [zone]). */
    fun now(): Long = System.currentTimeMillis()

    /** The app's name (read from the system by package name, not taken from the notification). */
    fun appLabel(packageName: String): String

    /**
     * Notification raw text and span digests from [fromMs] (inclusive) to [toMs] (exclusive).
     * Null when unreadable (turned off while a task was running, the stored copy is temporarily unreadable, waited too long): must not be treated as "nothing was received in this period".
     */
    suspend fun read(fromMs: Long, toMs: Long): NoticeView?

    /**
     * Stored digests for each day (week, month), newest first; only sentences whose source apps are all still selected. Null when unreadable (same as [read]).
     */
    suspend fun digests(level: DigestLevel): DigestsView?
}

/** Which digest level: day, week, month. */
enum class DigestLevel { Day, Week, Month }

/**
 * One digest for a task to read: [start] to [end] are the days it covers (epoch days, both inclusive); [partial] true means it was made before that period ended, as an
 * "up to now" ([madeAtMs] is when it was made up to); [lines] are the sentences eligible to be given, along with which apps (package names) each sentence came from.
 * [leftOut]: how many next-level sentences were left out because they did not fit or were not seen when making this digest (greater than 0 means this digest was not written from all of them).
 */
class DigestView(val start: Long, val end: Long, val madeAtMs: Long, val partial: Boolean, val lines: List<DigestViewLine>, val leftOut: Int = 0)

class DigestViewLine(val text: String, val apps: List<String>)

/** [withheldLines]: how many sentences were not given because their source apps are no longer selected (count only). */
class DigestsView(val digests: List<DigestView>, val withheldLines: Int = 0)

/**
 * [sinceMs] is when the notification records start to be complete (earlier ones are absent, or partially evicted due to volume); [entries] are notification raw text (oldest to newest),
 * [notes] are this period's span digests (oldest to newest). All text was written by other apps and other people (span digests are written by the model from them).
 * [withheldApps]: how many apps had notifications in this period but were not given (count only).
 * [notesUnavailable]: the span-digest copy is unreadable right now -- [notes] is empty, but that means "unknown", not "none".
 */
class NoticeView(
    val sinceMs: Long, val entries: List<NoticeEntry>, val notes: List<DigestNote>, val withheldApps: Int = 0,
    val notesUnavailable: Boolean = false,
)
