package com.example.shiina.core.model

import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.model.ModelJson.field
import com.example.shiina.core.safety.verify.Criteria
import com.example.shiina.core.safety.verify.Evidence
import com.example.shiina.core.safety.verify.Verdict
import com.example.shiina.core.safety.verify.Verifier
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Providers hand back JSON in different shapes: one tolerant reading, and when it cannot be read, ask again for JSON only. */
class ModelJsonTest {
    private val verdict = """{"checks": [{"criterion": "battery level", "status": "met", "quote": "86%"}], "verdict": "pass", "reason": "visible on screen"}"""

    @Test fun readsObjectsInTheShapesModelsReplyIn() {
        val shapes = listOf(
            verdict,
            "```json\n$verdict\n```",
            "OK, here is the check result:\n$verdict\nEnd.",
            // Text after the object that itself contains braces: must not take from the first { to the last }
            "$verdict\nNote: the quote format is {original}.",
            // A non-JSON brace pair first
            "Answer in the {checks, verdict} format: $verdict",
            // Braces inside strings do not upset balancing
            """{"checks": [{"criterion": "title contains } and {", "status": "met", "quote": "a}b{"}], "verdict": "pass", "reason": "x"}""",
        )
        for (s in shapes) assertTrue(s, Verifier.parse(s)?.verdict == Verdict.Pass)
        assertNull(ModelJson.firstObject("no JSON here"))
        assertNull(ModelJson.firstObject("{broken"))
    }

    @Test fun keyVariantsAreAccepted() {
        val o = ModelJson.firstObject("""{"Final_Verdict": "x", "VERDICT": "pass"}""")!!
        assertEquals("pass", o.field("verdict")!!.jsonPrimitive.content)
        val v = Verifier.parse("""{"Checks": [{"Criterion": "battery level", "Status": "MET", "Quote": "86%"}], "Verdict": "Pass", "Reason": "ok"}""")!!
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals("met", v.checks.single().status)
    }

    @Test fun verifierRetriesOnceAskingForJsonOnly() = runTest {
        val criteria = Criteria(listOf("battery level"), "read", fallback = false)
        val ev = Evidence(com.example.shiina.core.safety.verify.freshOf("Current app: Settings\nbattery level 86%"), null, com.example.shiina.core.safety.verify.EvidenceLedger(), emptyList(), protected = false)
        fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
        val m = FakeModel(reply("I think it passed."), reply(verdict))
        val v = Verifier(m, null).verify("check the battery level", criteria, "battery level 86%\nEvidence: \"battery level 86%\"", ev)
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(2, m.requests.size)
        assertEquals(ModelJson.JSON_ONLY, (m.requests[1].last().parts.single() as Part.Text).text)
        // Still unreadable twice: verification could not be done, and the reason says so honestly
        val bad = Verifier(FakeModel(reply("passed"), reply("still passed")), null).verify("check the battery level", criteria, "battery level 86%\nEvidence: \"battery level 86%\"", ev)
        assertEquals(Verdict.CannotVerify, bad.verdict)
        assertEquals("The checker's reply could not be parsed", bad.reason)
    }
}
