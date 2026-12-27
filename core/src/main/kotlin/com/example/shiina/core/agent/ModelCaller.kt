package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.run.trace.RunTrace
import com.example.shiina.core.action.ConfirmDecision
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.LeakedToolMarkup
import com.example.shiina.core.model.ModelNeed
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.SingleToolCall
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.Usage
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.parseArgs
import kotlinx.coroutines.CancellationException
import com.example.shiina.core.model.usage.ConversationMeter
import com.example.shiina.core.model.usage.RunUsageTally
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One model call: history is append-only, compacting once only when the estimate crosses the trigger ([ContextCompressor], full history untouched), retrying transient main-model failures by [retry], and resending harder-compacted on context-too-long,
 * splitting between large and small models by [router] when lightSteps is on (a lightweight-model error is not retried; this step goes straight to the main model). [reset] at each task start.
 *
 * Both the main and lightweight models may be model groups ([ModelPool]): one call picks a member by capability and policy, failures switch to the next by [FailoverPolicy];
 * each member has its own compaction state and usage anchor, and switching members uses [viewFor] to strip other models' private data.
 */
internal class ModelCaller(
    private val model: ChatModel,
    private val tools: ToolDispatcher,
    private val router: ModelRouter?,
    private val flags: SpeedFlags,
    private val retry: RetryPolicy,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
    private val autonomous: Boolean = false,
    private val trace: RunTrace? = null,
    /** Main-model fallback (project 3): when the main model fails this step and [Failover] says switch, take over in order; none by default, behaviour as before. */
    private val fallbacks: List<ChatModel> = emptyList(),
    /** Per-session manual context window (tokens, clamped to [SessionContextWindow.MAX_TOKENS]); null = each model's own window. */
    private val contextWindowOverride: Int? = null,
    /** IMP-187: live price tables for per-run cost caps (tariff id -> table); empty map = no fetch. */
    private val priceBook: suspend () -> Map<String, com.example.shiina.core.model.usage.PriceTable?> = { emptyMap() },
    /**
     * IMP-105: live sub-status for retries/failovers ("Retrying (1/3) in 2s…",
     * "Switching to X…"). The loop tags it onto TaskState.Running; null clears.
     * Invoked before each retry wait (with the wait) and before each model switch;
     * cleared on success/terminal throw via the caller's finally. Default no-op.
     */
    private val subStatus: ((SubStatus?) -> Unit)? = null,
) {
    /** One compaction state per model: its own context and its own sent history, so lightweight-model compaction never drags in the main model's request prefix. */
    private val compressors = java.util.IdentityHashMap<ChatModel, ContextCompressor>()
    private fun compressorFor(m: ChatModel) =
        compressors.getOrPut(m) { ContextCompressor(tools.index,
            diffScreens = tools.inlineScreen, triggerOverride = m.capabilities.compactionTriggerTokens,
            foldEvery = m.capabilities.compactionEveryRounds, maxOutput = m.capabilities.maxOutputTokens) }
    private val compactions = java.util.IdentityHashMap<ChatModel, CompactionState>()
    /** Time already waited for retries in this task (against [RetryPolicy.taskWaitBudgetMs]). */
    private var taskRetryWaitMs = 0L

    /** Main-model chain: [model] plus fallbacks. After switching, the rest of this task uses it (like disabling the lightweight model); [reset] returns to the main model. */
    private val chain: List<ChatModel> = listOf(model) + fallbacks
    private var chainIndex = 0

    /** This task's main model's first error, and each chain model's first error (used for the whole-chain-failed wording, MK-1 batch 2); [reset] clears. */
    private var headError: ModelError? = null
    private val trialLog = ArrayList<Pair<Int, ModelError>>()
    /** Chain indexes skipped for rate-limit cooling in this task and not yet revisited ([ModelRetry.skipCooling]); [reset] clears. */
    private val skippedCooling = ArrayList<Int>()

    /** Model actually used by the latest main-model call: the fallback after switching; [routed] books against it. */
    var lastMainUsed: ChatModel = model
        private set

    /** This task's system prompt: assembled at start from the same tool list sent to the model ([SystemPrompt.assemble]), fixed within the task. */
    var systemPrompt: String = ""

    /**
     * Spawned child runs set this: their main requests must not overwrite the
     * parent conversation's latest context (they inherit the parent's
     * coroutine context, meter included). Totals still record as auxiliary.
     */
    @Volatile var suppressConversationMeter: Boolean = false

    /** Plugin prompt hook: the assembled system prompt passes through it before being sent; null sends as-is. */
    var promptTransform: (suspend (String) -> String)? = null

    /** Time spent by the latest call before its successful request (failed requests, backoff, member switches); counted from the first request actually sent. */
    var lastRetryWaitMs = 0L
        private set

    /** Which model gave each reply already in history (by message identity); switching models strips other models' private data by it. Unrecorded replies (already in history before the task started) count as main-model replies. */
    private val producers = java.util.IdentityHashMap<Message, ChatModel>()

    /** Replies carrying actual usage (by message identity) and their model are the request-size anchors ([UsageMeter]); cleared when compaction rewrites the prefix. */
    private val anchors = java.util.IdentityHashMap<Message, Pair<ChatModel, UsageMeter.Anchor>>()
    /** Each model's latest request fixed-overhead estimate; recorded into the anchor with usage when a reply enters history. */
    private val lastOverhead = java.util.IdentityHashMap<ChatModel, Int>()

    fun reset(prompt: String) {
        systemPrompt = prompt
        compactions.clear()
        taskRetryWaitMs = 0
        chainIndex = 0
        headError = null
        trialLog.clear()
        skippedCooling.clear()
        lastMainUsed = model
        compressors.values.forEach { it.forget() }
        producers.clear()
        anchors.clear()
        lastOverhead.clear()
    }

    /** A reply entered history: record which model gave it; with actual usage, record it as a context-size anchor. */
    fun noteReply(m: Message, used: ChatModel, usage: Usage?) {
        if (m.role == Role.Assistant) producers[m] = used
        val overhead = lastOverhead[used]
        if (usage != null && overhead != null) anchors[m] = used to UsageMeter.Anchor(usage, overhead)
    }

    /** Whole-request size sent to [using]: anchor on its latest reply carrying actual usage, otherwise estimate in full (see [UsageMeter]). */
    private fun requestTokens(messages: List<Message>, using: ChatModel, overhead: Int, scale: Double): Int =
        UsageMeter.of(messages, overhead, scale) { m -> anchors[m]?.takeIf { it.first === using }?.second }

    /** Whether the split is active in this task: switch on, lightweight model can take phone steps, not disabled by an unrecoverable error. */
    private val routing: Boolean get() = flags.lightSteps && router?.active == true

    /** When the split is on, record each call's model and role in the run record (also after disabling, for comparison). */
    val recordRoles: Boolean get() = flags.lightSteps && router != null

    fun roleOf(m: ChatModel) = if (router?.isLight(m) == true) ROLE_LIGHT else ROLE_MAIN

    /** Which model group this call's member belongs to; null for a single model. Subtasks without a router fall back to the main pool. */
    fun groupOf(m: ChatModel): String? {
        router?.groupOf(m)?.let { return it }
        val mainPool = model.asPool()
        return if (mainPool === m || mainPool.owns(m)) mainPool.groupName else null
    }

    /**
     * Pick a model by [router]. When the lightweight model errors, calls no tools (a call-less reply is the final answer, given only by the main model), or wants to give up, confirm, hand over, follow up, or do something irreversible,
     * its reply is not executed (usage recorded as [ROLE_LIGHT_REJECTED]); this step re-asks the main model, reporting the new ask time via [restarted] before re-asking.
     * Returns the reply and the model actually used.
     */
    suspend fun routed(
        history: List<Message>, specs: List<ToolSpec>, track: StepTrack, step: Int, restarted: (Long) -> Unit,
        onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        val r = router?.takeIf { routing } ?: return askRouted(history, specs, step, onText = onText)
        val picked = r.pick(track.context(step, history.any { m -> m.parts.any { it is Part.Image } }).copy(userSpoke = userSpokeSinceReply(history)))
        if (!r.isLight(picked)) return askRouted(history, specs, step, onText = onText)
        // The lightweight model's context may be smaller: its too-long reports and fold amounts never drag in the main model (compaction state is per-model)
        val asked = now()
        val light = try {
            complete(history, specs, picked.asPool(), RetryPolicy.NONE, step, onText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError.TaskBudgetExceeded) {
            // The whole run shares one budget; after a lightweight failure the main model cannot be re-asked.
            throw e
        } catch (e: ModelError.MonthlyBudgetExceeded) {
            // IMP-187: the monthly cap is run-wide too; the main model cannot help.
            throw e
        } catch (e: ModelError.TaskCostBudgetExceeded) {
            throw e
        } catch (e: Exception) {
            // Key, quota, model name, or the request itself is wrong - retries will not help: all remaining steps of this task use the main model
            if (e is ModelError.Auth || e is ModelError.IllegalHeader || e is ModelError.QuotaExceeded || e is ModelError.ModelNotFound ||
                e is ModelError.ModelNotAvailable || e is ModelError.ToolsUnsupported || e is ModelError.ImageUnsupported ||
                e is ModelError.ChatGptLimitReached || e is ModelError.ChatGptNotEligible || e is ModelError.SignInExpired || e is ModelError.AccountPlanNotAllowed ||
                e is ModelError.GroupUnavailable || e is ModelError.GroupExhausted ||
                (e is ModelError.Server && e.status in 400..499)) r.disable()
            null
        }
        val first = light?.first?.parts?.firstActionCall()
        if (light != null && first != null && !needsMain(first)) return light
        r.noteTrouble()
        val reply = light?.first
        val used = light?.second
        val text = reply?.parts?.filterIsInstance<Part.Text>()?.joinToString("") { it.text }?.trim().orEmpty()
        emit(RunEvent.ModelReply(
            now(), step, RunEvent.clip(Redactor.text(text)), first?.name, first?.let { Redactor.args(tools.verb(it.name), it.argsJson, secretField = true) },
            reply?.usage?.inputTokens, reply?.usage?.outputTokens, reply?.usage?.cachedInputTokens, now() - asked,
            used?.name ?: picked.name, ROLE_LIGHT_REJECTED, group = r.groupOf(picked),
            thinking = reply?.let { RunEvent.thinkingText(it.parts) }, // CHAT-DEBUG
        ))
        emit(RunEvent.State(now(), "light_to_main", first?.name ?: if (light == null) "light_error" else "no_tool"))
        onText?.invoke("")
        restarted(now())
        return askRouted(history, specs, step, onText = onText)
    }

    /** The user's own words after the last model reply (a steer, see [Author.User]); the opening sentence sits before the first reply and does not count. */
    private fun userSpokeSinceReply(history: List<Message>): Boolean {
        val last = history.indexOfLast { it.role == Role.Assistant }
        return last >= 0 && (last + 1 until history.size).any { history[it].author == Author.User }
    }

    private fun needsMain(call: Part.ToolCall): Boolean =
        ModelRouter.mainOnly(call.name, tools.verb(call.name)) ||
            (!autonomous && ConfirmDecision.mayBeIrreversible(tools, call.name, parseArgs(call.argsJson)))

    /**
     * Ask [using] (the main model by default): send the compressed copy of the history view prepared for it ([viewFor]).
     * Asking the main model walks the main-model chain: when [complete] gives up (retries exhausted or unretryable) and [Failover] says switch, switch to the next in the chain and ask again;
     * when the chain is exhausted or [Failover] says no switch, throw as-is with failure wording matching the no-fallback case. Other models are asked singly as before.
     * Chain models still in rate-limit cooldown are skipped in favour of later ones, sharing [ModelRetry.skipCooling] with the foreground [RetryingChatModel].
     */
    suspend fun ask(history: List<Message>, specs: List<ToolSpec>, step: Int, using: ChatModel = model, onText: ((String) -> Unit)? = null): ModelReply =
        askRouted(history, specs, step, using, onText).first

    /** Like [ask], but returns the model that actually answered (any member when grouped). Asking the main model likewise walks the main-model chain. */
    suspend fun askRouted(
        history: List<Message>, specs: List<ToolSpec>, step: Int, using: ChatModel = model, onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        if (using !== model) return complete(viewFor(history, using), specs, using.asPool(), retry, step, onText)
        // Wording when the whole chain fails (MK-1 batch 2): led by the main model's first error, with where each fallback went wrong attached (see [terminalError]);
        // when only one model was tried, deliver as-is, matching the no-fallback case. Record each error in [trialLog] first at every step: after switching,
        // later steps start from the fallback directly, and only this record can reassemble the whole-chain wording since the main model's error is no longer at hand.
        while (true) {
            val current = chain[chainIndex]
            // Same rule as the foreground ([ModelRetry.skipCooling]): it is still in rate-limit cooldown and the wait exceeds the switch threshold,
            // and among later unasked models some need a shorter wait, so ask those first; if none of them answer, come back to it
            val untried = (chainIndex + 1 until chain.size).filter { i -> trialLog.none { it.first == i } }
            if (ModelRetry.skipCooling(current, untried.map { chain[it] })) {
                skippedCooling += chainIndex
                emit(RunEvent.State(now(), "model_switch", "${current.name} -> ${chain[untried.first()].name} cooling"))
                chainIndex = untried.first()
                continue
            }
            try {
                val result = complete(
                    viewFor(history, current), specs, current.asPool(), retry, step, onText,
                    hasFallback = chainIndex + 1 < chain.size,
                )
                lastMainUsed = result.second
                return result
            } catch (e: ModelError) {
                val err = imageRefusalOf(e, current, history)
                if (trialLog.none { it.first == chainIndex }) trialLog += chainIndex to err
                if (chainIndex == 0 && headError == null) headError = err
                val next = Failover.nextIndex(err, chainIndex, chain.size)
                    // Chain exhausted: revisit the cooling-skipped ones; switch to them only when this error permits failover to them
                    ?: skippedCooling.firstOrNull { Failover.nextIndex(err, it - 1, it + 1) == it }
                        ?.also { skippedCooling.remove(it) }
                    ?: throw terminalError(err)
                onText?.invoke("")
                emit(RunEvent.State(now(), "model_switch", "${current.name} -> ${chain[next].name} ${RetryPolicy.label(err)}${errorDetail(err)}"))
                subStatus?.invoke(SubStatus.SwitchingModel(current.name, chain[next].name))
                chainIndex = next
            }
        }
    }

    /**
     * Safety net for adapters that surface an image refusal as a generic HTTP 400 [ModelError.Server]:
     * a request that carried images and failed 4xx with the server's own words mentioning image/vision
     * is an image refusal — another model may accept it, and the user-facing wording must say so plainly.
     * Errors already classified ([ModelError.ImageUnsupported] included) pass through unchanged.
     */
    private fun imageRefusalOf(e: ModelError, current: ChatModel, history: List<Message>): ModelError {
        if (e is ModelError.ImageUnsupported) return e
        val server = e as? ModelError.Server ?: return e
        if (server.status !in 400..499) return e
        if (history.none { m -> m.parts.any { it is Part.Image } }) return e
        val said = (server.detail ?: e.message.orEmpty()).lowercase()
        if ("image" !in said && "vision" !in said && "multimodal" !in said) return e
        return ModelError.ImageUnsupported(current.name, server.detail.orEmpty())
    }

    /** No more switching in the chain; decide which error to deliver: a task-budget error as-is; a single tried model as-is; a whole tried chain wrapped as [ModelError.ChainFailed]. */
    private fun terminalError(e: ModelError): ModelError {
        // When the current error is itself a task-budget error it wins; otherwise an earlier budget error in the chain beats wrapping (review T-1112-74a8f2 D1): budget errors are never wrapped in ChainFailed, delivered as-is
        if (e is ModelError.TaskBudgetExceeded) return e
        if (e is ModelError.MonthlyBudgetExceeded) return e
        if (e is ModelError.TaskCostBudgetExceeded) return e
        trialLog.map { it.second }.firstOrNull { it is ModelError.TaskBudgetExceeded }?.let { return it }
        trialLog.map { it.second }.firstOrNull { it is ModelError.MonthlyBudgetExceeded }?.let { return it }
        trialLog.map { it.second }.firstOrNull { it is ModelError.TaskCostBudgetExceeded }?.let { return it }
        return if (trialLog.size < 2) e
        else ModelError.ChainFailed(headError ?: e, trialLog.map { (index, err) -> chain[index].name to err })
    }

    /**
     * History sent to [to]: replies not given by [to] lose thinking content and call private data (those may only go back verbatim to the model that produced them).
     * Replies with no recorded source count as main-model replies: kept for the main model (or a group containing it), stripped for the lightweight model or fallbacks. Only field presence matters, not provider.
     */
    private fun viewFor(history: List<Message>, to: ChatModel): List<Message> {
        if (producers.isEmpty() && to === model) return history
        return history.map { m ->
            val from = producers[m]
            val foreign = m.role == Role.Assistant && (from?.let { !belongsTo(to, it) } ?: !belongsTo(to, model))
            if (!foreign || m.parts.none { it is Part.Thinking || (it is Part.ToolCall && it.opaque != null) }) m
            else m.copy(parts = m.parts.mapNotNull { p ->
                when {
                    p is Part.Thinking -> null
                    p is Part.ToolCall && p.opaque != null -> p.copy(opaque = null)
                    else -> p
                }
            })
        }
    }

    /** Whether [from] is a member of [to]'s pool; single models compare by identity. */
    private fun belongsTo(to: ChatModel, from: ChatModel): Boolean =
        (to as? ModelPool)?.owns(from) ?: (to === from)

    /** The moment the first request was actually sent in this call; kept across member switches, wait durations count from it. */
    private class AttemptClock { var firstAttemptAt: Long? = null }

    /**
     * One call: members ordered by policy, tried in turn; on success return the reply and the model actually used.
     * With multiple group candidates, each member retries at most once, leaving chances for the next; a single model keeps its original retry count.
     * When a rate limit needs a long wait ([ModelRetry]) and more members follow, do not wait - switch directly; for the last member see [hasFallback] (whether the main-model chain still has fallbacks, given by [askRouted]).
     */
    private suspend fun complete(
        history: List<Message>, specs: List<ToolSpec>, pool: ModelPool, policy: RetryPolicy, step: Int,
        onText: ((String) -> Unit)? = null, hasFallback: Boolean = false,
    ): Pair<ModelReply, ChatModel> {
        lastRetryWaitMs = 0
        // IMP-187: hard per-run cost cap (high estimate end, tariffed models
        // only). Refuse before any member is tried; a missing price table
        // leaves the run uncapped for cost. Token/monthly caps are enforced
        // read-only in the tally before every request (see MeteredModel).
        val tally = currentCoroutineContext()[RunUsageTally]
        // IMP-187 verify: checkCost's counted-part rule applies even when the
        // estimate is partial (e.g. after a retry); gating on !isPartial()
        // here would disable the hard cap for the rest of the run.
        if (tally != null && tally.costBudget != null && tally.cost != null) {
            val tables = runCatching { priceBook() }.getOrDefault(emptyMap())
            tally.checkCost(tables)
        }
        // A single-model pool ignores selection criteria: no need to estimate the whole history for it (expensive in long conversations)
        val candidates = if (pool is SingleMemberPool) pool.members else pool.ordered(needOf(history, specs))
        if (candidates.isEmpty()) throw ModelError.GroupUnavailable(pool.groupName ?: "", "no available member")
        val clock = AttemptClock()
        var last: Throwable? = null
        for ((index, member) in candidates.withIndex()) {
            val using = member.model
            val memberBegan = now()
            try {
                val reply = attemptMember(
                    viewFor(history, using), specs, using, policy, step, onText, clock,
                    maxRetries = if (candidates.size > 1) minOf(policy.maxRetries, 1) else policy.maxRetries,
                    hasNext = index < candidates.lastIndex || hasFallback,
                )
                pool.noteResult(member, now() - memberBegan, null)
                return reply to using
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError) {
                last = e
                pool.noteResult(member, now() - memberBegan, e)
                if (!FailoverPolicy.canFailover(e) || index == candidates.lastIndex) throw e
                onText?.invoke("")
                val next = candidates.getOrNull(index + 1)
                emit(RunEvent.State(
                    now(), "model_route",
                    "${pool.groupName ?: "group"} ${member.label} -> ${next?.label ?: "-"} ${RetryPolicy.label(e)}",
                ))
                subStatus?.invoke(SubStatus.SwitchingModel(member.label, next?.label))
            } catch (e: Exception) {
                last = e
                pool.noteResult(member, now() - memberBegan, e)
                if (index == candidates.lastIndex) throw e
                onText?.invoke("")
            }
        }
        throw last ?: ModelError.GroupUnavailable(pool.groupName ?: "")
    }

    /** One complete attempt against [using]: compact, send, same-member retries, harder compaction on too-long. [hasNext]: after it gives up, a next group member or chain fallback remains to switch to. */
    private suspend fun attemptMember(
        history: List<Message>, specs: List<ToolSpec>, using: ChatModel, policy: RetryPolicy, step: Int,
        onText: ((String) -> Unit)?, clock: AttemptClock, maxRetries: Int, hasNext: Boolean,
    ): ModelReply {
        val retrier = ModelRetry(policy, maxRetries, hasNext)
        val overhead = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        val contextTokens = SessionContextWindow.effective(using.capabilities.contextTokens, contextWindowOverride)
        val compressor = compressorFor(using)
        var compaction = compactions[using] ?: CompactionState()
        var overflowRetried = false
        var overflowRewrote = false
        while (true) {
            val current = ContextRecovery.ensure(history, compressor.current(history, contextTokens))
            val currentTokens = requestTokens(current, using, overhead, compressor.scale)
            val raw = compressor.compress(history, contextTokens, currentTokens, compaction.aggressive, overhead, using.capabilities.maxImages)
            if (raw.rewritten) anchors.clear()
            val restored = ContextRecovery.ensure(history, raw.messages)
            val sent = if (restored === raw.messages) raw else raw.copy(messages = restored, estimate = TokenEstimate.of(restored))
            val (next, report) = CompactionPolicy.sent(compaction, sent.foldedSteps)
            if (report) emit(RunEvent.Compressed(now(), sent.foldedSteps))
            compaction = next
            compactions[using] = compaction
            try {
                // When a diff's base was trimmed or folded away, the next write operation must send in full
                if (tools.inlineScreen) tools.setVisibleObservations(visibleReads(sent.messages))
                // After a 429, wait out the global cooldown window before sending (immediate return when not cooling, zero cost)
                ModelRetry.beforeSend(using)
                // Counted from the first request sent: failed requests, backoff, and member switches all count as retry waiting; preparation before the first send does not
                val sentAt = now()
                lastRetryWaitMs = clock.firstAttemptAt?.let { sentAt - it } ?: 0L
                if (clock.firstAttemptAt == null) clock.firstAttemptAt = sentAt
                // The main loop executes only the first tool call each turn (the rest get parallel_tool_call_skipped): adapters should disable parallel calls on supporting protocols
                // P18: leaked tool-call markup is repaired here for every adapter (OpenAI-compat
                // adapters already repair; repair() is a no-op without markers, so this is safe
                // to apply uniformly at the single choke point all adapters pass through).
                suspend fun invokeModel(): ModelReply = withContext(SingleToolCall()) {
                    val prompt = promptTransform?.invoke(systemPrompt) ?: systemPrompt
                    val raw = if (onText == null) using.complete(prompt, sent.messages, specs)
                    else if (using is StreamingChatModel) using.completeStreaming(prompt, sent.messages, specs, onText)
                    else using.complete(prompt, sent.messages, specs).also { result ->
                        result.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                            .takeIf(String::isNotEmpty)?.let(onText)
                    }
                    LeakedToolMarkup.repair(raw)
                }
                suspend fun send(): ModelReply =
                    if (!suppressConversationMeter && currentCoroutineContext()[ConversationMeter] != null && roleOf(using) == ROLE_MAIN)
                        withContext(ConversationMeter.MainRequest(step)) { invokeModel() }
                    else invokeModel()
                val reply = if (trace == null) send() else {
                    val change = when {
                        overflowRewrote -> "overflow_compaction folded=" + raw.foldedSteps
                        raw.rewritten && current != sent.messages -> "history_rewritten folded=" + raw.foldedSteps
                        else -> null
                    }
                    overflowRewrote = false
                    trace.modelCall(step, using, tools::verb, change, sent.messages) { send() }
                }
                return reply.also { r ->
                    // IMP-105: the retry countdown ends with this reply — clear it so the UI falls back to the outer label.
                    subStatus?.invoke(null)
                    ModelRetry.succeeded(using)
                    lastOverhead[using] = overhead
                    r.usage?.let { compressor.calibrate(sent.estimate + overhead, it.inputTokens) }
                }
            } catch (e: ModelError.ContextTooLong) {
                onText?.invoke("")
                val (after, again) = CompactionPolicy.overflow(compaction, overflowRetried) {
                    compressor.overflow(history, contextTokens, overhead)
                }
                compaction = after
                compactions[using] = compaction
                overflowRetried = true
                if (again) { anchors.clear(); overflowRewrote = true }
                if (!again) throw e
            } catch (e: ModelError) {
                onText?.invoke("")
                // A network timeout or HTTP 503 on an image-carrying request is the payload or
                // image backend talking, not a blip: with another model waiting, fail over at
                // once instead of repeating the same send on this model. No next model -> retries below.
                if ((e is ModelError.Network || (e is ModelError.Server && e.status == 503)) && hasNext &&
                    sent.messages.any { m -> m.parts.any { it is Part.Image } }
                ) throw e
                // Rate limits go into global cooldown, the rest back off, sharing [ModelRetry] with the foreground
                val wait = retrier.waitAfter(e, using, taskRetryWaitMs) ?: throw e
                taskRetryWaitMs += wait
                emit(RunEvent.State(now(), "model_retry", "${roleOf(using)} ${RetryPolicy.label(e)} #${retrier.retries} ${wait}ms${errorDetail(e)}"))
                // IMP-105: live countdown while the backoff/cooldown wait runs
                // (attempt = this retry's 1-based number, max = this member's retry cap).
                subStatus?.invoke(SubStatus.Retrying(retrier.retries, maxRetries, wait))
                // Cancelling the task while waiting ends it here
                retrier.pause(e, wait)
            }
        }
    }

    /** This request's requirements on a member: tools needed or not, images present or not, estimated size. */
    private fun needOf(history: List<Message>, specs: List<ToolSpec>): ModelNeed {
        val images = history.sumOf { m -> m.parts.count { it is Part.Image } }
        val overhead = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        return ModelNeed(
            toolCalls = specs.isNotEmpty(), images = images,
            estimatedTokens = TokenEstimate.of(history) + overhead,
        )
    }

    private fun errorDetail(e: ModelError): String {
        val raw = when (e) {
            is ModelError.Server -> safeServerDetail(e.detail)
            is ModelError.ModelNotFound -> safeServerDetail(e.detail)
            is ModelError.ImageUnsupported -> safeServerDetail(e.detail)
            else -> null
        }
        return raw?.take(MAX_EVENT_ERROR_CHARS)?.let { ": $it" }.orEmpty()
    }

    companion object {
        private const val MAX_EVENT_ERROR_CHARS = 120
        /** Value of [RunEvent.ModelReply.role]; null when the split is inactive. */
        const val ROLE_MAIN = "main"
        const val ROLE_LIGHT = "light"
        /** The lightweight model's reply was not executed and this step re-asked the main model; still one model call, usage recorded. */
        const val ROLE_LIGHT_REJECTED = "light_rejected"
    }
}

/** Reads still fully visible in the sent history (by id): read results carrying element lists and action results carrying screen objects. */
internal fun visibleReads(messages: List<Message>): Set<String> {
    val out = HashSet<String>()
    for (m in messages) for (p in m.parts) {
        if (p !is Part.ToolResult) continue
        val obj = try { Json.parseToJsonElement(p.content) as? JsonObject } catch (e: SerializationException) { null } ?: continue
        val shown = (obj["screen"] as? JsonObject) ?: obj.takeIf(ScreenElementTable::hasRows) ?: continue
        (shown["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let(out::add)
    }
    return out
}
