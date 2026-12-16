package com.example.shiina.core.tool

import com.example.shiina.core.model.Part
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenDiagnosis
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.vision.JvmTestImageOps
import com.example.shiina.core.screen.vision.ModelImage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import com.example.shiina.core.assembly.toolDispatcher

/** A screen with a few buttons; [names] decide the text on the screen, shots are counted per capture. */
private class FrameScreen(var names: List<String> = listOf("Search")) : ScreenPort by FakeScreen() {
    var shots = 0
    var secure = false
    var captureError: String? = null
    var empty = false
    var result: ActionResult = ActionResult.Ok(changed = true)
    val frame: ByteArray = JvmTestImageOps.encode(1224, 2700) { x, _ -> if (x < 600) 40 else 220 }
    private fun read() = ScreenSnapshot("p", if (empty) null else "com.x",
        if (empty) emptyList() else names.mapIndexed { i, n -> UiElement("@e${i + 1}", "button", n, 500, 100, listOf(0, 0, 10, 10),
            if (n.isBlank()) "com.x:id/control_$i" else null, true, false, false) },
        1224, 2700, protected = secure, hasWindow = !empty, captureError = captureError)
    override suspend fun snapshot() = read()
    override suspend fun peek() = read()
    override suspend fun screenshotPng(): ByteArray? {
        if (captureError != null) return null
        shots++
        return frame
    }
    override suspend fun isProtected() = secure
    override suspend fun tapXY(x: Int, y: Int) = result
    override suspend fun back() = result
    override suspend fun openApp(packageName: String, cold: Boolean) = result
}

class ToolDispatcherFrameTest {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c1", name, args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun visionMainGetsFrameAfterSuccessfulAction() = runTest {
        val s = FrameScreen()
        val d = toolDispatcher(s, visionEnabled = true, imageOps = JvmTestImageOps)
        val r = d.execute(call("phone_tap", """{"x":500,"y":500}"""))
        assertEquals(1, r.images.size)
        val id = r.content.s("screenshotId")
        assertEquals(listOf<Int?>(id.toInt()), r.imageIds)
        // the attached frame is registered for recall, so it can still be brought back after old images are trimmed
        val back = d.execute(call("view_past_screens", """{"ids":[$id]}"""))
        assertEquals(1, back.images.size)
        // encoded uniformly when sent to the model: JPEG, 1280 on the long edge
        val part = d.modelImage(r.images.single(), r.imageIds.single()) as Part.Image
        assertEquals("image/jpeg", part.mime)
        assertEquals(1280, maxOf(part.width, part.height))
        assertEquals(id.toInt(), part.screenshotId)
        assertEquals(part.width to part.height, JvmTestImageOps.size(Base64.getDecoder().decode(part.pngBase64)))
    }

    // the frame attached after an action always comes with the actionable element list of the same moment: its ref/snapshotId can be tapped right away
    @Test fun frameComesWithTheActionableElementList() = runTest {
        val s = FrameScreen()
        val d = toolDispatcher(s, visionEnabled = true)
        val r = d.execute(call("phone_back"))
        val screen = r.content["screen"] as JsonObject
        assertEquals(r.content.s("screenshotId"), screen.s("screenshotId"))
        val el = screen["elements"]!!.jsonArray.single().jsonObject
        assertEquals("Search", el.s("name"))
        val tap = d.execute(call("phone_tap", """{"ref":"${el.s("ref")}","snapshotId":"${screen.s("snapshotId")}"}"""))
        assertEquals(tap.content.toString(), "true", tap.content.s("ok"))
        // on a payment page both the frame and the element list are usable
        val pay = FrameScreen(listOf("Confirm payment", "¥89.00"))
        val pr = toolDispatcher(pay, visionEnabled = true).execute(call("phone_back"))
        assertEquals(1, pr.images.size); assertTrue(pay.shots > 0)
        assertTrue((pr.content["screen"] as JsonObject)["elements"]!!.jsonArray.isNotEmpty())
    }

    @Test fun screenshotIdUsedAsSnapshotIdGetsAPreciseError() = runTest {
        val d = toolDispatcher(FrameScreen(), visionEnabled = true)
        val shot = d.execute(call("phone_back")).content.s("screenshotId")
        for (sid in listOf("\"$shot\"", shot)) {
            val r = d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":$sid}""")).content
            assertEquals("ref_expired", r.s("error"))
            assertTrue(r.s("message"), "is a screenshotId" in r.s("message") && "screen field" in r.s("message"))
            assertEquals("screenshot_id", r.s("cause"))
        }
    }

    @Test fun retiredRefSaysWhyItExpired() = runTest {
        val d = toolDispatcher(FrameScreen(), inlineScreen = true)
        val sid = d.execute(call("phone_observe")).content.s("snapshotId")
        val r = d.execute(call("phone_tap", """{"ref":"@e99","snapshotId":"$sid"}""")).content
        assertEquals("ref_expired", r.s("error"))
        assertEquals("ref_retired", r.s("cause"))
    }

    @Test fun unknownArgumentSaysWhatIsAllowed() = runTest {
        val r = toolDispatcher(FrameScreen()).execute(call("phone_tap", """{"text":"Search"}""")).content
        assertEquals("invalid_arguments", r.s("error"))
        assertTrue(r.s("message"), "allowed: ref, snapshotId, x, y" in r.s("message") && "ref and snapshotId from the elements" in r.s("message"))
    }

    @Test fun everyScreenChangingToolAttaches() = runTest {
        val s = FrameScreen()
        val d = toolDispatcher(s, visionEnabled = true)
        for ((name, args) in listOf("phone_back" to "{}", "phone_launch_app" to """{"package":"com.x"}""", "phone_swipe" to """{"startX":1,"startY":1,"endX":9,"endY":9}""")) {
            assertEquals(name, 1, d.execute(call(name, args)).images.size)
        }
        // read-only tools attach nothing
        assertTrue(d.execute(call("phone_list_apps")).images.isEmpty())
    }

    @Test fun textOnlyMainUnchanged() = runTest {
        val s = FrameScreen()
        val r = toolDispatcher(s).execute(call("phone_tap", """{"x":500,"y":500}"""))
        assertTrue(r.images.isEmpty()); assertNull(r.content["screenshotId"]); assertEquals(0, s.shots)
    }

    @Test fun failedActionNoFrame() = runTest {
        val s = FrameScreen().apply { result = ActionResult.Failed("no_app_open") }
        val r = toolDispatcher(s, visionEnabled = true).execute(call("phone_back"))
        assertTrue(r.images.isEmpty()); assertEquals(0, s.shots)
    }

    @Test fun protectedAndEmptyScreensNotAttachedButPaymentScreenIs() = runTest {
        val secure = FrameScreen().apply { this.secure = true }
        assertTrue(toolDispatcher(secure, visionEnabled = true).execute(call("phone_back")).images.isEmpty())
        assertEquals(0, secure.shots)
        val pay = FrameScreen(listOf("Confirm payment", "¥89.00"))
        val d = toolDispatcher(pay, visionEnabled = true)
        val r = d.execute(call("phone_back"))
        assertEquals(1, r.images.size); assertTrue(pay.shots > 0); assertTrue(d.keepsRecallImages())
        // no app on the screen yet: nothing to capture, and that is not an error
        val empty = FrameScreen().apply { this.empty = true }
        assertTrue(toolDispatcher(empty, visionEnabled = true).execute(call("phone_back")).images.isEmpty())
    }

    @Test fun captureFailureKeepsElementFallbackAndRejectsBlackImages() = runTest {
        val s = FrameScreen(listOf("Search", "Settings")).apply { captureError = ScreenDiagnosis.DISPLAY_CAPTURE_UNAVAILABLE }
        val d = toolDispatcher(s, visionEnabled = true, imageOps = JvmTestImageOps)
        val observed = d.execute(call("phone_observe"))
        assertEquals(ScreenDiagnosis.DISPLAY_CAPTURE_UNAVAILABLE, observed.content.s("captureError"))
        assertEquals(2, observed.content["elements"]!!.jsonArray.size)
        assertTrue(observed.images.isEmpty())
        assertNull(observed.content["protected"])
        assertEquals(0, s.shots)

        val screenshot = d.execute(call("phone_screenshot")).content
        assertEquals(ScreenDiagnosis.DISPLAY_CAPTURE_UNAVAILABLE, screenshot.s("error"))
        assertEquals("false", screenshot.s("recoverable"))
        assertTrue(screenshot.s("message").contains("cannot distinguish"))

        val action = d.execute(call("phone_back"))
        assertTrue(action.images.isEmpty())
        assertEquals(ScreenDiagnosis.DISPLAY_CAPTURE_UNAVAILABLE,
            (action.content["screen"] as JsonObject).s("captureError"))
        assertEquals(0, s.shots)
    }

    @Test fun inlineScreenAttachesItsOwnShotOnce() = runTest {
        val s = FrameScreen()
        val d = toolDispatcher(s, visionEnabled = true, inlineScreen = true)
        d.execute(call("phone_observe"))
        val before = s.shots
        val r = d.execute(call("phone_back"))
        // when the result carries a screen, that screen read's shot is used and no new capture is taken
        assertEquals(before + 1, s.shots)
        assertEquals(1, r.images.size)
        val screen = r.content["screen"] as JsonObject
        assertEquals(listOf<Int?>(screen.s("screenshotId").toInt()), r.imageIds)
    }

    @Test fun adaptiveVisionUsesElementsForReadableScreenAndKeepsRecordFrame() = runTest {
        val s = FrameScreen()
        val d = toolDispatcher(s, visionEnabled = true, adaptiveVision = true, recordFrames = true, inlineScreen = true)
        val observed = d.execute(call("phone_observe"))
        assertTrue(observed.images.isEmpty())
        assertEquals(1, s.shots) // the run record still has a frame, which is not the same as sending it to the model
        val action = d.execute(call("phone_back"))
        assertTrue(action.images.isEmpty())
        assertTrue("snapshotId" in action.content["screen"]!!.jsonObject)
        assertEquals(3, s.shots) // a new playback frame before the action; afterwards the recorded frame is reused, no second capture
        assertTrue(action.playback?.before != null)
        assertTrue(action.playback?.after === action.frame)
        assertEquals(1, d.execute(call("phone_screenshot")).images.size) // the model can still ask for a frame when it sees ambiguity
    }

    @Test fun adaptiveVisionEscalatesUnreadableControlsButExplicitElementReadStaysTextOnly() = runTest {
        val s = FrameScreen(listOf("", "", "", ""))
        val d = toolDispatcher(s, visionEnabled = true, adaptiveVision = true, inlineScreen = true)
        val elements = d.execute(call("phone_list_elements"))
        assertTrue(elements.images.isEmpty())
        assertEquals(0, s.shots)
        val observed = d.execute(call("phone_observe"))
        assertEquals("unlabeled_controls", observed.content.s("imageReason"))
        assertEquals(1, observed.images.size)
        val action = d.execute(call("phone_back"))
        assertEquals(1, action.images.size)
        assertEquals("unlabeled_controls", action.content["screen"]!!.jsonObject.s("imageReason"))
    }

    @Test fun screenshotToolIsRecallable() = runTest {
        val d = toolDispatcher(FrameScreen(), visionEnabled = true)
        d.execute(call("phone_observe"))
        val r = d.execute(call("phone_screenshot"))
        val id = r.content.s("screenshotId").toInt()
        assertEquals(listOf<Int?>(id), r.imageIds)
        assertEquals(1, d.execute(call("view_past_screens", """{"ids":[$id]}""")).images.size)
    }

    @Test fun noOpsSendsOriginalWithSniffedType() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0, 0, 13,
            'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(), 0, 0, 4, 200.toByte(), 0, 0, 10, 140.toByte())
        val p = ModelImage.part(png, null, 3) as Part.Image
        assertEquals("image/png", p.mime)
        assertEquals(1224 to 2700, p.width to p.height)
        assertEquals(3, p.screenshotId)
    }
}
