package com.example.shiina.keepalive

import android.content.Context
import com.example.shiina.a11y.AnyAppScreenPort
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.run.ScreenControl
import com.example.shiina.core.run.controlPoint
import com.example.shiina.core.run.isLongPress
import com.example.shiina.core.screen.uistate.ActionResult

/**
 * P32 — app-side [ScreenControl] over the accessibility main-screen port
 * (Shiina's TaskRun implements the same interface over its virtual display;
 * Shiina's takeover UI drives the user's own screen, so the input size is
 * the live display size (WindowManager, IMP-026 — not a per-touch
 * snapshot) and preview coordinates map through core [controlPoint]).
 *
 * Control ownership is exactly core [ManualControl]'s: [beginScreenControl]
 * takes a fresh session and hands the screen to the user (automatic
 * actions drain first); every manual input runs inside
 * [ManualControl.userInput] for that session, so a stale touch from an
 * ended session can never land in a later takeover. [continueAfterScreenControl]
 * hands control back through the same session.
 *
 * Honest limits of the main-screen port:
 * - [resizeScreen] always returns false: the user's screen has one size.
 *   The call still goes through [ManualControl.reconfigure] so input
 *   drains consistently, but nothing is resized and no version is bumped.
 * - [screenText] types into the currently focused editable field (the
 *   port's `typeText` fallback); with no focused field it returns false
 *   rather than tapping somewhere guessed.
 * - Touches map preview → input pixels with [controlPoint]; out-of-range
 *   preview points fail closed (false), never clamped-and-sent.
 */
class A11yScreenControl(
    override val key: String,
    override val manualControl: ManualControl,
    private val port: AnyAppScreenPort,
) : ScreenControl {

    @Volatile
    private var session: ManualControl.Session? = null

    override suspend fun beginScreenControl(): Boolean {
        val fresh = ManualControl.Session()
        val begun = manualControl.begin(session = fresh)
        if (begun) session = fresh
        return begun
    }

    override suspend fun continueAfterScreenControl() {
        val current = session
        session = null
        manualControl.end(current)
    }

    override suspend fun resizeScreen(width: Int, height: Int): Boolean =
        manualControl.reconfigure { false }

    override suspend fun touchScreen(
        width: Int,
        height: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        swipe: Boolean,
    ): Boolean {
        // IMP-026: dimensions only — never a full accessibility snapshot per
        // touch. Non-positive display/preview size fails closed (false).
        val (inputW, inputH) = port.screenSize()
        if (inputW <= 0 || inputH <= 0 || width <= 0 || height <= 0) return false
        val (ix1, iy1) = runCatching { controlPoint(x1, y1, width, height, inputW, inputH) }
            .getOrNull() ?: return false
        val (ix2, iy2) = runCatching { controlPoint(x2, y2, width, height, inputW, inputH) }
            .getOrNull() ?: return false
        return manualControl.userInput(session) {
            val result = if (swipe) {
                port.swipe(ix1, iy1, ix2, iy2, durationMs.coerceAtLeast(1L))
            } else if (ix1 == ix2 && iy1 == iy2 && isLongPress(durationMs)) {
                // IMP-140: a stationary held touch is a long-press, not an
                // 80ms tap — dispatch longPressXY with the real hold time.
                port.longPressXY(ix1, iy1, durationMs.coerceAtLeast(1L))
            } else {
                port.tapXY(ix1, iy1)
            }
            result is ActionResult.Ok
        } ?: false
    }

    override suspend fun longPressScreen(
        width: Int,
        height: Int,
        x: Int,
        y: Int,
        holdMs: Long,
    ): Boolean {
        val (inputW, inputH) = port.screenSize()
        if (inputW <= 0 || inputH <= 0 || width <= 0 || height <= 0) return false
        val (ix, iy) = runCatching { controlPoint(x, y, width, height, inputW, inputH) }
            .getOrNull() ?: return false
        return manualControl.userInput(session) {
            port.longPressXY(ix, iy, holdMs.coerceAtLeast(1L)) is ActionResult.Ok
        } ?: false
    }

    override suspend fun screenBack(width: Int, height: Int): Boolean =
        manualControl.userInput(session) {
            port.back() is ActionResult.Ok
        } ?: false

    override suspend fun screenText(width: Int, height: Int, text: String): Boolean =
        manualControl.userInput(session) {
            port.typeText(null, null, text) is ActionResult.Ok
        } ?: false

    companion object {
        /** Live factory over this app's accessibility port for [key]'s run. */
        fun create(context: Context, key: String, manualControl: ManualControl): A11yScreenControl =
            A11yScreenControl(key, manualControl, AnyAppScreenPort(context.applicationContext))
    }
}
