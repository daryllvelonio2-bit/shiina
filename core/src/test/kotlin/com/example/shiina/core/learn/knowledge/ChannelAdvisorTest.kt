package com.example.shiina.core.learn.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

fun entry(name: String, display: String = name, packages: List<String> = emptyList(), domains: List<String> = emptyList(), body: String? = "Body of $name") =
    KnowledgeEntry(name, display, Surface.Android, packages, domains, emptyList(), null, "", body)

class ChannelAdvisorTest {
    private val xhs = entry("xhs", "Xiaohongshu", listOf("com.xingin.xhs"), listOf("www.xiaohongshu.com"))
    private val skills = testCatalog(appMd("xhs", listOf("com.xingin.xhs"), sites = listOf("xiaohongshu.com")), siteMd("xiaohongshu.com", apps = listOf("xhs")))

    @Test fun bothRoutesListed() {
        assertEquals(
            "Available channels: Xiaohongshu — app: installed (com.xingin.xhs), known way to do it in the app; web: xiaohongshu.com, known way to do it on the web",
            ChannelAdvisor.line(listOf(xhs), skills, ChannelFacts(setOf("com.xingin.xhs"), emptySet(), true)),
        )
        // With no web method, only the domain is given
        assertEquals(
            "Available channels: Xiaohongshu — app: installed (com.xingin.xhs); web: xiaohongshu.com",
            ChannelAdvisor.line(listOf(xhs), testCatalog(), ChannelFacts(setOf("com.xingin.xhs"), emptySet(), true)),
        )
    }

    @Test fun appEntryBringsItsLinkedSite() {
        // An app entry carries only the package name and its linked site is the main domain; a separate site entry joins the same service
        val app = entry("xhs", "Xiaohongshu", listOf("com.xingin.xhs")).copy(related = listOf("xiaohongshu.com"))
        val site = entry("xiaohongshu.com", "Xiaohongshu", domains = listOf("xiaohongshu.com")).copy(surface = Surface.Web, related = listOf("xhs"))
        assertEquals(
            "Available channels: Xiaohongshu — app: installed (com.xingin.xhs), known way to do it in the app; web: xiaohongshu.com, known way to do it on the web",
            ChannelAdvisor.line(listOf(app, site), skills, ChannelFacts(setOf("com.xingin.xhs"), emptySet(), true)),
        )
        assertEquals("Available channels: Xiaohongshu — web: xiaohongshu.com, known way to do it on the web",
            ChannelAdvisor.line(listOf(site.copy(related = emptyList())), skills, ChannelFacts(emptySet(), emptySet(), true)))
    }

    @Test fun notInstalledSaysSo() {
        val l = ChannelAdvisor.line(listOf(xhs), skills, ChannelFacts(emptySet(), emptySet(), true))!!
        assertTrue(l, "app: not installed" in l)
        assertFalse(l, "app: installed" in l)
    }

    @Test fun webUnavailableOmitsWeb() {
        assertEquals("Available channels: Xiaohongshu — app: installed (com.xingin.xhs), known way to do it in the app",
            ChannelAdvisor.line(listOf(xhs), skills, ChannelFacts(setOf("com.xingin.xhs"), emptySet(), false)))
        // A web-only entry has nothing to say when the browser is unavailable
        assertNull(ChannelAdvisor.line(listOf(entry("web", domains = listOf("example.com"))), skills, ChannelFacts(emptySet(), emptySet(), false)))
    }

    @Test fun loggedInMarked() {
        val l = ChannelAdvisor.line(listOf(xhs), skills, ChannelFacts(emptySet(), setOf("m.xiaohongshu.com"), true))!!
        assertTrue(l, l.endsWith("web: xiaohongshu.com, known way to do it on the web, signed in within Shiina (m.xiaohongshu.com)"))
        val other = ChannelAdvisor.line(listOf(xhs), skills, ChannelFacts(emptySet(), setOf("example.com"), true))!!
        assertFalse(other, "signed in" in other)
    }

    @Test fun challengedMarked() {
        val l = ChannelAdvisor.line(listOf(xhs), skills, ChannelFacts(emptySet(), emptySet(), true, challengedSites = setOf("www.xiaohongshu.com")))!!
        assertTrue(l, l.endsWith("web: xiaohongshu.com, known way to do it on the web, recently hit a verification or block here (www.xiaohongshu.com); the user can clear this site's data in settings"))
        val other = ChannelAdvisor.line(listOf(xhs), skills, ChannelFacts(emptySet(), emptySet(), true, challengedSites = setOf("example.com")))!!
        assertFalse(other, "block" in other)
    }

    @Test fun cappedToFirstChannels() {
        val many = (1..6).map { entry("s$it", "Site $it", domains = listOf("s$it.example.com")) }
        val l = ChannelAdvisor.line(many, skills, ChannelFacts(emptySet(), emptySet(), true))!!
        assertEquals(3, l.split(" | ").size)
        assertTrue(l, l.startsWith("Available channels: Site 1 — ")); assertFalse(l, "Site 4" in l)
    }

    @Test fun noEntriesNoLine() {
        assertNull(ChannelAdvisor.line(emptyList(), skills, ChannelFacts(emptySet(), emptySet(), true)))
        assertNull(ChannelAdvisor.line(listOf(entry("bare")), skills, ChannelFacts(emptySet(), emptySet(), true)))
    }
}
