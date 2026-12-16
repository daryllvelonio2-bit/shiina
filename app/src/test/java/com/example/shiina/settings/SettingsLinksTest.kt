package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-only tests: every case calls a pure member of SettingsLinks, so there is
 * no Android runtime and no device involved. The host Activity turns the
 * [LinkResult] into an intent; that wiring is deliberately not exercised here.
 */
class SettingsLinksTest {

    // ---------------------------------------------------------- isHttpUrl

    @Test
    fun isHttpUrlAcceptsHttpAndHttps() {
        assertTrue(SettingsLinks.isHttpUrl("https://github.com/daryllvelonio2-bit/shiina"))
        assertTrue(SettingsLinks.isHttpUrl("http://example.com"))
        assertTrue(SettingsLinks.isHttpUrl("  HTTPS://EXAMPLE.COM/path  "))
    }

    @Test
    fun isHttpUrlRejectsNonHttpSchemesAndBlankInput() {
        assertFalse(SettingsLinks.isHttpUrl(""))
        assertFalse(SettingsLinks.isHttpUrl("   "))
        assertFalse(SettingsLinks.isHttpUrl("mailto:someone@example.com"))
        assertFalse(SettingsLinks.isHttpUrl("ftp://example.com"))
        assertFalse(SettingsLinks.isHttpUrl("https://"))
        assertFalse(SettingsLinks.isHttpUrl("github.com/daryllvelonio2-bit/shiina"))
    }

    // ------------------------------------------------------------- mailto

    @Test
    fun mailtoEncodesSubject() {
        assertEquals(
            "mailto:daryllvelonio2@gmail.com?subject=Shiina+feedback",
            SettingsLinks.mailto("daryllvelonio2@gmail.com", "Shiina feedback"),
        )
    }

    @Test
    fun mailtoEncodesReservedCharacters() {
        // URLEncoder uses '+' for spaces and %XX for reserved characters.
        assertEquals(
            "mailto:a@example.com?subject=Bug+report+%26+ideas%3F",
            SettingsLinks.mailto("a@example.com", "Bug report & ideas?"),
        )
    }

    @Test
    fun mailtoWithEmptySubject() {
        assertEquals("mailto:a@example.com?subject=", SettingsLinks.mailto("a@example.com", ""))
    }

    // -------------------------------------------------------------- label

    @Test
    fun labelForOpenUrlIsTheUrl() {
        assertEquals(
            "https://github.com/daryllvelonio2-bit/shiina",
            SettingsLinks.label(LinkResult.OpenUrl("https://github.com/daryllvelonio2-bit/shiina")),
        )
    }

    @Test
    fun labelForSendEmailNamesTheRecipient() {
        assertEquals(
            "Email daryllvelonio2@gmail.com",
            SettingsLinks.label(LinkResult.SendEmail("daryllvelonio2@gmail.com", "Shiina feedback")),
        )
    }

    @Test
    fun labelForUnavailable() {
        assertEquals("Unavailable", SettingsLinks.label(LinkResult.Unavailable))
    }

    // ---------------------------------------------------- real link targets

    @Test
    fun linkResultsCarryTheRealTargets() {
        assertEquals(SettingsLinks.SOURCE_URL, (SettingsLinks.sourceCode() as LinkResult.OpenUrl).url)
        assertEquals(SettingsLinks.GUIDE_URL, (SettingsLinks.guide() as LinkResult.OpenUrl).url)
        assertEquals(SettingsLinks.RELEASES_URL, (SettingsLinks.releaseNotes() as LinkResult.OpenUrl).url)
        assertEquals(SettingsLinks.NIM_URL, (SettingsLinks.downloadSources() as LinkResult.OpenUrl).url)
        assertEquals(
            LinkResult.SendEmail("daryllvelonio2@gmail.com", "Shiina feedback"),
            SettingsLinks.sendFeedback(),
        )
    }

    @Test
    fun allOpenUrlTargetsAreHttpUrls() {
        val results = listOf(
            SettingsLinks.sourceCode(),
            SettingsLinks.guide(),
            SettingsLinks.releaseNotes(),
            SettingsLinks.downloadSources(),
        )
        results.forEach { result ->
            val url = (result as LinkResult.OpenUrl).url
            assertTrue(SettingsLinks.isHttpUrl(url))
        }
    }
}
