package com.example.shiina.capsule

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.shiina.settings.DeviceAccess

/**
 * P179 — Quick Settings tile for the floating capsule. Tap flips the same
 * persisted switch the Floating capsule settings page uses
 * ([CapsuleShortcutsPrefs.setCapsuleEnabled]) and asks the host to
 * start/stop the service via [CapsuleStateHolder.fireSetEnabled]; when no
 * host is registered (app process cold-started by the tile), it starts or
 * stops [CapsuleService] directly — the service re-checks the overlay
 * grant on every start, so a missing grant stays an honest no-op there.
 *
 * IMP-131 (Android 8+ background-start crash + false STATE_ACTIVE):
 * - Cold-process tap: never call startService from this background
 *   TileService (throws on API 26+). Launch [CapsuleTileLaunchActivity]
 *   via PendingIntent instead; the invisible trampoline activity makes
 *   the process foreground-visible, performs the plain startService
 *   there, and persists the enabled wish only if that start was accepted.
 * - Missing overlay grant: never flip the wish or claim ACTIVE; open the
 *   system overlay-permission settings via PendingIntent.
 * - Tile state is derived by [CapsuleTilePolicy] from the ACTUAL
 *   [CapsuleStateHolder.serviceRunning] flag the service publishes when
 *   its window attaches — never from the persisted wish alone. A wish
 *   the system killed shows INACTIVE; a wish without the grant shows
 *   UNAVAILABLE. Only a running capsule with the grant reads ACTIVE.
 */
class CapsuleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val overlayGranted = DeviceAccess.overlayGranted(this)
        val running = CapsuleStateHolder.serviceRunning.value
        // #82: the tile writes the canonical capsule prefs only. The
        // settings-document mirror follows on the next SettingsPrefs.load/save
        // (reconcileCapsule), so a background tile tap never pays a sealed
        // document rewrite — and it stays correct because every reader goes
        // through getFloatingCapsule/isCapsuleEnabled, never the mirror alone.
        val previousWish = CapsuleShortcutsPrefs.isCapsuleEnabled(this)
        when (CapsuleTilePolicy.tapAction(serviceRunning = running, overlayGranted = overlayGranted)) {
            CapsuleTilePolicy.TapAction.OPEN_OVERLAY_SETTINGS -> {
                // IMP-131: without the overlay grant the capsule cannot
                // start at all — don't flip the enabled switch or fake
                // ACTIVE; open the system overlay-permission settings via
                // a PendingIntent instead (TileService.startActivityAndCollapse
                // needs API 34+; the PendingIntent form works everywhere a
                // QS tile can launch). Wish intentionally unchanged.
                openOverlaySettings()
            }
            CapsuleTilePolicy.TapAction.STOP -> {
                // stopService is legal from the background on every API;
                // the host path is preferred when Shiina is already up.
                val accepted = if (CapsuleStateHolder.actions.value?.onSetEnabled != null) {
                    CapsuleStateHolder.fireSetEnabled(false)
                } else {
                    runCatching {
                        stopService(Intent(this, CapsuleService::class.java))
                        true
                    }.getOrDefault(false)
                }
                CapsuleShortcutsPrefs.setCapsuleEnabled(
                    this,
                    CapsuleTilePolicy.wishAfter(
                        previousWish = previousWish,
                        action = CapsuleTilePolicy.TapAction.STOP,
                        accepted = accepted,
                    ),
                )
                if (!accepted) {
                    // Stop was rejected: wish stays on (honest), refresh
                    // below still reads the real running flag.
                    CapsuleStateHolder.publishNote("Capsule stop was not accepted — capsule may still be running.")
                }
            }
            CapsuleTilePolicy.TapAction.START -> {
                val hostRegistered = CapsuleStateHolder.actions.value?.onSetEnabled != null
                val accepted = if (hostRegistered) {
                    // Warm path: Shiina is composed (foreground-capable),
                    // so the host's plain startService is legal. Only an
                    // accepted start persists the wish ON.
                    CapsuleStateHolder.fireSetEnabled(true).also { ok ->
                        CapsuleShortcutsPrefs.setCapsuleEnabled(
                            this,
                            CapsuleTilePolicy.wishAfter(
                                previousWish = previousWish,
                                action = CapsuleTilePolicy.TapAction.START,
                                accepted = ok,
                            ),
                        )
                    }
                } else {
                    // Cold path: NO startService from this background
                    // TileService (API 26+ throws). Delegate to the
                    // trampoline activity, which persists the wish only
                    // after its foreground-visible start is accepted.
                    launchColdStartTrampoline()
                }
                if (hostRegistered && !accepted) {
                    CapsuleStateHolder.publishNote("Capsule start was not accepted — capsule not shown.")
                }
            }
        }
        refreshTile()
    }

    /** IMP-131: overlay settings via activity PendingIntent (all APIs). */
    private fun openOverlaySettings() {
        val settings = Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            .setData(android.net.Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            this, 0, settings,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(settings)
            }
        }
    }

    /**
     * IMP-131 cold path: hand the start to [CapsuleTileLaunchActivity]
     * (a TileService activity start is exempt from background-start
     * restrictions). Returns true when the launch PendingIntent was
     * handed to SystemUI; the trampoline persists the wish only after
     * its own foreground startService succeeds, so a failed launch can
     * never leave a false ACTIVE behind.
     */
    private fun launchColdStartTrampoline(): Boolean {
        val intent = Intent(this, CapsuleTileLaunchActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            true
        }.getOrDefault(false)
            .also { launched ->
                if (!launched) {
                    CapsuleStateHolder.publishNote("Capsule could not be started from the tile — tap again.")
                }
            }
    }

    private fun refreshTile() {
        qsTile?.let { tile ->
            tile.state = CapsuleTilePolicy.tileState(
                enabledWish = CapsuleShortcutsPrefs.isCapsuleEnabled(this),
                serviceRunning = CapsuleStateHolder.serviceRunning.value,
                overlayGranted = DeviceAccess.overlayGranted(this),
            )
            tile.updateTile()
        }
    }
}
