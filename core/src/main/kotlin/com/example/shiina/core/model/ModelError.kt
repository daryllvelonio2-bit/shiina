package com.example.shiina.core.model

import com.example.shiina.core.net.ProxyFailure

/** IMP-104: subtype of a transport failure (classified from the exception chain by [ModelError.Network]). */
enum class NetworkFailureKind { Dns, Timeout, Tls, Refused, Other }

sealed class ModelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Auth : ModelError("The API Key is invalid or has no permission")
    /**
     * A header value contains characters OkHttp rejects (newlines, other control characters, non-ASCII). Thrown before calling `header()`,
     * so an [IllegalArgumentException] while building the Request cannot kill the process. The message never carries the raw header text, so the Key cannot leak into logs.
     * [header] is only the header's name.
     */
    class IllegalHeader(val header: String) : ModelError("The request header contains unusable characters")
    class QuotaExceeded : ModelError("Quota used up")
    /** This task's reported usage reached its budget; no wrapping-up or retry requests are sent any more. */
    class TaskBudgetExceeded(val limit: Long, val used: Long) : ModelError("This task's token budget is used up")
    /**
     * IMP-187: this month's ledger tokens (all purposes) reached the monthly
     * token cap from Settings; checked before a run starts and before every
     * metered call, so a long run stops instead of overshooting the month.
     * [limit]/[used] are monthly tokens. Never retried or failed over.
     */
    class MonthlyBudgetExceeded(val limit: Long, val used: Long) : ModelError("This month's token budget is used up")
    /**
     * IMP-187: this run's estimated cost reached the per-run cost cap. Cost is
     * only estimable where a tariff exists (currently DeepSeek official,
     * CNY), so [used]/[limit] are that tariff currency's amounts at
     * original precision; the estimate may be [partial]. Never retried.
     */
    class TaskCostBudgetExceeded(val limit: String, val used: String, val currency: String) :
        ModelError("This task's cost budget is used up")
    /**
     * Proactive features' reported usage for today (local calendar day, all providers combined) reached its own budget; no request is sent.
     * When [byCalls] is true the limit hit is on request count and [limit]/[used] are counts; otherwise they are tokens.
     * Only appears in proactive background calls; the caller should stop quietly and not surface it as a failed user task. See [com.example.shiina.core.model.usage.ProactiveBudget].
     */
    class ProactiveBudgetExceeded(val limit: Long, val used: Long, val byCalls: Boolean = false) : ModelError("Today's budget for proactive features is used up")
    class RateLimited(val retryAfterMs: Long?) : ModelError("Requests are too frequent; try again later")
    class ContextTooLong : ModelError("The conversation exceeds the model's context length")
    /**
     * The provider has no such model (or the address is wrong and the requested endpoint does not exist); [model] is the requested model name, empty when unknown.
     * [detail] is the server JSON error's own words (clipped), empty when absent: gateways and relay services also use 404 for other situations (e.g. none of their upstream models is available right now),
     * and only the own words tell the kinds apart.
     */
    class ModelNotFound(val model: String = "", val detail: String = "") :
        ModelError(if (model.isEmpty()) "Model not found" else "Model not found: $model")
    /**
     * The provider has this model, but this account cannot use it (not enabled, no permission, not purchased); [detail] is the server's own words (clipped), empty when absent.
     * Only another model or enabling it in the provider's console works; retrying does not. See [ModelAccessErrors].
     * [status] is upstream's HTTP status (0 when unknown): 429 means this account's quota on this model is zero, 403 means this account has not enabled it or has no permission.
     * Both are per account, so another Key from the same provider (possibly another account) may work; see [keyRejectionOf].
     */
    class ModelNotAvailable(val model: String = "", val detail: String = "", val status: Int = 0) :
        ModelError(if (model.isEmpty()) "This account cannot use this model (not enabled or no permission)" else "This account cannot use model $model (not enabled or no permission)")
    /** The server explicitly said this model does not support tool calling (requests with tools were rejected). Shiina works through tools, so it cannot be the main model. */
    class ToolsUnsupported(val model: String = "") :
        ModelError(if (model.isEmpty()) "This model does not support tool calling" else "Model $model does not support tool calling")
    /**
     * The server explicitly rejected image input for this model (requests carrying images were refused because the model takes no images).
     * Retrying the same model with the same images cannot help; another model may accept them. [detail] is the server's own words (clipped), empty when absent.
     */
    class ImageUnsupported(val model: String = "", val detail: String = "") :
        ModelError(if (model.isEmpty()) "This model does not accept images" else "Model $model does not accept images")
    /**
     * IMP-104: transport failure with its subtype so the UI can say whether DNS failed, a connection was refused,
     * TLS failed, or a timeout elapsed. [kind] is classified from [cause]'s chain unless given explicitly.
     */
    class Network(
        cause: Throwable? = null,
        val kind: NetworkFailureKind = classify(cause),
    ) : ModelError("Network connection failed", cause) {
        companion object {
            private fun classify(cause: Throwable?): NetworkFailureKind {
                var t = cause
                var depth = 0
                while (t != null && depth++ < 16) {
                    when (t) {
                        is java.net.UnknownHostException -> return NetworkFailureKind.Dns
                        is java.net.SocketTimeoutException, is java.util.concurrent.TimeoutException ->
                            return NetworkFailureKind.Timeout
                        is javax.net.ssl.SSLException -> return NetworkFailureKind.Tls
                        is java.net.ConnectException -> return NetworkFailureKind.Refused
                    }
                    val text = t.message.orEmpty().lowercase()
                    when {
                        "unable to resolve host" in text || "no address associated with hostname" in text ->
                            return NetworkFailureKind.Dns
                        "connection refused" in text -> return NetworkFailureKind.Refused
                        "handshake" in text || "certificate" in text || "ssl" in text -> return NetworkFailureKind.Tls
                        "timed out" in text || "timeout" in text -> return NetworkFailureKind.Timeout
                    }
                    t = t.cause
                }
                return NetworkFailureKind.Other
            }
        }
    }
    /**
     * When going through a network proxy, a failure on the proxy leg (cannot reach the proxy, or the proxy rejected the credentials), not the provider's problem. See [com.example.shiina.core.net.NetProxy].
     */
    class Proxy(val failure: ProxyFailure, cause: Throwable? = null) : ModelError(
        when (failure) {
            ProxyFailure.Unreachable -> "Cannot reach the network proxy"
            ProxyFailure.AuthFailed -> "The network proxy rejected the account or password"
        },
        cause,
    )
    /**
     * The connection closed before a streamed reply finished (no end marker and no finish reason): usually a gateway or proxy along the way idled out, or a network switch cut the connection.
     * The reply is incomplete and unusable; resending the same request usually works. Unrelated to endpoint configuration.
     */
    class StreamCut : ModelError("The reply had not finished transmitting when the connection dropped")
    /** [detail] preserves the provider error's own words: classification stays Server for failover, while the own words serve diagnostics such as connection probing (MK-1 batch 2). */
    class Server(val status: Int, val detail: String? = null) : ModelError(
        "Model service error (HTTP $status)" + (detail?.takeIf { it.isNotBlank() }?.let { ":" + it.take(200) } ?: ""),
    )
    class ContentRefused : ModelError("The model refused to process this content")
    /** The server explicitly rejected the thinking-level parameter: keep the server's own words, guide the user to change the level, and never misreport it as an address or endpoint error. */
    class ReasoningEffortRejected(val detail: String) : ModelError("The model does not accept the selected thinking level")
    class ServiceTierRejected(val detail: String) : ModelError("OpenAI does not accept the selected response speed")
    /** The ChatGPT plan quota for other Apps reached its limit: do not retry; wait for it to recover or switch models. */
    class ChatGptLimitReached : ModelError("ChatGPT quota used up")
    /** This ChatGPT account cannot use plan quota in other Apps (plan mismatch, region or account policy): do not retry. */
    class ChatGptNotEligible(val detail: String = "") :
        ModelError(if (detail.isEmpty()) "This account cannot use ChatGPT quota in other Apps" else "This account cannot use ChatGPT quota in other Apps: $detail")
    /** Sign-in has expired (a token refresh was rejected, or the user disconnected this App in the account); sign in again. [account] is which provider's sign-in (the name shown in the UI). */
    class SignInExpired(val account: String = "ChatGPT") : ModelError("Sign-in has expired; please sign in again")
    /**
     * An account-signed-in (e.g. xAI) endpoint replied HTTP 403: sign-in succeeded, but this subscription tier cannot call this endpoint. Do not retry;
     * use this provider's API Key instead. [account] is which provider, [detail] is the server's own words (clipped), empty when absent.
     */
    class AccountPlanNotAllowed(val account: String, val detail: String = "") :
        ModelError("Your $account subscription tier cannot use this endpoint")
    /**
     * The reply could not be understood. With [inStream] true, a streamed reply broke midway (a frame that is not valid JSON, a successful response with no content, a tool-call stream missing a name or id):
     * an occasional corrupt frame or empty stream from a relay or provider, transient like [StreamCut]; resending the same request usually works, retrying on the same path and falling over to a backup once retries run out
     * (see [ModelErrors.streamFault]). A whole-reply format mismatch (non-streamed, or not an event stream at all) is deterministic and is not retried.
     */
    class BadResponse(val detail: String = "", cause: Throwable? = null, val inStream: Boolean = false) :
        ModelError(if (detail.isEmpty()) "The model returned content that could not be parsed" else "The model returned content that could not be parsed: $detail", cause) {
        /** The same error, recorded as occurring mid-stream. */
        fun inStream(): BadResponse = if (inStream) this else BadResponse(detail, cause, inStream = true)
    }
    /**
     * The whole main-model chain was tried and all failed (MK-1 batch 2): [primary] is the main model's first error, and the failure wording leads with it;
     * [entries] records each model in attempt order (name, its error), the main model itself first. A task-budget error is not wrapped in this layer and passes through as-is.
     */
    class ChainFailed(val primary: ModelError, val entries: List<Pair<String, ModelError>>) :
        ModelError(primary.message.orEmpty())

    /** No usable member in the model group: all disabled, capability mismatch, cooling down, or rate-limited. [detail] says which kind, without content. */
    class GroupUnavailable(val group: String = "", val detail: String = "") :
        ModelError(if (detail.isEmpty()) "Model group $group has no usable model" else "Model group $group has no usable model: $detail")

    /** Every member of the model group reached its limit. */
    class GroupExhausted(val group: String = "", val detail: String = "") :
        ModelError(if (detail.isEmpty()) "Every model in group $group reached its limit" else "Every model in group $group reached its limit: $detail")
}

/** Shared error classification: which errors are transient and may succeed when the same request is sent again after a while. */
object ModelErrors {
    fun transient(e: Throwable): Boolean = when (e) {
        is ModelError.RateLimited, is ModelError.Network -> true
        is ModelError.StreamCut, is ModelError.BadResponse -> streamFault(e)
        is ModelError.Server -> e.status in 500..599
        is ModelError.Proxy -> e.failure == ProxyFailure.Unreachable
        else -> false
    }

    /**
     * This streamed reply itself broke: the connection dropped midway ([ModelError.StreamCut]), or unreadable content arrived midway ([ModelError.BadResponse.inStream]).
     * Retries, backup failover, and circuit breaking all treat these two as one class.
     */
    fun streamFault(e: Throwable): Boolean = e is ModelError.StreamCut || (e is ModelError.BadResponse && e.inStream)
}
