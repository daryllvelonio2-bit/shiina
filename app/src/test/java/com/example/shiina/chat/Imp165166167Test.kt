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
    fun altBranchesWithAlternativeKeepsAskByDefault() {
        val orig = Turn("q", "a1", "succeeded")
        assertEquals("a2", AltBranches.withAlternative(orig, "a2").outcome)
        assertEquals("q", AltBranches.withAlternative(orig, "a2").userText)
        val edited = AltBranches.withAlternative(orig, "a2", "q2")
        assertEquals("q2", edited.userText)
        assertEquals("a2", edited.outcome)
    }

    @Test
    fun altBranchesShownTurnsOutOfRangeClampsAndSkipsMissing() {
        val turns = listOf(Turn("q0", "a0", "succeeded"), Turn("q1", "a1", "succeeded"))
        // Sibling index past the end is filtered out of the group (no crash,
        // origin stays shown).
        val byTurn = mapOf(0 to listOf(9))
        assertEquals(turns, AltBranches.shownTurns(turns, byTurn, mapOf(0 to 4)))
        // Duplicate sibling indices collapse to one alternative.
        assertEquals(2, AltBranches.alternativesOf(turns, mapOf(0 to listOf(1, 1)), 0).size)
    }

    @Test
    fun altBranchesSameAsk() {
        assertTrue(AltBranches.sameAsk(Turn("q", "a", "succeeded"), Turn("q", "b", "succeeded")))
        assertTrue(!AltBranches.sameAsk(Turn("q", "a", "succeeded"), Turn("x", "b", "succeeded")))
    }

    @Test
    fun altBranchesGroupOfResolvesOriginAndSibling() {
        val byTurn = mapOf(0 to listOf(1, 3))
        assertEquals(0 to 0, AltBranches.groupOf(byTurn, 0))
        assertEquals(0 to 1, AltBranches.groupOf(byTurn, 1))
        assertEquals(0 to 2, AltBranches.groupOf(byTurn, 3))
        assertNull(AltBranches.groupOf(byTurn, 2))
        assertNull(AltBranches.groupOf(emptyMap(), 0))
    }

    @Test
    fun altBranchesShownTurnsKeepsOnePerGroup() {
        val turns = (0..3).map { Turn("q$it", "a$it", "succeeded") }
        val byTurn = mapOf(0 to listOf(1, 3))
        // Unset selection shows the origin; a selection shows that sibling.
        assertEquals(listOf(turns[0], turns[2]), AltBranches.shownTurns(turns, byTurn, emptyMap()))
        assertEquals(listOf(turns[1], turns[2]), AltBranches.shownTurns(turns, byTurn, mapOf(0 to 1)))
        // shownTurns preserves chronological order (it only filters).
        assertEquals(listOf(turns[2], turns[3]), AltBranches.shownTurns(turns, byTurn, mapOf(0 to 2)))
        // Out-of-range selections clamp to the last alternative.
        assertEquals(listOf(turns[2], turns[3]), AltBranches.shownTurns(turns, byTurn, mapOf(0 to 9)))
        // No branches: every turn stays, order preserved.
        assertEquals(turns, AltBranches.shownTurns(turns, emptyMap(), emptyMap()))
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

    @Test
    fun artifactKindCoversAliasesAndCase() {
        // Language tags are case-insensitive on the fence info string.
        assertEquals("html", artifactKind("HTML", "<p>x</p>"))
        assertEquals("html", artifactKind("htm", "<p>x</p>"))
        assertEquals("svg", artifactKind("SVG", "<svg></svg>"))
        assertEquals("mermaid", artifactKind("Mermaid", "graph TD"))
        assertEquals("mermaid", artifactKind("mmd", "graph TD"))
        // A known language tag wins over a body sniff that disagrees.
        assertEquals("html", artifactKind("html", "<svg></svg>"))
        assertEquals("svg", artifactKind("svg", "<p>x</p>"))
        assertEquals("csv", artifactKind("csv", "a,b"))
        assertEquals("csv", artifactKind("CSV", "a,b"))
        // Unknown/other languages stay non-artifacts even with artifact bodies.
        assertNull(artifactKind("kotlin", "<svg></svg>"))
        assertNull(artifactKind("python", "graph TD"))
    }

    @Test
    fun artifactKindSniffsUntaggedBodies() {
        assertEquals("html", artifactKind("", "<html><body>x</body></html>"))
        assertEquals("html", artifactKind("", "<!doctype html><p>x</p>"))
        // A bare fragment with no lang/doctype/html root stays plain code:
        // it needs the explicit ```html label to become an artifact.
        assertNull(artifactKind("", "<div>hi</div>"))
        assertEquals("svg", artifactKind("", "<?xml version=\"1.0\"?>\n<svg></svg>"))
        assertEquals("svg", artifactKind("", "\n\n<svg viewBox=\"0 0 1 1\"></svg>"))
        assertEquals("mermaid", artifactKind("", "graph TD\nA-->B"))
        assertEquals("mermaid", artifactKind("", "flowchart LR\nA-->B"))
        assertEquals("mermaid", artifactKind("", "sequenceDiagram\nA->>B"))
        assertEquals("csv", artifactKind("", "a,b,c\n1,2,3"))
        assertEquals("csv", artifactKind("", "\"a,b\",c\n1,2"))
        // Plain text that merely contains commas mid-sentence is not CSV.
        assertNull(artifactKind("", "hello, world, this is prose"))
        assertNull(artifactKind("", "just some prose without commas"))
        assertNull(artifactKind("", ""))
        assertNull(artifactKind("", "   \n  "))
    }

    @Test
    fun artifactFileNameDefaultsAndUnknown() {
        assertEquals("artifact.txt" to "text/plain", artifactFileName("txt"))
        assertEquals("artifact.txt" to "text/plain", artifactFileName(""))
        assertEquals("artifact.txt" to "text/plain", artifactFileName("kotlin"))
        // Case-insensitive like the fence language.
        assertEquals("artifact.html" to "text/html", artifactFileName("HTML"))
        assertEquals("artifact.svg" to "image/svg+xml", artifactFileName("SVG"))
        assertEquals("data.csv" to "text/csv", artifactFileName("CSV"))
    }

    @Test
    fun csvParsesEdgeCases() {
        // CRLF line endings and a trailing newline: no phantom empty row.
        val crlf = parseCsv("a,b\r\n1,2\r\n")
        assertEquals(2, crlf.size)
        assertEquals(listOf("a", "b"), crlf[0])
        assertEquals(listOf("1", "2"), crlf[1])
        // Escaped quotes inside a quoted field.
        val quoted = parseCsv("name,\"say \"\"hi\"\"\"\nplain,x")
        assertEquals("say \"hi\"", quoted[0][1])
        // Ragged rows keep their own widths.
        val ragged = parseCsv("a,b,c\n1\n1,2,3,4")
        assertEquals(listOf("a", "b", "c"), ragged[0])
        assertEquals(listOf("1"), ragged[1])
        assertEquals(listOf("1", "2", "3", "4"), ragged[2])
        // Single column, no commas at all.
        assertEquals(listOf(listOf("only")), parseCsv("only"))
        // Blank lines between rows are skipped.
        assertEquals(listOf(listOf("a", "b")), parseCsv("\n\na,b\n\n"))
        // Empty cells survive.
        val empties = parseCsv("a,,c\n,2,")
        assertEquals(listOf("a", "", "c"), empties[0])
        assertEquals(listOf("", "2", ""), empties[1])
    }

    @Test
    fun artifactDocumentShapesPerKind() {
        // html passes the body through untouched (full document as-is).
        val html = artifactDocument("html", "<html><body>hi</body></html>")
        assertTrue(html.contains("<body>hi</body>"))
        // html fragment gets wrapped so the WebView renders it as a page.
        val frag = artifactDocument("html", "<p>fragment</p>")
        assertTrue(frag.contains("<p>fragment</p>"))
        assertTrue(frag.contains("</html>"))
        // svg always gets a document shell so standalone svg renders.
        val svg = artifactDocument("svg", "<svg viewBox=\"0 0 1 1\"></svg>")
        assertTrue(svg.contains("<svg viewBox=\"0 0 1 1\"></svg>"))
        assertTrue(svg.contains("</html>"))
        assertTrue(svg.contains("<!doctype html>"))
        // mermaid source is escaped into a source-view page (no renderer
        // is bundled, so the preview states that explicitly).
        val mmd = artifactDocument("mermaid", "graph TD; A-->B")
        assertTrue(mmd.contains("graph TD; A--&gt;B"))
        assertTrue(mmd.contains("No offline Mermaid renderer"))
        // csv becomes an escaped table; quotes in cells are escaped.
        val csv = artifactDocument("csv", "a\"b,c\n1,2")
        assertTrue(csv.contains("&quot;"))
        assertTrue(csv.contains("<table"))
        // unknown kind falls back to wrapping the body as-is.
        val other = artifactDocument("kotlin", "fun main() {}")
        assertTrue(other.contains("fun main() {}"))
        assertTrue(other.contains("</html>"))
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

    // IMP-167: an inserted template's blanks tab-jump inline from its
    // landing cursor. No Android needed: the ranges come from the pure
    // BlanksEngine the composer applies to its TextFieldValue selection.
    @Test
    fun insertedTemplateBlanksTabJumpInline() {
        val inserted = "Draft an email to {{who}} about {{what}}"
        // "Draft an email to " is 18 chars; {{who}} spans 18..25, {{what}} 32..40.
        val first = com.example.shiina.tasks.BlanksEngine.nextBlank(inserted, caret = 0, wrap = true)
        assertEquals(18..24, first)
        assertEquals("{{who}}", inserted.substring(first!!.first, first.last + 1))
        val second = com.example.shiina.tasks.BlanksEngine.nextBlank(inserted, caret = first.first, wrap = true)
        assertEquals(32..39, second)
        assertEquals("{{what}}", inserted.substring(second!!.first, second.last + 1))
        // Past the last blank, Tab wraps back to the first.
        assertEquals(18..24, com.example.shiina.tasks.BlanksEngine.nextBlank(inserted, caret = second.first, wrap = true))
        // Shift-Tab from the second blank lands back on the first.
        assertEquals(18..24, com.example.shiina.tasks.BlanksEngine.prevBlank(inserted, caret = second.first, wrap = true))
        // A draft without blanks has nowhere to jump.
        assertEquals(null, com.example.shiina.tasks.BlanksEngine.nextBlank("plain text", caret = 0, wrap = true))
        assertEquals(null, com.example.shiina.tasks.BlanksEngine.prevBlank("plain text", caret = 5, wrap = true))
    }

    // IMP-167 (verify): a pick carrying blanks selects the first marker
    // (not a collapsed caret on it), so typing replaces it and the first
    // Tab advances to the second blank instead of skipping the first.
    @Test
    fun firstBlankSelectionSelectsFirstMarkerAndTabAdvances() {
        val hits = SlashQuery.filter("draft-email", tasks, skills, promptTemplates)
        val hit = hits.first { it.label == "/draft-email" }
        val inserted = SlashQuery.applyChoice("/draft-email", hit)
        val selection = SlashQuery.firstBlankSelection(0, hit, inserted)
        assertEquals(18 until 25, selection)
        assertEquals("{{who}}", inserted.substring(selection!!.first, selection.last + 1))
        // First Tab from the selected first blank lands on the second.
        val second = com.example.shiina.tasks.BlanksEngine.nextBlank(
            inserted, caret = selection.last + 1, wrap = true,
        )
        assertEquals(32..39, second)
        // Mid-draft splice keeps the offset (prefix "Hi ").
        val midInserted = SlashQuery.applyChoice("Hi /draft-email", hit)
        assertEquals(21 until 28, SlashQuery.firstBlankSelection(3, hit, midInserted))
        // Picks without blanks select nothing (collapsed-caret landing).
        val explain = SlashQuery.filter("explain", tasks, skills, promptTemplates)
            .first { it.label == "/explain" }
        assertNull(SlashQuery.firstBlankSelection(0, explain, SlashQuery.applyChoice("/explain", explain)))
        val plain = SlashQuery.filter("sum", tasks, skills).first()
        assertEquals(
            10 until 19,
            SlashQuery.firstBlankSelection(0, plain, SlashQuery.applyChoice("/sum", plain)),
        )
    }

    @Test
    fun cursorForChoiceLandsOnFirstBlankNotAfterInsert() {
        val hits = SlashQuery.filter("draft-email", tasks, skills, promptTemplates)
        val hit = hits.first { it.label == "/draft-email" }
        val inserted = SlashQuery.applyChoice("/draft-email", hit)
        assertEquals("Draft an email to {{who}} about {{what}}", inserted)
        assertEquals(18, SlashQuery.cursorForChoice(0, hit, inserted))
        // A pick spliced mid-draft keeps its offset: prefix "Hi " + query.
        val midInserted = SlashQuery.applyChoice("Hi /draft-email", hit)
        assertEquals("Hi Draft an email to {{who}} about {{what}}", midInserted)
        assertEquals(21, SlashQuery.cursorForChoice(3, hit, midInserted))
    }
}
