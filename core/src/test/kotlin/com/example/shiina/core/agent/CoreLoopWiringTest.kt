package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.Usage
import com.example.shiina.core.net.ProxyFailure
import com.example.shiina.core.net.RateLimitGovernor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 11B wiring-readiness checks for the P3/P5 pure seams (see
 * docs/mika-parity-todo.md P3/P5). These classes already existed and were
 * already called from ModelCaller/RetryingChatModel/AgentLoop; this file
 * pins the cross-class contracts that a single-class test cannot see:
 * retry classification vs failover classification, the shared 429 governor
 * budget, and the usage-anchor arithmetic behind ContextLimits triggers.
 * No model/network calls; the governor clock is faked where it matters.
 */
class CoreLoopWiringTest {

    @Test
    fun transientErrorsRetryLocallyThenFailOver() {
        // ModelErrors.transient (RetryPolicy) and Failover/FailoverPolicy must
        // agree on the transient set: same-model retry first, chain switch
        // only after the retry budget is spent (ModelCaller.complete).
        val transient = listOf<ModelError>(
            ModelError.RateLimited(1_000),
            ModelError.Network(),
            ModelError.StreamCut(),
            ModelError.Server(503),
            ModelError.Proxy(ProxyFailure.Unreachable),
            ModelError.BadResponse("bad frame", inStream = true),
        )
        // Server(429) is failover-only in Mika's split: not same-model
        // transient (500..599), but Failover/FailoverPolicy switch on it.
        assertFalse(RetryPolicy.transient(ModelError.Server(429)))
        assertTrue(FailoverPolicy.canFailover(ModelError.Server(429)))
        assertEquals(1, Failover.nextIndex(ModelError.Server(429), 0, emptyList(), 3))
        for (e in transient) {
            assertTrue("$e should be transient", RetryPolicy.transient(e))
            assertTrue("$e should fail over after retries", FailoverPolicy.canFailover(e))
            assertEquals("$e should switch to the next chain link", 1, Failover.nextIndex(e, 0, emptyList(), 3))
        }
    }

    @Test
    fun permanentErrorsNeitherRetryNorFailOver() {
        // Request-shaped failures: identical request, identical failure on
        // any model. Both classifiers must refuse (no wasted waits/churn).
        val permanent = listOf<ModelError>(
            ModelError.ContentRefused(),
            ModelError.ContextTooLong(),
            ModelError.BadResponse("not json", inStream = false),
            ModelError.ReasoningEffortRejected("bad effort"),
        )
        // Proxy(AuthFailed): not same-model transient, but the main-chain
        // Failover switch treats every Proxy as switchable (Failover.kt).
        assertFalse(RetryPolicy.transient(ModelError.Proxy(ProxyFailure.AuthFailed)))
        assertEquals(1, Failover.nextIndex(ModelError.Proxy(ProxyFailure.AuthFailed), 0, emptyList(), 3))
        for (e in permanent) {
            assertFalse("$e must not be retried", RetryPolicy.transient(e))
            assertNull("$e must not fail over on the main chain", Failover.nextIndex(e, 0, emptyList(), 3))
        }
        // Content refusal is also the one case FailoverPolicy refuses that
        // the chain layer happens to classify the same way (else-branch).
        assertFalse(FailoverPolicy.canFailover(ModelError.ContentRefused()))
    }

    @Test
    fun accountSideErrorsFailOverWithoutRetrying() {
        // Key/quota/model-name failures: retrying the same model cannot help,
        // but the next chain link (another key/account) can. Mika-verbatim
        // split between RetryPolicy and Failover.nextIndex.
        val accountSide = listOf<ModelError>(
            ModelError.Auth(),
            ModelError.IllegalHeader("Authorization"),
            ModelError.QuotaExceeded(),
            ModelError.ModelNotFound("gone"),
            ModelError.ModelNotAvailable("closed"),
            ModelError.ToolsUnsupported("nope"),
            ModelError.SignInExpired("ChatGPT"),
            ModelError.AccountPlanNotAllowed("xAI"),
            ModelError.ChatGptLimitReached(),
            ModelError.ChatGptNotEligible("region"),
            ModelError.GroupUnavailable("g"),
            ModelError.GroupExhausted("g"),
        )
        // FailoverPolicy.canFailover (pool layer) excludes IllegalHeader
        // and the Group* errors; the main-chain Failover switch includes them.
        val poolSwitchable = accountSide - ModelError.GroupUnavailable("g") - ModelError.GroupExhausted("g")
        for (e in accountSide) {
            assertFalse("$e must not be retried on the same model", RetryPolicy.transient(e))
            assertEquals("$e should switch links immediately", 1, Failover.nextIndex(e, 0, emptyList(), 3))
            if (e is ModelError.IllegalHeader || e is ModelError.GroupUnavailable || e is ModelError.GroupExhausted) {
                assertFalse("$e is not a pool failover", FailoverPolicy.canFailover(e))
            } else {
                assertTrue("$e should fail over inside a pool", FailoverPolicy.canFailover(e))
            }
        }
    }

    @Test
    fun dailyBudgetOnlyFailsOverAcrossProviders() {
        val exhausted = ModelError.DailyBudgetExceeded("Provider A", limit = 100, used = 100, providerId = "a")
        // Same provider again: useless. Different provider: useful. No id: no switch.
        assertEquals(2, Failover.nextIndex(exhausted, 0, listOf("a", "a", "b"), 3))
        assertEquals(1, Failover.nextIndex(exhausted, 0, listOf("a", "b", "a"), 3))
        assertNull(Failover.nextIndex(exhausted, 0, listOf("a", null, null), 3))
        assertNull(Failover.nextIndex(ModelError.DailyBudgetExceeded("?", 1, 1, providerId = null), 0, listOf(null, "b"), 2))
        // Task budget is run-wide: never switches, whatever the chain holds.
        assertNull(Failover.nextIndex(ModelError.TaskBudgetExceeded(100, 100), 0, listOf("a", "b"), 2))
    }

    @Test
    fun rateLimitWaitMathSharesOneGovernorAndOneTaskBudget() = runTest {
        RateLimitGovernor.reset { testScheduler.currentTime }
        val retry = ModelRetry(RetryPolicy(maxRetries = 3, taskWaitBudgetMs = 10_000), hasNext = false)

        // Retry-After inside every cap: reported to the shared governor and
        // handed back as the wait; the retry is counted exactly once.
        val wait = retry.waitAfter(ModelError.RateLimited(2_000), "wiring-model-a", waited = 0)
        assertEquals(2_000L, wait)
        assertEquals(1, retry.retries)
        assertEquals(2_000L, RateLimitGovernor.remainingMs("wiring-model-a"))

        // Same error with a fallback available: a Retry-After beyond the
        // failover wait budget is not waited out — switch instead.
        val withNext = ModelRetry(RetryPolicy(maxRetries = 3, taskWaitBudgetMs = 60_000), hasNext = true)
        assertNull(withNext.waitAfter(ModelError.RateLimited(20_000), "wiring-model-b", waited = 0))

        // Task wait budget: a legal backoff that would exceed the remaining
        // budget is refused (returns null) instead of overshooting it.
        val tight = ModelRetry(RetryPolicy(maxRetries = 3, taskWaitBudgetMs = 1_500), hasNext = false)
        assertNull(tight.waitAfter(ModelError.RateLimited(2_000), "wiring-model-c", waited = 0))
        RateLimitGovernor.reset()
    }

    @Test
    fun skipCoolingOnlySkipsWhenALaterModelIsReadySooner() {
        var now = 0L
        RateLimitGovernor.reset { now }
        RateLimitGovernor.reportRateLimited("slow", 30_000)
        RateLimitGovernor.reportRateLimited("soon", 1_000)
        RateLimitGovernor.reportRateLimited("slower", 40_000)

        // Head model cools for 30s (> the 5s failover budget) but a later
        // model is ready in 1s: skip the head, ask the ready one first.
        assertTrue(ModelRetry.skipCooling("slow", listOf("soon", "slower")))
        // No later model is ready sooner: waiting for the head beats waiting longer.
        assertFalse(ModelRetry.skipCooling("slow", listOf("slower")))
        assertFalse(ModelRetry.skipCooling("slow", emptyList()))
        // Head already clear: never skip.
        now = 31_000
        assertFalse(ModelRetry.skipCooling("slow", listOf("soon")))
        RateLimitGovernor.reset()
    }

    @Test
    fun usageAnchorCountsResentOutputButNotReasoning() {
        // UsageMeter.of: anchor input + resent output (output minus separately
        // reported reasoning) + later messages + overhead delta, all scaled.
        val anchorReply = Message(Role.Assistant, listOf(Part.Text("earlier answer")), Author.Mika)
        val usage = Usage(inputTokens = 10_000, outputTokens = 2_000, reasoningTokens = 500)
        val later = Message(Role.User, listOf(Part.Text("next user turn")), Author.User)
        val anchor = { m: Message -> if (m === anchorReply) UsageMeter.Anchor(usage, overhead = 100) else null }

        // No overhead change, scale 1.0: 10_000 + (2_000-500) + estimate(later).
        val total = UsageMeter.of(listOf(anchorReply, later), overhead = 100, scale = 1.0, anchorOf = anchor)
        assertEquals(10_000 + 1_500 + UsageMeter.estimate(com.example.shiina.core.model.TokenEstimate.of(listOf(later)), 1.0), total)
        assertEquals(1_500, UsageMeter.resent(usage))
        // Reasoning alone can never make the resent part negative.
        assertEquals(0, UsageMeter.resent(Usage(inputTokens = 0, outputTokens = 10, reasoningTokens = 99)))
    }

    @Test
    fun usageMeterWithoutAnchorEstimatesTheWholeRequestOnce() {
        val messages = listOf(Message(Role.User, listOf(Part.Text("hello world, this is a test")), Author.User))
        val tokens = com.example.shiina.core.model.TokenEstimate.of(messages)
        // Whole-request estimate: messages + fixed overhead, scaled, no double count.
        assertEquals(
            UsageMeter.estimate(tokens + 250, 2.0),
            UsageMeter.of(messages, overhead = 250, scale = 2.0),
        )
    }

    @Test
    fun cooldownGrowsWithConsecutiveFailuresAndCaps() {
        assertEquals(5_000L, FailoverPolicy.cooldownMs(ModelError.RateLimited(100), failures = 1))
        assertEquals(30_000L, FailoverPolicy.cooldownMs(ModelError.RateLimited(null), failures = 1))
        // Auth/quota class: long fixed cooldown regardless of failure count.
        assertEquals(300_000L, FailoverPolicy.cooldownMs(ModelError.Auth(), failures = 1))
        assertEquals(300_000L, FailoverPolicy.cooldownMs(ModelError.Auth(), failures = 9))
        // Generic exponential: 30s doubling, capped at 10 minutes.
        assertEquals(30_000L, FailoverPolicy.cooldownMs(ModelError.Network(), failures = 1))
        assertEquals(60_000L, FailoverPolicy.cooldownMs(ModelError.Network(), failures = 2))
        assertEquals(120_000L, FailoverPolicy.cooldownMs(ModelError.Network(), failures = 3))
        assertEquals(600_000L, FailoverPolicy.cooldownMs(ModelError.Network(), failures = 20))
    }

    @Test
    fun memberHealthScorePenalizesOnlyConsecutiveFailures() {
        val healthy = MemberHealth(calls = 5, failures = 0, consecutiveFailures = 0, ewmaLatencyMs = 100.0, latencySamples = 5)
        assertEquals(100.0, healthy.score(), 0.001)
        // Past failures that recovered do not permanently depress the score.
        val recovered = healthy.copy(calls = 50, failures = 45)
        assertEquals(100.0, recovered.score(), 0.001)
        // Two failures in a row triple the effective latency (1 + 2*2).
        assertEquals(500.0, healthy.copy(consecutiveFailures = 2).score(), 0.001)
        // Unsampled members sort last (exploration decides whether to try them).
        assertEquals(Double.MAX_VALUE, MemberHealth().score(), 0.0)
    }

    @Test
    fun foreignPrivateDataIsStrippedWhenSwitchingModels() {
        // The viewFor/stripForeignPrivate contract: reasoning text and opaque
        // tool-call payloads belong to the producing model only. Switching
        // models mid-chain must drop them, keep everything else identical.
        val own = Message(
            Role.Assistant,
            listOf(
                Part.Text("visible answer"),
                Part.Thinking("provider-private reasoning"),
                Part.ToolCall("c1", "some_tool", "{}", opaque = "blob"),
            ),
            Author.Mika,
        )
        val stripped = stripForeignPrivate(listOf(own)).single()
        assertEquals(listOf(Part.Text("visible answer"), Part.ToolCall("c1", "some_tool", "{}")), stripped.parts)

        val user = Message(Role.User, listOf(Part.Text("hi")), Author.User)
        assertEquals(listOf(user), stripForeignPrivate(listOf(user)))
    }
}
