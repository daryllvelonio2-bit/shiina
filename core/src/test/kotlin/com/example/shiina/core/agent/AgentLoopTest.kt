package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.safety.guard.DIAGNOSTIC_VERBS
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.Usage
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.model.usage.UsagePurpose
import com.example.shiina.core.model.usage.UsageSource
import com.example.shiina.core.model.usage.metered
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.testing.ScriptedScreen
import com.example.shiina.core.testing.Screen
import com.example.shiina.core.testing.button
import com.example.shiina.core.testing.label
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.testing.verb
import com.example.shiina.core.assembly.toolDispatcher

/** Replies from a script; script entries are replies or exceptions to throw. */
/** When used as the vision model, grounding accuracy counts as verified by default ([groundingVerified]); unverified cases are tested separately. */
class FakeModel(vararg script: Any, private val repeatLast: Boolean = false, contextTokens: Int = 128_000, groundingVerified: Boolean = true) : ChatModel {
    override val capabilities = Capabilities(toolCalls = true, contextTokens = contextTokens, reasoning = false, groundingVerified = groundingVerified)
    private val script = script.toMutableList()
    val requests = mutableListOf<List<Message>>()
    val offeredTools = mutableListOf<List<String>>()
    var system: String? = null

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        this.system = system
        requests += messages
        offeredTools += tools.map { it.name }
        val next = if (repeatLast && script.size == 1) script[0] else script.removeAt(0)
        if (next is Throwable) throw next
        return next as ModelReply
    }
}

private var callSeq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("call${++callSeq}", name, args)
private fun reply(vararg parts: Part) = ModelReply(parts.toList(), StopReason.ToolUse, null)
private fun tools(vararg calls: Part.ToolCall) = reply(*calls)
private const val DONE = "done"
private fun finish(answer: String = DONE) = com.example.shiina.core.testing.answerReply(answer)

private fun Message.results() = parts.filterIsInstance<Part.ToolResult>()
/** Tool results of the last tool message: a screen image message may follow it. */
private fun List<Message>.lastResults() = last { it.results().isNotEmpty() }.results()
private fun Part.ToolResult.json() = Json.parseToJsonElement(content).jsonObject
private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
/** Retry without jitter: the wait is exactly the backoff cap, so virtual time is assertable. */
private val FIXED_RETRY = RetryPolicy(jitter = { 1.0 })

@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopTest {
    /** The system prompt with only the phone group, expanded: group entries, handover rules, the phone section (minus the lines for tools not provided). */
    private fun phoneOpenedPrompt(base: String) = listOf(
        base, com.example.shiina.core.capability.PromptEnv(setOf("phone_launch_app", "phone_set_alarm", "phone_system_command"), false).gate(SystemPrompt.read("groups")), SystemPrompt.read("handover"),
        SystemPrompt.read("phone").lines().filterNot { "<!-- needs: phone_open_link -->" in it || "<!-- needs: phone_find_visually -->" in it }.joinToString("\n"),
    ).joinToString("\n\n")

    private fun loop(
        model: ChatModel, screen: FakeScreen = FakeScreen(), maxSteps: Int = 60, vision: Boolean = false, sink: RunSink = RunSink.NONE,
        gate: suspend (setWaiting: (TaskState?) -> Unit) -> Unit = {},
    ) = AgentLoop(model, toolDispatcher(screen), "BASE", maxSteps, gate, sink = sink, retry = FIXED_RETRY)

    /** Records the opening stage timings once before the first model call; all stage names present, recorded exactly once. */
    @Test fun openingTimingRecordedOnceBeforeFirstCall() = runTest {
        val events = mutableListOf<RunEvent>()
        AgentLoop(FakeModel(tools(call("phone_list_apps")), finish("Done")), toolDispatcher(FakeScreen()), "BASE",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("See what is installed")
        val opening = events.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoop.OPENING_STATE }
        assertEquals(1, opening.size)
        assertEquals(listOf("opening", "tools", "apps", "knowledge", "stages", "candidates", "context", "replay", "ask"),
            opening.single().detail.split(",").map { it.substringBefore("=") })
    }

    // A dispatched task is executed directly: the first step the main model proposes is run, without judging again whether it only wants to discuss.
    @Test fun dispatchedTaskRunsTheFirstProposedTool() = runTest {
        val main = FakeModel(tools(call("phone_list_apps")), finish("Done"))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run("From now on you can sync my content to the official account and send it, right?")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, main.requests.size)
        assertTrue(events.any { it is RunEvent.ToolResult && it.tool == "phone_list_apps" })
    }

    // handsOn only after acting on something: a memory lookup alone does not count, a phone tool call does.
    @Test fun handsOnOnlyAfterANonLookupTool() = runTest {
        val looked = AgentLoop(FakeModel(tools(call("memory_search", """{"query":"takeout"}""")), finish("Nothing recorded")), toolDispatcher(FakeScreen()), "BASE")
        looked.run("Did I ever tell you my takeout preference?")
        assertFalse(looked.handsOn)
        val acted = AgentLoop(FakeModel(tools(call("phone_list_apps")), finish("Done")), toolDispatcher(FakeScreen()), "BASE")
        acted.run("See what is installed")
        assertTrue(acted.handsOn)
    }

    @Test fun phoneRunRequeriesAcrossScreensAndRecordsEachAction() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen("com.example.app", listOf(button("@e1", "Group chat"))),
            Screen("com.example.app", listOf(button("@e1", "Messages"))),
            Screen("com.example.app", listOf(label("@e1", "Done"))),
        ))
        var screenshots = 0
        val port = object : ScreenPort by screen {
            override suspend fun screenshotPng(): ByteArray? { screenshots++; return byteArrayOf(1) }
        }
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(reply(call("phone_run", """{"commands":[{"op":"tap","targetText":"Group chat"},{"op":"tap","targetText":"Messages"}]}""")), finish())
        val end = AgentLoop(model, toolDispatcher(port, inlineScreen = true, recordFrames = true), "BASE", sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }).run("Open Messages")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, model.requests.size)
        assertEquals(2, screen.calls.size)
        assertEquals(0, screenshots)
        assertEquals(2, events.filterIsInstance<RunEvent.ToolResult>().count { it.source == "script" && it.tool == "phone_tap" })
        assertEquals("true", model.requests[1].withoutRuntime().lastResults().single().json().s("ok"))
    }

    @Test fun lightStepsOffAlwaysMain() = runTest {
        val main = FakeModel(tools(call("phone_observe")), tools(call("phone_observe")), tools(call("phone_observe")), finish())
        val light = FakeModel()
        val r = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", router = ModelRouter(main, light)).run("t")
        assertTrue(r is TaskState.Succeeded)
        assertEquals(0, light.requests.size)
        assertEquals(4, main.requests.size)
    }

    @Test fun inlineScreenPromptOnlyWhenFlagOn() = runTest {
        val off = FakeModel(reply(call("phone_observe")), finish())
        AgentLoop(off, toolDispatcher(FakeScreen()), SystemPrompt.identity()).run("t")
        assertEquals(phoneOpenedPrompt(SystemPrompt.identity()), off.system)
        assertTrue("You do not need to observe after every" !in off.system!!)
        // With the phone group still collapsed there is no screen, so no description of actions carrying their own screen either.
        val collapsed = FakeModel(finish())
        AgentLoop(collapsed, toolDispatcher(FakeScreen(), inlineScreen = true), SystemPrompt.identity(), flags = SpeedFlags(inlineScreen = true)).run("t")
        assertTrue("You do not need to observe after every" !in collapsed.system!!)
        val on = FakeModel(reply(call("phone_observe")), finish())
        AgentLoop(on, toolDispatcher(FakeScreen(), inlineScreen = true), SystemPrompt.identity(),
            flags = SpeedFlags(inlineScreen = true)).run("t")
        assertTrue(on.system!!.startsWith(SystemPrompt.identity()))
        assertTrue("already includes the screen after the action\n  (`screen`: only elements that appeared, disappeared or changed" in on.system!!)
        assertTrue("You do not need to observe after every\n  action" in on.system!!)
    }

    @Test fun stuckGuardSeesInlineScreens() = runTest {
        // No observe, tapping the same spot repeatedly, screen never changes: the screen carried in the action results is enough to spot no progress.
        val m = FakeModel(*Array(8) { reply(call("phone_back")) }, finish())
        AgentLoop(m, toolDispatcher(FakeScreen(), inlineScreen = true), "BASE", flags = SpeedFlags(inlineScreen = true)).run("t")
        val seen = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        assertTrue(seen.any { "no_progress" in it })
        // With the switch off and no observe either: the effect the action reports itself (no_effect) also reveals no progress.
        val off = FakeModel(*Array(8) { reply(call("phone_back")) }, finish())
        AgentLoop(off, toolDispatcher(FakeScreen()), "BASE").run("t")
        val offSeen = off.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        assertTrue(offSeen.any { "no_progress" in it })
        assertTrue(offSeen.all { "\"kind\":\"no_effect\"" in it || "ok\":true" !in it })
    }

    @Test fun visibleScreensListsUnprunedReads() {
        val calls = listOf(Part.ToolCall("a", "phone_observe", "{}"), Part.ToolCall("b", "phone_tap", "{}"), Part.ToolCall("c", "phone_back", "{}"), Part.ToolCall("d", "phone_observe", "{}"))
        val results = listOf(
            Part.ToolResult("a", """{"ok":true,"snapshotId":"s1","elements":"${HistoryPruner.OMITTED}"}""", false),
            Part.ToolResult("b", """{"ok":true,"screen":{"snapshotId":"s2","full":false,"added":[]}}""", false),
            Part.ToolResult("c", """{"ok":true,"screen":"${HistoryPruner.OMITTED}"}""", false),
            Part.ToolResult("d", """{"ok":true,"snapshotId":"s4","elements":[]}""", false),
        )
        val h = calls.zip(results).flatMap { (c, r) -> listOf(Message(Role.Assistant, listOf(c), Author.Shiina), Message(Role.Tool, listOf(r), Author.Shiina)) }
        assertEquals(setOf("s2", "s4"), visibleReads(h))
    }

    @Test fun batchCountsAsOneStepButEachActionGuarded() = runTest {
        val backs = { n: Int -> call("do_steps", """{"steps":[${List(n) { """{"tool":"phone_back","args":{}}""" }.joinToString(",")}]}""") }
        val m = FakeModel(reply(backs(3)), finish())
        val r = AgentLoop(m, toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = true) }), "BASE", maxSteps = 2, flags = SpeedFlags(batchSteps = true)).run("t")
        // A whole batch counts as one step against the step cap.
        assertTrue(r is TaskState.Succeeded)
        // Multi-step follows the group that has a screen: not offered while the phone group is collapsed; offered after a phone action in the batch expands it.
        assertTrue("do_steps" !in m.offeredTools.first())
        assertTrue("do_steps" in m.offeredTools[1])
        val result = m.requests[1].withoutRuntime().lastResults().single().json()
        assertEquals("true", result.s("ok"))
        // The same action accumulated across batches can still be executed.
        val m2 = FakeModel(reply(backs(5)), reply(backs(5)), reply(backs(5)), finish())
        val r2 = AgentLoop(m2, toolDispatcher(FakeScreen().also { it.result = ActionResult.Ok(changed = true) }), "BASE", flags = SpeedFlags(batchSteps = true)).run("t")
        assertTrue(r2 is TaskState.Succeeded)
        assertEquals(4, m2.requests.size)
    }

    @Test fun batchSubStepsNoticeRepeatedInputWithoutUiProgress() = runTest {
        // The first sub-step's result carries the screen (always sent now); sighting it counts as a new state and clears the no-progress count, so the batch leads with back: the stuck verdict then lands on the second batch's type sub-step, where the repeated text is counted
        val typing = call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_type_text","args":{"text":"coffee"}}]}""")
        val again = call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_type_text","args":{"text":"coffee"}}]}""")
        val m = FakeModel(reply(typing), reply(again), finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", flags = SpeedFlags(batchSteps = true)).run("t")
        assertTrue(m.requests[1].withoutRuntime().lastResults().single().json()["advice"] == null)
        assertTrue(m.requests[2].withoutRuntime().lastResults().single().json()["advice"] != null)
    }

    @Test fun doStepsAbsentWhenFlagOff() = runTest {
        val m = FakeModel(reply(call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_back","args":{}}]}""")), finish())
        val s = FakeScreen()
        AgentLoop(m, toolDispatcher(s), SystemPrompt.identity()).run("t")
        assertTrue("do_steps" !in m.offeredTools.first())
        assertTrue("do_steps" !in m.system!!)
        assertEquals("unknown_tool", m.requests[1].withoutRuntime().lastResults().single().json().s("error"))
        assertTrue(s.calls.isEmpty())
        val on = FakeModel(reply(call("phone_observe")), finish())
        AgentLoop(on, toolDispatcher(FakeScreen()), SystemPrompt.identity(), flags = SpeedFlags(batchSteps = true)).run("t")
        assertTrue("give them in one do_steps call" in on.system!!)
    }

    @Test fun completesWithTextAnswer() = runTest {
        val m = FakeModel(reply(Part.Thinking("t"), Part.Text("Take a look"), call("phone_observe")), finish("Found it"))
        val l = loop(m)
        val r = l.run("Look it up for me")
        com.example.shiina.core.testing.assertAnswered("Found it", r)
        assertEquals(r, l.state.value)
        assertEquals(phoneOpenedPrompt("BASE"), m.system)
        val second = m.requests[1].withoutRuntime()
        assertEquals(Role.User, second[0].role)
        assertEquals("Look it up for me", (second[0].parts.single() as Part.Text).text)
        // The assistant reply enters history verbatim (Thinking and ToolCall included), followed by a Tool message.
        assertEquals(Role.Assistant, second[1].role)
        assertTrue(second[1].parts.any { it is Part.Thinking })
        assertEquals(Role.Tool, second[2].role)
        assertEquals("true", second[2].results().single().json().s("ok"))
    }

    @Test fun opaqueToolCallIsReplayed() = runTest {
        val c = Part.ToolCall("x1", "phone_observe", "{}", opaque = "sig")
        val m = FakeModel(reply(c), finish())
        loop(m).run("t")
        assertEquals(c, m.requests[1][1].parts.single())
        assertEquals("x1", m.requests[1][2].results().single().callId)
    }

    @Test fun stopsAtMaxSteps() = runTest {
        val m = FakeModel(tools(call("wait", """{"seconds":0.2}""")), repeatLast = true)
        val r = loop(m, maxSteps = 3).run("t")
        assertTrue(r is TaskState.Failed && "3" in r.reason && r.kind == FailKind.StepLimit)
        // 3 steps + one final closeout turn (the model still wants wait; it does not count).
        assertEquals(4, m.requests.size)
    }

    @Test fun tokenBudgetExhaustionEndsAsTokenLimitEvenDuringCloseout() = runTest {
        val raw = FakeModel(tools(call("wait", """{"seconds":0.2}""")).copy(usage = Usage(3, 2)), finish())
        val model = raw.metered(UsageSource("p", "P", "m", UsagePurpose.Main), sink = { _, _ -> })
        val events = mutableListOf<RunEvent>()
        val end = loop(model, maxSteps = 1, sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }).run(RunSpec(RunId("budget"), "t", "test", tokenBudget = 5), RunInbox())
        assertTrue("$end", end is TaskState.Failed && end.kind == FailKind.TokenLimit)
        assertTrue(end is TaskState.Failed && "5" in end.reason)
        assertEquals("no extra closeout request once the budget is gone", 1, raw.requests.size)
        assertEquals(5L, (events.first() as RunEvent.TaskStarted).tokenBudget)
    }

    private fun waits(n: Int) = (1..n).map { tools(call("wait", """{"seconds":${1 + it / 10.0}}""")) }.toTypedArray()

    @Test fun finalTurnOffersOnlyReportFailure() = runTest {
        val m = FakeModel(*waits(3), tools(call("end_not_done", """{"message":"Checked search and the main menu; there is no such menu item"}""")))
        val r = loop(m, maxSteps = 3).run("t")
        assertEquals(TaskState.Failed("Checked search and the main menu; there is no such menu item", FailKind.GaveUp), r)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
        assertTrue(m.offeredTools.first().size > 2)
        val note = (m.requests.last().withoutRuntime().last().parts.single() as Part.Text).text
        assertTrue(note, "out of steps" in note && "in text" in note)
    }

    @Test fun finalTurnTextIsTheAnswer() = runTest {
        com.example.shiina.core.testing.assertAnswered("Checked; not found", loop(FakeModel(*waits(3), finish("Checked; not found")), maxSteps = 3).run("t"))
        // The final turn replies with empty words or wants another tool: counts as out of steps.
        val empty = loop(FakeModel(*waits(3), reply(Part.Text(""))), maxSteps = 3).run("t")
        assertTrue("$empty", empty is TaskState.Failed && empty.kind == FailKind.StepLimit)
    }

    @Test fun finalTurnUnreadValueIsLabelledNotRetried() = runTest {
        // The final turn has no earlier step to return to: values never read are labelled unconfirmed directly.
        val m = FakeModel(*waits(3), finish("The result is 3.6"))
        val r = loop(m, maxSteps = 3).run("t")
        assertEquals(listOf("3.6"), (r as TaskState.Succeeded).unconfirmed)
        assertEquals(4, m.requests.size)
    }

    // A reply without tool calls is the answer; the task ends; no further reminder needed.
    @Test fun plainTextEndsTheTask() = runTest {
        val m = FakeModel(reply(Part.Text("Let me think")))
        com.example.shiina.core.testing.assertAnswered("Let me think", loop(m).run("t"))
        assertEquals(1, m.requests.size)
    }

    @Test fun emptyTextIsNudgedOnceThenFails() = runTest {
        val m = FakeModel(reply(Part.Text("")), reply(Part.Text("  ")))
        val r = loop(m).run("t")
        assertEquals(StopRules.noAnswer(), r)
        val nudge = m.requests[1].withoutRuntime().last()
        assertEquals(Role.User, nudge.role)
        assertTrue("empty" in (nudge.parts.single() as Part.Text).text)
    }

    @Test fun toolTurnResetsEmptyNudge() = runTest {
        val m = FakeModel(reply(Part.Text("")), tools(call("phone_observe")), reply(Part.Text("")), finish())
        com.example.shiina.core.testing.assertAnswered(DONE, loop(m).run("t"))
    }

    /** IMP-158: an always-Continue beforeAccept hook is sent back once, then the answer is accepted as-is and the hook is consulted at most MAX_BEFORE_ACCEPT_CALLS times total. */
    @Test fun alwaysContinueBeforeAcceptTerminatesGracefully() = runTest {
        val m = FakeModel(finish("first"), finish("second"), finish("third"), finish("fourth"))
        var calls = 0
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", retry = FIXED_RETRY, beforeAccept = {
            calls++
            BeforeAccept.Continue("keep going")
        })
        val end = l.run("t")
        assertEquals("second", (end as TaskState.Succeeded).answer)
        assertTrue("hook consulted $calls times, cap ${AgentLoop.MAX_BEFORE_ACCEPT_CALLS}", calls <= AgentLoop.MAX_BEFORE_ACCEPT_CALLS)
        assertEquals(2, m.requests.size)
    }

    /** IMP-158: alternating nudge kinds cannot bounce forever — past MAX_TOTAL_NUDGES the next empty reply ends with noAnswer instead of another send-back. */
    @Test fun totalNudgeCapEndsAlternatingEmptyReplies() = runTest {
        // empty, tool (resets emptyNudged), empty, tool, ... — each empty
        // would otherwise earn a fresh nudge; the total cap must stop it.
        val script = mutableListOf<Any>()
        repeat(AgentLoop.MAX_TOTAL_NUDGES + 2) {
            script += reply(Part.Text(""))
            script += tools(call("phone_observe"))
        }
        script += finish()
        val m = FakeModel(*script.toTypedArray())
        val end = loop(m).run("t")
        assertTrue(end is TaskState.Failed || end is TaskState.Succeeded)
        assertTrue("requests ${m.requests.size}", m.requests.size < script.size)
    }

    @Test fun onlyFirstToolCallExecuted() = runTest {
        val s = FakeScreen()
        val m = FakeModel(tools(call("phone_tap", """{"x":500,"y":500}"""), call("phone_back")), finish())
        loop(m, s).run("t")
        assertEquals(listOf("tapXY 540 1201"), s.calls)
        val results = m.requests[1].withoutRuntime().lastResults()
        assertEquals(2, results.size)
        assertEquals("parallel_tool_call_skipped", results[1].json().s("error"))
        assertTrue(results[1].isError)
        assertFalse(results[0].isError)
    }

    @Test fun unknownToolReturnsErrorToModel() = runTest {
        val m = FakeModel(tools(call("fly")), finish())
        com.example.shiina.core.testing.assertAnswered(DONE, loop(m).run("t"))
        val r = m.requests[1].withoutRuntime().lastResults().single()
        assertTrue(r.isError)
        assertEquals("unknown_tool", r.json().s("error"))
    }

    @Test fun authErrorStopsWithReason() = runTest {
        val r = loop(FakeModel(ModelError.Auth())).run("t")
        assertTrue(r is TaskState.Failed && "API Key" in r.reason && r.kind == FailKind.Model)
    }

    @Test fun otherFatalModelErrorsFailWithoutRetry() = runTest {
        for (e in listOf(ModelError.QuotaExceeded(), ModelError.ModelNotFound(), ModelError.ContentRefused())) {
            val m = FakeModel(e, finish())
            val r = loop(m).run("t")
            assertTrue("$e", r is TaskState.Failed && (r as TaskState.Failed).reason.isNotBlank())
            assertEquals(1, m.requests.size)
        }
    }

    @Test fun rateLimitedFollowsRetryAfter() = runTest {
        val m = FakeModel(ModelError.RateLimited(5000), finish())
        com.example.shiina.core.testing.assertAnswered(DONE, loop(m).run("t"))
        assertTrue("cooldown should be close to Retry-After: $currentTime", currentTime in 4_000..5_000)
    }

    // Transient faults (rate limit, network, 5xx) share one retry budget and back off exponentially: 1 s, 2 s, 4 s.
    @Test fun transientErrorsShareBoundedBackoff() = runTest {
        val m = FakeModel(ModelError.RateLimited(null), ModelError.Network(), ModelError.Server(503), finish())
        com.example.shiina.core.testing.assertAnswered(DONE, loop(m).run("t"))
        assertEquals(4, m.requests.size)
        assertTrue("backoff should total close to 7s: $currentTime", currentTime in 6_000..7_000)

        val always = FakeModel(ModelError.Network(), ModelError.Network(), ModelError.Network(), ModelError.Network(), finish())
        val r = loop(always).run("t")
        assertTrue("$r", r is TaskState.Failed && r.kind == FailKind.Model)
        assertEquals(4, always.requests.size)
    }

    @Test fun serverErrorsRetryOnly5xx() = runTest {
        val down = FakeModel(ModelError.Server(500), finish())
        com.example.shiina.core.testing.assertAnswered(DONE, loop(down).run("t"))
        assertEquals(2, down.requests.size)

        val bad = FakeModel(ModelError.Server(400), finish())
        val r = loop(bad).run("t")
        assertTrue("$r", r is TaskState.Failed && "400" in r.reason)
        assertEquals(1, bad.requests.size)
    }

    // Every retry enters the run record: fault name, attempt number, how long it waited.
    @Test fun retriesAreRecorded() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(runId: String?, mediaId: Int, png: ByteArray) = Unit
        }
        loop(FakeModel(ModelError.Server(502), ModelError.RateLimited(1500), finish()), sink = sink).run("t")
        val retries = events.filterIsInstance<RunEvent.State>().filter { it.name == "model_retry" }.map { it.detail }
        assertEquals(listOf("main server_502 #1 1000ms", "main rate_limited #2 1500ms"), retries)
    }

    // Cancelling during the backoff wait: no further request is sent; the task ends as cancelled.
    @Test fun cancelDuringBackoff() = runTest {
        val m = FakeModel(ModelError.Server(503), finish())
        val l = loop(m)
        val run = async { l.run("t") }
        runCurrent()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(1, m.requests.size)
    }

    @Test fun unexpectedModelExceptionFails() = runTest {
        val l = loop(FakeModel(IllegalStateException("boom")))
        assertEquals(TaskState.Failed("Model call error: boom", FailKind.Model, FailureCode.ModelException("boom")), l.run("t"))
        assertEquals(TaskState.Failed("Model call error: boom", FailKind.Model, FailureCode.ModelException("boom")), l.state.value)
    }

    @Test fun rateLimitWaitIsCapped() = runTest {
        loop(FakeModel(ModelError.RateLimited(600_000), finish())).run("t")
        assertTrue("cooldown should be capped near 30s: $currentTime", currentTime in 29_000..30_000)
    }

    // A streaming reply cut without closeout: the reply is neither in history nor executed; resend as-is; the partial text on the UI is cleared before the retry.
    @Test fun streamCutIsRetriedWithoutKeepingPartialText() = runTest {
        lateinit var l: AgentLoop
        val previews = mutableListOf<String?>()
        val requests = mutableListOf<List<Message>>()
        fun preview() = (l.state.value as? TaskState.Running)?.preview
        val model = object : StreamingChatModel {
            override val capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = error("streaming should be used")
            override suspend fun completeStreaming(
                system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
            ): ModelReply {
                requests += messages
                if (requests.size == 1) {
                    onText("half a sen")
                    previews += preview()
                    throw ModelError.StreamCut()
                }
                previews += preview()
                onText(DONE)
                return finish()
            }
        }
        l = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", retry = FIXED_RETRY, streamReplies = true)
        com.example.shiina.core.testing.assertAnswered(DONE, l.run("t"))
        assertEquals(listOf("half a sen", null), previews)
        assertEquals(2, requests.size)
        assertEquals(requests[0], requests[1])
        assertEquals(1000, currentTime)
    }

    @Test fun streamedProgressBlockIsNeverShown() = runTest {
        lateinit var l: AgentLoop
        val previews = mutableListOf<String?>()
        fun preview() = (l.state.value as? TaskState.Running)?.preview
        val block = """<task_progress>{"criteria":["Saved"],"complete":false}</task_progress>"""
        var calls = 0
        val model = object : StreamingChatModel {
            override val capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = error("streaming should be used")
            override suspend fun completeStreaming(
                system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
            ): ModelReply {
                if (calls++ > 0) {
                    onText(DONE)
                    return finish()
                }
                onText("Saving"); previews += preview()
                onText("Saving<task_pro"); previews += preview()
                onText("Saving${block}more"); previews += preview()
                return reply(Part.Text("Saving${block}more"), call("phone_observe"))
            }
        }
        l = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", streamReplies = true)
        com.example.shiina.core.testing.assertAnswered(DONE, l.run("t"))
        assertEquals(listOf("Saving", "Saving", "Savingmore"), previews)
    }

    @Test fun networkErrorRetriesAfterOneSecond() = runTest {
        val m = FakeModel(ModelError.Network(), finish())
        com.example.shiina.core.testing.assertAnswered(DONE, loop(m).run("t"))
        assertEquals(1000, currentTime)
    }

    @Test fun reportFailureEndsFailedWithMessage() = runTest {
        val r = loop(FakeModel(tools(call("end_not_done", """{"message":"Out of stock"}""")))).run("t")
        assertEquals(TaskState.Failed("Out of stock", FailKind.GaveUp), r)
    }

    @Test fun cancelEndsWithCancelled() = runTest {
        val l = loop(FakeModel(tools(call("hand_to_user", """{"reason":"other","message":"m"}"""))))
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(TaskState.Cancelled, l.state.value)
    }

    @Test fun cancelDuringModelCall() = runTest {
        val hang = object : ChatModel {
            override val capabilities = Capabilities(true, 1000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = awaitCancellation()
        }
        val l = loop(hang)
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
    }

    @Test fun gateIsCalledBeforeWritingTools() = runTest {
        val s = FakeScreen()
        val open = CompletableDeferred<Unit>()
        var gates = 0
        val m = FakeModel(tools(call("phone_observe")), tools(call("phone_tap", """{"x":1,"y":1}""")), finish())
        val l = loop(m, s) { gates++; open.await() }
        val run = async { l.run("t") }
        advanceUntilIdle()
        // observe does not go through the gate; at tap time the gate suspends, so the tap has not executed yet.
        assertEquals(1, gates)
        assertTrue(s.calls.isEmpty())
        open.complete(Unit)
        com.example.shiina.core.testing.assertAnswered(DONE, run.await())
        assertEquals(1, s.calls.size)
        assertEquals(1, gates) // finish is not a write operation
    }

    @Test fun gateReportsWaitingUnlockThenRunning() = gateReports(TaskState.Held(GateReason("waiting_unlock")), clearWithNull = true)

    @Test fun gateReportsPausedAndRunningIsRestoredWithoutNull() = gateReports(TaskState.Held(GateReason("paused", "the phone was taken away", resumable = true)), clearWithNull = false)

    /** While suspended the outside sees the gate-reported state; once released (null passed or not), the state is Running again by the time the tool executes. */
    private fun gateReports(waiting: TaskState, clearWithNull: Boolean) = runTest {
        val open = CompletableDeferred<Unit>()
        var stateDuringTap: TaskState? = null
        lateinit var l: AgentLoop
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun tapXY(x: Int, y: Int): ActionResult {
                stateDuringTap = l.state.value
                return ActionResult.Ok()
            }
        }
        val m = FakeModel(reply(Part.Text("Tap it"), call("phone_tap", """{"x":1,"y":1}""")), finish())
        l = AgentLoop(m, toolDispatcher(screen), "B", gate = { setWaiting ->
            setWaiting(waiting)
            open.await()
            if (clearWithNull) setWaiting(null)
        })
        val run = async { l.run("t") }
        advanceUntilIdle()
        assertEquals(waiting, l.state.value)
        assertNull(stateDuringTap)
        open.complete(Unit)
        com.example.shiina.core.testing.assertAnswered(DONE, run.await())
        assertEquals(TaskState.Running(1, "Tap it", "phone_tap", narration = "Tap it"), stateDuringTap)
    }

    @Test fun repeatedTapWithProgressCanExceedOldStepLimit() = runTest {
        // While the screen keeps changing, the same action may exceed the old 60-step cap.
        val s = FakeScreen().apply { result = ActionResult.Ok(changed = true) }
        val m = FakeModel(*(1..65).map { tools(call("phone_tap", """{"x":105,"y":106}""")) }.toTypedArray(), finish())
        loop(m, s, maxSteps = Int.MAX_VALUE).run("t")
        assertEquals(65, s.calls.size)
    }

    @Test fun typingTheSameQueryAgainSuggestsReportFailure() = runTest {
        // The first type's result carries the screen (always sent now); sighting it counts as a new state and clears the no-progress count, so the stuck verdict lands on the fourth type instead of the third
        val m = FakeModel(
            tools(call("phone_type_text", """{"text":"backtrack"}""")), tools(call("phone_type_text", """{"text":"time"}""")),
            tools(call("phone_type_text", """{"text":" backtrack ","ref":"@e2","snapshotId":"s9"}""")),
            tools(call("phone_type_text", """{"text":"backtrack"}""")), finish(),
        )
        loop(m).run("t")
        assertNull(m.requests[1].withoutRuntime().lastResults().single().json()["advice"])
        assertNull(m.requests[2].withoutRuntime().lastResults().single().json()["advice"])
        assertNull(m.requests[3].withoutRuntime().lastResults().single().json()["advice"])
        val again = m.requests[4].withoutRuntime().lastResults().single().json()
        assertTrue(again.s("advice"), "backtrack" in again.s("advice") && "end_not_done" in again.s("advice"))
    }

    @Test fun sameQueryInAnotherAppIsNotARepeat() = runTest {
        val pkgs = ArrayDeque(listOf("com.a", "com.b"))
        val s = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("s${pkgs.size}", pkgs.removeFirst(), emptyList(), 1080, 2400)
        }
        val m = FakeModel(
            tools(call("phone_observe")), tools(call("phone_type_text", """{"text":"weather"}""")),
            tools(call("phone_observe")), tools(call("phone_type_text", """{"text":"weather"}""")), finish(),
        )
        AgentLoop(m, toolDispatcher(s), "BASE").run("t")
        assertNull(m.requests[4].withoutRuntime().lastResults().single().json()["advice"])
    }

    @Test fun repeatedPasswordIsNeverEchoedInAdvice() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Ok(secret = true) }
        val m = FakeModel(tools(call("phone_type_text", """{"text":"pw123456"}""")), tools(call("phone_type_text", """{"text":"pw123456"}""")), finish())
        loop(m, s).run("t")
        assertNull(m.requests[2].withoutRuntime().lastResults().single().json()["advice"])
    }

    @Test fun progressCheckSuggestsGivingUpHonestlyHalfwayThrough() = runTest {
        // A different wait each step, so the repeat protection never triggers.
        val m = FakeModel(*(1..20).map { tools(call("wait", """{"seconds":${1 + it / 10.0}}""")) }.toTypedArray())
        loop(m, maxSteps = 20).run("t")
        fun notes(i: Int) = m.requests[i].filter { it.role == Role.User }.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
        // requests[i] is the request sent for step i+1: no reminder before 10 steps used; one each at 10 and 15 used.
        assertTrue(notes(9).none { "end_not_done" in it })
        val half = notes(10).filter { "end_not_done" in it }
        assertEquals(1, half.size)
        assertTrue(half.single(), "10 of 20" in half.single())
        assertEquals(1, notes(14).count { "end_not_done" in it })
        assertEquals(2, notes(15).count { "end_not_done" in it })
    }

    @Test fun giveUpRemindersTellAnAnswerFromAFailure() = runTest {
        // A missing wanted feature, entry or value makes the result unattainable; only for yes/no questions, when the app's search explicitly says none, is that the answer -- answer directly and quote the text that was read.
        fun separates(s: String) = "feature" in s && "end_not_done" in s && "yes/no question about whether something exists" in s && "definitive" in s
        val taps = mutableListOf<Any>()
        repeat(6) { taps += tools(call("phone_tap", """{"x":105,"y":106}""")) }
        taps += finish()
        val m = FakeModel(*taps.toTypedArray())
        loop(m, FakeScreen().apply { result = ActionResult.Ok(changed = true) }).run("t")
        assertNull(m.requests[6].withoutRuntime().lastResults().single().json()["advice"])

        val typed = FakeModel(tools(call("phone_type_text", """{"text":"Zhang San"}""")), tools(call("phone_type_text", """{"text":"Zhang San"}""")), finish())
        loop(typed).run("t")
        assertNull(typed.requests[2].withoutRuntime().lastResults().single().json()["advice"])

        val w = FakeModel(*(1..11).map { tools(call("wait", """{"seconds":${1 + it / 10.0}}""")) }.toTypedArray(), finish())
        loop(w, maxSteps = 20).run("t")
        val check = w.requests[10].filter { it.role == Role.User }.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
            .single { "Progress check" in it }
        assertTrue(check, separates(check))
    }

    @Test fun unchangedElementListClosesOutWithoutNewData() = runTest {
        // After reading the same element list up to the cap, the no-new-data closeout runs first; if the closeout still only acts and never gives a result, the guard stops the run.
        var i = 0
        val script = mutableListOf<Any>(tools(call("phone_observe")))
        repeat(12) {
            script += tools(call("phone_tap", """{"x":${(i++) * 80},"y":10}"""))
            script += tools(call("phone_observe"))
        }
        val r = loop(FakeModel(*script.toTypedArray())).run("t")
        assertTrue("$r", r is TaskState.Failed && "Read no new data ${NewDataTracker.LIMIT} times in a row" in r.reason)
    }

    @Test fun visibleButUnreadableTreeStopsAfterThreeNoEffectTaps() = runTest {
        val s = object : ScreenPort by FakeScreen() {
            private val empty = ScreenSnapshot("visible", "com.example", emptyList(), 1080, 2400)
            override suspend fun snapshot() = empty
            override suspend fun peek() = empty
        }
        val m = FakeModel(*(1..4).map { tools(call("phone_tap", """{"x":500,"y":500}""")) }.toTypedArray())
        val r = AgentLoop(m, toolDispatcher(s), "BASE", retry = FIXED_RETRY).run("t")
        assertTrue("$r", r is TaskState.Failed && r.kind == FailKind.Guard)
        assertTrue("$r", r is TaskState.Failed && "not respond" in r.reason)
        // The first tap's result carries the screen (always sent now); sighting it counts as a new state and clears the no-progress count, so the stop lands on the fourth tap instead of the third
        assertEquals(4, m.requests.size)
    }

    @Test fun screenshotsFollowToolResults() = runTest {
        val m = FakeModel(tools(call("phone_observe")), finish())
        loop(m, vision = true).run("t")
        val msgs = m.requests[1]
        assertEquals(Role.Tool, msgs[2].role)
        assertEquals(Role.User, msgs[3].role)
        assertTrue(msgs[3].parts.any { it is Part.Image })
    }

    @Test fun recalledScreenshotsAreSentAsImagesAndCountAsNew() = runTest {
        val recall = call("view_past_screens", """{"ids":[1]}""")
        val m = FakeModel(*Array(4) { tools(call("phone_observe")) }, tools(recall), finish())
        var reads = 0
        val changing = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot {
                reads++
                return ScreenSnapshot("snap$reads", "com.x", listOf(label("@e1", "screen $reads")), 1080, 2400)
            }
        }
        AgentLoop(m, toolDispatcher(changing), "BASE", retry = FIXED_RETRY).run("t")
        val msgs = m.requests[5].withoutRuntime()
        val at = msgs.indexOfFirst { it.parts.any { p -> p is Part.ToolResult && p.callId == recall.id } }
        val after = msgs[at + 1]
        assertEquals(Role.User, after.role)
        assertEquals(1, after.parts.count { it is Part.Image })
        assertTrue(after.parts.any { it is Part.Text && "earlier" in it.text })
        // The recalled screenshot is the latest frame, kept; the prune line has not advanced (5 round trips), so the earlier read screenshots are all still there.
        assertEquals(4, msgs.take(at).sumOf { msg -> msg.parts.count { it is Part.Image } })

        val text = FakeModel(tools(call("phone_observe")), tools(call("view_past_screens", """{"ids":[1]}""")), finish())
        loop(text).run("t")
        val last = text.requests[2]
        assertTrue(last.any { msg -> msg.parts.any { it is Part.Image } })
        // view_past_screens is a read-only diagnostic tool, not an action.
        assertTrue(verb("view_past_screens") in DIAGNOSTIC_VERBS)
    }

    @Test fun coffeeTaskConfirmsGoalsWithoutCountingClicksOrClosingOnFiveNotes() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        fun block(json: String) = "<task_progress>$json</task_progress>"
        fun step(seconds: Double, narration: String, json: String? = null) =
            reply(Part.Text(narration + json?.let(::block).orEmpty()), call("wait", """{"seconds":$seconds}"""))
        val address = """{"confirmed":[{"id":1,"evidence":"the Amap address card shows the Tianmuli address"}]}"""
        val m = FakeModel(
            reply(Part.Text(block("""{"criteria":["Confirm the address","Confirm the shop name","Recommend based on the five notes"],"metric":{"name":"Steps completed","done":0,"total":3}}""")),
                call("phone_launch_app", """{"packageName":"com.x","reason":"Check the address card"}""")),
            step(0.2, "Address verified", address),
            step(0.3, "Opened Dianping"),
            step(0.4, "Opened the shop page", address), // re-reporting the address is not taken as confirming the shop name
            reply(Part.Text(block("""{"confirmed":[{"id":2,"evidence":"the shop page title is Sunnyhill Coffee"}]}""")), call("phone_observe")),
            step(0.6, "All notes read", """{"metric":{"name":"Notes read","done":5,"total":5},"complete":true}"""),
            finish(block("""{"confirmed":[{"id":3,"evidence":"Recommend based on the five notes: latte"}]}""") + "Recommended latte"),
        )
        val end = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink).run("Find a coffee shop and recommend a coffee")
        com.example.shiina.core.testing.assertAnswered("Recommended latte", end)
        val updates = events.filterIsInstance<RunEvent.Criteria>()
        assertEquals(listOf(0, 1, 2, 2, 3), updates.map { it.confirmedIds?.size })
        assertEquals(listOf(false, false, false, false, true), updates.map { it.complete })
        assertEquals(7, m.requests.size)
        assertTrue(events.none { it is RunEvent.State && it.name == "task_progress_plan_reminder" })
        assertTrue("phone_observe" in m.offeredTools.last())
        fun runtime(i: Int) = m.requests[i].last().parts.filterIsInstance<Part.Text>().last().text
        assertTrue("2: " in runtime(4) && "1: " !in runtime(4))
        assertTrue("report its ID and evidence" in runtime(4))
        assertTrue("report its ID and evidence" !in runtime(5))
        assertTrue("3: " in runtime(6) && "2: " !in runtime(6))
    }

    @Test fun missingChecklistCanBeBackfilledOnTheNextCoffeeTaskReply() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun listApps() = listOf("com.autonavi.minimap" to "Amap")
        }
        val m = FakeModel(
            tools(call("phone_list_apps")), // the first call built no checklist, but the tool result already confirms the first item
            reply(Part.Text("""<task_progress>{"criteria":["Confirm Amap is installed","Confirm the coffee shop name","Give a recommendation"],"confirmed":[{"id":1,"evidence":"the installed list has Amap"}]}</task_progress>"""),
                call("wait", """{"seconds":0.2}""")),
            finish("Amap is installed; the shop name and the recommendation are not verified yet."),
        )
        AgentLoop(m, toolDispatcher(screen), "BASE", sink = sink).run("Confirm Amap is installed, then find a coffee shop and give a recommendation")
        val runtime = m.requests.map { request -> request.last().parts.filterIsInstance<Part.Text>().last().text }
        assertEquals(3, runtime.size)
        assertFalse("No goal checklist" in runtime[0])
        assertTrue("No goal checklist" in runtime[1] && "<task_progress>" in runtime[1])
        assertTrue("Pending goal IDs: 2:" in runtime[2] && "3:" in runtime[2])
        val reported = events.filterIsInstance<RunEvent.Criteria>().single()
        assertEquals(setOf(1), reported.confirmedIds)
        assertEquals(3, reported.criteria.size)
    }

    @Test fun ignoredChecklistReminderDoesNotRepeatOrInventProgress() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val m = FakeModel(finish(""), tools(call("phone_list_apps")), tools(call("wait", """{"seconds":0.2}""")), finish())
        com.example.shiina.core.testing.assertAnswered(DONE, loop(m, sink = sink).run("Look up the shop"))
        val runtime = m.requests.map { it.last().parts.filterIsInstance<Part.Text>().last().text }
        assertEquals(listOf(false, false, true, false), runtime.map { "No goal checklist" in it })
        assertTrue(events.none { it is RunEvent.Criteria })
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "task_progress_plan_reminder" })
    }

    @Test fun completedQuantityClosesOutInsteadOfRecheckingForever() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val progress = """<task_progress>{"criteria":["Both are saved"],"metric":{"name":"Saved","done":2,"total":2},"complete":false}</task_progress>Saving the last one"""
        val m = FakeModel(
            reply(Part.Text(progress), call("phone_observe")),
            finish("""<task_progress>{"complete":true}</task_progress>$DONE"""),
            tools(call("phone_observe")), // the old behaviour would keep re-verifying here
        )
        val end = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink).run("Save both entries")
        com.example.shiina.core.testing.assertAnswered(DONE, end)
        assertEquals(2, m.requests.size)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
        val criteria = events.filterIsInstance<RunEvent.Criteria>().last()
        assertTrue(criteria.complete)
        assertEquals(RunEvent.Progress("Saved", 2, 2), criteria.progress)
        assertTrue(m.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().none { "task_progress" in it.text })
    }

    @Test fun repeatedCollectionWithoutNewDataStopsAndSummarizes() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val progress = """<task_progress>{"criteria":["Collect all records"],"metric":{"name":"Collected","done":1,"boundary":"record 1"}}</task_progress>Starting to collect"""
        val m = FakeModel(
            reply(Part.Text(progress), call("phone_observe")),
            *Array(NewDataTracker.LIMIT) { tools(call("phone_observe")) },
            finish(),
            tools(call("phone_scroll", """{"direction":"down"}""")), // must not execute again after the stagnation closeout
        )
        val end = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink).run("Collect the records")
        com.example.shiina.core.testing.assertAnswered(DONE, end)
        assertEquals(NewDataTracker.LIMIT + 2, m.requests.size)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "no_new_data" && it.detail == "${NewDataTracker.LIMIT}" })
        assertEquals("record 1", events.filterIsInstance<RunEvent.Criteria>().last().progress?.boundary)
        assertTrue(m.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().any {
            "no new content" in it.text && "Latest confirmed progress: Collected · 1 · record 1" in it.text
        })
    }

    @Test fun runningStateCarriesStepAndNote() = runTest {
        val seen = mutableListOf<TaskState>()
        lateinit var l: AgentLoop
        val inner = FakeModel(reply(Part.Text("Open Settings"), call("phone_observe")), finish())
        val spy = object : ChatModel by inner {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                seen += l.state.value
                return inner.complete(system, messages, tools)
            }
        }
        l = AgentLoop(spy, toolDispatcher(FakeScreen()), "B")
        l.run("t")
        assertEquals(TaskState.Running(1, ""), seen[0])
        assertEquals(TaskState.Running(2, "Open Settings"), seen[1])
    }

    private fun distinctWaits(n: Int, from: Int = 1) = (from until from + n).map { tools(call("wait", """{"seconds":${it / 10.0}}""")) }

    @Test fun contextTooLongRetriesOnceCompressed() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val script = distinctWaits(10) + ModelError.ContextTooLong() + distinctWaits(1, from = 11) + finish()
        val m = FakeModel(*script.toTypedArray())
        val r = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", 60, sink = sink).run("t")
        com.example.shiina.core.testing.assertAnswered(DONE, r)
        // The 11th call reports the overflow; it retries once with harder compression: the last 6 round trips kept, the earlier 4 folded into a summary.
        assertEquals(13, m.requests.size)
        assertEquals(21, m.requests[10].withoutRuntime().size)
        val retried = m.requests[11].withoutRuntime()
        assertEquals(1 + 1 + 6 * 2, retried.size)
        val summary = retried[1].plainText()
        assertTrue(summary, summary.startsWith(ContextCompressor.HEADER) && "Step 4 wait(0.4) → applied" in summary && "Step 5 " !in summary)
        // Afterwards only appends: the compressed result stays in front, one more round trip joins behind it.
        assertEquals(1 + 1 + 7 * 2, m.requests[12].withoutRuntime().size)
        assertEquals(retried, m.requests[12].withoutRuntime().take(retried.size))
        assertEquals(listOf(4), events.filterIsInstance<RunEvent.Compressed>().map { it.foldedSteps })

        // Still too long after compression: fail, no further retry.
        val again = FakeModel(*distinctWaits(10).toTypedArray(), ModelError.ContextTooLong(), ModelError.ContextTooLong())
        val failed = loop(again).run("t")
        assertTrue(failed is TaskState.Failed && failed.kind == FailKind.Model)
        assertEquals(12, again.requests.size)
    }

    @Test fun secondContextTooLongAfterAggressiveCompactionRecompacts() = runTest {
        // After the hard compression a few more steps ran and it overflowed again: re-compress hard from the full history and resend; the task still completes.
        val script = distinctWaits(10) + ModelError.ContextTooLong() + distinctWaits(4, from = 11) + ModelError.ContextTooLong() +
            distinctWaits(1, from = 15) + finish()
        val m = FakeModel(*script.toTypedArray())
        val r = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", 60).run("t")
        com.example.shiina.core.testing.assertAnswered(DONE, r)
        val overflowed = m.requests[15].withoutRuntime()
        val retried = m.requests[16].withoutRuntime()
        assertTrue("${retried.size} < ${overflowed.size}", retried.size < overflowed.size)
        val summary = retried[1].plainText()
        assertTrue(summary, summary.startsWith(ContextCompressor.HEADER) && "Step 8 " in summary && "Step 9 " !in summary)
    }

    @Test fun contextTooLongWithNothingToFoldFailsWithoutResending() = runTest {
        val m = FakeModel(*distinctWaits(3).toTypedArray(), ModelError.ContextTooLong(), finish())
        val r = loop(m).run("t")
        assertTrue(r is TaskState.Failed && r.kind == FailKind.Model)
        assertEquals(4, m.requests.size)
    }

    @Test fun compressedEventOnlyWhenFoldingChanges() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        // The context is tiny: the base prompt and tool definitions alone exceed the trigger point, even the lightest compression cannot get back below it, and each extra round trip folds one more step;
        // then one turn replies with empty words (reminded once), the folded count does not change, and no further event is recorded.
        val m = FakeModel(*distinctWaits(13).toTypedArray(), reply(Part.Text("")), finish(), contextTokens = 100)
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", 60, sink = sink).run("t")
        assertEquals(15, m.requests.size)
        assertEquals((1..12).toList(), events.filterIsInstance<RunEvent.Compressed>().map { it.foldedSteps })
    }

    @Test fun longTaskStaysUnderBudget() = runTest {
        // Each screen read is about 6000 chars; 60 steps, 32000-token context: the estimate of each sent message (times the uncalibrated ratio) must fit the usable window.
        var n = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot {
                n++
                val els = (1..40).map { UiElement("@e$it", "text", "item $it of screen read $n" + "x".repeat(140), 10, 10, listOf(0, 0, 9, 9), null, false, false, false) }
                return ScreenSnapshot("snap$n", "com.x", els, 1080, 2400)
            }
        }
        // Alternate two kinds of reads so the repeat guard never triggers.
        val script = (1..59).map { tools(call(if (it % 2 == 1) "phone_observe" else "phone_list_elements")) } + finish()
        val m = FakeModel(*script.toTypedArray(), contextTokens = 32_000)
        val l = AgentLoop(m, toolDispatcher(screen), "BASE", 60)
        com.example.shiina.core.testing.assertAnswered(DONE, l.run("long task"))
        assertEquals(60, m.requests.size)
        // Read the screen once to verify the observation really has ~6000 chars: with the phone group expanded this read would be folded to a placeholder by compression, so do not look at the copy sent to the model.
        val rawObservation = com.example.shiina.core.screen.uistate.ScreenJson.elements(screen.snapshot(), Int.MAX_VALUE).first
        assertTrue("observation should be about 6000+ chars, was ${rawObservation.toString().length}", rawObservation.toString().length >= 6000)
        val worst = m.requests.maxOf { TokenEstimate.of(it) }
        assertTrue("sent about $worst tokens", worst * ContextCompressor.UNCALIBRATED_SCALE <= ContextLimits.of(32_000).usable)
        // Pruning old reads alone already exceeds the budget (the compressor folds only when exceeded); after folding it is back within budget.
        assertTrue(m.requests.last().any { msg -> msg.plainText().startsWith(ContextCompressor.HEADER) })
    }

    @Test fun priorTurnsPrecedeTask() = runTest {
        val m = FakeModel(finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").run("Look it up again", listOf(Turn("Check the weather", "Sunny", "succeeded")))
        val first = m.requests[0].withoutRuntime()
        assertEquals(2, first.size)
        assertEquals(Role.User, first[0].role)
        assertTrue("Check the weather" in (first[0].parts.single() as Part.Text).text)
        assertEquals("Look it up again", (first[1].parts.single() as Part.Text).text)

        val none = FakeModel(finish())
        AgentLoop(none, toolDispatcher(FakeScreen()), "BASE").run("A standalone task")
        assertEquals(1, none.requests[0].withoutRuntime().size)
    }

    @Test fun loopIsAppendOnlyBelowTheThreshold() = runTest {
        val m = FakeModel(*Array(12) { tools(call("phone_observe")) }, finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").run("t")
        fun omitted(ms: List<Message>) = ms.flatMap { it.results() }.count { HistoryPruner.OMITTED in it.content }
        // Below the compression trigger: old reads are never pruned, each request is a prefix of the next.
        assertTrue(m.requests.all { omitted(it) == 0 })
        m.requests.zipWithNext().forEach { (a, b) -> assertEquals(a, b.subList(0, a.size)) }
    }

    @Test fun capabilitylessTextChatExecutesMemorySaveAndFinishes() = runTest {
        val spec = RunSpec(
            id = RunId("shiina-text"),
            goal = "Remember my favorite colour is blue",
            threadId = "shiina-chat",
            capabilities = emptySet(),
        )
        val memory = com.example.shiina.core.learn.memory.memStore()
        val utterances = com.example.shiina.core.learn.memory.UserUtterances()
        val dispatcher = toolDispatcher(
            FakeScreen(),
            runSpec = spec,
            memory = memory,
            utterances = utterances,
            conversationId = "shiina-chat",
        )
        val m = FakeModel(
            tools(call("memory_save", """{"kind":"preference","content":"My favorite colour is blue","quote":"Remember my favorite colour is blue"}""")),
            finish("Saved your favorite colour."),
        )
        val end = AgentLoop(m, dispatcher, "BASE", memory = memory).run(spec, RunInbox())
        com.example.shiina.core.testing.assertAnswered("Saved your favorite colour.", end)
        assertTrue("request_confirmation should not be offered without surfaces", "request_confirmation" !in m.offeredTools.first())
    }
}
