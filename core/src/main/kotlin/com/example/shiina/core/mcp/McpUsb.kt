package com.example.shiina.core.mcp

import com.example.shiina.core.remote.RemoteAccess
import kotlinx.serialization.json.Json
import com.example.shiina.core.remote.RemoteTaskApi
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Connection from a computer over USB: the computer uses adb to open it and listens only on the local loopback; the computer connects in via `adb forward`.
 * The agreement with the computer lives here: the contents of the connection-information file and the script run on the computer. Only commands available in the stock Android sh and toybox are used.
 */
object McpUsb {
    /** The connection-information file name, placed in the app's external files directory: other apps cannot read it from Android 11 on, and the computer reads it over USB debugging as shell. */
    const val INFO_FILE = "mcp-usb.json"

    /** The script file name run on the computer, kept alongside the "start from the computer" script. */
    const val SCRIPT = "connect-computer.sh"

    private val pretty = ShiinaJson.pretty

    /**
     * Connection information: the address and request headers the MCP client on the computer must fill in, plus the port forwarding to run first.
     * [boot] is this boot's id (the same as `settings get global boot_count` reads in the shell); the script uses it to recognise a stale file left over from a previous boot.
     */
    fun info(port: Int, token: String, boot: String): String = pretty.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            put("api_version", 1)
            put("api_url", "http://127.0.0.1:$port${RemoteTaskApi.ROOT}")
            put("transport", "streamable-http")
            put("url", "http://127.0.0.1:$port${McpRpc.PATH}")
            putJsonObject("headers") { put("Authorization", "Bearer $token") }
            put("token", token)
            put("port", port)
            put("forward", forward(port))
            put("boot", boot)
        },
    ) + "\n"

    /** The command on the computer that forwards the local port to the phone's loopback port; run it again after replugging the cable. */
    fun forward(port: Int) = "adb forward tcp:$port tcp:$port"

    /**
     * The script run on the computer over USB debugging (`adb shell sh <scriptPath>`, with `off` appended when turning off). It carries no password or token and can stay in place permanently.
     * Turning on: first run the "start from the computer" script [helperScript] once (starts the phone assistant when absent, says so when present),
     * then as shell start Shiina's foreground service [component] with action [onAction], wait until this boot's connection-information file [infoPath] is written, and print it out.
     * Turning off: start the same service with action [offAction], and wait until the connection-information file is deleted (invalidating the token).
     * When not running as shell, do not run: the service only accepts callers holding shell-level permission, and ordinary apps cannot start it.
     */
    fun script(scriptPath: String, helperScript: String, infoPath: String, component: String, onAction: String, offAction: String, port: Int): String {
        val again = "adb shell sh $scriptPath"
        return """
            |#!/system/bin/sh
            |# Written by Shiina. Lets AI tools on a computer use Shiina over USB: $again   (turn off: $again off)
            |if [ "${'$'}(id -u)" != "2000" ]; then
            |  echo "Run this from a computer over USB: $again"
            |  exit 1
            |fi
            |info=${quote(infoPath)}
            |if [ "${'$'}1" = "off" ]; then
            |  out=${'$'}(am start-foreground-service -n ${quote(component)} -a ${quote(offAction)} 2>&1)
            |  case "${'$'}out" in *rror*|*xception*) echo "${'$'}out"; exit 1 ;; esac
            |  i=0
            |  while [ -f "${'$'}info" ]; do
            |    i=${'$'}((i + 1))
            |    if [ ${'$'}i -gt 10 ]; then echo "Shiina did not confirm. Open Shiina > Settings > Computer access (MCP) and turn off USB there."; exit 1; fi
            |    sleep 1
            |  done
            |  echo "Computer access over USB is off. The old token no longer works."
            |  exit 0
            |fi
            |if [ -f ${quote(helperScript)} ]; then
            |  sh ${quote(helperScript)} || echo "Phone control is not ready yet; tasks that operate apps wait until it is."
            |fi
            |boot=${'$'}(settings get global boot_count 2>/dev/null)
            |out=${'$'}(am start-foreground-service -n ${quote(component)} -a ${quote(onAction)} 2>&1)
            |case "${'$'}out" in *rror*|*xception*) echo "${'$'}out"; echo "Is Shiina installed and up to date?"; exit 1 ;; esac
            |i=0
            |until grep -q "\"boot\": *\"${'$'}boot\"" "${'$'}info" 2>/dev/null; do
            |  i=${'$'}((i + 1))
            |  if [ ${'$'}i -gt 15 ]; then echo "Shiina did not open the connection. Open Shiina > Settings > Computer access (MCP) to see why, then run this again."; exit 1; fi
            |  sleep 1
            |done
            |echo "Computer access over USB is on. On the computer, run: ${forward(port)}"
            |echo "Then add this MCP server (Streamable HTTP) to your AI tool:"
            |cat "${'$'}info"
            |""".trimMargin()
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
