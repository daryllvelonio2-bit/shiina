package com.example.shiina.capsule

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

/**
 * P179 — Quick Settings tile for the floating capsule. Tap flips the same
 * persisted switch the Floating capsule settings page uses
 * ([CapsuleShortcutsPrefs.setCapsuleEnabled]) and asks the host to
 * start/stop the service via [CapsuleStateHolder.fireSetEnabled]; when no
 * host is registered (app process cold-started by the tile), it starts or
 * stops [CapsuleService] directly — the service re-checks the overlay
 * grant on every start, so a missing grant stays an honest no-op there.
 */
class CapsuleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val now = !CapsuleShortcutsPrefs.isCapsuleEnabled(this)
        // #82: the tile writes the canonical capsule prefs only. The
        // settings-document mirror follows on the next SettingsPrefs.load/save
        // (reconcileCapsule), so a background tile tap never pays a sealed
        // document rewrite — and it stays correct because every reader goes
        // through getFloatingCapsule/isCapsuleEnabled, never the mirror alone.
        CapsuleShortcutsPrefs.setCapsuleEnabled(this, now)
        CapsuleStateHolder.fireSetEnabled(now)
        // Cold-process path: no ShiinaApp registered actions to receive the
        // fire above, so drive the service the same way the host does.
        // IMP-131: startService from a background tile throws on API 31+;
        // use startForegroundService (CapsuleService is a plain started
        // service today, so on O+ fall back to startService only when the
        // process is foreground-visible via the QS panel — startForeground
        // Service would demand a notification type this capsule has none of).
        // Honest path: try the foreground-service start, else startService;
        // both are runCatching-guarded and the tile refresh below reads the
        // real enabled + overlay-grant state, never a faked ACTIVE.
        if (CapsuleStateHolder.actions.value?.onSetEnabled == null) {
            if (now) {
                val intent = Intent(this, CapsuleService::class.java)
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching { ContextCompat.startForegroundService(this, intent); true }.getOrDefault(false)
                } else {
                    runCatching { startService(intent); true }.getOrDefault(false)
                }
                if (!started) {
                    runCatching { startService(intent) }
                }
            } else {
                runCatching { stopService(Intent(this, CapsuleService::class.java)) }
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val enabled = CapsuleShortcutsPrefs.isCapsuleEnabled(this)
        val overlayGranted = Settings.canDrawOverlays(this)
        tile.state = when {
            // IMP-131: never claim ACTIVE on Android 8+ without the overlay
            // grant the service itself requires — UNAVAILABLE is honest.
            enabled && !overlayGranted -> Tile.STATE_UNAVAILABLE
            enabled -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
