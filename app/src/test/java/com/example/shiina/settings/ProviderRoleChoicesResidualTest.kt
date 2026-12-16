package com.example.shiina.settings

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.ModelSession
import com.example.shiina.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Residual P4 coverage for the pieces `ProviderRoleChoicesTest` and
 * `ModelPoolBuildingTest` do not reach: the pure
 * [primaryModelFor] overload, the factory's session/headers plumbing
 * ([ProviderModelFactory.sessionFor]/[ProviderModelFactory.headersFor]),
 * and the built-models bundle [RunModels] over a [TaskModelSnapshot].
 * Model building is injected with fakes, so no adapter/HTTP construction
 * runs.
 */
class ProviderRoleChoicesResidualTest {

    private class FakeModel(
        override val name: String,
        toolCalls: Boolean = true,
        vision: Boolean = false,
    ) : ChatModel {
        override val capabilities = Capabilities(
            toolCalls = toolCalls, vision = vision, contextTokens = 64_000, reasoning = false,
        )

        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
            error("not called")
    }

    private fun provider(name: String, vararg models: String) = StoredProvider(
        name = name,
        baseUrl = "https://example.invalid/v1",
        apiKey = "k-$name",
        models = models.toList(),
    )

    private val providers = listOf(
        provider("MainCow", "alpha-1", "alpha-2"),
        provider("Second", "beta-1", "gamma-1"),
        provider("Empty"),
    )

    /** gamma-1 is the no-tools fake; beta-1 is the vision-capable one. */
    private val fakeBuild: (RolePick) -> ChatModel = { pick ->
        FakeModel(
            pick.model,
            toolCalls = pick.model != "gamma-1",
            vision = pick.model == "beta-1",
        )
    }

    @Test
    fun purePrimaryModelForPrefersExplicitPickThenPersistedMain() {
        // An explicit saved pick wins over the persisted main.
        assertEquals("beta-1", primaryModelFor(providers, "beta-1", "alpha-2")?.second)
        assertEquals("Second", primaryModelFor(providers, "beta-1", "alpha-2")?.first?.name)
        // A stale/blank explicit pick falls back to the persisted main pick.
        assertEquals("alpha-2", primaryModelFor(providers, "gone", "alpha-2")?.second)
        assertEquals("alpha-2", primaryModelFor(providers, "  ", "alpha-2")?.second)
        assertEquals("alpha-2", primaryModelFor(providers, null, "alpha-2")?.second)
        // Both stale: the first saved model, never an invented one.
        assertEquals("alpha-1", primaryModelFor(providers, "gone", "also-gone")?.second)
        assertNull(primaryModelFor(emptyList(), "alpha-1", "alpha-1"))
        assertNull(primaryModelFor(listOf(provider("Empty")), null, null))
    }

    @Test
    fun sessionForIsStablePerConversationAndOpaque() {
        val session = ProviderModelFactory.sessionFor("conv-1")
        assertEquals(ModelSession.of("conv-1"), session)
        assertEquals(session, ProviderModelFactory.sessionFor("conv-1"))
        assertNotEquals(session, ProviderModelFactory.sessionFor("conv-2"))
        assertFalse("raw id is not sent", session.id.contains("conv-1"))
        // No conversation (test/catalogue calls): a fresh session every time.
        assertNotEquals(
            ProviderModelFactory.sessionFor(null).id,
            ProviderModelFactory.sessionFor("  ").id,
        )
        assertNotEquals(
            ProviderModelFactory.sessionFor("").id,
            ProviderModelFactory.sessionFor(null).id,
        )
    }

    @Test
    fun headersForNullSessionSendsNothingExtra() {
        assertTrue(ProviderModelFactory.headersFor(null, "x-test-session").isEmpty())

        val session = ProviderModelFactory.sessionFor("conv-1")
        assertEquals(
            mapOf("User-Agent" to ProviderModelFactory.USER_AGENT),
            ProviderModelFactory.headersFor(session, null),
        )
        assertEquals(
            mapOf("User-Agent" to ProviderModelFactory.USER_AGENT, "x-test-session" to session.id),
            ProviderModelFactory.headersFor(session, "x-test-session"),
        )
    }

    private fun snapshot(lightModelId: String?) = RoleChoices.taskSnapshot(
        providers = providers,
        mainModelId = "alpha-1",
        visionChoice = "beta-1",
        lightModelId = lightModelId,
    )

    @Test
    fun runModelsBuildsRolesFallbacksChainAndRouter() {
        val snapshot = snapshot(lightModelId = "alpha-2")
        val session = ProviderModelFactory.sessionFor("conv-1")
        val runModels = RunModels.fromSnapshot(snapshot, session = session, buildModel = fakeBuild)!!

        assertEquals("alpha-1", runModels.main.name)
        // Snapshot fallbacks exclude the primary, in saved order.
        assertEquals(listOf("alpha-2", "beta-1", "gamma-1"), runModels.fallbacks.map { it.name })
        assertEquals("alpha-2", runModels.light?.name)
        assertEquals("beta-1", runModels.vision?.name)
        // Light waterfall: tools-capable built fallbacks, neither light nor main.
        assertEquals(listOf("beta-1"), runModels.lightFallbacks.map { it.name })
        // Chain provider ids stay parallel to [main] + fallbacks.
        assertEquals(
            listOf("MainCow", "MainCow", "Second", "Second"),
            runModels.chainProviderIds,
        )
        assertSame(snapshot, runModels.snapshot)
        assertEquals(session, runModels.session)

        val router = runModels.router()
        assertNotNull(router)
        assertEquals("alpha-2", router!!.currentLight?.name)
        assertTrue(router.active)
        assertEquals("alpha-2", runModels.stagePlanner.name)
    }

    @Test
    fun runModelsReusesMainInstanceWhenLightOrVisionIsMain() {
        // Light unsaved/stale resolves to main in the snapshot already; an
        // explicit main-as-light pick must reuse the one built instance.
        val runModels = RunModels.fromSnapshot(snapshot(lightModelId = "alpha-1"), buildModel = fakeBuild)!!
        assertSame(runModels.main, runModels.light)
        assertNull(runModels.routedLight)
        assertNull(runModels.router())
        assertSame(runModels.main, runModels.stagePlanner)
    }

    @Test
    fun runModelsHasNoRouterWhenLightCannotCallTools() {
        val runModels = RunModels.fromSnapshot(snapshot(lightModelId = "gamma-1"), buildModel = fakeBuild)!!
        assertEquals("gamma-1", runModels.light?.name)
        assertFalse(runModels.light!!.capabilities.toolCalls)
        assertNull(runModels.routedLight)
        assertNull(runModels.router())
    }

    @Test
    fun runModelsIsNullWithoutMainAndSkipsUnbuildablePicks() {
        val noMain = TaskModelSnapshot(main = null, vision = null, light = null)
        assertNull(RunModels.fromSnapshot(noMain, buildModel = fakeBuild))

        val failingFallback: (RolePick) -> ChatModel = { pick ->
            if (pick.model == "gamma-1") error("boom") else fakeBuild(pick)
        }
        val runModels = RunModels.fromSnapshot(
            snapshot(lightModelId = "alpha-2"), buildModel = failingFallback,
        )!!
        assertEquals(listOf("alpha-2", "beta-1"), runModels.fallbacks.map { it.name })
        assertEquals(listOf("MainCow", "MainCow", "Second"), runModels.chainProviderIds)

        val failingMain: (RolePick) -> ChatModel = { pick ->
            if (pick.model == "alpha-1") error("boom") else fakeBuild(pick)
        }
        assertNull(RunModels.fromSnapshot(snapshot(lightModelId = "alpha-2"), buildModel = failingMain))
    }
}
