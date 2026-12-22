package com.example.shiina.core.general

import com.example.shiina.core.learn.memory.MemoryRecord
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.learn.memory.JdbcMemoryDb
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.screen.visual.Shots
import com.example.shiina.core.tool.AskPort
import com.example.shiina.core.tool.EvidenceLog
import com.example.shiina.core.tool.ToolConfig
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3 gate decision mapping (docs/memory-redesign-plan.md §6): exact labels,
 * free-text fallbacks, no-answer = deny (never auto-approve).
 */
class MemorySaveGateTest {

    private class FakeAsk(var answer: String?) : AskPort {
        val prompts = mutableListOf<Pair<String, List<String>?>>()
        override suspend fun awaitAnswer(prompt: String, options: List<String>?): String? {
            prompts += prompt to options
            return answer
        }
    }

    private fun ctx(ask: AskPort?): ToolContext {
        val parent = RunSpec(RunId("parent"), "parent task", "thread-1")
        val config = ToolConfig(
            skills = null, recordFrames = false, vision = null, inlineScreen = false,
            adaptiveVision = false, memory = null, profile = null, utterances = null,
            conversationId = "thread-1", imageOps = null, scheduleTrigger = null, scheduleAdmin = null,
            runSpec = parent,
        )
        return ToolContext(config, EvidenceLog(), ToolIndex(emptyList()), null, Shots()).also { it.ask = ask }
    }

    private fun decide(answer: String?): SaveScope = runBlocking {
        MemorySaveGate.ask(ctx(FakeAsk(answer)), "user", "name", "Daryll")
    }

    @Test fun exactLabelsDecide() {
        assertEquals(SaveScope.Session, decide("Save to this session"))
        assertEquals(SaveScope.Global, decide("Save globally"))
        assertEquals(SaveScope.Denied, decide("Deny"))
    }

    @Test fun freeTextFallsBackConservatively() {
        assertEquals(SaveScope.Global, decide("save it globally please"))
        assertEquals(SaveScope.Session, decide("keep it in this folder"))
        assertEquals(SaveScope.Denied, decide("don't save that"))
        assertEquals(SaveScope.Denied, decide("no thanks"))
        // Unknown free text never auto-approves.
        assertEquals(SaveScope.Denied, decide("sounds good"))
    }

    @Test fun noAnswerIsDeny() {
        assertEquals(SaveScope.Denied, decide(null))
        // No ask port at all (unattended/test) is also deny.
        assertEquals(
            SaveScope.Denied,
            runBlocking { MemorySaveGate.ask(ctx(null), "user", "name", "Daryll") },
        )
    }

    @Test fun deniedFingerprintSuppressesReAsk() {
        val db = MemoryStoreDb(JdbcMemoryDb())
        val scope = RecordScope.Session("thread-1")
        assertFalse(db.isDenied(scope, "user", "name", "Daryll"))
        db.deny(scope, "user", "name", "Daryll")
        assertTrue(db.isDenied(scope, "user", "name", "Daryll"))
        // Different value is a different proposal.
        assertFalse(db.isDenied(scope, "user", "name", "Maya"))
        db.close()
    }

    @Test fun putKeepsOneActivePerSubjectPredicatePerScope() {
        val db = MemoryStoreDb(JdbcMemoryDb())
        val scope = RecordScope.Session("s1")
        db.put(scope, MemoryRecord(id = "", subject = "user", predicate = "name", obj = "First", body = "First"))
        val second = db.put(scope, MemoryRecord(id = "", subject = "user", predicate = "name", obj = "Second", body = "Second"))
        assertEquals("Second", db.readRecord(scope, second.id)!!.obj)
        assertEquals(1, db.forScope(scope).size)
        // Other scope unaffected.
        assertEquals(0, db.forScope(RecordScope.Session("s2")).size)
        db.close()
    }

    @Test fun normalizedDuplicateFoundAcrossPredicateWordingAndScopes() {
        val db = MemoryStoreDb(JdbcMemoryDb())
        db.put(
            RecordScope.Session("conv-1"),
            MemoryRecord(id = "", subject = "user", predicate = "preference", obj = "The user likes tea.", body = "The user likes tea."),
        )
        val scopes = listOf(RecordScope.Global, RecordScope.Session("conv-1"))
        // Worker-style re-derivation: different predicate, same fact text.
        assertTrue(
            db.findDuplicate(scopes, "user", "fact", "the user likes tea") != null,
        )
        // Different fact is not a duplicate.
        assertTrue(
            db.findDuplicate(scopes, "user", "fact", "the user likes coffee") == null,
        )
        db.close()
    }
}
