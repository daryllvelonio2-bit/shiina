package com.example.shiina.core.cap.web

import com.example.shiina.core.tool.PACKAGE_NAME_RE
import java.net.URI
import java.net.URLDecoder
import com.example.shiina.core.net.UrlHost

/** A link where the page wants to jump to an app; [packageName] present only when parseable from the link and a valid package name. */
data class ExternalLink(val url: String, val packageName: String?)

/** URL rules: what may be opened, which links jump to apps, whether two addresses share a site. */
object WebUrlPolicy {
    /** Browser-internal schemes: neither navigable nor app jumps. */
    private val BROWSER_SCHEMES = setOf("http", "https", "file", "content", "javascript", "data", "about", "blob")

    private val SCHEME_RE = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")

    /** Number-like schemes: digits right after the colon (tel:10086) are not "host:port" either. */
    private val NUMBER_SCHEMES = setOf("tel", "sms", "smsto", "mms", "mmsto", "callto", "fax", "wtai")

    /** App-store web addresses (host, path prefix): opening them means installing or opening an app. */
    private val STORE_PAGES = listOf(
        "play.google.com" to "/store/apps",
        "market.android.com" to "/details",
        "apps.apple.com" to "/",
        "itunes.apple.com" to "/",
    )

    /** null = may open; otherwise an invalid_arguments explanation for the model. */
    fun checkNavigable(url: String): String? {
        val u = url.trim()
        if (u.isEmpty()) return "the URL is empty"
        val scheme = scheme(u) ?: return "the URL must start with http:// or https://"
        if (external(u) != null) return "this is a link that opens an app, so it is not opened in the browser; when the task needs that app, open it on the phone"
        if (scheme != "http" && scheme != "https") return "only http/https URLs can be opened, not $scheme:"
        if (host(u) == null) return "the URL has no domain"
        return null
    }

    /** intent:, custom schemes, app-store links (store web pages included) -> app-jump link; ordinary web pages and browser-internal schemes are null. */
    fun external(url: String): ExternalLink? {
        val u = url.trim()
        val scheme = scheme(u) ?: return null
        when (scheme) {
            "intent" -> {
                val pkg = u.substringAfter("#Intent;", "").split(';')
                    .firstOrNull { it.startsWith("package=") }?.removePrefix("package=")
                return ExternalLink(u, validPackage(pkg))
            }
            "market" -> return ExternalLink(u, validPackage(queryParam(u, "id")))
            "http", "https" -> {
                val h = host(u) ?: return null
                val path = runCatching { URI(u).rawPath }.getOrNull().orEmpty().ifEmpty { "/" }
                if (STORE_PAGES.none { (sh, prefix) -> h == sh && path.startsWith(prefix) }) return null
                return ExternalLink(u, validPackage(queryParam(u, "id")))
            }
        }
        return if (scheme in BROWSER_SCHEMES) null else ExternalLink(u, null)
    }

    /**
     * The web page an unhandled app-jump link falls back to: S.browser_fallback_url given by the site in intent:; only http(s) recognized, null when absent.
     * App-store web addresses have none: opening them in the browser would again be recognized as an app jump.
     */
    fun fallbackUrl(link: ExternalLink): String? {
        val u = link.url.trim()
        val raw = when (scheme(u)) {
            "intent" -> u.substringAfter("#Intent;", "").split(';')
                .firstOrNull { it.startsWith("S.browser_fallback_url=") }?.removePrefix("S.browser_fallback_url=")
                ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            else -> null
        }?.trim() ?: return null
        return raw.takeIf { scheme(it) in WEB_SCHEMES && host(it) != null }
    }

    private val WEB_SCHEMES = setOf("http", "https")

    /** Lowercase ASCII domain (internationalized domains in xn-- form), port and leading www. removed; null when unparseable. */
    fun host(url: String): String? = UrlHost.of(url)

    /** Whether two addresses share a site; see [UrlHost.sameSite]. */
    fun sameSite(a: String, b: String): Boolean = UrlHost.sameSite(a, b)

    /** Registrable domain; see [UrlHost.registrable]. */
    fun registrable(host: String): String? = UrlHost.registrable(host)

    /** Same origin: scheme, host name and port all equal (default ports filled in by scheme). */
    fun sameOrigin(a: String, b: String): Boolean {
        val oa = origin(a) ?: return false
        return oa == origin(b)
    }

    private fun origin(url: String): Triple<String, String, Int>? {
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = u.scheme?.lowercase() ?: return null
        val h = UrlHost.raw(url) ?: return null
        val port = u.port.takeIf { it >= 0 } ?: portOf(u.rawAuthority) ?: when (scheme) { "http" -> 80; "https" -> 443; else -> -1 }
        return Triple(scheme, h, port)
    }

    private fun portOf(authority: String?): Int? =
        authority?.substringAfterLast('@')?.substringAfterLast(']')?.substringAfter(':', "")?.toIntOrNull()

    private fun validPackage(raw: String?): String? {
        val p = raw?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }?.trim() ?: return null
        return p.takeIf(PACKAGE_NAME_RE::matches)
    }

    /** Scheme name (lowercase); "example.com:8080" and "localhost:3000" without a scheme do not count. */
    private fun scheme(url: String): String? {
        val i = url.indexOf(':')
        if (i <= 0) return null
        val s = url.substring(0, i)
        if (!SCHEME_RE.matches(s) || !s.all { it.code < 128 }) return null
        val rest = url.substring(i + 1)
        val portLike = rest.isNotEmpty() && rest.takeWhile { it != '/' }.all(Char::isDigit) && rest.first().isDigit()
        if ('.' in s || (portLike && s.lowercase() !in NUMBER_SCHEMES)) return null
        return s.lowercase()
    }

    private fun queryParam(url: String, name: String): String? =
        url.substringBefore('#').substringAfter('?', "").split('&')
            .firstOrNull { it.startsWith("$name=") }?.removePrefix("$name=")?.takeIf { it.isNotBlank() }
}
