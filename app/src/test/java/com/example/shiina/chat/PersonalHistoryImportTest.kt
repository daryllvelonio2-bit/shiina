package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P86 — JVM tests for the pure message→turn mapping of
 * [PersonalHistoryImport.turns]. The file/store half needs a
 * ConversationStore (Context) and is host-tested.
 */
class PersonalHistoryImportTest {

    private fun msg(role: String, text: String, at: Long = 0) =
        PersonalHistoryImport.Message(role = role, text = text, at = at)

    @Test
    fun eachUserLineOpensATurnAndAssistantLinesJoinIt() {
        val turns = PersonalHistoryImport.turns(
            listOf(
                msg("user", " first ", at = 100),
                msg("assistant", "answer one"),
                msg("assistant", "answer two"),
                msg("user", "second", at = 200),
                msg("assistant", "answer three"),
            ),
        )
        assertEquals(2, turns.size)
        assertEquals("first", turns[0].userText)
        assertEquals("succeeded", turns[0].status)
        assertEquals(100L, turns[0].atMs)
        assertEquals("answer one\n\nanswer two", turns[0].outcome)
        assertEquals("second", turns[1].userText)
        assertEquals("answer three", turns[1].outcome)
    }

    @Test
    fun leadingAssistantLinesFoldIntoFirstTurn() {
        val turns = PersonalHistoryImport.turns(
            listOf(
                msg("assistant", "welcome back"),
                msg("user", "hi there"),
                msg("assistant", "hello"),
            ),
        )
        assertEquals(1, turns.size)
        assertEquals("welcome back\n\nhello", turns[0].outcome)
    }

    @Test
    fun blanksAreSkippedAndTimesOnlyKeptWhenPositive() {
        val turns = PersonalHistoryImport.turns(
            listOf(
                msg("user", "  "),
                msg("user", "real question", at = -5),
            ),
        )
        assertEquals(1, turns.size)
        assertEquals("real question", turns[0].userText)
        assertTrue(turns[0].atMs == null)
    }

    @Test
    fun assistantOnlyHistoryImportsNothing() {
        // No user line ever opens a turn; lead lines have nowhere to fold.
        assertTrue(PersonalHistoryImport.turns(listOf(msg("assistant", "only this"))).isEmpty())
        assertTrue(PersonalHistoryImport.turns(emptyList()).isEmpty())
    }
}
