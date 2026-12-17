package com.example.shiina.browser

import android.app.Activity
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import java.util.Collections
import java.util.WeakHashMap

/**
 * Where a tab's WebView lives while the browser UI is not showing it.
 *
 * A WebView that is not attached to a window is a hidden page as far as
 * Chromium is concerned: timers are throttled, requestAnimationFrame
 * stops, media and page scripts pause, and agent flows that wait on page
 * JS stall. That is exactly what happened to agent-created pages (never
 * attached anywhere) and to pages whose browser screen had been left
 * (detached on dispose). So a WebView is never left orphaned: when it is
 * not on screen it is parked in [ParkingContainer] — a full-window,
 * fully transparent holder attached to Shiina's own window, behind
 * which the page stays attached, laid out at screen size and running.
 * The holder swallows no input (its dispatchTouchEvent always declines,
 * so touches fall through to the UI below) and hides its subtree from
 * accessibility, so a parked page cannot pollute main-screen reads.
 *
 * Parked pages are laid out at a desktop-class size (a 1280x800 CSS
 * viewport, capped in device pixels), not at the phone window's size:
 * pages render their desktop layout with full-size tap targets while the
 * agent drives them, and the frame the agent screen shows is that desktop
 * page. The same WebView reflows to the browser UI's size when the user
 * opens the browser; element (ref) taps re-resolve against the live layout
 * and coordinate taps rescale by fraction, so the resize cannot shift a tap.
 *
 * [MainActivity] registers its window via [attach]; until then [park]
 * only records the page, and the first attach parks everything waiting.
 */
object WebViewParking {

    /** Full-window transparent holder for parked WebViews. */
    private class ParkingContainer(context: Context) : FrameLayout(context) {
        init {
            alpha = 0f
            isClickable = false
            isFocusable = false
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        /** Parked pages are invisible to the user: never deliver touches to them. */
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean = false
    }

    @Volatile private var container: ParkingContainer? = null
    @Volatile private var containerActivity: Activity? = null

    private val parked: MutableSet<WebView> =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<WebView, Boolean>()))

    /** Main thread. Registers [activity]'s window as the parking host (idempotent). */
    fun attach(activity: Activity) {
        if (containerActivity === activity && container != null) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val holder = ParkingContainer(activity)
        content.addView(holder, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        container = holder
        containerActivity = activity
        // Move every page parked before a window existed into this one.
        val waiting = synchronized(parked) { parked.toList() }
        waiting.forEach { park(it) }
    }

    /** Main thread. Forget [activity]'s window; parked pages stay tracked for the next one. */
    fun onActivityDestroyed(activity: Activity) {
        if (containerActivity === activity) {
            container = null
            containerActivity = null
        }
    }

    /** Attach [wv] to the parking holder (or record it until a window registers). Main-thread work, deferred when called off it. */
    fun park(wv: WebView) {
        parked.add(wv)
        if (!isMainThread()) {
            container?.post { park(wv) }
            return
        }
        val holder = container ?: return
        if (wv.parent === holder) return
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.visibility = View.VISIBLE
        holder.addView(wv, FrameLayout.LayoutParams(desktopWidthPx(wv), desktopHeightPx(wv)))
        // Counters any earlier pause; harmless when already running. Nothing
        // in Shiina calls onPause, so a parked page is never suspended here.
        runCatching { wv.onResume() }
        // Start watching for playing media so background playback can hold
        // a foreground service before the user leaves Shiina.
        BrowserMediaKeeper.wake(wv.context)
    }

    /** Take [wv] out of the parking holder (the browser UI is showing it now). */
    fun unpark(wv: WebView) {
        parked.remove(wv)
        if (!isMainThread()) {
            container?.post { detachFromHolder(wv) }
            return
        }
        detachFromHolder(wv)
    }

    /** Stop tracking a destroyed page and take it out of the holder. */
    fun forget(wv: WebView) {
        BrowserMediaKeeper.onWebViewGone(wv.context)
        unpark(wv)
    }

    fun isParked(wv: WebView): Boolean = wv in parked

    private fun detachFromHolder(wv: WebView) {
        if (wv.parent is ParkingContainer) (wv.parent as? ViewGroup)?.removeView(wv)
    }

    /** Device-pixel width of the desktop viewport a parked page is laid out at. */
    private fun desktopWidthPx(wv: WebView): Int =
        (DESKTOP_CSS_WIDTH * wv.resources.displayMetrics.density).toInt().coerceIn(1, DESKTOP_MAX_WIDTH_PX)

    /** Device-pixel height of the desktop viewport a parked page is laid out at. */
    private fun desktopHeightPx(wv: WebView): Int =
        (DESKTOP_CSS_HEIGHT * wv.resources.displayMetrics.density).toInt().coerceIn(1, DESKTOP_MAX_HEIGHT_PX)

    /** CSS size of the desktop viewport parked pages render at. */
    private const val DESKTOP_CSS_WIDTH = 1280f
    private const val DESKTOP_CSS_HEIGHT = 800f

    /** Caps keep screenshot bitmaps bounded on very dense screens (still a wide desktop viewport). */
    private const val DESKTOP_MAX_WIDTH_PX = 2560
    private const val DESKTOP_MAX_HEIGHT_PX = 1600
}
