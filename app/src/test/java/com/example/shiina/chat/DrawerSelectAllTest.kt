package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-082: the bulk bar's "Select all" ticks exactly the rows on the
 * visible surface — archived rows in the archived view, search hits
 * while searching, otherwise every non-archived session. Pure rules,
 * pinned here without a device (the helper lives in ChatDrawer.kt).
 */
class DrawerSelectAllTest {

    private val sections = listOf(
        "a" to "Running",
        "b" to "Pinned",
        "c" to "Archived",
        "d" to "Recent",
    )

    @Test
    fun flatSurfaceTicksEveryNonArchivedSession() {
        val ids = visibleSelectAllIds(
            archivedView = false, query = "", sessionSections = sections, searchHitIds = listOf("x"),
        )
        assertEquals(setOf("a", "b", "d"), ids)
    }

    @Test
    fun archivedSurfaceTicksOnlyArchivedRows() {
        val ids = visibleSelectAllIds(
            archivedView = true, query = "", sessionSections = sections, searchHitIds = listOf("x"),
        )
        assertEquals(setOf("c"), ids)
    }

    @Test
    fun searchSurfaceTicksOnlyHits() {
        val ids = visibleSelectAllIds(
            archivedView = false, query = "needle", sessionSections = sections, searchHitIds = listOf("b", "d"),
        )
        assertEquals(setOf("b", "d"), ids)
    }

    @Test
    fun emptySurfaceTicksNothing() {
        val ids = visibleSelectAllIds(
            archivedView = false, query = "", sessionSections = emptyList(), searchHitIds = emptyList(),
        )
        assertTrue(ids.isEmpty())
    }
}
