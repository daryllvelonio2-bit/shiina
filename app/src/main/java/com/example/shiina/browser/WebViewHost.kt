package com.example.shiina.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.net.URLDecoder
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.example.shiina.core.cap.web.cdp.CdpDiscovery
import com.example.shiina.core.cap.web.cdp.CdpSession
import com.example.shiina.core.cap.web.cdp.CdpStream
import com.example.shiina.core.cap.web.cdp.CdpTargetInfo
import com.example.shiina.core.cap.web.cdp.CdpTransport
import com.example.shiina.core.device.shell.DevtoolsSocket
import kotlinx.coroutines.delay
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Host-provided file chooser (WebChromeClient.onShowFileChooser).
 *
 * The host registers one implementation for the whole browser surface
 * (BrowserRoot does, via an ActivityResult launcher). If no chooser is
 * registered, [WebViewHost] completes the callback with null instead of
 * hanging the page. [open] must invoke [deliver] exactly once (with nulls
 * when the user cancels) or never — never is treated as cancel on detach.
 */
interface BrowserFileChooser {
    fun open(acceptTypes: Array<String>, allowMultiple: Boolean, deliver: (Array<Uri>?) -> Unit)
}

/**
 * Creates and configures the [WebView] instances the browser owns.
 *
 * Configuration (P131): JavaScript on, DOM storage on, multiple windows off
 * (no incognito mode exists in WebView — data isolation is CookieManager
 * only), mixed content blocked, Safe Browsing on. One WebView per tab,
 * capped by [BrowserStore.maxTabs].
 */
object WebViewDarkening {

    /**
     * IMP-052: pure resolution — explicit per-site choice wins, otherwise
     * follow the app theme ([isDark]). Kept pure for JVM tests.
     */
    fun resolve(override: Boolean?, isDark: Boolean): Boolean = override ?: isDark

    /**
     * Applies the dark/light polarity to [view]'s settings. Both knobs are
     * platform APIs in `android.webkit.WebSettings` itself (no androidx.webkit
     * dependency needed at compileSdk 36; guarded by SDK_INT at runtime):
     *
     * - API 33+: [WebSettings.isAlgorithmicDarkeningAllowed] — the platform
     *   darkens light-only pages algorithmically, but only when the hosting
     *   view is in a dark theme (its `isLightTheme` is false). Shiina's XML
     *   theme follows the *system* night mode, not the in-app preference, so
     *   an in-app-dark-but-system-light session would still render light
     *   pages white. [WebViewHost] therefore also flips the view's own
     *   theme to a dark platform theme while darkening is allowed.
     * - API 29-32: [WebSettings.setForceDark] with FORCE_DARK_ON/OFF
     *   (deprecated in 33, hence the version branch). FORCE_DARK_ON always
     *   darkens regardless of the hosting theme, so API 29-32 needs no
     *   view-theme flip.
     *
     * One-way only: disabling restores light polarity but does not re-render
     * an already-loaded page — callers reload after a change (see
     * [BrowserSitePrefs.setDarkenPages] / WebViewHost update block).
     */
    fun apply(view: WebView, allowed: Boolean) {
        runCatching {
            val s = view.settings
            if (Build.VERSION.SDK_INT >= 33) {
                s.isAlgorithmicDarkeningAllowed = allowed
            } else {
                @Suppress("DEPRECATION")
                s.forceDark = if (allowed) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
            }
        }
    }

    /**
     * Read-only inspection for tests/diagnostics; never throws.
     * API 33+: the algorithmic flag. API 29-32: true iff FORCE_DARK_ON.
     */
    fun isAllowed(view: WebView): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            view.settings.isAlgorithmicDarkeningAllowed
        } else {
            @Suppress("DEPRECATION")
            view.settings.forceDark == WebSettings.FORCE_DARK_ON
        }
    }.getOrDefault(false)
}

/**
 * IMP-120 pure WebView-debugging gate: WebContents debugging (the
 * DevTools/CDP socket) is enabled only for a debuggable app — i.e.
 * debug builds, where AGP sets `FLAG_DEBUGGABLE`. Release builds
 * always get `false`, so local processes cannot attach to a release
 * build's WebViews. Kept pure for JVM tests (the Android flag read
 * stays in [WebViewFactory]).
 */
object WebViewDebugPolicy {
    fun isEnabled(debuggableApp: Boolean): Boolean = debuggableApp
}

object WebViewFactory {

    fun create(context: Context, tab: BrowserTab, store: BrowserStore): WebView {
        // IMP-052: build on a view-local ContextThemeWrapper (never the
        // Activity's, never the bare applicationContext). API 33+
        // algorithmic darkening gates on the hosting view's theme being
        // dark, and a bare applicationContext carries the light/system
        // theme — WebViewHost flips this wrapper's theme with the app
        // theme so in-app-dark renders dark even in system-light.
        val app = context.applicationContext
        val themed = android.view.ContextThemeWrapper(app, android.R.style.Theme_Material_Light_NoActionBar)
        return WebView(themed).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            val s: WebSettings = settings
            s.javaScriptEnabled = true
            // P132 persistent session: DOM storage (and thus logins backed
            // by local storage) persists with the profile when the user
            // keeps persistent logins on; off = session-only storage.
            s.domStorageEnabled = BrowserSitePrefs.getPersistentSession(app)
            s.setSupportMultipleWindows(false)
            s.javaScriptCanOpenWindowsAutomatically = false
            s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            s.safeBrowsingEnabled = true
            s.loadWithOverviewMode = true
            s.useWideViewPort = true
            s.setSupportZoom(true)
            s.builtInZoomControls = true
            s.displayZoomControls = false
            s.mediaPlaybackRequiresUserGesture = false
            s.cacheMode = WebSettings.LOAD_DEFAULT
            // IMP-052: page darkening synced to the app theme (see
            // WebViewDarkening). The factory is theme-blind (headless tabs
            // have no Compose composition), so it resolves purely from the
            // stored per-site override: an explicit "always darken" opts in
            // even headlessly, null respects the app theme once hosted.
            // WebViewHost (Compose) re-applies with the live theme on every
            // recomposition, including existing views, and flips the
            // wrapper theme created above.
            val darkHost = BrowserSitePrefs.hostOf(tab.url.value)
            val darkOverride = darkHost?.let { BrowserSitePrefs.site(app, it).darkenPages }
            WebViewDarkening.apply(this, WebViewDarkening.resolve(darkOverride, isDark = false))
            // P134 desktop default: new hosts load with the desktop UA
            // unless the user picked mobile for that host (persisted).
            val host = BrowserSitePrefs.hostOf(tab.url.value)
            if (host != null && !BrowserSitePrefs.isDesktop(app, host)) {
                s.userAgentString = WebPortImpl.MOBILE_UA
            } else {
                s.userAgentString = WebPortImpl.DESKTOP_UA
            }
            webViewClient = HostWebViewClient(tab, store)
            webChromeClient = HostWebChromeClient(tab, store, this)
            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                store.webPort.enqueueDownload(tab.id, url, userAgent, contentDisposition, mimeType)
            }
            // P131: WebContents debugging on so the CDP host below can
            // attach per tab (the abstract socket is named for this pid).
            // IMP-120: debug builds only — release builds must not expose
            // the DevTools socket to local processes. The gate is the
            // FLAG_DEBUGGABLE app flag (AGP sets it only for debug builds),
            // routed through WebViewDebugPolicy so it is JVM-testable.
            WebView.setWebContentsDebuggingEnabled(
                WebViewDebugPolicy.isEnabled(
                    (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                ),
            )
            liveWebViews.add(this)
            // CookieManager is the only data-isolation knob WebView offers
            // (there is no incognito mode); make sure cookies are accepted
            // per-site the way the platform default intends.
            CookieManager.getInstance().setAcceptCookie(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            }
        }
    }
}

private class HostWebViewClient(
    private val tab: BrowserTab,
    private val store: BrowserStore,
) : WebViewClient() {

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        if (url != null) tab.setUrl(url)
        tab.setLoading(true)
        tab.setProgress(0)
        tab.lastNetError = null
        tab.httpStatus = null
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        val finalUrl = view.url ?: url.orEmpty()
        if (finalUrl.isNotEmpty()) tab.setUrl(finalUrl)
        tab.setTitle(view.title.orEmpty())
        tab.setLoading(false)
        tab.setProgress(100)
        tab.setNav(view.canGoBack(), view.canGoForward())
        if (view.favicon != null) tab.setFavicon(view.favicon)
        // The digest/navigation that was waiting on this load resolves
        // through WebPortImpl's load waiters.
        store.webPort.onPageLoadFinished(tab)
        // History is recorded only for finished main-frame loads.
        if (finalUrl.startsWith("http://") || finalUrl.startsWith("https://")) {
            store.recordVisit(finalUrl, view.title.orEmpty())
        }
    }

    override fun onReceivedHttpError(
        view: WebView, request: WebResourceRequest?, errorResponse: android.webkit.WebResourceResponse?,
    ) {
        super.onReceivedHttpError(view, request, errorResponse)
        if (request?.isForMainFrame == true) {
            tab.httpStatus = errorResponse?.statusCode
        }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest?, error: WebResourceError?) {
        super.onReceivedError(view, request, error)
        if (request?.isForMainFrame == true) {
            val code = error?.errorCode
            tab.lastNetError = when (code) {
                WebViewClient.ERROR_HOST_LOOKUP -> "net::ERR_NAME_NOT_RESOLVED"
                WebViewClient.ERROR_CONNECT -> "net::ERR_CONNECTION_FAILED"
                WebViewClient.ERROR_TIMEOUT -> "net::ERR_TIMED_OUT"
                WebViewClient.ERROR_FILE_NOT_FOUND -> "net::ERR_FILE_NOT_FOUND"
                WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "net::ERR_SSL_PROTOCOL_ERROR"
                else -> "net::ERR_FAILED($code)"
            }
            tab.setLoading(false)
            store.webPort.onPageLoadFinished(tab)
        }
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler?, error: SslError?) {
        // Never proceed past a certificate error silently.
        handler?.cancel()
        tab.lastNetError = "net::ERR_CERT_AUTHORITY_INVALID"
        tab.setLoading(false)
        store.webPort.onPageLoadFinished(tab)
    }

    /**
     * IMP-171: refuse known ad/tracker subresources before WebView fetches
     * them. Main-frame navigations always pass through; only document-
     * external request hosts on the focused [BrowserBlocker] list are
     * returned an empty 204-style response. Per-site: a host whose
     * Site Settings turned blocking off is never blocked (the page host
     * is the tab's current URL host, read at intercept time).
     */
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest?): WebResourceResponse? {
        if (request?.isForMainFrame != false) return null
        val url = request?.url?.toString() ?: return null
        if (!BrowserBlocker.isBlockedUrl(url)) return null
        val pageHost = BrowserBlocker.hostOf(tab.url.value)
        val enabled = BrowserBlocker.shouldBlock(pageHost) { host ->
            BrowserSitePrefs.isAdBlockingEnabled(store.context(), host)
        }
        if (!enabled) return null
        store.noteBlockedRequest()
        return WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
    }

    /**
     * Non-http(s) schemes never auto-launch: they are handed to the user
     * via [BrowserStore.pendingExternalLink] and only fire an Intent after
     * explicit approval on the browser surface.
     */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url?.toString() ?: return false
        return handleUrl(tab, store, url)
    }

    @Deprecated("Deprecated in Java")
    override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean {
        if (url == null) return false
        return handleUrl(tab, store, url)
    }

    private fun handleUrl(tab: BrowserTab, store: BrowserStore, url: String): Boolean {
        val scheme = url.substringBefore(':', "").lowercase()
        return when {
            scheme == "http" || scheme == "https" || scheme == "about" -> false
            scheme == "intent" || scheme.isNotEmpty() -> {
                store.offerExternalLink(PendingExternalLink(tab.id, url))
                true
            }
            else -> false
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
        tab.lastNetError = "net::ERR_RENDER_PROCESS_GONE"
        tab.setLoading(false)
        store.webPort.onTabCrashed(tab)
        // The renderer is gone: this WebView object is dead — every later
        // loadUrl on it silently no-ops ("attempted to call on a destroyed
        // WebView"), leaving the tab permanently inert. Drop the tab's
        // reference so the next ensure/host mount recreates a live view
        // (and reloads the retained URL) instead of reusing the corpse.
        WebViewParking.forget(view)
        liveWebViews.remove(view)
        if (tab.webView === view) tab.webView = null
        runCatching {
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        return true
    }
}

private class HostWebChromeClient(
    private val tab: BrowserTab,
    private val store: BrowserStore,
    private val owner: WebView,
) : WebChromeClient() {

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        super.onProgressChanged(view, newProgress)
        tab.setProgress(newProgress)
        if (newProgress >= 100) tab.setLoading(false)
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        super.onReceivedTitle(view, title)
        if (!title.isNullOrBlank()) tab.setTitle(title)
    }

    override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
        super.onReceivedIcon(view, icon)
        if (icon != null) tab.setFavicon(icon)
    }

    override fun onReceivedTouchIconUrl(view: WebView, url: String?, precomposed: Boolean) {
        super.onReceivedTouchIconUrl(view, url, precomposed)
        // Favicon URLs themselves are not fetched here; the platform
        // delivers the decoded icon via onReceivedIcon.
    }

    override fun onGeolocationPermissionsShowPrompt(
        origin: String?, callback: GeolocationPermissions.Callback?,
    ) {
        store.offerPermission(
            PendingPermission(
                tabId = tab.id,
                host = hostOf(origin),
                resources = listOf("geolocation"),
                grant = { allowed -> callback?.invoke(origin, allowed, false) },
            ),
        )
    }

    override fun onPermissionRequest(request: PermissionRequest?) {
        if (request == null) return
        val resources = request.resources?.toList().orEmpty()
        store.offerPermission(
            PendingPermission(
                tabId = tab.id,
                host = hostOf(request.origin?.toString()),
                resources = resources,
                grant = { allowed ->
                    if (allowed) request.grant(resources.toTypedArray()) else request.deny()
                },
            ),
        )
    }

    override fun onPermissionRequestCanceled(request: PermissionRequest?) {
        super.onPermissionRequestCanceled(request)
        if (store.pendingPermission.value?.tabId == tab.id) store.clearPermission()
    }

    // IMP-114: every JsResult/JsPromptResult must be completed exactly
    // once (confirm or cancel), however the dialog ends - OK/Cancel/dismiss
    // in BrowserScreen, the agent path (WebPort.answerDialog), or the tab
    // closing while the dialog is still open. Completing twice throws, and
    // never completing leaves the page's JS stalled forever, so each
    // callback below is guarded by an AtomicBoolean and clears
    // tab.pendingDialog only while it still holds this dialog.
    override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
        if (result == null) return false
        val answered = AtomicBoolean(false)
        lateinit var dialog: PendingPageDialog
        dialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.ALERT,
            message = message.orEmpty(),
            callback = { accept, _ ->
                if (answered.compareAndSet(false, true)) {
                    completeDialog(dialog) { if (accept) result.confirm() else result.cancel() }
                }
            },
        )
        tab.pendingDialog = dialog
        store.webPort.onPageDialogOpened(tab)
        return true
    }

    override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
        if (result == null) return false
        val answered = AtomicBoolean(false)
        lateinit var dialog: PendingPageDialog
        dialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.CONFIRM,
            message = message.orEmpty(),
            callback = { accept, _ ->
                if (answered.compareAndSet(false, true)) {
                    completeDialog(dialog) { if (accept) result.confirm() else result.cancel() }
                }
            },
        )
        tab.pendingDialog = dialog
        store.webPort.onPageDialogOpened(tab)
        return true
    }

    override fun onJsPrompt(
        view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?,
    ): Boolean {
        if (result == null) return false
        val answered = AtomicBoolean(false)
        lateinit var dialog: PendingPageDialog
        dialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.PROMPT,
            message = message.orEmpty(),
            defaultText = defaultValue,
            callback = { accept, text ->
                if (answered.compareAndSet(false, true)) {
                    // JsPromptResult.confirm(value): an explicitly accepted
                    // empty string is a real answer (prompt() returns "");
                    // only a missing/null text falls back to the default.
                    completeDialog(dialog) {
                        if (accept) result.confirm(text ?: defaultValue.orEmpty()) else result.cancel()
                    }
                }
            },
        )
        tab.pendingDialog = dialog
        store.webPort.onPageDialogOpened(tab)
        return true
    }

    override fun onJsBeforeUnload(
        view: WebView, url: String?, message: String?, result: JsResult?,
    ): Boolean {
        if (result == null) return false
        val answered = AtomicBoolean(false)
        lateinit var dialog: PendingPageDialog
        dialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.BEFORE_UNLOAD,
            message = message.orEmpty(),
            callback = { accept, _ ->
                if (answered.compareAndSet(false, true)) {
                    completeDialog(dialog) { if (accept) result.confirm() else result.cancel() }
                }
            },
        )
        tab.pendingDialog = dialog
        store.webPort.onPageDialogOpened(tab)
        return true
    }

    /**
     * IMP-114: run the platform confirm/cancel for [dialog] and clear
     * [BrowserTab.pendingDialog] - but only while it still holds this
     * dialog, so answering a stale dialog never clears a newer one the
     * page has since opened.
     */
    private fun completeDialog(dialog: PendingPageDialog, complete: () -> Unit) {
        try {
            complete()
        } finally {
            if (tab.pendingDialog === dialog) tab.pendingDialog = null
        }
    }

    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
        // Fullscreen video custom views are not owned by this host; leave
        // the default (no-op) behaviour rather than detaching the WebView.
        super.onShowCustomView(view, callback)
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
    ): Boolean {
        val callback = filePathCallback ?: return false
        val accept = fileChooserParams?.acceptTypes?.takeIf { it.isNotEmpty() }
            ?: arrayOf("*/*")
        val multiple = (fileChooserParams?.mode ?: FileChooserParams.MODE_OPEN) ==
            FileChooserParams.MODE_OPEN_MULTIPLE
        val chooser = BrowserFileChooserRegistry.current
        if (chooser == null) {
            // No host chooser registered: complete honestly with null.
            completeFileCallback(callback, null)
            return true
        }
        chooser.open(accept, multiple) { uris -> completeFileCallback(callback, uris) }
        return true
    }
}

private fun hostOf(url: String?): String =
    runCatching { Uri.parse(url.orEmpty()).host }.getOrNull().orEmpty()

/** The single host-registered file chooser for the browser surface. */
object BrowserFileChooserRegistry {
    @Volatile var current: BrowserFileChooser? = null
}

/** Fires an approved external link as a VIEW intent (never called without user approval). */
fun launchExternalLink(context: Context, url: String): Boolean {
    val intent = when {
        url.startsWith("intent:", ignoreCase = true) -> {
            runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }.getOrNull()
                ?: Intent(Intent.ACTION_VIEW, Uri.parse(url))
        }
        url.startsWith("market:", ignoreCase = true) -> Intent(Intent.ACTION_VIEW, Uri.parse(url))
        else -> Intent(Intent.ACTION_VIEW, Uri.parse(url))
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

/** Suggested file name for a download, from Content-Disposition or the URL path. */
fun suggestedFileName(url: String, contentDisposition: String?): String {
    val fromDisposition = contentDisposition?.let { cd ->
        val star = Regex("filename\\*=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
            .find(cd)?.groupValues?.getOrNull(1)
        val plain = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
            .find(cd)?.groupValues?.getOrNull(1)
        (star ?: plain)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
    }?.substringAfterLast('/')?.substringAfterLast('\\')?.trim()
    if (!fromDisposition.isNullOrBlank()) return fromDisposition
    return URLUtil.guessFileName(url, contentDisposition, null)
        .substringAfterLast('/').ifBlank { "download" }
}

/** A filename under [dir] that does not collide with an existing file. */
fun uniqueFile(dir: File, name: String): File {
    dir.mkdirs()
    val candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "")
    var n = 1
    while (true) {
        val f = File(dir, if (ext.isNotBlank()) "$base ($n).$ext" else "$base ($n)")
        if (!f.exists()) return f
        n++
    }
}

/** Pending file-chooser callbacks already completed, kept so a second
 *  onShowFileChooser never completes the same callback twice. */
internal val completedFileCallbacks: MutableSet<ValueCallback<Array<Uri>>> =
    java.util.Collections.synchronizedSet(mutableSetOf())

internal fun completeFileCallback(
    callback: ValueCallback<Array<Uri>>, uris: Array<Uri>?,
) {
    synchronized(completedFileCallbacks) {
        if (callback in completedFileCallbacks) return
        // Bounded retention: each chooser round-trip gets a fresh callback
        // instance, so forgetting very old ones cannot complete a new
        // callback twice; it only stops this set growing without limit.
        if (completedFileCallbacks.size >= MAX_RETAINED_FILE_CALLBACKS) completedFileCallbacks.clear()
        completedFileCallbacks.add(callback)
    }
    runCatching { callback.onReceiveValue(uris) }
}

private const val MAX_RETAINED_FILE_CALLBACKS = 512

/** All live WebViews created through the factory (for debugging/leak checks). */
internal val liveWebViews: CopyOnWriteArrayList<WebView> = CopyOnWriteArrayList()

// ----------------------------------------------------------------------
// P131 — DevTools/CDP host: one CDP session per tab over the abstract
// socket `webview_devtools_remote_<pid>` (direct connect; when the app
// sandbox refuses it, [relay] asks the phone helper — shell uid — to
// connect and hand the fd back, Shiina's two routes). Callers must run
// [attach]/[detach] off the main thread's critical path (attach does
// socket IO); failures return null, never a fake session.

/** Direct abstract-socket transport (same-process WebView debugging). */
class DirectCdpTransport : CdpTransport {
    override fun open(endpoint: String): CdpStream {
        val socket = LocalSocket()
        try {
            socket.connect(LocalSocketAddress(endpoint, LocalSocketAddress.Namespace.ABSTRACT))
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
        return object : CdpStream {
            override val input: InputStream = socket.inputStream
            override val output: OutputStream = socket.outputStream
            override fun close() {
                runCatching { socket.shutdownInput() }
                runCatching { socket.shutdownOutput() }
                socket.close()
            }
        }
    }
}

/** Helper-relayed transport: the relay returns a connected fd or null. */
class RelayCdpTransport(
    private val relay: (String) -> ParcelFileDescriptor?,
) : CdpTransport {
    override fun open(endpoint: String): CdpStream {
        val pfd = try {
            relay(endpoint)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("phone helper could not relay: ${e.message}", e)
        } ?: throw IOException("phone helper refused or could not connect $endpoint")
        return FdCdpStream(pfd)
    }
}

private class FdCdpStream(private val pfd: ParcelFileDescriptor) : CdpStream {
    override val input: InputStream = FileInputStream(pfd.fileDescriptor)
    override val output: OutputStream = FileOutputStream(pfd.fileDescriptor)
    override fun close() {
        runCatching { Os.shutdown(pfd.fileDescriptor, OsConstants.SHUT_RDWR) }
        pfd.close()
    }
}

/**
 * Process-wide CDP attach point. [relay] is supplied by the host (the
 * phone helper's `openDevtoolsSocket`); null relay = direct only.
 * Sessions are cached per tab id and dropped on [detach]/page teardown.
 */
object WebDevtoolsHost {
    private val sessions = java.util.concurrent.ConcurrentHashMap<String, CdpSession>()
    private val attaching = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val directOk = AtomicBoolean(true)

    @Volatile
    var relay: ((String) -> ParcelFileDescriptor?)? = null

    val socketName: String get() = DevtoolsSocket.name(android.os.Process.myPid())

    fun session(tabId: String): CdpSession? = sessions[tabId]?.takeIf { !it.closed.value }

    fun hasSession(tabId: String): Boolean = session(tabId) != null

    /**
     * Attach (or return the cached session) for [tab]. [tabUrl] is used
     * only to pick the matching target among the debugger's pages.
     * Returns null when neither route connects — callers report
     * `devtools_unavailable` honestly.
     */
    suspend fun attach(tabId: String, tabUrl: String?): CdpSession? {
        session(tabId)?.let { return it }
        if (!attaching.add(tabId)) {
            // Another coroutine is attaching this tab right now: wait briefly
            // for its session instead of reporting a false devtools_unavailable.
            for (poll in 0 until ATTACH_WAIT_POLLS) {
                session(tabId)?.let { return it }
                if (tabId !in attaching) break
                delay(ATTACH_POLL_MS)
            }
            return session(tabId)
        }
        try {
            val routes: List<Pair<CdpTransport, String>> = buildList {
                // Direct is skipped only when a relay fallback exists: with no
                // relay, a one-off early direct failure (WebView not yet up)
                // must not disable the only route for the rest of the process.
                if (directOk.get() || relay == null) add(DirectCdpTransport() to socketName)
                relay?.let { add(RelayCdpTransport(it) to socketName) }
            }
            for ((transport, endpoint) in routes) {
                val attached = runCatching { attachVia(transport, endpoint, tabUrl) }.getOrNull()
                if (attached != null) {
                    sessions[tabId] = attached
                    if (transport is DirectCdpTransport) directOk.set(true)
                    return attached
                }
                if (transport is DirectCdpTransport) directOk.set(false)
            }
            return null
        } finally {
            attaching.remove(tabId)
        }
    }

    private suspend fun attachVia(transport: CdpTransport, endpoint: String, tabUrl: String?): CdpSession? {
        val targets: List<CdpTargetInfo> = CdpDiscovery.list(transport, endpoint)
        val page = targets.firstOrNull { it.type == "page" && tabUrl != null && it.url == tabUrl }
            ?: targets.firstOrNull { it.type == "page" }
            ?: return null
        val wsUrl = page.webSocketDebuggerUrl ?: return null
        val path = CdpDiscovery.webSocketPath(wsUrl)
        return CdpSession.connect(transport, endpoint, path)
    }

    private const val ATTACH_WAIT_POLLS = 50
    private const val ATTACH_POLL_MS = 10L

    /** Drop [tab]'s session (tab closed or WebView destroyed). */
    fun detach(tabId: String) {
        sessions.remove(tabId)?.let { runCatching { it.close() } }
    }

    fun detachAll() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
    }
}
