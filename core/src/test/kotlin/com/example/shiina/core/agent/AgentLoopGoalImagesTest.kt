package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Attached images ride the opening words as real image parts when the main model can see them; a text-only main model gets none (the Attachment: lines stay for tool reads). */
class AgentLoopGoalImagesTest {
    private fun images(msgs: List<Message>) = msgs.flatMap { it.parts }.filterIsInstance<Part.Image>()
    private val goal = "What is in this photo?\nAttachment:/workspace/inbox/cat.jpg(3 KB)"
    private val photo = Part.Image("QUJD", "image/jpeg", 10, 20)

    @Test fun goalImagesJoinTheOpeningWordsForAVisionModel() = runTest {
        val m = FakeModel(answerReply("A cat."))
        AgentLoop(m, toolDispatcher(FakeScreen(), visionEnabled = true), "BASE", goalImages = listOf(photo)).run(goal)
        val opening = m.requests.first().single { msg ->
            msg.parts.any { it is Part.Text && "What is in this photo?" in it.text }
        }
        assertEquals(Author.User, opening.author)
        assertEquals(listOf(photo), opening.parts.filterIsInstance<Part.Image>())
        // The file line stays in the words, so the copied inbox file remains reachable by tools.
        assertTrue(opening.parts.filterIsInstance<Part.Text>().any { "/workspace/inbox/cat.jpg" in it.text })
    }

    @Test fun goalImagesAreWithheldFromATextOnlyModel() = runTest {
        val m = FakeModel(answerReply("A cat."))
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", goalImages = listOf(photo)).run(goal)
        assertTrue(m.requests.all { images(it).isEmpty() })
    }
}
