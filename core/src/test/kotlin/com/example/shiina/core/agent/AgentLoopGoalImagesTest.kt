package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Part
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Attached images ride the opening words as real image parts; the Attachment: lines stay so the inbox file remains reachable by tools. */
class AgentLoopGoalImagesTest {
    private fun images(msgs: List<Message>) = msgs.flatMap { it.parts }.filterIsInstance<Part.Image>()
    private val goal = "What is in this photo?\nAttachment:/workspace/inbox/cat.jpg(3 KB)"
    private val photo = Part.Image("QUJD", "image/jpeg", 10, 20)

    @Test fun goalImagesJoinTheOpeningWordsForAVisionModel() = runTest {
        val m = FakeModel(answerReply("A cat."))
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", goalImages = listOf(photo)).run(goal)
        val opening = m.requests.first().single { msg ->
            msg.parts.any { it is Part.Text && "What is in this photo?" in it.text }
        }
        assertEquals(Author.User, opening.author)
        assertEquals(listOf(photo), opening.parts.filterIsInstance<Part.Image>())
        // The file line stays in the words, so the copied inbox file remains reachable by tools.
        assertTrue(opening.parts.filterIsInstance<Part.Text>().any { "/workspace/inbox/cat.jpg" in it.text })
    }

    @Test fun goalImagesAreSentWithoutAnyVisionCall() = runTest {
        val m = FakeModel(answerReply("A cat."))
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", goalImages = listOf(photo)).run(goal)
        assertTrue(m.requests.first().flatMap { it.parts }.filterIsInstance<Part.Image>().isNotEmpty())
    }

    /** First model refusing the images (generic HTTP 400 naming images) fails over to the next model at once: no same-model retry, the next model answers. */
    @Test fun imageRefusalFailsOverToTheNextModel() = runTest {
        val refusing = FakeModel(ModelError.Server(400, "this model does not support image input"))
        val next = FakeModel(answerReply("A cat."))
        val state = AgentLoop(
            refusing, toolDispatcher(FakeScreen()), "BASE",
            goalImages = listOf(photo), modelFallbacks = listOf(next),
        ).run(goal)
        assertTrue(state.toString(), state is TaskState.Succeeded)
        assertEquals(1, refusing.requests.size)
        assertEquals(1, next.requests.size)
    }

    /** Every model refusing the images ends the task with the plain image-refusal wording, not a generic service error. */
    @Test fun imageRefusalEverywhereEndsWithClearMessage() = runTest {
        val refusing = FakeModel(ModelError.Server(400, "this model does not support image input"))
        val alsoRefusing = FakeModel(ModelError.Server(400, "vision is not supported"))
        val state = AgentLoop(
            refusing, toolDispatcher(FakeScreen()), "BASE",
            goalImages = listOf(photo), modelFallbacks = listOf(alsoRefusing),
        ).run(goal)
        assertTrue(state.toString(), state is TaskState.Failed)
        val reason = (state as TaskState.Failed).reason
        assertTrue(reason, "refused the attached image" in reason)
        assertTrue(reason, "Settings > Models > Vision" in reason)
        assertTrue(state.code.toString(), (state.code as? FailureCode.ChainFailed)?.primary is FailureCode.ImageUnsupported)
    }
}
