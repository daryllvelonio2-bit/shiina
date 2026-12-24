package com.example.shiina.core.cap.slack

import com.example.shiina.core.run.ChannelMarkup
import com.example.shiina.core.run.ChannelText
import com.example.shiina.core.ShiinaJson
import com.example.shiina.core.net.readBoundedErrorString
import com.example.shiina.core.net.readBoundedString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException

@Serializable
data class SlackBotIdentity(
    val url: String = "",
    val team: String = "",
    val user: String = "",
    @SerialName("team_id") val teamId: String = "",
    @SerialName("user_id") val userId: String = "",
    @SerialName("bot_id") val botId: String? = null,
)

@Serializable
data class SlackFile(
    val id: String = "",
    val name: String = "image.png",
    val mimetype: String = "",
    val size: Long = 0L,
    @SerialName("url_private_download") val urlPrivateDownload: String? = null,
    @SerialName("url_private") val urlPrivate: String? = null,
) {
    fun isImage(): Boolean {
        val ct = mimetype.lowercase()
        if (ct.startsWith("image/")) return true
        val lower = name.lowercase()
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") || lower.endsWith(".gif")
    }
}

@Serializable
data class SlackMessage(
    val eventId: String,
    val channelId: String,
    val channelType: String,
    val userId: String,
    val teamId: String = "",
    val text: String = "",
    val ts: String = "",
    val threadTs: String? = null,
    val files: List<SlackFile> = emptyList(),
)

/** Event type for channel @bot mentions; converted [SlackMessage.channelType] also records it, distinct from DMs ("im"). */
const val SLACK_MENTION = "app_mention"

/**
 * Convert one DM message (Socket event or conversations.history entry) into [SlackMessage]:
 * accept only plain and file-bearing messages, rejecting bot-sent and edit/delete subtypes. Both sources share one rule set.
 */
internal fun slackImMessageOf(json: Json, event: JsonObject, channelId: String, eventId: String?, teamId: String): SlackMessage? =
    slackMessageOf(json, event, channelId, eventId, teamId)

/** [slackImMessageOf] rules with swappable event type and recorded conversation type (channel @bot events: see [SLACK_MENTION]). */
internal fun slackMessageOf(
    json: Json, event: JsonObject, channelId: String, eventId: String?, teamId: String,
    type: String = "message", channelType: String = "im",
): SlackMessage? {
    if (event["type"]?.jsonPrimitive?.contentOrNull != type) return null
    val subtype = event["subtype"]?.jsonPrimitive?.contentOrNull
    if (subtype != null && subtype != "file_share") return null
    if (event["bot_id"]?.jsonPrimitive?.contentOrNull != null) return null
    val userId = event["user"]?.jsonPrimitive?.contentOrNull ?: return null
    val ts = event["ts"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val files = (event["files"] as? JsonArray)?.mapNotNull {
        runCatching { json.decodeFromJsonElement(SlackFile.serializer(), it) }.getOrNull()
    }.orEmpty()
    return SlackMessage(
        eventId = eventId ?: event["client_msg_id"]?.jsonPrimitive?.contentOrNull ?: "$channelId:$ts",
        channelId = channelId,
        channelType = channelType,
        userId = userId,
        teamId = teamId,
        text = event["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        ts = ts,
        threadTs = event["thread_ts"]?.jsonPrimitive?.contentOrNull,
        files = files,
    )
}

/** Compare Slack ts values ("seconds.microseconds") numerically. */
fun slackTsAfter(ts: String, other: String): Boolean =
    (ts.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO) > (other.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO)

class SlackApiException(
    val errorCode: String,
    override val message: String,
) : IOException(message), com.example.shiina.core.run.ChannelRejection

class SlackAuthException(
    val errorCode: String,
    message: String,
) : IOException(message), com.example.shiina.core.run.ChannelRejection

class SlackSocketDisabledException(message: String) : IOException(message)

/** Slack Web API. [http] is built by the caller per proxy settings (see SlackRuntime); no client is built here. */
class SlackApi(
    private val http: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    private val json = ShiinaJson.lenientKeysNoDefaults
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val formMedia = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private val octetMedia = "application/octet-stream".toMediaType()

    suspend fun authTest(rawBotToken: String): SlackBotIdentity = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val raw = postJson("$baseUrl/auth.test", token, "{}")
        json.decodeFromString(SlackBotIdentity.serializer(), raw)
    }

    suspend fun openSocketConnection(rawAppToken: String): String = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawAppToken)
        val raw = postJson("$baseUrl/apps.connections.open", token, "{}")
        val obj = json.parseToJsonElement(raw) as JsonObject
        obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("Slack apps.connections.open returned no WebSocket URL")
    }

    suspend fun postMessage(
        rawBotToken: String,
        channelId: String,
        text: String,
        threadTs: String? = null,
        /** IMP-182: Block Kit blocks (approval buttons), null = plain text only. */
        blocks: JsonElement? = null,
    ): String? = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val chunks = ChannelText.prepare(text, ChannelMarkup.SlackMrkdwn, MAX_MESSAGE_CHARS).ifEmpty { listOf(" ") }
        var firstTs: String? = null
        chunks.forEachIndexed { idx, chunk ->
            val payload = buildJsonObject {
                put("channel", channelId)
                put("text", chunk)
                // When split, every part threads into the same thread, so later parts never land at channel top level.
                if (!threadTs.isNullOrBlank()) {
                    put("thread_ts", threadTs)
                }
                // IMP-182: buttons on the first chunk only.
                if (idx == 0 && blocks != null) put("blocks", blocks)
            }.toString()
            val raw = postJson("$baseUrl/chat.postMessage", token, payload)
            if (idx == 0) {
                firstTs = runCatching {
                    (json.parseToJsonElement(raw) as? JsonObject)?.get("ts")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                }.getOrNull()
            }
        }
        firstTs
    }

    /**
     * DM [channelId] messages after [oldestTs] (exclusive), oldest first. Messages missed while offline are recovered with it.
     * The endpoint gives at most [limit], newest first; with `has_more`, page backward using this page's oldest ts as `latest`
     * (boundaries are exclusive), until nothing remains. Fetch all first, then hand over oldest-first so the task follows the user's send order.
     */
    suspend fun historyAfter(rawBotToken: String, channelId: String, oldestTs: String, limit: Int = 100): List<SlackMessage> =
        withContext(Dispatchers.IO) {
            val token = sanitizeToken(rawBotToken)
            val collected = mutableListOf<SlackMessage>()
            var latest: String? = null
            while (true) {
                val body = json.parseToJsonElement(
                    executeSlackCall(
                        Request.Builder()
                            .url(buildString {
                                append("$baseUrl/conversations.history?channel=${urlEncode(channelId)}&oldest=${urlEncode(oldestTs)}&limit=$limit")
                                latest?.let { append("&latest=${urlEncode(it)}") }
                            })
                            .header("Authorization", "Bearer $token")
                            .get()
                            .build(),
                    ),
                ) as? JsonObject ?: break
                val messages = body["messages"] as? JsonArray
                if (messages != null) {
                    collected += messages.mapNotNull { (it as? JsonObject)?.let { e -> slackImMessageOf(json, e, channelId, eventId = null, teamId = "") } }
                }
                // No more pages, or no usable boundary ts on this page: stop here.
                val oldest = messages?.mapNotNull { (it as? JsonObject)?.get("ts")?.jsonPrimitive?.contentOrNull }
                    ?.minWithOrNull(compareBy<String> { it.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO })
                if (body["has_more"]?.jsonPrimitive?.booleanOrNull != true || oldest == null) break
                val previous = latest
                latest = oldest
                // The boundary must move backward; if it does not, stop so the loop cannot spin forever.
                if (previous != null && !slackTsAfter(previous, oldest)) break
            }
            collected.filter { slackTsAfter(it.ts, oldestTs) }.sortedBy { it.ts.toBigDecimalOrNull() }
        }

    suspend fun deleteMessage(rawBotToken: String, channelId: String, ts: String): Unit = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val payload = buildJsonObject {
            put("channel", channelId)
            put("ts", ts)
        }.toString()
        postJson("$baseUrl/chat.delete", token, payload)
    }

    suspend fun uploadImage(
        rawBotToken: String,
        channelId: String,
        bytes: ByteArray,
        fileName: String,
        caption: String = "",
        /** When set, post into this thread (same value as text thread_ts). */
        threadTs: String? = null,
    ) = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val safeName = fileName.ifBlank { "image.jpg" }
        val formBody = "filename=${urlEncode(safeName)}&length=${bytes.size}"
        val req1 = Request.Builder()
            .url("$baseUrl/files.getUploadURLExternal")
            .header("Authorization", "Bearer $token")
            .post(formBody.toRequestBody(formMedia))
            .build()
        val res1 = json.parseToJsonElement(executeSlackCall(req1)) as JsonObject
        val uploadUrl = res1["upload_url"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("Missing upload_url from Slack")
        val fileId = res1["file_id"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("Missing file_id from Slack")

        val req2 = Request.Builder()
            .url(uploadUrl)
            .post(bytes.toRequestBody(octetMedia))
            .build()
        http.newCall(req2).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Slack binary upload failed (${r.code})")
        }

        val completePayload = buildJsonObject {
            put("files", buildJsonArray {
                add(buildJsonObject {
                    put("id", fileId)
                    put("title", safeName)
                })
            })
            put("channel_id", channelId)
            if (!threadTs.isNullOrBlank()) put("thread_ts", threadTs)
            if (caption.isNotBlank()) put("initial_comment", ChannelText.format(caption, ChannelMarkup.SlackMrkdwn).take(MAX_MESSAGE_CHARS))
        }.toString()
        postJson("$baseUrl/files.completeUploadExternal", token, completePayload)
    }

    suspend fun downloadPrivateFile(
        rawBotToken: String,
        url: String,
        maxBytes: Long = MAX_DOWNLOAD_BYTES,
    ): ByteArray = withContext(Dispatchers.IO) {
        val token = sanitizeToken(rawBotToken)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Slack file download failed (${res.code})")
            val body = res.body ?: throw IOException("Empty Slack file body")
            val len = body.contentLength()
            if (len > maxBytes) throw IOException("Slack file exceeds limit ($len > $maxBytes)")
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Slack file exceeds limit ($total > $maxBytes)")
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        }
    }

    private suspend fun postJson(url: String, token: String, payload: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        return executeSlackCall(req)
    }

    private suspend fun executeSlackCall(req: Request): String {
        for (attempt in 0..1) {
            try {
                http.newCall(req).execute().use { res ->
                    if (res.code == 429 && attempt == 0) {
                        val waitSec = res.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 15L) ?: 2L
                        delay(waitSec * 1000L)
                        return@use
                    }
                    if (res.code == 401) throw SlackAuthException("invalid_auth", "Slack HTTP 401")
                    // IMP-014: capped reads — success JSON at 4 MB, error bodies at 64 KB; never an unbounded body.string().
                    val raw = if (res.isSuccessful) res.body.readBoundedString().orEmpty() else res.body.readBoundedErrorString()
                    if (!res.isSuccessful) throw IOException("Slack HTTP ${res.code}: ${raw.take(200)}")
                    val obj = json.parseToJsonElement(raw) as? JsonObject
                        ?: throw IOException("Invalid Slack JSON response")
                    val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
                    if (!ok) {
                        val err = obj["error"]?.jsonPrimitive?.contentOrNull ?: "unknown_error"
                        if (err in AUTH_ERRORS) throw SlackAuthException(err, "Slack auth error: $err")
                        throw SlackApiException(err, "Slack API error: $err")
                    }
                    return raw
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
        throw IOException("Slack request exhausted retries")
    }

    private fun urlEncode(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    companion object {
        const val DEFAULT_BASE_URL = "https://slack.com/api"
        const val APPS_PORTAL_URL = "https://api.slack.com/apps"
        const val MAX_MESSAGE_CHARS = 3900
        const val MAX_DOWNLOAD_BYTES = 20L * 1024L * 1024L
        /** Token refused, revoked, or expired, or the account/workspace disabled: retrying cannot help; rebind. */
        val AUTH_ERRORS = setOf(
            "invalid_auth", "not_authed", "token_revoked", "token_expired", "account_inactive",
            "team_disabled",
        )

        fun sanitizeToken(raw: String): String {
            val trimmed = raw.trim().trim('"', '\'')
            return if (trimmed.startsWith("Bearer ", ignoreCase = true)) trimmed.substring(7).trim() else trimmed
        }

        fun isValidBotTokenFormat(raw: String): Boolean {
            val clean = sanitizeToken(raw)
            return clean.startsWith("xoxb-") && clean.length >= 20 && clean.none { it.isWhitespace() }
        }

        fun isValidAppTokenFormat(raw: String): Boolean {
            val clean = sanitizeToken(raw)
            return clean.startsWith("xapp-") && clean.length >= 20 && clean.none { it.isWhitespace() }
        }

        fun dmDeepLink(teamId: String, botUserId: String): String =
            if (teamId.isNotBlank()) "https://slack.com/app_redirect?channel=${botUserId.trim()}&team=${teamId.trim()}"
            else "https://slack.com/app_redirect?channel=${botUserId.trim()}"

        fun appManifestJson(): String = """
            {
              "display_information": {
                "name": "Shiina"
              },
              "features": {
                "app_home": {
                  "home_tab_enabled": false,
                  "messages_tab_enabled": true,
                  "messages_tab_read_only_enabled": false
                },
                "bot_user": {
                  "display_name": "Shiina",
                  "always_online": true
                }
              },
              "oauth_config": {
                "scopes": {
                  "bot": [
                    "app_mentions:read",
                    "chat:write",
                    "im:history",
                    "files:read",
                    "files:write"
                  ]
                }
              },
              "settings": {
                "event_subscriptions": {
                  "bot_events": [
                    "app_mention",
                    "message.im"
                  ]
                },
                "interactivity": {
                  "is_enabled": true
                },
                "org_deploy_enabled": false,
                "socket_mode_enabled": true,
                "token_rotation_enabled": false
              }
            }
        """.trimIndent()
    }
}
