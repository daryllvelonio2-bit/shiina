package com.example.shiina.core.cap.telegram

import com.example.shiina.core.run.ChannelMarkup
import com.example.shiina.core.run.ChannelText
import com.example.shiina.core.ShiinaJson
import com.example.shiina.core.net.readBoundedErrorString
import com.example.shiina.core.net.readBoundedString
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Callback
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val DEFAULT_BASE_URL = "https://api.telegram.org"
/** Maximum wait after rate limiting (429); used when the server names no wait. */
private const val RATE_LIMIT_MAX_SEC = 15
private const val RATE_LIMIT_DEFAULT_SEC = 2
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
private val OCTET_MEDIA = "application/octet-stream".toMediaType()
private val TOKEN_REGEX = Regex("""^\d{5,16}:[A-Za-z0-9_-]{20,}$""")

/** Persisted Telegram bot + owner binding. */
@Serializable
data class TelegramAccount(
    val botToken: String,
    val botId: Long,
    val botUsername: String,
    val botName: String = "",
    val ownerUserId: Long,
    val ownerChatId: Long,
    val ownerUsername: String? = null,
    val ownerDisplayName: String? = null,
)

@Serializable
data class TelegramBotInfo(
    val id: Long,
    val username: String = "",
    @SerialName("first_name") val firstName: String = "",
)

@Serializable
data class TelegramUser(
    val id: Long,
    @SerialName("is_bot") val isBot: Boolean = false,
    @SerialName("first_name") val firstName: String = "",
    @SerialName("last_name") val lastName: String? = null,
    val username: String? = null,
) {
    fun displayName(): String = listOfNotNull(
        firstName.takeIf { it.isNotBlank() },
        lastName?.takeIf { it.isNotBlank() },
    ).joinToString(" ").ifBlank { username?.let { "@$it" } ?: id.toString() }
}

@Serializable
data class TelegramChat(
    val id: Long,
    val type: String = "",
)

@Serializable
data class TelegramPhotoSize(
    @SerialName("file_id") val fileId: String,
    @SerialName("file_unique_id") val fileUniqueId: String = "",
    val width: Int = 0,
    val height: Int = 0,
    @SerialName("file_size") val fileSize: Long? = null,
)

@Serializable
data class TelegramDocument(
    @SerialName("file_id") val fileId: String,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("file_size") val fileSize: Long? = null,
)

@Serializable
data class TelegramMessage(
    @SerialName("message_id") val messageId: Long,
    val from: TelegramUser? = null,
    val chat: TelegramChat,
    val date: Long = 0,
    val text: String? = null,
    val caption: String? = null,
    val photo: List<TelegramPhotoSize>? = null,
    val document: TelegramDocument? = null,
    /** Shared by the messages of one album (multiple images sent together); null for single messages. A string in the Bot API. */
    @SerialName("media_group_id") val mediaGroupId: String? = null,
    @SerialName("reply_to_message") val replyToMessage: TelegramMessage? = null,
    // The following Shiina cannot receive; only presence is checked, contents unparsed.
    val voice: JsonElement? = null,
    val audio: JsonElement? = null,
    val video: JsonElement? = null,
    @SerialName("video_note") val videoNote: JsonElement? = null,
    val animation: JsonElement? = null,
    val sticker: JsonElement? = null,
) {
    fun userText(): String = (text ?: caption).orEmpty().trim()

    /** Carries attachments beyond images (voice, audio, video, animation, sticker, non-image files). */
    fun hasNonImageAttachment(): Boolean =
        voice != null || audio != null || video != null || videoNote != null || animation != null || sticker != null ||
            (document != null && !document.mimeType.orEmpty().lowercase().startsWith("image/"))
}

@Serializable
data class TelegramUpdate(
    @SerialName("update_id") val updateId: Long,
    val message: TelegramMessage? = null,
    /** IMP-182: inline-button press; present instead of [message]. */
    @SerialName("callback_query") val callbackQuery: TelegramCallbackQuery? = null,
)

/** IMP-182: a Telegram inline-button press. [data] is echoed back to the app as [com.example.shiina.core.run.ChannelInput.Confirm] input. */
@Serializable
data class TelegramCallbackQuery(
    val id: String,
    val from: TelegramUser? = null,
    val message: TelegramMessage? = null,
    val data: String? = null,
)

@Serializable
data class TelegramFileInfo(
    @SerialName("file_id") val fileId: String,
    @SerialName("file_size") val fileSize: Long? = null,
    @SerialName("file_path") val filePath: String? = null,
)

@Serializable
private data class TelegramEnvelope<T>(
    val ok: Boolean = false,
    val result: T? = null,
    @SerialName("error_code") val errorCode: Int? = null,
    val description: String? = null,
    /** Present only when rate-limited (429). */
    val parameters: TelegramErrorParameters? = null,
)

@Serializable
private data class TelegramErrorParameters(@SerialName("retry_after") val retryAfter: Int? = null)

@Serializable
private data class GetUpdatesRequest(
    val offset: Long,
    val timeout: Int,
    @SerialName("allowed_updates") val allowedUpdates: List<String> = listOf("message", "callback_query"),
)

@Serializable
private data class DeleteWebhookRequest(
    @SerialName("drop_pending_updates") val dropPendingUpdates: Boolean = false,
)

@Serializable
private data class SendMessageRequest(
    @SerialName("chat_id") val chatId: Long,
    val text: String,
    /** IMP-182: inline keyboard JSON (`{"inline_keyboard":[[...]]}`), null = no buttons. */
    @SerialName("reply_markup") val replyMarkup: JsonObject? = null,
)

/** IMP-182: one inline button; [callbackData] is echoed back in the callback query. */
@Serializable
data class TelegramInlineButton(
    val text: String,
    @SerialName("callback_data") val callbackData: String,
)

/** IMP-182: build `reply_markup` JSON for a single row of [buttons]; rows are wrapped in one-element lists. */
fun telegramInlineKeyboard(buttons: List<TelegramInlineButton>): JsonObject = buildJsonObject {
    put("inline_keyboard", JsonArray(buttons.map { b ->
        JsonArray(listOf(buildJsonObject { put("text", b.text); put("callback_data", b.callbackData) }))
    }))
}

@Serializable
private data class DeleteMessageRequest(
    @SerialName("chat_id") val chatId: Long,
    @SerialName("message_id") val messageId: Long,
)

@Serializable
private data class SendChatActionRequest(
    @SerialName("chat_id") val chatId: Long,
    val action: String,
)

/** [retryAfterSec]: seconds the server asks to wait when rate-limited (429); null for other errors or when unspecified. */
class TelegramApiException(val code: Int, message: String, val retryAfterSec: Int? = null) :
    IOException(message), com.example.shiina.core.run.ChannelRejection

/** Wait after rate limiting: the server's seconds when given, clamped to 1..[RATE_LIMIT_MAX_SEC]; otherwise [RATE_LIMIT_DEFAULT_SEC] (same value as Slack). */
internal fun telegramRetryDelayMs(retryAfterSec: Int?): Long =
    (retryAfterSec ?: RATE_LIMIT_DEFAULT_SEC).coerceIn(1, RATE_LIMIT_MAX_SEC) * 1_000L
class TelegramHttpException(val httpCode: Int) : IOException("Telegram HTTP $httpCode")

/**
 * The Bot API rejected this token (401 revoked, 404 invalidated): retrying cannot help; the user must rebind.
 * A parseable error body is [TelegramApiException], unparseable is [TelegramHttpException]; both count.
 */
fun Throwable.isRevokedToken(): Boolean = when (this) {
    is TelegramApiException -> code == 401 || code == 404
    is TelegramHttpException -> httpCode == 401 || httpCode == 404
    else -> false
}

/**
 * Pure Kotlin client for the Telegram Bot API (`getMe`, `deleteWebhook`, `getUpdates`,
 * `sendMessage`, `sendPhoto`, `sendChatAction`, `getFile`). Never includes raw tokens in errors.
 */
class TelegramApi(
    private val http: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    private val json = ShiinaJson.lenientKeysNoNulls

    suspend fun getMe(botToken: String): TelegramBotInfo {
        val body = executeGet(botToken, "getMe")
        val env = json.decodeFromString(TelegramEnvelope.serializer(TelegramBotInfo.serializer()), body)
        if (!env.ok || env.result == null) {
            throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram getMe failed")
        }
        return env.result
    }

    suspend fun deleteWebhook(botToken: String) {
        val payload = json.encodeToString(DeleteWebhookRequest.serializer(), DeleteWebhookRequest(false))
        val body = executePostJson(botToken, "deleteWebhook", payload)
        val env = json.decodeFromString(TelegramEnvelope.serializer(Boolean.serializer()), body)
        if (!env.ok) {
            throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram deleteWebhook failed")
        }
    }

    suspend fun getUpdatesCancellable(
        botToken: String,
        offset: Long,
        timeoutSeconds: Int = DEFAULT_POLL_TIMEOUT_SEC,
    ): List<TelegramUpdate> {
        val payload = json.encodeToString(
            GetUpdatesRequest.serializer(),
            GetUpdatesRequest(offset = offset, timeout = timeoutSeconds),
        )
        val body = executePostJsonCancellable(botToken, "getUpdates", payload)
        val env = json.decodeFromString(
            TelegramEnvelope.serializer(ListSerializer(TelegramUpdate.serializer())),
            body,
        )
        if (!env.ok || env.result == null) {
            throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram getUpdates failed")
        }
        return env.result
    }

    suspend fun sendMessage(botToken: String, chatId: Long, text: String, replyMarkup: JsonObject? = null): Long? {
        var firstMessageId: Long? = null
        val chunks = ChannelText.prepare(text, ChannelMarkup.Plain, MAX_MESSAGE_CHARS)
        for ((index, chunk) in chunks.withIndex()) {
            // Buttons ride the LAST chunk (the question text ending) so a
            // long ask never strands them on an earlier split part.
            val payload = json.encodeToString(
                SendMessageRequest.serializer(),
                SendMessageRequest(chatId, chunk, if (index == chunks.lastIndex && replyMarkup != null) replyMarkup else null),
            )
            val body = executePostJson(botToken, "sendMessage", payload)
            val env = json.decodeFromString(
                TelegramEnvelope.serializer(TelegramMessage.serializer()),
                body,
            )
            if (!env.ok) {
                throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram sendMessage failed")
            }
            if (firstMessageId == null) {
                firstMessageId = env.result?.messageId
            }
        }
        return firstMessageId
    }

    suspend fun answerCallbackQuery(botToken: String, callbackQueryId: String, text: String? = null) {
        val payload = buildString {
            append("{\"callback_query_id\":")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(callbackQueryId)))
            if (!text.isNullOrBlank()) {
                append(",\"text\":")
                append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(text)))
            }
            append("}")
        }
        val body = executePostJson(botToken, "answerCallbackQuery", payload)
        val env = json.decodeFromString(TelegramEnvelope.serializer(Boolean.serializer()), body)
        if (!env.ok) {
            throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram answerCallbackQuery failed")
        }
    }

    suspend fun deleteMessage(botToken: String, chatId: Long, messageId: Long) {
        val payload = json.encodeToString(DeleteMessageRequest.serializer(), DeleteMessageRequest(chatId, messageId))
        val body = executePostJson(botToken, "deleteMessage", payload)
        val env = json.decodeFromString(TelegramEnvelope.serializer(Boolean.serializer()), body)
        if (!env.ok) {
            throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram deleteMessage failed")
        }
    }

    suspend fun sendChatAction(botToken: String, chatId: Long, action: String = "typing") {
        val payload = json.encodeToString(SendChatActionRequest.serializer(), SendChatActionRequest(chatId, action))
        executePostJson(botToken, "sendChatAction", payload)
    }

    suspend fun sendPhoto(
        botToken: String,
        chatId: Long,
        bytes: ByteArray,
        filename: String,
        caption: String? = null,
    ) {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId.toString())
            .addFormDataPart("photo", filename, bytes.toRequestBody(OCTET_MEDIA))
        if (!caption.isNullOrBlank()) {
            multipart.addFormDataPart("caption", ChannelText.format(caption, ChannelMarkup.Plain).take(MAX_CAPTION_CHARS))
        }
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/bot$botToken/sendPhoto")
            .post(multipart.build())
            .build()
        val body = executeCall(request)
        val env = json.decodeFromString(TelegramEnvelope.serializer(TelegramMessage.serializer()), body)
        if (!env.ok) {
            throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram sendPhoto failed")
        }
    }

    suspend fun downloadFile(
        botToken: String,
        fileId: String,
        maxBytes: Long = MAX_DOWNLOAD_BYTES,
    ): ByteArray {
        val infoBody = executeGet(botToken, "getFile?file_id=${java.net.URLEncoder.encode(fileId, "UTF-8")}")
        val env = json.decodeFromString(TelegramEnvelope.serializer(TelegramFileInfo.serializer()), infoBody)
        val info = if (env.ok) env.result else null
        val path = info?.filePath?.takeIf { it.isNotBlank() }
            ?: throw TelegramApiException(env.errorCode ?: -1, env.description ?: "Telegram file unavailable")
        if (info.fileSize != null && info.fileSize > maxBytes) {
            throw IOException("Telegram file exceeds max size (${info.fileSize} bytes)")
        }
        val cleanPath = path.trimStart('/')
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/file/bot$botToken/$cleanPath")
            .get()
            .build()
        return executeBytesCall(http.newCall(request), maxBytes)
    }

    private suspend fun executeGet(botToken: String, path: String): String {
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/bot$botToken/$path")
            .get()
            .build()
        return executeCall(request)
    }

    private suspend fun executePostJson(botToken: String, method: String, jsonBody: String): String {
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/bot$botToken/$method")
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .build()
        return executeCall(request)
    }

    private suspend fun executePostJsonCancellable(botToken: String, method: String, jsonBody: String): String {
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/bot$botToken/$method")
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .build()
        return executeCall(request)
    }

    /**
     * When rate-limited (HTTP 429), wait the server-given seconds once and resend the same request once; other errors, or a refused resend, throw as usual.
     * Long-reply fragments sent back-to-back get roughly one message per second per conversation; without waiting, parts from the second onward record as send failures.
     * Discord and Slack outlets do the same. An OkHttp Call cannot be submitted twice, so retries build a new one; hence [Request] here.
     */
    private suspend fun executeCall(request: Request): String {
        var attempt = 0
        while (true) {
            try {
                return executeOnce(http.newCall(request))
            } catch (e: TelegramApiException) {
                if (e.code != 429 || attempt > 0) throw e
                attempt++
                delay(telegramRetryDelayMs(e.retryAfterSec))
            }
        }
    }

    private suspend fun executeOnce(call: Call): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    // IMP-014: capped reads — success JSON is bounded at 4 MB (over-cap returns empty, which callers parse-fail
                    // into their existing error path), error bodies at 64 KB; never an unbounded body.string().
                    val raw = if (res.isSuccessful) res.body.readBoundedString().orEmpty() else res.body.readBoundedErrorString()
                    if (!res.isSuccessful) {
                        val parsed = runCatching {
                            json.decodeFromString(
                                TelegramEnvelope.serializer(kotlinx.serialization.json.JsonElement.serializer()),
                                raw,
                            )
                        }.getOrNull()
                        val err = if (parsed?.errorCode != null && !parsed.description.isNullOrBlank()) {
                            TelegramApiException(parsed.errorCode, parsed.description, parsed.parameters?.retryAfter)
                        } else {
                            TelegramHttpException(res.code)
                        }
                        if (cont.isActive) cont.resumeWithException(err)
                        return
                    }
                    if (cont.isActive) cont.resume(raw)
                }
            }
        })
    }

    private suspend fun executeBytesCall(call: Call, maxBytes: Long): ByteArray = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        if (cont.isActive) cont.resumeWithException(TelegramHttpException(res.code))
                        return
                    }
                    val len = res.body?.contentLength() ?: -1L
                    if (len > maxBytes) {
                        if (cont.isActive) cont.resumeWithException(IOException("Telegram file exceeds max size ($len bytes)"))
                        return
                    }
                    val stream = res.body?.byteStream()
                    if (stream == null) {
                        if (cont.isActive) cont.resume(ByteArray(0))
                        return
                    }
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) {
                            if (cont.isActive) cont.resumeWithException(IOException("Telegram file exceeds max size"))
                            return
                        }
                        out.write(buf, 0, read)
                    }
                    if (cont.isActive) cont.resume(out.toByteArray())
                }
            }
        })
    }

    companion object {
        const val MAX_MESSAGE_CHARS = 4096
        const val MAX_CAPTION_CHARS = 1024
        const val MAX_DOWNLOAD_BYTES = 20L * 1024 * 1024
        const val DEFAULT_POLL_TIMEOUT_SEC = 30
        /** Telegram getUpdates default and maximum page sizes. */
        const val MAX_UPDATE_PAGE_SIZE = 100

        fun sanitizeToken(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("bot", ignoreCase = true) && trimmed.length > 3 && trimmed[3].isDigit()) {
                trimmed.substring(3)
            } else {
                trimmed
            }
        }

        fun isValidTokenFormat(raw: String): Boolean = TOKEN_REGEX.matches(sanitizeToken(raw))
    }
}
