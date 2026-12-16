package com.example.shiina.core.agent

import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressTest {
    @Test fun progressBlockMergesQuantityAndBoundaryWithoutLeakingIntoNarration() {
        val first = CompletionPlanBlock.extract("""
            <task_progress>{"criteria":["all 36 entries saved"],"metric":{"name":"saved","done":12,"total":36,"boundary":"entry 12"},"complete":false}</task_progress>
            keep saving
        """.trimIndent())
        assertEquals("keep saving", first.text)
        assertTrue(first.errors.isEmpty())
        val plan = CompletionPlan().apply(first.updates.single())
        assertEquals(listOf("all 36 entries saved"), plan.criteria)
        assertEquals(12, plan.metric?.done)
        assertEquals("entry 12", plan.metric?.boundary)
        assertFalse(plan.complete)

        val update = CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":36,"boundary":"entry 36"}}</task_progress>""")
        val done = plan.apply(update.updates.single())
        assertEquals(36, done.metric?.done)
        assertEquals(36, done.metric?.total)
        assertEquals("entry 36", done.metric?.boundary)
        assertTrue(done.complete)
        assertEquals("saved · 36/36 · entry 36", done.metric?.state()?.display)

        val event = RunEvent.decode(RunEvent.encode(done.event(7))) as RunEvent.Criteria
        assertEquals(RunEvent.Progress("saved", 36, 36, "entry 36"), event.progress)
        assertTrue(event.complete)
    }

    @Test fun explicitCriteriaCompletionDoesNotRequireAMetric() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"criteria":["goal answered"],"complete":true}</task_progress>done""")
        val plan = CompletionPlan().apply(parsed.updates.single())
        assertTrue(plan.complete)
        assertNull(plan.metric)
        assertEquals("done", parsed.text)
    }

    @Test fun invalidConfirmationsAndDuplicatesCannotAdvanceOrRefreshTheChecklist() {
        val events = mutableListOf<RunEvent>()
        val tracker = TaskProgressTracker({ 0L }, events::add)
        fun update(step: Int, json: String) = tracker.accept("<task_progress>$json</task_progress>", step)
        update(1, """{"criteria":["A","B"]}""")
        update(2, """{"confirmed":[{"id":1,"evidence":"observed A"}]}""")
        update(3, """{"confirmed":[{"id":3,"evidence":"out of range"}]}""")
        update(4, """{"confirmed":[{"id":2,"evidence":"  "}]}""")
        update(4, """{"criteria":["B","A"]}""")
        update(5, """{"confirmed":[{"id":1,"evidence":"A again"}]}""")
        assertEquals(3, events.filterIsInstance<RunEvent.State>().count { it.name == "task_progress_invalid" })
        assertEquals(2, events.filterIsInstance<RunEvent.Criteria>().size)
        assertEquals(GoalChecklist(listOf("A", "B"), setOf(1), true), tracker.state(5)?.goals)
        update(6, """{"confirmed":[{"id":2,"evidence":"observed B"}]}""")
        assertEquals(GoalChecklist(listOf("A", "B"), setOf(1, 2), false), tracker.state(10)?.goals)
        assertNull(tracker.pending(10))
        val saved = RunEvent.decode(RunEvent.encode(events.last())) as RunEvent.Criteria
        assertEquals(setOf(1, 2), saved.confirmedIds)
    }

    @Test fun subquantityForSingleGoalDoesNotFinishTheTask() {
        val tracker = TaskProgressTracker({ 0L }) {}
        tracker.accept("""<task_progress>{"criteria":["summarise five notes"],"metric":{"name":"read","scope":"part","done":4,"total":5}}</task_progress>""", 1)
        tracker.accept("""<task_progress>{"metric":{"done":5}}</task_progress>""", 2)
        assertFalse(tracker.plan.complete)
        tracker.accept("""summary done<task_progress>{"confirmed":[{"id":1,"evidence":"gave a three-point summary"}]}</task_progress>""", 3)
        assertTrue(tracker.plan.complete)
    }

    @Test fun malformedProgressIsRemovedAndReportedWithoutBreakingTheReply() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":-1}}</task_progress>continue""")
        assertEquals("continue", parsed.text)
        assertTrue(parsed.updates.isEmpty())
        assertTrue(parsed.errors.isNotEmpty())
        assertFalse(CompletionPlan().complete)
    }

    @Test fun incompleteProgressIsHiddenFromStreamingAndReportedAtTheEnd() {
        assertEquals("saved", CompletionPlanBlock.visible("saved<task_pro"))
        assertEquals("saved", CompletionPlanBlock.visible("saved<task_progress>{\"done\":"))
        assertEquals("beforeafter", CompletionPlanBlock.visible("before<task_progress>{\"done\":1}</task_progress>after"))
        val parsed = CompletionPlanBlock.extract("continue<task_progress>{\"done\":")
        assertEquals("continue", parsed.text)
        assertTrue(parsed.errors.any { "unclosed" in it })
    }

    @Test fun onlyRealNewDataResetsTheStreak() {
        val tracker = NewDataTracker()
        fun seen(text: String, verb: Verb = Verb.Observe) = tracker.after(verb, exec(text))
        assertFalse(seen("entry 1"))
        assertFalse(seen("entry 1"))
        assertEquals(1, tracker.stale)
        assertFalse(seen("entry 1", Verb.Tap)) // a non-collecting call neither resets nor increases the count
        assertEquals(1, tracker.stale)
        assertFalse(seen("entry 2", Verb.Scroll))
        assertEquals(0, tracker.stale)
        // A scroll or swipe that reads no new content does not count: a list still loading, or reaching the end and turning back, is a normal long scroll
        repeat(NewDataTracker.LIMIT * 2) { assertFalse(seen("entry 2", Verb.Scroll)); assertFalse(seen("entry 2", Verb.Swipe)) }
        assertEquals(0, tracker.stale)
        repeat(NewDataTracker.LIMIT - 1) { assertFalse(seen("entry 2")) }
        assertTrue(seen("entry 2"))
        assertEquals(NewDataTracker.LIMIT, tracker.stale)
    }

    @Test fun overlappingScreensWithAnyNewContentAreProgress() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.Scroll, exec("old entry\nnew entry 1")))
        assertFalse(tracker.after(Verb.Scroll, exec("new entry 1\nnew entry 2")))
        assertEquals(0, tracker.stale)
    }

    @Test fun newResultsFromOtherToolsAlsoResetTheStreak() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.Observe, exec("entry 1")))
        assertFalse(tracker.after(Verb.Observe, exec("entry 1")))
        assertEquals(1, tracker.stale)
        // A command producing new results, or a sub-agent handing back new work, means the task is still progressing; it must not count as a repeated collection
        assertFalse(tracker.after(Verb.RunCommand, exec("test 1 passed")))
        assertEquals(0, tracker.stale)
        assertFalse(tracker.after(Verb.Observe, exec("entry 1")))
        assertEquals(1, tracker.stale)
        assertFalse(tracker.after(Verb.SpawnAgent, exec("sub-agent: check complete")))
        assertEquals(0, tracker.stale)
        // Repeated collection results still add up
        repeat(NewDataTracker.LIMIT - 1) { assertFalse(tracker.after(Verb.Observe, exec("entry 1"))) }
        assertTrue(tracker.after(Verb.Observe, exec("entry 1")))
        assertEquals(NewDataTracker.LIMIT, tracker.stale)
    }

    @Test fun repeatedResultsFromOtherToolsDoNotResetTheStreak() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.RunCommand, exec("the same output")))
        assertFalse(tracker.after(Verb.Observe, exec("entry 1")))
        assertFalse(tracker.after(Verb.Observe, exec("entry 1")))
        assertEquals(1, tracker.stale)
        // A result identical to the last one is no progress: it neither resets nor increases the count
        assertFalse(tracker.after(Verb.RunCommand, exec("the same output")))
        assertEquals(1, tracker.stale)
        assertFalse(tracker.after(Verb.RunCommand, exec("the same output")))
        assertEquals(1, tracker.stale)
    }

    private fun exec(text: String) = ToolExecution(
        buildJsonObject { put("ok", true) },
        observations = listOf(Observation(ObsKind.Read, text, place = Place.app("example.app"))),
    )
}