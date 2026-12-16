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

    /** Identity cipher: round-trips bytes so the sealed envelope format is exercised without a keystore. */
    private val identityCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
    }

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
    fun sealedRoundTripPreservesTextWithoutPlaintextField() {
        val items = listOf(
            item("a", "Remember the milk", "note", 10L),
            item("b", "Paris is in France", "fact", 20L),
        )
        val raw = toJson(items, identityCipher)
        assertEquals("sealed doc must not carry the plaintext text field", false, raw.contains("\"text\""))
        assertEquals(true, raw.contains("textSealed"))
        assertEquals(items, parseMemory(raw, identityCipher))
    }

    @Test
    fun legacyPlaintextStillReadsUnderCipher() {
        val items = listOf(item("a", "Remember the milk", "note", 10L))
        // A pre-P236 plaintext document still opens under a cipher (migration source).
        assertEquals(items, parseMemory(toJson(items), identityCipher))
        assertTrue(parseMemory("not json", identityCipher).isEmpty())
        assertTrue(parseMemory(null, identityCipher).isEmpty())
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
