package com.example.shiina.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the calls package: [CallStateHolder.Checklist]
 * blocker ordering, [formatCallDuration], core-template projection and the
 * [StandardAudioPipeline] pure companion ([StandardAudioPipeline.rmsOf],
 * [CallAudioMode]).
 *
 * JVM-safety notes (deliberate):
 * - `Call.STATE_*` constants are never read here: android.jar stub fields
 *   throw "not mocked" on the JVM unless they are compile-time constants.
 *   Telecom `Call` constants are `static final int` literals in the stub
 *   and are inlined by kotlinc, but this test does not depend on that; the
 *   LiveCall state predicates are harness-only instead.
 * - [CallStateHolder.Checklist] is a plain data class; its computed
 *   `firstBlocker`/`ready` are pure.
 * - Stores (personas/templates/instructions/summaries) need Context +
 *   KeystoreKeyCipher sealing; harness-only.
 */
class CallStateHolderTest {

    private fun checklist(
        isDefaultDialer: Boolean = true,
        hasAnswerPhoneCalls: Boolean = true,
        hasReadPhoneState: Boolean = true,
        hasRecordAudio: Boolean = true,
        hasCallPhone: Boolean = true,
        inCallServiceBound: Boolean = true,
    ) = CallStateHolder.Checklist(
        isDefaultDialer = isDefaultDialer,
        hasAnswerPhoneCalls = hasAnswerPhoneCalls,
        hasReadPhoneState = hasReadPhoneState,
        hasRecordAudio = hasRecordAudio,
        hasCallPhone = hasCallPhone,
        inCallServiceBound = inCallServiceBound,
        simCount = 1,
    )

    @Test
    fun checklistReadyWhenEveryRequirementIsMet() {
        val ready = checklist()
        assertEquals(null, ready.firstBlocker)
        assertTrue(ready.ready)
    }

    @Test
    fun firstBlockerFollowsTheFixOrder() {
        assertEquals(
            "not default dialer",
            checklist(isDefaultDialer = false, hasAnswerPhoneCalls = false).firstBlocker,
        )
        assertEquals(
            "permission_missing: ANSWER_PHONE_CALLS",
            checklist(hasAnswerPhoneCalls = false, hasReadPhoneState = false).firstBlocker,
        )
        assertEquals(
            "permission_missing: READ_PHONE_STATE",
            checklist(hasReadPhoneState = false).firstBlocker,
        )
        assertEquals(
            "permission_missing: CALL_PHONE",
            checklist(hasCallPhone = false, hasRecordAudio = false).firstBlocker,
        )
        assertEquals(
            "permission_missing: RECORD_AUDIO",
            checklist(hasRecordAudio = false, inCallServiceBound = false).firstBlocker,
        )
        assertEquals(
            "in-call service not bound (set as default phone app, then reopen)",
            checklist(inCallServiceBound = false).firstBlocker,
        )
    }

    @Test
    fun checklistSimErrorDoesNotBlockReadiness() {
        val withSimError = checklist().copy(simCount = -1, simError = "permission_missing: READ_PHONE_STATE")
        assertTrue(withSimError.ready)
        assertEquals(-1, withSimError.simCount)
    }

    @Test
    fun formatCallDurationRendersSecondsAndMinutes() {
        assertEquals("0s", formatCallDuration(0))
        assertEquals("7s", formatCallDuration(7))
        assertEquals("59s", formatCallDuration(59))
        assertEquals("1m 00s", formatCallDuration(60))
        assertEquals("1m 05s", formatCallDuration(65))
        assertEquals("2m 05s", formatCallDuration(125))
        assertEquals("60m 00s", formatCallDuration(3600))
    }

    @Test
    fun formatCallDurationClampsNegativeDurations() {
        assertEquals("0s", formatCallDuration(-30))
    }

    @Test
    fun toCoreTemplatesFiltersIncompleteEntriesAndMapsFields() {
        val entries = listOf(
            CallTemplateEntry(id = "a", name = "Clinic", task = "Book a checkup", sceneId = "", number = "0917", contact = "Clinic"),
            CallTemplateEntry(id = "b", name = "", task = "No name", sceneId = ""),
            CallTemplateEntry(id = "c", name = "No task", task = "  ", sceneId = ""),
        )
        val core = entries.toCoreTemplates()
        assertEquals(1, core.size)
        assertEquals("Clinic", core.single().name)
        assertEquals("Book a checkup", core.single().task)
        assertEquals("0917", core.single().number)
        assertEquals("Clinic", core.single().contact)
        // Blank scene id maps to no core scene (of("") is null).
        assertNull(core.single().scene)
        assertTrue(listOf<CallTemplateEntry>().toCoreTemplates().isEmpty())
    }

    @Test
    fun callPersonaAndSummaryDefaultsAreHonest() {
        val persona = CallPersona(name = "Receptionist")
        assertEquals("", persona.voiceProfileId)
        assertEquals("", persona.callName)
        assertEquals("", persona.details)
        assertTrue(persona.enabled)
        assertFalse(persona.id.isBlank())

        val summary = CallSummaryRecord(number = "0917")
        assertEquals("outgoing", summary.direction)
        assertEquals(0L, summary.durationSeconds)
        assertEquals("", summary.outcome)
        assertEquals("", summary.summary)
        assertEquals("", summary.transcript)
    }

    @Test
    fun callOutcomeTextLabelsNeverConnectedCallsPlainly() {
        val unknownZero = CallSummaryRecord(direction = "outgoing", durationSeconds = 0, outcome = "unknown")
        assertEquals("Did not connect", callOutcomeText(unknownZero))
        val blankZero = CallSummaryRecord(direction = "incoming", durationSeconds = 0, outcome = "")
        assertEquals("Did not connect", callOutcomeText(blankZero))
        val failedZero = CallSummaryRecord(direction = "outgoing", durationSeconds = 0, outcome = "failed")
        assertEquals("Failed (did not connect)", callOutcomeText(failedZero))
        val missedZero = CallSummaryRecord(direction = "incoming", durationSeconds = 0, outcome = "missed")
        assertEquals("Missed (not answered)", callOutcomeText(missedZero))
        val connected = CallSummaryRecord(direction = "outgoing", durationSeconds = 5, outcome = "connected")
        assertEquals("Connected", callOutcomeText(connected))
        val unknownDuration = CallSummaryRecord(direction = "outgoing", durationSeconds = 5, outcome = "unknown")
        assertEquals("Unknown outcome", callOutcomeText(unknownDuration))
    }

    @Test
    fun callTranscriptTextStoredTranscriptWinsOverHostProvider() {
        val record = CallSummaryRecord(
            direction = "outgoing",
            durationSeconds = 12,
            outcome = "connected",
            transcript = "Stored sealed transcript",
        )
        val host = CallTranscriptProvider { "Host provider transcript" }
        assertEquals("Stored sealed transcript", callTranscriptText(record, host))
    }

    @Test
    fun callTranscriptTextUsesHostProviderWhenNoStoredTranscript() {
        val record = CallSummaryRecord(
            direction = "outgoing",
            durationSeconds = 12,
            outcome = "connected",
            transcript = "",
        )
        val host = CallTranscriptProvider { "Host provider transcript" }
        assertEquals("Host provider transcript", callTranscriptText(record, host))
        val blankHost = CallTranscriptProvider { "   " }
        assertEquals(
            "No transcript — no transcript source is connected for this call.",
            callTranscriptText(record, blankHost),
        )
    }

    @Test
    fun callTranscriptTextNeverConnectedAttestsNoCallPlacedOrAnswered() {
        val outgoing = CallSummaryRecord(direction = "outgoing", durationSeconds = 0, outcome = "unknown")
        assertEquals(
            "No transcript — this outgoing call was never connected, so no call audio was captured to transcribe.",
            callTranscriptText(outgoing, null),
        )
        val incoming = CallSummaryRecord(direction = "incoming", durationSeconds = 0, outcome = "missed")
        assertEquals(
            "No transcript — this incoming call was never answered, so no call audio was captured to transcribe.",
            callTranscriptText(incoming, null),
        )
        val connectedNoSource = CallSummaryRecord(direction = "outgoing", durationSeconds = 30, outcome = "connected")
        assertEquals(
            "No transcript — no transcript source is connected for this call.",
            callTranscriptText(connectedNoSource, null),
        )
        // A sub-second connected call (0s) still used the no-source line,
        // and a provider result cannot undercut a never-connected call.
        val briefConnected = CallSummaryRecord(direction = "outgoing", durationSeconds = 0, outcome = "connected")
        assertEquals(
            "No transcript — no transcript source is connected for this call.",
            callTranscriptText(briefConnected, null),
        )
        val host = CallTranscriptProvider { "Host provider transcript" }
        assertEquals(
            "No transcript — this outgoing call was never connected, so no call audio was captured to transcribe.",
            callTranscriptText(outgoing, host),
        )
    }

    @Test
    fun audioModeIdsAreStable() {
        assertEquals("standard", CallAudioMode.STANDARD.id)
        assertEquals("realtime", CallAudioMode.REALTIME.id)
        assertEquals("Standard", CallAudioMode.STANDARD.label)
        assertEquals(16_000, StandardAudioPipeline.SAMPLE_RATE)
    }

    @Test
    fun rmsOfEmptyAndSilenceIsZero() {
        assertEquals(0f, StandardAudioPipeline.rmsOf(ShortArray(0)), 0.0001f)
        assertEquals(0f, StandardAudioPipeline.rmsOf(shortArrayOf(0, 0, 0)), 0.0001f)
    }

    @Test
    fun rmsOfFullScaleIsOneAndHalfScaleIsAHalf() {
        val full = ShortArray(64) { Short.MAX_VALUE }
        assertEquals(1f, StandardAudioPipeline.rmsOf(full), 0.0001f)
        val halfAmp = (Short.MAX_VALUE / 2).toShort()
        val half = ShortArray(64) { halfAmp }
        assertEquals(0.5f, StandardAudioPipeline.rmsOf(half), 0.001f)
    }

    @Test
    fun audioPipelineStateRealtimeStatusIsHonestPerMode() {
        val standard = StandardAudioPipeline.State(mode = CallAudioMode.STANDARD)
        assertEquals("Standard mode (local PCM file pipeline).", standard.realtimeStatus)
        assertFalse(standard.recording)
        assertFalse(standard.playing)
        assertEquals(0f, standard.rms, 0.0001f)
        assertEquals(null, standard.lastCapturedFile)
        val realtime = StandardAudioPipeline.State(mode = CallAudioMode.REALTIME)
        assertEquals("transport not wired", realtime.realtimeStatus)
    }
}
