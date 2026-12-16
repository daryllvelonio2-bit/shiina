package com.example.shiina.core.agent

import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.learn.replay.MemRoutes
import com.example.shiina.core.learn.replay.Notes
import com.example.shiina.core.learn.replay.PagedScreen
import com.example.shiina.core.learn.replay.RouteMatcher
import com.example.shiina.core.learn.replay.RouteStep
import com.example.shiina.core.learn.replay.Selector
import com.example.shiina.core.learn.replay.ui
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.testing.PromptSurface
import kotlinx.coroutines.runBlocking
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

/**
 * The note told to the model when experience replay hands back, one per outcome, produced through a real AgentLoop and written verbatim into the golden file (prompt-surface/feedback-replay.txt).
 * The golden file was generated on pre-refactor code: after the note is assembled from the feedback catalog it must match byte for byte.
 */
class ReplayNoticeSurfaceTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("m${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private class FailingTap(base: PagedScreen) : ScreenPort by base {
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed("obscured")
    }

    /** The note appended to the conversation on hand-back (the passage containing "based on past experience"). */
    private fun notice(screen: ScreenPort, route: com.example.shiina.core.learn.replay.Route = Notes.route()): String {
        val main = FakeModel(text("Done"))
        runBlocking {
            AgentLoop(main, toolDispatcher(screen), "BASE", flags = SpeedFlags(replay = true),
                routes = RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["The weather is nice today"]}""")), MemRoutes(route), null)).run("Write The weather is nice today in the notepad")
        }
        return main.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.single { "following a way that worked before" in it || "earlier way of doing this" in it }
    }

    @Test fun everyReplayOutcome() {
        val items = mutableListOf<Pair<String, String>>()
        items += "completed" to notice(Notes.screen())
        items += "diverged, not executed" to notice(Notes.screen().apply {
            pages["home"] = listOf(ui("@e4", "text", "Please sign in first", listOf(0, 0, 999, 60), clickable = false))
        })
        items += "diverged, executed without effect" to notice(Notes.screen().apply { links.clear() })
        items += "diverged with error code" to notice(FailingTap(Notes.screen()))
        val send = Notes.steps.take(1) + RouteStep("phone_tap", "{}", Selector("button", "Submit order", "n:id/send", listOf(0, 900, 300, 999), 0, true), Notes.homeA, Notes.editorA)
        items += "stopped for confirmation" to notice(Notes.screen().apply {
            pages["home"] = Notes.home + ui("@e5", "button", "Submit order", listOf(0, 900, 300, 999), rid = "n:id/send")
        }, Notes.route(send))
        PromptSurface.check("feedback-replay", PromptSurface.entries(items))
    }
}
