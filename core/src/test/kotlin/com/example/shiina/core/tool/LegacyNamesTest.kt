package com.example.shiina.core.tool

import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.assembly.legacyNames
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.memory.MemoryContext
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.core.model.Part
import com.example.shiina.core.learn.replay.Anchors
import com.example.shiina.core.learn.replay.Route
import com.example.shiina.core.learn.replay.RouteStep
import com.example.shiina.core.learn.replay.withCurrentToolNames
import com.example.shiina.core.learn.skills.InMemoryPersonalSkills
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.SkillStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Things read in from before the rename are mapped to the current names by the old-name table; calling an old name only hints, it is not executed on the model's behalf. */
class LegacyNamesTest {
    @Test fun unknownLegacyCallNamesTheReplacementAndDoesNothing() = runTest {
        val screen = FakeScreen()
        val d = toolDispatcher(screen, web = FakeWebPort())
        val r = d.execute(Part.ToolCall("c", "tap", """{"x":1,"y":1}""")).content
        assertEquals("unknown_tool", r["error"]!!.jsonPrimitive.content)
        val m = r["message"]!!.jsonPrimitive.content
        assertTrue(m, "phone_tap or web_tap" in m && "renamed" in m)
        assertTrue(screen.calls.isEmpty())
        // when only the phone is provided, only the phone one is hinted
        val phoneOnly = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "browser_navigate", "{}")).content
        assertFalse(phoneOnly["message"]!!.jsonPrimitive.content.contains("renamed"))
        val launch = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "launch_app", "{}")).content["message"]!!.jsonPrimitive.content
        assertTrue(launch, "phone_launch_app" in launch)
    }

    // the retired finish: places that called it in saved skills and practices are rewritten to how it is done now; when the model calls it, it is told how to finish now
    @Test fun retiredFinishIsRewrittenAndExplained() = runTest {
        val legacy = legacyNames()
        val zh = legacy.rewrite("after checking, call finish to hand over the result")
        assertFalse(zh, "finish" in zh)
        assertTrue(zh, "reply to the user with your answer as text" in zh)
        val en = legacy.rewrite("When done, call `finish` with the price. The page may finish loading slowly.")
        assertTrue(en, "When done, reply to the user with your answer as text" in en)
        // a finish that is not calling a tool (the English verb) is left alone
        assertTrue(en, "may finish loading" in en)
        val r = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "finish", """{"answer":"x"}""")).content
        val m = r["message"]!!.jsonPrimitive.content
        assertTrue(m, "no tool 'finish'" in m && "without calling any tool" in m)
    }

    // the retired phone_ask_app_ai: places that called it in old records and skills are rewritten to how it is done now; when the model calls it, it is told it is gone
    @Test fun retiredAskAppAiIsRewrittenAndExplained() = runTest {
        val zh = legacyNames().rewrite("first ask `phone_ask_app_ai`")
        assertFalse(zh, "phone_ask_app_ai" in zh)
        assertTrue(zh, "read the app's own screens yourself" in zh)
        val m = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "phone_ask_app_ai", "{}")).content["message"]!!.jsonPrimitive.content
        assertTrue(m, "no tool 'phone_ask_app_ai'" in m)
    }

    @Test fun storedRoutesGetTheRoutableName() {
        val none = Anchors(null, emptyList())
        val r = Route("r", "t", 0, listOf("com.a"), emptyMap(), listOf(
            RouteStep("launch_app", "{}", null, none, none), RouteStep("tap", "{}", null, none, none), RouteStep("phone_back", "{}", null, none, none),
        ), lastUsedMs = 1)
        assertEquals(listOf("phone_launch_app", "phone_tap", "phone_back"), r.withCurrentToolNames(legacyNames(), knownTools()).steps.map { it.tool })
    }

    @Test fun personalSkillsAndProceduresAreRewrittenWhenLoaded() {
        val md = "---\nname: notes\ndescription: d\n---\n## Steps\n1. open with `launch_app`, create with `tap`"
        val catalog = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), InMemoryPersonalSkills(PersonalSkill("notes", md, SkillStatus.active, null, null, 0, emptyList())), legacyNames()::rewrite)
        val text = catalog.fullText(catalog.items.first { it.name == "notes" })!!
        assertTrue(text, "`phone_launch_app`" in text && "`phone_tap` / `web_tap`" in text)
        val item = MemoryItem("m1", MemoryKind.procedure, "open Notes and launch_app first, then search", listOf("Notes"), MemorySource("manual", atMs = 0), MemoryStatus.active, pinned = true, createdAt = 0, updatedAt = 0)
        val block = MemoryContext.build(listOf(item), "open Notes", null, legacyNames()::rewrite)
        assertTrue(block.message.orEmpty(), "phone_launch_app" in block.message.orEmpty())
    }

    // second rename: old names that were renamed wholesale hint the new name when called, and are swapped for it in text
    @Test fun movedNamesAreHintedAndRewritten() = runTest {
        val d = toolDispatcher(FakeScreen(), web = FakeWebPort())
        fun hint(name: String) = d.legacy.replacements(name)
        assertEquals(listOf("end_not_done"), hint("report_failure"))
        assertEquals(listOf("hand_to_user"), hint("user_takeover"))
        assertEquals(listOf("ask_user"), hint("request_input"))
        assertEquals(listOf("handle_obstacle"), hint("report_barrier"))
        assertEquals(listOf("view_past_screens"), hint("recall_screenshot"))
        assertEquals(listOf("run_bundled_script"), hint("run_script"))
        assertEquals(listOf("phone_list_elements"), hint("phone_dump_elements"))
        assertEquals(listOf("web_diagnose"), hint("web_check_screen"))
        // the earliest generation's names shared by several screens map straight to the current ones
        assertEquals(setOf("phone_find_visually", "web_find_visually"), hint("locate_on_screen").toSet())
        assertEquals(setOf("phone_describe", "web_describe"), hint("screen_description").toSet())
        val m = d.execute(Part.ToolCall("c", "report_failure", """{"message":"x"}""")).content["message"]!!.jsonPrimitive.content
        assertTrue(m, "end_not_done" in m && "renamed" in m)
        val text = legacyNames().rewrite("first phone_dump_elements, if that fails call `user_takeover`, then phone_check_screen")
        assertEquals("first phone_list_elements, if that fails call `hand_to_user`, then phone_diagnose", text)
    }

    // old names split into knowledge and skill: pick the matching one by kind or name prefix, and hint both when it cannot be told
    @Test fun splitNamesPickByKind() = runTest {
        val d = toolDispatcher(FakeScreen(), skills = GuideCatalog.loadBundled())
        suspend fun message(name: String, args: String) = d.execute(Part.ToolCall("c", name, args)).content["message"]!!.jsonPrimitive.content
        val app = message("find_skills", """{"query":"food delivery","kind":"app"}""")
        assertTrue(app, "knowledge_search" in app && "skill_search" !in app)
        val skill = message("find_skills", """{"query":"documents","kind":"skill"}""")
        assertTrue(skill, "skill_search" in skill && "knowledge_search" !in skill)
        val either = message("find_skills", """{"query":"food delivery"}""")
        assertTrue(either, "knowledge_search or skill_search" in either)
        val site = message("skill_view", """{"name":"site:jd.com"}""")
        assertTrue(site, "knowledge_read" in site && "skill_read" !in site)
        val personal = message("skill_view", """{"name":"personal:my-trip"}""")
        assertTrue(personal, "skill_read" in personal && "knowledge_read" !in personal)
        val bare = message("skill_view", """{"name":"meituan"}""")
        assertTrue(bare, "knowledge_read or skill_read" in bare)
        // in saved text it cannot be told which one, so both are written
        assertEquals("use `knowledge_read` / `skill_read` to read the whole thing", legacyNames().rewrite("use `skill_view` to read the whole thing"))
    }

    // run records written before the rename: old names resolve to the current tools
    @Test fun recordedOldNamesResolve() {
        val tools = com.example.shiina.core.assembly.recordedTools()
        assertEquals(Verb.EndNotDone, tools.verb("report_failure"))
        assertEquals(Verb.ListElements, tools.verb("phone_dump_elements"))
        assertEquals(Verb.ListElements, tools.verb("dump_elements"))
        assertEquals(Verb.HandToUser, tools.verb("user_takeover"))
    }
}
