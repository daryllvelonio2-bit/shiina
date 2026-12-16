package com.example.shiina.core.mcp

import com.example.shiina.core.remote.ExternalDesk
import com.example.shiina.core.remote.HttpRequest
import com.example.shiina.core.remote.HttpResponse
import com.example.shiina.core.remote.PhoneTools
import com.example.shiina.core.remote.ProtocolEndpoint
import com.example.shiina.core.remote.RemoteTaskService
import com.example.shiina.core.remote.RemoteToolError
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * An MCP tool set: instructions, definitions and dispatch. [call]'s client is the name the other side
 * reported for this request (the modern protocol sends it every time; the old one only in the handshake,
 * hence null here).
 */
interface McpTools {
    val instructions: String
    fun definitions(): JsonArray
    fun has(name: String): Boolean
    suspend fun call(name: String, args: JsonObject, client: String?): McpToolOutput
}

/** One tool call's result: [text] is what the other side's model reads, [structured] is the same as data, and [image] is an extra (mime, base64) picture. */
class McpToolOutput(val structured: JsonObject?, val text: String = structured.toString(), val image: Pair<String, String>? = null)

/** No tools at all: protocol answers still work, there is simply nothing to call. */
internal object NoTools : McpTools {
    override val instructions = "Shiina on this phone cannot take messages right now. Ask the user to open Shiina on the phone."
    override fun definitions() = JsonArray(emptyList())
    override fun has(name: String) = false
    override suspend fun call(name: String, args: JsonObject, client: String?): McpToolOutput =
        throw RemoteToolError("Unknown tool: $name")
}

/**
 * Hangs MCP behind the computer-connection front door ([com.example.shiina.core.remote.RemoteEndpoints]):
 * one [McpRpc] is built per request. When the phone has a front desk ([desk]) the only tools are the three
 * of [McpDeskTools], and utterances go into a conversation. Without a front desk this build serves the wide
 * task tools ([McpTaskTools]) instead, so a connected AI still has something to work with.
 *
 * The old protocol reports the client name only in the handshake, so it is remembered per connection
 * ([HttpRequest.connection]) and reused by the calls that follow.
 */
object McpEndpoint : ProtocolEndpoint {
    override val path = McpRpc.PATH

    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()

    override fun rejected(status: Int, message: String, headers: Map<String, String>) =
        McpRpc.transportError(status, message, headers)

    override fun handle(
        req: HttpRequest, service: RemoteTaskService, phone: PhoneTools, desk: ExternalDesk?, serverVersion: String, onClient: (String?) -> Unit,
    ): HttpResponse {
        val tools: McpTools = desk?.let { McpDeskTools(it, req.accessClient, req.watch) { names[req.connection] } }
            ?: McpTaskTools(service, phone)
        return McpRpc(tools, serverVersion) { _, name ->
            if (name != null) {
                names[req.connection] = name
                if (names.size > 256) names.keys.firstOrNull()?.let(names::remove)
            }
            onClient(name)
        }.handle(req)
    }
}