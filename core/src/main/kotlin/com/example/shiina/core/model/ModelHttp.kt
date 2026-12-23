package com.example.shiina.core.model

import com.example.shiina.core.net.jsonObjectOrNull
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * For places outside the chat adapters that must report errors the same way (e.g. speech-to-text): send one request and turn its HTTP status and error body into a [ModelError].
 * The mapping itself was moved here verbatim from the adapters, which now call here, so the two copies cannot drift apart.
 */
object ModelHttp {
    class Reply(val status: Int, val retryAfter: String?, val body: String) {
        val ok: Boolean get() = status in 200..299
    }

    /** Send the request and read the whole reply; network failures throw [ModelError.Network], cancelling the coroutine cancels the request. */
    suspend fun send(http: OkHttpClient, request: Request): Reply =
        HttpSupport.execute(http, request).let { Reply(it.status, it.retryAfter, it.body) }

    /**
     * Error mapping for OpenAI-compatible endpoints (chat and transcription alike). [model] is the requested model name.
     * An HTTP error (>= 400) with nothing more specific always becomes [ModelError.Server] (MK-1 batch 2: classification follows the status code, not whether the body parses,
     * so backup failover still engages); only an unparseable HTTP 200 body is [ModelError.BadResponse].
     */
    fun openAiError(status: Int, retryAfter: String?, body: String, model: String): ModelError =
        ModelAccessErrors.of(status, body, model) ?: reasoningEffortRejected(status, body) ?: when {
            status == 400 && errorCode(body) in Refusal.ERROR_CODES -> ModelError.ContentRefused()
            status == 401 -> ModelError.Auth()
            status == 402 || body.contains("insufficient_quota") -> ModelError.QuotaExceeded()
            status == 429 -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter, body))
            contextTooLong(status, body) -> ModelError.ContextTooLong()
            status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
            status == 403 -> ModelError.Auth()
            else -> fallback(status, body)
        }

    /** Fallback when a provider's error mapping recognizes nothing specific: 5xx is a server error, other >= 400 carry the error detail, either a code or an unreadable reply. */
    fun fallback(status: Int, body: String): ModelError = when {
        status in 500..599 -> ModelError.Server(status)
        status >= 400 -> ModelError.Server(status, ModelAccessErrors.detail(body))
        else -> ModelError.BadResponse("HTTP $status ${body.take(200)}")
    }

    /** `error.code` in the error body (falling back to `error.type`); null when unreadable. */
    private fun errorCode(body: String): String? {
        val error = json.jsonObjectOrNull(body)?.get("error") as? JsonObject ?: return null
        return ((error["code"] ?: error["type"]) as? JsonPrimitive)?.contentOrNull
    }

    /** Error frames inside an HTTP 200 SSE stream are also classified like HTTP errors for retries and failover. */
    fun streamError(root: JsonObject): ModelError? {
        val error = root["error"] ?: return null
        val errorObject = error as? JsonObject
        val type = (errorObject?.get("type") as? JsonPrimitive)?.contentOrNull
            ?: (root["type"] as? JsonPrimitive)?.contentOrNull
        val detail = (errorObject?.get("message") as? JsonPrimitive)?.contentOrNull
        val code = (errorObject?.get("code") as? JsonPrimitive)?.contentOrNull
        if (code in Refusal.ERROR_CODES || type in Refusal.ERROR_CODES) return ModelError.ContentRefused()
        return when (type) {
            "rate_limit_error", "rate_limit_exceeded" -> ModelError.RateLimited(null)
            "overloaded_error" -> ModelError.Server(529, detail)
            // OpenAI-compatible server_error and Anthropic api_error are occasional upstream failures, retryable like HTTP 5xx.
            "server_error", "api_error" -> ModelError.Server(500, detail)
            else -> if (saysContextTooLong(error.toString())) ModelError.ContextTooLong()
            else ModelError.BadResponse(error.toString().take(200))
        }
    }

    /** An HTTP 400 error saying the request exceeds the model's context (see [saysContextTooLong]). Shared by OpenAI-compatible, Responses, and Anthropic endpoints; a locally run service may offer all three. */
    fun contextTooLong(status: Int, body: String): Boolean = status == 400 && saysContextTooLong(body)

    /** An HTTP 400 explicitly naming the thinking-level parameter as invalid. Only the parameter name or a full protocol field counts; never guess from arbitrary "unsupported" text. */
    fun reasoningEffortRejected(status: Int, body: String): ModelError.ReasoningEffortRejected? {
        if (status != 400) return null
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val error = root?.get("error") as? JsonObject
        val param = (error?.get("param") as? JsonPrimitive)?.contentOrNull ?: (root?.get("param") as? JsonPrimitive)?.contentOrNull
        val lower = body.lowercase()
        val namesParameter = param in setOf("reasoning.effort", "reasoning_effort") ||
            (param == null && ("reasoning.effort" in lower || "reasoning_effort" in lower))
        val rejected = listOf("invalid", "unsupported", "not supported", "unknown").any { it in lower }
        return if (namesParameter && rejected) ModelError.ReasoningEffortRejected(ModelAccessErrors.detail(body)) else null
    }

    /**
     * The error body says the request exceeds the model's context. Providers word it differently (`context_length_exceeded`, "maximum context length",
     * "exceeds the available context size", "is longer than the model's context length", "exceeds the context window",
     * "is greater than the context length", and with images "is longer than the maximum model length", ...):
     * "exceeds / longer than / greater than / max" shortly followed (in the same sentence) by context length, size, limit, window, or model length counts, case-insensitively;
     * the previously recognized `context_length` and "maximum context" still count, plus an old local-server phrasing, "loaded with context length of only".
     * Merely mentioning "context window" does not count: an error body may echo words from the request.
     */
    internal fun saysContextTooLong(text: String): Boolean = CONTEXT_TOO_LONG.containsMatchIn(text)

    private val CONTEXT_TOO_LONG = Regex(
        """(?:exceed|longer than|larger than|greater than|max)[^.\n]{0,40}?(?:context[ _](?:length|size|limit|window)|model[ _]length)|context_length|maximum context|context length of only""",
        RegexOption.IGNORE_CASE,
    )

    private val json = ShiinaJson.lenientKeys

    /**
     * Gemini replies to a dead Key with HTTP 400 (INVALID_ARGUMENT), the reason written in the body: `error.details[*].reason` is
     * `API_KEY_INVALID`, or `error.message` explicitly says "API key not valid". Only these two count as a dead Key;
     * other 400s (bad parameters, a mistyped model name, refused content, ...) must not be misjudged as auth problems.
     */
    fun isGeminiInvalidKey(status: Int, body: String): Boolean {
        if (status != 400) return false
        val error = json.jsonObjectOrNull(body)?.get("error") as? JsonObject
        val reasons = (error?.get("details") as? JsonArray)?.mapNotNull { detail ->
            ((detail as? JsonObject)?.get("reason") as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        if (reasons.any { it == "API_KEY_INVALID" }) return true
        val message = (error?.get("message") as? JsonPrimitive)?.contentOrNull ?: body
        return "API_KEY_INVALID" in message || "API key not valid" in message
    }

    /** Error mapping for the native Gemini endpoint. */
    fun geminiError(status: Int, retryAfter: String?, body: String, model: String): ModelError {
        val err = json.jsonObjectOrNull(body)?.get("error") as? JsonObject
        val st = (err?.get("status") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val msg = (err?.get("message") as? JsonPrimitive)?.contentOrNull ?: body
        val lower = msg.lowercase()
        ModelAccessErrors.of(status, body, model)?.let { return it }
        return when {
            status == 401 || status == 403 -> ModelError.Auth()
            // A dead Key gets 400 + API_KEY_INVALID, which is not a request problem: handle it as an auth failure so the bad key is exhausted and rotated out
            isGeminiInvalidKey(status, body) -> ModelError.Auth()
            // A zero-quota 429 for this model was already recognized above as unusable; other 429s are treated as retryable rate limiting (their rate-limit and quota wording is mixed and cannot be told apart reliably)
            status == 429 || st == "RESOURCE_EXHAUSTED" -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter, msg))
            status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
            status == 413 || (status == 400 && lower.contains("token") &&
                (lower.contains("exceed") || lower.contains("too long") || lower.contains("maximum"))) -> ModelError.ContextTooLong()
            else -> fallback(status, body)
        }
    }
}
