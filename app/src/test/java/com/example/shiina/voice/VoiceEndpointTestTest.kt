package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure half of [VoiceEndpointTest]: the local validation
 * list. [VoiceEndpointTest.probe] opens a real HTTP connection, so the
 * network path is harness-only (see .verify/eval-harness.md) and is not
 * faked here; only the blank-endpoint short-circuit is pure enough to
 * assert without a socket... and even that is left to the harness because
 * it sits on the same function. [VoicePrefs] itself is SharedPreferences +
 * AndroidKeyStore sealed storage: Android-bound, named in the harness.
 */
class VoiceEndpointTestTest {

    @Test
    fun validationProblemsListsEveryBlankField() {
        assertEquals(
            listOf("Name is empty.", "Endpoint is empty.", "Model is empty."),
            VoiceEndpointTest.validationProblems("", "", ""),
        )
    }

    @Test
    fun validationProblemsIsEmptyWhenAllFieldsAreSet() {
        assertTrue(
            VoiceEndpointTest.validationProblems("Whisper", "https://stt.example.com", "whisper-1").isEmpty(),
        )
    }

    @Test
    fun validationProblemsReportsOnlyTheMissingFieldsInOrder() {
        assertEquals(
            listOf("Endpoint is empty."),
            VoiceEndpointTest.validationProblems("Whisper", "", "whisper-1"),
        )
        assertEquals(
            listOf("Name is empty.", "Model is empty."),
            VoiceEndpointTest.validationProblems("  ", "https://example.com", ""),
        )
    }

    @Test
    fun customVoiceServiceKindConstantsAreStable() {
        assertEquals("Speech to text", VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT)
        assertEquals("Text to speech", VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH)
    }

    @Test
    fun voiceConfigDefaultsAreBlankUntilTheUserFillsThem() {
        val stt = VoicePrefs.VendorSttConfig()
        assertEquals("", stt.name)
        assertEquals("", stt.endpoint)
        assertEquals("", stt.model)
        assertEquals("", stt.language)
        assertEquals("", stt.apiKey)
        assertTrue(stt.id.isNotBlank())

        val custom = VoicePrefs.CustomVoiceService()
        assertEquals(VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT, custom.kind)
        assertTrue(custom.enabled)
        assertEquals("", custom.apiKey)

        val realtime = VoicePrefs.RealtimeConfig()
        assertEquals("", realtime.voice)
        assertEquals("", realtime.apiKey)
    }

    @Test
    fun voiceCallRecordDefaultsCarryNoInventedReply() {
        val record = VoiceCallRecord(startedAtMillis = 42L, userText = "hello")
        assertEquals(42L, record.startedAtMillis)
        assertEquals("hello", record.userText)
        assertEquals(null, record.assistantText)
        assertEquals(null, record.error)
        assertFalse(record.id.isBlank())
    }
}
