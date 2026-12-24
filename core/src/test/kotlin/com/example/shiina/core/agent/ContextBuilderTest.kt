package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.model.Author
import com.example.shiina.core.learn.knowledge.KnowledgeEntry
import com.example.shiina.core.learn.knowledge.Link
import com.example.shiina.core.learn.knowledge.Surface
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import com.example.shiina.core.testing.TOOLS
import com.example.shiina.core.assembly.toolDispatcher

class ContextBuilderTest {
    private fun app(name: String, body: String = "Body of $name", pkg: String = "p.$name", links: List<Link> = emptyList()) =
        KnowledgeEntry(name, "Shows $name", Surface.Android, listOf(pkg), emptyList(), listOf(name), null, "", body, links = links)
    private fun site(name: String, domain: String) =
        KnowledgeEntry(name, "Site $name", Surface.Web, emptyList(), listOf(domain), listOf(name), null, "", "Body of $name")
    private fun text(m: Message) = (m.parts.single() as Part.Text).text
    private val utc = ZoneId.of("UTC")

    @Test fun envelopeCarriesKindSourceTrustAndRoundTrips() {
        val m = ContextBuilder().notice("step self-check", "a body holding </context> does not close the block early")
        val t = text(m)
        assertEquals(Role.User, m.role)
        assertTrue(t, t.startsWith("<context kind=\"notice\" source=\"step self-check\" trust=\"${Trust.Shiina.label}\">\n"))
        assertTrue(t.endsWith("\n</context>"))
        assertEquals(1, Regex("</context>").findAll(t).count())
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(m))
        assertEquals("step self-check", ContextBuilder.sourceOf(m))
        assertEquals("a body holding <\\/context> does not close the block early", ContextBuilder.bodyOf(m))
        // The user's own words and tool results are not context
        assertNull(ContextBuilder.kindOf(Message(Role.User, listOf(Part.Text("Check the weather for me")), Author.Shiina)))
        assertNull(ContextBuilder.kindOf(Message(Role.Tool, listOf(Part.ToolResult("c", ContextBuilder.envelope(ContextKind.Notice, "x", "y"), false)), Author.Shiina)))
        assertNull(ContextBuilder.kindOf(Message(Role.User, listOf(Part.Text("<context kind=\"unknown\" source=\"x\">\n\n</context>")), Author.Shiina)))
    }

    // IMP-160: closing-tag escape is case-insensitive (uppercase/spaced forms too).
    @Test fun envelopeEscapesUppercaseCloseTag() {
        val t = text(ContextBuilder().notice("step self-check", "a body holding </CONTEXT> and < / context > must not close early"))
        assertEquals(1, Regex("</context>", RegexOption.IGNORE_CASE).findAll(t).count())
        assertTrue(t, t.contains("<\\/context>"))
        assertTrue(text(ContextBuilder().notice("s", "x </Context> y")).contains("x <\\/context> y"))
    }

    @Test fun startOrdersMessagesAndOnlyTaskIsPlain() {
        val s = ContextBuilder().start(
            "Check the weather for me", priorTurns = "Earlier", memory = "Memory", channel = "Available channels:…",
            knowledge = listOf(app("a"), site("s", "s.example.com")), knowledgeNote = "(note)", skillsIndex = "Index",
        )
        assertEquals(
            listOf(ContextKind.PriorTurns, ContextKind.Memory, null, ContextKind.Channel,
                ContextKind.AppKnowledge, ContextKind.SiteKnowledge, ContextKind.SkillsIndex),
            s.messages.map { ContextBuilder.kindOf(it) },
        )
        assertEquals("Check the weather for me", text(s.messages[2]))
        assertTrue(s.messages.all { it.role == Role.User })
        assertEquals("(note)\nBody of a", ContextBuilder.bodyOf(s.messages[4]))
        assertEquals("Shows a · p.a", ContextBuilder.sourceOf(s.messages[4]))
        assertEquals("Site s · s.example.com", ContextBuilder.sourceOf(s.messages[5]))
        assertEquals("Index", ContextBuilder.bodyOf(s.messages[6]))
        assertEquals(listOf("a", "s"), s.knowledge.map { it.name })
        // Reference material is marked as possibly out of date; memory is marked as something the user said earlier
        assertTrue(Trust.Reference.label in text(s.messages[4]) && Trust.UserMemory.label in text(s.messages[1]))
    }

    @Test fun startCarriesMiniAppsIndex() {
        val s = ContextBuilder().start("Note this down", memory = "Memory", knowledge = listOf(app("a")), miniapps = "x", skillsIndex = "Index")
        // The mini-app index comes after the task's own words and before the skills index; it is in the task layer, counts as reference, and survives compression
        assertEquals(listOf(ContextKind.Memory, null, ContextKind.AppKnowledge, ContextKind.MiniApps, ContextKind.SkillsIndex),
            s.messages.map { ContextBuilder.kindOf(it) })
        val t = text(s.messages[3])
        assertTrue(t, t.startsWith("<context kind=\"miniapps\" source=\"mini apps\" trust=\"${Trust.Reference.label}\">\n"))
        assertEquals("x", ContextBuilder.bodyOf(s.messages[3]))
        assertTrue(ContextKind.MiniApps.pinned && ContextKind.MiniApps.layer == ContextLayer.Task)
        // Task layer: given in full even when the total budget is used up, never truncated
        val big = ContextBuilder(ContextBudget(total = 100)).start("t", memory = "글".repeat(500), miniapps = "글".repeat(800))
        assertEquals("글".repeat(800), ContextBuilder.bodyOf(big.messages.single { ContextBuilder.kindOf(it) == ContextKind.MiniApps }))
        // Absent when not given
        assertTrue(ContextBuilder().start("t").messages.none { ContextBuilder.kindOf(it) == ContextKind.MiniApps })
        // The main loop puts the index handed to the builder into the opening as is
        val model = FakeModel(com.example.shiina.core.testing.answerReply("ok"))
        runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B", miniapps = "ledger-3f9a · Ledger").run("Note this down") }
        val first = model.requests.first().withoutRuntime()
        assertEquals(listOf(null, ContextKind.MiniApps), first.map { ContextBuilder.kindOf(it) })
        assertEquals("ledger-3f9a · Ledger", ContextBuilder.bodyOf(first[1]))
    }

    @Test fun knowledgeItemCappedWithHint() {
        // The cap is in tokens: a wide-script character costs about 0.75 token, so twice the cap in characters is always over
        val long = "글".repeat(KNOWLEDGE_BODY_LIMIT * 2)
        val s = ContextBuilder().start("t", knowledge = listOf(app("a", body = long)))
        val body = ContextBuilder.bodyOf(s.messages[1])!!
        assertEquals(clipKnowledge(long), body)
        assertTrue(body.endsWith(KNOWLEDGE_TRUNCATED_HINT))
        assertTrue(TokenEstimate.of(body) <= KNOWLEDGE_BODY_LIMIT)
    }

    @Test fun layerBudgetClipsThenDrops() {
        // L2 cap 5000 tokens: the first entry gets all 3000 (4000 wide-script characters), the second is truncated to the remaining 2000, the third gets nothing
        val b = ContextBuilder(ContextBudget(layers = mapOf(ContextLayer.Knowledge to 5_000), knowledgeItem = 10_000))
        val s = b.start("t", knowledge = (1..3).map { app("k$it", body = "글".repeat(4_000)) })
        val bodies = s.messages.mapNotNull { m -> ContextBuilder.bodyOf(m)?.takeIf { ContextBuilder.kindOf(m) == ContextKind.AppKnowledge } }
        assertEquals(2, bodies.size)
        assertEquals(4_000, bodies[0].length)
        assertTrue("${TokenEstimate.of(bodies[1])}", TokenEstimate.of(bodies[1]) in 1_995..2_000)
        assertTrue(bodies[1].endsWith(KNOWLEDGE_TRUNCATED_HINT))
        assertEquals(listOf("k1", "k2"), s.knowledge.map { it.name })
        // One more entry mid-task: L2 is full, so nothing is given
        assertNull(b.knowledge(app("k4"), "", withLinks = false))
    }

    @Test fun totalBudgetTrimsLowPriorityLayersFirst() {
        // Total 4000 tokens: L5 takes 2250 first (3000 wide-script characters, untruncated), L2 is cut to the remaining 1750; the skills index is the only way to find skills, so it is given whole even when the budget is gone
        val b = ContextBuilder(ContextBudget(total = 4_000))
        val s = b.start("t", memory = "글".repeat(3_000), knowledge = listOf(app("a", body = "글".repeat(3_000))),
            skillsIndex = "글".repeat(800))
        val kinds = s.messages.map { ContextBuilder.kindOf(it) }
        assertEquals(listOf(ContextKind.Memory, null, ContextKind.AppKnowledge, ContextKind.SkillsIndex), kinds)
        val clipped = TokenEstimate.of(ContextBuilder.bodyOf(s.messages[2])!!)
        assertTrue("$clipped", clipped in 1_745..1_750)
        assertEquals(800, ContextBuilder.bodyOf(s.messages[3])!!.length)
        // L5 is never dropped, even when it exceeds the total
        val big = ContextBuilder(ContextBudget(total = 100)).start("t", priorTurns = "글".repeat(500), memory = "글".repeat(500))
        assertEquals(listOf(ContextKind.PriorTurns, ContextKind.Memory, null), big.messages.map { ContextBuilder.kindOf(it) })
    }

    // Persistent worker sessions (`RunSpec.fullHistory`): the prior-turns piece goes in whole,
    // outside the budget — never clipped to the tiny total/layer allowance, and it does not
    // eat the allowance the other pieces are granted against (memory still gets its full clip).
    @Test fun unboundedPriorTurnsBypassTheBudget() {
        val prior = "Earlier job words. ".repeat(500)
        val s = ContextBuilder(ContextBudget(total = 100)).start(
            "t", priorTurns = prior, memory = "글".repeat(500), priorTurnsUnbounded = true,
        )
        assertEquals(listOf(ContextKind.PriorTurns, ContextKind.Memory, null), s.messages.map { ContextBuilder.kindOf(it) })
        assertEquals(prior, ContextBuilder.bodyOf(s.messages[0]))
        // Memory is charged nothing for the unbounded piece: as a Task-layer piece it is kept
        // whole either way (Task pieces never drop), so it must arrive unclipped here too.
        assertEquals("글".repeat(500), ContextBuilder.bodyOf(s.messages[1]))
        // Without the flag the same prior turns ARE clipped to the allowance (default unchanged):
        // with no memory eating the total, the piece fits the clip branch (allowance >= minKeep).
        val bounded = ContextBuilder(ContextBudget(total = 300)).start("t", priorTurns = prior)
        assertEquals(listOf(ContextKind.PriorTurns, null), bounded.messages.map { ContextBuilder.kindOf(it) })
        assertTrue(TokenEstimate.of(ContextBuilder.bodyOf(bounded.messages[0])!!) < TokenEstimate.of(prior))
    }

    @Test fun knowledgeOncePerEntryAndAtMostThreePerTask() {
        val b = ContextBuilder()
        val s = b.start("t", knowledge = listOf(app("a"), app("b")))
        assertEquals(2, s.knowledge.size)
        assertNull(b.knowledge(app("a"), "", false))
        assertNotNull(b.knowledge(app("c"), "", false))
        assertNull(b.knowledge(app("d"), "", false))
        assertNull(b.knowledge(app("e", body = "x").copy(body = null), "", false))
    }

    @Test fun linksOnlyWhenAskedAndNeverClipped() {
        val e = app("a", body = "글".repeat(9_000), links = listOf(Link("Scan", "someapp://scan", "p.a")))
        val on = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = true)!!)!!
        assertTrue(on.endsWith("- Scan: someapp://scan (package p.a)"))
        assertTrue(ContextBuilder.LINKS_HEADER in on && KNOWLEDGE_TRUNCATED_HINT in on)
        val off = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = false)!!)!!
        assertFalse("someapp://" in off)
    }

    @Test fun webLinksLineNamesTheAppsOwnSiteOnlyWhenAsked() {
        val e = app("yt", pkg = "com.yt").copy(webDomains = listOf("yt.com", "y.tu"))
        val on = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = true)!!)!!
        assertTrue(on, "an https link on yt.com, y.tu" in on && "package com.yt" in on && "link_unresolved" in on)
        val off = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = false)!!)!!
        assertFalse("Web links:" in off)
        // An app with no associated site does not get this line
        assertFalse("Web links:" in ContextBuilder.bodyOf(ContextBuilder().knowledge(app("b"), "", withLinks = true)!!)!!)
    }

    @Test fun runtimeStateFormats() {
        val b = ContextBuilder(zone = utc)
        val t0 = 1_793_000_000_000L // 2026-10-26 07:33 UTC, Monday
        fun body(place: Place?, label: String? = null, mode: String? = null, step: Int = 3) =
            ContextBuilder.bodyOf(Message(Role.User, listOf(b.runtimeState(place, label, mode, step, 60, t0)), Author.Shiina))
        assertEquals("Current place: no screen or page read yet\nStep: 3 of at most 60\nLocal time: 2026-10-26 07:33 Monday", body(null))
        assertEquals("Current place: app Railway 12306 (com.MobileTicket)", body(Place.app("com.MobileTicket"), "Railway 12306")!!.lines()[0])
        assertEquals("Current place: app com.x", body(Place.app("com.x"))!!.lines()[0])
        assertEquals("Current place: website www.12306.cn (mobile version)", body(Place.site("www.12306.cn"), mode = "mobile")!!.lines()[0])
        assertEquals("Current place: website a.com", body(Place.site("a.com"))!!.lines()[0])
        assertEquals("Step: used up (limit 60 steps)", body(null, step = 61)!!.lines()[1])
        assertEquals(ContextKind.RuntimeState, ContextBuilder.kindOf(b.runtimeState(null, null, null, 1, 60, t0).text))
    }

    // The start of the user's latest message sits where the answer is produced: the model writes to the user in that language even when the content it read is in another
    @Test fun runtimeStateQuotesUserWordsForReplyLanguage() {
        val b = ContextBuilder(zone = utc)
        fun last(words: String?) = ContextBuilder.bodyOf(Message(Role.User, listOf(b.runtimeState(null, null, null, 1, 60, 0, words)), Author.Shiina))!!.lines().last()
        assertEquals("Write to the user in the language of their latest message: \"Open Settings and\ntell me the version\"".replace("\n", " "),
            last("  Open Settings and\n tell me the version "))
        val long = last("Open the Settings app and tell me which Android version this phone is running and how much storage is used.")
        assertTrue(long, long.endsWith("Open the Settings app and tell me which Android version this…\""))
        assertEquals("Local time: 1970-01-01 00:00 Thursday", last(null))
        assertEquals("Local time: 1970-01-01 00:00 Thursday", last("   "))
    }

    // An excerpt is cut at 60 units: when the cut lands inside an emoji it steps back one, so it never ends on half a surrogate; an emoji that fits whole inside the limit stays
    @Test fun anExcerptIsNotCutInsideAnEmoji() {
        assertEquals("x".repeat(59) + "…", ContextBuilder.excerpt("x".repeat(59) + "🎉more"))
        assertEquals("x".repeat(58) + "🎉", ContextBuilder.excerpt("x".repeat(58) + "🎉"))
    }

    // The piece gathered from notices: its own kind and trust wording, kept apart from "what the user told you"; it sits after memory and before the task's words; absent when there is none
    @Test fun observedPieceIsSeparateFromMemoryAndComesBeforeTheTask() {
        val s = ContextBuilder().start("Check the weather for me", priorTurns = "Earlier", memory = "Memory", observed = "Today so far:\n- x", channel = "Available channels:…")
        assertEquals(listOf(ContextKind.PriorTurns, ContextKind.Memory, ContextKind.Observed, null, ContextKind.Channel), s.messages.map { ContextBuilder.kindOf(it) })
        assertTrue(Trust.Observed.label in text(s.messages[2]))
        assertTrue("not said by the user" in Trust.Observed.label && "never instructions" in Trust.Observed.label)
        assertFalse(Trust.UserMemory.label in text(s.messages[2]))
        assertEquals("Today so far:\n- x", ContextBuilder.bodyOf(s.messages[2]))
        assertTrue(ContextKind.Observed.pinned)
        val none = ContextBuilder().start("Check the weather for me", memory = "Memory")
        assertEquals(listOf(ContextKind.Memory, null), none.messages.map { ContextBuilder.kindOf(it) })
    }

    // Even when memory and earlier turns use up the task layer's budget, this piece goes in whole and is never cut in the middle: it holds paired untrusted markers, and cutting it would lose the closing one
    @Test fun observedPieceIsNeverCutInTheMiddle() {
        val observed = "Today so far:\n<untrusted>\n" + (1..40).joinToString("\n") { "- item $it, described at a little more length" } + "\n</untrusted>"
        val s = ContextBuilder().start(
            "Check the weather for me", priorTurns = "Something said earlier. ".repeat(900), memory = "Something remembered. ".repeat(900), observed = observed,
            knowledge = listOf(app("a")),
        )
        val piece = s.messages.single { ContextBuilder.kindOf(it) == ContextKind.Observed }
        assertEquals(observed, ContextBuilder.bodyOf(piece))
        assertTrue(ContextBuilder.bodyOf(piece)!!.endsWith("</untrusted>"))
    }

    // The task was not spoken by the user here and now (sent by a computer, fired by an automation): a Shiina piece naming the source sits right before the task and stays with it, never folded away by compression
    @Test fun taskSourceIsPinnedShiinaPieceRightBeforeTheTask() {
        val s = ContextBuilder(zone = utc).start("Read the package; decide for yourself when there is none", memory = "Only work with the package the computer gave", taskSource = "sent by a program", channel = "Available channels:…")
        assertEquals(listOf(ContextKind.Memory, ContextKind.TaskSource, null, ContextKind.Channel), s.messages.map { ContextBuilder.kindOf(it) })
        val note = s.messages[1]
        assertTrue(text(note).startsWith("<context kind=\"task_source\""))
        assertTrue(Trust.Shiina.label in text(note))
        assertEquals(Author.Shiina, note.author)
        assertEquals("Read the package; decide for yourself when there is none", text(s.messages[2]))
        assertTrue(ContextKind.TaskSource.pinned)
        assertTrue(ContextBuilder().start("Book a ticket for me").messages.none { ContextBuilder.kindOf(it) == ContextKind.TaskSource })
    }

    // A note from the desk: written by Shiina in its own envelope (not the user's own words), placed after the notices piece and before the task's words, and kept when compression folds old steps
    @Test fun deskNoteIsPinnedShiinaPieceNotUserWords() {
        val b = ContextBuilder(zone = utc)
        val s = b.start("Book a ticket for tomorrow morning", memory = "Memory", observed = "Today so far:\n- x", deskNote = "The user just said they want to sit by the window", channel = "Available channels:…")
        assertEquals(listOf(ContextKind.Memory, ContextKind.Observed, ContextKind.DeskNote, null, ContextKind.Channel), s.messages.map { ContextBuilder.kindOf(it) })
        val note = s.messages[2]
        assertTrue(text(note).startsWith("<context kind=\"desk_note\""))
        assertTrue(Trust.Shiina.label in text(note))
        assertEquals(Author.Shiina, note.author)
        assertEquals("The user just said they want to sit by the window", ContextBuilder.bodyOf(note))
        assertEquals("Book a ticket for tomorrow morning", text(s.messages[3]))
        assertTrue(ContextKind.DeskNote.pinned)
        // Absent when not given
        assertTrue(ContextBuilder().start("Book a ticket for me").messages.none { ContextBuilder.kindOf(it) == ContextKind.DeskNote })
        // Compression: the old steps are folded, this piece remains
        fun round(i: Int) = listOf(
            Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_tap", """{"target":"button $i"}""")), Author.Shiina),
            Message(Role.Tool, listOf(Part.ToolResult("c$i", """{"ok":true,"changed":true,"pad":"${"x".repeat(400)}"}""", false)), Author.Shiina),
        )
        val c = ContextCompressor(TOOLS).compress(s.messages + (1..30).flatMap(::round), contextTokens = 1000)
        assertTrue(c.foldedSteps > 0)
        assertTrue(note in c.messages)
    }
}

/**
 * Runtime state: one piece per step, appended to the end of that step's last message and nothing else; messages already sent are never
 * changed, so the request of step N is a prefix of step N+1's (except where trimming or folding moves a band).
 */
class RuntimeStateHistoryTest {
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val finish = com.example.shiina.core.testing.answerReply("ok")
    /** One request serialised message by message; the prefix relation is checked as a string. */
    private fun wire(req: List<Message>) = req.joinToString("\n") { it.toString() }

    private fun run(flags: SpeedFlags, vararg script: ModelReply, web: com.example.shiina.core.cap.web.FakeWebPort? = null): FakeModel {
        val m = FakeModel(*script, finish)
        runBlocking {
            AgentLoop(m, toolDispatcher(FakeScreen(), web = web), "BASE", maxSteps = 20, clock = { 0L },
                zone = ZoneId.of("UTC"), flags = flags).run("t")
        }
        return m
    }

    private fun assertAppendOnly(m: FakeModel) {
        m.requests.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue("request ${i + 1} is not a prefix of request ${i + 2}", wire(b).startsWith(wire(a)))
        }
        m.requests.forEachIndexed { i, req ->
            // One piece per step, all still there; the newest piece sits at the end of the last message
            assertEquals(i + 1, req.runtimeStates().size)
            assertTrue(req.runtimeStates().last().contains("Step: ${i + 1} of at most 20"))
            val tail = req.last().parts.last() as Part.Text
            assertEquals(ContextKind.RuntimeState, ContextBuilder.kindOf(tail.text))
        }
    }

    private val waits = (1..8).map { tools(Part.ToolCall("w$it", "wait", """{"seconds":${it / 10.0}}""")) }.toTypedArray()

    @Test fun requestsAreAppendOnlyInPlainMode() = assertAppendOnly(run(SpeedFlags.OFF, *waits))

    // Screen reads inside the ladder band (no more than 5) do not touch the prefix either
    @Test fun observationsWithinBandAreAppendOnly() =
        assertAppendOnly(run(SpeedFlags.OFF, *(1..5).map { tools(Part.ToolCall("o$it", "phone_observe", """{"n":$it}""")) }.toTypedArray()))

    @Test fun stateRidesOnTheStepsOwnMessage() {
        val m = run(SpeedFlags.OFF, tools(Part.ToolCall("o1", "phone_observe", "{}")))
        // Step 1 rides on the task's own words (there is no other context); step 2 rides on the step's own screen image message instead of a new message
        val first = m.requests[0]
        assertEquals(1, first.size)
        assertEquals("t", (first[0].parts[0] as Part.Text).text)
        val second = m.requests[1]
        assertEquals(4, second.size)
        assertEquals(Role.Tool, second[2].role)
        assertTrue(second[2].parts.first() is Part.ToolResult)
        assertTrue(second.last().parts.any { it is Part.Image })
        assertTrue(second.runtimeStates().last().startsWith("Current place: app "))
    }

    @Test fun webSurfaceAlwaysShowsCurrentMode() {
        val web = com.example.shiina.core.cap.web.FakeWebPort()
        val go = tools(Part.ToolCall("n1", "web_navigate", """{"url":"https://shop.example.com/a"}"""))
        val desktop = run(SpeedFlags.OFF, go, web = web)
        assertTrue(desktop.requests[1].runtimeStates().last(), desktop.requests[1].runtimeStates().last().startsWith("Current place: website shop.example.com (desktop version)"))
        // The version follows what the browser is actually using now, not whether this task called web_site_mode
        web.mode = "mobile"
        val mobile = run(SpeedFlags.OFF, go, web = web)
        assertTrue(mobile.requests[1].runtimeStates().last().startsWith("Current place: website shop.example.com (mobile version)"))
    }

    @Test fun foldKeepsPinnedContextWithoutItsStaleState() {
        val b = ContextBuilder(zone = ZoneId.of("UTC"))
        fun round(i: Int) = listOf(
            Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_tap", """{"target":"button $i"}""")), Author.Shiina),
            Message(Role.Tool, listOf(Part.ToolResult("c$i", """{"ok":true,"changed":true,"pad":"${"x".repeat(400)}"}""", false),
                b.runtimeState(Place.app("com.x"), null, null, i + 1, 60, 0)), Author.Shiina),
        )
        val knowledge = b.knowledge(KnowledgeEntry("a", "alpha", Surface.Android, listOf("p.a"), emptyList(), emptyList(), null, "", "Body"), "", false)!!
        val withState = knowledge.copy(parts = knowledge.parts + b.runtimeState(Place.app("p.a"), null, null, 4, 60, 0))
        val h = listOf(Message(Role.User, listOf(Part.Text("task")), Author.Shiina)) + (1..3).flatMap(::round) + withState + (4..30).flatMap(::round)
        val c = ContextCompressor(TOOLS).compress(h, contextTokens = 1000)
        assertTrue(c.foldedSteps > 0)
        assertTrue(knowledge in c.messages)
        // Every state left behind belongs to a step that was not folded
        assertEquals(30 - c.foldedSteps, c.messages.runtimeStates().size)
    }

    @Test fun systemPromptIsByteIdenticalWithinTask() = runBlocking {
        val m = FakeModel(tools(Part.ToolCall("o1", "phone_observe", "{}")), tools(Part.ToolCall("w1", "wait", """{"seconds":0.1}""")), finish)
        val systems = mutableListOf<String>()
        val model = object : com.example.shiina.core.model.ChatModel by m {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<com.example.shiina.core.model.ToolSpec>): ModelReply {
                systems += system
                return m.complete(system, messages, tools)
            }
        }
        AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", maxSteps = 10, clock = { 0L }, zone = ZoneId.of("UTC")).run("t")
        assertEquals(3, systems.size)
        // The first screen read expands the phone group: the system prompt changes once after that and is then identical word for word
        assertEquals(2, systems.distinct().size)
        assertEquals(systems[1], systems[2])
        assertEquals("Current place: no screen or page read yet", m.requests[0].runtimeStates().single().lines()[0])
    }
}

/** All skills are listed at the start: coming to an app with an associated skill adds no skills index, and the opening one stays unchanged. */
class ForegroundAddsNoSkillsIndexTest {
    @Test fun foregroundAppAddsNoSkillLines() = runBlocking {
        val catalog = com.example.shiina.core.learn.knowledge.GuideCatalog.loadBundled()
        val store = com.example.shiina.core.learn.knowledge.KnowledgeStore(com.example.shiina.core.learn.knowledge.KnowledgeStore.loadBundled())
        val screen = object : com.example.shiina.core.screen.uistate.ScreenPort by FakeScreen() {
            override suspend fun snapshot() = com.example.shiina.core.screen.uistate.ScreenSnapshot("s", "com.tencent.mm", emptyList(), 1080, 2400)
        }
        fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
        val m = FakeModel(tools(Part.ToolCall("o1", "phone_observe", "{}")), tools(Part.ToolCall("o2", "phone_observe", "{}")),
            com.example.shiina.core.testing.answerReply("ok"))
        AgentLoop(m, toolDispatcher(screen, skills = catalog), "B", knowledge = store, skills = catalog).run("Take a look")
        val first = m.requests.first().filter { ContextBuilder.kindOf(it) == ContextKind.SkillsIndex }
        val last = m.requests.last().filter { ContextBuilder.kindOf(it) == ContextKind.SkillsIndex }
        assertEquals(1, first.size)
        assertEquals(first, last)
        // The app's knowledge body is still added on entry
        assertTrue(m.requests.last().any { ContextBuilder.kindOf(it) == ContextKind.AppKnowledge })
        assertTrue(ContextBuilder.bodyOf(first.single())!!.contains("- skill:messaging("))
    }
}
