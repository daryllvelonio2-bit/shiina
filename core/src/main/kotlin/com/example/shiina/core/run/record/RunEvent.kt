package com.example.shiina.core.run.record

import com.example.shiina.core.learn.replay.Anchors
import com.example.shiina.core.learn.replay.Selector
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.usage.TaskCost
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.example.shiina.core.screen.observation.InputHints
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.screen.observation.Trust

/** One event in a run record; persisted as one line of events.jsonl, with the `type` field distinguishing kinds. */
@Serializable
sealed interface RunEvent {
    val atMs: Long

    /** Before/after frames of an executed screen action. Missing images stay null; a neighboring screenshot is never passed off as one; unrelated to route replay. */
    @Serializable @SerialName("task_playback")
    data class TaskPlayback(
        override val atMs: Long, val step: Int, val tool: String, val callId: String,
        val beforeId: Int?, val afterId: Int?, val mark: PlaybackMark? = null,
        val succeeded: Boolean = true, val source: String = "model",
    ) : RunEvent

    /** [origin] [origin] is who started this run (the lowercase name of `RunOrigin`); phone-started runs are not written. Both null when neither budget is limited. */
    @Serializable @SerialName("task_started")
    data class TaskStarted(
        override val atMs: Long, val goal: String, val model: String,
        val origin: String? = null, val stepLimit: Int? = null, val tokenBudget: Long? = null,
    ) : RunEvent

    /** Summary of this task's system prompt and tool definitions sent to the model ([com.example.shiina.core.prompt.PromptVersion]). */
    @Serializable @SerialName("prompt_version")
    data class PromptVersion(override val atMs: Long, val hash: String) : RunEvent

    /** Count or boundary progress; [total] is null when the total is unknown, [boundary] is the latest confirmed position, date, or entry. */
    @Serializable
    data class Progress(val name: String, val done: Int? = null, val total: Int? = null, val boundary: String? = null)

    /**
     * [fallback] [fallback] means no criteria could be listed, and [criteria] is just the user's own words. In-progress updates reuse this event too:
     * [progress] [progress] is the latest confirmed count/boundary, [complete] means every criterion is met or the count reached, and the main loop finishes on it.
     */
    @Serializable @SerialName("criteria")
    data class Criteria(
        override val atMs: Long,
        val criteria: List<String>,
        val ambiguities: List<String>,
        val kind: String = "",
        val fallback: Boolean = false,
        val progress: Progress? = null,
        val complete: Boolean = false,
        val confirmedIds: Set<Int>? = null,
    ) : RunEvent

    /** [tool]/[argsJson] [tool]/[argsJson] is the one call actually executed this turn; arguments are already redacted. */
    @Serializable @SerialName("model_reply")
    data class ModelReply(
        override val atMs: Long,
        val step: Int,
        val text: String,
        val tool: String?,
        val argsJson: String?,
        val inputTokens: Int?,
        val outputTokens: Int?,
        val cachedTokens: Int?,
        /** From the last request being sent until the reply completes; earlier failed requests and backoff are recorded separately in [retryWaitMs]. */
        val latencyMs: Long = 0,
        /** The model this call actually used; null = the main model. */
        val model: String? = null,
        /** When the main/light model split took effect: main / light / light_rejected (the light model's reply was not executed; the main model was asked instead); otherwise null. */
        val role: String? = null,
        /** Which model group the actual answering member belongs to; null for a single model. */
        val group: String? = null,
        /** Time spent before retrying: the failed requests plus backoff waits. */
        val retryWaitMs: Long = 0,
        /**
         * When the reply arrived: the UI shows this step's explanation, task, or answer from this moment (recorded after a reply carrying a call finishes executing; [atMs] is later than it).
         * Reassigned light-model replies and old records do not have it.
         */
        val repliedAtMs: Long? = null,
        // CHAT-DEBUG: readable thinking ([Part.Thinking] text, redacted/clipped via [thinkingText]);
        // null for old records, providers with no readable thinking, and opaque/redacted blocks
        // (signatures are deliberately never stored). Remove with the debug/ cleanup.
        val thinking: String? = null,
    ) : RunEvent {
        /** This reply really drove this step (a reassigned light-model reply does not count). */
        val acted: Boolean get() = role != "light_rejected"
    }

    /** [resultJson] [resultJson] contains the guard verdict and is recorded whole; only beyond [MAX_RESULT] characters is it truncated with a marker left. */
    @Serializable @SerialName("tool_result")
    data class ToolResult(
        override val atMs: Long,
        val step: Int,
        val tool: String,
        val resultJson: String,
        val changed: Boolean?,
        val screenshotId: Int?,
        /** Tool execution time, including waiting for the UI to settle inside the port; excluding waiting for the user (confirmation, follow-up questions, takeover). */
        val durationMs: Long = 0,
        /** Of that, the part waiting for the UI to settle (when the port can report it), plus time deliberately paused for pacing (dwell topped up when a web page was turned before being viewed long enough). */
        val waitMs: Long = 0,
        /** model | batch | replay | script(web_script model | batch | replay | script (actions inside web_script) */
        val source: String = "model",
        /** This model call's id; routes pair an action with its result by it. */
        val callId: String? = null,
        /** This step's duration, broken down (only for calls through the execution entry point; omitted when all zero). */
        val timing: StepTiming? = null,
    ) : RunEvent

    /** A replay route reached step [step]/[total]; [matched] false means control was handed back to the model here. */
    @Serializable @SerialName("replay")
    data class Replay(override val atMs: Long, val routeId: String, val step: Int, val total: Int, val matched: Boolean, val detail: String) : RunEvent

    /** A batch of actions reached step [step]/[total]; when [stopped], [reason] explains why it stopped here. */
    @Serializable @SerialName("batch")
    data class Batch(override val atMs: Long, val step: Int, val total: Int, val stopped: Boolean, val reason: String?) : RunEvent

    /**
     * The target element and before/after anchors of one write action at the time (element lists are incomplete once tool results are truncated; routes rely on it); [argsJson] is already redacted.
     * [effective]:ok [effective]: ok and the UI changed, or a typed value read back the same, or launch succeeded. [callId] is the same as that call's [ToolResult.callId];
     * [protected]:[protected]: that screen was protected against screenshots by the system before the action.
     */
    @Serializable @SerialName("action_target")
    data class ActionTarget(
        override val atMs: Long,
        val step: Int,
        val tool: String,
        val argsJson: String,
        val target: Selector?,
        val before: Anchors,
        val after: Anchors,
        val effective: Boolean,
        val callId: String? = null,
        val protected: Boolean = false,
        /** model | batch */
        val source: String = "model",
        /** This step's target and anchors could not be obtained (a substep in a batch); routes cannot skip steps, so the whole entry is not recorded. */
        val incomplete: Boolean = false,
    ) : RunEvent

    /**
     * A frame was stored (for visualization: review, screenshots in provenance): frame [mediaId] of step [step], [place] is where it was then (package name or "website <domain>").
     * Old records have screen_saved (converted to this kind on read).
     */
    @Serializable @SerialName("media")
    data class Media(override val atMs: Long, val mediaId: Int, val step: Int, val place: String?) : RunEvent

    /**
     * An observation recorded into the evidence ledger (see [com.example.shiina.core.screen.observation.Observation]): raw text already redacted and truncated, identical to the runtime ledger's entry,
     * so eval rebuilds the ledger as-is. [id] is the ledger number (answer provenance points back by it); [kind] is the observation kind, [source] the capability that produced it.
     * [inputs][inputs] and [focused] are the text in the input box then (to tell input-box echo apart; null when reading page content).
     * Old records have screen_text (recorded only UI reads and whole-page body text; converted to this kind on read, [id] 0).
     */
    @Serializable @SerialName("observed")
    data class Observed(
        override val atMs: Long, val step: Int, val text: String, val id: Int = 0, val kind: String = ObsKind.Read.wire,
        val source: String? = null, val place: Place? = null, val title: String? = null,
        val inputs: List<String>? = null, val focused: String? = null, val untrusted: Boolean = false,
    ) : RunEvent {
        /** Convert back into an observation. */
        fun observation() = Observation(ObsKind.ofWire(kind) ?: ObsKind.Read, text, source, place, title,
            trust = if (untrusted) Trust.Untrusted else Trust.Trusted, inputs = inputs?.let { InputHints(it, focused) }, step = step, atMs = atMs, id = id)

        companion object {
            /** An observation recorded in the ledger. */
            fun of(o: Observation) = Observed(o.atMs, o.step, o.text, o.id, o.kind.wire, o.source, o.place, o.title,
                o.inputs?.names, o.inputs?.focused, o.trust == Trust.Untrusted)
        }
    }

    /** Progress of one actual tool call. Reads may be merged for display, actions shown one by one; [obsIds] points to this step's raw reads, [title] is the title of the page read. */
    @Serializable @SerialName("activity")
    data class Activity(
        override val atMs: Long,
        val step: Int,
        val kind: String,
        val label: String,
        val target: String? = null,
        val effect: String? = null,
        val obsIds: List<Int> = emptyList(),
        val source: String = "model",
        val callId: String? = null,
        val title: String? = null,
        /** This call did not succeed ([effect] is the error code, for developers only). */
        val failed: Boolean = false,
        /** The irreversibility judgment recognized this as an outward action (send, submit); when accounting after a stop, count outward actions by it. */
        val outward: Boolean = false,
        /** The external MCP connector this call went through (the configured name); null when it did not go through MCP. */
        val mcpConnector: String? = null,
    ) : RunEvent

    @Serializable @SerialName("state")
    data class State(override val atMs: Long, val name: String, val detail: String) : RunEvent

    @Serializable @SerialName("confirmation")
    data class Confirmation(
        override val atMs: Long,
        val action: String,
        val target: String?,
        val content: String?,
        val amount: String?,
        val decision: String?,
    ) : RunEvent

    /**
     * Approval verdict for one outward, irreversible, or money-costing action (judged by code, not the model's self-report). [source] is who initiated it (model / batch / script / replay);
     * [payment] [payment] true means this step costs money (only it needs the user's consent when asked); [decision] allowed / required / mismatch / denied.
     */
    @Serializable @SerialName("approval")
    data class Approval(
        override val atMs: Long, val step: Int, val source: String, val tool: String, val action: String, val matched: String,
        val risk: String, val payment: Boolean = false, val decision: String,
    ) : RunEvent

    @Serializable @SerialName("takeover")
    data class Takeover(override val atMs: Long, val reason: String, val outcome: String?, val durationMs: Long?, val inputCount: Int?) : RunEvent

    @Serializable @SerialName("barrier")
    data class Barrier(override val atMs: Long, val kind: String) : RunEvent

    /**
     * Literal check of the final answer (the answer at step [step]): [claims] is the number of checkable facts in the answer, [unmatched] the places not found in the material read;
     * [outward] [outward] means this task did outward or irreversible things (so a verification model was also consulted).
     */
    @Serializable @SerialName("answer_check")
    data class AnswerCheck(override val atMs: Long, val step: Int, val claims: Int, val unmatched: List<String>, val outward: Boolean = false) : RunEvent

    /** Places in the handed-over answer still unmatched after one fallback round and marked unconfirmed. */
    @Serializable @SerialName("unconfirmed")
    data class Unconfirmed(override val atMs: Long, val step: Int, val items: List<String>) : RunEvent

    /** Answer provenance found by code from the evidence ledger (app or web, which step, that step's screenshot); the UI's "provenance" uses it. */
    @Serializable @SerialName("sources")
    data class Sources(override val atMs: Long, val items: List<com.example.shiina.core.safety.verify.AnswerSource>) : RunEvent

    /** [step]:[step]: which step's final answer was checked (old records: the finish call; this event may be recorded before or after that reply); old records do not have it. */
    @Serializable @SerialName("verifier")
    data class Verifier(override val atMs: Long, val verdict: String, val detailJson: String, val step: Int? = null) : RunEvent

    /** Entries actually listed in this task's memory block (recorded by code, not the model's self-report). */
    @Serializable @SerialName("memory_used")
    data class MemoryUsed(override val atMs: Long, val ids: List<String>) : RunEvent

    /** Agent Agent saved one entry with memory_save; [status] active / pending. */
    @Serializable @SerialName("memory_saved")
    data class MemorySaved(override val atMs: Long, val id: String, val kind: String, val status: String) : RunEvent

    /** Personal skills used: [how] = viewed (Agent viewed it with skill_read); old records also have injected (an earlier task injected the full text), counted as used on read alike. */
    @Serializable @SerialName("skill_used")
    data class SkillUsed(override val atMs: Long, val name: String, val how: String) : RunEvent

    @Serializable @SerialName("compressed")
    data class Compressed(override val atMs: Long, val foldedSteps: Int) : RunEvent

    /** [outcome]:succeeded / unverified / failed / cancelled / error;[kind] [outcome]: succeeded / unverified / failed / cancelled / error; [kind] is the failure category (the lowercase name of FailKind), the rest null; old records do not have it. */
    @Serializable @SerialName("task_ended")
    data class TaskEnded(override val atMs: Long, val outcome: String, val answerOrReason: String, val kind: String? = null) : RunEvent

    /**
     * Metered model-call totals during this run (see [com.example.shiina.core.model.usage.RunUsageTally]).
     * [calls] [calls] is the outer logical call count, including intent judging, verification, vision, compression and other side calls, plus outer retries on failure;
     * [httpCalls] [httpCalls] is the number of inference requests actually handed to the HTTP client, additionally including adapter-internal compatibility resends. Old records lack it and it cannot be derived from [calls].
     * [unreported] / [httpUnreported] [unreported] / [httpUnreported] are respectively the counts of logical calls with no reported usage and of actual requests with no corresponding final usage; failed-request tokens are not estimated.
     * Recorded once at finish, after [TaskEnded]; outcome judging after handing over the answer and memory extraction are not included (the token-usage page counts them all).
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @Serializable @SerialName("model_calls")
    data class ModelCalls(
        override val atMs: Long, val calls: Int, val unreported: Int, val inputTokens: Long, val outputTokens: Long, val cachedTokens: Long,
        val httpCalls: Int? = null, val httpUnreported: Int? = null,
        /** Cost estimate (see [com.example.shiina.core.model.usage.RunCost]); old records called it deepSeekCost and it is still read. */
        @kotlinx.serialization.json.JsonNames("deepSeekCost") val cost: TaskCost? = null,
    ) : RunEvent

    /**
     * After the answer was handed to the user, another model judged this run's outcome against what the user asked for (see [com.example.shiina.core.agent.OutcomeJudge]):
     * [outcome] [outcome] done / partial / not_possible / unknown (not judged); [reason] says in one line what was missing. Recorded after [TaskEnded]; old records do not have it.
     */
    @Serializable @SerialName("outcome")
    data class OutcomeJudged(override val atMs: Long, val outcome: String, val reason: String = "", val model: String? = null) : RunEvent

    companion object {
        const val MAX_FIELD = 2000

        /** Cap on tool results: far larger than one screen's element list, only to stop abnormally large output from blowing up the record file and memory. */
        const val MAX_RESULT = 100_000

        // CHAT-DEBUG: cap on recorded thinking text (see ModelReply.thinking).
        const val MAX_THINKING = 20_000

        val json = Json { classDiscriminator = "type"; ignoreUnknownKeys = true }

        fun encode(e: RunEvent): String = json.encodeToString(serializer(), e)

        /** One record line; pre-rename events (screen_text, screen_saved) are first converted to current spellings, then read. */
        fun decode(line: String): RunEvent = json.decodeFromJsonElement(serializer(), LegacyEvents.upgrade(json.parseToJsonElement(line)))

        /** Places as written in run records: an app is its package name, a site is "website <domain>" (the same writing as past records). */
        fun placeLabel(p: Place?): String? = p?.let { if (it.kind == com.example.shiina.core.screen.observation.PlaceKind.Site) "website ${it.name}" else it.name }

        fun clip(s: String): String = if (s.length <= MAX_FIELD) s else s.takeWhole(MAX_FIELD) + "...(truncated)"

        fun clipResult(s: String): String =
            if (s.length <= MAX_RESULT) s else s.takeWhole(MAX_RESULT) + "...(truncated, original length ${s.length} chars)"

        // CHAT-DEBUG: clip recorded thinking like [clipResult], at [MAX_THINKING].
        fun clipThinking(s: String?): String? = when {
            s == null -> null
            s.length <= MAX_THINKING -> s
            else -> s.takeWhole(MAX_THINKING) + "...(truncated, original length ${s.length} chars)"
        }

        // CHAT-DEBUG: readable thinking of a reply, redacted like visible text; null when the
        // reply carried no readable thinking text (opaque/redacted blocks have empty text).
        fun thinkingText(parts: List<Part>): String? {
            val joined = parts.filterIsInstance<Part.Thinking>().joinToString("") { it.text }
            return if (joined.isBlank()) null else clipThinking(Redactor.text(joined))
        }
    }
}

/** run.json Contents of run.json: a summary of one run, accumulated from its events. */
@Serializable
data class RunSummary(
    val id: String,
    val goal: String,
    val model: String = "",
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val outcome: String? = null,
    val answerOrReason: String? = null,
    val criteria: List<String> = emptyList(),
    val verdict: String? = null,
    /** Outcome judged after handing over the answer ([RunEvent.OutcomeJudged.outcome]); null when never judged (failure, cancellation, old records). */
    val judged: String? = null,
    val steps: Int = 0,
    /** This run's step cap (see [RunEvent.TaskStarted.stepLimit]); null for old records or unlimited. */
    val stepLimit: Int? = null,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
    /** Who started it (see [RunEvent.TaskStarted.origin]); empty for phone-started runs. */
    val origin: String? = null,
) {
    /** Fold one event into the summary. */
    fun with(e: RunEvent): RunSummary = when (e) {
        is RunEvent.TaskStarted -> copy(model = e.model, origin = e.origin, stepLimit = e.stepLimit)
        is RunEvent.Criteria -> copy(criteria = e.criteria)
        is RunEvent.ModelReply -> copy(
            steps = maxOf(steps, e.step),
            inputTokens = inputTokens + (e.inputTokens ?: 0),
            outputTokens = outputTokens + (e.outputTokens ?: 0),
            cachedTokens = cachedTokens + (e.cachedTokens ?: 0),
        )
        is RunEvent.Verifier -> copy(verdict = e.verdict)
        is RunEvent.TaskEnded -> copy(endedAtMs = e.atMs, outcome = e.outcome, answerOrReason = e.answerOrReason)
        is RunEvent.OutcomeJudged -> copy(judged = e.outcome)
        else -> this
    }
}

/**
 * [settleMs] waits for the UI to settle/change; [typeMs] types segment by segment; [paceMs] is deliberate pacing pauses
 * (App (pre-action dwell in apps, spacing between outward actions, topped-up web dwell, same as [RunEvent.ToolResult.waitMs]); [readMs] reads the control tree;
 * [shotMs] [shotMs] screenshots for the model; [ocrMs] recognizes on-screen text; [gestureMs] is the action itself (injected gestures, keys). All are inside durationMs and do not overlap
 * ((a screen read while waiting for the UI counts only as waiting); the rest is finding controls, checking, and assembling results. Substeps record their own; the outer excludes substeps.
 */
@Serializable
data class StepTiming(
    val settleMs: Long = 0,
    val typeMs: Long = 0,
    val paceMs: Long = 0,
    val readMs: Long = 0,
    val shotMs: Long = 0,
    val ocrMs: Long = 0,
    val gestureMs: Long = 0,
) {
    val any: Boolean get() = settleMs > 0 || typeMs > 0 || paceMs > 0 || readMs > 0 || shotMs > 0 || ocrMs > 0 || gestureMs > 0

    /** Sum segment by segment (negatives count as 0), for summaries. */
    fun plus(o: StepTiming) = StepTiming(
        settleMs + o.settleMs.coerceAtLeast(0), typeMs + o.typeMs.coerceAtLeast(0), paceMs + o.paceMs.coerceAtLeast(0),
        readMs + o.readMs.coerceAtLeast(0), shotMs + o.shotMs.coerceAtLeast(0), ocrMs + o.ocrMs.coerceAtLeast(0),
        gestureMs + o.gestureMs.coerceAtLeast(0),
    )
}
