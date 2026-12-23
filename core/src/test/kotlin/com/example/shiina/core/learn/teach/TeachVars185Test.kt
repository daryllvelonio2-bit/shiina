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
}
