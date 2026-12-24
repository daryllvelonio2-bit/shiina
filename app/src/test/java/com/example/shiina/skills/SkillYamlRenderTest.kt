package com.example.shiina.skills

import com.example.shiina.core.learn.knowledge.AppKnowledgeDraft
import com.example.shiina.core.learn.knowledge.AppKnowledgeStage
import com.example.shiina.core.learn.knowledge.AppKnowledgeTrial
import com.example.shiina.core.learn.skills.SkillYaml
import com.example.shiina.settings.SkillEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * IMP-156 JVM tests: taught/registry skill headers render through
 * `SkillYaml.render` (colons/newlines/quotes in titles escape safely —
 * a crafted `---` line can no longer close the front matter), and
 * [AppKnowledgeFiles.putUserNote] declares `revises` so a second user
 * note for an app with an established supplement actually saves (the
 * old revises=null draft was stale on arrival and putPending refused it).
 */
class SkillYamlRenderTest {

    private fun fieldsOf(markdown: String) = SkillYaml.parse(markdown).fields

    // ------------------------------------------------------------- TeachScreen

    @Test
    fun taughtMarkdownEscapesColonsAndQuotesInTitle() {
        val md = buildTaughtMarkdown(
            title = "Clock in: morning \"check\"",
            instructions = "Open the app and clock in.",
            steps = listOf("Open app"),
        )
        val parsed = SkillYaml.parse(md)
        assertTrue(parsed.hadHeader)
        assertEquals("Clock in: morning \"check\"", parsed.fields["display"])
        assertEquals("clock-in-morning-check", parsed.fields["name"])
        assertTrue(parsed.body.contains("## Target"))
        assertTrue(parsed.body.contains("Clock in: morning \"check\""))
    }

    @Test
    fun taughtMarkdownCannotInjectFakeFrontMatterEnd() {
        // A title whose first line is exactly "---" used to close the
        // header early under hand-joined lines; rendered YAML quotes it.
        val md = buildTaughtMarkdown(
            title = "---\nname: evil\n---",
            instructions = "Do the thing.",
            steps = emptyList(),
        )
        val parsed = SkillYaml.parse(md)
        assertTrue(parsed.hadHeader)
        assertEquals("name-evil", parsed.fields["name"])
        // The injected lines live inside the display value, not as keys.
        assertEquals(null, parsed.fields["evil"])
        assertTrue((parsed.fields["display"] as? String)?.contains("name: evil") == true)
    }

    @Test
    fun taughtMarkdownKeepsUserSourceAndSections() {
        val md = buildTaughtMarkdown("Pay bills", "Open each app.", listOf("One", "Two"))
        val fields = fieldsOf(md)
        assertEquals("user", fields["source"])
        assertEquals("pay-bills", fields["name"])
        assertEquals("Pay bills", fields["display"])
        assertTrue(SkillYaml.parse(md).body.contains("1. One"))
        assertTrue(SkillYaml.parse(md).body.contains("2. Two"))
    }

    @Test
    fun taughtMarkdownNamesPlaceholdersAsParameters185() {
        // IMP-185: {{name}} typed in a manually written skill is extracted
        // and named as a parameter, in first-use order, without rewriting
        // the steps themselves.
        val md = buildTaughtMarkdown(
            title = "Search the web",
            instructions = "Search for {{query}} in {{city}}.",
            steps = listOf("Type {{query}} and submit", "Check results for {{city}}"),
        )
        val body = SkillYaml.parse(md).body
        assertTrue(body.contains("Parameters: {{query}}, {{city}}"))
        assertTrue(body.contains("Type {{query}} and submit"))
        assertTrue(body.contains("Check results for {{city}}"))
    }

    @Test
    fun taughtMarkdownWithoutPlaceholdersNamesNoParameters185() {
        val md = buildTaughtMarkdown("Pay bills", "Open each app.", listOf("One"))
        assertTrue(!SkillYaml.parse(md).body.contains("Parameters:"))
    }

    // ------------------------------------------------------------ SkillsScreen

    @Test
    fun registryMarkdownEscapesDescriptionWithColonAndNewline() {
        val entry = SkillEntry(
            name = "demo-skill",
            description = "Does: things\nwith \"quotes\" and a --- line",
            enabled = true,
            pendingReview = false,
        )
        val md = skillMarkdownOf(entry, emptyList())
        val parsed = SkillYaml.parse(md)
        assertTrue(parsed.hadHeader)
        assertEquals("demo-skill", parsed.fields["name"])
        val desc = parsed.fields["description"] as? String
        assertNotNull(desc)
        assertTrue(desc!!.contains("Does: things"))
        assertTrue(desc.contains("\"quotes\""))
    }

    @Test
    fun registryMarkdownForBlankDescriptionStillParses() {
        val md = skillMarkdownOf(SkillEntry(name = "bare", description = ""), emptyList())
        val parsed = SkillYaml.parse(md)
        assertTrue(parsed.hadHeader)
        assertEquals("bare", parsed.fields["name"])
        assertTrue(parsed.body.contains("No description recorded"))
    }

    // ------------------------------------------------------- AppKnowledgeFiles

    private fun tempStore(): Pair<AppKnowledgeFiles, File> {
        val dir = Files.createTempDirectory("app-knowledge-test").toFile()
        return AppKnowledgeFiles(dir) to dir
    }

    private fun draft(
        id: String,
        appName: String = "whatsapp",
        stage: AppKnowledgeStage = AppKnowledgeStage.Verified,
        markdown: String = "facts",
    ) = AppKnowledgeDraft(
        id = id,
        appName = appName,
        packageName = "com.whatsapp",
        markdown = markdown,
        sourceRun = "run-1",
        stage = stage,
        createdAt = 1_000L,
    )

    @Test
    fun secondUserNoteSavesWhenVerifiedSupplementExists() {
        val (store, _) = tempStore()
        // Seed an established (verified) supplement directly — putUserNote
        // is the only public write besides putPending, and putPending only
        // takes Drafts; promote by approving a first draft instead.
        val first = store.putUserNote(
            appName = "whatsapp", display = "WhatsApp", packageName = "com.whatsapp",
            markdown = "first note", nowMs = 1_000L,
        )
        assertNotNull(first)
        assertEquals(true, store.approve(first!!.id))
        // Now a Trial exists; recordTrial(good) establishes it as Verified.
        val trialRow = store.all().first { it.id == first.id }
        assertEquals(AppKnowledgeStage.Trial, trialRow.stage)
        store.recordTrial("whatsapp", good = true)
        val inUse = AppKnowledgeTrial.inUse(store.all(), "whatsapp")
        assertNotNull(inUse)
        assertEquals(AppKnowledgeStage.Verified, inUse!!.stage)

        // The IMP-156 bug: revises was null, so stale()==true and this save
        // silently returned null. It must save and declare the revision.
        val second = store.putUserNote(
            appName = "whatsapp", display = "WhatsApp", packageName = "com.whatsapp",
            markdown = "second note", nowMs = 2_000L,
        )
        assertNotNull(second)
        assertEquals(inUse.id, second!!.revises)
        assertTrue(store.all().any { it.id == second.id && it.stage == AppKnowledgeStage.Draft })
    }

    @Test
    fun firstUserNoteHasNullRevisesAndSaves() {
        val (store, _) = tempStore()
        val note = store.putUserNote(
            appName = "signal", display = "Signal", packageName = "org.signal",
            markdown = "hello", nowMs = 500L,
        )
        assertNotNull(note)
        assertEquals(null, note!!.revises)
        assertTrue(store.all().any { it.id == note.id })
    }
}
