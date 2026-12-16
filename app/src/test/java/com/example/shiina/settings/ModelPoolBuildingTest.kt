package com.example.shiina.settings

import com.example.shiina.core.agent.GroupPool
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.GroupMember
import com.example.shiina.core.model.GroupStrategy
import com.example.shiina.core.model.MemberKey
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelNeed
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for P4 ModelPool consumption: `ProviderModelFactory.buildGroupPool`
 * over resolved `RolePick`s. The model builder is injected with fakes, so no
 * adapter/HTTP construction runs; member keys, metadata, strategy ordering
 * and the aggregate capabilities are the core [GroupPool]'s own semantics.
 */
class ModelPoolBuildingTest {

    private class FakeModel(
        override val name: String,
        toolCalls: Boolean = true,
        vision: Boolean = false,
        contextTokens: Int = 64_000,
    ) : ChatModel {
        override val capabilities = Capabilities(
            toolCalls = toolCalls, vision = vision, contextTokens = contextTokens, reasoning = false,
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
        provider("Second", "beta-1"),
    )

    private val fakeBuild: (RolePick) -> ChatModel = { pick ->
        FakeModel(pick.model, vision = pick.model == "beta-1")
    }

    private val group = ModelGroup(
        id = "pool-test-failover",
        name = "Team",
        members = listOf(
            GroupMember(configId = "Second/beta-1", priority = 2, weight = 3, costRank = 1),
            GroupMember(configId = "alpha-1", priority = 1, weight = 1, reasoningEffort = "high"),
            GroupMember(configId = "ghost", priority = 0),
        ),
    )

    @Test
    fun poolMembersCarryKeysMetadataAndProviderNames() {
        val pool: GroupPool = ProviderModelFactory.buildGroupPool(
            group, providers, stickyKey = "pool-test-failover/conv-1", buildModel = fakeBuild,
        )!!
        assertEquals("Team", pool.groupName)
        assertEquals("Team", pool.name)
        // Ghost member skipped; priority order: alpha-1 (1) before beta-1 (2).
        assertEquals(
            listOf(MemberKey("MainCow", "alpha-1"), MemberKey("Second", "beta-1")),
            pool.members.map { it.key },
        )
        assertEquals(listOf(1, 2), pool.members.map { it.priority })
        assertEquals(listOf(1, 3), pool.members.map { it.weight })
        assertEquals(listOf(null, 1), pool.members.map { it.costRank })
        assertEquals(listOf("MainCow", "Second"), pool.members.map { it.providerName })
        assertEquals("MainCow · alpha-1", pool.members[0].label)
        // Failover ordering for a tools need: lowest priority first, rest after.
        val ordered = pool.ordered(ModelNeed(toolCalls = true))
        assertEquals(MemberKey("MainCow", "alpha-1"), ordered.first().key)
        assertEquals(2, ordered.size)
    }

    @Test
    fun poolCapabilitiesFollowCoreAggregation() {
        val pool = ProviderModelFactory.buildGroupPool(group, providers, null, buildModel = fakeBuild)!!
        // Both members tool-capable; vision follows the top-priority member
        // (alpha-1, no vision) even though beta-1 sees images.
        assertTrue(pool.capabilities.toolCalls)
        assertFalse(pool.capabilities.vision)
        assertEquals(64_000, pool.capabilities.contextTokens)
    }

    @Test
    fun poolIsNullWhenNothingBuilds() {
        assertNull(ProviderModelFactory.buildGroupPool(group, emptyList<RolePick>(), null, buildModel = fakeBuild))
        assertNull(
            ProviderModelFactory.buildGroupPool(group, providers, null, buildModel = { error("boom") }),
        )
        val ghostOnly = ModelGroup(id = "pool-test-ghost", name = "G", members = listOf(GroupMember("ghost")))
        assertNull(ProviderModelFactory.buildGroupPool(ghostOnly, providers, null, buildModel = fakeBuild))
    }

    @Test
    fun weightedPoolPicksHeaviestMemberFirstOnFreshWeights() {
        // Unique group id: weighted rotation state is per group id and
        // process-wide in the factory, so a fresh id starts at zero.
        val weighted = ModelGroup(
            id = "pool-test-weighted-fresh",
            name = "Weighted",
            strategy = GroupStrategy.Weighted,
            sticky = false,
            members = listOf(
                GroupMember(configId = "alpha-1", priority = 0, weight = 1),
                GroupMember(configId = "beta-1", priority = 1, weight = 3),
            ),
        )
        val pool = ProviderModelFactory.buildGroupPool(weighted, providers, null, buildModel = fakeBuild)!!
        val ordered = pool.ordered(ModelNeed())
        assertEquals(MemberKey("Second", "beta-1"), ordered.first().key)
        assertEquals(2, ordered.size)
    }

    @Test
    fun poolBuiltFromPicksKeepsSortedOrderAndEfforts() {
        val picks = RoleChoices.resolveGroup(group, providers, roleEffort = "medium")
        val seenEfforts = mutableListOf<String?>()
        val pool = ProviderModelFactory.buildGroupPool(group, picks, null) { pick ->
            seenEfforts += pick.reasoningEffort
            fakeBuild(pick)
        }!!
        assertEquals(listOf("high", "medium"), seenEfforts)
        assertEquals(listOf("alpha-1", "beta-1"), pool.members.map { it.key.model })
    }
}
