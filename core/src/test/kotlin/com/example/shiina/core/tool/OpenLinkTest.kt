package com.example.shiina.core.tool

import com.example.shiina.core.safety.gate.IrreversibleDetector
import com.example.shiina.core.safety.gate.needsCheck
import com.example.shiina.core.learn.knowledge.Link
import com.example.shiina.core.learn.knowledge.KnowledgeEntry
import com.example.shiina.core.learn.knowledge.Surface
import com.example.shiina.core.model.Part
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

private class LinkScreen(
    var result: ActionResult = ActionResult.Ok(),
    var elements: List<String> = listOf("WLAN"),
    private val inner: FakeScreen = FakeScreen(),
) : ScreenPort by inner {
    val opened = mutableListOf<Triple<String?, String?, String?>>()
    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult {
        opened += Triple(action, uri, packageName); return result
    }
    private fun snap() = ScreenSnapshot("l1", "com.android.settings",
        elements.mapIndexed { i, n -> UiElement("@e${i + 1}", "text", n, 10, 10 + i * 50, listOf(0, i * 20, 999, i * 20 + 10), null, false, false, false) }, 1080, 2400)
    override suspend fun snapshot() = snap()
    override suspend fun peek() = snap()
}

class OpenLinkTest {
    private fun call(args: String) = Part.ToolCall("c1", "phone_open_link", args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private val listed = listOf(
        Link("Offers page", "https://example.com/a", "com.example.app"), Link("Page", "someapp://page/1"), Link("Order", "someapp://order/1"),
    )
    private fun d(s: ScreenPort) = toolDispatcher(s, deepLinks = true).also { it.allowLinks(listed) }

    @Test fun rejectsBlockedSchemes() = runTest {
        val s = LinkScreen()
        for (u in listOf("intent://x#Intent;end", "file:///sdcard/a", "content://media/1", "javascript:alert(1)")) {
            val r = d(s).execute(call("""{"uri":"$u","package":"com.x.y"}"""))
            assertEquals(u, "invalid_link", r.content.s("error"))
            assertFalse(r.content["ok"]!!.jsonPrimitive.boolean)
            assertTrue(r.content.containsKey("message")); assertTrue(r.content.containsKey("recoverable"))
        }
        assertTrue(s.opened.isEmpty())
    }

    // IMP-160: communication schemes a model link must never trigger are
    // refused; mailto/geo (no call or message initiated) still pass.
    @Test fun communicationLinksPassPolicy() {
        for (u in listOf("mailto:a@b.c", "geo:0,0")) {
            assertNull(u, LinkPolicy.check(null, u, null))
        }
        for (u in listOf("tel:10086", "sms:10086", "smsto:10086", "mms:10086", "sip:a@b.c")) {
            assertNotNull(u, LinkPolicy.check(null, u, null))
        }
    }

    @Test fun httpRequiresPackage() = runTest {
        val s = LinkScreen()
        assertEquals("invalid_link", d(s).execute(call("""{"uri":"https://example.com/a"}""")).content.s("error"))
        assertEquals("invalid_link", d(s).execute(call("""{"uri":"http://example.com/a"}""")).content.s("error"))
        assertTrue(s.opened.isEmpty())
        val r = d(s).execute(call("""{"uri":"https://example.com/a","package":"com.example.app"}"""))
        assertTrue(r.content.toString(), r.content["ok"]!!.jsonPrimitive.boolean)
        assertEquals(listOf(Triple(null, "https://example.com/a", "com.example.app")), s.opened)
    }

    @Test fun webLinkOnTheAppsOwnSiteOpensWithThatApp() = runTest {
        val s = LinkScreen()
        val e = KnowledgeEntry("yt", "YT", Surface.Android, listOf("com.yt"), emptyList(), emptyList(), null, "", "Body", webDomains = listOf("yt.com"))
        val dd = toolDispatcher(s, deepLinks = true).also { it.allowLinks(e) }
        for (u in listOf("https://yt.com/results?q=cats", "https://www.yt.com/watch?v=1", "http://m.yt.com/")) {
            val r = dd.execute(call("""{"uri":"$u","package":"com.yt"}"""))
            assertTrue(u + r.content, r.content["ok"]!!.jsonPrimitive.boolean)
        }
        assertEquals(3, s.opened.size)
        // Other packages, other sites, an impersonating host, a username or port, a non-web scheme: none pass
        for ((u, p) in listOf(
            "https://yt.com/a" to "com.other", "https://example.com/a" to "com.yt", "https://yt.com.evil.io/a" to "com.yt",
            "https://evilyt.com/a" to "com.yt", "https://a@yt.com/a" to "com.yt", "https://yt.com:8443/a" to "com.yt", "ytapp://yt.com/a" to "com.yt",
        )) assertEquals(u, "invalid_link", dd.execute(call("""{"uri":"$u","package":"$p"}""")).content.s("error"))
        assertEquals(3, s.opened.size)
        assertTrue(dd.linkAllowed(null, "https://yt.com/x", "com.yt"))
        assertFalse(dd.linkAllowed(null, "https://yt.com/x", null))
    }

    @Test fun unresolvedWebLinkReportsSoTheModelFallsBackToTheApp() = runTest {
        val s = LinkScreen(result = ActionResult.Failed("link_unresolved"))
        val e = KnowledgeEntry("yt", "YT", Surface.Android, listOf("com.yt"), emptyList(), emptyList(), null, "", "Body", webDomains = listOf("yt.com"))
        val r = toolDispatcher(s, deepLinks = true).also { it.allowLinks(e) }.execute(call("""{"uri":"https://yt.com/x","package":"com.yt"}"""))
        assertEquals("link_unresolved", r.content.s("error"))
    }

    @Test fun unknownSettingsActionRejected() = runTest {
        val s = LinkScreen()
        for (a in listOf("android.intent.action.CALL", "android.intent.action.VIEW", "com.vendor.settings.PAGE", "android.settings.")) {
            assertEquals(a, "invalid_link", d(s).execute(call("""{"action":"$a"}""")).content.s("error"))
        }
        assertTrue(s.opened.isEmpty())
        val r = d(s).execute(call("""{"action":"android.settings.WIFI_SETTINGS"}"""))
        assertTrue(r.content.toString(), r.content["ok"]!!.jsonPrimitive.boolean)
        assertEquals("com.android.settings", r.content.s("currentApp"))
        assertEquals(listOf(Triple("android.settings.WIFI_SETTINGS", null, null)), s.opened)
    }

    @Test fun anyAndroidSettingsActionPassesPolicy() {
        for (a in LinkPolicy.SETTINGS_ACTIONS) {
            val uri = if (a == LinkPolicy.APP_DETAILS) "package:com.x.y" else null
            assertNull(a, LinkPolicy.check(a, uri, null))
        }
        // Settings pages not in the examples, and a package: settings page of some app, open too
        assertNull(LinkPolicy.check("android.settings.APP_NOTIFICATION_SETTINGS", null, null))
        // IMP-160: accessibility and unknown-sources pages are refused to model links.
        assertNotNull(LinkPolicy.check("android.settings.ACCESSIBILITY_SETTINGS", null, null))
        assertNotNull(LinkPolicy.check("android.settings.MANAGE_UNKNOWN_APP_SOURCES", "package:com.x.y", null))
    }

    @Test fun appDetailsNeedsPackageUri() = runTest {
        val s = LinkScreen()
        val a = "android.settings.APPLICATION_DETAILS_SETTINGS"
        assertEquals("invalid_link", d(s).execute(call("""{"action":"$a"}""")).content.s("error"))
        assertEquals("invalid_link", d(s).execute(call("""{"action":"$a","uri":"https://x.com"}""")).content.s("error"))
        assertEquals("invalid_link", d(s).execute(call("""{"action":"$a","uri":"package:not a package"}""")).content.s("error"))
        // The settings page carries only the package: data
        assertEquals("invalid_link", d(s).execute(call("""{"action":"android.settings.WIFI_SETTINGS","uri":"https://x.com"}""")).content.s("error"))
        assertTrue(s.opened.isEmpty())
        val r = d(s).execute(call("""{"action":"$a","uri":"package:com.x.y"}"""))
        assertTrue(r.content.toString(), r.content["ok"]!!.jsonPrimitive.boolean)
    }

    @Test fun needsUriOrAction() = runTest {
        assertEquals("invalid_link", d(LinkScreen()).execute(call("{}")).content.s("error"))
    }

    @Test fun unresolvedMapsToLinkUnresolved() = runTest {
        val s = LinkScreen(ActionResult.Failed("link_unresolved"))
        val r = d(s).execute(call("""{"uri":"someapp://page/1"}"""))
        assertEquals("link_unresolved", r.content.s("error"))
        assertTrue(r.content["recoverable"]!!.jsonPrimitive.boolean)
        assertTrue(r.content.s("message").contains("phone_launch_app"))
        s.result = ActionResult.Failed("app_in_use_by_user")
        assertEquals("app_in_use_by_user", d(s).execute(call("""{"uri":"someapp://page/1"}""")).content.s("error"))
        s.result = ActionResult.Failed("invalid_link")
        assertEquals("invalid_link", d(s).execute(call("""{"uri":"someapp://page/1"}""")).content.s("error"))
    }

    @Test fun portWithoutLinksIsUnsupported() = runTest {
        val r = toolDispatcher(FakeScreen(), deepLinks = true).execute(call("""{"action":"android.settings.SETTINGS"}"""))
        assertEquals("unsupported", r.content.s("error"))
    }

    @Test fun hiddenWhenFlagOff() = runTest {
        val s = LinkScreen()
        val off = toolDispatcher(s)
        assertTrue(off.definitions().none { it.name == "phone_open_link" })
        assertEquals("unknown_tool", off.execute(call("""{"action":"android.settings.SETTINGS"}""")).content.s("error"))
        assertTrue(s.opened.isEmpty())
        val spec = d(s).definitions().single { it.name == "phone_open_link" }
        assertTrue(spec.description.contains("android.settings.WIFI_SETTINGS"))
    }

    @Test fun paymentLinksPassPolicy() {
        for (u in listOf("someapp://pay?order=1", "someapp://cashier/index", "https://m.example.com/checkout?id=1", "someapp://wallet/transfer", "someapp://pay-cn",
            "someapp://wxpay/x", "otherpays://platform/1", "someapp://order/%E6%94%AF%E4%BB%98")) {
            assertNull(u, LinkPolicy.check(null, u, "com.example.app"))
        }
        assertNull(LinkPolicy.check(null, "someapp://display/playlist", null))
    }

    @Test fun landingOnPaymentPageDoesNotRequestTakeover() = runTest {
        val s = LinkScreen(elements = listOf("Confirm payment", "¥ 25.00", "Pay now"))
        val r = d(s).execute(call("""{"uri":"someapp://order/1"}"""))
        assertTrue(r.content["ok"]!!.jsonPrimitive.boolean)
        assertTrue(r.content["paymentPage"]!!.jsonPrimitive.boolean)
        assertFalse(r.content.toString().contains("hand_to_user"))
    }

    @Test fun onlyListedLinksOpen() = runTest {
        val s = LinkScreen()
        val r = d(s).execute(call("""{"uri":"someapp://other/2"}"""))
        assertEquals("invalid_link", r.content.s("error"))
        assertTrue(r.content.s("message").contains("reference notes"))
        // The package must match the listed one too
        assertEquals("invalid_link", d(s).execute(call("""{"uri":"https://example.com/a","package":"com.other.app"}""")).content.s("error"))
        assertEquals("invalid_link", d(s).execute(call("""{"uri":"someapp://page/1","package":"com.other.app"}""")).content.s("error"))
        assertEquals("invalid_link", toolDispatcher(s, deepLinks = true).execute(call("""{"uri":"someapp://page/1"}""")).content.s("error"))
        assertTrue(s.opened.isEmpty())
        assertTrue(d(s).execute(call("""{"uri":"someapp://page/1"}""")).content["ok"]!!.jsonPrimitive.boolean)
        // Settings pages do not need to be listed
        assertTrue(toolDispatcher(s, deepLinks = true).execute(call("""{"action":"android.settings.SETTINGS"}""")).content["ok"]!!.jsonPrimitive.boolean)
    }

    @Test fun countsAsWriteButNotIrreversible() {
        val args = JsonObject(emptyMap())
        assertTrue(isWritingTool("phone_open_link", args))
        assertFalse(IrreversibleDetector.needsCheck("phone_open_link", args))
    }
}
