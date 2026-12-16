package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class RunInboxTest {
    @Test fun withdrawingOneMessageLeavesTheOthersInOrder() {
        val inbox = RunInbox()
        inbox.steer("a", "Change this one")
        inbox.steer("b", "Keep this one")
        assertTrue(inbox.withdrawSteer("a"))
        assertFalse(inbox.withdrawSteer("a"))
        assertEquals(listOf(RunInbox.UserSteer("b", "Keep this one")), inbox.takeSteers())
    }

    @Test fun withdrawingTheLastMessageClearsTheWakeup() {
        val inbox = RunInbox()
        inbox.steer("a", "Retract")
        assertTrue(inbox.withdrawSteer("a"))
        assertFalse(inbox.hasSteers())
        assertTrue(inbox.redirects.tryReceive().isFailure)
        assertTrue(inbox.close().isEmpty())
    }

    @Test fun consumedOrClosedMessagesCannotBeWithdrawn() {
        val consumed = RunInbox()
        consumed.steer("a", "Already handed to the model")
        assertEquals(1, consumed.takeSteers().size)
        assertFalse(consumed.withdrawSteer("a"))
        val closed = RunInbox()
        closed.steer("b", "Left for the next task")
        closed.close()
        assertFalse(closed.withdrawSteer("b"))
        assertEquals(listOf(RunInbox.UserSteer("b", "Left for the next task")), closed.handoffUnconsumed())
    }

    // What the computer appends belongs only to the current task; whether to retract is the computer's call: the phone side cannot retract it, and it still goes to the model
    @Test fun remoteSteersCannotBeWithdrawn() {
        val inbox = RunInbox()
        inbox.steerCurrent("r", "Added from computer")
        inbox.steer("p", "Phone interjection")
        assertFalse(inbox.withdrawSteer("r"))
        assertTrue(inbox.withdrawSteer("p"))
        assertTrue(inbox.hasSteers())
        assertEquals(listOf(RunInbox.UserSteer("r", "Added from computer", currentTaskOnly = true)), inbox.takeSteers())
    }

    @Test fun withdrawalAndModelPickupHaveOnlyOneWinner() {
        repeat(100) {
            val inbox = RunInbox()
            inbox.steer("a", "Original words")
            val withdrawn = AtomicBoolean()
            val editor = Thread { withdrawn.set(inbox.withdrawSteer("a")) }
            editor.start()
            val pickedUp = inbox.takeSteers()
            editor.join()
            assertEquals(1, (if (withdrawn.get()) 1 else 0) + pickedUp.size)
        }
    }

    /** Answers are all the user's own words: a marker that happens to carry small-app page values (pasted in) is still removed, never treated as a page value. */
    @Test fun answersDropPageValueMarks() = kotlinx.coroutines.test.runTest {
        val inbox = RunInbox()
        var got: String? = null
        inbox.bind(object : RunInbox.Handler {
            override suspend fun answer(text: String, askId: String?): Boolean { got = text; return true }
            override suspend fun confirm(choice: com.example.shiina.core.action.ConfirmChoice, askId: String?) = false
            override suspend fun handBack(result: com.example.shiina.core.tool.HandBack, askId: String?) = false
            override fun cancel() {}
        })
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("Need " + com.example.shiina.core.miniapp.PageValues.mark("two boxes"))))
        assertEquals("Need two boxes", got)
    }
}
