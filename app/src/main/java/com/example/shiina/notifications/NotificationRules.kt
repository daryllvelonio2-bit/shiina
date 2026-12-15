package com.example.shiina.notifications

import android.content.Context
import com.example.shiina.a11y.ShiinaNotificationListener
import com.example.shiina.core.proactive.CatchUp
import com.example.shiina.core.proactive.NoticeDedup
import com.example.shiina.core.proactive.NoticeRecord
import com.example.shiina.core.proactive.NoticeShapes
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalTime
import java.time.Instant
import java.time.ZoneId

/**
 * Notification rules (P189–P193 support): user-persisted mute list, keyword
 * filter and quiet hours, stored as plain JSON in
 * `filesDir/notifications/rules.json` (no secrets in here, so no sealing).
 *
 * Enforcement note (honest scope): these rules are applied as a pure filter
 * over the recorded notifications at read time in this UI. Nothing here
 * intercepts notifications as they arrive — that would require wiring the
 * host listener path (`ShiinaNotificationListener`) through these rules,
 * which is host work outside this package.
 */
object NotificationRulesStore {

    private fun file(context: Context): File {
        val dir = File(context.filesDir, "notifications")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "rules.json")
    }

    fun load(context: Context): NotificationRules = runCatching {
        val f = file(context)
        if (!f.exists()) return NotificationRules()
        val o = JSONObject(f.readText())
        NotificationRules(
            mutedPackages = o.optJSONArray("mutedPackages")?.let { arr ->
                buildList { for (i in 0 until arr.length()) arr.optString(i).takeIf(String::isNotBlank)?.let { add(it) } }
            } ?: emptyList(),
            mutedKeywords = o.optJSONArray("mutedKeywords")?.let { arr ->
                buildList { for (i in 0 until arr.length()) arr.optString(i).takeIf(String::isNotBlank)?.let { add(it) } }
            } ?: emptyList(),
            quietStart = o.optString("quietStart").takeIf(String::isNotBlank),
            quietEnd = o.optString("quietEnd").takeIf(String::isNotBlank),
        )
    }.getOrDefault(NotificationRules())

    fun save(context: Context, rules: NotificationRules) {
        runCatching {
            val o = JSONObject()
                .put("mutedPackages", JSONArray(rules.mutedPackages))
                .put("mutedKeywords", JSONArray(rules.mutedKeywords))
            rules.quietStart?.let { o.put("quietStart", it) }
            rules.quietEnd?.let { o.put("quietEnd", it) }
            file(context).writeText(o.toString())
        }
    }
}

/** Persisted notification rules. [quietStart]/[quietEnd] are "HH:mm" (24h local) or null = off. */
data class NotificationRules(
    val mutedPackages: List<String> = emptyList(),
    val mutedKeywords: List<String> = emptyList(),
    val quietStart: String? = null,
    val quietEnd: String? = null,
) {
    val quietHoursOn: Boolean get() = quietStart != null && quietEnd != null

    /** True when [minuteOfDay] (0–1439, local) falls inside the quiet window; end-exclusive, wraps midnight. */
    fun inQuietHours(minuteOfDay: Int): Boolean {
        if (!quietHoursOn) return false
        val start = parseMinute(quietStart!!) ?: return false
        val end = parseMinute(quietEnd!!) ?: return false
        if (start == end) return false
        return if (start < end) minuteOfDay in start until end
        else minuteOfDay >= start || minuteOfDay < end
    }

    companion object {
        fun parseMinute(hhmm: String): Int? {
            val t = runCatching { LocalTime.parse(hhmm.trim()) }.getOrNull() ?: return null
            return t.hour * 60 + t.minute
        }
    }
}

/** One recorded notification as this UI reads it: the listener's own record, unchanged. */
typealias RecordedNotification = ShiinaNotificationListener.Recorded

/**
 * Pure read-time filter + grouping over the listener's recorded items.
 * Everything here is derived from [RecordedNotification]s that actually exist
 * in `ShiinaNotificationListener.snapshot()` — nothing is invented.
 */
object NotificationReadModel {

    /** Listener record -> core proactive record (title/text fall back to "" as the core shape requires). */
    fun toCoreRecord(r: RecordedNotification): NoticeRecord = NoticeRecord(
        key = r.key,
        packageName = r.packageName,
        postedAtMs = r.postTimeMs,
        title = r.title.orEmpty(),
        text = r.text.orEmpty(),
    )

    /** Whether [r] passes the persisted rules at [nowMs] (default: now). */
    fun passes(r: RecordedNotification, rules: NotificationRules, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (r.packageName in rules.mutedPackages) return false
        val hay = (r.title.orEmpty() + "\n" + r.text.orEmpty()).lowercase()
        if (rules.mutedKeywords.any { it.isNotBlank() && hay.contains(it.lowercase()) }) return false
        if (rules.quietHoursOn) {
            val minute = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).let { it.hour * 60 + it.minute }
            // Quiet hours mute notifications that arrived during the window.
            val postedMinute = Instant.ofEpochMilli(r.postTimeMs).atZone(ZoneId.systemDefault()).let { it.hour * 60 + it.minute }
            if (rules.inQuietHours(postedMinute)) return false
            if (rules.inQuietHours(minute)) return false
        }
        return true
    }

    fun applyRules(items: List<RecordedNotification>, rules: NotificationRules, nowMs: Long = System.currentTimeMillis()): List<RecordedNotification> =
        items.filter { passes(it, rules, nowMs) }

    /**
     * De-duplicate by key using core [NoticeDedup] semantics (non-conversation
     * records: fresh when the post time differs from the last seen one).
     * The listener already keeps one entry per key; this is the honest
     * double-check so equal keys never render twice.
     */
    fun dedupByKey(items: List<RecordedNotification>): List<RecordedNotification> {
        val dedup = NoticeDedup()
        return items.filter { dedup.accept(toCoreRecord(it)) }
    }

    /** Group by package with real counts, newest group first by its latest item. */
    fun groupByApp(items: List<RecordedNotification>): List<Pair<String, List<RecordedNotification>>> =
        items.groupBy { it.packageName }
            .entries
            .sortedByDescending { e -> e.value.maxOfOrNull { it.postTimeMs } ?: 0L }
            .map { it.key to it.value.sortedByDescending { r -> r.postTimeMs } }

    /**
     * "While you were away": core [CatchUp.select] over the mapped records —
     * only items posted after both [enabledAtMs] and [lastLockedAtMs] count.
     * Returns groups by app with the real items, or empty when either
     * watermark is unknown (0), because then there is nothing honest to claim.
     */
    fun catchUpGroups(
        items: List<RecordedNotification>,
        enabledAtMs: Long,
        lastLockedAtMs: Long,
    ): List<Pair<String, List<RecordedNotification>>> {
        if (enabledAtMs <= 0L || lastLockedAtMs <= 0L) return emptyList()
        val core = items.map(::toCoreRecord)
        val selectedKeys = CatchUp.select(core, enabledAtMs, lastLockedAtMs).mapTo(HashSet()) { it.key }
        return groupByApp(items.filter { it.key in selectedKeys })
    }

    /**
     * Display title for a record, after core [NoticeShapes] shaping (WeChat/QQ
     * unread prefixes and "speaker: text" splits). The core record type is
     * what the rest of the proactive pipeline consumes, so the UI shows the
     * same shaped text instead of a second interpretation.
     */
    fun displayTitle(r: RecordedNotification): String {
        val shaped = NoticeShapes.apply(toCoreRecord(r))
        return shaped.title.ifBlank { shaped.text }.ifBlank { r.packageName }
    }

    fun displayText(r: RecordedNotification): String {
        val shaped = NoticeShapes.apply(toCoreRecord(r))
        val base = shaped.text.ifBlank { r.text.orEmpty() }
        val sender = shaped.sender
        return if (!sender.isNullOrBlank() && base.isNotBlank()) "$sender: $base" else base
    }
}
