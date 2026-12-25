package com.example.shiina.core.learn.teach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-101: pause gating, per-step delete and annotate on the teach trace. */
class TeachTrace101Test {
    private fun session(steps: List<TeachStep>, phase: TeachPhase = TeachPhase.Recording) =
        TeachSession(id = "a".repeat(32), goal = "search", phase = phase, steps = steps)

    private fun clicks(n: Int) = (1..n).map { i ->
        TeachStep(i, i, "com.x", "Search", TeachKind.Click, "Box$i", null, false, false, false)
    }

    @Test fun deleteRenumberAndAnnotateEditsSavedThreeSteps() {
        val s = session(clicks(4))
        assertTrue(TeachTrace.remove(s, 99) is TeachEdit.Missing)
        val afterDelete = (TeachTrace.remove(s, 2) as TeachEdit.Ok).session
        assertEquals(listOf(1, 2, 3), afterDelete.steps.map { it.id })
        assertEquals(listOf(1, 2, 3), afterDelete.steps.map { it.seq })
        val annotated = (TeachTrace.annotate(afterDelete, 3, "  check the result  ", null) as TeachEdit.Ok).session
        assertEquals("check the result", annotated.step(3)?.correction)
        val route = TeachRoute.fold(annotated.steps, setOf("com.android.launcher"), emptySet()) { it }
        assertEquals(3, route.steps.size)
        assertTrue(route.steps[2].text.contains("check the result"))
    }

    @Test fun pauseBlocksReduceResumeCollectsAgain() {
        val s = session(clicks(2), phase = TeachPhase.Paused)
        assertTrue(!s.phase.collects())
        assertTrue(s.phase.blocksTasks())
        val obs = TeachObservation(1L, TeachEventKind.Click, "com.x", "Search", "Box3", null, false, false, false, null)
        assertEquals(s.steps, TeachTrace.reduce(s, obs, "com.example.shiina").steps)
        val resumed = s.copy(phase = TeachPhase.Recording)
        assertEquals(3, TeachTrace.reduce(resumed, obs, "com.example.shiina").steps.size)
    }

    @Test fun annotateRefusesSensitiveNote() {
        val s = session(clicks(1))
        assertTrue(TeachTrace.annotate(s, 1, "verification code 123456", null) is TeachEdit.Secret)
        assertEquals(null, s.step(1)?.correction)
    }
}
