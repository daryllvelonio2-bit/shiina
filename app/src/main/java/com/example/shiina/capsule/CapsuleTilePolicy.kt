package com.example.shiina.capsule

/**
 * IMP-131: pure decision core for [CapsuleTileService] (no android.* types,
 * so every branch is JVM-testable without a device).
 *
 * The tile's persisted switch ([CapsuleShortcutsPrefs]) is a *wish*, not
 * proof the overlay is on screen: `CapsuleService` is a plain started
 * service the system may kill, and a cold-process QS tap runs in the
 * background where a plain `startService` throws on API 26+. So the tile
 * state and the tap decision are derived from the *actual* running flag
 * published by the service plus the overlay grant — never from the
 * persisted wish alone. `STATE_ACTIVE` is claimed only when the service
 * is actually running with the grant it needs.
 */
object CapsuleTilePolicy {

    /** Mirrors `android.service.quicksettings.Tile` state values. */
    const val STATE_INACTIVE = 1
    const val STATE_ACTIVE = 2
    const val STATE_UNAVAILABLE = 3

    /** What a tile tap should do next. */
    enum class TapAction {
        /** No overlay grant: open the system overlay-permission page; toggle nothing. */
        OPEN_OVERLAY_SETTINGS,

        /** Service actually running: stop it, then clear the persisted wish. */
        STOP,

        /** Wish on but service not running (dead/cold): (re)start it, in the foreground. */
        START,

        /** Wish off and service not running: start it, in the foreground. */
        TURN_ON,
    }

    /**
     * Tile display state from the three real inputs:
     * - enabled wish on but overlay grant missing -> [STATE_UNAVAILABLE]
     *   (the capsule cannot draw; claiming ACTIVE would be a lie).
     * - service actually running (and grant present) -> [STATE_ACTIVE].
     * - otherwise -> [STATE_INACTIVE], even when the wish is on: a dead
     *   service is not an active capsule, and the next tap (re)starts it.
     */
    fun tileState(enabledWish: Boolean, serviceRunning: Boolean, overlayGranted: Boolean): Int = when {
        enabledWish && !overlayGranted -> STATE_UNAVAILABLE
        serviceRunning && overlayGranted -> STATE_ACTIVE
        else -> STATE_INACTIVE
    }

    /**
     * Tap decision. The overlay grant is checked first and on *every* tap —
     * including a tap that would turn the capsule off — because without the
     * grant there is nothing to stop and the one useful thing the tap can do
     * is open the permission page. With the grant, the tap toggles the
     * *actual* service state: running -> stop; not running -> start,
     * regardless of a stale persisted wish (wish on + dead service means the
     * tap (re)starts it instead of "turning it off" into a second dead tap).
     */
    fun tapAction(serviceRunning: Boolean, overlayGranted: Boolean): TapAction = when {
        !overlayGranted -> TapAction.OPEN_OVERLAY_SETTINGS
        serviceRunning -> TapAction.STOP
        else -> TapAction.START
    }

    /**
     * The persisted wish to store *after* a start/stop was actually accepted
     * by the platform/host: start accepted -> wish on; stop accepted -> wish
     * off; anything rejected -> keep the previous wish verbatim (the tile
     * must never persist a state the service did not enter).
     */
    fun wishAfter(previousWish: Boolean, action: TapAction, accepted: Boolean): Boolean = when {
        !accepted -> previousWish
        action == TapAction.START || action == TapAction.TURN_ON -> true
        action == TapAction.STOP -> false
        else -> previousWish
    }
}
