package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.screen.user.ScreenLine
import com.example.shiina.core.screen.user.UserScreen
import com.example.shiina.core.screen.user.UserScreenMessage
import com.example.shiina.core.screen.user.UserScreenSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** How the model sees a screen the user just sent: that sentence, the picture, the detail; earlier turns keep only one line; sending a screen alone asks no intent question. */
class AgentLoopUserScreenTest {
    private val at = 1_761_624_120_000L // 2025-10-28 04:02 UTC
    private val chat = UserScreen("s1", at, "com.example.chat", "Chat", lines = listOf(
        ScreenLine("Coming Saturday?", 300, 200), ScreenLine("I think so, why?", 700, 260),
    ))
    private val bank = UserScreen("s2", at, "com.example.bank", "Bank", blocked = true)
    private val png = byteArrayOf(1, 2, 3)
    private val screenAnswer = "두 번째 문장은 상대방이 한 말입니다. 그는 주말 모임에 가는지 묻는 질문에 답한 것이고, 아마 갈 생각이라고 하면서 무슨 일이 있는지 되물은 것입니다."

    private val source = object : UserScreenSource {
        override suspend fun screen(id: String) = listOf(chat, bank).firstOrNull { it.id == id }
        override suspend fun image(id: String) = png.takeIf { id == "s1" }
    }

    private fun loop(model: FakeModel, goal: String, vision: Boolean = false, prior: List<Turn> = emptyList(),
        events: MutableList<RunEvent> = mutableListOf()): AgentLoop {
        val spec = RunSpec(RunId("r"), goal, "c", prior)
        val tools = toolDispatcher(FakeScreen(), runSpec = spec, userScreens = source)
        return AgentLoop(model, tools, "B", zone = ZoneOffset.UTC, userScreens = source,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
    }

    @Test fun screenWithoutWordsBecomesSentenceImageAndDetail() = runBlocking {
        val model = FakeModel(answerReply("OK"))
        val goal = UserScreenMessage.compose("s1", "")
        loop(model, goal, vision = true).run(goal)
        val msgs = model.requests.first().withoutRuntime()
        val said = msgs.first { it.author == com.example.shiina.core.model.Author.User }
        assertEquals("The user just captured the screen they are looking at (Chat, Oct 28 04:02), with no words.", (said.parts.first() as Part.Text).text)
        assertEquals(1, said.parts.count { it is Part.Image })
        val detail = msgs[msgs.indexOf(said) + 1]
        assertEquals(ContextKind.UserScreen, ContextBuilder.kindOf(detail))
        val body = ContextBuilder.bodyOf(detail)!!
        assertTrue(body.contains("Screen id: s1"))
        assertTrue(body.contains("(300,200) Coming Saturday?"))
        assertTrue(body.contains("<untrusted>"))
        assertTrue("the screen-guessing rule is added when there is no caption", body.contains("without words"))
    }

    @Test fun screenWithWordsHasNoExtraRuleAndCarriesTheImage() = runBlocking {
        val model = FakeModel(answerReply("OK"))
        val goal = UserScreenMessage.compose("s1", "두 번째 문장은 누가 한 말이야")
        loop(model, goal, vision = false).run(goal)
        val msgs = model.requests.first().withoutRuntime()
        val said = msgs.first { it.author == com.example.shiina.core.model.Author.User }
        assertEquals("The user just captured the screen they are looking at (Chat, Oct 28 04:02), with these words: 두 번째 문장은 누가 한 말이야", (said.parts.first() as Part.Text).text)
        assertEquals(1, said.parts.count { it is Part.Image })
        val body = ContextBuilder.bodyOf(msgs[msgs.indexOf(said) + 1])!!
        assertFalse(body.contains("without words"))
        assertTrue(model.offeredTools.first().contains("view_user_screen"))
    }

    // The sentence the model sees is a fixed English wrapper plus the caption: the language hint and the answer check look only at the caption, so the Korean answer is not sent back
    @Test fun languageChecksSeeTheCaptionOnly() = runBlocking {
        val goal = UserScreenMessage.compose("s1", "두 번째 문장은 누가 한 말이야")
        val model = FakeModel(answerReply(screenAnswer), repeatLast = true)
        loop(model, goal).run(goal)
        assertEquals(1, model.requests.size)
        val hint = model.requests[0].runtimeHint()
        assertTrue(hint, "latest message: \"두 번째 문장은 누가 한 말이야\"" in hint)
    }

    // Only a screen was sent, nothing typed: there is no language to go by, so there is no hint and no check
    @Test fun screenWithoutWordsIsNotLanguageChecked() = runBlocking {
        val goal = UserScreenMessage.compose("s1", "")
        val model = FakeModel(answerReply(screenAnswer), repeatLast = true)
        loop(model, goal).run(goal)
        assertEquals(1, model.requests.size)
        val hint = model.requests[0].runtimeHint()
        assertFalse(hint, "latest message" in hint)
    }

    private fun List<com.example.shiina.core.model.Message>.runtimeHint(): String =
        flatMap { it.parts }.filterIsInstance<Part.Text>().last { ContextBuilder.kindOf(it.text) == ContextKind.RuntimeState }.text

    @Test fun blockedScreenSaysItCouldNotBeCaptured() = runBlocking {
        val model = FakeModel(answerReply("OK"))
        val goal = UserScreenMessage.compose("s2", "")
        loop(model, goal, vision = true).run(goal)
        val msgs = model.requests.first().withoutRuntime()
        val said = msgs.first { it.author == com.example.shiina.core.model.Author.User }
        assertTrue((said.parts.single() as Part.Text).text.contains("does not allow screenshots"))
        assertTrue(ContextBuilder.bodyOf(msgs[msgs.indexOf(said) + 1])!!.contains("did not allow screenshots"))
    }

    @Test fun earlierScreensCollapseToOneLine() = runBlocking {
        val model = FakeModel(answerReply("OK"))
        val prior = listOf(Turn(UserScreenMessage.compose("s1", "Take a look at this"), "She is reminding you", "succeeded"))
        loop(model, "How should I reply", prior = prior).run("How should I reply", prior)
        val first = model.requests.first().withoutRuntime().first().plainText()
        assertTrue(first.startsWith(Conversation.HEADER))
        assertTrue(first.contains("(Screen s1 the user sent earlier: Chat, Oct 28 04:02; the screen begins with \"Coming Saturday? I think so, why?\") Take a look at this"))
        assertFalse(first.contains("[[screen:"))
        // Earlier turns hold a screen, so it can be looked up again by id
        assertTrue(model.offeredTools.first().contains("view_user_screen"))
    }

    @Test fun noScreenNoTool() = runBlocking {
        val model = FakeModel(answerReply("OK"))
        loop(model, "Check the weather").run("Check the weather")
        assertFalse(model.offeredTools.first().contains("view_user_screen"))
    }

    @Test fun viewUserScreenReturnsTextAndImage() = runBlocking {
        val main = FakeModel(ModelReply(listOf(Part.ToolCall("c1", "view_user_screen", """{"id":"s1"}""")), StopReason.ToolUse, null), answerReply("OK"))
        val goal = UserScreenMessage.compose("s1", "")
        loop(main, goal, vision = true).run(goal)
        val result = main.requests[1].last { it.parts.any { p -> p is Part.ToolResult } }.parts.filterIsInstance<Part.ToolResult>().single()
        assertTrue(result.content.contains("Coming Saturday?"))
        assertTrue(result.content.contains("\"imageAttached\":true"))
    }
}
