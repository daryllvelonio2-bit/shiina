package com.example.shiina.capsule

import android.app.PendingIntent
import android.content.Intent
import android.provider.Settings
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
        // IMP-131: without the overlay grant the capsule cannot start at
        // all — don't flip the enabled switch or fake ACTIVE; open the
        // system overlay-permission settings via a PendingIntent instead
        // (TileService.startActivityAndCollapse needs API 34+; the
        // PendingIntent form works everywhere a QS tile can launch).
        if (!DeviceAccess.overlayGranted(this)) {
            val settings = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                .setData(android.net.Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(
                this, requestCode = 0, settings,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startActivityAndCollapse(pending)
                } else {
                    startActivity(settings)
                }
            }
            refreshTile()
            return
        }
        CapsuleShortcutsPrefs.setCapsuleEnabled(this, now)
        CapsuleStateHolder.fireSetEnabled(now)
        // Cold-process path: no ShiinaApp registered actions to receive the
        // fire above, so drive the service the same way the host does.
        // IMP-131: a cold-process QS tap runs in the background, where
        // startService throws on API 26+ — and CapsuleService is a plain
        // started service with no foreground notification/type, so
        // startForegroundService would demand one it does not have (it
        // would be killed for never calling startForeground). The tile is
        // a user-visible surface, so collapse it and launch via an
        // activity PendingIntent is not available for a service; the
        // honest cold path is: only attempt the plain start, guarded —
        // if the platform rejects it, the enabled switch rolls back OFF
        // (below) so the tile never claims a capsule that is not running,
        // while refreshTile() reports the real grant state and never a
        // faked ACTIVE. STATE_ACTIVE is shown only once the service start
        // was actually accepted.
        if (CapsuleStateHolder.actions.value?.onSetEnabled == null) {
            if (now) {
                val intent = Intent(this, CapsuleService::class.java)
                val started = runCatching { startService(intent); true }.getOrDefault(false)
                if (!started) {
                    // Platform background-start restriction rejected us:
                    // roll the switch back off so the tile never claims a
                    // capsule that is not running.
                    CapsuleShortcutsPrefs.setCapsuleEnabled(this, false)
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
