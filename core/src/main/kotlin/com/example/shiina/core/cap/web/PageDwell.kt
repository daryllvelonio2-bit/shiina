package com.example.shiina.core.cap.web

import com.example.shiina.core.net.UrlHost
import com.example.shiina.core.run.waitOrSteer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.example.shiina.core.screen.uistate.DwellInterrupted
import com.example.shiina.core.screen.uistate.IdleScroll
import com.example.shiina.core.screen.uistate.PageLimitReached
import com.example.shiina.core.screen.uistate.PlacePace

/**
 * Dwell within a task per [PagePacing]: a new page is recognized by URL ([seen]); content the page itself loads more of while scrolling down ([loadedMore])
 * also counts as a page; before page-changing actions [before] tops up this page's unmet dwell, reporting waited time to [onWait] (recorded as this call's wait).
 * [pace] gives site knowledge's browsing-speed verdict per hostname.
 * With [idle] and a non-coordinate action (a port supplied), idle-scroll the page during the dwell per its plan ([WebPort.idleScroll]), reporting scrolls to [onIdleScroll].
 * At this task's page cap for a site, [before] stops waiting and throws [PageLimitReached]: the caller skips the action;
 * the cap governs browsing only: an in-progress outward action (send, submit, between [outwardStart] and [outwardEnd]) is never blocked,
 * and after this task succeeds at an outward action on the site, no cap applies.
 * A user interjection mid-dwell ([waitOrSteer]): [before] stops waiting and throws [DwellInterrupted]; the caller likewise skips the action;
 * the unmet portion never counts as dwelled and is topped up before the next page change.
 */
internal class PageDwell(
    private val pacing: PagePacing,
    private val pace: (String) -> PlacePace = { PlacePace.NORMAL },
    private val idle: IdleScroll? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** Called after waiting (argument: milliseconds waited). */
    var onWait: (Long) -> Unit = {}

    /** Called after idle-scrolling the page (argument: scroll count). */
    var onIdleScroll: (Int) -> Unit = {}

    /** Called after idle-scrolling during a dwell, before the next action (re-reads the pre-action state so scrolling is not mistaken for the action's effect). */
    var afterIdle: suspend () -> Unit = {}

    private var lastUrl: String? = null

    private val paces = HashMap<String, PlacePace>()

    val paced: Boolean get() = pacing.paced

    /** Saw the page's current URL (from a read or open result): different from last time (ignoring fragments) means a new page arrived. */
    @Synchronized
    fun seen(url: String?) {
        val u = url?.substringBefore('#')?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        if (u == lastUrl) return
        lastUrl = u
        pacing.noteLoad(u, clock(), paceOf(u))
    }

    /** Same URL, but the page loaded another batch (scroll-down load-more). */
    @Synchronized
    fun loadedMore() {
        lastUrl?.let { pacing.noteLoad(it, clock(), paceOf(it)) }
    }

    /** The user answered: recount pages per site. */
    fun userAnswered() = pacing.userAnswered()

    /** Site of the in-progress outward action (registrable domain); null when none. */
    @Volatile private var outwardNow: String? = null

    /** About to do an outward action on [site] (site hostname): this one is exempt from page caps. */
    fun outwardStart(site: String) { outwardNow = siteKey(site) }

    /** Outward action finished; when [done] (succeeded), this site gets no page cap anymore. */
    fun outwardEnd(site: String, done: Boolean) {
        outwardNow = null
        if (done) pacing.outwardDone(site)
    }

    /**
     * Before changing pages: top up this page's dwell; [target] is the URL to open (when opening pages), absent means the current page's site. Returns waited time.
     * With [port] (non-coordinate action), idle-scroll the page during the dwell. With [gate], check the page cap first, throwing [PageLimitReached] at it.
     */
    suspend fun before(target: String? = null, port: WebPort? = null, gate: Boolean = true): Long {
        val site = target ?: synchronized(this) { lastUrl } ?: return 0
        val p = paceOf(site)
        if (gate && siteKey(site) != outwardNow && pacing.capReached(site, p)) {
            throw PageLimitReached(hostOf(site), pacing.pagesOn(site), pacing.capFor(p) ?: 0, PageLimitReached.Scope.WEB_PAGES)
        }
        val wait = pacing.waitBefore(site, clock())
        if (wait <= 0) return 0
        if (port != null && idle != null) idleWait(port, idle, wait) else pause(wait)
        pacing.served(site)
        onWait(wait)
        return wait
    }

    /** Wait [ms] ms; stop waiting on user interjection and throw [DwellInterrupted]. */
    private suspend fun pause(ms: Long) {
        waitOrSteer { sleep(ms) } ?: throw DwellInterrupted()
    }

    /**
     * Wait [wait] ms, idle-scrolling per [plan] meanwhile; if the port says scrolling is awkward now (dialog, focused input, etc.), stop scrolling but still wait in full.
     * When a user interjection cuts the dwell short, scrolls made are still reported and the model's screen is still marked stale.
     */
    private suspend fun idleWait(port: WebPort, plan: IdleScroll, wait: Long) {
        val start = clock()
        var done = 0
        suspend fun scrolled() { if (done > 0) { onIdleScroll(done); afterIdle() } }
        try {
            for (step in plan.plan(wait)) {
                val left = step.atMs - (clock() - start)
                if (left > 0) pause(left)
                val ok = try { port.idleScroll(step.fraction) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
                if (!ok) break
                done++
            }
            val rest = wait - (clock() - start)
            if (rest > 0) pause(rest)
        } catch (e: DwellInterrupted) {
            scrolled()
            throw e
        }
        scrolled()
    }

    private fun paceOf(site: String): PlacePace {
        val host = hostOf(site)
        return synchronized(paces) { paces.getOrPut(host) { pace(host) } }
    }

    private fun siteKey(site: String): String { val h = hostOf(site); return UrlHost.registrable(h) ?: h }

    private fun hostOf(site: String): String = UrlHost.of(if ("://" in site) site else "https://$site") ?: site

    /** Before scrolling down, note responses received; after, [afterScroll] compares -- new bulk data means load-more happened. */
    suspend fun scrollMark(port: WebPort): Set<String>? = if (!paced) null else try {
        port.captures(null, null, false).mapTo(HashSet()) { it.id }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    suspend fun afterScroll(port: WebPort, mark: Set<String>?) {
        mark ?: return
        val fresh = try { port.captures(null, null, false) } catch (e: CancellationException) { throw e } catch (e: Exception) { return }
        if (fresh.any { it.id !in mark && batch(it) }) loadedMore()
    }

    /** A list-data-like response: completed successfully, JSON or text, not tiny (analytics/heartbeat small responses excluded). */
    private fun batch(c: CapturedResponse): Boolean {
        if (c.state != CapturedResponse.State.DONE || c.status !in 200..299) return false
        val mime = c.mime?.lowercase().orEmpty()
        if ("json" !in mime && !mime.startsWith("text/")) return false
        return (c.size ?: 0) >= MORE_MIN_BYTES
    }

    private companion object {
        /** A response counts as "another batch" only at least this large. */
        const val MORE_MIN_BYTES = 2_048L
    }
}
