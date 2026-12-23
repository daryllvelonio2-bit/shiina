package com.example.shiina.core.search

import com.example.shiina.core.cap.web.DownloadAddressPolicy
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.net.awaitBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException

/**
 * Fetch a page directly over HTTP with no service in between; HTML is read as text via [HtmlReader]; plain text, JSON and XML pass through as-is.
 * No scripts run: non-2xx, non-web content, and content that only appears after scripts run (or is blocked) all count as not fetched; web_fetch then has the model switch to the browser.
 * Short body text alone does not count: genuinely short static pages are returned as usual; see [needsScripts].
 *
 * IMP-160 SSRF hardening: a model-driven fetch must never reach loopback,
 * LAN, link-local, or metadata addresses. [DownloadAddressPolicy] refuses a
 * blocked initial URL, guarded DNS re-checks every resolution at connect
 * time (a rebinding name cannot resolve inward after the pre-check), and
 * redirects are followed manually one hop at a time with the same policy
 * re-checked on every target — a public page cannot bounce the fetch into
 * an internal address.
 */
class DirectFetch(
    private val client: OkHttpClient = NetProxy.shared.client(),
) : WebFetch {
    /** Client with guarded DNS and redirects disabled; tests may inject their own. */
    private val guarded: OkHttpClient = client.newBuilder()
        .dns(DownloadAddressPolicy.guardedDns(client.dns))
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun fetch(url: String): WebFetchResult {
        try {
            var target = WebFetch.parseUrl(url)
                ?: return WebFetchResult.Failure("invalid_url", "Enter an HTTP or HTTPS address.")
            val requested = target.toString()
            var hops = 0
            while (true) {
                // Pre-check before any connection (fail-closed on resolution).
                blockedRefusal(target)?.let { return WebFetchResult.Failure("blocked_url", it) }
                val request = Request.Builder().url(target)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
                    .get().build()
                val outcome = guarded.newCall(request).awaitBody(TIMEOUT_SEC) { resp ->
                    Outcome(resp, target)
                }
                val response = outcome.response
                if (response.code in 300..399 && response.code != 304) {
                    val location = response.header("Location")
                    response.close()
                    if (location == null) {
                        return WebFetchResult.Failure("http_error", "The page returned HTTP ${outcome.response.code}.")
                    }
                    if (hops >= MAX_REDIRECTS) {
                        return WebFetchResult.Failure("http_error", "The page redirected too many times.")
                    }
                    val next = target.resolve(location)
                        ?: return WebFetchResult.Failure("blocked_url", "The page redirected to an invalid address.")
                    // Redirect guard: http(s) only, no embedded credentials.
                    if ((next.scheme != "https" && next.scheme != "http") ||
                        next.username.isNotEmpty() || next.password.isNotEmpty()) {
                        return WebFetchResult.Failure("blocked_url", "The page redirected to an address web_fetch cannot open.")
                    }
                    blockedRefusal(next)?.let { return WebFetchResult.Failure("blocked_url", it) }
                    target = next
                    hops++
                    continue
                }
                return response.use { read(requested, outcome.target, it) }
            }
        } catch (e: DownloadAddressPolicy.BlockedAddress) {
            return WebFetchResult.Failure("blocked_url", "Local and private addresses cannot be fetched by web_fetch.")
        } catch (e: IOException) {
            return WebFetchResult.Failure("unreachable", "The page could not be reached (${e.javaClass.simpleName}).")
        }
    }

    private data class Outcome(val response: Response, val target: HttpUrl)

    /** Refusal text when [target] must not be fetched; null when allowed. */
    internal fun blockedRefusal(target: HttpUrl): String? {
        DownloadAddressPolicy.refusal(target.toString())
            ?.let { return "Local and private addresses cannot be fetched by web_fetch." }
        return if (isLocalTarget(target.host)) {
            "Local and private addresses cannot be fetched by web_fetch."
        } else null
    }

    private fun read(requested: String, target: HttpUrl, response: Response): WebFetchResult {
        val final = target.toString()
        // Final-URL guard (defense in depth): even if a hop slipped the
        // pre-checks, a blocked final address is never read as a page.
        blockedRefusal(target)?.let { return WebFetchResult.Failure("blocked_url", it) }
        if (!response.isSuccessful) {
            return WebFetchResult.Failure("http_error", "The page returned HTTP ${response.code}.")
        }
        val body = response.body ?: return WebFetchResult.Failure("no_text", "The page returned no content.")
        val type = body.contentType()
        val mime = type?.let { "${it.type}/${it.subtype}".lowercase() }
        val source = body.source()
        // Beyond the cap, keep only this much: a long page's body is mostly at the front, and failing the whole page gets nothing; [WebPage.cut] tells the model what was not read
        val cut = source.request(MAX_BYTES + 1)
        val bytes = source.buffer.readByteArray(minOf(source.buffer.size, MAX_BYTES))
        return when {
            mime == null || mime == "text/html" || mime == "application/xhtml+xml" -> {
                val doc = Jsoup.parse(bytes.inputStream(), type?.charset()?.name(), final)
                // Evidence of scripts must be checked before reading the body: reading strips script and noscript
                val signs = ScriptSigns(doc.select("noscript").isNotEmpty(), doc.select("script").sumOf { it.data().length })
                val page = HtmlReader.read(doc)
                if (needsScripts(page.text, signs)) {
                    WebFetchResult.Failure(
                        "no_text",
                        "Only ${page.text.length} characters of text came back without running the page's scripts; " +
                            "the page probably needs JavaScript, a sign-in, or blocks plain fetches.",
                    )
                } else {
                    WebFetchResult.Success(WebPage(requested, final, page.title, page.text, page.links, cut))
                }
            }
            mime.startsWith("text/") || mime.endsWith("/json") || mime.endsWith("+json") || mime.endsWith("/xml") || mime.endsWith("+xml") -> {
                val text = String(bytes, type.charset() ?: Charsets.UTF_8).trim()
                if (text.isEmpty()) WebFetchResult.Failure("no_text", "The page returned no text.")
                else WebFetchResult.Success(WebPage(requested, final, "", text, cut = cut))
            }
            else -> WebFetchResult.Failure("unsupported_content", "The address returned $mime, not a readable page.")
        }
    }

    internal data class ScriptSigns(val noscript: Boolean, val inlineScriptChars: Int)

    /** True when [host] is a local/private/link-local literal or resolves
     *  *only* to such addresses. Resolution failures count as local
     *  (fail-closed): a name we cannot resolve must not be fetched. */
    internal fun isLocalTarget(host: String): Boolean {
        if (com.example.shiina.core.net.LocalHosts.isLocal(host)) return true
        val bare = host.trim().trimStart('[').trimEnd(']')
        // IP literals were judged by LocalHosts above; anything with a
        // letter is a hostname and must resolve.
        if (bare.any { it.isLetter() }) {
            val addrs = runCatching { java.net.InetAddress.getAllByName(bare) }.getOrNull()
                ?: return true
            if (addrs.isEmpty()) return true
            return addrs.all { a ->
                a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress ||
                    com.example.shiina.core.net.LocalHosts.isLocal(a.hostAddress ?: "")
            }
        }
        return false
    }

    companion object {
        /**
         * Whether body text read without running scripts counts as failing to fetch content: no text at all; or little text whose page looks script-dependent
         * (a `<noscript>` prompt, or inline scripts longer than the body, as in SPA shells and bot-check pages). Little text with none of these signs is a genuinely short page.
         */
        internal fun needsScripts(text: String, signs: ScriptSigns): Boolean =
            text.isEmpty() || (text.length < MIN_HTML_CHARS && (signs.noscript || signs.inlineScriptChars > text.length))

        /** Read at most this many bytes: enough for a long article's HTML, without pulling down an oversized file whole. */
        private const val MAX_BYTES = 3L * 1024 * 1024
        /** Manual redirect hops allowed before giving up (each hop is policy-checked). */
        const val MAX_REDIRECTS = 8
        /** When HTML reads to fewer than this many characters, also check for script-dependence signs (see [needsScripts]). */
        const val MIN_HTML_CHARS = 200
        private const val TIMEOUT_SEC = 30
        /** Some sites refuse unrecognizable clients: present as Chrome on Android. */
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
