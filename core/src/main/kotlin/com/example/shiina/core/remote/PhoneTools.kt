package com.example.shiina.core.remote

import com.example.shiina.core.calls.PhoneCallPort
import com.example.shiina.core.device.DeviceAccess
import com.example.shiina.core.miniapp.InstallResult
import com.example.shiina.core.miniapp.MiniAppPort
import com.example.shiina.core.miniapp.PackageContent
import kotlinx.serialization.json.JsonObject

/** One tool a computer may use: name, description, JSON Schema for its arguments, and whether it only reads. MCP's tools/list and the HTTP API share it. */
data class RemoteTool(val name: String, val description: String, val schema: JsonObject, val readOnly: Boolean)

/** Wrong tool arguments: MCP answers it as a tool error, the HTTP API as 400 invalid_argument. */
open class RemoteToolError(message: String) : Exception(message)

/**
 * The phone capabilities a computer can use besides tasks: screen wake/unlock, calls, mini apps. MCP (the
 * shiina_* tools) and the HTTP API (/api/v1/device, /calls, /miniapps, used by the CLI) call this same
 * object, so parameter names, validation and results are identical instead of written twice. A capability
 * that was not passed in (for example through the gateway with screen access off) has no tools at all.
 */
class PhoneTools(
    device: DeviceAccess? = null,
    calls: PhoneCallPort? = null,
    miniapps: MiniAppPort? = null,
    /** Installs a .shiinaapp package (the same path as the import page); when null there is no shiina_miniapp_import. */
    miniappInstall: (suspend (PackageContent) -> InstallResult)? = null,
) {
    private val deviceTools = device?.let(::DeviceTools)
    private val callTools = calls?.let(::CallTools)
    private val miniAppTools = miniapps?.let { MiniAppTools(it, miniappInstall) }

    val tools: List<RemoteTool> = deviceTools?.tools.orEmpty() + callTools?.tools.orEmpty() + miniAppTools?.tools.orEmpty()

    fun has(name: String) = tools.any { it.name == name }

    /** Wrong arguments throw [RemoteToolError]. */
    suspend fun call(name: String, args: JsonObject): JsonObject {
        return when {
            deviceTools?.tools?.any { it.name == name } == true -> deviceTools.call(name, args)
            callTools?.tools?.any { it.name == name } == true -> callTools.call(name, args)
            miniAppTools?.tools?.any { it.name == name } == true -> miniAppTools.call(name, args)
            else -> throw RemoteToolError("Unknown tool: $name")
        }
    }

    companion object {
        /** Paths on the HTTP API (under /api/v1) mapped to method and the MCP tool of the same name. */
        val HTTP_ROUTES: Map<String, Pair<String, String>> = mapOf(
            "/device/wake" to ("POST" to DeviceTools.WAKE),
            "/device/unlock" to ("POST" to DeviceTools.UNLOCK),
            "/calls" to ("GET" to CallTools.STATE),
            "/calls/dial" to ("POST" to CallTools.DIAL),
            "/calls/answer" to ("POST" to CallTools.ANSWER),
            "/calls/hangup" to ("POST" to CallTools.HANGUP),
            "/calls/takeover" to ("POST" to CallTools.TAKEOVER),
            "/miniapps" to ("GET" to MiniAppTools.LIST),
            "/miniapps/authoring" to ("GET" to MiniAppTools.AUTHORING),
            "/miniapps/open" to ("POST" to MiniAppTools.OPEN),
            "/miniapps/query" to ("POST" to MiniAppTools.QUERY),
            "/miniapps/run" to ("POST" to MiniAppTools.RUN),
            "/miniapps/save" to ("POST" to MiniAppTools.SAVE),
            "/miniapps/import" to ("POST" to MiniAppTools.IMPORT),
        )

        /** The capability names the API reports on its home response, and the one tool that proves each is really served. */
        val CAPABILITIES: Map<String, String> = mapOf(
            "device_control" to DeviceTools.WAKE,
            "calls" to CallTools.STATE,
            "miniapps" to MiniAppTools.LIST,
            "miniapp_import" to MiniAppTools.IMPORT,
        )
    }
}