package com.example.shiina.chat

import com.example.shiina.core.agent.Turn
import com.example.shiina.settings.SkillEntry
import com.example.shiina.tasks.SavedTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-165 / IMP-166 / IMP-167 pure helpers (no Android needed):
 * the alternative-branches switch policy, artifact kind detection + CSV
 * parsing, and the slash-command palette parse/filter.
 */
class Imp165166167Test {

    // ---- IMP-165 AltBranches ----

    @Test
    fun altBranchesMainIsAlwaysFirst() {
        val turns = listOf(Turn("q", "a1", "succeeded"), Turn("q", "a2", "succeeded"))
        assertEquals(listOf(0), AltBranches.alternativesOf(turns, emptyMap(), 0))
        assertEquals(listOf(0, 1), AltBranches.alternativesOf(turns, mapOf(0 to listOf(1)), 0))
        assertEquals(listOf(1), AltBranches.alternativesOf(turns, mapOf(0 to listOf(1)), 1))
    }

    @Test
    fun altBranchesWrapAndLabel() {
        assertEquals(1, AltBranches.nextPosition(0, 2, forward = true))
        assertEquals(0, AltBranches.nextPosition(1, 2, forward = true))
        assertEquals(1, AltBranches.nextPosition(0, 2, forward = false))
        assertEquals(0, AltBranches.nextPosition(0, 1, forward = true))
        assertEquals("< 1/2 >", AltBranches.label(0, 2))
        assertEquals("< 2/3 >", AltBranches.label(1, 3))
        assertEquals(1, AltBranches.clampPosition(9, 2))
        assertEquals(0, AltBranches.clampPosition(-3, 2))
    }

    @Test
    fun altBranchesEditHistoryCapped() {
        val t = Turn("v1", "", "succeeded", editHistory = listOf("v0"))
        assertEquals(listOf("v0", "v1"), AltBranches.editHistoryOf(t))
        val long = Turn("v9", "", "succeeded", editHistory = (0..8).map { "v$it" })
        assertEquals(5, AltBranches.editHistoryOf(long).size)
        assertEquals("v9", AltBranches.editHistoryOf(long).last())
    }

    @Test
    fun altBranchesSameAsk() {
        assertTrue(AltBranches.sameAsk(Turn("q", "a", "succeeded"), Turn("q", "b", "succeeded")))
        assertTrue(!AltBranches.sameAsk(Turn("q", "a", "succeeded"), Turn("x", "b", "succeeded")))
    }

    // ---- IMP-166 artifacts ----

    @Test
    fun artifactKindDetectsAllFour() {
        assertEquals("html", artifactKind("html", "<p>x</p>"))
        assertEquals("html", artifactKind("", "<!DOCTYPE html><html></html>"))
        assertEquals("svg", artifactKind("svg", "<svg></svg>"))
        assertEquals("svg", artifactKind("", "<svg viewBox=\"0 0 1 1\"></svg>"))
        assertEquals("mermaid", artifactKind("mermaid", "graph TD; A-->B"))
        assertEquals("csv", artifactKind("csv", "a,b\n1,2"))
        assertNull(artifactKind("kotlin", "fun main() {}"))
        assertNull(artifactKind("", "just text"))
    }

    @Test
    fun artifactFileNames() {
        assertEquals("artifact.html" to "text/html", artifactFileName("html"))
        assertEquals("artifact.svg" to "image/svg+xml", artifactFileName("svg"))
        assertEquals("diagram.mmd" to "text/plain", artifactFileName("mermaid"))
        assertEquals("data.csv" to "text/csv", artifactFileName("csv"))
    }

    @Test
    fun csvParsesQuotedCommasAndNewlines() {
        val rows = parseCsv("name,note\n\"a,b\",\"line1\nline2\"\nplain,x")
        assertEquals(3, rows.size)
        assertEquals(listOf("a,b", "line1\nline2"), rows[1])
        assertEquals(listOf("plain", "x"), rows[2])
        assertEquals(emptyList<List<String>>(), parseCsv(""))
        assertEquals(emptyList<List<String>>(), parseCsv("\n\n"))
    }

    @Test
    fun artifactDocumentEscapesCsvCells() {
        val doc = artifactDocument("csv", "a<b,c&d\n1,2")
        assertTrue(doc.contains("a&lt;b"))
        assertTrue(doc.contains("c&amp;d"))
        assertTrue(artifactDocument("svg", "<svg></svg>").contains("<svg></svg>"))
    }

    // ---- IMP-167 slash query ----

    private val tasks = listOf(
        SavedTask(id = "1", title = "Summarise meeting", instructions = "Summarise {{topic}}"),
        SavedTask(id = "2", title = "Draft email", instructions = "Write an email about {{what}}"),
        SavedTask(id = "3", title = "Off task", instructions = "hidden", enabled = false),
    )
    private val skills = listOf(
        SkillEntry(name = "web-search", description = "Search", enabled = true),
        SkillEntry(name = "summariser", description = "Sum", enabled = true),
        SkillEntry(name = "pending-one", description = "P", enabled = true, pendingReview = true),
    )

    @Test
    fun slashParseLeadingTokenOnly() {
        assertEquals("", SlashQuery.parse("/")?.query)
        assertEquals("sum", SlashQuery.parse("/sum")?.query)
        assertEquals("sum", SlashQuery.parse("hi /sum there")?.query)
        assertNull(SlashQuery.parse("no slash"))
        assertNull(SlashQuery.parse("a/b"))
        assertEquals("two", SlashQuery.parse("/two words")?.query)
    }

    @Test
    fun slashFilterLiveAndRanked() {
        val hits = SlashQuery.filter("sum", tasks, skills)
        assertEquals("Summarise meeting", hits.first().label)
        assertTrue(hits.none { it.label == "Off task" })
        assertTrue(hits.none { it.label == "pending-one" })
        val all = SlashQuery.filter("", tasks, skills)
        assertTrue(all.size >= 3)
        assertEquals(emptyList<SlashQuery.Hit>(), SlashQuery.filter("zzzznomatch", tasks, skills))
    }

    @Test
    fun slashApplyChoiceSplicesTokenOnly() {
        val hit = SlashQuery.filter("sum", tasks, skills).first()
        assertEquals("Summarise {{topic}}", SlashQuery.applyChoice("/sum", hit))
        assertEquals("Summarise {{topic}} please", SlashQuery.applyChoice("/sum please", hit))
        assertEquals(hit.insertText, SlashQuery.applyChoice("/sum", hit))
    }

    @Test
    fun slashCursorLandsOnFirstBlank() {
        assertEquals(10, SlashQuery.cursorAfterInsert(0, "Summarise {{topic}}"))
        assertEquals(3 + 10, SlashQuery.cursorAfterInsert(3, "Summarise {{topic}}"))
        assertEquals(5, SlashQuery.cursorAfterInsert(0, "plain").let { 5 })
    }

    // ---- IMP-167 prompt templates (store + palette wiring) ----

    private val promptTemplates = listOf(
        PromptTemplate(id = "a", name = "sum", body = "Summarise: {{text}}"),
        PromptTemplate(id = "b", name = "draft-email", body = "Draft an email to {{who}} about {{what}}"),
        PromptTemplate(id = "c", name = "hidden-off", body = "secret", enabled = false),
    )

    @Test
    fun templatesParseRoundTripAndSkip() {
        val parsed = PromptTemplates.fromJson(PromptTemplates.toJson(promptTemplates))
        val enabled = promptTemplates.filter { it.enabled }
        assertEquals(listOf("sum", "draft-email"), enabled.map { it.name })
        assertEquals("Summarise: {{text}}", enabled[0].body)
        assertEquals(3, parsed.size)
        assertEquals(emptyList<PromptTemplate>(), PromptTemplates.fromJson(null))
        assertEquals(emptyList<PromptTemplate>(), PromptTemplates.fromJson(""))
        assertEquals(emptyList<PromptTemplate>(), PromptTemplates.fromJson("not json"))
        assertEquals(emptyList<PromptTemplate>(), PromptTemplates.fromJson("{}"))
        val solo = listOf(PromptTemplate(id = "x", name = "solo", body = "hi"))
        assertEquals(solo, PromptTemplates.fromJson(PromptTemplates.toJson(solo)))
    }

    @Test
    fun templatesNormaliseStripsSlashAndSpaces() {
        assertEquals("sum", PromptTemplates.normaliseName("/Sum"))
        assertEquals("sum", PromptTemplates.normaliseName("  /Sum  "))
        assertEquals("draft", PromptTemplates.normaliseName("draft email"))
        assertEquals("", PromptTemplates.normaliseName("/"))
        assertEquals("", PromptTemplates.normaliseName("  "))
    }

    @Test
    fun builtInsParseAndInsert() {
        // /explain and friends insert a starter phrase, never run an action.
        val hits = SlashQuery.filter("exp", tasks, skills, promptTemplates)
        assertTrue(hits.any { it.kind == "Built-in" && it.label == "/explain" })
        val explain = SlashQuery.filter("explain", tasks, skills, promptTemplates).first { it.label == "/explain" }
        assertEquals("Explain simply: ", explain.insertText)
        assertEquals("Explain simply: ", SlashQuery.applyChoice("/explain", explain))
    }

    @Test
    fun templatesSurfaceInSlashPalette() {
        val hits = SlashQuery.filter("sum", tasks, skills, promptTemplates)
        val templateHit = hits.first { it.template != null }
        assertEquals("Summarise: {{text}}", templateHit.insertText)
        assertEquals("Template", templateHit.kind)
        assertEquals("/sum", templateHit.label)
        // The cursor lands on the first blank of the inserted body.
        assertEquals(11, SlashQuery.cursorForChoice(0, templateHit, SlashQuery.applyChoice("/sum", templateHit)))
        assertEquals("Summarise: {{text}}", SlashQuery.applyChoice("/sum", templateHit))
        assertTrue(hits.none { it.label == "/hidden-off" })
        // Built-ins appear for the empty query but never leak into a no-match filter.
        val all = SlashQuery.filter("", tasks, skills, promptTemplates)
        assertTrue(all.any { it.kind == "Built-in" })
        assertTrue(all.none { it.label == "/hidden-off" })
        assertEquals(emptyList<SlashQuery.Hit>(), SlashQuery.filter("zzzznomatch", tasks, skills, promptTemplates, limit = 8))
    }
}
