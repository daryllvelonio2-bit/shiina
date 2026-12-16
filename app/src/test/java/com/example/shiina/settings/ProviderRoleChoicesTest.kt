package com.example.shiina.settings

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.GroupMember
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves behind P4/P39/P43 role resolution:
 * [providerForModel]/[primaryModel]/[fallbackChain] and
 * [RoleChoices.effectiveRoles]/[resolveGroup]/[groupUsable].
 * Context/SharedPreferences halves are thin delegations over these.
 */
class ProviderRoleChoicesTest {

    private fun provider(name: String, vararg models: String) = StoredProvider(
        name = name,
        baseUrl = "https://example.invalid/v1",
        apiKey = "k-$name",
        models = models.toList(),
    )

    private val providers = listOf(
        provider("MainCow", "alpha-1", "alpha-2"),
        provider("Second", "beta-1"),
        provider("Empty"),
    )

    @Test
    fun primaryPrefersSavedMainThenFirstSavedModel() {
        assertEquals("alpha-2", primaryModel(providers, "alpha-2")?.second)
        assertEquals("Second", primaryModel(providers, "beta-1")?.first?.name)
        assertEquals("alpha-1", primaryModel(providers, "gone")?.second)
        assertEquals("alpha-1", primaryModel(providers, null)?.second)
        assertNull(primaryModel(listOf(provider("Empty")), null))
        assertNull(primaryModel(emptyList(), "alpha-1"))
    }

    @Test
    fun providerAndModelLookupNeverInvent() {
        assertEquals("Second", providerForModel(providers, "beta-1")?.name)
        assertNull(providerForModel(providers, "missing"))
        assertNull(providerForModel(providers, ""))
        assertEquals("beta-1", modelFor(providers, "beta-1"))
        assertNull(modelFor(providers, "missing"))
    }

    @Test
    fun fallbackChainExcludesPrimaryAndExcludeInSavedOrder() {
        val chain = fallbackChain(providers, mainModelId = "alpha-2")
        assertEquals(listOf("alpha-1", "beta-1"), chain.map { it.second })

        val excluded = fallbackChain(providers, mainModelId = "alpha-2", excludeModelId = "beta-1")
        assertEquals(listOf("alpha-1"), excluded.map { it.second })
    }

    @Test
    fun effectiveRolesApplyVisionAndLightFallbacks() {
        val roles = RoleChoices.effectiveRoles(
            providers = providers,
            mainModelId = "alpha-1",
            visionChoice = "None",
            lightModelId = "gone",
        )
        assertEquals("alpha-1", roles[ModelRole.Main]?.model)
        assertNull(roles[ModelRole.Vision])
        assertEquals("alpha-1", roles[ModelRole.Light]?.model)

        val vision = RoleChoices.effectiveRoles(
            providers = providers,
            mainModelId = "alpha-1",
            visionChoice = "beta-1",
            lightModelId = "alpha-2",
            reasoningEffortByRole = mapOf(ModelRole.Light to "low"),
        )
        assertEquals("beta-1", vision[ModelRole.Vision]?.model)
        assertEquals("alpha-2", vision[ModelRole.Light]?.model)
        assertEquals("low", vision[ModelRole.Light]?.reasoningEffort)
    }

    @Test
    fun groupModelForReturnsFirstResolvableMemberByPriority() {
        val group = ModelGroup(
            id = "g1",
            name = "Team",
            members = listOf(
                GroupMember(configId = "ghost", priority = 0),
                GroupMember(configId = "MainCow", priority = 1, enabled = false),
                GroupMember(configId = "Second/beta-1", priority = 2),
                GroupMember(configId = "alpha-2", priority = 3),
            ),
        )
        // Disabled/ghost members skipped; bare provider form would have won
        // at priority 1 if enabled, so the pair form at priority 2 is first.
        assertEquals("beta-1", groupModelFor(providers, group)?.second)
        assertEquals("Second", groupModelFor(providers, group)?.first?.name)

        val byModel = ModelGroup(
            id = "g2", name = "Team",
            members = listOf(GroupMember(configId = "alpha-2", priority = 1), GroupMember(configId = "beta-1", priority = 0)),
        )
        assertEquals("beta-1", groupModelFor(providers, byModel)?.second)

        val none = ModelGroup(id = "g3", name = "Team", members = listOf(GroupMember(configId = "ghost")))
        assertNull(groupModelFor(providers, none))
        assertNull(groupModelFor(emptyList(), group))
        assertNull(groupModelFor(providers, ModelGroup(id = "g4", name = "Empty")))
    }

    @Test
    fun resolveGroupCarriesMemberMetadataAndBlankEffortFallsBack() {
        val group = ModelGroup(
            id = "g1",
            name = "Team",
            members = listOf(
                GroupMember(configId = "alpha-1", priority = 5, weight = 7, reasoningEffort = "  ", costRank = 3),
                GroupMember(configId = "beta-1", priority = 1, weight = 2),
            ),
        )
        val picks = RoleChoices.resolveGroup(group, providers, roleEffort = "medium")
        assertEquals(listOf("beta-1", "alpha-1"), picks.map { it.model })
        assertEquals(1, picks[0].priority)
        assertEquals(2, picks[0].weight)
        assertNull(picks[0].costRank)
        assertEquals("medium", picks[1].reasoningEffort)
        assertEquals(5, picks[1].priority)
        assertEquals(7, picks[1].weight)
        assertEquals(3, picks[1].costRank)
    }

    @Test
    fun taskSnapshotCarriesRolesFallbacksAndDecision() {
        val decision = StoredDecisionConfig(enabled = true, model = "dec-1", apiKey = "k-dec")
        val snapshot = RoleChoices.taskSnapshot(
            providers = providers,
            mainModelId = "alpha-1",
            visionChoice = "None",
            lightModelId = "beta-1",
            decision = decision,
        )
        assertEquals("alpha-1", snapshot.main?.model)
        assertNull(snapshot.vision)
        assertEquals("beta-1", snapshot.light?.model)
        // Fallbacks exclude the primary (alpha-1), in saved order.
        assertEquals(listOf("alpha-2", "beta-1"), snapshot.fallbacks.map { it.model })
        assertEquals(decision, snapshot.decision)
    }

    @Test
    fun resolveGroupOrdersByPriorityAndMemberEffortWins() {
        val group = ModelGroup(
            id = "g1",
            name = "Team",
            members = listOf(
                GroupMember(configId = "Second/beta-1", priority = 2),
                GroupMember(configId = "alpha-2", priority = 1, reasoningEffort = "high"),
                GroupMember(configId = "ghost", priority = 0),
                GroupMember(configId = "MainCow", priority = 3, enabled = false),
            ),
        )
        val picks = RoleChoices.resolveGroup(group, providers, roleEffort = "medium")
        assertEquals(listOf("alpha-2", "beta-1"), picks.map { it.model })
        assertEquals("high", picks[0].reasoningEffort)
        assertEquals("medium", picks[1].reasoningEffort)
        assertEquals("high", RoleChoices.reasoningEffort("high", "low"))
        assertEquals("low", RoleChoices.reasoningEffort(null, "low"))
    }

    @Test
    fun groupUsableMainRequiresToolCallsOnEveryMember() {
        val group = ModelGroup(
            id = "g1",
            name = "Team",
            members = listOf(GroupMember(configId = "a"), GroupMember(configId = "b")),
        )
        val caps = { id: String ->
            Capabilities(toolCalls = id == "a", vision = id == "b", contextTokens = 1000, reasoning = false)
        }
        assertFalse(RoleChoices.groupUsable(group, ModelRole.Main, caps))
        assertTrue(RoleChoices.groupUsable(group, ModelRole.Vision, caps))
        assertTrue(RoleChoices.groupUsable(group, ModelRole.Light, caps))
    }
}
