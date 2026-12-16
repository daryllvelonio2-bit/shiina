package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerCarryTest {
    private val table = "| version | Status | End of support |\n|---|---|---|\n| 3.13 | Security updates only | 2029-10 |\n| 3.12 | Security updates only | 2028-10 |"

    @Test fun shortNoteIsNotABody() {
        assertTrue(!AnswerCarry.isBody("Let me open the download page first"))
        assertTrue(AnswerCarry.isBody(table))
        assertTrue(AnswerCarry.isBody("Found these models:\n- A,299 yuan\n- B,349 yuan"))
        assertTrue(AnswerCarry.isBody("1. A\n2. B"))
    }

    // A multi-line, very long progress note is not body text: it must not be attached in front of the answer
    @Test fun multiLineProgressNoteIsNotABody() {
        val note = "Opened Settings.\nNow check the connected network name and signal strength listed on the WLAN page, confirm it is the same network the user mentioned, then decide whether to switch to another network or forget the current one and reconnect."
        assertTrue(!AnswerCarry.isBody(note))
        assertEquals("Connected to the home network.", AnswerCarry.merge(note, "Connected to the home network."))
    }

    @Test fun bodyMissingFromTheAnswerIsPutInFront() {
        assertEquals("$table\n\nThe table above lists both versions.", AnswerCarry.merge(table, "The table above lists both versions."))
    }

    @Test fun answerThatAlreadyHasTheBodyIsKept() {
        val full = "Python versions:\n$table\nBoth are still within their support periods."
        assertEquals(full, AnswerCarry.merge(table, full))
        assertEquals("Done", AnswerCarry.merge("Let me open the download page first", "Done"))
        assertEquals("Done", AnswerCarry.merge(null, "Done"))
    }

    // Full loop: the table sits beside the last call and the finish only says "as above", so the delivered answer carries the table (same when rejected by verification and resubmitted); an intervening call without body text breaks the carry
    @Test fun loopCarriesTheBodyWrittenWithTheLastCall() = runTest {
        fun withText(id: String, text: String) = ModelReply(listOf(Part.Text(text), Part.ToolCall(id, "phone_list_apps", "{}")), StopReason.ToolUse, null)
        val bare = ModelReply(listOf(Part.ToolCall("c2", "phone_list_apps", "{}")), StopReason.ToolUse, null)
        val carried = AgentLoop(FakeModel(withText("c1", table), answerReply("Listed as requested; see the table above."), repeatLast = true), toolDispatcher(FakeScreen()), "BASE")
            .run("List the support status of Python versions").let { it as? TaskState.Succeeded ?: error("ended as $it") }
        assertEquals("$table\n\nListed as requested; see the table above.", carried.answer)

        val stale = AgentLoop(FakeModel(withText("c1", table), bare, answerReply("Done"), repeatLast = true), toolDispatcher(FakeScreen()), "BASE")
            .run("List the support status of Python versions").let { it as? TaskState.Succeeded ?: error("stale ended as $it") }
        assertEquals("Done", stale.answer)
    }
}
