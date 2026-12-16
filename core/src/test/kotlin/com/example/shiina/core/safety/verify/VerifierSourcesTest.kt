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

/** The grounding of sandbox and web tasks is not on the phone screen: command output and the user's answer are evidence too, and Grounding checks them just the same. */
class VerifierSourcesTest {
    private val criteria = Criteria(listOf("the answer gives the line count of the file"), "read", fallback = false)
    private val pass = """{"checks": [{"criterion": "the answer gives the line count of the file", "status": "met", "quote": "1287 data.csv"}], "verdict": "pass", "reason": "it is in the output"}"""
    private fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private fun sandboxOnly(outputs: List<String>, facts: List<String> = emptyList()) =
        Evidence(freshOf(""), null, ledgerOf(outputs = outputs), listOf("step 1 run_command(wc -l data.csv) took effect"), protected = false, appOpened = false,
            userFacts = facts)

    @Test fun commandOutputGroundsTheAnswer() = runTest {
        val m = FakeModel(reply(pass))
        val v = Verifier(m, null).verify("how many lines does data.csv have", criteria, "1287 lines in total\nbased on: '1287 data.csv'",
            sandboxOnly(listOf("run_command 'wc -l data.csv' exit code 0:\n1287 data.csv")))
        assertEquals(Verdict.Pass, v.verdict)
        val body = (m.requests.single().single().parts.single() as Part.Text).text
        assertTrue(body, "\"kind\":\"output\"" in body && "run_command(wc -l data.csv)" in body)
        assertFalse(body, Verifier.NOTHING_READ in body)
    }

    @Test fun numberMissingFromTheOutputIsNotPass() = runTest {
        val v = Verifier(FakeModel(reply(pass)), null).verify("how many lines does data.csv have", criteria, "1300 lines in total\nbased on: '1300 data.csv'",
            sandboxOnly(listOf("run_command 'wc -l data.csv' exit code 0:\n1287 data.csv")))
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.NOT_IN_READS, v.reason)
    }

    @Test fun userAnswersAreEvidenceToo() = runTest {
        val c = Criteria(listOf("the answer gives the budget"), "read", fallback = false)
        val ok = """{"checks": [{"criterion": "the answer gives the budget", "status": "met", "quote": "300"}], "verdict": "pass", "reason": "the user said so"}"""
        val v = Verifier(FakeModel(reply(ok)), null).verify("find one within the budget", c, "budget 300 yuan\nbased on: the user said '300'",
            sandboxOnly(emptyList(), listOf("asked the user 'what is the budget', the user answered: 300")))
        assertEquals(Verdict.Pass, v.verdict)
    }
}
