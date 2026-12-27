package com.example.shiina.capsule

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.TileService
import com.example.shiina.settings.DeviceAccess

/**
 * IMP-131 cold-start trampoline for the Quick Settings capsule tile.
 *
 * A QS tap binds [CapsuleTileService] in a process the system considers
 * background, and on API 26+ `startService` from there throws
 * IllegalStateException ("Not allowed to start service ... app is in
 * background") — the original crash. [CapsuleService] is a plain started
 * service (no foreground notification), so `startForegroundService` is
 * not an option either: it would be killed for never calling
 * startForeground.
 *
 * Instead the tile launches this invisible activity (TileService activity
 * starts are exempt from the background-start restrictions on every API
 * a QS tile supports). Once this activity is resumed the process is
 * foreground-visible, so the plain `startService` below is legal; the
 * activity then finishes immediately and never shows UI (NoDisplay
 * theme, noHistory, excluded from recents — same shape as
 * [com.example.shiina.assistant.ShiinaAssistActivity]).
 *
 * Honesty: this trampoline is the single place that persists the
 * enabled wish from a cold tap, and only AFTER `startService` has been
 * accepted. A rejection rolls NOTHING on (wish stays off) and the tile
 * is asked to re-listen so it shows INACTIVE instead of faking ACTIVE.
 */
class CapsuleTileLaunchActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Re-check here too: the grant may have been revoked between the
        // tap and this launch; CapsuleService re-checks again on start.
        val granted = runCatching { DeviceAccess.overlayGranted(this) }.getOrDefault(false)
        if (!granted) {
            // No wish persisted, no service started: the tile listener
            // already opened (or will open) the overlay settings instead.
            finish()
            return
        }
        val started = runCatching {
            startService(Intent(this, CapsuleService::class.java))
            true
        }.getOrDefault(false)
        if (started) {
            // The platform accepted the start: only now persist the wish
            // CapsuleTileService drives STATE_ACTIVE from (gated further
            // by CapsuleStateHolder.serviceRunning in refreshTile).
            CapsuleShortcutsPrefs.setCapsuleEnabled(this, true)
        }
        // Ask SystemUI to re-read the tile so a rejected start shows
        // INACTIVE right away rather than claiming a capsule that is
        // not running.
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, CapsuleTileService::class.java),
            )
        }
        finish()
    }
}
