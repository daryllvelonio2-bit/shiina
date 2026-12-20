package com.example.shiina.core.frontdesk

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Small talk while work runs: a greeting is answered as a greeting, not as a
 * status report on whatever happens to be running. Turns that ask, need the
 * user, or finish keep the full board; a question waiting on the user stays
 * visible even for small talk, because the greeting may be its answer.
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
        assertNull(bg.render("Hi"))
        val asked = bg.render("what is it doing?")
        assertTrue(asked.orEmpty().contains("- task_id t1"))
        assertTrue(asked.orEmpty().contains("running"))
    }

    @Test fun queuedTaskDropsOffTheBoardForAGreeting() = runBlocking {
        val bg = background(listOf(view("t1", DeskTaskPhase.Queued)))
        assertNull(bg.render("hello"))
    }

    /** A waiting question survives small talk: the words may yet be its answer. */
    @Test fun needsYouStaysOnTheBoardForAGreeting() = runBlocking {
        val bg = background(listOf(view("t1", DeskTaskPhase.NeedsYou)))
        val out = bg.render("Hi")
        assertTrue(out.orEmpty().contains("- task_id t1"))
        assertTrue(out.orEmpty().contains("needs_you"))
    }

    /** And a small-talk turn still shows work that has finished, so it can be mentioned. */
    @Test fun finishedTaskStaysOnTheBoardForAGreeting() = runBlocking {
        val bg = background(listOf(view("t1", DeskTaskPhase.Done)))
        val out = bg.render("Hi")
        assertTrue(out.orEmpty().contains("- task_id t1"))
        assertTrue(out.orEmpty().contains("done"))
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
    }

    /** Every rendered line of every state, for the mixed small-talk board. */
    @Test fun smallTalkBoardListsOnlyKeptTasks() = runBlocking {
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
        assertEquals(
            listOf(
                "- task_id t-need · Open Calculator · needs_you · Opening Calculator",
                "- task_id t-done · Open Calculator · done · Opening Calculator",
                "- task_id t-fail · Open Calculator · failed · Opening Calculator",
                "- task_id t-stop · Open Calculator · cancelled · Opening Calculator",
            ),
            lines,
        )
    }
}
