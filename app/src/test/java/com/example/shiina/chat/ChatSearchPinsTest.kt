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
}
