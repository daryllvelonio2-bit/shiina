package com.example.shiina.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the P132–P135 browser prefs: per-site
 * pace/mode JSON, host normalisation, label wording, and the ask-page
 * draft/paused/task wording. WebView/cookie behaviour is device-bound
 * and not exercised here.
 */
class BrowserSitePrefsTest {

    // ---- per-site JSON -------------------------------------------------------

    @Test
    fun siteJsonRoundTripsPaceAndMode() {
        val prefs = SitePrefs("example.com", pace = "Careful", desktopMode = false)
        val parsed = BrowserSitePrefs.parseSiteJson("example.com", BrowserSitePrefs.siteJson(prefs))
        assertEquals(prefs, parsed)
    }

    @Test
    fun parseSiteJsonDefaultsOnBlankAndBadInput() {
        assertEquals(SitePrefs("example.com"), BrowserSitePrefs.parseSiteJson("example.com", null))
        assertEquals(SitePrefs("example.com"), BrowserSitePrefs.parseSiteJson("example.com", ""))
        assertEquals(SitePrefs("example.com"), BrowserSitePrefs.parseSiteJson("example.com", "{not json"))
    }

    @Test
    fun siteJsonRoundTripsBlockAds() {
        // IMP-171: explicit off and explicit on both survive the round trip;
        // absent stays null (resolved on at read time).
        val off = SitePrefs("example.com", blockAds = false)
        assertEquals(off, BrowserSitePrefs.parseSiteJson("example.com", BrowserSitePrefs.siteJson(off)))
        val on = SitePrefs("example.com", blockAds = true)
        assertEquals(on, BrowserSitePrefs.parseSiteJson("example.com", BrowserSitePrefs.siteJson(on)))
        val absent = BrowserSitePrefs.parseSiteJson("example.com", """{"pace":"Fast"}""")
        assertNull(absent.blockAds)
        assertEquals("Fast", absent.pace)
    }

    @Test
    fun parseSiteJsonDropsUnknownPaceAndKeepsMode() {
        val parsed = BrowserSitePrefs.parseSiteJson("example.com", """{"pace":"Zoom","desktop":true}""")
        assertNull(parsed.pace)
        assertEquals(true, parsed.desktopMode)
        val parsed2 = BrowserSitePrefs.parseSiteJson("example.com", """{"pace":"careful"}""")
        assertEquals("Careful", parsed2.pace)
        assertNull(parsed2.desktopMode)
    }

    @Test
    fun normalizePaceLabelIsCaseInsensitive() {
        assertEquals("Fast", BrowserSitePrefs.normalizePaceLabel(" fast "))
        assertEquals("Standard", BrowserSitePrefs.normalizePaceLabel("STANDARD"))
        assertEquals("Careful", BrowserSitePrefs.normalizePaceLabel("Careful"))
        assertNull(BrowserSitePrefs.normalizePaceLabel("slow"))
        assertNull(BrowserSitePrefs.normalizePaceLabel(""))
        assertNull(BrowserSitePrefs.normalizePaceLabel(null))
    }

    // ---- host + labels ---------------------------------------------------------

    @Test
    fun hostOfNormalisesUrlsAndBareHosts() {
        assertEquals("example.com", BrowserSitePrefs.hostOf("https://www.example.com/path?q=1"))
        assertEquals("example.com", BrowserSitePrefs.hostOf("example.com/path"))
        assertEquals("sub.example.co.uk", BrowserSitePrefs.hostOf("https://sub.example.co.uk/x"))
        assertNull(BrowserSitePrefs.hostOf(""))
    }

    @Test
    fun siteJsonRoundTripsDarkenPages() {
        // IMP-052: explicit darken choice survives the round trip; absent
        // stays null (resolved: follow the app theme). Unknown keys ignored.
        val on = SitePrefs("example.com", darkenPages = true)
        assertEquals(on, BrowserSitePrefs.parseSiteJson("example.com", BrowserSitePrefs.siteJson(on)))
        val off = SitePrefs("example.com", darkenPages = false)
        assertEquals(off, BrowserSitePrefs.parseSiteJson("example.com", BrowserSitePrefs.siteJson(off)))
        val absent = BrowserSitePrefs.parseSiteJson("example.com", """{"pace":"Fast"}""")
        assertNull(absent.darkenPages)
        assertEquals("Fast", absent.pace)
        val parsed = BrowserSitePrefs.parseSiteJson("example.com", """{"darken":true,"pace":"Careful"}""")
        assertEquals(true, parsed.darkenPages)
        assertEquals("Careful", parsed.pace)
    }

    @Test
    fun darkenResolutionPrefersOverrideOverTheme() {
        // IMP-052 pure resolution: explicit per-site choice beats the theme.
        assertTrue(WebViewDarkening.resolve(override = true, isDark = false))
        assertTrue(WebViewDarkening.resolve(override = true, isDark = true))
        assertFalse(WebViewDarkening.resolve(override = false, isDark = true))
        assertFalse(WebViewDarkening.resolve(override = false, isDark = false))
        assertTrue(WebViewDarkening.resolve(override = null, isDark = true))
        assertFalse(WebViewDarkening.resolve(override = null, isDark = false))
    }

    @Test
    fun labelsNameTheResolution() {
        assertEquals("Careful", BrowserSitePrefs.paceLabel(SitePrefs("h", "Careful"), "Standard"))
        assertEquals(
            "Follows global (Standard)",
            BrowserSitePrefs.paceLabel(SitePrefs("h"), "Standard"),
        )
        assertEquals("Desktop", BrowserSitePrefs.modeLabel(SitePrefs("h")))
        assertEquals("Desktop", BrowserSitePrefs.modeLabel(SitePrefs("h", desktopMode = true)))
        assertEquals("Mobile", BrowserSitePrefs.modeLabel(SitePrefs("h", desktopMode = false)))
    }

    // ---- ask-about-this-page (P133) -------------------------------------------

    @Test
    fun askDraftAttachesPageAndQuestion() {
        assertEquals(
            "About this page: Example\nhttps://example.com/a\n\nWhat does this say?",
            AskPage.askDraft("Example", "https://example.com/a", "  What does this say?  "),
        )
        assertEquals("https://example.com/a\n\nQ?", AskPage.askDraft("", "https://example.com/a", "Q?"))
        assertEquals("Just a question", AskPage.askDraft("", "", "Just a question"))
        assertEquals("About this page: T", AskPage.askDraft("T", "", ""))
    }

    @Test
    fun askTaskAndPausedWording() {
        assertEquals("My Title", AskPage.taskLabel("My Title", "https://x.test"))
        assertEquals("https://x.test", AskPage.taskLabel("", "https://x.test"))
        assertEquals("Page", AskPage.taskLabel("", ""))
        assertTrue(AskPage.pausedText("My Title").contains("My Title"))
        assertTrue(AskPage.pausedText("").contains("this page"))
        assertFalse(AskPage.pausedText("T").contains("\n"))
    }
}
