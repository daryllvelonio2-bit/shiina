package com.example.shiina.core.learn.memory

import com.example.shiina.core.testing.fakeModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P6 saver (core): fake-model pass → validated pending proposals only. */
class MemorySaverTest {

    private fun db(): MemoryStoreDb = MemoryStoreDb(JdbcMemoryDb())

    private fun addOp(subject: String, predicate: String, obj: String, evidence: String, conf: Double = 0.9): String =
        """{"op":"add_memory","subject":"$subject","predicate":"$predicate","object":"$obj","category":"preference","evidence":"$evidence","confidence":$conf}"""

    @Test fun validAddBecomesPendingRowNotActive() = runBlocking {
        val d = db()
        val saver = MemorySaver(fakeModel("saver") {
            answer("""{"operations":[${addOp("user", "coffee", "likes black coffee", "I only drink black coffee") }]}""")
        })
        val tail = listOf("user" to "I only drink black coffee, no sugar", "assistant" to "Noted.")
        val proposals = saver.run(d, "thread-1", tail)
        assertEquals(1, proposals.size)
        assertTrue(proposals.single().proposed != null)
        // Pending only: active scope stays empty until inbox approval.
        assertEquals(1, d.pendingFor(RecordScope.Global).size)
        assertTrue(d.forScope(RecordScope.Global).isEmpty())
        // Approval activates it.
        val pendingId = d.pendingFor(RecordScope.Global).single().id
        d.approvePending(RecordScope.Global, pendingId)
        assertEquals(1, d.forScope(RecordScope.Global).size)
        d.close()
    }

    @Test fun evidenceMustMatchTranscriptAndConfidenceGates() = runBlocking {
        val d = db()
        val saver = MemorySaver(fakeModel("saver") {
            answer("""{"operations":[${addOp("user", "x", "y", "this quote was never said")},${addOp("user", "low", "conf", "real words here", conf = 0.5)}]}""")
        })
        val proposals = saver.run(d, "t", listOf("user" to "real words here today"))
        assertTrue(proposals.isEmpty())
        assertTrue(d.pendingFor(RecordScope.Global).isEmpty())
        d.close()
    }

    @Test fun secretShapedContentIsRefused() = runBlocking {
        val d = db()
        val saver = MemorySaver(fakeModel("saver") {
            answer("""{"operations":[{"op":"add_memory","subject":"user","predicate":"key","object":"sk-abcdefghij1234567890","category":"fact","evidence":"here is my key","confidence":0.99}]}""")
        })
        val proposals = saver.run(d, "t", listOf("user" to "here is my key"))
        assertTrue(proposals.isEmpty())
        d.close()
    }

    @Test fun capsLimitWritesPerPass() = runBlocking {
        val d = db()
        val ops = (1..8).joinToString(",") { i -> addOp("user", "p$i", "v$i", "fact number $i stated", conf = 0.9) }
        val saver = MemorySaver(fakeModel("saver") { answer("""{"operations":[$ops]}""") })
        val tail = (1..8).map { "user" to "fact number $it stated" }
        val proposals = saver.run(d, "t", tail)
        assertEquals(MemorySaver.MAX_MEMORY_WRITES, proposals.size)
        d.close()
    }

    @Test fun noopAndGarbageProduceNothing() = runBlocking {
        val d = db()
        val saver = MemorySaver(fakeModel("saver") { answer("""{"operations":[{"op":"noop","reason":"nothing durable"}]}""") })
        assertTrue(saver.run(d, "t", listOf("user" to "hello")).isEmpty())
        val broken = MemorySaver(fakeModel("saver2") { answer("not json at all") })
        assertTrue(broken.run(d, "t", listOf("user" to "hello")).isEmpty())
        d.close()
    }

    @Test fun updateTargetsExistingInventoryOnly() = runBlocking {
        val d = db()
        d.put(RecordScope.Global, MemoryRecord(id = "user.color", subject = "user", predicate = "color", obj = "blue", body = "user color blue"))
        val saver = MemorySaver(fakeModel("saver") {
            answer("""{"operations":[{"op":"update_memory","target_id":"user.color","object":"green","evidence":"actually green now","confidence":0.9},{"op":"update_memory","target_id":"user.missing","object":"x","evidence":"actually green now","confidence":0.9}]}""")
        })
        val proposals = saver.run(d, "t", listOf("user" to "actually green now"))
        assertEquals(1, proposals.size)
        val pending = d.pendingFor(RecordScope.Global).single()
        assertEquals("green", pending.obj)
        d.close()
    }

    @Test fun updateLeavesIncumbentActiveSoConflictSurfaces() = runBlocking {
        // IMP-184 verify: the update proposal reuses the incumbent id, so
        // the pending write must land under a distinct id — otherwise
        // put() converts the active row in place, the old value is lost,
        // and findConflicts can never show keep-existing vs keep-new.
        val d = db()
        d.put(RecordScope.Global, MemoryRecord(id = "user.color", subject = "user", predicate = "color", obj = "blue", body = "user color blue"))
        val saver = MemorySaver(fakeModel("saver") {
            answer("""{"operations":[{"op":"update_memory","target_id":"user.color","object":"green","evidence":"actually green now","confidence":0.9}]}""")
        })
        saver.run(d, "t", listOf("user" to "actually green now"))
        assertEquals("blue", d.bySubjectPredicate(RecordScope.Global, "user", "color")?.obj)
        val conflicts = MemoryConsolidation.findConflicts(d, RecordScope.Global)
        assertEquals(1, conflicts.size)
        assertEquals("blue", conflicts[0].existing.obj)
        assertEquals("green", conflicts[0].incoming.obj)
        d.close()
    }

    @Test fun saverStateDebounceAndSingleFlight() {
        val s = SaverState()
        assertFalse(s.noteTurn())
        assertFalse(s.noteTurn())
        assertTrue(s.noteTurn()) // 3rd turn due
        assertTrue(s.tryBegin(0L))
        assertFalse(s.tryBegin(1L)) // single flight
        s.end()
        assertFalse(s.noteTurn()) // reset: turn 1
        assertFalse(s.noteTurn()) // turn 2
        assertTrue(s.noteTurn()) // turn 3 due again
        assertTrue(s.idleDue(20_000L))
    }

    // IMP-137: the goal is the user's instruction ("user"), never the
    // assistant's reply; end.answer carries the "assistant" role.
    @Test fun buildRunTailLabelsGoalUserAndAnswerAssistant() {
        assertEquals(
            listOf("user" to "book a flight", "user" to "for Friday", "assistant" to "Booked."),
            MemorySaver.buildRunTail(listOf("book a flight"), "for Friday", "Booked."),
        )
        // Goal already in said (the common case) is not duplicated.
        assertEquals(
            listOf("user" to "book a flight", "assistant" to "Booked."),
            MemorySaver.buildRunTail(listOf("book a flight"), "book a flight", "Booked."),
        )
        // Blank goal/answer are omitted; blank said with only an answer
        // still yields the assistant line (saver runs on the reply too).
        assertEquals(
            listOf("assistant" to "Booked."),
            MemorySaver.buildRunTail(emptyList(), "", "Booked."),
        )
        assertEquals(
            listOf("user" to "hi"),
            MemorySaver.buildRunTail(listOf("hi"), "", " "),
        )
        assertTrue(MemorySaver.buildRunTail(emptyList(), "", "").isEmpty())
    }
}
