package com.example.shiina.core.agent

import com.example.shiina.core.tool.fail
import com.example.shiina.core.run.trace.RunTrace
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.screen.observation.tag
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.prompt.PromptVersion
import com.example.shiina.core.tool.parseArgs
import com.example.shiina.core.action.ActionExecutor
import com.example.shiina.core.action.ActionOutcome
import com.example.shiina.core.action.ActionRecorder
import com.example.shiina.core.action.OutwardPacing
import com.example.shiina.core.action.ApprovalSettings
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.action.FollowUp
import com.example.shiina.core.action.Origin
import com.example.shiina.core.action.Presented
import com.example.shiina.core.action.Refusals
import com.example.shiina.core.device.access.AppAccessDenied
import com.example.shiina.core.model.Author
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.learn.knowledge.AppKindLookup
import com.example.shiina.core.learn.knowledge.ChannelFacts
import com.example.shiina.core.learn.knowledge.KnowledgeStore
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.memory.ProfileEntry
import com.example.shiina.core.learn.memory.MemoryStore
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.proactive.ObservedContext
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.RunEventBus
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.Interaction
import com.example.shiina.core.run.LocalInteraction
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.model.usage.RunUsageTally
import com.example.shiina.core.tool.HandBack
import com.example.shiina.core.tool.HandBackOutcome
import com.example.shiina.core.tool.Outcome
import com.example.shiina.core.tool.AskPort
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.learn.replay.RouteMatcher
import com.example.shiina.core.screen.map.ScreenMapStore
import com.example.shiina.core.safety.verify.Verifier
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.time.ZoneId
import com.example.shiina.core.screen.user.UserScreenSource

/** A separate look after the batch finishes: content and image from the same moment. */
internal fun batchViewNote(content: String) = Feedback.format("batch_view_note", "screen" to content)

/** After extracting the progress block, the remaining text stays as one assistant message; the call and its private data are kept as-is. */
internal fun cleanReplyParts(parts: List<Part>, text: String): List<Part> {
    var textWritten = false
    return parts.mapNotNull { part ->
        if (part !is Part.Text) part else if (textWritten) null else {
            textWritten = true
            Part.Text(text).takeIf { text.isNotEmpty() }
        }
    }
}

private val MEMORY_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave, Verb.MemoryEdit)
/** Looking up local memory and skill material, and records of previous turns: these calls do not open apps or websites and do not count as acting. */
private val DISCUSSION_LOOKUP_VERBS = setOf(Verb.MemorySearch, Verb.KnowledgeSearch, Verb.KnowledgeRead, Verb.SkillSearch, Verb.SkillRead, Verb.HistoryRead, Verb.NoticesRead)

/**
 * Drive the "model <-> tool" loop, only scheduling: ask the model ([ModelCaller]) -> hand to the execution entry ([ActionExecutor]) ->
 * decide reminders, advice, and outcome by policy ([TurnPolicy], [StopRules], [StuckAdvice], [NoticePolicy]) -> write into history.
 * Outcome: a reply without tool calls is the final answer to the user (see [AnswerReview] for checking; code finds sources from the evidence ledger);
 * Text written alongside a call is a progress note ([TaskState.Running.narration]). Cannot finish, need to ask the user, and need the user to do it by hand go through end_not_done,
 * ask_user, and hand_to_user respectively. Only empty replies (or replies truncated by the output limit) get a reminder, and only once.
 * Each turn executes only the first tool call; write operations go through [gate] first (suspended when a capability precondition is unmet, e.g. the phone is locked), and the guard verdict goes into the guard field of the tool result.
 * Before gate suspension, report the reason with setWaiting (the [TaskState.Held] given by the capability), and pass null when released;
 * that state is shown externally while waiting, and Running is restored afterwards.
 * The run process is handed to [sink] as [RunEvent] (redacted, large fields truncated), and saved images are delivered via [RunSink.media].
 */
class AgentLoop(
    internal val model: ChatModel,
    internal val tools: ToolDispatcher,
    internal val basePrompt: String,
    internal val maxSteps: Int = DEFAULT_MAX_STEPS,
    internal val gate: suspend (setWaiting: (TaskState?) -> Unit) -> Unit = {},
    internal val knowledge: KnowledgeStore? = null,
    /** Screen maps (page structure) for each app; not injected when null. Given together with APP.md when entering an app that has one. */
    internal val screenMaps: ScreenMapStore? = null,
    sink: RunSink = RunSink.NONE,
    /** Installed apps (package name, display name), only used to pick reference material from the task text; treated as empty when unavailable. */
    internal val installedApps: suspend () -> List<Pair<String, String>> = { emptyList() },
    /** Ask the system which app handles a category (calculator, calendar, ...) on this phone, for app candidates at the start (see [AppCandidates]); when null, match by display name only. */
    internal val appKinds: AppKindLookup? = null,
    /** Independent review requested by risk before delivering the final answer (see [AnswerReview]); when null, only literal checking (required on the product path). */
    internal val verifier: Verifier? = null,
    /** Model that judges the outcome after the answer is delivered (lightweight preferred); when non-null, judged once at the end of task recovery ([OutcomeJudge]), recorded in the run record, and fed to route counting ([noteOutcome]). */
    internal val outcomeJudge: OutcomeJudge? = null,
    /** Model that writes the account when the user stops (lightweight preferred); when non-null, after cancellation an account is assembled from the run record ([StopSummary]) and delivered via [stopSummaryText]. */
    internal val stopSummaryWriter: StopSummary? = null,
    /** UI wording for tool/package names in the stop account; used by [stopSummaryText] when assembling it, as-is by default. */
    internal val stopLabel: (String) -> String = { it },
    internal val stopAppLabel: (String) -> String = { it },
    /** Payment confirmation gate; the autonomous execution path passes null and does not offer request_confirmation to the model. */
    internal val confirmations: ConfirmationGate? = ConfirmationGate(),
    /** Ask / Autonomous (if switched to autonomous mid-task, applies from the next step); ask by default. */
    internal val approvals: ApprovalSettings = ApprovalSettings.ASK,
    /** IMP-190: per-app / per-action safety overrides for this run. */
    internal val safetyPolicies: com.example.shiina.core.safety.gate.SafetyPolicies? = null,
    /**
     * Auto mode (Models › Decision model › Auto): answers confirmations with
     * the decision model instead of waiting for the user. Returning null
     * (no model, low confidence, failure) falls back to Ask for that step.
     * Never consulted for payments — they are refused by the gate before
     * this runs and still go to takeover. Null = Ask only (default).
     */
    internal val autoConfirm: (suspend (com.example.shiina.core.safety.gate.ConfirmationRequest) -> com.example.shiina.core.action.ConfirmChoice?)? = null,
    /** Deadline for waiting for the user's confirmation answer; on expiry treated as disagreement; null waits forever (tests). */
    confirmTimeoutMs: Long? = null,
    /** Shiina's own package name: write operations targeting it are not performed. */
    internal val selfPackage: String? = null,
    /** Deadline for waiting for the user's answer to follow-ups (ask_user and pre-start ambiguity questions); timed by the coroutine dispatcher's clock, virtual time in tests. */
    inputTimeoutMs: Long = DEFAULT_INPUT_TIMEOUT_MS,
    /** Facts for channel selection; when given, one "available channels" line is injected at the start of the task. */
    internal val channelFacts: (suspend () -> ChannelFacts)? = null,
    /** Speed switches; explicitly all off ([SpeedFlags.OFF]) is the default - the app's first-run default lives on the product side (currently not passed, so all off), and [SpeedFlags.parse] can read the whole string back. */
    val flags: SpeedFlags = SpeedFlags.OFF,
    /** Clock for event times and durations; replaced with a fake clock in tests. */
    internal val clock: () -> Long = System::currentTimeMillis,
    /** Large/small model split; only used when flags.lightSteps is on. */
    router: ModelRouter? = null,
    /** IMP-188: where step checkpoints are written (null = no checkpointing). */
    internal val checkpointDir: java.io.File? = null,
    /**
     * IMP-187: live price tables for per-run cost caps (tariff id -> table).
     * Null when no cost cap is set; the loop then never fetches prices.
     */
    internal val priceBook: suspend () -> Map<String, com.example.shiina.core.model.usage.PriceTable?> = { emptyMap() },
    /** IMP-188: history + starting step for a resumed run; consumed once by [loop]. */
    internal var resumeFrom: AgentCheckpoint? = null,
    /** Model for planning task stages ([stages]) (lightweight model); null uses the main model. */
    internal val stagePlanner: ChatModel? = null,
    /** Route matching for experience replay; only used when flags.replay is on. */
    routes: RouteMatcher? = null,
    /** Skill catalog (including personal skills); lists all skills at task start and gives a few app/site knowledge indexes by goal. No index when null or [recommendSkills] is off. */
    internal val skills: GuideCatalog? = null,
    internal val recommendSkills: Boolean = true,
    /** Memory; when null (or the master switch is off) there is no retrieval, injection, or memory_* tools. */
    internal val memory: MemoryStore? = null,
    /** The SQLite store (P4): scoped L0+L1+L2 injection for this run's thread. Null = legacy path. */
    internal val storeDb: com.example.shiina.core.learn.memory.MemoryStoreDb? = null,
    /** Local time in runtime state is written in this time zone. */
    internal val zone: ZoneId = ZoneId.systemDefault(),
    /** Retry when a model call hits a transient failure (rate limit, 5xx, network). */
    retry: RetryPolicy = RetryPolicy(),
    /** Ask once before accepting a reply without calls as the final answer (see [BeforeAccept]); accepted as-is by default. The last turn after steps run out does not ask. */
    internal val beforeAccept: suspend (answer: String) -> BeforeAccept = { BeforeAccept.Accept },
    internal val interaction: Interaction = LocalInteraction,
    internal val profileSnapshot: List<ProfileEntry> = emptyList(),
    internal val autonomous: Boolean = false,
    /** The segment the proactive capability gathered from notifications and qualified to bring into this task (see [com.example.shiina.core.proactive.ObservedContext]); null when absent. */
    internal val observed: String? = null,
    /** Supplementary note attached when the foreground dispatched the task (background and organisation); enters context as Shiina's note, not as user words ([utterances]). Null when absent. */
    internal val deskNote: String? = null,
    /** What the user themselves said in the dispatching foreground conversation: only used to recognise memory/skill quotes ("remember that address just now"), not entered into context. */
    internal val deskWords: List<String> = emptyList(),
    /** Opening mini-app index (see [com.example.shiina.core.miniapp.MiniAppIndex]), prepared by the caller by source; null when absent. */
    internal val miniapps: String? = null,
    /** The interactive UI enables the visible text stream; evaluation and background calls keep the original request format. */
    internal val streamReplies: Boolean = false,
    /** Screens the user sent in this conversation (see [UserScreenTurns]); when absent, the line carrying a screen is given to the model as-is. */
    internal val userScreens: UserScreenSource? = null,
    /** Images attached to this task's goal (picked chat attachments), already encoded for the model: joined to the opening words like a user screen's screenshot when the main model can see images (see prepareHistory). Empty for desk, scheduled and channel runs. */
    internal val goalImages: List<Part.Image> = emptyList(),
    /** Evaluation may keep the old closing review; the interactive product observes results during execution and only organises sources at the end. */
    internal val reviewFinalAnswer: Boolean = true,
    /** Interval between outward actions (send, submit) done back-to-back in the same site/app; no wait by default. */
    internal val outwardPacing: OutwardPacing = OutwardPacing.Off,
    /** Fallback chain for the main model. */
    internal val modelFallbacks: List<ChatModel> = emptyList(),
    internal val trace: RunTrace? = null,
    /** Plugin prompt hook: the assembled system prompt passes through it before being sent to the model; sent as-is when null. */
    internal val promptTransform: (suspend (String) -> String)? = null,
    /** Persona used this turn (name - revision); written only into the run record, not into prompt assembly. Null when there is none. */
    internal val personaLabel: String? = null,
    internal val stages: TaskStages? = null,
    /**
     * Per-session manual context window for this chat (tokens, clamped to
     * [SessionContextWindow.MAX_TOKENS]); null = Auto (each model's own
     * declared window). Sized once at construction so builder/memory/skills
     * budgets and every compaction use the same effective window.
     */
    contextWindowOverride: Int? = null,
) {
    internal val contextWindowOverride: Int? = SessionContextWindow.clampOverride(contextWindowOverride)

    /** Window the loop plans around: this session's manual pick, else the main model's declared size. */
    internal val effectiveContextTokens: Int =
        SessionContextWindow.effective(model.capabilities.contextTokens, this.contextWindowOverride)

    init {
        require(maxSteps > 0) { "maxSteps must be positive" }
        // Only when replay is on, fetch target elements and anchors before write operations
        tools.captureTargets = flags.replay
        tools.observeMcpCalls(::showMcpCall)
    }

    /** Run record: written in causal order (see [RecordOrder]). */
    val events = RunEventBus().also { bus ->
        bus.subscribe(sink)
        trace?.let { bus.subscribe(it) }
    }
    internal val sink = RecordOrder(events).also { order ->
        // Every observation entered into the evidence ledger goes into the run record as-is (right after the result of the call that read it)
        tools.observer = { record { order.observed(RunEvent.Observed.of(it)) } }
    }

    /** Events written via [sink] in this run (material for the stop account); cleared at the start of each task. */
    internal val runEvents = java.util.concurrent.CopyOnWriteArrayList<RunEvent>()
    init {
        events.subscribe(object : RunSink {
            override fun event(e: RunEvent) { runEvents += e }
        })
    }
    /** Stop account text (assembled after cancellation; null when [stopSummaryWriter] is null or there is nothing to account for). Readers mark this turn accounted-for from it. */
    @Volatile var stopSummaryText: String? = null
        private set

    internal val caller = ModelCaller(model, tools, router, flags, retry, ::emit, ::now, autonomous, trace, modelFallbacks, contextWindowOverride, priceBook,
        subStatus = { showSubStatus(it) })
    /** This task's context builder (envelopes, budget, reference material already given). */
    internal var ctx = ContextBuilder()
    /** Screens the user sent in this task (built at the start). */
    internal var screens: UserScreenTurns? = null
    /** How this task's original words look when given to the model (replaced by a description when carrying a screen, see [UserScreenTurns]); null before starting. Outcome judging and memory extraction read it. */
    @Volatile var taskText: String? = null
        internal set
    /**
     * What the user typed this time in their most recent sentence (opening words or a steer), see [ownWords]; when a steer has no typing (only a screen or only selected text), carry over the previous sentence's.
     * Language hints and answer-language checks use it; memory and skill quotes collect [UserWords.said] (also recognising what the user quoted of their own earlier words).
     */
    internal var latestWords = ""

    internal val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()

    @Volatile internal var usedMemory: List<String> = emptyList()
    /** Ids of entries listed in this task's memory block; read after the task ends. */
    val usedMemoryIds: List<String> get() = usedMemory

    /** Whether this task started with the "from notifications" segment; read after the task ends (when present, memory is not auto-extracted, known without reading the run record). */
    val carriedObserved: Boolean get() = observed != null

    /** Capability groups actually used in this task (recorded on this turn, pre-expanded at the next turn's start); read after the task ends. */
    val usedGroups: Set<String> get() = tools.used

    /** What the user said this time (for memory_save/skill_save quote validation); collected when given, in memory only, cleared at each task start. */
    internal val utterances get() = tools.utterances

    internal val user = UserExchange(tools, confirmations, confirmTimeoutMs, inputTimeoutMs, { utterances }, { _state.value = it }, ::emit, ::now, autoConfirm)
    /** Per-call consent for self-tools: reuses the wait-for-user-answer path, waiting within the same tool call instead of splitting into two steps. */
    internal val askPort = object : AskPort {
        override suspend fun awaitAnswer(prompt: String, options: List<String>?) = user.awaitAnswer(prompt, options)
        override suspend fun awaitAnswer(prompt: String, options: List<String>?, timeoutMs: Long?) =
            user.awaitAnswer(prompt, options, timeoutMs)
    }
    init { tools.ctx.ask = askPort }
    init { tools.ctx.setSubStatus = { showSubStatus(it) } }
    internal val replay = routes?.let { RouteReplay(it, tools, ::awaitGate, { r -> gateState = r; _state.value = r }, ::emit, clock) }

    /**
     * IMP-105: tag a live [SubStatus] onto the current [TaskState.Running] (same
     * CAS pattern as `showMcpCall` in AgentLoopBatch.kt); null / non-Running /
     * stale-step cases are no-ops, so batch children and late retries can never
     * resurrect a finished step on screen. Called from the model phase
     * ([ModelCaller] retry/failover) and the tool phase (spawn_agent batch via
     * [com.example.shiina.core.tool.ToolContext.setSubStatus]).
     */
    @Volatile internal var subStatusStep = -1
    internal fun showSubStatus(status: SubStatus?) {
        val current = _state.value as? TaskState.Running ?: return
        // Stale-step guard: a clear (or a late publish) for an older step must
        // never tag the step now on screen (batch children finish racing the
        // parent's next step).
        if (status == null && subStatusStep >= 0 && subStatusStep != current.step) return
        if (status != null && subStatusStep >= 0 && subStatusStep < current.step) return
        val next = current.copy(subStatus = status)
        if (next == current) return
        if (status != null) subStatusStep = current.step
        else subStatusStep = -1
        _state.compareAndSet(current, next)
    }

    @Volatile internal var job: Job? = null
    /** UI state restored after lock-screen / taken-away gate waits (current step, batch, or replay). */
    @Volatile internal var gateState: TaskState = TaskState.Idle
    @Volatile internal var cancelRequested = false
    /** The step whose request was withdrawn by a steer; late streamed text afterwards is no longer shown. */
    @Volatile internal var interruptedStep = 0
    /** Body text casually written alongside the call just before the answer (see [AnswerCarry]); cleared when later calls write no body. */
    @Volatile internal var carriedBody: String? = null
    /** What the user said in previous turns of this conversation, only for the reviewer to understand follow-ups; contains nothing from the working model. */
    internal var earlierGoals: List<String> = emptyList()
    /** Outcome of this run; used for route counting after judging ([noteOutcome]). */
    @Volatile internal var lastEnd: TaskState? = null
    /** This run acted: called tools beyond lookups (memory, knowledge, skills, history, notifications), or replayed a route. False for pure Q&A; the finish decides whether to judge the outcome from this. */
    @Volatile var handsOn: Boolean = false
        private set
    internal val review = AnswerReview(tools, verifier, ::emit, ::now)
    /** Image ids saved at each step of this task (step -> id); answer sources attach images by it. */
    internal val media = mutableMapOf<Int, MutableList<Int>>()
    /** This task's answer was already sent back once for failing review; if it still fails, deliver it marked unconfirmed instead of sending it back again. */
    internal var gapsNudged = false
    internal var provenance = RunProvenance()
    /** This run's id ([RunSpec.id.value]); carried when images are delivered via the media channel; null for the old entry (run(task)) which has no opening info. */
    @Volatile internal var activeRunId: String? = null

    /**
     * IMP-188: checkpoint identity for the legacy `run(task)` entry, which
     * has no RunSpec/activeRunId (its media and records carry no run id).
     * Checkpoints save/clear under this id only; RunSpec runs leave it null
     * and checkpoint under [activeRunId] as before.
     */
    @Volatile internal var checkpointRunId: String? = null

    private val effectiveCheckpointRunId: String? get() = checkpointRunId ?: activeRunId
    /** [RunSpec.threadId] of the live run (session scope for scoped memory); set in [run], cleared when it returns. */
    @Volatile internal var activeThreadId: String = "local"
    /** [RunSpec.fullHistory] of the live run (persistent worker sessions); false for the old entry. Set in [run], cleared when it returns. */
    @Volatile internal var fullHistory = false
    val activeAsk: Delivery.Ask? get() = user.activeAsk

    /** New entry: steers and controls in the same conversation enter via [inbox]; the old entry keeps using the same execution path. */
    suspend fun run(spec: RunSpec, inbox: RunInbox): TaskState {
        activeRunId = spec.id.value
        activeThreadId = spec.threadId
        fullHistory = spec.fullHistory
        try {
            suspend fun start() = runInternal(spec.goal, spec.priorTurns, inbox, spec.provenance, spec.threadId, spec.tokenBudget)
            // The app installs a shared tally outside the whole run so subtasks share it; entering via the core entry directly, this ensures the RunSpec budget applies.
            if (spec.tokenBudget == null && spec.costBudget == null && spec.monthlyTokenBudget == null ||
                currentCoroutineContext()[RunUsageTally] != null) return start()
            return withContext(RunUsageTally(spec.tokenBudget, com.example.shiina.core.model.usage.RunCost().takeIf { spec.costBudget != null }, spec.costBudget, spec.monthlyTokensBefore, spec.monthlyTokenBudget, spec.costBudgetCurrency)) { start() }
        } finally {
            fullHistory = false
            activeRunId = null
            activeThreadId = "local"
        }
    }

    suspend fun run(task: String, priorTurns: List<Turn> = emptyList()): TaskState {
        // IMP-188: the legacy entry has no RunSpec; synthesize a run id so
        // this run's checkpoints are written (and retired at a terminal
        // end) instead of silently never persisting.
        val syntheticId = "local-${java.util.UUID.randomUUID()}"
        checkpointRunId = syntheticId
        try {
            return runInternal(task, priorTurns, null, RunProvenance(), "local")
        } finally {
            if (checkpointRunId == syntheticId) checkpointRunId = null
        }
    }

    internal suspend fun runInternal(
        task: String, priorTurns: List<Turn>, inbox: RunInbox?, runProvenance: RunProvenance, threadId: String,
        tokenBudget: Long? = null,
    ): TaskState {
        cancelRequested = false
        provenance = runProvenance
        // Spawned children inherit the parent's coroutine context (meter
        // included); without this their main requests would overwrite the
        // parent conversation's latest context with the child's own.
        caller.suppressConversationMeter = runProvenance.origin == RunOrigin.Child
        user.begin(threadId, runProvenance, interaction)
        inbox?.bind(object : RunInbox.Handler {
            override suspend fun answer(text: String, askId: String?) = user.answerInput(text, askId)
            override suspend fun confirm(choice: ConfirmChoice, askId: String?) = user.answerConfirmation(choice, askId)
            override suspend fun handBack(result: HandBack, askId: String?) = user.resumeAfterTakeover(result, askId)
            override fun cancel() = this@AgentLoop.cancel()
        })
        caller.reset(basePrompt)
        caller.promptTransform = promptTransform
        // Consent is valid only within one task
        confirmations?.reset()
        utterances?.clear()
        emit(RunEvent.TaskStarted(now(), Redactor.text(task), model.name,
            origin = runProvenance.origin.takeIf { it != RunOrigin.Ui }?.name?.lowercase(),
            stepLimit = maxSteps.takeIf { it != Int.MAX_VALUE }, tokenBudget = tokenBudget))
        // Persona is recorded after TaskStarted; the timeline reads "who was used at the start"; nothing written when there is none
        personaLabel?.let { emit(RunEvent.State(now(), "persona", it)) }
        var end: TaskState? = null
        var endRecorded = false
        replay?.reset()
        lastEnd = null
        handsOn = false
        runEvents.clear()
        stopSummaryText = null
        try {
            end = runLoop(task, priorTurns, inbox)
            lastEnd = end
            if (end is TaskState.Cancelled && cancelRequested) {
                // cancel() returns normally from runLoop ([Cancelled]) rather than throwing: assemble the stop account here likewise.
                buildStopSummary(task)
            }
            // Record the ending now, before outcome judging. TaskEnded is the
            // run's end (the record format places OutcomeJudged after it), and
            // runLoop has already handed the terminal state over — consumers
            // such as the run-detail header must see a stable ended event from
            // that moment, not one arriving only after a judging call that can
            // take tens of seconds (the header duration otherwise flips
            // mid-view from last-event-based to ended-based).
            emit(ended(end))
            endRecorded = true
            // Judge the outcome after delivering the answer (without changing it): record the judgment in the run record and feed replay-route success counting ([LearnGate] only recognises Done).
            val judge = outcomeJudge
            val done = end as? TaskState.Succeeded
            if (judge != null && done != null && handsOn) {
                val judged = judge.judge(taskText ?: task, done.answer, priorTurns)
                emit(judged.event(now()))
                replay?.noteResult(done, judged.outcome)
            }
            return end
        } catch (e: CancellationException) {
            end = TaskState.Cancelled
            if (cancelRequested) buildStopSummary(task, swallowCancellation = true)
            throw e
        } finally {
            tools.taskEnded()
            if (!endRecorded) emit(ended(end))
            // IMP-188: any terminal end retires this run's checkpoint —
            // succeeded, failed, or user-cancelled — so a finished run is
            // never offered as a stale resume. Only a process kill (no
            // finally ever runs) leaves one behind for the resume offer.
            // IMP-188: no end means the run died by a non-cancellation
            // crash; retire its checkpoint too (it would otherwise be
            // offered as a stale resume of a run that already failed).
            if (end is TaskState.Terminal || end == null) {
                val dir = checkpointDir
                val runId = effectiveCheckpointRunId
                if (dir != null && runId != null) {
                    runCatching { AgentCheckpointCodec.clear(checkpointDir(base = dir, runId = runId)) }
                }
            }
            inbox?.close()
        }
    }

    internal suspend fun runLoop(task: String, priorTurns: List<Turn>, inbox: RunInbox?): TaskState {
        val end = try {
            coroutineScope {
                // The steer signal lives in the whole run's context: waits that lose nothing on withdrawal end early from it (see waitOrSteer)
                val body = async(inbox?.signal ?: EmptyCoroutineContext) { loop(task, priorTurns, inbox) }
                job = body
                if (cancelRequested) body.cancel()
                body.await()
            }
        } catch (e: CancellationException) {
            if (!cancelRequested) throw e
            TaskState.Cancelled
        } finally {
            job = null
            user.clear()
            confirmations?.reset()
        }
        _state.value = end
        return end
    }

    /** Go through [gate] before a write operation: show the waiting reason externally while suspended, restore [gateState] afterwards. */
    internal suspend fun awaitGate() {
        try {
            gate { waiting ->
                _state.value = waiting ?: gateState
                if (waiting != null) emit(waitingEvent(waiting))
            }
        } finally {
            _state.value = gateState
        }
    }

    /**
     * After the user stops mid-task, assemble a few account lines from the recorded run ([StopSummary]): do nothing when no account-writing model is configured or there is nothing to account for ([stopSummaryText] is null).
     * When [swallowCancellation] is true it is called during cancellation: if the model call breaks, fall back to the code-assembled version and do not rethrow the cancellation (the caller rethrows the original cancellation).
     */
    private suspend fun buildStopSummary(task: String, swallowCancellation: Boolean = false) {
        val writer = stopSummaryWriter ?: return
        val eventsSoFar = runEvents.toList()
        if (!StopSummary.worthSaying(eventsSoFar, null)) return
        val goal = taskText ?: task
        // IMP-158: run the writer under NonCancellable. When the run was
        // cancelled (job.cancel() from cancel()), a plain summarize() call
        // throws CancellationException at its first suspension point and
        // only the code-assembled fallback ever ran — the model-written
        // account was unreachable. NonCancellable lets the bounded
        // summarize() (its own timeoutMs) actually complete; the caller
        // still rethrows the original cancellation afterwards.
        stopSummaryText = try {
            withContext(NonCancellable) { writer.summarize(goal, eventsSoFar, null, stopLabel, stopAppLabel) }
        } catch (e: CancellationException) {
            if (!swallowCancellation) throw e
            StopSummary.plain(goal, eventsSoFar, null, stopLabel, stopAppLabel)
        } catch (_: Exception) {
            StopSummary.plain(goal, eventsSoFar, null, stopLabel, stopAppLabel)
        }
        stopSummaryText?.let { emit(RunEvent.State(now(), STOP_SUMMARY_STATE, detail(it))) }
    }

    /**
     * Called after the delivered answer's outcome is judged ([OutcomeJudge]): a replayed route counts one success only when it succeeded ([LearnGate]).
     * Failed and cancelled tasks are not judged and need no call; no call, no success recorded.
     */
    suspend fun noteOutcome(outcome: RunOutcome) {
        val end = lastEnd ?: return
        replay?.noteResult(end, outcome)
    }

    /** Outcome of handing back control; given to the model as the hand_to_user tool result. */
    suspend fun resumeAfterTakeover(result: HandBack) = user.resumeAfterTakeover(result)

    /** Old handover style: always complete; [note] equal to [USER_FINISHED_NOTE] means the user said they finished it themselves. */
    suspend fun resumeAfterTakeover(note: String) =
        resumeAfterTakeover(HandBack(HandBackOutcome.complete, userFinished = note == USER_FINISHED_NOTE))

    /** Answer a follow-up; return false when no question is waiting (timed out or already answered) so the UI tells the user the answer came too late. */
    suspend fun answerInput(text: String): Boolean = user.answerInput(text)

    /**
     * Ask the user a question and wait for the answer (same path as ask_user,
     * for host code outside a tool). Null when nobody can answer (unattended,
     * timed out) — callers treat that as "no answer", never as consent.
     */
    suspend fun askUser(prompt: String, options: List<String>? = null): String? = user.awaitAnswer(prompt, options)

    fun cancelInput(askId: String): Boolean = user.cancelInput(askId)

    suspend fun answerConfirmation(approved: Boolean) = answerConfirmation(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny)

    suspend fun answerConfirmation(choice: ConfirmChoice) = user.answerConfirmation(choice)

    fun cancel() {
        cancelRequested = true
        job?.cancel()
    }

    internal data class LoopOpening(
        val task: String,
        val priorTurns: List<Turn>,
        val screen: UserScreenTurns.Rendered?,
        val context: Message?,
        val memoryMessage: String?,
    )

    internal data class LoopHistory(val messages: MutableList<Message>, val labels: Map<String, String>)

    /** The current tool list for the model and its system prompt: both change together when a new group expands, otherwise not one character changes. */
    internal inner class ToolOffer {
        private var openGroups = tools.expanded
        private val extra = listOfNotNull(BatchRunner.spec(tools.batchable()).takeIf { flags.batchSteps })
        var current = emptyList<ToolSpec>()
            internal set

        private fun keep(spec: ToolSpec): Boolean {
            val verb = tools.verb(spec.name)
            return (confirmations != null || verb != Verb.RequestConfirmation) && (memory != null || verb !in MEMORY_VERBS)
        }

        fun recordPromptVersion(): List<String> {
            // Prompt version is computed as if every group were expanded: the same prompt version does not differ by which groups expanded this time
            val everything = tools.offeredNow(extra, all = true).filter(::keep)
            emit(RunEvent.PromptVersion(now(), PromptVersion.of(SystemPrompt.assemble(basePrompt, tools.promptSections(everything, all = true)), everything)))
            return everything.map { it.name }
        }

        // Before each model call: when a new group expanded, tools and the system prompt change with it; otherwise not one character changes
        fun refresh() {
            val offer = tools.offeredNow(extra).filter(::keep)
            if (offer == current) return
            current = offer
            caller.systemPrompt = SystemPrompt.assemble(basePrompt, tools.promptSections(current))
            (tools.expanded - openGroups).forEach { emit(RunEvent.State(now(), "tools_opened", it)) }
            openGroups = tools.expanded
        }
    }

    internal suspend fun loop(raw: String, rawPrior: List<Turn>, inbox: RunInbox?): TaskState {
        openingMarks = mutableListOf("start" to now())
        val opening = prepareOpening(raw, rawPrior)
        openingMark("opening")
        val task = opening.task
        // Pre-expand at the start: groups used last turn, and ones this turn's words certainly need (see ToolDispatcher.preload)
        tools.preload(task, opening.priorTurns.lastOrNull()?.groups.orEmpty()).forEach { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        val offer = ToolOffer()
        val allToolNames = offer.recordPromptVersion()
        offer.refresh()
        openingMark("tools")
        val guards = OperationGuards(maxSteps)
        val recorder = ActionRecorder(sink, clock, saveScreen = { id, png -> sink.media(activeRunId, id, png) })
        val executor = ActionExecutor(tools, guards, confirmations, gate = ::awaitGate, recorder = recorder, offScreen = tools.offScreenGuard(), approvals = approvals,
            provenance = provenance,
            selfPackage = selfPackage, autonomous = autonomous, pacing = outwardPacing, policies = safetyPolicies, onScreenAction = stages?.let { it::action })
        media.clear()
        gapsNudged = false
        interruptedStep = 0
        carriedBody = null
        // All context besides the user's own words is generated through it: uniform envelope, uniform budget
        ctx = ContextBuilder(ContextBudget.forWindow(effectiveContextTokens), zone = zone)
        val (history, labels) = prepareHistory(opening)
        // IMP-188: consumed once, here. A checkpoint stamped past this
        // loop's budget never seeds it (fresh run instead); a step-0
        // checkpoint carries no history seed and only skips replay.
        val pending = resumeFrom
        resumeFrom = null
        val resumed = pending?.takeIf { it.step in 1 until maxSteps }
        if (pending != null && resumed == null) {
            emit(RunEvent.State(now(), "checkpoint_ignored", pending.step.toString()))
            // IMP-188: an ignored checkpoint is dead — clear its file so the
            // resume card does not keep offering it forever.
            val baseDir = checkpointDir
            if (baseDir != null && pending.runId != effectiveCheckpointRunId) {
                runCatching { AgentCheckpointCodec.clear(checkpointDir(base = baseDir, runId = pending.runId)) }
            }
        }
        if (resumed != null) {
            history.clear()
            history += resumedHistory(resumed)
            emit(RunEvent.State(now(), "checkpoint_resumed", resumed.step.toString()))
            // IMP-188: retire the interrupted run's checkpoint now that this
            // run has taken it — the resumed run gets a fresh run id, so the
            // terminal clear below (keyed by the new id) would leave the old
            // file behind to be offered again.
            val baseDir = checkpointDir
            if (baseDir != null && resumed.runId != effectiveCheckpointRunId) {
                runCatching { AgentCheckpointCodec.clear(checkpointDir(base = baseDir, runId = resumed.runId)) }
            }
        }
        return LoopSession(opening, offer, allToolNames, guards, recorder, executor, history, labels, inbox, resumed?.step ?: 0).run()
    }

    /** State shared by model turns and tool execution within one run; each suspension phase manages its own temporaries. */
    internal inner class LoopSession(
        private val opening: LoopOpening,
        private val offer: ToolOffer,
        private val allToolNames: List<String>,
        private val guards: OperationGuards,
        private val recorder: ActionRecorder,
        private val executor: ActionExecutor,
        private val history: MutableList<Message>,
        private val labels: Map<String, String>,
        private val inbox: RunInbox?,
        private val resumedStep: Int = 0,
    ) {
        private val task = opening.task
        private var note = ""
        private var emptyNudged = false
        private var progressOnlyTurns = 0
        private var truncatedCallTurns = 0
        // Only after calling tools is there material to check against; handing payment to the user is like approving an outward action - the answer needs a separate review
        private var acted = false
        private var paymentHandedOver = false
        // The user answered a follow-up and has done nothing else yet: an answer is owed now, so remind once to do it (see [owedFollowUp])
        private var answered: String? = null
        private var followUpNudged = false
        private var resultReadNudged = false
        private var languageNudged = false
        private var beforeAcceptNudged = false
        private var beforeAcceptCalls = 0
        // IMP-187: the 80% soft-budget wrap-up notice is injected once per run.
        private var budgetWrapUpNudged = false
        // A reply with a leaked tool call as text was just sent back once (see [LeakedToolCall]); calling tools normally resets this
        private var leakNudged = false
        // Since the last call whose result itself said the change succeeded (tools declare committed on the result, see [ToolExecution.committed]: saving a mini-app, recording an entry or undoing a batch, writing memory, changing a scheduled task, and Shiina's own settings), no call has failed yet.
        // Calling end_not_done now mostly uses it as a "finish": "task already complete, no need to end as failed", yet the task would be recorded as not done. Remind once first; only a repeat call counts.
        private var changeWentThrough = false
        private var endQuestioned = false
        // IMP-158: one total budget over every answer-path send-back below
        // (empty, leaked call, owed follow-up, beforeAccept, unread result,
        // language). Each guard is individually once-only, but alternating
        // kinds (or a guard reset by an intervening tool call) could still
        // bounce the model back and forth without ever delivering or
        // ending. Past the cap, handleAnswer stops nudging and delivers
        // as-is / ends per its existing per-guard rule instead of looping.
        private var totalNudges = 0
        private fun nudgeAllowed(): Boolean = totalNudges < MAX_TOTAL_NUDGES
        private fun countNudge() { totalNudges++ }
        private fun facts() = ReviewFacts(acted, paymentHandedOver || recorder.outwardActs > 0, recorder.lastChangeMark?.let { !tools.readSince(it) } == true)
        // On the web, each site looks up knowledge by domain only on first entry
        private val visitedSites = mutableSetOf<String>()

        // Where the task currently is (app, site, ...); given by the capability side from each call's result
        private var place: Place? = null
        private var stuck = StuckState()
        private var lastProgressVersion = guards.progressVersion
        private fun stuckAdvice(verdicts: List<GuardVerdict>, typed: String?): String? {
            val version = guards.progressVersion
            val (next, advice) = StuckAdvice.next(stuck, StuckInput(verdicts, typed, place?.name, version != lastProgressVersion))
            lastProgressVersion = version
            stuck = next
            return advice
        }
        private val track = StepTrack()
        private val eachLoop = EachLoopDetector()
        private val progress = TaskProgressTracker(::now, ::emit)
        private var firstToolStep: Int? = null
        private val newData = NewDataTracker()
        private fun acceptProgress(parsed: CompletionPlanBlock.Extracted, step: Int) = progress.acceptParsed(parsed, step)

        suspend fun run(): TaskState {
            // IMP-188: a resumed run already carries its completed steps in
            // history; route replay from the start would repeat them.
            if (resumedStep == 0) replayOpening()
            openingMark("replay")
            // IMP-188: resumed runs continue after the checkpointed step.
            for (step in (resumedStep + 1)..maxSteps) {
                val end = runStep(step)
                if (end != null) return end
                checkpoint(step)
            }
            appendSteers(history, inbox)
            offer.refresh()
            return finalTurn(task, history, offer.current, maxSteps + 1, labels, place, recorder, facts(), inbox, progress)
        }

        /** IMP-188: persist a checkpoint after a completed step (best-effort, never fails the run). */
        private fun checkpoint(step: Int) {
            val dir = checkpointDir ?: return
            val runId = effectiveCheckpointRunId ?: return
            if (step > AgentCheckpoint.MAX_CHECKPOINT_STEPS) return
            val cp = agentCheckpoint(
                runId = runId,
                conversationId = activeThreadId,
                goal = task,
                step = step,
                history = history.toList(),
                atMs = now(),
                note = note.take(200),
            )
            runCatching { AgentCheckpointCodec.save(checkpointDir(base = dir, runId = runId), cp) }
        }

        private suspend fun replayOpening() {
            // Before the first model call: if there is a suitable route, follow it without calling the model; hand back to the model when done or mismatched
            // Routes only record and replay on-phone approaches: tasks naming the web are not replayed
            if (flags.replay && replay != null && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX)) {
                replay.run(task, history, executor, ctx, track)?.let { place = it; acted = true; handsOn = true }
            }
        }

        private suspend fun runStep(step: Int): TaskState? {
            appendSteers(history, inbox)
            // IMP-187: per-run cost hard cap (high estimate end, tariffed
            // models only). Checked at step boundaries here and read-only in
            // the tally before each call; failures surface as TokenLimit.
            val costTally = currentCoroutineContext()[RunUsageTally]
            if (costTally != null && costTally.costBudget != null) {
                val cost = costTally.cost
                // IMP-187 verify: no !isPartial() gate here — isPartial() is
                // set by any retry (httpAttempts > 1), so gating on it
                // disabled the hard cap for the rest of the run. The
                // counted-part rule in RunUsageTally.checkCost applies.
                if (cost != null) {
                    val estimate = cost.estimate(runCatching { priceBook() }.getOrDefault(emptyMap()))
                    if (estimate != null && costTally.costCapCurrencyMatches(estimate)) {
                        val high = estimate.max?.toBigDecimalOrNull()
                        val cap = costTally.costBudget.toBigDecimalOrNull()
                        if (high != null && cap != null && high >= cap) {
                            return StopRules.modelFailed(
                                com.example.shiina.core.model.ModelError.TaskCostBudgetExceeded(
                                    costTally.costBudget, estimate.max.orEmpty(), estimate.currency,
                                ),
                            )
                        }
                    }
                }
            }
            // IMP-187: at 80% of the per-run token budget (or the monthly
            // cap), tell the model to wrap up with a closing summary instead
            // of spending to the hard cap and being cut off mid-tool. Once
            // per run; the hard caps in RunUsageTally still abort past 100%.
            // IMP-187 (remaining scope): the per-run COST budget gets the same
            // soft notice — fetch price tables only when a cost cap is set
            // (refused again on fetch failure, so the run stays uncapped).
            if (!budgetWrapUpNudged) {
                val tally = currentCoroutineContext()[RunUsageTally]
                val softTokens = tally != null && (tally.softBudgetReached() || tally.softMonthlyReached())
                val softCost = tally != null && tally.costBudget != null && tally.cost != null &&
                    tally.softCostReached(runCatching { priceBook() }.getOrDefault(emptyMap()))
                if (softTokens || softCost) {
                    budgetWrapUpNudged = true
                    emit(RunEvent.State(now(), "budget_wrap_up", RunUsageTally.SOFT_PERCENT.toString()))
                    // IMP-187 verify: name the budget that actually tripped;
                    // cost-only runs must not be told they spent "tokens".
                    val budgetLabel = when {
                        softTokens && tally != null && tally.tokenBudget != null -> "token budget"
                        softTokens && tally != null && tally.monthlyTokenBudget != null -> "monthly token budget"
                        softCost -> "cost budget"
                        else -> "budget"
                    }
                    history += ctx.notice(
                        "token_budget",
                        "You have used about ${RunUsageTally.SOFT_PERCENT}% of this task's $budgetLabel. " +
                            "Wrap up now: give a closing summary of what is done and what remains, instead of starting new steps.",
                    )
                }
            }
            if (maxSteps != Int.MAX_VALUE) TurnPolicy.beforeStep(TurnSnapshot(step, maxSteps))?.let { history += ctx.notice(it.source, it.text) }
            appendRuntimeState(history, place, labels, step, progress.pending(step, afterFirstTool = firstToolStep == step - 1))
            _state.value = TaskState.Running(step, note, progress = progress.state(step), subStatus = (_state.value as? TaskState.Running)?.takeIf { it.step == step }?.subStatus)
            offer.refresh()
            var asked = now()
            // Opening durations are recorded before waiting for the user to hand back control: manual takeover time does not count into opening
            reportOpening()
            tools.manualControl?.awaitAutomatic()
            val controlVersion = tools.manualControl?.version
            val routed = try {
                routedOrRedirect(inbox, history, offer.current, track, step, { asked = it }, previewFor(step))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return StopRules.modelFailed(e)
            }
            if (routed == null) {
                keepInterrupted(history, inbox, step)
                return null
            }
            tools.manualControl?.awaitAutomatic()
            if (controlVersion != tools.manualControl?.version) {
                history += ctx.notice("manual_control", "The screen changed. Read the current screen and reconsider the next step; the earlier proposed action was not executed.")
                return null
            }
            val (reply, used) = routed
            val rawText = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
            val parsed = CompletionPlanBlock.extract(rawText)
            parsed.stage?.let { stages?.reported(it) }
            acceptProgress(parsed, step)
            val text = parsed.text
            val cleanParts = cleanReplyParts(reply.parts, text)
            history += Message(Role.Assistant, cleanParts, Author.Shiina).also { caller.noteReply(it, used, reply.usage) }
            val calls = ReplyCalls(reply.parts) { acceptProgress(it, step) }
            note = text.ifEmpty { calls.action?.name ?: note }
            val tool = calls.action?.name
            val reason = calls.action?.let { tools.callReason(it.name, parseArgs(it.argsJson)) }
            val retryWaitMs = caller.lastRetryWaitMs
            val repliedAtMs = now()
            val latencyMs = repliedAtMs - asked - retryWaitMs
            // Text written alongside a call is a progress note; the live line on screen uses it first
            val narration = text.takeIf { !calls.isEmpty && it.isNotEmpty() }
            _state.value = TaskState.Running(step, note, tool, progress = progress.state(step), reason = reason, narration = narration,
                preview = text.takeIf { streamReplies && calls.isEmpty && it.isNotEmpty() },
                subStatus = (_state.value as? TaskState.Running)?.takeIf { it.step == step }?.subStatus)
            // A reply carrying calls is recorded after execution finishes: need to see whether the port reported a password field
            fun recordReply(argsJson: String?) = emit(RunEvent.ModelReply(
                now(), step, RunEvent.clip(Redactor.text(text)), tool, argsJson,
                reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs,
                if (caller.recordRoles) used.name else null, if (caller.recordRoles) caller.roleOf(used) else null, retryWaitMs = retryWaitMs,
                group = caller.groupOf(used),
                repliedAtMs = repliedAtMs,
                thinking = RunEvent.thinkingText(reply.parts), // CHAT-DEBUG
            ))

            val first = calls.action
            // A call inside a reply truncated by the output limit may have only half-written parameters: do not execute, return a truncation error for the model to redo; three in a row ends the task
            if (first != null && reply.stopReason == StopReason.MaxTokens) {
                recordReply(null)
                emit(RunEvent.State(now(), ReplyCalls.TRUNCATED_CALL, first.name))
                history += calls.truncated()
                if (++truncatedCallTurns >= 3) return StopRules.noAnswer()
                return null
            }
            truncatedCallTurns = 0
            return if (first == null) {
                handleAnswer(step, calls, text, reply.stopReason, ::recordReply)
            } else {
                handleTool(step, calls, first, reason, narration, ::recordReply)
            }
        }

        /** A reply without calls: progress note, final answer, and the checks before delivery. */
        private suspend fun handleAnswer(
            step: Int,
            calls: ReplyCalls,
            text: String,
            stopReason: StopReason,
            recordReply: (String?) -> Unit,
        ): TaskState? {
            if (!calls.isEmpty) {
                recordReply(null)
                history += calls.results()
                if (++progressOnlyTurns >= 3) return StopRules.noAnswer()
                return null
            }
            track.after(null, ok = false, guard = false, changed = null, recovery = false, app = null)
            recordReply(null)
            // When the model gives a final answer, first take in any in-flight user steer, then decide whether to deliver the answer.
            if (keepFinished(history, inbox)) return null
            // An empty reply or a half reply truncated by the output limit is not an answer: remind once, end if it happens again
            if (text.isEmpty() || stopReason == StopReason.MaxTokens) {
                // IMP-158: past the total nudge cap an empty reply ends the
                // same way a repeated one does (noAnswer) instead of
                // consuming another send-back.
                if (!nudgeAllowed()) return StopRules.noAnswer()
                val n = TurnPolicy.afterEmpty(emptyNudged, truncated = text.isNotEmpty()) ?: return StopRules.noAnswer()
                emptyNudged = true
                countNudge()
                history += ctx.notice(n.source, n.text)
                return null
            }
            emptyNudged = false
            // A tool call leaked verbatim as text (the server did not parse it as a call): not an answer. Send it back once and call again via the tool interface;
            // if it leaks again right after, end without handing the raw marker to the user
            val leaked = LeakedToolCall.find(text, allToolNames)
            if (leaked != null) {
                if (leakNudged || !nudgeAllowed()) return StopRules.toolCallAsText()
                leakNudged = true
                countNudge()
                emit(RunEvent.State(now(), "tool_call_as_text", RunEvent.clip(leaked)))
                TurnPolicy.leakedToolCall(leaked).let { history += ctx.notice(it.source, it.text) }
                return null
            }
            // The user just agreed to or answered something and then nothing was done: remind once to do it or explain why not; then review as usual
            val owed = owedFollowUp(answered).takeIf { !followUpNudged && nudgeAllowed() }
            if (owed != null) {
                followUpNudged = true
                countNudge()
                TurnPolicy.followUp(owed).let { history += ctx.notice(it.source, it.text) }
                return null
            }
            // IMP-158: beforeAccept is consulted at most MAX_BEFORE_ACCEPT times; a hook that always
            // returns Continue is sent back once (beforeAcceptNudged) and never loops the reviewer.
            // Past the total cap the answer is accepted as-is without another send-back.
            if (beforeAcceptCalls < MAX_BEFORE_ACCEPT_CALLS) {
                beforeAcceptCalls++
                val before = beforeAccept(text)
                if (before is BeforeAccept.Continue && !beforeAcceptNudged && nudgeAllowed()) {
                    beforeAcceptNudged = true
                    countNudge()
                    history += ctx.notice(Feedback["before_accept_source"], before.note)
                    return null
                }
            }
            val currentFacts = facts()
            if (!reviewFinalAnswer && currentFacts.unreadChange && !resultReadNudged && nudgeAllowed()) {
                resultReadNudged = true
                countNudge()
                history += ctx.notice("operation_result", "The result of the last action has not been read yet. Look at the current screen first to confirm the actual state, then answer; if it cannot be read, say so plainly.")
                return null
            }
            // The answer body is not in the language of the user's most recent sentence: send it back once for a full rewrite; deliver as-is if the rewrite still does not match
            if (!languageNudged && nudgeAllowed()) {
                val mismatch = ReplyLanguage.mismatch(latestWords, text)
                if (mismatch != null) {
                    languageNudged = true
                    countNudge()
                    TurnPolicy.language(mismatch).let { history += ctx.notice(it.source, it.text) }
                    return null
                }
            }
            // A reply without calls is the final answer; the product path only organises sources.
            val result = conclude(task, text, step, currentFacts, history)
            if (result != null) {
                // A steer arrived before delivery (during review or source organisation): do not finish; continue with it. Otherwise close the inbox; later words are the next thing.
                if (inbox?.closeUnlessSteered() == false) { keepFinished(history, inbox); return null }
                return result
            }
            return null
        }

        /** A reply with calls: batch steps, confirmation gate, single-step execution, and post-execution finishing judgement. */
        private suspend fun handleTool(
            step: Int,
            calls: ReplyCalls,
            first: Part.ToolCall,
            reason: String?,
            narration: String?,
            recordReply: (String?) -> Unit,
        ): TaskState? {
            emptyNudged = false
            leakNudged = false
            progressOnlyTurns = 0
            carriedBody = narration?.takeIf(AnswerCarry::isBody)
            acted = true
            if (tools.verb(first.name) !in DISCUSSION_LOOKUP_VERBS) handsOn = true
            if (firstToolStep == null) firstToolStep = step
            // Something else was done after the answer: that answer now has follow-through
            answered = null

            if (stages != null && tools.verb(first.name) !in setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser)) {
                stages.planIfNeeded(latestWords, stagePlanner ?: model)
            }
            trace?.toolStarted(step, first.name, first.id, now())
            val args = parseArgs(first.argsJson)

            // The step the user just agreed to must be done alone: steps in a batch carry no consent, mixed in they would be blocked by the gate, and the consent might be used up or invalidated by other steps
            if (((flags.batchSteps && first.name == DO_STEPS_TOOL) || tools.composite(first.name)) && confirmations?.hasGrant == true) {
                val content = fail("approved_step_first", APPROVED_STEP_FIRST).content
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true))
                recordReply(if (first.name == DO_STEPS_TOOL) BatchRunner.redactArgs(first.argsJson) else Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                recorder.result(step, first.name, tools.verb(first.name), content, JsonObject(emptyMap()), null, null, 0, "model", first.id)
                track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                return null
            }
            if (flags.batchSteps && first.name == DO_STEPS_TOOL) {
                val end = batch(first, calls, history, offer.current, guards, executor, track, eachLoop, step, note, first.name, reason, narration, recordReply = recordReply,
                    app = { place = it }, steerWaiting = { inbox?.hasSteers() == true },
                    noteVerdicts = { s, sub, v ->
                        // Count stuck reminders and repeated entry of the same text just like single steps
                        val typed = StuckAdvice.typedText(tools.verb(s.tool), parseArgs(s.argsJson), sub?.content)
                        stuckAdvice(v, typed)
                    })
                if (end != null) return end
                // IMP-188: a completed batch is a completed tool round, but
                // this branch bypasses run()'s post-step checkpoint — write
                // it here so a kill in the closing turn still resumes after it.
                checkpoint(step)
                if (progress.plan.complete) return finalTurn(task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress, Closeout.Completed)
                return null
            }

            val verb = tools.verb(first.name)
            val offScreen = tools.offScreen(first.name)
            val running = TaskState.Running(step, note, first.name, progress = progress.state(step), reason = reason, narration = narration)
            gateState = running
            var advice: String? = null
            var waitsForUser = false
            val action = executor.run(first, Origin.Model(step), object : FollowUp {
                override suspend fun resolve(exec: ToolExecution): ToolExecution? {
                    var e = exec
                    (e.outcome as? Outcome.Confirm)?.let { e = user.confirm(it, step, running) }
                    // Something waiting on the user (follow-up, handover): record this reply before waiting, so it survives in the run record if the task is cancelled while waiting
                    waitsForUser = e.outcome is Outcome.Input || e.outcome is Outcome.Takeover
                    if (waitsForUser) recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                    // The follow-up answer (or timeout) is this call's tool result, pairing call with result
                    (e.outcome as? Outcome.Input)?.let { o ->
                        e = user.input(o, running)
                        if (e.content["ok"] == JsonPrimitive(true)) answered = o.prompt
                    }
                    // Waiting until handover: the handover outcome is this call's tool result; cancelling the task ends it here
                    (e.outcome as? Outcome.Takeover)?.let { e = user.takeover(it, running) ?: return null }
                    return e
                }

                override suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented {
                    val e = exec
                    val a = stuckAdvice(verdicts, StuckAdvice.typedText(verb, args, e.content))
                    advice = a
                    val content = if (verdicts.isEmpty() && advice == null) e.content
                    else JsonObject(e.content +
                        (if (verdicts.isEmpty()) emptyMap() else mapOf("guard" to JsonArray(verdicts.map { it.toJson() }))) +
                        (advice?.let { mapOf("advice" to JsonPrimitive(it)) } ?: emptyMap()))
                    val isError = (e.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
                    history += calls.results(Part.ToolResult(first.id, ScreenElementTable.text(content, flags.tablesAtBirth && !isError), isError, e.observations.map { it.tag }))
                    // Only record as-is text when the port explicitly says "not a password field"
                    val secret = (e.content["secret"] as? JsonPrimitive)?.booleanOrNull != false
                    if (!waitsForUser) recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secret))
                    return Presented(e, content)
                }

                override fun refused(content: JsonObject) {
                    history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true))
                    recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                }

                // An off-screen step that the tool declares needs asking (dialling, reset-and-clear): ask on the spot with the same confirmation card as payment; the declaration is this step itself
                override suspend fun approve(request: ConfirmationRequest, taskWide: Boolean): ToolExecution =
                    user.confirm(Outcome.Confirm(request, request.app, taskWide, payment = false), step, running)
            })
            val ran = when (action) {
                is ActionOutcome.Cancelled -> return TaskState.Cancelled
                is ActionOutcome.Refused -> {
                    guards.stop?.let {
                        recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                        return StopRules.guard(it)
                    }
                    // An app-permission denial was already handed to the model as a tool result by the execution entry: do not end the task; let the model switch routes or explain to the user
                    if (AppAccessDenied.isAppAccessCode(action.code) || action.code == com.example.shiina.core.run.ManualControl.CHANGED) {
                        track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                        return null
                    }
                    // A single model step is only stopped by the guard, blocked by the confirmation gate, or skipped for targeting Shiina itself; any other refusal means the execution entry and here disagree
                    check(action.hit != null || action.code == Refusals.OWN_APP) { "unexpected refusal ${action.code} for ${first.name}" }
                    // Blocked by the confirmation gate: does not count toward failure circuit-breaking; hand to the model to run the confirmation flow
                    track.after(tools.verb(first.name), ok = false, guard = action.before.isNotEmpty(), changed = null, recovery = false, app = null)
                    return null
                }
                is ActionOutcome.Ran -> action
            }
            val exec = ran.exec
            val noNewData = newData.after(verb, exec)
            if (noNewData) emit(RunEvent.State(now(), "no_new_data", NewDataTracker.LIMIT.toString()))
            if (verb == Verb.HandToUser && (args["reason"] as? JsonPrimitive)?.contentOrNull == PAYMENT) paymentHandedOver = true
            val isError = (exec.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
            noteResultEvents(verb, exec.content)
            exec.place?.let { place = it }
            track.after(tools.verb(first.name), !isError, ran.verdicts.isNotEmpty() || advice != null, exec.changed, false, exec.place?.name)
            if (eachLoop.feed(verb, !isError)) {
                history += ctx.notice(EACH_LOOP_SOURCE, Feedback.format("loop.repeating_items", "count" to EachLoopDetector.REPEATS))
                track.markRecovery()
            }
            val picture = ran.picture
            val shotId = ran.shotId
            if (picture != null && shotId != null) {
                record { sink.media(activeRunId, shotId, picture) }
                media.getOrPut(step) { mutableListOf() } += shotId
                emit(RunEvent.Media(now(), shotId, step, RunEvent.placeLabel(place)))
            }

            val questionEnd = verb == Verb.EndNotDone && exec.outcome is Outcome.Failure && changeWentThrough && !endQuestioned
            if (verb != Verb.EndNotDone) {
                if (isError) changeWentThrough = false
                else if (exec.committed) changeWentThrough = true
            }
            val stopNow = guards.stop ?: executor.offScreenStop
            val end = StopRules.afterAction(exec.outcome, stopNow)
            if (end != null) {
                if (stopNow == null && questionEnd) {
                    endQuestioned = true
                    emit(RunEvent.State(now(), "end_not_done_questioned", first.name))
                    history += ctx.notice(END_QUESTION_SOURCE, Feedback["loop.end_not_done_after_change"])
                    return null
                }
                // When the model itself says it cannot finish (end_not_done) and the user just added words: do not finish; continue with those words. A guard stop still ends.
                if (stopNow == null && exec.outcome is Outcome.Failure && inbox?.closeUnlessSteered() == false) {
                    appendSteers(history, inbox)
                    return null
                }
                return end
            }

            if (exec.images.isNotEmpty()) {
                // An image file read is not a screen capture, so no screenshotId
                history += Message(Role.User, listOf(Part.Text(NoticePolicy.imageNote(verb, offScreen))) +
                    exec.images.mapIndexed { i, img -> tools.modelImage(img, if (offScreen) null else exec.imageIds.getOrNull(i)) }, Author.Shiina)
            }
            for (lookup in NoticePolicy.knowledgeAfter(verb, exec.place, !isError)) when (lookup) {
                is KnowledgeLookup.App -> injectKnowledge(history, knowledge?.byPackage(lookup.pkg), lookup.pkg)
                // The same knowledge is never injected twice
                is KnowledgeLookup.Site -> if (visitedSites.add(lookup.host)) injectKnowledge(history, knowledge?.byDomain(lookup.host), null)
            }
            if (progress.plan.complete || noNewData) {
                // IMP-188: this tool round completed, but the run now ends
                // via finalTurn — checkpoint first so a kill during the
                // closing turn still resumes after this step.
                checkpoint(step)
                return finalTurn(
                    task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress,
                    if (progress.plan.complete) Closeout.Completed else Closeout.NoNewData,
                )
            }
            return null
        }
    }

    companion object {
        const val STEER_MARKER = "<user_interjection>"
        /** Source name of the reminder when end_not_done is called again after a change succeeded (see handleTool). */
        const val END_QUESTION_SOURCE = "end_not_done"
        const val DEFAULT_MAX_STEPS = 60
        /** Run event name for opening-phase durations in milliseconds, see [reportOpening]. */
        const val OPENING_STATE = "opening_ms"
        /** App candidates given to the model at the start (package names, comma-separated), see [AppCandidates]. */
        const val APP_CANDIDATES_STATE = "app_candidates"
        /** Run-record event name for the stop account assembled after cancellation (full text is in detail). */
        const val STOP_SUMMARY_STATE = "stop_summary"
        /** Normal tasks have no fixed step cutoff; explicit step budgets are only for evaluation and subtasks with a specified cap. */
        const val UNLIMITED_STEPS = Int.MAX_VALUE
        /** What this step shows on screen during review. */
        const val VERIFYING_NOTE = "Verifying result"
        val APPROVED_STEP_FIRST: String get() = Feedback["approved_step_first"]
        /** Prefix for the parts still mismatched after one send-back, in the outcome note (the UI marks each via [TaskState.Succeeded.unconfirmed]). */
        const val UNCONFIRMED_NOTE = "Unconfirmed:"
        /** Reason given when hand_to_user hands payment to the user; payment is irreversible, so the answer needs a separate review. */
        internal const val PAYMENT = "payment"
        /** Source label for repeated-work reminders. */
        internal const val EACH_LOOP_SOURCE = "each loop"
        const val DEFAULT_INPUT_TIMEOUT_MS = 15 * 60_000L
        /** IMP-158: total answer-path send-backs (see LoopSession.totalNudges) before delivery/termination instead of another nudge. */
        const val MAX_TOTAL_NUDGES = 6
        /** IMP-158: how many times the beforeAccept hook is consulted per run; past this the answer is accepted as-is. */
        const val MAX_BEFORE_ACCEPT_CALLS = 3
        /** Reminder in the tool result after handing back control (UI tests recognise it by this). */
        val HANDBACK_NOTE: String get() = UserExchange.HANDBACK_NOTE

        /** The user tapped "I finished it myself". */
        val USER_FINISHED_NOTE: String get() = Feedback["user_finished_note"]
    }

    internal fun now() = clock()

    // Opening phase timings: recorded once as opening_ms (ms per phase) before the first model call, then cleared
    internal var openingMarks = mutableListOf<Pair<String, Long>>()
    internal fun openingMark(name: String) { if (openingMarks.isNotEmpty()) openingMarks += name to now() }
    internal fun reportOpening() {
        if (openingMarks.size < 2) return
        openingMark("ask")
        val detail = openingMarks.zipWithNext { (_, a), (name, b) -> "$name=${b - a}" }.joinToString(",")
        openingMarks = mutableListOf()
        emit(RunEvent.State(now(), OPENING_STATE, detail))
    }

    internal fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    internal inline fun record(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A recording failure does not affect the task
        }
    }

    internal fun emit(e: RunEvent) = record { sink.event(e) }

    internal fun ended(end: TaskState?): RunEvent.TaskEnded = when (end) {
        // Reviewed but not verified (including marked unconfirmed): record as unverified, the same wording as evaluation and conversation records
        is TaskState.Succeeded -> RunEvent.TaskEnded(now(), if (end.doubtful) "unverified" else "succeeded", Redactor.text(end.answer))
        is TaskState.Failed -> RunEvent.TaskEnded(now(), "failed", Redactor.text(end.reason), end.kind.name.lowercase())
        TaskState.Cancelled -> RunEvent.TaskEnded(now(), "cancelled", FailureTexts.text(FailureCode.Cancelled))
        else -> RunEvent.TaskEnded(now(), "error", FailureTexts.text(FailureCode.Aborted))
    }

    internal fun waitingEvent(s: TaskState): RunEvent.State = when (s) {
        is TaskState.Held -> RunEvent.State(now(), s.reason.code, detail(s.reason.why))
        else -> RunEvent.State(now(), s::class.simpleName.orEmpty(), "")
    }
}

/** Wording when the user names the web channel (also prepended to the goal when evaluation forces the web channel). */
private const val WEB_CHANNEL_PREFIX = "Use the web "
