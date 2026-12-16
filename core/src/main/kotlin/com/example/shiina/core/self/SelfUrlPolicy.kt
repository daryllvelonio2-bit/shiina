package com.example.shiina.core.self

/**
 * URLs the user browser may open on request: http/https only, no embedded credentials, bounded length.
 * Core does not reference the web capability (dependency direction: capability -> core), so only basic checks happen here;
 * the App-side [com.example.shiina.core.self.SelfPort] implementation re-checks through the browser's own WebUrlPolicy when opening.
 */
object SelfUrlPolicy {
    const val MAX_URL = 2048

    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")

    /** Null means allowed; otherwise the reason, for the model. */
    fun check(url: String): String? {
        val u = url.trim()
        if (u.length > MAX_URL) return "the URL is longer than $MAX_URL characters"
        if (u.isEmpty()) return "the URL is empty"
        if (u.any { it.isWhitespace() || it.isISOControl() }) return "the URL must not contain spaces or control characters"
        val scheme = SCHEME.find(u)?.groupValues?.get(1)?.lowercase()
            ?: return "the URL must start with http:// or https://"
        if (scheme != "http" && scheme != "https") return "only http/https URLs can be opened, not $scheme:"
        val authority = u.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return "the URL has no domain"
        if ('@' in authority) return "URLs with a username or password are not allowed"
        return null
    }

    /** Hostname (lowercased, leading www. stripped); null when unparseable. */
    fun host(url: String): String? = runCatching {
        val authority = url.trim().substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || '@' in authority) return@runCatching null
        val h = if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')
        h.trim().trimEnd('.').lowercase().removePrefix("www.").takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** A user-supplied hostname or URL -> hostname. */
    fun hostOf(input: String): String? {
        val s = input.trim()
        return host(if ("://" in s) s else "https://$s")
    }
}
