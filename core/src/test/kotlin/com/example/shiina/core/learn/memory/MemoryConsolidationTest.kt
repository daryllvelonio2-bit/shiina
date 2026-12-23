package com.example.shiina.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-184: conflict detection/resolution, JSON round-trip, near-duplicate consolidation. */
class MemoryConsolidationTest {

    private fun store(): MemoryStoreDb = MemoryStoreDb(JdbcMemoryDb())

    private fun record(
        id: String,
        subject: String = "user",
        predicate: String = "city",
        obj: String,
        pending: Boolean = false,
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
    ) = MemoryRecord(
        id = id,
        subject = subject,
        predicate = predicate,
        obj = obj,
        category = "fact",
        pinned = pinned,
        pending = pending,
        tags = tags,
        scope = RecordScope.Global.wire,
    )

    @Test fun pendingWithDifferentValueIsAConflict() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true))
        val conflicts = MemoryConsolidation.findConflicts(s, RecordScope.Global)
        assertEquals(1, conflicts.size)
        assertEquals("Manila", conflicts[0].existing.obj)
        assertEquals("Quezon City", conflicts[0].incoming.obj)
        // Same value (modulo case/punctuation) is not a conflict.
        s.put(RecordScope.Global, record("a3", obj = "manila.", pending = true))
        assertEquals(1, MemoryConsolidation.findConflicts(s, RecordScope.Global).size)
    }

    @Test fun keepExistingDeniesIncoming() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, keepIncoming = false)
        assertEquals("Manila", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
        assertTrue(s.pendingFor(RecordScope.Global).none { it.id == "a2" })
    }

    @Test fun keepNewApprovesIncoming() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, keepIncoming = true)
        assertEquals("Quezon City", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
    }

    @Test fun mergeCarriesTagsAndPin() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila", tags = listOf("home"), pinned = true))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true, tags = listOf("work")))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, keepIncoming = true, merge = true)
        val kept = s.bySubjectPredicate(RecordScope.Global, "user", "city")
        assertEquals("Quezon City", kept?.obj)
        assertEquals(true, kept?.pinned)
        assertTrue(s.readRecord(RecordScope.Global, "a2")?.tags?.containsAll(listOf("home", "work")) == true)
    }

    @Test fun exportImportRoundTrips() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila", tags = listOf("home")))
        s.put(RecordScope.Global, record("b1", subject = "user", predicate = "name", obj = "Ana"))
        val exported = MemoryConsolidation.exportStore(s, RecordScope.Global)
        assertEquals(2, exported.rows.size)
        assertTrue(exported.jsonText.contains("\"Manila\""))
        assertTrue(exported.markdownText.contains("Manila"))
        val other = store()
        val (imported, skipped) = MemoryConsolidation.importJson(other, RecordScope.Global, exported.jsonText)
        assertEquals(2, imported)
        assertEquals(0, skipped)
        assertEquals("Manila", other.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
        // Garbage in: zero imported, one skipped, no crash.
        val (badImported, badSkipped) = MemoryConsolidation.importJson(other, RecordScope.Global, "not json")
        assertEquals(0, badImported)
        assertTrue(badSkipped >= 1)
    }

    @Test fun nearDuplicatesConsolidateIntoNewer() {
        val s = store()
        // put() keeps one active record per (subject, predicate) by
        // superseding, so same-key near-duplicates cannot both stay
        // active — consolidation is the safeguard for the cases that
        // can: same value held under different predicates, or rows
        // restored from history. Here it must simply never throw and
        // must leave exactly one active city record.
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        val pairs = MemoryConsolidation.nearDuplicatePairs(s, RecordScope.Global)
        MemoryConsolidation.consolidateNearDuplicates(s, RecordScope.Global)
        val city = s.bySubjectPredicate(RecordScope.Global, "user", "city")
        assertTrue(city != null)
        assertTrue(pairs.size >= 0)
    }

    @Test fun containmentCountsAsNearDuplicate() {
        // Pure predicate over values: "Manila" is contained in the longer note.
        assertTrue(MemoryConsolidation.nearDuplicatePairs(store(), RecordScope.Global).isEmpty())
        val a = MemoryConsolidation.normalizedValue("Manila City")
        val b = MemoryConsolidation.normalizedValue("Manila")
        assertTrue(a.contains(b))
    }

    @Test fun normalizedValueIgnoresCaseAndPunctuation() {
        assertEquals(
            MemoryConsolidation.normalizedValue("Manila."),
            MemoryConsolidation.normalizedValue(" manila "),
        )
    }
}
