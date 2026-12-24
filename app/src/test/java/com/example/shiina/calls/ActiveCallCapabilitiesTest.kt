package com.example.shiina.calls

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-179 pure tests: the active-call screen's capability gates and
 * timer labels. `LiveCall` predicates read only the stored
 * `callCapabilities` mask / `videoState` (copied verbatim from Telecom
 * Details in `toLive`), so each gate is asserted here without any
 * Telecom call object — the holder's `hold()/unhold()/swap()/merge()`
 * re-check the same predicates before acting, and the screen only
 * shows those controls when they pass.
 *
 * JVM-safety: `Call.STATE_*` / `Call.Details.CAPABILITY_*` are
 * compile-time `static final` ints (inlined by kotlinc), as the
 * existing calls tests already rely on. `VideoProfile.isVideo` is a
 * pure static bit-test in the stub and is asserted through the raw
 * state literals below (0 = audio-only, 3 = bidirectional video).
 */
class ActiveCallCapabilitiesTest {

    private fun live(
        capabilities: Int = 0,
        videoState: Int = 0,
        state: Int = Call.STATE_ACTIVE,
        onHold: Boolean = false,
        hasConferenceChildren: Boolean = false,
    ) = CallStateHolder.LiveCall(
        telecomId = "t179",
        number = "5551234567",
        direction = "incoming",
        state = state,
        startedAtMillis = 1_000,
        connectedAtMillis = 5_000,
        onHold = onHold,
        hasConferenceChildren = hasConferenceChildren,
        callCapabilities = capabilities,
        videoState = videoState,
    )

    // ---- capability gates: unknown (0) means "not proven supported" ----

    @Test fun unknownCapabilitiesGateEveryConferenceAndHoldControl() {
        val call = live(capabilities = 0)
        assertFalse(call.supportsHold)
        assertFalse(call.supportsSwapConference)
        assertFalse(call.supportsMergeConference)
    }

    @Test fun holdCapabilityAloneEnablesOnlyHold() {
        val call = live(capabilities = Call.Details.CAPABILITY_SUPPORT_HOLD)
        assertTrue(call.supportsHold)
        assertFalse(call.supportsSwapConference)
        assertFalse(call.supportsMergeConference)
    }

    @Test fun swapCapabilityAloneEnablesOnlySwap() {
        val call = live(capabilities = Call.Details.CAPABILITY_SWAP_CONFERENCE)
        assertFalse(call.supportsHold)
        assertTrue(call.supportsSwapConference)
        assertFalse(call.supportsMergeConference)
    }

    @Test fun mergeCapabilityAloneEnablesOnlyMerge() {
        val call = live(capabilities = Call.Details.CAPABILITY_MERGE_CONFERENCE)
        assertFalse(call.supportsHold)
        assertFalse(call.supportsSwapConference)
        assertTrue(call.supportsMergeConference)
    }

    @Test fun combinedCapabilitiesEnableAllThreeGates() {
        val call = live(
            capabilities = Call.Details.CAPABILITY_SUPPORT_HOLD or
                Call.Details.CAPABILITY_SWAP_CONFERENCE or
                Call.Details.CAPABILITY_MERGE_CONFERENCE,
        )
        assertTrue(call.supportsHold)
        assertTrue(call.supportsSwapConference)
        assertTrue(call.supportsMergeConference)
    }

    @Test fun unrelatedCapabilityBitsDoNotLeakIntoGates() {
        // e.g. CAPABILITY_MUTE (1) alone must not open Hold/Swap/Merge.
        val call = live(capabilities = Call.Details.CAPABILITY_MUTE)
        assertFalse(call.supportsHold)
        assertFalse(call.supportsSwapConference)
        assertFalse(call.supportsMergeConference)
    }

    // ---- video predicate (VideoProfile.isVideo bit-test) ----

    @Test fun audioOnlyVideoStateIsNotAVideoCall() {
        assertFalse(live(videoState = 0).isVideoCall)
    }

    @Test fun bidirectionalVideoStateIsAVideoCall() {
        // STATE_BIDIRECTIONAL (3) = STATE_TX_ENABLED (1) | STATE_RX_ENABLED (2).
        assertTrue(live(videoState = 3).isVideoCall)
        assertTrue(live(videoState = 1).isVideoCall)
        assertTrue(live(videoState = 2).isVideoCall)
    }

    // ---- state predicates the screen branches on ----

    @Test fun ringingActiveAndEndedPredicatesFollowTelecomState() {
        assertTrue(live(state = Call.STATE_RINGING).isRinging)
        assertFalse(live(state = Call.STATE_RINGING).isActive)
        assertTrue(live(state = Call.STATE_ACTIVE).isActive)
        assertFalse(live(state = Call.STATE_ACTIVE).isRinging)
        assertTrue(live(state = Call.STATE_DISCONNECTED).isEnded)
        assertTrue(live(state = Call.STATE_DISCONNECTING).isEnded)
        assertFalse(live(state = Call.STATE_ACTIVE).isEnded)
    }

    @Test fun holdStateIsMirroredFromLiveCallNotDerivedFromCapability() {
        // onHold is Telecom's STATE_HOLDING mirror; the capability gate
        // must not manufacture it.
        assertFalse(live(onHold = false, capabilities = Call.Details.CAPABILITY_SUPPORT_HOLD).onHold)
        assertTrue(live(onHold = true, capabilities = Call.Details.CAPABILITY_SUPPORT_HOLD).onHold)
    }

    // ---- timer labels (live timer + history duration share the format) ----

    @Test fun formatElapsedRendersMmSsThenHours() {
        assertEquals("00:00", CallStateHolder.formatElapsed(0))
        assertEquals("00:07", CallStateHolder.formatElapsed(7))
        assertEquals("01:00", CallStateHolder.formatElapsed(60))
        assertEquals("01:05", CallStateHolder.formatElapsed(65))
        assertEquals("59:59", CallStateHolder.formatElapsed(3599))
        assertEquals("1:00:00", CallStateHolder.formatElapsed(3600))
        assertEquals("1:00:05", CallStateHolder.formatElapsed(3605))
        assertEquals("12:34:56", CallStateHolder.formatElapsed(45296))
    }

    @Test fun formatElapsedClampsNegativesToZero() {
        assertEquals("00:00", CallStateHolder.formatElapsed(-1))
        assertEquals("00:00", CallStateHolder.formatElapsed(-3600))
    }

    @Test fun durationLabelMatchesFormatElapsed() {
        for (seconds in listOf(0L, 7L, 60L, 65L, 3599L, 3600L, 3605L, 45296L)) {
            assertEquals(
                CallStateHolder.formatElapsed(seconds),
                CallStateHolder.durationLabel(seconds),
            )
        }
        assertEquals("00:00", CallStateHolder.durationLabel(-5))
    }

    @Test fun connectedDurationCountsFromConnectTimeOnly() {
        val active = live(state = Call.STATE_ACTIVE)
        assertEquals(0L, CallStateHolder.connectedDurationSeconds(active, nowMs = 5_000))
        assertEquals(60L, CallStateHolder.connectedDurationSeconds(active, nowMs = 65_000))
        // Clock skew before connect clamps at 0, never negative.
        assertEquals(0L, CallStateHolder.connectedDurationSeconds(active, nowMs = 4_000))
        // Never connected: 0 even long after the ringing started.
        val ringing = live(state = Call.STATE_RINGING).copy(connectedAtMillis = null)
        assertEquals(0L, CallStateHolder.connectedDurationSeconds(ringing, nowMs = 999_000))
    }

    // ---- IMP-179 verify: emergency identification ----

    @Test fun emergencyCallDefaultsFalseAndIsOptInOnly() {
        // Default (no Telecom property, ordinary number): not emergency.
        assertFalse(live().isEmergencyCall)
        assertFalse(isLiteralEmergencyNumber("5551234567"))
        assertFalse(isLiteralEmergencyNumber(null))
        assertFalse(isLiteralEmergencyNumber(""))
        assertFalse(isLiteralEmergencyNumber("+1 555 123 4567"))
    }

    @Test fun literalEmergencyNumbersAreIdentified() {
        assertTrue(isLiteralEmergencyNumber("911"))
        assertTrue(isLiteralEmergencyNumber("112"))
        assertTrue(isLiteralEmergencyNumber("999"))
        // Digit-only form: separators/country prefix digits are stripped
        // exactly like dialNumberBlocker's fallback before comparing.
        assertTrue(isLiteralEmergencyNumber("9-1-1"))
        assertFalse(isLiteralEmergencyNumber("9110"))
        assertFalse(isLiteralEmergencyNumber("0911"))
    }

    @Test fun emergencyFlagCopiesOntoLiveCallWithoutAffectingGates() {
        // The flag is informational on the screen: it must not open or
        // close the capability gates, and Answer/Hangup (state-based in
        // the holder) stay governed by ringing state, not this flag.
        val emergency = live().copy(isEmergencyCall = true, state = Call.STATE_RINGING)
        assertTrue(emergency.isEmergencyCall)
        assertTrue(emergency.isRinging)
        assertFalse(emergency.supportsHold)
    }

    // ---- DTMF key set the keypad and playDtmf share ----

    @Test fun dtmfKeysAreTheTwelveTelecomKeys() {
        assertEquals("1234567890*#", CallStateHolder.DTMF_KEYS)
        assertEquals(12, CallStateHolder.DTMF_KEYS.length)
        for (digit in "1234567890*#") {
            assertTrue(digit in CallStateHolder.DTMF_KEYS)
        }
        assertFalse('x' in CallStateHolder.DTMF_KEYS)
        assertFalse(' ' in CallStateHolder.DTMF_KEYS)
    }
}
