package com.example.shiina.core.safety.verify

import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Models write answers and quotes in many different formats: both sides are normalised before comparison, so a correct answer is never judged "not found" over formatting. */
class GroundingFormatsTest {
    private val screen = listOf("Current app:com.example.notes\nGetting Started with Jetpack Compose\nReads 53,000\nPrice ¥128")

    @Test fun citationStylesAreNotPartOfTheAnswer() {
        val styles = listOf(
            "The latest one is \"Getting Started with Jetpack Compose\" (@e16)\nGrounding: the on-screen title \"Getting Started with Jetpack Compose\" (@e16)",
            "The latest one is \"Getting Started with Jetpack Compose\" [@e16, @e17]\nGrounding: \"Getting Started with Jetpack Compose\"",
            "The latest one is \"Getting Started with Jetpack Compose\" [1]\nGrounding: \"Getting Started with Jetpack Compose\"[^1]",
            "The latest one is Getting Started with Jetpack Compose @e16.\nGrounding: Getting Started with Jetpack Compose [2]",
            // No-break spaces: NFKC folds them away, same as full-width forms
            "The latest one is \"Getting\u00A0Started\u00A0with\u00A0Jetpack\"\nGrounding: \"Getting\u00A0Started\u00A0with\u00A0Jetpack\"",
        )
        for (a in styles) assertEquals(a, true, Grounding.found("What is the latest article", a, screen))
    }

    @Test fun numbersWithUnitsCompareByValue() {
        assertEquals(true, Grounding.found("How many reads", "Reads 53000\nGrounding: 53,000 reads", screen))
        assertEquals(true, Grounding.found("How many reads", "53,000 reads\nGrounding: \"53,000 reads\"", screen))
        assertEquals(true, Grounding.found("How much", "Price 128 yuan\nGrounding: price ¥128", screen))
        // A mismatched number still does not match
        assertEquals(false, Grounding.found("How many reads", "63,000 reads\nGrounding: 63,000 reads", screen))
        assertEquals(false, Grounding.found("How much", "128.5 yuan (@e3)\nGrounding: price 128.5", screen))
    }

    /** Empty quotes in the answer (JSON "", empty quote brackets) used to throw NoSuchElementException when extracting quotes, aborting the whole task as an exception. */
    @Test fun emptyQuotesAreSkipped() {
        // An extra empty field does not change the verdict (whether a key name counts as a quote is another matter; here we only compare the presence of empty quotes)
        val withEmpty = "```json\n{\"title\": \"Getting Started with Jetpack Compose\", \"recent\": \"\", \"price\": \"¥128\"}\n```"
        val without = "```json\n{\"title\": \"Getting Started with Jetpack Compose\", \"price\": \"¥128\"}\n```"
        assertEquals(Grounding.found("the article and its cost", without, screen), Grounding.found("the article and its cost", withEmpty, screen))
        assertEquals(true, Grounding.found("Title", "The title is \"Getting Started with Jetpack Compose\", tags \"\"", screen))
        assertEquals(false, Grounding.found("Price", "{\"price\": \"¥256\", \"recent\": \"\"}", screen))
    }

    @Test fun refsInQuotesStillMatch() {
        assertTrue(Grounding.quoteInReads("Getting Started with Jetpack Compose (@e16)", screen))
        assertFalse(Grounding.quoteInReads("Kotlin coroutines (@e16)", screen))
    }

    /** A web page title lives in the tool result, not in the page body: still evidence, visible to the verifier and accepted by the fallback. */
    @Test fun toolFactsAreEvidence() = runTest {
        val criteria = Criteria(listOf("The answer gives the page's main heading"), "read", fallback = false)
        val pass = """{"checks": [{"criterion": "The answer gives the page's main heading", "status": "met", "quote": "Example Domain"}], "verdict": "pass", "reason": "The heading matches"}"""
        val m = FakeModel(ModelReply(listOf(Part.Text(pass)), StopReason.EndTurn, null))
        val e = Evidence(freshOf("Current page:https://example.com/\nThis domain is for use in illustrative examples"), null,
            ledgerOf(facts = listOf("web_navigate:URL https://example.com/, page title \"Example Domain\", HTTP status 200")), listOf("Step 1 web_navigate(https://example.com) took effect"),
            protected = false, appOpened = false)
        val v = Verifier(m, null).verify("Open example.com and tell me the main heading", criteria, "The page title is \"Example Domain\"\nGrounding: page title \"Example Domain\"", e)
        assertEquals(Verdict.Pass, v.verdict)
        val body = (m.requests.single().single().parts.single() as Part.Text).text
        assertTrue(body, "\"kind\":\"fact\"" in body && "Example Domain" in body)
    }

    // Truncated text on screen (ending with …) is only part of the value: an answer built on it does not count as fully verified
    @Test fun truncatedTextIsPartialEvidence() = runTest {
        val shown = listOf("Current app:com.example.jobs\nAndroid Engineer · Kotlin + Jetpack…\nSalary 25-40K")
        assertTrue(Grounding.builtOnTruncated("The role requires \"…Kotlin + Jetpack ...\"\nGrounding: first list entry", shown))
        assertTrue(Grounding.builtOnTruncated("Requires Kotlin + Jetpack...\nGrounding: first list entry", shown))
        assertTrue(Grounding.builtOnTruncated("Requires \"Kotlin + Jetpack\"\nGrounding: first list entry", shown))
        // An untruncated value, or full source text elsewhere: as usual
        assertFalse(Grounding.builtOnTruncated("Salary \"25-40K\"\nGrounding: first list entry", shown))
        assertFalse(Grounding.builtOnTruncated("Requires \"Kotlin + Jetpack\"\nGrounding: the detail page", shown + "The role requires Kotlin + Jetpack Compose"))

        val criteria = Criteria(listOf("The answer gives the role requirements"), "read", fallback = false)
        val pass = """{"checks": [{"criterion": "The answer gives the role requirements", "status": "met", "quote": "Kotlin + Jetpack…"}], "verdict": "pass", "reason": "Present"}"""
        val v = Verifier(FakeModel(ModelReply(listOf(Part.Text(pass)), StopReason.EndTurn, null)), null).verify("What are the role requirements", criteria,
            "Requires \"Kotlin + Jetpack…\"\nGrounding: first list entry \"Kotlin + Jetpack…\"",
            Evidence(freshOf(shown.single()), null, EvidenceLedger(), emptyList(), protected = false))
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.TRUNCATED, v.reason)
        assertTrue("truncated" in Verifier.PROMPT)
    }
}
