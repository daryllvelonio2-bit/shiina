package com.example.shiina.browser

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicInteger

/**
 * Watches the built-in browser's live WebViews for actually-playing media
 * and keeps [BrowserMediaService] running only while some page reports an
 * unpaused, unmuted audio/video element. The check is one tiny read-only
 * JS probe per live tab every [CHECK_MS] on the main thread — negligible
 * next to media decode, and it stops the moment no tab exists. Two
 * consecutive quiet checks stop the service, so a paused page never holds
 * a foreground notification.
 */
object BrowserMediaKeeper {

    private const val TAG = "BrowserMedia"
    private const val CHECK_MS = 4_000L
    private const val QUIET_CHECK_MS = 20_000L
    private const val QUIET_CHECKS_TO_STOP = 2
    private const val PLAYING_JS =
        "(()=>{try{const m=document.querySelectorAll('audio,video');" +
            "for(let i=0;i<m.length;i++){const e=m[i];" +
            "if(!e.paused&&!e.muted&&e.readyState>=2)return '1';}" +
            "return '0';}catch(err){return '0';}})()"

    private val handler = Handler(Looper.getMainLooper())

    private val loop = object : Runnable {
        override fun run() {
            checkNow()
            val nextDelay = if (quietStreak >= QUIET_CHECKS_TO_STOP && !serviceStarted) QUIET_CHECK_MS else CHECK_MS
            handler.postDelayed(this, nextDelay)
        }
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var loopPosted = false
    @Volatile private var serviceStarted = false
    private var quietStreak = 0

    /** Main-thread safe. Ensures the polling loop is running (idempotent). */
    fun wake(context: Context) {
        appContext = context.applicationContext
        if (loopPosted) return
        loopPosted = true
        handler.post(loop)
    }

    /** One immediate check (MainActivity stops calls this before backgrounding). */
    fun refreshNow(context: Context) {
        appContext = context.applicationContext
        wake(context)
        handler.post { checkNow() }
    }

    /** A WebView was destroyed/forgotten: stop polling + service when none remain. */
    fun onWebViewGone(context: Context) {
        appContext = context.applicationContext
        handler.post {
            if (liveWebViews.isEmpty()) {
                stopLoopAndService()
            } else {
                checkNow()
            }
        }
    }

    private fun stopLoopAndService() {
        if (loopPosted) {
            handler.removeCallbacks(loop)
            loopPosted = false
        }
        quietStreak = 0
        stopService()
    }

    private fun checkNow() {
        val ctx = appContext ?: return
        val views = liveWebViews.toList()
        if (views.isEmpty()) {
            stopLoopAndService()
            return
        }
        val pending = AtomicInteger(views.size)
        val playing = AtomicInteger(0)
        fun settled() {
            if (pending.decrementAndGet() != 0) return
            if (playing.get() > 0) {
                quietStreak = 0
                startService(ctx)
            } else {
                quietStreak++
                if (quietStreak >= QUIET_CHECKS_TO_STOP) stopService()
            }
        }
        for (wv in views) {
            try {
                wv.evaluateJavascript(PLAYING_JS) { result ->
                    if (result?.trim('"') == "1") playing.incrementAndGet()
                    settled()
                }
            } catch (t: Throwable) {
                DiagLog.warn(TAG, "media probe failed", t)
                settled()
            }
        }
    }

    /** IMP-120: called by [BrowserMediaService.onDestroy] (stopSelf, trim, failure) so the keeper may restart it. */
    fun markServiceStopped() {
        synchronized(this) { serviceStarted = false }
    }

    private fun startService(ctx: Context) {
        if (serviceStarted) return
        serviceStarted = true
        try {
            ContextCompat.startForegroundService(ctx, BrowserMediaService.startIntent(ctx))
        } catch (t: Throwable) {
            // Background-start restriction (API 31+) or missing wiring: log
            // honestly, retry on the next check / next foreground.
            serviceStarted = false
            DiagLog.warn(TAG, "could not start browser media service", t)
        }
    }

    private fun stopService() {
        val ctx = appContext ?: return
        if (!serviceStarted) return
        serviceStarted = false
        runCatching { ctx.stopService(BrowserMediaService.startIntent(ctx)) }
    }
}
