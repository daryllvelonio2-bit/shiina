package com.example.shiina.core.cap.web

import com.example.shiina.core.net.UrlHost
import kotlin.random.Random
import com.example.shiina.core.screen.uistate.PlacePace

/**
 * Page-by-page web browsing pace (pure logic, no clock or page access): a person studies a page a while before turning to the next or opening the next item.
 * Each new page of content ([noteLoad]: a new URL, or a batch the page loads while scrolling) sets this page's dwell by how many pages this site recently saw;
 * before later page-changing actions (same-site URL, click, back, scroll, keys) ask [waitBefore]: top up the remainder while this page is under-dwelled.
 *
 * - the first page of a site never dwells (just arrived; the first action proceeds normally);
 * - from the second page, dwell is random in [Limits.firstDwellMs] and both bounds grow by [Limits.perPageMs] per page seen within [Limits.windowMs],
 *   never exceeding [Limits.maxDwellMs];
 * - dwell counts from that page's arrival; model thinking and page-reading time count toward it, only the shortfall is topped up;
 * - sites are keyed by registrable domain (www.example.com and m.example.com are one); switching sites never waits, and the new site starts at page one.
 * - When site knowledge marks a site browsing-capped ([PlacePace.CAREFUL]), its pages dwell per the [careful] ranges (longer).
 * - With a page cap ([Limits.pageCap]), one task sees at most that many pages per site; afterwards [capReached] is true and the caller stops changing pages;
 *   unset by default (hard-stopping to ask would strand read/aggregate tasks and unattended ones; longer dwells suppress interception risk instead);
 *   recounting restarts after the user answers ([userAnswered]). The cap governs browsing only: after this task does an outward action on the site ([outwardDone], send/submit and the like),
 *   this site gets no cap for the rest of the task (batch outreach/delivery must reach the site's own caps), while dwells continue as usual.
 *
 * [Off] never waits and sets no page cap (tests and paceless callers use it).
 */
class PagePacing(private val random: Random?, val limits: Limits = Limits(), val careful: Limits = Limits.CAREFUL) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** Dwell range for a site's second page. */
        val firstDwellMs: LongRange = 4_000L..7_000L,
        /** Added to both bounds per extra page (lower, upper). */
        val perPageMs: Pair<Long, Long> = 600L to 1_000L,
        /** Dwell cap: no page exceeds it. */
        val maxDwellMs: Long = 12_000L,
        /** Time window for "recently seen pages". */
        val windowMs: Long = 10 * 60_000L,
        /** Maximum pages per site within one task (between user answers); null means no cap (default). */
        val pageCap: Int? = null,
    ) {
        companion object {
            /** Browsing-capped sites: dwell longer per page. */
            val CAREFUL = Limits(firstDwellMs = 10_000L..16_000L, perPageMs = 600L to 1_000L, maxDwellMs = 30_000L)
        }
    }

    private class Load(val site: String, val atMs: Long, var dwellMs: Long, val limits: Limits)

    private val loads = ArrayDeque<Load>()

    /** Within this task (since the user's last answer), pages seen per site; not cleared by the time window. */
    private val pages = HashMap<String, Int>()

    /** Sites where this task did an outward action: page caps no longer apply, and answering does not clear that. */
    private val outward = HashSet<String>()

    /** Has pacing (not [Off]). */
    val paced: Boolean get() = random != null

    /**
     * A new page of content arrived on [site] (hostname or URL); returns this page's decided dwell.
     * [pace] is site knowledge's browsing-speed verdict for this site.
     */
    @Synchronized
    fun noteLoad(site: String, nowMs: Long, pace: PlacePace = PlacePace.NORMAL): Long {
        if (random == null) return 0
        val key = key(site) ?: return 0
        prune(nowMs)
        val l = limitsFor(pace)
        val seen = loads.count { it.site == key }
        val dwell = if (seen == 0) 0 else dwellFor(seen + 1, l)
        loads.addLast(Load(key, nowMs, dwell, l))
        pages[key] = (pages[key] ?: 0) + 1
        return dwell
    }

    /** Within this task (since the user's last answer), pages arrived on [site]. */
    @Synchronized
    fun pagesOn(site: String): Int = key(site)?.let { pages[it] } ?: 0

    /** Page cap per [pace]; null means unset. */
    fun capFor(pace: PlacePace): Int? = limitsFor(pace).pageCap

    /** [site]'s pages are at cap: stop before changing pages again (ask the user first). Outward-done sites ([outwardDone]) and [Off] are always false. */
    @Synchronized
    fun capReached(site: String, pace: PlacePace = PlacePace.NORMAL): Boolean =
        random != null && key(site)?.let { it in outward } != true && capFor(pace)?.let { pagesOn(site) >= it } == true

    /** This task did an outward action (send/submit) on [site]: no page cap for this site for the rest of the task. */
    @Synchronized
    fun outwardDone(site: String) {
        key(site)?.let(outward::add)
    }

    /** The user has answered (answered a follow-up question, handed back a takeover): recount each site's page count from scratch. */
    @Synchronized
    fun userAnswered() = pages.clear()

    /**
     * How long to wait before an action on [site] that may change the page: the remaining time when the most recent page came from this site and its dwell is not yet complete, otherwise 0.
     * [Off] is always 0.
     */
    @Synchronized
    fun waitBefore(site: String?, nowMs: Long): Long {
        if (random == null) return 0
        val key = site?.let(::key) ?: return 0
        val last = loads.lastOrNull() ?: return 0
        if (last.site != key) return 0
        return (last.dwellMs - (nowMs - last.atMs)).coerceIn(0, last.limits.maxDwellMs)
    }

    /** Dwell for the most recent page on [site] is complete (the caller finished waiting): later actions on this page no longer wait. */
    @Synchronized
    fun served(site: String) {
        val key = key(site) ?: return
        loads.lastOrNull()?.takeIf { it.site == key }?.dwellMs = 0
    }

    private fun limitsFor(pace: PlacePace) = if (pace == PlacePace.CAREFUL) careful else limits

    /** Page [n] (n >= 2) dwells for [l]'s duration. */
    private fun dwellFor(n: Int, l: Limits): Long {
        val r = random ?: return 0
        val extra = (n - 2).toLong()
        val lo = (l.firstDwellMs.first + extra * l.perPageMs.first).coerceAtMost(l.maxDwellMs)
        val hi = (l.firstDwellMs.last + extra * l.perPageMs.second).coerceAtMost(l.maxDwellMs)
        return if (lo >= hi) hi else r.nextLong(lo, hi + 1)
    }

    private fun prune(nowMs: Long) {
        while (loads.isNotEmpty() && nowMs - loads.first().atMs > limits.windowMs) loads.removeFirst()
    }

    private fun key(site: String): String? {
        val host = UrlHost.of(if ("://" in site) site else "https://$site") ?: return null
        return UrlHost.registrable(host) ?: host
    }

    companion object {
        /** Never wait. */
        val Off = PagePacing(null)

        /** A human-like web page pace; [random] may take a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits(), careful: Limits = Limits.CAREFUL) =
            PagePacing(random, limits, careful)
    }
}
