package com.example.shiina.core.chat

import com.example.shiina.core.agent.Turn
import com.example.shiina.core.learn.memory.MemoryNote
import com.example.shiina.core.learn.memory.NoteKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationCodecTest {

    private fun turn(user: String, answer: String = "", atMs: Long = 0L) =
        Turn(userText = user, outcome = answer, status = "desk", atMs = atMs)

    private fun file() = ConversationFile(
        lastOpenedId = "b",
        conversations = listOf(
            ConversationRecord(
                id = "a", title = "Plan a trip to Manila", createdAtMs = 10L, updatedAtMs = 30L,
                turns = listOf(
                    turn("Plan a trip to Manila", "Here is a plan", 10L),
                    Turn(
                        userText = "", outcome = "Done", status = "desk_report", runId = "desk:1", atMs = 30L,
                        memoryNotes = listOf(MemoryNote(kind = NoteKind.added, memoryId = "m1", undoToken = "t", pendingId = null)),
                        deskTasks = listOf("task-1"),
                    ),
                ),
            ),
            ConversationRecord(id = "b", title = "Old notes", createdAtMs = 1L, updatedAtMs = 2L, archived = true, pinned = true),
        ),
    )

    @Test
    fun roundTripKeepsEveryRowAndTurnField() {
        assertEquals(file(), ConversationCodec.decode(ConversationCodec.encode(file())))
    }

    @Test
    fun decodeToleratesUnknownKeysAndGarbage() {
        val raw = ConversationCodec.encode(file())
        val withExtra = raw.replaceFirst("{", "{\"futureField\":\"ignored\",")
        assertEquals(file(), ConversationCodec.decode(withExtra))

        assertNull(ConversationCodec.decode(""))
        assertNull(ConversationCodec.decode("not json"))
        assertNull(ConversationCodec.decode("{\"conversations\":\"wrong type\"}"))
        // The old one-conversation file is a bare turn array, not a store file.
        assertNull(ConversationCodec.decode("[{\"userText\":\"hi\",\"status\":\"desk\"}]"))
    }

    @Test
    fun legacyTurnArrayStillDecodes() {
        val legacy = """
            [{"userText":"Play anime","outcome":"Could not play","status":"desk","note":null,"runId":"desk:7",
              "deskTasks":[],"atMs":1700000000000,"memoryNotes":[]}]
        """.trimIndent()

        val turns = ConversationCodec.decodeLegacyTurns(legacy)
        assertEquals(1, turns?.size)
        assertEquals("Play anime", turns!!.first().userText)
        assertEquals(1700000000000L, turns.first().atMs)
        assertTrue(ConversationCodec.decodeLegacyTurns("{}").isNullOrEmpty())
    }

    @Test
    fun encodeOfAnEmptyStoreIsReadable() {
        val empty = ConversationCodec.decode(ConversationCodec.encode(ConversationFile()))!!
        assertNull(empty.lastOpenedId)
        assertTrue(empty.conversations.isEmpty())
    }

    @Test
    fun matchesLooksAtTitleAndMessageText() {
        val record = file().conversations.first()
        assertTrue(ConversationIndex.matches(record, "manila"))
        assertTrue(ConversationIndex.matches(record, "Here is a plan"))
        assertFalse(ConversationIndex.matches(record, "anilab"))
    }
}
