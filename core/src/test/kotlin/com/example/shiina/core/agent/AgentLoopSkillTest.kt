package com.example.shiina.core.agent

import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.learn.skills.InMemoryPersonalSkills
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.learn.skills.personalSkill
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

class AgentLoopSkillTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun call(name: String, args: String = "{}") = Part.ToolCall("k$name${args.hashCode()}", name, args)
    private fun reply(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val finish = com.example.shiina.core.testing.answerReply("ok")
    private val bundled = GuideCatalog.loadBundled()

    private class Run(val requests: List<List<Message>>, val events: List<RunEvent>)

    private fun run(task: String, vararg personal: PersonalSkill, recommend: Boolean = true, script: List<Any> = listOf(finish)): Run {
        val catalog = GuideCatalog.withPersonal(bundled, InMemoryPersonalSkills(*personal))
        val model = FakeModel(*script.toTypedArray())
        val sink = ListSink()
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), skills = catalog), "B", sink = sink,
                skills = catalog, recommendSkills = recommend).run(task)
        }
        return Run(model.requests, sink.events)
    }

    private fun List<Message>.userTexts() = filter { it.role == Role.User }.map { it.plainText() }
    private fun List<Message>.index() = userTexts().filter { it.startsWith(SKILL_INDEX_HEADER) || it.startsWith(KNOWLEDGE_INDEX_HEADER) }
    private fun List<Message>.skillLines() = index().flatMap { it.substringAfter(SKILL_INDEX_HEADER + "\n", "").lines() }.filter { it.startsWith("- ") }
    private val zhihu = personalSkill("zhihu-collections", display = "Zhihu collections", description = "open my Zhihu collections and count the folders and items",
        extraMeta = "aliases: [Zhihu collections, my collections, collection item counts]\n", body = "## Entry\nOpen the app\n")

    @Test fun knowledgeIndexStillByTaskWords() {
        val r = run("check phones on Xianyu, then message Xiao Wang on WeChat, then search on Zhihu")
        val idx = r.requests.first().index().single()
        // Knowledge and skills, each under its own heading (the heading says which tool reads the full text)
        assertTrue(idx.lines().first() == KNOWLEDGE_INDEX_HEADER && idx.lines().any { it.startsWith("- app:xianyu(Xianyu):") })
        assertTrue(SKILL_INDEX_HEADER in idx.lines())
        // The index lines come after the task text itself
        val texts = r.requests.first().userTexts()
        assertTrue(texts.indexOf(idx) > texts.indexOfFirst { it.startsWith("check phones on Xianyu") })
    }

    // Not one literal word matches the target or the skill names: every skill is listed anyway, the model judges from the descriptions
    @Test fun allSkillsListedEvenWithoutSharedWords() {
        val r = run("How many collections did I make on Zhihu? Which collection has the most items?", zhihu, personalSkill("a-trip", display = "My trips"))
        val lines = r.requests.first().skillLines()
        val builtIn = bundled.items.filter { it.kind == "skill" }.map { it.name }.sorted()
        assertEquals(builtIn.map { "skill:$it" } + listOf("personal:a-trip", "personal:zhihu-collections"), lines.map { it.removePrefix("- ").substringBefore('(') })
        assertTrue(lines.contains("- personal:zhihu-collections(Zhihu collections):open my Zhihu collections and count the folders and items"))
        // Ones with nothing to do with the task are listed too: no literal picking
        assertTrue(run("turn the screen brightness up a bit", zhihu).requests.first().skillLines().any { it.startsWith("- personal:zhihu-collections(") })
    }

    @Test fun suspendedAndPendingNotListedTrialMarked() {
        val store = InMemoryPersonalSkills(zhihu.copy(status = SkillStatus.trial), personalSkill("old-one", status = SkillStatus.suspended))
        store.putPending("d1", personalSkill("draft-one"))
        val catalog = GuideCatalog.withPersonal(bundled, store)
        val lines = GuideRecommender.index(catalog, "whatever")!!.lines()
        assertTrue(lines.any { it.startsWith("- personal:zhihu-collections(Zhihu collections):[unverified") })
        assertTrue(lines.none { "old-one" in it || "draft-one" in it })
    }

    // Only the index is given at the start; a personal skill's full text is read by the model itself with skill_read
    @Test fun noPersonalFullTextAtStart() {
        val mine = personalSkill("lao-ma-msg", body = "## Entry\nopen WeChat and find Mom", display = "message Mom")
        val r = run("message Mom to say I will be a bit late", mine)
        val first = r.requests.first()
        assertTrue(first.userTexts().none { "open WeChat and find Mom" in it })
        assertTrue(first.userTexts().any { "- personal:lao-ma-msg(message Mom):" in it })
        assertTrue(r.events.none { it is RunEvent.SkillUsed })
    }

    @Test fun skillReadOfPersonalRecordsSkillUsed() {
        val r = run("How many collections did I make on Zhihu?", zhihu, personalSkill("my-trip", display = "My trips"), script = listOf(
            reply(call("skill_read", """{"name":"zhihu-collections"}""")),
            reply(call("knowledge_read", """{"name":"app:wechat"}""")), // built-in ones are not recorded
            finish,
        ))
        // The full text is given by the skill_read result
        assertTrue(r.requests.last().any { m -> m.parts.any { it is Part.ToolResult && "Open the app" in it.content } })
        val used = r.events.filterIsInstance<RunEvent.SkillUsed>().map { it.name to it.how }
        assertEquals(listOf("zhihu-collections" to "viewed"), used)
    }

    // Long bundled skills are read in full: the miniapp-authoring Creating
    // section sits past the old 12,000-char cut, so truncating hid the
    // manifest/files requirement from the agent entirely.
    @Test fun longBundledSkillIsNotTruncated() {
        val v = bundled.view("miniapp-authoring", among = com.example.shiina.core.learn.knowledge.SKILL_KINDS)
        assertTrue(v is com.example.shiina.core.learn.knowledge.GuideView.Found)
        v as com.example.shiina.core.learn.knowledge.GuideView.Found
        assertTrue(!v.truncated)
        assertTrue("## Creating" in v.content)
        assertTrue("placeholderUi" in v.content)
    }

    @Test fun indexOffWhenRecommendDisabled() {
        val off = run("message Mom", personalSkill("lao-ma-msg", display = "message Mom"), recommend = false)
        assertTrue(off.requests.first().index().isEmpty())
    }
}