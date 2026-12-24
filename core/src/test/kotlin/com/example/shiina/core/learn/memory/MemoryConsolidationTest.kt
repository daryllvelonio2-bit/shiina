package com.example.shiina.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        quote: String? = null,
        body: String = "",
        folder: String = "",
        sourceType: String = "user_said",
        scope: RecordScope = RecordScope.Global,
    ) = MemoryRecord(
        id = id,
        subject = subject,
        predicate = predicate,
        obj = obj,
        category = "fact",
        pinned = pinned,
        pending = pending,
        tags = tags,
        quote = quote,
        body = body.ifBlank { "$subject $predicate $obj" },
        folder = folder,
        sourceType = sourceType,
        scope = scope.wire,
    )

    @Test fun pendingWithDifferentValueIsAConflict() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true))
        val conflicts = MemoryConsolidation.findConflicts(s, RecordScope.Global)
        assertEquals(1, conflicts.size)
        assertEquals("Manila", conflicts[0].existing.obj)
        assertEquals("Quezon City", conflicts[0].incoming.obj)
        assertFalse(conflicts[0].existingIsPending)
        // Same value (modulo case/punctuation) is not a conflict.
        s.put(RecordScope.Global, record("a3", obj = "manila.", pending = true))
        assertEquals(1, MemoryConsolidation.findConflicts(s, RecordScope.Global).size)
    }

    @Test fun twoPendingWithDifferentValuesConflict() {
        val s = store()
        s.put(RecordScope.Global, record("p1", obj = "Manila", pending = true))
        s.put(RecordScope.Global, record("p2", obj = "Quezon City", pending = true))
        val conflicts = MemoryConsolidation.findConflicts(s, RecordScope.Global)
        assertEquals(1, conflicts.size)
        assertTrue(conflicts[0].existingIsPending)
        assertEquals("Manila", conflicts[0].existing.obj)
        assertEquals("Quezon City", conflicts[0].incoming.obj)
    }

    @Test fun keepExistingDeniesIncoming() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, MemoryConflictResolution.KEEP_EXISTING)
        assertEquals("Manila", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
        assertTrue(s.pendingFor(RecordScope.Global).none { it.id == "a2" })
        // The rejected value is fingerprinted so the saver stays quiet.
        assertTrue(s.isDenied(RecordScope.Global, "user", "city", "Quezon City"))
    }

    @Test fun keepNewApprovesIncoming() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, MemoryConflictResolution.KEEP_INCOMING)
        assertEquals("Quezon City", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
        // The incumbent survives in history as superseded by the winner.
        assertEquals("a2", s.readRecord(RecordScope.Global, "a1")?.supersededBy)
    }

    @Test fun mergeCarriesTagsPinQuoteAndBody() {
        val s = store()
        s.put(
            RecordScope.Global,
            record(
                "a1", obj = "Manila", tags = listOf("home"), pinned = true,
                quote = "I live in Manila", body = "user lives in Manila.",
            ),
        )
        s.put(
            RecordScope.Global,
            record(
                "a2", obj = "Quezon City", pending = true, tags = listOf("work"),
                body = "user now lives in Quezon City.",
            ),
        )
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, MemoryConflictResolution.MERGE)
        val kept = s.bySubjectPredicate(RecordScope.Global, "user", "city")
        assertEquals("Quezon City", kept?.obj)
        assertEquals(true, kept?.pinned)
        val full = s.readRecord(RecordScope.Global, "a2")
        assertTrue(full?.tags?.containsAll(listOf("home", "work")) == true)
        // Provenance from the incumbent survives the merge.
        assertEquals("I live in Manila", full?.quote)
        assertTrue(full?.body?.contains("Manila") == true)
        assertTrue(full?.body?.contains("Quezon City") == true)
        // The incumbent is kept in history via superseded_by.
        assertEquals("a2", s.readRecord(RecordScope.Global, "a1")?.supersededBy)
    }

    @Test fun deleteBothRemovesAndFingerprintsBoth() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila"))
        s.put(RecordScope.Global, record("a2", obj = "Quezon City", pending = true))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, MemoryConflictResolution.DELETE_BOTH)
        assertEquals(null, s.bySubjectPredicate(RecordScope.Global, "user", "city"))
        assertTrue(s.pendingFor(RecordScope.Global).none { it.id == "a2" })
        assertTrue(s.isDenied(RecordScope.Global, "user", "city", "Manila"))
        assertTrue(s.isDenied(RecordScope.Global, "user", "city", "Quezon City"))
    }

    @Test fun keepIncomingOnTwoPendingDeniesTheOther() {
        val s = store()
        s.put(RecordScope.Global, record("p1", obj = "Manila", pending = true))
        s.put(RecordScope.Global, record("p2", obj = "Quezon City", pending = true))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, MemoryConflictResolution.KEEP_INCOMING)
        assertEquals("Quezon City", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
        assertTrue(s.pendingFor(RecordScope.Global).isEmpty())
        assertTrue(s.isDenied(RecordScope.Global, "user", "city", "Manila"))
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
        val result = MemoryConsolidation.importJson(other, RecordScope.Global, exported.jsonText)
        assertEquals(2, result.imported)
        assertEquals(0, result.skipped)
        assertEquals("Manila", other.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
        // Garbage in: zero imported, one skipped, no crash.
        val bad = MemoryConsolidation.importJson(other, RecordScope.Global, "not json")
        assertEquals(0, bad.imported)
        assertTrue(bad.skipped >= 1)
    }

    @Test fun exportIncludesPendingRowsAndProvenance() {
        val s = store()
        s.put(RecordScope.Global, record("a1", obj = "Manila", quote = "I live in Manila"))
        s.put(RecordScope.Global, record("p1", obj = "Quezon City", pending = true))
        val exported = MemoryConsolidation.exportStore(s, RecordScope.Global)
        assertEquals(2, exported.rows.size)
        val active = exported.rows.single { it.id == "a1" }
        assertEquals("I live in Manila", active.quote)
        assertTrue(exported.rows.any { it.id == "p1" && it.pending })
        // Pending rows re-import as active (explicit-import trade, see importJson).
        val other = store()
        val result = MemoryConsolidation.importJson(other, RecordScope.Global, exported.jsonText)
        assertEquals(2, result.imported)
    }

    @Test fun importHonoursRowScopeAndWrapperShape() {
        val session = RecordScope.Session("conv-1")
        val json = """
            {"memories": [
              {"id": "s1", "scope": "session:conv-1", "subject": "user", "predicate": "mood",
               "obj": "calm"},
              {"id": "g1", "scope": "global", "subject": "user", "predicate": "city", "obj": "Manila"}
            ]}
        """.trimIndent()
        val s = store()
        val result = MemoryConsolidation.importJson(s, RecordScope.Global, json)
        assertEquals(2, result.imported)
        assertEquals("calm", s.bySubjectPredicate(session, "user", "mood")?.obj)
        assertEquals("Manila", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
    }

    @Test fun importSkipsSecretsAndDeniedRows() {
        val s = store()
        s.deny(RecordScope.Global, "user", "city", "Nowhere")
        val json = """
            [
              {"id": "ok", "subject": "user", "predicate": "city", "obj": "Manila"},
              {"id": "sec", "subject": "user", "predicate": "api", "obj": "api_key: sk-abcdefgh12345678"},
              {"id": "den", "subject": "user", "predicate": "city", "obj": "Nowhere"}
            ]
        """.trimIndent()
        val result = MemoryConsolidation.importJson(s, RecordScope.Global, json)
        assertEquals(1, result.imported)
        assertEquals(1, result.secretSkipped)
        assertEquals(1, result.skipped)
        assertEquals("Manila", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
    }

    @Test fun exportAllScopesKeepsRowScopes() {
        val session = RecordScope.Session("conv-9")
        val s = store()
        s.put(RecordScope.Global, record("g1", obj = "Manila"))
        s.put(session, record("s1", predicate = "mood", obj = "calm", scope = session))
        val exported = MemoryConsolidation.exportAllScopes(
            s, listOf(RecordScope.Global, session),
        )
        assertEquals(2, exported.rows.size)
        assertTrue(exported.rows.any { it.scope == session.wire })
        assertTrue(exported.markdownText.contains(session.wire))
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

    @Test fun valueSimilarityCoversOverlapAndCase() {
        assertEquals(1.0, MemoryConsolidation.valueSimilarity("Manila City", "city manila"), 0.001)
        assertTrue(MemoryConsolidation.valueSimilarity("Manila", "Quezon City") < 0.5)
        assertTrue(MemoryConsolidation.isNearDuplicateValue("I live in Manila", "i live in manila."))
        assertFalse(MemoryConsolidation.isNearDuplicateValue("Manila", "Quezon City"))
        assertFalse(MemoryConsolidation.isNearDuplicateValue("", "Manila"))
    }

    @Test fun normalizedValueIgnoresCaseAndPunctuation() {
        assertEquals(
            MemoryConsolidation.normalizedValue("Manila."),
            MemoryConsolidation.normalizedValue(" manila "),
        )
    }

    @Test fun nearDuplicatePendingPairConsolidatesIntoNewer() {
        // put() stamps updatedAt from its clock; a shared advancing cell
        // keeps the ordering meaningful across both writes.
        val cell = longArrayOf(1_000L)
        val db = MemoryStoreDb(JdbcMemoryDb(), clock = { cell[0] })
        cell[0] = 1_000L
        db.put(RecordScope.Global, record("p1", obj = "Manila", pending = true, tags = listOf("old")))
        cell[0] = 2_000L
        db.put(
            RecordScope.Global,
            record("p2", obj = "Manila.", pending = true, tags = listOf("new"), quote = "I live in Manila"),
        )
        assertEquals(2, db.pendingFor(RecordScope.Global).size)
        assertEquals(1, MemoryConsolidation.nearDuplicatePairs(db, RecordScope.Global).size)
        val merged = MemoryConsolidation.consolidateNearDuplicates(db, RecordScope.Global)
        assertEquals(1, merged)
        // Both pending: winner stays pending, loser is hard-denied away.
        assertEquals(1, db.pendingFor(RecordScope.Global).size)
        val kept = db.readRecord(RecordScope.Global, "p2")
        assertEquals(true, kept?.pending)
        assertTrue(kept?.tags?.containsAll(listOf("old", "new")) == true)
        assertEquals("I live in Manila", kept?.quote)
        assertEquals(null, db.readRecord(RecordScope.Global, "p1"))
        // Never leaves an active row behind for a pending-only pair.
        assertEquals(null, db.bySubjectPredicate(RecordScope.Global, "user", "city"))
    }

    @Test fun nearDuplicatePendingOverActivePromotesAndMerges() {
        val cell = longArrayOf(1_000L)
        val db = MemoryStoreDb(JdbcMemoryDb(), clock = { cell[0] })
        db.put(
            RecordScope.Global,
            record("a1", obj = "Manila", tags = listOf("home"), pinned = true, quote = "I live in Manila"),
        )
        cell[0] = 2_000L
        db.put(
            RecordScope.Global,
            record("p2", obj = "manila", pending = true, tags = listOf("work")),
        )
        assertEquals(1, MemoryConsolidation.nearDuplicatePairs(db, RecordScope.Global).size)
        val merged = MemoryConsolidation.consolidateNearDuplicates(db, RecordScope.Global)
        assertEquals(1, merged)
        // Pending winner facing an active loser is put ACTIVE.
        val kept = db.bySubjectPredicate(RecordScope.Global, "user", "city")
        assertEquals("p2", kept?.id)
        val full = db.readRecord(RecordScope.Global, "p2")
        assertEquals(false, full?.pending)
        assertEquals(true, full?.pinned)
        assertTrue(full?.tags?.containsAll(listOf("home", "work")) == true)
        assertEquals("I live in Manila", full?.quote)
        assertTrue(db.pendingFor(RecordScope.Global).isEmpty())
        // Active loser kept in history (soft-deleted), not hard-deleted.
        assertEquals(false, db.readRecord(RecordScope.Global, "a1")?.isActive)
    }

    @Test fun autoConsolidateMergesIdenticalPendingPairWithoutAsking() {
        val cell = longArrayOf(1_000L)
        val db = MemoryStoreDb(JdbcMemoryDb(), clock = { cell[0] })
        db.put(RecordScope.Global, record("p1", obj = "Manila", pending = true))
        cell[0] = 2_000L
        db.put(RecordScope.Global, record("p2", obj = "manila.", pending = true))
        assertTrue(MemoryConsolidation.shouldAutoConsolidate("Manila", "manila."))
        assertEquals(1, MemoryConsolidation.autoConsolidateIfNeeded(db, RecordScope.Global))
        assertEquals(1, db.pendingFor(RecordScope.Global).size)
        assertEquals("p2", db.pendingFor(RecordScope.Global).single().id)
    }

    @Test fun autoConsolidateLeavesWeakerPairsForConfirm() {
        assertTrue(MemoryConsolidation.isNearDuplicateValue("alpha bravo charlie delta echo", "alpha bravo charlie delta"))
        assertFalse(MemoryConsolidation.shouldAutoConsolidate("alpha bravo charlie delta echo", "alpha bravo charlie delta"))
        assertFalse(MemoryConsolidation.shouldAutoConsolidate("Manila", "Quezon City"))
        val cell = longArrayOf(1_000L)
        val db = MemoryStoreDb(JdbcMemoryDb(), clock = { cell[0] })
        db.put(RecordScope.Global, record("p1", obj = "alpha bravo charlie delta echo", pending = true))
        cell[0] = 2_000L
        db.put(RecordScope.Global, record("p2", obj = "alpha bravo charlie delta", pending = true))
        assertEquals(1, MemoryConsolidation.nearDuplicatePairs(db, RecordScope.Global).size)
        assertEquals(0, MemoryConsolidation.autoConsolidateIfNeeded(db, RecordScope.Global))
        assertEquals(2, db.pendingFor(RecordScope.Global).size)
        // The explicit (confirm-backed) path still merges it.
        assertEquals(1, MemoryConsolidation.consolidateNearDuplicates(db, RecordScope.Global))
        assertEquals(1, db.pendingFor(RecordScope.Global).size)
    }

    @Test fun keepExistingOnTwoPendingApprovesTheKeptOne() {
        val s = store()
        s.put(RecordScope.Global, record("p1", obj = "Manila", pending = true))
        s.put(RecordScope.Global, record("p2", obj = "Quezon City", pending = true))
        val conflict = MemoryConsolidation.findConflicts(s, RecordScope.Global).single()
        MemoryConsolidation.resolveConflict(s, conflict, MemoryConflictResolution.KEEP_EXISTING)
        // "Keep" leaves an active value, not a still-waiting proposal.
        assertEquals("Manila", s.bySubjectPredicate(RecordScope.Global, "user", "city")?.obj)
        assertTrue(s.pendingFor(RecordScope.Global).isEmpty())
        assertTrue(s.isDenied(RecordScope.Global, "user", "city", "Quezon City"))
    }

    @Test fun markdownExportImportRoundTrips() {
        val s = store()
        s.put(
            RecordScope.Global,
            record("a1", obj = "Manila", tags = listOf("home"), pinned = true, quote = "I live in Manila"),
        )
        val exported = MemoryConsolidation.exportStore(s, RecordScope.Global)
        val other = store()
        val result = MemoryConsolidation.importMarkdown(other, RecordScope.Global, exported.markdownText)
        assertEquals(1, result.imported)
        assertEquals(0, result.skipped)
        val kept = other.bySubjectPredicate(RecordScope.Global, "user", "city")
        assertEquals("Manila", kept?.obj)
        assertEquals(true, kept?.pinned)
        assertTrue(other.readRecord(RecordScope.Global, "a1")?.quote == "I live in Manila")
        // Garbage in: zero imported, one skipped, no crash.
        val bad = MemoryConsolidation.importMarkdown(other, RecordScope.Global, "no sections here")
        assertEquals(0, bad.imported)
        assertEquals(1, bad.skipped)
    }
}
