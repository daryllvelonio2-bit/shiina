package com.example.shiina.chat

import com.example.shiina.core.safety.verify.AnswerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the pure P62 source-row label/excerpt helpers. */
class SourceScreenTest {

    private fun source(
        place: String? = null,
        title: String? = null,
        kind: String = "screen",
        step: Int = 2,
        mediaIds: List<Int> = emptyList(),
    ) = AnswerSource(obsId = 1, kind = kind, place = place, title = title, step = step, mediaIds = mediaIds)

    @Test
    fun titleLineJoinsPlaceAndTitle() {
        assertEquals("Website example.com · Home", sourceTitleLine(source(place = "Website example.com", title = "Home")))
        assertEquals("com.example.app", sourceTitleLine(source(place = "com.example.app")))
        assertEquals("Home", sourceTitleLine(source(title = "Home")))
    }

    @Test
    fun titleLineFallsBackToKind() {
        assertEquals("web", sourceTitleLine(source(kind = "web")))
    }

    @Test
    fun stepLineListsScreenshotIdsOnlyWhenHeld() {
        assertEquals("Step 2", sourceStepLine(source()))
        assertEquals("Step 3 · screenshot 11, 12", sourceStepLine(source(step = 3, mediaIds = listOf(11, 12))))
    }

    @Test
    fun excerptTrimsAndRejectsBlank() {
        assertEquals("hello transcript", sourceExcerptText("  hello transcript \n"))
        assertNull(sourceExcerptText(null))
        assertNull(sourceExcerptText("   "))
    }

    @Test
    fun excerptTruncatesOverLongTranscripts() {
        val long = "a".repeat(SOURCE_EXCERPT_MAX_CHARS + 50)
        val shown = sourceExcerptText(long)!!
        assertTrue(shown.endsWith("…"))
        assertEquals(SOURCE_EXCERPT_MAX_CHARS + 1, shown.length)
    }
}
