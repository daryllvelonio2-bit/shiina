package com.example.shiina.capsule

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the pure IMP-131 tile policy ([CapsuleTilePolicy]).
 *
 * The Android-bound halves (PendingIntent launch, trampoline startService,
 * Tile.updateTile) cannot run on the JVM; every *decision* they must make —
 * which state to show, what a tap does, and which wish to persist — is
 * pinned here so the tile can never regress to claiming STATE_ACTIVE from
 * the persisted switch alone.
 */
class CapsuleTilePolicyTest {

    @Test
    fun stateConstantsMirrorTileValues() {
        assertEquals(1, CapsuleTilePolicy.STATE_INACTIVE)
        assertEquals(2, CapsuleTilePolicy.STATE_ACTIVE)
        assertEquals(3, CapsuleTilePolicy.STATE_UNAVAILABLE)
    }

    @Test
    fun tileStateIsUnavailableWhenWishOnButGrantMissing() {
        // IMP-131 core bug: wish on + no overlay grant must never read ACTIVE.
        assertEquals(
            CapsuleTilePolicy.STATE_UNAVAILABLE,
            CapsuleTilePolicy.tileState(enabledWish = true, serviceRunning = false, overlayGranted = false),
        )
        assertEquals(
            CapsuleTilePolicy.STATE_UNAVAILABLE,
            CapsuleTilePolicy.tileState(enabledWish = true, serviceRunning = true, overlayGranted = false),
        )
    }

    @Test
    fun tileStateIsActiveOnlyWhenActuallyRunningWithGrant() {
        assertEquals(
            CapsuleTilePolicy.STATE_ACTIVE,
            CapsuleTilePolicy.tileState(enabledWish = true, serviceRunning = true, overlayGranted = true),
        )
        assertEquals(
            CapsuleTilePolicy.STATE_ACTIVE,
            CapsuleTilePolicy.tileState(enabledWish = false, serviceRunning = true, overlayGranted = true),
        )
    }

    @Test
    fun tileStateIsInactiveWhenWishOnButServiceDead() {
        // System-killed plain service: wish says on, capsule is not showing.
        assertEquals(
            CapsuleTilePolicy.STATE_INACTIVE,
            CapsuleTilePolicy.tileState(enabledWish = true, serviceRunning = false, overlayGranted = true),
        )
        assertEquals(
            CapsuleTilePolicy.STATE_INACTIVE,
            CapsuleTilePolicy.tileState(enabledWish = false, serviceRunning = false, overlayGranted = true),
        )
        assertEquals(
            CapsuleTilePolicy.STATE_INACTIVE,
            CapsuleTilePolicy.tileState(enabledWish = false, serviceRunning = false, overlayGranted = false),
        )
    }

    @Test
    fun tapWithoutGrantAlwaysOpensOverlaySettings() {
        assertEquals(
            CapsuleTilePolicy.TapAction.OPEN_OVERLAY_SETTINGS,
            CapsuleTilePolicy.tapAction(serviceRunning = false, overlayGranted = false),
        )
        assertEquals(
            CapsuleTilePolicy.TapAction.OPEN_OVERLAY_SETTINGS,
            CapsuleTilePolicy.tapAction(serviceRunning = true, overlayGranted = false),
        )
    }

    @Test
    fun tapTogglesActualServiceStateNotTheStaleWish() {
        assertEquals(
            CapsuleTilePolicy.TapAction.STOP,
            CapsuleTilePolicy.tapAction(serviceRunning = true, overlayGranted = true),
        )
        assertEquals(
            CapsuleTilePolicy.TapAction.START,
            CapsuleTilePolicy.tapAction(serviceRunning = false, overlayGranted = true),
        )
    }

    @Test
    fun wishPersistsOnlyAcceptedOutcomes() {
        assertEquals(
            true,
            CapsuleTilePolicy.wishAfter(
                previousWish = false, action = CapsuleTilePolicy.TapAction.START, accepted = true,
            ),
        )
        assertEquals(
            false,
            CapsuleTilePolicy.wishAfter(
                previousWish = true, action = CapsuleTilePolicy.TapAction.STOP, accepted = true,
            ),
        )
        // Rejected start/stop: wish stays exactly as it was — no false ACTIVE.
        assertEquals(
            false,
            CapsuleTilePolicy.wishAfter(
                previousWish = false, action = CapsuleTilePolicy.TapAction.START, accepted = false,
            ),
        )
        assertEquals(
            true,
            CapsuleTilePolicy.wishAfter(
                previousWish = true, action = CapsuleTilePolicy.TapAction.STOP, accepted = false,
            ),
        )
        // Opening settings never changes the wish.
        assertEquals(
            true,
            CapsuleTilePolicy.wishAfter(
                previousWish = true, action = CapsuleTilePolicy.TapAction.OPEN_OVERLAY_SETTINGS, accepted = true,
            ),
        )
    }
}
