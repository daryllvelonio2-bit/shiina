package com.example.shiina.core.tool

import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.model.Part
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.PressKeys
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import com.example.shiina.core.cap.web.FakeWebPort
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import com.example.shiina.core.screen.uistate.Verification
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

class FakeScreen : ScreenPort {
    val calls = mutableListOf<String>()
    var result: ActionResult = ActionResult.Ok()
    var png: ByteArray? = byteArrayOf(1, 2, 3)
    var snapshots = 0
    private val el = UiElement("@e1", "button", "Search", 540, 120, listOf(0, 0, 999, 100), "a:id/s", true, false, false)
    override suspend fun snapshot(): ScreenSnapshot {
        snapshots++
        return ScreenSnapshot("snap$snapshots", "com.x", listOf(el), 1080, 2400)
    }
    /** Same as the real port: a peek registers no number and does not count as a screen read. */
    override suspend fun peek() = ScreenSnapshot("peek", "com.x", listOf(el), 1080, 2400)
    override suspend fun screenshotPng() = png
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { calls += "tapRef $ref $snapshotId"; return result }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { calls += "tapXY $x $y"; return result }
    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult { calls += "longPressRef $ref $snapshotId $holdMs"; return result }
    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult { calls += "longPressXY $x $y $holdMs"; return result }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { calls += "type $ref $snapshotId $text"; return result }
    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult { calls += "clear $ref"; return result }
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult { calls += "scroll"; return result }
    val swipeMs = mutableListOf<Long>()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult { calls += "swipe $x1 $y1 $x2 $y2"; swipeMs += durationMs; return result }
    override suspend fun back(): ActionResult { calls += "back"; return result }
    override suspend fun pressKey(keyCode: Int): ActionResult { calls += "key $keyCode"; return result }
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult { calls += "open $packageName $cold"; return result }
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.x" to "X")
}

class ToolDispatcherTest {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c1", name, args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun callReasonIsTheModelsNoteUnlessTheToolOwnsTheField() {
        val d = toolDispatcher(FakeScreen())
        fun args(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals("Open Settings to check the battery", d.callReason("phone_launch_app", args("""{"packageName":"com.x","reason":" Open Settings to check the battery "}""")))
        assertNull(d.callReason("phone_observe", args("{}")))
        assertNull(d.callReason("phone_observe", args("""{"reason":"  "}""")))
        // A takeover's reason is a reason code, not an intent
        assertNull(d.callReason("hand_to_user", args("""{"reason":"captcha","message":"m"}""")))
    }

    @Test fun tapByRefCallsPort() = runTest {
        val s = FakeScreen(); val r = toolDispatcher(s).execute(call("phone_tap", """{"ref":"@e3","snapshotId":"abc"}"""))
        assertEquals(listOf("tapRef @e3 abc"), s.calls)
        assertTrue(r.content["ok"]!!.jsonPrimitive.boolean)
    }

    @Test fun tapNormalizedXYConvertsToPixels() = runTest {
        val s = FakeScreen(); toolDispatcher(s).execute(call("phone_tap", """{"x":500,"y":999}"""))
        assertEquals(1, s.snapshots) // a snapshot is taken first when there is none
        assertEquals(listOf("tapXY 540 2399"), s.calls)
    }

    // When the port cannot double-tap it reports so; it does not fall back to a single tap
    @Test fun doubleTapOnAPortThatCannotIsRecoverableError() = runTest {
        val s = FakeScreen(); val r = toolDispatcher(s).execute(call("phone_tap", """{"x":1,"y":1,"clicks":2}"""))
        assertEquals("double_tap_unsupported", r.content.s("error")); assertTrue(s.calls.isEmpty())
    }

    @Test fun holdMsLongPressesAtTheTarget() = runTest {
        val s = FakeScreen(); val d = toolDispatcher(s)
        d.execute(call("phone_tap", """{"x":500,"y":500,"holdMs":800}"""))
        d.execute(call("phone_tap", """{"ref":"@e3","snapshotId":"abc","holdMs":650}"""))
        assertEquals(listOf("longPressXY 540 1201 800", "longPressRef @e3 abc 650"), s.calls)
    }

    // A hold shorter than the system long-press threshold (400 ms by default) would be read as a plain tap: the argument layer rejects it outright instead of degrading silently
    @Test fun holdMsBelowTheLongPressFloorIsRejected() = runTest {
        val s = FakeScreen()
        val d = toolDispatcher(s)
        val r = d.execute(call("phone_tap", """{"x":1,"y":1,"holdMs":300}"""))
        assertEquals("invalid_arguments", r.content.s("error"))
        assertTrue(s.calls.isEmpty())
        val props = Json.parseToJsonElement(d.definitions().first { it.name == "phone_tap" }.parametersJsonSchema)
            .jsonObject["properties"]!!.jsonObject
        assertEquals(500, props.getValue("holdMs").jsonObject.getValue("minimum").jsonPrimitive.int)
    }

    @Test fun holdMsCannotBeCombinedWithDoubleTap() = runTest {
        val s = FakeScreen()
        val r = toolDispatcher(s).execute(call("phone_tap", """{"x":1,"y":1,"clicks":2,"holdMs":800}"""))
        assertEquals("invalid_arguments", r.content.s("error"))
        assertTrue(s.calls.isEmpty())
    }

    // Actions of the same name share one argument shape across screens: the web screen also offers holdMs
    @Test fun holdMsIsMirrored() = runTest {
        val web = FakeWebPort()
        val specs = toolDispatcher(FakeScreen(), web = web).definitions().associateBy { it.name }
        fun props(name: String) = Json.parseToJsonElement(specs.getValue(name).parametersJsonSchema).jsonObject["properties"]!!.jsonObject
        assertEquals(props("phone_tap").keys, props("web_tap").keys)
        assertTrue(props("web_tap").containsKey("holdMs"))
        toolDispatcher(FakeScreen(), web = web).execute(call("web_tap", """{"x":500,"y":500,"holdMs":700}"""))
        assertEquals(listOf("longPressXY 540 1201 700"), web.calls.filter { it.startsWith("longPress") })
    }

    @Test fun badArgsReturnStructuredError() = runTest {
        val d = toolDispatcher(FakeScreen())
        for (a in listOf("""{"ref":"e3","snapshotId":"a"}""", """{"x":1}""", """{"x":1000,"y":1}""", """{"ref":"@e1"}""", """{"x":1,"y":1,"bogus":1}""", "[]", "{")) {
            val r = d.execute(call("phone_tap", a))
            assertEquals(a, "invalid_arguments", r.content.s("error"))
            assertFalse(r.content["ok"]!!.jsonPrimitive.boolean)
            assertTrue(r.content.containsKey("message")); assertTrue(r.content.containsKey("recoverable"))
        }
        val m = d.execute(call("phone_type_text", """{"text":""}""")).content.s("message")
        assertTrue("text" in m)
    }

    @Test fun unknownToolReturnsUnknownToolError() = runTest {
        assertEquals("unknown_tool", toolDispatcher(FakeScreen()).execute(call("phone_fly")).content.s("error"))
        assertEquals("unknown_tool", toolDispatcher(FakeScreen()).execute(call("phone_screenshot")).content.s("error")) // vision off
    }

    @Test fun staleNodeErrorIsSurfaced() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Failed("ref_expired") }
        val r = toolDispatcher(s).execute(call("phone_tap", """{"ref":"@e1","snapshotId":"old"}"""))
        assertEquals("ref_expired", r.content.s("error")); assertTrue("Read the screen again" in r.content.s("message"))
    }

    @Test fun takeoverOutcome() = runTest {
        val r = toolDispatcher(FakeScreen()).execute(call("hand_to_user", """{"reason":"login","message":"Please sign in"}"""))
        assertEquals(Outcome.Takeover("login", "Please sign in"), r.outcome)
        val bad = toolDispatcher(FakeScreen()).execute(call("hand_to_user", """{"reason":"nope","message":"x"}"""))
        assertNull(bad.outcome); assertEquals("invalid_arguments", bad.content.s("error"))
    }

    @Test fun aliasesMapToM1Reasons() = runTest {
        val d = toolDispatcher(FakeScreen())
        for ((alias, reason) in TAKEOVER_REASON_ALIASES) {
            val r = d.execute(call("hand_to_user", """{"reason":"$alias","message":"m"}"""))
            assertEquals(alias, reason, (r.outcome as Outcome.Takeover).reason)
        }
        assertEquals(mapOf("password_required" to "login", "2fa" to "login", "manual_review" to "other", "risk_control" to "access_blocked"), TAKEOVER_REASON_ALIASES)
    }

    @Test fun takeoverCarriesPaymentFields() = runTest {
        val r = toolDispatcher(FakeScreen()).execute(call("hand_to_user",
            """{"reason":"payment","message":"Please pay","item":"Coffee beans ×1","amount":"¥89.00","address":"Shanghai"}"""))
        assertEquals(Outcome.Takeover("payment", "Please pay", item = "Coffee beans ×1", amount = "¥89.00", address = "Shanghai"), r.outcome)
    }

    @Test fun refusedPayDeclarationFillsPaymentTakeover() = runTest {
        // The model first declared the payment via request_confirmation and was refused; the later takeover omitted the amount: the declaration's is used
        val d = toolDispatcher(FakeScreen())
        val refused = d.execute(call("request_confirmation", """{"action":"pay","target":"some shop","content":"Coffee beans ×1","amount":"¥89.00","app":"com.x"}"""))
        assertEquals("payment_requires_takeover", refused.content.s("error"))
        val r = d.execute(call("hand_to_user", """{"reason":"payment","message":"Please pay"}"""))
        assertEquals(Outcome.Takeover("payment", "Please pay", item = "Coffee beans ×1", amount = "¥89.00"), r.outcome)
        // What the model wrote itself is not overwritten; other reasons are not filled
        assertEquals("¥10", (d.execute(call("hand_to_user", """{"reason":"payment","message":"m","amount":"¥10"}""")).outcome as Outcome.Takeover).amount)
        assertNull((d.execute(call("hand_to_user", """{"reason":"login","message":"m"}""")).outcome as Outcome.Takeover).amount)
    }

    @Test fun refusedPayIsUsedOnceAndClearedOnAppChange() = runTest {
        val pay = call("request_confirmation", """{"action":"pay","target":"some shop","content":"Coffee beans ×1","amount":"¥89.00","app":"com.x"}""")
        fun payTakeover() = call("hand_to_user", """{"reason":"payment","message":"Please pay"}""")
        // After one payment takeover uses it up, later unrelated payment takeovers do not carry it
        val d = toolDispatcher(FakeScreen())
        d.execute(pay)
        assertEquals("¥89.00", (d.execute(payTakeover()).outcome as Outcome.Takeover).amount)
        assertNull((d.execute(payTakeover()).outcome as Outcome.Takeover).amount)
        // It is voided after opening a different app
        val d2 = toolDispatcher(FakeScreen())
        d2.execute(pay)
        d2.execute(call("phone_launch_app", """{"package":"com.y"}"""))
        val t2 = d2.execute(payTakeover()).outcome as Outcome.Takeover
        assertNull(t2.amount); assertNull(t2.item)
        // It is voided after being switched to a different app
        val s3 = FakeScreen()
        val d3 = toolDispatcher(s3)
        d3.execute(pay)
        s3.result = ActionResult.Ok(appSwitched = "com.z")
        d3.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"x"}"""))
        assertNull((d3.execute(payTakeover()).outcome as Outcome.Takeover).amount)
    }

    @Test fun takeoverOutcomesSurviveLongActionLog() = runTest {
        val d = toolDispatcher(FakeScreen())
        d.execute(call("hand_to_user", """{"reason":"payment","message":"Please pay"}"""))
        d.noteTakeover("payment", HandBack(HandBackOutcome.skipped))
        repeat(40) { d.execute(call("phone_launch_app", """{"package":"com.a$it"}""")) }
        val e = d.evidence()
        assertTrue(e.actions.none { "hand_to_user" in it })
        assertEquals(1, e.takeovers.size)
        assertTrue(e.takeovers.single(), "hand_to_user(payment) takeover was skipped" in e.takeovers.single())
    }

    @Test fun argsTrimmed() = runTest {
        val r = toolDispatcher(FakeScreen()).execute(call("ask_user", """{"prompt":"  Which one?\n","options":[" Colleague Zhang Wei ","Classmate Zhang Wei\t"]}"""))
        assertEquals(Outcome.Input("Which one?", listOf("Colleague Zhang Wei", "Classmate Zhang Wei")), r.outcome)
        val d = toolDispatcher(FakeScreen())
        // Empty after trimming, or options deduplicated to fewer than two: bad arguments
        assertEquals("invalid_arguments", d.execute(call("ask_user", """{"prompt":"  \n "}""")).content.s("error"))
        assertEquals("invalid_arguments", d.execute(call("ask_user", """{"prompt":"Choose","options":["A"," "]}""")).content.s("error"))
        assertEquals("invalid_arguments", d.execute(call("ask_user", """{"prompt":"Choose","options":["A"," A "]}""")).content.s("error"))
        assertEquals(listOf("A", "B"), (d.execute(call("ask_user", """{"prompt":"Choose","options":["A","B"," A"]}""")).outcome as Outcome.Input).options)
    }

    @Test fun terminalOutcomes() = runTest {
        val d = toolDispatcher(FakeScreen())
        // Finishing is not a tool: there is no finish tool any more
        assertTrue(d.definitions().none { it.name == "finish" })
        assertEquals(Outcome.Input("Which?"), d.execute(call("ask_user", """{"prompt":"Which?"}""")).outcome)
        assertEquals(Outcome.Input("Choose", listOf("a", "b")), d.execute(call("ask_user", """{"prompt":"Choose","options":["a","b"]}""")).outcome)
        assertEquals("invalid_arguments", d.execute(call("ask_user", """{"prompt":"Choose","options":["a"]}""")).content.s("error"))
        assertEquals(Outcome.Failure("Stuck"), d.execute(call("end_not_done", """{"message":"Stuck"}""")).outcome)
        val rf = d.execute(call("end_not_done", """{"message":"m","subtype":"blocked","recoverable":true}"""))
        assertEquals(Outcome.Failure("m", "blocked", true), rf.outcome)
        assertEquals("blocked", rf.content.s("subtype"))
        assertEquals("invalid_arguments", d.execute(call("end_not_done", """{"message":"m","subtype":"x"}""")).content.s("error"))
    }

    @Test fun pressKeyAllowsNavigationEditingVolumeAndMediaKeys() = runTest {
        val s = FakeScreen(); val d = toolDispatcher(s)
        for (k in listOf("KEYCODE_DPAD_UP", "KEYCODE_DPAD_CENTER", "KEYCODE_ENTER", "KEYCODE_NUMPAD_ENTER", "KEYCODE_DEL",
            "KEYCODE_FORWARD_DEL", "KEYCODE_TAB", "KEYCODE_SPACE", "KEYCODE_ESCAPE", "KEYCODE_PAGE_DOWN",
            "KEYCODE_MOVE_HOME", "KEYCODE_MOVE_END", "KEYCODE_BACK", "KEYCODE_MENU", "66", "160", "4")) {
            assertTrue(k, d.execute(call("phone_press_key", """{"key":"$k"}""")).content["ok"]!!.jsonPrimitive.boolean)
        }
        assertEquals(listOf(19, 23, 66, 160, 67, 112, 61, 62, 111, 93, 122, 123, 4, 82, 66, 160, 4).map { "key $it" }, s.calls)
        s.calls.clear()
        // Volume and media keys can be pressed too (they act on the whole device)
        for (k in listOf("KEYCODE_VOLUME_UP", "KEYCODE_VOLUME_DOWN", "KEYCODE_VOLUME_MUTE", "KEYCODE_MEDIA_PLAY_PAUSE", "KEYCODE_MEDIA_NEXT", "KEYCODE_MEDIA_PREVIOUS")) {
            assertTrue(k, d.execute(call("phone_press_key", """{"key":"$k"}""")).content["ok"]!!.jsonPrimitive.boolean)
        }
        assertEquals(listOf(24, 25, 164, 85, 87, 88).map { "key $it" }, s.calls)
        s.calls.clear()
        for (k in listOf("KEYCODE_POWER", "KEYCODE_SLEEP", "KEYCODE_WAKEUP",
            "KEYCODE_APP_SWITCH", "KEYCODE_HOME", "KEYCODE_SEARCH", "KEYCODE_ASSIST", "KEYCODE_CAMERA",
            "26", "223", "224", "3", "187", "-1", "99999")) {
            val r = d.execute(call("phone_press_key", """{"key":"$k"}"""))
            assertEquals(k, "invalid_arguments", r.content.s("error"))
        }
        assertTrue(s.calls.isEmpty())
        assertTrue(PressKeys.isAllowed(66)); assertFalse(PressKeys.isAllowed(26)); assertFalse(PressKeys.isAllowed(3))
    }

    @Test fun typeTextReportsAppSwitchAndSkipsEnter() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MATCH, appSwitched = "com.other") }
        val r = toolDispatcher(s).execute(call("phone_type_text", """{"text":"hi","pressEnter":true}"""))
        assertEquals("com.other", r.content.s("app_switched"))
        assertFalse(r.content["pressedEnter"]!!.jsonPrimitive.boolean)
        assertTrue(r.content.s("hint"), "com.other" in r.content.s("hint"))
        assertEquals(listOf("type null null hi"), s.calls)
    }

    @Test fun launchAppForwardsPortHint() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Ok(hint = "coldIgnored: app has a task outside Shiina's screen") }
        val r = toolDispatcher(s).execute(call("phone_launch_app", """{"package":"com.x","cold":true}"""))
        assertTrue(r.content.s("hint"), "coldIgnored" in r.content.s("hint"))
    }

    @Test fun pressKeyDescriptionNamesTheAllowlist() {
        val spec = toolDispatcher(FakeScreen()).definitions().first { it.name == "phone_press_key" }
        assertTrue(spec.description, "KEYCODE_NUMPAD_ENTER" in spec.description)
        assertTrue(spec.description, "KEYCODE_VOLUME_UP" in spec.description)
        assertFalse(spec.description, "KEYCODE_POWER" in spec.description)
    }

    @Test fun observeAttachesImageOnlyWithVision() = runTest {
        val off = toolDispatcher(FakeScreen()).execute(call("phone_observe"))
        assertNull(off.image)
        assertEquals("com.x", off.content.s("currentApp")); assertEquals("snap1", off.content.s("snapshotId"))
        assertEquals(1080, off.content["viewport"]!!.jsonObject["width"]!!.jsonPrimitive.int)
        assertEquals(1, off.content["elements"]!!.jsonArray.size)
        assertFalse(off.content["truncated"]!!.jsonPrimitive.boolean)
        val on = toolDispatcher(FakeScreen(), visionEnabled = true).execute(call("phone_observe"))
        assertArrayEquals(byteArrayOf(1, 2, 3), on.image)
        assertNull(toolDispatcher(FakeScreen()).execute(call("phone_list_elements")).image)
    }

    @Test fun definitionsFollowVision() {
        val off = toolDispatcher(FakeScreen()).definitions().map { it.name }
        assertFalse("phone_screenshot" in off); assertTrue("phone_observe" in off)
        assertTrue("phone_screenshot" in toolDispatcher(FakeScreen(), true).definitions().map { it.name })
        toolDispatcher(FakeScreen()).definitions().forEach { assertTrue(it.name, it.parametersJsonSchema.startsWith("{")) }
    }

    @Test fun typeTextPressEnterAndLaunchApp() = runTest {
        val s = FakeScreen(); val d = toolDispatcher(s)
        d.execute(call("phone_type_text", """{"text":"hi","pressEnter":true}"""))
        d.execute(call("phone_launch_app", """{"package":"com.x","cold":true}"""))
        d.execute(call("phone_press_key", """{"key":"KEYCODE_ENTER"}"""))
        assertEquals(listOf("type null null hi", "key 66", "open com.x true", "key 66"), s.calls)
    }

    @Test fun notEditableExplainsWhatToDo() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Failed("not_editable") }
        val r = toolDispatcher(s).execute(call("phone_type_text", """{"text":"hi","ref":"@e1","snapshotId":"a"}"""))
        assertEquals("not_editable", r.content.s("error"))
        assertTrue(r.content.s("message"), "actual input field" in r.content.s("message"))
    }

    @Test fun typeTextCarriesPortHintWhenVerified() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MATCH, hint = "tapped open the real input field first") }
        val r = toolDispatcher(s).execute(call("phone_type_text", """{"text":"hi"}"""))
        assertEquals("match", r.content.s("verification"))
        assertTrue("tapped open the real input field first" in r.content.s("hint"))
    }

    @Test fun typeTextCarriesPortHintWhenUnverified() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Ok(verification = Verification.UNKNOWN, hint = "this input field needs pasting") }
        val r = toolDispatcher(s).execute(call("phone_type_text", """{"text":"hi","pressEnter":true}"""))
        assertEquals("unknown", r.content.s("verification"))
        assertTrue(r.content.s("hint")!!, "this input field needs pasting" in r.content.s("hint")!!)
        assertEquals(listOf("type null null hi"), s.calls) // no Enter when it cannot be verified
    }

    @Test fun scrollPrefersAccessibilityAndSwipeUsesNormalizedCoordinates() = runTest {
        val s = FakeScreen(); val d = toolDispatcher(s)
        d.execute(call("phone_scroll", """{"direction":"down"}"""))
        d.execute(call("phone_scroll", """{"direction":"down","amount":4}"""))
        d.execute(call("phone_swipe", """{"startX":0,"startY":999,"endX":999,"endY":0}"""))
        assertEquals("scroll", s.calls[0])
        assertEquals("swipe 540 1681 540 720", s.calls[1])
        assertEquals("swipe 0 2399 1079 0", s.calls[2])
    }

    @Test fun swipeHonorsDuration() = runTest {
        val s = FakeScreen(); val d = toolDispatcher(s)
        d.execute(call("phone_swipe", """{"startX":500,"startY":800,"endX":500,"endY":200,"durationMs":1200}"""))
        d.execute(call("phone_swipe", """{"startX":500,"startY":800,"endX":500,"endY":200}"""))
        d.execute(call("phone_scroll", """{"direction":"down"}"""))
        assertEquals(listOf(1200L, 400L), s.swipeMs)
        val bad = d.execute(call("phone_swipe", """{"startX":500,"startY":800,"endX":500,"endY":200,"durationMs":9000}"""))
        assertFalse(bad.content["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, s.swipeMs.size)
    }

    @Test fun failedPortResultBecomesStructuredError() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Failed("no_focus") }
        val r = toolDispatcher(s).execute(call("phone_back"))
        assertEquals("no_focus", r.content.s("error")); assertTrue(r.content["recoverable"]!!.jsonPrimitive.boolean)
        assertNotNull(r.content["message"])
    }

    @Test fun schemaReasonHandling() {
        val specs = toolDispatcher(FakeScreen()).definitions().associateBy { it.name }
        val tk = Json.parseToJsonElement(specs["hand_to_user"]!!.parametersJsonSchema).jsonObject
        val r = tk["properties"]!!.jsonObject["reason"]!!.jsonObject
        assertEquals(TAKEOVER_REASONS, r["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(tk["required"]!!.jsonArray.any { it.jsonPrimitive.content == "reason" })
        val back = Json.parseToJsonElement(specs["phone_back"]!!.parametersJsonSchema).jsonObject
        assertTrue(back["properties"]!!.jsonObject.containsKey("reason"))
        assertEquals(0, back["required"]!!.jsonArray.size)
    }

    @Test fun listAppsReturnsEachPackageOnceAndOmitsFalseFlags() = runTest {
        val c = toolDispatcher(FakeScreen()).execute(call("phone_list_apps")).content
        assertNull("package names appear only in apps; there is no longer a separate full packages array", c["packages"])
        val app = c["apps"]!!.jsonArray.single().jsonObject
        assertEquals("com.x", app["package"]!!.jsonPrimitive.content)
        assertEquals("X", app["label"]!!.jsonPrimitive.content)
        assertFalse("blocked" in app)
        assertFalse("screenShareAllowed" in app)

        val restricted = object : ScreenPort by FakeScreen() {
            override val appAccess = com.example.shiina.core.device.access.AppAccessPolicy {
                com.example.shiina.core.device.access.AppAccessState(blocked = setOf("com.x"), shareAllowed = setOf("com.x"))
            }
        }
        val marked = toolDispatcher(restricted).execute(call("phone_list_apps")).content["apps"]!!.jsonArray.single().jsonObject
        assertEquals(true, marked["blocked"]!!.jsonPrimitive.boolean)
        assertEquals(true, marked["screenShareAllowed"]!!.jsonPrimitive.boolean)
    }

    @Test fun unknownToolNamesTool() = runTest {
        assertEquals("zzz", toolDispatcher(FakeScreen()).execute(call("zzz")).content.s("tool"))
    }

    @Test fun portExceptionBecomesOperationFailed() = runTest {
        val s = object : ScreenPort by FakeScreen() { override suspend fun back(): ActionResult = throw IllegalStateException("boom") }
        assertEquals("operation_failed", toolDispatcher(s).execute(call("phone_back")).content.s("error"))
    }

    @Test fun waitClearTextScrollXYAndScreenshot() = runTest {
        val s = FakeScreen(); val d = toolDispatcher(s, visionEnabled = true)
        assertEquals("0.5", d.execute(call("wait", """{"seconds":0.5}""")).content.s("waitedSeconds"))
        assertEquals("invalid_arguments", d.execute(call("wait", """{"seconds":99}""")).content.s("error"))
        d.execute(call("phone_clear_text", """{"ref":"@e2","snapshotId":"q"}"""))
        d.execute(call("phone_scroll", """{"direction":"right","amount":2,"x":500,"y":500}"""))
        assertEquals("invalid_arguments", d.execute(call("phone_scroll", """{"direction":"up","x":5}""")).content.s("error"))
        assertEquals("clear @e2", s.calls[0])
        // right, dist 200: x 600 -> 400 (px 648 -> 432), y 500 -> 1201
        assertEquals("swipe 648 1201 432 1201", s.calls[1])
        val shot = d.execute(call("phone_screenshot"))
        assertArrayEquals(byteArrayOf(1, 2, 3), shot.image)
        assertTrue(shot.content["ok"]!!.jsonPrimitive.boolean)
        s.png = null
        assertEquals("screenshot_unavailable", d.execute(call("phone_screenshot")).content.s("error"))
    }

    private val lookupTools = listOf("knowledge_search", "knowledge_read", "skill_search", "skill_read")

    @Test fun lookupToolsListedOnlyWithCatalogAndAreReadOnly() = runTest {
        assertFalse(toolDispatcher(FakeScreen()).definitions().any { it.name in lookupTools })
        val d = toolDispatcher(FakeScreen(), skills = com.example.shiina.core.learn.knowledge.GuideCatalog.loadBundled())
        assertTrue(d.definitions().map { it.name }.containsAll(lookupTools))
        for (t in lookupTools) assertFalse(t, isWritingTool(t, JsonObject(emptyMap())))
    }

    // Knowledge and skills are each searched and read through their own tool; reading a name from the other group says which tool to use
    @Test fun knowledgeAndSkillLookupsThroughDispatcher() = runTest {
        val d = toolDispatcher(FakeScreen(), skills = com.example.shiina.core.learn.knowledge.GuideCatalog.loadBundled())
        val found = d.execute(call("knowledge_search", """{"query":"Xianyu"}""")).content
        val matches = found["matches"]!!.jsonArray
        assertTrue(matches.size in 1..10)
        assertEquals(setOf("name", "display", "kind", "description"), matches[0].jsonObject.keys)
        assertTrue(matches.all { it.jsonObject.s("kind") in setOf("app", "site") })
        val sites = d.execute(call("knowledge_search", """{"query":"zhihu.com","kind":"site"}""")).content["matches"]!!.jsonArray
        assertTrue(sites.isNotEmpty() && sites.all { it.jsonObject.s("kind") == "site" })
        assertEquals("invalid_arguments", d.execute(call("knowledge_search", """{"query":"x","kind":"skill"}""")).content.s("error"))
        val skills = d.execute(call("skill_search", """{"query":"documents"}""")).content["matches"]!!.jsonArray
        assertTrue(skills.isNotEmpty() && skills.all { it.jsonObject.s("kind") in setOf("skill", "personal") })
        val view = d.execute(call("knowledge_read", """{"name":"app:xianyu"}""")).content
        assertTrue(view["ok"]!!.jsonPrimitive.boolean)
        assertTrue(view.s("content").contains("com.taobao.idlefish"))
        assertTrue(d.execute(call("skill_read", """{"name":"documents"}""")).content["ok"]!!.jsonPrimitive.boolean)
        val wrongGroup = d.execute(call("skill_read", """{"name":"app:xianyu"}""")).content
        assertEquals("skill_not_found", wrongGroup.s("error"))
        assertTrue(wrongGroup.s("message"), "knowledge_read" in wrongGroup.s("message"))
        val skillAsKnowledge = d.execute(call("knowledge_read", """{"name":"documents"}""")).content
        assertEquals("knowledge_not_found", skillAsKnowledge.s("error"))
        assertTrue(skillAsKnowledge.s("message"), "skill_read" in skillAsKnowledge.s("message"))
        assertEquals("knowledge_not_found", d.execute(call("knowledge_read", """{"name":"nope"}""")).content.s("error"))
        assertEquals("skill_not_found", d.execute(call("skill_read", """{"name":"nope"}""")).content.s("error"))
        assertEquals("invalid_arguments", d.execute(call("knowledge_read", """{"name":"x","file":"y"}""")).content.s("error"))
        assertEquals("invalid_arguments", d.execute(call("skill_search", """{"query":" "}""")).content.s("error"))
    }

    @Test fun evidenceHasFreshReadRecentReadsAndActions() = runTest {
        val s = FakeScreen()
        val d = toolDispatcher(s)
        repeat(4) { d.execute(call("phone_observe")) }
        s.result = ActionResult.Ok(changed = true)
        d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"snap4"}"""))
        d.execute(call("phone_type_text", """{"text":"weather"}"""))
        s.result = ActionResult.Ok(secret = true)
        d.execute(call("phone_type_text", """{"text":"pw123456"}"""))
        s.result = ActionResult.Ok(changed = false)
        d.execute(call("phone_back"))
        val before = s.snapshots
        val e = d.evidence()
        assertEquals(before + 1, s.snapshots) // a fresh screen is read now
        assertEquals("Current app:com.x\nSearch", e.freshText)
        assertEquals(e.read(ObsKind.Read).distinct(), e.read(ObsKind.Read)) // the same screen read is recorded once
        assertNull(e.freshImage)
        // A password field does not record the text verbatim
        assertEquals(listOf(
            "step 5 phone_tap(Search) took effect",
            "step 6 phone_type_text(weather) took effect",
            "step 7 phone_type_text() no screen change",
            "step 8 phone_back() no screen change",
        ), e.actions)
        assertNotNull(d.evidence(withImage = true).freshImage)
    }

    @Test fun evidenceSurvivesScreenshotFailure() = runTest {
        val s = object : ScreenPort by FakeScreen() {
            override suspend fun screenshotPng(): ByteArray? = throw IllegalStateException("capture failed")
        }
        val e = toolDispatcher(s).evidence(withImage = true)
        assertNull(e.freshImage)
        assertEquals("Current app:com.x\nSearch", e.freshText)
    }

    /** The port before any virtual screen exists: screen reads see an empty screen, writes fail with no_app_open. */
    private class NoDisplayScreen(private val inner: FakeScreen = FakeScreen()) : ScreenPort by inner {
        override suspend fun snapshot() = ScreenSnapshot("empty", null, emptyList(), 1080, 2400, hasWindow = false)
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapXY(x: Int, y: Int): ActionResult = ActionResult.Failed("no_app_open")
        override suspend fun back(): ActionResult = ActionResult.Failed("no_app_open")
    }

    @Test fun beforeLaunchObserveShowsEmptyScreenHintAndWritesSayLaunchFirst() = runTest {
        val d = toolDispatcher(NoDisplayScreen())
        val o = d.execute(call("phone_observe")).content
        assertTrue(o["ok"]!!.jsonPrimitive.boolean)
        assertTrue(o.s("hint"), "Start with phone_launch_app" in o.s("hint"))
        for (r in listOf(d.execute(call("phone_tap", """{"x":500,"y":500}""")), d.execute(call("phone_back")))) {
            assertEquals("no_app_open", r.content.s("error"))
            assertTrue(r.content.s("message"), "Open an app or a page first" in r.content.s("message"))
        }
    }

    @Test fun evidenceKnowsWhetherAnAppWasOpened() = runTest {
        val s = FakeScreen()
        val d = toolDispatcher(s)
        assertFalse(d.evidence().appOpened)
        s.result = ActionResult.Failed("app_not_found")
        d.execute(call("phone_launch_app", """{"package":"com.x"}"""))
        assertFalse(d.evidence().appOpened)
        s.result = ActionResult.Ok()
        d.execute(call("phone_launch_app", """{"package":"com.x"}"""))
        assertTrue(d.evidence().appOpened)
    }

    private suspend fun barrier(kind: String, reason: String? = null) =
        toolDispatcher(FakeScreen())
            .execute(call("handle_obstacle", buildJsonObject { put("kind", kind); reason?.let { put("reason", it) } }.toString())).content

    @Test fun obstacleHintsPerKind() = runTest {
        val expect = mapOf(
            "popup" to listOf("own close control", "Do not call hand_to_user"),
            "login" to listOf("hand_to_user with reason login"),
            "captcha" to listOf("hand_to_user with reason captcha"),
            "access_blocked" to listOf("Do not retry", "hand_to_user with reason access_blocked", "subtype blocked"),
            "payment" to listOf("complete it directly"),
        )
        for ((k, words) in expect) {
            val r = barrier(k)
            assertTrue(k, r["ok"]!!.jsonPrimitive.boolean)
            assertEquals(k, r.s("kind"))
            for (w in words) assertTrue("$k: ${r.s("hint")}", w in r.s("hint"))
        }
        assertEquals(5, expect.keys.map { barrier(it).s("hint") }.toSet().size)
    }

    @Test fun unknownKindIsBadArgs() = runTest {
        for (k in listOf("slider", "LOGIN")) {
            val r = barrier(k)
            assertEquals(k, "invalid_arguments", r.s("error"))
            assertTrue(r.s("message"), "popup|login|captcha|access_blocked|payment" in r.s("message"))
        }
        assertEquals("invalid_arguments", barrier("").s("error"))
        val tooLong = barrier("login", reason = "x".repeat(301))
        assertEquals("invalid_arguments", tooLong.s("error"))
    }

    @Test fun loginAndCaptchaHintsUnchangedInMeaning() = runTest {
        // The two M1 kinds: both call hand_to_user (with the same-name reason) and re-read the screen after handback; passing a reason argument does not change the result
        for (k in listOf("login", "captcha")) {
            val h = barrier(k, reason = "the page asks to sign in first").s("hint")
            assertTrue(h, "hand_to_user with reason $k" in h && "observe again" in h)
        }
        assertTrue("Do not try to solve" in barrier("captcha").s("hint"))
    }
}
