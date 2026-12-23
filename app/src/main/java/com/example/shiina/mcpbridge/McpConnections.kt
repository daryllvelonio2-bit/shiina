package com.example.shiina.mcpbridge

import android.content.Context
import com.example.shiina.core.cap.mcp.HttpMcpEndpoint
import com.example.shiina.core.cap.mcp.LegacySseMcpEndpoint
import com.example.shiina.core.cap.mcp.McpConnection
import com.example.shiina.core.cap.mcp.McpResultStore
import com.example.shiina.core.cap.mcp.McpRpcEndpoint
import com.example.shiina.core.cap.mcp.ResilientMcpEndpoint
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.diagnostics.DiagLog
import com.example.shiina.files.AndroidFdSys
import com.example.shiina.files.SandboxWorkspaceDirs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * P122: app-side MCP connections for one run — every enabled server in
 * [McpServerStore] is connected once at run start (initialize + tools/list,
 * via the same core endpoints [McpProbe] uses), wrapped in core's
 * [ResilientMcpEndpoint] (reconnect-once on session loss, never auto-resend
 * a delivered call), and handed to `toolDispatcher(mcpServers = ...)` as
 * [McpConnection]s. Core's McpCapability then exposes each server's tools
 * as `mcp_<serverId>__<tool>`, plus synthetic `resource_read` / `prompt_get`
 * tools when the server lists resources/prompts — failure mapping
 * (isError result text) lives in core, so a dead server degrades to error
 * results instead of breaking the run.
 *
 * Failure contract (Shiina connectionsFor parity): a server that cannot
 * connect within [CONNECT_TIMEOUT_MS] is skipped and named in
 * [McpRunConnections.failures] (server id → reason); other servers and the
 * run itself proceed. Headers: the configured header values plus the
 * sealed OAuth bearer token when no Authorization header is set — the
 * exact merge [McpProbe] does, re-resolved on every (re)connect through
 * `headerSource` so a refreshed token is picked up.
 *
 * Lifecycle: the caller owns the returned [McpRunConnections] and must
 * [close][McpRunConnections.close] it when the run ends (success, failure
 * or cancellation) — endpoints are Closeable and ChatLoopRunner closes
 * them in its terminal/cancel paths.
 */
object McpConnections {

    /** Per-server connect budget at run start; a slower server is skipped, not waited on. */
    const val CONNECT_TIMEOUT_MS = 15_000L

    private const val CLIENT_NAME = "Shiina"
    private const val CLIENT_VERSION = "1"

    data class McpRunConnections(
        val connections: List<McpConnection>,
        /** serverId → why it could not connect this run; empty when all connected. */
        val failures: Map<String, String>,
        private val closeables: List<Closeable>,
    ) : Closeable {
        override fun close() {
            closeables.forEach { runCatching { it.close() } }
        }
    }

    /**
     * Connects every enabled server. [conversationId] scopes the result
     * store (long results + binary attachments land in that conversation's
     * workspace `mcp-results/`). Runs on the caller's dispatcher — call
     * off the main thread.
     */
    suspend fun connectEnabled(
        context: Context,
        conversationId: String,
    ): McpRunConnections {
        val appContext = context.applicationContext
        val servers = McpServerStore.load(appContext).filter { it.enabled }
        if (servers.isEmpty()) {
            return McpRunConnections(emptyList(), emptyMap(), emptyList())
        }
        val store = ConversationMcpResultStore(appContext, conversationId)
        // IMP-033: connect enabled servers concurrently (one slow server no
        // longer serializes startup behind its full 15s budget). Results are
        // collected in config order so connection/failure ordering is stable.
        val outcomes = coroutineScope {
            servers.map { server ->
                async {
                    val connected = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                        connectOne(appContext, server)
                    }
                    server to connected
                }
            }.awaitAll()
        }
        val connections = mutableListOf<McpConnection>()
        val closeables = mutableListOf<Closeable>()
        val failures = linkedMapOf<String, String>()
        for ((server, connected) in outcomes) {
            if (connected == null) {
                failures[server.id] = "timed out after ${CONNECT_TIMEOUT_MS / 1000}s connecting to ${server.endpoint}"
                DiagLog.record("mcp_connect_failed", "${server.id} timeout")
                continue
            }
            connected.fold(
                onSuccess = { endpoint ->
                    closeables += endpoint
                    connections += McpConnection(
                        endpoint = endpoint,
                        resultStore = store,
                        displayName = server.name.ifBlank { server.id },
                    )
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    val reason = e.message ?: e.javaClass.simpleName
                    failures[server.id] = reason
                    DiagLog.record("mcp_connect_failed", "${server.id} $reason".take(200))
                },
            )
        }
        return McpRunConnections(connections, failures, closeables)
    }

    /** One server: connect, then wrap resilient (reconnect re-runs the same connect). */
    private suspend fun connectOne(
        context: Context,
        server: McpServerConfig,
    ): Result<ResilientMcpEndpoint> {
        val first = connectRaw(context, server).getOrElse { return Result.failure(it) }
        return Result.success(
            ResilientMcpEndpoint(first) {
                connectRaw(context, server).getOrElse { e -> throw e }
            },
        )
    }

    private suspend fun connectRaw(
        context: Context,
        server: McpServerConfig,
    ): Result<McpRpcEndpoint> {
        val endpointUrl = server.endpoint.trim()
        if (endpointUrl.isBlank()) {
            return Result.failure(IllegalStateException("No endpoint configured for MCP server ${server.id}"))
        }
        // Re-resolved per (re)connect: config may have changed, OAuth token may be fresh.
        fun headers(): Map<String, String> {
            val current = McpServerStore.load(context).firstOrNull { it.id == server.id } ?: server
            return buildMap<String, String> {
                putAll(current.headerValues)
                val token = current.oauthAccessToken?.takeIf { it.isNotBlank() }
                if (token != null && keys.none { it.equals("Authorization", ignoreCase = true) }) {
                    put("Authorization", "Bearer $token")
                }
            }
        }
        val http = NetProxy.shared.base().newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            // IMP-033: SSE streams are long-lived; the previous 20s callTimeout
            // killed every streaming session. No call/read timeout here (the
            // connect timeout above and the stream's own timeoutSec still bound
            // the handshake); the HTTP (non-SSE) transport's per-call timeoutSec
            // governs each request instead.
            .callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        return if (server.transport == "sse") {
            LegacySseMcpEndpoint.connect(
                serverId = server.id,
                url = endpointUrl,
                http = http,
                headers = headers(),
                timeoutSec = 20,
                clientName = CLIENT_NAME,
                clientVersion = CLIENT_VERSION,
                headerSource = { headers() },
            ).map { it as McpRpcEndpoint }
        } else {
            HttpMcpEndpoint.connect(
                serverId = server.id,
                url = endpointUrl,
                http = http,
                headers = headers(),
                timeoutSec = 20,
                clientName = CLIENT_NAME,
                clientVersion = CLIENT_VERSION,
                headerSource = { headers() },
            ).map { it as McpRpcEndpoint }
        }
    }
}

/**
 * Long MCP tool results and binary attachments (images/audio/files) are
 * written into the current conversation's workspace under `mcp-results/`
 * through core's gated file writer ([AndroidFdSys] gate — the same gate
 * SandboxPortImpl uses), and core puts the returned `/workspace/...` path
 * in the tool result so the model can read it back with file tools.
 * Server/tool names in file names keep only `[A-Za-z0-9_]` (max 40 chars).
 */
class ConversationMcpResultStore(
    context: Context,
    private val conversationId: String,
) : McpResultStore {

    private val appContext = context.applicationContext

    override fun save(serverId: String, toolName: String, content: String): String =
        write(serverId, toolName, "txt", content.toByteArray(Charsets.UTF_8))

    override fun saveBytes(
        serverId: String,
        toolName: String,
        bytes: ByteArray,
        mimeType: String,
    ): String = write(serverId, toolName, extension(mimeType), bytes)

    private fun write(serverId: String, toolName: String, ext: String, bytes: ByteArray): String {
        val root = SandboxWorkspaceDirs.dirFor(appContext, conversationId)
        val server = serverId.replace(Regex("[^A-Za-z0-9_]"), "_").take(40)
        val tool = toolName.replace(Regex("[^A-Za-z0-9_]"), "_").take(40)
        val rel = "mcp-results/$server-$tool-${UUID.randomUUID()}.$ext"
        AndroidFdSys.gate.createNew(root, rel).use { it.write(bytes) }
        return "${SandboxPaths.WORKSPACE}/$rel"
    }

    companion object {
        private val EXTENSIONS = mapOf(
            "image/png" to "png", "image/jpeg" to "jpg", "image/webp" to "webp",
            "image/gif" to "gif", "image/svg+xml" to "svg", "image/bmp" to "bmp",
            "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/wav" to "wav",
            "audio/ogg" to "ogg", "audio/x-wav" to "wav", "audio/aac" to "aac",
            "audio/flac" to "flac", "application/pdf" to "pdf",
            "application/zip" to "zip", "application/json" to "json",
            "text/plain" to "txt", "text/csv" to "csv", "text/html" to "html",
        )

        /** Extension for a result attachment's mime type; unknown types land as `.bin`. */
        fun extension(mimeType: String): String =
            EXTENSIONS[mimeType.substringBefore(';').trim().lowercase()] ?: "bin"
    }
}
