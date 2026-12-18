package com.example.shiina.core.tool

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.safety.gate.IrreversibleDetector
import com.example.shiina.core.safety.gate.classify
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.screen.uistate.interfaces

/** Every screen read takes the next element list; port refs start at @e1 on each screen, snapshotId is p1, p2 ...; elements with the same name keep their position. */
private class ScriptedScreen(private vararg val screens: List<String>) : ScreenPort by FakeScreen() {
    val calls = mutableListOf<String>()
    var reads = 0
    var result: ActionResult = ActionResult.Ok()
    private fun build(i: Int) = ScreenSnapshot("p${i + 1}", "com.x", screens[minOf(i, screens.size - 1)].mapIndexed { n, name ->
        UiElement("@e${n + 1}", "button", name, 500, 100 + 200 * name.hashCode().mod(10), listOf(0, 0, 10, 10), null, true, false, false)
    }, 1080, 2400)
    override suspend fun snapshot(): ScreenSnapshot = build(reads++)
    override suspend fun peek(): ScreenSnapshot = build(maxOf(0, reads - 1))
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { calls += "tapRef $ref $snapshotId"; return result }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { calls += "type $ref $snapshotId"; return result }
    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult { calls += "clear $ref $snapshotId"; return result }
}

class ToolDispatcherStableRefTest {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c1", name, args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.refOf(name: String) =
        this["elements"]!!.jsonArray.map { it.jsonObject }.single { it.s("name") == name }.s("ref")

    @Test fun observeShowsModelRefsAndSnapshotIds() = runTest {
        val s = ScriptedScreen(listOf("Search", "Back"), listOf("New", "Search", "Back"))
        val d = toolDispatcher(s, stableRefs = true)
        val a = d.execute(call("phone_observe")).content
        val b = d.execute(call("phone_list_elements")).content
        assertEquals("p1", a.s("snapshotId")); assertEquals("p2", b.s("snapshotId"))
        assertEquals(a.refOf("Search"), b.refOf("Search"))
        assertEquals("@e3", b.refOf("New"))
    }

    @Test fun tapTranslatesToPortRef() = runTest {
        val s = ScriptedScreen(listOf("Search", "Back"), listOf("New", "Search", "Back"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        val r = d.execute(call("phone_tap", """{"ref":"@e2","snapshotId":"p2"}"""))
        // the model's @e2 (Back) is @e3 on the port's second screen
        assertEquals(listOf("tapRef @e3 p2"), s.calls)
        assertEquals("true", r.content.s("ok"))
        assertNull(r.content["relocated"])
        assertNull(r.content["portRef"]) // port refs are not given to the model
        assertEquals("@e3", r.record.s("portRef"))
        assertEquals("p2", r.record.s("portSnapshotId"))
        d.execute(call("phone_type_text", """{"ref":"@e1","snapshotId":"p2","text":"x"}"""))
        d.execute(call("phone_clear_text", """{"ref":"@e1","snapshotId":"p2"}"""))
        // Each successful action re-reads the post-action screen into its result, advancing the snapshot id the stabilizer translates against (p3 after the tap, p4 after typing)
        assertEquals(listOf("tapRef @e3 p2", "type @e2 p3", "clear @e2 p4"), s.calls)
    }

    @Test fun olderSnapshotStillCurrentIsRelocated() = runTest {
        val s = ScriptedScreen(listOf("Search", "Back"), listOf("New", "Search", "Back"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        val r = d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        assertEquals(listOf("tapRef @e2 p2"), s.calls)
        assertEquals("true", r.content.s("relocated"))
    }

    @Test fun staleRefReturnsStaleError() = runTest {
        val s = ScriptedScreen(listOf("Search", "Back"), listOf("New"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        for (args in listOf("""{"ref":"@e1","snapshotId":"p1"}""")) {
            val r = d.execute(call("phone_tap", args))
            assertEquals("ref_expired", r.content.s("error"))
            assertTrue("Read the screen again" in r.content.s("message"))
        }
        assertEquals("ref_expired", d.execute(call("phone_type_text", """{"ref":"@e2","snapshotId":"p1","text":"x"}""")).content.s("error"))
        assertTrue(s.calls.isEmpty())
    }

    @Test fun gateSeesModelRefsInTheirSnapshot() = runTest {
        val s = ScriptedScreen(listOf("Send", "Back"), listOf("New", "Send", "Back"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        val args = Json.parseToJsonElement("""{"ref":"@e1","snapshotId":"p2"}""").jsonObject
        val snap = d.interfaces.actionTarget(d.declared("phone_tap"), args).aimed
        assertNotNull(snap); assertEquals("p2", snap!!.snapshotId)
        assertEquals("Send", snap.elements.single { it.ref == "@e1" }.name)
        assertNotNull(IrreversibleDetector.classify("phone_tap", args, snap, d.interfaces.peek()))
        // old snapshotId but the ref is still on the latest screen: judged by the latest screen (what actually gets tapped is that element there)
        val old = Json.parseToJsonElement("""{"ref":"@e1","snapshotId":"p1"}""").jsonObject
        assertTrue(d.interfaces.actionTarget(d.declared("phone_tap"), old).aimed!!.elements.any { it.name == "New" })
        assertNotNull(IrreversibleDetector.classify("phone_tap", old, d.interfaces.actionTarget(d.declared("phone_tap"), old).aimed, d.interfaces.peek()))
    }

    @Test fun flagOffPassesRefsThrough() = runTest {
        val s = ScriptedScreen(listOf("Search"))
        val d = toolDispatcher(s)
        assertEquals("p1", d.execute(call("phone_observe")).content.s("snapshotId"))
        val r = d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        assertEquals(listOf("tapRef @e1 p1"), s.calls)
        assertNull(r.record["portRef"])
        assertNull(r.record["portSnapshotId"])
    }

    @Test fun runRecordKeepsBothRefs() {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(runId: String?, mediaId: Int, png: ByteArray) {}
        }
        fun reply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
        val m = FakeModel(
            reply(Part.ToolCall("a", "phone_observe", "{}")),
            reply(Part.ToolCall("b", "phone_observe", "{}")),
            reply(Part.ToolCall("c", "phone_tap", """{"ref":"@e2","snapshotId":"p2"}""")),
            com.example.shiina.core.testing.answerReply("Done"),
        )
        val s = ScriptedScreen(listOf("Search", "Back"), listOf("New", "Search", "Back"))
        kotlinx.coroutines.runBlocking {
            AgentLoop(m, toolDispatcher(s, stableRefs = true), "BASE", sink = sink).run("Take a look")
        }
        val tap = events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "phone_tap" }
        val rec = Json.parseToJsonElement(tap.resultJson).jsonObject
        assertEquals("@e3", rec.s("portRef")); assertEquals("p2", rec.s("portSnapshotId"))
        assertFalse(m.requests.any { msgs -> msgs.any { msg -> msg.parts.any { it is Part.ToolResult && "portRef" in it.content } } })
    }

    @Test fun gateBlockedResultRecordsPortRef() {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(runId: String?, mediaId: Int, png: ByteArray) {}
        }
        fun reply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
        val m = FakeModel(
            reply(Part.ToolCall("a", "phone_observe", "{}")),
            reply(Part.ToolCall("b", "phone_observe", "{}")),
            reply(Part.ToolCall("c", "phone_tap", """{"ref":"@e1","snapshotId":"p2"}""")),
            com.example.shiina.core.testing.answerReply("Not sent"),
        )
        val s = ScriptedScreen(listOf("Submit order", "Back"), listOf("New", "Submit order", "Back"))
        kotlinx.coroutines.runBlocking {
            AgentLoop(m, toolDispatcher(s, stableRefs = true), "BASE", sink = sink,
                confirmations = com.example.shiina.core.safety.gate.ConfirmationGate()).run("Take a look")
        }
        assertTrue(s.calls.isEmpty())
        val tap = events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "phone_tap" }
        val rec = Json.parseToJsonElement(tap.resultJson).jsonObject
        assertEquals("@e2", rec.s("portRef")); assertEquals("p2", rec.s("portSnapshotId"))
    }
}
