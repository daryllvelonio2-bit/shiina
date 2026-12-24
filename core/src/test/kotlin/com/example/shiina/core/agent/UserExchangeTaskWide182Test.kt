package com.example.shiina.core.agent

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.run.Interaction
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.Outcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-182: the Confirm ask published through [Interaction] must carry the
 * same taskWide offer as the in-app WaitingConfirmation card, or channel
 * adapters (which gate the task-wide button on Delivery.Ask.taskWide)
 * can never render it. Drives the real [UserExchange.confirm] seam.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserExchangeTaskWide182Test {

    private class RecordingInteraction : Interaction {
        val published = mutableListOf<Delivery.Ask>()
        override suspend fun publish(ask: Delivery.Ask): DeliveryState {
            published += ask
            return DeliveryState.Delivered
        }
        override fun resolved(askId: String) = Unit
        override val remote: Boolean get() = true
    }

    private fun askCarries(taskWide: Boolean): Delivery.Ask = runBlockingExchange(taskWide)

    private fun runBlockingExchange(taskWide: Boolean): Delivery.Ask {
        var captured: Delivery.Ask? = null
        kotlinx.coroutines.runBlocking {
            val interaction = RecordingInteraction()
            val exchange = UserExchange(
                tools = toolDispatcher(FakeScreen()),
                confirmations = ConfirmationGate(),
                confirmTimeoutMs = null,
                inputTimeoutMs = 1000L,
                utterances = { null },
                setState = {},
                emit = {},
                now = { 0L },
            )
            exchange.begin("thread-182", RunProvenance(), interaction)
            val request = ConfirmationRequest(
                action = IrrevAction.other, target = "Phone", content = "dial 123",
                amount = null, app = "com.example.dialer",
            )
            val pending = async {
                exchange.confirm(
                    Outcome.Confirm(request, "com.example.dialer", taskWide, payment = false),
                    step = 1,
                    running = TaskState.Running(1, "working"),
                )
            }
            advanceUntilPublished()
            captured = interaction.published.singleOrNull()
            assertTrue("state=${exchange.activeAsk}", exchange.activeAsk != null)
            exchange.answerConfirmation(ConfirmChoice.Deny)
            pending.await()
        }
        return checkNotNull(captured) { "no ask published" }
    }

    // runTest-style advance inside runBlocking: yield until the ask lands.
    private suspend fun advanceUntilPublished() {
        // The confirm coroutine only suspends on the pending answer, so a
        // few yields are enough for it to publish; bounded, never spins.
        repeat(50) { kotlinx.coroutines.yield() }
    }

    @Test fun publishedConfirmAskCarriesTaskWideWhenGateAllows() {
        val ask = askCarries(taskWide = true)
        assertEquals(Delivery.Ask.Kind.Confirm, ask.kind)
        assertTrue("published ask must offer the task-wide button", ask.taskWide)
    }

    @Test fun publishedConfirmAskOmitsTaskWideWhenGateRefuses() {
        val ask = askCarries(taskWide = false)
        assertEquals(Delivery.Ask.Kind.Confirm, ask.kind)
        assertEquals(false, ask.taskWide)
    }

}
