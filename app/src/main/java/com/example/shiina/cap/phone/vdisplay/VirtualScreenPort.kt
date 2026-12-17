package com.example.shiina.cap.phone.vdisplay

import android.content.Context
import android.view.KeyEvent
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.APP_IN_USE_BY_OTHER_TASK
import com.example.shiina.core.screen.uistate.DOUBLE_TAP_GAP_MS
import com.example.shiina.core.screen.uistate.DEFAULT_SWIPE_MS
import com.example.shiina.core.screen.uistate.OpenedElsewhere
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLong

/**
 * The port a run operates: Shiina's own screen while the shell helper is
 * connected, the user's screen through the accessibility port otherwise. Built
 * per run (see ChatLoopRunner); the display itself is process-wide.
 */
fun virtualScreenPort(context: Context): ScreenPort {
    val app = context.applicationContext
    val fallback = com.example.shiina.a11y.AnyAppScreenPort(app)
    return VirtualScreenPort(app, fallback)
}

/**
 * The screen a run operates. Shiina's own virtual screen while the shell helper
 * is connected (apps opened there never appear on the user's screen), and the
 * user's screen through [fallback] when it is not - one run, one port, and every
 * verb says honestly which screen it acted on.
 *
 * Reads are by sight on the virtual screen: Shiina's accessibility service can
 * read the user's screen only (Android 11+ exposes other displays to it, the
 * phones this ships to include Android 10), so [snapshot] reports the top app
 * with no elements - the state core already treats as "contents unreadable,
 * here is the frame" - and find_visually works from [screenshotPng].
 */
class VirtualScreenPort(
    context: Context,
    private val fallback: ScreenPort,
    private val host: VirtualDisplayHost = VirtualDisplayHost.of(context),
) : ScreenPort by fallback {

    private val seq = AtomicLong(0)

    /** The display id when Shiina's screen is up; null when it is not, and the fallback screen is used. */
    private suspend fun screen(): Int? = host.ensureDisplay()

    // ------------------------------------------------------------------ read

    override suspend fun snapshot(): ScreenSnapshot {
        val id = screen() ?: return fallback.snapshot()
        val top = host.topPackage()
        return ScreenSnapshot(
            snapshotId = "screen-$id-${seq.incrementAndGet()}",
            packageName = null,
            elements = emptyList(),
            width = host.width,
            height = host.height,
            hasWindow = top != null,
            unreadableApp = top,
        )
    }

    override suspend fun peek(): ScreenSnapshot = snapshot()

    override suspend fun screenshotPng(): ByteArray? {
        if (screen() == null) return fallback.screenshotPng()
        return host.awaitFrame()
    }

    override suspend fun isProtected(): Boolean = false

    /**
     * Elements are not read on Shiina's screen (see the class note): a ref tap
     * cannot be honored, and the honest answer is the one core has for an
     * expired ref, pointing at the by-sight route instead of guessing a point.
     */
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult =
        if (screen() == null) fallback.tapRef(ref, snapshotId)
        else ActionResult.Failed("ref_expired", SEE_AND_TAP)

    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult =
        if (screen() == null) fallback.doubleTapRef(ref, snapshotId)
        else ActionResult.Failed("ref_expired", SEE_AND_TAP)

    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult =
        if (screen() == null) fallback.longPressRef(ref, snapshotId, holdMs)
        else ActionResult.Failed("ref_expired", SEE_AND_TAP)

    // ---------------------------------------------------------------- actions

    /** Clamp a point into the virtual display so an edge tap lands on-screen instead of being dropped. */
    private fun clampX(x: Int): Int = x.coerceIn(0, (host.width - 1).coerceAtLeast(0))
    private fun clampY(y: Int): Int = y.coerceIn(0, (host.height - 1).coerceAtLeast(0))

    override suspend fun tapXY(x: Int, y: Int): ActionResult {
        if (screen() == null) return onUserScreen(fallback.tapXY(x, y), "the action ran on your own screen instead of Shiina's")
        return if (host.tap(clampX(x), clampY(y))) ActionResult.Ok() else refused("The tap did not reach Shiina's screen.")
    }

    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult {
        if (screen() == null) return onUserScreen(fallback.doubleTapXY(x, y), "the action ran on your own screen instead of Shiina's")
        val cx = clampX(x); val cy = clampY(y)
        if (!host.tap(cx, cy)) return refused("The tap did not reach Shiina's screen.")
        delay(DOUBLE_TAP_GAP_MS)
        return if (host.tap(cx, cy)) ActionResult.Ok() else refused("The second tap did not reach Shiina's screen.")
    }

    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult {
        if (screen() == null) return onUserScreen(fallback.longPressXY(x, y, holdMs), "the action ran on your own screen instead of Shiina's")
        return if (host.press(clampX(x), clampY(y), holdMs)) ActionResult.Ok() else refused("The press did not reach Shiina's screen.")
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        if (screen() == null) return onUserScreen(fallback.swipe(x1, y1, x2, y2, durationMs), "the action ran on your own screen instead of Shiina's")
        val path = line(clampX(x1), clampY(y1), clampX(x2), clampY(y2))
        return if (host.stroke(path.first, path.second, path.third)) ActionResult.Ok()
        else refused("The swipe did not reach Shiina's screen.")
    }

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
        if (screen() == null) return onUserScreen(fallback.scroll(ref, snapshotId, down), "the action ran on your own screen instead of Shiina's")
        val h = host.height
        val w = host.width
        val from = if (down) (h * 0.72).toInt() else (h * 0.28).toInt()
        val to = if (down) (h * 0.28).toInt() else (h * 0.72).toInt()
        val path = line(w / 2, from, w / 2, to)
        return if (host.stroke(path.first, path.second, path.third)) ActionResult.Ok()
        else refused("The scroll did not reach Shiina's screen.")
    }

    override suspend fun back(): ActionResult {
        if (screen() == null) return onUserScreen(fallback.back(), "the action ran on your own screen instead of Shiina's")
        return if (host.key(KeyEvent.KEYCODE_BACK)) ActionResult.Ok() else refused("The back key did not reach Shiina's screen.")
    }

    override suspend fun pressKey(keyCode: Int): ActionResult {
        if (screen() == null) return onUserScreen(fallback.pressKey(keyCode), "the action ran on your own screen instead of Shiina's")
        return if (host.key(keyCode)) ActionResult.Ok() else refused("The key did not reach Shiina's screen.")
    }

    /**
     * Type into the box that holds focus on Shiina's screen: plain text goes in
     * as text, anything else (letters with accents, symbols) goes in by pasting
     * the clipboard, which the helper sets and restores for the user.
     */
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult {
        if (screen() == null) return onUserScreen(fallback.typeText(ref, snapshotId, text), "the action ran on your own screen instead of Shiina's")
        val task = host.topTask()
        val pkg = host.topPackage().orEmpty()
        if (task <= 0 || pkg.isEmpty()) return ActionResult.Failed("no_app_open", "Nothing is open on Shiina's screen to type into.")
        if (text.isNotEmpty() && text.all { it.code in 0x20..0x7e }) {
            return when (host.text(text, task, pkg)) {
                VirtualDisplayHost.TEXT_FULL -> ActionResult.Ok()
                VirtualDisplayHost.TEXT_PARTIAL -> ActionResult.Ok(hint = "Only part of the text arrived; check the box before sending.")
                else -> refused("The text did not reach Shiina's screen.")
            }
        }
        return paste(text)
    }

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult {
        if (screen() == null) return onUserScreen(fallback.clearText(ref, snapshotId), "the action ran on your own screen instead of Shiina's")
        if (!host.chord(KeyEvent.KEYCODE_A)) return refused("Select-all did not reach Shiina's screen.")
        return if (host.key(KeyEvent.KEYCODE_DEL)) ActionResult.Ok() else refused("Deleting the text did not reach Shiina's screen.")
    }

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
        if (screen() == null) {
            val r = fallback.openApp(packageName, cold)
            // Mark it: the app really did open on the user's own screen, so the
            // run's record and the model both see that nothing was virtual.
            return if (r is ActionResult.Ok) {
                (onUserScreen(r, "opened $packageName") as ActionResult.Ok).copy(
                    opened = OpenedElsewhere(packageName, null, pulledBack = false),
                )
            } else {
                r
            }
        }
        return when (host.launch(packageName, cold)) {
            VirtualDisplayHost.START_OK, VirtualDisplayHost.START_OK_COLD_IGNORED -> ActionResult.Ok()
            VirtualDisplayHost.START_NOT_FOUND -> ActionResult.Failed("app_not_found", "$packageName is not installed on this phone.")
            VirtualDisplayHost.START_IN_USE -> ActionResult.Failed("app_in_use_by_user", APP_OPENED_BY_USER)
            START_IN_USE_BY_OTHER -> ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, OTHER_TASK_HAS_IT)
            else -> refused("The app did not open on Shiina's screen.")
        }
    }

    override suspend fun waitStable(timeoutMs: Long): Boolean {
        // Frames only: no tree to stabilize. Wait a beat so an action's picture settles.
        delay(minOf(timeoutMs, STABLE_MS.coerceAtLeast(0)))
        return true
    }

    /** Put [text] on Shiina's screen through the clipboard; the helper restores the user's own clipboard afterwards. */
    private suspend fun paste(text: String): ActionResult {
        if (!host.setClip(text)) return refused("Shiina could not prepare the clipboard.")
        if (!host.chord(KeyEvent.KEYCODE_V)) return refused("Pasting did not reach Shiina's screen.")
        return ActionResult.Ok(hint = PASTED)
    }

    /** A stroke through [x1],[y1] to [x2],[y2], its points spread evenly over [durationMs]. */
    private fun line(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): Triple<IntArray, IntArray, LongArray> {
        val steps = (durationMs / STEP_MS).coerceIn(2, 40).toInt()
        val xs = IntArray(steps + 1)
        val ys = IntArray(steps + 1)
        val times = LongArray(steps + 1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            xs[i] = (x1 + (x2 - x1) * t).toInt()
            ys[i] = (y1 + (y2 - y1) * t).toInt()
            times[i] = durationMs * i / steps
        }
        return Triple(xs, ys, times)
    }

    private fun refused(why: String): ActionResult = ActionResult.Failed("operation_failed", why)

    /**
     * The verb reached the user's own screen instead of Shiina's: the phone
     * helper is what makes Shiina's screen exist, and without it the fallback
     * port acts for real on the user's phone. Saying so keeps the run honest —
     * a tool result that claims success while the user watches their own screen
     * move is the worst answer of all.
     */
    private fun onUserScreen(r: ActionResult, what: String): ActionResult {
        if (r !is ActionResult.Ok) return r
        val note = "No Shiina screen is up (the phone helper is not connected): $what."
        return r.copy(hint = r.hint?.let { "$note $it" } ?: note)
    }

    private companion object {
        /** Points along a swipe are this far apart in time. */
        const val STEP_MS = 20L

        /** How long a read waits for the picture to settle. */
        const val STABLE_MS = 300L

        /** The helper's "the app is on the user's screen" launch code. */
        const val START_IN_USE_BY_OTHER = 7

        const val SEE_AND_TAP = "Shiina's own screen is read by sight: use find_visually, then tap the point it gives."
        const val APP_OPENED_BY_USER = "You are using that app on your own screen; bring it over or close it first."
        const val OTHER_TASK_HAS_IT = "Another running task is using that app on Shiina's screen."
        const val PASTED = "The text went in by pasting: check the box before sending."
    }
}