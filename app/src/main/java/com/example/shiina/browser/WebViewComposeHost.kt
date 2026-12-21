package com.example.shiina.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.example.shiina.ui.theme.LocalShiinaColors

/**
 * Hosts the current tab's WebView in Compose.
 *
 * The WebView belongs to [BrowserTab] (created by [WebViewFactory] on
 * demand, attached here while shown, parked in [WebViewParking] — never
 * left detached — when the tab changes or the surface leaves composition).
 *
 * [onCreated] lets the host (BrowserRoot) know the WebView exists so it
 * can, for example, restore scroll or kick a pending navigation. It is
 * optional; the WebPort works against [BrowserTab.webView] directly and
 * creates it lazily on the main thread when asked.
 */
@Composable
fun WebViewHost(
    store: BrowserStore,
    tab: BrowserTab,
    modifier: Modifier = Modifier,
    onCreated: ((android.webkit.WebView) -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current

    DisposableEffect(tab) {
        onDispose {
            // Park, don't orphan: a detached WebView is a hidden page
            // (throttled timers, paused media); a parked one keeps running.
            tab.webView?.let { WebViewParking.park(it) }
        }
    }

    Box(modifier = modifier.fillMaxSize().background(colors.bg)) {
        // Keyed on the WebView instance: when a renderer-dead view is dropped
        // (tab.webView nulled) and recreated, this remounts the AndroidView
        // with the live instance instead of keeping the corpse mounted.
        key(tab.id, tab.webView) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val existing = tab.webView
                    val wv = existing ?: WebViewFactory.create(ctx, tab, store)
                        .also { tab.webView = it }
                    // A parked page still has the parking holder as its parent;
                    // AndroidView must be free to attach it here instead.
                    WebViewParking.unpark(wv)
                    // A freshly created view for a tab with a retained URL
                    // (memory-evicted or renderer-replaced) reloads it.
                    if (existing == null) {
                        tab.url.value.takeIf { it.isNotBlank() }?.let { wv.loadUrl(it) }
                    }
                    onCreated?.invoke(wv)
                    wv
                },
                update = { wv ->
                    if (tab.webView == null) tab.webView = wv
                },
            )
        }
    }
}

/** Ensures [tab]'s WebView exists (main thread). Used by the port when no UI is mounted yet.
 *  A page with no parent is parked immediately (see [WebViewParking]) so agent-driven
 *  pages stay attached/laid out and keep running while the browser UI is closed. */
fun ensureWebView(context: Context, store: BrowserStore, tab: BrowserTab): android.webkit.WebView {
    val existing = tab.webView
    if (existing != null) {
        if (existing.parent == null) WebViewParking.park(existing)
        return existing
    }
    val wv = WebViewFactory.create(context.applicationContext, tab, store)
        .also { tab.webView = it }
    WebViewParking.park(wv)
    return wv
}

/** True when the calling thread is the Android main thread. */
fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

/** Draws [view] into a new bitmap (the page's currently laid-out pixels). */
fun drawToBitmap(view: View): Bitmap? {
    // A WebView the agent created headlessly (never hosted in the browser UI)
    // has no size until something lays it out; give it one screen-sized pass
    // so its page can still be drawn for a screenshot.
    if (view.width <= 0 || view.height <= 0) {
        runCatching {
            val metrics = view.context.resources.displayMetrics
            view.measure(
                View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
    }
    val w = view.width
    val h = view.height
    if (w <= 0 || h <= 0) return null
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    view.draw(canvas)
    return bmp
}

/** Cookie header for [url] from the shared CookieManager (downloads/upload user-agent reuse). */
fun cookieHeader(url: String): String? =
    runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        ?.takeIf { it.isNotBlank() }

/** Dispatches a synthetic touch at view coordinates ([x],[y] in WebView px). */
fun dispatchTap(view: View, x: Float, y: Float, downTime: Long = System.currentTimeMillis()) {
    val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
    view.dispatchTouchEvent(down)
    down.recycle()
    val up = MotionEvent.obtain(downTime, downTime + 90, MotionEvent.ACTION_UP, x, y, 0)
    view.dispatchTouchEvent(up)
    up.recycle()
}

/** Long-press: down, hold, up at the same point. */
fun dispatchLongPress(view: View, x: Float, y: Float, holdMs: Long) {
    val now = System.currentTimeMillis()
    val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
    view.dispatchTouchEvent(down)
    down.recycle()
    val up = MotionEvent.obtain(now, now + holdMs.coerceAtLeast(1), MotionEvent.ACTION_UP, x, y, 0)
    view.dispatchTouchEvent(up)
    up.recycle()
}

/** Vertical scroll wheel/drag steps between two y points. */
fun dispatchSwipe(view: View, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
    val now = System.currentTimeMillis()
    val steps = (durationMs / 16).coerceIn(1, 60).toInt()
    val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x1, y1, 0)
    view.dispatchTouchEvent(down)
    down.recycle()
    for (i in 1..steps) {
        val t = i.toFloat() / steps
        val x = x1 + (x2 - x1) * t
        val y = y1 + (y2 - y1) * t
        val mv = MotionEvent.obtain(now, now + durationMs * i / steps, MotionEvent.ACTION_MOVE, x, y, 0)
        view.dispatchTouchEvent(mv)
        mv.recycle()
    }
    val up = MotionEvent.obtain(now, now + durationMs, MotionEvent.ACTION_UP, x2, y2, 0)
    view.dispatchTouchEvent(up)
    up.recycle()
}
