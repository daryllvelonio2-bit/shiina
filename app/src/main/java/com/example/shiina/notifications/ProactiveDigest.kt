package com.example.shiina.notifications

import android.content.Context
import android.content.SharedPreferences
import com.example.shiina.core.proactive.NoticeRecord
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * IMP-194 digest prefs: morning/evening times + last-delivered marks.
 * Stored beside ProactivePrefs in its own file so the existing store
 * shape is untouched. Defaults off: digest only runs when enabled.
 *
 * Delivery-window marks ([lastDeliveredMs]) were added by IMP-194 follow-up:
 * each slot covers only notifications posted after the previous delivery, so
 * the evening card does not re-list what the morning card already showed.
 * The day marks stay for the once-per-day due check; manual "deliver now"
 * previews advance both (a manual MORNING preview makes the scheduled
 * morning slot not due, and the window then starts at the manual post).
 */
class DigestPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(ENABLED, false)
        set(v) { prefs.edit().putBoolean(ENABLED, v).apply() }

    var morning: String
        get() = prefs.getString(MORNING, "08:00") ?: "08:00"
        set(v) { prefs.edit().putString(MORNING, v).apply() }

    var evening: String
        get() = prefs.getString(EVENING, "20:00") ?: "20:00"
        set(v) { prefs.edit().putString(EVENING, v).apply() }

    var lastMorningDay: Long
        get() = prefs.getLong(LAST_MORNING, Long.MIN_VALUE)
        set(v) { prefs.edit().putLong(LAST_MORNING, v).apply() }

    var lastEveningDay: Long
        get() = prefs.getLong(LAST_EVENING, Long.MIN_VALUE)
        set(v) { prefs.edit().putLong(LAST_EVENING, v).apply() }

    /** Epoch-ms of the last posted digest card (any slot); 0 = never delivered. Lower bound (exclusive) of the next card's window. */
    var lastDeliveredMs: Long
        get() = prefs.getLong(LAST_DELIVERED_MS, 0L)
        set(v) { prefs.edit().putLong(LAST_DELIVERED_MS, v).apply() }

    /**
     * Stamp a delivered slot: the day mark (once-per-day due check) plus the
     * window start, in one edit so the two never disagree across a crash.
     */
    fun markDelivered(slot: ProactiveDigest.Slot, day: Long, atMs: Long) {
        val key = if (slot == ProactiveDigest.Slot.MORNING) LAST_MORNING else LAST_EVENING
        prefs.edit().putLong(key, day).putLong(LAST_DELIVERED_MS, atMs).apply()
    }

    /**
     * Exactly-once claim for a scheduled slot: if [slot] was already delivered
     * today (or an evening slot was already delivered today, which is the
     * last slot of the day), returns false and the caller posts nothing. The
     * check-then-stamp runs under [DELIVERY_LOCK] so the alarm receiver, the
     * runtime catch-up and a manual deliver cannot both post for one slot.
     * The stamp is written BEFORE posting its card (see [claimDueSlot]) so a
     * crash between post and stamp cannot re-post the same slot twice; a
     * lost card is retried only by the next slot, never duplicated.
     */
    fun tryClaimSlot(slot: ProactiveDigest.Slot, day: Long, atMs: Long): Boolean =
        synchronized(DELIVERY_LOCK) {
            val already = if (slot == ProactiveDigest.Slot.MORNING) {
                lastMorningDay == day || lastEveningDay == day
            } else {
                lastEveningDay == day
            }
            if (already) {
                false
            } else {
                markDelivered(slot, day, atMs)
                true
            }
        }

    companion object {
        const val FILE = "proactive_digest"
        private const val ENABLED = "digest_enabled"
        private const val MORNING = "digest_morning"
        private const val EVENING = "digest_evening"
        private const val LAST_MORNING = "digest_last_morning_day"
        private const val LAST_EVENING = "digest_last_evening_day"
        private const val LAST_DELIVERED_MS = "digest_last_delivered_ms"

        /** Process-wide lock shared by every DigestPrefs instance (each caller builds its own). */
        val DELIVERY_LOCK = Any()
    }
}

/** Pure digest composition/scheduling logic (JVM-testable, no Context). */
object ProactiveDigest {

    enum class Slot(val label: String) { MORNING("Morning digest"), EVENING("Evening digest") }

    fun parseTime(raw: String): LocalTime? = runCatching { LocalTime.parse(raw.trim()) }.getOrNull()

    /** Next slot instant strictly after [nowMs]; null when both times are unparsable. */
    fun nextSlotMs(nowMs: Long, morning: String, evening: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val times = listOfNotNull(parseTime(morning), parseTime(evening))
        if (times.isEmpty()) return null
        var best: Long? = null
        for (dayOffset in 0L..1L) {
            val date = today.plusDays(dayOffset)
            for (t in times) {
                val ms = date.atTime(t).atZone(zone).toInstant().toEpochMilli()
                if (ms > nowMs && (best == null || ms < best)) best = ms
            }
        }
        return best
    }

    /** Which slot (if any) became due at [nowMs] and not yet delivered for its day. */
    fun dueSlot(nowMs: Long, morning: String, evening: String, lastMorningDay: Long, lastEveningDay: Long, zone: ZoneId = ZoneId.systemDefault()): Slot? {
        val zoned = Instant.ofEpochMilli(nowMs).atZone(zone)
        val day = zoned.toLocalDate().toEpochDay()
        if (lastEveningDay == day) return null
        // Qualifying slots in chronological order; deliver the MOST RECENT one
        // that is still undelivered (09:00 with an 08:00 morning time delivers
        // MORNING; 21:00 with 08:00+20:00 delivers EVENING, not MORNING).
        // Delivered today = not due. A later slot still fires later today even
        // when the earlier one was delivered: at 21:00, morning delivered does
        // not block evening; evening delivered blocks both (it is the last slot).
        var due: Slot? = null
        var dueAt: LocalTime? = null
        fun consider(slot: Slot, raw: String, lastDay: Long) {
            val t = parseTime(raw) ?: return
            if (lastDay == day || zoned.toLocalTime().isBefore(t)) return
            val cur = dueAt
            if (cur == null || !t.isBefore(cur)) { due = slot; dueAt = t }
        }
        consider(Slot.MORNING, morning, lastMorningDay)
        consider(Slot.EVENING, evening, lastEveningDay)
        return due
    }

    /** Formats an epoch-ms instant as "EEE d MMM HH:mm" in [zone] for the settings row. */
    fun formatNext(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        NEXT_FMT.format(Instant.ofEpochMilli(ms).atZone(zone))

    private val NEXT_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)

    /**
     * Honest empty briefing: posted when a slot is due but there is nothing
     * low-priority to group. Manual "deliver now" previews stay silent (the
     * page note says so) so tapping early never posts noise; scheduled slots
     * always post exactly one card, empty or not.
     */
    fun emptyCard(slot: Slot): String =
        "**${slot.label}** — no low-priority notifications to group.\n\n" +
            "Nothing queued since the last digest. Flagged worth-a-look items, when any exist, still arrive on their own."

    /** Grouped card text: counts per package, then newest-first lines. Source links = package names (notifications carry no URLs to invent). */
    fun compose(slot: Slot, records: List<NoticeRecord>, appLabel: (String) -> String = { it }): String? {
        if (records.isEmpty()) return null
        val byPkg = records.groupBy { it.packageName }
        return buildString {
            append("**${slot.label}** — ${records.size} notification${if (records.size == 1) "" else "s"}")
            append("\n\nBy source:\n")
            byPkg.entries.sortedByDescending { it.value.size }.forEach { (pkg, rs) ->
                append("- ${appLabel(pkg)} ($pkg): ${rs.size}\n")
            }
            append("\nLatest:\n")
            records.sortedByDescending { it.postedAtMs }.take(20).forEach { r ->
                val title = NoticeLineText.oneLine(r.title).ifBlank { appLabel(r.packageName) }
                val body = NoticeLineText.oneLine(r.said)
                append("\n- ").append(title)
                if (body.isNotBlank() && body != title) append(" — ").append(body.take(140))
                append(" (").append(appLabel(r.packageName)).append(")")
            }
            if (records.size > 20) append("\n\n…and ${records.size - 20} more.")
            append("\n\nLow-priority notices grouped here instead of interrupting you one by one. Open Read notifications to act on them.")
        }
    }

    /**
     * Cold-start records (recorded by the listener, never admitted through
     * the runtime ingest) pass through the same [NoticeFilter.sanitize]
     * the inbox path applies, so control/bidi characters and over-long
     * titles/text cap identically on the alarm path. Already-sanitized
     * live-inbox records pass through unchanged in effect (cleaning is
     * idempotent at these caps). Returns a new list; input untouched.
     */
    fun sanitized(records: List<NoticeRecord>): List<NoticeRecord> =
        records.map { com.example.shiina.core.proactive.NoticeFilter.sanitize(it) }

    /** Low-priority = not flagged hints keys when flags are known; empty flag set keeps all. */
    fun lowPriority(records: List<NoticeRecord>, flaggedKeys: Set<String>): List<NoticeRecord> =
        if (flaggedKeys.isEmpty()) records else records.filter { it.key !in flaggedKeys }

    /**
     * Only records posted strictly after [sinceMs] (0 = no bound yet: keep
     * everything). This is the delivery window: the evening card lists only
     * what arrived after the morning card was posted, instead of repeating
     * the morning list all day. Records stay in the inbox either way.
     */
    fun since(records: List<NoticeRecord>, sinceMs: Long): List<NoticeRecord> =
        if (sinceMs <= 0L) records else records.filter { it.postedAtMs > sinceMs }

    /**
     * IMP-194 exactly-once claim for a scheduled slot, as a pure function over
     * the persisted marks: claims (returns true) only when [slot] has not
     * been delivered today — and, for MORNING, no evening slot was delivered
     * today either (the evening is the last slot; once it fired, morning is
     * done too). Callers persist a claimed slot via [DigestPrefs.tryClaimSlot]
     * BEFORE posting, so alarm + runtime + manual can never double-post.
     */
    fun claimDueSlot(
        slot: Slot,
        day: Long,
        lastMorningDay: Long,
        lastEveningDay: Long,
    ): Boolean = when (slot) {
        Slot.MORNING -> lastMorningDay != day && lastEveningDay != day
        Slot.EVENING -> lastEveningDay != day
    }
}

internal object NoticeLineText {
    fun oneLine(s: String): String = s.replace(Regex("\\s+"), " ").trim()
}
