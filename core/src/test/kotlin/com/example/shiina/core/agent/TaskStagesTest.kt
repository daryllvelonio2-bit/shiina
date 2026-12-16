package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.learn.knowledge.KnowledgeStore
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TaskStagesTest {
    private val coffee = "Open Amap to find the exact address, open Dianping to search for a cafe within 1 km and note the name of the most popular one, then go to Xiaohongshu to summarise the top five notes about which coffee people recommend."
    private val amap = "com.autonavi.minimap"
    private val dianping = "com.dianping.v1"
    private val xhs = "com.xingin.xhs"
    // Ordinary words in the coffee request can also be launcher app names.
    private val installed = listOf(amap to "Amap", dianping to "Dianping", xhs to "Xiaohongshu",
        "example.search" to "Search", "example.notes" to "Notes")
    private fun stages(words: String) = TaskStages().apply { prepare(words, emptyList(), emptyList()) }

    @Test fun coffeeFollowsTaskToolsWithoutAnyProgressReports() = runTest {
        var pkg = "android"
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
                pkg = packageName
                return ActionResult.Ok()
            }
            override suspend fun snapshot() = ScreenSnapshot("page", pkg, emptyList(), 1080, 2400)
            override suspend fun peek() = snapshot()
        }
        fun launch(p: String) = ModelReply(listOf(Part.ToolCall(p, "phone_launch_app", """{"package":"$p"}""")), StopReason.ToolUse, null)
        val model = FakeModel(launch(amap), launch(dianping), launch(xhs), answerReply("search finished"))
        val seen = mutableListOf<String>()
        lateinit var tracker: TaskStages
        tracker = TaskStages { seen += tracker.current!!.compact }
        val end = AgentLoop(model, toolDispatcher(screen), "base", stages = tracker, reviewFinalAnswer = false,
            installedApps = { installed }, knowledge = KnowledgeStore(KnowledgeStore.loadBundled())).run(coffee)
        assertTrue(end.toString(), end is TaskState.Succeeded)
        assertEquals(listOf("1/3", "2/3", "3/3"), seen)
        assertEquals(4, model.requests.size)
    }

    @Test fun incidentalAppNamesAreNotNavigationButGenuinelyNamedNotesStillCount() {
        fun first(words: String, apps: List<Pair<String, String>> = installed): String? =
            TaskStages().apply { prepare(words, apps, emptyList()) }.current?.compact
        assertEquals("1/3", first(coffee))
        assertEquals("1/3", first(coffee, installed.filter { it.second != "Notes" }))
        assertEquals("1/3", first(coffee, installed.filter { it.second != "Search" }))
        assertEquals("1/2", first("open Notes and write an outline, then go to Xiaohongshu to read up"))
        assertEquals("1/3", first("Amap Dianping Xiaohongshu"))
        assertNull(first("find a shop in Amap or Dianping, then go to Xiaohongshu to read up"))
        assertNull(first("what is the difference between Amap, Dianping and Xiaohongshu"))
        assertNull(first("compare Amap, Dianping and Xiaohongshu"))
    }

    @Test fun fallbackCanAdvanceAcrossKnownAppsEvenWhenTheModelNeverReportsAStage() = runTest {
        val tracker = stages("find me a cafe that works for meeting someone")
        val model = FakeModel(answerReply("""[
            {"goal":"confirm the address","label":"Check","app":"amap"},
            {"goal":"choose a cafe","label":"Choose store","app":"dianping"},
            {"goal":"read the notes","label":"Guide","app":"xiaohongshu"},
            {"goal":"organise the recommendation","label":"Summarize","app":"xiaohongshu"}]"""))
        tracker.planIfNeeded("find me a cafe that works for meeting someone", model)
        fun observe(pkg: String, ok: Boolean = true) = tracker.action(Verb.Observe, buildJsonObject {},
            ToolExecution(buildJsonObject { put("ok", ok) }, place = Place.app(pkg)))
        assertEquals("1/4", tracker.current?.compact)
        observe(amap)
        observe(xhs)
        observe(dianping, ok = false)
        assertEquals("1/4", tracker.current?.compact)
        observe(dianping)
        assertEquals("2/4", tracker.current?.compact)
        observe(amap)
        observe(xhs)
        repeat(3) { observe(xhs) }
        assertEquals("3/4", tracker.current?.compact)
        tracker.reported(4)
        assertEquals("4/4", tracker.current?.compact)
    }

    @Test fun onlyTaskOwnedEvidenceOfNextAppCanAdvanceAnExplicitPlan() {
        val tracker = stages(coffee)
        fun launch(p: String, failed: Boolean = false) = tracker.action(Verb.LaunchApp,
            buildJsonObject { put("package", p) }, ToolExecution(buildJsonObject { put("ok", !failed) }))
        fun observe(place: Place) = tracker.action(Verb.Observe, buildJsonObject {},
            ToolExecution(buildJsonObject { put("ok", true) }, place = place))
        launch(xhs)
        launch(dianping, failed = true)
        launch("android")
        tracker.reported(2)
        observe(Place.site(dianping))
        assertEquals(1, tracker.current!!.number)
        observe(Place.app(dianping))
        launch(amap)
        assertEquals("2/3", tracker.current!!.compact)
        launch(xhs)
        assertEquals("3/3", tracker.current!!.compact)
        assertEquals("1/3", stages(coffee).current!!.compact)
    }

    @Test fun usesNamedOrderAliasesAndTheLocalRailwayAction() {
        assertEquals("1/3", stages("first check tickets on China Railway 12306, then look at hotels on Ctrip, finally find a guide on Xiaohongshu").current?.compact)
        assertEquals("1/2", stages("use 12306 to refund a ticket, then book a hotel on Ctrip").current?.compact)
        assertEquals("1/2", stages("12306 → Ctrip").current?.compact)
        assertEquals("China Railway 12306", stages("12306 → Ctrip").current?.detail)
        assertEquals("1/2", stages("Ctrip → 12306").current?.compact)
        assertEquals("1/3", stages("look up cafes in this order: Amap, Dianping, Xiaohongshu").current?.compact)
        assertEquals("1/3", stages("12306 tickets, Ctrip hotels, Xiaohongshu guides").current?.compact)
        assertEquals("1/2", stages("12306 refund rules, Ctrip hotels").current?.compact)
        assertNull(stages("which of Amap, Dianping and Xiaohongshu is better to use").current)
        assertNull(stages("you can use Ctrip or Xiaohongshu to find a guide").current)
        assertNull(stages("before opening Ctrip, go to Xiaohongshu for a guide").current)
        assertNull(stages("the difference between Ctrip and Xiaohongshu").current)
        val tracker = TaskStages()
        tracker.prepare("use Notely to write an outline, then open Calendar to pick a date", listOf("example.notes" to "Notely", "example.cal" to "Calendar"), emptyList())
        assertEquals("1/2", tracker.current?.compact)
    }

    @Test fun ambiguousTaskUsesOneToolFreePlanAndCanChangeOutcomeWithinOneApp() = runTest {
        fun wait(step: Int, say: String) = ModelReply(listOf(Part.Text(say), Part.ToolCall("c$step", "wait", """{"seconds":0.1}""")), StopReason.ToolUse, null)
        val model = FakeModel(wait(1, "starting"), answerReply("""[{"label":"Check","goal":"check remaining tickets"},{"label":"Compare","goal":"compare ticket prices"}]"""),
            wait(2, """<task_progress>{"stage":2}</task_progress>start comparing"""), answerReply("organised"))
        val seen = mutableListOf<String>()
        lateinit var tracker: TaskStages
        tracker = TaskStages { seen += tracker.current!!.compact }
        val end = AgentLoop(model, toolDispatcher(FakeScreen()), "base", stages = tracker, reviewFinalAnswer = false).run("plan my weekend trip")
        assertTrue(end.toString(), end is TaskState.Succeeded)
        assertEquals(listOf("1/2", "2/2"), seen)
        assertEquals(emptyList<String>(), model.offeredTools[1])
        assertTrue(model.requests[2].last().parts.filterIsInstance<Part.Text>().any { "compare ticket prices" in it.text })
        assertTrue(CompletionPlanBlock.extract("""<task_progress>{"stage":2}</task_progress>""").updates.isEmpty())
    }

    @Test fun missingOrMalformedPlansNeverInventTotalsAndUnknownLabelsStayOffChip() = runTest {
        for (raw in listOf("bad", "[]", """[{"label":"Check"}]""")) {
            val tracker = stages("look it up")
            val model = FakeModel(answerReply(raw))
            repeat(2) { tracker.planIfNeeded("look it up", model) }
            assertNull(tracker.current)
            assertEquals(1, model.requests.size)
        }
        val tracker = stages("look it up")
        tracker.planIfNeeded("look it up", FakeModel(answerReply("""[{"goal":"first stage","label":"Mr Zhang"},{"goal":"second stage","label":"check"}]""")))
        assertEquals("1/2", tracker.current!!.compact)
        for (n in listOf(0, 3, 1)) tracker.reported(n)
        assertEquals(1, tracker.current!!.number)
        tracker.reported(2)
        tracker.reported(1)
        assertEquals(2, tracker.current!!.number)
    }
}