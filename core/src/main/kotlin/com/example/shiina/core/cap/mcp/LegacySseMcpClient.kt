package com.example.shiina.core.cap.mcp

import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Legacy MCP transport (HTTP+SSE, 2024-11-05): first GET an SSE stream; the server sends an `endpoint` event with the POST address;
 * JSON-RPC requests then POST there, and responses return over the SSE stream.
 *
 * Used only when the user explicitly picks legacy, or the server supports only legacy. Like [HttpMcpEndpoint]: the catalog freezes at connect,
 * delivered `tools/call` requests are not auto-retried, and closing cancels the SSE connection and fails in-flight calls.
 * Once the SSE stream drops, mark disconnected ([McpLinkState]); later requests throw [McpSessionLostException] at once for [ResilientMcpEndpoint] to reconnect.
 */
class LegacySseMcpEndpoint private constructor(
    override val serverId: String,
    private val pending: ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>,
    private val ids: AtomicLong,
    private val timeoutSec: Int,
    private val sseCall: Call,
    private val scope: CoroutineScope,
    private val link: McpLinkState,
    private val tools: List<McpToolDescriptor>,
    private val resources: List<McpResourceDescriptor>,
    private val prompts: List<McpPromptDescriptor>,
    private val post: suspend (String) -> Response,
    val serverName: String?,
    override val instructions: String?,
) : McpRpcEndpoint {

    override val alive: Boolean get() = link.alive
    override fun tools(): List<McpToolDescriptor> = tools
    override fun resources(): List<McpResourceDescriptor> = resources
    override fun prompts(): List<McpPromptDescriptor> = prompts

    override suspend fun rpc(method: String, params: JsonObject): JsonObject {
        val id = ids.incrementAndGet()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        try {
            // Stream already down: do not send, the reply will never come and waiting only burns the timeout.
            link.ensureAlive()
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                putJsonObject("params") { params.forEach { (k, v) -> put(k, v) } }
            }
            post(body.toString()).use { response ->
                if (response.code !in 200..299) throw McpClientException("MCP server returned HTTP ${response.code} for $method")
            }
            val message = withTimeoutOrNull(timeoutSec * 1000L) { deferred.await() }
                ?: throw McpClientException("MCP server did not answer $method in time")
            message["error"]?.let { throw McpClientException("MCP server rejected $method: ${mcpErrorMessage(it)}") }
            return message["result"] as? JsonObject ?: throw McpClientException("MCP server returned no result for $method")
        } finally {
            pending.remove(id)
        }
    }

    override fun close() {
        val error = IOException("MCP SSE connection closed")
        link.markLost(error)
        scope.cancel()
        sseCall.cancel()
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
    }

    companion object {
        const val PROTOCOL_VERSION = "2024-11-05"
        const val MAX_SSE_LINE_BYTES = 4L * 1024 * 1024
        const val MAX_SSE_DATA_BYTES = 4 * 1024 * 1024
        private val JSON_MEDIA = "application/json".toMediaType()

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
        ): Result<LegacySseMcpEndpoint> = runCatching {
            val parsed = url.toHttpUrlOrNull() ?: throw McpClientException("invalid MCP server URL")
            require(timeoutSec in 1..600) { "timeoutSec must be 1..600" }
            // Fetch headers (including the OAuth token) fresh per POST; the SSE stream is used once at setup.
            val source: suspend () -> Map<String, String> = headerSource ?: { headers }
            val streamHeaders = source()
            val client = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
            val request = Request.Builder().url(parsed)
                .header("Accept", "text/event-stream")
                .apply { streamHeaders.forEach { (k, v) -> if (!k.equals("Accept", true)) header(k, v) } }
                .get().build()
            // The SSE stream stays open until close(); idle time is no read timeout, request timeouts are governed by timeoutSec.
            // With no read timeout, waiting for response headers is bounded by timeoutSec, so a silent server cannot hang us forever.
            val sseCall = client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build().newCall(request)
            val response = withTimeoutOrNull(timeoutSec * 1000L) { sseCall.awaitStream() }
                ?: throw McpClientException("legacy MCP SSE did not respond in time")
            if (response.code !in 200..299) {
                response.close()
                throw McpClientException("legacy MCP SSE returned HTTP ${response.code}")
            }
            val body = response.body ?: throw McpClientException("legacy MCP SSE returned no body")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
            val endpointUrl = CompletableDeferred<HttpUrl>()
            val link = McpLinkState()
            val reader = scope.launch { readEvents(parsed, body, endpointUrl, pending, link) }
            try {
                val postUrl = withTimeoutOrNull(minOf(timeoutSec * 1000L, 15_000L)) { endpointUrl.await() }
                    ?: throw McpClientException("legacy MCP SSE did not provide an endpoint")
                val ids = AtomicLong(0)
                suspend fun postRaw(text: String): Response {
                    val builder = Request.Builder().url(postUrl)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                    source().forEach { (k, v) -> if (!k.equals("Content-Type", true) && !k.equals("Accept", true)) builder.header(k, v) }
                    return client.newBuilder().callTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
                        .readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS).build()
                        .newCall(builder.post(text.toRequestBody(JSON_MEDIA)).build()).await(timeoutSec)
                }
                suspend fun request(method: String, params: JsonObject): JsonObject {
                    val id = ids.incrementAndGet()
                    val deferred = CompletableDeferred<JsonObject>()
                    pending[id] = deferred
                    try {
                        link.ensureAlive()
                        val text = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put("method", method)
                            putJsonObject("params") { params.forEach { (k, v) -> put(k, v) } }
                        }.toString()
                        postRaw(text).use { r ->
                            if (r.code !in 200..299) throw McpClientException("MCP server returned HTTP ${r.code} for $method")
                        }
                        val message = withTimeoutOrNull(timeoutSec * 1000L) { deferred.await() }
                            ?: throw McpClientException("MCP server did not answer $method in time")
                        message["error"]?.let { throw McpClientException("MCP server rejected $method: ${mcpErrorMessage(it)}") }
                        return message["result"] as? JsonObject
                            ?: throw McpClientException("MCP server returned no result for $method")
                    } finally {
                        pending.remove(id)
                    }
                }
                suspend fun notify(method: String) {
                    val text = buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("method", method)
                        putJsonObject("params") {}
                    }.toString()
                    // IMP-015: consume/close via use{} so the connection
                    // returns to the pool instead of leaking unread.
                    postRaw(text).use { r ->
                        if (r.code !in 200..299) throw McpClientException("MCP server returned HTTP ${r.code} for $method")
                    }
                }

                val handshake = mcpHandshake(
                    requestedProtocol = protocolVersion,
                    clientName = clientName,
                    clientVersion = clientVersion,
                    request = { method, params -> request(method, params) },
                    notify = { method -> notify(method) },
                )

                LegacySseMcpEndpoint(
                    serverId = serverId,
                    pending = pending,
                    ids = ids,
                    timeoutSec = timeoutSec,
                    sseCall = sseCall,
                    scope = scope,
                    link = link,
                    tools = handshake.tools,
                    resources = handshake.resources,
                    prompts = handshake.prompts,
                    post = ::postRaw,
                    serverName = handshake.serverName,
                    instructions = handshake.instructions,
                )
            } catch (e: Throwable) {
                reader.cancel()
                scope.cancel()
                sseCall.cancel()
                body.close()
                throw e
            }
        }

        private suspend fun readEvents(
            base: HttpUrl,
            body: ResponseBody,
            endpointUrl: CompletableDeferred<HttpUrl>,
            pending: ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>,
            link: McpLinkState,
        ) {
            val json = ShiinaJson.lenientKeys
            val source = body.source()
            var event = ""
            val data = StringBuilder()
            fun dispatch() {
                val name = event.ifEmpty { "message" }
                val payload = data.toString()
                event = ""
                data.clear()
                if (payload.isEmpty()) return
                when (name) {
                    "endpoint" -> resolveEndpoint(base, payload)?.let { endpointUrl.complete(it) }
                    "message" -> {
                        val message = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return
                        // Requests with a method come from the server; their id may equal a request we await. Messages with neither result nor error are not replies.
                        if ("method" in message || ("result" !in message && "error" !in message)) return
                        val id = (message["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return
                        pending.remove(id)?.complete(message)
                    }
                }
            }
            try {
                while (true) {
                    val line = readBoundedLine(source, MAX_SSE_LINE_BYTES) ?: break
                    when {
                        line.isEmpty() -> dispatch()
                        line.startsWith(":") -> Unit
                        line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            val payload = line.removePrefix("data:").trimStart()
                            if (data.length + payload.length + 1 > MAX_SSE_DATA_BYTES) {
                                throw IOException("MCP SSE event too large")
                            }
                            if (data.isNotEmpty()) data.append('\n')
                            data.append(payload)
                        }
                    }
                }
                throw IOException("MCP SSE stream ended")
            } catch (e: Throwable) {
                // Mark disconnected first, then fail suspended requests, so later requests never hang waiting.
                link.markLost(e)
                endpointUrl.completeExceptionally(e)
                pending.values.forEach { it.completeExceptionally(e) }
                pending.clear()
                if (e is CancellationException) throw e
            } finally {
                body.close()
            }
        }

        /** The endpoint event may give an absolute or relative address; scheme changes, userinfo, and host changes are refused. */
        private fun resolveEndpoint(base: HttpUrl, payload: String): HttpUrl? {
            val url = base.resolve(payload.trim()) ?: return null
            if (url.scheme != "http" && url.scheme != "https") return null
            if (base.isHttps && !url.isHttps) return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            if (url.host != base.host) return null
            return url
        }

        /** Read one line without buffering past [maxBytes]; an over-long line ends the stream instead of being buffered whole. */
        private fun readBoundedLine(source: okio.BufferedSource, maxBytes: Long): String? {
            val buffer = okio.Buffer()
            var total = 0L
            while (true) {
                val index = source.indexOf(10.toByte())
                if (index >= 0L) {
                    if (total + index > maxBytes) throw IOException("MCP SSE line too large")
                    source.read(buffer, index)
                    source.readByte()
                    return buffer.readUtf8().removeSuffix("\r")
                }
                val available = source.buffer().size
                if (available == 0L) {
                    if (total == 0L) return null
                    return buffer.readUtf8()
                }
                if (total + available > maxBytes + 1) throw IOException("MCP SSE line too large")
                total += source.read(buffer, available)
                if (buffer.size > maxBytes + 1) throw IOException("MCP SSE line too large")
            }
        }
    }
}
