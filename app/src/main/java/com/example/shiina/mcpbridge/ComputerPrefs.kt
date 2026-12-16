package com.example.shiina.mcpbridge

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * P204: the Computer access preference, persisted at filesDir/mcp/computer.json.
 *
 * Honest scope (also stated on-page): this boolean still gates nothing by
 * itself — it only records the user's preference. The server side is wired
 * separately (remoteapp/RemoteHostHolder over companion/ChatRemoteTasks,
 * mounted and auto-started by ShiinaApp, Start/Stop on the companion and
 * relay pages), and flipping this switch neither starts a server nor opens
 * a port. The switch that does gate a capability is the separate remote
 * wake/unlock permission (keepalive/RemoteUnlockStore, ComputerRoot second
 * switch), read by core DeviceAccess and TaskUnlockPolicy on every use.
 */
object ComputerPrefs {
    private const val FILE = "computer.json"

    fun file(context: Context): File = File(File(context.filesDir, "mcp"), FILE)

    fun accessEnabled(context: Context): Boolean {
        val f = file(context)
        if (!f.isFile) return false
        return runCatching { JSONObject(f.readText()).optBoolean("computerAccess", false) }
            .getOrDefault(false)
    }

    fun setAccessEnabled(context: Context, enabled: Boolean): Boolean = runCatching {
        val f = file(context)
        f.parentFile?.mkdirs()
        f.writeText(JSONObject().put("computerAccess", enabled).toString())
        true
    }.getOrDefault(false)
}
