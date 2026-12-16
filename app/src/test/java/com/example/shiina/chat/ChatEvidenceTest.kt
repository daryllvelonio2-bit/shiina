package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM tests for the pure P70 evidence helpers (no Android needed):
 * the sources-event label and the pre-sources "evidence:" answer split.
 */
class ChatEvidenceTest {

    @Test
    fun sourceLabelOmitsUnknownSegments() {
        assertEquals("Sources", sourceLabel(null as EvidenceSource?))
        assertEquals("Sources", sourceLabel(EvidenceSource(null, emptyList())))
        assertEquals("Sources · 12306", sourceLabel(EvidenceSource("12306", emptyList())))
        assertEquals(
            "Sources · 12306 · 2 screenshots",
            sourceLabel(EvidenceSource("12306", listOf(7, 9))),
        )
        assertEquals(
            "Sources · 1 screenshot",
            sourceLabel(EvidenceSource(null, listOf(3))),
        )
    }

    @Test
    fun splitEvidenceTakesTailAfterLabel() {
        val (main, evidence) = splitEvidence("Done.\nevidence: opened the settings page")
        assertEquals("Done.", main)
        assertEquals("opened the settings page", evidence)
    }

    @Test
    fun splitEvidenceLeavesPlainAnswerWhole() {
        val (main, evidence) = splitEvidence("Just an answer, no tail.")
        assertEquals("Just an answer, no tail.", main)
        assertNull(evidence)
    }

    @Test
    fun evidenceSourcePrefersSourcesEvent() {
        val events = listOf(
            com.example.shiina.core.run.record.RunEvent.Media(atMs = 1, mediaId = 5, step = 2, place = null),
            com.example.shiina.core.run.record.RunEvent.Sources(
                atMs = 2,
                items = listOf(
                    com.example.shiina.core.safety.verify.AnswerSource(
                        obsId = 1, kind = "screen", place = "Website example.com", title = "Home",
                        step = 3, mediaIds = listOf(11),
                    ),
                ),
            ),
        )
        val ev = evidenceSource(events)
        assertEquals("example.com", ev?.place)
        assertEquals(listOf(11), ev?.screenshots)
        assertEquals(listOf("Step 3 · example.com · Home"), ev?.items)
    }

    @Test
    fun evidenceSourceFallsBackToLastMediaStep() {
        val events = listOf(
            com.example.shiina.core.run.record.RunEvent.Media(atMs = 1, mediaId = 4, step = 1, place = "com.android.settings"),
            com.example.shiina.core.run.record.RunEvent.Media(atMs = 2, mediaId = 6, step = 2, place = null),
            com.example.shiina.core.run.record.RunEvent.Media(atMs = 3, mediaId = 7, step = 2, place = null),
        )
        val ev = evidenceSource(events)
        assertEquals("com.android.settings", ev?.place)
        assertEquals(listOf(6, 7), ev?.screenshots)
    }

    @Test
    fun evidenceSourceNullWithoutEvents() {
        assertNull(evidenceSource(emptyList()))
    }
}
