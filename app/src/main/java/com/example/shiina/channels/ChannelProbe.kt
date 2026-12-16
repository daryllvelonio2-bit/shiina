package com.example.shiina.channels

import com.example.shiina.core.cap.discord.DiscordApi
import com.example.shiina.core.cap.slack.SlackApi
import com.example.shiina.core.cap.telegram.TelegramApi
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * Real HTTPS reachability probes and test-message sends for the channel
 * editors (P194–P199), using plain [HttpURLConnection] only — no new network
 * client, no new Gradle dependency.
 *
 * Honesty contract: a probe reports reachability + HTTP code (and, where the
 * vendor's own API returns a machine-readable auth verdict in the body, that
 * verdict — Telegram `ok:false`/`error_code`, Slack `ok:false`/`error`).
 * It NEVER claims "connected" or "authenticated" beyond what the response
 * proves: HTTP 401 (Discord/Slack) or a vendor auth error is reported as
 * "token rejected". Every result is persisted with a timestamp by the caller.
 *
 * Endpoints are the vendor's own API bases from the core cap classes:
 * - Telegram `TelegramApi` base `https://api.telegram.org`, `GET /bot<token>/getMe`
 *   (same path `TelegramApi.getMe` uses).
 * - Discord `DiscordApi.DEFAULT_BASE_URL` (`https://discord.com/api/v10`),
 *   `GET /users/@me` with `Authorization: Bot <token>` (same as
 *   `DiscordApi.getCurrentUser`).
 * - Slack `SlackApi.DEFAULT_BASE_URL` (`https://slack.com/api`),
 *   `POST /auth.test` with `Authorization: Bearer <token>` (same as
 *   `SlackApi.authTest`).
 * - WeChat `WechatApi` base `https://ilinkai.weixin.qq.com`,
 *   `GET /ilink/bot/get_bot_qrcode?bot_type=3` — the same unauthenticated
 *   start-login endpoint `WechatApi.startLogin` calls. It proves the ilink
 *   host answers; it does not validate a stored token (WeChat tokens come
 *   from the QR link flow, `WechatQrStatus.account()`), and the result says
 *   so.
 *
 * Send-test-message: the core cap classes are OkHttp-based
 * (`TelegramApi(OkHttpClient)`, `DiscordApi(OkHttpClient)`,
 * `SlackApi(OkHttpClient)`, `WechatApi(OkHttpClient, channelVersion)`) and
 * this package may not construct a new network client beyond
 * HttpURLConnection. The three JSON-shaped sends below therefore mirror the
 * exact vendor calls those classes make (same URLs, headers and JSON bodies
 * as `TelegramApi.sendMessage`, `DiscordApi.sendMessage`,
 * `SlackApi.postMessage`) over HttpURLConnection, and report only the HTTP
 * result. WeChat `sendText` needs a `channelVersion` string and a live
 * `contextToken` from an incoming message — both exist app-side now
 * (`WechatRuntimeState.channelVersion` / its per-peer context tokens), but
 * this stateless probe has no `Context` to read them from, so the WeChat
 * send-test button stays omitted here and real sends go through the bound
 * gateway adapter instead.
 *
 * Call off the main thread. Timeouts are short (8s connect / 8s read).
 */
object ChannelProbe {

    private const val TIMEOUT_MS = 8_000
    private const val TEST_MESSAGE = "Shiina channel test — this confirms the channel above can receive from Shiina."

    data class ProbeResult(val atMs: Long, val line: String)

    // ------------------------------------------------------------------ probe

    fun probe(config: ChannelConfig, tokenOverride: String? = null): ProbeResult {
        val token = (tokenOverride ?: config.token).trim()
        val now = System.currentTimeMillis()
        return try {
            when (config.id) {
                ChannelCatalog.TELEGRAM -> probeTelegram(token)
                ChannelCatalog.DISCORD -> probeDiscord(token)
                ChannelCatalog.SLACK -> probeSlack(token)
                ChannelCatalog.WECHAT -> probeWechat()
                else -> "Unknown channel."
            }.let { ProbeResult(now, it) }
        } catch (e: IOException) {
            ProbeResult(now, "Could not reach the ${config.label} API: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            ProbeResult(now, "Probe failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun probeTelegram(token: String): String {
        if (token.isBlank()) return "No token saved — nothing to test."
        if (!TelegramApi.isValidTokenFormat(token)) {
            return "Token format does not look like a Telegram bot token. Reachability was not tested with it."
        }
        val clean = TelegramApi.sanitizeToken(token)
        val (code, body) = httpGet("${ChannelCatalog.TELEGRAM_BASE}/bot$clean/getMe", emptyMap())
        return describe(code, body, "Telegram") { c, b ->
            when {
                c == 401 || c == 404 -> "token rejected (HTTP $c)"
                c in 200..299 -> {
                    val ok = runCatching { JSONObject(b).optBoolean("ok", false) }.getOrDefault(false)
                    if (ok) "Reachable (HTTP $c); Telegram answered ok:true for getMe. This proves the token was accepted just now — it does not keep a gateway connected."
                    else "Reachable (HTTP $c) but Telegram did not answer ok:true."
                }
                else -> null
            }
        }
    }

    private fun probeDiscord(token: String): String {
        if (token.isBlank()) return "No token saved — nothing to test."
        val clean = DiscordApi.sanitizeToken(token)
        val (code, _) = httpGet(
            "${DiscordApi.DEFAULT_BASE_URL}/users/@me",
            mapOf("Authorization" to "Bot $clean"),
        )
        return describe(code, "", "Discord") { c, _ ->
            when {
                c == 401 -> "token rejected (HTTP 401)"
                c in 200..299 -> "Reachable (HTTP $c); Discord accepted the bot token for /users/@me just now. This proves the token was accepted just now — it does not keep a gateway connected."
                else -> null
            }
        }
    }

    private fun probeSlack(token: String): String {
        if (token.isBlank()) return "No token saved — nothing to test."
        val clean = SlackApi.sanitizeToken(token)
        val (code, body) = httpPostJson(
            "${SlackApi.DEFAULT_BASE_URL}/auth.test",
            mapOf("Authorization" to "Bearer $clean"),
            "{}",
        )
        val err = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
        val ok = runCatching { JSONObject(body).optBoolean("ok", false) }.getOrDefault(false)
        return describe(code, body, "Slack") { c, _ ->
            when {
                c == 401 || err in SlackApi.AUTH_ERRORS -> "token rejected (HTTP $c${if (err.isNotBlank()) ", error: $err" else ""})"
                c in 200..299 && ok -> "Reachable (HTTP $c); Slack answered ok:true for auth.test just now. This proves the token was accepted just now — it does not keep a gateway connected."
                c in 200..299 -> "Reachable (HTTP $c) but Slack did not answer ok:true${if (err.isNotBlank()) " (error: $err)" else ""}."
                else -> null
            }
        }
    }

    private fun probeWechat(): String {
        // Same unauthenticated endpoint WechatApi.startLogin uses; proves host reachability only.
        val (code, _) = httpPostJson(
            "${ChannelCatalog.WECHAT_BASE}/ilink/bot/get_bot_qrcode?bot_type=3",
            mapOf(
                "iLink-App-Id" to "bot",
                "iLink-App-ClientVersion" to "00000001",
            ),
            "",
        )
        return describe(code, "", "WeChat ilink") { c, _ ->
            when {
                c in 200..299 -> "Reachable (HTTP $c); the WeChat ilink host answered. This proves reachability only — a WeChat token is issued by the QR link flow and is not validated by this probe."
                else -> null
            }
        }
    }

    // ------------------------------------------------------------------- send

    /** True when this channel has a real send path callable with HttpURLConnection-grade code. */
    fun canSendTest(config: ChannelConfig): Boolean =
        config.id != ChannelCatalog.WECHAT && config.ownerChatId.isNotBlank() &&
            (config.token.isNotBlank() || config.hasToken)

    fun sendTestMessage(config: ChannelConfig): ProbeResult {
        val now = System.currentTimeMillis()
        if (config.id == ChannelCatalog.WECHAT) {
            return ProbeResult(now, wechatSendUnavailableLine())
        }
        if (!config.connectEnabled) return ProbeResult(now, "Connect is off for ${config.label} — the test message was not sent.")
        if (config.token.isBlank()) return ProbeResult(now, "No token saved — nothing was sent.")
        if (config.ownerChatId.isBlank()) return ProbeResult(now, "No owner chat set — nothing was sent.")
        return try {
            val line = when (config.id) {
                ChannelCatalog.TELEGRAM -> sendTelegram(config)
                ChannelCatalog.DISCORD -> sendDiscord(config)
                ChannelCatalog.SLACK -> sendSlack(config)
                else -> "Unknown channel."
            }
            ProbeResult(now, line)
        } catch (e: IOException) {
            ProbeResult(now, "Could not reach the ${config.label} API to send: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            ProbeResult(now, "Send failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Why there is no WeChat send-test button (also in the UI note). */
    fun wechatSendUnavailableLine(): String =
        "WeChat test sends need a channelVersion and a live contextToken from an incoming WeChat message (see WechatApi.sendText); both live in the bound gateway runtime, which this stateless probe cannot read, so no test message was sent from here."

    // ------------------------------------------------------------- owner push

    /**
     * Outcome of one owner-channel push (P120, core `ChannelOwnerPort`):
     * [accepted] mirrors the vendor's verdict only — HTTP 2xx with the
     * vendor's own `ok:true` where it has one (Telegram/Slack). A 2xx
     * without `ok:true` is NOT accepted; it lands in [uncertain] so the
     * caller reports honestly and never auto-resends.
     */
    data class OwnerPushOutcome(
        val accepted: Boolean,
        val uncertain: Boolean = false,
        val line: String,
        val atMs: Long,
    )

    /**
     * Sends [text] (arbitrary owner-push body, not the test message) to
     * [config]'s bound owner chat over the same HttpURLConnection paths the
     * test sends use. WeChat has no send path (see [wechatSendUnavailableLine]).
     * Call off the main thread. Never throws for vendor/IO failures.
     */
    fun sendToOwner(config: ChannelConfig, text: String): OwnerPushOutcome {
        val now = System.currentTimeMillis()
        if (config.id == ChannelCatalog.WECHAT) {
            return OwnerPushOutcome(false, false, wechatSendUnavailableLine(), now)
        }
        if (!config.connectEnabled) {
            return OwnerPushOutcome(false, false, "Connect is off for ${config.label} — nothing was sent.", now)
        }
        if (config.token.isBlank()) {
            return OwnerPushOutcome(false, false, "No token saved for ${config.label} — nothing was sent.", now)
        }
        if (config.ownerChatId.isBlank()) {
            return OwnerPushOutcome(false, false, "No owner chat set for ${config.label} — nothing was sent.", now)
        }
        return try {
            when (config.id) {
                ChannelCatalog.TELEGRAM -> ownerTelegram(config, text, now)
                ChannelCatalog.DISCORD -> ownerDiscord(config, text, now)
                ChannelCatalog.SLACK -> ownerSlack(config, text, now)
                else -> OwnerPushOutcome(false, false, "Unknown channel ${config.id} — nothing was sent.", now)
            }
        } catch (e: IOException) {
            OwnerPushOutcome(false, true, "Could not reach the ${config.label} API to send: ${e.message ?: e.javaClass.simpleName}. Delivery is uncertain — it was not resent.", now)
        } catch (e: Exception) {
            OwnerPushOutcome(false, false, "Send failed: ${e.message ?: e.javaClass.simpleName}", now)
        }
    }

    private fun ownerTelegram(config: ChannelConfig, text: String, now: Long): OwnerPushOutcome {
        val chatId = config.ownerChatId.trim().toLongOrNull()
            ?: return OwnerPushOutcome(false, false, "Owner chat id is not a numeric Telegram chat id — nothing was sent.", now)
        val clean = TelegramApi.sanitizeToken(config.token)
        val payload = JSONObject().put("chat_id", chatId).put("text", text).toString()
        val (code, body) = httpPostJson("${ChannelCatalog.TELEGRAM_BASE}/bot$clean/sendMessage", emptyMap(), payload)
        val ok = runCatching { JSONObject(body).optBoolean("ok", false) }.getOrDefault(false)
        val desc = runCatching { JSONObject(body).optString("description") }.getOrDefault("")
        return when {
            code == 401 || code == 404 -> OwnerPushOutcome(false, false, "Telegram rejected the token (HTTP $code) — nothing was delivered.", now)
            code in 200..299 && ok -> OwnerPushOutcome(true, false, "Telegram accepted the message for chat $chatId (HTTP $code). Acceptance is not proof the owner has read it.", now)
            code in 200..299 -> OwnerPushOutcome(false, true, "Telegram answered HTTP $code without ok:true${if (desc.isNotBlank()) ": $desc" else ""}. Delivery is uncertain — it was not resent.", now)
            else -> OwnerPushOutcome(false, false, "Telegram refused the send (HTTP $code)${if (desc.isNotBlank()) ": $desc" else ""}.", now)
        }
    }

    private fun ownerDiscord(config: ChannelConfig, text: String, now: Long): OwnerPushOutcome {
        val channelId = URLEncoder.encode(config.ownerChatId.trim(), "UTF-8")
        val clean = DiscordApi.sanitizeToken(config.token)
        val payload = JSONObject().put("content", text).toString()
        val (code, _) = httpPostJson(
            "${DiscordApi.DEFAULT_BASE_URL}/channels/$channelId/messages",
            mapOf("Authorization" to "Bot $clean"),
            payload,
        )
        return when {
            code == 401 -> OwnerPushOutcome(false, false, "Discord rejected the token (HTTP 401) — nothing was delivered.", now)
            code in 200..299 -> OwnerPushOutcome(true, false, "Discord accepted the message in channel ${config.ownerChatId.trim()} (HTTP $code). Acceptance is not proof the owner has read it.", now)
            else -> OwnerPushOutcome(false, false, "Discord refused the send (HTTP $code).", now)
        }
    }

    private fun ownerSlack(config: ChannelConfig, text: String, now: Long): OwnerPushOutcome {
        val clean = SlackApi.sanitizeToken(config.token)
        val payload = JSONObject()
            .put("channel", config.ownerChatId.trim())
            .put("text", text)
            .toString()
        val (code, body) = httpPostJson(
            "${SlackApi.DEFAULT_BASE_URL}/chat.postMessage",
            mapOf("Authorization" to "Bearer $clean"),
            payload,
        )
        val ok = runCatching { JSONObject(body).optBoolean("ok", false) }.getOrDefault(false)
        val err = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
        return when {
            code == 401 || err in SlackApi.AUTH_ERRORS -> OwnerPushOutcome(false, false, "Slack rejected the token (HTTP $code${if (err.isNotBlank()) ", error: $err" else ""}) — nothing was delivered.", now)
            code in 200..299 && ok -> OwnerPushOutcome(true, false, "Slack accepted the message for ${config.ownerChatId.trim()} (HTTP $code). Acceptance is not proof the owner has read it.", now)
            code in 200..299 -> OwnerPushOutcome(false, true, "Slack answered HTTP $code without ok:true${if (err.isNotBlank()) " (error: $err)" else ""}. Delivery is uncertain — it was not resent.", now)
            else -> OwnerPushOutcome(false, false, "Slack refused the send (HTTP $code)${if (err.isNotBlank()) ": $err" else ""}.", now)
        }
    }

    private fun sendTelegram(config: ChannelConfig): String =
        sendTelegram(config, TEST_MESSAGE)

    private fun sendTelegram(config: ChannelConfig, text: String): String {
        val chatId = config.ownerChatId.trim().toLongOrNull()
            ?: return "Owner chat id is not a numeric Telegram chat id — nothing was sent."
        val clean = TelegramApi.sanitizeToken(config.token)
        val payload = JSONObject().put("chat_id", chatId).put("text", text).toString()
        val (code, body) = httpPostJson("${ChannelCatalog.TELEGRAM_BASE}/bot$clean/sendMessage", emptyMap(), payload)
        val ok = runCatching { JSONObject(body).optBoolean("ok", false) }.getOrDefault(false)
        val desc = runCatching { JSONObject(body).optString("description") }.getOrDefault("")
        return when {
            code == 401 || code == 404 -> "token rejected (HTTP $code) — nothing was delivered."
            code in 200..299 && ok -> "Telegram accepted the test message (HTTP $code) for chat $chatId. Acceptance is not proof the owner has read it."
            code in 200..299 -> "Telegram answered HTTP $code without ok:true${if (desc.isNotBlank()) ": $desc" else ""}."
            else -> "Telegram refused the send (HTTP $code)${if (desc.isNotBlank()) ": $desc" else ""}."
        }
    }

    private fun sendDiscord(config: ChannelConfig): String =
        sendDiscord(config, TEST_MESSAGE)

    private fun sendDiscord(config: ChannelConfig, text: String): String {
        val channelId = URLEncoder.encode(config.ownerChatId.trim(), "UTF-8")
        val clean = DiscordApi.sanitizeToken(config.token)
        val payload = JSONObject().put("content", text).toString()
        val (code, _) = httpPostJson(
            "${DiscordApi.DEFAULT_BASE_URL}/channels/$channelId/messages",
            mapOf("Authorization" to "Bot $clean"),
            payload,
        )
        return when {
            code == 401 -> "token rejected (HTTP 401) — nothing was delivered."
            code in 200..299 -> "Discord accepted the test message (HTTP $code) in channel ${config.ownerChatId.trim()}. Acceptance is not proof the owner has read it."
            else -> "Discord refused the send (HTTP $code)."
        }
    }

    private fun sendSlack(config: ChannelConfig): String =
        sendSlack(config, TEST_MESSAGE)

    private fun sendSlack(config: ChannelConfig, text: String): String {
        val clean = SlackApi.sanitizeToken(config.token)
        val payload = JSONObject()
            .put("channel", config.ownerChatId.trim())
            .put("text", text)
            .toString()
        val (code, body) = httpPostJson(
            "${SlackApi.DEFAULT_BASE_URL}/chat.postMessage",
            mapOf("Authorization" to "Bearer $clean"),
            payload,
        )
        val ok = runCatching { JSONObject(body).optBoolean("ok", false) }.getOrDefault(false)
        val err = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
        return when {
            code == 401 || err in SlackApi.AUTH_ERRORS -> "token rejected (HTTP $code${if (err.isNotBlank()) ", error: $err" else ""}) — nothing was delivered."
            code in 200..299 && ok -> "Slack accepted the test message (HTTP $code) for ${config.ownerChatId.trim()}. Acceptance is not proof the owner has read it."
            code in 200..299 -> "Slack answered HTTP $code without ok:true${if (err.isNotBlank()) " (error: $err)" else ""}."
            else -> "Slack refused the send (HTTP $code)${if (err.isNotBlank()) ": $err" else ""}."
        }
    }

    // ------------------------------------------------------------------- http

    private fun describe(code: Int, body: String, vendor: String, specialized: (Int, String) -> String?): String =
        specialized(code, body) ?: when {
            code in 200..299 -> "Reachable (HTTP $code) from $vendor. Reachability only."
            code in 300..399 -> "Responded with a redirect (HTTP $code) from $vendor."
            code in 400..499 -> "Reachable, but $vendor refused this request (HTTP $code)."
            code >= 500 -> "Reachable, but $vendor errored (HTTP $code)."
            else -> "Unexpected response (HTTP $code) from $vendor."
        }

    private fun open(url: String, method: String, headers: Map<String, String>): HttpURLConnection {
        val conn = (URL(url).openConnection() as? HttpURLConnection)
            ?: throw IOException("Not an HTTP endpoint: $url")
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.instanceFollowRedirects = false
        conn.requestMethod = method
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        return conn
    }

    private fun readBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        if (stream == null) return ""
        return stream.use { it.readBytes().toString(Charsets.UTF_8).take(4_096) }
    }

    private fun httpGet(url: String, headers: Map<String, String>): Pair<Int, String> {
        val conn = open(url, "GET", headers)
        try {
            conn.connect()
            val code = conn.responseCode
            return code to readBody(conn, code)
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(url: String, headers: Map<String, String>, payload: String): Pair<Int, String> {
        val conn = open(url, "POST", headers + ("Content-Type" to "application/json; charset=utf-8"))
        try {
            conn.doOutput = true
            if (payload.isNotEmpty()) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
            }
            conn.connect()
            val code = conn.responseCode
            return code to readBody(conn, code)
        } finally {
            conn.disconnect()
        }
    }

    /** Stable per-attempt client id for any future WeChat-style dedup host wiring. */
    fun newClientId(): String = "shiina-test-" + UUID.randomUUID().toString()
}
