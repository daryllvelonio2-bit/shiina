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
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.net.RateLimitGovernor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Project 3 chain behavior: primary model failures automatically fail over to the fallback and stay there; non-failover errors fail as-is. */
class ModelCallerChainTest {
    private class Scripted(override val name: String, var fail: ModelError?) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, contextTokens = 32_000, reasoning = false)
        var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            fail?.let { throw it }
            return answerReply("ok-$name")
        }
    }

    private val history = listOf(Message(Role.User, listOf(Part.Text("Hello")), Author.User))

    private fun caller(main: ChatModel, fallbacks: List<ChatModel>) =
        ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, RetryPolicy.NONE, {}, { 0 },
            fallbacks = fallbacks).also { it.reset("") }

    @Test fun quotaFallsToFallbackAndSticks() = runTest {
        val main = Scripted("main", ModelError.QuotaExceeded())
        val backup = Scripted("backup", null)
        val caller = caller(main, listOf(backup))
        caller.ask(history, emptyList(), step = 1)
        assertSame(backup, caller.lastMainUsed)
        assertEquals(1, main.calls)
        assertEquals(1, backup.calls)
        // After failing over, the next step asks the fallback directly instead of hitting the broken primary again first
        caller.ask(history, emptyList(), step = 2)
        assertEquals(1, main.calls)
        assertEquals(2, backup.calls)
    }

    @Test fun taskBudgetDoesNotSwitch() = runTest {
        val main = Scripted("main", ModelError.TaskBudgetExceeded(100, 100))
        val backup = Scripted("backup", null)
        val caller = caller(main, listOf(backup))
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        assertEquals(true, thrown is ModelError.TaskBudgetExceeded)
        assertEquals(0, backup.calls)
    }

    @Test fun noFallbackBehavesLikeBefore() = runTest {
        val main = Scripted("main", ModelError.QuotaExceeded())
        val caller = caller(main, emptyList())
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        assertEquals(true, thrown is ModelError.QuotaExceeded)
        assertEquals(1, main.calls)
    }

    @Test fun rateLimitWithNoRetriesFallsToFallbackImmediately() = runTest {
        RateLimitGovernor.reset()
        val main = Scripted("main-rate-limit-none", ModelError.RateLimited(300_000L))
        val backup = Scripted("backup-rate-limit-none", null)
        val caller = caller(main, listOf(backup))
        caller.ask(history, emptyList(), step = 1)
        assertEquals(1, main.calls)
        assertEquals(1, backup.calls)
    }

    @Test fun failoverPublishesSwitchingModelSubStatus() = runTest {
        // IMP-105: a failover that switches models publishes "Switching model
        // to <next>" through the sub-status hook before the switch.
        RateLimitGovernor.reset()
        val seen = mutableListOf<SubStatus?>()
        val main = Scripted("main-failover-substatus", ModelError.QuotaExceeded())
        val backup = Scripted("backup-failover-substatus", null)
        val caller = ModelCaller(
            main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, RetryPolicy.NONE, {},
            { 0 }, fallbacks = listOf(backup), subStatus = { seen += it },
        ).also { it.reset("") }
        caller.ask(history, emptyList(), step = 1)
        val switch = seen.filterIsInstance<SubStatus.SwitchingModel>().firstOrNull()
        assertTrue("expected a SwitchingModel publish, got $seen", switch != null)
        assertEquals("backup-failover-substatus", switch!!.toModel)
        assertEquals(null, seen.last()) // cleared on success
    }

    @Test fun rateLimitWithFallbackDoesNotWaitForTheFullRetryAfter() = runTest {
        RateLimitGovernor.reset()
        val main = Scripted("main-rate-limit-fallback", ModelError.RateLimited(30_000L))
        val backup = Scripted("backup-rate-limit-fallback", null)
        val retry = RetryPolicy(maxRetries = 3, jitter = { 0.0 })
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, retry, {}, { 0 }, fallbacks = listOf(backup))
            .also { it.reset("") }
        caller.ask(history, emptyList(), step = 1)
        assertEquals(1, main.calls)
        assertEquals(1, backup.calls)
    }

    @Test fun rateLimitWithoutFallbackRetriesUpToThePolicyLimit() = runTest {
        // Single model, no fallback: rate limits retry per policy (1 request + 3 retries), then fail as-is.
        RateLimitGovernor.reset()
        val err = ModelError.RateLimited(1L)
        val main = Scripted("main-rate-limit-single", err)
        val retry = RetryPolicy(maxRetries = 3, jitter = { 0.0 })
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, retry, {}, { 0 })
            .also { it.reset("") }
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        RateLimitGovernor.reset()
        assertSame(err, thrown)
        assertEquals(4, main.calls)
    }

    /** The task main loop and the front desk share one rule: when the primary is rate-limited and cooling down elsewhere, a new task asks the fallback first instead of idle-waiting; if the fallback cannot answer, wait for the primary. */
    @Test fun coolingPrimaryIsSkippedForBackupThenRevisited() = runTest {
        RateLimitGovernor.reset { testScheduler.currentTime }
        try {
            RateLimitGovernor.reportRateLimited("main-cooling", 30_000L)
            val main = Scripted("main-cooling", null)
            val backup = Scripted("backup-cooling", null)
            val caller = caller(main, listOf(backup))
            caller.ask(history, emptyList(), step = 1)
            assertEquals(0L, testScheduler.currentTime)
            assertEquals(0, main.calls)
            assertSame(backup, caller.lastMainUsed)

            // Fallback cannot answer: wait for the primary's cooldown to finish, then ask it
            caller.reset("")
            backup.fail = ModelError.QuotaExceeded()
            caller.ask(history, emptyList(), step = 1)
            assertEquals(2, backup.calls)
            assertEquals(1, main.calls)
            assertSame(main, caller.lastMainUsed)
            assertEquals(30_000L, testScheduler.currentTime)
        } finally {
            RateLimitGovernor.reset()
        }
    }

    @Test fun chainExhaustionSurfacesPrimaryError() = runTest {
        // Whole chain failed: the headline message is the primary's original error, fallback errors go into the record (MK-1 batch 2; batch 1 returned the primary error directly).
        val mainErr = ModelError.Server(500)
        val main = Scripted("main", mainErr)
        val backup = Scripted("backup", ModelError.Server(503))
        val caller = caller(main, listOf(backup))
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        val chain = thrown as ModelError.ChainFailed
        assertSame(mainErr, chain.primary)
        assertEquals(listOf("main", "backup"), chain.entries.map { it.first })
        assertEquals(1, backup.calls)
    }

    @Test fun mixedFailureSurfacesPrimaryWithTrail() = runTest {
        // Primary fails with a failover-able error and the fallback with a non-failover-able one: still headline the primary's error, fallback error into the record (MK-1 batch 2).
        val mainErr = ModelError.RateLimited(null)
        val main = Scripted("main", mainErr)
        val backup = Scripted("backup", ModelError.BadResponse("HTTP 400 wrapped"))
        val caller = caller(main, listOf(backup))
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        val chain = thrown as ModelError.ChainFailed
        assertSame(mainErr, chain.primary)
        assertEquals(2, chain.entries.size)
        assertTrue(chain.entries[1].second is ModelError.BadResponse)
    }

    @Test fun laterStepFailureStillSurfacesPrimary() = runTest {
        // Step 1 failed over and succeeded, step 2 the fallback itself failed: the primary's error survives in the task-level record and still headlines (MK-1 batch 2).
        val mainErr = ModelError.QuotaExceeded()
        val main = Scripted("main", mainErr)
        val backup = Scripted("backup", null)
        val caller = caller(main, listOf(backup))
        caller.ask(history, emptyList(), step = 1)
        backup.fail = ModelError.BadResponse("HTTP 400 wrapped")
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 2) } catch (e: ModelError) { thrown = e }
        val chain = thrown as ModelError.ChainFailed
        assertSame(mainErr, chain.primary)
        assertEquals(listOf("main", "backup"), chain.entries.map { it.first })
    }

    @Test fun singleModelFailureIsNotWrapped() = runTest {
        // No fallback, only one model tried: fail as-is, unwrapped in ChainFailed.
        val err = ModelError.BadResponse("HTTP 400 wrapped")
        val main = Scripted("main", err)
        val caller = caller(main, emptyList())
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        assertSame(err, thrown)
    }

    @Test fun fallbackBudgetErrorPropagatesAsItself() = runTest {
        // The fallback reports a task-level budget: it speaks for the whole task, so it is returned as-is instead of being masked by the primary's error.
        val budgetErr = ModelError.TaskBudgetExceeded(100, 100)
        val main = Scripted("main", ModelError.QuotaExceeded())
        val backup = Scripted("backup", budgetErr)
        val caller = caller(main, listOf(backup))
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        assertSame(budgetErr, thrown)
    }

    @Test fun server4xxSwitchesWithoutSameModelRetry() = runTest {
        // 4xx means this very request was rejected: retrying with the same provider is useless, fail over directly (MK-1 A-D1 point 1).
        val main = Scripted("main", ModelError.Server(400))
        val backup = Scripted("backup", null)
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF,
            RetryPolicy(maxRetries = 3, jitter = { 0.0 }), {}, { 0 }, fallbacks = listOf(backup)).also { it.reset("") }
        caller.ask(history, emptyList(), step = 1)
        assertEquals(1, main.calls)
        assertEquals(1, backup.calls)
        assertSame(backup, caller.lastMainUsed)
    }

    @Test fun server5xxRetriesSameModelFirst() = runTest {
        // 5xx is a transient failure: exhaust retries with the same provider first, then fail over.
        val main = Scripted("main", ModelError.Server(500))
        val backup = Scripted("backup", null)
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF,
            RetryPolicy(maxRetries = 3, jitter = { 0.0 }), {}, { 0 }, fallbacks = listOf(backup)).also { it.reset("") }
        caller.ask(history, emptyList(), step = 1)
        assertEquals(4, main.calls)
        assertEquals(1, backup.calls)
        assertSame(backup, caller.lastMainUsed)
    }

    @Test fun networkTimeoutOnImageRequestSwitchesWithoutSameModelRetry() = runTest {
        // An image-carrying request that times out at the network layer fails over at once when a
        // backup waits: retrying the same payload on the same model repeats the full stall.
        val main = Scripted("main-image-network", ModelError.Network())
        val backup = Scripted("backup-image-network", null)
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF,
            RetryPolicy(maxRetries = 3, jitter = { 0.0 }), {}, { 0 }, fallbacks = listOf(backup)).also { it.reset("") }
        val withImage = listOf(Message(Role.User, listOf(Part.Text("look"), Part.Image("QUJD")), Author.User))
        caller.ask(withImage, emptyList(), step = 1)
        assertEquals(1, main.calls)
        assertEquals(1, backup.calls)
        assertSame(backup, caller.lastMainUsed)
    }

    @Test fun nonSwitchableErrorPropagates() = runTest {
        val main = Scripted("main", ModelError.ContentRefused())
        val backup = Scripted("backup", null)
        val caller = caller(main, listOf(backup))
        var thrown: Throwable? = null
        try { caller.ask(history, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        assertEquals(true, thrown is ModelError.ContentRefused)
        assertEquals(0, backup.calls)
    }

    @Test fun resetReturnsToMain() = runTest {
        val main = Scripted("main", ModelError.QuotaExceeded())
        val backup = Scripted("backup", null)
        val caller = caller(main, listOf(backup))
        caller.ask(history, emptyList(), step = 1)
        assertSame(backup, caller.lastMainUsed)
        main.fail = null
        caller.reset("")
        caller.ask(history, emptyList(), step = 2)
        assertSame(main, caller.lastMainUsed)
    }

    /** A fake model that first returns a reply carrying private fields, then fails per [thenFail]; also records the last history it received. */
    private class Recorder(override val name: String, val first: ModelReply?, val thenFail: ModelError?) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, contextTokens = 32_000, reasoning = false)
        var calls = 0
        var seen: List<Message> = emptyList()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            seen = messages
            if (calls == 1 && first != null) return first
            thenFail?.let { throw it }
            return answerReply("ok-$name")
        }
    }

    private val richReply = ModelReply(
        listOf(
            Part.Thinking("inner", opaque = "think-opaque"),
            Part.ToolCall("c1", "tap", "{}", opaque = "call-opaque"),
            Part.Text("answer with tools"),
        ), StopReason.EndTurn, null)

    @Test fun switchStripsPreviousMainPrivateParts() = runTest {
        val main = Recorder("main", richReply, ModelError.QuotaExceeded())
        val backup = Recorder("backup", null, null)
        val caller = caller(main, listOf(backup))
        val first = caller.ask(history, emptyList(), step = 1)
        val h2 = history + Message(Role.Assistant, first.parts, Author.Shiina)
            .also { caller.noteReply(it, caller.lastMainUsed, first.usage) }
        caller.ask(h2, emptyList(), step = 2)
        assertSame(backup, caller.lastMainUsed)
        val sent = backup.seen.single { it.role == Role.Assistant }
        assertEquals(false, sent.parts.any { it is Part.Thinking })
        assertEquals(null, sent.parts.filterIsInstance<Part.ToolCall>().single().opaque)
        assertEquals("answer with tools", sent.parts.filterIsInstance<Part.Text>().single().text)
    }

    @Test fun ownRepliesKeepPrivateParts() = runTest {
        val main = Recorder("main", richReply, null)
        val caller = caller(main, emptyList())
        val first = caller.ask(history, emptyList(), step = 1)
        val h2 = history + Message(Role.Assistant, first.parts, Author.Shiina)
            .also { caller.noteReply(it, caller.lastMainUsed, first.usage) }
        caller.ask(h2, emptyList(), step = 2)
        val sent = main.seen.single { it.role == Role.Assistant }
        assertEquals("think-opaque", sent.parts.filterIsInstance<Part.Thinking>().single().opaque)
        assertEquals("call-opaque", sent.parts.filterIsInstance<Part.ToolCall>().single().opaque)
    }

    @Test fun firstFailoverStripsUnrecordedReplies() = runTest {
        // The task's first call falls over: history holds an assistant reply with no recorded origin (treated as primary-given),
        // when sending to the fallback, private fields must be stripped; an empty replyOrigin must not pass the whole thing through verbatim (review T-1112-b649d2 round 3 D1).
        val main = Recorder("main", null, ModelError.QuotaExceeded())
        val backup = Recorder("backup", null, null)
        val caller = caller(main, listOf(backup))
        val h = history + Message(Role.Assistant, richReply.parts, Author.Shiina)
        caller.ask(h, emptyList(), step = 1)
        assertSame(backup, caller.lastMainUsed)
        val sent = backup.seen.single { it.role == Role.Assistant }
        assertEquals(false, sent.parts.any { it is Part.Thinking })
        assertEquals(null, sent.parts.filterIsInstance<Part.ToolCall>().single().opaque)
        assertEquals("answer with tools", sent.parts.filterIsInstance<Part.Text>().single().text)
    }

    @Test fun lightViewStripsUnrecordedReplies() = runTest {
        // An assistant reply with no recorded origin (task just started, replyOrigin still empty) sent to the lightweight model
        // must still have private fields stripped; an empty map must not pass it through verbatim (review T-1112-b649d2 round 2 D1).
        val main = Recorder("main", null, null)
        val light = Recorder("light", null, null)
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), ModelRouter(main, light),
            SpeedFlags.OFF, RetryPolicy.NONE, {}, { 0 }).also { it.reset("") }
        val h = history + Message(Role.Assistant, richReply.parts, Author.Shiina)
        caller.ask(h, emptyList(), step = 1, using = light)
        val sent = light.seen.single { it.role == Role.Assistant }
        assertEquals(false, sent.parts.any { it is Part.Thinking })
        assertEquals(null, sent.parts.filterIsInstance<Part.ToolCall>().single().opaque)
        assertEquals("answer with tools", sent.parts.filterIsInstance<Part.Text>().single().text)
    }

    @Test fun image503WithFallbackSwitchesImmediatelyAndLogsDetail() = runTest {
        val main = Scripted("nemotron-vl", ModelError.Server(503, "content safety screening is temporarily unavailable"))
        val backup = Scripted("backup-vision", null)
        val events = mutableListOf<RunEvent>()
        val retry = RetryPolicy(maxRetries = 3, jitter = { 0.0 })
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, retry, events::add, { 0 },
            fallbacks = listOf(backup)).also { it.reset("") }
        val imgHistory = listOf(Message(Role.User, listOf(Part.Text("Describe"), Part.Image("AA==", "image/jpeg", 1, 1, null)), Author.User))
        caller.ask(imgHistory, emptyList(), step = 1)
        assertEquals(1, main.calls)
        assertEquals(1, backup.calls)
        val switch = events.filterIsInstance<RunEvent.State>().single { it.name == "model_switch" }
        assertTrue(switch.detail.contains("server_503"))
        assertTrue(switch.detail.contains("content safety screening is temporarily unavailable"))
    }

    @Test fun image503WithoutFallbackRetriesAndLogsDetail() = runTest {
        val main = Scripted("nemotron-vl-solo", ModelError.Server(503, "content safety screening is temporarily unavailable"))
        val events = mutableListOf<RunEvent>()
        val retry = RetryPolicy(maxRetries = 2, jitter = { 0.0 })
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), null, SpeedFlags.OFF, retry, events::add, { 0 })
            .also { it.reset("") }
        val imgHistory = listOf(Message(Role.User, listOf(Part.Text("Describe"), Part.Image("AA==", "image/jpeg", 1, 1, null)), Author.User))
        var thrown: Throwable? = null
        try { caller.ask(imgHistory, emptyList(), step = 1) } catch (e: ModelError) { thrown = e }
        assertTrue(thrown is ModelError.Server)
        assertEquals(3, main.calls)
        val retries = events.filterIsInstance<RunEvent.State>().filter { it.name == "model_retry" }
        assertEquals(2, retries.size)
        assertTrue(retries.all { it.detail.contains("content safety screening is temporarily unavailable") })
    }
}
