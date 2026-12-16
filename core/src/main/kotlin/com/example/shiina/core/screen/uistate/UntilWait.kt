package com.example.shiina.core.screen.uistate

import com.example.shiina.core.tool.Until
import com.example.shiina.core.tool.UntilOutcome
import com.example.shiina.core.run.waitOrSteer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Screen reads are at least this far apart: UI events arrive in bursts, and there is no need to read on every one. */
private const val MIN_GAP_MS = 200L
/** When the port reports no UI events, re-read after this long; also the longest interval between two checks for user interjections. */
private const val POLL_MS = 500L
/** The cap on each wait handed to the port when waiting for a "stable UI" (the port judges by its own quiet duration). */
private const val STABLE_SLICE_MS = 1_500L
/** An unexpected change must be read consecutively this many times to count (during a page turn, old and new windows briefly coexist). */
private const val CONFIRM_READS = 2

/**
 * The wait after each step of a batch of actions: read screen by screen per [Until] (without registering ids) and compare literally; phone and web use the same path, only via [ScreenPort] and read results.
 * When the port has UI events, wake early ([ScreenPort.awaitChange]); otherwise re-read after a while. Stop waiting on an unexpected change (a dialog, another package covering, an app switch),
 * a user interjection, or the deadline, and hand back for the model to judge. The baseline is the screen at the start of the wait: a switch caused by this step itself is checked separately by the execution entry.
 */
internal class UntilWait(
    private val screen: ScreenPort,
    private val read: suspend () -> ScreenSnapshot?,
    private val clock: () -> Long,
    private val interrupted: () -> Boolean,
) {
    suspend fun run(until: Until): UntilOutcome {
        val start = clock()
        val timeout = until.timeoutMs.coerceIn(0, Until.MAX_MS)
        // Even when the clock does not advance (tests, clock errors) it must end: each round costs at least MIN_GAP_MS
        val maxRounds = timeout / MIN_GAP_MS + 2
        var base: ScreenSnapshot? = null
        var stableNow = false
        var suspect: String? = null
        var seen = 0
        fun done(met: Boolean, stopped: String?) = UntilOutcome(met, stopped, (clock() - start).coerceAtLeast(0))
        repeat(maxRounds.toInt()) {
            val snap = read()
            if (snap != null) {
                val first = base ?: snap.also { base = it }
                // With an unexpected change this round does not count: text peeking out from behind a dialog does not mean work can continue
                val odd = unexpected(first, snap, until)
                if (odd == null && (!until.stable || stableNow) && holds(until, snap)) return done(true, null)
                if (odd != null && odd == suspect) seen++ else { suspect = odd; seen = if (odd == null) 0 else 1 }
                // While a page dialog is up the page is paused, so there is no need to read again to confirm
                if (suspect != null && (seen >= CONFIRM_READS || snap.web?.dialog != null)) return done(false, suspect)
            }
            if (interrupted()) return done(false, UntilOutcome.NEW_MESSAGE)
            val left = timeout - (clock() - start)
            if (left <= 0) return done(false, UntilOutcome.TIMEOUT)
            // Every stretch of waiting ends immediately on a user interjection (see waitOrSteer), not at the next round
            if (until.stable) {
                stableNow = waitOrSteer { waitStable(minOf(left, STABLE_SLICE_MS)) } ?: return done(false, UntilOutcome.NEW_MESSAGE)
            } else if (waitOrSteer { awaitChange(minOf(left, POLL_MS)) } ?: return done(false, UntilOutcome.NEW_MESSAGE)) {
                delay(MIN_GAP_MS)
            }
        }
        return done(false, UntilOutcome.TIMEOUT)
    }

    private suspend fun waitStable(ms: Long): Boolean =
        try { screen.waitStable(ms) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(ms); false }

    private suspend fun awaitChange(ms: Long): Boolean =
        try { screen.awaitChange(ms) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(ms); false }

    companion object {
        /** Whether the condition holds right now (only the given items are checked); as with expect in action results, compared by element name, case-insensitively. */
        fun holds(until: Until, s: ScreenSnapshot): Boolean {
            val names = s.elements.map { it.name }
            until.appears?.trim()?.let { want -> if (names.none { it.contains(want, ignoreCase = true) }) return false }
            // Reading nothing at all (protected, unreadable) does not count as "already gone"
            until.gone?.trim()?.let { gone -> if (names.isEmpty() || names.any { it.contains(gone, ignoreCase = true) }) return false }
            until.place?.trim()?.let { p -> if (!inPlace(s, p)) return false }
            return true
        }

        private fun inPlace(s: ScreenSnapshot, p: String) =
            s.packageName?.contains(p, ignoreCase = true) == true || s.web?.url?.contains(p, ignoreCase = true) == true

        /**
         * Compared with the screen [base] at the start of the wait, whether [now] has an obvious unexpected change; null when there is none.
         * A page dialog up, or the same app gaining an extra app window, is [UntilOutcome.POPUP]; an extra window of another package, app or system, is [UntilOutcome.SYSTEM_DIALOG];
         * the foreground switching to another app (and not the [until] being waited for) is [UntilOutcome.APP_SWITCHED]. A web page changing site is a normal navigation, not an app switch.
         */
        fun unexpected(base: ScreenSnapshot, now: ScreenSnapshot, until: Until): String? {
            if (now.web?.dialog != null && base.web?.dialog == null) return UntilOutcome.POPUP
            val top = now.packageName
            val foreign = { s: ScreenSnapshot ->
                s.windows.filter { it.type in OVERLAY_TYPES && it.packageName != null && it.packageName != s.packageName }.map { it.id }.toSet()
            }
            if ((foreign(now) - foreign(base)).isNotEmpty()) return UntilOutcome.SYSTEM_DIALOG
            if (now.web == null && top != null && top != base.packageName && until.place?.let { inPlace(now, it.trim()) } != true) return UntilOutcome.APP_SWITCHED
            val own = { s: ScreenSnapshot -> s.windows.count { it.type == APPLICATION && it.packageName == top } }
            if (top == base.packageName && own(now) > own(base)) return UntilOutcome.POPUP
            return null
        }

        private const val APPLICATION = "application"
        private val OVERLAY_TYPES = setOf(APPLICATION, "system")
    }
}
