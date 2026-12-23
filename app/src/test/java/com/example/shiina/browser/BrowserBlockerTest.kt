package com.example.shiina.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
