package com.example.shiina.miniapps

import android.content.Context
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.shiina.core.miniapp.ActionKind
import com.example.shiina.core.miniapp.AppOrigin
import com.example.shiina.core.miniapp.LocalMiniAppPort
import com.example.shiina.core.miniapp.MiniAppHost
import com.example.shiina.core.miniapp.MiniAppJson
import com.example.shiina.core.miniapp.MiniAppManifest
import com.example.shiina.core.miniapp.MiniAppPort
import com.example.shiina.core.miniapp.MiniAppSaver
import com.example.shiina.core.miniapp.MiniAppStore
import com.example.shiina.core.miniapp.RollbackResult
import com.example.shiina.core.miniapp.SaveOutcome
import com.example.shiina.core.miniapp.UiProbe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.ZoneId
import java.util.UUID

/**
 * P211–P215 app-side runtime: one per process. Store root is
 * `filesDir/miniapps` (core layout: `index.json`, `<id>/versions/<n>/` with
 * `app.json`+`note.json`, `<id>/current`, `<id>/data/app.db`).
 *
 * Core contracts actually constructible today (verified in core/miniapp):
 * - `MiniAppStore(root, opener, clock)` — list/entry/manifest/files/read/
 *   versions/rollback/delete/update/importData/engine/db.
 * - `MiniAppSaver(store, probe, zone, onVersionChanged)` — `install()` and
 *   `rollback()` used here; `save(SaveRequest)` also exists for chat edits.
 * - `LocalMiniAppPort(store, saver, host, zone, onSignals)` : `MiniAppPort`.
 * - `MiniAppPackage.read/export`, `ManifestCheck.issues`, `ImportedData.check`.
 *
 * Blocked on the host (reported, not faked): a real [MiniAppHost] needs the
 * chat/task service (`askShiina`), a light-model call (`ai`), and the sandbox
 * (`script`, `scriptsAvailable`). Until the host wires those, the default
 * host below rejects ai/script honestly and `askShiina` reports that no chat
 * task service is wired. Chat-driven save/iterate is likewise host work.
 */
class MiniAppsRuntime private constructor(context: Context) {
    private val app = context.applicationContext
    val zone: ZoneId = ZoneId.systemDefault()

    val store = MiniAppStore(File(app.filesDir, ROOT), AndroidSqlOpener, System::currentTimeMillis)

    private val _changes = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** appId -> data version; open run pages refresh when their entry changes. */
    val changes: StateFlow<Map<String, Long>> = _changes.asStateFlow()

    private val saver = MiniAppSaver(store, WebUiProbe(app), zone, onVersionChanged = { id ->
        // Feed re-planning needs the host trigger store; configs stay persisted
        // in the entry (FeedState) and the Feeds sheet says execution is not wired.
        Log.i(TAG, "mini app $id changed version; feeds not re-planned (no host trigger store yet)")
    })

    /** Host callbacks the shell can replace once chat/model/sandbox are wired. */
    @Volatile var hostOverride: MiniAppHost? = null

    val host: MiniAppHost = object : MiniAppHost {
        override fun scriptsAvailable(): Boolean =
            hostOverride?.scriptsAvailable() ?: false

        override suspend fun askShiina(appId: String, goal: String): String =
            hostOverride?.askShiina(appId, goal)
                ?: "Chat task service is not wired yet, so this ask cannot run. Goal: $goal"

        override suspend fun ai(appId: String, prompt: String): String =
            hostOverride?.ai(appId, prompt)
                ?: error("No light model is wired yet, so ai actions cannot run.")

        override suspend fun script(appId: String, file: File, input: String): String =
            hostOverride?.script(appId, file, input)
                ?: error("No sandbox is available on this device yet.")
    }

    val port: MiniAppPort = LocalMiniAppPort(store, saver, host, zone) { _, _ -> }

    init {
        store.onChange = { id -> _changes.update { it + (id to store.dataVersion(id)) } }
    }

    /** Import/market install: ManifestCheck, probe, store.create (saver.install). */
    suspend fun install(m: MiniAppManifest, files: Map<String, ByteArray>, origin: AppOrigin, note: String): SaveOutcome =
        saver.install(m, files, origin, note)

    /** Version rollback, queued with saves (saver.rollback). */
    suspend fun rollback(id: String, version: Int, useSnapshot: Boolean): RollbackResult =
        saver.rollback(id, version, useSnapshot)

    /** Blank scaffold saved through the real saver (core ManifestCheck + probe). */
    suspend fun createBlank(name: String): SaveOutcome {
        val manifest = MiniAppManifest(
            name = name,
            description = "New mini app",
            forShiina = "A blank mini app named $name.",
            ui = "ui/index.html",
        )
        return saver.install(manifest, mapOf("ui/index.html" to blankPage(name).toByteArray()), AppOrigin.Own, "Created blank")
    }

    fun blankPage(name: String): String = """
        <!doctype html>
        <html lang="en">
        <head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>${name.escapeHtml()}</title>
        <style>body{font-family:system-ui,sans-serif;margin:24px;color:#222}h1{font-size:20px}</style></head>
        <body><h1>${name.escapeHtml()}</h1><p>This mini app is a blank page. Edit it from chat or by re-importing a package.</p>
        <script>if(window.shiina){window.shiina.schema().then(function(s){document.body.insertAdjacentHTML('beforeend','<p>'+Object.keys(s.tables||{}).length+' table(s), '+Object.keys(s.actions||{}).length+' action(s).</p>');});}</script>
        </body></html>
    """.trimIndent()

    companion object {
        private const val TAG = "MiniApps"
        const val ROOT = "miniapps"

        @Volatile private var instance: MiniAppsRuntime? = null

        fun get(context: Context): MiniAppsRuntime = instance ?: synchronized(this) {
            instance ?: MiniAppsRuntime(context).also { instance = it }
        }
    }
}

private fun String.escapeHtml(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * `UiProbe` for `MiniAppSaver`: loads the candidate page in a detached
 * WebView with the fake `window.shiina` bridge (no real DB writes), polls until
 * the page renders (up to ~1.5s), then collects console errors, failed own-host
 * requests and probe errors.
 * Mirrors Shiina's WebUiProbe contract without its WebRTC/preconnect guard.
 */
class WebUiProbe(context: Context) : UiProbe {
    private val app = context.applicationContext

    override suspend fun probe(manifest: MiniAppManifest, files: Map<String, ByteArray>): List<String> {
        val dir = File(app.cacheDir, "$PROBE_DIR/${UUID.randomUUID()}")
        try {
            withContext(Dispatchers.IO) {
                files.forEach { (path, bytes) ->
                    dir.resolve(path).apply { parentFile?.mkdirs() }.writeBytes(bytes)
                }
            }
            return withContext(Dispatchers.Main) { run(manifest, dir) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    private suspend fun run(manifest: MiniAppManifest, dir: File): List<String> {
        val errors = mutableListOf<String>()
        val web = WebView(app)
        try {
            val density = app.resources.displayMetrics.density
            val w = (WIDTH_DP * density).toInt()
            val h = (HEIGHT_DP * density).toInt()
            web.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            web.layout(0, 0, w, h)
            MiniAppWebSetup.install(web, PROBE_ID, dir, manifest, bridge = null, probeMode = true)
            val inner = web.webViewClient
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    inner?.shouldInterceptRequest(view, request)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    inner?.shouldOverrideUrlLoading(view, request) ?: false

                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                    inner?.onPageStarted(view, url, favicon)
                }

                // IMP-123 (this pass): forward SSL-error handling to the
                // installed client (fail-closed cancel) so the probe wrapper
                // does not shadow it with WebView defaults.
                override fun onReceivedSslError(
                    view: WebView,
                    handler: android.webkit.SslErrorHandler,
                    error: android.net.http.SslError,
                ) {
                    inner?.onReceivedSslError(view, handler, error) ?: handler.cancel()
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
                    if (request.url.path == "/favicon.ico") return
                    val host = request.url.host
                    if (host == MiniAppWebSetup.APP_HOST || host == MiniAppWebSetup.LIB_HOST) {
                        errors += "HTTP ${response.statusCode} ${request.url}"
                    }
                    // External hosts are unrestricted; a 403 is that server's answer, not a sandbox block.
                }
            }
            web.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        errors += "console error: ${m.message()} (${m.sourceId()}:${m.lineNumber()})"
                    }
                    return true
                }
                override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                    // IMP-123: probe mode must never auto-grant camera/mic.
                    request.deny()
                }
                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?, callback: android.webkit.GeolocationPermissions.Callback?,
                ) {
                    // IMP-123: probe mode must never auto-grant location.
                    callback?.invoke(origin, false, false)
                }
            }
            web.loadUrl(MiniAppWebSetup.entryUrl(manifest))
            awaitSettled(web)
            val all = collectedAll(web)
            if (all == null) {
                errors += "the page did not respond (a script may be stuck)"
            } else {
                errors += all.first
                // Component errors rendered into the DOM (shiina-ui puts .mk-error boxes there).
                errors += all.second
            }
        } finally {
            web.stopLoading()
            web.destroy()
        }
        // Blank entries (an empty/hidden error box) are not errors; repeats say nothing twice.
        return errors.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    /** Polls until the page has rendered (or [WAIT_MS] elapses): a fixed sleep wastes ~1s on every healthy save, and saves retry often. */
    private suspend fun awaitSettled(web: WebView) {
        val deadlineNanos = System.nanoTime() + WAIT_MS * 1_000_000L
        while (System.nanoTime() < deadlineNanos) {
            if (isSettled(web)) return
            delay(POLL_MS)
        }
    }

    private suspend fun isSettled(web: WebView): Boolean {
        val reply = CompletableDeferred<String?>()
        web.evaluateJavascript(SETTLED) { reply.complete(it) }
        val raw = withTimeoutOrNull(COLLECT_WAIT_MS) { reply.await() } ?: return false
        return raw == "true"
    }

    /** One round trip for both error sources: fake-bridge probe errors + visible, non-empty DOM component errors. */
    private suspend fun collectedAll(web: WebView): Pair<List<String>, List<String>>? {
        val reply = CompletableDeferred<String?>()
        web.evaluateJavascript(COLLECT_ALL) { reply.complete(it) }
        val raw = withTimeoutOrNull(COLLECT_WAIT_MS) { reply.await() } ?: return null
        return runCatching {
            val inner = Json.parseToJsonElement((Json.parseToJsonElement(raw) as JsonPrimitive).content).jsonObject
            fun list(key: String) = (inner[key] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.content }.map { it.trim() }.filter { it.isNotEmpty() }
            list("probe") to list("dom")
        }.getOrElse { emptyList<String>() to emptyList() }
    }

    private companion object {
        const val PROBE_DIR = "miniapp-probe"
        const val PROBE_ID = "probe"
        const val WIDTH_DP = 360
        const val HEIGHT_DP = 640
        const val WAIT_MS = 1500L
        const val POLL_MS = 75L
        const val COLLECT_WAIT_MS = 2000L
        /** Settled = document parsed, and a component already failed visibly, or every data component rendered children. The source badge renders nothing for user rows, so it is excluded. */
        const val SETTLED = """(function(){if(document.readyState!=='complete'&&document.readyState!=='interactive')return false;if((window.__shiinaProbeErrors||[]).length)return true;var bad=Array.from(document.querySelectorAll('.mk-error')).some(function(e){return !e.hidden&&e.textContent.trim()!==''&&getComputedStyle(e).display!=='none';});if(bad)return true;var els=Array.from(document.querySelectorAll('shiina-list,shiina-form,shiina-stat,shiina-chart,shiina-checklist,shiina-calendar,shiina-ask,shiina-run,shiina-empty'));return els.every(function(e){return e.childElementCount>0;});})()"""
        const val COLLECT_ALL = """JSON.stringify({probe:window.__shiinaProbeErrors||[],dom:Array.from(document.querySelectorAll('.mk-error')).filter(function(e){return !e.hidden&&e.textContent.trim()!==''&&getComputedStyle(e).display!=='none';}).map(function(e){return e.textContent;})})"""
    }
}

/** Schema JSON handed to pages/probe: tables+actions, script actions marked when unavailable. */
internal fun miniAppSchemaJson(manifest: MiniAppManifest, scripts: Boolean = true): kotlinx.serialization.json.JsonObject {
    val full = MiniAppJson.encodeToJsonElement(MiniAppManifest.serializer(), manifest).let {
        it as kotlinx.serialization.json.JsonObject
    }
    val actions = full["actions"] as? kotlinx.serialization.json.JsonObject ?: kotlinx.serialization.json.JsonObject(emptyMap())
    return buildJsonObject {
        put("tables", full["tables"] ?: kotlinx.serialization.json.JsonObject(emptyMap()))
        put(
            "actions",
            if (scripts) actions else kotlinx.serialization.json.JsonObject(actions.mapValues { (name, a) ->
                if (manifest.actions[name]?.kind != ActionKind.script) a
                else run { val obj = a as? kotlinx.serialization.json.JsonObject ?: kotlinx.serialization.json.JsonObject(emptyMap()); kotlinx.serialization.json.JsonObject(obj + ("unavailable" to JsonPrimitive("no_sandbox"))) }
            }),
        )
    }
}
