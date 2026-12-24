package com.example.shiina.browser

/**
 * IMP-171: focused built-in host blocker for common ad/tracker beacons.
 *
 * This is intentionally a small, auditable host list rather than a
 * general content-filter engine. Main-frame navigations are never blocked
 * here; only subresource requests whose host matches are refused.
 *
 * Per-site toggle (IMP-171): blocking is ON by default for every host;
 * a site whose [SitePrefs.blockAds] is false is never blocked. The
 * toggle lives in Site Settings (BrowserStart) and is read through
 * [BrowserSitePrefs.isAdBlockingEnabled] at intercept time, so turning
 * it off takes effect on the next subresource without a reload.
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

    /**
     * IMP-171 per-site gate: should [pageHost]'s subresources be blocked
     * when the request host matched the list? Pure, so the toggle policy
     * (explicit false = off, anything else = on) is JVM-testable without
     * SharedPreferences. [pageHost] null (unknown page) blocks — the
     * default-on posture for a page we cannot identify.
     */
    fun shouldBlock(pageHost: String?, enabledForHost: (String) -> Boolean): Boolean {
        if (pageHost.isNullOrBlank()) return true
        return enabledForHost(pageHost)
    }

    /** Normalized host of [url], or null when unparseable. */
    fun hostOf(url: String?): String? =
        runCatching { java.net.URI(url).host }.getOrNull()
            ?.trim()?.trimEnd('.')?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.takeIf { it.isNotEmpty() }

    /**
     * IMP-171: one-line Site Settings summary for the blocker toggle.
     * Pure so the off-state wording is JVM-testable. When blocking is
     * off the stale session count must not be shown as if it were
     * current — the count only describes this session (it resets on
     * process start) and no new requests are being blocked.
     */
    fun blockedSummary(enabled: Boolean, blockedCount: Int): String = when {
        !enabled -> "Off for this site — known ad/tracker hosts load normally."
        blockedCount > 0 -> "On for this site. $blockedCount request(s) blocked this session."
        else -> "On for this site — known ad/tracker hosts are refused before they load."
    }
}
