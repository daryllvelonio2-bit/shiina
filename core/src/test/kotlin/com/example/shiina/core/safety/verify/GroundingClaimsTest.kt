package com.example.shiina.core.safety.verify

import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fallback checks only concrete facts in the answer: the answer's own narration (counts, ranks, steps) and citation numbers are not values to verify; invented values are still blocked. */
class GroundingClaimsTest {
    private fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val criteria = Criteria(listOf("the answer gives the top question and its heat"), "read", fallback = false)
    private val pass = """{"checks": [{"criterion": "the answer gives the top question and its heat", "status": "met", "quote": "15.61M heat"}], "verdict": "pass", "reason": "on screen"}"""
    private val hot = "Current App:com.example.qa\nTrending\nWhy is the autumn sky so blue\n15.61M heat\nCan the Milky Way still be seen in cities\n9.82M heat\n" +
        "What does staying up late cost\n6.55M heat\nWhy do cats love cardboard boxes\n4.31M heat\nHow to choose a first job\n3.07M heat"
    private fun screen(fresh: String = hot, shot: ByteArray? = null) =
        Evidence(freshOf(fresh), shot, EvidenceLedger(), listOf("Step 1 phone_launch_app(com.example.qa) ok"), protected = false)

    // Measured: the 1 and 5 in "visible ranks from 1 to 5" in the basis were taken as on-screen values; the screen only has "15.61M heat", so a correct answer was judged unverifiable
    @Test fun narrativeCountsAndRanksInBasisAreNotRequired() = runTest {
        val answer = "Trending top five:\n1. Why is the autumn sky so blue (15.61M heat)\n2. Can the Milky Way still be seen in cities\n3. What does staying up late cost\n4. Why do cats love cardboard boxes\n5. How to choose a first job\n" +
            "Basis: the trending page shows a ranked list from 1 to 5, 5 items in total, the first has 15.61M heat"
        assertEquals(true, Grounding.found("what is the trending top five", answer, listOf(hot)))
        assertEquals(Verdict.Pass, Verifier(FakeModel(reply(pass)), null).verify("what is the trending top five", criteria, answer, screen()).verdict)
        // Small counts and step numbers in the conclusion are not values either
        assertEquals(true, Grounding.found("what is the trending top item", "Step 3 saw the trending list, 5 items, the first is \"Why is the autumn sky so blue\"\nBasis: trending page", listOf(hot)))
    }

    // Measured: in "@e46glued" a \b does not see a boundary between digit and letter, 46 was taken as a value to verify
    @Test fun citationRefsGluedToTextAreStripped() {
        val styles = listOf(
            "The trending top item is \"Why is the autumn sky so blue\", 15.61M heat\nBasis: @e46shows \"Why is the autumn sky so blue\", @e47shows 15.61M heat",
            "The trending top item is \"Why is the autumn sky so blue\"@e46, heat 15.61M@e47.\nBasis: the trending page (@e46) shows this title",
            "The trending top item is \"Why is the autumn sky so blue\" [@e46, @e47]\nBasis: @v2 contains \"15.61M heat\"",
        )
        for (a in styles) assertEquals(a, true, Grounding.found("what is the trending top item", a, listOf(hot)))
        assertEquals(" shows", Grounding.stripRefs("@e46shows"))
    }

    @Test fun madeUpNumberWithUnitIsCaught() = runTest {
        val answer = "The trending top item is \"Why is the autumn sky so blue\", heat 18M\nBasis: trending page item 1"
        val g = Grounding.check("what is the trending top item", answer, listOf(hot))
        assertEquals(false, g.found)
        assertEquals(listOf("18M"), g.unmatched.map { it.text })
        val v = Verifier(FakeModel(reply(pass)), null).verify("what is the trending top item", criteria, answer, screen())
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.NOT_IN_READS, v.reason)
        assertEquals(listOf("18M"), v.notFound)
        // Having seen a screenshot does not let it pass either: a number can be written as text, and if the text lacks it, it is absent
        val seen = Verifier(FakeModel(reply(pass)), FakeModel(reply(pass))).verify("what is the trending top item", criteria, answer, screen(shot = byteArrayOf(1)))
        assertEquals(Verdict.CannotVerify, seen.verdict)
        // Prices and percentages work the same way
        assertEquals(false, Grounding.found("how much", "now $39\nBasis: product page", listOf("product page\nnow $49")))
        assertEquals(false, Grounding.found("approval rate", "approval rate 97%\nBasis: product page", listOf("product page\napproval rate 96%")))
    }

    @Test fun madeUpQuotedTitleIsCaught() = runTest {
        val answer = "The trending top item is \"Why autumn makes you sleepy\"\nBasis: trending page item 1 \"Why autumn makes you sleepy\""
        assertEquals(false, Grounding.found("what is the trending top item", answer, listOf(hot)))
        val v = Verifier(FakeModel(reply(pass)), null).verify("what is the trending top item", criteria, answer, screen())
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(listOf("Why autumn makes you sleepy"), v.notFound)
        // An unquoted "label: value" is not a literal fact to verify (whether the value text is right is judged by the verify model; the prompt requires names and titles verbatim); written as a quote it is verified
        val detail = listOf("Title: Why is the autumn sky so blue\nAuthor Wang")
        assertEquals(false, Grounding.found("article title", "Title: \"Why autumn makes you sleepy\"\nBasis: detail page", detail))
        assertEquals(true, Grounding.found("article title", "Title: \"Why is the autumn sky so blue\"\nBasis: detail page", detail))
        assertTrue(Verifier.PROMPT, "name" in Verifier.PROMPT && "title" in Verifier.PROMPT)
        // The answer's own structure ("Conclusion:") is not a screen field
        assertEquals(true, Grounding.found("trending top item", "Conclusion: the first is the hottest, it is \"Why is the autumn sky so blue\"\nBasis: trending page", listOf(hot)))
    }

    @Test fun datesAndTimesAreClaims() {
        val s = listOf("Order details\nOrder time 2026-10-23 14:05\nShipped")
        assertEquals(true, Grounding.found("when was the order placed", "ordered 2026-10-23 14:05\nBasis: order details \"Shipped\"", s))
        assertEquals(false, Grounding.found("when was the order placed", "ordered 2026-10-22 14:05\nBasis: order details \"Shipped\"", s))
        assertEquals(false, Grounding.found("when was the order placed", "ordered 2026-10-23 15:05\nBasis: order details \"Shipped\"", s))
    }

    // States like a selected radio or an enabled switch are not in the text: a verifier that has seen the screenshot may judge pass on that basis, recorded as image-verified
    @Test fun visualStateIsGroundedByImageOnlyWhenAnImageWasSent() = runTest {
        val shown = "Delivery\nStandard\nExpress\n$12"
        val answer = "the current selection is \"Standard\" \"Selected\", fee $12\nBasis: the delivery section"
        val crit = Criteria(listOf("the answer gives the currently selected delivery option"), "read", fallback = false)
        val ok = """{"checks": [{"criterion": "the answer gives the currently selected delivery option", "status": "met", "quote": "Standard"}], "verdict": "pass", "reason": "in the screenshot Standard is the selected one"}"""
        val v = Verifier(FakeModel(reply(ok)), FakeModel(reply(ok))).verify("which delivery is selected", crit, answer, screen(shown, shot = byteArrayOf(1)))
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(Verifier.IMAGE, v.groundedBy)
        assertEquals(listOf("Selected"), v.notFound)
        // No screenshot: the same answer cannot be verified
        val noImage = Verifier(FakeModel(reply(ok)), null).verify("which delivery is selected", crit, answer, screen(shown))
        assertEquals(Verdict.CannotVerify, noImage.verdict)
        // When the text all matches it is text verification as usual
        val plain = Verifier(FakeModel(reply(ok)), FakeModel(reply(ok))).verify("which delivery is selected", crit, "the selection is \"Standard\"\nBasis: the delivery section", screen(shown, byteArrayOf(1)))
        assertEquals(null, plain.groundedBy)
    }

    @Test fun timeoutGrowsWithEvidenceAndIsCapped() {
        assertEquals(Verifier.TIMEOUT_MS, Verifier.timeoutMs(500, 0))
        assertTrue(Verifier.timeoutMs(40 * 1024, 1) > Verifier.timeoutMs(500, 1))
        assertTrue(Verifier.timeoutMs(500, 1) > Verifier.timeoutMs(500, 0))
        assertEquals(Verifier.MAX_TIMEOUT_MS, Verifier.timeoutMs(10_000_000, 3))
    }

    @Test fun timeoutRetriesOnceWithTrimmedEvidence() = runTest {
        val bodies = mutableListOf<String>()
        val slowOnce = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                bodies += (messages.single().parts.first() as Part.Text).text
                if (bodies.size == 1) delay(Verifier.MAX_TIMEOUT_MS + 1_000)
                return reply(pass)
            }
        }
        // Each entry contains the value from the answer: on re-ask no entry is dropped, excerpts are shorter, actions keep only the most recent
        val old = (1..5).map { "old screen read $it\n" + "x".repeat(1_500) + "\n" + "x".repeat(1_500) + "\n15.61M heat\n" + "x".repeat(1_500) }
        val e = Evidence(freshOf(hot), null, ledgerOf(old), (1..30).map { "Step $it tap ok" }, protected = false)
        val v = Verifier(slowOnce, null).verify("what is the trending top item", criteria, "The trending top item is \"Why is the autumn sky so blue\", 15.61M heat\nBasis: trending page", e)
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(2, bodies.size)
        assertTrue("Step 1" in bodies[0] && bodies[0].length < 12_000)
        assertFalse(bodies[1], "Step 1 tap" in bodies[1])
        assertTrue("Step 30" in bodies[1] && bodies[1].length < bodies[0].length)
        assertEquals(6, Regex("15.61M heat").findAll(bodies[1]).count())
    }
}
