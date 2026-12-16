package com.example.shiina.capsule

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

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
        CapsuleShortcutsPrefs.setCapsuleEnabled(this, now)
        CapsuleStateHolder.fireSetEnabled(now)
        // Cold-process path: no ShiinaApp registered actions to receive the
        // fire above, so drive the service the same way the host does.
        if (CapsuleStateHolder.actions.value?.onSetEnabled == null) {
            if (now) {
                runCatching { startService(Intent(this, CapsuleService::class.java)) }
            } else {
                runCatching { stopService(Intent(this, CapsuleService::class.java)) }
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        tile.state = if (CapsuleShortcutsPrefs.isCapsuleEnabled(this)) {
            Tile.STATE_ACTIVE
        } else {
            Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
