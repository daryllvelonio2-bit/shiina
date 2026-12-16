package com.example.shiina.core.proactive

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

/**
 * One notification's (by key) triage result at a given post time. When the key's post time changes (the notification updated) it no longer counts; after being judged, a key's update cools down first
 * (see [TriagePlanner.cooldownMs]), then becomes pending again at expiry; during cooling the UI still shows the old result.
 */
sealed interface TriageMark {
    val postedAtMs: Long

    data class Done(override val postedAtMs: Long, val verdict: TriageVerdict) : TriageMark
    /** That batch's request failed; no automatic retry, waiting for the user to tap "try again". */
    data class Failed(override val postedAtMs: Long) : TriageMark
}

/** Whether a batch should be sent now. */
sealed interface TriagePlan {
    data class Send(val packageName: String) : TriagePlan
    /** Pending items are waiting for this app to accumulate a batch, or judged notifications are cooling with new content; look again at [atMs] (the earliest). */
    data class WaitUntil(val atMs: Long) : TriagePlan
    data class Idle(val why: Why) : TriagePlan

    enum class Why { Locked, Nothing, BudgetUsedUp, Busy, InFlight }
}

/** One app's pending items: when it first had pending items, and how many. */
data class PendingApp(val firstAtMs: Long, val count: Int)

/** The UI's numbers: pending (excluding in-flight), judged, failed, in-flight, cooling (judged, then new content, not yet due for re-judgment). */
data class TriageCounts(val pending: Int = 0, val judged: Int = 0, val failed: Int = 0, val sending: Int = 0, val cooling: Int = 0)

/**
 * Triage state: which notifications are pending, batching by app, each app's daily cap on "worth surfacing" conversations, each item's result, and "retry failed". Pure logic,
 * touching nothing beyond time; the caller (the app's serial coroutine) [sync]s the inbox on every change first, then asks [plan].
 * Results live only in memory, following the inbox: keys gone from the inbox lose their results too. Notification text is handed out only through [begin], never stored here separately.
 *
 * Only one batch in flight at a time; on lock or turn-off the caller cancels the request and [abort]s, and that batch stays pending, not counted as failed.
 *
 * Cooling: chat-class apps repost the same notification (same key) on every incoming message. After a key is judged, its updates do not become pending immediately; they first wait for cooling to end
 * (counted from this judgment; duration depends only on our own verdicts and counts, see [cooldownMs]; ones judged worth surfacing and updated during the request count as ignore/remember,
 * see [finish]), and only become pending at expiry when there is new content, batching as usual, carrying the text accumulated meanwhile in one request. Cooling is not timed: [plan] gives
 * [TriagePlan.WaitUntil] at expiry, and the caller only times on unlock.
 * The user handling it (the key gone from the inbox: opened, dismissed, app deselected, cleared) forgets its cooling and counts, and the same key starts over afterwards.
 *
 * Failures also pause: failed requests count toward the daily request count too, and a broken model plus a constantly talking chat would otherwise send every 20 seconds.
 * After a batch fails, each of its keys pauses 2, 5, 15, then 30 minutes by consecutive failure count ([BACKOFF_MS]); updates during the pause do not become pending (the UI still shows "triage failed",
 * counted as failed); at expiry new content batches and re-judges as usual, without new content it stays failed with no automatic retry. One successful judgment zeroes the failure count.
 * "Try again" sends immediately whatever the pause state; failing again pauses onward from the incremented count.
 * A brand-new key (while another key of this app is paused) batches and sends as usual: with a broken model each new conversation still sends one request, which is acceptable, backed by the daily request cap.
 */
class TriagePlanner(
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val windowMs: Long = WINDOW_MS,
    private val batchMax: Int = NoticeTriage.MAX_BATCH,
    /** At most this many different conversations surfaced per app per day; default [SURFACE_CAP_PER_APP]. */
    private val surfaceCap: Int = SURFACE_CAP_PER_APP,
) {

    private val marks = HashMap<String, TriageMark>()
    /** Cooling for judged-or-failed keys (failures pause a stretch), recorded separately from [marks]; keys gone from the inbox are dropped with it. */
    private val cools = HashMap<String, Cool>()
    /** Time of the most recent [sync] / [plan]: cooling expiry is computed from it. */
    private var nowMs = Long.MIN_VALUE
    private val firstAt = HashMap<String, Long>()
    private var records: List<NoticeRecord> = emptyList()
    private var history: Map<String, List<NoticeLine>> = emptyMap()
    /** The in-flight batch: (key, post time) pairs, and its app. */
    private var inFlight: List<Pair<String, Long>>? = null
    private var inFlightPackage: String? = null
    /**
     * Today's keys judged worth surfacing per app (key fingerprints only, memory only); counted by conversation, the same key judged worth surfacing again takes no new slot.
     * Recorded separately from [marks]: results being cleared, or a key leaving and returning to the inbox, never resets the cap.
     */
    private val surfaced = HashMap<String, HashSet<Long>>()
    private var surfacedDay = Long.MIN_VALUE
    /** The day a request discovered today's proactive budget was spent; nothing is sent that day. */
    private var budgetOutDay: Long? = null

    /** The inbox's current form; drops results and cooling for keys no longer in the inbox, records when cooling keys first gained new content and each app's earliest pending time. */
    fun sync(snapshot: NoticeInbox.Snapshot, nowMs: Long) {
        records = snapshot.records
        history = snapshot.history
        val keys = records.mapTo(HashSet()) { it.key }
        marks.keys.retainAll(keys)
        cools.keys.retainAll(keys)
        // Keys the user handled during the request no longer record results (later the same key again is a new item and must not carry cooling).
        inFlight = inFlight?.filter { it.first in keys }
        for (r in records) {
            val c = cools[r.key] ?: continue
            if (c.newerAtMs == null && mark(r) == null && !sending(r)) cools[r.key] = c.copy(newerAtMs = nowMs)
        }
        refresh(nowMs)
    }

    /** The result for this record (this post time); null when absent, or from an earlier one. */
    fun mark(record: NoticeRecord): TriageMark? = marks[record.key]?.takeIf { it.postedAtMs == record.postedAtMs }

    /** A copy of existing results, for the UI: one whose [TriageMark.postedAtMs] matches the record is this one's result, one older than the record is the result from before the new content. */
    fun marks(): Map<String, TriageMark> = HashMap(marks)

    /** Pending: this post time has no result yet, is not in flight, and is not cooling. */
    fun pending(): List<NoticeRecord> = records.filter { unjudged(it) && !cooling(it) }

    /** Cooling: judged, then gained new content, not yet due for re-judgment. */
    fun cooling(): List<NoticeRecord> = records.filter { unjudged(it) && cooling(it) }

    fun pendingApps(): Map<String, PendingApp> = pending().groupBy { it.packageName }
        .mapValues { (pkg, list) -> PendingApp(firstAt[pkg] ?: Long.MAX_VALUE, list.size) }

    fun counts(): TriageCounts {
        var judged = 0
        var failed = 0
        for (r in records) when (mark(r)) {
            is TriageMark.Done -> judged++
            is TriageMark.Failed -> failed++
            null -> {}
        }
        // Paused after a failed judgment and gained new content: still failed on the UI, counted as failed.
        val (heldFailed, cooling) = cooling().partition { marks[it.key] is TriageMark.Failed }
        return TriageCounts(pending().size, judged, failed + heldFailed.size, inFlight?.size ?: 0, cooling.size)
    }

    val inFlightNow: Boolean get() = inFlight != null

    /** Which app the in-flight batch belongs to; null when nothing is in flight. */
    val inFlightApp: String? get() = inFlightPackage

    /** What to do now. [budgetLeft] is whether the ledger still has room; a day discovered spent at request time ([budgetExhausted]) also counts as no room. */
    fun plan(unlocked: Boolean, busy: Boolean, budgetLeft: Boolean, nowMs: Long): TriagePlan {
        refresh(nowMs)
        if (unlocked && inFlight != null) return TriagePlan.Idle(TriagePlan.Why.InFlight)
        val left = budgetLeft && budgetOutDay != dayOf(nowMs)
        val wake = cooling().mapNotNull { cools[it.key]?.untilMs }.minOrNull()
        return decide(unlocked, busy, left, pendingApps(), nowMs, windowMs, batchMax, wake)
    }

    /** Begins sending a batch for [packageName]: its earliest at most [batchMax] pending items, with each one's earlier texts. */
    fun begin(packageName: String): List<TriageItem> {
        check(inFlight == null) { "one batch at a time" }
        val batch = pending().filter { it.packageName == packageName }.sortedBy { it.postedAtMs }.take(batchMax)
        if (batch.isEmpty()) return emptyList()
        inFlight = batch.map { it.key to it.postedAtMs }
        inFlightPackage = packageName
        // This round's new content has been handed out; later new content starts its own origin.
        batch.forEach { r -> cools[r.key]?.let { cools[r.key] = it.copy(newerAtMs = null) } }
        return batch.map { TriageItem(it, history[it.key].orEmpty()) }
    }

    /**
     * This batch finished: record only what is still in the inbox; when this app's daily cap of distinct surfaced conversations is reached, new keys judged worth surfacing
     * are recorded as ignore (built-in note); keys already counted today still surface. Results are recorded at the sent-out post time; ones updated during the request
     * still cool down from now (otherwise a constantly talking chat would redo every batch), and new content is judged when cooling expires.
     * One judged worth surfacing then: its result mismatches the new post time, the reminder cannot come out ([NoticeHints] only accepts matching ones), and cooling counts by the ignore/remember stepwise durations,
     * not the already-surfaced [SURFACE_COOLDOWN_MS].
     * [sync] once first, so inbox changes during the request count.
     */
    fun finish(verdicts: Map<String, TriageVerdict>, nowMs: Long) {
        val batch = takeBatch() ?: return
        val pkg = inFlightPackage.also { inFlightPackage = null } ?: return
        rollDay(nowMs)
        for ((key, posted) in batch) {
            val record = records.firstOrNull { it.key == key } ?: continue
            var v = verdicts[key] ?: TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict)
            if (v.decision == TriageDecision.Surface) {
                val seen = surfaced.getOrPut(pkg) { HashSet() }
                val h = fingerprint(key)
                if (h !in seen) {
                    if (seen.size >= surfaceCap) v = TriageVerdict(TriageDecision.Ignore, note = TriageNote.SurfaceCapped)
                    else seen += h
                }
            }
            marks[key] = TriageMark.Done(posted, v)
            val n = (cools[key]?.verdicts ?: 0) + 1
            val updated = record.postedAtMs != posted
            val wait = if (updated && v.decision == TriageDecision.Surface) cooldownMs(TriageDecision.Ignore, n)
                else cooldownMs(v.decision, n)
            // Judged successfully: zero the failure count.
            cools[key] = Cool(nowMs + wait, n, newerAtMs = nowMs.takeIf { updated })
        }
    }

    /**
     * This batch's request failed ([nowMs] is the failure time): ones still in the inbox are recorded as failed (at the sent-out post time), never sent automatically again;
     * each key pauses a stretch by consecutive failure count ([failureHoldMs]), and updates during the pause do not become pending. Verdict counts are unchanged.
     */
    fun fail(nowMs: Long) {
        val batch = takeBatch() ?: return
        inFlightPackage = null
        for ((key, posted) in batch) {
            val record = records.firstOrNull { it.key == key } ?: continue
            marks[key] = TriageMark.Failed(posted)
            val c = cools[key]
            val f = (c?.failures ?: 0) + 1
            cools[key] = Cool(nowMs + failureHoldMs(f), c?.verdicts ?: 0, nowMs.takeIf { record.postedAtMs != posted }, f)
        }
    }

    /** This batch was never sent (cancelled by lock or turn-off, or budget spent): stays pending as before, not counted as failed. */
    fun abort() {
        inFlight = null
        inFlightPackage = null
    }

    /** A request discovered the budget spent: this batch stays pending, nothing more sent today. */
    fun budgetExhausted(nowMs: Long) {
        abort()
        budgetOutDay = dayOf(nowMs)
    }

    /** The user changed the budget: "today is spent" is no longer recognized; recompute from the ledger. */
    fun clearBudgetLatch() {
        budgetOutDay = null
    }

    fun budgetLatched(nowMs: Long): Boolean = budgetOutDay == dayOf(nowMs)

    /**
     * "Retry failed judgments": failed ones (including paused ones with new content) become pending again, with no batching wait and regardless of whether the failure pause ended;
     * one tap tries once more only (failing again is failed again, pausing onward from the incremented count). Returns how many.
     */
    fun retryFailed(nowMs: Long): Int {
        val failed = records.filter { marks[it.key] is TriageMark.Failed }
        failed.forEach { r ->
            marks.remove(r.key)
            cools[r.key]?.let { cools[r.key] = it.copy(untilMs = minOf(it.untilMs, nowMs)) }
        }
        failed.map { it.packageName }.toSet().forEach { pkg ->
            firstAt[pkg] = minOf(firstAt[pkg] ?: Long.MAX_VALUE, nowMs - windowMs)
        }
        return failed.size
    }

    /** Feature or triage turned off: no results, cooling, or timing origins are kept; the daily cap counts stay (turning off and on within a day does not reset them). */
    fun clear() {
        marks.clear()
        cools.clear()
        firstAt.clear()
        records = emptyList()
        history = emptyMap()
        abort()
    }

    /**
     * Updates each app's batching origin by [now] (keys whose cooling expires also become pending here, so [plan] must compute too). For cooling keys with new content,
     * the origin is the later of cooling end and first-seen new content: ones expiring while locked need no further wait after unlock; updates arriving after cooling wait for batching as usual.
     */
    private fun refresh(now: Long) {
        nowMs = now
        val pending = pending()
        // The in-flight app's origin is kept too: if this batch is cancelled (lock screen) it stays pending, and unlock needs no fresh wait.
        val apps = pending.mapTo(HashSet()) { it.packageName } + listOfNotNull(inFlightPackage)
        firstAt.keys.retainAll(apps)
        for (r in pending) {
            val start = cools[r.key]?.let { c -> maxOf(c.untilMs, c.newerAtMs ?: now) } ?: now
            firstAt[r.packageName] = minOf(firstAt[r.packageName] ?: Long.MAX_VALUE, start)
        }
        inFlightPackage?.let { firstAt.putIfAbsent(it, now) }
    }

    /** This post time has no result yet, and is not in flight. */
    private fun unjudged(r: NoticeRecord) = mark(r) == null && !sending(r)

    private fun cooling(r: NoticeRecord) = (cools[r.key]?.untilMs ?: Long.MIN_VALUE) > nowMs

    private fun takeBatch(): List<Pair<String, Long>>? = inFlight.also { inFlight = null }

    private fun sending(r: NoticeRecord) = inFlight?.any { it.first == r.key && it.second == r.postedAtMs } == true

    private fun dayOf(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()

    /** A notification key's fingerprint (first 8 bytes of SHA-256): counts never keep the key itself. */
    private fun fingerprint(key: String): Long {
        val d = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        var h = 0L
        for (i in 0 until 8) h = (h shl 8) or (d[i].toLong() and 0xFF)
        return h
    }

    private fun rollDay(nowMs: Long) {
        val d = dayOf(nowMs)
        if (d != surfacedDay) { surfacedDay = d; surfaced.clear() }
    }

    /**
     * One key's cooling: [untilMs] expiry (counted from the latest judgment or failure); [verdicts] is how many successful judgments occurred while the user did not handle it;
     * [newerAtMs] is when new content was first seen during cooling (null when there is none); [failures] is consecutive failures since the last successful judgment.
     */
    private data class Cool(val untilMs: Long, val verdicts: Int, val newerAtMs: Long? = null, val failures: Int = 0)

    companion object {
        /** How long at most to wait for a batch after an app's first pending item. */
        const val WINDOW_MS = 20_000L
        /** At most this many conversations (distinct notification keys) judged worth surfacing per app per day. */
        const val SURFACE_CAP_PER_APP = 20

        private const val MINUTE_MS = 60_000L
        /** Cooling after a "worth surfacing" judgment: already surfaced, the user can see the newest text themselves. */
        const val SURFACE_COOLDOWN_MS = 30 * MINUTE_MS
        /** Cooling after ignore/remember judgments, lengthened step by step by judgments made while the user did not handle it, then held at the last step. */
        val BACKOFF_MS: List<Long> = listOf(2 * MINUTE_MS, 5 * MINUTE_MS, 15 * MINUTE_MS, 30 * MINUTE_MS)

        /** How long a key must cool after its [verdicts]-th judgment (counting from 1) as [decision] before re-judgment. Depends only on our own verdicts and counts, not notification content. */
        fun cooldownMs(decision: TriageDecision, verdicts: Int): Long =
            if (decision == TriageDecision.Surface) SURFACE_COOLDOWN_MS
            else BACKOFF_MS[(verdicts - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

        /** How long to pause after a key's [failures]-th consecutive failure (counting from 1): the same durations as ignore and remember. */
        fun failureHoldMs(failures: Int): Long = BACKOFF_MS[(failures - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

        /**
         * Whether to send a batch: pure function. Locked does nothing (and does not time); no pending items, budget spent, or a task running sends nothing;
         * otherwise send the earliest app that has accumulated [batchMax] items or waited [windowMs]; when neither is reached, wait until the earliest one matures.
         * [coolingUntilMs] is the earliest expiry among cooling entries with new content (null when none, must be later than [nowMs]): when it is the only thing, also wait until then to look,
         * and alongside batching, wait for whichever comes first.
         */
        fun decide(
            unlocked: Boolean, busy: Boolean, budgetLeft: Boolean, pending: Map<String, PendingApp>, nowMs: Long,
            windowMs: Long = WINDOW_MS, batchMax: Int = NoticeTriage.MAX_BATCH, coolingUntilMs: Long? = null,
        ): TriagePlan {
            if (!unlocked) return TriagePlan.Idle(TriagePlan.Why.Locked)
            if (pending.isEmpty() && coolingUntilMs == null) return TriagePlan.Idle(TriagePlan.Why.Nothing)
            if (!budgetLeft) return TriagePlan.Idle(TriagePlan.Why.BudgetUsedUp)
            if (busy) return TriagePlan.Idle(TriagePlan.Why.Busy)
            val ready = pending.filter { (_, p) -> p.count >= batchMax || nowMs - p.firstAtMs >= windowMs }
            ready.minByOrNull { it.value.firstAtMs }?.let { return TriagePlan.Send(it.key) }
            val windowEnd = pending.values.minOfOrNull { it.firstAtMs + windowMs }
            return TriagePlan.WaitUntil(listOfNotNull(windowEnd, coolingUntilMs).min())
        }
    }
}
