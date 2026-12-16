package com.example.shiina.core.action

import com.example.shiina.core.net.UrlHost
import kotlin.random.Random

/**
 * Spacing between outward actions (pure logic; touches neither clock nor UI): sends and submits recognized by the irreversible judgment (contacting someone, submitting an application), deletes, and placing orders,
 * done in a row on the same site or app are separated by a random interval, like a person handling them one by one, never tapped in rapid succession.
 * Regardless of page changes in between: dwell on page changes is governed separately by the web pace. Phone and web share this, because the judgment is the same.
 *
 * - The first one on a site (app) does not wait;
 * - Each later one waits at least a random interval drawn from [Limits.firstGapMs] after the previous one; the more done in this window, the more both bounds grow ([Limits.perActionMs]),
 *   but never exceeding [Limits.maxGapMs];
 * - The interval counts from when the previous one finished; time spent reading the page or thinking about the next step in between counts too, and only the shortfall is waited out;
 * - Web is identified by registrable domain (www.example.com and m.example.com are the same), phone by package name; other sites and apps are counted separately.
 *
 * - Waits only on sites/apps where the user chose a slower operation pace ([pacedAt] is true; the "fast" pace does not wait, see [com.example.shiina.core.cap.phone.AppPacePlan.outwardPacing]).
 *
 * [Off] never waits (used by tests and callers that need no pacing).
 */
class OutwardPacing(
    private val random: Random?,
    val limits: Limits = Limits(),
    /** Whether to space actions on this site or app; spacing by default. */
    private val pacedAt: (String) -> Boolean = { true },
) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** The interval range between the second and first actions. */
        val firstGapMs: LongRange = 8_000L..20_000L,
        /** How much both bounds grow for each additional action after that (lower bound, upper bound). */
        val perActionMs: Pair<Long, Long> = 500L to 1_000L,
        /** The maximum interval. */
        val maxGapMs: Long = 30_000L,
        /** The time window for counting "recent actions". */
        val windowMs: Long = 30 * 60_000L,
    )

    private class Done(val site: String, val atMs: Long, val gapMs: Long)

    private val done = ArrayDeque<Done>()

    /** Has pacing (not [Off]). */
    val paced: Boolean get() = random != null

    /** How much longer to wait before the next outward action on [site]: the remaining time if the gap since the last one is not yet met, otherwise 0. */
    @Synchronized
    fun waitBefore(site: String, nowMs: Long): Long {
        if (random == null || !pacedAt(site)) return 0
        prune(nowMs)
        val last = done.lastOrNull { it.site == site } ?: return 0
        return (last.gapMs - (nowMs - last.atMs)).coerceIn(0, limits.maxGapMs)
    }

    /** An outward action was done on [site]: set the minimum gap to the next one based on how many were done in this window. */
    @Synchronized
    fun noteDone(site: String, nowMs: Long) {
        if (random == null || !pacedAt(site)) return
        prune(nowMs)
        val count = done.count { it.site == site } + 1
        done.addLast(Done(site, nowMs, gapAfter(count)))
    }

    /** The interval to the next action after [n] actions (n >= 1). */
    private fun gapAfter(n: Int): Long {
        val r = random ?: return 0
        val extra = (n - 1).toLong()
        val lo = (limits.firstGapMs.first + extra * limits.perActionMs.first).coerceAtMost(limits.maxGapMs)
        val hi = (limits.firstGapMs.last + extra * limits.perActionMs.second).coerceAtMost(limits.maxGapMs)
        return if (lo >= hi) hi else r.nextLong(lo, hi + 1)
    }

    private fun prune(nowMs: Long) {
        while (done.isNotEmpty() && nowMs - done.first().atMs > limits.windowMs) done.removeFirst()
    }

    companion object {
        /** Never waits. */
        val Off = OutwardPacing(null)

        /** A human-like one-by-one pace; [random] can be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits(), pacedAt: (String) -> Boolean = { true }) =
            OutwardPacing(random, limits, pacedAt)

        /** Which site or app a screen belongs to: web ([web] true) by registrable domain, phone by package name. */
        fun siteOf(packageName: String?, web: Boolean): String? {
            val p = packageName?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            return if (web) UrlHost.registrable(p) ?: p else p
        }
    }
}
