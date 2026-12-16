package com.example.shiina.core.proactive

import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * One span-digest sentence (level 1): which app, which day (epoch day of the local date, taken from the newest stretch among the notifications it is based on), from when to when those notifications span,
 * how many stretches; [title] is these stretches' common conversation name (only when all agree, taken from the notifications themselves, not given by the model); [text] is the model's sentence (validated).
 * Notification raw text is not stored.
 */
@Serializable
data class DigestNote(
    val id: String,
    val packageName: String,
    val day: Long,
    val fromMs: Long,
    val toMs: Long,
    val count: Int,
    val title: String? = null,
    val text: String,
    /** When this sentence was written: sentences written after that day's daily digest was done (last night's notifications only caught up after unlock) require that day to be redone. */
    val madeAtMs: Long = 0,
)

/**
 * One sentence in a day/week/month digest, together with where it came from (tracked all the way down; deleting anything below removes this sentence too):
 * [notes] are the ids of the span digests it is based on (only ones still present: struck from here once a span digest expires away), [apps] are which apps those sentences came from,
 * [days] are which days' daily digests it is based on (week and month digest sentences only), [weeks] are which weeks' weekly digests it is based on (month digest sentences only).
 */
@Serializable
data class DigestLine(
    val text: String,
    val notes: List<String> = emptyList(),
    val apps: List<String> = emptyList(),
    val days: List<Long> = emptyList(),
    val weeks: List<Long> = emptyList(),
)

/** Weekly digest (level 3), monthly digest (level 4). */
enum class SpanKind { Week, Month }

/**
 * One week's or one month's digest. [start] is this week's Monday, this month's first day (epoch day of the local date).
 * [partial] true means an "up to now" digest the user asked for before the period ended; a complete copy is redone afterwards; [inputCount] is how many sentences were put in when making it.
 * [leftOut]: how many next-level sentences were too many for one request and were not put in -- this copy was not written from everything, and that must be stated when shown to tasks or the user.
 */
@Serializable
data class SpanDigest(
    val start: Long, val madeAtMs: Long, val lines: List<DigestLine>, val partial: Boolean = false, val inputCount: Int = 0,
    val leftOut: Int = 0,
    /** One overview sentence for this copy (given by the model together with the sentences, see [DayDigest.brief]); empty when absent. */
    val brief: String = "",
    /** Which apps' sentences the overview was written from (see [DayDigest.briefApps]). */
    val briefApps: List<String> = emptyList(),
    /** The user deleted this week's (month's) digest: only a marker recording "never remake automatically". See [DigestPool.deleteSpan]. */
    val removed: Boolean = false,
)

/** One sentence put into a week/month digest request: [from] is which day's daily digest (week digests) or which week's weekly digest (month digests) it came from. */
class SpanInput(val from: Long, val line: DigestLine)

/**
 * One day's daily digest (level 2). [partial] true is an "up to now" digest for a day not yet over, redone complete afterwards;
 * [noteCount] is how many span-digest sentences were put into the request when making it. [leftOut]: how many of this day's sentences were too many for one request and not put in --
 * this copy was not written from the whole day ("complete" only means the day is over), and that must be stated to tasks and the user; week and month digests build on it and inherit the gap.
 */
@Serializable
data class DayDigest(
    val day: Long, val madeAtMs: Long, val lines: List<DigestLine>, val partial: Boolean = false, val noteCount: Int = 0,
    val leftOut: Int = 0,
    /**
     * One overview sentence for this copy: given by the model together with the sentences, for the on-page index, not handed to tasks. It describes all sentences in this copy and points at none,
     * so whenever a sentence in this copy is removed (its basis deleted, an app cleared), the overview is cleared with it -- kept, it would retain the deleted matter;
     * when a span digest is deleted, a day (week) digest is deleted, or an app is cleared, the overviews of every copy governing that day are cleared too (see [DigestPool.clearBriefs]).
     * Empty when absent (model did not give one, invalid, or cleared).
     */
    val brief: String = "",
    /**
     * Which apps' sentences the overview was written from: the apps of all sentences sent to the model, not just the kept ones. When clearing an app it is recognized by this --
     * the apps recorded on kept sentences do not suffice: the model may have written extra sentences that were not kept, among which this app was mentioned and the overview followed; span digests also only last a few days,
     * after which there is no way to re-derive which apps this day had. Empty when there is no overview.
     */
    val briefApps: List<String> = emptyList(),
    /** The user deleted this day's daily digest: only a marker (no sentences), recording "never remake automatically". See [DigestPool.deleteDay]. */
    val removed: Boolean = false,
)

/** What stored day-message digests look like. */
@Serializable
data class DigestData(
    val version: Int = 1,
    val notes: List<DigestNote> = emptyList(),
    val days: List<DayDigest> = emptyList(),
    val weeks: List<SpanDigest> = emptyList(),
    val months: List<SpanDigest> = emptyList(),
)

/**
 * What day-message digests have accumulated: pure logic, not thread-safe (use it on ProactiveRuntime's serial coroutine).
 * Span-digest sentences (level 1) are only added, never rewritten, kept [LearnTuning.NOTES_KEEP_DAYS] days;
 * daily digests (level 2) one per day, kept [LearnTuning.DAYS_KEEP] days; weekly digests (level 3) one per week, kept [LearnTuning.WEEKS_KEEP_DAYS] days;
 * monthly digests (level 4) one per month, kept [LearnTuning.MONTHS_KEEP_DAYS] days. When a higher level is done, lower levels are not deleted: they remain checkable.
 *
 * Each level takes only the next level's sentences as input (week uses daily digests, month uses weekly digests), made only after its period ends; when a lower level is redone later, the level above is redone too.
 * A week is Monday to Sunday; a week counts into the month it ends (Sunday) in.
 *
 * Deletion propagates upward: deleting a span-digest sentence, a day's daily digest, a week's weekly digest, or clearing an app removes, in every level above, the sentences based on it
 * (merged sentences still carry what it said). Expiry deletion does not propagate upward: higher levels exist precisely to outlive lower ones.
 *
 * Once deleted, never remade automatically: after the user deletes a day's, a week's, or a month's digest, a "deleted" marker (no sentences) remains there, and afterwards it is never remade automatically, however much it is still owed,
 * however many new sentences arrive, or however often lower levels are redone; only the user's own renewed request for an "up to now" copy remakes it (the marker then goes away).
 * The marker counts as absent for everyone: readers ([days], [day], [spans], [span]) cannot see it, and higher levels neither take it as input nor redo because of it.
 * The marker is kept as long as that level's digests; clearing everything clears it too.
 */
class DigestPool(data: DigestData = DigestData(), private val newId: () -> String = { "d" + UUID.randomUUID().toString().replace("-", "").take(12) }) {
    private val notes = ArrayList<DigestNote>(data.notes)
    private val days = LinkedHashMap<Long, DayDigest>().apply { data.days.forEach { put(it.day, it) } }
    private val weeks = LinkedHashMap<Long, SpanDigest>().apply { data.weeks.forEach { put(it.start, it) } }
    private val months = LinkedHashMap<Long, SpanDigest>().apply { data.months.forEach { put(it.start, it) } }

    fun data(): DigestData = DigestData(
        notes = notes.toList(), days = days.values.sortedBy { it.day },
        weeks = weeks.values.sortedBy { it.start }, months = months.values.sortedBy { it.start },
    )

    /** Each day's daily digest, newest first (user-deleted ones excluded). */
    fun days(): List<DayDigest> = days.values.filter { !it.removed }.sortedByDescending { it.day }

    fun day(day: Long): DayDigest? = days[day]?.takeIf { !it.removed }

    /** Which days' daily digests were deleted by the user (the page must state "deleted, will not be remade automatically"). */
    fun removedDays(): Set<Long> = days.values.filter { it.removed }.mapTo(HashSet()) { it.day }

    /** Whether this day's daily digest was deleted by the user (never remade automatically). */
    fun dayRemoved(day: Long): Boolean = days[day]?.removed == true

    /** Which weekly (monthly) digests were deleted by the user (the page must state "deleted, will not be remade automatically"). */
    fun removedSpans(kind: SpanKind): Set<Long> = store(kind).values.filter { it.removed }.mapTo(HashSet()) { it.start }

    /**
     * Which day is due a daily digest: the earliest day before [today] that has span digests, is recognized by [settled]'s days, and either has no complete daily digest yet,
     * or new sentences for this day were written after the complete copy was made (yesterday's digest was made at unlock first, last night's notifications only caught up afterwards: it must be redone, otherwise those sentences are in no copy at all).
     * [settled] says whether all of this day's notifications have had span digests made (ones still pending wait first, otherwise the digest covers half a day). Null when none.
     */
    fun dueDay(today: Long, settled: (Long) -> Boolean): Long? = notes.asSequence().map { it.day }.distinct().sorted()
        .firstOrNull { it < today && needsDigest(it) && settled(it) }

    private fun needsDigest(day: Long): Boolean {
        val d = days[day] ?: return true
        // Deleted by the user: never remake automatically.
        if (d.removed) return false
        return d.partial || notes.any { it.day == day && it.madeAtMs > d.madeAtMs }
    }

    /**
     * Sentences for [day] sent to level 2: oldest to newest by time, at most [LearnTuning.DAY_NOTES_MAX]. Beyond that, apps take turns, each app keeping its newest first:
     * so one talkative app cannot crowd out other apps' whole day (taking only the last sentences would erase the morning entirely). Ones not put in are counted by [setDay].
     */
    fun dayInput(day: Long): List<DigestNote> {
        val all = notes(day)
        if (all.size <= LearnTuning.DAY_NOTES_MAX) return all
        val byApp = all.groupBy { it.packageName }.values.map { it.asReversed() }
        val picked = HashSet<String>()
        var round = 0
        while (picked.size < LearnTuning.DAY_NOTES_MAX && byApp.any { round < it.size }) {
            for (app in byApp) {
                if (picked.size >= LearnTuning.DAY_NOTES_MAX) break
                app.getOrNull(round)?.let { picked += it.id }
            }
            round++
        }
        return all.filter { it.id in picked }
    }

    /**
     * Records one day's daily digest, replacing that day's previous copy. [input] is the sentences sent out (indices correspond to [NoteSignal.entries]).
     * Records even when there are no sentences at all (that day was done; nothing was worth saying).
     */
    fun setDay(day: Long, input: List<DigestNote>, lines: List<NoteSignal>, nowMs: Long, partial: Boolean, brief: String? = null) {
        val alive = notes.mapTo(HashSet()) { it.id }
        val out = lines.mapNotNull { l ->
            val cited = l.entries.distinct().filter { it in input.indices }.map { input[it] }
            // Among the basis sentences there are ones already gone (that app was cleared while the request was in flight): drop the whole sentence. Merely striking it from the basis does not suffice,
            // the sentence's text still carries that app's matter.
            if (cited.isEmpty() || l.text.isBlank() || cited.any { it.id !in alive }) null
            else DigestLine(l.text, cited.map { it.id }, cited.map { it.packageName }.distinct())
        }
        // The making time is no earlier than the newest basis sentence's writing time: otherwise "new sentences" would appear right after finishing.
        days[day] = DayDigest(
            day, maxOf(nowMs, input.maxOfOrNull { it.madeAtMs } ?: 0), out, partial, input.size,
            leftOut = (notes.count { it.day == day } - input.size).coerceAtLeast(0),
            // Among the sentences sent out there are ones deleted while the request was in flight: the overview was written from all of them and may be describing the deleted one -- even when no kept sentence is missing
            // (the model wrote extra sentences that were not kept, among which it cited this one; the overview mentioned it too), do not keep it.
            brief = if (input.all { it.id in alive }) kept(brief, out.size, lines.size) else "",
        ).let { d -> if (d.brief.isEmpty()) d else d.copy(briefApps = input.map { it.packageName }.distinct()) }
    }

    // ---- Weekly digests (level 3), monthly digests (level 4) ----

    private fun store(kind: SpanKind) = if (kind == SpanKind.Week) weeks else months

    /** Each week's (month's) digest, newest first (user-deleted ones excluded). */
    fun spans(kind: SpanKind): List<SpanDigest> = store(kind).values.filter { !it.removed }.sortedByDescending { it.start }

    fun span(kind: SpanKind, start: Long): SpanDigest? = store(kind)[start]?.takeIf { !it.removed }

    /** One lower-level copy: which day (week), when made, whether "up to now", its sentences, and how many it itself left out when made. */
    private class Lower(val key: Long, val madeAtMs: Long, val partial: Boolean, val lines: List<DigestLine>, val leftOut: Int)

    /**
     * This week's (month's) lower-level copies: a week's daily digests, a month's weekly digests (ending in this month); oldest to newest.
     * User-deleted copies do not count: not used as input, not counted as "finished lower level", and their time does not count as "lower level redone".
     */
    private fun lower(kind: SpanKind, start: Long): List<Lower> = when (kind) {
        SpanKind.Week -> days.values.filter { !it.removed && weekOf(it.day) == start }.sortedBy { it.day }.map { Lower(it.day, it.madeAtMs, it.partial, it.lines, it.leftOut) }
        SpanKind.Month -> weeks.values.filter { !it.removed && monthOfWeek(it.start) == start }.sortedBy { it.start }.map { Lower(it.start, it.madeAtMs, it.partial, it.lines, it.leftOut) }
    }

    /** When complete lower-level copies were finished (empty when there are none): whether a higher level exists and whether it needs redoing looks only at complete ones. */
    private fun settledLower(kind: SpanKind, start: Long): List<Long> = lower(kind, start).filter { !it.partial }.map { it.madeAtMs }

    /** Whether this week (month) needs (re)making: the lower level has complete copies, and this level has none yet, only an "up to now" one, or the lower level was redone after this was made. */
    private fun needsSpan(kind: SpanKind, start: Long): Boolean {
        val made = settledLower(kind, start)
        if (made.isEmpty()) return false
        val d = store(kind)[start] ?: return true
        // Deleted by the user: never remake automatically.
        if (d.removed) return false
        return d.partial || made.any { it > d.madeAtMs }
    }

    /** This day still owes a daily digest (it has sentences, but no complete one, or new sentences arrived after making it). */
    private fun dayOwed(day: Long): Boolean = notes.any { it.day == day } && needsDigest(day)

    /** This week still owes a weekly digest: it needs (re)making, or it contains days still owing a daily digest (once those are done, this week is made). */
    private fun weekOwed(week: Long): Boolean = needsSpan(SpanKind.Week, week) || (week..week + 6).any(::dayOwed)

    /**
     * Which week is due a weekly digest: the earliest week needing (re)making before the week containing [today]. Every day of this week is first asked via [waitForDay]
     * (that day, and whether it still owes a daily digest): when told to wait, this week is not made yet -- owed days wait for completion, ones that have failed several tries are no longer waited for,
     * and days with notifications not yet span-digested also wait. [skip] says this week has failed several tries and is skipped this time. Null when none.
     */
    fun dueWeek(today: Long, waitForDay: (day: Long, owed: Boolean) -> Boolean, skip: (Long) -> Boolean): Long? {
        val thisWeek = weekOf(today)
        return days.keys.asSequence().map(::weekOf).distinct().sorted().firstOrNull { w ->
            w < thisWeek && needsSpan(SpanKind.Week, w) && !skip(w) && (w..w + 6).none { waitForDay(it, dayOwed(it)) }
        }
    }

    /**
     * Which month is due a monthly digest: the earliest month needing (re)making before the month containing [today]. Every week of this month (ending in this month) is first asked via [waitForWeek]
     * (that week, and whether it still owes a weekly digest): when told to wait, this month is not made yet. [skip] says this month is skipped this time. Null when none.
     */
    fun dueMonth(today: Long, waitForWeek: (week: Long, owed: Boolean) -> Boolean, skip: (Long) -> Boolean): Long? {
        val thisMonth = monthOf(today)
        // Weeks with anything in this month: those with daily digests, those with sentences.
        val known = (days.keys.asSequence() + notes.asSequence().map { it.day }).map(::weekOf).distinct().toList()
        return weeks.keys.asSequence().map(::monthOfWeek).distinct().sorted().firstOrNull { m ->
            m < thisMonth && needsSpan(SpanKind.Month, m) && !skip(m) &&
                known.none { w -> monthOfWeek(w) == m && waitForWeek(w, weekOwed(w)) }
        }
    }

    /** Whether today's daily digest should be (re)made first before digesting upward: today has sentences, but no daily digest, or new sentences arrived after making it. */
    /**
     * Whether today's "up to now" daily digest should be made automatically (thresholds in the [LearnTuning.TODAY_AUTO_MIN_NOTES] group).
     * One deleted by the user today is not automatically brought back.
     */
    fun todayAutoDue(today: Long, nowMs: Long): Boolean {
        val d = days[today]
        if (d?.removed == true) return false
        if (d != null && nowMs - d.madeAtMs < LearnTuning.TODAY_AUTO_INTERVAL_MS) return false
        val fresh = notes.filter { it.day == today && (d == null || it.madeAtMs > d.madeAtMs) }
        if (fresh.size < LearnTuning.TODAY_AUTO_MIN_NOTES) return false
        return fresh.size >= LearnTuning.TODAY_AUTO_READY_NOTES || nowMs - fresh.minOf { it.madeAtMs } >= LearnTuning.TODAY_AUTO_WAIT_MS
    }

    fun todayStale(today: Long): Boolean {
        val d = days[today]
        // Today's was deleted by the user: requesting this week or month does not incidentally remake it.
        if (d?.removed == true) return false
        return notes.any { it.day == today && (d == null || it.madeAtMs > d.madeAtMs) }
    }

    /**
     * Input sent to the week (month) digest: the lower level's copies' sentences, oldest to newest. When [withPartial] is false only complete copies (automatic making does not take partial copies as input).
     * Total characters at most [LearnTuning.SPAN_INPUT_CHARS]: beyond that, copies take turns, each keeping its earlier-ranked sentences (the lower level is ordered by importance).
     */
    fun spanInput(kind: SpanKind, start: Long, withPartial: Boolean): List<SpanInput> {
        val groups = lower(kind, start).filter { withPartial || !it.partial }.map { it.key to it.lines.filter { l -> l.text.isNotBlank() } }
        val taken = IntArray(groups.size)
        var chars = 0
        var round = 0
        var full = false
        while (!full && groups.indices.any { round < groups[it].second.size }) {
            for (i in groups.indices) {
                val line = groups[i].second.getOrNull(round) ?: continue
                if (chars > 0 && chars + line.text.length > LearnTuning.SPAN_INPUT_CHARS) { full = true; break }
                taken[i] = round + 1
                chars += line.text.length
            }
            round++
        }
        return groups.flatMapIndexed { i, (from, lines) -> lines.take(taken[i]).map { SpanInput(from, it) } }
    }

    /**
     * Records one week's (one month's) digest, replacing the previous copy. [input] is the sentences sent out (indices correspond to [NoteSignal.entries]).
     * Records even when there are no sentences at all (done; nothing worth saying). Every sentence records its provenance all the way down: which days (weeks), which span digests, which apps it is based on.
     */
    fun setSpan(kind: SpanKind, start: Long, input: List<SpanInput>, lines: List<NoteSignal>, nowMs: Long, partial: Boolean, brief: String? = null) {
        val alive = notes.mapTo(HashSet()) { it.id }
        // Whether a sent-out sentence still exists: recognized by text and apps, not by whole-record comparison -- when a span digest expires while the request is in flight, ids on the sentence get struck off, but the sentence itself is unchanged.
        fun there(i: SpanInput): Boolean = when (kind) {
            SpanKind.Week -> days[i.from]?.lines
            SpanKind.Month -> weeks[i.from]?.lines
        }?.any { it.text == i.line.text && it.apps == i.line.apps } == true
        val out = lines.mapNotNull { l ->
            val cited = l.entries.distinct().filter { it in input.indices }.map { input[it] }
            // Among the basis sentences there are ones already gone (deleted while the request was in flight, its app cleared): drop the whole sentence.
            if (cited.isEmpty() || l.text.isBlank() || cited.any { !there(it) }) null
            else DigestLine(
                l.text,
                notes = cited.flatMap { it.line.notes }.distinct().filter { it in alive },
                apps = cited.flatMap { it.line.apps }.distinct(),
                days = if (kind == SpanKind.Week) cited.map { it.from }.distinct() else cited.flatMap { it.line.days }.distinct(),
                weeks = if (kind == SpanKind.Month) cited.map { it.from }.distinct() else emptyList(),
            )
        }
        // The making time is no earlier than any lower-level copy's finishing time: otherwise "lower level redone" would appear right after finishing.
        val made = maxOf(nowMs, lower(kind, start).maxOfOrNull { it.madeAtMs } ?: 0)
        // How many sentences the lower level had in total and how many were put in: the difference is what did not fit. Sentences the lower level itself left out when made also count --
        // a weekly digest written from an incomplete daily digest likewise did not see the whole week.
        val used = lower(kind, start).filter { partial || !it.partial }
        val available = used.sumOf { l -> l.lines.count { it.text.isNotBlank() } }
        store(kind)[start] = SpanDigest(
            start, made, out, partial, input.size,
            leftOut = (available - input.size).coerceAtLeast(0) + used.sumOf { it.leftOut },
            // As in [setDay]: among sentences sent out there are ones gone while the request was in flight (that day's or week's digest deleted, its app cleared), so drop the overview.
            brief = if (input.all(::there)) kept(brief, out.size, lines.size) else "",
        ).let { d -> if (d.brief.isEmpty()) d else d.copy(briefApps = input.flatMap { it.line.apps }.distinct()) }
    }

    /**
     * The user deletes one week's (one month's) digest: a "deleted" marker remains in place and it is never remade automatically; when a weekly digest is deleted, month-digest sentences based on it are removed together.
     * Returns false when there is no such copy, or it was already deleted.
     */
    fun deleteSpan(kind: SpanKind, start: Long): Boolean {
        val d = store(kind)[start]?.takeIf { !it.removed } ?: return false
        store(kind)[start] = SpanDigest(start, d.madeAtMs, emptyList(), removed = true)
        if (kind == SpanKind.Week) {
            dropLines(fromDays = false) { start in it.weeks }
            // Clear the month digest's overview together (that Monday falls in this week and month).
            clearBriefs(start, fromDay = false)
        }
        return true
    }

    /**
     * [day]'s matters were deleted: that day's, its week's, and its month's overviews are all cleared, whether or not they lost sentences thereby.
     * An overview may mention sentences the model wrote extra and that were not kept ([NoteDrop.OverLimit]); such sentences have no record to consult, so deleting them can only clear the overview along with them.
     * When [fromDay] is false only week and month are cleared. Returns true when anything was cleared.
     */
    private fun clearBriefs(day: Long, fromDay: Boolean = true): Boolean {
        var changed = false
        if (fromDay) days[day]?.takeIf { it.brief.isNotEmpty() }?.let { days[day] = it.copy(brief = ""); changed = true }
        val week = weekOf(day)
        weeks[week]?.takeIf { it.brief.isNotEmpty() }?.let { weeks[week] = it.copy(brief = ""); changed = true }
        val month = monthOfWeek(week)
        months[month]?.takeIf { it.brief.isNotEmpty() }?.let { months[month] = it.copy(brief = ""); changed = true }
        return changed
    }

    /** The overview is kept only when the kept sentences lost none and there is at least one (sentences whose basis vanished while the request was in flight are dropped whole, see [setDay]). */
    private fun kept(brief: String?, stored: Int, given: Int): String = if (stored > 0 && stored == given) brief.orEmpty() else ""

    /**
     * Removes sentences matching [gone] in every level above: when [fromDays] is true starting from daily digests, otherwise only week and month. Returns true when anything was removed.
     * A copy that lost sentences has its overview cleared with it (see [DayDigest.brief]).
     */
    private fun dropLines(fromDays: Boolean, gone: (DigestLine) -> Boolean): Boolean {
        var changed = false
        if (fromDays) for ((k, d) in days.entries.toList()) {
            val left = d.lines.filterNot(gone)
            if (left.size != d.lines.size) { days[k] = d.copy(lines = left, brief = ""); changed = true }
        }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) {
            val left = d.lines.filterNot(gone)
            if (left.size != d.lines.size) { m[k] = d.copy(lines = left, brief = ""); changed = true }
        }
        return changed
    }

    fun all(): List<DigestNote> = notes.toList()

    /** One day's sentences, oldest to newest by their basis notifications' times. */
    fun notes(day: Long): List<DigestNote> = notes.filter { it.day == day }.sortedBy { it.fromMs }

    /**
     * Records one batch of span digests. [entries] is that batch as sent out (indices correspond to [NoteSignal.entries]); the app is our batching, not from the model.
     * Returns how many were newly recorded.
     */
    fun add(packageName: String, entries: List<NoticeEntry>, signals: List<NoteSignal>, zone: ZoneId, nowMs: Long = 0): Int {
        var added = 0
        for (s in signals) {
            val cited = s.entries.distinct().filter { it in entries.indices }.map { entries[it] }
            if (cited.isEmpty() || s.text.isBlank()) continue
            val from = cited.minOf { it.atMs }
            val to = cited.maxOf { it.atMs }
            val title = cited.map { it.title }.distinct().singleOrNull()?.takeIf(String::isNotBlank)
                ?.let { ContactIdentity.displayName(it) }
            var id = newId()
            while (notes.any { it.id == id }) id = newId()
            notes += DigestNote(id, packageName, TopicPool.dayOf(to, zone), from, to, cited.size, title, s.text, nowMs)
            added++
        }
        return added
    }

    /**
     * Removes those outside the retention period ([today] is today's epoch day). Returns true when anything was removed. Expiry does not propagate upward: higher levels' sentences stay.
     *
     * All four levels share one algorithm: a copy is kept N days counted from the last day it governs, and removed on day N+1 -- a sentence's and a daily digest's last day is that day,
     * a weekly digest's is Sunday, a monthly digest's is that month's last day. (Counting a monthly digest from the month's start would delete it nearly a month earlier than the other three levels.)
     */
    fun expire(today: Long): Boolean {
        val a = notes.removeAll { it.day < today - LearnTuning.NOTES_KEEP_DAYS }
        val b = days.keys.removeAll { it < today - LearnTuning.DAYS_KEEP }
        val c = weeks.keys.removeAll { it + 6 < today - LearnTuning.WEEKS_KEEP_DAYS }
        val d = months.keys.removeAll { lastDayOfMonth(it) < today - LearnTuning.MONTHS_KEEP_DAYS }
        // Span digests deleted by expiry are struck from every level's sentences' bases: they can no longer be deleted individually, so keeping their ids only wastes space.
        if (a) forgetDeadNotes()
        return a || b || c || d
    }

    /** The last day of [monthStart]'s month (epoch day). */
    private fun lastDayOfMonth(monthStart: Long): Long = java.time.LocalDate.ofEpochDay(monthStart).plusMonths(1).toEpochDay() - 1

    private fun forgetDeadNotes() {
        val alive = notes.mapTo(HashSet()) { it.id }
        fun trim(lines: List<DigestLine>): List<DigestLine>? =
            if (lines.none { l -> l.notes.any { it !in alive } }) null else lines.map { l -> l.copy(notes = l.notes.filter { it in alive }) }
        for ((k, d) in days.entries.toList()) trim(d.lines)?.let { days[k] = d.copy(lines = it) }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) trim(d.lines)?.let { m[k] = d.copy(lines = it) }
    }

    /** An app no longer digested: its span digests are removed; day/week/month digest sentences based on it are removed too (even when also based on other apps). Returns true when anything changed. */
    fun removePackages(keep: (String) -> Boolean): Boolean {
        // The days it has sentences on: even when no kept sentence is based on it, its overview is cleared (see [clearBriefs]).
        val touched = notes.filter { !keep(it.packageName) }.mapTo(HashSet()) { it.day }
        val a = notes.removeAll { !keep(it.packageName) }
        val b = dropLines(fromDays = true) { line -> !line.apps.all(keep) }
        var c = false
        for (day in touched) if (clearBriefs(day)) c = true
        // Days whose span digests have already expired away cannot be found this way: recognized by the overview's own recorded provenance. An overview with no recorded provenance (stored before this field existed)
        // cannot tell whose writing it follows, so it is cleared when an app is cleared.
        fun stale(brief: String, apps: List<String>) = brief.isNotEmpty() && (apps.isEmpty() || !apps.all(keep))
        for ((k, d) in days.entries.toList()) if (stale(d.brief, d.briefApps)) { days[k] = d.copy(brief = "", briefApps = emptyList()); c = true }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) {
            if (stale(d.brief, d.briefApps)) { m[k] = d.copy(brief = "", briefApps = emptyList()); c = true }
        }
        return a || b || c
    }

    /**
     * The user deletes one day's daily digest: a "deleted" marker remains in place and it is never remade automatically (even if that day's notifications are caught up later);
     * week and month digest sentences based on this day are removed together. Returns false when there is no such copy, or it was already deleted.
     */
    fun deleteDay(day: Long): Boolean {
        val d = days[day]?.takeIf { !it.removed } ?: return false
        days[day] = DayDigest(day, d.madeAtMs, emptyList(), removed = true)
        dropLines(fromDays = false) { day in it.days }
        clearBriefs(day, fromDay = false)
        return true
    }

    /**
     * The user deletes one span-digest sentence. Day/week/month digest sentences based on it are removed too: a merged sentence still carries what it said, so deleting only this one amounts to deleting nothing.
     * Returns true when anything changed.
     */
    fun delete(id: String): Boolean {
        val day = notes.firstOrNull { it.id == id }?.day ?: return false
        notes.removeAll { it.id == id }
        dropLines(fromDays = true) { id in it.notes }
        clearBriefs(day)
        return true
    }

    fun clear(): Boolean {
        if (notes.isEmpty() && days.isEmpty() && weeks.isEmpty() && months.isEmpty()) return false
        notes.clear()
        days.clear()
        weeks.clear()
        months.clear()
        return true
    }

    companion object {
        /** The Monday of the week containing this day (epoch day; 1970-01-01 was a Thursday). */
        fun weekOf(day: Long): Long = day - Math.floorMod(day + 3, 7L)

        /** The first day of the month containing this day (epoch day). */
        fun monthOf(day: Long): Long = java.time.LocalDate.ofEpochDay(day).withDayOfMonth(1).toEpochDay()

        /** Which month this week (given its Monday) counts into: the month it ends (Sunday) in. */
        fun monthOfWeek(week: Long): Long = monthOf(week + 6)

        /**
         * Which days a month (given its first day) monthly digest actually governs: from the Monday of the first week counted into it, to the Sunday of the last week counted into it.
         * So the month's start may carry the previous month's last days, and the last days of the month (that week ends in the next month) count into the next month.
         */
        fun monthCover(month: Long): LongRange {
            val next = java.time.LocalDate.ofEpochDay(month).plusMonths(1).toEpochDay()
            val lastWeek = weekOf(next - 1).let { if (it + 6 < next) it else it - 7 }
            return weekOf(month)..lastWeek + 6
        }
    }
}
