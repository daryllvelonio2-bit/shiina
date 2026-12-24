package com.example.shiina.core.model.usage

import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.ModelRole
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.Usage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.time.Instant

/** Which purpose one call was made for. Storage records [key]; an unrecognized key (written by a future version) reads as [Other]. */
enum class UsagePurpose(val key: String) {
    Main("main"), Vision("vision"), Light("light"), Other("other"), Proactive("proactive");

    companion object {
        fun of(role: ModelRole): UsagePurpose = when (role) {
            ModelRole.Main -> Main
            ModelRole.Vision -> Vision
            ModelRole.Light -> Light
        }

        fun of(key: String): UsagePurpose = entries.firstOrNull { it.key == key } ?: Other
    }
}

/** Whose a model is and which purpose it was built for: carried verbatim when recording usage. [providerName] is the provider name at build time (kept even if the provider is later deleted). */
data class UsageSource(
    val providerId: String, val providerName: String, val model: String, val purpose: UsagePurpose,
    /** The tariff of the provider this model goes through (see [Tariffs]); null when there is no price list. */
    val tariff: Tariff? = null,
)

/**
 * Result of one logical call: a null [usage] means the provider reported no usage (or the call failed), and no tokens are estimated.
 * [httpAttempts] is how many inference requests this call actually sent; the two-parameter form stays for observers that do not care about request counts.
 */
fun interface UsageSink {
    fun record(source: UsageSource, usage: Usage?)

    fun record(source: UsageSource, usage: Usage?, httpAttempts: Int) = record(source, usage)
}

/**
 * Wrap a model with metering: every finished [ChatModel.complete] (and the streamed-text path) records one entry, tokens when successful with usage.
 * Every HTTP request an adapter resends for a compatible service counts toward the attempt count, while the final reply's tokens count once; a local failure that sent no request is not an HTTP request.
 * Transparent to callers: name and capabilities unchanged, exceptions rethrown as-is, streamed text still callbacks; a streamed-text model stays streamed when wrapped.
 * Accounting failures never affect the call.
 */
fun ChatModel.metered(
    source: UsageSource, sink: UsageSink,
    /**
     * Called before an adapter sends another request within the same call (compatibility retry, resend after a token refresh); the second parameter is how many requests this call already sent --
     * they are only booked when the call ends, so callers capping by count must add them themselves. Throwing stops the resend, and the call ends with this error.
     */
    beforeRetry: (UsageSource, Int) -> Unit = { _, _ -> },
    beforeCall: (UsageSource) -> Unit = {},
): ChatModel =
    if (this is StreamingChatModel) MeteredStreamingModel(this, source, sink, beforeCall, beforeRetry)
    else MeteredModel(this, source, sink, beforeCall, beforeRetry)

private open class MeteredModel(
    private val inner: ChatModel,
    protected val source: UsageSource,
    protected val sink: UsageSink,
    private val beforeCall: (UsageSource) -> Unit,
    private val beforeRetry: (UsageSource, Int) -> Unit,
) : ChatModel {
    override val capabilities get() = inner.capabilities
    override val name: String get() = inner.name
    override val providerName: String get() = source.providerName.ifBlank { source.providerId }

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        counted(system, messages, tools) { inner.complete(system, messages, tools) }

    protected suspend fun counted(system: String, messages: List<Message>, tools: List<ToolSpec>, call: suspend () -> ModelReply): ModelReply {
        // Calls made within a run are also booked under that run (see RunUsageTally)
        val context = currentCoroutineContext()
        val tally = context[RunUsageTally]
        val conversation = context[ConversationMeter]
        // On rejection, build no request counter, call no adapter, and record no nonexistent logical call.
        // IMP-187: the monthly cap is checked too, so a run started below the
        // cap still stops mid-run instead of overshooting the month.
        tally?.checkBudget()
        tally?.checkMonthly()
        beforeCall(source)
        val step = context[ConversationMeter.MainRequest]?.step
        if (step != null && conversation != null) {
            runCatching { conversation.request(RequestComposition.estimate(name, step, capabilities.contextTokens, system, tools, messages)) }
        }
        val attempts = ModelHttpAttempts { started -> beforeRetry(source, started) }
        val startedAt = tally?.cost?.let { Instant.now() }
        val reply = try {
            withContext(attempts) { call() }
        } catch (e: Throwable) {
            runCatching { conversation?.record(null, attempts.started, main = step != null) }
            note(null, tally, attempts.started, startedAt)
            throw e
        }
        runCatching { conversation?.record(reply.usage, attempts.started, main = step != null) }
        note(reply.usage, tally, attempts.started, startedAt)
        return reply
    }

    private fun note(usage: Usage?, tally: RunUsageTally?, httpAttempts: Int, startedAt: Instant?) {
        runCatching { sink.record(source, usage, httpAttempts) }
        tally?.add(usage, httpAttempts)
        if (startedAt != null) tally?.cost?.add(source.tariff, source.model, startedAt, usage, httpAttempts)
    }
}

private class MeteredStreamingModel(
    private val inner: StreamingChatModel,
    source: UsageSource,
    sink: UsageSink,
    beforeCall: (UsageSource) -> Unit,
    beforeRetry: (UsageSource, Int) -> Unit,
) : MeteredModel(inner, source, sink, beforeCall, beforeRetry), StreamingChatModel {
    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply = counted(system, messages, tools) { inner.completeStreaming(system, messages, tools, onText) }
}
