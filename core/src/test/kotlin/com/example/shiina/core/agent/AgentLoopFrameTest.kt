package com.example.shiina.core.agent

import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

/** A vision-capable main model: screenshots attach automatically after actions; screens in history before the cutoff line become recallable placeholders. */
class AgentLoopFrameTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("f${++seq}", name, args)
    private fun tools(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
    private fun finish() = com.example.shiina.core.testing.answerReply("done")
    private fun images(msgs: List<Message>) = msgs.flatMap { it.parts }.filterIsInstance<Part.Image>()

    @Test fun actionResultFollowedByFrameAndSentFramesAreKeptInOrder() = runTest {
        val tap = call("phone_tap", """{"x":500,"y":500}""")
        val m = FakeModel(tools(call("phone_observe")), tools(tap), *(1..5).map { tools(call("phone_tap", """{"x":${it * 100},"y":300}""")) }.toTypedArray(), finish())
        AgentLoop(m, toolDispatcher(FakeScreen(), visionEnabled = true), "BASE").run("t")
        val msgs = m.requests[2]
        val at = msgs.indexOfFirst { it.parts.any { p -> p is Part.ToolResult && p.callId == tap.id } }
        assertEquals(Role.Tool, msgs[at].role)
        // The image follows the tool result immediately, in a user message just like observe (call/result pairing on every provider API is unaffected)
        val frame = msgs[at + 1]
        assertEquals(Role.User, frame.role)
        val img = frame.parts.filterIsInstance<Part.Image>().single()
        assertEquals(2, img.screenshotId)
        assertTrue("\"screenshotId\":2" in (msgs[at].parts.single() as Part.ToolResult).content)
        // Already-sent screens are no longer replaced by placeholders: after the cutoff passes the first 5 round trips, those stay verbatim too (request prefix unchanged, cache still hits)
        assertEquals(listOf<Int?>(1, 2), images(msgs).map { it.screenshotId })
        assertEquals((1..6).toList(), images(m.requests[6]).map { it.screenshotId })
        val seventh = m.requests[7]
        assertEquals((1..7).toList(), images(seventh).map { it.screenshotId })
        assertTrue(seventh.none { msg -> msg.parts.any { it is Part.Text && it.text.startsWith(HistoryPruner.olderImage(0).substringBefore(";")) } })
    }

    @Test fun textOnlyMainGetsNoFrames() = runTest {
        val m = FakeModel(tools(call("phone_observe")), tools(call("phone_tap", """{"x":500,"y":500}""")), finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").run("t")
        assertTrue("images in requests: ${m.requests.map { images(it).map(Part.Image::screenshotId) }}", m.requests.all { images(it).isEmpty() })
        assertEquals(5, m.requests[2].withoutRuntime().size)
    }

    @Test fun adaptiveVisionDoesNotSendReadableScreenImagesToModel() = runTest {
        val m = FakeModel(tools(call("phone_observe")), tools(call("phone_back")), finish())
        AgentLoop(m, toolDispatcher(FakeScreen(), visionEnabled = true, adaptiveVision = true, inlineScreen = true), "BASE").run("t")
        assertTrue(m.requests.all { images(it).isEmpty() })
        assertTrue(m.requests[2].any { message -> message.parts.any { part ->
            part is Part.ToolResult && "\"screen\"" in part.content
        } })
    }

    @Test fun batchEndAttachesOneFrame() = runTest {
        val batch = call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_back","args":{}}]}""")
        val m = FakeModel(tools(batch), finish())
        AgentLoop(m, toolDispatcher(FakeScreen(), visionEnabled = true), "BASE", flags = SpeedFlags(batchSteps = true)).run("t")
        val msgs = m.requests[1]
        val at = msgs.indexOfFirst { it.parts.any { p -> p is Part.ToolResult && p.callId == batch.id } }
        assertEquals(Role.User, msgs[at + 1].role)
        assertEquals(1, images(msgs).size)
        assertEquals(images(msgs).single(), msgs[at + 1].parts.filterIsInstance<Part.Image>().single())
    }

    @Test fun adaptiveBatchExecutesTwoActionsInOneModelRoundWithoutImages() = runTest {
        val screen = FakeScreen().apply { result = com.example.shiina.core.screen.uistate.ActionResult.Ok(changed = true) }
        val batch = call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_back","args":{}}]}""")
        val m = FakeModel(tools(batch), finish())
        AgentLoop(m, toolDispatcher(screen, visionEnabled = true, adaptiveVision = true, inlineScreen = true), "BASE",
            flags = SpeedFlags(batchSteps = true, inlineScreen = true, adaptiveVision = true)).run("t")
        assertEquals(2, m.requests.size)
        assertEquals(listOf("back", "back"), screen.calls)
        assertTrue("images in requests: ${m.requests.map { images(it).map(Part.Image::screenshotId) }}", m.requests.all { images(it).isEmpty() })
    }
}
