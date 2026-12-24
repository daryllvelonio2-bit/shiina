package com.example.shiina.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-180 pure-helper tests: [numbersMatch], [extractiveCallSummary],
 * [callFollowUpDraft] and the sealed-transcript reader
 * [callTranscriptText]. All pure JVM (no Android, no STT/LLM) — the
 * Android-bound capture/STT/LLM seams are harness-only.
 */
class LiveTranscriptionTest {

    @Test fun numbersMatchIsCountryCodeTolerantSuffixIdentity() {
        assertTrue(numbersMatch("+63 917 123 4567", "09171234567"))
        assertTrue(numbersMatch("09171234567", "+639171234567"))
        assertTrue(numbersMatch("5551234567", "5551234567"))
        assertFalse(numbersMatch("+15550001111", "+15559998888"))
        // An 8-digit local tail never claims a longer international number
        // by last-7 coincidence; two equal short forms still match.
        assertFalse(numbersMatch("12345678", "+6391712345678"))
        assertTrue(numbersMatch("12345678", "12345678"))
        // Short numbers never match (last-9 identity needs >= 7 digits).
        assertFalse(numbersMatch("12345", "12345"))
        assertFalse(numbersMatch(null, "5551234567"))
        assertFalse(numbersMatch("5551234567", null))
        assertFalse(numbersMatch("", ""))
    }

    @Test fun extractiveSummaryExcerptsFirstLinesHonestly() {
        assertEquals("", extractiveCallSummary(""))
        assertEquals("", extractiveCallSummary("   \n  "))
        assertEquals("Excerpt: Mic: hello", extractiveCallSummary("Mic: hello"))
        val many = (1..5).joinToString("\n") { "Mic: line $it" }
        assertEquals("Excerpt: Mic: line 1 Mic: line 2 Mic: line 3 …", extractiveCallSummary(many))
        assertEquals("Excerpt: a b", extractiveCallSummary("a\nb", maxLines = 2))
    }

    @Test fun followUpDraftNamesRealFieldsAndIncludesSummaryAndTranscript() {
        val record = CallSummaryRecord(
            number = "+15551234567",
            contactName = "Ana",
            startedAtMillis = 1_700_000_100_000L,
            durationSeconds = 125,
            outcome = "connected",
            summary = "Discussed the delivery window.",
            transcript = "Mic: hello",
        )
        val draft = callFollowUpDraft(record)
        assertTrue(draft.startsWith("Draft a follow-up message for the call with Ana"))
        assertTrue(draft.contains("2m 05s"))
        assertTrue(draft.contains("connected"))
        assertTrue(draft.contains("Summary: Discussed the delivery window."))
        assertTrue(draft.contains("Transcript:\nMic: hello"))
    }

    @Test fun followUpDraftFallsBackToNumberThenContactPlaceholder() {
        val byNumber = CallSummaryRecord(number = "5551234567", startedAtMillis = 0L, durationSeconds = 0)
        assertTrue(callFollowUpDraft(byNumber).contains("with 5551234567"))
        val blank = CallSummaryRecord(startedAtMillis = 0L)
        assertTrue(callFollowUpDraft(blank).contains("with this contact"))
        assertTrue(callFollowUpDraft(blank).contains("unknown outcome"))
    }

    @Test fun transcriptTextSealedWinsThenProviderThenHonestLine() {
        val connected = CallSummaryRecord(
            number = "5551234567", durationSeconds = 30, outcome = "connected",
            transcript = "Mic: sealed words",
        )
        assertEquals("Mic: sealed words", callTranscriptText(connected, null))

        val noStore = connected.copy(transcript = "")
        assertEquals(
            "host words",
            callTranscriptText(noStore) { "host words" },
        )
        assertEquals(
            "No transcript — no transcript source is connected for this call.",
            callTranscriptText(noStore, null),
        )
    }

    @Test fun transcriptTextNeverConnectedAttestsPlainly() {
        val missed = CallSummaryRecord(
            number = "5551234567", direction = "incoming", durationSeconds = 0, outcome = "missed",
        )
        assertEquals(
            "No transcript — this incoming call was never answered, so no call audio was captured to transcribe.",
            callTranscriptText(missed) { "host words must not undercut this" },
        )
    }

    @Test fun transcriptLineLabelsSurviveTheSealedText() {
        val state = LiveCallTranscription.State(
            lines = listOf(
                TranscriptLine(0L, "caller", "hello from the other side"),
                TranscriptLine(1L, "you", "hi there"),
                TranscriptLine(2L, "mic", "nearby words"),
            ),
        )
        assertEquals(
            "Caller: hello from the other side\nYou: hi there\nMic: nearby words",
            state.transcriptText(),
        )
    }

    // IMP-180: post-call WAV segmentation must not drop the final
    // sentence when the file ends mid-speech (no SpeechEnd fires).
    @Test fun segmentUtterancesFlushesTailUtteranceAtEndOfStream() {
        fun win(vararg s: Short) = shortArrayOf(*s)
        val windows = listOf(
            win(0, 0),          // silence
            win(100, 100),      // speech 1
            win(200, 200),      // speech 1
            win(0, 0),          // silence -> seals utterance 1
            win(300, 300),      // speech 2 (tail — no trailing silence)
            win(400, 400),      // speech 2
        )
        val speech = listOf(false, true, true, false, true, true)
        val segments = segmentUtterances(windows, { i, _ -> speech[i] }) { 0f }
        assertEquals(2, segments.size)
        assertEquals(listOf<Short>(100, 100, 200, 200), segments[0].toList())
        assertEquals(listOf<Short>(300, 300, 400, 400), segments[1].toList())
    }

    @Test fun segmentUtterancesDropsNothingAndAddsNothing() {
        fun win(v: Short) = shortArrayOf(v)
        val windows = listOf(win(0), win(1), win(2), win(3))
        val speech = listOf(false, true, true, false)
        val segments = segmentUtterances(windows, { i, _ -> speech[i] }) { 0f }
        assertEquals(1, segments.size)
        // Each speech window appears exactly once (the old loop added
        // each chunk twice: once on Level, once on SpeechEnd).
        assertEquals(listOf<Short>(1, 2), segments[0].toList())
        // All-silence and all-speech edge cases.
        assertEquals(0, segmentUtterances(windows, { _, _ -> false }) { 0f }.size)
        val all = segmentUtterances(windows, { _, _ -> true }) { 0f }
        assertEquals(1, all.size)
        assertEquals(listOf<Short>(0, 1, 2, 3), all[0].toList())
        assertEquals(0, segmentUtterances(emptyList(), { _, _ -> true }) { 0f }.size)
    }

    // IMP-180 (verify): the finishWav path (transcribePcmSegmented) feeds
    // RMS levels into the real SileroVadDetector — the trailing speech
    // window at end-of-stream (no SpeechEnd) must still be segmented,
    // and each speech window counted exactly once.
    @Test fun segmentUtterancesFlushesTailWithRealRmsLevels() {
        fun win(v: Int) = ShortArray(512) { v.toShort() }
        val windows = listOf(win(0), win(30000), win(30000), win(0), win(30000))
        val detector = com.example.shiina.voice.SileroVadDetector(
            com.example.shiina.voice.SileroVadDetector.VadConfig(minSpeechWindows = 1, minSilenceWindows = 1),
        )
        val segments = segmentUtterances(
            windows = windows,
            speechOf = { index, _ ->
                val wasInSpeech = detector.inSpeech
                detector.feedLevel(com.example.shiina.voice.StreamingVadCapture.rmsLevel(windows[index]))
                wasInSpeech || detector.inSpeech
            },
        ) { chunk -> com.example.shiina.voice.StreamingVadCapture.rmsLevel(chunk) }
        assertEquals(2, segments.size)
        assertEquals(listOf(30000.toShort(), 30000.toShort()), segments[0].distinct().take(2))
        assertEquals(512, segments[1].size)
    }
}
