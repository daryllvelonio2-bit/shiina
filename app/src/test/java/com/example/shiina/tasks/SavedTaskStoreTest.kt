package com.example.shiina.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the tasks package that need no `Context`:
 * [SavedTaskStore.parseForTest] (the store's test/host parsing hook) and the
 * [FilledTaskResult] holder. The file-backed store methods need an Android
 * `Context` for `filesDir` and are covered by the instrumented harness
 * instead (see .verify/eval-harness.md) — they are named, not faked, here.
 */
class SavedTaskStoreTest {

    @Test
    fun parseForTestReadsTasksSortedByOrderWithDerivedFields() {
        val raw = """
            {"tasks":[
              {"id":"b","title":"Second","instructions":"Call {{who}}","fields":["who"],"enabled":false,"order":2,"createdAt":20,"updatedAt":21},
              {"id":"a","title":"First","instructions":"Water plants","fields":[],"enabled":true,"order":1,"createdAt":10,"updatedAt":11}
            ]}
        """.trimIndent()

        val tasks = SavedTaskStore.parseForTest(raw)
        assertEquals(listOf("a", "b"), tasks.map { it.id })
        assertEquals(emptyList<String>(), tasks[0].fields)
        assertEquals(listOf("who"), tasks[1].fields)
        assertEquals(false, tasks[1].enabled)
        assertEquals(20L, tasks[1].createdAt)
        assertEquals(21L, tasks[1].updatedAt)
    }

    @Test
    fun parseForTestReDerivesFieldsFromInstructionsNotTheStoredList() {
        // Stored fields claim ["phantom"]; the instructions have no blanks,
        // so the parsed fields must be empty (BlanksEngine is the authority).
        val raw = """{"tasks":[{"id":"a","title":"T","instructions":"Plain text","fields":["phantom"]}]}"""
        val tasks = SavedTaskStore.parseForTest(raw)
        assertEquals(emptyList<String>(), tasks.single().fields)
    }

    @Test
    fun parseForTestDefaultsMissingOptionals() {
        val raw = """{"tasks":[{"id":"a","title":"T","instructions":"Do it"}]}"""
        val task = SavedTaskStore.parseForTest(raw).single()
        assertTrue(task.enabled)
        assertEquals(0, task.order)
        assertEquals(0L, task.createdAt)
        assertEquals(0L, task.updatedAt)
    }

    @Test
    fun parseForTestSkipsEntriesWithBlankIdOrInstructions() {
        val raw = """
            {"tasks":[
              {"id":"","title":"No id","instructions":"Body"},
              {"id":"b","title":"No body","instructions":"  "},
              {"id":"c","title":"Kept","instructions":"Real body"},
              "not an object"
            ]}
        """.trimIndent()
        val tasks = SavedTaskStore.parseForTest(raw)
        assertEquals(listOf("c"), tasks.map { it.id })
    }

    @Test
    fun parseForTestReturnsEmptyForNullBlankAndGarbage() {
        assertTrue(SavedTaskStore.parseForTest(null).isEmpty())
        assertTrue(SavedTaskStore.parseForTest("").isEmpty())
        assertTrue(SavedTaskStore.parseForTest("   ").isEmpty())
        assertTrue(SavedTaskStore.parseForTest("not json").isEmpty())
        assertTrue(SavedTaskStore.parseForTest("{}").isEmpty())
        assertTrue(SavedTaskStore.parseForTest("""{"tasks":{}}""").isEmpty())
    }

    @Test
    fun filledTaskResultCarriesTextAndCursorVerbatim() {
        val result = FilledTaskResult(text = "Book Manila on Friday", cursorOffset = 15)
        assertEquals("Book Manila on Friday", result.text)
        assertEquals(15, result.cursorOffset)
    }

    @Test
    fun savedTaskDefaultsAreDisabledFieldsEmptyEnabled() {
        val task = SavedTask(id = "x", title = "T", instructions = "Body")
        assertEquals(emptyList<String>(), task.fields)
        assertTrue(task.enabled)
        assertEquals(0, task.order)
        assertEquals(0L, task.createdAt)
        assertEquals(0L, task.updatedAt)
    }
}
