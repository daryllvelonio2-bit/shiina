package com.example.shiina.mcpbridge

import com.example.shiina.core.cap.mcp.HttpMcpEndpoint
import com.example.shiina.core.cap.mcp.LegacySseMcpEndpoint
import com.example.shiina.core.net.NetProxy
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * P200 probe verdict. [detail] is the core error/result text verbatim — the UI
 * shows it as-is and persists it as `lastProbeResult`. No success is synthesized:
 * [ok] is true only when a real core connect() (initialize + tools/list
 * handshake) returned success.
 */
data class McpProbeOutcome(val ok: Boolean, val detail: String, val toolCount: Int? = null)

/**
 * Real MCP probe using core clients app-side.
 *
 * Constructibility verdict (evidence, grep 2026-12-15): `HttpMcpClient.kt` and
 * `LegacySseMcpClient.kt` in `:core` import only okhttp3, kotlinx-coroutines,
 * kotlinx-serialization and `java.*` — zero `android.*` imports — so both
 * `HttpMcpEndpoint.connect(...)` and `LegacySseMcpEndpoint.connect(...)` are
 * callable from `:app` with plain JVM code. OkHttp is already an app dependency
 * (app/build.gradle.kts), so no new Gradle dependency is needed.
 *
 * The probe runs the full connect: initialize handshake, notifications/
 * initialized, then tools/list. That is stronger than reachability-only, and
 * the label in the UI says which transport/handshake actually ran.
 */
object McpProbe {
    private const val TIMEOUT_SEC = 20

    suspend fun probe(server: McpServerConfig): McpProbeOutcome {
        val endpoint = server.endpoint.trim()
        if (endpoint.isBlank()) return McpProbeOutcome(false, "No endpoint configured.")
        // Sealed OAuth token joins the handshake as a Bearer header when the
        // user has not already supplied an Authorization header by hand.
        val headers = buildMap<String, String> {
            putAll(server.headerValues)
            val token = server.oauthAccessToken?.takeIf { it.isNotBlank() }
            if (token != null && keys.none { it.equals("Authorization", ignoreCase = true) }) {
                put("Authorization", "Bearer $token")
            }
        }
        val http = NetProxy.shared.base().newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            // IMP-033: no whole-call/read timeout on the shared base client — a
            // 20s callTimeout killed long-lived LegacySseMcpEndpoint streams
            // mid-handshake. Core bounds each SSE/HTTP request with its own
            // timeoutSec (awaitStream/postRaw/awaitBody), and this probe
            // closes the endpoint right after tools/list, so 0 cannot hang it.
            .callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        return when (server.transport) {
            "sse" -> runCatching {
                val result = LegacySseMcpEndpoint.connect(
                    serverId = server.id,
                    url = endpoint,
                    http = http,
                    headers = headers,
                    timeoutSec = TIMEOUT_SEC,
                    clientName = "Shiina",
                    clientVersion = "1",
                )
                result.fold(
                    onSuccess = { ep ->
                        val n = ep.tools().size
                        val name = ep.serverName
                        runCatching { ep.close() }
                        McpProbeOutcome(
                            ok = true,
                            detail = if (name.isNullOrBlank()) {
                                "Legacy SSE handshake OK: initialize + tools/list succeeded ($n tools)."
                            } else {
                                "Legacy SSE handshake OK: initialize + tools/list succeeded ($n tools). Server: $name."
                            },
                            toolCount = n,
                        )
                    },
                    onFailure = { e -> McpProbeOutcome(false, e.message ?: e.toString()) },
                )
            }.getOrElse { e -> if (e is CancellationException) throw e; McpProbeOutcome(false, e.message ?: e.toString()) }

            else -> runCatching {
                val result = HttpMcpEndpoint.connect(
                    serverId = server.id,
                    url = endpoint,
                    http = http,
                    headers = headers,
                    timeoutSec = TIMEOUT_SEC,
                    clientName = "Shiina",
                    clientVersion = "1",
                )
                result.fold(
                    onSuccess = { ep ->
                        val n = ep.tools().size
                        val name = ep.serverName
                        runCatching { ep.close() }
                        McpProbeOutcome(
                            ok = true,
                            detail = if (name.isNullOrBlank()) {
                                "Streamable HTTP handshake OK: initialize + tools/list succeeded ($n tools)."
                            } else {
                                "Streamable HTTP handshake OK: initialize + tools/list succeeded ($n tools). Server: $name."
                            },
                            toolCount = n,
                        )
                    },
                    onFailure = { e -> McpProbeOutcome(false, e.message ?: e.toString()) },
                )
            }.getOrElse { e -> if (e is CancellationException) throw e; McpProbeOutcome(false, e.message ?: e.toString()) }
        }
    }
}
