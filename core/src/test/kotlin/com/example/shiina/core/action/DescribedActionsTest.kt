package com.example.shiina.core.action

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.model.Part
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.testing.button
import com.example.shiina.core.testing.field
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.execute
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.PageDialog
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One screen: sign-in, two follow buttons, delete, a search box and "Submit order"; record the actions the port receives. */
private class Shop : ScreenPort by FakeScreen() {
    val calls = mutableListOf<String>()
    private var reads = 0
    private val shown = listOf(
        button("@e1", "Sign in", y = 100), button("@e2", "Follow", y = 300), button("@e3", "Follow", y = 400),
        button("@e4", "Delete", y = 500), field("@e5", "Search products", y = 700).copy(placeholder = "Search products"),
        button("@e6", "Submit order", y = 900),
    )
    override suspend fun snapshot() = ScreenSnapshot("s${++reads}", "com.shop", shown, 1080, 2400)
    override suspend fun peek() = ScreenSnapshot("peek", "com.shop", shown, 1080, 2400)
    override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { calls += "tap $ref" }
    override suspend fun doubleTapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { calls += "double $ref" }
    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long) = ActionResult.Ok(changed = true).also { calls += "hold $ref $holdMs" }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok(changed = true).also { calls += "type $ref $text" }
}

/** Point at a target by description: first resolve it to an id on the current screen; afterwards judgement, approval, execution and the by-id path are the same; no match means do not act. */
class DescribedActionsTest {
    private val sink = object : RunSink { override fun event(e: com.example.shiina.core.run.record.RunEvent) {} }

    private fun executor(tools: com.example.shiina.core.tool.ToolDispatcher) =
        ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink))

    private suspend fun run(e: ActionExecutor, tool: String, args: String): ActionOutcome = e.run(Part.ToolCall("c", tool, args), Origin.Model(1))

    private fun content(o: ActionOutcome): JsonObject = (o as ActionOutcome.Ran).content

    @Test fun uniqueDescriptionActsOnThatElement() = runTest {
        val screen = Shop()
        val e = executor(toolDispatcher(screen))
        val o = run(e, "phone_tap", """{"element":"Sign in"}""")
        assertEquals("$o", JsonPrimitive(true), content(o)["ok"])
        assertEquals(listOf("tap @e1"), screen.calls)
        run(e, "phone_type_text", """{"element":"Search","text":"headphones"}""")
        assertEquals("tap @e1|type @e5 headphones", screen.calls.joinToString("|"))
    }

    @Test fun ambiguousDescriptionListsCandidatesAndDoesNothing() = runTest {
        val screen = Shop()
        val o = run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Follow"}""")
        val c = content(o)
        assertEquals(JsonPrimitive("element_ambiguous"), c["error"])
        val message = (c["message"] as JsonPrimitive).content
        assertTrue(message, "2 elements" in message && "@e2" in message && "@e3" in message && "near \"" in message && "at [" in message)
        assertTrue(screen.calls.isEmpty())
    }

    @Test fun missingDescriptionSuggestsObserving() = runTest {
        val screen = Shop()
        val c = content(run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Cart"}"""))
        assertEquals(JsonPrimitive("element_not_found"), c["error"])
        assertTrue("phone_observe" in (c["message"] as JsonPrimitive).content)
        assertTrue(screen.calls.isEmpty())
    }

    @Test fun describedTargetGoesThroughTheSameApproval() = runTest {
        val screen = Shop()
        val o = run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Submit order"}""")
        o as ActionOutcome.Refused
        assertEquals("confirmation_required", o.code)
        assertEquals(IrrevAction.order, o.hit?.action)
        assertTrue(screen.calls.isEmpty())
        // Delete does not spend money: found by description, just do it
        assertTrue(run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Delete"}""") is ActionOutcome.Ran)
        assertEquals(listOf("tap @e4"), screen.calls)
    }

    @Test fun descriptionWithARefIsRejected() = runTest {
        val screen = Shop()
        val c = content(run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Sign in","ref":"@e1","snapshotId":"s1"}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), c["error"])
        assertTrue(screen.calls.isEmpty())
    }

    @Test fun describedLongPressKeepsHoldTime() = runTest {
        val screen = Shop()
        val o = run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Sign in","holdMs":800}""")
        assertEquals("$o", JsonPrimitive(true), content(o)["ok"])
        assertEquals(listOf("hold @e1 800"), screen.calls)
    }

    @Test fun partialMatchSaysWhatItResolvedTo() = runTest {
        val screen = Shop()
        val c = content(run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Sign"}"""))
        assertEquals(JsonPrimitive(true), c["ok"])
        assertEquals(JsonPrimitive("Sign"), c["resolvedFrom"])
        assertEquals(JsonPrimitive("Sign in"), c["matched"])
        val exact = content(run(executor(toolDispatcher(Shop())), "phone_tap", """{"element":"Sign in"}"""))
        assertTrue("resolvedFrom" !in exact)
    }

    @Test fun roleWithoutElementIsRejected() = runTest {
        val screen = Shop()
        val c = content(run(executor(toolDispatcher(screen)), "phone_tap", """{"role":"button","x":1,"y":1}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), c["error"])
        assertTrue(screen.calls.isEmpty())
    }

    @Test fun describedTapWithAnOpenPageDialogIsRefused() = runTest {
        val web = FakeWebPort().apply { dialog = PageDialog(PageDialog.ALERT, "Saved") }
        val c = content(run(executor(toolDispatcher(FakeScreen(), web = web)), "web_tap", """{"element":"Search"}"""))
        assertEquals(JsonPrimitive("dialog_open"), c["error"])
        assertTrue(web.calls.none { it.startsWith("tap") })
    }

    @Test fun acceptingAnEmptyLeavePageDialogIsNotGated() = runTest {
        val web = FakeWebPort().apply { dialog = PageDialog(PageDialog.BEFORE_UNLOAD, "") }
        val o = run(executor(toolDispatcher(FakeScreen(), web = web)), "web_interact", """{"action":"dialog","answer":"accept"}""")
        assertTrue("$o", o is ActionOutcome.Ran)
        assertTrue(web.calls.toString(), "dialog true -" in web.calls)
    }

    @Test fun doubleTap() = runTest {
        val screen = Shop()
        run(executor(toolDispatcher(screen)), "phone_tap", """{"element":"Sign in","clicks":2}""")
        assertEquals(listOf("double @e1"), screen.calls)
    }

    @Test fun webDescriptionAndDoubleTapUseTheSameShape() = runTest {
        val web = FakeWebPort()
        val e = executor(toolDispatcher(FakeScreen(), web = web))
        run(e, "web_tap", """{"element":"Search","role":"button","clicks":2}""")
        assertTrue(web.calls.toString(), web.calls.any { it.startsWith("doubleTapRef @e1 ") })
    }

    @Test fun mirroredVerbsKeepTheSameArguments() {
        val specs = toolDispatcher(FakeScreen(), web = FakeWebPort()).definitions().associateBy { it.name }
        fun props(name: String) = (Json.parseToJsonElement(specs.getValue(name).parametersJsonSchema) as JsonObject)["properties"] as JsonObject
        for (verb in listOf("tap", "type_text")) {
            val phone = props("phone_$verb"); val web = props("web_$verb")
            assertEquals(verb, phone.keys, web.keys)
            assertTrue(verb, "element" in phone.keys && "role" in phone.keys)
            assertEquals(verb, phone.mapValues { (it.value as JsonObject)["type"] }, web.mapValues { (it.value as JsonObject)["type"] })
        }
        val actions = (props("web_interact")["action"] as JsonObject)["enum"].toString()
        assertTrue(actions, "\"dialog\"" in actions)
    }

    @Test fun pageDialogIsShownAndAnsweredWithoutAskingWhenItSpendsNoMoney() = runTest {
        val web = FakeWebPort().apply { dialog = PageDialog(PageDialog.CONFIRM, "Delete this record?") }
        val tools = toolDispatcher(FakeScreen(), web = web)
        val seen = tools.execute(Part.ToolCall("o", "web_observe", "{}")).content
        assertEquals(JsonPrimitive("Delete this record?"), (seen["dialog"] as JsonObject)["message"])
        val e = executor(tools)
        val accept = run(e, "web_interact", """{"action":"dialog","answer":"accept"}""")
        assertTrue("$accept", accept is ActionOutcome.Ran)
        assertTrue(web.calls.toString(), "dialog true -" in web.calls)
        val none = content(run(e, "web_interact", """{"action":"dialog","answer":"accept"}"""))
        assertEquals(JsonPrimitive("no_dialog"), none["error"])
    }
}
