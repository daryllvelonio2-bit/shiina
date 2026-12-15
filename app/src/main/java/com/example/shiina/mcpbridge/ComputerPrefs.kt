package com.example.shiina.mcpbridge

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * P204: the Computer access preference, persisted at filesDir/mcp/computer.json.
 *
 * Honest scope (also stated on-page): this boolean gates nothing yet. The host
 * has not wired core `RemoteHost`/`RemoteAccess` into the app (no app-side
 * `RemoteTasks` implementation exists — grep finds only core interfaces and
 * `RemoteTaskService` wrappers), so flipping this switch only records the
 * user's preference. It does not start a server, open a port, or pair anything.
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
