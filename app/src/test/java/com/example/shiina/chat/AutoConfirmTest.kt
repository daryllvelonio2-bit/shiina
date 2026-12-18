package com.example.shiina.chat

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.model.decision.DecisionChoice
import com.example.shiina.core.model.decision.DecisionModel
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the Auto-mode decider: confident verdicts only, everything else falls back to Ask (null). */
class AutoConfirmTest {

    private class StubDecision(private val result: () -> DecisionChoice) : DecisionModel {
        var state: JsonElement? = null
        var options: Map<String, String> = emptyMap()
        override suspend fun choose(
            state: JsonElement,
            instructions: String,
            options: Map<String, String>,
            applicability: String?,
        ): DecisionChoice {
            this.state = state
            this.options = options
            return result()
        }
    }

    private val request = ConfirmationRequest(
        IrrevAction.send, "Alice", "See you tomorrow", null, "com.chat",
    )

    @Test fun confidentAllowIsOnceAndCarriesTheRequest() = runTest {
        val d = StubDecision { DecisionChoice("allow", 0.95) }
        assertEquals(ConfirmChoice.Once, decideConfirmation(d, "send See you tomorrow to Alice", request))
        assertEquals(setOf("allow", "deny"), d.options.keys)
        assertTrue("goal" in d.state.toString())
        assertTrue("Alice" in d.state.toString())
    }

    @Test fun confidentDenyIsDeny() = runTest {
        val d = StubDecision { DecisionChoice("deny", 0.9) }
        assertEquals(ConfirmChoice.Deny, decideConfirmation(d, "delete everything", request))
    }

    @Test fun lowConfidenceFallsBackToAsk() = runTest {
        val d = StubDecision { DecisionChoice("allow", 0.5) }
        assertEquals(null, decideConfirmation(d, "send hello", request))
    }

    @Test fun unknownChoiceFallsBackToAsk() = runTest {
        val d = StubDecision { DecisionChoice("maybe", 0.99) }
        assertEquals(null, decideConfirmation(d, "send hello", request))
    }

    @Test fun failureFallsBackToAsk() = runTest {
        val d = StubDecision { throw IllegalStateException("boom") }
        assertEquals(null, decideConfirmation(d, "send hello", request))
    }
}
