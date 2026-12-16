package com.example.shiina.settings

import com.example.shiina.core.model.GroupMember
import com.example.shiina.core.model.GroupStrategy
import com.example.shiina.core.model.ModelGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of P39 group storage: JSON round-trip,
 * member-key reconciliation form, and defensive parsing defaults.
 */
class ModelGroupStoreTest {

    private val weighted = ModelGroup(
        id = "g1",
        name = "Team",
        strategy = GroupStrategy.Weighted,
        members = listOf(
            GroupMember(configId = "MainCow/alpha-1", priority = 0, weight = 3, reasoningEffort = "high", costRank = 2),
            GroupMember(configId = "Second/beta-1", priority = 1, enabled = false),
        ),
        sticky = false,
        raceReadOnly = true,
    )

    @Test
    fun jsonRoundTripPreservesGroupAndMembers() {
        assertEquals(listOf(weighted), groupsFromJson(groupsToJson(listOf(weighted))))
    }

    @Test
    fun parsingIsDefensive() {
        assertTrue(groupsFromJson(null).isEmpty())
        assertTrue(groupsFromJson("not json").isEmpty())
        val raw = """[{"id":"g","name":"N","strategy":"bogus","members":[{"configId":"P/m"}]},{"name":"no-id"}]"""
        val parsed = groupsFromJson(raw)
        assertEquals(1, parsed.size)
        assertEquals(GroupStrategy.Failover, parsed.single().strategy)
        assertEquals("P/m", parsed.single().members.single().configId)
        assertEquals(1, parsed.single().members.single().weight)
        assertNull(parsed.single().members.single().costRank)
        assertTrue(parsed.single().sticky)
    }

    @Test
    fun groupFromPicksUsesMemberKeyFormInOrder() {
        val mainCow = StoredProvider(name = "MainCow", baseUrl = "https://example.invalid", apiKey = "k", models = listOf("alpha-1"))
        val second = StoredProvider(name = "Second", baseUrl = "https://example.invalid", apiKey = "k", models = listOf("beta-1"))
        val group = ModelGroupStore.groupFromPicks("g", "Team", listOf(mainCow to "alpha-1", second to "beta-1"))
        assertEquals(listOf("MainCow/alpha-1", "Second/beta-1"), group.members.map { it.configId })
        assertEquals(listOf(0, 1), group.members.map { it.priority })
        assertEquals(GroupStrategy.Failover, group.strategy)
        assertEquals("MainCow/alpha-1", ModelGroupStore.memberKeyOf(mainCow, "alpha-1"))
        assertTrue(group.sticky)
    }
}
