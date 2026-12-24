package com.example.shiina.diagnostics

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the Context-free ring contract of [DiagLog] (P234), plus the
 * M32 single-logger entry points ([DiagLog.warn] / [DiagLog.error]).
 *
 * Without `bind(context)` nothing touches disk: entries recorded before
 * binding stay in the ring (the documented merge contract), blank events
 * drop, details cap, the ring caps at [DiagLog.MAX_ENTRIES] dropping the
 * oldest, and [DiagLog.recent] is newest-first. The ring is process-wide
 * singleton state, so each test clears first and uses its own event prefix.
 *
 * The bound/persisted path (file merge on first load, crash survival) needs
 * a Context and is harness-only — see .verify/eval-harness.md.
 */
class DiagLogTest {

    @org.junit.Before
    fun clearRing() = DiagLog.clear()

    @org.junit.After
    fun clearRingAfter() = DiagLog.clear()

    @Test
    fun recordAndRecentAreNewestFirstWithExplicitTimestamps() {
        DiagLog.recordAt(atMs = 100L, event = "diagtest-boot", detail = "first")
        DiagLog.recordAt(atMs = 200L, event = "diagtest-bind", detail = "second")
        val recent = DiagLog.recent(10)
        assertEquals(listOf("diagtest-bind", "diagtest-boot"), recent.map { it.event })
        assertEquals(listOf(200L, 100L), recent.map { it.atMs })
        assertEquals(2, DiagLog.size())
    }

    @Test
    fun blankEventsAreDroppedAndEventsAreTrimmed() {
        DiagLog.recordAt(atMs = 1L, event = "   ", detail = "nowhere")
        DiagLog.recordAt(atMs = 2L, event = "  diagtest-trimmed  ", detail = "")
        assertEquals(1, DiagLog.size())
        assertEquals("diagtest-trimmed", DiagLog.recent(1).single().event)
    }

    @Test
    fun recentHonoursTheWindowAndNonPositiveRequests() {
        repeat(5) { i -> DiagLog.recordAt(atMs = i.toLong(), event = "diagtest-$i", detail = "") }
        assertEquals(listOf("diagtest-4", "diagtest-3"), DiagLog.recent(2).map { it.event })
        assertTrue(DiagLog.recent(0).isEmpty())
        assertTrue(DiagLog.recent(-3).isEmpty())
        assertEquals(5, DiagLog.recent(100).size)
    }

    @Test
    fun detailIsCappedAtMaxDetailChars() {
        DiagLog.recordAt(atMs = 1L, event = "diagtest-long", detail = "x".repeat(10_000))
        assertEquals(DiagLog.MAX_DETAIL_CHARS, DiagLog.recent(1).single().detail.length)
    }

    @Test
    fun ringDropsTheOldestPastCapacity() {
        repeat(DiagLog.MAX_ENTRIES + 25) { i ->
            DiagLog.recordAt(atMs = i.toLong(), event = "diagtest-fill-$i", detail = "")
        }
        assertEquals(DiagLog.MAX_ENTRIES, DiagLog.size())
        val events = DiagLog.recent(DiagLog.MAX_ENTRIES).map { it.event }
        assertEquals("diagtest-fill-224", events.first())
        assertEquals("diagtest-fill-25", events.last())
        assertFalse(events.contains("diagtest-fill-24"))
    }

    @Test
    fun clearEmptiesRingAndExport() {
        DiagLog.recordAt(atMs = 1L, event = "diagtest-x", detail = "y")
        DiagLog.clear()
        assertEquals(0, DiagLog.size())
        assertTrue(DiagLog.recent(5).isEmpty())
        assertEquals("[]", DiagLog.exportText())
    }

    @Test
    fun exportTextIsOldestFirstJsonArray() {
        DiagLog.recordAt(atMs = 10L, event = "diagtest-a", detail = "one")
        DiagLog.recordAt(atMs = 20L, event = "diagtest-b", detail = "two")
        val arr = JSONArray(DiagLog.exportText())
        assertEquals(2, arr.length())
        assertEquals("diagtest-a", arr.getJSONObject(0).getString("event"))
        assertEquals(10L, arr.getJSONObject(0).getLong("atMs"))
        assertEquals("two", arr.getJSONObject(1).getString("detail"))
    }

    @Test
    fun crashGuardReportsNotInstalledBeforeAnyInstall() {
        // No test in this JVM suite installs the guard (installing changes
        // the process-wide default handler and binds a Context); the
        // shipped initial state is simply "not installed".
        assertFalse(CrashGuard.isInstalled())
    }

    @Test
    fun warnAndErrorLandInTheRingWithTagAndThrowable() {
        DiagLog.warn("diagtest-tag", "plain warning")
        DiagLog.error("diagtest-tag", "failed thing", IllegalStateException("boom"))
        val recent = DiagLog.recent(10)
        assertEquals(2, recent.size)
        // Newest first: the error, then the warning.
        assertEquals("error:diagtest-tag", recent[0].event)
        assertEquals("failed thing (IllegalStateException: boom)", recent[0].detail)
        assertEquals("warn:diagtest-tag", recent[1].event)
        assertEquals("plain warning", recent[1].detail)
    }

    @Test
    fun warnAppendsThrowableTypeAndMissingMessage() {
        DiagLog.warn("diagtest-tag", "no message here", IllegalStateException())
        val entry = DiagLog.recent(1).single()
        assertEquals("warn:diagtest-tag", entry.event)
        assertEquals("no message here (IllegalStateException: no message)", entry.detail)
    }
}
