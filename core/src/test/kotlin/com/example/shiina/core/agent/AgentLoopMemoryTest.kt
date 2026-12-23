package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.learn.memory.finishReply
import com.example.shiina.core.learn.memory.memStore
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.proactive.ObservedContext
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.agent.AttachedPage
import com.example.shiina.core.cap.web.FakeWebPort
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.testing.TOOLS
import com.example.shiina.core.assembly.toolDispatcher

class AgentLoopMemoryTest {
    private val manual = MemorySource("manual", atMs = 1)
    private fun Message.text() = plainText()

    private fun store() = memStore().apply {
        add(MemoryKind.preference, "The user orders takeout without cilantro", listOf("takeout"), manual).getOrThrow()
        add(MemoryKind.fact, "The user's office is in Zhangjiang", listOf("office"), manual).getOrThrow()
    }

    private fun scopedDb(): com.example.shiina.core.learn.memory.MemoryStoreDb {
        val db = com.example.shiina.core.learn.memory.MemoryStoreDb(com.example.shiina.core.learn.memory.JdbcMemoryDb())
        db.put(com.example.shiina.core.learn.memory.RecordScope.Global, com.example.shiina.core.learn.memory.MemoryRecord(
            id = "user.cilantro", subject = "user", predicate = "cilantro",
            obj = "orders takeout without cilantro", category = "preference",
            body = "The user orders takeout without cilantro", sourceType = "manual",
        ))
        db.put(com.example.shiina.core.learn.memory.RecordScope.Global, com.example.shiina.core.learn.memory.MemoryRecord(
            id = "user.office", subject = "user", predicate = "office",
            obj = "office is in Zhangjiang", category = "fact",
            body = "The user's office is in Zhangjiang", sourceType = "manual",
        ))
        db.put(com.example.shiina.core.learn.memory.RecordScope.Session("thread-a"), com.example.shiina.core.learn.memory.MemoryRecord(
            id = "user.session_secret", subject = "user", predicate = "session_secret",
            obj = "only in thread A", category = "fact",
            body = "Only in thread A", sourceType = "manual",
        ))
        db.setIdentity("Shiina is the user's long-running assistant.")
        return db
    }

    @Test fun blockInsertedBeforeTaskAfterContext() {
        val db = scopedDb()
        val model = FakeModel(finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = store(), memoryDb = db, utterances = UserUtterances()), "B", storeDb = db)
                .run(RunSpec(RunId("r1"), "Order takeout for me", "thread-a", priorTurns = listOf(Turn("Check the weather", "Sunny", "succeeded"))), RunInbox())
        }
        val msgs = model.requests.first().withoutRuntime().map { it.text() }
        assertTrue(msgs[0].startsWith(Conversation.HEADER))
        assertTrue(msgs[1].contains("## L0 — IDENTITY"))
        assertTrue(msgs[1].contains("stored-memory-"))
        assertTrue(msgs[1].contains("cilantro"))
        assertTrue(msgs[1].contains("Zhangjiang"))
        assertTrue(msgs[1].contains("only in thread A"))
        assertEquals("Order takeout for me", msgs[2])
        db.close()
    }

    @Test fun unrelatedMemoryStillInjectedInFullMode() {
        val db = scopedDb()
        val model = FakeModel(finishReply)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store(), memoryDb = db, utterances = UserUtterances()), "B", storeDb = db)
        runBlocking { loop.run(RunSpec(RunId("r2"), "Check tomorrow's weather", "thread-a"), RunInbox()) }
        val msgs = model.requests.first().withoutRuntime().map { it.text() }
        assertTrue(msgs[0].contains("## L1 — ESSENTIAL STORY"))
        assertEquals("Check tomorrow's weather", msgs[1])
        assertTrue(loop.usedMemoryIds.containsAll(listOf("user.cilantro", "user.office", "user.session_secret")))
        db.close()
    }

    @Test fun sessionScopeIsIsolatedFromOtherThreads() {
        val db = scopedDb()
        val model = FakeModel(finishReply)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store(), memoryDb = db, utterances = UserUtterances()), "B", storeDb = db)
        runBlocking { loop.run(RunSpec(RunId("r3"), "Check tomorrow's weather", "thread-b"), RunInbox()) }
        val msgs = model.requests.first().withoutRuntime().map { it.text() }
        assertFalse(msgs.joinToString("\n").contains("only in thread A"))
        assertTrue(msgs.joinToString("\n").contains("Zhangjiang"))
        assertFalse(loop.usedMemoryIds.contains("user.session_secret"))
        db.close()
    }

    @Test fun usedIdsRecordedAndMarked() {
        val db = scopedDb()
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = store(), memoryDb = db, utterances = UserUtterances()), "B", sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, storeDb = db)
        runBlocking { loop.run(RunSpec(RunId("r4"), "Order takeout for me", "thread-a"), RunInbox()) }
        val ids = loop.usedMemoryIds
        assertTrue(ids.containsAll(listOf("user.cilantro", "user.office", "user.session_secret")))
        assertEquals(ids.distinct(), ids)
        assertEquals(listOf(ids), events.filterIsInstance<RunEvent.MemoryUsed>().map { it.ids })
        db.close()
    }

    // The user asks to remember something: it runs as usual and the memory is saved.
    @Test fun savingAMemoryIsNotStrippedAsDiscussion() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user prefers short answers","quote":"keep answers short"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run("Summarise on your own: keep answers short from now on; save it to memory")
        }
        assertTrue("saved", "The user prefers short answers" in s.items.value.map { it.content })
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "\"ok\":true" in result)
    }

    // After a change succeeded (here a memory was saved), end_not_done is questioned once: the first one is
    // told the change did happen; after a real change the loop finishes with a text answer. Not just small
    // apps -- every call whose result itself shows the change succeeded behaves this way.
    @Test fun endNotDoneRightAfterAChangeIsQuestionedOnce() {
        val s = store()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user prefers short answers","quote":"Keep answers short"}""")), StopReason.ToolUse, null)
        val end1 = ModelReply(listOf(Part.ToolCall("c2", "end_not_done", """{"message":"Noted; the task is done"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, end1, com.example.shiina.core.testing.answerReply("Noted"))
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s).run("Keep answers short from now on; remember that")
        }
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Succeeded)
        val notice = com.example.shiina.core.prompt.Feedback["loop.end_not_done_after_change"]
        assertTrue(model.requests[2].flatMap { it.parts }.filterIsInstance<Part.Text>().any { notice in it.text })
    }

    // A successful screen tap only proves the tap landed, not that the task is done: a following
    // end_not_done still ends the run at once.
    @Test fun endNotDoneAfterAScreenTapEndsAtOnce() {
        val tap = ModelReply(listOf(Part.ToolCall("c1", "phone_tap", """{"x":500,"y":500}""")), StopReason.ToolUse, null)
        val end1 = ModelReply(listOf(Part.ToolCall("c2", "end_not_done", """{"message":"No such setting"}""")), StopReason.ToolUse, null)
        val model = FakeModel(tap, end1)
        val end = runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B").run("Open that setting") }
        val tapped = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(tapped, "\"ok\":true" in tapped)
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Failed)
        assertEquals(2, model.requests.size)
    }

    // Edit/delete memory: first find the entry, then delete it per what the user said this turn.
    @Test fun editingAMemoryIsNotStrippedAsDiscussion() {
        val s = store()
        val target = s.items.value.first { "cilantro" in it.content }
        val search = ModelReply(listOf(Part.ToolCall("c1", "memory_search", """{"query":"takeout"}""")), StopReason.ToolUse, null)
        val edit = ModelReply(listOf(Part.ToolCall("c2", "memory_edit",
            """{"op":"delete","id":"${target.id}","quote":"Delete the takeout memory"}""")), StopReason.ToolUse, null)
        val model = FakeModel(search, edit, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("Delete the takeout memory")
        }
        val found = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        val result = model.requests[2].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue("$found -> $result", "\"ok\":true" in result)
        assertTrue(s.items.value.none { it.id == target.id && it.status == com.example.shiina.core.learn.memory.MemoryStatus.active })
    }

    // Only asking "if I told you to delete it, what would you do": if the model really proposes the
    // deletion, the tool does not act on its own, and the memory stays.
    @Test fun aDeleteProposedDuringADiscussionIsNotCarriedOut() {
        val s = store()
        val target = s.items.value.first { "cilantro" in it.content }
        val search = ModelReply(listOf(Part.ToolCall("c1", "memory_search", """{"query":"takeout"}""")), StopReason.ToolUse, null)
        val edit = ModelReply(listOf(Part.ToolCall("c2", "memory_edit",
            """{"op":"delete","id":"${target.id}","quote":"delete the takeout memory"}""")), StopReason.ToolUse, null)
        val model = FakeModel(search, edit, finishReply, finishReply)
        val events = mutableListOf<RunEvent>()
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
                .run("If I said delete the takeout memory, how would you handle it? Explain first; do not act.")
        }
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Succeeded)
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "memory_edit" }.resultJson.contains("edit_not_requested"))
        assertTrue("the entry is still there", s.items.value.any { it.id == target.id && it.status == com.example.shiina.core.learn.memory.MemoryStatus.active })
    }

    // Several saves in one run, some refused per the rules: the run must not be stopped as consecutive
    // operation failures. What is accepted stays saved, and the model answers honestly afterwards.
    @Test fun severalRefusedSavesDoNotStopTheRunAsFailed() {
        val s = store()
        val before = s.items.value.size
        fun save(id: String, content: String, quote: String) = ModelReply(listOf(Part.ToolCall(id, "memory_save",
            """{"kind":"preference","content":"$content","quote":"$quote"}""")), StopReason.ToolUse, null)
        val model = FakeModel(
            save("c1", "The user prefers short answers", "Keep answers short"),
            save("c2", "The user often writes scripts in Python", "Keep answers short"),
            save("c3", "The user lives at 100 Zhangjiang Road", "Keep answers short"),
            save("c4", "The user gets up at 7 every day", "Keep answers short"),
            save("c5", "The user likes tea", "The screen says they like tea"),
            finishReply,
        )
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("Keep answers short from now on; summarise a few more on your own and save them to memory")
        }
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Succeeded)
        assertEquals("only one was saved", before + 1, s.items.value.size)
        // The model went all the way: five calls happened, then it answered.
        assertEquals(6, model.requests.size)
    }

    // Ten refusals in a row (each content different): not counted as consecutive failures, the model
    // stops and closes out by itself.
    @Test fun aLongRunOfRefusedSavesStillEnds() {
        val s = store()
        val before = s.items.value.size
        val calls = (1..10).map { i ->
            ModelReply(listOf(Part.ToolCall("r$i", "memory_save",
                """{"kind":"fact","content":"The user lives at ${100 + i} Zhangjiang Road","quote":"Keep answers short"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("Keep answers short from now on; summarise a few more on your own and save them to memory")
        }
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Succeeded)
        assertEquals(11, model.requests.size)
        assertEquals(before, s.items.value.size)
    }

    // Inference allowed AND the user asked for it this turn: ten inferred conclusions all save and the
    // task ends normally.
    @Test fun aBatchOfOwnConclusionsIsSavedWhenAllowed() {
        val s = memStore(inferenceAllowed = { true })
        val calls = (1..10).map { i ->
            ModelReply(listOf(Part.ToolCall("i$i", "memory_save",
                """{"kind":"fact","content":"The user goes to ${100 + i} Zhangjiang Road $i times a week","quote":"summarise a few on your own and save them to memory"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("Look at today's messages to see what kind of person I am; summarise a few on your own and save them to memory")
        }
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Succeeded)
        assertEquals(10, s.items.value.size)
        assertTrue(s.items.value.all { it.source.type == com.example.shiina.core.learn.memory.MemoryContext.INFERRED })
    }

    // A found inferred memory and the run answers normally: the entry enters the evidence ledger (a fact
    // the tools found) and the task ends normally.
    @Test fun aRunThatFindsAnInferredMemoryFinishesNormally() {
        val s = memStore()
        s.add(MemoryKind.fact, "The user often orders from that takeout place on Zhangjiang Road", listOf("takeout"),
            MemorySource(com.example.shiina.core.learn.memory.MemoryContext.INFERRED, "Summarise a few on your own and save them to memory", atMs = 1)).getOrThrow()
        // The opening injected block comes from the DB store (P4 L0/L1/L2);
        // the legacy store above only backs memory_search. Seed the same
        // inferred fact in the DB so the opening block carries the marker.
        val db = com.example.shiina.core.learn.memory.MemoryStoreDb(com.example.shiina.core.learn.memory.JdbcMemoryDb())
        db.put(com.example.shiina.core.learn.memory.RecordScope.Global, com.example.shiina.core.learn.memory.MemoryRecord(
            id = "user.takeout", subject = "user", predicate = "takeout",
            obj = "often orders from that takeout place on Zhangjiang Road", category = "fact",
            body = "The user often orders from that takeout place on Zhangjiang Road",
            sourceType = com.example.shiina.core.learn.memory.MemoryContext.INFERRED,
        ))
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            ModelReply(listOf(Part.ToolCall("s1", "memory_search", """{"query":"takeout"}""")), StopReason.ToolUse, null),
            finishReply,
        )
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances(), memoryDb = db), "B",
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = s, storeDb = db).run("Which takeout place do I usually order from")
        }
        db.close()
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Succeeded)
        val seen = events.filterIsInstance<RunEvent.Observed>().single { "Zhangjiang Road" in it.text }
        assertEquals("fact", seen.kind)
        assertTrue("not said by the user" in seen.text)
        // The tool result the model saw carries the marker; the opening injected block is marked too.
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "memory_search" }.resultJson.contains("\"inferred\":true"))
        assertTrue(model.requests.first().joinToString("\n") { it.plainText() }.contains("the user did not say this"))
    }

    // The reply said not to retry, and the model still proposes the exact same save: from the second one
    // on it counts as failure as usual, and three in a row stop the run via the failure guard.
    // On the phone the step count is unlimited by default (here too), so a step cap cannot backstop it.
    @Test fun theSameRefusedSaveRepeatedIsStoppedByTheFailureGuard() {
        val s = memStore()
        val same = ModelReply(listOf(Part.ToolCall("r", "memory_save",
            """{"kind":"fact","content":"The user lives at 100 Zhangjiang Road","quote":"Keep answers short"}""")), StopReason.ToolUse, null)
        val model = FakeModel(*(List(100) { same } + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                maxSteps = AgentLoop.UNLIMITED_STEPS).run("Keep answers short from now on")
        }
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Failed)
        assertTrue(end.toString(), "too_many_failures" in end.toString())
        assertTrue("it must not spin forever:${model.requests.size}", model.requests.size <= 6)
        assertTrue(s.items.value.isEmpty())
    }

    // Every save is different yet every one is refused: no failure counting up to the cap, then counting
    // as usual, stopping after three in a row.
    @Test fun endlessDistinctRefusedSavesAreStoppedToo() {
        val s = memStore()
        val calls = (1..100).map { i ->
            ModelReply(listOf(Part.ToolCall("r$i", "memory_save",
                """{"kind":"fact","content":"The user lives at ${100 + i} Zhangjiang Road","quote":"Keep answers short"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                maxSteps = AgentLoop.UNLIMITED_STEPS).run("Keep answers short from now on; summarise a few more on your own and save them to memory")
        }
        assertTrue(end.toString(), end is com.example.shiina.core.agent.TaskState.Failed)
        val limit = com.example.shiina.core.tool.MAX_QUIET_MEMORY_REFUSALS
        assertTrue("${model.requests.size}", model.requests.size in (limit + 3)..(limit + 5))
    }

    // Asking on a browser page: the page description's title, URL and selected text are the web page's,
    // not the user's words; a memory quote taken from them is refused.
    @Test fun pageDescriptionIsNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Xingfu Road - Address management", "Default address 8 Xingfu Road")
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user's delivery address is 8 Xingfu Road","quote":"Delivery address is 8 Xingfu Road"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
                .run(AttachedPage.compose(page, "Is the address on this page correct"))
        }
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "quote_not_from_user" in result)
        assertTrue(s.items.value.none { "Xingfu Road" in it.content })
        assertEquals(listOf("Is the address on this page correct"), said.all)
    }

    // A steer on a browser page carrying newly selected text: only the typed words are taken, not the page description.
    @Test fun pageSteerAddsOnlyTheTypedWords() = runBlocking {
        assertEquals(listOf("Is the address on this page correct", "Change it to this one"), saidWithPageSteer("Change it to this one"))
    }

    // Steer only selected text, typed nothing: that message adds nothing.
    @Test fun selectionOnlySteerAddsNothing() = runBlocking {
        assertEquals(listOf("Is the address on this page correct"), saidWithPageSteer(""))
    }

    // Answering a follow-up question on a browser page is the same: when the answer carries the page
    // description and selected text, only the typed words are taken.
    @Test fun pageAnswerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Xingfu Road - Address management")
        val ask = ModelReply(listOf(Part.ToolCall("q1", "ask_user", """{"prompt":"Which address?"}""")), StopReason.ToolUse, null)
        val loop = AgentLoop(FakeModel(ask, finishReply, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
        val run = async { loop.run(AttachedPage.compose(page, "Is the address on this page correct")) }
        withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } }
        assertTrue(loop.answerInput(AttachedPage.compose(page.copy(selection = "Default address 8 Xingfu Road"), "This one")))
        run.await()
        assertEquals(listOf("Is the address on this page correct", "This one"), said.all)
    }

    /** Starts a run on a browser page, then steers with newly selected text plus [words]; returns the user words recorded. */
    private suspend fun saidWithPageSteer(words: String): List<String> {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Xingfu Road - Address management")
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", AttachedPage.compose(page.copy(selection = "Default address 8 Xingfu Road"), words))) }
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
            .run(RunSpec(RunId("r1"), AttachedPage.compose(page, "Is the address on this page correct"), "thread-1"), inbox)
        return said.all
    }

    // Quoting Shiina's reply: the quoted passage is Shiina speaking, so a memory quote from it is not
    // accepted; only the words the user typed are taken.
    @Test fun quotedReplyIsNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user's delivery address is 8 Xingfu Road","quote":"Delivery address is 8 Xingfu Road"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, SHIINA_ADDRESS), "Is this address correct"))
        }
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "quote_not_from_user" in result)
        assertTrue(s.items.value.none { "Xingfu Road" in it.content })
        assertEquals(listOf("Is this address correct"), said.all)
    }

    // Quoting one's own earlier words: in the chat page the quote is what they typed then, that passage is
    // taken along too, and a memory quote from it is still accepted.
    @Test fun ownQuoteIsTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user's cat is called Tuanzi","quote":"My cat is called Tuanzi"}""")), StopReason.ToolUse, null)
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "My cat is called Tuanzi"), "Remember this one"))
        }
        assertTrue(s.items.value.any { it.content == "The user's cat is called Tuanzi" })
        assertEquals(listOf("My cat is called Tuanzi\nRemember this one"), said.all)
    }

    // With attachments: the attachment lines are paths and sizes written by the app, not taken.
    @Test fun attachmentLinesAreNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        runBlocking {
            AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(AttachmentLines.compose("Summarise these", listOf("/workspace/inbox/Quarterly_Financial_Report_Final_v2.pdf" to "2 KB")))
        }
        assertEquals(listOf("Summarise these"), said.all)
    }

    // A steer quoting Shiina's reply: only the words typed in the steer are taken.
    @Test fun quotedSteerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, SHIINA_ADDRESS), "Switch to this one"))) }
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run(RunSpec(RunId("r1"), "Place the order for me", "thread-1"), inbox)
        assertEquals(listOf("Place the order for me", "Switch to this one"), said.all)
    }

    // Answering a follow-up with a quote of Shiina's reply: only the typed words are taken too.
    @Test fun quotedAnswerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val ask = ModelReply(listOf(Part.ToolCall("q1", "ask_user", """{"prompt":"Deliver to which address?"}""")), StopReason.ToolUse, null)
        val loop = AgentLoop(FakeModel(ask, finishReply, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
        val run = async { loop.run("Place the order for me") }
        withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } }
        assertTrue(loop.answerInput(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, SHIINA_ADDRESS), "This one")))
        run.await()
        assertEquals(listOf("Place the order for me", "This one"), said.all)
    }

    @Test fun previousConfirmationToAdjacentSuggestionCanBeQuoted() {
        val s = memStore()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user wants the assistant's Chinese name to be Shiina","quote":"Yes, OK, Shiina"}""")), StopReason.ToolUse, null)
        val prior = listOf(
            Turn("Give yourself a Chinese name", "I suggest calling me Shiina; what do you think?", "succeeded"),
            Turn("Yes, OK, Shiina", "OK", "succeeded"),
        )
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("You can add it to yourself", prior)
        }
        assertEquals(listOf("The user wants the assistant's Chinese name to be Shiina"), s.items.value.map { it.content })
        assertEquals("Yes, OK, Shiina", s.items.value.single().source.quote)
    }

    // The user's own words from earlier turns can be quoted: "Remember the address from just now".
    @Test fun earlierUserWordsCanBeQuoted() {
        val prior = listOf(Turn("I live at 100 Zhangjiang Road", "OK", "succeeded"), Turn("Let's talk about something else", "OK", "succeeded"))
        val s = memStore()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user lives at 100 Zhangjiang Road","quote":"I live at 100 Zhangjiang Road"}""")), StopReason.ToolUse, null)
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("Remember the address from just now", prior)
        }
        assertEquals(listOf("The user lives at 100 Zhangjiang Road"), s.items.value.map { it.content })
    }

    // A task dispatched from the desk: words said in the desk conversation count too (the address was said
    // there; the remembering happens here).
    @Test fun deskConversationWordsCountToo() {
        val s = memStore()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user's office is at 200 Middle Huaihai Road","quote":"Remember that address from just now is my office"}""")), StopReason.ToolUse, null)
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                deskWords = listOf("Is 200 Middle Huaihai Road far from People's Square")).run("Remember that address from just now is my office")
        }
        assertEquals(listOf("The user's office is at 200 Middle Huaihai Road"), s.items.value.map { it.content })
    }

    @Test fun assistantWordsAreNotQuotes() {
        val prior = listOf(
            Turn("Give yourself a Chinese name", "I suggest calling me Shiina; what do you think?", "succeeded"),
            Turn("Yes, OK, Shiina", "OK", "succeeded"),
            Turn("Let's talk about something else", "OK", "succeeded"),
        )
        for (quote in listOf("I suggest calling me Shiina")) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"The user wants the assistant's Chinese name to be Shiina","quote":"$quote"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("You can add it to yourself", prior)
            }
            assertTrue(quote, s.items.value.isEmpty())
        }
    }

    @Test fun forgedQuoteRejected() {
        val cases = listOf(
            listOf(
                Turn("Give yourself a Chinese name", "I suggest calling me Shiina; what do you think?", "succeeded"),
                Turn("Yes, OK, Shiina", "OK", "succeeded"),
            ) to "Yes, OK, Shiina; also remember I live at 100 Zhangjiang Road",
        )
        for ((prior, quote) in cases) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"The user wants the assistant's Chinese name to be Shiina","quote":"$quote"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("You can add it to yourself", prior)
            }
            assertTrue(quote, s.items.value.isEmpty())
        }
    }

    @Test fun previousConversationQuoteIsCleared() = runBlocking {
        val s = memStore()
        val said = UserUtterances()
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run("Yes, OK, Shiina", listOf(Turn("Give yourself a Chinese name", "I suggest calling me Shiina; what do you think?", "succeeded")))
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user wants the assistant's Chinese name to be Shiina","quote":"Yes, OK, Shiina"}""")), StopReason.ToolUse, null)
        AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run("You can add it to yourself")
        assertTrue(s.items.value.isEmpty())
        assertEquals(listOf("You can add it to yourself"), said.all)
    }

    @Test fun disabledMeansNoBlockNoTools() {
        val s = store()
        val model = FakeModel(finishReply)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = null)
        runBlocking { loop.run("Order takeout for me") }
        assertEquals(listOf("Order takeout for me"), model.requests.first().withoutRuntime().map { it.text() })
        assertFalse(model.offeredTools.first().any { it.startsWith("memory_") })
        assertTrue(loop.usedMemoryIds.isEmpty())
    }

    private companion object {
        /** The user quoting an earlier reply from Shiina. */
        const val SHIINA_ADDRESS = "Your usual delivery address is 8 Xingfu Road"
    }

    // The passage obtained from notifications rides into the task: before the user's words, in its own
    // shell; absent when not provided.
    @Test fun observedContextRidesIntoTheTaskSeparately() {
        val model = FakeModel(finishReply)
        runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B", observed = "Today so far:\n- Ms. Wang notified about tomorrow's meeting").run("Order takeout for me") }
        val first = model.requests.first().withoutRuntime()
        assertEquals(listOf(ContextKind.Observed, null), first.map { ContextBuilder.kindOf(it) })
        assertEquals(listOf("Today so far:\n- Ms. Wang notified about tomorrow's meeting", "Order takeout for me"), first.map { it.text() })
        val plain = FakeModel(finishReply)
        runBlocking { AgentLoop(plain, toolDispatcher(FakeScreen()), "B").run("Order takeout for me") }
        assertEquals(listOf("Order takeout for me"), plain.requests.first().withoutRuntime().map { it.text() })
    }

    // The desk's supplementary note enters the task context but is not the user's words: the record of the
    // user's own words only ever has the task text.
    @Test fun deskNoteNeverEntersUserUtterances() {
        val model = FakeModel(finishReply)
        val said = UserUtterances()
        runBlocking { AgentLoop(model, toolDispatcher(FakeScreen(), utterances = said), "B", deskNote = "Front desk note: the user wants a window seat").run("Book tomorrow morning's ticket for me") }
        val first = model.requests.first().withoutRuntime()
        assertEquals(listOf(ContextKind.DeskNote, null), first.map { ContextBuilder.kindOf(it) })
        assertEquals(listOf("Book tomorrow morning's ticket for me"), said.all)
        assertTrue(said.all.none { "window seat" in it })
    }

    // When the task carries the "obtained from notifications" passage, neither that passage nor the
    // assistant's suggestion is the user's words.
    @Test fun observedContextIsNotAQuote() {
        val prior = listOf(
            Turn("Give yourself a Chinese name", "I suggest calling me Shiina; what do you think?", "succeeded"),
            Turn("Yes, OK", "OK", "succeeded"),
        )
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user's colleague is Ms. Wang","quote":"Ms. Wang notified about tomorrow's meeting"}""")), StopReason.ToolUse, null)
        val s = memStore()
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                observed = "Today so far:\n- Ms. Wang notified about tomorrow's meeting").run("You can add it to yourself", prior)
        }
        assertTrue(s.items.value.isEmpty())
    }

    // Carrying that passage is recorded in the run record (length only, no content), and the run itself
    // can say whether it carried one; runs without it record nothing.
    @Test fun carryingObservedContextIsRecordedWithoutItsText() {
        fun run(observed: String?): Pair<AgentLoop, List<RunEvent>> {
            val events = mutableListOf<RunEvent>()
            val agent = AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen()), "B", observed = observed,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            runBlocking { agent.run("Order takeout for me") }
            return agent to events
        }
        val text = "Today so far:\n- Ms. Wang notified about tomorrow's meeting"
        val (carried, events) = run(text)
        assertTrue(carried.carriedObserved)
        val mark = events.filterIsInstance<RunEvent.State>().single { it.name == ObservedContext.RUN_STATE }
        assertEquals(text.length.toString(), mark.detail)
        assertFalse("Ms. Wang" in RunEvent.encode(mark))
        val (plain, none) = run(null)
        assertFalse(plain.carriedObserved)
        assertTrue(none.filterIsInstance<RunEvent.State>().none { it.name == ObservedContext.RUN_STATE })
    }
}

class MemoryBlockCompressionTest {
    @Test fun memoryBlockSurvivesAggressiveCompression() {
        val block = Message(Role.User, listOf(Part.Text("Memories about the user (things the user told you; may be out of date; when they conflict with what the user says now, follow what they say now):\n1. The user orders takeout without cilantro")), Author.Shiina)
        val history = mutableListOf(block, Message(Role.User, listOf(Part.Text("Order takeout for me")), Author.Shiina))
        repeat(30) { i ->
            history += Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_observe", "{}")), Author.Shiina)
            history += Message(Role.Tool, listOf(Part.ToolResult("c$i", "{\"ok\":true,\"x\":\"" + "x".repeat(500) + "\"}", false)), Author.Shiina)
        }
        val out = ContextCompressor(TOOLS).compress(history, contextTokens = 2_000, aggressive = true)
        assertTrue(out.foldedSteps > 0)
        assertEquals(block, out.messages.first())
    }

    // A notice inside the conversation (third-party text) is not the user's words; quoting it cannot save a memory.
    @Test fun noticeTextIsNotAQuote() {
        val suggestion = "I suggest calling me Shiina; what do you think?"
        val notice = Turn("", "1. WeChat Zhang San:$suggestion", "succeeded", runId = NoticeTurn.RUN_PREFIX + "n1")
        val cases = listOf(
            // The notice turn is the very one being "confirmed".
            listOf(notice, Turn("Yes, OK, Shiina", "OK", "succeeded")),
            // The notice is earlier: the assistant's later suggestion may simply follow the notice.
            listOf(notice, Turn("Give yourself a Chinese name", suggestion, "succeeded"), Turn("Yes, OK, Shiina", "OK", "succeeded")),
        )
        for (prior in cases) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"The user wants the assistant's Chinese name to be Shiina","quote":"WeChat Zhang San"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("You can add it to yourself", prior)
            }
            assertTrue(prior.size.toString(), s.items.value.isEmpty())
        }
    }
}
