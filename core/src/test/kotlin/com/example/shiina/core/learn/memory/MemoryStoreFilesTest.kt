package com.example.shiina.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P1 core Markdown store (plan §4/§8/§9): record+frontmatter, layout, L0/L1. */
class MemoryStoreFilesTest {

    private fun tempRoot(): File = Files.createTempDirectory("shiina-memory").toFile()
    private fun store(): MemoryStoreFiles = MemoryStoreFiles(tempRoot())

    private fun card(id: String, folder: String = "user", subject: String = "user", predicate: String = "name",
        obj: String = "Daryll", body: String = "The user's name is Daryll.") =
        MemoryRecord(id = id, folder = folder, subject = subject, predicate = predicate, `object` = obj, category = "user_profile", body = body)

    @Test fun frontmatterRoundTrips() {
        val r = card("user.name").copy(quote = "my name is Daryll", tags = listOf("category:about-you"), pinned = true)
        val parsed = MemoryFrontmatter.parse(MemoryFrontmatter.render(r))
        assertNotNull(parsed)
        parsed!!
        assertEquals(r.id, parsed.id)
        assertEquals(r.folder, parsed.folder)
        assertEquals(r.subject, parsed.subject)
        assertEquals(r.predicate, parsed.predicate)
        assertEquals(r.`object`, parsed.`object`)
        assertEquals(r.category, parsed.category)
        assertEquals(r.quote, parsed.quote)
        assertEquals(r.tags, parsed.tags)
        assertTrue(parsed.pinned)
        assertEquals(r.body, parsed.body)
    }

    @Test fun badFrontmatterIsNullNotSilentlyMangled() {
        assertNull(MemoryFrontmatter.parse("no frontmatter here"))
        assertNull(MemoryFrontmatter.parse("---\nsubject: user\nbody without close"))
        assertNull(MemoryFrontmatter.parse("---\nno-id: x\n---\nbody"))
    }

    @Test fun putReadDeactivateCycle() {
        val s = store()
        val scope = RecordScope.Global
        val stored = s.put(scope, card("user.name"))
        assertEquals("user.name", stored.id)
        val read = s.readRecord(scope, "user.name")!!
        assertEquals("The user's name is Daryll.", read.body)
        assertTrue(read.createdAt.isNotBlank() && read.updatedAt.isNotBlank())
        assertEquals(1, s.forScope(scope).size)
        assertNotNull(s.findBySubjectPredicate(scope, "user", "name"))

        assertTrue(s.deactivate(scope, "user.name", supersededBy = "user.name-2"))
        val after = s.readRecord(scope, "user.name")!!
        assertFalse(after.isActive)
        assertEquals("user.name-2", after.supersededBy)
        assertNull(s.findBySubjectPredicate(scope, "user", "name"))
    }

    @Test fun secretShapedRecordIsRefused() {
        val s = store()
        val bad = card("user.api_key", predicate = "api_key", obj = "sk-live-1234567890abcdef",
            body = "The API key is sk-live-1234567890abcdef.")
        runCatching { s.put(RecordScope.Global, bad) }.exceptionOrNull()?.let {
            assertTrue(it.message.orEmpty().contains("secret"))
            return
        }
        error("expected a refusal")
    }

    @Test fun sessionScopeIsIsolatedFromGlobalAndOtherSessions() {
        val s = store()
        s.put(RecordScope.Global, card("user.name", obj = "Global"))
        s.put(RecordScope.Session("s1"), card("user.name", obj = "SessionOne"))
        s.put(RecordScope.Session("s2"), card("user.name", obj = "SessionTwo"))
        assertEquals("Global", s.readRecord(RecordScope.Global, "user.name")!!.`object`)
        assertEquals("SessionOne", s.readRecord(RecordScope.Session("s1"), "user.name")!!.`object`)
        assertEquals("SessionTwo", s.readRecord(RecordScope.Session("s2"), "user.name")!!.`object`)
        val l1Global = MemoryContextLayers.layer1(s.forScope(RecordScope.Global))
        assertTrue("Global" in l1Global)
        assertFalse("SessionOne" in l1Global)
    }

    @Test fun moveRecordPasteAcrossScopes() {
        val s = store()
        s.put(RecordScope.Session("s1"), card("user.name", obj = "Movable"))
        val newId = s.moveRecord(RecordScope.Session("s1"), "user.name", RecordScope.Global, "user")
        assertEquals("user.name", newId)
        assertNull(s.readRecord(RecordScope.Session("s1"), "user.name"))
        assertEquals("Movable", s.readRecord(RecordScope.Global, "user.name")!!.`object`)
    }

    @Test fun moveRecordCollisionSuffixesCopy() {
        val s = store()
        s.put(RecordScope.Global, card("user.name", obj = "Original"))
        s.put(RecordScope.Session("s1"), card("user.name", obj = "Copy"))
        val newId = s.moveRecord(RecordScope.Session("s1"), "user.name", RecordScope.Global, "user")
        assertEquals("user.name-copy-1", newId)
        assertEquals("Original", s.readRecord(RecordScope.Global, "user.name")!!.`object`)
        assertEquals("Copy", s.readRecord(RecordScope.Global, "user.name-copy-1")!!.`object`)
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

    @Test fun layoutCreatedOnFirstUse() {
        val root = tempRoot()
        MemoryStoreFiles(root)
        assertTrue(File(root, "store.md").isFile)
        assertTrue(File(root, "identity.md").isFile)
        MemoryLayout.TOP_FOLDERS.forEach { f ->
            assertTrue(File(File(File(root, "global"), f), "records").isDirectory)
        }
    }

    @Test fun trashSessionMovesFolderAway() {
        val s = store()
        s.put(RecordScope.Session("s1"), card("user.name"))
        assertTrue(s.trashSession("s1"))
        assertNull(s.readRecord(RecordScope.Session("s1"), "user.name"))
        val trashed = File(s.root, ".trash").listFiles()
        assertTrue(trashed != null && trashed.isNotEmpty())
    }

    @Test fun auditListsBadFiles() {
        val s = store()
        s.put(RecordScope.Global, card("user.name"))
        val badDir = File(File(File(s.root, "global"), "user"), "records")
        File(badDir, "broken.md").writeText("not a record")
        val problems = s.audit()
        assertTrue(problems.any { it.contains("broken.md") })
    }
}
