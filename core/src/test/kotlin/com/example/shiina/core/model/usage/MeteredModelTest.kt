package com.example.shiina.core.model.usage

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.ModelRole
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.Usage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MeteredModelTest {
    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
    private val source = UsageSource("p1", "Provider A", "m1", UsagePurpose.of(ModelRole.Light))
    private val recorded = mutableListOf<Pair<UsageSource, Usage?>>()
    private val attempts = mutableListOf<Int>()
    private val sink = object : UsageSink {
        override fun record(s: UsageSource, u: Usage?) = record(s, u, 1)
        override fun record(s: UsageSource, u: Usage?, httpAttempts: Int) {
            recorded += s to u
            attempts += httpAttempts
        }
    }

    private class Plain(val reply: () -> ModelReply) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, contextTokens = 64000, reasoning = false)
        override val name = "plain-model"
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = reply()
    }

    private class Streaming(val reply: ModelReply) : StreamingChatModel {
        override val capabilities = Capabilities(toolCalls = true, contextTokens = 8000, reasoning = true)
        var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            return reply
        }
        override suspend fun completeStreaming(
            system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
        ): ModelReply {
            calls++
            onText("one"); onText("one two")
            return reply
        }
    }

    private fun reply(usage: Usage?) = ModelReply(listOf(Part.Text("ok")), StopReason.EndTurn, usage)

    @Test fun recordsReportedUsageAndPassesReplyThrough() = runTest {
        val r = reply(Usage(100, 20, 60))
        val m = Plain { r }.metered(source, sink)
        assertSame(r, m.complete("s", user, emptyList()))
        assertEquals(listOf(source to Usage(100, 20, 60)), recorded)
    }

    @Test fun conversationUsesReportedCacheDenominatorAndLatestMainContext() = runTest {
        var totals = ConversationUsage()
        val meter = ConversationMeter { change -> totals = change(totals) }
        val main = Plain { reply(Usage(100, 12, 80)) }.metered(source, sink)
        val noCacheField = Plain { reply(Usage(900, 8)) }.metered(source, sink)
        val explicitMiss = Streaming(reply(Usage(300, 4, cacheReported = true))).metered(source, sink) as StreamingChatModel
        val ctx = com.example.shiina.core.agent.ContextBuilder()
        val messages = ctx.start("hello", memory = "memory", taskImages = listOf(Part.Image("private", width = 30, height = 25))).messages
        withContext(meter) {
            withContext(ConversationMeter.MainRequest(1)) { main.complete("abcd", messages, emptyList()) }
            val first = totals.latest!!
            assertEquals(1L, first.instructions)
            assertTrue(first.references > 0 && first.dialogue > 0)
            assertEquals(1L, first.toolsAndMedia)
            noCacheField.complete("auxiliary", user, emptyList())
            assertEquals(first, totals.latest)
            withContext(ConversationMeter.MainRequest(2)) { explicitMiss.completeStreaming("system", user, emptyList()) {} }
        }
        assertEquals(300L, totals.latestMainInput)
        assertEquals(1300L, totals.input)
        assertEquals(24L, totals.output)
        assertEquals(400L, totals.cacheReportedInput)
        assertEquals(0.2, totals.cacheRate!!, 0.00001)
        assertEquals(2, totals.latest!!.step)
        assertEquals(8000, totals.latest!!.window)
        assertEquals(0L, totals.latest!!.references)
        assertTrue(totals.add(null, 1).partial)
        assertFalse(totals.add(null, 0).partial)
    }

    @Test fun latestMainInputTracksOnlySuccessfulMainCalls() = runTest {
        var totals = ConversationUsage()
        val meter = ConversationMeter { change -> totals = change(totals) }
        val main = Plain { reply(Usage(100, 12)) }.metered(source, sink)
        val aux = Plain { reply(Usage(900, 8)) }.metered(source, sink)
        val failing = Plain { throw ModelError.RateLimited(1000) }.metered(source, sink)
        val silent = Plain { reply(null) }.metered(source, sink)
        withContext(meter) {
            withContext(ConversationMeter.MainRequest(1)) { main.complete("s", user, emptyList()) }
            assertEquals(100L, totals.latestMainInput)
            // Auxiliary (non-main) success does not overwrite.
            aux.complete("s", user, emptyList())
            assertEquals(100L, totals.latestMainInput)
            // Failed main call does not overwrite.
            runCatching { withContext(ConversationMeter.MainRequest(2)) { failing.complete("s", user, emptyList()) } }
            assertEquals(100L, totals.latestMainInput)
            // Successful main call with no reported usage does not overwrite.
            withContext(ConversationMeter.MainRequest(3)) { silent.complete("s", user, emptyList()) }
            assertEquals(100L, totals.latestMainInput)
            // A later successful main call replaces it (streaming path included).
            val streaming = Streaming(reply(Usage(300, 4))).metered(source, sink) as StreamingChatModel
            withContext(ConversationMeter.MainRequest(4)) { streaming.completeStreaming("s", user, emptyList()) {} }
            assertEquals(300L, totals.latestMainInput)
        }
        // Pure accumulator semantics: only main=true writes the field.
        assertEquals(null, ConversationUsage().add(Usage(5, 1), 1).latestMainInput)
        assertEquals(5L, ConversationUsage().add(Usage(5, 1), 1, main = true).latestMainInput)
        assertEquals(null, ConversationUsage().add(null, 1, main = true).latestMainInput)
    }

    @Test fun keepsNameAndCapabilities() {
        val inner = Plain { reply(null) }
        val m = inner.metered(source, sink)
        assertEquals("plain-model", m.name)
        assertEquals(inner.capabilities, m.capabilities)
        assertFalse("a wrapper that does not support incremental text still does not support it", m is StreamingChatModel)
        assertTrue("nothing is recorded without a call", recorded.isEmpty())
    }

    @Test fun nonHttpReplyDoesNotInventARequest() = runTest {
        Plain { reply(null) }.metered(source, sink).complete("s", user, emptyList())
        assertEquals(listOf<Pair<UsageSource, Usage?>>(source to null), recorded)
        assertEquals(listOf(0), attempts)
    }

    @Test fun localFailureIsRethrownWithoutAnHttpAttempt() = runTest {
        val err = ModelError.RateLimited(1000)
        val m = Plain { throw err }.metered(source, sink)
        try {
            m.complete("s", user, emptyList()); fail()
        } catch (e: ModelError.RateLimited) {
            assertSame(err, e)
        }
        assertEquals(listOf<Pair<UsageSource, Usage?>>(source to null), recorded)
        assertEquals(listOf(0), attempts)
    }

    @Test fun cancellationBeforeHttpIsRethrownWithoutAnAttempt() = runTest {
        val m = Plain { throw CancellationException("stop") }.metered(source, sink)
        try {
            m.complete("s", user, emptyList()); fail()
        } catch (e: CancellationException) {
            assertEquals("stop", e.message)
        }
        assertEquals(listOf<Pair<UsageSource, Usage?>>(source to null), recorded)
        assertEquals(listOf(0), attempts)
    }

    @Test fun exhaustedTaskBudgetRejectsPlainAndStreamingBeforeCallingOrRecording() = runTest {
        val tally = RunUsageTally(tokenBudget = 5)
        tally.add(Usage(3, 2), httpAttempts = 1)
        var plainCalls = 0
        val plain = Plain { plainCalls++; reply(Usage(1, 1)) }.metered(source, sink)
        val streamingInner = Streaming(reply(Usage(1, 1)))
        val streaming = streamingInner.metered(source, sink) as StreamingChatModel
        withContext(tally) {
            try {
                plain.complete("s", user, emptyList())
                fail("a plain call should stop at the budget check")
            } catch (_: ModelError.TaskBudgetExceeded) {}
            try {
                streaming.completeStreaming("s", user, emptyList()) {}
                fail("a streaming call should stop at the budget check")
            } catch (_: ModelError.TaskBudgetExceeded) {}
        }
        assertEquals(0, plainCalls)
        assertEquals(0, streamingInner.calls)
        assertTrue("a rejected call writes nothing to the ledger", recorded.isEmpty())
        assertTrue("a rejected call adds no actual request", attempts.isEmpty())
        assertEquals("a rejected call adds no logical call", 1, tally.event(1).calls)
        assertEquals(5L, tally.totalTokens())
    }

    @Test fun beforeCallGuardRunsBeforeTheDelegateAndLedger() = runTest {
        var calls = 0
        val model = Plain { calls++; reply(Usage(1, 1)) }.metered(source, sink) {
            throw ModelError.ProactiveBudgetExceeded(10_000, 10_000)
        }
        try {
            model.complete("s", user, emptyList())
            fail("an exhausted budget must refuse before the request")
        } catch (_: ModelError.ProactiveBudgetExceeded) {}
        assertEquals(0, calls)
        assertTrue(recorded.isEmpty())
        assertTrue(attempts.isEmpty())
    }

    @Test fun streamingStaysStreamingAndForwardsText() = runTest {
        val m = Streaming(reply(Usage(5, 6))).metered(source, sink)
        assertTrue(m is StreamingChatModel)
        val texts = mutableListOf<String>()
        val r = (m as StreamingChatModel).completeStreaming("s", user, emptyList(), texts::add)
        assertEquals(listOf("one", "one two"), texts)
        assertEquals(Usage(5, 6), r.usage)
        assertEquals(listOf(source to Usage(5, 6)), recorded)
    }

    @Test fun brokenSinkDoesNotBreakTheCall() = runTest {
        val r = reply(Usage(1, 1))
        val m = Plain { r }.metered(source, sink = { _, _ -> error("disk full") })
        assertSame(r, m.complete("s", user, emptyList()))
    }

    // A non-HTTP model still records logical calls and final usage, but cannot add actual requests out of nothing; calls outside a run context do not count
    @Test fun callsInsideARunAreTalliedForThatRun() = runTest {
        val tally = RunUsageTally()
        val ok = Plain { reply(Usage(100, 20, 60)) }.metered(source, sink)
        val silent = Plain { reply(null) }.metered(source, sink)
        val failing = Plain { throw ModelError.RateLimited(1000) }.metered(source, sink)
        kotlinx.coroutines.withContext(tally) {
            ok.complete("s", user, emptyList())
            silent.complete("s", user, emptyList())
            runCatching { failing.complete("s", user, emptyList()) }
        }
        ok.complete("s", user, emptyList())
        val e = tally.event(7)
        assertEquals(3, e.calls)
        assertEquals(0, e.httpCalls)
        assertEquals(2, e.unreported)
        assertEquals(0, e.httpUnreported)
        assertEquals(100L, e.inputTokens)
        assertEquals(20L, e.outputTokens)
        assertEquals(60L, e.cachedTokens)
        // The ledger still records every one
        assertEquals(4, recorded.size)
    }
}
