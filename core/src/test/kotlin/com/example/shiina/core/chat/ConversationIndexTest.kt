package com.example.shiina.core.chat

import com.example.shiina.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationIndexTest {

    private fun turn(user: String, answer: String = "", atMs: Long = 0L) =
        Turn(userText = user, outcome = answer, status = "desk", atMs = atMs)

    /** A conversation the user created and sent one message into. */
    private fun sentTo(index: ConversationIndex, id: String, text: String, atMs: Long): ConversationRecord {
        index.create(id = id, atMs = atMs - 1_000)
        // send() puts the user bubble up before the desk answers; the append is what names it.
        index.appendTurn(id, turn(text, atMs = atMs), nowMs = atMs)
        return index.find(id)!!
    }

    @Test
    fun createIsEmptyAndUnnamed() {
        val index = ConversationIndex()
        val row = index.create(id = "c1", atMs = 100L)
        assertEquals(ChatTitles.NEW_TITLE, row.title)
        assertEquals(100L, row.createdAtMs)
        assertEquals(100L, row.updatedAtMs)
        assertTrue(row.turns.isEmpty())
        assertFalse(row.archived)
        assertFalse(row.pinned)
    }

    @Test
    fun appendTurnStampsAndNamesFromTheFirstUserMessage() {
        val index = ConversationIndex()
        val row = sentTo(index, "c1", "Play anime on Anilab2", atMs = 5_000L)

        assertEquals("Play anime on Anilab2", row.title)
        assertEquals(5_000L, row.updatedAtMs)
        assertEquals(1, row.turns.size)
        assertEquals("Play anime on Anilab2", index.turns("c1").single().userText)
        // A cap still applies to the derived title.
        assertTrue(ChatTitles.autoTitle("x".repeat(80)).length <= ChatTitles.MAX_TITLE + 1)
    }

    @Test
    fun attachmentLinesNeverBecomeTheTitle() {
        val index = ConversationIndex()
        // Words first: the title comes from the words, not the stored Attachment: line.
        val withWords = sentTo(
            index, "c1",
            "What is in this photo?\nAttachment:/workspace/inbox/cat.jpg(3 KB)",
            atMs = 5_000L,
        )
        assertEquals("What is in this photo?", withWords.title)
        // Image only: the lines name nothing, so the conversation stays "New chat".
        val imageOnly = sentTo(index, "c2", "Attachment:/workspace/inbox/cat.jpg(3 KB)", atMs = 6_000L)
        assertEquals(ChatTitles.NEW_TITLE, imageOnly.title)
    }

    @Test
    fun laterTurnsKeepTheFirstNameAndOnlyMoveTheStamp() {
        val index = ConversationIndex()
        sentTo(index, "c1", "Plan a trip to Manila", atMs = 1_000L)
        index.appendTurn("c1", turn("", "Here is the plan", atMs = 2_000L), nowMs = 2_000L)
        index.appendTurn("c1", turn("Book the flight", atMs = 3_000L), nowMs = 3_000L)

        val row = index.find("c1")!!
        assertEquals("Plan a trip to Manila", row.title)
        assertEquals(3_000L, row.updatedAtMs)
        assertEquals(3, row.turns.size)
    }

    @Test
    fun appendNeverMovesTheStampBackwards() {
        val index = ConversationIndex()
        sentTo(index, "c1", "hello", atMs = 9_000L)
        index.appendTurn("c1", turn("", "late report", atMs = 1_000L), nowMs = 1_000L)
        assertEquals(9_000L, index.find("c1")!!.updatedAtMs)
    }

    @Test
    fun renameReplacesTheDerivedTitleAndIgnoresBlank() {
        val index = ConversationIndex()
        sentTo(index, "c1", "Plan a trip to Manila", atMs = 1_000L)

        assertTrue(index.rename("c1", "  Manila trip  "))
        assertEquals("Manila trip", index.find("c1")!!.title)
        assertFalse(index.rename("c1", "   "))
        assertFalse(index.rename("c1", "Manila trip"))
        assertEquals("Manila trip", index.find("c1")!!.title)
        assertFalse(index.rename("missing", "x"))
    }

    @Test
    fun updateTitleNamesOnlyAfterTheFirstUserMessage() {
        val index = ConversationIndex()
        index.create(id = "c1", atMs = 1_000L)
        index.appendTurn("c1", turn("", "report with no user words", atMs = 2_000L), nowMs = 2_000L)

        assertFalse(index.updateTitle("c1"))
        assertEquals(ChatTitles.NEW_TITLE, index.find("c1")!!.title)

        index.appendTurn("c1", turn("Summarize my inbox", atMs = 3_000L), nowMs = 3_000L)
        assertEquals("Summarize my inbox", index.find("c1")!!.title)
        assertFalse(index.updateTitle("c1"))
    }

    @Test
    fun updateTitleRederivesAStillUnnamedConversation() {
        // Only reachable through the file path: rows carried in with turns but no name yet.
        val index = ConversationIndex(
            listOf(
                ConversationRecord(
                    id = "c1", title = ChatTitles.NEW_TITLE, createdAtMs = 1L, updatedAtMs = 2L,
                    turns = listOf(turn("Summarize my inbox", atMs = 2L)),
                ),
            ),
        )

        assertTrue(index.updateTitle("c1"))
        assertEquals("Summarize my inbox", index.find("c1")!!.title)
        assertFalse(index.updateTitle("missing"))
    }

    @Test
    fun archivePinAndDeleteAreRealChanges() {
        val index = ConversationIndex()
        index.create(id = "c1", atMs = 1_000L)

        assertTrue(index.setArchived("c1", true))
        assertTrue(index.find("c1")!!.archived)
        assertFalse(index.setArchived("c1", true))
        assertTrue(index.setPinned("c1", true))
        assertTrue(index.find("c1")!!.pinned)

        assertTrue(index.delete("c1"))
        assertFalse(index.delete("c1"))
        assertNull(index.find("c1"))
    }

    @Test
    fun listPutsPinnedFirstThenNewestChange() {
        val index = ConversationIndex()
        sentTo(index, "old", "oldest", atMs = 1_000L)
        sentTo(index, "new", "newest", atMs = 3_000L)
        sentTo(index, "mid", "middle", atMs = 2_000L)
        index.setPinned("old", true)

        assertEquals(listOf("old", "new", "mid"), index.list().map { it.id })
    }

    @Test
    fun searchLooksAtTitlesAndMessageText() {
        val index = ConversationIndex()
        sentTo(index, "c1", "Play anime on Anilab2", atMs = 1_000L)
        index.appendTurn("c1", turn("", "The player stayed blank", atMs = 2_000L), nowMs = 2_000L)
        sentTo(index, "c2", "Summarize my inbox", atMs = 3_000L)

        assertEquals(listOf("c2"), index.search("summarize").map { it.id })
        assertEquals(listOf("c1"), index.search("anilab").map { it.id })
        assertEquals(listOf("c1"), index.search("blank").map { it.id })
        assertTrue(index.search("nothing here").isEmpty())
        assertEquals(2, index.search("   ").size)
    }

    @Test
    fun replaceTurnKeepsThePosition() {
        val index = ConversationIndex()
        sentTo(index, "c1", "one", atMs = 1_000L)
        index.appendTurn("c1", turn("two", atMs = 2_000L), nowMs = 2_000L)

        val at = index.turns("c1").lastIndex
        assertTrue(index.replaceTurn("c1", at, turn("two", "answer attached later", atMs = 2_000L)))
        assertEquals("answer attached later", index.turns("c1").last().outcome)
        assertEquals("one", index.turns("c1").first().userText)
        assertFalse(index.replaceTurn("c1", 9, turn("x")))
        assertFalse(index.replaceTurn("missing", 0, turn("x")))
    }

    @Test
    fun turnsOfAnUnknownConversationAreEmpty() {
        val index = ConversationIndex()
        assertTrue(index.turns("missing").isEmpty())
        assertTrue(index.turns(null).isEmpty())
        assertFalse(index.appendTurn("missing", turn("hi"), nowMs = 1L))
    }
}
