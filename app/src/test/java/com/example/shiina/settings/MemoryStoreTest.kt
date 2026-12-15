package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure helpers behind MemoryStore. The SharedPreferences
 * halves need Android, but the JSON codec and the display helpers are pure and
 * covered here (same split as ProviderStoreTest).
 */
class MemoryStoreTest {

    private fun item(id: String, text: String, kind: String = "note", createdAt: Long = 0L) =
        MemoryItem(id, text, kind, createdAt)

    @Test
    fun jsonRoundTripPreservesAllFields() {
        val items = listOf(
            item("a", "Remember the milk", "note", 10L),
            item("b", "Paris is in France", "fact", 20L),
            item("c", "Kotlin coroutines", "skill", 30L),
        )

        assertEquals(items, parseMemory(toJson(items)))
    }

    @Test
    fun toJsonOfEmptyListIsEmptyArray() {
        assertEquals("[]", toJson(emptyList()))
        assertTrue(parseMemory(toJson(emptyList())).isEmpty())
    }

    @Test
    fun fromJsonReturnsEmptyForNullOrGarbage() {
        assertTrue(parseMemory(null).isEmpty())
        assertTrue(parseMemory("").isEmpty())
        assertTrue(parseMemory("   ").isEmpty())
        assertTrue(parseMemory("not json").isEmpty())
        assertTrue(parseMemory("{bad json").isEmpty())
    }

    @Test
    fun fromJsonSkipsMalformedEntries() {
        val raw = """
            [
              {"id":"ok","text":"Good entry","kind":"fact","createdAt":5},
              {"id":"","text":"Blank id"},
              {"id":"no-text","text":""},
              {"id":"no-kind"},
              "not an object",
              7
            ]
        """.trimIndent()

        val parsed = parseMemory(raw)
        assertEquals(1, parsed.size)
        assertEquals(item("ok", "Good entry", "fact", 5L), parsed.first())
    }

    @Test
    fun fromJsonDefaultsMissingKindAndTimestamp() {
        val parsed = parseMemory("""[{"id":"x","text":"Bare entry"}]""")

        assertEquals(listOf(item("x", "Bare entry", "note", 0L)), parsed)
    }

    @Test
    fun countLabelUsesCorrectPluralization() {
        assertEquals("0 items", countLabel(0))
        assertEquals("1 item", countLabel(1))
        assertEquals("12 items", countLabel(12))
    }

    @Test
    fun snippetLeavesShortTextUntouched() {
        assertEquals("short text", snippet("short text"))
    }

    @Test
    fun snippetTruncatesOnWordBoundary() {
        assertEquals("The quick brown fox…", snippet("The quick brown fox jumps over the lazy dog", 20))
    }

    @Test
    fun snippetFallsBackToHardCutWithoutSpaces() {
        assertEquals("abcdefghij…", snippet("abcdefghijklmnop", 10))
    }

    @Test
    fun kindLabelMapsKnownKindsAndCapitalizesUnknown() {
        assertEquals("Note", kindLabel("note"))
        assertEquals("Fact", kindLabel("fact"))
        assertEquals("Skill", kindLabel("skill"))
        assertEquals("Quote", kindLabel("quote"))
        assertEquals("Note", kindLabel("NOTE"))
    }
}
