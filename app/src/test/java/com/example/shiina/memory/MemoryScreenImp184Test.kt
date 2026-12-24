package com.example.shiina.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure IMP-184 helpers in MemoryScreen: the
 * Memories-tab conflict banner subtitle and the Inbox
 * auto-consolidation outcome line. The banner row and the
 * ConflictCard Composables need Android; everything decided here
 * is plain logic so it runs without a device.
 */
class MemoryScreenImp184Test {

    @Test fun bannerSubtitleHidesAtZero() {
        assertNull(memoryConflictBannerSubtitle(0))
        assertNull(memoryAutoConsolidatedSubtitle(0))
    }

    @Test fun bannerSubtitleSingularAndPlural() {
        assertEquals(
            "1 conflicting fact needs a decision in the Inbox tab",
            memoryConflictBannerSubtitle(1),
        )
        assertEquals(
            "3 conflicting facts need a decision in the Inbox tab",
            memoryConflictBannerSubtitle(3),
        )
    }

    @Test fun autoConsolidatedSubtitleReportsCount() {
        assertEquals(
            "Merged 2 near-duplicate(s) automatically.",
            memoryAutoConsolidatedSubtitle(2),
        )
        assertTrue(memoryAutoConsolidatedSubtitle(1)!!.contains("Merged 1"))
    }
}
