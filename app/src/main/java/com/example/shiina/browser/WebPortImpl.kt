package com.example.shiina.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.KeyEvent
import android.webkit.WebView
import com.example.shiina.core.cap.web.CapturedResponse
import com.example.shiina.core.cap.web.DEVTOOLS_UNAVAILABLE
import com.example.shiina.core.cap.web.DIALOG_OPEN
import com.example.shiina.core.cap.web.DevtoolsUnavailable
import com.example.shiina.core.cap.web.WebDialogOpen
import com.example.shiina.core.cap.web.WebTabCrashed
import com.example.shiina.core.cap.web.cdp.CdpConnectionClosedException
import com.example.shiina.core.cap.web.cdp.CdpGeometry
import com.example.shiina.core.cap.web.cdp.CdpSession
import com.example.shiina.core.cap.web.cdp.InputOutcome
import com.example.shiina.core.cap.web.cdp.ReadScriptRunner
import com.example.shiina.core.cap.web.cdp.input
import com.example.shiina.core.cap.web.cdp.mouseDrag
import com.example.shiina.core.cap.web.cdp.mouseMove
import com.example.shiina.core.cap.web.cdp.viewportCssWidth
import com.example.shiina.core.cap.web.DownloadInfo
import com.example.shiina.core.cap.web.EvalJs
import com.example.shiina.core.cap.web.KeepOpenResult
import com.example.shiina.core.cap.web.NO_DIALOG
import com.example.shiina.core.cap.web.PageRead
import com.example.shiina.core.cap.web.PageText
import com.example.shiina.core.cap.web.ScriptBridge
import com.example.shiina.core.cap.web.ScriptRun
import com.example.shiina.core.cap.web.SiteModeResult
import com.example.shiina.core.cap.web.TabInfo
import com.example.shiina.core.cap.web.WaitKind
import com.example.shiina.core.cap.web.WaitOutcome
import com.example.shiina.core.cap.web.WebPoint
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.wholeEnd
import com.example.shiina.core.net.UrlHost
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.KeyInjectDenied
import com.example.shiina.core.screen.uistate.KeyCombo
import com.example.shiina.core.screen.uistate.ScreenCheck
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.uistate.Verification
import com.example.shiina.core.screen.uistate.WebInfo
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.OkHttpClient
import com.example.shiina.core.net.NetProxy
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * The `:app` implementation of core's [com.example.shiina.core.cap.web.WebPort]
 * against the live [WebView]s owned by [BrowserStore] (P131).
 *
 * Honesty rules, following the core contract:
 * - Everything a plain WebView can really do is real: navigation (resolves
 *   on page-finish / main-frame error), page reading (injected extractor
 *   JS + core's PageDigest folding/quality), element snapshot/tap/type/
 *   scroll/swipe via JS-resolved centres + synthetic touches, tabs (one
 *   WebView per tab, capped), downloads (DownloadListener → OkHttp into
 *   filesDir/downloads), upload (real file chooser when the host provides
 *   one), keep-open (one page, core's [com.example.shiina.core.cap.web.KEEP_OPEN_HOURS]),
 *   site mode (per-host UA switch + reload), wait_for (polling JS probes;
 *   NETWORK_IDLE waits on the tab's [NetworkTracker] ledger), capture of
 *   the rendered page (screenshotPng — the pixel capture the observe tool
 *   takes).
 * - DevTools-backed pieces are real when a CDP session attaches per tab
 *   via [WebDevtoolsHost] (direct abstract socket, helper relay as
 *   fallback), and fail `devtools_unavailable` honestly when none does:
 *   `evaluate` runs in core's isolated read world (it additionally refuses
 *   anything that would mutate the page — `read_only` fragment — rather
 *   than running model JS in the page's own world; see
 *   [SENSITIVE_JS_TOKENS]), `hover`/`drag` send real CDP mouse input
 *   (view→CSS conversion via core `CdpGeometry` + the browser-reported
 *   viewport width; `input_uncertain` when events may have landed before
 *   a failure), `captures`/`capture` read the per-tab network ledger
 *   fed by `Network.*` events ([NetworkTracker]), fetching one response
 *   body on demand, and `runScript` (`web_script`) runs in core's
 *   page-script world over the same session via [PageScriptRunner]:
 *   every `shiina.*` call returns through core's [ScriptBridge] action
 *   path, and query/read calls are answered from the reader world.
 *   `selectOption`/`pressCombo` stay native (JS select / dispatched
 *   KeyEvents).
 *
 * Threading: WebView is main-thread-only. Every WebView touch runs via
 * [onMain]. Downloads run on a bounded coroutine scope
 * ([downloadScope]: IO.limitedParallelism(3)) off the main thread.
 */
class WebPortImpl(private val store: BrowserStore) :
    com.example.shiina.core.cap.web.WebPort {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = ShiinaJson.lenientKeys

    private val downloadsClient: OkHttpClient by lazy {
        NetProxy.shared.base().newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .dns(com.example.shiina.core.cap.web.DownloadAddressPolicy.guardedDns())
            .build()
    }

    // IMP-171: active downloads keyed by record id so the sheet can cancel
    // them; the call itself is the cancellation handle.
    private val activeDownloads = Collections.synchronizedMap(mutableMapOf<String, Call>())

    // Load waiters: tabId -> continuations waiting for onPageFinished.
    private val loadWaiters = mutableMapOf<String, MutableList<CancellableContinuation<Unit>>>()
    private val dialogWaiters = mutableMapOf<String, MutableList<CancellableContinuation<Unit>>>()
    private val crashTabs: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** Per-host site mode: host -> true=mobile UA, false=desktop UA. Persisted (P134). */
    private val siteModeByHost = mutableMapOf<String, Boolean>()

    /** True when the persisted per-host mode (P134) was loaded for a host. */
    @Volatile private var siteModesLoaded = false

    // P131: one isolated-world read-script runner per tab, keyed to the
    // CDP session it was created on; a detach/reattach (new session object)
    // evicts the stale runner instead of reusing a dead world.
    private val readRunners = HashMap<String, Pair<CdpSession, ReadScriptRunner>>()

    private fun readRunner(tab: BrowserTab, session: CdpSession): ReadScriptRunner =
        synchronized(readRunners) {
            val cached = readRunners[tab.id]
            if (cached != null && cached.first === session && !session.closed.value) {
                cached.second
            } else {
                ReadScriptRunner(session).also { readRunners[tab.id] = session to it }
            }
        }

    // P131: one network tracker per tab, keyed to the CDP session it was
    // started on (same eviction rule as readRunners). Polish: started
    // eagerly at tab attach (see attachFor below) so navigate-settled and
    // captures see traffic from the first load, not only from the first
    // capture/wait call; closed on tab close. A failed eager start is
    // swallowed here (the tab still works without DevTools) and retried
    // lazily by trackerFor when a capture actually needs it.
    private val networkTrackers = HashMap<String, Pair<CdpSession, NetworkTracker>>()
    private val trackerScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

    // P131: the helper relay (shell-uid `openDevtoolsSocket`, Shiina's second
    // route when the app sandbox refuses the direct abstract-socket connect)
    // is installed lazily on first attach from the process's single
    // PhoneServices hub. ShiinaApplication may instead set
    // WebDevtoolsHost.relay directly at process start (Shiina's wiring); then
    // this is a no-op. When it cannot be installed the relay stays null and
    // attach is direct-only — still honest, never a fake session.
    private val relayLock = Any()
    @Volatile private var relayInstallTried = false

    private fun ensureDevtoolsRelay() {
        if (WebDevtoolsHost.relay != null || relayInstallTried) return
        synchronized(relayLock) {
            if (WebDevtoolsHost.relay != null || relayInstallTried) return
            relayInstallTried = true
            WebDevtoolsHost.relay = runCatching {
                com.example.shiina.cap.phone.PhoneServices.of(store.context()).hub::openDevtoolsSocket
            }.getOrNull()
        }
    }

    /** The one CDP attach used by every DevTools-backed path in this port. */
    private suspend fun attachFor(tab: BrowserTab): CdpSession? {
        ensureDevtoolsRelay()
        val session = WebDevtoolsHost.attach(tab.id, tab.url.value.takeIf { it.isNotBlank() })
        if (session != null) startTrackerEagerly(tab, session)
        return session
    }

    /**
     * IMP-119: if this tab already has a CDP session (attached by an earlier
     * DevTools path), start its network tracker now — before loadUrl — so
     * the ledger covers this navigation's first requests instead of only
     * attaching lazily at the first captures call (which misses them).
     * Never attaches a new session for a mere navigation.
     */
    private fun startExistingSessionTracker(tab: BrowserTab) {
        val session = WebDevtoolsHost.session(tab.id) ?: return
        startTrackerEagerly(tab, session)
        markActionIfTracked(tab)
    }

    /**
     * Polish (P131 lazy-start): start (or reuse) the tab's network tracker
     * at attach time so the ledger covers the first navigation. Idempotent
     * per session; a start failure is swallowed (honest `devtools_unavailable`
     * still surfaces from lazy [trackerFor] when a capture needs it).
     */
    private fun startTrackerEagerly(tab: BrowserTab, session: CdpSession) {
        val cached = synchronized(networkTrackers) { networkTrackers[tab.id] }
        if (cached != null && cached.first === session && cached.second.alive) return
        val tracker = NetworkTracker(session)
        synchronized(networkTrackers) { networkTrackers[tab.id] = session to tracker }
        cached?.second?.close()
        trackerScope.launch {
            runCatching { tracker.start() }
        }
    }

    private suspend fun trackerFor(tab: BrowserTab): NetworkTracker {
        val session = attachFor(tab) ?: throw DevtoolsUnavailable()
        val cached = synchronized(networkTrackers) { networkTrackers[tab.id] }
        val tracker = if (cached != null && cached.first === session && cached.second.alive) {
            cached.second
        } else {
            NetworkTracker(session).also {
                synchronized(networkTrackers) { networkTrackers[tab.id] = session to it }
                cached?.second?.close()
            }
        }
        if (!tracker.start()) throw DevtoolsUnavailable()
        return tracker
    }

    /** The tab's already-running tracker, if any; never attaches/starts one. */
    private fun existingTracker(tab: BrowserTab): NetworkTracker? {
        val tracker = synchronized(networkTrackers) { networkTrackers[tab.id]?.second } ?: return null
        return tracker.takeIf { it.alive }
    }

    /** Mark an action boundary on the tab's tracker when one is already running; never starts one for a mere mark. */
    private fun markActionIfTracked(tab: BrowserTab) {
        existingTracker(tab)?.markAction()
    }

    /**
     * Drop every piece of per-tab CDP/waiter state for [tabId]: closes the
     * network tracker, evicts the read runner, and wakes load/dialog waiters
     * so a caller suspended on a closing tab returns instead of hanging to
     * its timeout. Called by [closeTab] here and by the store for UI-side
     * closes (tab eviction, close-all); idempotent.
     */
    internal fun forgetTab(tabId: String) {
        synchronized(networkTrackers) { networkTrackers.remove(tabId)?.second?.close() }
        synchronized(readRunners) { readRunners.remove(tabId) }
        synchronized(loadWaiters) {
            loadWaiters.remove(tabId)?.forEach { c -> if (c.isActive) c.resume(Unit) }
        }
        synchronized(dialogWaiters) {
            dialogWaiters.remove(tabId)?.forEach { c -> if (c.isActive) c.resume(Unit) }
        }
        crashTabs.remove(tabId)
    }

    /** [forgetTab] for every tab (store close-all path). */
    internal fun forgetAllTabs() {
        synchronized(networkTrackers) {
            networkTrackers.values.forEach { it.second.close() }
            networkTrackers.clear()
        }
        synchronized(readRunners) { readRunners.clear() }
        synchronized(loadWaiters) {
            loadWaiters.values.flatten().forEach { c -> if (c.isActive) c.resume(Unit) }
            loadWaiters.clear()
        }
        synchronized(dialogWaiters) {
            dialogWaiters.values.flatten().forEach { c -> if (c.isActive) c.resume(Unit) }
            dialogWaiters.clear()
        }
        crashTabs.clear()
    }

    private val seqLock = Any()
    private var tabSeq = 0
    private fun seqFor(tab: BrowserTab): Int = synchronized(seqLock) {
        tab.snapshotSeq.also { tab.snapshotSeq = it + 1 }
    }

    internal fun onPageLoadFinished(tab: BrowserTab) {
        synchronized(loadWaiters) {
            loadWaiters.remove(tab.id)?.forEach { c -> if (c.isActive) c.resume(Unit) }
        }
    }

    internal fun onPageDialogOpened(tab: BrowserTab) {
        synchronized(dialogWaiters) {
            dialogWaiters.remove(tab.id)?.forEach { c -> if (c.isActive) c.resume(Unit) }
        }
    }

    internal fun onTabCrashed(tab: BrowserTab) {
        crashTabs += tab.id
        onPageLoadFinished(tab)
    }

    private fun checkCrashed(tab: BrowserTab?) {
        if (tab != null && tab.id in crashTabs) {
            throw com.example.shiina.core.cap.web.WebTabCrashed(tab.id)
        }
    }

    private suspend inline fun <T> onMain(crossinline block: () -> T): T =
        withContext(Dispatchers.Main.immediate) { block() }

    private fun tabById(id: String): BrowserTab? = store.tabs.value.firstOrNull { it.id == id }

    private fun currentTabOrNull(): BrowserTab? = store.currentTab

    private fun currentWebView(tab: BrowserTab): WebView =
        ensureWebView(store.context(), store, tab)

    // ------------------------------------------------------------------
    // Navigation
    // ------------------------------------------------------------------

    override suspend fun navigate(url: String, newTab: Boolean): com.example.shiina.core.cap.web.NavResult {
        val trimmed = url.trim()
        val external = com.example.shiina.core.cap.web.WebUrlPolicy.external(trimmed)
        if (external != null) {
            val tab = if (newTab) store.newTab() else currentTabOrNull() ?: store.newTab()
            return com.example.shiina.core.cap.web.NavResult(
                tab = tab.toTabInfo(current = tab.id == store.currentTabId.value),
                loaded = false, httpStatus = null, newTab = newTab, externalLink = external,
            )
        }
        val tab = when {
            newTab -> store.newTab()
            else -> currentTabOrNull() ?: store.newTab()
        }
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        // IMP-119: start the tracker at navigate time (before loadUrl)
        // when a session already exists for this tab, so the ledger
        // covers this navigation's first requests instead of only
        // attaching lazily at the first captures call (which misses
        // them). Never attaches a new session for a mere navigation.
        startExistingSessionTracker(tab)
        // If this tab already has a running network tracker (started by an
        // earlier captures/NETWORK_IDLE call), its ledger can honestly report
        // `settled` after this load; without one we never force an attach
        // just to fill the field (null = no DevTools signal, per contract).
        val settledTracker = existingTracker(tab)
        markActionIfTracked(tab)
        // IMP-119: arm the waiter AND mark loading before loadUrl, so a
        // fast finish can neither complete before the waiter exists nor
        // leave awaitLoadFinished returning on a stale not-loading.
        onMain {
            tab.setLoading(true)
            loadWaiters.getOrPut(tab.id) { mutableListOf() }
        }
        onMain { wv.loadUrl(trimmed) }
        val completed = awaitLoadFinished(tab, NAV_TIMEOUT_MS)
        checkCrashed(tab)
        val netError = tab.lastNetError
        val loaded = completed && netError == null
        // A download that replaced the navigation: the DownloadListener
        // enqueues off the main thread; give it a brief chance to land.
        val download = if (!loaded || netError != null) {
            delay(300)
            store.downloads.value.firstOrNull { it.url == trimmed && it.status == "running" }
                ?.let { it.toDownloadInfo() }
        } else null
        val settled = if (loaded && download == null) settledTracker?.awaitIdle(NAV_SETTLE_MS) else null
        return com.example.shiina.core.cap.web.NavResult(
            tab = tab.toTabInfo(current = tab.id == store.currentTabId.value),
            loaded = loaded && download == null,
            httpStatus = tab.httpStatus,
            newTab = newTab,
            externalLink = null,
            settled = settled, // null when no tracker was already running for this tab
            netError = netError,
            upgradedFrom = null,
            download = download,
        )
    }

    /** Suspends until the current load of [tab] finishes (already-finished loads return at once). */
    private suspend fun awaitLoadFinished(tab: BrowserTab, timeoutMs: Long): Boolean {
        // IMP-119: register first, then re-check loading under the lock —
        // checking `loading` before registering loses a fast finish that
        // lands between the check and the registration (waiter never runs).
        if (!tab.loading.value) return true
        val done = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Unit> { cont ->
                val alreadyFinished = synchronized(loadWaiters) {
                    if (!tab.loading.value) {
                        true
                    } else {
                        loadWaiters.getOrPut(tab.id) { mutableListOf() } += cont
                        false
                    }
                }
                if (alreadyFinished && cont.isActive) cont.resume(Unit)
                cont.invokeOnCancellation {
                    synchronized(loadWaiters) { loadWaiters[tab.id]?.remove(cont) }
                }
            }
        }
        return done != null
    }

    // ------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------

    override suspend fun readPage(maxChars: Int, offset: Int, scrollLazy: Boolean): PageText =
        readPage(maxChars, offset, offset, scrollLazy)

    // IMP-170: reader reads chain text and blocks by separate offsets
    // (a text cut can land mid-block); other callers keep offset == blockOffset.
    suspend fun readPage(maxChars: Int, offset: Int, blockOffset: Int, scrollLazy: Boolean): PageText {
        val tab = currentTabOrNull()
            ?: return PageText("", "", "", emptyList(), emptyList(), false, null)
        checkCrashed(tab)
        return readTab(tab, maxChars, offset, blockOffset, scrollLazy, unfold = false)
    }

    override suspend fun read(req: PageRead): PageText {
        if (req.url == null) {
            val tab = currentTabOrNull()
                ?: return PageText("", "", "", emptyList(), emptyList(), false, null)
            checkCrashed(tab)
            return readTab(tab, req.maxChars, req.offset, req.offset, req.lazy, unfold = req.unfold)
        }
        // Background read in a temporary tab that never becomes current.
        val bgUrl = req.url ?: return readPage(req.maxChars, req.offset, req.lazy)
        val tab = store.newBackgroundTab(bgUrl) // throws when the cap is hit
        try {
            val wv = onMain { currentWebView(tab) }
            // IMP-119: same arming as navigate() — mark loading + arm the
            // waiter BEFORE loadUrl, so a fast finish cannot slip past
            // awaitLoadFinished (which would otherwise see not-loading
            // from a stale tab and read a half-loaded page).
            onMain {
                tab.setLoading(true)
                loadWaiters.getOrPut(tab.id) { mutableListOf() }
            }
            onMain { wv.loadUrl(bgUrl) }
            awaitLoadFinished(tab, NAV_TIMEOUT_MS)
            checkCrashed(tab)
            if (tab.lastNetError != null) {
                return PageText(
                    url = bgUrl, title = tab.title.value, text = "",
                    links = emptyList(), images = emptyList(), truncated = false,
                    nextOffset = null, netError = tab.lastNetError,
                )
            }
            return readTab(tab, req.maxChars, req.offset, req.offset, req.lazy, unfold = req.unfold, background = true)
        } finally {
            store.closeTab(tab.id)
        }
    }

    private suspend fun readTab(
        tab: BrowserTab,
        maxChars: Int,
        offset: Int,
        blockOffset: Int,
        scrollLazy: Boolean,
        unfold: Boolean,
        background: Boolean = false,
    ): PageText {
        if (tab.loading.value) awaitLoadFinished(tab, READ_WAIT_MS)
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        if (scrollLazy && !background) {
            onMain {
                runCatching {
                    wv.evaluateJavascript("window.scrollTo(0, document.body ? document.body.scrollHeight : 0)", null)
                }
            }
            delay(350)
            onMain {
                runCatching { wv.evaluateJavascript("window.scrollTo(0, 0)", null) }
            }
        }
        val raw = evalJsBlocking(wv, DIGEST_JS, READ_SCRIPT_TIMEOUT_MS)
        val digestObj = parseDigest(raw) ?: return PageText(
            // IMP-119: wv.url is main-thread state — read it on Main.
            url = onMain { wv.url.orEmpty() }, title = tab.title.value, text = "",
            links = emptyList(), images = emptyList(), truncated = false, nextOffset = null,
        )
        val digest = com.example.shiina.core.cap.web.PageDigest.parse(digestObj)
        val rendered = com.example.shiina.core.cap.web.PageDigest.render(digest, unfold)
        val quality = com.example.shiina.core.cap.web.PageDigest.quality(
            digest, rendered, checkScreenFor(tab, digest), tab.httpStatus,
        )
        val segment = reqSegment(rendered.text, maxChars.coerceAtLeast(1), offset.coerceAtLeast(0))
        // IMP-170: carry this read's slice of the digest blocks for the
        // reader overlay. readerSegment uses the same budget, but its
        // offset chain is block-aligned (blockOffset/blockNextOffset):
        // a text cut can land mid-block, so chaining blocks by the text
        // offset would repeat the straddling block on "continue".
        val (blocks, blockNext) = com.example.shiina.core.cap.web.PageDigest.readerSegment(
            digest, unfold, maxChars.coerceAtLeast(1), blockOffset.coerceAtLeast(0),
        )
        return PageText(
            url = digest.url.ifBlank { tab.url.value },
            title = digest.title.ifBlank { tab.title.value },
            text = segment.text,
            links = rendered.links,
            images = digest.images,
            truncated = segment.nextOffset != null,
            nextOffset = segment.nextOffset,
            quality = quality,
            netError = tab.lastNetError,
            blocks = blocks,
            blockNextOffset = blockNext,
        )
    }

    private fun reqSegment(text: String, maxChars: Int, offset: Int): com.example.shiina.core.cap.web.PageSegment {
        val start = offset.coerceIn(0, text.length)
        val end = text.wholeEnd(start, maxChars)
        return com.example.shiina.core.cap.web.PageSegment(
            text.substring(start, end), end.takeIf { it < text.length },
        )
    }

    private fun checkScreenFor(
        tab: BrowserTab,
        digest: com.example.shiina.core.cap.web.PageDigest.Digest,
    ): ScreenCheck? {
        val host = UrlHost.of(tab.url.value) ?: return null
        val facts = com.example.shiina.core.cap.web.PageDigest.barrierFacts(digest, tab.httpStatus, host)
        // WebBarrier.classify runs the base diagnosis itself and adds the
        // web-specific barrier signals (risk-control status, captcha frames).
        return com.example.shiina.core.cap.web.WebBarrier.classify(facts)
    }

    private fun parseDigest(rawJson: String?): JsonObject? {
        if (rawJson == null || rawJson == "null") return null
        // evaluateJavascript returns a JSON string literal; unwrap one level.
        val inner = runCatching {
            val el = json.parseToJsonElement(rawJson)
            (el as? JsonPrimitive)?.content ?: rawJson
        }.getOrDefault(rawJson)
        return runCatching { json.parseToJsonElement(inner).jsonObject }.getOrNull()
    }

    // ------------------------------------------------------------------
    // evaluate / runScript (isolated read worlds — DevTools only)
    // ------------------------------------------------------------------

    override suspend fun evaluate(script: String, timeoutMs: Long, args: JsonObject?): EvalJs {
        val tab = currentTabOrNull() ?: return EvalJs.Failed("no_tab_open", "no tab is open")
        checkCrashed(tab)
        markActionIfTracked(tab)
        // Running model JS in the page's own world (evaluateJavascript)
        // would let it read secrets and mutate the page, which core's read
        // scripts forbid by construction. Anything that smells like a
        // mutation, network call, navigation or secret read is refused
        // with core's codes below; the rest runs in the isolated world
        // behind the attached CDP session, never in the page's own world.
        // A page dialog pauses the page: report dialog_open at once instead
        // of queueing a script behind a page that cannot answer (Shiina's guard).
        if (tab.pendingDialog != null) throw WebDialogOpen(tab.id)
        val refusal = evaluateRefusal(script)
        if (refusal != null) return refusal
        // P131: consume the CDP port for real — attach per tab via
        // WebDevtoolsHost (direct abstract socket, helper relay as fallback)
        // and run the read script in core's isolated world. When neither
        // route connects, fail devtools_unavailable honestly.
        val session = attachFor(tab)
            ?: return EvalJs.Failed(
                DEVTOOLS_UNAVAILABLE,
                "Page read scripts need the page's isolated DevTools world; no DevTools session could be attached to this tab.",
            )
        return try {
            readRunner(tab, session).run(script, args, timeoutMs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            EvalJs.Failed(DEVTOOLS_UNAVAILABLE, "DevTools read world lost: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override suspend fun runScript(
        code: String, timeoutMs: Long, bridge: ScriptBridge,
    ): ScriptRun {
        val tab = currentTabOrNull() ?: return ScriptRun.Failed("no_tab_open", "no tab is open")
        checkCrashed(tab)
        if (tab.pendingDialog != null) throw WebDialogOpen(tab.id)
        markActionIfTracked(tab)
        // P131: consume the CDP port for real — the same per-tab session
        // evaluate/hover/drag use, driven by PageScriptRunner: model code
        // runs in the page-script world, each shiina.* call goes through
        // core's ScriptBridge (guards/limits/counting live there), and
        // query/read calls are answered from the reader world. When no
        // DevTools route connects, fail devtools_unavailable honestly and
        // never call the bridge.
        val session = attachFor(tab)
            ?: return ScriptRun.Failed(
                DEVTOOLS_UNAVAILABLE,
                "Page scripts need the page's DevTools connection, which this tab does not have right now.",
            )
        return try {
            // Re-checked before every shiina action: the tab may crash, change
            // or grow a page dialog while the script is running.
            PageScriptRunner(session, preflight = {
                when {
                    tab.id in crashTabs -> ScriptRun.Failed("tab_crashed", "The page's tab crashed.")
                    tab.pendingDialog != null -> ScriptRun.Failed(
                        DIALOG_OPEN,
                        "A page dialog is open; answer it (web_interact dialog) before more script runs.",
                    )
                    currentTabOrNull() !== tab -> ScriptRun.Failed("tab_changed", "The current tab changed, so the script stopped.")
                    else -> null
                }
            }).run(code, timeoutMs, bridge)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CdpConnectionClosedException) {
            if (tab.id in crashTabs) throw WebTabCrashed(tab.id)
            ScriptRun.Failed(DEVTOOLS_UNAVAILABLE, "DevTools connection was lost: ${e.message ?: "closed"}")
        }
    }

    /** Refuses model JS that would mutate / navigate / touch secrets / use the network. */
    private fun evaluateRefusal(script: String): EvalJs.Failed? =
        WebPortJsSafety.evaluateRefusal(script)

    // ------------------------------------------------------------------
    // Tabs
    // ------------------------------------------------------------------

    override suspend fun tabs(): List<TabInfo> = store.tabInfos()

    override suspend fun switchTab(tabId: String): TabInfo? {
        val tab = tabById(tabId) ?: return null
        checkCrashed(tab)
        return if (store.switchTab(tabId)) tab.toTabInfo(current = true) else null
    }

    override suspend fun closeTab(tabId: String): Boolean {
        if (tabById(tabId) == null) return false
        forgetTab(tabId)
        return store.closeTab(tabId)
    }

    // ------------------------------------------------------------------
    // Downloads / upload
    // ------------------------------------------------------------------

    override suspend fun downloads(): List<DownloadInfo> = store.downloads.value.map { it.toDownloadInfo() }

    /** Called (main thread) by the WebView DownloadListener. */
    internal fun enqueueDownload(
        tabId: String, url: String, userAgent: String?,
        contentDisposition: String?, mimeType: String?,
    ) {
        val name = suggestedFileName(url, contentDisposition)
        val dir = store.downloadsDir()
        val file = uniqueFile(dir, name)
        val rec = DownloadRecord(
            url = url, fileName = file.name, mime = mimeType,
            path = file.absolutePath, status = "running",
        )
        store.addDownload(rec)
        startDownload(rec, userAgent)
    }

    /** IMP-171: cancel an active download. The partial file is kept so the
     *  user can resume it later; status becomes "cancelled". */
    internal fun cancelDownload(id: String) {
        activeDownloads.remove(id)?.cancel()
        val rec = store.downloads.value.firstOrNull { it.id == id } ?: return
        if (rec.status == "running") {
            store.updateDownload(id, bytes = File(rec.path).length(), status = "cancelled", error = "cancelled")
        }
    }

    /** IMP-171: resume/retry a cancelled or failed download. When a partial
     *  file exists we send Range and append only on HTTP 206; a server that
     *  ignores Range (200) restarts the file from zero. */
    internal fun resumeDownload(id: String, userAgent: String? = null) {
        val rec = store.downloads.value.firstOrNull { it.id == id } ?: return
        if (rec.status == "running" || rec.status == "done") return
        store.updateDownload(id, status = "running", error = "")
        startDownload(rec, userAgent)
    }

    // IMP-020: bounded download pool. Dispatchers.IO.limitedParallelism(3)
    // caps concurrent transfers; a SupervisorJob keeps one failed
    // download from cancelling the rest. (see trackerScope pattern above)
    private val downloadScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO.limitedParallelism(3),
    )

    private fun startDownload(rec: DownloadRecord, userAgent: String?) {
        downloadScope.launch {
            // IMP-020: queued behind the bound, a download cancelled
            // before it starts must not run (its status is already
            // "cancelled"/terminal by the time the pool reaches it).
            if (rec.status != "running") return@launch
            val file = File(rec.path)
            val resumeFrom = if (file.isFile) file.length() else 0L
            val req = Request.Builder().url(rec.url)
                .header("User-Agent", userAgent ?: "ShiinaBrowser")
            cookieHeader(rec.url)?.let { req.header("Cookie", it) }
            if (resumeFrom > 0L) req.header("Range", "bytes=$resumeFrom-")
            val call = downloadsClient.newCall(req.build())
            activeDownloads[rec.id] = call
            try {
                val refusal = com.example.shiina.core.cap.web.DownloadAddressPolicy.refusal(rec.url)
                if (refusal != null) {
                    store.updateDownload(rec.id, status = "failed", error = refusal)
                    return@launch
                }
                call.execute().use { resp: Response ->
                    if (call.isCanceled()) {
                        store.updateDownload(rec.id, bytes = file.length(), status = "cancelled", error = "cancelled")
                        return@launch
                    }
                    if (!resp.isSuccessful && resp.code != 416) {
                        store.updateDownload(rec.id, status = "failed", error = "HTTP ${resp.code}")
                        return@launch
                    }
                    if (resp.code == 416) {
                        // Range already satisfied: the partial file is complete.
                        store.updateDownload(rec.id, bytes = file.length(), status = "done", error = "")
                        return@launch
                    }
                    val body = resp.body ?: run {
                        store.updateDownload(rec.id, status = "failed", error = "empty response body")
                        return@launch
                    }
                    // IMP-171 progress bar: expected total from
                    // Content-Length (fresh) or Content-Range's total
                    // (resumed). Unknown (-1) leaves the bar indeterminate.
                    val append = resumeFrom > 0L && resp.code == 206
                    val expectedTotal = when {
                        append -> resp.header("Content-Range")
                            ?.substringAfterLast('/')?.toLongOrNull()
                            ?.takeIf { it > 0L }
                        else -> body.contentLength().takeIf { it > 0L }
                    }
                    if (expectedTotal != null) {
                        store.updateDownload(rec.id, totalBytes = expectedTotal)
                    }
                    file.parentFile?.mkdirs()
                    java.io.FileOutputStream(file, append).use { out ->
                        val input = body.byteStream()
                        val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = if (append) resumeFrom else 0L
                        while (true) {
                            if (call.isCanceled()) break
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            store.updateDownload(rec.id, bytes = total)
                        }
                        out.flush()
                    }
                    if (call.isCanceled()) {
                        store.updateDownload(rec.id, bytes = file.length(), status = "cancelled", error = "cancelled")
                    } else {
                        store.updateDownload(
                            rec.id, bytes = file.length().takeIf { it > 0 } ?: 0L, status = "done", error = "",
                        )
                    }
                }
            } catch (e: Exception) {
                if (call.isCanceled()) {
                    store.updateDownload(rec.id, bytes = file.length(), status = "cancelled", error = "cancelled")
                } else {
                    // Keep the partial file for resume; only a fresh start
                    // with zero bytes has nothing to keep.
                    store.updateDownload(
                        rec.id, bytes = file.length(),
                        status = "failed", error = e.message ?: e.javaClass.simpleName,
                    )
                }
            } finally {
                activeDownloads.remove(rec.id)
            }
        }
    }

    override suspend fun upload(ref: String, snapshotId: String, paths: List<String>): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val webView = tab.webView ?: return ActionResult.Failed("no_tab_open")
        val el = resolveElement(tab, ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        // Map /workspace/<path> onto a conversation workspace dir under
        // filesDir/workspaces (SandboxWorkspaceDirs layout); core already
        // range-checked against this run's conversation, and the canonical
        // prefix check here rejects symlinks escaping any workspace root.
        val files = paths.mapNotNull { workspaceFile(it) }
        if (files.size != paths.size) {
            return ActionResult.Failed("file_not_found", "one of the files is not available to upload")
        }
        clickElement(webView, tab, el)
        // A WebView cannot set files on an <input> programmatically; delivery
        // routes through the page's real file chooser, so report honestly
        // that the chooser was opened for the gated files (core maps a
        // missing chooser to upload_not_opened on the next observe).
        return ActionResult.Ok(changed = false, hint = "file chooser opened for ${files.size} file(s)")
    }

    private fun workspaceFile(path: String): File? {
        // Only /workspace/<path> shapes are uploadable (core already gates the
        // exact conversation). Resolve symlink-safe under the workspaces root
        // (SandboxWorkspaceDirs layout) so a symlink cannot escape to the
        // skills tree or app-private files.
        if (!path.startsWith("/workspace/")) return null
        val rel = path.removePrefix("/workspace/")
        if (rel.isBlank() || rel.split('/').any { it == ".." || it.isEmpty() }) return null
        val app = store.context()
        val root = com.example.shiina.files.SandboxWorkspaceDirs.workspacesRoot(app).canonicalFile
        val candidate = File(root, rel).canonicalFile
        val rootPath = root.path + File.separator
        if (!candidate.path.startsWith(rootPath)) return null
        return candidate.takeIf { it.isFile }
    }

    // ------------------------------------------------------------------
    // History back / site mode / keep-open
    // ------------------------------------------------------------------

    override suspend fun historyBack(): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val canBack = onMain { wv.canGoBack() }
        if (!canBack) return ActionResult.Failed("no_history")
        onMain { wv.goBack() }
        awaitLoadFinished(tab, NAV_TIMEOUT_MS)
        return ActionResult.Ok(changed = true)
    }

    /** Loads persisted per-host modes (P134) once, lazily, off any stale memory. */
    private fun loadSiteModes() {
        if (siteModesLoaded) return
        siteModesLoaded = true
        val host = currentTabOrNull()?.let { UrlHost.of(it.url.value) } ?: return
        if (siteModeByHost.containsKey(host)) return
        val desktop = BrowserSitePrefs.isDesktop(store.context(), host)
        val explicit = BrowserSitePrefs.site(store.context(), host).desktopMode
        if (explicit != null) siteModeByHost[host] = !desktop
    }

    override suspend fun setSiteMode(mobile: Boolean): SiteModeResult? {
        val tab = currentTabOrNull() ?: return null
        checkCrashed(tab)
        val url = tab.url.value
        val host = UrlHost.of(url) ?: return null
        siteModeByHost[host] = mobile
        // Persisted per-host mode (P134): survives restarts and applies to
        // new tabs via WebViewFactory's initial UA.
        BrowserSitePrefs.setDesktopMode(store.context(), host, desktop = !mobile)
        val wv = onMain { currentWebView(tab) }
        onMain {
            val ua = wv.settings.userAgentString
            val next = if (mobile) MOBILE_UA else DESKTOP_UA
            if (ua != next) wv.settings.userAgentString = next
            wv.reload()
        }
        awaitLoadFinished(tab, NAV_TIMEOUT_MS)
        return SiteModeResult(host = host, mobile = mobile, reloaded = true)
    }

    override suspend fun siteMode(): String? {
        val tab = currentTabOrNull() ?: return null
        val host = UrlHost.of(tab.url.value) ?: return null
        loadSiteModes()
        return when (siteModeByHost[host]) {
            true -> "mobile"
            false -> "desktop"
            null -> if (BrowserSitePrefs.isDesktop(store.context(), host)) "desktop" else "mobile"
        }
    }

    override suspend fun keepOpen(keep: Boolean, reason: String): KeepOpenResult? {
        val tab = currentTabOrNull() ?: return null
        checkCrashed(tab)
        val hours = com.example.shiina.core.cap.web.KEEP_OPEN_HOURS
        if (!keep) {
            val had = store.keptPage.value
            store.setKeptPage(null)
            return KeepOpenResult(
                keep = false,
                tabId = had?.tabId?.takeIf { it == tab.id } ?: tab.id,
                url = tab.url.value, title = tab.title.value,
                host = UrlHost.of(tab.url.value), hours = hours,
            )
        }
        val host = UrlHost.of(tab.url.value) ?: return null
        val previous = store.expireKeptPage()
        val replacesHost = previous?.takeIf { it.tabId != tab.id }?.host
        val now = System.currentTimeMillis()
        store.setKeptPage(
            KeptPage(
                tabId = tab.id, url = tab.url.value, title = tab.title.value,
                host = host, reason = reason,
                keptAtMs = now, expiresAtMs = now + hours * 3600_000L,
            ),
        )
        return KeepOpenResult(
            keep = true, tabId = tab.id, url = tab.url.value,
            title = tab.title.value, host = host, hours = hours,
            replaces = replacesHost,
        )
    }

    // ------------------------------------------------------------------
    // DevTools-only interactions (P131): real CDP mouse input when a
    // session attaches; devtools_unavailable otherwise, never faked.
    // Coordinate spaces (core contracts): WebPoint.Xy and stored probe
    // centres are in VIEW pixels (converted at snapshot time), CDP Input wants CSS pixels —
    // CdpGeometry converts with the browser-reported viewport width
    // (Page.getLayoutMetrics), never page script values.
    // ------------------------------------------------------------------

    /**
     * View-pixel point for a [WebPoint.Ref] (probe centres are stored in view
     * px since the snapshot conversion); callers convert to CSS inside the
     * CDP input block. Null = ref expired.
     */
    private fun refView(tab: BrowserTab, ref: String, snapshotId: String): Pair<Double, Double>? {
        val el = resolveElement(tab, ref, snapshotId) ?: return null
        return el.centerX.toDouble() to el.centerY.toDouble()
    }

    private suspend fun attachForInput(tab: BrowserTab): CdpSession? = attachFor(tab)

    override suspend fun hover(at: WebPoint): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        markActionIfTracked(tab)
        val wv = onMain { currentWebView(tab) }
        val refPoint = if (at is WebPoint.Ref) {
            refView(tab, at.ref, at.snapshotId) ?: return ActionResult.Failed("ref_expired")
        } else null
        val xyPoint = if (at is WebPoint.Xy) rescaled(tab, wv, at.x, at.y) else null
        val session = attachForInput(tab)
            ?: return ActionResult.Failed(DEVTOOLS_UNAVAILABLE, "Hover needs the page's DevTools mouse input; no DevTools session could be attached to this tab.")
        val viewWidth = onMain { wv.width }
        return when (val o = session.input(INPUT_TIMEOUT_MS) {
            val scale = CdpGeometry.scale(viewWidth, viewportCssWidth())
            val (x, y) = refPoint?.let { CdpGeometry.toCss(it.first.toInt(), scale) to CdpGeometry.toCss(it.second.toInt(), scale) }
                ?: run {
                    val xy = xyPoint ?: (at as WebPoint.Xy).let { it.x to it.y }
                    CdpGeometry.toCss(xy.first, scale) to CdpGeometry.toCss(xy.second, scale)
                }
            mouseMove(x, y)
        }) {
            is InputOutcome.Done -> ActionResult.Ok(changed = false)
            is InputOutcome.NotSent -> ActionResult.Failed(DEVTOOLS_UNAVAILABLE, "DevTools mouse input could not be sent: ${o.error.message ?: o.error.javaClass.simpleName}")
            is InputOutcome.Uncertain -> ActionResult.Failed(INPUT_UNCERTAIN, "Mouse events may have reached the page before the failure; the hover was not retried.")
        }
    }

    override suspend fun drag(from: WebPoint, to: WebPoint, steps: Int): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        markActionIfTracked(tab)
        val wv = onMain { currentWebView(tab) }
        val fromView = if (from is WebPoint.Ref) {
            refView(tab, from.ref, from.snapshotId) ?: return ActionResult.Failed("ref_expired")
        } else null
        val toView = if (to is WebPoint.Ref) {
            refView(tab, to.ref, to.snapshotId) ?: return ActionResult.Failed("ref_expired")
        } else null
        val fromXY = if (from is WebPoint.Xy) rescaled(tab, wv, from.x, from.y) else null
        val toXY = if (to is WebPoint.Xy) rescaled(tab, wv, to.x, to.y) else null
        val session = attachForInput(tab)
            ?: return ActionResult.Failed(DEVTOOLS_UNAVAILABLE, "Drag needs the page's DevTools mouse input; no DevTools session could be attached to this tab.")
        val viewWidth = onMain { wv.width }
        return when (val o = session.input(INPUT_TIMEOUT_MS) {
            val scale = CdpGeometry.scale(viewWidth, viewportCssWidth())
            fun xy(view: Pair<Double, Double>?, point: Pair<Int, Int>?): Pair<Double, Double> =
                view?.let { CdpGeometry.toCss(it.first.toInt(), scale) to CdpGeometry.toCss(it.second.toInt(), scale) }
                    ?: point!!.let { CdpGeometry.toCss(it.first, scale) to CdpGeometry.toCss(it.second, scale) }
            val (fx, fy) = xy(fromView, fromXY)
            val (tx, ty) = xy(toView, toXY)
            mouseDrag(fx, fy, tx, ty, steps)
        }) {
            is InputOutcome.Done -> ActionResult.Ok(
                changed = true,
                hint = if (o.value) "Dropped with the page's own drag and drop." else null,
            )
            is InputOutcome.NotSent -> ActionResult.Failed(DEVTOOLS_UNAVAILABLE, "DevTools mouse input could not be sent: ${o.error.message ?: o.error.javaClass.simpleName}")
            is InputOutcome.Uncertain -> ActionResult.Failed(INPUT_UNCERTAIN, "Mouse events may have reached the page before the failure; the drag was not retried.")
        }
    }

    override suspend fun selectOption(ref: String, snapshotId: String, option: String): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val el = resolveElement(tab, ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        // Probe JS emits role "combobox" for <select> (see PROBE_JS roleOf);
        // accept both so a real select is never rejected as not_a_select.
        if (el.role != "select" && el.role != "combobox") return ActionResult.Failed("not_a_select")
        val wv = onMain { currentWebView(tab) }
        // IMP-119: quoted selector via the pure builder (the old unquoted
        // $PROBE_CANDIDATES interpolation was a JS SyntaxError).
        val js = WebPortJsSafety.selectOptionJs(el.probeIndex, option)
        val result = evalJsBlocking(wv, js, READ_SCRIPT_TIMEOUT_MS)?.trim('"')
        return when (result) {
            "applied" -> ActionResult.Ok(changed = true)
            "option_disabled" -> ActionResult.Failed("option_disabled")
            "no_such_option" -> ActionResult.Failed("no_such_option")
            else -> ActionResult.Failed("not_a_select")
        }
    }

    override suspend fun pressCombo(combo: KeyCombo): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val keyCode = combo.key.androidKeyCode
        val meta = combo.androidMeta
        var sent = false
        onMain {
            val down = KeyEvent(System.currentTimeMillis(), System.currentTimeMillis(),
                KeyEvent.ACTION_DOWN, keyCode, 0, meta)
            val up = KeyEvent(System.currentTimeMillis(), System.currentTimeMillis(),
                KeyEvent.ACTION_UP, keyCode, 0, meta)
            wv.dispatchKeyEvent(down)
            wv.dispatchKeyEvent(up)
            sent = true
        }
        return if (sent) ActionResult.Ok(changed = false)
        else ActionResult.Failed(KeyInjectDenied.REASON)
    }

    override suspend fun answerDialog(accept: Boolean, text: String?): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        val dialog = tab.pendingDialog ?: return ActionResult.Failed(NO_DIALOG)
        tab.pendingDialog = null
        onMain { dialog.callback(accept, text) }
        return ActionResult.Ok(changed = true)
    }

    override suspend fun captures(
        urlContains: String?, method: String?, sinceLastAction: Boolean,
    ): List<CapturedResponse> {
        val tab = currentTabOrNull() ?: throw DevtoolsUnavailable()
        checkCrashed(tab)
        return trackerFor(tab).list(urlContains, method, sinceLastAction)
    }

    override suspend fun capture(id: String): CapturedResponse? {
        val tab = currentTabOrNull() ?: throw DevtoolsUnavailable()
        checkCrashed(tab)
        return trackerFor(tab).get(id)
    }

    // ------------------------------------------------------------------
    // waitFor
    // ------------------------------------------------------------------

    override suspend fun waitFor(kind: WaitKind, value: String?, timeoutMs: Long): WaitOutcome {
        val tab = currentTabOrNull()
            ?: return WaitOutcome(met = false, waitedMs = 0, url = null)
        checkCrashed(tab)
        if (kind == WaitKind.NETWORK_IDLE) {
            // P131: real network-idle wait over the tab's NetworkLedger;
            // no DevTools session → DevtoolsUnavailable (core contract).
            val started = System.currentTimeMillis()
            val met = trackerFor(tab).awaitIdle(timeoutMs)
            return WaitOutcome(met, System.currentTimeMillis() - started, tab.url.value.takeIf { it.isNotBlank() })
        }
        val wv = onMain { currentWebView(tab) }
        val started = System.currentTimeMillis()
        val deadline = started + timeoutMs.coerceAtLeast(0)
        while (true) {
            currentCoroutineContext().ensureActive()
            // IMP-119: wv.url is main-thread-only state; read it on Main
            // (the tab's StateFlow is the off-main source of truth).
            val currentUrl = onMain { wv.url ?: tab.url.value }
            val met = when (kind) {
                WaitKind.TEXT_PRESENT -> {
                    val needle = value.orEmpty()
                    val found = evalJsBlocking(wv, hasTextJs(needle), 2000).toBooleanJson()
                    found
                }
                WaitKind.TEXT_ABSENT -> {
                    val needle = value.orEmpty()
                    !evalJsBlocking(wv, hasTextJs(needle), 2000).toBooleanJson()
                }
                WaitKind.URL_CONTAINS -> currentUrl.contains(value.orEmpty())
                WaitKind.NETWORK_IDLE -> throw com.example.shiina.core.cap.web.DevtoolsUnavailable()
            }
            if (met) {
                return WaitOutcome(true, System.currentTimeMillis() - started, currentUrl)
            }
            if (System.currentTimeMillis() >= deadline) {
                return WaitOutcome(false, System.currentTimeMillis() - started, currentUrl)
            }
            delay(250)
        }
    }

    private fun hasTextJs(needle: String): String = """
        (() => {
          const t = document.body ? (document.body.innerText || '') : '';
          return t.indexOf(${jsonString(needle)}) >= 0;
        })()
    """.trimIndent()

    private fun String?.toBooleanJson(): Boolean = this == "true"

    // ------------------------------------------------------------------
    // ScreenPort (snapshot / activate / type / scroll / swipe / …)
    // ------------------------------------------------------------------

    override suspend fun snapshot(): ScreenSnapshot {
        val tab = currentTabOrNull()
        if (tab == null) {
            return ScreenSnapshot(
                snapshotId = "w-none-0", packageName = null, elements = emptyList(),
                width = 0, height = 0, hasWindow = false,
            )
        }
        checkCrashed(tab)
        return buildSnapshot(tab, register = true)
    }

    override suspend fun peek(): ScreenSnapshot {
        val tab = currentTabOrNull()
        if (tab == null) {
            return ScreenSnapshot(
                snapshotId = "w-none-peek", packageName = null, elements = emptyList(),
                width = 0, height = 0, hasWindow = false,
            )
        }
        checkCrashed(tab)
        return buildSnapshot(tab, register = false)
    }

    private suspend fun buildSnapshot(tab: BrowserTab, register: Boolean): ScreenSnapshot {
        if (tab.loading.value) awaitLoadFinished(tab, READ_WAIT_MS)
        val wv = onMain { currentWebView(tab) }
        val raw = evalJsBlocking(wv, PROBE_JS, READ_SCRIPT_TIMEOUT_MS)
        val parsed = parseProbe(raw)
        // The probe reports CSS pixels (getBoundingClientRect); everything else
        // in this port (snapshot size, screenshots, dispatchTap) is in view
        // pixels. Convert once, here, with the live scale (view px per CSS px
        // from the page's own visual viewport) — mixing the two spaces was
        // landing taps at roughly 1/density of the intended point.
        val width = onMain { wv.width.takeIf { it > 0 } ?: wv.context.resources.displayMetrics.widthPixels }
        val height = onMain { wv.height.takeIf { it > 0 } ?: wv.context.resources.displayMetrics.heightPixels }
        val (scaleX, scaleY) = viewportScales(wv, width, height)
        val seq = seqForTab(tab)
        val id = if (register) "w${tabSeqSuffix(tab)}-$seq" else "w${tabSeqSuffix(tab)}-peek"
        val elements = parsed.mapIndexed { i, p ->
            val cx = (p.centerX * scaleX).roundToInt()
            val cy = (p.centerY * scaleY).roundToInt()
            val b = p.bounds
            p.copy(
                ref = "@e${i + 1}",
                centerX = cx,
                centerY = cy,
                bounds = listOf(
                    (b[0] * scaleX).roundToInt(), (b[1] * scaleY).roundToInt(),
                    (b[2] * scaleX).roundToInt(), (b[3] * scaleY).roundToInt(),
                ),
            )
        }
        if (register) {
            tab.snapshotId = id
            tab.elements = elements
            tab.snapshotViewWidth = width
            tab.snapshotViewHeight = height
        }
        val dialog = tab.pendingDialog?.let {
            com.example.shiina.core.screen.uistate.PageDialog(it.kind, it.message, it.defaultText)
        }
        return ScreenSnapshot(
            snapshotId = id,
            packageName = UrlHost.of(tab.url.value),
            elements = elements.map { it.toUiElement(width, height) },
            width = width,
            height = height,
            web = WebInfo(
                url = tab.url.value, title = tab.title.value, tabId = tab.id,
                httpStatus = tab.httpStatus, dialog = dialog,
            ),
        )
    }

    private fun tabSeqSuffix(tab: BrowserTab): String {
        // Stable per-tab short suffix: index in the tab list (falls back to a hash).
        val idx = store.tabs.value.indexOfFirst { it.id == tab.id }
        return if (idx >= 0) (idx + 1).toString() else (tab.id.hashCode() and 0xFF).toString()
    }

    private fun seqForTab(tab: BrowserTab): Int = synchronized(seqLock) {
        tab.snapshotSeq.also { tab.snapshotSeq = it + 1 }
    }

    override suspend fun screenshotPng(): ByteArray? {
        val tab = currentTabOrNull() ?: return null
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val bmp = onMain { drawToBitmap(wv) } ?: return null
        // PNG encoding a full-screen bitmap is the expensive part (hundreds of
        // ms on photo-like pages); keep it off the main thread so preview
        // captures and helper calls never block the UI.
        return withContext(Dispatchers.Default) {
            val out = ByteArrayOutputStream()
            val ok = bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            if (ok) out.toByteArray() else null
        }
    }

    override suspend fun readVisibleText(): List<com.example.shiina.core.screen.uistate.VisibleTextLine>? = null

    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val el = resolveElement(tab, ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        val wv = onMain { currentWebView(tab) }
        return clickElement(wv, tab, el)
    }

    override suspend fun tapXY(x: Int, y: Int): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val (lx, ly) = rescaled(tab, wv, x, y)
        onMain { dispatchTap(wv, lx.toFloat(), ly.toFloat()) }
        return ActionResult.Ok(changed = true)
    }

    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val el = resolveElement(tab, ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        val wv = onMain { currentWebView(tab) }
        val (cx, cy) = freshViewCentre(wv, el) ?: return ActionResult.Failed("ref_expired")
        onMain {
            dispatchTap(wv, cx.toFloat(), cy.toFloat())
            dispatchTap(wv, cx.toFloat(), cy.toFloat(),
                System.currentTimeMillis() + com.example.shiina.core.screen.uistate.DOUBLE_TAP_GAP_MS)
        }
        return ActionResult.Ok(changed = true)
    }

    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val (lx, ly) = rescaled(tab, wv, x, y)
        onMain {
            dispatchTap(wv, lx.toFloat(), ly.toFloat())
            dispatchTap(wv, lx.toFloat(), ly.toFloat(),
                System.currentTimeMillis() + com.example.shiina.core.screen.uistate.DOUBLE_TAP_GAP_MS)
        }
        return ActionResult.Ok(changed = true)
    }

    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val el = resolveElement(tab, ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        val wv = onMain { currentWebView(tab) }
        val (cx, cy) = freshViewCentre(wv, el) ?: return ActionResult.Failed("ref_expired")
        onMain { dispatchLongPress(wv, cx.toFloat(), cy.toFloat(), holdMs) }
        return ActionResult.Ok(changed = true)
    }

    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val (lx, ly) = rescaled(tab, wv, x, y)
        onMain { dispatchLongPress(wv, lx.toFloat(), ly.toFloat(), holdMs) }
        return ActionResult.Ok(changed = true)
    }

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val targetIndex: Int? = if (ref != null) {
            val el = resolveElement(tab, ref, snapshotId.orEmpty())
                ?: return ActionResult.Failed("ref_expired")
            if (!el.editable) return ActionResult.Failed("not_editable")
            el.probeIndex
        } else null
        val index = targetIndex ?: focusedEditableIndex(wv)
        val value: Boolean? = if (index == null || index < 0) null else setFieldValue(wv, index, text, append = true)
        return when (value) {
            true -> ActionResult.Ok(changed = true)
            false -> ActionResult.Failed("type_failed", "that field did not take the text")
            null -> ActionResult.Failed("no_focus")
        }
    }

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val targetIndex: Int? = if (ref != null) {
            val el = resolveElement(tab, ref, snapshotId.orEmpty())
                ?: return ActionResult.Failed("ref_expired")
            if (!el.editable) return ActionResult.Failed("not_editable")
            el.probeIndex
        } else null
        val index = targetIndex ?: focusedEditableIndex(wv)
        val value: Boolean? = if (index == null || index < 0) null else setFieldValue(wv, index, "", append = false)
        return when (value) {
            true -> ActionResult.Ok(changed = true)
            false -> ActionResult.Failed("type_failed", "that field did not clear")
            null -> ActionResult.Failed("no_focus")
        }
    }

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        onMain {
            val delta = if (down) SCROLL_STEP_PX else -SCROLL_STEP_PX
            // JS scroll is exact for page scroll; synthetic wheel events are
            // not delivered by dispatchTouchEvent on WebView reliably.
            wv.evaluateJavascript(
                "window.scrollBy(0, $delta)", null,
            )
        }
        delay(200)
        // Report change only when the page actually moved.
        val moved = evalJsBlocking(wv, "window.scrollY", 2000)
        return ActionResult.Ok(changed = moved != null)
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        val (lx1, ly1) = rescaled(tab, wv, x1, y1)
        val (lx2, ly2) = rescaled(tab, wv, x2, y2)
        onMain { dispatchSwipe(wv, lx1.toFloat(), ly1.toFloat(), lx2.toFloat(), ly2.toFloat(), durationMs) }
        return ActionResult.Ok(changed = true)
    }

    override suspend fun idleScroll(fraction: Double): Boolean {
        val tab = currentTabOrNull() ?: return false
        if (tab.pendingDialog != null) return false
        val wv = runCatching { onMain { currentWebView(tab) } }.getOrNull() ?: return false
        val delta = (fraction * SCROLL_STEP_PX).roundToInt()
        if (delta == 0) return false
        onMain { wv.evaluateJavascript("window.scrollBy(0, $delta)", null) }
        return true
    }

    override suspend fun back(): ActionResult = historyBack()

    override suspend fun pressKey(keyCode: Int): ActionResult {
        val tab = currentTabOrNull() ?: return ActionResult.Failed("no_tab_open")
        checkCrashed(tab)
        val wv = onMain { currentWebView(tab) }
        onMain {
            val now = System.currentTimeMillis()
            wv.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            wv.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        }
        return ActionResult.Ok(changed = keyCode == KeyEvent.KEYCODE_BACK)
    }

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult =
        ActionResult.Failed("unsupported", "the browser port does not open apps; use web_navigate for pages")

    override suspend fun waitStable(timeoutMs: Long): Boolean {
        val tab = currentTabOrNull() ?: return true
        return awaitLoadFinished(tab, timeoutMs.coerceAtLeast(0))
    }

    override suspend fun listApps(): List<Pair<String, String>> = emptyList()

    override suspend fun checkScreen(): ScreenCheck? {
        val tab = currentTabOrNull() ?: return null
        checkCrashed(tab)
        val snap = peek()
        val texts = snap.elements.map { it.name }.filter { it.isNotBlank() }
        val password = snap.elements.any { it.secret }
        val facts = com.example.shiina.core.screen.uistate.ScreenFacts(
            currentApp = UrlHost.of(tab.url.value),
            hasWindow = tab.url.value.isNotBlank(),
            readableElements = snap.elements.size,
            changing = tab.loading.value,
            blackFrames = emptyList(),
            texts = texts,
            passwordField = password,
        )
        return com.example.shiina.core.screen.uistate.ScreenDiagnosis.classify(facts)
    }

    // ------------------------------------------------------------------
    // Element resolution + JS helpers
    // ------------------------------------------------------------------

    /** JS resolution off the main thread is never called; see [resolveElement]. */
    private fun resolveElement(tab: BrowserTab, ref: String, snapshotId: String): BrowserElement? {
        if (snapshotId.isNotEmpty() && tab.snapshotId.isNotEmpty() && snapshotId != tab.snapshotId) {
            return null
        }
        return tab.elements.firstOrNull { it.ref == ref }
    }

    private suspend fun clickElement(wv: WebView, tab: BrowserTab, el: BrowserElement): ActionResult {
        val fresh = freshViewCentre(wv, el) ?: return ActionResult.Failed("ref_expired")
        onMain { dispatchTap(wv, fresh.first.toFloat(), fresh.second.toFloat()) }
        // Give the page a moment to react before reporting.
        delay(300)
        return ActionResult.Ok(changed = true)
    }

    /**
     * The element's current centre in VIEW pixels, re-resolved from the live
     * page (it may have scrolled or reflowed since the snapshot) and converted
     * from CSS space with the live scale. Null when the element is gone or its
     * centre is outside the current view — the caller reports ref_expired
     * instead of tapping a stale point and missing.
     */
    private suspend fun freshViewCentre(wv: WebView, el: BrowserElement): Pair<Int, Int>? {
        val css = resolveCentre(wv, el.probeIndex) ?: return null
        val viewW = onMain { wv.width.takeIf { it > 0 } ?: wv.context.resources.displayMetrics.widthPixels }
        val viewH = onMain { wv.height.takeIf { it > 0 } ?: wv.context.resources.displayMetrics.heightPixels }
        val (sx, sy) = viewportScales(wv, viewW, viewH)
        val x = (css.first * sx).roundToInt()
        val y = (css.second * sy).roundToInt()
        if (x < 0 || y < 0 || x >= viewW || y >= viewH) return null
        return x to y
    }

    /**
     * View-px-per-CSS-px scale from the page's visual viewport (the same space
     * getBoundingClientRect reports in). Falls back to display density when
     * the page cannot be asked.
     */
    private suspend fun viewportScales(wv: WebView, viewW: Int, viewH: Int): Pair<Double, Double> {
        val raw = evalJsBlocking(wv, VIEWPORT_CSS_JS, 2_000)
        val size = parseViewportCss(raw)
        if (size != null && size.first > 0 && size.second > 0 && viewW > 0 && viewH > 0) {
            return (viewW / size.first) to (viewH / size.second)
        }
        val density = wv.context.resources.displayMetrics.density.toDouble().takeIf { it > 0 } ?: 1.0
        return density to density
    }

    private fun parseViewportCss(raw: String?): Pair<Double, Double>? {
        if (raw == null || raw == "null") return null
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val w = (obj["w"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val h = (obj["h"] as? JsonPrimitive)?.doubleOrNull ?: return null
        return w to h
    }

    /**
     * Rescale a point given in snapshot view pixels into the WebView's live
     * view pixels and clamp it inside. A page parked at desktop size and then
     * opened in the browser UI (or the reverse) changes size between the
     * snapshot and the tap; without this the tap lands shifted.
     */
    private suspend fun rescaled(tab: BrowserTab, wv: WebView, x: Int, y: Int): Pair<Int, Int> {
        val liveW = onMain { wv.width.takeIf { it > 0 } ?: tab.snapshotViewWidth }
        val liveH = onMain { wv.height.takeIf { it > 0 } ?: tab.snapshotViewHeight }
        val snapW = tab.snapshotViewWidth
        val snapH = tab.snapshotViewHeight
        val lx = if (snapW > 0 && liveW > 0) (x.toLong() * liveW / snapW).toInt() else x
        val ly = if (snapH > 0 && liveH > 0) (y.toLong() * liveH / snapH).toInt() else y
        return lx.coerceIn(0, (liveW - 1).coerceAtLeast(0)) to ly.coerceIn(0, (liveH - 1).coerceAtLeast(0))
    }

    /** Re-resolves an element's current centre by probe index, in CSS pixels (may have scrolled).
     *  Main-thread only; the async callback must not block it (see [evalJsBlocking]). */
    private suspend fun resolveCentre(wv: WebView, probeIndex: Int): Pair<Int, Int>? {
        val raw = evalJsBlocking(wv, centreJs(probeIndex), 2000) ?: return null
        return parseCentre(raw)
    }

    private fun parseCentre(raw: String?): Pair<Int, Int>? {
        if (raw == null || raw == "null") return null
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val x = (obj["x"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (obj["y"] as? JsonPrimitive)?.doubleOrNull ?: return null
        return x.roundToInt() to y.roundToInt()
    }

    private suspend fun focusedEditableIndex(wv: WebView): Int? {
        val raw = evalJsBlocking(wv, FOCUSED_INDEX_JS, 2000) ?: return null
        return raw.trim().trim('"').toIntOrNull()?.takeIf { it >= 0 }
    }

    private suspend fun setFieldValue(wv: WebView, probeIndex: Int, text: String, append: Boolean): Boolean {
        val raw = evalJsBlocking(wv, setValueJs(probeIndex, text, append), 2000) ?: return false
        return raw.trim().trim('"') == "true"
    }

    /** Suspending evaluateJavascript on the main thread with a timeout.
     *  IMP-119: no CountDownLatch and no nested `withContext(Main)` inside
     *  the bridge — the old code held Main waiting for a callback that
     *  also needed Main (deadlock). Instead the evaluation is posted to
     *  Main via [mainHandler], the caller suspends in
     *  [suspendCancellableCoroutine], and the WebView callback resumes it
     *  (or drops the result if the timeout already cancelled it), so the
     *  caller never blocks a thread. evaluateJavascript has no cancel;
     *  a late script may still run page-side, but nothing reads it. */
    private suspend fun evalJsBlocking(wv: WebView, js: String, timeoutMs: Long): String? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                mainHandler.post {
                    wv.evaluateJavascript(js) { v ->
                        if (cont.isActive) cont.resume(v)
                    }
                }
            }
        }
    }

    private fun jsonString(s: String): String =
        JsonPrimitive(s).toString()

    // ------------------------------------------------------------------
    // Probe / digest parsing
    // ------------------------------------------------------------------

    private fun parseProbe(raw: String?): List<BrowserElement> {
        if (raw == null || raw == "null") return emptyList()
        val arr = runCatching {
            val top = json.parseToJsonElement(raw)
            val text = (top as? JsonPrimitive)?.content ?: raw
            json.parseToJsonElement(text) as? JsonArray
        }.getOrNull() ?: return emptyList()
        return arr.mapIndexedNotNull { i, el ->
            val o = el as? JsonObject ?: return@mapIndexedNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            fun b(k: String) = (o[k] as? JsonPrimitive)?.content?.toBoolean() ?: false
            fun n(k: String) = (o[k] as? JsonPrimitive)?.doubleOrNull?.roundToInt() ?: 0
            val bounds = listOf(n("x"), n("y"), n("x") + n("w"), n("y") + n("h"))
            BrowserElement(
                ref = s("ref").ifBlank { "@e${i + 1}" },
                role = s("role").ifBlank { "generic" },
                name = s("name"),
                centerX = n("cx"), centerY = n("cy"),
                bounds = bounds,
                resourceId = s("id").ifBlank { null },
                clickable = b("clickable"),
                editable = b("editable"),
                scrollable = b("scrollable"),
                secret = b("secret"),
                placeholder = s("placeholder").ifBlank { null },
                searchField = b("search"),
                href = s("href").ifBlank { null },
                focused = b("focused"),
                probeIndex = (o["i"] as? JsonPrimitive)?.intOrNull ?: i,
            )
        }
    }

    private fun BrowserElement.toUiElement(width: Int, height: Int): UiElement {
        fun norm(p: Int, size: Int): Int =
            if (size <= 1) 0 else (p * 999.0 / (size - 1)).roundToInt().coerceIn(0, 999)
        return UiElement(
            ref = ref,
            role = role,
            name = name,
            centerX = norm(centerX, width.coerceAtLeast(1)),
            centerY = norm(centerY, height.coerceAtLeast(1)),
            bounds = listOf(
                norm(bounds[0], width.coerceAtLeast(1)), norm(bounds[1], height.coerceAtLeast(1)),
                norm(bounds[2], width.coerceAtLeast(1)), norm(bounds[3], height.coerceAtLeast(1)),
            ),
            resourceId = resourceId,
            clickable = clickable,
            editable = editable,
            scrollable = scrollable,
            secret = secret,
            placeholder = placeholder,
            searchField = searchField,
            href = href,
            focused = focused,
        )
    }

    companion object {
        const val NAV_TIMEOUT_MS = 30_000L
        /** Cap for the post-load settle wait when a network tracker already runs (NavResult.settled). */
        const val NAV_SETTLE_MS = 3_000L
        const val READ_WAIT_MS = 10_000L
        const val READ_SCRIPT_TIMEOUT_MS = 10_000L
        /** Per-command cap for CDP mouse input (Shiina's INPUT_TIMEOUT_MS): a stuck page must not hang the action. */
        const val INPUT_TIMEOUT_MS = 3_000L
        /** DevTools input failed after events may already have reached the page; the action is not retried blindly. */
        const val INPUT_UNCERTAIN = "input_uncertain"
        const val SCROLL_STEP_PX = 600

        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

        /** Candidate selector shared by the probe, centre re-resolution and typing. */
        internal const val PROBE_CANDIDATES = WebPortJsSafety.PROBE_CANDIDATES

        internal val SENSITIVE_JS_TOKENS: List<String> = WebPortJsSafety.SENSITIVE_JS_TOKENS
    }
}

/**
 * IMP-119 pure JVM helpers for [WebPortImpl]'s JS safety scan and selector
 * quoting. Kept Android-free so the refusal logic (literal/comment-aware
 * token scan), the [selectOption] script builder and the probe-query
 * embedding are unit-testable without a WebView.
 */
internal object WebPortJsSafety {

    /** Candidate selector shared by the probe, centre re-resolution and typing. */
    const val PROBE_CANDIDATES =
        "a[href],button,input,select,textarea,[role=button],[role=link],[role=searchbox]," +
            "[role=textbox],[contenteditable=true],[tabindex]"

    val SENSITIVE_JS_TOKENS: List<String> = listOf(
        "fetch(", "xmlhttprequest", "websocket", "sendbeacon", "eventsource", "importscripts",
        ".click(", ".focus(", ".submit(", ".remove(", ".append", ".prepend", ".insertafter",
        ".insertbefore", ".replacechildren", ".setattribute", ".removeattribute",
        ".style.", "textcontent =", "innerhtml =", "innertext =", "outerhtml =",
        ".value =", "location.href =", "location.assign", "location.replace",
        "window.open", "history.pushstate", "history.replace", "document.cookie",
        "localstorage", "sessionstorage", "indexeddb", ".cookie", "eval(", "function(",
    )

    /** A JS single-quoted string literal for [PROBE_CANDIDATES] (backslash/quote/newline escaped). */
    fun quotedProbeCandidates(): String = "'" + escapeJsSingleQuoted(PROBE_CANDIDATES) + "'"

    fun escapeJsSingleQuoted(value: String): String = buildString(value.length) {
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '\'' -> append("\\'")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(c)
            }
        }
    }

    /** The [WebPortImpl.selectOption] script. IMP-119: the selector is a
     *  quoted JS string (the old unquoted `$PROBE_CANDIDATES` interpolated
     *  raw `a[href],...` as JS code — a SyntaxError on every select). */
    fun selectOptionJs(probeIndex: Int, option: String): String {
        val jsOption = JsonPrimitive(option).toString()
        return """
            (() => {
              const els = document.querySelectorAll(${quotedProbeCandidates()});
              const el = els[$probeIndex];
              if (!el || el.tagName !== 'SELECT') return 'not_a_select';
              for (const o of el.options) {
                if (o.text.trim() === $jsOption || o.value === $jsOption) {
                  if (o.disabled) return 'option_disabled';
                  el.value = o.value;
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                  return 'applied';
                }
              }
              return 'no_such_option';
            })()
        """.trimIndent()
    }

    /** Refuses model JS that would mutate / navigate / touch secrets / use the network. */
    fun evaluateRefusal(script: String): EvalJs.Failed? {
        val lower = stripJsLiteralsAndComments(script).lowercase()
        val hit = SENSITIVE_JS_TOKENS.firstOrNull { it in lower } ?: return null
        return when (hit) {
            "fetch(", "xmlhttprequest", "websocket", "sendbeacon", "eventsource",
            ".open(", "importscripts" ->
                EvalJs.Failed("blocked_network", com.example.shiina.core.cap.web.ReadScriptProtocol.NETWORK_MESSAGE)
            "location.href =", "location.assign", "location.replace", "window.open",
            "history.pushstate", "history.replace" ->
                EvalJs.Failed("blocked_navigation", "read scripts cannot navigate the page; use web_navigate")
            "document.cookie", "localstorage", "sessionstorage", "indexeddb", ".cookie" ->
                EvalJs.Failed("read_only", "read scripts cannot read cookies or web storage")
            else -> EvalJs.Failed("read_only", "read scripts are read-only: '$hit' would change the page")
        }
    }

    /**
     * IMP-119: blank out JS string/template literals and comments so the
     * token scan matches code, not text — `"fetch("` inside a string or a
     * comment mentioning `document.cookie` must not block a safe script,
     * and a token split across a literal boundary cannot smuggle past.
     * Regex literals are left as-is (rare in read scripts; a `/fetch(/`
     * regex would still trip the scan, which fails closed).
     */
    fun stripJsLiteralsAndComments(script: String): String {
        val out = StringBuilder(script.length)
        var i = 0
        while (i < script.length) {
            val c = script[i]
            when {
                c == '/' && i + 1 < script.length && script[i + 1] == '/' -> {
                    while (i < script.length && script[i] != '\n') { out.append(' '); i++ }
                }
                c == '/' && i + 1 < script.length && script[i + 1] == '*' -> {
                    out.append("  "); i += 2
                    while (i + 1 < script.length && !(script[i] == '*' && script[i + 1] == '/')) {
                        out.append(if (script[i] == '\n') '\n' else ' '); i++
                    }
                    if (i + 1 < script.length) { out.append("  "); i += 2 }
                }
                c == '\'' || c == '"' || c == '`' -> {
                    val quote = c
                    out.append(' '); i++
                    while (i < script.length && script[i] != quote) {
                        if (script[i] == '\\' && i + 1 < script.length) { out.append("  "); i += 2 }
                        else { out.append(if (script[i] == '\n') '\n' else ' '); i++ }
                    }
                    if (i < script.length) { out.append(' '); i++ }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }
}

// ----------------------------------------------------------------------
// Injected page scripts (this package's own minimal extractors).
//
// Core's page scripts (PageScriptProtocol / ReadScriptProtocol) assume a
// DevTools isolated world and cannot run under WebView's
// evaluateJavascript without giving model JS the page's own world, so
// these are deliberately separate, fixed, read-only extractors:
// PROBE_JS lists interactive elements with geometry; DIGEST_JS collects
// the structure PageDigest.parse expects. Neither takes model input:
// all parameters are baked-in constants except the fixed probe index
// used by centreJs/setValueJs, which the port controls.
// ----------------------------------------------------------------------

private const val PROBE_JS = """
(() => {
  const SEL = 'a[href],button,input,select,textarea,[role=button],[role=link],[role=searchbox],[role=textbox],[contenteditable=true],[tabindex]';
  const SECRET_AC = new Set(['current-password','new-password','cc-number','cc-csc','cc-exp','cc-exp-month','cc-exp-year']);
  const isSecret = (el) => {
    if (!(el instanceof HTMLInputElement) && !(el instanceof HTMLTextAreaElement)) return false;
    if (el instanceof HTMLInputElement && (el.type === 'password' || el.type === 'hidden')) return true;
    const ac = el.getAttribute('autocomplete');
    return !!ac && ac.toLowerCase().split(/\s+/).some((t) => SECRET_AC.has(t));
  };
  const visible = (el) => {
    const r = el.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return null;
    const st = getComputedStyle(el);
    if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) === 0) return null;
    return r;
  };
  const labelFor = (el) => {
    const a = el.getAttribute('aria-label');
    if (a) return a.trim();
    const lb = el.getAttribute('aria-labelledby');
    if (lb) {
      const t = lb.split(/\s+/).map((id) => { const n = document.getElementById(id); return n ? n.innerText : ''; }).join(' ').trim();
      if (t) return t;
    }
    if (el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement) {
      if (el.id) { const l = document.querySelector('label[for="' + CSS.escape(el.id) + '"]'); if (l) return l.innerText.trim(); }
      const l2 = el.closest('label');
      if (l2) return (l2.innerText || '').trim();
      return (el.placeholder || el.value || '').trim();
    }
    return (el.innerText || el.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 120);
  };
  const roleOf = (el) => {
    const r = el.getAttribute('role');
    if (r) return r;
    const tag = el.tagName.toLowerCase();
    if (tag === 'a') return 'link';
    if (tag === 'button') return 'button';
    if (tag === 'input') {
      if (el.type === 'file') return 'file';
      if (el.type === 'checkbox') return 'checkbox';
      if (el.type === 'radio') return 'radio';
      if (el.type === 'search') return 'search';
      return 'textbox';
    }
    if (tag === 'select') return 'combobox';
    if (tag === 'textarea') return 'textbox';
    return 'generic';
  };
  const editableOf = (el) => el instanceof HTMLTextAreaElement ||
    (el instanceof HTMLInputElement && !['button','submit','checkbox','radio','file','hidden'].includes(el.type)) ||
    el.isContentEditable;
  const out = [];
  const all = document.querySelectorAll(SEL);
  let idx = 0;
  for (const el of all) {
    const i = idx++;
    const r = visible(el);
    if (!r) continue;
    const tag = el.tagName.toLowerCase();
    const role = roleOf(el);
    const editable = editableOf(el);
    const name = isSecret(el) ? '' : labelFor(el);
    const href = el instanceof HTMLAnchorElement ? (el.getAttribute('href') || '') : '';
    const sameOriginHref = href && el.href ? (() => { try { const u = new URL(el.href); return u.origin === location.origin ? (u.pathname + u.search) : u.href; } catch(e) { return href; } })() : '';
    out.push({
      i: i, role: role, name: name || (role === 'file' ? 'Choose file' : ''),
      x: Math.round(r.x), y: Math.round(r.y), w: Math.max(1, Math.round(r.width)), h: Math.max(1, Math.round(r.height)),
      cx: Math.round(r.x + r.width / 2), cy: Math.round(r.y + r.height / 2),
      id: el.id || '', clickable: role !== 'textbox' || el instanceof HTMLButtonElement,
      editable: editable, scrollable: !!el.scrollHeight && el.scrollHeight > el.clientHeight,
      secret: isSecret(el),
      placeholder: (el.placeholder || ''),
      search: el.type === 'search' || role === 'searchbox' || (el.getAttribute('enterkeyhint') || '') === 'search',
      href: sameOriginHref,
      focused: document.activeElement === el
    });
    if (out.length >= 200) break;
  }
  return JSON.stringify(out);
})()
"""

private const val DIGEST_JS = """
(() => {
  const SECRET_AC = new Set(['current-password','new-password','cc-number','cc-csc','cc-exp','cc-exp-month','cc-exp-year']);
  const isSecretInput = (el) => {
    if (!(el instanceof HTMLInputElement) && !(el instanceof HTMLTextAreaElement)) return false;
    if (el instanceof HTMLInputElement && (el.type === 'password' || el.type === 'hidden')) return true;
    const ac = el.getAttribute('autocomplete');
    return !!ac && ac.toLowerCase().split(/\s+/).some((t) => SECRET_AC.has(t));
  };
  const SKIP = new Set(['script','style','noscript','template','svg','canvas','iframe']);
  const LANDMARK = (el) => {
    const role = (el.getAttribute('role') || '').toLowerCase();
    if (role) return role;
    const tag = el.tagName.toLowerCase();
    if (tag === 'nav') return 'navigation';
    if (tag === 'footer') return 'footer';
    if (tag === 'aside') return 'complementary';
    return '';
  };
  const visibleText = (el) => {
    let t = '';
    const walk = (n) => {
      if (n.nodeType === 3) { t += n.textContent; return; }
      if (n.nodeType !== 1) return;
      if (SKIP.has(n.tagName.toLowerCase())) return;
      const st = getComputedStyle(n);
      if (st.display === 'none' || st.visibility === 'hidden') return;
      if (isSecretInput(n)) return;
      if (n.tagName === 'BR') { t += '\n'; return; }
      for (const c of n.childNodes) walk(c);
      const d = st.display;
      if (d === 'block' || d === 'list-item') t += '\n';
    };
    for (const c of el.childNodes) walk(c);
    return t.replace(/[ \t]+/g, ' ').replace(/\n{2,}/g, '\n').trim();
  };
  const linkText = (el) => {
    let t = '';
    for (const a of el.querySelectorAll('a[href]')) {
      const s = (a.innerText || a.textContent || '').trim();
      if (s) t += s;
    }
    return t;
  };
  const linksOf = (el) => {
    const out = [];
    for (const a of el.querySelectorAll('a[href]')) {
      const href = a.href || '';
      if (!href) continue;
      out.push({ text: (a.innerText || a.textContent || '').trim().replace(/\s+/g,' ').slice(0,120), url: href });
    }
    return out;
  };
  const imagesOf = (el) => {
    const out = [];
    for (const im of el.querySelectorAll('img')) {
      const src = im.currentSrc || im.src || '';
      if (!src) continue;
      out.push({ alt: (im.getAttribute('alt') || '').trim(), url: src });
    }
    return out;
  };
  const datesOf = () => {
    const out = [];
    const push = (k, v) => { if (v) out.push({ k: k, v: String(v) }); };
    for (const s of document.querySelectorAll('script[type="application/ld+json"]')) {
      try {
        const j = JSON.parse(s.textContent || '{}');
        const objs = Array.isArray(j) ? j : [j];
        for (const o of objs) {
          if (o && typeof o === 'object') {
            push('ld:datePublished', o.datePublished); push('ld:dateModified', o.dateModified);
          }
        }
      } catch (e) {}
    }
    for (const m of document.querySelectorAll('meta')) {
      const prop = (m.getAttribute('property') || m.getAttribute('name') || '').toLowerCase();
      if (prop.includes('article:published') || prop.includes('publish')) push('meta:article:published_time', m.getAttribute('content'));
      if (prop.includes('article:modified') || prop.includes('modified')) push('meta:article:modified_time', m.getAttribute('content'));
    }
    for (const t of document.querySelectorAll('time')) push('time', t.getAttribute('datetime') || t.innerText);
    return out;
  };
  const body = document.body;
  if (!body) return JSON.stringify({ url: location.href, title: document.title || '', parts: [], links: [], images: [], signals: {} });
  const parts = [];
  const groups = new Map();
  let groupSeq = 0;
  const currentGroup = (kind, label) => {
    const key = kind + '|' + (label || '');
    let g = groups.get(key);
    if (!g) {
      g = { g: kind, label: label || '', lines: [], chars: 0, linkChars: 0, repeat: 0, links: 0, __key: key };
      groups.set(key, g);
      parts.push(g);
    }
    return g;
  };
  const addLine = (text, linksHere) => {
    const t = text.trim();
    if (!t) return;
    parts.push(t);
    if (linksHere) {
      const g = { g: 'links', label: '', lines: [t], chars: t.length, linkChars: 0, repeat: 0, links: linksHere.length, __key: 'links' + (groupSeq++) };
      groups.set(g.__key, g);
      // Replace the just-pushed line with the group so folding can collapse it.
      parts[parts.length - 1] = g;
    }
  };
  // Walk top-level blocks; landmarks become groups, other blocks become lines/groups by link share.
  const blocks = [];
  const collect = (el, depth) => {
    for (const child of el.children) {
      const tag = child.tagName.toLowerCase();
      if (SKIP.has(tag)) continue;
      const lm = LANDMARK(child);
      if (lm === 'navigation' || lm === 'footer' || lm === 'complementary') {
        blocks.push({ el: child, kind: lm });
      } else if (depth === 0 && (tag === 'main' || tag === 'article' || tag === 'section' || tag === 'div')) {
        blocks.push({ el: child, kind: '' });
      } else {
        collect(child, depth + 1);
      }
    }
  };
  collect(body, 0);
  if (blocks.length === 0) blocks.push({ el: body, kind: '' });
  const allLinks = [];
  for (const b of blocks) {
    const txt = visibleText(b.el);
    if (!txt) continue;
    const ls = linksOf(b.el);
    const linkChars = ls.reduce((n, l) => n + l.text.length, 0);
    const lsClean = ls.filter((l) => l.text);
    if (lsClean.length) allLinks.push(...lsClean.map((l) => ({ text: l.text, url: l.url, p: -1 })));
    if (b.kind === 'navigation' || b.kind === 'footer' || b.kind === 'complementary') {
      const g = currentGroup(b.kind, '');
      for (const line of txt.split('\n')) {
        const t = line.trim();
        if (!t) continue;
        g.lines.push(t); g.chars += t.length + 1; g.linkChars += linkChars ? t.length : 0;
      }
      g.links += ls.length;
    } else {
      const total = txt.length;
      const share = total > 0 ? (linkChars / total) : 0;
      const lines = txt.split('\n').map((s) => s.trim()).filter(Boolean);
      if (share >= 0.5 && ls.length >= 5) {
        const g = { g: 'links', label: '', lines: lines, chars: total, linkChars: linkChars, repeat: 0, links: ls.length, __key: 'links' + (groupSeq++) };
        parts.push(g);
      } else {
        for (const line of lines) parts.push(line);
      }
    }
  }
  // Strip helper keys and wire link group indexes: links in a folded group carry its index.
  const cleanParts = parts.map((p) => {
    if (typeof p === 'string') return p;
    const { __key, ...rest } = p;
    rest.repeat = Math.max(0, rest.repeat || 0);
    return rest;
  });
  for (const l of allLinks) {
    let idx = cleanParts.findIndex((p) => typeof p === 'object' && p && (p.lines || []).some((t) => t.includes(l.text)));
    l.p = idx >= 0 ? cleanParts.filter((x) => typeof x === 'object').indexOf(cleanParts[idx]) : -1;
  }
  const passwordInputs = Array.from(document.querySelectorAll('input[type="password"]')).length;
  const secretInputs = Array.from(document.querySelectorAll('input,textarea')).filter(isSecretInput).length;
  const titleText = (document.title || '').toLowerCase();
  const signInWords = ['sign in','log in','signin','login','logon','account','password'];
  const signInText = [];
  if (signInWords.some((w) => titleText.includes(w))) signInText.push(document.title || '');
  const h = document.querySelector('h1,h2,h3');
  if (h) signInText.push((h.innerText || '').slice(0, 120));
  const dialogTitles = Array.from(document.querySelectorAll('dialog[open], [role="dialog"]'))
    .map((d) => (d.getAttribute('aria-label') || '').trim()).filter(Boolean).slice(0, 5);
  const prominent = [document.title || '', h ? (h.innerText || '').trim() : ''].filter(Boolean).slice(0, 2)
    .concat(dialogTitles);
  const pictures = [];
  for (const im of document.querySelectorAll('img')) {
    const r = im.getBoundingClientRect();
    if (r.width >= 48 && r.height >= 48) pictures.push([Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)]);
  }
  const frames = [];
  for (const f of document.querySelectorAll('iframe')) {
    try { if (f.src) frames.push(new URL(f.src, location.href).href); } catch (e) {}
  }
  const result = {
    url: location.href,
    title: document.title || '',
    dialogs: [],
    parts: cleanParts,
    links: allLinks.slice(0, 200),
    images: imagesOf(body).slice(0, 60),
    signals: {
      password: Math.max(passwordInputs, secretInputs),
      signInShare: passwordInputs > 0 ? 1 : 0,
      signInText: signInText,
      prominent: prominent,
      region: [Math.round(innerWidth || 0), Math.round(innerHeight || 0)],
      pictures: pictures.slice(0, 40),
      frames: frames.slice(0, 10),
      textChars: (body.innerText || '').length,
      linkChars: linkText(body).length,
      dates: datesOf()
    }
  };
  return JSON.stringify(result);
})()
"""

private const val VIEWPORT_CSS_JS = """
    (() => {
      const v = window.visualViewport;
      return JSON.stringify({
        w: v ? v.width : window.innerWidth,
        h: v ? v.height : window.innerHeight,
      });
    })()
"""

private fun centreJs(probeIndex: Int): String = """
    (() => {
      const els = document.querySelectorAll(${WebPortJsSafety.quotedProbeCandidates()});
      const el = els[$probeIndex];
      if (!el) return 'null';
      const r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) return 'null';
      return JSON.stringify({ x: Math.round(r.x + r.width / 2), y: Math.round(r.y + r.height / 2) });
    })()
""".trimIndent()

private const val FOCUSED_INDEX_JS = """
    (() => {
      const els = document.querySelectorAll('a[href],button,input,select,textarea,[role=button],[role=link],[role=searchbox],[role=textbox],[contenteditable=true],[tabindex]');
      const ae = document.activeElement;
      for (let i = 0; i < els.length; i++) if (els[i] === ae) return String(i);
      return '-1';
    })()
"""

private fun setValueJs(probeIndex: Int, text: String, append: Boolean): String {
    val jsText = JsonPrimitive(text).toString()
    val mode = if (append) {
        "el.focus(); if ('value' in el) { const setter = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value')?.set; const next = String(el.value || '') + $jsText; if (setter) setter.call(el, next); else el.value = next; } else if (el.isContentEditable) { el.focus(); document.execCommand('insertText', false, $jsText); }"
    } else {
        "el.focus(); if ('value' in el) { const setter = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value')?.set; if (setter) setter.call(el, ''); else el.value = ''; } else if (el.isContentEditable) { el.focus(); document.execCommand('selectAll', false, null); document.execCommand('delete'); }"
    }
    return """
        (() => {
          const els = document.querySelectorAll(${WebPortJsSafety.quotedProbeCandidates()});
          const el = els[$probeIndex];
          if (!el) return 'false';
          try { $mode } catch (e) { return 'false'; }
          el.dispatchEvent(new Event('input', {bubbles:true}));
          el.dispatchEvent(new Event('change', {bubbles:true}));
          return 'true';
        })()
    """.trimIndent()
}
