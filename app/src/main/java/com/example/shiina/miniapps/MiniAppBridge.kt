package com.example.shiina.miniapps

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.shiina.core.miniapp.ActionResult
import com.example.shiina.core.miniapp.MiniAppManifest
import com.example.shiina.core.miniapp.MiniAppPort
import com.example.shiina.core.miniapp.MiniAppStore
import com.example.shiina.core.miniapp.PageCaller
import com.example.shiina.core.miniapp.parseManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import com.example.shiina.core.net.NetProxy
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * P211: page bridge (`ShiinaBridge.call(id, method, argsJson)` ->
 * `window.__shiinaReply(id, json)`), only over core `MiniAppPort` methods that
 * exist: `run`, `query`, `undo`, `batchOf`, `file("app.json")` for schema.
 * `toast/share/openFile/pickFile` go to [Ui]; without a Ui they reply
 * `unsupported` instead of faking. `source` is fixed `user`, `allowAsk=true`,
 * page caller carries the native touch (ask_shiina gesture gate in core).
 */
class MiniAppBridge(
    private val appId: String,
    private val port: MiniAppPort,
    private val scope: CoroutineScope,
    private val post: (String) -> Unit,
    private val ui: Ui? = null,
    private val scriptsAvailable: () -> Boolean = { true },
    private val page: PageCaller = PageCaller { false },
    /**
     * IMP-123: current page URL supplier; when non-null, bridge calls are
     * refused unless the page is on the app's own origin. Null (tests/probe)
     * imposes no gate.
     */
    private val currentOrigin: (() -> String?)? = null,
    /**
     * IMP-174: per-app web-permission gate; null (tests/probe) means the
     * permissive default (network on, senses follow their own OS checks).
     * The run screen supplies the stored grants, so denying Network here
     * blocks bridge fetch before any socket is opened.
     */
    private val networkAllowed: (() -> Boolean)? = null,
) {
    /** App-side page actions. Paths are relative to the app's `data/files/`. */
    interface Ui {
        suspend fun toast(text: String)
        suspend fun shareText(text: String)
        suspend fun shareFile(path: String)
        suspend fun openFile(path: String, asText: Boolean)
        suspend fun head(path: String): ByteArray
        suspend fun pickFile(accept: String?): String?
        /** Full read of a `data/files/` file (unbounded except by [maxBytes]). */
        suspend fun read(path: String, maxBytes: Int): ByteArray
        /** Write a `data/files/` file, creating parents. */
        suspend fun write(path: String, bytes: ByteArray)
        /** Relative paths currently under `data/files/`. */
        suspend fun list(path: String): List<String>
    }

    @JavascriptInterface
    fun call(id: String?, method: String?, argsJson: String?) {
        val callId = id ?: return
        // IMP-123: the bridge is installed only for the app's own origin, but
        // defense in depth — refuse every call unless the current page is
        // still on app.shiina.local (or the getter is unwired, e.g. probe).
        if (currentOrigin != null && !isBridgeOrigin(currentOrigin())) {
            scope.launch { post(replyScript(callId, error("forbidden_origin", "bridge is only available to this mini app"))) }
            return
        }
        scope.launch {
            val reply = try {
                ok(handle(method.orEmpty(), parseArgs(argsJson)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: BridgeError) {
                error(e.code, e.detail)
            } catch (e: Exception) {
                error("failed", e.message ?: e.toString())
            }
            post(replyScript(callId, reply))
        }
    }

    /** Notify the page when this app's data version changes (not the first value). */
    fun watch(changes: Flow<Map<String, Long>>): Job = scope.launch {
        changes.map { it[appId] ?: 0L }.distinctUntilChanged().drop(1).collect { post(CHANGED) }
    }

    private suspend fun handle(method: String, args: JsonObject): JsonElement = when (method) {
        "run" -> {
            val action = args.string("action") ?: bad("run needs {\"action\", \"params\"}")
            val params = when (val p = args["params"]) {
                null, is JsonNull -> JsonObject(emptyMap())
                is JsonObject -> p
                else -> bad("params must be an object")
            }
            when (val r = port.run(appId, action, params, SOURCE, allowAsk = true, page = page)) {
                is ActionResult.Rows -> buildJsonObject {
                    put("columns", JsonArray(r.columns.map(::JsonPrimitive)))
                    put("rows", objects(r))
                    put("total", r.total)
                }
                else -> value(r)
            }
        }
        "query" -> {
            val sql = args.string("sql") ?: bad("query needs {\"sql\", \"args\"}")
            val sqlArgs = when (val a = args["args"]) {
                null, is JsonNull -> JsonArray(emptyList())
                is JsonArray -> a
                else -> bad("args must be an array")
            }
            when (val r = port.query(appId, null, sql, JsonObject(mapOf("args" to sqlArgs)), forModel = false)) {
                is ActionResult.Rows -> objects(r)
                else -> value(r)
            }
        }
        "schema" -> {
            val text = port.file(appId, "app.json") ?: throw BridgeError("no_app", "no mini app \"$appId\"")
            val manifest = parseManifest(text).getOrElse {
                throw BridgeError("failed", it.message ?: "bad app.json")
            }
            miniAppSchemaJson(manifest, scriptsAvailable())
        }
        "undo" -> {
            val batch = (args["batch"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            val table = args.string("table")
            val row = (args["row"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            val b = when {
                batch != null -> batch
                table != null && row != null -> port.batchOf(appId, table, row) ?: run {
                    if (port.file(appId, "app.json") == null) throw BridgeError("no_app", "no mini app \"$appId\"")
                    throw BridgeError("no_batch", "no insert of $table #$row in the change log (it keeps 30 days)")
                }
                else -> bad("undo needs {\"batch\"} or {\"table\", \"row\"}")
            }
            value(port.undo(appId, b, SOURCE))
        }
        "toast" -> JsonNull.also { ui().toast(args.string("text") ?: bad("toast needs {\"text\"}")) }
        "share" -> JsonNull.also {
            val text = args.string("text")
            val path = args.string("path")
            when {
                text != null -> ui().shareText(text)
                path != null -> ui().shareFile(filePath(path))
                else -> bad("share needs {\"text\"} or {\"path\"}")
            }
        }
        "openFile" -> JsonNull.also {
            val p = filePath(args.string("path") ?: bad("openFile needs {\"path\"}"))
            ui().openFile(p, asText = activeContent(p, ui().head(p)))
        }
        "pickFile" -> ui().pickFile(args.string("accept"))?.let(::JsonPrimitive) ?: JsonNull
        "http" -> {
            // IMP-174: a denied Network grant blocks bridge fetch here,
            // before the guarded HTTP client touches the network.
            if (networkAllowed != null && !networkAllowed.invoke()) {
                throw BridgeError("permission_denied", "network is not allowed for this mini app")
            }
            val url = args.string("url") ?: bad("http needs {\"url\"}")
            val method = (args.string("method") ?: "GET").uppercase()
            val headers = buildJsonObject {
                (args["headers"] as? JsonObject)?.forEach { (k, v) ->
                    put(k, (v as? JsonPrimitive)?.content ?: v.toString())
                }
            }
            val body = args.string("body")
            val timeout = (args["timeoutMs"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                ?: (args.string("timeoutMs")?.toLongOrNull()) ?: 15_000L
            val raw = withContext(Dispatchers.IO) {
                httpBytes(url, method, headers.mapValues { (_, v) -> (v as? JsonPrimitive)?.content ?: v.toString() }, body, timeout)
            }
            buildJsonObject {
                put("status", raw.status)
                put("message", raw.message)
                putJsonObject("headers") {
                    raw.headers.forEach { (k, values) -> putJsonArray(k) { values.forEach(::add) } }
                }
                put("text", String(raw.bytes, Charsets.UTF_8))
                put("base64", Base64.getEncoder().encodeToString(raw.bytes))
                put("size", raw.bytes.size)
            }
        }
        "readFile" -> {
            val path = filePath(args.string("path") ?: bad("readFile needs {\"path\"}"))
            val max = (args["maxBytes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 2_048 * 1024
            val bytes = ui().read(path, max)
            buildJsonObject {
                put("path", path)
                put("size", bytes.size)
                put("text", String(bytes, Charsets.UTF_8))
                put("base64", Base64.getEncoder().encodeToString(bytes))
            }
        }
        "writeFile" -> {
            val path = filePath(args.string("path") ?: bad("writeFile needs {\"path\"}"))
            val bytes = when {
                args.string("text") != null -> args.string("text")!!.toByteArray(Charsets.UTF_8)
                args.string("base64") != null -> runCatching { Base64.getDecoder().decode(args.string("base64")) }
                    .getOrElse { bad("base64 is not valid base64") }
                else -> bad("writeFile needs {\"text\"} or {\"base64\"}")
            }
            ui().write(path, bytes)
            buildJsonObject { put("path", path); put("size", bytes.size) }
        }
        "listFiles" -> {
            val path = filePath(args.string("path") ?: "")
            JsonArray(ui().list(path).map(::JsonPrimitive))
        }
        "download" -> {
            // IMP-174: same Network gate as "http".
            if (networkAllowed != null && !networkAllowed.invoke()) {
                throw BridgeError("permission_denied", "network is not allowed for this mini app")
            }
            val url = args.string("url") ?: bad("download needs {\"url\", \"path\"}")
            val path = filePath(args.string("path") ?: bad("download needs {\"url\", \"path\"}"))
            val raw = withContext(Dispatchers.IO) { httpBytes(url, "GET", emptyMap(), null, 30_000L) }
            if (raw.status !in 200..299) throw BridgeError("http_failed", "HTTP ${raw.status} $url")
            ui().write(path, raw.bytes)
            buildJsonObject { put("path", path); put("size", raw.bytes.size); put("status", raw.status) }
        }
        else -> throw BridgeError("unknown_method", "no method \"$method\"")
    }

    /**
     * Arbitrary HTTP from the page, with no CORS limit; runs on the bridge's IO scope.
     *
     * IMP-123 SSRF/OOM hardening:
     * - [DownloadAddressPolicy] refuses loopback/LAN/link-local/metadata
     *   targets before any connection, and its guarded DNS re-checks every
     *   resolution (OkHttp) so a rebinding hostname cannot resolve inward
     *   after the check.
     * - Redirects are followed manually, one hop at a time, and every
     *   redirect target is re-checked against the same policy — a public URL
     *   cannot bounce the bridge into `http://127.0.0.1:…`.
     * - The response body is capped at [MAX_HTTP_BYTES]; a larger body
     *   refuses the call instead of being buffered whole into memory.
     */
    private fun httpBytes(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Long,
    ): HttpResponse {
        val client = httpClient
        var currentUrl = url
        var currentMethod = method
        var currentBody = body
        // IMP-123 (this pass): per-hop mutable copy so credentials can be
        // stripped when a redirect crosses hosts (see below).
        var currentHeaders = headers
        var hops = 0
        while (true) {
            val refusal = com.example.shiina.core.cap.web.DownloadAddressPolicy.refusal(currentUrl)
                ?: preResolveRefusal(currentUrl)
            if (refusal != null) throw BridgeError("blocked_url", refusal)
            val req = okhttp3.Request.Builder().url(currentUrl)
            currentHeaders.forEach { (k, v) -> req.header(k, v) }
            when (currentMethod) {
                "GET", "HEAD" -> req.method(currentMethod, null)
                else -> req.method(currentMethod, (currentBody ?: "")
                    .toRequestBody("application/octet-stream".toMediaTypeOrNull()))
            }
            val call = client.newCall(req.build())
            // IMP-123 (this pass): timeoutMs now actually bounds the call
            // (previously accepted and ignored); clamped to 100ms..60s.
            runCatching {
                call.timeout().timeout(timeoutMs.coerceIn(100L, 60_000L), TimeUnit.MILLISECONDS)
            }
            val resp = try {
                call.execute()
            } catch (e: Exception) {
                throw BridgeError("http_failed", e.message ?: "cannot reach $currentUrl")
            }
            try {
                val status = resp.code
                if (status in 300..399 && status != 304) {
                    val loc = resp.header("Location")
                    if (loc != null && hops < MAX_REDIRECTS) {
                        val nextUrl = resolveRedirect(currentUrl, loc)
                        // IMP-123 (this pass): never forward credentials to a
                        // different host on redirect (would leak page-supplied
                        // Authorization/Cookie to a bounce target).
                        if (!sameHost(currentUrl, nextUrl)) {
                            currentHeaders = currentHeaders.filterKeys { k ->
                                !k.equals("Authorization", true) && !k.equals("Cookie", true)
                            }
                        }
                        currentUrl = nextUrl
                        // 303 always converts to GET; 301/302 convert POST to GET.
                        if (status == 303 || ((status == 301 || status == 302) && currentMethod == "POST")) {
                            currentMethod = "GET"
                            currentBody = null
                        }
                        hops++
                        continue
                    }
                }
                val bytes = readCapped(resp)
                val hs = resp.headers.toMultimap()
                return HttpResponse(status, resp.message, hs, bytes)
            } finally {
                resp.close()
            }
        }
    }

    /** Resolve-then-refuse: a hostname resolving only to blocked addresses is
     *  refused even before OkHttp's guarded DNS sees the connect (fail-closed
     *  on resolution failure, mirroring DirectFetch). */
    private fun preResolveRefusal(url: String): String? {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return "not a web address"
        if (com.example.shiina.core.cap.web.DownloadAddressPolicy.blockedHost(host)) {
            return "$host is a local or private network address"
        }
        val bare = host.trim().trimStart('[').trimEnd(']')
        if (bare.none { it.isLetter() }) return null // IP literal already judged above
        val addrs = runCatching { java.net.InetAddress.getAllByName(bare) }.getOrNull() ?: return "$host could not be resolved"
        if (addrs.isEmpty()) return "$host could not be resolved"
        addrs.firstOrNull { com.example.shiina.core.cap.web.DownloadAddressPolicy.blockedAddress(it) }
            ?.let { return "$host resolves to ${it.hostAddress}, a local or private network address" }
        return null
    }

    /** Same host (case-insensitive) for redirect credential stripping. */
    private fun sameHost(a: String, b: String): Boolean {
        val ha = runCatching { java.net.URI(a).host }.getOrNull()?.lowercase()
        val hb = runCatching { java.net.URI(b).host }.getOrNull()?.lowercase()
        return ha != null && ha == hb
    }

    private fun resolveRedirect(base: String, location: String): String {
        val b = java.net.URI(base)
        val l = java.net.URI(location)
        return b.resolve(l).toString()
    }

    /** Read at most [MAX_HTTP_BYTES] bytes; one byte past the cap refuses. */
    private fun readCapped(resp: okhttp3.Response): ByteArray {
        // IMP-123 (this pass): refuse up front on a declared oversize body
        // instead of only discovering it mid-stream.
        resp.header("Content-Length")?.trim()?.toLongOrNull()
            ?.takeIf { it > MAX_HTTP_BYTES }
            ?.let { throw BridgeError("too_large", "response exceeds ${MAX_HTTP_BYTES / (1024 * 1024)} MB") }
        val body = resp.body ?: return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_HTTP_BYTES) throw BridgeError("too_large", "response exceeds ${MAX_HTTP_BYTES / (1024 * 1024)} MB")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private data class HttpResponse(
        val status: Int,
        val message: String,
        val headers: Map<String, List<String>>,
        val bytes: ByteArray,
    )

    /** IMP-123: guarded DNS (every resolution re-checked against
     *  DownloadAddressPolicy) and no automatic redirects — [httpBytes]
     *  follows them manually so each hop is policy-checked. */
    private val httpClient: OkHttpClient by lazy {
        NetProxy.shared.base().newBuilder()
            .dns(com.example.shiina.core.cap.web.DownloadAddressPolicy.guardedDns())
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun ui(): Ui = ui ?: throw BridgeError("unsupported", "not available here")

    private fun filePath(path: String): String {
        MiniAppStore.pathIssue(path)?.let { bad("path \"$path\": $it") }
        return path
    }

    private class BridgeError(val code: String, val detail: String) : Exception("$code: $detail")

    private fun bad(detail: String): Nothing = throw BridgeError("bad_args", detail)

    private fun parseArgs(json: String?): JsonObject {
        if (json.isNullOrBlank()) return JsonObject(emptyMap())
        return runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject
            ?: bad("arguments must be a JSON object")
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun value(r: ActionResult): JsonElement = when (r) {
        is ActionResult.Wrote -> buildJsonObject {
            put("batch", r.batch)
            put("op", r.op)
            put("rows", JsonArray(r.rows.map(::JsonPrimitive)))
            r.note?.let { put("note", it) }
        }
        is ActionResult.Rejected -> throw BridgeError(r.code, r.message)
        is ActionResult.Rows -> objects(r)
        is ActionResult.Deferred -> throw BridgeError("failed", "action \"${r.action}\" was not carried out")
    }

    private fun objects(r: ActionResult.Rows) = JsonArray(r.rows.map { row -> JsonObject(r.columns.zip(row).toMap()) })

    companion object {
        private const val SOURCE = "user"
        const val MAX_REDIRECTS = 5
        const val ACTIVE_SNIFF = 512

        /** IMP-123: response cap for the page `http`/`download` bridge (8 MiB).
         *  A larger body refuses the call instead of OOM-ing the WebView process. */
        const val MAX_HTTP_BYTES = 8 * 1024 * 1024

        /** IMP-123: the only origin allowed to call the bridge. */
        fun isBridgeOrigin(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            // Manual parse (android Uri is a stub on the JVM): scheme://host[:port]/...
            val sep = url.indexOf("://")
            if (sep <= 0) return false
            val scheme = url.substring(0, sep)
            val rest = url.substring(sep + 3)
            val host = rest.substringBefore('/').substringBefore(':')
            return scheme == "https" && host == MiniAppWebSetup.APP_HOST
        }
        private val ACTIVE_EXT = setOf(
            "html", "htm", "xhtml", "xht", "shtml", "svg", "svgz", "xml", "xsl", "xslt", "mht", "mhtml", "hta",
        )

        /** Is a `data/files` file active content (HTML/SVG/… or starts with `<`)? Open as text then. */
        internal fun activeContent(path: String, head: ByteArray): Boolean {
            val name = path.substringAfterLast('/')
            if (name.contains('.') && name.substringAfterLast('.').lowercase() in ACTIVE_EXT) return true
            val text = String(head.copyOf(minOf(head.size, ACTIVE_SNIFF)), Charsets.ISO_8859_1)
            val start = text.indexOfFirst { it != '\u0000' && !it.isWhitespace() && it !in "\u00EF\u00BB\u00BF\u00FE\u00FF" }
            return start >= 0 && text[start] == '<'
        }

        internal const val CHANGED = "window.__shiinaChanged && window.__shiinaChanged()"
        internal const val NO_SANDBOX = "no_sandbox"

        private fun ok(value: JsonElement) = buildJsonObject {
            put("ok", true)
            put("value", value)
        }

        private fun error(code: String, detail: String) = buildJsonObject {
            put("ok", false)
            put("error", buildJsonObject {
                put("code", code)
                put("detail", detail)
            })
        }

        /** `window.__shiinaReply(id, "json")` with both args as JS string literals. */
        internal fun replyScript(id: String, reply: JsonObject): String =
            "window.__shiinaReply(${jsString(id)}, ${jsString(reply.toString())})"

        private fun jsString(s: String): String = JsonPrimitive(s).toString()
            .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("</", "<\\/")
    }
}

/** Native-only "user just tapped" record for the ask_shiina gesture gate. */
class PageTouch(private val now: () -> Long = SystemClock::uptimeMillis) : PageCaller {
    private val last = AtomicLong(NONE)

    fun touched() {
        last.set(now())
    }

    override fun takeTouch(): Boolean {
        val at = last.getAndSet(NONE)
        return at != NONE && now() - at in 0..WINDOW_MS
    }

    companion object {
        const val WINDOW_MS = 2_000L
        private const val NONE = Long.MIN_VALUE
    }
}

/**
 * P211 WebView setup without `androidx.webkit` (Shiina has no webkit dep):
 * serves the version dir on `https://app.shiina.local/` by hand, blocks file
 * and content URLs, and otherwise lets the page load anything (http/https,
 * scripts, styles, media, workers, frames). `lib.shiina.local` serves the
 * bundled component library. Probe mode uses this same setup, so a page
 * referencing the library loads it in the probe exactly as on screen.
 * Probe mode (`bridge == null`) installs fake `window.shiina` at page start.
 */
object MiniAppWebSetup {
    const val APP_HOST = "app.shiina.local"
    const val LIB_HOST = "lib.shiina.local"
    const val BRIDGE_NAME = "ShiinaBridge"

    /**
     * Minimal native bridge for pages that do not load the bundled component library.
     * The library overwrites `window.shiina` with an equivalent glue (plus UI helpers),
     * so both paths expose the same promise API. Only injected for the app's own origin.
     */
    private const val BRIDGE_BOOTSTRAP = """
(function(){
  if (window.shiina && window.shiina.__nativeBridge) return;
  var pending = {}, seq = 0, changes = [];
  function call(method, args) {
    return new Promise(function(resolve, reject) {
      var id = 'b' + (++seq);
      pending[id] = { resolve: resolve, reject: reject };
      try { window.ShiinaBridge.call(id, method, JSON.stringify(args || {})); }
      catch (e) { delete pending[id]; reject(e); }
    });
  }
  window.__shiinaReply = function(id, json) {
    var p = pending[id];
    if (!p) return;
    delete pending[id];
    var r = typeof json === 'string' ? JSON.parse(json) : json;
    if (r && r.ok) p.resolve(r.value === undefined ? null : r.value);
    else p.reject(new Error((r && r.error && r.error.detail) || 'error'));
  };
  window.__shiinaChanged = function() { changes.slice().forEach(function(cb) { try { cb(); } catch (e) {} }); };
  window.shiina = {
    __nativeBridge: true,
    run: function(action, params) { return call('run', { action: action, params: params || {} }); },
    query: function(sql, args) { return call('query', { sql: sql, args: args || [] }); },
    schema: function() { return call('schema', {}); },
    undo: function(batch) { return call('undo', batch !== null && typeof batch === 'object' ? batch : { batch: Number(batch) }); },
    onChange: function(cb) {
      changes.push(cb);
      return function() { var i = changes.indexOf(cb); if (i >= 0) changes.splice(i, 1); };
    },
    http: function(opts) { return call('http', opts || {}); },
    readFile: function(opts) { return call('readFile', typeof opts === 'string' ? { path: opts } : (opts || {})); },
    writeFile: function(opts) { return call('writeFile', opts || {}); },
    listFiles: function(opts) { return call('listFiles', typeof opts === 'string' ? { path: opts } : (opts || {})); },
    download: function(opts) { return call('download', opts || {}); },
    ui: {
      toast: function(text) { return call('toast', { text: String(text) }); },
      share: function(what) { return call('share', typeof what === 'string' ? { text: what } : (what || {})); },
      openFile: function(path) { return call('openFile', { path: path }); },
      pickFile: function(accept) { return call('pickFile', accept ? { accept: accept } : {}); }
    }
  };
})();
"""

    fun entryUrl(manifest: MiniAppManifest): String = "https://$APP_HOST/" + manifest.ui.trimStart('/')

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun install(
        web: WebView,
        appId: String,
        uiDir: File,
        manifest: MiniAppManifest,
        bridge: MiniAppBridge?,
        probeMode: Boolean,
        onRenderGone: () -> Unit = {},
        // IMP-174: per-app Network gate for external subresources
        // (shouldInterceptRequest http/https/ws); null (probe/tests and any
        // caller that does not wire grants) keeps the permissive default so
        // own-origin + lib serving is never affected. The run screen
        // supplies the stored grant, read fresh on every request.
        externalNetworkAllowed: (() -> Boolean)? = null,
    ) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            // IMP-174: geolocation must be ENABLED at the WebSettings level
            // or onGeolocationPermissionsShowPrompt never fires and
            // navigator.geolocation is always blocked — an allowed Location
            // grant could never take effect. The WebChromeClient prompt
            // (run screen) is the actual gate: it only allows the own
            // origin with a stored Location grant + OS permission held,
            // retain=false so revocation is re-checked every prompt.
            setGeolocationEnabled(true)
            // IMP-123: never allow mixed content on a mini-app page.
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        val csp = contentSecurityPolicy()
        if (bridge != null) web.addJavascriptInterface(bridge, BRIDGE_NAME)
        val fake = if (bridge == null) fakeShiina(manifest) else null
        val bootstrap = if (bridge != null) BRIDGE_BOOTSTRAP else null

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                return when (url.host) {
                    APP_HOST -> if (url.scheme == "https") withCsp(serveFile(uiDir, url.path.orEmpty()), csp) else forbidden()
                    LIB_HOST -> if (url.scheme == "https") serveLibAsset(view.context, url.path.orEmpty()) else forbidden()
                    else -> when {
                        // IMP-123 (this pass): block file/content (and any
                        // non-web scheme) subresources — previously they fell
                        // through to the WebView. http/https/data/blob/ws/wss
                        // pass unchanged (no CORS/CSP gate), except SSRF guard below.
                        url.scheme !in SUBRESOURCE_SCHEMES -> forbidden()
                        // IMP-174: a denied Network grant blocks external
                        // subresources (CDN scripts/styles/fonts/images/
                        // fetch/XHR/WebSocket) at the WebView layer, not
                        // only bridge http/download. Own-origin + lib +
                        // data/blob/about never reach this branch, so
                        // offline app pages keep working with Network off.
                        url.scheme in EXTERNAL_NETWORK_SCHEMES &&
                            externalNetworkAllowed != null && !externalNetworkAllowed.invoke() -> forbidden()
                        // IMP-123 (this pass): refuse loopback/LAN/private-host
                        // subresource literals (127.0.0.1, 192.168.x, *.local...)
                        // in-page; hostname-resolution SSRF is covered at the
                        // socket layer only for bridge http, not WebView loads,
                        // so literal/local-suffix hosts are blocked here.
                        url.host?.let { com.example.shiina.core.cap.web.DownloadAddressPolicy.blockedHost(it) } == true -> forbidden()
                        else -> null
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // IMP-123: only the mini app's own origin may navigate inside
                // this WebView. Anything else is blocked outright — an
                // external page must never inherit window.ShiinaBridge. A
                // user-tapped external link opens in the system browser
                // instead (still never inside this WebView).
                if (navigationAllowed(request.url)) return false
                // IMP-174: a denied Network grant also blocks the external
                // handoff; a user-tapped link must not bypass the gate.
                if (externalNetworkAllowed != null && !externalNetworkAllowed.invoke()) return true
                if (!probeMode && request.hasGesture()) handOffExternal(view, request.url)
                return true
            }

            // IMP-123 (this pass): fail closed on TLS errors — never proceed().
            override fun onReceivedSslError(
                view: WebView,
                handler: android.webkit.SslErrorHandler,
                error: android.net.http.SslError,
            ) {
                handler.cancel()
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                DiagLog.warn(TAG, "render process of $appId gone (crashed=${detail.didCrash()})")
                onRenderGone()
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                // Old WebViews have no document-start scripts: inject before page scripts run where possible.
                if (url != null && Uri.parse(url).host == APP_HOST) {
                    if (fake != null) view.evaluateJavascript(fake, null)
                    if (bootstrap != null) view.evaluateJavascript(bootstrap, null)
                }
            }
        }
    }

    /** IMP-123: the only origins a mini-app page may navigate to in-place:
     *  its own files and the bundled component library, both https-only. */
    private fun navigationAllowed(url: Uri): Boolean =
        isOwnOrigin(url) || url.scheme == "https" && url.host == LIB_HOST

    /** True for `https://app.shiina.local` (the mini app's own origin). */
    private fun isOwnOrigin(url: Uri): Boolean =
        url.scheme == "https" && url.host == APP_HOST

    private fun handOffExternal(web: WebView, url: Uri) {
        if (url.scheme != "https" && url.scheme != "http") return
        val intent = Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            web.context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            DiagLog.warn(TAG, "no browser for an external link")
        }
    }

    /** Serves one file from [uiDir]; `..` segments and misses are 404. */
    private fun serveFile(uiDir: File, rawPath: String): WebResourceResponse {
        val decoded = runCatching { Uri.decode(rawPath) }.getOrDefault(rawPath)
        val rel = decoded.trimStart('/')
        if (rel.isEmpty() || rel.split('/').any { it == ".." || it == "." }) return notFound()
        val file = uiDir.resolve(rel)
        val canonicalRoot = uiDir.canonicalFile
        if (!file.canonicalFile.path.startsWith(canonicalRoot.path + File.separator) &&
            file.canonicalFile.path != canonicalRoot.path
        ) return notFound()
        if (!file.isFile) return notFound()
        val mime = mimeFor(file.name)
        return WebResourceResponse(mime, "utf-8", 200, "OK", emptyMap(), file.inputStream())
    }

    /**
     * Serves one bundled component-library file (`assets/miniapp-lib/<version>/shiina-ui.js|css`)
     * for `https://lib.shiina.local/<version>/...`; any other path is 404. The library is small
     * (tens of KB), so it is read whole into the response stream.
     */
    private fun serveLibAsset(context: Context, rawPath: String): WebResourceResponse {
        val rel = runCatching { Uri.decode(rawPath) }.getOrDefault(rawPath).trimStart('/')
        val name = rel.substringAfterLast('/')
        val served = setOf(
            "${com.example.shiina.core.miniapp.ComponentLib.VERSION}/shiina-ui.js",
            "${com.example.shiina.core.miniapp.ComponentLib.VERSION}/shiina-ui.css",
        )
        if (rel !in served) return notFound()
        val bytes = runCatching { context.assets.open("$LIB_ASSETS/$rel").use { it.readBytes() } }.getOrNull()
            ?: return notFound()
        return WebResourceResponse(mimeFor(name), "utf-8", 200, "OK", emptyMap(), ByteArrayInputStream(bytes))
    }

    private fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "js", "mjs" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "ico" -> "image/x-icon"
        "wasm" -> "application/wasm"
        "txt", "md" -> "text/plain"
        else -> "application/octet-stream"
    }

    internal fun contentSecurityPolicy(): String {
        // IMP-123 (this pass): general web sandbox, but framing/navigation
        // surfaces are locked to the app's own origin + component library.
        // Previously frame-src/child-src * let an own-origin page embed an
        // external iframe that could reach window.ShiinaBridge (the bridge
        // gate only checks the top-frame URL). file:// and content:// are
        // still refused by shouldInterceptRequest.
        val all = "* data: blob: filesystem:"
        val own = "https://$APP_HOST https://$LIB_HOST"
        return listOf(
            "default-src $all",
            "script-src $all 'unsafe-inline' 'unsafe-eval'",
            "style-src $all 'unsafe-inline'",
            "img-src $all",
            "media-src $all",
            "font-src $all",
            "connect-src $all ws: wss:",
            "worker-src $own blob:",
            "frame-src $own",
            "child-src $own",
            "object-src 'none'",
            "base-uri $own",
            "form-action $own",
        ).joinToString("; ")
    }

    private fun withCsp(r: WebResourceResponse, csp: String) = r.apply {
        responseHeaders = responseHeaders.orEmpty() + (CSP_HEADER to csp) + (DNS_PREFETCH_HEADER to "off")
    }

    /** Fake `window.shiina` for probe mode: same promise shape, never touches a DB. */
    internal fun fakeShiina(manifest: MiniAppManifest): String {
        val schema = miniAppSchemaJson(manifest)
        val kinds = buildJsonObject { manifest.actions.forEach { (name, a) -> put(name, JsonPrimitive(a.kind.name)) } }
        return """
            (function () {
              if (window.shiina) return;
              var SCHEMA = $schema;
              var KINDS = $kinds;
              var errors = window.__shiinaProbeErrors = [];
              function fail(code, detail) {
                errors.push(code + ': ' + detail);
                var e = new Error(code + ': ' + detail);
                e.code = code; e.detail = detail;
                return Promise.reject(e);
              }
              function done(v) { return Promise.resolve(v === undefined ? null : v); }
              window.shiina = {
                run: function (action, params) {
                  var kind = KINDS[action];
                  if (!kind) return fail('no_action', String(action));
                  if (kind === 'query' || kind === 'aggregate') return done({ columns: [], rows: [], total: 0 });
                  if (kind === 'insert' || kind === 'update' || kind === 'delete') return done({ batch: 0, op: kind, rows: [] });
                  return done(null);
                },
                query: function () { return done([]); },
                schema: function () { return done(JSON.parse(JSON.stringify(SCHEMA))); },
                undo: function () { return done({ batch: 0, op: 'undo', rows: [] }); },
                onChange: function () { return function () {}; },
                http: function () { return done({ status: 0, message: '', headers: {}, text: '', base64: '', size: 0 }); },
                readFile: function () { return done({ path: '', size: 0, text: '', base64: '' }); },
                writeFile: function () { return done({ path: '', size: 0 }); },
                listFiles: function () { return done([]); },
                download: function () { return done({ path: '', size: 0, status: 0 }); },
                ui: {
                  toast: function () { return done(null); },
                  share: function () { return done(null); },
                  openFile: function () { return done(null); },
                  pickFile: function () { return done(null); }
                }
              };
            })();
        """.trimIndent()
    }

    private fun forbidden() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private const val TAG = "MiniAppWeb"
    /** IMP-123 (this pass): schemes a mini-app subresource may use. */
    private val SUBRESOURCE_SCHEMES = setOf("http", "https", "data", "blob", "ws", "wss", "about")
    /** IMP-174: schemes that reach the network; gated by the per-app Network grant. */
    private val EXTERNAL_NETWORK_SCHEMES = setOf("http", "https", "ws", "wss")
    private const val LIB_ASSETS = "miniapp-lib"
    private const val CSP_HEADER = "Content-Security-Policy"
    private const val DNS_PREFETCH_HEADER = "X-DNS-Prefetch-Control"
}
