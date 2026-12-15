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
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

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
object WebViewFactory {

    fun create(context: Context, tab: BrowserTab, store: BrowserStore): WebView {
        val app = context.applicationContext
        return WebView(app).apply {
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

    override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
        if (result == null) return false
        tab.pendingDialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.ALERT,
            message = message.orEmpty(),
            callback = { accept, _ -> if (accept) result.confirm() else result.cancel() },
        )
        store.webPort.onPageDialogOpened(tab)
        return true
    }

    override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult?): Boolean {
        if (result == null) return false
        tab.pendingDialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.CONFIRM,
            message = message.orEmpty(),
            callback = { accept, _ -> if (accept) result.confirm() else result.cancel() },
        )
        store.webPort.onPageDialogOpened(tab)
        return true
    }

    override fun onJsPrompt(
        view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?,
    ): Boolean {
        if (result == null) return false
        tab.pendingDialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.PROMPT,
            message = message.orEmpty(),
            defaultText = defaultValue,
            callback = { accept, text ->
                if (accept) result.confirm(text ?: defaultValue.orEmpty()) else result.cancel()
            },
        )
        store.webPort.onPageDialogOpened(tab)
        return true
    }

    override fun onJsBeforeUnload(
        view: WebView, url: String?, message: String?, result: JsResult?,
    ): Boolean {
        if (result == null) return false
        tab.pendingDialog = PendingPageDialog(
            kind = com.example.shiina.core.screen.uistate.PageDialog.BEFORE_UNLOAD,
            message = message.orEmpty(),
            callback = { accept, _ -> if (accept) result.confirm() else result.cancel() },
        )
        store.webPort.onPageDialogOpened(tab)
        return true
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
            callback.onReceiveValue(null)
            return true
        }
        chooser.open(accept, multiple) { uris -> callback.onReceiveValue(uris) }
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
        if (!completedFileCallbacks.add(callback)) return
    }
    runCatching { callback.onReceiveValue(uris) }
}

/** All live WebViews created through the factory (for debugging/leak checks). */
internal val liveWebViews: CopyOnWriteArrayList<WebView> = CopyOnWriteArrayList()
