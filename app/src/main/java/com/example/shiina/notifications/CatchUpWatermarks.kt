package com.example.shiina.notifications

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Host watermarks for the "While you were away" catch-up grouping, persisted
 * in plain JSON at `filesDir/notifications/watermarks.json` (timestamps only,
 * no notification text, so no sealing).
 *
 * - [enabledAtMs]: when proactive notification reading was last switched on.
 * - [lastLockedAtMs]: when the device was last locked/unlocked.
 *
 * Honesty contract: a watermark of 0 means "unknown". [NotificationReadModel
 * .catchUpGroups] returns empty when either is 0, so this store never guesses
 * a catch-up window. Nothing app-side produces these yet — the host writes
 * them when it wires the proactive runtime / lock receiver; this file only
 * reads whatever the host has written, and the UI reports absence as such.
 */
data class CatchUpWatermarks(val enabledAtMs: Long = 0L, val lastLockedAtMs: Long = 0L) {
    /** True only when both watermarks are known, i.e. a real catch-up window exists. */
    val known: Boolean get() = enabledAtMs > 0L && lastLockedAtMs > 0L
}

/** Persisted host watermarks for catch-up; read-only from this package's point of view. */
object CatchUpWatermarksStore {

    private fun file(context: Context): File {
        val dir = File(context.filesDir, "notifications")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "watermarks.json")
    }

    fun load(context: Context): CatchUpWatermarks = runCatching {
        val f = file(context)
        if (!f.exists()) return CatchUpWatermarks()
        val o = JSONObject(f.readText())
        CatchUpWatermarks(
            enabledAtMs = o.optLong("enabledAtMs", 0L),
            lastLockedAtMs = o.optLong("lastLockedAtMs", 0L),
        )
    }.getOrDefault(CatchUpWatermarks())

    /** Host-wiring write path; this package's UI never calls it (it would invent a window). */
    fun save(context: Context, watermarks: CatchUpWatermarks) {
        runCatching {
            val o = JSONObject()
                .put("enabledAtMs", watermarks.enabledAtMs)
                .put("lastLockedAtMs", watermarks.lastLockedAtMs)
            file(context).writeText(o.toString())
        }
    }
}
