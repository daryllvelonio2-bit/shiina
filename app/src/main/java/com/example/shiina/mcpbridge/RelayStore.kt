package com.example.shiina.mcpbridge

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * P205: relay/companion config persisted at filesDir/mcp/relay.json.
 *
 * Shape mirrors core `RelayPairing(gateway, deviceToken)` (RelayGateway.kt):
 * gateway origin URL + device name + the pair token. The token is a secret,
 * so only its sealed form ([SecretEnvelope] text via the existing AndroidKeyStore
 * [KeystoreKeyCipher]) is written; a token that cannot be sealed aborts the
 * save rather than writing plaintext (fail-closed, same rule as ProviderStore).
 */
data class RelayConfig(
    val gatewayUrl: String = "",
    val deviceName: String = "",
    /** Pair/device token, decrypted in memory only. */
    val pairToken: String? = null,
    val lastProbeAtMs: Long? = null,
    val lastProbeResult: String? = null,
)

object RelayStore {
    private const val FILE = "relay.json"

    private fun cipher(): KeyCipher = KeystoreKeyCipher()

    fun file(context: Context): File = File(File(context.filesDir, "mcp"), FILE)

    fun load(context: Context): RelayConfig {
        val f = file(context)
        if (!f.isFile) return RelayConfig()
        val raw = runCatching { f.readText() }.getOrNull() ?: return RelayConfig()
        return runCatching {
            val o = JSONObject(raw)
            val sealed = o.optString("pairTokenSealed").takeIf { it.isNotBlank() }
            val token = sealed?.let {
                runCatching { SecretEnvelope.openText(cipher(), it) }.getOrNull()
            }
            RelayConfig(
                gatewayUrl = o.optString("gatewayUrl"),
                deviceName = o.optString("deviceName"),
                pairToken = token,
                lastProbeAtMs = if (o.has("lastProbeAtMs")) o.optLong("lastProbeAtMs") else null,
                lastProbeResult = o.optString("lastProbeResult").takeIf { it.isNotBlank() },
            )
        }.getOrDefault(RelayConfig())
    }

    /** Returns false (writing nothing) when the token cannot be sealed. */
    fun save(context: Context, config: RelayConfig): Boolean {
        val sealed = config.pairToken?.takeIf { it.isNotBlank() }?.let { plain ->
            runCatching { SecretEnvelope.sealText(cipher(), plain) }.getOrNull() ?: return false
        }
        val o = JSONObject()
            .put("gatewayUrl", config.gatewayUrl)
            .put("deviceName", config.deviceName)
        sealed?.let { o.put("pairTokenSealed", it) }
        config.lastProbeAtMs?.let { o.put("lastProbeAtMs", it) }
        config.lastProbeResult?.let { o.put("lastProbeResult", it) }
        return runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            f.writeText(o.toString())
            true
        }.getOrDefault(false)
    }

    fun recordProbe(context: Context, atMs: Long, result: String): Boolean {
        val current = load(context)
        return save(context, current.copy(lastProbeAtMs = atMs, lastProbeResult = result))
    }
}

/**
 * Real reachability probe: HTTP GET on the gateway origin via plain
 * [HttpURLConnection] (no new dependency). Returns the HTTP code or the real
 * error verbatim. This is reachability only — it never claims pairing,
 * because pairing needs `RelayGateway.pair(code)` (core) with a pairing code
 * from the gateway UI, which is host wiring, not faked here.
 */
object RelayProbe {
    fun probe(gatewayUrl: String): String {
        val raw = gatewayUrl.trim()
        if (raw.isBlank()) return "No gateway URL configured."
        val url = try {
            URL(raw)
        } catch (e: Exception) {
            return "Invalid gateway URL: ${e.message ?: raw}"
        }
        if (url.protocol != "http" && url.protocol != "https") {
            return "Gateway URL must be http:// or https://."
        }
        return try {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            conn.disconnect()
            "GET $raw -> HTTP $code (${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())})"
        } catch (e: Exception) {
            "GET $raw failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
