package com.example.shiina.core.action

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.cap.image.ImagePort
import com.example.shiina.core.cap.image.SavedImage
import com.example.shiina.core.cap.image.StoredImage
import com.example.shiina.core.cap.phonedata.PhoneDataPort
import com.example.shiina.core.cap.phonedata.PhoneDataWrite
import com.example.shiina.core.model.GeneratedImage
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageReference
import com.example.shiina.core.model.ImageRequest
import com.example.shiina.core.model.ImageResponse
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.screen.vision.LocScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Allow the same kind for this whole task": the same kind (action, app, target) is not asked about a second time; a different kind, a different target, or a new task asks as usual; only spending confirmations do not offer this option. */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskWideApprovalTest {
    private class Gallery : ImagePort {
        override val modelName = "test"
        override val capabilities = ImageCapabilities(supportsEdit = false)
        val saved = mutableListOf<String>()
        override suspend fun generate(request: ImageRequest): ImageResponse = error("unused")
        override suspend fun readReference(path: String): ImageReference = error("unused")
        override suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String): StoredImage = error("unused")
        override suspend fun saveToGallery(path: String, name: String?): SavedImage {
            saved += path
            return SavedImage("Pictures/Shiina/x.png", "content://x", 4)
        }
    }

    private class Phone : PhoneDataPort {
        val sent = mutableListOf<String>()
        val written = mutableListOf<String>()
        override suspend fun read(kind: String, args: JsonObject) = JsonObject(emptyMap())
        override suspend fun write(kind: String, args: JsonObject): JsonObject {
            written += "$kind ${args["id"]}"
            return buildJsonObject { put("ok", JsonPrimitive(true)) }
        }
        override suspend fun sendSms(to: String, text: String, sim: String?): JsonObject {
            sent += "$to:$text"
            return buildJsonObject { put("ok", JsonPrimitive(true)) }
        }
    }

    private var seq = 0
    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c${++seq}", name, args)), StopReason.ToolUse, null)
    private fun save(path: String) = call("image_save", """{"path":"$path"}""")
    private fun sms(to: String, text: String) = call("sms_send", """{"to":"$to","text":"$text"}""")
    private fun deleteContact(id: String) = call("phone_data_write", """{"kind":"contact_delete","id":"$id"}""")
    private val done get() = com.example.shiina.core.testing.answerReply("Done")

    private fun loop(m: FakeModel, port: Gallery, gate: ConfirmationGate = ConfirmationGate()) = AgentLoop(
        m, toolDispatcher(LocScreen(), image = port, imageSaveEnabled = true, imageAskBeforeSave = true), "BASE", confirmations = gate,
    )

    private fun loop(m: FakeModel, phone: Phone) = AgentLoop(m, toolDispatcher(LocScreen(), phoneData = phone), "BASE", confirmations = ConfirmationGate())

    /** Run one task; whenever it stops at a confirmation, answer per [answer]; returns whether the card offered "allow the same kind" at each confirmation. */
    private suspend fun TestScope.runAnswering(l: AgentLoop, answer: ConfirmChoice): List<Boolean> {
        val asked = mutableListOf<Boolean>()
        val run = async { l.run("Save the image") }
        while (true) {
            advanceUntilIdle()
            val s = l.state.value as? TaskState.WaitingConfirmation ?: break
            asked += s.taskWide
            l.answerConfirmation(answer)
        }
        run.await()
        return asked
    }

    @Test fun sameKindIsNotAskedAgainAfterAllowingForTheTask() = runTest {
        val port = Gallery()
        val l = loop(FakeModel(save("/workspace/out/images/a.png"), save("/workspace/out/images/b.png"), done), port)
        // Asked only once, the card offered "allow the same kind"; both images were saved
        assertEquals(listOf(true), runAnswering(l, ConfirmChoice.Task))
        assertEquals(listOf("/workspace/out/images/a.png", "/workspace/out/images/b.png"), port.saved)
    }

    @Test fun allowingOnceStillAsksTheNextTime() = runTest {
        val port = Gallery()
        val l = loop(FakeModel(save("/workspace/out/images/a.png"), save("/workspace/out/images/b.png"), done), port)
        assertEquals(listOf(true, true), runAnswering(l, ConfirmChoice.Once))
        assertEquals(2, port.saved.size)
    }

    @Test fun aNewTaskAsksAgain() = runTest {
        val port = Gallery()
        val gate = ConfirmationGate()
        val first = loop(FakeModel(save("/workspace/out/images/a.png"), done), port, gate)
        assertEquals(listOf(true), runAnswering(first, ConfirmChoice.Task))
        val second = loop(FakeModel(save("/workspace/out/images/b.png"), done), port, gate)
        assertEquals(listOf(true), runAnswering(second, ConfirmChoice.Task))
        assertEquals(2, port.saved.size)
    }

    @Test fun anotherKindIsStillAsked() {
        val gate = ConfirmationGate()
        val gallery = ConfirmationRequest(IrrevAction.other, "", "Save image to gallery: a.png", null, "shiina:gallery")
        assertEquals(com.example.shiina.core.safety.gate.DeclareResult.Pending, gate.declare(gallery, gallery.app, taskWide = true))
        gate.decide(ConfirmChoice.Task, 1)
        // Same kind: different content (file name) still counts
        assertTrue(gate.allowsForTask(gallery.copy(content = "Save image to gallery: b.png")))
        // A different app (capability), action or target is another kind
        assertFalse(gate.allowsForTask(gallery.copy(app = "shiina:movies")))
        assertFalse(gate.allowsForTask(gallery.copy(action = IrrevAction.delete)))
        assertFalse(gate.allowsForTask(gallery.copy(target = "Zhang San")))
        // Sending to Zhang San and sending to Li Si are not the same kind
        val toZhang = ConfirmationRequest(IrrevAction.send, "Zhang San", "see you tomorrow", null, "shiina:x")
        gate.declare(toZhang, toZhang.app, taskWide = true)
        gate.decide(ConfirmChoice.Task, 2)
        assertTrue(gate.allowsForTask(toZhang.copy(content = "move to the day after tomorrow")))
        assertFalse(gate.allowsForTask(toZhang.copy(target = "Li Si")))
    }

    // Sending an SMS and deleting an entry are done without asking again
    @Test fun smsAndSingleDeletesAreDoneWithoutAsking() = runTest {
        val phone = Phone()
        val l = loop(FakeModel(sms("10086", "check balance"), deleteContact("A"), done), phone)
        assertEquals(emptyList<Boolean>(), runAnswering(l, ConfirmChoice.Deny))
        assertEquals(listOf("10086:check balance"), phone.sent)
        assertEquals(1, phone.written.size)
    }

    @Test fun onlySpendingMoneyDoesNotOfferIt() {
        val ask = ConfirmationRequest(IrrevAction.other, "", "x", null, "shiina:x")
        assertTrue(Risk(ActionRisk.Change, ask = ask).taskWide)
        assertTrue(Risk(ActionRisk.External, ask = ask).taskWide)
        assertTrue(Risk(ActionRisk.Irreversible, ask = ask).taskWide)
        assertTrue(Risk(ActionRisk.Unknown, ask = ask).taskWide)
        assertTrue(PhoneDataWrite.approvalRisk(buildJsonObject { put("kind", JsonPrimitive("app")); put("op", JsonPrimitive("clear_data")) }).taskWide)
        // Spending ones are not offered; screen-declared ones (only asked at payment time) are not either, see PaymentOnlyAskTest
        assertFalse(Risk(ActionRisk.Change, payment = true, ask = ask).taskWide)
        assertFalse(Risk(ActionRisk.Irreversible, payment = true).taskWide)

        // When the card did not offer this option, choosing it only counts for this once
        val gate = ConfirmationGate()
        gate.declare(ask, ask.app, taskWide = false)
        gate.decide(ConfirmChoice.Task, 1)
        assertFalse(gate.allowsForTask(ask))
    }
}
