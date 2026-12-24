package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-164 pure search/pin helper tests: match finding is case-insensitive,
 * pinned messages stay visible, and navigation wraps around.
 */
class ChatSearchPinsTest {

    private val texts = listOf("Hello world", "another HELLO here", "nope", "hello again")

    @Test
    fun findMatchesIsCaseInsensitive() {
        assertEquals(listOf(0, 1, 3), ChatPins.findMatches(texts, "hello"))
        assertEquals(listOf(0, 1, 3), ChatPins.findMatches(texts, "HELLO"))
        assertEquals(emptyList<Int>(), ChatPins.findMatches(texts, "missing"))
        assertEquals(emptyList<Int>(), ChatPins.findMatches(texts, ""))
        assertEquals(emptyList<Int>(), ChatPins.findMatches(texts, "   "))
    }

    @Test
    fun pinnedMessageStaysVisible() {
        val visible = ChatPins.visibleIndices(texts, "hello", pinnedIds = setOf(2))
        assertTrue(2 in visible)
        assertEquals(listOf(0, 1, 2, 3), visible)
        // Blank query shows everything.
        assertEquals(listOf(0, 1, 2, 3), ChatPins.visibleIndices(texts, "", emptySet()))
    }

    @Test
    fun nextAndPrevWrapAround() {
        val matches = listOf(0, 1, 3)
        assertEquals(1, ChatPins.nextMatch(matches, current = 0))
        assertEquals(0, ChatPins.nextMatch(matches, current = 3))
        assertEquals(3, ChatPins.prevMatch(matches, current = 0))
        assertEquals(0, ChatPins.prevMatch(matches, current = 1))
        assertEquals(-1, ChatPins.nextMatch(emptyList(), 0))
        assertEquals(-1, ChatPins.prevMatch(emptyList(), 0))
    }

    @Test
    fun firstPinnedIndexFindsEarliestPin() {
        val texts = listOf("a", "pinned here", "b", "also pinned")
        assertEquals(1, ChatPins.firstPinnedIndex(texts, setOf(1, 3)))
        assertEquals(-1, ChatPins.firstPinnedIndex(texts, emptySet()))
    }

    @Test
    fun matchingIndicesCountsTextOnlyNotPins() {
        val pairs = listOf("m1" to "hello world", "m2" to "plain", "m3" to "HELLO again")
        // A pinned non-matching row stays visible but must not inflate the count or navigation.
        assertEquals(listOf(0, 2), ChatPins.matchingIndices(pairs, "hello", setOf("m2")))
        assertEquals(emptyList<Int>(), ChatPins.matchingIndices(pairs, "", setOf("m2")))
    }

    @Test
    fun visibilityKeepsPinsWhileFiltering() {
        assertTrue(ChatPins.isVisible("m2", "plain", "hello", setOf("m2")))
        assertTrue(ChatPins.isVisible("m1", "hello", "HELLO", emptySet()))
        assertTrue(!ChatPins.isVisible("m1", "plain", "hello", emptySet()))
        assertTrue(ChatPins.isVisible("m1", "plain", "", emptySet()))
    }

    @Test
    fun pinnedOnlyFilterKeepsOnlyPins() {
        assertTrue(ChatPins.isPinnedVisible("m2", setOf("m2")))
        assertTrue(!ChatPins.isPinnedVisible("m1", setOf("m2")))
        assertTrue(!ChatPins.isPinnedVisible("m1", emptySet()))
    }

    @Test
    fun matchPositionIsOneBased() {
        val matches = listOf(0, 2, 5)
        assertEquals(1, ChatPins.matchPosition(matches, 0))
        assertEquals(2, ChatPins.matchPosition(matches, 2))
        assertEquals(3, ChatPins.matchPosition(matches, 5))
        assertEquals(0, ChatPins.matchPosition(matches, 1))
        assertEquals(0, ChatPins.matchPosition(emptyList(), 0))
    }

    @Test
    fun matchRangesAreCaseInsensitiveAndNonOverlapping() {
        assertEquals(listOf(0..4, 6..10), ChatPins.matchRanges("Hello HELLO", "hello"))
        // Non-overlapping hits tile the string left to right.
        assertEquals(listOf(0..1, 2..3), ChatPins.matchRanges("aaaa", "aa"))
        // Ranges are char offsets into the original text, not row indices.
        assertEquals(listOf(4..8), ChatPins.matchRanges("say Hello now", "hello"))
        // Blank query highlights nothing (not even everywhere).
        assertEquals(emptyList<IntRange>(), ChatPins.matchRanges("hello", ""))
        assertEquals(emptyList<IntRange>(), ChatPins.matchRanges("hello", "   "))
    }

    @Test
    fun blankQueryMatchesNothingNotEveryRow() {
        val pairs = listOf("m1" to "hello", "m2" to "world")
        assertEquals(emptyList<Int>(), ChatPins.matchingIndices(pairs, "", setOf("m1")))
        assertEquals(emptyList<Int>(), ChatPins.matchingIndices(pairs, "  ", emptySet()))
    }

    @Test
    fun fiftyTurnScenarioMatchesAndPins() {
        val pairs = (0 until 50).map { i ->
            "m$i" to if (i % 10 == 0) "needle $i" else "plain $i"
        }
        val matches = ChatPins.matchingIndices(pairs, "needle", setOf("m7"))
        assertEquals(listOf(0, 10, 20, 30, 40), matches)
        // The pinned non-matching turn stays visible without joining navigation.
        assertTrue(ChatPins.isVisible("m7", "plain 7", "needle", setOf("m7")))
    }
}
