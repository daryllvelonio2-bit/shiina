package com.example.shiina.core.cap.phone

import com.example.shiina.core.screen.uistate.DwellInterrupted
import com.example.shiina.core.screen.uistate.IdleScroll
import com.example.shiina.core.screen.uistate.PageLimitReached
import com.example.shiina.core.run.waitOrSteer
import com.example.shiina.core.screen.uistate.ScreenPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Dwelling in an app within a task per [AppPacing]: after each screen-changing action is recorded ([after]), top up any shortfall before the next one ([before]).
 * [tempo] gives the app's actual pace by package name ([AppTempo]; "fast" apps neither record nor wait), [capped] says which apps limit browsing speed (count screens, capped).
 * When [idle] is given, this range allows it, and the caller supplied a screen port (the next action is not position-based), idle-scroll a few times during the dwell per its plan ([ScreenPort.idleScroll]).
 * A browsing-capped app at its screen cap this task: [before] no longer waits and throws [PageLimitReached] (same page_limit result as web);
 * the user interjects mid-dwell ([waitOrSteer]): throws [DwellInterrupted]; the caller skips this action and the shortfall is still topped up next time.
 */
internal class AppDwell(
    private val pacing: AppPacing,
    private val tempo: (String) -> AppTempo = { AppTempo.NORMAL },
    private val capped: (String) -> Boolean = { false },
    private val idle: IdleScroll? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** How long it dwelled and how many idle scrolls it made. */
    class Dwelt(val waitMs: Long, val idleScrolls: Int)

    /** Called after an idle scroll during the dwell (positions on the model's current screen are now stale). */
    var onIdleScroll: () -> Unit = {}

    private val tempos = HashMap<String?, AppTempo>()
    private val caps = HashMap<String, Boolean>()

    val paced: Boolean get() = pacing.paced

    /** A screen-changing action finished in [app]: [newScreen] reached a new screen, and [counts] decides whether it counts toward screens (see [AppPacing.noteAction]). */
    fun after(app: String?, newScreen: Boolean, counts: Boolean = newScreen) {
        if (!paced) return
        val t = tempoOf(app)
        if (t == AppTempo.FAST) return
        pacing.noteAction(app, clock(), newScreen, t, counts, app?.let(::cappedOf) ?: false)
    }

    /**
     * Before the next screen-changing action in [app]: top up any shortfall. [textChars] is this screen's character count now (add reading time from it on a new screen).
     * "Fast" apps neither wait nor check caps. With [gate], check the screen cap first and throw [PageLimitReached] at it. With [port], idle-scroll during the dwell.
     */
    suspend fun before(app: String?, textChars: Int, gate: Boolean, port: ScreenPort? = null): Dwelt {
        if (!paced) return Dwelt(0, 0)
        if (tempoOf(app) == AppTempo.FAST) return Dwelt(0, 0)
        val cap = pacing.screenCap
        if (gate && app != null && cap != null && cappedOf(app) && pacing.capReached(app, true)) {
            throw PageLimitReached(app, pacing.screensIn(app), cap, PageLimitReached.Scope.APP_SCREENS)
        }
        val wait = pacing.waitBefore(clock(), textChars)
        if (wait <= 0) return Dwelt(0, 0)
        val plan = idle?.takeIf { port != null && pacing.idleAllowed() }
        val scrolls = if (plan != null) idleWait(port!!, plan, wait) else 0.also { pause(wait) }
        return Dwelt(wait, scrolls)
    }

    /** The user answered: recount screens for every app. */
    fun userAnswered() = pacing.userAnswered()

    /** An outward action finished in [app]; when [done] (succeeded), this app gets no screen cap anymore. */
    fun outwardEnd(app: String, done: Boolean) {
        if (done) pacing.outwardDone(app)
    }

    /** Wait [ms] ms; stop waiting if the user interjects and throw [DwellInterrupted]. */
    private suspend fun pause(ms: Long) {
        waitOrSteer { sleep(ms) } ?: throw DwellInterrupted()
    }

    /** Wait [wait] ms, idle-scrolling per [plan] meanwhile; if the port says scrolling is awkward now (dialog, IME, focus), stop scrolling but still wait in full. Returns the scroll count. */
    private suspend fun idleWait(port: ScreenPort, plan: IdleScroll, wait: Long): Int {
        val start = clock()
        var done = 0
        for (step in plan.plan(wait)) {
            val left = step.atMs - (clock() - start)
            if (left > 0) pause(left)
            val ok = try { port.idleScroll(step.fraction) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            if (!ok) break
            done++
            onIdleScroll()
        }
        val rest = wait - (clock() - start)
        if (rest > 0) pause(rest)
        return done
    }

    private fun tempoOf(app: String?): AppTempo = if (app == null) AppTempo.NORMAL else synchronized(tempos) { tempos.getOrPut(app) { tempo(app) } }
    private fun cappedOf(app: String): Boolean = synchronized(caps) { caps.getOrPut(app) { capped(app) } }
}
