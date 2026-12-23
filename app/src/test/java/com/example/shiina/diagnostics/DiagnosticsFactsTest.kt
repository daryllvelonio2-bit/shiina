package com.example.shiina.diagnostics

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * #87 dedupe: the one [formatDiagTime] and the one counts source.
 * Without `bind(context)` both rings stay in-memory only (documented
 * contract), so these run Context-free like [DiagLogTest].
 */
class DiagnosticsFactsTest {

    @Before
    fun clearRings() {
        DiagLog.clear()
        AgentScreenLog.clear()
    }

    @After
    fun clearRingsAfter() {
        DiagLog.clear()
        AgentScreenLog.clear()
    }

    @Test
    fun formatDiagTimeUnknownLabels() {
        assertEquals("unknown time", formatDiagTime(0L))
        assertEquals("unknown time", formatDiagTime(-1L))
        assertEquals("unknown", formatDiagTime(0L, unknownLabel = "unknown"))
    }

    @Test
    fun countsAreFullStoredSizesNotTheDisplayWindow() {
        repeat(60) { i -> DiagLog.recordAt(atMs = i.toLong(), event = "diagtest-count-$i", detail = "") }
        repeat(3) { AgentScreenLog.record("diagtest-screen-$it") }
        val (diag, screen) = DiagnosticsFacts.counts()
        assertEquals(60, diag)
        assertEquals(3, screen)
        // The sheet shows at most RECENT_LIMIT; the count never does.
        assertTrue(diag > DiagLog.recent(50).size)
    }

    @Test
    fun countsTrackClearOfBothRings() {
        DiagLog.recordAt(atMs = 1L, event = "diagtest-x", detail = "")
        AgentScreenLog.record("diagtest-y")
        DiagLog.clear()
        AgentScreenLog.clear()
        assertEquals(0 to 0, DiagnosticsFacts.counts())
    }
}
