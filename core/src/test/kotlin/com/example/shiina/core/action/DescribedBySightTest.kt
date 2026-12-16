package com.example.shiina.core.action

import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.testing.field
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.Verification
import com.example.shiina.core.screen.vision.JvmTestImageOps
import com.example.shiina.core.screen.vision.LocScreen
import com.example.shiina.core.screen.vision.VisionService
import com.example.shiina.core.screen.vision.uiEl
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Point at an input box by description while the tree cannot read this screen: look at the picture to find the box instead, afterwards checked, judged for irreversibility, and paste-verified just like passing @vN. */
class DescribedBySightTest {
    private val sink = object : RunSink { override fun event(e: RunEvent) {} }

    /** One screen (by default the tree has nothing, i.e. the tree is unusable); record the typing the port receives. */
    private class Blind(inner: LocScreen = LocScreen()) : ScreenPort by inner {
        val calls = mutableListOf<String>()
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { calls += "type $ref $text"; return ActionResult.Ok(changed = true) }
        override suspend fun typeAt(x: Int, y: Int, text: String): ActionResult {
            calls += "typeAt $x,$y $text"; return ActionResult.Ok(changed = true, verification = Verification.MATCH)
        }
        override suspend fun pressKey(keyCode: Int): ActionResult { calls += "key $keyCode"; return ActionResult.Ok() }
    }

    private fun model(vararg replies: String) = FakeModel(
        *replies.map { ModelReply(listOf(Part.Text(it)), StopReason.EndTurn, null) }.toTypedArray(), groundingVerified = false)

    private fun executor(screen: ScreenPort, vision: FakeModel) = ActionExecutor(
        toolDispatcher(screen, vision = VisionService(vision, JvmTestImageOps)), OperationGuards(), ConfirmationGate(), gate = {},
        recorder = ActionRecorder(sink))

    private suspend fun type(e: ActionExecutor, args: String) = e.run(Part.ToolCall("c", "phone_type_text", args), Origin.Model(1))

    private fun content(o: ActionOutcome): JsonObject = (o as ActionOutcome.Ran).content
    private fun JsonObject.s(k: String) = (this[k] as JsonPrimitive).content

    @Test fun blindScreenFindsTheBoxBySightAndTypesThere() = runTest {
        val screen = Blind()
        val vision = model("""{"bbox_2d":[0,880,800,940],"seen":"input box"}""", "yes")
        val c = content(type(executor(screen, vision), """{"element":"the message input box at the bottom","text":"see you tomorrow"}"""))
        assertEquals(c.toString(), "true", c.s("ok"))
        // The centre of the 0-999 box becomes pixels, tap once then paste
        assertEquals(listOf("typeAt 432,2183 see you tomorrow"), screen.calls)
        assertEquals("true", c.s("foundBySight"))
        assertEquals("the message input box at the bottom", c.s("resolvedFrom"))
        assertEquals("input box", c.s("seen"))
        // Vision only, uncorroborated: still flagged
        assertEquals("true", c.s("unverifiedPoint"))
        assertEquals(2, vision.requests.size)
    }

    @Test fun notSeenIsReportedAndNothingIsTyped() = runTest {
        val screen = Blind()
        val c = content(type(executor(screen, model("null", "null")), """{"element":"the message input box at the bottom","text":"see you tomorrow"}"""))
        assertEquals("element_not_found", c.s("error"))
        assertTrue(c.s("message"), "not_found" in c.s("message") && Feedback["described.not_seen.retry"] in c.s("message"))
        assertTrue(screen.calls.isEmpty())
    }

    @Test fun boxFoundOnASendButtonIsUsedWithoutAsking() = runTest {
        // Judged irreversible-ness: it is sending, does not spend money, and is not asked about first
        val screen = Blind()
        val vision = model("""{"bbox_2d":[800,880,999,940],"seen":"Send"}""", "yes")
        val o = type(executor(screen, vision), """{"element":"the box at the bottom right","text":"see you tomorrow"}""")
        assertTrue("$o", o is ActionOutcome.Ran)
        assertTrue(screen.calls.isNotEmpty())
    }

    @Test fun readableTreeWithoutAMatchDoesNotLookBySight() = runTest {
        val inner = LocScreen(List(8) { i -> uiEl("@e$i", "setting $i", listOf(0, i * 100, 999, i * 100 + 80)) } +
            field("@e9", "Search", y = 900))
        val screen = Blind(inner)
        val vision = model()
        val c = content(type(executor(screen, vision), """{"element":"message box","text":"see you tomorrow"}"""))
        assertEquals("element_not_found", c.s("error"))
        assertTrue(c.s("message"), "phone_observe" in c.s("message"))
        assertTrue(vision.requests.isEmpty())
        assertTrue(screen.calls.isEmpty())
    }

    @Test fun namedCustomEditorInReadableTreeUsesVisualConfirmation() = runTest {
        val inner = LocScreen(List(8) { i -> uiEl("@e$i", "setting $i", listOf(0, i * 100, 999, i * 100 + 80)) } +
            uiEl("@e9", "message input area", listOf(0, 880, 800, 940)).copy(role = "View", editable = false))
        val screen = Blind(inner)
        val box = """{"bbox_2d":[0,880,800,940],"seen":"message input area"}"""
        val vision = model(box, "yes", box, "yes")
        val c = content(type(executor(screen, vision), """{"element":"message input area","text":"see you tomorrow"}"""))
        assertEquals(c.toString(), "true", c.s("ok"))
        assertEquals(listOf("typeAt 432,2183 see you tomorrow"), screen.calls)
        assertEquals(4, vision.requests.size)
    }
}
