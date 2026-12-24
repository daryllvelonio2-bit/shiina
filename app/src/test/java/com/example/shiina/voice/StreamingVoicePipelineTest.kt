package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-177/178 pure-logic tests: VAD hysteresis, duplex router mapping, segmented streaming. */
class StreamingVoicePipelineTest {

    // ------------------------------------------------------------ IMP-177: VAD

    @Test fun vadNeedsSustainedSpeechToStartAndSustainedSilenceToEnd() {
        // Fewer than minSpeechWindows (10) loud windows never start speech.
        val d = SileroVadDetector()
        repeat(9) {
            val events = d.feedProbability(0.9f)
            assertTrue(events.none { it is VadEvent.SpeechStart })
        }
        assertFalse(d.inSpeech)
        // Tenth consecutive loud window starts speech.
        assertTrue(d.feedProbability(0.9f).any { it is VadEvent.SpeechStart })
        assertTrue(d.inSpeech)
        // Short silence (< minSilenceWindows=24) does not end it.
        repeat(23) {
            assertTrue(d.feedProbability(0.05f).none { it is VadEvent.SpeechEnd })
        }
        assertTrue(d.inSpeech)
        // 24th consecutive quiet window ends it.
        assertTrue(d.feedProbability(0.05f).any { it is VadEvent.SpeechEnd })
        assertFalse(d.inSpeech)
    }

    @Test fun vadHysteresisBandHoldsState() {
        val d = SileroVadDetector()
        // Mid-band probabilities (between release 0.35 and entry 0.5) never
        // start speech on their own.
        repeat(20) {
            assertTrue(d.feedProbability(0.4f).none { it is VadEvent.SpeechStart })
        }
        assertFalse(d.inSpeech)
    }

    @Test fun vadResetsCleanly() {
        val d = SileroVadDetector()
        repeat(10) { d.feedProbability(0.9f) }
        assertTrue(d.inSpeech)
        d.reset()
        assertFalse(d.inSpeech)
    }

    @Test fun energyFallbackFeedsDetectorFromRms() {
        val d = RmsVadDetector()
        // Silence (RMS 0) never starts speech.
        repeat(20) { d.feedLevel(0f) }
        assertFalse(d.inSpeech)
        // Loud speech (RMS~0.9) past levelThreshold starts after hangover.
        val events = (1..10).flatMap { d.feedLevel(0.9f) }
        assertTrue(events.any { it is VadEvent.SpeechStart })
        // Quiet room tone (RMS 0.02 < 0.08) never starts speech.
        val quiet = RmsVadDetector()
        repeat(20) { quiet.feedLevel(0.02f) }
        assertFalse(quiet.inSpeech)
    }

    @Test fun rmsOfSilenceIsZeroAndLoudIsHigh() {
        assertEquals(0f, StreamingVadCapture.rmsLevel(ShortArray(16) { 0 }), 1e-6f)
        val loud = StreamingVadCapture.rmsLevel(ShortArray(512) { Short.MAX_VALUE })
        assertTrue(loud > 0.9f)
        // Alias agrees.
        assertEquals(loud, StreamingVadCapture.rmsOf(ShortArray(512) { Short.MAX_VALUE }), 1e-6f)
    }

    // ------------------------------------------------------------ IMP-178: router mapping

    @Test fun routePreferenceMapsToDeviceTypes() {
        // Persisted preference ids (VoicePrefs.getCallRoute) to router enum.
        assertEquals(VoiceCallAudioRouter.Route.BLUETOOTH, VoiceCallAudioRouter.routeForPreference("bluetooth"))
        assertEquals(VoiceCallAudioRouter.Route.WIRED, VoiceCallAudioRouter.routeForPreference("wired"))
        assertEquals(VoiceCallAudioRouter.Route.SPEAKER, VoiceCallAudioRouter.routeForPreference("speaker"))
        assertEquals(VoiceCallAudioRouter.Route.EARPIECE, VoiceCallAudioRouter.routeForPreference("earpiece"))
        // Auto/unknown fall back through preferredOrder (no forced device).
        assertEquals(null, VoiceCallAudioRouter.routeForPreference("auto"))
        assertEquals(null, VoiceCallAudioRouter.routeForPreference("carrier-pigeon"))
        assertEquals(
            listOf(
                VoiceCallAudioRouter.Route.BLUETOOTH,
                VoiceCallAudioRouter.Route.WIRED,
                VoiceCallAudioRouter.Route.SPEAKER,
                VoiceCallAudioRouter.Route.EARPIECE,
            ),
            VoiceCallAudioRouter.preferredOrder(),
        )
        // Route -> persisted id round-trips through the preference map.
        VoiceCallAudioRouter.Route.entries.forEach { route ->
            assertEquals(route, VoiceCallAudioRouter.routeForPreference(VoiceCallAudioRouter.preferenceForRoute(route)))
        }
    }

    @Test fun resolveOrderLeadsWithPreferenceThenFallsBack() {
        // A specific preference leads; the rest follow in spec order so an
        // unavailable preference degrades gracefully instead of stranding.
        val btFirst = VoiceCallAudioRouter.resolveOrder("bluetooth")
        assertEquals(VoiceCallAudioRouter.Route.BLUETOOTH, btFirst.first())
        assertEquals(4, btFirst.size)
        assertEquals(btFirst.toSet(), VoiceCallAudioRouter.preferredOrder().toSet())
        val spkFirst = VoiceCallAudioRouter.resolveOrder("speaker")
        assertEquals(VoiceCallAudioRouter.Route.SPEAKER, spkFirst.first())
        assertEquals(
            listOf(
                VoiceCallAudioRouter.Route.SPEAKER,
                VoiceCallAudioRouter.Route.BLUETOOTH,
                VoiceCallAudioRouter.Route.WIRED,
                VoiceCallAudioRouter.Route.EARPIECE,
            ),
            spkFirst,
        )
        // Auto/unknown = spec order unchanged.
        assertEquals(VoiceCallAudioRouter.preferredOrder(), VoiceCallAudioRouter.resolveOrder("auto"))
        assertEquals(VoiceCallAudioRouter.preferredOrder(), VoiceCallAudioRouter.resolveOrder("carrier-pigeon"))
        assertEquals(VoiceCallAudioRouter.preferredOrder(), VoiceCallAudioRouter.resolveOrder(""))
    }

    @Test fun routeLabelsAreHonest() {
        assertEquals("Bluetooth", VoiceCallAudioRouter.Route.BLUETOOTH.label)
        assertEquals("Wired headset", VoiceCallAudioRouter.Route.WIRED.label)
        assertEquals("Speakerphone", VoiceCallAudioRouter.Route.SPEAKER.label)
        assertEquals("Earpiece", VoiceCallAudioRouter.Route.EARPIECE.label)
    }
}
