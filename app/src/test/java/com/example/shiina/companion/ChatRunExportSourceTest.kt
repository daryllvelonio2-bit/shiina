package com.example.shiina.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM tests for the pure run-id resolver of [ChatRunExportSource] (P203):
 * exactly-one (redacted goal, start-window) match wins; zero, ambiguous,
 * goal-mismatched or out-of-window candidates resolve to null so the
 * caller falls back to a partial record instead of guessing a neighbour.
 */
class ChatRunExportSourceTest {

    private val at = 1_700_000_000_000L

    @Test
    fun uniqueMatchResolves() {
        val candidates = listOf(
            RunCandidate("shiina-aaa", "other goal", at),
            RunCandidate("shiina-bbb", "the goal", at + 5_000),
        )
        assertEquals(
            "shiina-bbb",
            ChatRunExportSource.resolveUniqueRunId(candidates, "the goal", at),
        )
    }

    @Test
    fun noMatchResolvesNull() {
        assertNull(ChatRunExportSource.resolveUniqueRunId(emptyList(), "the goal", at))
        assertNull(
            ChatRunExportSource.resolveUniqueRunId(
                listOf(RunCandidate("shiina-aaa", "different", at)), "the goal", at,
            ),
        )
    }

    @Test
    fun ambiguousMatchResolvesNull() {
        val candidates = listOf(
            RunCandidate("shiina-aaa", "the goal", at),
            RunCandidate("shiina-bbb", "the goal", at + 1_000),
        )
        assertNull(ChatRunExportSource.resolveUniqueRunId(candidates, "the goal", at))
    }

    @Test
    fun windowEdgeIsInclusive() {
        val edge = ChatRunExportSource.MATCH_WINDOW_MS
        assertEquals(
            "shiina-edge",
            ChatRunExportSource.resolveUniqueRunId(
                listOf(RunCandidate("shiina-edge", "g", at + edge)), "g", at,
            ),
        )
        assertNull(
            ChatRunExportSource.resolveUniqueRunId(
                listOf(RunCandidate("shiina-edge", "g", at + edge + 1)), "g", at,
            ),
        )
    }
}
