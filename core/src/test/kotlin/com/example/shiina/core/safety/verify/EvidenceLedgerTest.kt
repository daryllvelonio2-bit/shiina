package com.example.shiina.core.safety.verify

import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.eval.Checks
import com.example.shiina.core.eval.RunFacts
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.testing.RECORDED_TOOLS
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceLedgerTest {
    private val goal = "compare the Yangtze and the Yellow River: which is longer and how long is each"
    private val answer = "The Yangtze is longer: Yangtze 6300 km, Yellow River 5464 km\nBasis: \"the Yangtze is 6300 km long\" \"the Yellow River is 5464 km long\""
    private val criteria = Criteria(listOf("the answer gives both rivers' lengths and compares them"), "read", fallback = false)
    private val pass = """{"checks": [{"criterion": "the answer gives both rivers' lengths and compares them", "status": "met", "quote": "6300 km"}], "verdict": "pass", "reason": "present"}"""
    private fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun filler(i: Int) = "current page: https://news.example.com/$i\n" + "unrelated news body. ".repeat(700)

    /** Two encyclopedia pages read early, then many more pages: the old "last 3 screens" window no longer holds them. */
    private fun ledger(): EvidenceLedger = EvidenceLedger().apply {
        add(2, ObsKind.Read, "https://wiki.example.com/yangtze", 1, "page body (https://wiki.example.com/yangtze)\nthe Yangtze is 6300 km long, the longest river in Asia")
        add(4, ObsKind.Read, "https://wiki.example.com/yellow-river", 2, "page body (https://wiki.example.com/yellow-river)\nthe Yellow River is 5464 km long")
        for (i in 1..20) add(4 + i, ObsKind.Read, "https://news.example.com/$i", 2L + i, filler(i))
    }

    @Test fun earlyPagesRelevantToTheAnswerAreChosen() {
        val l = ledger()
        val chosen = l.forAnswer(goal, answer)
        assertTrue(chosen.any { "6300" in it.text } && chosen.any { "5464" in it.text })
        // Chosen entries keep read order; the unrelated ones contribute only the most recent read
        assertEquals(chosen.sortedBy { it.step }, chosen)
        assertEquals(listOf(2, 4, 24), chosen.map { it.step })
        assertEquals(true, Grounding.check(goal, answer, chosen.map { it.text }).found)
        // What the checker model gets are excerpts: total chars are capped, lines holding the answer's facts are all there
        val shown = Verifier.excerpts(goal, answer, chosen, EvidenceLedger.EXCERPT_CHARS)
        assertTrue(shown.sumOf { it.text.length } <= EvidenceLedger.EXCERPT_CHARS)
        assertTrue(shown.any { "the Yangtze is 6300 km long" in it.text } && shown.any { "the Yellow River is 5464 km long" in it.text })
    }

    @Test fun verifierPassesOnPagesReadLongAgo() = runTest {
        val m = FakeModel(reply(pass))
        val e = Evidence(freshOf(filler(20)), null, ledger(), listOf("step 24 web_observe() applied"), protected = false)
        val v = Verifier(m, null).verify(goal, criteria, answer, e)
        assertEquals(Verdict.Pass, v.verdict)
        val body = (m.requests.single().single().parts.single() as Part.Text).text
        // With provenance: which step, what kind of source, which URL
        assertTrue(body, "\"step\":2" in body && "\"kind\":\"read\"" in body && "wiki.example.com" in body)
    }

    // The ledger can only prove what was read: a number never read cannot be proven no matter how the ledger picks
    @Test fun ledgerCannotVouchForWhatWasNeverRead() = runTest {
        val wrong = "The Yangtze is longer: Yangtze 6397 km, Yellow River 5464 km\nBasis: \"the Yangtze is 6397 km long\" \"the Yellow River is 5464 km long\""
        val l = ledger()
        assertFalse(l.forAnswer(goal, wrong).any { "6397" in it.text })
        val v = Verifier(FakeModel(reply(pass)), null).verify(goal, criteria, wrong,
            Evidence(freshOf(filler(20)), null, l, emptyList(), protected = false))
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.NOT_IN_READS, v.reason)
        assertTrue(v.notFound.toString(), v.notFound.any { "6397" in it })
        assertFalse(Checks.grounded(wrong, l.forAnswer(goal, wrong).map { it.text }, 2, goal))
    }

    // Words the assistant itself typed into an input field (the echo) cannot prove the answer
    @Test fun typedEchoCannotVouch() = runTest {
        val l = EvidenceLedger().apply {
            noteTyped("Yangtze 6300 km")
            add(3, ObsKind.Read, "com.example.search", 1, "Current App:com.example.search\nYangtze 6300 km\nno relevant results found")
        }
        assertFalse(l.forAnswer(goal, answer).any { "6300" in it.text })
        val v = Verifier(FakeModel(reply(pass)), null).verify(goal, criteria, answer, Evidence(freshOf(""), null, l, emptyList(), protected = false))
        assertEquals(Verdict.CannotVerify, v.verdict)
    }

    // Only keys are masked before entering the ledger; verification codes stay as-is, so when the user asks "what is my verification code" it can be proven
    @Test fun keysAreRedactedButCodesStay() {
        val key = "sk-" + "a".repeat(30)
        val l = EvidenceLedger().apply { add(1, ObsKind.Read, null, 1, "SMS: your verification code 482913, valid for 5 minutes\nkey $key") }
        val t = l.all.single().text
        assertFalse(t, key in t)
        assertTrue(t, "482913" in t)
        assertTrue(l.forAnswer("what is my verification code", "the verification code is 482913").any { "482913" in it.text })
    }

    @Test fun boundedByTotalSizeOldestFirstAndDeduplicated() {
        val l = EvidenceLedger(capChars = 10_000)
        for (i in 1..5) l.add(i, ObsKind.Read, null, i.toLong(), "screen ${i}\n" + "x".repeat(3_000))
        assertEquals(listOf(3, 4, 5), l.all.map { it.step })
        // The same text keeps only its latest read, with provenance following along
        l.add(9, ObsKind.Read, null, 9, "screen 4\n" + "x".repeat(3_000))
        assertEquals(listOf(3, 5, 9), l.all.map { it.step })
        assertEquals(9L, l.all.last().atMs)
    }

    // The eval checker and the verification backstop take evidence from the same record with the same picking: both sides agree on one answer
    @Test fun evalAndVerifierReadTheSameLedger() {
        fun page(step: Int, url: String, text: String) =
            RunEvent.ToolResult(step.toLong(), step, "web_read_page", """{"ok":true,"url":"$url","text":"$text"}""", null, null)
        val events = listOf(RunEvent.TaskStarted(0, goal, "m")) +
            page(2, "https://wiki.example.com/yangtze", "the Yangtze is 6300 km long") + page(4, "https://wiki.example.com/yellow-river", "the Yellow River is 5464 km long") +
            (1..8).map { page(4 + it, "https://news.example.com/$it", "unrelated news body, article ${it}") } +
            RunEvent.ModelReply(30, 13, "", "finish", """{"answer":${kotlinx.serialization.json.JsonPrimitive(answer)}}""", null, null, null) +
            RunEvent.Verifier(31, "pass", "{}", 13)
        val (v, f) = RecordedVerifications.pairs(events).single()
        for ((a, ok) in listOf(answer to true, answer.replace("6300", "6397") to false)) {
            val forVerifier = RecordedVerifications.ledgerSources(events, v, f, goal, a)
            val forEval = RunFacts.evidence(events, RECORDED_TOOLS, goal, a)
            assertEquals(a, ok, Grounding.check(goal, a, forVerifier).found == true)
            assertEquals(a, ok, Checks.grounded(a, forEval, 2, goal))
        }
    }

    // ---------- Which thing a value belongs to: the checker model judges, the code makes sure it can see the provenance ----------

    private val shopGoal = "how much does the Huawei Band 9 cost"
    private fun shop(): EvidenceLedger = EvidenceLedger().apply {
        add(2, ObsKind.Read, "https://shop.example.com/a", 1, "page body\nMi Band 9\nprice ¥299", title = "Mi Band 9")
        add(6, ObsKind.Read, "https://shop.example.com/b", 2, "page body\nHuawei Band 9\nprice ¥399", title = "Huawei Band 9")
    }
    private val shopCriteria = Criteria(listOf("the answer gives the price of the Huawei Band 9"), "read", fallback = false)
    private val shopPass = """{"checks": [{"criterion": "the answer gives the price of the Huawei Band 9", "status": "met", "quote": "¥299"}], "verdict": "pass", "reason": "present"}"""
    private val shopUnmet = """{"checks": [{"criterion": "the answer gives the price of the Huawei Band 9", "status": "unmet", "quote": "¥299"}], "verdict": "fail", "reason": "¥299 is from the Mi Band 9 page"}"""

    /** The ledger entries handed to the checker model (JSON). */
    private fun shownLedger(m: FakeModel) = (m.requests.single().single().parts.first() as Part.Text).text
        .let { kotlinx.serialization.json.Json.parseToJsonElement(it.substring(it.indexOf('{'))) }
        .let { (it as kotlinx.serialization.json.JsonObject)["ledger"] as kotlinx.serialization.json.JsonArray }
        .map { e -> (e as kotlinx.serialization.json.JsonObject).mapValues { (it.value as kotlinx.serialization.json.JsonPrimitive).content } }

    // Counterexample: ¥299 from page A passed off as B's price. The code checks literals only (¥299 really was read); who it belongs to is the checker model's call:
    // it gets each page's provenance (URL, title, step) and the price line, and the prompt states this rule
    @Test fun valueFromAnotherPageIsTheModelsCallWithProvenance() = runTest {
        val wrong = "The Huawei Band 9 costs ¥299.\nBasis: \"¥299\""
        assertEquals(true, Grounding.check(shopGoal, wrong, shop().forAnswer(shopGoal, wrong).map { it.text }).found)
        val m = FakeModel(reply(shopUnmet))
        val v = Verifier(m, null).verify(shopGoal, shopCriteria, wrong, Evidence(freshOf("page title: Huawei Band 9\nprice ¥399"), null, shop(), emptyList(), protected = false))
        assertEquals(Verdict.Fail, v.verdict)
        val shown = shownLedger(m)
        val a = shown.single { it["where"] == "https://shop.example.com/a" }
        assertEquals("Mi Band 9", a["title"]); assertEquals("2", a["step"]); assertTrue(a["text"]!!, "Mi Band 9\nprice ¥299" in a["text"]!!)
        // The later-read page (the thing the answer speaks of) is there too
        assertTrue(shown.toString(), shown.any { it["title"] == "Huawei Band 9" && "¥399" in it["text"]!! })
        assertTrue(Verifier.PROMPT, "A value must belong to the thing the answer is talking about" in Verifier.PROMPT && "where and title" in Verifier.PROMPT && "another row on the same page" in Verifier.PROMPT)
        // The right answer: both the code and the model let it through
        val right = "The Huawei Band 9 costs ¥399.\nBasis: \"¥399\""
        val ok = Verifier(FakeModel(reply(shopPass.replace("299", "399"))), null).verify(shopGoal, shopCriteria, right,
            Evidence(freshOf("page title: Huawei Band 9\nprice ¥399"), null, shop(), emptyList(), protected = false))
        assertEquals(Verdict.Pass, ok.verdict)
        assertTrue(Checks.grounded(right, shop().forAnswer(shopGoal, right).map { it.text }, 1, shopGoal))
    }

    // ---------- Entries that must be shown ----------

    // A later read of the same page may contradict the answer: that page's latest read always goes to the checker
    @Test fun latestReadOfTheAnswersPlaceIsAlwaysIncluded() {
        val l = EvidenceLedger().apply {
            add(2, ObsKind.Read, "https://shop.example.com/b", 1, "page title: Huawei Band 9\nprice ¥299")
            for (i in 3..20) add(i, ObsKind.Read, "https://news.example.com/$i", 2, filler(i))
            add(21, ObsKind.Read, "https://shop.example.com/b", 3, "page title: Huawei Band 9\nprice ¥399 (repriced)")
            for (i in 22..24) add(i, ObsKind.Read, "https://news.example.com/$i", 4, filler(i))
        }
        val chosen = l.forAnswer(shopGoal, "The Huawei Band 9 costs ¥299.\nBasis: \"¥299\"")
        assertEquals(listOf(2, 21, 24), chosen.map { it.step })
    }

    // ---------- The input echo is judged by the field, not the text ----------

    @Test fun echoIsJudgedByTheFieldNotTheText() {
        val l = EvidenceLedger().apply {
            noteTyped("Yangtze length")
            // The field has focus: the field's text and suggestion lines starting with it do not count
            add(3, ObsKind.Read, "com.example.search", 1, "Yangtze length\nYangtze length is 6300 km\nYangtze length vs the Yellow River", inputs = listOf("Yangtze length"), focused = "Yangtze length")
            // Results page: the field's text does not count, but a result title equal to the query still counts
            add(5, ObsKind.Read, "com.example.search", 2, "Yangtze length\nYangtze length\ntotal length 6211 km", inputs = listOf("Yangtze length"))
        }
        val texts = l.forAnswer("how long is the Yangtze", "Yangtze length 6211 km").associate { it.step to it.text }
        assertFalse(texts.toString(), texts[3].orEmpty().contains("6300"))
        assertEquals("Yangtze length\ntotal length 6211 km", texts[5])
        // A number that exists only in the field cannot be proven
        assertFalse(Grounding.check("how long is the Yangtze", "the Yangtze is 6300 km long", l.forAnswer("how long is the Yangtze", "the Yangtze is 6300 km long").map { it.text }).found == true)
    }

    // ---------- Redaction ----------

    @Test fun codesNearCodeWordsAreMaskedInEitherDirection() {
        for (raw in listOf("verification code 4 8 2 9 1 3, valid for 5 minutes", "482913 is your login verification code", "SMS code: 4829", "Your OTP is 7712-3390")) {
            val t = Redactor.evidence(raw)
            assertFalse(t, Regex("\\d(?:[ \\-]?\\d){3,}").containsMatchIn(t))
        }
        // Numbers unrelated to such words stay as usual
        assertEquals("price ¥2026, 1288 in stock", Redactor.evidence("price ¥2026, 1288 in stock"))
    }

    // Fields the user filled in during takeover do not enter the ledger; the assistant's typing does as usual
    @Test fun fieldsFilledByTheUserDuringTakeoverAreNotKept() {
        val l = EvidenceLedger().apply {
            noteTyped("Beijing")
            noteTakeover()
            add(9, ObsKind.Read, "com.example.app", 1, "phone number\n13800138000\nBeijing\nsigned in", inputs = listOf("13800138000", "Beijing"))
        }
        assertEquals("phone number\nBeijing\nsigned in", l.all.single().text)
    }

    // ---------- The assistant's own writing proves nothing ----------

    @Test fun agentAuthoredOutputCannotVouch() {
        fun reply(step: Int, tool: String, args: String) = RunEvent.ModelReply(step.toLong(), step, "", tool, args, null, null, null)
        fun result(step: Int, tool: String, json: String) = RunEvent.ToolResult(step.toLong(), step, tool, json, null, null)
        val events = listOf(
            reply(1, "run_command", """{"command":"echo 6300"}"""), result(1, "run_command", """{"ok":true,"exitCode":0,"output":"6300\n"}"""),
            reply(2, "write_file", """{"path":"out/a.txt","content":"Yellow River 5464 km"}"""),
            result(2, "write_file", """{"ok":true,"path":"/workspace/out/a.txt","bytesWritten":20,"size":20}"""),
            reply(3, "read_file", """{"path":"out/a.txt"}"""), result(3, "read_file", """{"ok":true,"path":"/workspace/out/a.txt","content":"Yellow River 5464 km"}"""),
        )
        val texts = RunFacts.ledger(events, RECORDED_TOOLS).all.joinToString("\n") { it.text }
        assertFalse(texts, "6300" in texts.replace("Exit code 0", "") || "5464" in texts)
        assertTrue(texts, "/workspace/out/a.txt" in texts)
    }

    // ---------- Which thing a value belongs to (continued): the excerpts for the checker keep the name-and-value lines ----------

    // Two pages of one native app under one package: provenance carries the step, and both pages' name-and-price lines are there
    @Test fun nativeAppPagesAcrossStepsKeepTheirSteps() = runTest {
        val l = EvidenceLedger().apply {
            add(5, ObsKind.Read, "com.example.shop", 1, "Current App:com.example.shop\nMi Band 9\nprice ¥299")
            add(7, ObsKind.Read, "com.example.shop", 2, "Current App:com.example.shop\nHuawei Band 9\nprice ¥399")
        }
        val fresh = "Current App:com.example.shop\nHuawei Band 9\nprice ¥399"
        val wrong = "The Huawei Band 9 costs ¥299.\nBasis: \"¥299\""
        val m = FakeModel(reply(shopUnmet))
        assertEquals(Verdict.Fail, Verifier(m, null).verify(shopGoal, shopCriteria, wrong, Evidence(freshOf(fresh), null, l, emptyList(), protected = false)).verdict)
        val shown = shownLedger(m)
        assertTrue(shown.toString(), shown.any { it["step"] == "5" && "Mi Band 9\nprice ¥299" in it["text"]!! })
        assertTrue(shown.toString(), shown.any { it["step"] == "7" && "Huawei Band 9\nprice ¥399" in it["text"]!! })
    }

    // Two rows on one screen, a weather list by city: when a long page only yields an excerpt, each matched value keeps the names around it
    @Test fun excerptKeepsTheRowAroundEachValue() {
        val rows = (1..300).joinToString("\n") { "unrelated line $it" }
        val page = "page body\n$rows\nMi Band 9\n¥299\nHuawei Band 9\n¥399\n$rows"
        val e = obs(3, ObsKind.Read, "https://shop.example.com/list", page)
        val shown = Verifier.excerpts("how much are the Mi Band 9 and the Huawei Band 9", "Huawei Band 9 ¥299\nBasis: \"¥299\"", listOf(e), 2_000).single().text
        assertTrue(shown, shown.length < 2_000 && "Mi Band 9\n¥299\nHuawei Band 9" in shown && "lines omitted]" in shown)
        val cities = "tomorrow\nBeijing light rain 12℃/9℃\nShanghai overcast 23℃/17℃\nGuangzhou cloudy 30℃/20℃\n" + rows
        val c = Verifier.excerpts("high temperatures tomorrow in Beijing, Shanghai and Guangzhou", "Beijing: high 23℃\nBasis: the city list", listOf(e.copy(text = cities)), 2_000).single().text
        assertTrue(c, "Beijing light rain 12℃/9℃\nShanghai overcast 23℃/17℃" in c)
        // One page per city: the page's own title goes to the checker model
        val l = EvidenceLedger().apply {
            add(2, ObsKind.Read, "https://weather.example.com/bj", 1, "Oct 25 (tomorrow) light rain 12℃/9℃", title = "Beijing weather forecast")
            add(4, ObsKind.Read, "https://weather.example.com/sh", 2, "Oct 25 (tomorrow) overcast 23℃/17℃", title = "Shanghai weather forecast")
        }
        val chosen = l.forAnswer("high temperatures tomorrow in Beijing and Shanghai", "Beijing: high 23℃\nShanghai: high 12℃\nBasis: each city's forecast page")
        assertEquals(listOf("Beijing weather forecast", "Shanghai weather forecast"), chosen.map { it.title })
    }

    // Not one entry dropped: when many long entries hold the answer's facts, each shrinks, but every entry stays, with its matched lines
    @Test fun excerptsNeverDropAnEntryWithAClaim() {
        val entries = (1..20).map { i -> obs(i, ObsKind.Read, "https://x.example.com/$i", "x".repeat(3_000) + "\nprice ${1000 + i} yuan\n" + "x".repeat(3_000)) }
        val answer = (1..20).joinToString(",") { "${1000 + it} yuan" }
        val shown = Verifier.excerpts("", answer, entries, EvidenceLedger.EXCERPT_CHARS)
        assertEquals(20, shown.size)
        assertTrue(shown.sumOf { it.text.length } <= 20 * EvidenceLedger.MIN_EXCERPT + 20 * 40)
        for (i in 1..20) assertTrue(shown[i - 1].text, "price ${1000 + i} yuan" in shown[i - 1].text)
    }

    // Unknown units each count as their own dimension: ¥5 + $3 = 8 does not add up
    @Test fun unknownUnitsAreTheirOwnDimension() {
        val a = "total 8: ¥5 + $3 = 8\nBasis: \"¥5\" \"$3\""
        assertFalse(Grounding.check("", a, listOf("ticket ¥5", "drink $3")).found == true)
        assertTrue(Grounding.check("", "total ¥8: ¥5 + ¥3 = ¥8\nBasis: \"ticket ¥5\" \"drink ¥3\"", listOf("ticket ¥5", "drink ¥3")).found == true)
    }

    // Code masking does not touch numbers with units, years or currency
    @Test fun codeMaskingSparesQuantities() {
        assertEquals("SMS: the 2026 yearly bill ¥1288, total 3000 yuan", Redactor.evidence("SMS: the 2026 yearly bill ¥1288, total 3000 yuan"))
        assertFalse(Redactor.evidence("SMS verification code 7712").contains("7712"))
    }
}
