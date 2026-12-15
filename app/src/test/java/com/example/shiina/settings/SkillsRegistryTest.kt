package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure helpers on [SkillsRegistry]. The SharedPreferences
 * halves need Android, but the JSON codec and display helpers are pure and
 * covered here (same split as ProviderStoreTest / MemoryStoreTest).
 */
class SkillsRegistryTest {

    private fun skill(
        name: String,
        description: String = "",
        enabled: Boolean = true,
        pendingReview: Boolean = false,
    ) = SkillEntry(name, description, enabled, pendingReview)

    @Test
    fun jsonRoundTripPreservesAllFields() {
        val skills = listOf(
            skill("deep-research", "Searches the web", pendingReview = true),
            skill("notes", "Local notes", enabled = false),
        )

        assertEquals(skills, SkillsRegistry.fromJson(SkillsRegistry.toJson(skills)))
    }

    @Test
    fun toJsonOfEmptyListIsEmptyArray() {
        assertEquals("[]", SkillsRegistry.toJson(emptyList()))
        assertTrue(SkillsRegistry.fromJson(SkillsRegistry.toJson(emptyList())).isEmpty())
    }

    @Test
    fun fromJsonReturnsEmptyForNullOrGarbage() {
        assertTrue(SkillsRegistry.fromJson(null).isEmpty())
        assertTrue(SkillsRegistry.fromJson("").isEmpty())
        assertTrue(SkillsRegistry.fromJson("   ").isEmpty())
        assertTrue(SkillsRegistry.fromJson("not json").isEmpty())
        assertTrue(SkillsRegistry.fromJson("{bad json").isEmpty())
    }

    @Test
    fun fromJsonSkipsMalformedEntries() {
        val raw = """
            [
              {"name":"ok","description":"Good","enabled":false,"pendingReview":true},
              {"name":"","description":"Blank name"},
              "not an object",
              7
            ]
        """.trimIndent()

        val parsed = SkillsRegistry.fromJson(raw)
        assertEquals(1, parsed.size)
        assertEquals(skill("ok", "Good", false, true), parsed.first())
    }

    @Test
    fun fromJsonDefaultsMissingFields() {
        val parsed = SkillsRegistry.fromJson("""[{"name":"Bare"}]""")

        assertEquals(listOf(skill("Bare")), parsed)
    }

    @Test
    fun reviewLabelUsesCorrectPluralization() {
        assertEquals("0 to review", SkillsRegistry.reviewLabel(0))
        assertEquals("1 to review", SkillsRegistry.reviewLabel(1))
        assertEquals("5 to review", SkillsRegistry.reviewLabel(5))
    }

    @Test
    fun displayNameStripsMarkdownExtensionAndReplacesHyphens() {
        assertEquals("deep research", SkillsRegistry.displayName("deep-research.md"))
        assertEquals("DEEP RESEARCH", SkillsRegistry.displayName("DEEP-RESEARCH.MD"))
        assertEquals("plain", SkillsRegistry.displayName("plain"))
        assertEquals("two  words", SkillsRegistry.displayName("two--words"))
    }
}
