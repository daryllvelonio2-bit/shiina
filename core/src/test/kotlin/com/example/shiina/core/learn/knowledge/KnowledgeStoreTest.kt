package com.example.shiina.core.learn.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

private fun entry(
    name: String, display: String = name, pkgs: List<String> = emptyList(), domains: List<String> = emptyList(),
    aliases: List<String> = emptyList(), body: String? = "Body $name", surface: Surface = Surface.Android,
) = KnowledgeEntry(name, display, surface, pkgs, domains, aliases, null, "", body)

class KnowledgeStoreTest {
    private val bundled by lazy { KnowledgeStore.loadBundled() }

    @Test fun byPackageFindsWechat() {
        val e = KnowledgeStore(bundled).byPackage("com.tencent.mm")
        assertNotNull(e); assertEquals("WeChat", e!!.display)
        assertTrue(e.body!!.contains("contacts"))
    }

    @Test fun userNotesAppendedAndLabelled() {
        val store = KnowledgeStore(bundled, mapOf("wechat" to "my extra notes", "zhihu.com" to "web notes"))
        val body = store.byPackage("com.tencent.mm")!!.body!!
        assertTrue(body.startsWith("## What it is"))
        assertTrue(body.endsWith("${KnowledgeStore.NOTES_HEADER}\nmy extra notes"))
        assertTrue(store.byDomain("www.zhihu.com")!!.body!!.endsWith("web notes"))
        // an entry without a body can still carry the user's supplement alone
        val bare = KnowledgeStore(listOf(entry("a", pkgs = listOf("p.a"), body = null)), mapOf("a" to "x"))
        assertEquals("${KnowledgeStore.NOTES_HEADER}\nx", bare.byPackage("p.a")!!.body)
    }

    @Test fun trialComesOnlyFromLearnedDraft() {
        val bundledA = listOf(entry("a", pkgs = listOf("p.a")))
        assertTrue(!KnowledgeStore(bundledA).byPackage("p.a")!!.trial)
        val trial = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- draft", trial = true))).byPackage("p.a")!!
        assertTrue(trial.trial)
        assertTrue(trial.body!!.contains("- draft") && trial.body!!.contains("on trial"))
        val verified = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- verified addition", trial = false))).byPackage("p.a")!!
        assertTrue(!verified.trial && verified.body!!.contains("- verified addition"))
        // drafting a self-learned note looks at the built-in body itself, without the supplements
        assertEquals(KnowledgeStore(bundledA).byPackage("p.a")!!.body, KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- x", true))).builtIn("a"))
    }

    @Test fun loadNotesReadsAppsAndSites() {
        val dir = Files.createTempDirectory("personal").toFile()
        java.io.File(dir, "apps/wechat").mkdirs(); java.io.File(dir, "apps/wechat/NOTES.md").writeText("  check pinning first in group chats \n")
        java.io.File(dir, "sites/zhihu.com").mkdirs(); java.io.File(dir, "sites/zhihu.com/NOTES.md").writeText("sign in with the QR code")
        java.io.File(dir, "apps/empty").mkdirs(); java.io.File(dir, "apps/empty/NOTES.md").writeText(" ")
        java.io.File(dir, "apps/none").mkdirs()
        assertEquals(mapOf("wechat" to "check pinning first in group chats", "zhihu.com" to "sign in with the QR code"), KnowledgeStore.loadNotes(dir))
        assertTrue(KnowledgeStore.loadNotes(java.io.File(dir, "missing")).isEmpty())
    }

    @Test fun matchTaskByAlias() {
        val hit = KnowledgeStore(bundled).matchTask("send Xiao Wang a message on weixin")
        assertEquals("wechat", hit.first().name)
    }

    @Test fun matchTaskUsesWordBoundariesForAscii() {
        assertTrue(KnowledgeStore(listOf(entry("mm", aliases = listOf("mm")))).matchTask("run command now").isEmpty())
    }

    @Test fun matchTaskByDomainAndBodyFirst() {
        val store = KnowledgeStore(listOf(
            entry("stub", "Some Site", domains = listOf("example.com"), body = null, surface = Surface.Web),
            entry("full", "Some Site", domains = listOf("example.com"), surface = Surface.Web),
        ))
        assertEquals(listOf("full", "stub"), store.matchTask("open https://www.example.com/a", 5).map { it.name })
    }

    @Test fun packageForDisplayName() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.xingin.xhs", store.packageFor("Xiaohongshu"))
        assertEquals("com.tencent.mm", store.packageFor("WeChat"))
        assertNull(store.packageFor("an app that does not exist"))
    }

    @Test fun appWithoutHandwrittenProfileUsesSkillBody() {
        val e = KnowledgeStore(bundled).byPackage("com.taobao.idlefish")
        assertNotNull(e); assertTrue(e!!.body!!.contains("second-hand"))
    }

    @Test fun handwrittenProfileBodyComesFirst() {
        val body = KnowledgeStore(bundled).byPackage("com.tencent.mm")!!.body!!
        assertTrue(body.startsWith("## What it is"))
        assertTrue(body.contains("## Interface"))
    }

    @Test fun appAndSiteAreCrossLinked() {
        val store = KnowledgeStore(bundled)
        val app = store.byPackage("com.zhihu.android")!!
        val site = store.byDomain("www.zhihu.com")!!
        assertEquals(Surface.Android, app.surface); assertEquals(listOf("zhihu.com"), app.related)
        assertEquals(Surface.Web, site.surface); assertEquals(listOf("zhihu"), site.related)
        assertEquals("zhihu", site.service)
        // one service is described only once at the start of a task
        assertEquals(1, store.matchTask("look at today's trending list on Zhihu", 5).count { it.service == "zhihu" })
    }

    @Test fun profileMergesStubAliases() {
        val e = KnowledgeStore(bundled).byPackage("com.xingin.xhs")!!
        assertNotNull(e.body); assertTrue("xhs" in e.aliases); assertEquals("android", e.surface.name.lowercase())
    }

    @Test fun genericAndNumericAliasesDoNotOverMatch() {
        val store = KnowledgeStore(bundled)
        assertTrue(store.matchTask("change the settings in this game", 5).none { it.name == "android-settings" })
        assertTrue(store.matchTask("pay 58 yuan", 5).none { it.name == "58.com" })
        assertEquals("xiaohongshu", store.matchTask("open Xiaohongshu").first().name)
        assertTrue(store.matchTask("open Settings and report the Android version number", 5).any { it.name == "android-settings" })
    }

    @Test fun brandWordFollowedByAnotherAppNameDoesNotPickTheBrandsShopDoc() {
        val store = KnowledgeStore(bundled + listOf(
            entry("mi.com", "Mi Store", domains = listOf("mi.com"), aliases = listOf("Mi Store", "Mi official site", "Mi"), surface = Surface.Web),
            entry("market", "App Store", pkgs = listOf("com.example.market"), aliases = listOf("App Store")),
        ))
        val goal = "open Mi App Store, search for Bilibili and tell me the rating"
        // the brand word is followed by another App's name (App Store), so it means that App, not the brand's own store
        assertTrue(store.matchTask(goal, 5).none { it.name == "mi.com" })
        assertTrue(store.matchTask(goal, 5, installed = listOf("com.example.market" to "App Store")).none { it.name == "mi.com" })
        // naming the store directly still matches as usual
        assertTrue(store.matchTask("how much is a band on Mi Store", 5).any { it.name == "mi.com" })
        assertTrue(store.matchTask("how much is a Mi phone", 5).any { it.name == "mi.com" })
    }

    @Test fun installedLabelsAlsoCountAsAnotherAppName() {
        val store = KnowledgeStore(listOf(entry("brand", "Brand Store", aliases = listOf("Brand"), surface = Surface.Web)))
        assertTrue(store.matchTask("open Brand Fun Park and take a look", 5).isNotEmpty())
        assertTrue(store.matchTask("open Brand Fun Park and take a look", 5, installed = listOf("com.brand.fun" to "Fun Park")).isEmpty())
    }

    @Test fun installedAppsDocsComeFirst() {
        val store = KnowledgeStore(listOf(
            entry("a", "Alpha", pkgs = listOf("p.a"), aliases = listOf("Shopping Helper Alpha")),
            entry("b", "Beta Beta", pkgs = listOf("p.b"), aliases = listOf("Beta Beta")),
        ))
        val text = "compare prices between Beta Beta and Shopping Helper Alpha"
        assertEquals("a", store.matchTask(text, 1).single().name) // the longer matched term wins
        assertEquals("b", store.matchTask(text, 1, installed = listOf("p.b" to "Beta Beta")).single().name)
    }

    @Test fun linksComeFromTheIndex() {
        val loader = fixtureLoader(mapOf(appMd("demo", listOf("com.example.app"),
            extra = "links: [\"Scan | someapp://scan\", \"Campaign page | https://m.example.com/a | com.example.app\"]\n")))
        val e = KnowledgeStore(KnowledgeStore.loadBundled(loader)).byPackage("com.example.app")!!
        assertEquals(listOf(Link("Scan", "someapp://scan"), Link("Campaign page", "https://m.example.com/a", "com.example.app")), e.links)
        assertEquals("Body demo", e.body)
    }

    @Test fun bundledProfilesKeepTheirLinks() {
        // after the built-in profiles and the skill index are merged, the links in the profiles are not lost (entries without links have an empty list)
        bundled.forEach { e -> e.links.forEach { assertNull(com.example.shiina.core.tool.LinkPolicy.check(null, it.uri, it.packageName)) } }
    }

    @Test fun domainMatchesRespectWordBoundaries() {
        val x = KnowledgeStore(listOf(entry("x", domains = listOf("x.com"))))
        assertTrue(x.matchTask("open https://x.com/home").any { it.name == "x" })
        assertTrue(x.matchTask("compare xx.com and xxx.com").none { it.name == "x" })
        val zhihu = KnowledgeStore(listOf(entry("zhihu", domains = listOf("zhihu.com"))))
        assertTrue(zhihu.matchTask("look at nzhihu.com").none { it.name == "zhihu" })
        assertTrue(zhihu.matchTask("open https://www.zhihu.com/question/1").any { it.name == "zhihu" })
    }
}
