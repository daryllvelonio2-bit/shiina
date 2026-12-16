package com.example.shiina.core.screen.vision

import com.example.shiina.core.screen.uistate.ScreenFamily
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

internal val FRAME_A: ByteArray = JvmTestImageOps.encode(100, 200) { x, _ -> if (x < 50) 30 else 200 }
internal val FRAME_B: ByteArray = JvmTestImageOps.encode(100, 200) { _, y -> if (y < 100) 30 else 200 }
internal val BLACK: ByteArray = JvmTestImageOps.encode(100, 200) { _, _ -> 0 }

internal fun uiEl(ref: String, name: String, bounds: List<Int>, res: String? = null) =
    UiElement(ref, "button", name, 0, 0, bounds, res, true, false, false)

/** Screenshots are served from [shots] in order, then the last one forever; [peek] returns [elements]. */
internal class LocScreen(
    var elements: List<UiElement> = emptyList(),
    vararg shots: ByteArray?,
    var secure: Boolean = false,
    var hasWindow: Boolean = true,
    var captureError: String? = null,
) : ScreenPort {
    var peekFails = false
    var width = 1080
    var height = 2400
    private val queue = ArrayDeque(shots.toList().ifEmpty { listOf(FRAME_A) })
    var peeks = 0
    val taps = mutableListOf<String>()
    fun show(vararg next: ByteArray?) { queue.clear(); queue.addAll(next.toList()) }
    private fun read(id: String) = ScreenSnapshot(id, if (hasWindow) "com.android.settings" else null, elements, width, height,
        hasWindow = hasWindow, captureError = captureError)
    override suspend fun snapshot() = read("s")
    override suspend fun peek(): ScreenSnapshot {
        if (peekFails) throw IllegalStateException("unreadable")
        peeks++; return read("p$peeks")
    }
    override suspend fun screenshotPng(): ByteArray? {
        if (captureError != null) return null
        return if (queue.size > 1) queue.removeFirst() else queue.firstOrNull()
    }
    override suspend fun isProtected() = secure
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += "ref $ref"; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back(): ActionResult { taps += "phone_back"; return ActionResult.Ok(changed = true) }
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.android.settings" to "Settings")
}

internal fun says(vararg replies: Any) = FakeModel(*replies.map { if (it is String) ModelReply(listOf(Part.Text(it)), StopReason.EndTurn, null) else it }.toTypedArray())

class LocatorTest {
    private val wlan = uiEl("@e1", "WLAN", listOf(0, 100, 999, 160))
    private fun locator(screen: ScreenPort, model: FakeModel, registry: LocateRegistry = LocateRegistry()) =
        Locator(screen, VisionService(model, JvmTestImageOps), registry, ScreenFamily("phone", "p"))

    private fun found(r: LocateResult) = r as? LocateResult.Found ?: throw AssertionError("expected Found, got $r")
    private fun notFound(r: LocateResult) = r as? LocateResult.NotFound ?: throw AssertionError("expected NotFound, got $r")

    @Test fun treePathUniqueExactMatch() = runTest {
        // Nested same-named elements at the same center count as one
        val inner = uiEl("@e2", "wlan", listOf(10, 110, 989, 150))
        val m = says()
        val reg = LocateRegistry()
        val r = found(locator(LocScreen(listOf(wlan, inner, uiEl("@e3", "WLAN settings description", listOf(0, 300, 999, 360)))), m, reg).locate("the WLAN row", " W LAN "))
        assertEquals("elements", r.source)
        assertEquals(500 to 130, r.x to r.y)
        assertArrayEquals(intArrayOf(0, 100, 999, 160), r.box)
        assertEquals("@v1", r.ref); assertTrue(r.snapshotId.startsWith("loc_"))
        assertTrue("vision was not used", m.requests.isEmpty())
        val (p, hash) = reg.get(r.ref, r.snapshotId)!!
        assertEquals(Point(500, 130), p); assertEquals(JvmTestImageOps.aHash(FRAME_A), hash)
        // Resource IDs count too
        val byId = found(locator(LocScreen(listOf(uiEl("@e9", "", listOf(0, 0, 100, 100), res = "com.x:id/Wifi_Switch"))), says()).locate("the switch", "com.x:id/wifi_switch"))
        assertEquals(50 to 50, byId.x to byId.y)
    }

    @Test fun treePathAmbiguousFallsToVision() = runTest {
        val twice = listOf(wlan, uiEl("@e2", "WLAN", listOf(0, 500, 999, 560)))
        val m = says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes")
        val r = found(locator(LocScreen(twice), m).locate("the top WLAN", "WLAN"))
        assertEquals("vision", r.source)
        assertEquals("WLAN", r.seen)
        assertEquals(2, m.requests.size)
        // First request: screenshot plus description and original text
        val text = (m.requests[0].single().parts[0] as Part.Text).text
        assertTrue(text, "the top WLAN" in text && "\"WLAN\"" in text)
    }

    @Test fun treePathSkippedWhenScreenMoved() = runTest {
        val s = LocScreen(listOf(wlan), FRAME_A, FRAME_B)
        val m = says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes")
        val r = found(locator(s, m).locate("WLAN", "WLAN"))
        assertEquals("vision", r.source)
    }

    @Test fun rejectsMalformedBoxes() = runTest {
        for (reply in listOf(
            """{"bbox_2d":[0.1,0.2,0.3,0.4],"seen":"x"}""",
            """{"bbox_2d":[0,0,100,100]} {"bbox_2d":[200,200,300,300]}""",
            """{"bbox_2d":[300,0,100,100]}""",
            """{"bbox_2d":[0,0,1001,100]}""",
            "I did not see it on the screen",
            "null",
            "```json\nnull\n```",
            // Only one bbox_2d key, but two sets of four numbers
            """{"bbox_2d":[0,0,100,100],"other":[200,200,300,300]}""",
        )) {
            val m = says(reply, "yes")
            val r = notFound(locator(LocScreen(), m).locate("some icon", null))
            assertEquals(reply, "not_found", r.reason)
            assertEquals(reply, 2, m.requests.size)
        }
    }

    @Test fun visionLocateRetriesOnceOnNotFounded() = runTest {
        // First box is bad (not_found); retry once and it hits — model grounding jitters, one transient failure must not be fatal
        val m = says(
            """{"bbox_2d":[0.1,0.2,0.3,0.4],"seen":"x"}""",
            """{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""",
            "yes",
        )
        val r = found(locator(LocScreen(), m).locate("WLAN", null))
        assertEquals("vision", r.source)
        assertEquals(3, m.requests.size)
    }

    @Test fun visionLocateRetriesOnceOnNotConfirmed() = runTest {
        val m = says(
            """{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "no",
            """{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes",
        )
        val r = found(locator(LocScreen(), m).locate("WLAN", null))
        assertEquals("vision", r.source)
        assertEquals(4, m.requests.size)
    }

    @Test fun scalesTo999() = runTest {
        val r = found(locator(LocScreen(), says("```json\n{\"bbox_2d\": [500, 0, 1000, 1000]}\n```", "Yes.")).locate("the right half", null))
        assertArrayEquals(intArrayOf(500, 0, 999, 999), r.box)
        assertEquals(750 to 500, r.x to r.y)
        assertEquals(null, r.seen)
        // Name never checked: the note says to look at seen first
        assertNotNull(r.note)
    }

    @Test fun nameMismatchOnSeen() = runTest {
        val r = notFound(locator(LocScreen(), says("""{"bbox_2d":[0,100,1000,161],"seen":"Bluetooth"}""")).locate("WLAN", "WLAN"))
        assertEquals("name_mismatch", r.reason)
        assertTrue(r.message, "Bluetooth" in r.message)
        // Containing each other does not count as a mismatch
        found(locator(LocScreen(), says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN connected"}""", "yes")).locate("WLAN", "WLAN"))
    }

    @Test fun nameMismatchOnElementAtCenter() = runTest {
        val bt = uiEl("@e1", "Bluetooth", listOf(0, 100, 999, 160))
        val r = notFound(locator(LocScreen(listOf(bt)), says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""")).locate("WLAN", "WLAN"))
        assertEquals("name_mismatch", r.reason)
        assertTrue(r.message, "Bluetooth" in r.message)
        // A container covering over half the screen is not 'the element at that point'
        val root = uiEl("@e1", "Settings", listOf(0, 0, 999, 999))
        found(locator(LocScreen(listOf(root)), says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes")).locate("WLAN", "WLAN"))
    }

    @Test fun notConfirmedUnlessYes() = runTest {
        val box = """{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}"""
        for (answer in listOf("no", "not really", "maybe", "No", "yesterday")) {
            val r = notFound(locator(LocScreen(), says(box, answer, box, answer)).locate("WLAN", null))
            assertEquals(answer, "not_confirmed", r.reason)
        }
        for (answer in listOf("yes", "yes, that is right", "Yes", " yes, it is")) {
            found(locator(LocScreen(), says(box, answer)).locate("WLAN", null))
        }
        // The re-check uses the red-framed image and asks about the target
        val m = says(box, "yes")
        found(locator(LocScreen(), m).locate("WLAN switch", null))
        val confirm = m.requests[1].single()
        assertTrue(m.system!!, "\"WLAN switch\"" in m.system!!)
        val framed = Base64.getDecoder().decode((confirm.parts.last() as Part.Image).pngBase64)
        assertTrue(JvmTestImageOps.decode(framed).px.any { (it.toInt() and 0xFF) == 255 })
    }

    @Test fun protectedContent() = runTest {
        for (s in listOf(LocScreen(secure = true), LocScreen(emptyList(), BLACK, secure = true))) {
            val m = says()
            val r = notFound(locator(s, m).locate("WLAN", "WLAN"))
            assertEquals("protected_content", r.reason)
            assertTrue("protected screens are not sent to the vision model", m.requests.isEmpty())
            try {
                locator(s, m).describe("look")
                fail("expected protected")
            } catch (e: ScreenUnavailable) {
                assertEquals("protected_content", e.reason)
            }
            assertTrue(m.requests.isEmpty())
        }
        // No app open yet (no virtual display): no screenshot to take, say so plainly, not an error
        val none = LocScreen(emptyList(), null, hasWindow = false)
        assertEquals("no_app_open", notFound(locator(none, says()).locate("WLAN", null)).reason)
        try {
            locator(none, says()).describe("look"); fail("expected no_app_open")
        } catch (e: ScreenUnavailable) {
            assertEquals("no_app_open", e.reason)
        }
    }

    @Test fun paymentPageCanBeSentToVision() = runTest {
        val pages = listOf(
            listOf(uiEl("@e1", "Confirm payment", listOf(0, 800, 999, 900))),
            listOf(uiEl("@e1", "Paid ¥39.90", listOf(0, 600, 600, 660)), uiEl("@e2", "Payment method", listOf(0, 700, 999, 760))),
        )
        for (els in pages) {
            assertNull(locator(LocScreen(els), says()).visionBlocker())
        }
        // A price on a product page is not a payment page
        found(locator(LocScreen(listOf(uiEl("@e1", "¥39.90", listOf(0, 600, 600, 660)), uiEl("@e2", "Buy now", listOf(0, 900, 999, 999)))),
            says("""{"bbox_2d":[0,900,1000,1000]}""", "yes")).locate("buy button", null))
        // Screen unreadable: cannot confirm, do not send
        val m = says()
        val r = notFound(locator(LocScreen().apply { peekFails = true }, m).locate("icon", null))
        assertEquals("vision_unavailable", r.reason)
        assertTrue(m.requests.isEmpty())
    }

    @Test fun treeMatchNeedsOnScreenElement() = runTest {
        // Off-screen elements are clamped to the edge with zero area: not a hit, fall through to vision
        val m = says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes")
        val r = found(locator(LocScreen(listOf(uiEl("@e1", "WLAN", listOf(0, 999, 999, 999)))), m).locate("WLAN", "WLAN"))
        assertEquals("vision", r.source)
        // An element of exactly half the screen is not 'the element at that point'
        val half = uiEl("@e1", "Bluetooth", listOf(0, 0, 998, 500))
        found(locator(LocScreen(listOf(half)), says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes")).locate("WLAN", "WLAN"))
    }

    @Test fun visionErrorIsVisionFailed() = runTest {
        assertEquals("vision_unavailable", notFound(locator(LocScreen(), says(ModelError.Network())).locate("WLAN", null)).reason)
        val box = """{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}"""
        assertEquals("vision_unavailable", notFound(locator(LocScreen(), says(box, ModelError.Server(500))).locate("WLAN", null)).reason)
    }

    @Test fun describeSendsTaskAndScreenshot() = runTest {
        val m = says("[Screen] Settings home")
        assertEquals("[Screen] Settings home", locator(LocScreen(), m).describe("open WLAN"))
        val msg = m.requests.single().single()
        assertEquals("What I want to do now: open WLAN", (msg.parts[0] as Part.Text).text)
        assertTrue(msg.parts[1] is Part.Image)
        assertTrue(m.system!!, "[Interactive elements]" in m.system!!)
    }

    /** A vision model whose grounding accuracy was never verified. */
    private fun unverified(vararg replies: String) = FakeModel(
        *replies.map { ModelReply(listOf(Part.Text(it)), StopReason.EndTurn, null) }.toTypedArray(), groundingVerified = false)

    /** A screen the tree handles well: eight named buttons, none inside the sought box. */
    private fun adequate() = LocScreen((1..8).map { uiEl("@e$it", "Settings item $it", listOf(0, 300 + it * 70, 999, 360 + it * 70)) })

    @Test fun verifiedConfirmationCannotCertifyUnverifiedCoordinates() = runTest {
        val box = ModelReply(listOf(Part.Text("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""")), StopReason.EndTurn, null)
        val primary = FakeModel(box, ModelError.Auth(), box, ModelError.Auth(), groundingVerified = false)
        val backup = says("yes", "yes")
        val service = VisionService(primary, JvmTestImageOps, listOf(backup))
        found(Locator(adequate(), service, LocateRegistry(), ScreenFamily("phone", "p")).locate("the WLAN row", null))
        assertEquals(4, primary.requests.size)
        assertEquals(2, backup.requests.size)
    }

    @Test fun unusedUnverifiedBackupDoesNotDowngradeVerifiedCoordinates() = runTest {
        val primary = says("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes")
        val backup = unverified()
        val service = VisionService(primary, JvmTestImageOps, listOf(backup))
        found(Locator(adequate(), service, LocateRegistry(), ScreenFamily("phone", "p")).locate("the WLAN row", null))
        assertEquals(2, primary.requests.size)
        assertTrue(backup.requests.isEmpty())
    }

    @Test fun unverifiedVisionBoxNeedsSecondConsistentLook() = runTest {
        val box = """{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}"""
        // Box again, seen agrees, both re-checks confirm: hand it out
        val m = unverified(box, "yes", """{"bbox_2d":[10,105,990,158],"seen":"WLAN"}""", "yes")
        val r = found(locator(adequate(), m).locate("the WLAN row", null))
        assertFalse(r.unverified)
        assertEquals("vision", r.source); assertEquals(4, m.requests.size)
        // Tap point counts from the first box
        assertEquals(500 to 131, r.x to r.y)
        // Different seen text, box elsewhere, second re-check unconfirmed, or no seen the first time: none handed out, hint to use phone_describe
        for (second in listOf(
            listOf("""{"bbox_2d":[0,100,1000,161],"seen":"Bluetooth"}""", "yes"),
            listOf("""{"bbox_2d":[0,500,1000,561],"seen":"WLAN"}""", "yes"),
            listOf(box, "no"),
            listOf("null"),
        )) {
            val bad = notFound(locator(adequate(), unverified(box, "yes", *second.toTypedArray())).locate("the WLAN row", null))
            assertEquals("$second", "unverified_grounding", bad.reason)
            assertTrue(bad.message, "phone_describe" in bad.message)
        }
        val noSeen = notFound(locator(adequate(), unverified("""{"bbox_2d":[0,100,1000,161]}""", "yes", box, "yes")).locate("the WLAN row", null))
        assertEquals("unverified_grounding", noSeen.reason)
    }

    @Test fun unusableTreeLetsAnUnbackedVisionBoxThroughMarkedUnverified() = runTest {
        // Tree has nothing (the app draws its own UI): nothing to check against, one box plus one re-check is handed out, marked unbacked
        val m = unverified("""{"bbox_2d":[0,880,1000,940],"seen":"input field"}""", "yes")
        val r = found(locator(LocScreen(), m).locate("the bottom input field", null))
        assertTrue(r.unverified)
        assertEquals(2, m.requests.size)
        assertTrue(r.note!!, "no_effect" in r.note!!)
        // Unconfirmed re-checks still block handout
        assertEquals("not_confirmed", notFound(locator(LocScreen(), unverified("""{"bbox_2d":[0,880,1000,940]}""", "no", """{"bbox_2d":[0,880,1000,940]}""", "no")).locate("input field", null)).reason)
    }

    @Test fun partialTreeNeedsBackingOnlyWhenTheTargetIsInIt() = runTest {
        // Most controls unnamed: a piece is missing
        val blank = (1..4).map { UiElement("@b$it", "button", "", 0, 0, listOf(0, 500 + it * 80, 200, 560 + it * 80), null, true, false, false) }
        val partial = blank + uiEl("@e9", "Send message", listOf(800, 900, 999, 960))
        val box = """{"bbox_2d":[0,100,1000,161],"seen":"Send"}"""
        // The sought text is in the tree (the box just did not land on it): still needs a second look
        assertEquals("unverified_grounding", notFound(locator(LocScreen(partial), unverified(box, "yes", "null")).locate("send button", "Send")).reason)
        // The sought text is not in the tree: nothing to check against
        val r = found(locator(LocScreen(partial), unverified("""{"bbox_2d":[0,100,1000,161],"seen":"emoji"}""", "yes")).locate("emoji button", "emoji"))
        assertTrue(r.unverified)
    }

    @Test fun unverifiedVisionBoxBackedByTreeLabel() = runTest {
        // The element at the box center is named exactly the sought text: one re-check is enough (two same-named elements in the tree, no exact match)
        val dup = uiEl("@e2", "WLAN", listOf(0, 600, 999, 660))
        val m = unverified("""{"bbox_2d":[0,100,1000,161],"seen":"WLAN"}""", "yes")
        val r = found(locator(LocScreen(listOf(wlan, dup)), m).locate("WLAN", "WLAN"))
        assertEquals("vision", r.source); assertEquals(2, m.requests.size)
        // Exact tree matches still never ask the vision model
        val tree = unverified()
        assertEquals("elements", found(locator(LocScreen(listOf(wlan)), tree).locate("WLAN", "WLAN")).source)
        assertEquals(0, tree.requests.size)
    }
}
