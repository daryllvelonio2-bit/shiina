package com.example.shiina.core.learn.memory

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.tool.execute
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.HandBack
import com.example.shiina.core.tool.HandBackOutcome
import com.example.shiina.core.tool.ToolDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

// English-only conversion: cases whose fixtures exercised Chinese-only wordlists or phrasings with no English
// counterpart were removed together with the wordlists themselves (Chinese numeral parsing, Japanese clause
// punctuation, Japanese request/confirmation tables, Chinese place-suffix wordplay). Mechanism tests survive
// with English or non-CJK fixtures.

private class MemPersistence : MemoryPersistence {
    override fun load() = emptyList<MemoryItem>()
    override fun save(items: List<MemoryItem>) {}
}

internal fun memStore(inferenceAllowed: () -> Boolean = { false }): MemoryStore {
    var seq = 0
    return MemoryStore(MemPersistence(), clock = { 1L }, ids = { "id${++seq}" }, inferenceAllowed = inferenceAllowed)
}

private var callSeq = 0
internal fun memCall(name: String, args: JsonObject = JsonObject(emptyMap())) = Part.ToolCall("mc${++callSeq}", name, args.toString())
internal fun toolReply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
internal fun saveArgs(kind: String, content: String, quote: String) = buildJsonObject {
    put("kind", kind); put("content", content); put("quote", quote); putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("takeaway")) }
}
internal fun editArgs(op: String, id: String, quote: String, content: String? = null) = buildJsonObject {
    put("op", op); put("id", id); put("quote", quote); content?.let { put("content", it) }
}
internal val finishReply = com.example.shiina.core.testing.answerReply("ok")

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryToolsTest {
    private fun dispatcher(store: MemoryStore?, utterances: UserUtterances?, screen: ScreenPort = FakeScreen()) =
        toolDispatcher(screen, memory = store, utterances = utterances)

    private fun ToolDispatcher.run(name: String, args: JsonObject) = runBlocking { execute(memCall(name, args)).content }
    private fun ToolDispatcher.search(query: String) = run("memory_search", buildJsonObject { put("query", query) })
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun saveFactAndProcedureBothActive() {
        val store = memStore()
        val u = UserUtterances().apply { add("from now on order takeaway without coriander, compare prices before ordering") }
        val d = dispatcher(store, u)
        val fact = d.run("memory_save", saveArgs("preference", "the user orders takeaway without coriander", "from now on order takeaway without coriander"))
        assertEquals("true", fact.s("ok")); assertEquals("active", fact.s("status"))
        val proc = d.run("memory_save", saveArgs("procedure", "compare prices before ordering takeaway", " compare prices before ordering "))
        assertEquals("active", proc.s("status"))
        assertEquals(listOf(fact.s("id"), proc.s("id")), store.items.value.map { it.id })
        assertEquals("compare prices before ordering", store.items.value[1].source.quote!!.trim())
    }

    @Test fun quoteFromScreenRejected() {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("s1", "com.x",
                listOf(UiElement("@e1", "text", "delivery address: 100 Zhangjiang Road, Pudong", 540, 120, listOf(0, 0, 999, 100), null, true, false, false)), 1080, 2400)
        }
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("show me the delivery address") }, screen)
        assertTrue(d.run("phone_observe", JsonObject(emptyMap())).toString().contains("100 Zhangjiang Road, Pudong"))
        val r = d.run("memory_save", saveArgs("fact", "the user lives at 100 Zhangjiang Road, Pudong", "100 Zhangjiang Road, Pudong"))
        assertEquals("false", r.s("ok")); assertEquals("quote_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Words read from a web page do not count as something the user said either
    @Test fun quoteFromWebPageRejected() {
        val web = com.example.shiina.core.cap.web.FakeWebPort()
        web.page = web.page.copy(text = "recipient Zhang San address 100 Zhangjiang Road, Pudong")
        val store = memStore()
        val d = toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances().apply { add("show me my order") }, web = web)
        d.run("web_navigate", buildJsonObject { put("url", "https://shop.example.com/order") })
        assertTrue(d.run("web_read_page", JsonObject(emptyMap())).toString().contains("100 Zhangjiang Road, Pudong"))
        val r = d.run("memory_save", saveArgs("fact", "the user lives at 100 Zhangjiang Road, Pudong", "100 Zhangjiang Road, Pudong"))
        assertEquals("quote_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun quoteFromInputAnswerAccepted() = runTest {
        val store = memStore()
        val u = UserUtterances()
        val model = FakeModel(
            toolReply(memCall("ask_user", buildJsonObject { put("prompt", "where should it go?") })),
            toolReply(memCall("memory_save", saveArgs("fact", "the user's home is at 100 Zhangjiang Road", "deliver to my home at 100 Zhangjiang Road"))),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = u), "B", memory = store)
        val run = async { loop.run("send a parcel for me") }
        runCurrent()
        assertTrue(loop.answerInput("deliver to my home at 100 Zhangjiang Road, always deliver there from now on"))
        run.await()
        assertEquals(listOf("the user's home is at 100 Zhangjiang Road"), store.items.value.map { it.content })
        assertTrue("deliver to my home at 100 Zhangjiang Road, always deliver there from now on" in u.all)
    }

    @Test fun takeoverNoteAccepted() = runTest {
        val store = memStore()
        val model = FakeModel(
            toolReply(memCall("hand_to_user", buildJsonObject { put("reason", "login"); put("message", "please sign in") })),
            toolReply(memCall("memory_save", saveArgs("preference", "the user's takeaway account signs in with a phone number", "the takeaway account signs in with a phone number"))),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B", memory = store)
        val run = async { loop.run("sign in") }
        runCurrent()
        loop.resumeAfterTakeover(HandBack(HandBackOutcome.complete, note = "the takeaway account signs in with a phone number"))
        run.await()
        assertEquals(1, store.items.value.size)
    }

    // What the user personally asked to remember is saved as usual: passwords and verification codes too; the user's request is the authority
    @Test fun userAskedSecretsAreSaved() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("remember my home WiFi password is P@ssw0rd!") })
        val r = d.run("memory_save", saveArgs("fact", "the user's WiFi password is P@ssw0rd!", "WiFi password is P@ssw0rd!"))
        assertEquals("true", r.s("ok"))
        assertEquals(listOf("the user's WiFi password is P@ssw0rd!"), store.items.value.map { it.content })
    }

    @Test fun memoryFullReported() {
        val store = MemoryStore(MemPersistence(), { 1L }, { "x" }, limit = 0)
        val d = dispatcher(store, UserUtterances().apply { add("no coriander on takeaway from now on") })
        assertEquals("memory_full", d.run("memory_save", saveArgs("fact", "no coriander on takeaway", "no coriander on takeaway from now on")).s("error"))
    }

    @Test fun searchFindsProceduresToo() {
        val store = memStore()
        store.add(MemoryKind.preference, "order takeaway without coriander", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        store.add(MemoryKind.procedure, "compare prices before ordering takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        val d = dispatcher(store, UserUtterances())
        val r = d.run("memory_search", buildJsonObject { put("query", "takeaway") })
        val found = r["memories"]!!.jsonArray.map { it.jsonObject }
        assertEquals(setOf("order takeaway without coriander", "compare prices before ordering takeaway"), found.map { it.s("content") }.toSet())
        assertTrue(found.all { it.keys == setOf("id", "kind", "content") })
    }

    @Test fun noStoreNoTools() {
        val d = toolDispatcher(FakeScreen())
        assertFalse(d.definitions().any { it.name.startsWith("memory_") })
        assertEquals("unknown_tool", d.run("memory_save", saveArgs("fact", "x", "x")).s("error"))
        // Providing only one of the two provides neither
        assertFalse(dispatcher(memStore(), null).definitions().any { it.name.startsWith("memory_") })
        assertTrue(dispatcher(memStore(), UserUtterances()).definitions().map { it.name }.containsAll(listOf("memory_search", "memory_save", "memory_edit")))
    }

    @Test fun utterancesNormalizeWidthAndShortQuotes() {
        // Fullwidth letters ("my PIN" written in fullwidth forms) normalize to ASCII; a 1-char quote never matches
        val u = UserUtterances().apply { add("  \uFF4D\uFF59 \uFF30\uFF29\uFF2E from now on  ") }
        assertTrue(u.contains("my PIN"))
        assertTrue(u.contains(" \uFF30\uFF29\uFF2E "))
        assertFalse(u.contains("I"))
        assertFalse(u.contains("someone else's number"))
    }

    @Test fun runRecordHasNoMemoryText() = runTest {
        val store = memStore()
        store.add(MemoryKind.preference, "the user orders takeaway without coriander", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            toolReply(memCall("memory_search", buildJsonObject { put("query", "takeaway") })),
            toolReply(memCall("memory_save", saveArgs("fact", "the user's company is in the Caohejing area", "the company is in the Caohejing area"))),
            toolReply(memCall("hand_to_user", buildJsonObject { put("reason", "login"); put("message", "please sign in") })),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store)
        val run = async { loop.run("order takeaway to my company; the company is in the Caohejing area") }
        runCurrent()
        loop.resumeAfterTakeover(HandBack(HandBackOutcome.complete, note = "the account is my wife's phone number"))
        run.await()
        assertEquals(2, store.items.value.size)
        val tools = events.filter { it is RunEvent.ModelReply || it is RunEvent.ToolResult }.joinToString("\n") { RunEvent.encode(it) }
        for (secret in listOf("without coriander", "Caohejing", "my wife's phone number")) assertFalse(secret, tools.contains(secret))
        assertTrue(tools.contains("preference")) // the id and kind are still recorded
    }

    @Test fun sourceCarriesConversationAndStoreClock() {
        val store = MemoryStore(MemPersistence(), clock = { 4242L }, ids = { "s1" })
        val d = toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances().apply { add("no coriander on takeaway from now on") }, conversationId = "conv-9")
        d.run("memory_save", saveArgs("preference", "the user takes takeaway without coriander", "no coriander on takeaway from now on"))
        val src = store.items.value.single().source
        assertEquals("conv-9", src.conversationId)
        assertEquals(4242L, src.atMs)
    }

    @Test fun contentDetailsFromScreenRejected() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("note down this address for me, always deliver here") })
        val r = d.run("memory_save", saveArgs("fact", "the user's delivery address is 100 Zhangjiang Road, Pudong", "always deliver here"))
        assertEquals("content_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
        // A specific value the user said out loud is fine
        val ok = dispatcher(store, UserUtterances().apply { add("always deliver to 100 Zhangjiang Road") })
            .run("memory_save", saveArgs("fact", "the user's delivery address is 100 Zhangjiang Road", "always deliver to 100 Zhangjiang Road"))
        assertEquals("true", ok.s("ok"))
    }

    // Retelling in other words inevitably carries ordinary words ("know", "park", "flavor"); they are not places and must not count as specifics the user never said
    @Test fun ordinaryWordsThatEndLikeAPlaceNameAreNotTakenForDetails() {
        val cases = listOf(
            "remember I like walking in the park on weekends" to "the user likes walking in the park on weekends",
            "keep answers short from now on, I know the background" to "the user already knows the background and wants short answers",
            "remember I like strong flavors" to "the user likes strong flavors, dishes with a heavy taste",
            "remember my workplace is in the west of the city" to "the user's company is in the west of the city",
            "remember I usually work from home" to "the user usually works from home and rarely goes to the office",
            "remember I dislike shopping" to "the user dislikes going shopping and rarely goes to supermarkets",
            "remember I got a new number" to "the user recently changed their phone number",
            "remember I want to learn more about this channel" to "the user wants to learn about this channel's content and asked where to watch it",
        )
        for ((said, content) in cases) {
            val u = UserUtterances().apply { add(said) }
            assertEquals("$said -> $content", emptyList<String>(), u.unsupportedMemorySpecifics(content, said))
        }
        val store = memStore()
        val ok = dispatcher(store, UserUtterances().apply { add("remember I like walking in the park on weekends") })
            .run("memory_save", saveArgs("preference", "the user likes walking in the park on weekends", "I like walking in the park on weekends"))
        assertEquals("true", ok.s("ok"))
    }

    // Real address fragments still need the user's own words: road names, estates, districts, numbered buildings
    @Test fun realAddressFragmentsStillNeedTheUsersWords() {
        val said = "note down this address for me, always deliver here"
        fun bad(content: String) = UserUtterances().apply { add(said) }.unsupportedMemorySpecifics(content, said)
        assertEquals(listOf("Zhangjiang Road"), bad("the user's delivery address is on Zhangjiang Road"))
        assertEquals(listOf("Tangchen Gardens"), bad("the user lives in Tangchen Gardens"))
        assertEquals(listOf("Pudong New District"), bad("the user lives in Pudong New District"))
        assertEquals(listOf("Happy Village"), bad("the user's family home is in Happy Village"))
        assertTrue("3" in bad("the user lives in building 3"))
        // What the user said themselves is accepted
        val own = "remember I live at 100 Zhangjiang Road, in Tangchen Gardens"
        assertEquals(emptyList<String>(), UserUtterances().apply { add(own) }.unsupportedMemorySpecifics("the user lives at 100 Zhangjiang Road, in Tangchen Gardens", own))
    }

    // A rule-based refusal is an answer about this entry, not an operation failure: the result says it does not count toward consecutive failures and is still unrecoverable (do not retry the same entry)
    @Test fun rulesBasedRefusalsDoNotCountAsOperationFailures() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("note down this address for me, always deliver here") })
        val notSaid = d.run("memory_save", saveArgs("fact", "the user's delivery address is 100 Zhangjiang Road, Pudong", "always deliver here"))
        val badQuote = d.run("memory_save", saveArgs("fact", "the user likes drinking tea", "the screen says likes drinking tea"))
        for (r in listOf(notSaid, badQuote)) {
            assertEquals("false", r.s("ok"))
            assertEquals("false", r.s("counts_as_failure"))
            assertEquals("false", r.s("recoverable"))
        }
        assertEquals("content_not_from_user", notSaid.s("error"))
        assertEquals("quote_not_from_user", badQuote.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // The same refused entry, retried verbatim: the first time is an answer, from the second time on it counts as a failure (the model did not heed "do not retry")
    @Test fun repeatingARefusedSaveCountsAsAFailure() {
        val d = dispatcher(memStore(), UserUtterances().apply { add("note down this address for me, always deliver here") })
        val args = saveArgs("fact", "the user's delivery address is 100 Zhangjiang Road, Pudong", "always deliver here")
        assertEquals("false", d.run("memory_save", args).s("counts_as_failure"))
        val again = d.run("memory_save", args)
        assertEquals("content_not_from_user", again.s("error"))
        assertFalse(again.containsKey("counts_as_failure"))
        // A different content is a first time again
        assertEquals("false", d.run("memory_save", saveArgs("fact", "the user's delivery address is 200 Zhangjiang Road, Pudong", "always deliver here")).s("counts_as_failure"))
    }

    // Everyday ways of asking to edit or delete are all recognised ("make it shorter", "tidy it up", "merge", "remove"); refusals, mere questions, and no request are not
    @Test fun everydayWaysOfAskingToEditAreRecognised() {
        fun attempt(said: String, op: String): JsonObject {
            val store = memStore()
            val item = store.add(MemoryKind.preference, "the user orders takeaway without coriander", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
            val d = dispatcher(store, UserUtterances().apply { add(said) })
            d.search("takeaway")
            return d.run("memory_edit", editArgs(op, item.id, said, if (op == "update") "the user orders takeaway without coriander" else null))
        }
        for (ask in listOf(
            "make the takeaway memory more concise", "shorten the takeaway memory", "edit the takeaway entry", "tidy up the takeaway memory", "merge those takeaway memories into one",
            "clean up the takeaway memory", "rewrite the takeaway entry in new words", "modify the takeaway entry", "Please shorten the takeaway memory", "Rewrite that memory",
            // "can you edit it", "should it be edited" are asking it to edit, not forbidding it
            "can the takeaway memory be made more concise", "could the takeaway memory be shortened",
        )) assertEquals(ask, "true", attempt(ask, "update").s("ok"))
        for (ask in listOf("delete the takeaway memory", "remove the takeaway entry", "clear the takeaway memory", "the takeaway memory is no longer needed, remove it", "Erase the takeaway memory", "can you delete the takeaway entry")) {
            assertEquals(ask, "true", attempt(ask, "delete").s("ok"))
        }
        for (no in listOf("don't change the takeaway memory yet", "do not change the takeaway memory", "change the takeaway memory another day", "is the takeaway memory right", "Don't change the takeaway memory",
            "if I said to make the takeaway memory more concise, how would you change it?")) {
            assertEquals(no, "edit_not_requested", attempt(no, "update").s("error"))
        }
        for (no in listOf("don't delete the takeaway memory", "don't remove the takeaway entry", "if I said to delete that memory, what would you do? Explain first, do not act.",
            "If I asked you to delete that memory, what would you do?")) {
            assertEquals(no, "edit_not_requested", attempt(no, "delete").s("error"))
        }
        // A conditional sentence is itself content to remember; it is not asking "what would you do": edit as asked
        assertEquals("true", attempt("update the takeaway entry to: if I say the usual, that means no coriander", "update").s("ok"))
    }

    // Clause punctuation also covers the Arabic comma and question mark: quoting the second half only covers the second half
    @Test fun clauseEndsIncludeJapaneseAndArabicPunctuation() {
        fun clauses(said: String, quote: String) = UserUtterances().apply { add(said) }.quotedClauses(quote).single().map { it.trim() }
        assertEquals(listOf("and memorize my address"), clauses("don't memorize my number\u060C and memorize my address", "and memorize my address"))
        assertEquals(listOf("memorize my new number"), clauses("do you remember my address\u061F memorize my new number", "memorize my new number"))
        assertEquals(listOf("\u597D\u304D\u306A\u8272\u306F\u899A\u3048\u3066\u304A\u3044\u3066"), clauses("\u4F4F\u6240\u306F\u899A\u3048\u306A\u3044\u3067\u3001\u597D\u304D\u306A\u8272\u306F\u899A\u3048\u3066\u304A\u3044\u3066", "\u597D\u304D\u306A\u8272\u306F\u899A\u3048\u3066\u304A\u3044\u3066"))
    }

    // Other languages are judged through the tool entry too: Spanish and Turkish edit/delete requests go through; refusals and mere questions are refused
    @Test fun editsInOtherLanguagesGoThroughTheTool() {
        fun attempt(said: String, op: String): JsonObject {
            val store = memStore()
            val item = store.add(MemoryKind.preference, "the user orders takeaway without coriander", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
            val d = dispatcher(store, UserUtterances().apply { add(said) })
            d.search("takeaway")
            return d.run("memory_edit", editArgs(op, item.id, said, if (op == "update") "the user orders takeaway without coriander" else null))
        }
        assertEquals("true", attempt("Cambia el recuerdo del pedido de comida", "update").s("ok"))
        assertEquals("true", attempt("Borra el recuerdo del pedido de comida", "delete").s("ok"))
        assertEquals("true", attempt("O kayd\u0131 sil", "delete").s("ok"))
        assertEquals("edit_not_requested", attempt("No borres el recuerdo del pedido de comida", "delete").s("error"))
        assertEquals("edit_not_requested", attempt("\u0644\u0627 \u062a\u062d\u0630\u0641 \u0627\u0644\u0639\u0646\u0648\u0627\u0646", "delete").s("error"))
    }

    // "Make that entry more concise": the address and digits already in the entry carry over; they are not newly added; genuinely new specifics are still refused
    @Test fun rewordingAnEntryMayKeepTheDetailsItAlreadyHas() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "the user often orders takeaway near 100 Zhangjiang Road, 3 times a week", listOf("takeaway", "Meituan"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("make the takeaway memory more concise") })
        d.search("takeaway")
        val shorter = d.run("memory_edit", editArgs("update", item.id, "make the takeaway memory more concise", "the user often orders 100 Zhangjiang Road takeaway, 3 times a week"))
        assertEquals("true", shorter.s("ok"))
        assertEquals("the user often orders 100 Zhangjiang Road takeaway, 3 times a week", store.items.value.single().content)
        // Something absent before and not said this turn: refused, the entry stays untouched
        val added = d.run("memory_edit", editArgs("update", item.id, "make the takeaway memory more concise", "the user often orders takeaway from 100 Zhangjiang Road and 200 Century Avenue"))
        assertEquals("content_not_from_user", added.s("error"))
        assertEquals("the user often orders 100 Zhangjiang Road takeaway, 3 times a week", store.items.value.single().content)
        // Something already among the keywords counts too
        val args = buildJsonObject {
            put("op", "update"); put("id", item.id); put("quote", "make the takeaway memory more concise"); put("content", "the user often orders 100 Zhangjiang Road takeaway")
            putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("Meituan")) }
        }
        assertEquals("true", d.run("memory_edit", args).s("ok"))
    }

    // After an entry Shiina concluded itself is reworded it stays Shiina's conclusion; only when the user says the new content out loud this turn does it become user-said
    @Test fun rewordingShiinasOwnConclusionKeepsItMarkedAsSuch() {
        val store = memStore(inferenceAllowed = { true })
        val item = store.add(MemoryKind.fact, "the user often orders takeaway near 100 Zhangjiang Road", listOf("takeaway"),
            MemorySource(MemoryContext.INFERRED, "summarize a few things worth remembering", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("make the takeaway memory more concise"); add("change the takeaway memory to say I often order from 200 Century Avenue") })
        d.search("takeaway")
        assertEquals("true", d.run("memory_edit", editArgs("update", item.id, "make the takeaway memory more concise", "the user often orders 100 Zhangjiang Road takeaway")).s("ok"))
        assertEquals(MemoryContext.INFERRED, store.items.value.single().source.type)
        assertEquals("true", d.search("takeaway")["memories"]!!.jsonArray.single().jsonObject.s("inferred"))
        // The user said the new content out loud: this entry is now user-said
        assertEquals("true", d.run("memory_edit", editArgs("update", item.id, "change the takeaway memory to say I often order from 200 Century Avenue", "the user often orders 200 Century Avenue takeaway")).s("ok"))
        assertEquals("user_said", store.items.value.single().source.type)
    }

    // Editing memory is the same: no explicit request, or a new content with specifics the user never said, is an answer about this entry and does not count toward consecutive failures
    @Test fun refusedEditsDoNotCountAsOperationFailuresEither() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "the user's home is in Pudong", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("that address is remembered wrong"); add("change that address to where I live now") })
        assertTrue(item.id in d.search("address").toString())
        val notAsked = d.run("memory_edit", editArgs("update", item.id, "that address is remembered wrong", "the user's home is in Zhangjiang"))
        val notSaid = d.run("memory_edit", editArgs("update", item.id, "change that address to where I live now", "the user's home is at 100 Zhangjiang Road"))
        assertEquals("edit_not_requested", notAsked.s("error"))
        assertEquals("content_not_from_user", notSaid.s("error"))
        for (r in listOf(notAsked, notSaid)) {
            assertEquals("false", r.s("counts_as_failure"))
            assertEquals("false", r.s("recoverable"))
        }
        assertTrue("the changed entry says \"not changed\", not \"not saved\"", "Nothing was changed" in notSaid.s("message"))
        assertEquals("the user's home is in Pudong", store.items.value.single().content)
        // A real failure still counts: editing without searching first is misuse; the model should try again
        val missing = d.run("memory_edit", editArgs("update", "nope", "change that address to where I live now", "the user's home is in Zhangjiang"))
        assertEquals("not_found", missing.s("error"))
        assertFalse(missing.containsKey("counts_as_failure"))
    }

    // ---- "Let Shiina conclude and remember on its own": when enabled and the user asks this turn, content with specifics the user never said is saved, marked as Shiina's own conclusion ----

    private val askedToSum = "look at today's messages, work out what kind of person I am, and write whatever you think fits into memory"

    @Test fun ownConclusionsAreSavedAsInferredWhenAllowedAndAsked() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        val r = d.run("memory_save", saveArgs("fact", "the user is often around Zhangjiang Road and works out 3 times a week", "write whatever you think fits into memory"))
        assertEquals("true", r.s("ok"))
        assertEquals("true", r.s("inferred"))
        assertTrue(r.s("note").contains("not as something the user said"))
        val item = store.items.value.single()
        assertEquals(MemoryContext.INFERRED, item.source.type)
        // The quote is the sentence the user made the request in
        assertEquals("write whatever you think fits into memory", item.source.quote)
    }

    // Disabled (the default) refuses as before: the original upstream rule is unchanged
    @Test fun ownConclusionsAreRefusedByDefault() {
        val store = memStore()
        val r = dispatcher(store, UserUtterances().apply { add(askedToSum) })
            .run("memory_save", saveArgs("fact", "the user is often around Zhangjiang Road", "write whatever you think fits into memory"))
        assertEquals("content_not_from_user", r.s("error"))
        assertEquals("false", r.s("counts_as_failure"))
        assertTrue(store.items.value.isEmpty())
    }

    // The switch is read fresh on every save: flipping it on the page takes effect at once
    @Test fun theSwitchIsReadOnEverySave() {
        var on = false
        val store = memStore(inferenceAllowed = { on })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        val args = saveArgs("fact", "the user is often around Zhangjiang Road", "write whatever you think fits into memory")
        assertEquals("content_not_from_user", d.run("memory_save", args).s("error"))
        on = true
        assertEquals("true", d.run("memory_save", args).s("ok"))
        on = false
        assertEquals("content_not_from_user", d.run("memory_save", saveArgs("fact", "the user works on Pudong Avenue", "write whatever you think fits into memory")).s("error"))
        assertEquals(1, store.items.value.size)
    }

    // Enabled only adds "concluded" entries: what the user said out loud is still recorded as user-said, without the concluded marker
    @Test fun whatTheUserSaidStaysUserSaidWithTheSwitchOn() {
        val store = memStore(inferenceAllowed = { true })
        val r = dispatcher(store, UserUtterances().apply { add("remember deliveries always go to 100 Zhangjiang Road from now on") })
            .run("memory_save", saveArgs("fact", "the user's delivery address is 100 Zhangjiang Road", "always go to 100 Zhangjiang Road from now on"))
        assertEquals("true", r.s("ok"))
        assertFalse(r.containsKey("inferred"))
        assertEquals("user_said", store.items.value.single().source.type)
    }

    // Specifics the user never said hiding only in the keywords also make the save "concluded"
    @Test fun unsupportedKeywordsAloneMakeTheSaveInferred() {
        val store = memStore(inferenceAllowed = { true })
        val args = buildJsonObject {
            put("kind", "preference"); put("content", "the user likes drinking tea"); put("quote", "write whatever you think fits into memory")
            putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("Longjing")) }
        }
        val r = dispatcher(store, UserUtterances().apply { add(askedToSum) }).run("memory_save", args)
        assertEquals("true", r.s("inferred"))
        assertEquals(MemoryContext.INFERRED, store.items.value.single().source.type)
    }

    // Enabled does not mean anything goes: the quote must still be the user's words, and sensitive information is still refused
    @Test fun theSwitchDoesNotLoosenQuoteOrSensitiveChecks() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        assertEquals("quote_not_from_user", d.run("memory_save", saveArgs("fact", "the user is often around Zhangjiang Road", "the screen says Zhangjiang Road")).s("error"))
        assertEquals("sensitive", d.run("memory_save", saveArgs("fact", "the user's bank card PIN is 482913", "write whatever you think fits into memory")).s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // This turn did not ask it to remember: an arbitrary sentence cannot serve as the quote to store screen or web text
    @Test fun inferredSavesNeedARequestToRememberInTheQuotedMessage() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add("show me what this page says") })
        val r = d.run("memory_save", saveArgs("fact", "the user's delivery address is 100 Zhangjiang Road, Pudong", "show me what this page"))
        assertEquals("inference_not_requested", r.s("error"))
        assertEquals("false", r.s("counts_as_failure"))
        assertEquals("false", r.s("recoverable"))
        // Being told not to remember is refused too
        val no = dispatcher(store, UserUtterances().apply { add("don't save these addresses to memory, just check them for me") })
            .run("memory_save", saveArgs("fact", "the user's delivery address is 100 Zhangjiang Road, Pudong", "just check them for me"))
        assertEquals("inference_not_requested", no.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Two sentences in one turn: it must quote the one that asked it to remember
    @Test fun theRequestMustBeInTheMessageThatIsQuoted() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add("show me what this page says"); add("by the way, summarize a few things into memory") })
        assertEquals("inference_not_requested", d.run("memory_save", saveArgs("fact", "the user follows Zhangjiang Road housing prices", "show me what this page")).s("error"))
        assertEquals("true", d.run("memory_save", saveArgs("fact", "the user follows Zhangjiang Road housing prices", "summarize a few things into memory")).s("inferred"))
    }

    // A previous turn's confirmation can serve as the quote of the user's words, but does not count as asking it to conclude this turn
    @Test fun aPreviousConfirmationIsNotARequestToSaveConclusions() {
        val store = memStore(inferenceAllowed = { true })
        val said = UserUtterances().apply {
            addPreviousConfirmation("ok, remember it", "I suggest remembering this address, what do you think?", "succeeded")
            add("continue what you were doing")
        }
        val r = dispatcher(store, said).run("memory_save", saveArgs("fact", "the user's home is at 100 Zhangjiang Road", "ok, remember it"))
        assertEquals("inference_not_requested", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Requests to remember are recognised in the interface languages the tables cover; other things and refusals count as not asked.
    @Test fun requestsToRememberAreRecognisedInEveryInterfaceLanguage() {
        fun save(said: String, quote: String = said): JsonObject =
            dispatcher(memStore(inferenceAllowed = { true }), UserUtterances().apply { add(said) })
                .run("memory_save", saveArgs("fact", "the user is often around Zhangjiang Road", quote))
        val asks = listOf(
            "work out from today's messages what kind of person I am, then write whatever you think fits into memory", "summarize a few things and note them down yourself",
            "add whatever you think matters to your memory", "don't forget these", "can you remember these for me", "Remember whatever you think matters about me", "Save a few notes about my habits",
            "Please add what matters to your memory",
            // Short replies a user gives after a refusal
            "then remember it", "save them all, it's fine", "remember all of these", "go ahead and save them",
            // Asked to remember with one exception: quoting the whole sentence, the half that asks counts
            "summarize a few things into memory, but don't save my phone number", "Save a summary of my habits, but don't save my phone number",
            "don't get it wrong, remember these", "don't forget to note these down",
            // Korean, Spanish, Russian requests to remember
            "\uc9c0\uae08\uae4c\uc9c0 \ub0b4\uc6a9\uc744 \uc815\ub9ac\ud574\uc11c \uae30\uc5b5\ud574 \uc918", "Recuerda lo que creas importante sobre m\u00ed", "\u0417\u0430\u043f\u043e\u043c\u043d\u0438, \u0447\u0442\u043e \u0441\u0447\u0438\u0442\u0430\u0435\u0448\u044c \u0432\u0430\u0436\u043d\u044b\u043c \u043e\u0431\u043e \u043c\u043d\u0435",
        )
        for (ask in asks) assertTrue("$ask -> ${save(ask)}", save(ask).toString().contains("\"inferred\":true"))
        val plain = listOf(
            "show me what is in the chat history", "does this address exist, look it up", "I don't remember, look it up", "What is on this page?",
            "don't save these to memory, just check them for me", "don't save yet, let me think", "don't save these", "no need to remember for me",
            // Merely mentioning the word "memory" is not a request to remember
            "how does your memory feature work?", "This page has a memory error; explain what it means.", "Do you remember what I said yesterday?",
            // Refusals: straight and curly quotes both recognised
            "Don't remember any of this", "Don\u2019t remember any of this", "Please do not save anything from this page",
            // Refusals in other languages
            "\uc774 \uc815\ubcf4\ub294 \uae30\uc5b5\ud558\uc9c0 \ub9c8\uc138\uc694", "No guardes nada de esta p\u00e1gina", "\u041d\u0435 \u0441\u043e\u0445\u0440\u0430\u043d\u044f\u0439 \u044d\u0442\u0443 \u0438\u043d\u0444\u043e\u0440\u043c\u0430\u0446\u0438\u044e",
        )
        for (p in plain) assertTrue("$p -> ${save(p)}", save(p).toString().contains("inference_not_requested"))
        // Quoting the refusal half: the "remember" in the other half cannot be lent to it; quoting the asking half is accepted
        val mixed = "Don't save my address. Remember that I like tea."
        assertEquals("inference_not_requested", save(mixed, "Don't save my address").s("error"))
        assertTrue(save(mixed, "Remember that I like tea").toString().contains("\"inferred\":true"))
    }

    // Search results mark which entries are self-concluded; in material for verification they are tool-found facts, not user-given facts
    @Test fun inferredMemoriesAreMarkedInSearchAndKeptOutOfUserFacts() {
        val store = memStore(inferenceAllowed = { true })
        store.add(MemoryKind.preference, "the user orders takeaway without coriander", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        d.run("memory_save", saveArgs("fact", "the user often orders from the takeaway place near Zhangjiang Road", "write whatever you think fits into memory"))
        val found = d.search("takeaway")
        val rows = found["memories"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, rows.size)
        assertEquals("true", rows.single { "Zhangjiang Road" in it.s("content") }.s("inferred"))
        assertFalse(rows.single { "coriander" in it.s("content") }.containsKey("inferred"))
        val obs = com.example.shiina.core.general.MemorySearch.observations(
            buildJsonObject { put("query", "takeaway") }, com.example.shiina.core.tool.ToolExecution(found), com.example.shiina.core.tool.EvidenceLog())
        val said = obs.single { it.kind == com.example.shiina.core.screen.observation.ObsKind.UserSaid }
        val own = obs.single { it.kind == com.example.shiina.core.screen.observation.ObsKind.Fact }
        assertTrue("coriander" in said.text); assertFalse("Zhangjiang Road" in said.text)
        assertTrue("Zhangjiang Road" in own.text); assertTrue("not said by the user" in own.text); assertFalse("coriander" in own.text)
    }

    @Test fun previousConfirmationDoesNotWeakenCurrentQuoteChecks() {
        val store = memStore()
        val said = UserUtterances().apply {
            addPreviousConfirmation("ok sure, my home is at 100 Zhangjiang Road", "I suggest remembering this address, what do you think?", "succeeded")
            add("remember this")
        }
        val result = dispatcher(store, said).run("memory_save", saveArgs("fact", "the user's home is at 100 Zhangjiang Road", "remember this"))
        assertEquals("content_not_from_user", result.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // An explicit confirmation from a previous turn registers in the other interface languages too (tables in MemoryConfirmations.kt): saving a turn later and quoting the confirmation is no longer refused
    @Test fun previousConfirmationIsRecognisedInOtherLanguages() {
        val cases = listOf(
            // Arabic: "yes, the house number is 100" / "shall I memorize this address?" (Arabic question mark)
            Triple("\u0646\u0639\u0645\u060c \u0631\u0642\u0645 \u0627\u0644\u0645\u0646\u0632\u0644 100", "\u0647\u0644 \u0623\u062d\u0641\u0638 \u0647\u0630\u0627 \u0627\u0644\u0639\u0646\u0648\u0627\u0646\u061f", "\u0631\u0642\u0645 \u0627\u0644\u0645\u0646\u0632\u0644 100" to "the user's house number is 100"),
        )
        for ((confirmation, proposal, saved) in cases) {
            val (quote, content) = saved
            val store = memStore()
            val said = UserUtterances().apply { addPreviousConfirmation(confirmation, proposal, "succeeded"); add("note it down") }
            val r = dispatcher(store, said).run("memory_save", saveArgs("fact", content, quote))
            assertTrue("$confirmation -> $r", r["error"] == null)
            assertEquals(confirmation, 1, store.items.value.size)
        }
    }

    private fun saveWith(said: String, content: String, quote: String, keywords: List<String> = emptyList()): JsonObject {
        val args = buildJsonObject {
            put("kind", "fact"); put("content", content); put("quote", quote)
            putJsonArray("keywords") { keywords.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        }
        return dispatcher(memStore(), UserUtterances().apply { add(said) }).run("memory_save", args)
    }

    @Test fun separatedDigitsAreChecked() {
        assertEquals("true", saveWith("my phone is 13800138000", "the user's phone is 138 0013 8000", "my phone is 13800138000").s("ok"))
        assertEquals("content_not_from_user", saveWith("remember my phone", "the user's phone is 138-0013-8001", "remember my phone").s("error"))
    }

    @Test fun placeNamesAndKeywordsChecked() {
        assertEquals("content_not_from_user", saveWith("always deliver to my home from now on", "the user's home is in Tangchen Gardens", "always deliver to my home from now on").s("error"))
        assertEquals("content_not_from_user", saveWith("always deliver to my home from now on", "the user's delivery address is at home", "always deliver to my home from now on", listOf("100 Zhangjiang Road")).s("error"))
        // A third-person retelling is not copying from the screen
        assertEquals("true", saveWith("there is a cat at my home", "the user has a cat at home", "there is a cat at my home").s("ok"))
    }

    @Test fun utterancesClearedAtRunStart() = runTest {
        val u = UserUtterances().apply { add("words said in the previous task") }
        val store = memStore()
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = store, utterances = u), "B", memory = store).run("this turn's task")
        assertEquals(listOf("this turn's task"), u.all)
    }

    @Test fun savedEventEmitted() = runTest {
        val store = memStore()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(toolReply(memCall("memory_save", saveArgs("procedure", "compare prices before ordering takeaway", "compare prices before ordering takeaway"))), finishReply)
        AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store).run("remember: compare prices before ordering takeaway")
        assertEquals(listOf(RunEvent.MemorySaved(0, "id1", "procedure", "active")), events.filterIsInstance<RunEvent.MemorySaved>().map { it.copy(atMs = 0) })
    }

    @Test fun updateAndDeleteUseStableIdAndKeepUndoableRecords() {
        val store = memStore()
        val original = store.add(MemoryKind.preference, "the user orders takeaway without coriander", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = UserUtterances().apply {
            add("change the takeaway memory to: from now on order takeaway without coriander or scallions")
            add("then delete that memory")
        }
        val d = dispatcher(store, said)
        d.search("takeaway")
        val updated = d.run("memory_edit", editArgs("update", original.id, "change the takeaway memory to: from now on order takeaway without coriander or scallions", "the user orders takeaway without coriander or scallions"))
        assertEquals("true", updated.s("ok")); assertEquals("update", updated.s("op")); assertEquals(original.id, updated.s("id"))
        assertEquals("the user orders takeaway without coriander or scallions", store.items.value.single().content)
        assertEquals(original.content, store.items.value.single().replaces)
        assertEquals("change the takeaway memory to: from now on order takeaway without coriander or scallions", store.items.value.single().source.quote)

        val deleted = d.run("memory_edit", editArgs("delete", original.id, "then delete that memory"))
        assertEquals("true", deleted.s("ok")); assertEquals("true", deleted.s("deleted"))
        assertTrue(store.items.value.isEmpty())
        assertEquals(listOf(NoteKind.updated, NoteKind.forgot), MemoryExtractor.notes(d.savedChanges).map { it.kind })
        assertTrue(store.undo((d.savedChanges[1] as Change.Forgot).undoToken))
        assertTrue(store.undo((d.savedChanges[0] as Change.Updated).undoToken))
        assertEquals(listOf(original), store.items.value)
    }

    @Test fun editRequiresCurrentExplicitRequest() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "the user's home is in Pudong", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = UserUtterances().apply {
            addPreviousConfirmation("yes, ok", "I suggest you call me Skip, what do you think?", "succeeded")
            add("the user's home is in Zhangjiang")
            add("don't delete that memory")
            add("don't change that memory")
            add("don't forget that memory")
        }
        val d = dispatcher(store, said)
        d.search("Pudong")
        val oldQuote = d.run("memory_edit", editArgs("delete", item.id, "yes, ok"))
        assertEquals("quote_not_from_user", oldQuote.s("error"))
        val noRequest = d.run("memory_edit", editArgs("update", item.id, "the user's home is in Zhangjiang", "the user's home is in Zhangjiang"))
        assertEquals("edit_not_requested", noRequest.s("error"))
        for ((op, quote) in listOf(
            "delete" to "don't delete that memory",
            "delete" to "delete that memory",
            "update" to "don't change that memory",
            "update" to "change that memory",
            "delete" to "don't forget that memory",
        )) {
            val negated = d.run("memory_edit", editArgs(op, item.id, quote, if (op == "update") "the user's home is in Zhangjiang" else null))
            assertEquals(quote, "edit_not_requested", negated.s("error"))
        }
        assertEquals(listOf(item), store.items.value)
        assertTrue(d.savedChanges.isEmpty())
    }

    @Test fun editMissingIdDoesNothing() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("delete that memory") })
        d.search("does not exist")
        val result = d.run("memory_edit", editArgs("delete", "missing", "delete that memory"))
        assertEquals("not_found", result.s("error"))
        assertTrue(d.savedChanges.isEmpty())
    }

    @Test fun editRequiresIdInLatestSearchCandidates() {
        val store = memStore()
        val first = store.add(MemoryKind.fact, "the user orders takeaway without coriander", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val second = store.add(MemoryKind.fact, "the user's home is in Pudong", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val original = store.items.value
        val d = dispatcher(store, UserUtterances().apply { add("delete that memory") })

        val noSearch = d.run("memory_edit", editArgs("delete", first.id, "delete that memory"))
        assertEquals("not_found", noSearch.s("error"))
        assertEquals(original, store.items.value)

        d.search("no match")
        val emptySearch = d.run("memory_edit", editArgs("delete", first.id, "delete that memory"))
        assertEquals("not_found", emptySearch.s("error"))
        assertEquals(original, store.items.value)

        d.search("takeaway")
        val notCandidate = d.run("memory_edit", editArgs("delete", second.id, "delete that memory"))
        assertEquals("not_found", notCandidate.s("error"))
        assertEquals(original, store.items.value)
        assertTrue(d.savedChanges.isEmpty())
    }

    // Two memories both contain the shared word: searching it finds both (before, neither was found), then narrowing with a more specific word can delete the one the user meant
    @Test fun searchFindsEveryMemorySharingTheWordSoEditsCanTargetOne() {
        val store = memStore()
        val home = store.add(MemoryKind.fact, "the user lives in Zhangjiang, Shanghai", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val food = store.add(MemoryKind.preference, "the user likes Shanghai homestyle food", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = "delete the memory about the address"
        val d = dispatcher(store, UserUtterances().apply { add(said) })

        val shared = d.search("Shanghai")["memories"]!!.jsonArray.map { it.jsonObject.s("id") }
        assertEquals(setOf(home.id, food.id), shared.toSet())
        val address = d.search("lives in Zhangjiang")["memories"]!!.jsonArray.map { it.jsonObject.s("id") }
        assertEquals(listOf(home.id), address)

        assertEquals("true", d.run("memory_edit", editArgs("delete", home.id, said)).s("ok"))
        assertEquals(listOf(food), store.items.value)
    }

    @Test fun multipleCandidatesNeedExactIdInCurrentQuote() {
        val store = memStore()
        val first = store.add(MemoryKind.fact, "the user's home is in Pudong", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val second = store.add(MemoryKind.fact, "the user's home is in Zhangjiang", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val generic = "delete that memory"
        val exact = "delete the memory with id ${first.id}"
        val d = dispatcher(store, UserUtterances().apply { add(generic); add(exact) })
        d.search("address")

        val ambiguous = d.run("memory_edit", editArgs("delete", first.id, generic))
        assertEquals("ambiguous_target", ambiguous.s("error"))
        assertEquals(listOf(first, second), store.items.value)
        assertTrue(d.savedChanges.isEmpty())

        val deleted = d.run("memory_edit", editArgs("delete", first.id, exact))
        assertEquals("true", deleted.s("ok"))
        assertEquals(listOf(second), store.items.value)
        assertEquals(1, d.savedChanges.size)
    }

    @Test fun editRunRecordKeepsOperationButNoMemoryText() = runTest {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "the user dislikes the old name", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            toolReply(memCall("memory_search", buildJsonObject { put("query", "old name") })),
            toolReply(memCall("memory_edit", editArgs("delete", item.id, "delete that memory"))),
            finishReply,
        )
        AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store).run("delete that memory")
        val record = events.filter { it is RunEvent.ModelReply || it is RunEvent.ToolResult }.joinToString("\n") { RunEvent.encode(it) }
        assertTrue(record.contains("memory_edit")); assertTrue(record.contains("delete")); assertTrue(record.contains(item.id))
        assertFalse(record.contains("the user dislikes the old name")); assertFalse(record.contains("delete that memory"))
        assertEquals(1, events.filterIsInstance<RunEvent.ToolResult>().count { "memory_edit" in RunEvent.encode(it) })
    }
}
