package com.example.shiina.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MemoryStoreDbTest {

    private fun store(): MemoryStoreDb = MemoryStoreDb(JdbcMemoryDb())

    private fun card(
        id: String,
        subject: String = "user",
        predicate: String = "name",
        obj: String = "Original",
        body: String = "The user's name is Original.",
        scope: String = RecordScope.Global.wire,
        pending: Boolean = false,
    ) = MemoryRecord(
        id = id, subject = subject, predicate = predicate, obj = obj,
        category = "user_profile", sourceType = "user_said", quote = "my name is Original",
        body = body, scope = scope, pending = pending,
    )

    @Test fun putReadRoundTrip() {
        val s = store()
        s.put(RecordScope.Global, card("user.name"))
        val got = s.readRecord(RecordScope.Global, "user.name")
        assertNotNull(got)
        assertEquals("Original", got!!.obj)
        assertEquals("The user's name is Original.", got.body)
        assertEquals(1, s.forScope(RecordScope.Global).size)
        assertEquals("user", s.forScope(RecordScope.Global).single().subject)
    }

    @Test fun resaveSupersedesSameSubjectPredicate() {
        val s = store()
        s.put(RecordScope.Global, card("user.name"))
        // Re-save under a distinct id (the edit path): the old row is
        // superseded, not deleted (audit trail), and exactly one row stays active.
        s.put(RecordScope.Global, card("user.name2", obj = "New", body = "The user's name is New."))
        val active = s.forScope(RecordScope.Global)
        assertEquals(1, active.size)
        assertEquals("New", active.single().obj)
        val old = s.readRecord(RecordScope.Global, "user.name")
        assertNotNull(old)
        assertFalse(old!!.isActive)
        assertEquals("user.name2", old.supersededBy)
        // Re-save under the same derived id updates in place: still exactly
        // one active row, carrying the new value (no audit twin: same PK row).
        s.put(RecordScope.Global, card("user.name2", obj = "Newest", body = "The user's name is Newest."))
        val after = s.forScope(RecordScope.Global)
        assertEquals(1, after.size)
        assertEquals("Newest", after.single().obj)
        assertTrue(s.readRecord(RecordScope.Global, "user.name2")!!.isActive)
    }

    @Test fun sessionScopeIsIsolated() {
        val s = store()
        s.put(RecordScope.Global, card("user.name", obj = "Global"))
        s.put(RecordScope.Session("s1"), card("user.name", obj = "Session"))
        assertEquals("Global", s.readRecord(RecordScope.Global, "user.name")!!.obj)
        assertEquals("Session", s.readRecord(RecordScope.Session("s1"), "user.name")!!.obj)
        assertEquals(1, s.forScope(RecordScope.Global).size)
        assertEquals(1, s.forScope(RecordScope.Session("s1")).size)
        assertEquals(0, s.forScope(RecordScope.Session("s2")).size)
    }

    @Test fun pendingInvisibleUntilApproved() {
        val s = store()
        s.put(RecordScope.Global, card("user.plan", predicate = "plan", obj = "secret plan", pending = true))
        assertEquals(0, s.forScope(RecordScope.Global).size)
        assertEquals(1, s.pendingFor(RecordScope.Global).size)
        s.approvePending(RecordScope.Global, "user.plan")
        assertEquals(1, s.forScope(RecordScope.Global).size)
        assertEquals(0, s.pendingFor(RecordScope.Global).size)
    }

    @Test fun denyPendingDeletesRow() {
        val s = store()
        s.put(RecordScope.Global, card("user.plan", predicate = "plan", pending = true))
        s.denyPending(RecordScope.Global, "user.plan")
        assertNull(s.readRecord(RecordScope.Global, "user.plan"))
    }

    @Test fun deniedFingerprintSuppresses() {
        val s = store()
        assertFalse(s.isDenied(RecordScope.Global, "user", "name", "Original"))
        s.deny(RecordScope.Global, "user", "name", "Original")
        assertTrue(s.isDenied(RecordScope.Global, "user", "name", "Original"))
        assertFalse(s.isDenied(RecordScope.Global, "user", "name", "Other"))
    }

    @Test fun searchFindsByTermsAndAbstains() {
        val s = store()
        s.put(RecordScope.Global, card("user.name", body = "The user's name is Daryll and they like spicy food."))
        s.put(RecordScope.Session("s1"), card("user.drink", predicate = "drink", obj = "Tea", body = "The user drinks tea."))
        val hits = s.search("spicy food", listOf(RecordScope.Global))
        assertEquals(1, hits.size)
        assertEquals("user.name", hits.single().id)
        // Session scope not searched when not listed.
        assertTrue(s.search("tea", listOf(RecordScope.Global)).isEmpty())
        assertEquals(1, s.search("tea", listOf(RecordScope.Global, RecordScope.Session("s1"))).size)
        // Garbage query abstains.
        assertTrue(s.search("zzzqqq", listOf(RecordScope.Global)).isEmpty())
    }

    // IMP-103: a hit carries its scope + folder so the Memory page can
    // link straight to the folder the record lives in, across scopes.
    @Test fun searchHitCarriesScopeAndFolder() {
        val s = store()
        s.put(
            RecordScope.Session("s9"),
            card("user.travel", predicate = "travel", obj = "Kyoto in spring", body = "The user dreams of Kyoto in spring.")
                .copy(folder = "trips/japan"),
        )
        val hits = s.search("Kyoto", listOf(RecordScope.Global, RecordScope.Session("s9")))
        assertEquals(1, hits.size)
        assertEquals(RecordScope.Session("s9"), hits.single().scope)
        assertEquals("trips/japan", hits.single().folder)
        // Pinning the hit flips the flag the search row renders.
        s.setPinned(RecordScope.Session("s9"), "user.travel", true)
        assertTrue(s.search("Kyoto", listOf(RecordScope.Session("s9"))).single().pinned)
    }

    @Test fun secretScanRefusesCredentials() {
        assertTrue(SecretScan.isSecret("my api_key is sk-abc123xyz"))
        assertTrue(SecretScan.isSecret("ghp_" + "A".repeat(36)))
        assertFalse(SecretScan.isSecret("the user likes spicy food"))
        assertEquals(false, SecretScan.isSecret("the password policy meeting"))
        val redacted = SecretScan.redact("token sk-abcdefghij1234 here")
        assertFalse("sk-abcdefghij1234" in redacted)
        assertTrue("[REDACTED]" in redacted)
    }

    // IMP-154 test expectation: two sk- keys and a Bearer token all redacted.
    // (sk- keys need >=16 chars after the prefix for Redactor's SK_KEY shape, which masks
    // them as ***; the Bearer value is then masked to [REDACTED] by SecretScan's marker pass.)
    @Test fun secretScanRedactsTwoSkKeysAndBearerToken() {
        val input = "first sk-abcdefghij1234567890 second sk-ZYXWVUTSRQ9876543210 third Bearer abcdefghijklmnop end"
        val out = SecretScan.redact(input)
        assertFalse("sk-abcdefghij1234567890" in out)
        assertFalse("sk-ZYXWVUTSRQ9876543210" in out)
        assertFalse("abcdefghijklmnop" in out)
        assertFalse("Bearer abcdefghijklmnop" in out)
        assertEquals("first *** second *** third Bearer [REDACTED] end", out)
    }

    // IMP-154: short prefix-shaped tokens Redactor's length-gated shapes miss are still
    // looped and redacted by SecretScan's own prefix pass (every occurrence, not just first).
    @Test fun secretScanRedactsEveryShortPrefixOccurrence() {
        val out = SecretScan.redact("a sk-shortone1 b sk-shorttwo2 c ghp_shortthree4")
        assertFalse("sk-shortone1" in out)
        assertFalse("sk-shorttwo2" in out)
        assertFalse("ghp_shortthree4" in out)
        assertEquals("a [REDACTED] b [REDACTED] c [REDACTED]", out)
        // Non-secret text passes through untouched.
        assertEquals("the user likes spicy food", SecretScan.redact("the user likes spicy food"))
    }

    // IMP-154: marker+separator+value spans mask the VALUE itself, every occurrence.
    // The head kept is only marker text + separator/spacing, so no value character
    // (letters/digits included) survives — `api_key=abc123xyz` must not leak abc123xyz.
    @Test fun secretScanRedactsEveryMarkerValueOccurrence() {
        val out = SecretScan.redact("api_key=abc123xyz password: hunter2pass done")
        assertFalse("abc123xyz" in out)
        assertFalse("hunter2pass" in out)
        assertEquals("api_key=[REDACTED] password: [REDACTED] done", out)
        // A marker with no value after it stays untouched.
        assertEquals("the password policy meeting", SecretScan.redact("the password policy meeting"))
        assertEquals("authorization policy v2", SecretScan.redact("authorization policy v2"))
    }

    // IMP-154 regression: short Authorization/Bearer values and prose markers.
    // Redactor only masks Bearer values of >=8 token chars, so a short value
    // survives it — SecretScan's own passes must still mask the whole value,
    // and bare prose words ("password policy", "task-oriented") must not match.
    @Test fun secretScanMasksShortAuthorizationAndBearerValues() {
        // Bearer scheme masks its whole value, however short, then the
        // separator pass masks the whole "Bearer ..." token (both passes run in order).
        val bearer = SecretScan.redact("Authorization: Bearer abc123")
        assertEquals("Authorization: [REDACTED] [REDACTED]", bearer)
        assertFalse("abc123" in bearer)
        val short = SecretScan.redact("token Bearer tok42 end")
        assertEquals("token Bearer [REDACTED] end", short)
        // A `Bearer`-headed value with punctuation still masks through end-of-token.
        val punct = SecretScan.redact("Authorization: Bearer abc!defghij99")
        assertFalse("abcdefghij99" in punct)
        assertFalse("abc!defghij99" in punct)
        // `authorization=` (no scheme word) still masks via the separator form.
        assertEquals(
            "authorization=[REDACTED] [REDACTED]",
            SecretScan.redact("authorization=Bearer tok42"),
        )
        // Prose: a marker word with no separator is never a credential assignment.
        assertEquals("the password policy meeting", SecretScan.redact("the password policy meeting"))
        // Prefix boundary: "task-oriented" / "ask-question" prose is not truncated.
        assertEquals(
            "a task-oriented masking test ask-question",
            SecretScan.redact("a task-oriented masking test ask-question"),
        )
        // A prefix with no following token chars is not a credential.
        assertEquals("the sk- prefix", SecretScan.redact("the sk- prefix"))
    }

    @Test fun moveRecordToOtherScopeWithCollisionSuffix() {
        val s = store()
        s.put(RecordScope.Session("s1"), card("user.name", obj = "Original"))
        s.put(RecordScope.Global, card("user.name", obj = "Global"))
        val newId = s.moveRecord(RecordScope.Session("s1"), "user.name", RecordScope.Global, "user")
        assertEquals("user.name-copy-1", newId)
        assertEquals("Original", s.readRecord(RecordScope.Global, "user.name-copy-1")!!.obj)
        assertEquals("Global", s.readRecord(RecordScope.Global, "user.name")!!.obj)
        assertNull(s.readRecord(RecordScope.Session("s1"), "user.name"))
    }

    @Test fun moveFolderRewritesScopeAndPath() {
        val s = store()
        s.put(RecordScope.Global, card("user.a", predicate = "a").copy(folder = "work"))
        s.put(RecordScope.Global, card("user.b", predicate = "b").copy(folder = "work/docs"))
        s.moveFolder(RecordScope.Global, "work", RecordScope.Session("s1"), "imported")
        assertEquals(2, s.forScope(RecordScope.Session("s1")).size)
        assertEquals(0, s.forScope(RecordScope.Global).size)
        val folders = s.forScope(RecordScope.Session("s1")).map { it.folder }.toSortedSet()
        assertEquals(setOf("imported", "imported/docs"), folders)
    }

    @Test fun deleteFolderCascadesSoft() {
        val s = store()
        s.put(RecordScope.Global, card("user.a", predicate = "a").copy(folder = "work"))
        s.put(RecordScope.Global, card("user.b", predicate = "b").copy(folder = "work/docs"))
        s.put(RecordScope.Global, card("user.c", predicate = "c").copy(folder = "home"))
        s.deleteFolder(RecordScope.Global, "work")
        assertEquals(listOf("user.c"), s.forScope(RecordScope.Global).map { it.id })
    }

    @Test fun createFolderLeavesRootRecordsAtRoot() {
        val s = store()
        s.put(RecordScope.Global, card("user.a", predicate = "a"))
        s.put(RecordScope.Global, card("user.b", predicate = "b"))
        s.createFolder(RecordScope.Global, "Work")
        // Both memories stay at root; the new folder is empty but listed.
        assertEquals(setOf("user.a", "user.b"), s.forScope(RecordScope.Global).map { it.id }.toSet())
        assertEquals(setOf("user.a", "user.b"), s.forScope(RecordScope.Global, "").map { it.id }.toSet())
        assertEquals(0, s.forScope(RecordScope.Global, "Work").size)
        assertEquals(listOf("Work" to 0), s.subfolders(RecordScope.Global))
    }

    @Test fun renameFolderRejectsBlankSource() {
        val s = store()
        s.put(RecordScope.Global, card("user.a", predicate = "a"))
        s.put(RecordScope.Global, card("user.b", predicate = "b").copy(folder = "work/docs"))
        s.renameFolder(RecordScope.Global, "", "Work")
        assertEquals(setOf("user.a", "user.b"), s.forScope(RecordScope.Global).map { it.id }.toSet())
        assertEquals("", s.readRecord(RecordScope.Global, "user.a")!!.folder)
        assertEquals("work/docs", s.readRecord(RecordScope.Global, "user.b")!!.folder)
    }

    // IMP-152: blank-source moveFolder (root) is a no-op — it must never
    // sweep every record in the scope into the destination folder.
    @Test fun moveFolderRejectsBlankSource() {
        val s = store()
        s.put(RecordScope.Global, card("user.a", predicate = "a"))
        s.put(RecordScope.Global, card("user.b", predicate = "b").copy(folder = "work"))
        s.moveFolder(RecordScope.Global, "", RecordScope.Global, "Work")
        assertEquals("", s.readRecord(RecordScope.Global, "user.a")!!.folder)
        assertEquals("work", s.readRecord(RecordScope.Global, "user.b")!!.folder)
        assertEquals(0, s.forScope(RecordScope.Global, "Work").size)
    }

    // IMP-152: an explicit empty folder moves with its records and no
    // longer lists in the source scope afterwards.
    @Test fun moveFolderCarriesExplicitEmptyFolder() {
        val s = store()
        s.put(RecordScope.Global, card("user.a", predicate = "a").copy(folder = "work"))
        s.createFolder(RecordScope.Global, "work/empty")
        s.moveFolder(RecordScope.Global, "work", RecordScope.Session("s1"), "imported")
        assertTrue(s.subfolders(RecordScope.Global).none { it.first == "work" })
        assertEquals(listOf("imported" to 1), s.subfolders(RecordScope.Session("s1")))
        assertEquals(listOf("empty" to 0), s.subfolders(RecordScope.Session("s1"), "imported"))
    }

    // IMP-152: purging a trashed session also drops its explicit folders.
    @Test fun purgeTrashDropsExplicitFolders() {
        val s = store()
        s.put(RecordScope.Session("s1"), card("user.a", predicate = "a").copy(folder = "work"))
        s.createFolder(RecordScope.Session("s1"), "empty")
        s.trashSession("s1")
        s.purgeTrash(0)
        assertEquals(emptyList<Pair<String, Int>>(), s.subfolders(RecordScope.Session("s1")))
    }

    @Test fun trashSessionSoftDeletesAndRestores() {
        val s = store()
        s.put(RecordScope.Session("s1"), card("user.name"))
        assertTrue(s.trashSession("s1"))
        assertEquals(0, s.forScope(RecordScope.Session("s1")).size)
        s.restoreSession("s1")
        assertEquals(1, s.forScope(RecordScope.Session("s1")).size)
    }

    @Test fun subfoldersCounts() {
        val s = store()
        s.put(RecordScope.Global, card("user.a", predicate = "a").copy(folder = "work"))
        s.put(RecordScope.Global, card("user.b", predicate = "b").copy(folder = "work/docs"))
        s.put(RecordScope.Global, card("user.c", predicate = "c").copy(folder = "home"))
        assertEquals(listOf("home" to 1, "work" to 2), s.subfolders(RecordScope.Global))
        assertEquals(listOf("docs" to 1), s.subfolders(RecordScope.Global, "work"))
    }

    @Test fun layer0StripsFrontmatterAndCaps() {
        val text = "---\nschema: 1\n---\n# Identity\n" + "x".repeat(2_000)
        val out = MemoryContextLayers.layer0(text)
        assertTrue(out.contains("## L0 — IDENTITY"))
        assertTrue(out.contains("stored-memory-"))
        assertTrue(out.length < 1_200)
        // Plain identity text passes through.
        assertTrue(MemoryContextLayers.layer0("# Identity\nShort.").contains("Short."))
    }

    @Test fun layer1CapsRecordsCharsAndSnippet() {
        val s = store()
        val scope = RecordScope.Global
        repeat(30) { i ->
            s.put(scope, card("user.pref$i", predicate = "pref$i", obj = "value $i " + "word ".repeat(30),
                body = "Preference $i is value $i."))
        }
        val out = MemoryContextLayers.layer1(s.forScope(scope))
        assertTrue(out.startsWith("## L1 — ESSENTIAL STORY"))
        assertTrue(out.length <= MemoryContextLayers.L1_MAX_CHARS + 400) // fence + heading overhead
        // Pending proposals never enter L1.
        s.put(scope, card("user.pending", predicate = "pending", obj = "secret plan").copy(pending = true))
        val out2 = MemoryContextLayers.layer1(s.forScope(scope))
        assertFalse("secret plan" in out2)
    }

    @Test fun identityRoundTrip() {
        val s = store()
        s.setIdentity("# Identity\nDaryll is a Rust engineer.")
        assertTrue(s.identityBody().contains("Daryll"))
        assertTrue(s.audit().isEmpty())
    }

    @Test fun schemaCreatedOnOpen() {
        val s = store()
        assertTrue(s.audit().isEmpty())
        val integrity = s.audit()
        assertTrue(integrity.isEmpty())
    }

    @Test fun fileBackedDbPersistsAcrossReopen() {
        val dir = Files.createTempDirectory("shiina-memory").toFile()
        val root = File(dir, "memory")
        val a = memoryStoreDb(root)
        a.put(RecordScope.Global, card("user.name"))
        a.close()
        val b = memoryStoreDb(root)
        assertEquals("Original", b.readRecord(RecordScope.Global, "user.name")!!.obj)
        b.close()
    }

    @Test fun pendingSameIdAcrossScopesStaysScoped() {
        val s = store()
        s.put(RecordScope.Global, card("user.plan", predicate = "plan", obj = "global plan", pending = true))
        s.put(RecordScope.Session("s1"), card("user.plan", predicate = "plan", obj = "session plan", pending = true))
        // Approving one scope must not activate the other scope's row.
        s.approvePending(RecordScope.Global, "user.plan")
        assertEquals(1, s.forScope(RecordScope.Global).size)
        assertEquals(0, s.forScope(RecordScope.Session("s1")).size)
        assertEquals(1, s.pendingFor(RecordScope.Session("s1")).size)
        // Denying the session row leaves the approved global row alone.
        s.denyPending(RecordScope.Session("s1"), "user.plan")
        assertEquals(0, s.pendingFor(RecordScope.Session("s1")).size)
        assertEquals("global plan", s.readRecord(RecordScope.Global, "user.plan")!!.obj)
    }

    @Test fun clearAllWipesRecordsIdentityAndFts() {
        val s = store()
        s.put(RecordScope.Global, card("user.city", predicate = "city", obj = "Cebu",
            body = "The user lives in Cebu."))
        s.put(RecordScope.Session("s1"), card("user.city", predicate = "city", obj = "Manila",
            body = "The user lives in Manila."))
        s.setIdentity("# Identity\nDaryll lives in Cebu.")
        s.deny(RecordScope.Global, "user", "drink", "Tea")
        assertEquals(1, s.search("Cebu", listOf(RecordScope.Global)).size)
        s.clearAll()
        assertTrue(s.forScope(RecordScope.Global).isEmpty())
        assertTrue(s.forScope(RecordScope.Session("s1")).isEmpty())
        assertTrue(s.search("Cebu", listOf(RecordScope.Global)).isEmpty())
        assertTrue(s.search("Manila", listOf(RecordScope.Global, RecordScope.Session("s1"))).isEmpty())
        assertEquals("", s.identityBody())
        assertFalse(s.isDenied(RecordScope.Global, "user", "drink", "Tea"))
        assertEquals("cleared", s.metaValue("migrated_from_blob"))
    }

    @Test fun editAndDeleteLeaveNoStaleFtsHits() {
        val s = store()
        s.put(RecordScope.Global, card("user.city", predicate = "city", obj = "Cebu",
            body = "The user lives in Cebu."))
        assertEquals(1, s.search("Cebu", listOf(RecordScope.Global)).size)
        // Edit (superseding put with a new id) — old text must not hit.
        s.put(RecordScope.Global, card("user.city2", predicate = "city", obj = "Manila",
            body = "The user lives in Manila."))
        assertTrue(s.search("Cebu", listOf(RecordScope.Global)).isEmpty())
        assertEquals(1, s.search("Manila", listOf(RecordScope.Global)).size)
        // Delete — no stale hits either.
        s.deleteRecord(RecordScope.Global, "user.city2")
        assertTrue(s.search("Manila", listOf(RecordScope.Global)).isEmpty())
    }

    // IMP-151: the three FTS triggers exist as separate statements. Android's
    // compileStatement executes ONE statement, so a ';'-joined CREATE would
    // create only records_ai on device; JDBC tolerated the joined form, so
    // the JDBC tests above could not see the gap. Each expected statement
    // here must execute alone through one update() call (the :app shape).
    @Test fun ftsTriggersAreSeparateSingleStatements() {
        val db = JdbcMemoryDb()
        try {
            // Fresh in-memory db: core schema only (the raw ingredients).
            db.update("CREATE TABLE records (id TEXT, body TEXT)")
            db.update(
                "CREATE VIRTUAL TABLE records_fts USING fts5(" +
                    "object, body, subject, predicate, tags, " +
                    "content='records', content_rowid='rowid')",
            )
            listOf(CREATE_TRIGGER_AI, CREATE_TRIGGER_AD, CREATE_TRIGGER_AU).forEach { sql ->
                // No ';' outside the trigger body: one statement per call. Inside
                // BEGIN...END several statements are fine (AU deletes then inserts);
                // a separator outside would make update() run only the first part.
                val outside = sql.substringBefore("BEGIN") + sql.substringAfterLast("END")
                assertEquals(0, outside.count { it == ';' })
                db.update(sql)
            }
            val names = db.queryAll(
                "SELECT name FROM sqlite_master WHERE type = 'trigger' " +
                    "AND name IN ('records_ai', 'records_ad', 'records_au') ORDER BY name",
            ).map { it["name"] as String }
            assertEquals(listOf("records_ad", "records_ai", "records_au"), names)
        } finally {
            db.close()
        }
    }

    // IMP-151: the wipe-all flow the UI collector depends on — the SAME
    // MemoryStore instance must publish empty after the DB clear (the old
    // wipeAll replaced the store, orphaning the captured flow). The
    // persistence here is :core-local (the SqliteMemoryPersistence mappers
    // live in :app): load() reads Global rows back as items, save() rewrites.
    @Test fun wipeAllFlowClearsTheLiveStoreFlow() {
        val db = store()
        db.put(
            RecordScope.Global,
            card("user.city", predicate = "city", obj = "Cebu", body = "The user lives in Cebu."),
        )
        fun MemoryRecord.asItem(): MemoryItem = MemoryItem(
            id = id,
            kind = MemoryKind.fact,
            content = body.ifBlank { obj },
            keywords = emptyList(),
            source = MemorySource(type = sourceType, atMs = createdAt),
            status = MemoryStatus.active,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
        val persistence = object : MemoryPersistence {
            override fun load(): List<MemoryItem> =
                db.forScope(RecordScope.Global)
                    .mapNotNull { db.readRecord(RecordScope.Global, it.id)?.asItem() }
            override fun save(items: List<MemoryItem>) {
                val keep = items.map { it.id }.toHashSet()
                items.forEach { item ->
                    db.put(
                        RecordScope.Global,
                        card(item.id, obj = item.content, body = item.content),
                    )
                }
                db.forScope(RecordScope.Global).map { it.id }.filter { it !in keep }
                    .forEach { db.deleteRecord(RecordScope.Global, it) }
            }
        }
        val live = MemoryStore(persistence, { 0L }, { "id-x" })
        assertEquals(1, live.items.value.size)
        // Same order as MemoryRuntime.wipeAll(): SQL rows first, then the
        // live store's own clear (save(emptyList()) is a no-op rewrite here).
        db.clearAll()
        live.clearAll()
        assertTrue(live.items.value.isEmpty())
        assertTrue(persistence.load().isEmpty())
    }
}
