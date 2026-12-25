package com.example.shiina.core.agent

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.NetworkFailureKind
import com.example.shiina.core.net.ProxyFailure
import com.example.shiina.core.safety.guard.GuardCode

/**
 * Program-generated task failures and stop reasons: a structured code plus parameters, with the UI taking localised text by code (the app's `localizeTaskFailure`).
 * core does not choose a language for the UI; [FailureTexts] is the translation the UI installs, and without it (CLI evaluation, unit tests) use [fallback]'s text.
 * Server wording, model names, and provider names inside parameters are carried verbatim, untranslated.
 */
sealed interface FailureCode {
    data class StepLimit(val maxSteps: Int) : FailureCode
    /** At closeout the progress was complete, but the model gave no result. */
    data object CloseoutNoResult : FailureCode
    data class NoNewData(val limit: Int) : FailureCode
    data object NoAnswer : FailureCode
    data object ToolCallAsText : FailureCode
    /** A model-call exception that is not a [ModelError]; [detail] is the exception's own wording. */
    data class ModelException(val detail: String) : FailureCode
    /** IMP-187: monthly token cap reached before a run's call. */
    data class MonthlyBudget(val limit: Long, val used: Long) : FailureCode
    /** IMP-187: per-run cost cap reached (tariff currency, high estimate end). */
    data class TaskCostBudget(val limit: String, val used: String, val currency: String) : FailureCode
    /** Guard stop; [code] is the guard's code (shown by its wire name), [why] is the explanation. */
    data class GuardStop(val code: GuardCode, val why: GuardWhy) : FailureCode

    data object ModelAuth : FailureCode
    data object IllegalHeader : FailureCode
    data object QuotaExceeded : FailureCode
    data class TaskBudget(val limit: Long) : FailureCode
    data object ProactiveBudget : FailureCode
    /** [detail] is the server's wording (trailing period removed), empty when absent; [model] empty when unknown. */
    data class ModelNotFound(val model: String, val detail: String) : FailureCode
    data class ModelNotAvailable(val model: String) : FailureCode
    data class ToolsUnsupported(val model: String) : FailureCode
    /** [detail] is the server's wording (trailing period removed), empty when absent; [model] empty when unknown. */
    data class ImageUnsupported(val model: String, val detail: String = "") : FailureCode
    data object ContextTooLong : FailureCode
    data object ContentRefused : FailureCode
    data class ReasoningEffortRejected(val detail: String) : FailureCode
    data class ServiceTierRejected(val detail: String) : FailureCode
    data object ModelRateLimited : FailureCode
    /** IMP-104: transport failure with the observed subtype (DNS, timeout, TLS, refused, other). */
    data class Network(val kind: NetworkFailureKind = NetworkFailureKind.Other) : FailureCode
    data object ProxyUnreachable : FailureCode
    data object ProxyAuthFailed : FailureCode
    /** [detail] is redacted with web content removed; null when there is no quotable wording. */
    data class Server(val status: Int, val detail: String?) : FailureCode
    data object StreamCut : FailureCode
    /** [detail] is the parse failure's own explanation, empty when absent. */
    data class BadResponse(val detail: String, val inStream: Boolean) : FailureCode
    data object ChatGptLimitReached : FailureCode
    data class ChatGptNotEligible(val detail: String) : FailureCode
    data class SignInExpired(val account: String) : FailureCode
    data class AccountPlanNotAllowed(val account: String, val detail: String) : FailureCode
    /** The whole fallback chain failed: [primary] is the main model's failure, [trail] records each model in attempt order. */
    data class ChainFailed(val primary: FailureCode, val trail: List<ChainLink>) : FailureCode
    data class GroupUnavailable(val group: String, val detail: String) : FailureCode
    data class GroupExhausted(val group: String, val detail: String) : FailureCode

    /** End notes for cancellation and abnormal interruption in the run record. */
    data object Cancelled : FailureCode
    data object Aborted : FailureCode

    companion object {
        /** Failure code corresponding to a model error. */
        fun of(e: ModelError): FailureCode = when (e) {
            is ModelError.Auth -> ModelAuth
            is ModelError.IllegalHeader -> IllegalHeader
            is ModelError.QuotaExceeded -> QuotaExceeded
            is ModelError.TaskBudgetExceeded -> TaskBudget(e.limit)
            is ModelError.MonthlyBudgetExceeded -> MonthlyBudget(e.limit, e.used)
            is ModelError.TaskCostBudgetExceeded -> TaskCostBudget(e.limit, e.used, e.currency)
            is ModelError.ProactiveBudgetExceeded -> ProactiveBudget
            is ModelError.ModelNotFound -> ModelNotFound(e.model, if (e.detail.isEmpty()) "" else quoted(e.detail))
            is ModelError.ModelNotAvailable -> ModelNotAvailable(e.model)
            is ModelError.ToolsUnsupported -> ToolsUnsupported(e.model)
            is ModelError.ImageUnsupported -> ImageUnsupported(e.model, if (e.detail.isEmpty()) "" else quoted(e.detail))
            is ModelError.ContextTooLong -> ContextTooLong
            is ModelError.ContentRefused -> ContentRefused
            is ModelError.ReasoningEffortRejected -> ReasoningEffortRejected(quoted(e.detail))
            is ModelError.ServiceTierRejected -> ServiceTierRejected(if (e.detail.isBlank()) "" else quoted(e.detail))
            is ModelError.RateLimited -> ModelRateLimited
            is ModelError.Network -> Network(e.kind)
            is ModelError.Proxy -> when (e.failure) {
                ProxyFailure.Unreachable -> ProxyUnreachable
                ProxyFailure.AuthFailed -> ProxyAuthFailed
            }
            is ModelError.Server -> Server(e.status, safeServerDetail(e.detail))
            is ModelError.StreamCut -> StreamCut
            is ModelError.BadResponse -> BadResponse(e.detail, e.inStream)
            is ModelError.ChatGptLimitReached -> ChatGptLimitReached
            is ModelError.ChatGptNotEligible -> ChatGptNotEligible(if (e.detail.isEmpty()) "" else quoted(e.detail))
            is ModelError.SignInExpired -> SignInExpired(e.account)
            is ModelError.AccountPlanNotAllowed -> AccountPlanNotAllowed(e.account, if (e.detail.isEmpty()) "" else quoted(e.detail))
            is ModelError.ChainFailed -> ChainFailed(of(e.primary), e.entries.map { (name, err) ->
                ChainLink(name, chainErrorTag(err), err.message.orEmpty().lineSequence().firstOrNull().orEmpty().take(80))
            })
            is ModelError.GroupUnavailable -> GroupUnavailable(e.group, e.detail)
            is ModelError.GroupExhausted -> GroupExhausted(e.group, e.detail)
        }
    }
}

/** One link in the fallback chain: [tag] is a status code or fault name (e.g. "HTTP 429", "network"), [summary] is one line of this error's own wording (for diagnosis). */
data class ChainLink(val name: String, val tag: String, val summary: String)

/** Explanation for a guard stop. */
enum class GuardWhy { NoProgressUnresponsive, NoProgress, Circling, ReadLoop, TooManyFailures, SandboxLoop }

/** Failure code -> text. The UI installs [localized] at startup (resources by UI language); without it, use [fallback]'s text. */
object FailureTexts {
    @Volatile var localized: ((FailureCode) -> String)? = null

    fun text(code: FailureCode): String = localized?.invoke(code) ?: fallback(code)

    /** Coded failure outcome, with the explanation in the current language. */
    fun failed(code: FailureCode, kind: FailKind): TaskState.Failed = TaskState.Failed(text(code), kind, code)

    /** Text used when no UI translation is installed (CLI evaluation and unit tests recognise it by this). */
    fun fallback(code: FailureCode): String = when (code) {
        is FailureCode.StepLimit -> "Reached the ${code.maxSteps}-step limit; the task was not completed."
        FailureCode.CloseoutNoResult -> "Task progress was complete, but the model gave no result."
        is FailureCode.NoNewData -> "Read no new data ${code.limit} times in a row; the task has stopped."
        FailureCode.NoAnswer -> "The model stopped operating and gave no answer."
        FailureCode.ToolCallAsText -> "The server did not recognise the model's tool call; it came back as plain text and could not be executed."
        is FailureCode.ModelException -> "Model call error: ${code.detail}"
        is FailureCode.GuardStop -> "Stopped safely (${code.code.wire}): ${guardWhy(code.why)}."
        FailureCode.ModelAuth -> "The model service refused the request: the API Key is invalid or lacks permission. Check in Settings that the API Key is entered correctly and is allowed to use this model."
        FailureCode.IllegalHeader -> "The API Key contains unusable characters. In Settings > Models, paste only the key itself, without explanatory text, line breaks, or emoji."
        FailureCode.QuotaExceeded -> "The model account quota is used up; check the provider account balance or plan."
        is FailureCode.TaskBudget -> "Reached this task's budget of ${code.limit} tokens; the task was not completed."
        is FailureCode.MonthlyBudget -> "Reached this month's token budget of ${code.limit} tokens; the task was not completed. Raise or clear the monthly budget in Settings > Models > Token usage."
        is FailureCode.TaskCostBudget -> "Reached this task's cost budget of ${code.limit} ${code.currency}; the task was not completed. Raise or clear the per-run cost budget in Settings > Models > Token usage."
        FailureCode.ProactiveBudget -> "Proactive features reached today's budget. It resets automatically when the local date changes."
        is FailureCode.ModelNotFound -> {
            // A 404 does not necessarily mean a wrong model name (wrong address, or a gateway/relay saying something else): when there is server wording, quote it and do not assert the model does not exist
            val check = if (code.model.isEmpty()) "Check the model name and Base URL in Settings > Models."
                else "Go to Settings > Models and check the model name (enter the full model ID, e.g. a Gemini name like gemini-flash-latest) or switch to the matching preset."
            when {
                code.detail.isNotEmpty() ->
                    (if (code.model.isEmpty()) "" else "Calling model \"${code.model}\": ") +
                        "Server reply: ${code.detail}. The model name may be wrong, or the service is temporarily unavailable. $check"
                code.model.isEmpty() -> "That model could not be found. $check"
                else -> "Model \"${code.model}\" does not exist at this provider. $check"
            }
        }
        is FailureCode.ModelNotAvailable ->
            "Model \"${code.model.ifEmpty { "the current model" }}\" is not enabled for this account, or the account lacks permission. Go to Settings > Models to pick another model, or enable it in the provider console."
        is FailureCode.ToolsUnsupported ->
            "Model \"${code.model.ifEmpty { "the current model" }}\" does not support tool calls, and Shiina needs tools to work. Go to Settings > Models to pick a model that supports tool calls."
        is FailureCode.ImageUnsupported ->
            "Model \"${code.model.ifEmpty { "the current model" }}\" refused the attached image because it does not accept images, so Shiina could not read it." +
                (if (code.detail.isEmpty()) "" else " Server reply: ${code.detail}.") +
                " Set a vision-capable model in Settings > Models > Vision, or pick a main model that accepts images, then send the image again."
        FailureCode.ContextTooLong -> "The conversation exceeds the model's context length. Use a model with a longer context, or split the task into smaller pieces."
        FailureCode.ContentRefused -> "The model refused this content. Adjust the task description or switch models."
        is FailureCode.ReasoningEffortRejected ->
            "The model does not accept the selected thinking effort. Server reply: ${code.detail}. In Settings > Models, set thinking effort to the default or a server-supported level."
        is FailureCode.ServiceTierRejected ->
            "OpenAI does not accept the selected response speed." +
                (if (code.detail.isEmpty()) "" else "Server reply: ${code.detail}. ") +
                "Go to Settings > Models > Providers, open that model, and set response speed to the default or another available level."
        FailureCode.ModelRateLimited -> "The model service is rate-limiting; requests are still too frequent after retries. Try again later, or check the account's call-rate limits."
        is FailureCode.Network -> when (code.kind) {
            NetworkFailureKind.Dns ->
                "Could not find the model service's address (DNS lookup failed); still unreachable after retries. Check the network or Wi-Fi and the Base URL in Settings > Models."
            NetworkFailureKind.Timeout ->
                "The model service did not respond in time; still timing out after retries. Check the network, then try again later or shorten the task."
            NetworkFailureKind.Tls ->
                "The secure connection (TLS) to the model service failed after retries. Check the Base URL in Settings > Models, and the device clock, certificate, or captive-portal Wi-Fi."
            NetworkFailureKind.Refused ->
                "The model service refused the connection after retries. Check the Base URL and port in Settings > Models, or whether a proxy or firewall is blocking it."
            NetworkFailureKind.Other ->
                "Could not connect to the model service; still unreachable after retries. Check the network and Base URL."
        }
        FailureCode.ProxyUnreachable ->
            "Could not reach the network proxy, or the proxy did not forward this request; still unreachable after retries. Check that the proxy is on and that the address and port in Settings > Network proxy are correct; clear them if no proxy is needed."
        FailureCode.ProxyAuthFailed -> "The network proxy rejected the account or password (HTTP 407). In Settings > Network proxy, check the username and password in the proxy address."
        is FailureCode.Server ->
            if (code.detail != null) "Model service error (HTTP ${code.status}: ${code.detail}); please try again later."
            else "Model service error (HTTP ${code.status}); please try again later."
        FailureCode.StreamCut ->
            "The model's reply had not finished transmitting when the connection was broken upstream; still happening after retries. Common causes are an unstable network, or a relay/gateway idle timeout that is too short (easy to hit while the model thinks for a long time). Please try again later."
        is FailureCode.BadResponse -> {
            val head = if (code.detail.isEmpty()) "The model returned unparseable content" else "The model returned unparseable content: ${code.detail}"
            if (code.inStream) "$head. This happened mid-stream; still happening after retries, most likely a relay or provider hiccup. Please try again later, or switch models."
            else "$head. Check that the Base URL and API type match."
        }
        FailureCode.ChatGptLimitReached ->
            "ChatGPT quota is used up; try again later. Usage is in ChatGPT Settings > Usage (chatgpt.com/settings/usage); the Plus allowance every 5 hours is shared with other apps signed in with ChatGPT. You can also switch models for now."
        is FailureCode.ChatGptNotEligible ->
            "This account cannot use ChatGPT quota in other apps (needs Plus or Pro, and the region and account settings must allow it). ${if (code.detail.isEmpty()) "" else "Server note: ${code.detail}. "}You can switch models."
        is FailureCode.SignInExpired -> "${code.account} sign-in has expired; in Settings > Models, sign in with ${code.account} again."
        is FailureCode.AccountPlanNotAllowed ->
            "Your ${code.account} subscription tier cannot use this API (HTTP 403). ${if (code.detail.isEmpty()) "" else "Server note: ${code.detail}. "}Use a ${code.account} API Key instead, or pick another model in Settings > Models."
        is FailureCode.ChainFailed -> {
            // The main message is the main model's first error, followed by every chain model's status code and one-line summary (MK-1 batch 2)
            val trail = code.trail.joinToString("; ") { "\"${it.name}\"${it.tag}: ${it.summary}" }
            fallback(code.primary) + "This task tried the whole fallback chain; all failed: $trail."
        }
        is FailureCode.GroupUnavailable ->
            "Model group \"${code.group}\" has no available model${if (code.detail.isEmpty()) "" else " (${code.detail})"}. In Settings > Models, check that group members are enabled and meet the required capabilities, or try again later."
        is FailureCode.GroupExhausted ->
            "Every model in group \"${code.group}\" has hit its limit${if (code.detail.isEmpty()) "" else " (${code.detail})"}. Try again later or adjust the group settings."
        FailureCode.Cancelled -> "Cancelled"
        FailureCode.Aborted -> "Task interrupted abnormally"
    }

    private fun guardWhy(why: GuardWhy): String = when (why) {
        GuardWhy.NoProgressUnresponsive -> "This screen's controls cannot be read, taps and swipes on it do nothing; the app may not respond to Shiina's automation"
        GuardWhy.NoProgress -> "After many actions the screen never changed"
        GuardWhy.Circling -> "Kept returning to the same few screens without new progress"
        GuardWhy.ReadLoop -> "The page never changes, and repeated reads still cannot find the wanted content"
        GuardWhy.TooManyFailures -> "Actions keep failing"
        GuardWhy.SandboxLoop -> "Repeating the identical command still fails"
    }
}

/** Short label for each error in a chain-failure record: recognised ones use the HTTP status code, the rest the fault name. */
private fun chainErrorTag(e: ModelError): String = when (e) {
    is ModelError.Server -> " HTTP ${e.status}"
    is ModelError.RateLimited -> " HTTP 429"
    else -> " ${RetryPolicy.label(e)}"
}

internal fun safeServerDetail(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed.startsWith("<!", ignoreCase = true) ||
        trimmed.startsWith("<html", ignoreCase = true) ||
        trimmed.startsWith("<head", ignoreCase = true) ||
        trimmed.startsWith("<body", ignoreCase = true)
    ) return null
    val normalized = trimmed.replace(Regex("""\s+"""), " ")
    val masked = com.example.shiina.core.run.record.Redactor.text(normalized).trim()
    return masked.takeIf { it.isNotEmpty() }?.let(::quoted)
}

/** Server wording quoted mid-sentence: drop one trailing period (the original's own), since the quoting sentence adds its own; ellipses (truncation "..." markers) are left alone. */
private fun quoted(detail: String): String =
    when {
        detail.endsWith("..") -> detail
        detail.endsWith(".") -> detail.dropLast(1)
        else -> detail
    }
