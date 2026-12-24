package com.example.shiina.browser

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** BrowserState (flow) for ask-about-this-page (P133). */
data class AskPageState(
    val open: Boolean = false,
    val panelOpen: Boolean = false,
    val paused: Boolean = false,
    val draft: String = "",
)

/** One browser tab. [webView] is owned by the store; the UI host attaches it. */
class BrowserTab(
    val id: String = UUID.randomUUID().toString(),
    initialUrl: String = "",
    initialTitle: String = "",
) {
    @Volatile var webView: WebView? = null

    private val _url = MutableStateFlow(initialUrl)
    val url: StateFlow<String> = _url.asStateFlow()

    private val _title = MutableStateFlow(initialTitle)
    val title: StateFlow<String> = _title.asStateFlow()

    private val _progress = MutableStateFlow(0)
    val progress: StateFlow<Int> = _progress.asStateFlow()

    private val _favicon = MutableStateFlow<Bitmap?>(null)
    val favicon: StateFlow<Bitmap?> = _favicon.asStateFlow()

    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    private val _canGoForward = MutableStateFlow(false)
    val canGoForward: StateFlow<Boolean> = _canGoForward.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    @Volatile var httpStatus: Int? = null
    @Volatile var lastNetError: String? = null

    /** Observable JS-dialog state: the browser UI renders an answer dialog
     *  from this flow (IMP-114) instead of freezing the page. */
    private val _pendingDialog = MutableStateFlow<PendingPageDialog?>(null)
    val pendingDialogFlow: StateFlow<PendingPageDialog?> = _pendingDialog.asStateFlow()
    @Volatile var pendingDialog: PendingPageDialog? = null
        set(value) {
            field = value
            _pendingDialog.value = value
        }

    /** Snapshot elements keyed "w<tabSeq>-<n>"; ref -> index into [elements]. */
    @Volatile var snapshotId: String = ""
    @Volatile var elements: List<BrowserElement> = emptyList()
    @Volatile var snapshotSeq: Int = 0

    /**
     * View-pixel size of the WebView when the current snapshot was taken.
     * Coordinate taps arrive in that size's pixels; if the WebView has since
     * been resized (parked desktop size <-> browser UI size), a tap is
     * rescaled by fraction into the live size instead of landing shifted.
     */
    @Volatile var snapshotViewWidth: Int = 0
    @Volatile var snapshotViewHeight: Int = 0

    fun setUrl(u: String) { _url.value = u }
    fun setTitle(t: String) { _title.value = t }
    fun setProgress(p: Int) { _progress.value = p.coerceIn(0, 100) }
    fun setFavicon(b: Bitmap?) { _favicon.value = b }
    fun setNav(canBack: Boolean, canForward: Boolean) {
        _canGoBack.value = canBack; _canGoForward.value = canForward
    }
    fun setLoading(v: Boolean) { _loading.value = v }

    fun toTabInfo(current: Boolean) =
        com.example.shiina.core.cap.web.TabInfo(id, url.value, title.value, current)
}

/** A page element from the injected extractor JS (viewport CSS geometry). */
data class BrowserElement(
    val ref: String,
    val role: String,
    val name: String,
    val centerX: Int,
    val centerY: Int,
    val bounds: List<Int>,
    val resourceId: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val secret: Boolean = false,
    val placeholder: String? = null,
    val searchField: Boolean = false,
    val href: String? = null,
    val focused: Boolean = false,
    /** Index into the page's candidate-element list (same query as the probe JS). */
    val probeIndex: Int = 0,
)

/** A page JS alert/confirm/prompt currently waiting for an answer (see WebPort.answerDialog). */
data class PendingPageDialog(
    val kind: String,
    val message: String,
    val defaultText: String? = null,
    val callback: (Boolean, String?) -> Unit,
)

/** Page permission request (geolocation / media) awaiting the user. */
data class PendingPermission(
    val tabId: String,
    val host: String,
    val resources: List<String>,
    val grant: (Boolean) -> Unit,
)

/** Non-http(s) link the page tried to open; user decides before any Intent fires. */
data class PendingExternalLink(
    val tabId: String,
    val url: String,
)

data class HistoryEntry(
    val url: String,
    val title: String,
    val visitedAt: Long,
    val visits: Int = 1,
)

data class Bookmark(
    val id: String = UUID.randomUUID().toString(),
    var title: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis(),
)

data class DownloadRecord(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val fileName: String,
    val mime: String?,
    val path: String,
    @Volatile var bytes: Long = 0L,
    /** IMP-171: expected total from Content-Length/Content-Range, 0 = unknown. */
    @Volatile var totalBytes: Long = 0L,
    @Volatile var status: String = "running", // running | done | failed | cancelled
    @Volatile var error: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
) {
    /** IMP-171: 0..1 progress fraction, null when the total is unknown. */
    fun progressFraction(): Float? =
        if (totalBytes > 0L) (bytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null

    fun toDownloadInfo() = com.example.shiina.core.cap.web.DownloadInfo(
        file = path, bytes = bytes, mime = mime, status = status, error = error,
    )
}

/** A page kept open past the end of a task (WebPort.keepOpen). */
data class KeptPage(
    val tabId: String,
    val url: String,
    val title: String,
    val host: String,
    val reason: String,
    val keptAtMs: Long,
    val expiresAtMs: Long,
)

/** Search engines offered on the start page (P129). The choice is persisted. */
data class SearchEngine(val id: String, val label: String, val queryTemplate: String)

val SEARCH_ENGINES: List<SearchEngine> = listOf(
    SearchEngine("google", "Google", "https://www.google.com/search?q=%s"),
    SearchEngine("bing", "Bing", "https://www.bing.com/search?q=%s"),
    SearchEngine("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=%s"),
    SearchEngine("brave", "Brave", "https://search.brave.com/search?q=%s"),
)

/**
 * All browser state (P128–P131): live tabs (one WebView each), history,
 * bookmarks, downloads, kept page, and the search-engine preference.
 * Persisted pieces are history/bookmarks/downloads/engine in the
 * `shiina_browser_prefs` SharedPreferences document; tabs are in-memory
 * (WebViews cannot be serialized). One instance per process via [of].
 *
 * The host mounts [BrowserRoot] and, for the agent port, hands
 * [webPort] to `toolDispatcher(web = …)` (see WebPortImpl).
 */
class BrowserStore private constructor(context: Context) {
    private val app = context.applicationContext

    /** The application context (for WebView creation off the UI surface). */
    fun context(): Context = app

    private val prefs: SharedPreferences =
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Cap on live tabs; opening one more evicts the oldest non-current tab. */
    val maxTabs: Int = MAX_TABS

    private val _tabs = MutableStateFlow<List<BrowserTab>>(emptyList())
    val tabs: StateFlow<List<BrowserTab>> = _tabs.asStateFlow()

    private val _currentTabId = MutableStateFlow<String?>(null)
    val currentTabId: StateFlow<String?> = _currentTabId.asStateFlow()

    val currentTab: BrowserTab? get() = _tabs.value.firstOrNull { it.id == _currentTabId.value }

    private val _history = MutableStateFlow<List<HistoryEntry>>(loadHistory())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(loadBookmarks())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _downloads = MutableStateFlow<List<DownloadRecord>>(loadDownloads())
    val downloads: StateFlow<List<DownloadRecord>> = _downloads.asStateFlow()

    /** IMP-171: subresources the host blocker refused this session (honest count for Site Settings). */
    private val _blockedCount = MutableStateFlow(0)
    val blockedCount: StateFlow<Int> = _blockedCount.asStateFlow()

    fun noteBlockedRequest() { _blockedCount.value += 1 }

    private val _keptPage = MutableStateFlow<KeptPage?>(null)
    val keptPage: StateFlow<KeptPage?> = _keptPage.asStateFlow()

    private val _pendingPermission = MutableStateFlow<PendingPermission?>(null)
    val pendingPermission: StateFlow<PendingPermission?> = _pendingPermission.asStateFlow()

    private val _pendingExternalLink = MutableStateFlow<PendingExternalLink?>(null)
    val pendingExternalLink: StateFlow<PendingExternalLink?> = _pendingExternalLink.asStateFlow()

    private val _searchEngineId = MutableStateFlow(
        prefs.getString(KEY_ENGINE, DEFAULT_ENGINE_ID) ?: DEFAULT_ENGINE_ID,
    )
    val searchEngineId: StateFlow<String> = _searchEngineId.asStateFlow()

    val searchEngine: SearchEngine
        get() = SEARCH_ENGINES.firstOrNull { it.id == _searchEngineId.value } ?: SEARCH_ENGINES.first()

    // ---- ask-about-this-page (P133) ---------------------------------------

    private val _askPage = MutableStateFlow(AskPageState())
    val askPage: StateFlow<AskPageState> = _askPage.asStateFlow()

    fun setAskOpen(open: Boolean) { _askPage.update { it.copy(open = open, panelOpen = if (open) it.panelOpen else false) } }
    fun setAskPanelOpen(open: Boolean) { _askPage.update { it.copy(panelOpen = open) } }
    fun setAskPaused(paused: Boolean) { _askPage.update { it.copy(paused = paused) } }
    fun setAskDraft(draft: String) { _askPage.update { it.copy(draft = draft) } }

    /** Resets the ask draft after the question was handed to chat. */
    fun clearAskDraft() { _askPage.update { it.copy(draft = "") } }

    // ---- persistent session (P132) ----------------------------------------

    /** Whether logins persist across restarts (cookies/dom-storage). */
    fun persistentSession(): Boolean = BrowserSitePrefs.getPersistentSession(app)

    fun setPersistentSession(value: Boolean) {
        BrowserSitePrefs.setPersistentSession(app, value)
        if (!value) clearBrowsingData()
    }

    /** Cookie header snapshot for [url] (downloads re-use the shared session). */
    fun cookieHeaderFor(url: String): String? = cookieHeader(url)

    /** The port impl against this store; create once, hand to toolDispatcher(web = …). */
    val webPort: WebPortImpl by lazy { WebPortImpl(this) }

    init {
        newTab(initial = true)
    }

    // ---- tabs ---------------------------------------------------------------

    @Synchronized
    fun newTab(url: String = "", initial: Boolean = false): BrowserTab {
        if (!initial && _tabs.value.size >= maxTabs) {
            val victim = _tabs.value.firstOrNull {
                it.id != _currentTabId.value && it.id != _keptPage.value?.tabId
            } ?: _tabs.value.firstOrNull { it.id != _currentTabId.value }
            if (victim != null) closeTab(victim.id)
        }
        val tab = BrowserTab(initialUrl = url)
        _tabs.value = _tabs.value + tab
        _currentTabId.value = tab.id
        return tab
    }

    /**
     * A tab that does not become current (background read). At cap this
     * throws [UnsupportedOperationException] so background reads report
     * unavailable instead of evicting a tab the user is looking at.
     */
    @Synchronized
    fun newBackgroundTab(url: String = ""): BrowserTab {
        if (_tabs.value.size >= maxTabs) {
            throw UnsupportedOperationException("background reads are not available: tab cap reached")
        }
        val tab = BrowserTab(initialUrl = url)
        _tabs.value = _tabs.value + tab
        return tab
    }

    @Synchronized
    fun switchTab(tabId: String): Boolean {
        if (_tabs.value.none { it.id == tabId }) return false
        _currentTabId.value = tabId
        return true
    }

    /** Makes the kept page's tab current (chat kept-page row tap); false when none is kept/left. */
    @Synchronized
    fun switchToKeptTab(): Boolean {
        expireKeptPage()
        val kept = _keptPage.value ?: return false
        if (_tabs.value.none { it.id == kept.tabId }) return false
        _currentTabId.value = kept.tabId
        return true
    }

    /** Closes a tab and destroys its WebView. Keeps at least one tab alive. */
    @Synchronized
    fun closeTab(tabId: String): Boolean {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return false
        val wasCurrent = _currentTabId.value == tabId
        _tabs.value = _tabs.value.filter { it.id != tabId }
        if (_keptPage.value?.tabId == tabId) _keptPage.value = null
        runCatching {
            tab.webView?.apply {
                WebViewParking.forget(this)
                stopLoading()
                loadUrl("about:blank")
                clearHistory()
                removeAllViews()
                destroy()
                liveWebViews.remove(this)
            }
        }
        tab.webView = null
        webPort.forgetTab(tab.id)
        WebDevtoolsHost.detach(tab.id)
        if (_tabs.value.isEmpty()) {
            val t = BrowserTab()
            _tabs.value = listOf(t)
            _currentTabId.value = t.id
        } else if (wasCurrent) {
            _currentTabId.value = _tabs.value.last().id
        }
        return true
    }

    @Synchronized
    fun closeAllTabs() {
        val keep = BrowserTab()
        _tabs.value.forEach { t ->
            runCatching {
                t.webView?.apply {
                    WebViewParking.forget(this)
                    stopLoading(); loadUrl("about:blank"); clearHistory(); removeAllViews(); destroy()
                    liveWebViews.remove(this)
                }
            }
            t.webView = null
        }
        _tabs.value = listOf(keep)
        _currentTabId.value = keep.id
        _keptPage.value = null
        webPort.forgetAllTabs()
        WebDevtoolsHost.detachAll()
    }

    /**
     * Memory-pressure eviction: destroys every background tab's WebView (parked
     * pages hold native/GL memory) while keeping tab metadata, so reopening a
     * tab reloads its retained URL. The current tab and the kept page behind
     * the PiP preview are never destroyed.
     */
    @Synchronized
    fun destroyBackgroundWebViews() {
        val current = _currentTabId.value
        val keptTab = _keptPage.value?.tabId
        _tabs.value.forEach { t ->
            if (t.id == current || t.id == keptTab) return@forEach
            runCatching {
                t.webView?.apply {
                    WebViewParking.forget(this)
                    stopLoading(); loadUrl("about:blank"); clearHistory(); removeAllViews(); destroy()
                    liveWebViews.remove(this)
                }
            }
            t.webView = null
            webPort.forgetTab(t.id)
            WebDevtoolsHost.detach(t.id)
        }
    }

    fun tabInfos(): List<com.example.shiina.core.cap.web.TabInfo> =
        _tabs.value.map { it.toTabInfo(it.id == _currentTabId.value) }

    // ---- history ------------------------------------------------------------

    /** Records a finished main-frame navigation (http/https only). */
    fun recordVisit(url: String, title: String, atMs: Long = System.currentTimeMillis()) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        _history.update { cur ->
            val idx = cur.indexOfFirst { it.url == url }
            val next = if (idx >= 0) {
                val e = cur[idx]
                cur.toMutableList().apply {
                    this[idx] = e.copy(title = title.ifBlank { e.title }, visitedAt = atMs, visits = e.visits + 1)
                }
            } else {
                listOf(HistoryEntry(url, title, atMs)) + cur
            }
            next.sortedByDescending { it.visitedAt }.take(MAX_HISTORY)
        }
        saveHistory()
    }

    fun frequentSites(limit: Int = 8): List<HistoryEntry> =
        _history.value.sortedByDescending { it.visits }.take(limit)

    fun recentHistory(limit: Int = 30): List<HistoryEntry> =
        _history.value.sortedByDescending { it.visitedAt }.take(limit)

    fun clearHistory() {
        _history.value = emptyList()
        saveHistory()
    }

    /** Remove one visited page (the Favorites edit affordance). */
    fun removeHistoryEntry(url: String) {
        _history.update { cur -> cur.filter { it.url != url } }
        saveHistory()
    }

    // ---- bookmarks ----------------------------------------------------------

    fun addBookmark(title: String, url: String): Bookmark {
        val b = Bookmark(title = title.ifBlank { url }, url = url)
        _bookmarks.update { (listOf(b) + it).take(MAX_BOOKMARKS) }
        saveBookmarks()
        return b
    }

    fun renameBookmark(id: String, title: String) {
        _bookmarks.update { cur -> cur.map { if (it.id == id) it.copy(title = title) else it } }
        saveBookmarks()
    }

    fun deleteBookmark(id: String) {
        _bookmarks.update { cur -> cur.filter { it.id != id } }
        saveBookmarks()
    }

    fun isBookmarked(url: String): Boolean = _bookmarks.value.any { it.url == url }

    // ---- downloads ----------------------------------------------------------

    fun downloadsDir(): File = File(app.filesDir, "downloads").apply { mkdirs() }

    fun addDownload(rec: DownloadRecord) {
        _downloads.update { (listOf(rec) + it).take(MAX_DOWNLOADS) }
        saveDownloads()
    }

    fun updateDownload(id: String, bytes: Long? = null, totalBytes: Long? = null, status: String? = null, error: String? = null) {
        _downloads.value.firstOrNull { it.id == id }?.let { rec ->
            if (bytes != null) rec.bytes = bytes
            if (totalBytes != null && totalBytes > 0L) rec.totalBytes = totalBytes
            if (status != null) rec.status = status
            if (error != null) rec.error = error
            // Re-emit so collectors see the mutated record.
            _downloads.value = _downloads.value.toList()
        }
        saveDownloads()
    }

    // ---- kept page ----------------------------------------------------------

    fun setKeptPage(kept: KeptPage?) { _keptPage.value = kept }

    /** Drops the kept page if it has expired against [nowMs]. */
    fun expireKeptPage(nowMs: Long = System.currentTimeMillis()): KeptPage? {
        val k = _keptPage.value ?: return null
        if (nowMs >= k.expiresAtMs) {
            _keptPage.value = null
            return null
        }
        return k
    }

    // ---- permission / external-link prompts ---------------------------------

    fun offerPermission(p: PendingPermission) { _pendingPermission.value = p }
    fun clearPermission() { _pendingPermission.value = null }
    fun offerExternalLink(l: PendingExternalLink) { _pendingExternalLink.value = l }
    fun clearExternalLink() { _pendingExternalLink.value = null }

    // ---- search -------------------------------------------------------------

    fun setSearchEngine(id: String) {
        if (SEARCH_ENGINES.none { it.id == id }) return
        _searchEngineId.value = id
        prefs.edit().putString(KEY_ENGINE, id).apply()
    }

    /** Builds the search URL for [query] with the persisted engine. */
    fun searchUrl(query: String): String =
        searchEngine.queryTemplate.replace("%s", java.net.URLEncoder.encode(query, "UTF-8"))

    /** The URL to load for address-bar / start-page input: a URL flows through, anything else becomes a search. */
    fun urlOrSearch(input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return ""
        if (t.startsWith("http://") || t.startsWith("https://")) return t
        // Host-like text with no spaces (example.com, example.com/path, localhost:8080) is a URL.
        val looksHost = (!t.contains(' ') && t.contains('.')) || t.substringBefore('/').contains(':')
        return if (looksHost) {
            if (t.contains("://")) t else "https://$t"
        } else {
            searchUrl(t)
        }
    }

    // ---- clearing -----------------------------------------------------------

    /** Real data clear: cookies + cache + history-backed storage of every live WebView. */
    fun clearBrowsingData() {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        _tabs.value.forEach { t ->
            runCatching {
                t.webView?.clearCache(true)
                t.webView?.clearHistory()
            }
        }
        runCatching {
            val tempWebView = WebView(app)
            try {
                tempWebView.clearCache(true)
            } finally {
                tempWebView.destroy()
            }
        }
    }

    // ---- persistence --------------------------------------------------------

    private fun saveHistory() {
        val arr = JSONArray()
        _history.value.take(MAX_HISTORY).forEach { e ->
            arr.put(JSONObject().apply {
                put("url", e.url); put("title", e.title)
                put("visitedAt", e.visitedAt); put("visits", e.visits)
            })
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun loadHistory(): List<HistoryEntry> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_HISTORY, "[]") ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            HistoryEntry(o.optString("url"), o.optString("title"), o.optLong("visitedAt"), o.optInt("visits", 1))
        }.filter { it.url.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun saveBookmarks() {
        val arr = JSONArray()
        _bookmarks.value.take(MAX_BOOKMARKS).forEach { b ->
            arr.put(JSONObject().apply {
                put("id", b.id); put("title", b.title); put("url", b.url); put("createdAt", b.createdAt)
            })
        }
        prefs.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    private fun loadBookmarks(): List<Bookmark> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_BOOKMARKS, "[]") ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Bookmark(o.optString("id").ifBlank { UUID.randomUUID().toString() }, o.optString("title"),
                o.optString("url"), o.optLong("createdAt"))
        }.filter { it.url.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun saveDownloads() {
        val arr = JSONArray()
        _downloads.value.take(MAX_DOWNLOADS).forEach { d ->
            arr.put(JSONObject().apply {
                put("id", d.id); put("url", d.url); put("fileName", d.fileName)
                put("mime", d.mime ?: JSONObject.NULL); put("path", d.path)
                put("bytes", d.bytes); put("totalBytes", d.totalBytes); put("status", d.status)
                put("error", d.error ?: JSONObject.NULL); put("startedAt", d.startedAt)
            })
        }
        prefs.edit().putString(KEY_DOWNLOADS, arr.toString()).apply()
    }

    private fun loadDownloads(): List<DownloadRecord> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_DOWNLOADS, "[]") ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DownloadRecord(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                url = o.optString("url"), fileName = o.optString("fileName"),
                mime = if (o.isNull("mime")) null else o.optString("mime").ifBlank { null },
                path = o.optString("path"), bytes = o.optLong("bytes"),
                totalBytes = o.optLong("totalBytes"),
                // IMP-089: a persisted "running" download never finished
                // (process died / force-stop mid-transfer; no transfer is
                // live yet at load). Recover it as failed+"Interrupted" so
                // Downloads shows "Failed: Interrupted" (and Retry/Resume
                // apply) instead of "Downloading" forever.
                status = o.optString("status", "failed").let {
                    if (it == "running") "failed" else it
                },
                error = if (o.isNull("error")) null else o.optString("error").ifBlank { null }.let { err ->
                    if (o.optString("status", "failed") == "running" && err.isNullOrBlank()) "Interrupted" else err
                },
                startedAt = o.optLong("startedAt"),
            )
        }.filter { it.path.isNotBlank() }
    }.getOrDefault(emptyList())

    companion object {
        const val MAX_TABS = 12
        const val MAX_HISTORY = 500
        const val MAX_BOOKMARKS = 200
        const val MAX_DOWNLOADS = 100
        const val DEFAULT_ENGINE_ID = "google"

        private const val PREFS_NAME = "shiina_browser_prefs"
        private const val KEY_HISTORY = "history_json"
        private const val KEY_BOOKMARKS = "bookmarks_json"
        private const val KEY_DOWNLOADS = "downloads_json"
        private const val KEY_ENGINE = "search_engine_id"

        @Volatile private var instance: BrowserStore? = null

        /** Process-wide store (one set of tabs/WebViews per process). */
        fun of(context: Context): BrowserStore =
            instance ?: synchronized(this) {
                instance ?: BrowserStore(context).also { instance = it }
            }
    }
}
