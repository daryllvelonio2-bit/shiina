package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * App-side shim tests (M22): the splitter itself is pinned in core
 * (`core/voice/SpeechSplitTest`); here only the app helper that trims and
 * drops blank read-aloud segments is checked.
 */
class SpeechSplitTest {

    @Test
    fun readAloudSegmentsDropBlankPieces() {
        assertEquals(emptyList<String>(), readAloudSegments(""))
        assertEquals(emptyList<String>(), readAloudSegments("   \n  "))
        assertEquals(listOf("Hello there"), readAloudSegments("Hello there"))
        // Blank padding around a segment never reaches a model.
        val segments = readAloudSegments("First part.\n\n" + "x".repeat(500))
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it == it.trim() && it.isNotEmpty() })
    }
}
