package com.example.shiina.core.tool

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.SystemPrompt
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.cap.sandbox.FakeSandbox
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.testing.fakeModel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tools come in two layers: the general tools that are always there plus each group's entry (short description); the first time a group is used the whole group is expanded (full text) and stays until the task ends;
 * the order is fixed, and expanding only changes the part from that group on; at the start the groups used in the previous turn and the workspace files carried along are expanded in advance.
 */
class ToolGroupsTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("g${++seq}", name, args)
    private fun all() = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" })
    private fun names(specs: List<ToolSpec>) = specs.map { it.name }

    /** What is sent to the model in chat only: the general tools (takeover, obstacle reporting and screen recall are not among them) plus each capability's entry. */
    private val chatOnly = listOf(
        "wait", "ask_user", "request_confirmation", "end_not_done",
        "phone_system_command", "phone_list_apps", "phone_launch_app", "phone_take_user_app", "phone_set_alarm", "phone_set_timer", "phone_add_calendar_event",
        "phone_calendar_bulk_insert", "web_navigate", "web_read_page", "run_command",
    )

    @Test fun chatOnlyGetsBaseAndEntries() {
        val d = all()
        assertEquals(chatOnly, names(d.offeredNow()))
        assertEquals(emptySet<String>(), d.expanded)
        // while collapsed an entry uses the short description, with the same parameters as the full text
        val now = d.offeredNow().associateBy { it.name }
        val full = d.definitions().associateBy { it.name }
        for (e in listOf("phone_launch_app", "phone_list_apps", "phone_set_alarm", "phone_set_timer", "phone_add_calendar_event", "phone_calendar_bulk_insert", "web_navigate", "web_read_page", "run_command")) {
            assertEquals(Prompts.entry(e), now.getValue(e).description)
            assertEquals(full.getValue(e).parametersJsonSchema, now.getValue(e).parametersJsonSchema)
            assertTrue(e, now.getValue(e).description.length < full.getValue(e).description.length)
        }
        // every tool is there (each group expanded)
        assertTrue(names(d.definitions()).containsAll(listOf("phone_tap", "web_tap", "read_file", "hand_to_user", "handle_obstacle", "view_past_screens")))
    }

    /**
     * Tools that work without a screen must still be known to the model while their group is folded: either they are an entry themselves, or the entry descriptions sent to the model or the system prompt name them.
     * A missing one makes the model try other tools instead (#1045: phone_system_command was invisible, so it ran pm and settings through the sandbox's run_command and reported that no channel existed).
     * Tools that need a screen read, or an app or web page opened first, are not in this list; the entry description says the group brings out the screen tools.
     */
    @Test fun offScreenToolsAreNamedWhileTheirGroupIsFolded() {
        val d = allCapabilitiesDispatcher()
        val now = d.offeredNow()
        val shown = names(now).toSet()
        val folded = (now.map { it.description } + d.promptSections(now)).joinToString("\n")
        val unnamed = d.definitions().map { it.name }
            .filter { it !in shown && d.offScreen(it) && !Regex("\\b$it\\b").containsMatchIn(folded) }
        assertEquals(emptyList<String>(), unnamed)
        // the Android shell and the sandbox are told apart: the phone's shell is there even while collapsed, and the sandbox entry says it is not the phone's own shell
        assertTrue("phone_system_command" in shown)
        assertTrue(now.first { it.name == "run_command" }.description.contains("not the phone's own Android shell"))
    }

    @Test fun entryCallExpandsItsGroup() = runTest {
        val d = all()
        val r = d.execute(call("phone_launch_app", """{"package":"com.x"}""")).content
        assertTrue("phone" in r["moreTools"]!!.jsonPrimitive.content)
        assertEquals(setOf("phone"), d.expanded)
        val now = d.offeredNow()
        // the whole group and the general tools that only exist with a screen have arrived, and the entry is back to its full text
        assertTrue(names(now).containsAll(listOf("phone_observe", "phone_tap", "hand_to_user", "handle_obstacle", "view_past_screens")))
        assertEquals(d.definitions().single { it.name == "phone_launch_app" }, now.single { it.name == "phone_launch_app" })
        // web and sandbox are still collapsed
        assertFalse("web_tap" in names(now))
        assertEquals(Prompts.entry("web_navigate"), now.single { it.name == "web_navigate" }.description)
        // the second call says nothing more
        assertNull(d.execute(call("phone_launch_app", """{"package":"com.x"}""")).content["moreTools"])
        assertEquals(setOf("phone"), d.used)
    }

    @Test fun readersAloneDoNotExpand() = runTest {
        val d = all()
        d.execute(call("phone_list_apps"))
        // setting an alarm or a timer is enough on its own: the phone group is not expanded
        d.execute(call("phone_set_alarm", """{"hour":9,"minute":40}"""))
        d.execute(call("phone_set_timer", """{"seconds":600}"""))
        d.execute(call("phone_calendar_bulk_insert", """{"events":[{"title":"t","start":"2026-11-02T14:30"}]}"""))
        d.execute(call("web_read_page", """{"url":"https://example.com"}"""))
        assertEquals(emptySet<String>(), d.expanded)
        assertEquals(emptySet<String>(), d.used)
        assertEquals(chatOnly, names(d.offeredNow()))
    }

    @Test fun collapsedToolCalledFromMemoryRunsAndExpands() = runTest {
        val d = all()
        // the model never saw phone_observe (the phone group is collapsed) and called it from memory: it runs as usual and the phone group expands
        val r = d.execute(call("phone_observe")).content
        assertEquals("true", r["ok"]!!.jsonPrimitive.content)
        assertTrue(r["moreTools"] != null)
        assertEquals(setOf("phone"), d.expanded)
        // wrong arguments expand it too: next time the full text is visible to correct them
        val w = d.execute(call("web_tap", """{"bogus":1}""")).content
        assertEquals("false", w["ok"]!!.jsonPrimitive.content)
        assertTrue(w["moreTools"] != null)
        assertEquals(setOf("phone", "web"), d.expanded)
    }

    @Test fun orderIsFixedAndExpandingOnlyChangesFromItsGroup() = runTest {
        val d = all()
        val collapsed = d.offeredNow()
        d.execute(call("web_navigate", """{"url":"https://example.com"}"""))
        val web = d.offeredNow()
        d.execute(call("phone_launch_app", """{"package":"com.x"}"""))
        val both = d.offeredNow()
        d.execute(call("run_command", """{"command":"ls"}"""))
        val everything = d.offeredNow()
        // the always-present ones stay first, word for word
        val base = collapsed.takeWhile { it.name !in setOf("phone_system_command", "phone_list_apps", "phone_launch_app") }
        for (l in listOf(web, both, everything)) assertEquals(base, l.take(base.size))
        // web first then phone is the same as the other way round: the order depends on the group only, not on which was expanded first
        assertEquals(both, toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" }).also {
            it.expand("phone"); it.expand("web")
        }.offeredNow())
        // expanding the sandbox (last in order) only changes the end: the phone and web groups before it stay word for word
        val runCommandAt = both.indexOfFirst { it.name == "run_command" }
        assertEquals(both.take(runCommandAt), everything.take(runCommandAt))
        // every group expanded: that is all the tools (ordered by group)
        assertEquals(d.definitions().map { it.name }.toSet(), names(everything).toSet())
        assertEquals(everything, d.offeredNow(all = true))
        // the group of general tools that need a screen sits after the always-present ones and before the phone group
        val i = names(everything)
        assertTrue(i.indexOf("end_not_done") < i.indexOf("hand_to_user") && i.indexOf("view_past_screens") < i.indexOf("phone_observe"))
    }

    @Test fun batchSpecGoesWithScreenGroups() {
        val d = all()
        val batch = ToolSpec("do_steps", "d", "{}")
        assertFalse("do_steps" in names(d.offeredNow(listOf(batch))))
        d.expand("sandbox")
        assertFalse("do_steps" in names(d.offeredNow(listOf(batch))))
        d.expand("web")
        val now = names(d.offeredNow(listOf(batch)))
        // it sits at the end of the group of general tools that need a screen, followed by the phone group (collapsed, entries only)
        assertEquals(now.indexOf("handle_obstacle") + 1, now.indexOf("do_steps"))
        assertEquals("phone_system_command", now[now.indexOf("do_steps") + 1])
    }

    @Test fun preloadRules() {
        // the groups used in the previous turn
        assertEquals(listOf("phone", "web"), all().preload("take another look", listOf("web", "phone")))
        // workspace files carried along (an attachment line writes a path under /workspace)
        assertEquals(listOf("sandbox"), all().preload("summarize this\nAttachment:/workspace/inbox/a.pdf(12 KB)", emptyList()))
        // asked from the browser page about that page: it is already the current tab
        val page = com.example.shiina.core.agent.AttachedPage.compose(com.example.shiina.core.agent.AttachedPage.Page("https://shop.example.com/", "Shop"), "pick one")
        assertEquals(listOf("web"), all().preload(page, emptyList()))
        // the device does not support the sandbox: nothing is expanded
        val none = toolDispatcher(FakeScreen(), sandbox = FakeSandbox(SandboxStatus.Unsupported("x86")), workspace = { "w" })
        assertEquals(emptyList<String>(), none.preload("Attachment:/workspace/inbox/a.pdf", listOf("sandbox")))
        // groups this task does not have are not expanded; with nothing at all everything stays collapsed
        assertEquals(emptyList<String>(), toolDispatcher(FakeScreen()).preload("take a look", listOf("web")))
        assertEquals(emptyList<String>(), all().preload("how much is 1+1", emptyList()))
    }

    @Test fun loopPreloadsFromPreviousTurnAndRecordsUsedGroups() = runTest {
        val m = fakeModel("main") { call("phone_launch_app", "package" to "com.x"); answer("done") }
        val loop = AgentLoop(m, all(), SystemPrompt.identity())
        loop.run("open it and take a look")
        assertEquals(setOf("phone"), loop.usedGroups)
        // the next turn carries "the phone was used last turn": the very first request already has the whole phone group and the phone section
        val m2 = fakeModel("main") { answer("ok") }
        AgentLoop(m2, all(), SystemPrompt.identity()).run("take another look", listOf(Turn("open it and take a look", "done", "succeeded", groups = loop.usedGroups.toList())))
        val first = m2.requests.first()
        assertTrue("phone_tap" in first.tools.map { it.name })
        assertFalse("web_tap" in first.tools.map { it.name })
        assertTrue(SystemPrompt.read("phone").lineSequence().first() in first.system)
    }

    @Test fun childAndScheduledRunsUseTheSameLayers() = runTest {
        // a parallel child task has web and sandbox (no phone screen): like the main task it only gets entries, expanded when used
        val child = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" },
            runSpec = RunSpec(RunId("c"), "look up", "t", provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended),
                capabilities = setOf("web", "sandbox"), parallelChild = true))
        val start = names(child.offeredNow())
        assertEquals(listOf("web_navigate", "web_read_page"), start.filter { it.startsWith("web_") || it.startsWith("phone_") })
        assertTrue("run_command" in start)
        assertTrue(child.expanded.isEmpty())
        child.execute(call("web_navigate", """{"url":"https://example.com"}"""))
        assertEquals(setOf("web"), child.expanded)
        assertTrue("web_observe" in names(child.offeredNow()) && "web_tap" in names(child.offeredNow()))
        // a trigger-started task (nobody present): no takeover, and the rest is layered the same way
        val scheduled = toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = RunSpec(RunId("s"), "look up", "t",
            provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended)))
        assertFalse("phone_observe" in names(scheduled.offeredNow()))
        scheduled.execute(call("phone_launch_app", """{"package":"com.x"}"""))
        val now = names(scheduled.offeredNow())
        assertTrue("phone_observe" in now && "handle_obstacle" in now && "hand_to_user" !in now)
    }
}