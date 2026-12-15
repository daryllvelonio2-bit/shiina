package com.example.shiina.mcpbridge

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * P200–P203: one persisted MCP server the user typed in (or built from a preset).
 *
 * [transport] is "http" (streamable HTTP) or "sse" (legacy HTTP+SSE) — the two
 * remote transports core can actually connect app-side (see [McpProbe]).
 * Stdio presets exist in core `McpPreset`, but there is no Android stdio process
 * runner in `:app`, so this page never offers stdio.
 *
 * Secrets never touch disk in plain text: [headerValues] and [oauthAccessToken]
 * are sealed with the existing AndroidKeyStore cipher ([KeystoreKeyCipher] +
 * core [SecretEnvelope], the same pair ProviderStore uses). Only the header
 * *names* are stored as plain keys so the list can show "Authorization: ••••".
 * A header value that cannot be sealed aborts the whole save (fail-closed,
 * exactly like ProviderStore.writeDocument) instead of writing plaintext.
 */
data class McpServerConfig(
    val id: String,
    val name: String,
    val transport: String = "http",
    val endpoint: String,
    /** Header name → value, decrypted in memory only. Never serialized plain. */
    val headerValues: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val lastProbeAtMs: Long? = null,
    val lastProbeResult: String? = null,
    /** Sealed-at-rest OAuth access token ref (core McpOAuthTokens shape, see store). */
    val oauthAccessToken: String? = null,
    val oauthExpiresAtMs: Long? = null,
)

/** filesDir/mcp/servers.json — org.json only, header values + OAuth token sealed. */
object McpServerStore {
    private const val DIR = "mcp"
    private const val FILE = "servers.json"

    private fun cipher(): KeyCipher = KeystoreKeyCipher()

    fun file(context: Context): File = File(File(context.filesDir, DIR), FILE)

    fun load(context: Context): List<McpServerConfig> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        val raw = runCatching { f.readText() }.getOrNull() ?: return emptyList()
        return fromJson(raw, cipher())
    }

    /** Upsert by id. Returns false (writing nothing) when a secret cannot be sealed. */
    fun saveAll(context: Context, servers: List<McpServerConfig>): Boolean {
        val c = cipher()
        val root = JSONObject()
        val arr = JSONArray()
        for (s in servers) {
            val sealedHeaders = JSONObject()
            for ((k, v) in s.headerValues) {
                val sealed = runCatching { SecretEnvelope.sealText(c, v) }.getOrNull() ?: return false
                sealedHeaders.put(k, sealed)
            }
            val sealedToken = s.oauthAccessToken?.takeIf { it.isNotBlank() }?.let { plain ->
                runCatching { SecretEnvelope.sealText(c, plain) }.getOrNull() ?: return false
            }
            val o = JSONObject()
                .put("id", s.id)
                .put("name", s.name)
                .put("transport", s.transport)
                .put("endpoint", s.endpoint)
                .put("enabled", s.enabled)
                .put("headersSealed", sealedHeaders)
            s.lastProbeAtMs?.let { o.put("lastProbeAtMs", it) }
            s.lastProbeResult?.let { o.put("lastProbeResult", it) }
            sealedToken?.let { o.put("oauthAccessTokenSealed", it) }
            s.oauthExpiresAtMs?.let { o.put("oauthExpiresAtMs", it) }
            arr.put(o)
        }
        root.put("servers", arr)
        return runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "$FILE.tmp")
            tmp.writeText(root.toString())
            // Same-volume replace; fall back to direct write if rename is refused.
            if (!tmp.renameTo(f)) f.writeText(root.toString())
            true
        }.getOrDefault(false)
    }

    fun upsert(context: Context, server: McpServerConfig): Boolean =
        saveAll(context, load(context).filterNot { it.id == server.id } + server)

    fun delete(context: Context, id: String): Boolean =
        saveAll(context, load(context).filterNot { it.id == id })

    fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean =
        saveAll(context, load(context).map { if (it.id == id) it.copy(enabled = enabled) else it })

    /** Records a real probe outcome verbatim; header/token secrets round-trip sealed. */
    fun recordProbe(context: Context, id: String, atMs: Long, result: String): Boolean =
        saveAll(
            context,
            load(context).map {
                if (it.id == id) it.copy(lastProbeAtMs = atMs, lastProbeResult = result) else it
            },
        )

    fun newId(): String = UUID.randomUUID().toString()

    // ---- Pure-ish codec (cipher injected for tests). Malformed entries skipped. ----

    fun fromJson(raw: String, cipher: KeyCipher): List<McpServerConfig> = runCatching {
        val arr = JSONObject(raw).optJSONArray("servers") ?: return emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val name = o.optString("name")
                val endpoint = o.optString("endpoint")
                if (id.isBlank() || endpoint.isBlank()) continue
                val headers = linkedMapOf<String, String>()
                val sealedObj = o.optJSONObject("headersSealed")
                if (sealedObj != null) {
                    val keys = sealedObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val sealed = sealedObj.optString(k)
                        // Unopenable (key lost / tampered) reads as absent — never plaintext fallback.
                        val plain = runCatching { SecretEnvelope.openText(cipher, sealed) }.getOrNull()
                        if (plain != null) headers[k] = plain
                    }
                }
                val tokenSealed = o.optString("oauthAccessTokenSealed").takeIf { it.isNotBlank() }
                val token = tokenSealed?.let {
                    runCatching { SecretEnvelope.openText(cipher, it) }.getOrNull()
                }
                add(
                    McpServerConfig(
                        id = id,
                        name = name.ifBlank { endpoint },
                        transport = o.optString("transport", "http").ifBlank { "http" },
                        endpoint = endpoint,
                        headerValues = headers,
                        enabled = o.optBoolean("enabled", true),
                        lastProbeAtMs = if (o.has("lastProbeAtMs")) o.optLong("lastProbeAtMs") else null,
                        lastProbeResult = o.optString("lastProbeResult").takeIf { it.isNotBlank() },
                        oauthAccessToken = token,
                        oauthExpiresAtMs = if (o.has("oauthExpiresAtMs")) o.optLong("oauthExpiresAtMs") else null,
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())
}
