package com.example.shiina.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the one pure AI-call evaluation surface (#43 follow-up):
 * [dialNumberBlocker] (byte-compatible with the port's former gate, also
 * covered via `TelecomCallPortTest`) and [evaluateDial] refusal order —
 * number shape, AI brief, readiness, SIM selection — with every refusal
 * message preserved verbatim. No Android types are touched: [Checklist]
 * is a plain data class.
 */
class DialEvaluationTest {

    private fun readyChecklist() = CallStateHolder.Checklist(
        isDefaultDialer = true,
        hasAnswerPhoneCalls = true,
        hasReadPhoneState = true,
        hasRecordAudio = true,
        hasCallPhone = true,
        inCallServiceBound = true,
        simCount = 1,
    )

    private fun refused(evaluation: DialEvaluation): DialEvaluation.Refused {
        assertTrue(evaluation is DialEvaluation.Refused)
        return evaluation as DialEvaluation.Refused
    }

    @Test
    fun numberGateMatchesTheFormerPortMessages() {
        assertEquals(DialBlocker.EMPTY_NUMBER, dialNumberBlocker("  "))
        assertEquals("number is required", DialBlocker.EMPTY_NUMBER.message)
        assertEquals(DialBlocker.TEXT_NUMBER, dialNumberBlocker("call-mom"))
        assertEquals("number must be a phone number, not text", DialBlocker.TEXT_NUMBER.message)
        assertEquals(DialBlocker.USSD_MMI, dialNumberBlocker("*#06#"))
        assertEquals("USSD/MMI codes cannot be dialled", DialBlocker.USSD_MMI.message)
        assertEquals(DialBlocker.STRAY_HASH, dialNumberBlocker("555#12"))
        assertEquals("number contains an unexpected '#'", DialBlocker.STRAY_HASH.message)
        assertEquals(DialBlocker.TOO_SHORT, dialNumberBlocker("12"))
        assertEquals("number is too short", DialBlocker.TOO_SHORT.message)
        assertEquals(DialBlocker.EMERGENCY, dialNumberBlocker("911"))
        assertEquals("Emergency numbers cannot be dialled from this tool", DialBlocker.EMERGENCY.message)
        assertEquals(null, dialNumberBlocker("+1 555-0100"))
        assertEquals(null, dialNumberBlocker("5550100#"))
    }

    @Test
    fun readyPlainCallOnReadyPhoneNeedsNoSimChoice() {
        assertEquals(
            DialEvaluation.Ready,
            evaluateDial("5550100", simId = null, hasAiBrief = false, readyChecklist(), listOf("1")),
        )
        // One SIM: an explicit choice of that SIM stays ready (port behaviour).
        assertEquals(
            DialEvaluation.Ready,
            evaluateDial("5550100", simId = "1", hasAiBrief = false, readyChecklist(), listOf("1")),
        )
        // No SIM list readable: explicit id is not refused as unknown.
        assertEquals(
            DialEvaluation.Ready,
            evaluateDial("5550100", simId = "1", hasAiBrief = false, readyChecklist(), emptyList()),
        )
    }

    @Test
    fun aiBriefIsRefusedBeforeReadinessWithThePortMessage() {
        val notReady = readyChecklist().copy(hasCallPhone = false)
        val refused = refused(evaluateDial("5550100", null, hasAiBrief = true, notReady, listOf("1")))
        assertEquals(DialBlocker.AI_BRIEF_NOT_WIRED, refused.blocker)
        assertEquals(
            "AI call briefs from remote calls are not wired yet (no host call runtime for " +
                "remote-originated calls); dial without a task from the phone's call screen instead.",
            refused.detail,
        )
    }

    @Test
    fun numberShapeBeatsBriefAndReadiness() {
        val refused = refused(
            evaluateDial("12", null, hasAiBrief = true, readyChecklist().copy(hasCallPhone = false), emptyList())
        )
        assertEquals(DialBlocker.TOO_SHORT, refused.blocker)
    }

    @Test
    fun readinessRefusalNamesTheFirstBlocker() {
        val refused = refused(
            evaluateDial("5550100", null, hasAiBrief = false, readyChecklist().copy(isDefaultDialer = false), listOf("1"))
        )
        assertEquals(DialBlocker.NOT_READY, refused.blocker)
        assertEquals("Not ready to dial: not default dialer", refused.detail)
    }

    @Test
    fun simSelectionRulesMatchThePort() {
        val twoSims = listOf("1", "2")
        val unknown = refused(evaluateDial("5550100", "9", false, readyChecklist(), twoSims))
        assertEquals(DialBlocker.UNKNOWN_SIM, unknown.blocker)
        assertEquals("Unknown sim_id 9; pass one from shiina_call_state sims.", unknown.detail)

        val known = refused(evaluateDial("5550100", "2", false, readyChecklist(), twoSims))
        assertEquals(DialBlocker.SIM_SELECTION_UNSUPPORTED, known.blocker)
        assertEquals(
            "SIM selection is not supported by this build; omit sim_id when the default SIM is acceptable.",
            known.detail,
        )
    }
}
