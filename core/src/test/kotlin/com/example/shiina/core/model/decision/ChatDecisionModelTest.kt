package com.example.shiina.core.model.decision

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** JVM tests for the chat-backed decision adapter: strict reply parsing, honest failures. */
class ChatDecisionModelTest {

    private class StubModel(private val text: String) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 128_000, reasoning = false)
        var asked: List<Message> = emptyList()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            asked = messages
            return ModelReply(listOf(Part.Text(text)), StopReason.EndTurn, null)
        }
    }

    private val options = mapOf("allow" to "Allow it.", "deny" to "Refuse it.")
    private val state = buildJsonObject { put("goal", "send hello to Alice") }

    @Test fun parsesChoiceAndProbability() = runTest {
        val m = StubModel("""{"choice":"allow","probability":0.93}""")
        val picked = ChatDecisionModel(m).choose(state, "Decide.", options, null)
        assertEquals(DecisionChoice("allow", 0.93, null), picked)
        // The choice question reaches the model as one structured prompt.
        val prompt = m.asked.single().parts.filterIsInstance<Part.Text>().single().text
        assertEquals(true, "allow: Allow it." in prompt)
        assertEquals(true, "deny: Refuse it." in prompt)
    }

    @Test fun parsesApplicabilityWhenAsked() = runTest {
        val m = StubModel("""Sure: {"choice":"deny","probability":0.9,"applicable":0.88} done""")
        val picked = ChatDecisionModel(m).choose(state, "Decide.", options, "Does this apply?")
        assertEquals(DecisionChoice("deny", 0.9, 0.88), picked)
    }

    private suspend fun expectDecisionError(kind: String, block: suspend () -> Unit) {
        try {
            block()
            fail("expected DecisionError ($kind)")
        } catch (e: DecisionError.InvalidResponse) {
            assertEquals(kind, "InvalidResponse")
            assertEquals("InvalidResponse", e.javaClass.simpleName)
        } catch (e: DecisionError.InvalidRequest) {
            assertEquals(kind, "InvalidRequest")
            assertEquals("InvalidRequest", e.javaClass.simpleName)
        }
    }

    @Test fun rejectsUnknownChoice() = runTest {
        expectDecisionError("InvalidResponse") {
            ChatDecisionModel(StubModel("""{"choice":"maybe","probability":0.9}""")).choose(state, "Decide.", options, null)
        }
    }

    @Test fun rejectsMissingOrOutOfRangeProbability() = runTest {
        expectDecisionError("InvalidResponse") {
            ChatDecisionModel(StubModel("""{"choice":"allow"}""")).choose(state, "Decide.", options, null)
        }
        expectDecisionError("InvalidResponse") {
            ChatDecisionModel(StubModel("""{"choice":"allow","probability":1.4}""")).choose(state, "Decide.", options, null)
        }
    }

    @Test fun rejectsProseWithoutJsonObject() = runTest {
        expectDecisionError("InvalidResponse") {
            ChatDecisionModel(StubModel("I would allow this.")).choose(state, "Decide.", options, null)
        }
    }

    @Test fun rejectsBlankQuestions() = runTest {
        expectDecisionError("InvalidRequest") {
            ChatDecisionModel(StubModel("{}")).choose(state, "", options, null)
        }
        expectDecisionError("InvalidRequest") {
            ChatDecisionModel(StubModel("{}")).choose(state, "Decide.", emptyMap(), null)
        }
    }

    @Test fun firstJsonObjectSkipsBrokenBraces() {
        val obj = firstJsonObject("""prefix {not json} {"choice":"allow","probability":0.5} suffix""")
        assertEquals("allow", (obj?.get("choice") as? kotlinx.serialization.json.JsonPrimitive)?.content)
        assertEquals(null, firstJsonObject("no braces here"))
    }
}
