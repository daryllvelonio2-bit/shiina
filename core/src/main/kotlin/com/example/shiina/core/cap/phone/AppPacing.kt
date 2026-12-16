package com.example.shiina.core.cap.phone

import com.example.shiina.core.screen.uistate.Pace
import kotlin.random.Random
import com.example.shiina.core.screen.uistate.IdleScroll

/**
 * Step-by-step pacing inside an app (pure logic, no clock or UI): after a tap a person looks before tapping again, and studies a new screen a while.
 * After each screen-changing action ([noteAction]), decide the minimum gap to the next action by whether it reached a new screen; ask [waitBefore] before the next action:
 * top up the remainder if the gap is not yet met.
 *
 * - continuing on the same screen (typing, toggling, one or two elements changed): dwell a random span in [Limits.sameScreenMs];
 * - reached a new screen (big UI change, app switch): dwell a span in [Limits.newScreenMs], plus reading time by this screen's character count
 *   ([Limits.readMsPerChar], at most [Limits.maxReadMs]);
 * - occasionally ([Limits.pauseChance]) dwell longer ([Limits.pauseMs]); one dwell at most [Limits.maxDwellMs];
 * - Dwell counts from the previous action's completion; model thinking and screen-reading time count toward it, only the shortfall is topped up.
 * - When the app's actual pace is [AppTempo.CAREFUL] (human in settings, per-app override, or app knowledge says it limits browsing), dwell per the [careful] ranges (longer);
 *   actions finished in a [AppTempo.FAST] app record no dwell and clear earlier records: no waiting inside, and no topping up old dwells after leaving.
 * - Browsing-capped apps ([capped]) still count new screens; with [screenCap], one task reaches at most that many screen changes, after which [capReached] is true,
 *   and the caller stops changing screens; recounting restarts after the user answers ([userAnswered]); once this task succeeds at an outward action in the app ([outwardDone], send/submit and the like)
 *   no cap applies afterwards. No cap by default ([screenCap] null): hard-stopping to ask would strand read/aggregate tasks and unattended ones,
 *   and longer dwells suppress interception risk instead. Same model as page-by-page web pacing ([com.example.shiina.core.cap.web.PagePacing]).
 *
 * [Off] never waits and sets no caps ("fast", tests, and callers needing no pacing use it).
 */
class AppPacing(
    private val random: Random?,
    val limits: Limits = Limits(),
    val careful: Limits = Limits.CAREFUL,
    /** How many new screens a browsing-capped app may reach within one task (between user answers); null means no cap (default). */
    val screenCap: Int? = null,
) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** Dwell range for continuing on the same screen. */
        val sameScreenMs: LongRange = 500L..1_200L,
        /** Dwell range after reaching a new screen (excluding reading time). */
        val newScreenMs: LongRange = 900L..2_000L,
        /** Reading time added per character on a new screen; 0 adds none. */
        val readMsPerChar: Long = 0L,
        /** Cap on reading time. */
        val maxReadMs: Long = 0L,
        /** Chance of dwelling a bit longer. */
        val pauseChance: Double = 0.05,
        /** Extra range added on a longer dwell. */
        val pauseMs: LongRange = 600L..1_500L,
        /** Cap on a single dwell. */
        val maxDwellMs: Long = 3_500L,
        /** When dwelling long enough on a new screen, idle-scroll a few times during the dwell (see [com.example.shiina.core.screen.uistate.IdleScroll]). */
        val idleScroll: Boolean = false,
    ) {
        companion object {
            /** Browsing-capped apps (and all apps under "human"): dwell longer, read by character count, idle-scroll during dwells. */
            val CAREFUL = Limits(
                sameScreenMs = 900L..2_200L, newScreenMs = 2_500L..5_000L, readMsPerChar = 15L, maxReadMs = 8_000L,
                pauseChance = 0.1, pauseMs = 2_000L..5_000L, maxDwellMs = 15_000L, idleScroll = true,
            )
        }
    }

    private class Last(val app: String?, val atMs: Long, val newScreen: Boolean, val baseMs: Long, val limits: Limits)

    private var last: Last? = null

    /** Within this task (since the user's last answer), how many new screens each browsing-capped app reached. */
    private val screens = HashMap<String, Int>()

    /** Apps where this task did an outward action: screen caps no longer apply to them, and answering does not clear that. */
    private val outward = HashSet<String>()

    /** Has pacing (not [Off]). */
    val paced: Boolean get() = random != null

    /**
     * Finished a screen-changing action in [app] (package name; null if unknown): [newScreen] means a new screen was reached,
     * with [counts], this screen counts toward a browsing-capped app's screen count (scrolling to read the rest of the same page does not).
     * [tempo] is the app's actual pace ([AppTempo.FAST] records no dwell); [capped] says whether it limits browsing speed (counts screens, capped).
     */
    @Synchronized
    fun noteAction(app: String?, nowMs: Long, newScreen: Boolean, tempo: AppTempo = AppTempo.NORMAL, counts: Boolean = newScreen, capped: Boolean = false) {
        val r = random ?: return
        // Actions finished in a "fast" app clear earlier recorded dwells: no waiting inside, no topping up old dwells after leaving.
        if (tempo == AppTempo.FAST) {
            last = null
            return
        }
        val l = limitsFor(tempo)
        var base = Pace.pick(r, if (newScreen) l.newScreenMs else l.sameScreenMs)
        if (r.nextDouble() < l.pauseChance) base += Pace.pick(r, l.pauseMs)
        last = Last(app, nowMs, newScreen, base.coerceAtMost(l.maxDwellMs), l)
        if (newScreen && counts && capped && app != null) screens[app] = (screens[app] ?: 0) + 1
    }

    /**
     * How long to still wait before the next action: the remainder if the previous action's dwell is unmet, else 0.
     * [textChars] is this screen's character count now: add reading time from it when the previous action reached a new screen. [Off] is always 0.
     */
    @Synchronized
    fun waitBefore(nowMs: Long, textChars: Int = 0): Long {
        val l = last ?: return 0
        val read = if (l.newScreen) (textChars.coerceAtLeast(0) * l.limits.readMsPerChar).coerceAtMost(l.limits.maxReadMs) else 0L
        val dwell = (l.baseMs + read).coerceAtMost(l.limits.maxDwellMs)
        return (dwell - (nowMs - l.atMs)).coerceIn(0, l.limits.maxDwellMs)
    }

    /** Idle scroll allowed in this dwell: the previous action reached a new screen and the applicable range allows it. */
    @Synchronized
    fun idleAllowed(): Boolean = last?.let { it.newScreen && it.limits.idleScroll } == true

    /** Within this task (since the user's last answer), how many new screens [app] reached. */
    @Synchronized
    fun screensIn(app: String): Int = screens[app] ?: 0

    /** [app]'s new-screen count is at its cap (checked only for [capped] apps): stop before changing screens again (ask the user first). Ordinary apps, outward-done apps, and [Off] are always false. */
    @Synchronized
    fun capReached(app: String?, capped: Boolean): Boolean =
        random != null && app != null && capped && app !in outward && screenCap != null && screensIn(app) >= screenCap

    /** This task did an outward action (send/submit) in [app]: no screen cap for this app for the rest of the task. */
    @Synchronized
    fun outwardDone(app: String) {
        if (random != null) outward += app
    }

    /** The user answered (follow-up or returned control): recount every app's screens. */
    @Synchronized
    fun userAnswered() = screens.clear()

    private fun limitsFor(tempo: AppTempo) = if (tempo == AppTempo.CAREFUL) careful else limits

    companion object {
        /** Never waits. */
        val Off = AppPacing(null)

        /** Human-like step-by-step pacing in apps; [random] may be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits(), careful: Limits = Limits.CAREFUL) =
            AppPacing(random, limits, careful)
    }
}
