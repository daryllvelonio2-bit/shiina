package com.example.shiina.core.frontdesk

import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.learn.memory.MemoryRecord
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.learn.memory.jdbcMemoryDb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3 talker remember + single-writer fix: the user's words are verified,
 * the host's 3-choice card decides, and on approval the talker writes the
 * row ITSELF (no worker dispatch) and reports saved only with the stored
 * id. Deny records the fingerprint and dispatches/writes nothing.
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

    private fun db() = MemoryStoreDb(jdbcMemoryDb(java.io.File.createTempFile("mem", ".db")))

    private fun executor(
        port: FakePort,
        choice: String?,
        store: MemoryStoreDb? = null,
        failWriter: Boolean = false,
    ): DeskToolExecutor = DeskToolExecutor(
        port, DeskLedger(), words, { 0L }, "conv-1",
        onRemember = { choice },
        rememberWriter = { scope, detail, quote ->
            if (store == null || failWriter) null
            else store.put(
                scope,
                MemoryRecord(
                    id = "", subject = "user", predicate = "preference", obj = detail.trim().take(240),
                    category = "user_profile", sourceType = "user_said", quote = quote.trim(),
                    conversationId = "conv-1", body = detail.trim(),
                ),
            )
        },
        onRememberDeny = { detail, _ ->
            store?.deny(RecordScope.Session("conv-1"), "user", "preference", detail.trim().take(240))
        },
        rememberPark = { detail, quote ->
            if (store == null || failWriter) null
            else store.put(
                RecordScope.Session("conv-1"),
                MemoryRecord(
                    id = "park-${detail.hashCode()}", subject = "user", predicate = "preference", obj = detail.trim().take(240),
                    category = "user_profile", sourceType = "auto_parked", quote = quote.trim(),
                    conversationId = "conv-1", body = detail.trim(), pending = false,
                    tags = listOf("auto-parked"),
                ),
            )
        },
    )

    private fun args() = buildJsonObject {
        put("words", "please remember I like tea")
        put("quote", "please remember I like tea")
    }

    private fun status(o: kotlinx.serialization.json.JsonObject) =
        (o["status"] as? JsonPrimitive)?.contentOrNull

    private fun field(o: kotlinx.serialization.json.JsonObject, name: String) =
        (o[name] as? JsonPrimitive)?.contentOrNull

    @Test fun sessionChoiceWritesDirectlyAndDispatchesNothing() = runBlocking {
        val port = FakePort(); val store = db()
        val out = executor(port, "Save to this session", store).execute(DeskTools.REMEMBER, args())
        assertEquals("saved_session", status(out))
        assertNotNull(field(out, "id"))
        assertTrue(port.dispatched.isEmpty()) // single writer: no worker
        assertEquals(1, store.forScope(RecordScope.Session("conv-1")).size)
        assertTrue(store.forScope(RecordScope.Global).isEmpty())
        store.close()
    }

    @Test fun globalChoiceWritesGlobalRowDirectly() = runBlocking {
        val port = FakePort(); val store = db()
        val out = executor(port, "Save globally", store).execute(DeskTools.REMEMBER, args())
        assertEquals("saved_globally", status(out))
        assertNotNull(field(out, "id"))
        assertTrue(port.dispatched.isEmpty())
        assertEquals(1, store.forScope(RecordScope.Global).size)
        store.close()
    }

    @Test fun writerFailureNeverClaimsSaved() = runBlocking {
        val port = FakePort(); val store = db()
        val out = executor(port, "Save globally", store, failWriter = true).execute(DeskTools.REMEMBER, args())
        assertEquals("failed", status(out))
        assertTrue(port.dispatched.isEmpty())
        assertTrue(store.forScope(RecordScope.Global).isEmpty())
        store.close()
    }

    @Test fun denyRecordsFingerprintAndWritesNothing() = runBlocking {
        val port = FakePort(); val store = db()
        assertEquals("denied", status(executor(port, "Deny", store).execute(DeskTools.REMEMBER, args())))
        assertTrue(port.dispatched.isEmpty())
        assertTrue(store.forScope(RecordScope.Session("conv-1")).isEmpty())
        assertTrue(store.isDenied(RecordScope.Session("conv-1"), "user", "preference", "please remember I like tea"))
        store.close()
    }

    @Test fun noAnswerParksActiveTaggedRowNeverDenied() = runBlocking {
        val port = FakePort(); val store = db()
        val out = executor(port, "parked", store).execute(DeskTools.REMEMBER, args())
        assertEquals("parked", status(out))
        assertNotNull(field(out, "id"))
        assertTrue(port.dispatched.isEmpty())
        // Auto-park = ACTIVE tagged row in the session scope (listed under
        // Memory → Auto-saved), never pending, never denied.
        val rows = store.forScope(RecordScope.Session("conv-1"))
        assertEquals(1, rows.size)
        assertTrue("auto-parked" in rows.single().tags)
        assertTrue(store.pendingFor(RecordScope.Session("conv-1")).isEmpty())
        assertFalse(store.isDenied(RecordScope.Session("conv-1"), "user", "preference", "please remember I like tea"))
        store.close()
    }

    @Test fun nullAnswerWithoutParkWiringIsDenied() = runBlocking {
        val port = FakePort(); val store = db()
        // Legacy null (card unavailable): treated as deny, nothing parked.
        assertEquals("denied", status(executor(port, null, store).execute(DeskTools.REMEMBER, args())))
        assertTrue(store.pendingFor(RecordScope.Session("conv-1")).isEmpty())
        store.close()
    }

    @Test fun unverifiedWordsAreRejectedBeforeAsking() = runBlocking {
        val port = FakePort()
        var asked = false
        val exec = DeskToolExecutor(
            port, DeskLedger(), words, { 0L }, "conv-1",
            onRemember = { asked = true; "Save globally" },
        )
        val out = exec.execute(
            DeskTools.REMEMBER,
            buildJsonObject { put("words", "something the user never said"); put("quote", "also fake") },
        )
        assertEquals("rejected", status(out))
        assertFalse(asked)
        assertTrue(port.dispatched.isEmpty())
    }
}
