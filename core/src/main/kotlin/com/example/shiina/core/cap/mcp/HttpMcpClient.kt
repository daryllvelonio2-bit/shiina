package com.example.shiina.core.cap.mcp

import com.example.shiina.core.net.awaitBody
import com.example.shiina.core.net.readBoundedBodyString
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Connecting to an external MCP server failed (network, HTTP, JSON-RPC, or protocol mismatch). Messages never contain tokens/headers. */
class McpClientException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Minimal Streamable HTTP client for external MCP servers (2025-03-26).
 *
 * [connect] completes initialize / notifications/initialized / tools/list, after which [tools] returns the startup catalog,
 * [call] sends only tools/call. The catalog is frozen at connect time, per the [McpEndpoint] contract.
 *
 * Delivered tools/call requests are never auto-retried (result unknown, avoid duplicate side effects); session loss (404) throws [McpSessionLostException],
 * and [ResilientMcpEndpoint] re-handshakes and resends. Network, non-2xx HTTP, and JSON-RPC errors all become
 * [McpResult.isError] or [McpClientException], never thrown outside the task loop.
 * Custom headers such as tokens live only in requests, never in logs.
 */
class HttpMcpEndpoint private constructor(
    override val serverId: String,
    private val url: HttpUrl,
    private val http: OkHttpClient,
    private val headers: suspend () -> Map<String, String>,
    private val protocolVersion: String,
    private val sessionId: String?,
    private val ids: AtomicLong,
    private val tools: List<McpToolDescriptor>,
    private val resources: List<McpResourceDescriptor>,
    private val prompts: List<McpPromptDescriptor>,
    private val timeoutSec: Int,
    val serverName: String?,
    override val instructions: String?,
    @Volatile private var lastHeaders: Map<String, String>,
) : McpRpcEndpoint {
    private val json = ShiinaJson.lenientKeys
    // MCP endpoints must not rely on redirects; redirects are forbidden so requests (including auth headers) cannot be carried to another host.
    // Read timeout follows the server's timeoutSec, not the shared client's, or slow tools fail early.
    private val client = http.newBuilder().readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val link = McpLinkState()

    override val alive: Boolean get() = link.alive
    override fun tools(): List<McpToolDescriptor> = tools
    override fun resources(): List<McpResourceDescriptor> = resources
    override fun prompts(): List<McpPromptDescriptor> = prompts

    /** Close the session (if the server gave a session id); ignore failures. */
    override fun close() {
        link.markLost(IOException("MCP connection closed"))
        val sid = sessionId ?: return
        runCatching {
            val request = Request.Builder().url(url).delete()
                .apply { lastHeaders.forEach { (k, v) -> header(k, v) } }
                .header("MCP-Session-Id", sid)
                .header("MCP-Protocol-Version", protocolVersion)
                .build()
            // Closing must not block the caller (settings page / task teardown); ignore failures.
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) = response.close()
            })
        }
    }

    override suspend fun rpc(method: String, params: JsonObject): JsonObject {
        link.ensureAlive()
        val id = ids.incrementAndGet()
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        val response = post(body.toString())
        // A 404 on a session-id request means the server dropped the session and never processed it; mark disconnected and let the layer above re-handshake and resend.
        if (response.code == 404 && sessionId != null) {
            link.markLost(IOException("MCP session expired"))
            throw McpSessionLostException("MCP session expired (HTTP 404) for $method")
        }
        if (response.code !in 200..299) throw McpClientException("MCP server returned HTTP ${response.code} for $method")
        val message = parseMessages(response.body).firstOrNull { it.matchesId(id) }
            ?: throw McpClientException("MCP server returned no response for $method")
        val error = message["error"]
        if (error != null) {
            val msg = (error as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: "JSON-RPC error"
            throw McpClientException("MCP server rejected $method: $msg")
        }
        return message["result"] as? JsonObject ?: throw McpClientException("MCP server returned no result for $method")
    }

    private suspend fun post(body: String): RawResponse {
        val builder = Request.Builder().url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", protocolVersion)
        sessionId?.let { builder.header("MCP-Session-Id", it) }
        // Fetch headers (including the OAuth token) fresh each time: long tasks expire tokens, and the host refreshes per existing logic.
        val current = headers().also { lastHeaders = it }
        current.forEach { (k, v) -> if (!k.equals("Content-Type", true) && !k.equals("Accept", true)) builder.header(k, v) }
        val request = builder.post(body.toRequestBody(JSON_MEDIA)).build()
        return client.newCall(request).awaitBody(timeoutSec) { response ->
            RawResponse(response.code, response.header("Mcp-Session-Id"), response.readBoundedBodyString())
        }
    }

    private fun sseMessages(body: String): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val data = StringBuilder()
        fun flush() {
            if (data.isNotEmpty()) {
                runCatching { json.parseToJsonElement(data.toString()) as? JsonObject }.getOrNull()?.let(out::add)
                data.clear()
            }
        }
        for (line in body.lineSequence()) {
            when {
                line.isBlank() -> flush()
                line.startsWith("data:") -> data.append(line.removePrefix("data:").trimStart())
            }
        }
        flush()
        return out
    }

    private fun parseMessages(body: String): List<JsonObject> {
        if (body.trimStart().startsWith("{")) {
            return listOfNotNull(runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull())
        }
        return sseMessages(body)
    }

    // Requests with a method come from the server; their ids are independent of ours. Messages with neither result nor error are not replies either.
    private fun JsonObject.matchesId(id: Long): Boolean =
        "method" !in this && ("result" in this || "error" in this) &&
            (this["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() == id

    companion object {
        const val PROTOCOL_VERSION = "2025-03-26"
        private const val MAX_TOOL_PAGES = 20
        private val json = ShiinaJson.lenientKeys

        /**
         * Connect and read the tool catalog. The returned endpoint is initialized; failures carry [McpClientException] in [Result.failure].
         * name/version in [clientInfo] are only for initialize, not authentication.
         */
        suspend fun connect(
            serverId: String,
            url: String,
            http: OkHttpClient = com.example.shiina.core.net.NetProxy.shared.client(),
            headers: Map<String, String> = emptyMap(),
            timeoutSec: Int = 60,
            clientName: String = "Shiina",
            clientVersion: String = "1",
            protocolVersion: String = PROTOCOL_VERSION,
            headerSource: (suspend () -> Map<String, String>)? = null,
        ): Result<HttpMcpEndpoint> = runCatching {
            val parsed = url.toHttpUrlOrNull() ?: throw McpClientException("invalid MCP server URL")
            require(timeoutSec in 1..600) { "timeoutSec must be 1..600" }
            // Fetch headers fresh per request; the handshake uses the current ones.
            val source: suspend () -> Map<String, String> = headerSource ?: { headers }
            @Suppress("NAME_SHADOWING") val headers = source()
            val ids = AtomicLong(0)
            val initId = ids.incrementAndGet()
            val initBody = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", initId)
                put("method", "initialize")
                putJsonObject("params") {
                    put("protocolVersion", protocolVersion)
                    putJsonObject("capabilities") {}
                    putJsonObject("clientInfo") {
                        put("name", clientName)
                        put("version", clientVersion)
                    }
                }
            }
            val init = postRaw(parsed, initBody.toString(), headers, timeoutSec, http)
            if (init.code !in 200..299) throw McpClientException("MCP initialize returned HTTP ${init.code}")
            val initMsg = parseMessages(init.body).firstOrNull { it.matchesId(initId) }
                ?: throw McpClientException("MCP initialize returned no response")
            val initError = initMsg["error"]
            if (initError != null) {
                val msg = (initError as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: "JSON-RPC error"
                throw McpClientException("MCP initialize rejected: $msg")
            }
            val initResult = initMsg["result"] as? JsonObject
                ?: throw McpClientException("MCP initialize returned no result")
            val negotiated = (initResult["protocolVersion"] as? JsonPrimitive)?.contentOrNull ?: protocolVersion
            val session = init.sessionId
            val serverInfo = initResult["serverInfo"] as? JsonObject
            val serverName = (serverInfo?.get("name") as? JsonPrimitive)?.contentOrNull
            val instructions = (initResult["instructions"] as? JsonPrimitive)?.contentOrNull

            val initialized = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
                putJsonObject("params") {}
            }
            runCatching { postRaw(parsed, initialized.toString(), headers, timeoutSec, http, session, negotiated) }
                .onFailure { if (it is CancellationException) throw it }

            val tools = mutableListOf<McpToolDescriptor>()
            var cursor: String? = null
            var pages = 0
            do {
                val requestId = ids.incrementAndGet()
                val listBody = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", requestId)
                    put("method", "tools/list")
                    putJsonObject("params") { cursor?.let { put("cursor", it) } }
                }
                val response = postRaw(parsed, listBody.toString(), headers, timeoutSec, http, session, negotiated)
                if (response.code !in 200..299) throw McpClientException("MCP tools/list returned HTTP ${response.code}")
                val message = parseMessages(response.body).firstOrNull { it.matchesId(requestId) }
                    ?: throw McpClientException("MCP tools/list returned no response")
                val error = message["error"]
                if (error != null) {
                    val msg = (error as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: "JSON-RPC error"
                    throw McpClientException("MCP tools/list rejected: $msg")
                }
                val result = message["result"] as? JsonObject ?: throw McpClientException("MCP tools/list returned no result")
                (result["tools"] as? JsonArray)?.forEach { element ->
                    (element as? JsonObject)?.let { tools += mcpToolDescriptor(it) }
                }
                cursor = (result["nextCursor"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                pages++
            } while (cursor != null && pages < MAX_TOOL_PAGES)

            // resources/prompts are optional: if the server claims support but errors, tools still work and the connection stands.
            val caps = initResult["capabilities"] as? JsonObject
            val resources = if (caps?.get("resources") is JsonObject) {
                try {
                    listResources(parsed, headers, timeoutSec, http, session, negotiated, ids)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            } else emptyList()
            val prompts = if (caps?.get("prompts") is JsonObject) {
                try {
                    listPrompts(parsed, headers, timeoutSec, http, session, negotiated, ids)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            } else emptyList()

            HttpMcpEndpoint(
                serverId = serverId,
                url = parsed,
                http = http,
                headers = source,
                protocolVersion = negotiated,
                sessionId = session,
                ids = ids,
                tools = tools,
                resources = resources,
                prompts = prompts,
                timeoutSec = timeoutSec,
                serverName = serverName,
                instructions = instructions,
                lastHeaders = headers,
            )
        }.onFailure { if (it is CancellationException) throw it }

        private fun JsonObject.matchesId(id: Long): Boolean =
            "method" !in this && ("result" in this || "error" in this) &&
                (this["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() == id

        private suspend fun listResources(
            url: HttpUrl,
            headers: Map<String, String>,
            timeoutSec: Int,
            http: OkHttpClient,
            session: String?,
            protocolVersion: String,
            ids: AtomicLong,
        ): List<McpResourceDescriptor> {
            val resources = mutableListOf<McpResourceDescriptor>()
            var cursor: String? = null
            var pages = 0
            do {
                val requestId = ids.incrementAndGet()
                val body = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", requestId)
                    put("method", "resources/list")
                    putJsonObject("params") { cursor?.let { put("cursor", it) } }
                }
                val response = postRaw(url, body.toString(), headers, timeoutSec, http, session, protocolVersion)
                if (response.code !in 200..299) throw McpClientException("MCP resources/list returned HTTP ${response.code}")
                val message = parseMessages(response.body).firstOrNull { it.matchesId(requestId) }
                    ?: throw McpClientException("MCP resources/list returned no response")
                message["error"]?.let {
                    throw McpClientException("MCP resources/list rejected: ${mcpErrorMessage(it)}")
                }
                val result = message["result"] as? JsonObject
                    ?: throw McpClientException("MCP resources/list returned no result")
                (result["resources"] as? JsonArray)?.forEach { element ->
                    (element as? JsonObject)?.let { resources += mcpResourceDescriptor(it) }
                }
                cursor = (result["nextCursor"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                pages++
            } while (cursor != null && pages < MAX_TOOL_PAGES)
            return resources
        }

        private suspend fun listPrompts(
            url: HttpUrl,
            headers: Map<String, String>,
            timeoutSec: Int,
            http: OkHttpClient,
            session: String?,
            protocolVersion: String,
            ids: AtomicLong,
        ): List<McpPromptDescriptor> {
            val prompts = mutableListOf<McpPromptDescriptor>()
            var cursor: String? = null
            var pages = 0
            do {
                val requestId = ids.incrementAndGet()
                val body = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", requestId)
                    put("method", "prompts/list")
                    putJsonObject("params") { cursor?.let { put("cursor", it) } }
                }
                val response = postRaw(url, body.toString(), headers, timeoutSec, http, session, protocolVersion)
                if (response.code !in 200..299) throw McpClientException("MCP prompts/list returned HTTP ${response.code}")
                val message = parseMessages(response.body).firstOrNull { it.matchesId(requestId) }
                    ?: throw McpClientException("MCP prompts/list returned no response")
                message["error"]?.let {
                    throw McpClientException("MCP prompts/list rejected: ${mcpErrorMessage(it)}")
                }
                val result = message["result"] as? JsonObject
                    ?: throw McpClientException("MCP prompts/list returned no result")
                (result["prompts"] as? JsonArray)?.forEach { element ->
                    (element as? JsonObject)?.let { prompts += mcpPromptDescriptor(it) }
                }
                cursor = (result["nextCursor"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                pages++
            } while (cursor != null && pages < MAX_TOOL_PAGES)
            return prompts
        }

        private fun parseMessages(body: String): List<JsonObject> {
            if (body.trimStart().startsWith("{")) {
                return listOfNotNull(runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull())
            }
            val out = mutableListOf<JsonObject>()
            val data = StringBuilder()
            fun flush() {
                if (data.isNotEmpty()) {
                    runCatching { json.parseToJsonElement(data.toString()) as? JsonObject }.getOrNull()?.let(out::add)
                    data.clear()
                }
            }
            for (line in body.lineSequence()) {
                when {
                    line.isBlank() -> flush()
                    line.startsWith("data:") -> data.append(line.removePrefix("data:").trimStart())
                }
            }
            flush()
            return out
        }

        private suspend fun postRaw(
            url: HttpUrl,
            body: String,
            headers: Map<String, String>,
            timeoutSec: Int,
            http: OkHttpClient,
            session: String? = null,
            protocolVersion: String? = null,
        ): RawResponse {
            val builder = Request.Builder().url(url)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
            if (protocolVersion != null) builder.header("MCP-Protocol-Version", protocolVersion)
            if (session != null) builder.header("MCP-Session-Id", session)
            headers.forEach { (k, v) -> if (!k.equals("Content-Type", true) && !k.equals("Accept", true)) builder.header(k, v) }
            val request = builder.post(body.toRequestBody(JSON_MEDIA)).build()
            val client = http.newBuilder().callTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
                .readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
                .followRedirects(false).followSslRedirects(false).build()
            return client.newCall(request).awaitBody(timeoutSec) { response ->
                RawResponse(response.code, response.header("Mcp-Session-Id"), response.readBoundedBodyString())
            }
        }

        private data class RawResponse(val code: Int, val sessionId: String?, val body: String)
    }
}

private val JSON_MEDIA = "application/json".toMediaType()

/** Wraps an OkHttp async call as a cancellable suspend; cancelling cancels the underlying call. */
internal suspend fun Call.await(timeoutSec: Int): Response = suspendCancellableCoroutine { continuation ->
    timeout()?.timeout(timeoutSec.toLong(), TimeUnit.SECONDS)
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) continuation.resume(response) else response.close()
        }
    })
}

/** Long-lived SSE connections cannot have a whole-call timeout (it would cut the stream later); wait only for response headers, later timeouts are protocol-controlled. */
internal suspend fun Call.awaitStream(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) continuation.resume(response) else response.close()
        }
    })
}
