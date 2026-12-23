package com.example.shiina.core.search

import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.net.awaitBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException

/**
 * Fetch a page directly over HTTP with no service in between; HTML is read as text via [HtmlReader]; plain text, JSON and XML pass through as-is.
 * No scripts run: non-2xx, non-web content, and content that only appears after scripts run (or is blocked) all count as not fetched; web_fetch then has the model switch to the browser.
 * Short body text alone does not count: genuinely short static pages are returned as usual; see [needsScripts].
 */
class DirectFetch(private val client: OkHttpClient = NetProxy.shared.client()) : WebFetch {
    override suspend fun fetch(url: String): WebFetchResult {
        val target = WebFetch.parseUrl(url)
            ?: return WebFetchResult.Failure("invalid_url", "Enter an HTTP or HTTPS address.")
        // IMP-160 SSRF guard: model-driven fetches must never reach
        // loopback, LAN, link-local, or metadata addresses — resolve first
        // and refuse if every address is local.
        if (isLocalTarget(target.host)) {
            return WebFetchResult.Failure("blocked_url", "Local and private addresses cannot be fetched by web_fetch.")
        }
        val request = Request.Builder().url(target)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
            .get().build()
        return try {
            client.newCall(request).awaitBody(TIMEOUT_SEC) { read(target.toString(), it) }
        } catch (e: IOException) {
            WebFetchResult.Failure("unreachable", "The page could not be reached (${e.javaClass.simpleName}).")
        }
    }

    private fun read(requested: String, response: Response): WebFetchResult {
        val final = response.request.url.toString()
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
        /** When HTML reads to fewer than this many characters, also check for script-dependence signs (see [needsScripts]). */
        const val MIN_HTML_CHARS = 200
        private const val TIMEOUT_SEC = 30
        /** Some sites refuse unrecognizable clients: present as Chrome on Android. */
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
