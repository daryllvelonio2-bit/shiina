package com.example.shiina.cap.phone.a11y

/** M31 — the part of the screen a foreground app's window covers, in pixels. */
data class AppBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * M31 — fullscreen detection for accessibility targeting (upstream `cap/phone/a11y/FullscreenApp.kt`).
 *
 * Fullscreen means a main-display app covers the screen with the status bar hidden. Edge-to-edge layouts
 * with the bars visible, split screen, and an unknown status-bar state do not qualify. Pure: the caller
 * reads the window metrics, the status-bar visibility and the app's bounds, and this decides.
 */
object FullscreenApp {
    fun matches(
        width: Int,
        height: Int,
        statusBarVisible: Boolean?,
        app: AppBounds?,
        navigationInset: Int = 0,
        leftInset: Int = 0,
        topInset: Int = 0,
        rightInset: Int = 0,
    ): Boolean =
        statusBarVisible == false && width > 0 && height > 0 && app != null &&
            app.left <= leftInset.coerceIn(0, width / 2) && app.top <= topInset.coerceIn(0, height / 2) &&
            app.right >= width - rightInset.coerceIn(0, width / 2) &&
            app.bottom >= height - navigationInset.coerceIn(0, height / 2)
}
