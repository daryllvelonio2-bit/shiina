package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-177 pure-logic tests for the hands-free vendor gate
 * ([HandsFreeGateway]) and the shared barge-in decision
 * ([shouldBargeIn]). No Android, no mic, no socket: the gateway is fed
 * synthetic speech-start/end calls and the host predicates are simple
 * flags, so the full turn policy runs on the bare JVM.
 */
class HandsFreeGatewayTest {

    /** Mutable host-side flags the gateway reads through its lambdas. */
    private class Host(
        var handsFree: Boolean = true,
        var bargeIn: Boolean = true,
        var speaking: Boolean = false,
        var streaming: Boolean = false,
    ) {
        var bargeIns = 0
        val gateway = HandsFreeGateway(
            handsFreeEnabled = { handsFree },
            bargeInEnabled = { bargeIn },
            isSpeakingOrStreaming = { speaking || streaming },
            onBargeIn = { bargeIns++ },
        )
    }

    // ------------------------------------------------------------ shouldBargeIn

    @Test fun bargeInGateRequiresHandsFreePrefAndPlayback() {
        // Everything on -> barge in (either playback signal counts).
        assertTrue(shouldBargeIn(handsFree = true, bargeInEnabled = true, speaking = true, streaming = false))
        assertTrue(shouldBargeIn(handsFree = true, bargeInEnabled = true, speaking = false, streaming = true))
        // Hands-free off -> never (hold-to-talk owns the mic).
        assertFalse(shouldBargeIn(handsFree = false, bargeInEnabled = true, speaking = true, streaming = true))
        // Barge-in pref off -> never, even while playing.
        assertFalse(shouldBargeIn(handsFree = true, bargeInEnabled = false, speaking = true, streaming = true))
        // Nothing playing -> no interrupt to claim.
        assertFalse(shouldBargeIn(handsFree = true, bargeInEnabled = true, speaking = false, streaming = false))
        assertFalse(shouldBargeIn(handsFree = false, bargeInEnabled = false, speaking = false, streaming = false))
    }

    // ------------------------------------------------------------ HandsFreeGateway

    @Test fun speechStartOpensOneTurnAndSpeechEndClosesIt() {
        val host = Host()
        assertFalse(host.gateway.turnOpen)
        // First SpeechStart opens the turn (host starts the vendor session).
        assertTrue(host.gateway.onSpeechStart())
        assertTrue(host.gateway.turnOpen)
        // A second SpeechStart mid-turn does not open another turn.
        assertFalse(host.gateway.onSpeechStart())
        assertTrue(host.gateway.turnOpen)
        // SpeechEnd closes it (host releases for the server final).
        assertTrue(host.gateway.onSpeechEnd())
        assertFalse(host.gateway.turnOpen)
        // A stray second SpeechEnd is ignored, never a spurious release.
        assertFalse(host.gateway.onSpeechEnd())
        assertFalse(host.gateway.turnOpen)
    }

    @Test fun speechStartBargesInOnlyWhileTtsPlays() {
        val host = Host(speaking = true)
        host.gateway.onSpeechStart()
        assertEquals(1, host.bargeIns)
        // Pref off: no barge-in even while playing, turn still opens.
        val prefOff = Host(bargeIn = false, speaking = true)
        assertTrue(prefOff.gateway.onSpeechStart())
        assertEquals(0, prefOff.bargeIns)
        // Nothing playing: turn opens silently.
        val silent = Host()
        assertTrue(silent.gateway.onSpeechStart())
        assertEquals(0, silent.bargeIns)
        // Streaming (between segments, `speaking` false) still barges in.
        val streaming = Host(streaming = true)
        streaming.gateway.onSpeechStart()
        assertEquals(1, streaming.bargeIns)
    }

    @Test fun noTurnOpensWhileHandsFreeIsOff() {
        val host = Host(handsFree = false, speaking = true)
        assertFalse(host.gateway.onSpeechStart())
        assertFalse(host.gateway.turnOpen)
        // And no barge-in fires either — the gate is fully closed.
        assertEquals(0, host.bargeIns)
        // Turning hands-free on lets the next SpeechStart open a turn.
        host.handsFree = true
        assertTrue(host.gateway.onSpeechStart())
        assertTrue(host.gateway.turnOpen)
    }

    @Test fun resetRearmsForTheNextTurn() {
        val host = Host()
        host.gateway.onSpeechStart()
        assertTrue(host.gateway.turnOpen)
        // Turn settled (final arrived): rearm without a SpeechEnd.
        host.gateway.reset()
        assertFalse(host.gateway.turnOpen)
        assertFalse(host.gateway.onSpeechEnd())
        // Next utterance opens cleanly.
        assertTrue(host.gateway.onSpeechStart())
        assertTrue(host.gateway.turnOpen)
    }

    @Test fun bargeInRefiresOnEverySpeechStartWhilePlaying() {
        val host = Host(speaking = true)
        host.gateway.onSpeechStart()
        host.gateway.onSpeechStart()
        // Mid-turn SpeechStart re-fires barge-in (the host stops TTS),
        // but only the first one opened a turn.
        assertEquals(2, host.bargeIns)
        assertTrue(host.gateway.turnOpen)
    }
}
