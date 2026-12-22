package com.example.shiina.core.frontdesk

import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3 talker remember (docs/memory-redesign-plan.md §6): the user's words are
 * verified first, then the host's 3-choice card decides; deny (or no
 * answer) dispatches nothing.
 */
class DeskRememberTest {

    private class FakePort : DeskTaskPort {
        val dispatched = mutableListOf<Triple<String, String, String>>()
        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome {
            dispatched += Triple(words, note, parentConversation)
            return DispatchOutcome.Started("t1")
        }
        override fun named(taskId: String, title: String) {}
        override fun state(taskId: String): StateFlow<TaskState>? = MutableStateFlow(TaskState.Idle)
        override fun queuePosition(taskId: String): Int? = null
        override fun steer(taskId: String, words: String): Boolean = false
        override fun answer(taskId: String, words: String): Boolean = false
        override fun cancel(taskId: String): Boolean = false
    }

    private val words = object : DeskWords {
        override fun said(fragment: String): String? =
            if (fragment in "please remember I like tea") "please remember I like tea" else null
        override fun saidNow(fragment: String): String? = said(fragment)
    }

    private fun executor(port: FakePort, choice: String?): DeskToolExecutor =
        DeskToolExecutor(port, DeskLedger(), words, { 0L }, "conv-1", onRemember = { choice })

    private fun args() = buildJsonObject {
        put("words", "please remember I like tea")
        put("quote", "please remember I like tea")
    }

    private fun status(o: kotlinx.serialization.json.JsonObject) =
        (o["status"] as? JsonPrimitive)?.contentOrNull

    @Test fun sessionChoiceDispatchesScopedSave() = runBlocking {
        val port = FakePort()
        val out = executor(port, "Save to this session").execute(DeskTools.REMEMBER, args())
        assertEquals("saved_session", status(out))
        assertEquals(1, port.dispatched.size)
        assertTrue(port.dispatched[0].second.contains("this session only"))
    }

    @Test fun globalChoiceDispatchesGlobalSave() = runBlocking {
        val port = FakePort()
        val out = executor(port, "Save globally").execute(DeskTools.REMEMBER, args())
        assertEquals("saved_globally", status(out))
        assertTrue(port.dispatched[0].second.contains("globally"))
    }

    @Test fun denyAndNoAnswerDispatchNothing() = runBlocking {
        val denied = FakePort()
        assertEquals("denied", status(executor(denied, "Deny").execute(DeskTools.REMEMBER, args())))
        assertTrue(denied.dispatched.isEmpty())
        val silent = FakePort()
        assertEquals("denied", status(executor(silent, null).execute(DeskTools.REMEMBER, args())))
        assertTrue(silent.dispatched.isEmpty())
        assertFalse(silent.dispatched.isNotEmpty())
    }

    @Test fun unverifiedWordsAreRejectedBeforeAsking() = runBlocking {
        val port = FakePort()
        var asked = false
        val exec = DeskToolExecutor(port, DeskLedger(), words, { 0L }, "conv-1", onRemember = { asked = true; "Save globally" })
        val out = exec.execute(
            DeskTools.REMEMBER,
            buildJsonObject { put("words", "something the user never said"); put("quote", "also fake") },
        )
        assertEquals("rejected", status(out))
        assertFalse(asked)
        assertTrue(port.dispatched.isEmpty())
    }
}
