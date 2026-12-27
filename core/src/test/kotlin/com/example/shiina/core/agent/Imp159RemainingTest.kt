package com.example.shiina.core.agent

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.net.RateLimitGovernor
import com.example.shiina.core.screen.vision.JvmTestImageOps
import com.example.shiina.core.screen.vision.VisionService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** IMP-159 remaining-item tests: image routing, vision failover gate, breaker probe, governor key. */
class Imp159RemainingTest {

    private class Stub(
        override val name: String,
        maxImages: Int = Int.MAX_VALUE,
        toolCalls: Boolean = true,
        private val fail: ModelError? = null,
        override val providerName: String = "",
    ) : ChatModel {
        override val capabilities = Capabilities(
            toolCalls = toolCalls, contextTokens = 64_000, reasoning = false, maxImages = maxImages,
        )
        var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            fail?.let { throw it }
            return ModelReply(listOf(Part.Text("seen")), StopReason.EndTurn, null)
        }
    }

    private fun clean(step: Int) = StepContext(
        step, lastOk = true, lastHadGuard = false, lastChanged = true,
        lastWasRecovery = false, sameAppAsLast = true,
    )

    @Test fun imageTurnStaysOnMainWhenLightIsTextOnly() {
        val main = Stub("main")
        val light = Stub("light", maxImages = 0)
        val router = ModelRouter(main, light)
        assertSame(light, router.pick(clean(2)))
        assertSame(main, router.pick(clean(3).copy(hasImages = true)))
        val visionLight = Stub("vision-light", maxImages = 4)
        assertSame(visionLight, ModelRouter(main, visionLight).pick(clean(2).copy(hasImages = true)))
    }

    @Test fun visionServiceDoesNotFailOverOnBudgetError() = runBlocking {
        val primary = Stub("primary", fail = ModelError.TaskBudgetExceeded(100, 100))
        val backup = Stub("backup")
        val service = VisionService(listOf(primary, backup), JvmTestImageOps)
        try {
            service.ask("sys", "what?", listOf(byteArrayOf(1)))
            fail("expected budget error to propagate")
        } catch (e: ModelError.TaskBudgetExceeded) {
            // expected: no budget-error failover loop
        }
        assertEquals(1, primary.calls)
        assertEquals(0, backup.calls)
        Unit
    }

    @Test fun visionServiceFailsOverOnRateLimit() = runBlocking {
        val primary = Stub("primary", fail = ModelError.RateLimited(1_000))
        val backup = Stub("backup")
        val service = VisionService(listOf(primary, backup), JvmTestImageOps)
        assertEquals("seen", service.ask("sys", "what?", listOf(byteArrayOf(1))))
        assertEquals(1, backup.calls)
        Unit
    }

    @Test fun circuitBreakerProbeReleasesOnCrash() = runBlocking {
        var now = 1_000L
        val breaker = com.example.shiina.core.model.CircuitBreaker(
            failureThreshold = 1, resetTimeoutMs = 15_000L, clock = { now },
        )
        val target = "t"
        breaker.recordFailure(target, ModelError.Server(503))
        assertEquals(com.example.shiina.core.model.CircuitBreaker.State.Open, breaker.getState(target))
        now += 16_000L
        assertTrue(breaker.allowRequest(target))
        assertFalse(breaker.allowRequest(target))
        // A crashing probe must release the slot (finally), not wedge HalfOpen.
        runCatching { breaker.probe(target) { throw IllegalStateException("crash") } }
        assertTrue(breaker.allowRequest(target))
        Unit
    }

    @Test fun governorKeysArePerProvider() {
        RateLimitGovernor.reset({ 5_000L })
        val a = Stub("gpt-4o", providerName = "gateway-a")
        val b = Stub("gpt-4o", providerName = "gateway-b")
        RateLimitGovernor.reportRateLimited(a.rateLimitKey, 2_000)
        assertEquals(2_000L, RateLimitGovernor.remainingMs(a.rateLimitKey))
        assertEquals(0L, RateLimitGovernor.remainingMs(b.rateLimitKey))
        assertEquals(0L, RateLimitGovernor.remainingMs("gpt-4o"))
        RateLimitGovernor.reset()
    }

    @Test fun groupPoolKeyIsNotTheBareGroupName() {
        // IMP-159: the pool-level ChatModel must not key the governor by
        // its bare group name (which could collide with a model/provider
        // of the same name); it carries a distinct group-scoped key.
        val pool = GroupPool(
            group = com.example.shiina.core.model.ModelGroup(id = "g1", name = "gpt-4o"),
            members = listOf(
                PoolMember(
                    key = com.example.shiina.core.model.MemberKey("prov-a", "gpt-4o"),
                    model = Stub("gpt-4o", providerName = "prov-a"),
                    providerName = "prov-a",
                ),
            ),
            health = ModelHealthRegistry(),
            stickyTable = StickyTable(),
            stickyKey = null,
        )
        assertEquals("group:gpt-4o", pool.providerName)
        assertEquals("group:gpt-4o\u0000gpt-4o", pool.rateLimitKey)
        RateLimitGovernor.reset({ 5_000L })
        RateLimitGovernor.reportRateLimited(pool.rateLimitKey, 2_000)
        assertEquals(2_000L, RateLimitGovernor.remainingMs(pool.rateLimitKey))
        // A bare-model key for a model named like the group stays clear.
        assertEquals(0L, RateLimitGovernor.remainingMs("gpt-4o"))
        RateLimitGovernor.reset()
    }
}
