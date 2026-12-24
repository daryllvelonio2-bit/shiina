package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * IMP-090: the unified speech-input router (`VoiceSource`) is the one seam
 * Chat, Capsule, and Voice Call dispatch through. [VoiceSource.backendFor]
 * is the pure half of that dispatch (persisted choice string in, backend
 * out), so the whole routing table is JVM-testable without Android,
 * a recognizer, or a pack: Off disables the mic, System is the phone
 * recognizer, `pack:<name>` is the offline Sherpa path, `stt:<id>` is the
 * vendor path, and anything unknown/corrupt falls back to System instead
 * of leaving a dead mic.
 */
class VoiceSourceRouterTest {

    @Test fun offDisablesTheMic() {
        assertEquals(VoiceSource.Backend.OFF, VoiceSource.backendFor(VoicePrefs.SPEECH_INPUT_OFF))
        assertEquals(VoiceSource.Backend.OFF, VoiceSource.backendFor("off"))
    }

    @Test fun systemChoiceUsesThePhoneRecognizer() {
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor(VoicePrefs.SPEECH_INPUT_SYSTEM))
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor("system"))
    }

    @Test fun packChoiceUsesTheOfflineSherpaPath() {
        assertEquals(
            VoiceSource.Backend.PACK,
            VoiceSource.backendFor(VoicePrefs.speechInputPackTarget("sensevoice-small")),
        )
        assertEquals(VoiceSource.Backend.PACK, VoiceSource.backendFor("pack:whisper-tiny"))
    }

    @Test fun serviceChoiceUsesTheVendorPath() {
        assertEquals(
            VoiceSource.Backend.VENDOR,
            VoiceSource.backendFor(VoicePrefs.speechInputServiceTarget("groq-1")),
        )
        assertEquals(VoiceSource.Backend.VENDOR, VoiceSource.backendFor("stt:whisper-1"))
    }

    @Test fun unknownOrBlankChoicesFallBackToSystemNeverADeadMic() {
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor(""))
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor("   "))
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor("carrier-pigeon"))
        // Prefix with nothing behind it names no backend; system is the honest fallback.
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor("pack:"))
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor("stt:"))
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor("PACK:SenseVoice"))
        assertEquals(VoiceSource.Backend.SYSTEM, VoiceSource.backendFor("OFF"))
    }

    @Test fun packAndServiceTargetsRoundTripThroughTheRouter() {
        // The exact strings SpeechInputPage persists must dispatch back to
        // the backends the user picked.
        assertEquals(
            VoiceSource.Backend.PACK,
            VoiceSource.backendFor(VoicePrefs.speechInputPackTarget("parakeet")),
        )
        assertEquals(
            VoiceSource.Backend.VENDOR,
            VoiceSource.backendFor(VoicePrefs.speechInputServiceTarget("deepgram-2")),
        )
    }
}
