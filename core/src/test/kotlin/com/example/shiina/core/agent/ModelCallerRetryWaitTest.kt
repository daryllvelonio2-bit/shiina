package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ModelCaller.lastRetryWaitMs] counts from the first request actually sent (failed requests and backoff count as retry wait);
 * preparation between start and first send (compaction, cooldown waits) does not count. The clock advances 10ms per read; model calls advance it by [advanceMs].
 */
class ModelCallerRetryWaitTest {
    private class Scripted(
        private val t: () -> Long,
        private val advanceMs: Long,
        private val failFirst: ModelError?,
    ) : ChatModel {
        override val name = "retry-wait-scripted"
        override val capabilities = Capabilities(toolCalls = true, contextTokens = 128_000, reasoning = false)
        val sentAt = mutableListOf<Long>()
        var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            sentAt += t()
            failFirst?.takeIf { calls == 1 }?.let { advance(); throw it }
            return answerReply("OK")
        }
        private fun advance() { repeat((advanceMs / 10).toInt()) { t() } }
    }

    private var t = 0L
    private val now = { t += 10; t }
    private val history = listOf(Message(Role.User, listOf(Part.Text("look it up")), Author.User))

    private fun caller(model: ChatModel, retry: RetryPolicy) =
        ModelCaller(model, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, retry, {}, now).also { it.reset("") }

    @Test fun retryWaitStartsAtTheFirstRequest() = runTest {
        val model = Scripted(now, 100, ModelError.Server(500))
        val caller = caller(model, RetryPolicy(maxRetries = 1, jitter = { 0.0 }))
        caller.ask(history, emptyList(), step = 1)
        assertEquals(2, model.calls)
        // Time elapsed between the two real sends (the failed attempt's duration plus the backoff between them); excludes preparation before the first send
        assertEquals(model.sentAt[1] - model.sentAt[0], caller.lastRetryWaitMs)
    }

    @Test fun firstAttemptSuccessReportsNoRetryWait() = runTest {
        val model = Scripted(now, 100, null)
        val caller = caller(model, RetryPolicy(maxRetries = 1, jitter = { 0.0 }))
        caller.ask(history, emptyList(), step = 1)
        assertEquals(1, model.calls)
        assertEquals(0, caller.lastRetryWaitMs)
    }

    @Test fun retryPublishesSubStatus() = runTest {
        // IMP-105: a transient failure that will be retried publishes
        // "Retrying (1/N) in Xs…" through the sub-status hook before waiting.
        val seen = mutableListOf<SubStatus?>()
        val model = Scripted(now, 100, ModelError.Server(500))
        val caller = ModelCaller(
            model, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF,
            RetryPolicy(maxRetries = 1, jitter = { 0.0 }), {}, now,
            subStatus = { seen += it },
        ).also { it.reset("") }
        caller.ask(history, emptyList(), step = 1)
        assertEquals(2, model.calls)
        val retry = seen.filterIsInstance<SubStatus.Retrying>().firstOrNull()
        assertTrue("expected a Retrying publish, got $seen", retry != null)
        assertEquals(1, retry!!.attempt)
        assertEquals(1, retry.maxAttempts)
        assertTrue(retry.text.startsWith("Retrying (1/1) in "))
        assertEquals(null, seen.last()) // cleared on success
    }
}
