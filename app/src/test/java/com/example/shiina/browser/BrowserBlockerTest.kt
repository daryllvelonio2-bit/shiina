package com.example.shiina.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-171 JVM tests for the pure host-blocker policy: suffix matching,
 * the per-site gate (explicit off = pass through, unknown page = on),
 * and host normalization. Context-bound persistence is covered by
 * BrowserSitePrefs JSON tests.
 */
class BrowserBlockerTest {

    @Test
    fun knownTrackerHostsAreBlockedIncludingSubdomains() {
        assertTrue(BrowserBlocker.isBlockedHost("doubleclick.net"))
        assertTrue(BrowserBlocker.isBlockedHost("ads.doubleclick.net"))
        assertTrue(BrowserBlocker.isBlockedHost("stats.adservice.google.com"))
        assertTrue(BrowserBlocker.isBlockedHost("clarity.ms"))
    }

    @Test
    fun normalAndLookalikeHostsAreNotBlocked() {
        assertFalse(BrowserBlocker.isBlockedHost("example.com"))
        assertFalse(BrowserBlocker.isBlockedHost("notdoubleclick.net"))
        assertFalse(BrowserBlocker.isBlockedHost("doubleclick.net.example.com"))
        assertFalse(BrowserBlocker.isBlockedHost(null))
        assertFalse(BrowserBlocker.isBlockedHost(""))
    }

    @Test
    fun hostMatchingIsCaseAndDotInsensitive() {
        assertTrue(BrowserBlocker.isBlockedHost("DOUBLECLICK.NET."))
        assertEquals("example.com", BrowserBlocker.hostOf("https://EXAMPLE.com./path"))
    }

    @Test
    fun blockedUrlUsesTheSamePolicy() {
        assertTrue(BrowserBlocker.isBlockedUrl("https://www.googlesyndication.com/ads.js"))
        assertFalse(BrowserBlocker.isBlockedUrl("https://news.example.com/story"))
        assertFalse(BrowserBlocker.isBlockedUrl("not a url"))
        assertFalse(BrowserBlocker.isBlockedUrl(null))
    }

    @Test
    fun perSiteGateHonoursTheToggleAndDefaultsOn() {
        // Explicit off for the page host: never block.
        assertFalse(BrowserBlocker.shouldBlock("example.com") { false })
        // Explicit on: block.
        assertTrue(BrowserBlocker.shouldBlock("example.com") { true })
        // Unknown page host: default-on posture.
        assertTrue(BrowserBlocker.shouldBlock(null) { false })
        assertTrue(BrowserBlocker.shouldBlock("") { false })
    }

    @Test
    fun blockedSummaryReflectsTheToggleNotJustTheCount() {
        // Off: the stale session count must not be presented as current.
        assertTrue(BrowserBlocker.blockedSummary(false, 12).startsWith("Off for this site"))
        assertTrue(BrowserBlocker.blockedSummary(false, 0).startsWith("Off for this site"))
        // On with blocks this session: honest count wording.
        assertEquals(
            "On for this site. 3 request(s) blocked this session.",
            BrowserBlocker.blockedSummary(true, 3),
        )
        // On, nothing blocked yet: generic refused-before-load wording.
        assertEquals(
            "On for this site — known ad/tracker hosts are refused before they load.",
            BrowserBlocker.blockedSummary(true, 0),
        )
    }

    @Test
    fun downloadProgressFractionIsNullUntilTheTotalIsKnown() {
        // IMP-171: determinate bar only once Content-Length/Range gives a
        // total; the fraction clamps to 0..1 (a restarted/over-resumed
        // byte count must not overflow the bar).
        val rec = DownloadRecord(
            url = "https://example.com/big.iso", fileName = "big.iso",
            mime = null, path = "/tmp/big.iso",
        )
        assertNull(rec.progressFraction())
        rec.totalBytes = 200L
        rec.bytes = 50L
        assertEquals(0.25f, rec.progressFraction() ?: -1f, 0.0001f)
        rec.bytes = 999L
        assertEquals(1f, rec.progressFraction() ?: -1f, 0.0001f)
    }
}
