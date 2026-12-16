package com.example.shiina.core.agent

import com.example.shiina.core.learn.knowledge.KnowledgeStore
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.cap.sandbox.FakeSandbox
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.testing.FakeChatModel
import com.example.shiina.core.testing.InterruptibleStream
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.testing.LoopSnapshot
import com.example.shiina.core.testing.Screen
import com.example.shiina.core.testing.ScriptedScreen
import com.example.shiina.core.testing.button
import com.example.shiina.core.testing.fakeModel
import com.example.shiina.core.testing.field
import com.example.shiina.core.testing.label
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.ScriptWebPort
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.safety.verify.Verifier
import com.example.shiina.core.agent.AttachedPage
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.cap.web.PageText
import com.example.shiina.core.cap.web.ScriptRun
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import com.example.shiina.core.testing.WEB_SCRIPT_TOOL
import com.example.shiina.core.assembly.toolDispatcher

/**
 * Drives the real AgentLoop with fake models through typical scenarios: asserts the outcome and compares the message sequence sent to the model
 * against the golden files, so what the model sees stays the same across refactors (run entry, tool registry, capability interface, loop slimming).
 * Regenerate the golden files with: ./gradlew :core:test --tests '*LoopScenarioTest' -PupdateSnapshots
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoopScenarioTest {
    private val bundled by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }
    private val catalog by lazy { GuideCatalog.loadBundled() }

    private fun loop(
        model: FakeChatModel, tools: ToolDispatcher, maxSteps: Int = 20,
        checker: FakeChatModel? = null,
        knowledge: KnowledgeStore? = null, skills: GuideCatalog? = null,
        installed: List<Pair<String, String>> = emptyList(), flags: SpeedFlags = SpeedFlags.OFF,
    ) = AgentLoop(
        model, tools, SystemPrompt.identity(), maxSteps, knowledge = knowledge, installedApps = { installed },
        verifier = checker?.let { Verifier(it, null) },
        flags = flags, clock = { CLOCK }, skills = skills, zone = ZoneOffset.UTC,
    )

    private fun snapshot(name: String, end: TaskState, vararg models: Pair<String, FakeChatModel>) {
        models.forEach { (role, m) -> assertEquals("the $role script was not used up", 0, m.remaining) }
        LoopSnapshot.check(name, LoopSnapshot.render(end.toString(), models.toList()))
    }

    /** The full text of the last runtime state part in this request. */
    private fun List<com.example.shiina.core.model.Message>.runtimeState(): String =
        flatMap { it.parts }.filterIsInstance<Part.Text>().last { ContextBuilder.kindOf(it.text) == ContextKind.RuntimeState }.text

    private fun FakeChatModel.lastResult(i: Int): String =
        requests[i].messages.last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().first().content

    // (a) Phone: read the screen (with a progress note) -> tap -> read the screen -> answer in text; the quote in the answer was read, so the verifier is not asked; reference material is injected per foreground app
    @Test fun simplePhoneTask() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen(SETTINGS, listOf(label("@e1", "Settings", 80), button("@e2", "Bluetooth", 300), button("@e3", "WLAN", 400))),
            Screen(SETTINGS, listOf(label("@e1", "Bluetooth", 80), label("@e2", "On", 300))),
        ))
        val main = fakeModel("main") {
            reply { thinking("Read the screen first"); text("Take a look at the Settings home page"); call("phone_observe") }
            call("phone_tap", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_observe")
            answer("Bluetooth is on: the Bluetooth page shows \"On\".")
        }
        val checker = fakeModel("checker") { }
        val end = loop(main, toolDispatcher(screen, skills = catalog), checker = checker,
            knowledge = bundled, skills = catalog, installed = listOf(SETTINGS to "Settings")).run("Check whether Bluetooth is on")
        end as TaskState.Succeeded
        assertEquals("Bluetooth is on: the Bluetooth page shows \"On\".", end.answer)
        assertTrue(end.verified)
        // The source is the screen where "On" was read (step 3)
        assertEquals(listOf(3), end.sources.map { it.step })
        assertEquals(listOf("tap @e2 s1"), screen.calls)
        assertTrue(checker.requests.isEmpty())
        snapshot("a_simple_phone", end, "main" to main)
    }

    // (b) Web: after the site is opened, site knowledge is injected by domain; the sandbox is
    @Test fun webTaskWithSiteKnowledge() = runTest {
        val web = FakeWebPort().apply {
            title = "Zhihu"
            page = pageText("https://www.zhihu.com/hot", "Zhihu", "Hot list\n1. Today's topic")
        }
        val main = fakeModel("main") {
            call("web_navigate", "url" to "https://www.zhihu.com/hot")
            call("web_read_page")
            answer("The top of the Zhihu hot list is \"Today's topic\"")
        }
        val tools = toolDispatcher(FakeScreen(), skills = catalog, web = web, sandbox = FakeSandbox())
        val end = loop(main, tools, knowledge = bundled, skills = catalog).run("Look at the Zhihu hot list in the browser")
        assertTrue("$end", end is TaskState.Succeeded)
        val refs = main.requests[1].messages.contextBodies(ContextKind.SiteKnowledge)
        assertEquals(1, refs.size)
        snapshot("b_web_site_knowledge", end, "main" to main)
    }

    // (c) Empty reply: nudged once; the final answer arrives in chunks and is joined in order
    @Test fun emptyReplyIsNudged() = runTest {
        val main = fakeModel("main") {
            reply { thinking("Thinking") }
            call("phone_observe")
            reply { text("Found it: ", "the home page has a \"Search\" button") }
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Find the search button")
        assertEquals("Found it: the home page has a \"Search\" button", (end as TaskState.Succeeded).answer)
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(main.requests[1].messages.withoutRuntime().last()))
        snapshot("c_empty_reply_nudge", end, "main" to main)
    }

    // (d) Expired ref: the port reports ref_expired, the model reads the screen again and taps
    @Test fun staleRefThenReobserve() = runTest {
        val screen = ScriptedScreen(
            listOf(Screen(APP, listOf(button("@e1", "Search", 100))), Screen(APP, listOf(label("@e1", "Search results", 100)))),
            results = listOf(ActionResult.Failed("ref_expired")),
        )
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_tap", "ref" to "@e1", "snapshotId" to "s1")
            call("phone_observe")
            call("phone_tap", "ref" to "@e1", "snapshotId" to "s2")
            answer("Opened search")
        }
        val end = loop(main, toolDispatcher(screen)).run("Tap search")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue("ref_expired" in main.lastResult(2))
        assertTrue(main.lastResult(2), "\"cause\":\"element_lost\"" in main.lastResult(2))
        snapshot("d_ref_expired", end, "main" to main)
    }

    // (e) Irreversible action: stopped -> confirmation requested -> user declines -> gives up honestly
    @Test fun irreversibleDeclined() = runTest {
        // Only the step that spends money asks first: submitting the order is stopped, consent is requested, the user declines
        val screen = ScriptedScreen(listOf(
            Screen(APP, listOf(label("@e1", "Headphone store", 40), label("@e2", "Total ¥25", 800), button("@e3", "Submit order", 950))),
        ))
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s1")
            call("request_confirmation", "action" to "order", "target" to "Headphone store", "content" to "a pair of headphones", "amount" to "¥25", "app" to APP)
            reportFailure("The user did not approve the order")
        }
        val l = loop(main, toolDispatcher(screen))
        val run = async { l.run("Buy a pair of headphones") }
        advanceUntilIdle()
        assertTrue("${l.state.value}", l.state.value is TaskState.WaitingConfirmation)
        l.answerConfirmation(false)
        val end = run.await()
        assertEquals(TaskState.Failed("The user did not approve the order", FailKind.GaveUp), end)
        assertFalse(screen.calls.any { it.startsWith("tap @e3") })
        assertTrue("confirmation_required" in main.lastResult(2))
        assertTrue("confirmation_declined" in main.lastResult(3))
        snapshot("e_irreversible_declined", end, "main" to main)
    }

    // (f) Several steps at once (do_steps): the batch counts as one step, the sub-steps run one by one
    @Test fun batchSteps() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen(APP, listOf(field("@e1", "Search products", 100), button("@e2", "Search", 200))),
            Screen(APP, listOf(field("@e1", "coffee", 100, hint = false), button("@e2", "Search", 200))),
            Screen(APP, listOf(label("@e1", "Coffee beans ¥89", 300))),
        ))
        val steps = listOf(
            mapOf("tool" to "phone_type_text", "args" to mapOf("text" to "coffee", "ref" to "@e1", "snapshotId" to "s1")),
            mapOf("tool" to "phone_tap", "args" to mapOf("ref" to "@e2", "snapshotId" to "s1")),
        )
        val main = fakeModel("main") {
            call("phone_observe")
            call(DO_STEPS_TOOL, "steps" to steps)
            // The batch does not bring this screen back (a model that does not see pictures): the price can be stated only after reading it
            call("phone_observe")
            answer("Coffee beans ¥89")
        }
        val end = loop(main, toolDispatcher(screen), flags = SpeedFlags(batchSteps = true)).run("Search for coffee and check the price")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(listOf("type @e1 coffee", "tap @e2 s1"), screen.calls)
        snapshot("f_batch_steps", end, "main" to main)
    }

    // (g) Page script: ordinary sub-steps run, an irreversible sub-step is stopped and not run
    @Test fun browserScriptWithGatedSubAction() = runTest {
        val web = FakeWebPort().apply {
            elements = listOf(button("@e1", "Search", 100).copy(resourceId = "#go"), button("@e2", "Submit order", 300).copy(resourceId = "#order"))
        }
        val port = ScriptWebPort(web) { b ->
            b.call("snapshot", JsonObject(emptyMap()))
            b.call("tap", buildJsonObject { put("ref", "@e1") })
            b.call("snapshot", JsonObject(emptyMap()))
            b.call("tap", buildJsonObject { put("ref", "@e2") })
            ScriptRun.Done("\"unreachable\"")
        }
        val main = fakeModel("main") {
            call("web_navigate", "url" to "https://shop.example.com/")
            call(WEB_SCRIPT_TOOL, "code" to "await shiina.tap('@e1'); await shiina.tap('@e2')")
            reportFailure("Placing the order needs the user's confirmation, so the script did not run")
        }
        val end = loop(main, toolDispatcher(FakeScreen(), web = port)).run("Search, then place the order")
        assertTrue("$end", end is TaskState.Failed)
        assertEquals(1, web.calls.count { it.startsWith("tapRef") })
        assertTrue("confirmation_required" in main.lastResult(2))
        snapshot("g_browser_script_gated", end, "main" to main)
    }

    // (h) Provider errors: rate limits, network failures, and 5xx are all temporary, so the same request is resent (what the model saw does not change) and the task finishes
    @Test fun providerErrors() = runTest {
        val main = fakeModel("main") {
            rateLimited(retryAfterMs = 500)
            networkError()
            call("phone_observe")
            serverError(503)
            answer("Found it")
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Find the search button")
        com.example.shiina.core.testing.assertAnswered("Found it", end)
        assertEquals(5, main.requests.size)
        // The same request is resent
        assertEquals(main.requests[3], main.requests[4])
        snapshot("h_provider_errors", end, "main" to main)
    }

    // (i) Context overflow: compress hard, resend, and continue on the same step
    @Test fun contextOverflowCompressesAndContinues() = runTest {
        val main = fakeModel("main") {
            for (i in 1..8) call("wait", "seconds" to 1 + i / 10.0)
            contextOverflow()
            answer("Done waiting")
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Wait a moment")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue(main.requests[9].messages.size < main.requests[8].messages.size)
        snapshot("i_context_overflow", end, "main" to main)
    }

    // (j) Steps used up: the last round is given only end_not_done; when the work is done, answer in text
    @Test fun stepBudgetExhausted() = runTest {
        val main = fakeModel("main") {
            for (i in 1..3) call("wait", "seconds" to 1 + i / 10.0)
            reportFailure("Checked the home page and the menu, not found")
        }
        val end = loop(main, toolDispatcher(FakeScreen()), maxSteps = 3).run("Find night mode")
        assertEquals(TaskState.Failed("Checked the home page and the menu, not found", FailKind.GaveUp), end)
        assertEquals(listOf("end_not_done"), main.requests.last().toolNames)
        snapshot("j_step_budget", end, "main" to main)
    }

    // (k) Output truncated (half a sentence, not an answer, nudged once) and a call whose arguments are not valid JSON
    @Test fun truncatedAndMalformed() = runTest {
        val main = fakeModel("main") {
            truncated("Let me open")
            malformedCall("phone_tap")
            answer("Found it")
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Find the search button")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue("invalid_arguments" in main.lastResult(2))
        snapshot("k_truncated_malformed", end, "main" to main)
    }

    // (l) The price in the answer was never read: the verifier is asked -> one step back naming that spot -> still no match, so it is delivered and marked unconfirmed
    @Test fun ungroundedValueIsNudgedOnceThenLabelled() = runTest {
        val screen = ScriptedScreen(listOf(Screen(APP, listOf(label("@e1", "Coffee beans ¥89", 300)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer("Coffee beans ¥79")
            answer("Coffee beans ¥79 (seen on the page)")
        }
        val checker = fakeModel("checker") {
            verdict("fail", "the screen says ¥89", "Check the price of coffee beans" to null)
            verdict("fail", "the screen says ¥89", "Check the price of coffee beans" to null)
        }
        val end = loop(main, toolDispatcher(screen), checker = checker).run("Check the price of coffee beans")
        end as TaskState.Succeeded
        assertFalse(end.verified)
        assertEquals(listOf("79", "the screen says ¥89"), end.unconfirmed)
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(main.requests[2].messages.withoutRuntime().last()))
        snapshot("l_unconfirmed_labelled", end, "main" to main, "verifier" to checker)
    }

    // (m) Irreversible action: stopped -> confirmation requested -> user agrees -> send -> read "Sent" -> answer; it did something outward, so the answer goes to the verifier too
    // Sending costs nothing: no asking first, send directly, then read once to check
    @Test fun irreversibleDoneDirectlyIsVerified() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen(CHAT, listOf(label("@e1", "Zhang San", 40), field("@e2", "Message"), button("@e3", "+", 950))),
            Screen(CHAT, listOf(label("@e1", "Zhang San", 40), field("@e2", "See you tomorrow", hint = false), button("@e3", "Send", 950))),
            Screen(CHAT, listOf(label("@e1", "Zhang San", 40), label("@e4", "See you tomorrow", 600), label("@e5", "Sent", 640), field("@e2", "Message"))),
        ))
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_type_text", "text" to "See you tomorrow", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s1")
            call("phone_observe")
            answer("Sent \"See you tomorrow\" to Zhang San; the chat shows \"Sent\".")
        }
        val checker = fakeModel("checker") { verdict("pass", "the chat shows Sent", "Send See you tomorrow to Zhang San" to "Sent") }
        val end = loop(main, toolDispatcher(screen), checker = checker).run("Send See you tomorrow to Zhang San")
        assertTrue("$end", end is TaskState.Succeeded && end.verified)
        assertTrue(screen.calls.any { it.startsWith("tap @e3") })
        snapshot("m_irreversible_verified", end, "main" to main, "verifier" to checker)
    }

    // (n) Asked in English, the answer drifts into Korean: one step back before delivering asks the model to rewrite the whole answer in the user's language; the rewritten English answer is then delivered
    @Test fun answerInOtherLanguageIsNudgedOnce() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80), label("@e2", "Android version 14", 300),
            label("@e3", "Used 250.53 GB / 512 GB", 400)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer(FOREIGN_ANSWER)
            answer("Android version: 14 (안드로이드 버전). Storage: 250.53 GB of 512 GB is used (사용 중), as shown on About phone (휴대폰 정보).")
        }
        val end = loop(main, toolDispatcher(screen)).run("What Android version is this phone on, and how much storage is used?")
        end as TaskState.Succeeded
        assertTrue(end.answer, end.answer.startsWith("Android version: 14"))
        val notice = main.requests[2].messages.withoutRuntime().last()
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(notice))
        assertTrue("translation (original)" in (notice.parts.single() as Part.Text).text)
        snapshot("n_answer_language_nudge", end, "main" to main)
    }

    // Still another language after the rewrite: no more nudging, it is delivered as is
    @Test fun answerLanguageIsNudgedOnlyOnce() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80), label("@e2", "Android version 14", 300),
            label("@e3", "Used 250.53 GB / 512 GB", 400)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer(FOREIGN_ANSWER)
            answer(FOREIGN_ANSWER)
        }
        val end = loop(main, toolDispatcher(screen)).run("What Android version is this phone on, and how much storage is used?")
        assertEquals(FOREIGN_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(0, main.remaining)
        assertEquals(3, main.requests.size)
    }

    // Asking on a browser page: that sentence starts with the page description (fixed English), so the language hint and the answer check look only at what the user typed, and a Korean answer is not nudged
    @Test fun browserPageAnswerFollowsTheUserWords() = runTest {
        val attached = AttachedPage.Page("https://shop.example.com/s?k=headphones", "Noise cancelling headphones - Search results")
        val web = FakeWebPort().apply {
            title = attached.title
            page = pageText(attached.url, attached.title, "In-ear noise cancelling headphones B2 Pro 649 yuan\nOver-ear noise cancelling headphones C3 Max 899 yuan")
        }
        val answer = "이 페이지에서 700 위안 이내인 것은 인이어 노이즈 캔슬링 헤드폰 B2 Pro 뿐이고 가격은 649 위안입니다. 오버이어 C3 Max 는 899 위안이라 예산을 넘으므로 B2 Pro 를 고릅니다."
        val main = fakeModel("main") {
            call("web_read_page")
            answer(answer)
        }
        val end = loop(main, toolDispatcher(FakeScreen(), web = web)).run(AttachedPage.compose(attached, "이 페이지에서 700 이내로 하나 골라 줘"))
        assertEquals(answer, (end as TaskState.Succeeded).answer)
        assertEquals(2, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"이 페이지에서 700 이내로 하나 골라 줘\"" in hint)
    }

    // An interjection on a browser page carries newly selected text: the language hint quotes what was typed in the interjection, and a Korean answer is not nudged
    @Test fun browserPageSteerFollowsTheUserWords() = runTest {
        browserPageSteer("방금 고른 것만 보면 돼", quoted = "방금 고른 것만 보면 돼")
    }

    // The interjection only selected text and typed nothing: the language hint keeps the opening words, and a Korean answer is not nudged
    @Test fun selectionOnlySteerKeepsTheOpeningWords() = runTest {
        browserPageSteer("", quoted = "이 페이지에서 700 이내로 하나 골라 줘")
    }

    /** Starts in Korean on a page with an English title; the interjection carries the newly selected text and [words]; the model answers directly in Korean. */
    private suspend fun browserPageSteer(words: String, quoted: String) {
        val attached = AttachedPage.Page("https://shop.example.com/s?k=headphones", "Noise Cancelling Headphones - Search Results")
        val web = FakeWebPort().apply {
            title = attached.title
            page = pageText(attached.url, attached.title, "In-ear noise cancelling headphones B2 Pro 649 yuan\nOver-ear noise cancelling headphones C3 Max 899 yuan")
        }
        val answer = "고른 것은 인이어 노이즈 캔슬링 헤드폰 B2 Pro 이고 가격은 649 위안이라 700 위안 이내입니다. 오버이어 C3 Max 는 899 위안이라 예산을 넘으므로 B2 Pro 를 고릅니다."
        val main = fakeModel("main") { answer(answer) }
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", AttachedPage.compose(attached.copy(selection = "B2 Pro 649"), words))) }
        val end = loop(main, toolDispatcher(FakeScreen(), web = web))
            .run(RunSpec(RunId("r1"), AttachedPage.compose(attached, "이 페이지에서 700 이내로 하나 골라 줘"), "thread-1"), inbox)
        assertEquals(answer, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"$quoted\"" in hint)
    }

    // Quoted an earlier English answer from Shiina and added a short Korean sentence: counting the whole sentence would call it a language switch; the quote is not the user's words, so the hint quotes what was typed and the Korean answer is not nudged
    @Test fun quotedReplyFollowsTheUserWords() = runTest {
        val goal = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, ENGLISH_REPLY), "그럼 어느 쪽이 더 나아")
        assertNotNull(ReplyLanguage.mismatch(goal, HEADPHONES_ANSWER))
        val main = fakeModel("main") { answer(HEADPHONES_ANSWER) }
        val end = loop(main, toolDispatcher(FakeScreen())).run(goal)
        assertEquals(HEADPHONES_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"그럼 어느 쪽이 더 나아\"" in hint)
    }

    // The interjection quotes that English answer: again only what was typed in the interjection counts
    @Test fun quotedSteerFollowsTheUserWords() = runTest {
        val steer = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, ENGLISH_REPLY), "그럼 어느 쪽이 더 나아")
        assertNotNull(ReplyLanguage.mismatch(steer, HEADPHONES_ANSWER))
        val main = fakeModel("main") { answer(HEADPHONES_ANSWER) }
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", steer)) }
        val end = loop(main, toolDispatcher(FakeScreen())).run(RunSpec(RunId("r1"), "Help me compare these two noise cancelling headphones", "thread-1"), inbox)
        assertEquals(HEADPHONES_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"그럼 어느 쪽이 더 나아\"" in hint)
    }

    // The words are short and the attachment name is long English: counting the whole sentence would call it a language switch; the attachment lines are not the user's words, so the Korean answer is not nudged
    @Test fun attachedFileFollowsTheUserWords() = runTest {
        val goal = AttachmentLines.compose("요약해 줘", listOf("/workspace/inbox/Quarterly_Financial_Report_Final_v2.pdf" to "2 KB"))
        assertNotNull(ReplyLanguage.mismatch(goal, REPORT_ANSWER))
        val main = fakeModel("main") { answer(REPORT_ANSWER) }
        val end = loop(main, toolDispatcher(FakeScreen())).run(goal)
        assertEquals(REPORT_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"요약해 줘\"" in hint)
    }

    // (o) A tool call leaked as text (the server did not parse it as a call): not an answer, nudged once; the model calls again through the tool interface and finishes as usual
    @Test fun toolCallLeakedAsTextIsNudgedOnce() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80), label("@e2", "Android version 14", 300)))))
        val main = fakeModel("main") {
            answer(LEAKED_OBSERVE)
            call("phone_observe")
            answer(ANDROID_14)
        }
        val end = loop(main, toolDispatcher(screen)).run("What Android version is this phone on?")
        assertEquals(ANDROID_14, (end as TaskState.Succeeded).answer)
        val notice = main.requests[1].messages.withoutRuntime().last()
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(notice))
        assertTrue("`phone_observe`" in (notice.parts.single() as Part.Text).text)
        snapshot("o_tool_call_as_text_nudge", end, "main" to main)
    }

    // Leaked as text again after the nudge: the task ends and the raw markers are not handed to the user
    @Test fun toolCallLeakedTwiceEndsTheTask() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80)))))
        val main = fakeModel("main") {
            answer(LEAKED_OBSERVE)
            answer(LEAKED_OBSERVE)
        }
        val end = loop(main, toolDispatcher(screen)).run("What Android version is this phone on?")
        end as TaskState.Failed
        assertEquals(FailKind.Model, end.kind)
        assertFalse(end.reason, "<tool_call>" in end.reason)
        assertEquals(2, main.requests.size)
    }

    // Leaked once more after real tool calls: each one still gets a single nudge (an occasional server-side problem happens more than once in a long task)
    @Test fun toolCallLeakAfterARealCallIsNudgedAgain() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80), label("@e2", "Android version 14", 300)))))
        val main = fakeModel("main") {
            answer(LEAKED_OBSERVE)
            call("phone_observe")
            answer(LEAKED_OBSERVE)
            answer(ANDROID_14)
        }
        val end = loop(main, toolDispatcher(screen)).run("What Android version is this phone on?")
        assertEquals(ANDROID_14, (end as TaskState.Succeeded).answer)
        assertEquals(0, main.remaining)
    }

    // The answer does talk about this format but mentions none of this task's tools: delivered as usual
    @Test fun answerAboutToolCallMarkupIsDelivered() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "Settings", 80)))))
        val explanation = "Some models wrap tool calls in <tool_call>, with <function=tool name> and several <parameter=parameter name> inside."
        val main = fakeModel("main") { answer(explanation) }
        val end = loop(main, toolDispatcher(screen)).run("What does the model's tool call format look like?")
        assertEquals(explanation, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
    }

    // (p) An interjection interrupts a reply that is still streaming: the text the user saw is recorded in history as a text-only reply, the interjection follows it, and the model is asked again with both
    @Test fun steerKeepsTheInterruptedReply() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "Bluetooth", 80), label("@e2", "On", 300)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer("Bluetooth is on: the Bluetooth page shows \"On\".")
        }
        val model = InterruptibleStream(main, listOf("Let me check", "Let me check whether WLAN is on"))
        val inbox = RunInbox()
        val running = async {
            AgentLoop(model, toolDispatcher(screen), SystemPrompt.identity(), clock = { CLOCK }, zone = ZoneOffset.UTC, streamReplies = true)
                .run(RunSpec(RunId("r1"), "Check whether WLAN is on", "thread-1"), inbox)
        }
        model.entered.await()
        inbox.send(RunInput.Steer("m1", "Not WLAN, Bluetooth"))
        val end = running.await()
        assertTrue(model.cancelled)
        assertEquals("Bluetooth is on: the Bluetooth page shows \"On\".", (end as TaskState.Succeeded).answer)
        val seen = main.requests[0].messages
        val kept = seen.indexOfFirst { it.role == Role.Assistant }
        assertEquals(listOf(Part.Text("Let me check whether WLAN is on")), seen[kept].parts)
        assertTrue((seen[kept + 1].parts.first() as Part.Text).text.startsWith(AgentLoop.STEER_MARKER))
        // The language hint quotes what the user typed in the interjection, without the interjection marker
        val hint = seen.runtimeState()
        assertTrue(hint, "latest message: \"Not WLAN, Bluetooth\"" in hint)
        snapshot("p_steer_keeps_interrupted_reply", end, "main" to main)
    }

    private companion object {
        const val LEAKED_OBSERVE = "<tool_call>\n<function=phone_observe>\n</function>\n</tool_call>"
        const val ANDROID_14 = "This phone runs Android 14, seen on the About phone page."
        const val ENGLISH_REPLY = "The first pair costs 399 dollars and has the best noise cancelling. " +
            "The second pair costs 429 dollars and is more comfortable on long flights."
        const val HEADPHONES_ANSWER = "무엇을 더 중요하게 보느냐에 따라 다릅니다. 첫 번째 제품은 30달러 더 싸고 소음 차단이 더 좋습니다. 두 번째 제품은 오래 착용해도 편해서 장거리 비행에 적합합니다. 가격 대비 성능만 보면 첫 번째 제품을 고르면 됩니다."
        const val REPORT_ANSWER = "이번 분기 보고서의 핵심은 세 가지입니다. 매출은 지난 분기보다 조금 늘었고 비용 관리는 잘 되었습니다. 다음 분기의 중점은 해외 시장을 넓히는 것입니다."
        const val FOREIGN_ANSWER = "휴대폰 정보 화면을 열어서 확인했습니다. 안드로이드 버전은 14이고 저장 공간은 전체 512 기가바이트 가운데 250.53 기가바이트를 사용 중입니다. 두 숫자 모두 화면에 표시된 그대로입니다."
        const val CLOCK = 1_761_300_000_000L
        const val SETTINGS = "com.android.settings"
        const val CHAT = "com.chat"
        const val APP = "com.x"
        fun pageText(url: String, title: String, text: String) =
            PageText(url, title, text, emptyList(), emptyList(), false, null)
    }
}