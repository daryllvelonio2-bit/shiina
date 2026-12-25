package com.example.shiina.core.learn.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-100: pure-logic coverage for the import-screen copy surface
 * ([ImportCandidateNotes]) and for the two `:core` behaviours the screen
 * depends on — [SkillDiscovery] must flag a pasted skill carrying a
 * leaked API key (`sk-…`) as `sensitive`, and a skill over the file cap
 * must come back `too_many_files` so the screen can show the limit copy.
 * No Android/Compose; runs under `:core:test`.
 */
class SkillImportNotesTest {

    private fun candidate(name: String, warnings: List<String> = emptyList()): ImportCandidate =
        ImportCandidate(
            name = name,
            originalName = null,
            path = name,
            markdown = "---\nname: $name\ndescription: Does $name\n---\nbody\n",
            files = emptyMap(),
            meta = SkillMeta.of("---\nname: $name\ndescription: Does $name\n---\nbody\n"),
            fixes = emptyList(),
            warnings = warnings,
            standard = true,
        )

    @Test
    fun sensitiveCodeIsFlaggedOnTheCandidateAndTheList() {
        val hit = candidate("leaky", warnings = listOf("sensitive", "body_long"))
        val clean = candidate("clean")

        assertTrue(ImportCandidateNotes.isSensitive(hit.warnings))
        assertTrue(ImportCandidateNotes.hasSensitive(listOf(clean, hit)))
        assertFalse(ImportCandidateNotes.isSensitive(clean.warnings))
        assertFalse(ImportCandidateNotes.hasSensitive(listOf(clean)))
        assertFalse(ImportCandidateNotes.hasSensitive(emptyList()))
    }

    @Test
    fun warningAndFixLabelsArePlainEnglish() {
        assertEquals("Sensitive content", ImportCandidateNotes.warningLabel("sensitive"))
        assertEquals("Needs MCP", ImportCandidateNotes.warningLabel("needs_mcp"))
        assertEquals("Unknown thing", ImportCandidateNotes.warningLabel("unknown_thing"))

        assertTrue(ImportCandidateNotes.warningDetail("sensitive").contains("secret"))
        assertTrue(ImportCandidateNotes.fixLabel("name_deduplicated").contains("numbered"))
        assertTrue(ImportCandidateNotes.fixLabel("cursor_rule").contains("Cursor"))
        assertEquals("some future fix", ImportCandidateNotes.fixLabel("some_future_fix"))
    }

    @Test
    fun blockedCopyNamesTheLimits() {
        val tooMany = ImportCandidateNotes.blockedCopy("too_many_files", SkillTree.MAX_FILES, SkillTree.MAX_BYTES)
        assertTrue(tooMany, tooMany.contains(SkillTree.MAX_FILES.toString()))
        assertTrue(tooMany, tooMany.contains("too many files"))

        val tooLarge = ImportCandidateNotes.blockedCopy("too_large", SkillTree.MAX_FILES, SkillTree.MAX_BYTES)
        assertTrue(tooLarge.contains("too large"))

        assertTrue(ImportCandidateNotes.blockedCopy("empty", 1, 1).contains("usable"))
    }

    @Test
    fun pastedSkillWithLeakedApiKeyIsFlaggedSensitive() {
        // The IMP-100 acceptance shape: a pasted skill body carrying sk-…
        val markdown = "---\nname: leaky\ndescription: Does leaky things\n---\n" +
            "- Call the API with key sk-1234567890abcdef1234567890abcdef\n"
        val tree = mapOf("SKILL.md" to markdown.toByteArray(Charsets.UTF_8))

        val found = SkillDiscovery.discover(tree)

        assertEquals(1, found.size)
        assertTrue("expected sensitive warning, got ${found.single().warnings}",
            ImportCandidateNotes.isSensitive(found.single().warnings))
    }

    @Test
    fun skillOverTheFileCapIsBlockedAsTooManyFiles() {
        val files = mutableMapOf<String, ByteArray>()
        // MAX_FILES includes SKILL.md (files.size + 1 > MAX_FILES blocks),
        // so MAX_FILES attachments trip the cap.
        repeat(SkillTree.MAX_FILES) { i ->
            files["att-$i.txt"] = byteArrayOf(1)
        }
        files[ImportCandidate.SKILL_FILE] =
            "---\nname: many\ndescription: Has many attachments\n---\nbody\n".toByteArray(Charsets.UTF_8)

        val found = SkillDiscovery.discover(files)

        assertEquals(1, found.size)
        assertEquals("too_many_files", found.single().blocked)
    }
}
