package com.example.shiina.memory

import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.learn.memory.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure helpers behind IMP-103 in MemoryScreen: the
 * FTS5 search scope selection, hit folder/line/category rendering, and
 * the auto-save toggle default. The Composables and the
 * SharedPreferences write themselves need Android; everything decided
 * here is plain logic so it runs without a device.
 */
class MemoryScreenImp103Test {

    private fun hit(
        category: String = "fact",
        folder: String = "",
        subject: String = "user",
        predicate: String = "travel",
        obj: String = "Kyoto in spring",
        scope: RecordScope = RecordScope.Session("s1"),
    ) = SearchHit(
        id = "user.travel", scope = scope, subject = subject, predicate = predicate,
        obj = obj, category = category, confidence = 1.0, pinned = false,
        updatedAt = 100L, rank = -1.0, snippet = "Kyoto in spring", folder = folder,
    )

    @Test
    fun searchScopesSpanGlobalAndSessionsWhenUnfiltered() {
        assertEquals(
            listOf(RecordScope.Global, RecordScope.Session("s1"), RecordScope.Session("s2")),
            memorySearchScopes(null, listOf("s1", "s2")),
        )
    }

    @Test
    fun searchScopesNarrowToTheSelectedScope() {
        assertEquals(
            listOf(RecordScope.Session("s2")),
            memorySearchScopes(RecordScope.Session("s2"), listOf("s1", "s2")),
        )
        assertEquals(
            listOf(RecordScope.Global),
            memorySearchScopes(RecordScope.Global, listOf("s1", "s2")),
        )
    }

    @Test
    fun folderLabelShowsPathOrRoot() {
        assertEquals("trips/japan", memoryHitFolderLabel("trips/japan"))
        assertEquals("trips", memoryHitFolderLabel("/trips/"))
        assertEquals("Root", memoryHitFolderLabel(""))
        assertEquals("Root", memoryHitFolderLabel("  "))
    }

    @Test
    fun hitLineNamesSubjectPredicateAndValue() {
        assertEquals("user.travel = Kyoto in spring", memoryHitLine(hit()))
        assertEquals("user.travel", memoryHitLine(hit(obj = "")))
    }

    @Test
    fun hitCategoryMapsOntoTheMemoriesTabCategories() {
        assertEquals(MemoryCategory.AboutYou, memoryHitCategory(hit(category = "fact")))
        assertEquals(MemoryCategory.Preferences, memoryHitCategory(hit(category = "user_profile")))
        assertEquals(MemoryCategory.Preferences, memoryHitCategory(hit(category = "preference")))
        assertEquals(MemoryCategory.HowTos, memoryHitCategory(hit(category = "procedure")))
        assertEquals(MemoryCategory.AboutYou, memoryHitCategory(hit(category = "unknown")))
    }

    @Test
    fun autoSaveDefaultsOnUntilExplicitlyTurnedOff() {
        // Unset (null) keeps today's park-on-timeout behavior.
        assertTrue(memoryAutoSaveEnabled(null))
        assertTrue(memoryAutoSaveEnabled(true))
        assertFalse(memoryAutoSaveEnabled(false))
    }
}
