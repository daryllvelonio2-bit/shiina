package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPoolKeysTest {

    @Test
    fun withAddedAppendsTrimmedNewKey() {
        assertEquals(
            listOf("sk-one", "sk-two"),
            KeyPoolKeys.withAdded(listOf("sk-one"), " sk-two "),
        )
    }

    @Test
    fun withAddedIgnoresBlankAndDuplicateKeys() {
        val pool = listOf("sk-one")
        assertEquals(pool, KeyPoolKeys.withAdded(pool, "  "))
        assertEquals(pool, KeyPoolKeys.withAdded(pool, "sk-one"))
    }

    @Test
    fun withRemovedDropsTheKeyAndPrimaryOfPromotesTheNext() {
        val next = KeyPoolKeys.withRemoved(listOf("sk-one", "sk-two", "sk-three"), "sk-one")
        assertEquals(listOf("sk-two", "sk-three"), next)
        assertEquals("sk-two", KeyPoolKeys.primaryOf(next))
    }

    @Test
    fun withRemovedAbsentKeyLeavesPoolAndPrimaryUnchanged() {
        val pool = listOf("sk-one", "sk-two")
        assertEquals(pool, KeyPoolKeys.withRemoved(pool, "sk-missing"))
        assertEquals("sk-one", KeyPoolKeys.primaryOf(pool))
    }

    @Test
    fun removingEveryKeyLeavesBlankPrimary() {
        val emptied = KeyPoolKeys.withRemoved(listOf("sk-one"), "sk-one")
        assertTrue(emptied.isEmpty())
        assertEquals("", KeyPoolKeys.primaryOf(emptied))
    }

    @Test
    fun ofReadsTheSavedPoolAsRotationSeesIt() {
        val provider = StoredProvider(
            name = "Pooled",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-one, sk-two",
            models = emptyList(),
            apiKeys = listOf("sk-one", "sk-two", "sk-three"),
        )
        assertEquals(listOf("sk-one", "sk-two", "sk-three"), KeyPoolKeys.of(provider))
    }
}
