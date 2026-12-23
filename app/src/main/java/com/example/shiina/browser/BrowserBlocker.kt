package com.example.shiina.browser

/**
 * IMP-171: focused built-in host blocker for common ad/tracker beacons.
 *
 * This is intentionally a small, auditable host list rather than a
 * general content-filter engine. Main-frame navigations are never blocked
 * here; only subresource requests whose host matches are refused.
 */
internal object BrowserBlocker {
    private val BLOCKED_SUFFIXES = listOf(
        "adservice.google.com",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adsystem.amazon.com",
        "adnxs.com",
        "criteo.com",
        "pubmatic.com",
        "rubiconproject.com",
        "scorecardresearch.com",
        "quantserve.com",
        "hotjar.com",
        "mouseflow.com",
        "smartlook.com",
        "fullstory.com",
        "segment.io",
        "segment.com",
        "mixpanel.com",
        "amplitude.com",
        "clarity.ms",
    )

    fun isBlockedHost(host: String?): Boolean {
        val normalized = host?.trim()?.trimEnd('.')?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
        if (normalized.isEmpty()) return false
        return BLOCKED_SUFFIXES.any { normalized == it || normalized.endsWith(".$it") }
    }

    fun isBlockedUrl(url: String?): Boolean {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return false
        return isBlockedHost(host)
    }
}
