package com.example.shiina.core.cap.phone

import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.SkipNode
import com.example.shiina.core.screen.uistate.SkipScan
import com.example.shiina.core.screen.uistate.SplashMemory
import com.example.shiina.core.screen.uistate.VisibleTextLine
import com.example.shiina.core.screen.uistate.screenAttempt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Splash ads: the "skip" button on screen in the first seconds after an app opens. After opening an app and before handing the UI to the model, recognize and tap it locally,
 * saving a model call and the ad countdown. Only watched during this just-opened window; "skip" elsewhere (onboarding, video intros) is not its business.
 *
 * Finding (Android-generic, brand-independent): never read the whole tree; let the system query by text and control id ([ScreenPort.skipScan]) and return only the few hits.
 * Recognition: text or description like "skip", "skip 3", "3s skip", "Skip Ad", "close ad"; or a small button with no text whose id contains skip.
 * The button must be small (under half the screen width, one eighth the height), among few page elements (a splash page has only a handful).
 * When the control tree is unreadable (ad drawn on canvas or in a web page) and the page is nearly empty, find the same words with on-device OCR and tap by position.
 */
object SplashAd {
    /** A "skip" to tap: pixel coordinates, [how] is how it was recognized (tree / ocr). */
    data class Target(val x: Int, val y: Int, val label: String, val how: String)

    private val SKIP_WORD = "(skip)"
    private val COUNT = "(\\d{1,2}(s|sec)?)"
    private val AD_WORD = "(ads?)"
    private val SKIP_TEXT = Regex("^$COUNT?$SKIP_WORD$AD_WORD?$COUNT?$", RegexOption.IGNORE_CASE)
    private val CLOSE_AD_TEXT = Regex("^$COUNT?(close)$AD_WORD$COUNT?$|^$COUNT(close)$", RegexOption.IGNORE_CASE)
    private val PUNCT = Regex("[\\s|/()\\[\\]<>.:,\u00b7\u2022>\u00bb\u203a-]+")
    private val SKIP_ID = Regex("skip|splash_?close|ad_?close|close_?ad", RegexOption.IGNORE_CASE)

    /** Only OCR when meaningful page elements number at most this (the control tree reads almost nothing). */
    const val OCR_PAGE_ELEMENTS = 10

    fun isSkipText(raw: String): Boolean {
        val t = raw.replace(PUNCT, "").lowercase()
        if (t.isEmpty() || t.length > 12) return false
        return SKIP_TEXT.matches(t) || CLOSE_AD_TEXT.matches(t)
    }

    /**
     * Pick from targeted-scan results; [pkg] is the just-opened app, and nothing is tapped when it is not on screen. Page fullness is ignored: some ads overlay an already-loaded home page,
     * so wording (only "skip" plus a countdown / "ad") and small size guard against mistaps.
     */
    fun pick(scan: SkipScan, pkg: String): SkipNode? {
        if (scan.packageName != pkg) return null
        return scan.nodes.firstOrNull { n ->
            small(n.bounds) && (isSkipText(n.text) || (n.text.isBlank() && n.id?.substringAfterLast('/')?.let(SKIP_ID::containsMatchIn) == true))
        }
    }

    /** Find from OCR results; [lines] bounds are 0-999, converted to pixels. */
    fun findInText(lines: List<VisibleTextLine>, width: Int, height: Int): Target? =
        lines.firstOrNull { isSkipText(it.text) && it.bounds.size == 4 && small(it.bounds) }?.let { l ->
            Target(px((l.bounds[0] + l.bounds[2]) / 2, width), px((l.bounds[1] + l.bounds[3]) / 2, height), l.text, "ocr")
        }

    /** bounds are already normalized to 0-999. */
    private fun small(b: List<Int>): Boolean =
        b.size == 4 && (b[2] - b[0]) in 1..500 && (b[3] - b[1]) in 1..125

    private fun px(n: Int, size: Int) = if (size <= 1) 0 else (n * (size - 1) / 999.0).toInt()
}

/**
 * Run once after opening [pkg]: targeted-scan on every UI change (cheap, no full tree; also every [POLL_MS] when unchanged), tap a "skip" when seen, including a second one right after;
 * Stop at a normal page or after enough waiting. Ports without targeted scan return directly.
 * OCR (over a second) runs alongside without blocking scanning or tapping; OCR errors count as no recognition, never as open failures.
 */
object SplashAdSkipper {
    /** At most this long between scans without a UI change (a just-started app on a blank screen emits almost no events; a scan then takes only milliseconds). */
    const val POLL_MS = 100L
    /** Minimum gap between scans: at startup events arrive in bursts, and scanning every time would hog the app's main thread. */
    const val MIN_GAP_MS = 40L
    /** How long after opening (or a tap) with no ad before passing through; a full normal page passes immediately, so this full wait only happens while the splash is still blank. */
    const val APPEAR_MS = 4_000L
    const val AFTER_TAP_MS = 1_200L
    /** Maximum taps per open. */
    const val MAX_TAPS = 3
    /** Normal page: this many meaningful controls mean no ad. */
    const val LOADED_ELEMENTS = 25
    /** Maximum time spent per open. */
    const val MAX_MS = 5_000L
    /** How long to keep watching after seeing a normal page. */
    const val LINGER_MS = 600L
    /**
     * Wait at most this long counting page controls; unfinished counts as a big (normal) page. Counting does not scan for "skip": counting alongside would fight the scan for the app's main thread,
     * dragging one scan from tens of milliseconds to over a second (seen on real devices), so pause briefly here instead.
     */
    const val COUNT_BUDGET_MS = 250L
    /** Every few rounds scan all texts and control ids; other rounds scan only the most common ones. */
    const val THOROUGH_EVERY = 3
    /** After a tap, wait at most this long for a UI reaction; if the same spot remains, tap again with a real gesture. */
    const val TAP_SETTLE_MS = 500L

    /** OCR takes over a second each: at most this many per open, and only when the page is readable yet nearly empty for this long. */
    const val MAX_OCR = 2
    const val OCR_AFTER_SPARSE_MS = 1_000L
    const val OCR_TIMEOUT_MS = 1_500L

    data class Result(val tapped: List<SplashAd.Target>)

    /** Keep watching in the background this long after handing over the screen (some ads pop up only after the home page, e.g. four or five seconds after opening). */
    const val WATCH_MS = 6_000L
    const val WATCH_POLL_MS = 200L
    const val WATCH_TAPS = 2

    /** What ad watching needs: targeted scan, control tap, coordinate tap, brief wait after tapping. One set per display: Shiina's and the user's own. */
    interface Port {
        suspend fun skipScan(thorough: Boolean, ids: List<String>): SkipScan?
        val memory: SplashMemory
        suspend fun clickSkip(key: Int): Boolean
        suspend fun tap(x: Int, y: Int)
        suspend fun settle(ms: Long)
        /** Signal that the UI changed. */
        fun changes(): Flow<Unit>
    }

    /**
     * Wait for the next scan time: wake on any UI change (topping up to [MIN_GAP_MS] from the last scan), at most [maxMs] if never changing.
     * Listening since creation, so changes during a scan are not missed.
     */
    class Waker(scope: CoroutineScope, changes: Flow<Unit>) {
        private val ch = Channel<Unit>(Channel.CONFLATED)
        private val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { changes.collect { ch.trySend(Unit) } }
        private val clock = kotlin.time.TimeSource.Monotonic
        private var last = clock.markNow()

        suspend fun next(maxMs: Long) {
            withTimeoutOrNull(maxMs) { ch.receive() }
            val since = last.elapsedNow().inWholeMilliseconds
            if (since < MIN_GAP_MS) delay(MIN_GAP_MS - since)
            last = clock.markNow()
        }

        fun close() = job.cancel()
    }

    /**
     * Remember tapped buttons: on open, take this app's remembered ids into every scan; after tapping a button with an id, if the next scan is still in the same app,
     * and that id is gone, count it dismissed and remember it. Jumping to another app after a tap (tapped into an ad) is not recorded.
     */
    internal class Recall(private val memory: SplashMemory, private val pkg: String) {
        private val known = memory.ids(pkg)
        private var pending: String? = null

        /** Ids to scan first this round: remembered ones, plus the just-tapped unverified one (without scanning it, its presence is unknown). */
        fun ids(): List<String> = pending?.let { (known + it).distinct() } ?: known

        fun tapped(node: SkipNode?) { pending = node?.id?.takeIf { it.contains(":id/") } }

        fun seen(scan: SkipScan) {
            val id = pending ?: return
            pending = null
            if (scan.packageName == pkg && scan.nodes.none { it.id == id }) memory.remember(pkg, id)
        }
    }

    fun port(screen: ScreenPort) = object : Port {
        override suspend fun skipScan(thorough: Boolean, ids: List<String>) = screen.skipScan(thorough, ids)
        override val memory get() = screen.splashMemory
        override suspend fun clickSkip(key: Int) = screen.clickSkip(key)
        override suspend fun tap(x: Int, y: Int) { screen.tapSkip(x, y) }
        override suspend fun settle(ms: Long) { screen.awaitChange(ms) }
        override fun changes() = screen.uiChanges()
    }

    fun watch(scope: CoroutineScope, screen: ScreenPort, pkg: String, onTap: (SplashAd.Target) -> Unit = {}): Job =
        watch(scope, port(screen), pkg, WATCH_MS, onTap)

    /**
     * Watch for [ms] in [scope]: on every UI change, one cheap targeted scan; tap a "skip" when seen and call [onTap].
     * Stop on app switch, display loss, tap budget exhausted, or port errors during scan/tap (e.g. foreground became a user-disabled app). On Shiina's display the model may also be acting; an ad over the page blocks its taps anyway.
     */
    fun watch(scope: CoroutineScope, port: Port, pkg: String, ms: Long, onTap: (SplashAd.Target) -> Unit = {}): Job = scope.launch {
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        var round = 0
        val tapped = mutableListOf<SplashAd.Target>()
        val wake = Waker(this, port.changes())
        val recall = Recall(port.memory, pkg)
        try { while (clock.elapsedNow().inWholeMilliseconds < ms && tapped.size < WATCH_TAPS) {
            val scan = port.skipScan(thorough = round++ % THOROUGH_EVERY == 0, ids = recall.ids()) ?: break
            recall.seen(scan)
            if (scan.packageName != null && scan.packageName != pkg) break
            val node = SplashAd.pick(scan, pkg)
            if (node == null) { wake.next(WATCH_POLL_MS); continue }
            val t = SplashAd.Target(node.centerX, node.centerY, node.text.ifBlank { node.id.orEmpty() }, "watch")
            // First tap via accessibility click; a second tap at the same spot uses a real gesture.
            if (tapped.none { it.x == t.x && it.y == t.y }) {
                if (!port.clickSkip(node.key)) port.tap(t.x, t.y)
            } else port.tap(t.x, t.y)
            recall.tapped(node)
            tapped += t
            onTap(t)
            port.settle(TAP_SETTLE_MS)
        } } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Errors while background-watching have no caller to receive them: stop like an app switch, never throw out of scope.
        } finally { wake.close() }
    }

    suspend fun run(screen: ScreenPort, pkg: String, log: ((String) -> Unit)? = null): Result {
        // The side OCR is not awaited by this call: even cancelled, it must finish reading; teardown must not be dragged by it.
        val side = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
        try {
            return skip(screen, pkg, side, log)
        } finally {
            side.cancel()
        }
    }

    private suspend fun skip(screen: ScreenPort, pkg: String, side: CoroutineScope, log: ((String) -> Unit)?): Result {
        val tapped = mutableListOf<SplashAd.Target>()
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        fun now() = clock.elapsedNow().inWholeMilliseconds
        // Last round's full-page control count; -1 when never counted.
        var n = -1
        var ocr: Deferred<List<VisibleTextLine>?>? = null
        var ocrLeft = MAX_OCR
        var waitUntil = APPEAR_MS
        var sparseSince: Long? = null
        var round = 0
        var loadedAt: Long? = null
        val wake = Waker(side, screen.uiChanges())
        val recall = Recall(screen.splashMemory, pkg)
        while (tapped.size < MAX_TAPS && now() < MAX_MS && now() < waitUntil) {
            val at = now()
            val scan = screen.skipScan(thorough = round++ % THOROUGH_EVERY == 0, ids = recall.ids()) ?: return Result(tapped)
            recall.seen(scan)
            log?.invoke("t=$at scanMs=${now() - at} pkg=${scan.packageName} n=$n ids=${recall.ids().size} hits=${scan.nodes.map { it.text + "#" + it.id?.substringAfterLast('/') }}")
            val sameApp = scan.packageName == null || scan.packageName == pkg
            // Jumped to another app after tapping (ad landing page): stop watching.
            if (!sameApp && tapped.isNotEmpty()) break
            val node = SplashAd.pick(scan, pkg)
            var target = node?.let { SplashAd.Target(it.centerX, it.centerY, it.text.ifBlank { it.id.orEmpty() }, "a11y") }
            if (target == null) {
                // Only count page controls on a miss (count after scanning, never fighting the scan for the app's main thread); a full count means a normal page. Splash trees are small and count instantly;
                // slow counting means a big page, also treated as normal (do not wait; let it finish alongside).
                if (loadedAt == null) {
                    val counting = side.async { screen.pageContent(LOADED_ELEMENTS) }
                    n = withTimeoutOrNull(COUNT_BUDGET_MS) { counting.await() ?: -1 } ?: LOADED_ELEMENTS.also { log?.invoke("count slow at ${now()}") }
                    // A normal page appeared: keep cheap-scanning briefly, since some ads immediately overlay the home page.
                    if (sameApp && n >= LOADED_ELEMENTS) loadedAt = now()
                }
                if (loadedAt != null && now() - loadedAt >= LINGER_MS) break
                // Windows readable yet nearly empty (ad drawn on canvas/in a web page, unreadable in the tree): OCR once alongside. Unreadable windows usually mean a blank screen; skip OCR then.
                sparseSince = if (scan.packageName == pkg && n in 0..SplashAd.OCR_PAGE_ELEMENTS) sparseSince ?: at else null
                val pending = ocr
                if (pending != null && pending.isCompleted) {
                    ocr = null
                    target = pending.await()?.let { SplashAd.findInText(it, scan.width, scan.height) }
                    log?.invoke("ocr done at ${now()} -> $target")
                } else if (pending == null && ocrLeft > 0 && sparseSince != null && at - sparseSince >= OCR_AFTER_SPARSE_MS) {
                    ocrLeft--
                    sparseSince = null
                    log?.invoke("ocr at $at")
                    // OCR needs a settled frame and splash motion can stall it tens of seconds: give up at the deadline; errors count as no recognition (cancellation and app-access refusals still propagate).
                    ocr = side.async { withTimeoutOrNull(OCR_TIMEOUT_MS) { screenAttempt { screen.readVisibleText() } } }
                }
                if (target == null) { wake.next(POLL_MS); continue }
            }
            val t = target ?: continue
            val before = tapped.count { it.x == t.x && it.y == t.y }
            // Two taps at the same spot with no reaction (button ignores taps, only the countdown works): stop tapping.
            if (before >= 2) break
            // First tap via accessibility click (fastest); a second tap at the same spot uses a real gesture.
            if (node != null && before == 0) {
                if (!screen.clickSkip(node.key)) screen.tapSkip(t.x, t.y)
            } else screen.tapSkip(t.x, t.y)
            recall.tapped(node)
            tapped += t
            log?.invoke("tap $t at ${now()}")
            ocr?.cancel()
            ocr = null
            n = -1
            loadedAt = null
            screen.awaitChange(TAP_SETTLE_MS)
            waitUntil = now() + AFTER_TAP_MS
            sparseSince = null
        }
        return Result(tapped)
    }
}
