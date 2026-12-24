package com.example.shiina.core.learn.teach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachVars185Test {
    private fun session(steps: List<TeachStep>) =
        TeachSession(id = "a".repeat(32), goal = "search", phase = TeachPhase.Reviewing, steps = steps)

    @Test fun setVariableMarksTypedStepAndRejectsSensitive() {
        val s = session(
            listOf(
                TeachStep(1, 1, "com.x", null, TeachKind.Type, "Search", null, false, false, false),
                TeachStep(2, 2, "com.x", null, TeachKind.Type, null, null, false, true, true),
            ),
        )
        val ok = TeachTrace.setVariable(s, 1, " Query ") as TeachEdit.Ok
        assertEquals("query", ok.session.step(1)?.varName)
        assertTrue(TeachTrace.setVariable(s, 2, "query") is TeachEdit.Secret)
        assertTrue(TeachTrace.setVariable(s, 99, "query") is TeachEdit.Missing)
        val cleared = TeachTrace.setVariable(ok.session, 1, "not a name!") as TeachEdit.Ok
        assertEquals(null, cleared.session.step(1)?.varName)
    }

    @Test fun lineAndDryRunSubstituteOnlyKnownValues() {
        val s = session(
            listOf(TeachStep(1, 1, "com.x", "Search", TeachKind.Type, "Box", null, false, false, false, varName = "query")),
        )
        val route = TeachRoute.fold(s.steps, setOf("com.android.launcher"), emptySet()) { it }
        assertEquals(listOf("1. [observed] typed {{query}} in \"Box\" (Search - com.x)"), TeachReplay.dryRun(route, emptyMap()))
        assertTrue(TeachReplay.dryRun(route, mapOf("query" to "cats")).single().contains("typed cats in"))
        assertEquals("cats and {{missing}}", teachSubstituteVars("{{query}} and {{missing}}", mapOf("query" to "cats")))
        // IMP-185: dryRun normalizes like verify/verifyText — padded and
        // mixed-case keys fill, a blank value never masquerades as filled.
        assertTrue(TeachReplay.dryRun(route, mapOf(" Query " to " cats ")).single().contains("typed cats in"))
        assertEquals(
            listOf("1. [observed] typed {{query}} in \"Box\" (Search - com.x)"),
            TeachReplay.dryRun(route, mapOf("query" to "   ")),
        )
    }

    @Test fun variablesListedInFirstUseOrder() {
        val s = session(
            listOf(
                TeachStep(1, 1, "com.x", null, TeachKind.Type, null, null, false, false, false, varName = "query"),
                TeachStep(2, 2, "com.x", null, TeachKind.Type, null, null, false, false, false, varName = "query"),
                TeachStep(3, 3, "com.x", null, TeachKind.Type, null, null, false, false, false, varName = "city"),
            ),
        )
        assertEquals(listOf("query", "city"), TeachReplay.variables(s))
    }

    @Test fun setVariableRejectsNonTypeSteps() {
        val s = session(
            listOf(TeachStep(1, 1, "com.x", "Search", TeachKind.Click, "Go", null, false, false, false)),
        )
        assertTrue(TeachTrace.setVariable(s, 1, "query") is TeachEdit.Secret)
        assertEquals(null, s.step(1)?.varName)
    }

    @Test fun extractVarsFindsPlaceholdersInFirstUseOrder() {
        assertEquals(listOf("query", "city"), teachExtractVars("Search {{query}} near {{City}} then {{query}} again"))
        // IMP-185: variablesIn lowercases like teachExtractVars so a saved
        // skill declaring {{Query}} and {{QUERY}} prompts one field, not two.
        assertEquals(listOf("query"), TeachReplay.variablesIn("Search {{Query}} then {{QUERY}}"))
        assertEquals(listOf("basedir"), TeachReplay.variablesIn("cd {{baseDir}}"))
        assertEquals(emptyList<String>(), teachExtractVars("no placeholders {query} here"))
        assertEquals(emptyList<String>(), teachExtractVars(""))
    }

    @Test fun verifyReportsMissingAndBlankValues() {
        val s = session(
            listOf(
                TeachStep(1, 1, "com.x", "Search", TeachKind.Type, "Box", null, false, false, false, varName = "query"),
                TeachStep(2, 2, "com.x", "Search", TeachKind.Type, "City", null, false, false, false, varName = "city"),
            ),
        )
        val route = TeachRoute.fold(s.steps, setOf("com.android.launcher"), emptySet()) { it }
        val declared = TeachReplay.variables(s)

        val empty = TeachReplay.verify(route, declared, emptyMap())
        assertEquals(declared, empty.missing)
        assertTrue(!empty.ok)
        assertTrue(empty.lines.joinToString("\n").contains("typed {{query}} in"))

        // A blank test value counts as missing, never as filled.
        val blank = TeachReplay.verify(route, declared, mapOf("query" to "cats", "city" to "  "))
        assertEquals(listOf("city"), blank.missing)
        assertTrue(!blank.ok)

        val full = TeachReplay.verify(route, declared, mapOf("query" to "cats", "city" to "Manila"))
        assertTrue(full.ok)
        assertEquals(emptyList<String>(), full.missing)
        val joined = full.lines.joinToString("\n")
        assertTrue(joined.contains("typed cats in"))
        assertTrue(joined.contains("typed Manila in"))
        assertTrue(!joined.contains("{{"))
    }

    @Test fun verifyTextSubstitutesOnlySuppliedValues() {
        val text = "Search {{query}} for news about {{topic}}."
        val partial = TeachReplay.verifyText(text, mapOf("query" to "cats"))
        assertEquals(listOf("topic"), partial.missing)
        assertTrue(!partial.ok)
        assertEquals(listOf("Search cats for news about {{topic}}."), partial.lines)

        val full = TeachReplay.verifyText(text, mapOf("query" to "cats", "topic" to "dogs"))
        assertTrue(full.ok)
        assertEquals(listOf("Search cats for news about dogs."), full.lines)
    }

    @Test fun verify185GuardsUndeclaredAndSubstituteNormalizes() {
        // teachSubstituteVars normalizes keys/values like verify/verifyText.
        assertEquals("cats", teachSubstituteVars("{{Query}}", mapOf(" QUERY " to " cats ")))
        assertEquals("{{query}}", teachSubstituteVars("{{query}}", mapOf("query" to "   ")))

        val s = session(
            listOf(TeachStep(1, 1, "com.x", "Search", TeachKind.Type, "Box", null, false, false, false, varName = "Query")),
        )
        // Persisted mixed-case varName prompts one lowercase field.
        assertEquals(listOf("query"), TeachReplay.variables(s))

        val route = TeachRoute.fold(s.steps, setOf("com.android.launcher"), emptySet()) { it }
        // verify() must not pass while a step still holds an undeclared placeholder.
        val undeclared = TeachReplay.verify(route, emptyList(), mapOf("query" to "cats"))
        assertEquals(emptyList<String>(), undeclared.missing)
        assertTrue(!undeclared.ok)
        // With the declared value supplied the dry-run passes and fills.
        val filled = TeachReplay.verify(route, TeachReplay.variables(s), mapOf("query" to "cats"))
        assertTrue(filled.ok)
        assertTrue(filled.lines.joinToString("\n").contains("typed cats in"))
    }
}
