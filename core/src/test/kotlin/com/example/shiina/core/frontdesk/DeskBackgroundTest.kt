package com.example.shiina.core.frontdesk

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Small talk while work runs: a greeting is answered as a greeting, not as a
 * status report on whatever happens to be running. Small talk carries no
 * board in any state, plus an explicit greeting-only instruction (a waiting
 * task still gets the words directly as its answer via the task route);
 * turns that ask, need the user, or finish keep the full board.
 */
class DeskBackgroundTest {

    private fun view(taskId: String, state: DeskTaskPhase) = DeskTaskView(
        taskId = taskId, title = "Open Calculator", state = state,
        line = "Opening Calculator", position = null,
    )

    private fun background(views: List<DeskTaskView>) =
        deskBackground(tasks = { views }, memory = { null }, miniApps = { null })

    @Test fun greetingWordsAreSmallTalk() {
        assertTrue(DeskBackground.isSmallTalk("Hi"))
        assertTrue(DeskBackground.isSmallTalk("hi there"))
        assertTrue(DeskBackground.isSmallTalk("  Hello!  "))
        assertTrue(DeskBackground.isSmallTalk("thanks"))
        assertTrue(DeskBackground.isSmallTalk("ok"))
        assertTrue(DeskBackground.isSmallTalk("good morning"))
    }

    @Test fun questionsAndRequestsAreNotSmallTalk() {
        assertFalse(DeskBackground.isSmallTalk("hi, open the calculator"))
        assertFalse(DeskBackground.isSmallTalk("how are you?"))
        assertFalse(DeskBackground.isSmallTalk("Her name is Anna"))
        assertFalse(DeskBackground.isSmallTalk("Open Calculator"))
        assertFalse(DeskBackground.isSmallTalk(""))
    }

    @Test fun runningTaskDropsOffTheBoardForAGreeting() = runBlocking {
        val bg = background(listOf(view("t1", DeskTaskPhase.Running)))
        val greeted = bg.render("Hi").orEmpty()
        assertFalse(greeted.contains("- task_id"))
        assertTrue(greeted.contains("greeting or small talk"))
        val asked = bg.render("what is it doing?")
        assertTrue(asked.orEmpty().contains("- task_id t1"))
        assertTrue(asked.orEmpty().contains("running"))
    }

    @Test fun queuedTaskDropsOffTheBoardForAGreeting() = runBlocking {
        val bg = background(listOf(view("t1", DeskTaskPhase.Queued)))
        assertFalse(bg.render("hello").orEmpty().contains("- task_id"))
    }

    /** Even a waiting task leaves the board for small talk: if the words were
     * its answer, the task route delivered them before this desk turn existed. */
    @Test fun needsYouTaskDropsOffTheBoardForAGreeting() = runBlocking {
        val bg = background(listOf(view("t1", DeskTaskPhase.NeedsYou)))
        val out = bg.render("Hi").orEmpty()
        assertFalse(out.contains("- task_id t1"))
        assertTrue(out.contains("greeting or small talk"))
    }

    /** Finished work likewise: a greeting is not a results summary. */
    @Test fun finishedTaskDropsOffTheBoardForAGreeting() = runBlocking {
        val bg = background(listOf(view("t1", DeskTaskPhase.Done)))
        val out = bg.render("Hi").orEmpty()
        assertFalse(out.contains("- task_id t1"))
    }

    /** The board still renders every task for a normal turn. */
    @Test fun normalTurnKeepsTheFullBoard() = runBlocking {
        val views = listOf(
            view("t1", DeskTaskPhase.Running),
            view("t2", DeskTaskPhase.NeedsYou),
            view("t3", DeskTaskPhase.Done),
        )
        val out = background(views).render("open the other one too")!!
        assertTrue(out.contains("- task_id t1"))
        assertTrue(out.contains("- task_id t2"))
        assertTrue(out.contains("- task_id t3"))
        assertFalse(out.contains("greeting or small talk"))
    }

    /** No state survives small talk: the turn carries the instruction only. */
    @Test fun greetingTurnCarriesNoBoardAtAll() = runBlocking {
        val views = listOf(
            view("t-run", DeskTaskPhase.Running),
            view("t-queue", DeskTaskPhase.Queued),
            view("t-need", DeskTaskPhase.NeedsYou),
            view("t-done", DeskTaskPhase.Done),
            view("t-fail", DeskTaskPhase.Failed),
            view("t-stop", DeskTaskPhase.Cancelled),
        )
        val out = background(views).render("hey")!!
        val lines = out.lineSequence().filter { it.startsWith("- task_id") }.toList()
        assertEquals(emptyList<String>(), lines)
        assertTrue(out.contains("greeting or small talk"))
    }
}
