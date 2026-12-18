package com.example.shiina.core.agent

import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.learn.replay.Events
import com.example.shiina.core.learn.replay.MemRoutes
import com.example.shiina.core.learn.replay.Notes
import com.example.shiina.core.learn.replay.PagedScreen
import com.example.shiina.core.learn.replay.ROUTE_DISABLED_STATE
import com.example.shiina.core.learn.replay.RouteMatcher
import com.example.shiina.core.learn.replay.ui
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.safety.verify.Verifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

class AgentLoopReplayTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("m${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val finish = text("Done; the screen has a new note")
    private val pick = """{"route": 1, "slots": ["The weather is nice today"]}"""
    private val pass = """{"checks": [{"criterion": "t", "status": "met", "quote": "New note"}], "verdict": "pass", "reason": "It is on the screen"}"""
    private val goal = "Write The weather is nice today in the notepad"

    private class Run(val sink: Events, val main: FakeModel, val store: MemRoutes, val screen: ScreenPort)

    private fun run(
        screen: ScreenPort = Notes.screen(), store: MemRoutes = MemRoutes(Notes.route()), main: FakeModel = FakeModel(finish),
        matcher: ChatModel = FakeModel(text(pick)), flags: SpeedFlags = SpeedFlags(replay = true), verifier: Verifier? = null,
        task: String = goal,
        /** The outcome judged after the answer is handed over (in the product it is judged after the result reaches the user); a route records a success only when the task was done. */
        outcome: RunOutcome = RunOutcome.Done,
    ): Run {
        val sink = Events()
        runBlocking {
            val agent = AgentLoop(main, toolDispatcher(screen), "BASE", sink = sink, flags = flags, verifier = verifier,
                routes = RouteMatcher(matcher, store, null))
            agent.run(task)
            agent.noteOutcome(outcome)
        }
        return Run(sink, main, store, screen)
    }

    /** All text folded back into the conversation on handback: the explanation plus the results of the screen-read call pair. */
    private fun firstPrompt(r: Run) = r.main.requests.first().drop(1).flatMap { it.parts }.joinToString("") {
        when (it) {
            is Part.Text -> it.text
            is Part.ToolResult -> it.content
            else -> ""
        }
    }

    @Test fun goalsThatNameTheWebAreNotReplayed() {
        val matcher = FakeModel(text(pick))
        val r = run(matcher = matcher, task = "Use the web to $goal")
        assertTrue(r.sink.all.filterIsInstance<RunEvent.Replay>().isEmpty())
        assertTrue(matcher.requests.isEmpty())
    }

    @Test fun divergedHandsBackWithSummaryAndFullScreen() {
        val s = Notes.screen()
        s.pages["home"] = listOf(ui("@e4", "text", "Please sign in first", listOf(0, 0, 999, 60), clickable = false))
        val r = run(screen = s)
        val msg = firstPrompt(r)
        assertTrue(msg, msg.contains("1 of 3 steps were run automatically, following a way that worked before"))
        assertTrue(msg, msg.contains("1. phone_launch_app com.notes"))
        assertTrue(msg, msg.contains("Step 2 expected"))
        assertTrue(msg, msg.contains("Please sign in first"))
        // With a full screen read (numbers and snapshotId) the model can continue directly
        assertTrue(msg, msg.contains("\"snapshotId\"") && msg.contains("\"ref\":\"@e4\""))
        // The screen read is a call/result pair (the assistant's call first, the result right after), so every API's pairing requirement is met
        val h = r.main.requests.first().withoutRuntime()
        val callAt = h.indexOfFirst { m -> m.role == Role.Assistant && m.parts.any { it is Part.ToolCall && it.id == "replay_handback" && it.name == "phone_list_elements" } }
        assertTrue(callAt > 0)
        assertEquals("replay_handback", (h[callAt + 1].parts.single() as Part.ToolResult).callId)
        assertEquals(callAt + 3, h.size)
        assertTrue(h.last().parts.any { it is Part.Image })
        assertEquals(listOf(true, false), r.sink.all.filterIsInstance<RunEvent.Replay>().map { it.matched })
        assertEquals(1, r.store.m["r1"]!!.consecutiveMisses)
        assertFalse(r.store.m["r1"]!!.disabled)
    }

    @Test fun executedButUnchangedStepToldToModel() {
        val s = Notes.screen().apply { links.clear() }
        val msg = firstPrompt(run(screen = s))
        assertTrue(msg, msg.contains("Step 2 was run, but the expected change did not show"))
    }

    @Test fun unreadableHandbackScreenStillContinues() {
        val s = Notes.screen().apply { failReads = true }
        val r = run(screen = s)
        val msg = firstPrompt(r)
        assertTrue(msg, msg.contains("The current screen could not be read"))
        assertEquals("succeeded", r.sink.all.filterIsInstance<RunEvent.TaskEnded>().single().outcome)
    }

    @Test fun completedStillRequiresAnAnswer() {
        // The route finishing still needs the model's own answer; an answer counts as a route success only once verified:
        // the "New note" this answer quotes was read (the literal check matched, so no separate verification is requested).
        val ok = run(main = FakeModel(text("Done, in \u201cNew note\u201d")), verifier = Verifier(FakeModel(text(pass)), null))
        assertTrue(firstPrompt(ok).contains("All steps of the earlier way of doing this were run"))
        assertEquals(1, ok.main.requests.size)
        assertTrue(ok.sink.all.none { it is RunEvent.Verifier })
        assertEquals(1, ok.store.m["r1"]!!.successes)

        val gaveUp = run(main = FakeModel(call("end_not_done", """{"message":"It did not get written"}""")), verifier = Verifier(FakeModel(text(pass)), null))
        assertTrue(gaveUp.sink.all.none { it is RunEvent.Verifier })
        assertEquals(0, gaveUp.store.m["r1"]!!.successes)

        // No verifiable value in the answer and no verification requested: judged done, so a success is recorded (learning looks at the outcome, not the verification)
        assertEquals(1, run().store.m["r1"]!!.successes)
        // Verified but mismatched (still marked unconfirmed after one bounce back): no success recorded
        val doubtful = run(main = FakeModel(text("Done, in \u201cOld draft 42\u201d"), text("Done, in \u201cOld draft 42\u201d")))
        assertEquals(0, doubtful.store.m["r1"]!!.successes)
    }

    @Test fun routeSuccessOnlyWhenJudgedDone() {
        // The answer verified, but judged partial, not done, or unknown: no success recorded either way
        for (o in listOf(RunOutcome.Partial, RunOutcome.NotPossible, RunOutcome.Unknown)) {
            val r = run(main = FakeModel(text("Done, in \u201cNew note\u201d")), verifier = Verifier(FakeModel(text(pass)), null), outcome = o)
            assertEquals(o.wire, 0, r.store.m["r1"]!!.successes)
        }
    }

    @Test fun twoMissesAtSameStepDisableRoute() {
        val store = MemRoutes(Notes.route())
        fun broken() = Notes.screen().apply { pages["home"] = listOf(ui("@e4", "text", "Please sign in first", listOf(0, 0, 999, 60), clickable = false)) }
        run(screen = broken(), store = store)
        assertFalse(store.m["r1"]!!.disabled)
        run(screen = broken(), store = store)
        assertTrue(store.m["r1"]!!.disabled)
        // After disabling it is no longer a candidate: the matcher model is not called
        val m = FakeModel()
        run(store = store, matcher = m)
        assertTrue(m.requests.isEmpty())
    }

    // When the user is using the route's app and the steps could not run: an environmental cause is not a mismatch, and occasional misses do not disable the route;
    // being stuck on the same step up to its own limit disables it too (a long-stuck route stops wasting a run every time), and the fact is recorded.
    @Test fun blockedStepsDisableOnlyAfterTheirOwnLimit() {
        val store = MemRoutes(Notes.route())
        fun busy() = Notes.screen().let { s -> object : ScreenPort by s {
            override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Failed("app_in_use_by_user")
        } }
        val limit = RouteReplay.ROUTE_BLOCKED_TO_DISABLE
        assertTrue(limit > RouteReplay.ROUTE_MISSES_TO_DISABLE)
        val runs = List(limit - 1) { run(screen = busy(), store = store) }
        val r1 = store.m["r1"]!!
        assertFalse(r1.disabled)
        assertEquals(0, r1.consecutiveMisses)
        assertEquals(limit - 1, r1.consecutiveBlocked)
        assertTrue(runs.all { r -> r.sink.all.none { it is RunEvent.State && it.name == ROUTE_DISABLED_STATE } })
        val last = run(screen = busy(), store = store)
        assertTrue(store.m["r1"]!!.disabled)
        assertEquals(listOf("r1"), last.sink.all.filterIsInstance<RunEvent.State>().filter { it.name == ROUTE_DISABLED_STATE }.map { it.detail })
    }

    // Between the stuck runs one replay got past (not stuck here): the stuck count restarts.
    @Test fun blockedCountResetsWhenReplayGetsPast() {
        val store = MemRoutes(Notes.route())
        fun busy() = Notes.screen().let { s -> object : ScreenPort by s {
            override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Failed("app_in_use_by_user")
        } }
        repeat(RouteReplay.ROUTE_BLOCKED_TO_DISABLE - 1) { run(screen = busy(), store = store) }
        run(store = store)
        repeat(RouteReplay.ROUTE_BLOCKED_TO_DISABLE - 1) { run(screen = busy(), store = store) }
        assertFalse(store.m["r1"]!!.disabled)
    }

    // The page mismatched the record twice: the route is disabled, and the fact is recorded in the task (the result card tells the user from it).
    @Test fun disablingRouteIsRecorded() {
        val store = MemRoutes(Notes.route())
        fun broken() = Notes.screen().apply { pages["home"] = listOf(ui("@e4", "text", "Please sign in first", listOf(0, 0, 999, 60), clickable = false)) }
        val first = run(screen = broken(), store = store)
        assertTrue(first.sink.all.none { it is RunEvent.State && it.name == ROUTE_DISABLED_STATE })
        val second = run(screen = broken(), store = store)
        val noted = second.sink.all.filterIsInstance<RunEvent.State>().filter { it.name == ROUTE_DISABLED_STATE }
        assertEquals(listOf("r1"), noted.map { it.detail })
    }

    @Test fun replayOffNoMatcherCall() {
        val m = FakeModel()
        val s = Notes.screen()
        val r = run(screen = s, matcher = m, flags = SpeedFlags.OFF)
        assertTrue(m.requests.isEmpty())
        assertTrue(r.sink.all.none { it is RunEvent.Replay })
        assertTrue(s.typed.isEmpty())
    }

    @Test fun noModelCallsDuringReplay() {
        val s = Notes.screen()
        var typedWhenFirstAsked: List<String>? = null
        // Record what the port had received by the time the main model is first called: the replay never touches the main model.
        val main = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (typedWhenFirstAsked == null) typedWhenFirstAsked = s.typed.toList()
                return finish
            }
        }
        val sink = Events()
        val matcher = FakeModel(text(pick))
        runBlocking {
            AgentLoop(main, toolDispatcher(s), "BASE", sink = sink, flags = SpeedFlags(replay = true),
                routes = RouteMatcher(matcher, MemRoutes(Notes.route()), null)).run(goal)
        }
        assertEquals(listOf("The weather is nice today"), typedWhenFirstAsked)
        assertEquals(1, matcher.requests.size)
        val firstReply = sink.all.indexOfFirst { it is RunEvent.ModelReply }
        assertTrue(sink.all.withIndex().filter { it.value is RunEvent.Replay }.all { it.index < firstReply })
    }
}
