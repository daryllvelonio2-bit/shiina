package com.example.shiina.core.model

import com.example.shiina.core.net.str
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Shared by all adapters: when an HTTP 400 / 403 / 404 error body says "this model will not work" rather than that the Key or the request itself is wrong, recognize which kind it is.
 * Providers word their errors differently, so only these kinds of phrasing are looked for in the body (case-insensitive):
 * - Tool calling unsupported ("does not support tools", "function calling is not supported", ...) -> [ModelError.ToolsUnsupported];
 * - Image input refused by this model ("does not support image input", "vision is not supported", ...) -> [ModelError.ImageUnsupported], carrying the server's own words;
 * - This model cannot go through the current endpoint (the provider requires a different endpoint shape, e.g. "Model ... must be called via /messages",
 *   "unsupported_model", ..., see [ENDPOINT_MISMATCH]) -> [ModelError.ModelNotAvailable], carrying the server's own words:
 *   only a different model or endpoint type works; handled like "this account cannot use it", moving on to the next one;
 * - This account cannot use this model ("not activated", "not authorized to access this model", "does not have access to the model",
 *   "Model.AccessDenied", ...), or the model has been retired ("no longer available", "has been retired",
 *   "model ... is deprecated", ...) -> [ModelError.ModelNotAvailable], carrying the server's own words;
 * - No such model ("model_not_found", "model not found", "model does not exist", "not found for API version", ...)
 *   -> [ModelError.ModelNotFound], carrying the JSON's own words ([jsonDetail]).
 * A 404 matching none of the first kinds is handled by the caller as model-not-found as usual (also carrying [jsonDetail]); unrecognized returns null and the caller handles it by status code. 401 is always a Key problem and is never looked at here.
 *
 * HTTP 429 is usually rate limiting or an exhausted quota, handled by the caller; only when the body says this account's quota on this model is zero ("limit: 0",
 * "doesn't have a free quota tier", ..., see [QUOTA_ZERO]) does it count as this model being unusable, giving [ModelError.ModelNotAvailable]: no amount of waiting helps; only another model works.
 */
object ModelAccessErrors {
    private val json = ShiinaJson.lenientKeys

    private val TOOLS_UNSUPPORTED = listOf(
        "does not support tools", "does not support tool", "doesn't support tools", "tools is not supported", "tools are not supported",
        "tool use is not supported", "tool calling is not supported", "function calling is not supported",
        "does not support function calling", "tool calling is not supported", "function call is not supported", "tools are not supported",
    )

    private val IMAGE_UNSUPPORTED = listOf(
        "does not support image", "doesn't support image", "does not support vision", "doesn't support vision",
        "image input is not supported", "image inputs are not supported", "image input not supported",
        "image is not supported", "images are not supported", "vision is not supported", "vision not supported",
        "does not accept image", "does not accept images", "cannot accept image", "cannot accept images",
        "does not support multimodal", "multimodal input is not supported", "no vision support",
        "unsupported image input", "image_url is not supported", "image_url not supported",
    )

    /** "does not support <recent words> image/vision/multimodal" or "<image/vision> ... not supported": providers word refusals many ways. */
    private val IMAGE_UNSUPPORTED_REGEX = Regex(
        """(?:does not support|doesn't support|not support|no support for)[^.\n]{0,24}?(?:image|vision|multimodal)|(?:image|images|vision|multimodal)[^.\n]{0,24}?(?:is not supported|are not supported|not supported)""",
    )

    private val NOT_AVAILABLE = listOf(
        "not activated", "not been activated", "model.accessdenied", "model access denied", "accessdenied.unpurchased",
        "not authorized to access this model", "not authorized to use this model", "not authorized to access the model",
        "do not have access to the model", "does not have access to the model", "does not have access to model",
        "do not have access to model", "no access to model", "no permission to access the model", "no permission to use the model",
        "model_not_available", "model is not available", "model not available", "not available for your account",
        "is not available on", "not available on", "not allowed to access", "require_workers_paid",
        "has been deprecated", "was deprecated",
        "not enabled", "not been enabled", "no permission", "no permission to use", "no access to", "not authorized to use",
        // The model has been retired
        "no longer available", "has been retired", "has been discontinued", "has been shut down",
        "has been taken offline", "has been decommissioned", "has been delisted", "service discontinued",
    )

    /**
     * Saying "this model cannot go through this endpoint": one provider splits models by endpoint shape (e.g. one family hangs only off `/messages`,
     * and calling it on the OpenAI-compatible path always gets a 400 "must be called via /provider/v1/messages"); only another endpoint type,
     * or the next model, works. This is not a Key, address, or network problem: treat the model as unusable and move on to the next.
     * Only counts when the error is about the model (see [aboutTheModel]): "Your API key is not supported for this endpoint" is about the Key,
     * so it is left to the caller by status code as usual (403 is a Key problem and still blocks the whole save).
     */
    private val ENDPOINT_MISMATCH = listOf(
        "unsupported_model",
        "must be called via",
        "only supported in v1/",
        "not supported for this endpoint",
        "unsupported for this endpoint",
    )

    /** Says "model ... deprecated / retired": a lone "deprecated" can mean a deprecated parameter, so it only counts together with "model". */
    private val MODEL_RETIRED = Regex("""\bmodels?\b[^;,\n]{0,80}?\b(?:is|has been|was)\s+(?:deprecated|retired)|\bdeprecated\s+models?\b""")

    /** A 429 saying this account's quota on this model is zero: `limit: 0`, `"quotaValue": "0"`, or an explicit statement that there is no free quota tier. */
    private val QUOTA_ZERO = Regex(
        """\blimit\s*:\s*0(?![\d.])|"quotavalue"\s*:\s*"?0"?\s*[,}]|(?:doesn't|does not|don't|do not) have (?:a |any )?free quota tier|has no free quota tier""",
    )

    private val NOT_FOUND = listOf(
        "model_not_found", "model not found", "model does not exist", "model not exist", "no such model", "unknown model",
        "not found for api version", "model does not exist", "no such model",
    )

    /** [model] is the requested model name. */
    fun of(status: Int, body: String, model: String): ModelError? {
        val lower = body.lowercase()
        if (status == 429) return if (QUOTA_ZERO.containsMatchIn(lower)) ModelError.ModelNotAvailable(model, detail(body), status) else null
        if (status != 400 && status != 403 && status != 404) return null
        return when {
            TOOLS_UNSUPPORTED.any { it in lower } -> ModelError.ToolsUnsupported(model)
            status == 400 && (IMAGE_UNSUPPORTED.any { it in lower } || IMAGE_UNSUPPORTED_REGEX.containsMatchIn(lower)) ->
                ModelError.ImageUnsupported(model, detail(body))
            ENDPOINT_MISMATCH.any { it in lower } && aboutTheModel(lower, body, model) -> ModelError.ModelNotAvailable(model, detail(body), status)
            NOT_AVAILABLE.any { it in lower } || MODEL_RETIRED.containsMatchIn(lower) -> ModelError.ModelNotAvailable(model, detail(body), status)
            status != 404 && NOT_FOUND.any { it in lower } -> ModelError.ModelNotFound(model, jsonDetail(body))
            else -> null
        }
    }

    /** The error is about the model itself: it mentions model (including `unsupported_model`, `"param":"model"`), or names the requested model directly. */
    private fun aboutTheModel(lower: String, body: String, model: String): Boolean =
        "model" in lower || (model.isNotBlank() && model.lowercase() in (said(body) ?: body).lowercase())

    /** The server's own words: from JSON ([said]), or the whole body when it is not JSON; overlong text is clipped ([clip]). */
    internal fun detail(body: String): String = clip(said(body) ?: body)

    /** Like [detail], but only the JSON's own words: empty when the body is not JSON (a reverse proxy's HTML page for a wrong address, or empty content). */
    internal fun jsonDetail(body: String): String = said(body)?.let(::clip).orEmpty()

    /** Trim surrounding whitespace; clip beyond [DETAIL_MAX] characters, ending with "..." so the truncation shows. */
    internal fun clip(text: String): String =
        text.trim().let { if (it.length <= DETAIL_MAX) it else it.takeWhole(DETAIL_MAX).trimEnd() + "…" }

    /** `error.message`, `error` (when a string), `message`, `msg`, or `detail` in a JSON object (some services reply with an array; take the first); null when none is present. */
    private fun said(body: String): String? {
        val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val root = parsed as? JsonObject ?: (parsed as? JsonArray)?.firstOrNull() as? JsonObject
        val err = root?.get("error")
        val errorsArray = (root?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject
        return (err as? JsonObject)?.str("message") ?: (err as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: errorsArray?.str("message")
            ?: root?.str("message") ?: root?.str("msg") ?: root?.str("detail")
    }


    private const val DETAIL_MAX = 160
}
