package com.example.shiina.core.learn.teach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-101: pause gating, per-step delete and annotate on the teach trace. */
class TeachTrace101Test {
    private fun session(steps: List<TeachStep>, phase: TeachPhase = TeachPhase.Recording) =
        TeachSession(id = "a".repeat(32), goal = "search", phase = phase, steps = steps)

    private fun clicks(n: Int) = (1..n).map { i ->
        TeachStep(
            id = i,
            atMs = i * 1000L,
            packageName = "com.x",
            window = "Search",
            kind = TeachKind.Click,
            nodeName = "Box$i",
            viewId = null,
            insufficient = false,
            sensitiveOmitted = false,
            needsClarification = false,
        )
    }

    @Test fun deleteAndAnnotateEditSavedSteps() {
        val s = session(clicks(4))
        // remove() is a plain filter: unknown ids are a no-op, ids keep their values.
        assertEquals(s.steps, TeachTrace.remove(s, 99).steps)
        val afterDelete = TeachTrace.remove(s, 2)
        assertEquals(listOf(1, 3, 4), afterDelete.steps.map { it.id })
        val annotated = (TeachTrace.annotate(afterDelete, 3, "  check the result  ", null) as TeachEdit.Ok).session
        assertEquals("check the result", annotated.step(3)?.correction)
        val route = TeachRoute.fold(annotated.steps, setOf("com.android.launcher"), emptySet()) { it }
        assertEquals(3, route.steps.size)
        assertTrue(route.steps.any { it.text.contains("check the result") })
    }

    @Test fun pauseBlocksReduceResumeCollectsAgain() {
        val s = session(clicks(2), phase = TeachPhase.Paused)
        assertFalse(s.phase.collects())
        assertTrue(s.phase.blocksTasks())
        val obs = TeachObservation(
            atMs = 10_000L,
            kind = TeachEventKind.Click,
            packageName = "com.x",
            className = "Search",
            title = "Search",
            text = "Box3",
            description = null,
            viewId = null,
            password = false,
            displayId = TEACH_MAIN_DISPLAY,
        )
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
