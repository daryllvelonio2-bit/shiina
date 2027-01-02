package com.example.shiina.chat

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.example.shiina.capsule.CapsuleLine
import com.example.shiina.capsule.CapsuleStateHolder
import com.example.shiina.capsule.CapsuleVisualState
import com.example.shiina.debug.ChatDebugRecorder // CHAT-DEBUG
import com.example.shiina.diagnostics.AgentScreenLog
import com.example.shiina.diagnostics.DevOptionsStore
import com.example.shiina.diagnostics.DiagLog
import com.example.shiina.runrecords.RunRecordStatus
import com.example.shiina.core.run.trace.TraceStore
import com.example.shiina.runrecords.OtlpExport
import com.example.shiina.settings2.WebSearchStore
import com.example.shiina.settings2.loadValues
import com.example.shiina.runrecords.RunRecordStore
import com.example.shiina.runrecords.RunEventsStore
import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.GeneratedAudio
import com.example.shiina.core.agent.GeneratedPhoto
import com.example.shiina.core.agent.GeneratedVideo
import com.example.shiina.core.agent.GateReason
import com.example.shiina.core.agent.ModelRouter
import com.example.shiina.core.agent.OutcomeJudge
import com.example.shiina.core.agent.RetryingChatModel
import com.example.shiina.core.agent.SpeedFlags
import com.example.shiina.core.agent.StopSummary
import com.example.shiina.core.agent.SystemPrompt
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.TaskStages
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.search.DirectFetch
import com.example.shiina.core.assembly.legacyNames
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.learn.memory.MemoryExtractor
import com.example.shiina.core.learn.memory.MemorySaver
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.SkillFetch
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.memory.RunNotes
import com.example.shiina.browser.BrowserStore
import com.example.shiina.core.assembly.recordedTools
import com.example.shiina.core.agent.RunOutcome
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.knowledge.KnowledgeStore
import com.example.shiina.core.learn.replay.RouteMatcher
import com.example.shiina.core.learn.replay.RouteRecorder
import com.example.shiina.learn.FileRouteStore
import com.example.shiina.core.learn.memory.TaskMemoryRecorder
import com.example.shiina.core.learn.skills.SkillFollow
import com.example.shiina.core.learn.skills.SkillOutcomes
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.skills.AppKnowledgeFiles
import com.example.shiina.core.model.GeminiImageModel
import com.example.shiina.core.model.GeminiTtsModel
import com.example.shiina.core.model.ImageAspect
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageDialect
import com.example.shiina.core.model.OpenAiImagesModel
import com.example.shiina.core.model.OpenAiSpeechModel
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.VendorImageModel
import com.example.shiina.core.model.VideoBackends
import com.example.shiina.core.model.VideoEndpoint
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunRecords
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.record.RunSummary
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.core.workspace.WorkspacePathCheck
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.files.SandboxWorkspaceDirs
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.SafetyPolicyStore
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.AppPaceStore
import com.example.shiina.settings.AccountStore
import com.example.shiina.settings.ConversationSettingsStore
import com.example.shiina.settings.DecisionModelStore
import com.example.shiina.settings.MediaSettingsPorts
import com.example.shiina.settings.ModelGroupStore
import com.example.shiina.settings.PROVIDER_CHATGPT
import com.example.shiina.settings.PROVIDER_OPENROUTER
import com.example.shiina.settings.PROVIDER_XAI
import com.example.shiina.settings.RoleChoices
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.ModelRole
import com.example.shiina.core.model.usage.ConversationMeter
import com.example.shiina.core.model.usage.UsagePurpose
import com.example.shiina.core.model.usage.UsageSink
import com.example.shiina.core.model.usage.UsageSource
import com.example.shiina.core.model.usage.metered
import com.example.shiina.core.model.usage.PriceBook
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunHandle
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.ChildAgentRunner
import com.example.shiina.core.run.FileChildRunStore
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.run.ParallelCapability
import com.example.shiina.core.run.PhoneSeats
import com.example.shiina.core.run.RunPhase
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.TaskChip
import com.example.shiina.core.run.seatWaitCopy
import com.example.shiina.core.run.start
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.model.decision.ChatDecisionModel
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Phase-1-minimal wiring of the core AgentLoop into Shiina chat, mirroring
 * Shiina's RunAgentStage/RunToolStage assembly with every capability off:
 *
 * - Model: built by ProviderModelFactory from the persisted provider.
 * - Tools: `toolDispatcher` with [PhoneScreenPort] wrapping the real
 *   [AnyAppScreenPort], so the phone capability opens whenever the
 *   accessibility service is on (the assembler drops it when the service
 *   is off). Capabilities are `null` on the spec: that is Shiina's default
 *   set.
 * - Web (P113): the built-in browser port ([BrowserStore.webPort]) plus
 *   [DirectFetch] for `web_fetch` (Shiina's always-direct fallback when no
 *   Ollama search is configured; Shiina has no search-provider store yet,
 *   so `web_search` tool stays absent and core's fetch failure text points
 *   the model at the browser). Sandbox (P114): the shared [sandbox] port
 *   when the host supplies one; its `run` still refuses honestly until a
 *   launcher exists (see SandboxPortImpl), while file tools operate on the
 *   real workspace dirs.
 * - Phone wiring (P108–P127): `deepLinks=true` so `phone_open_link` is
 *   offered (P108 gate); the vision service is the persisted vision pick (P4),
 *   so screenshot/describe/find_visually work when a vision model is
 *   configured and stay gated by core otherwise; the real
 *   `AndroidPhoneDataPort` supplies `phoneData` (P123–P127) and
 *   `AndroidSelfPort` supplies `self`/`selfOperate` (P116). General tools
 *   (P115) come from core's GeneralGroup via the same dispatcher; `wait`,
 *   `ask_user` need no app port. P110–P112 (launch/list, share, alarms/
 *   calendar, take/present, other-user copies) run through the wrapped
 *   port; `phone_system_command` stays honestly `no_app_open` (no shell
 *   helper this wave) and `phone_ask_app_ai` is retired in core.
 * - Memory: Shiina's RunPrepStages wiring — the shared core MemoryStore +
 *   ProfileStore + TaskMemoryStore from [MemoryRuntime] go into both the
 *   tool config (memory_search/save/edit, profile_edit) and the AgentLoop
 *   (memory retrieve/inject + profile snapshot), with a fresh
 *   [UserUtterances] per run. After a succeeded run, Shiina's auto-extract
 *   ([MemoryExtractor]) runs in the background and publishes RunNotes.
 * - AgentLoop: Shiina's product settings reduced to what text chat needs —
 *   knowledge/screenMaps null, confirmations gate present,
 *   reviewFinalAnswer off with verifier null (Shiina's own product path: with
 *   review off, conclude() only collects sources and never consults a
 *   verifier), streamed replies on so preview text reaches the UI, no step
 *   limit, 5-minute input/confirm timeouts matching the chat card copy.
 * - Roles/seats/children (P4/P14/P26/P28/P29): the persisted light pick
 *   drives a ModelRouter (lightSteps only) and the stage planner; main
 *   resolution (see start()) keeps a concrete per-chat/persisted pick,
 *   else consumes the first usable Main model group as a core ModelPool
 *   (ProviderModelFactory.buildGroupPool: strategy/health/sticky
 *   failover inside the pool), else a signed-in account model (P37),
 *   else the persisted fallback chain (ProviderStore.fallbackChain) as
 *   [AgentLoop]'s modelFallbacks; a
 *   TaskStages instance publishes its ordinal to the capsule chip; the
 *   AgentLoop gate takes a process-wide PhoneSeats seat at the first gated
 *   write; spawn_agent runs through a ChildAgentRunner host; and one
 *   ManualControl per run is assigned to the dispatcher and its children
 *   (the takeover UI in RunDetailPage calls begin/end/userInput on it —
 *   see [manualControl]).
 * - Run entry: [AgentLoop.start] (RunHandle) so steer/answer/confirm/cancel
 *   all go through the one RunInbox, like Shiina.
 */
class ChatLoopRunner(
    private val scope: CoroutineScope,
    private val context: Context,
    /**
     * The host's one shared sandbox port (also mounted by TerminalRoot), so
     * terminal state and task runs see the same workspaces. Null keeps
     * sandbox tools off, as before.
     */
    private val sandbox: SandboxPortImpl? = null,
    /**
     * The conversation this run belongs to (thread id, tool/memory
     * provenance, workspace). Null falls back to "shiina-chat" only.
     */
    private val conversationId: String? = null,
    /**
     * P117 media callbacks: generated workspace media lands on the task's
     * chat surface (ChatState stamps it onto the persisted turn/cards).
     * Null callbacks keep generation silent-but-working off the chat page.
     */
    private val onGeneratedAudio: (GeneratedAudio) -> Unit = {},
    private val onGeneratedPhoto: (GeneratedPhoto) -> Unit = {},
    private val onGeneratedVideo: (GeneratedVideo) -> Unit = {},
    /**
     * P194 guest run (group non-owner with phone tasks off): chat-only,
     * fixed at construction like Shiina's TaskRun.guest. Propagated into
     * RunSpec.guest in start() (core RunAssembler then offers no
     * capability and only GUEST_VERBS general tools), and the owner-data
     * wiring in start() (memory/profile, personal knowledge/skills, MCP,
     * learning, replay) is withheld to match Shiina's guest execution.
     */
    private val guest: Boolean = false,
    /** P194: the group member this guest turn speaks for (group prompt section); null = unnamed. */
    private val guestMemberId: String? = null,
    /** Attendance at dispatch; Present = foreground chat send. */
    private val attendance: com.example.shiina.core.run.Attendance = com.example.shiina.core.run.Attendance.Present,
    /**
     * P32 channel-origin unlock producer: the channel peer this run was
     * dispatched for, or null for every non-channel run. When set, the run
     * carries [com.example.shiina.core.run.RunOrigin.Channel] provenance
     * and the P32 gate asks [channelUnlock] (the channels-owned producer
     * in ChatState, owner-DM only) instead of the local/remote switches.
     * Null keeps the previous Ui/local behaviour exactly, so no run gains
     * unlock authorization it did not have.
     */
    private val channelPeer: com.example.shiina.core.run.ChannelPeer? = null,
    /**
     * P32: per-channel unlock verdict producer, by channel id (see
     * [com.example.shiina.core.run.taskUnlockAuthorization]). Null verdict
     * = that channel does not support unlock. Consulted only for
     * channel-origin runs; re-read at dispatch time by core.
     */
    private val channelUnlock: (String) -> ((com.example.shiina.core.run.ChannelPeer) -> Boolean)? = { null },
    /** P32: fired after this run's gate performs a real task-driven unlock, arming
     *  the service's relock obligation. No-op for direct/non-service runs. */
    private val onTaskUnlocked: () -> Unit = {},
    /**
     * IMP-182: asks producer for channel-origin runs. When set (with
     * [channelPeer]), the run's AgentLoop publishes its
     * Input/Confirm/Takeover asks through this Interaction (the core
     * ChannelInteraction over the originating channel) so the owner
     * gets the question — and for Confirm asks, the Allow/Deny buttons —
     * in the channel the task came from instead of only an in-app card.
     * Null keeps the previous LocalInteraction: every non-channel run
     * is unchanged.
     */
    private val channelInteraction: com.example.shiina.core.run.Interaction? = null,
    /**
     * Inbox copies of this send's image attachments: encoded as real model
     * images in [start] (on IO, through ModelImage like every other picture
     * the model sees) so the model sees the picture itself, not only its
     * file name. Empty for plain sends, scheduled and channel runs.
     */
    private val goalImageFiles: List<File> = emptyList(),
    /**
     * This conversation's meter: installed around the run so the provider's
     * real main-loop input for this conversation is recorded (see
     * ChatState.conversationMeter). Null = no context reading (service and
     * other non-chat runs).
     */
    private val conversationMeter: ConversationMeter? = null,
    /**
     * Persistent worker session: the run's [RunSpec.fullHistory] — the
     * conversation's whole stored transcript reaches the model untrimmed.
     * Set only for worker jobs (see ChatState.sendToWorker).
     */
    private val fullHistory: Boolean = false,
    /**
     * Persistent workers for the send_to_worker / create_worker tools:
     * a ChatState's [com.example.shiina.chat.ChatState.workerPort]. Only a
     * main UI task gets one (never guest, service, or child runs), so the
     * tools are offered only there — workers are a phone-owner concept.
     */
    private val workers: com.example.shiina.core.run.WorkerPort? = null,
    /**
     * IMP-188: checkpoint this run resumes from; forwarded to the loop as
     * resumeFrom so steps 1..N-1 are not repeated. Null = fresh run.
     */
    private val resumeFrom: com.example.shiina.core.agent.AgentCheckpoint? = null,
) {
    var loop: AgentLoop? = null
        private set
    var handle: RunHandle? = null
        private set
    /** IMP-158: this run's child host, published so stop() can cancelAll its children. */
    var childHost: ChildAgentRunner? = null
        private set
    /** IMP-158: this run's id, published so stop() knows which parent to cancelAll for. */
    var runId: com.example.shiina.core.run.RunId? = null
        private set

    // IMP-031: publication flows for loop/handle. start() assigns loop then
    // handle on its IO setup coroutine after heavy assembly (fonts, stores,
    // MCP) — callers that need them (bridgeServiceRunner, TaskRunControl)
    // await these flows instead of polling the plain vars on a delay loop.
    // The plain vars stay the synchronous read path (stop/send/currentState
    // and every other `runner.loop`/`runner.handle` reader).
    private val _loopFlow = MutableStateFlow<AgentLoop?>(null)
    val loopFlow: StateFlow<AgentLoop?> = _loopFlow.asStateFlow()
    private val _handleFlow = MutableStateFlow<RunHandle?>(null)
    val handleFlow: StateFlow<RunHandle?> = _handleFlow.asStateFlow()

    /** Suspends until this runner publishes its [AgentLoop] (see [loopFlow]). */
    suspend fun awaitLoop(): AgentLoop = loopFlow.first { it != null }!!

    /** Suspends until this runner publishes its [RunHandle] (see [handleFlow]). */
    suspend fun awaitHandle(): RunHandle = handleFlow.first { it != null }!!

    /**
     * P29: this run's manual-control handle, assigned to the dispatcher (and
     * shared with children). The takeover UI drives begin/end/userInput;
     * until it does, the dispatcher stays Automatic, as with a null handle.
     */
    var manualControl: ManualControl? = null
        private set

    /** P32: per-run screen control published for phone tools (null until a run starts). */
    var screenControl: com.example.shiina.core.run.ScreenControl? = null
        private set

    /** P32: process-wide wake-lock pair; one RunWakeLocks lease per run. */
    private val wakeLocks = com.example.shiina.keepalive.TaskWakeLocks.create(context, scope)

    private var subscription: AutoCloseable? = null

    /**
     * P240: eval-harness binding - runs core EvalTasks through this runner
     * (eval/ChatLoopEvalBinding drives [start] and maps the terminal state;
     * sequential use only, one live run at a time).
     */
    fun asEvalTaskRunner(
        model: ChatModel,
        priorTurns: List<Turn> = emptyList(),
    ): com.example.shiina.eval.RunEvalTask =
        com.example.shiina.eval.ChatLoopEvalBinding.runEvalTask(
            runner = this, model = model, priorTurns = priorTurns,
        )

    /**
     * Starts a run for [goal]. [onState] receives every TaskState (the UI
     * reducer), [onActivity] receives tool-activity events for the card's
     * step list, and [onFinished] fires once with the terminal state.
     * Returns the job awaiting completion (cancelling it does not stop the
     * run by itself — call [stop] for that).
     */
    fun start(
        model: ChatModel,
        goal: String,
        priorTurns: List<Turn>,
        onState: (TaskState) -> Unit,
        onActivity: (RunEvent.Activity) -> Unit,
        onFinished: (TaskState) -> Unit,
        onEvent: (RunEvent) -> Unit = {},
        onRunId: (String) -> Unit = {},
    ): Job {
        val appCtx = context.applicationContext
        val effectiveConversationId = conversationId ?: "shiina-chat"
        // IMP-009 (decompose slice): the cross-workspace branch-gate wiring
        // that used to be inlined here (project lookup, workspace resolver,
        // sibling listing, gate construction) now lives in
        // [workspaceGateForRun] below — same values, same guest rule.
        val gateWiring = workspaceGateForRun(effectiveConversationId)
        val appWorkspaceGate = gateWiring.gate
        val workspaceSiblings = gateWiring.siblings
        val ownWorkspaceWire: () -> String = gateWiring.ownWire
        // Host integration (P234/P171): the developer-options switches are
        // read here, once per run — verboseLoopLog mirrors every RunEvent
        // into DiagLog, recordRunHistory gates the P238 run-record write.
        // A missing/corrupt file yields the defaults (record on, log off).
        val devOptions = DevOptionsStore.load(context)
        val runStartedAtMs = System.currentTimeMillis()
        val toolNames = mutableListOf<String>()
        // P144/P146: every RunEvent of this run, for the terminal
        // task-memory summary + followed-skill outcome recording below.
        val accumulatedEvents = java.util.Collections.synchronizedList(mutableListOf<RunEvent>())
        // P238: this run's screenshot frames (mediaId -> PNG as delivered),
        // persisted at terminal via RunEventsStore into runs/<id>/screens/.
        // Bounded like SourcePixelStore so a long run cannot grow it without limit,
        // and cleared in the terminal finally below once persisted.
        val runFrames = java.util.Collections.synchronizedMap(mutableMapOf<Int, ByteArray>())
        // P32: this run's own virtual-screen port (children get separate ones;
        // only the run's finishes the display at terminal, below).
        var runVport: com.example.shiina.cap.phone.vdisplay.VirtualScreenPort? = null
        // P32: the main run's wrapped screen port, kept so teardown can stop
        // the muter's periodic verification feed before restoreAll.
        var runScreenPort: PhoneScreenPort? = null
        var capsuleThreadPublished = false
        val spec = RunSpec(
            id = RunId("shiina-${UUID.randomUUID()}"),
            goal = goal,
            threadId = effectiveConversationId,
            priorTurns = priorTurns,
            // P32: channel-origin runs carry the Channel origin so the
            // gate asks the channels producer; every other run stays Ui.
            provenance = RunProvenance(
                origin = if (channelPeer != null) com.example.shiina.core.run.RunOrigin.Channel
                else com.example.shiina.core.run.RunOrigin.Ui,
                attendance = attendance,
            ), // Channel when a peer was stamped, else Ui + captured attendance: ask_user stays available
            capabilities = null, // Shiina's default set; emptySet() would open nothing at all
            // P194: guest runs are chat-only — RunAssembler drops every
            // capability provider and keeps only GUEST_VERBS general tools.
            guest = guest,
            // Persistent worker session: whole transcript, untrimmed (see ctor).
            fullHistory = fullHistory,
            // IMP-187: per-run + monthly budgets from Settings (blank = none).
            // IMP-187 verify: the Settings cost field is denominated in CNY,
            // so the cap is currency-scoped and never trips on USD estimates.
            tokenBudget = SettingsPrefs.getRunTokenBudget(appCtx),
            costBudget = SettingsPrefs.getRunCostBudget(appCtx),
            costBudgetCurrency = "CNY",
            monthlyTokensBefore = runCatching {
                com.example.shiina.notifications.ProactiveTriageHooks.sharedLedger(appCtx).tokensThisMonth()
            }.getOrDefault(0L),
        monthlyTokenBudget = SettingsPrefs.getMonthlyTokenBudget(appCtx),
        )
        // Memory wiring mirrors Shiina's RunPrepStages: the stores are read off
        // the main thread (first access decrypts the memory file), then the
        // same instances go to the tools and to the AgentLoop.
        return scope.launch(Dispatchers.IO) {
            // IMP-009 (decompose slice): memory/skills/knowledge/media/IO/MCP
            // prep that used to be inlined here now lives in [prepareToolAssembly]
            // below — same guest gating, same failure degradation, no behavior change.
            val prep = prepareToolAssembly(spec, priorTurns, effectiveConversationId)
            val runtime = prep.runtime
            val memory = prep.memory
            val memoryDb = prep.memoryDb
            val profileSnapshot = prep.profileSnapshot
            val utterances = prep.utterances
            val personalSkills = prep.personalSkills
            val skills = prep.skills
            val knowledgeStore = prep.knowledgeStore
            val routeStore = prep.routeStore
            val mediaPorts = prep.mediaPorts
            val deviceFiles = prep.deviceFiles
            val folderImporter = prep.folderImporter
            val miniAppPort = prep.miniAppPort
            val runRecords = prep.runRecords
            val channelOwner = prep.channelOwner
            val pluginTools = prep.pluginTools
            val pluginRunner = prep.pluginRunner
            val promptHook = prep.promptHook
            val mcpConnections = prep.mcpConnections
            // IMP-009 (decompose slice): session headers, decision model,
            // light/main/group/account resolution and the fallback chains
            // that used to be inlined here now live in [resolveModelChain]
            // below — same values, same metering, no behavior change.
            val modelChain = resolveModelChain(model, goal, effectiveConversationId, appCtx)
            val effectiveModel = modelChain.effectiveModel
            val lightModel = modelChain.lightModel
            val routedLight = modelChain.routedLight
            val lightFallbacks = modelChain.lightFallbacks
            val fallbackModels = modelChain.fallbackModels
            val sessionContextWindow = modelChain.sessionContextWindow
            val meterRaw = modelChain.meterRaw
            val sessionHeaders = modelChain.sessionHeaders
            val runSnapshot = modelChain.runSnapshot
            val effectiveMainModelId = modelChain.effectiveMainModelId
            val decisionBuilt = modelChain.decisionBuilt
            val autoConfirm = modelChain.autoConfirm
            val basePrompt = SystemPrompt.withLanguage(
                // P194: guest turns get Shiina's group-member prompt section
                // (not the owner; the member id fills {{member}}).
                if (guest) SystemPrompt.inGroup(
                    SystemPrompt.identity("Shiina"), false, guestMemberId.orEmpty(),
                ) else SystemPrompt.identity("Shiina"),
                // Settings language is authoritative (never the device default,
                // which could force Chinese via Locale.setDefault leftovers).
                SettingsPrefs.getLanguageTag(appCtx),
            )
            // P29: one ManualControl per run; the dispatcher honours it once
            // the takeover UI calls begin/end on [manualControl].
            val runManualControl = ManualControl()
            manualControl = runManualControl
            // P32: per-run wake locks + app muter + screen control (S4c snippet).
            val runWakeLocks = wakeLocks.newRun()
            val runMuter = com.example.shiina.keepalive.AppMuter.create(context, failed = { pkg ->
                DiagLog.record("app_mute_failed", "$pkg may make sound")
            })
            screenControl = com.example.shiina.keepalive.A11yScreenControl.create(
                context, spec.id.value, runManualControl,
            )
            // IMP-145: this run's mute watchdog. PhoneScreenPort's own feed
            // (startMuterFeed, wired in buildMainDispatcher) already ticks
            // check(-1) every PLAYBACK_CHECK_MS; this runner-scoped child
            // job adds the two things that feed cannot see:
            // releaseShownOnMain (a muted app the user is now visibly using
            // on the main screen gets its sound back mid-task — previously
            // 0 production callers) and check() against the real
            // virtual-display id (check(-1) never discovers apps audible on
            // the agent display). Child of this launch, so cancelling the
            // run stops it; teardownRun cancels it before restoreAll.
            val muterWatchdog = launch(Dispatchers.IO) {
                while (isActive) {
                    delay(PhoneScreenPort.PLAYBACK_CHECK_MS)
                    if (!isActive) break
                    runCatching { runMuter.releaseShownOnMain() }
                    runCatching {
                        runMuter.check(
                            com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(context).displayId.value,
                        )
                    }
                }
            }
            // Attachment routing: only an explicitly picked Vision model
            // (a Vision pick different from Main's) outranks Main for runs
            // carrying image attachments (see goalImages below). Unset /
            // "Use main model" / blank resolves Vision to Main in
            // RoleChoices, so it is never explicit and Main runs as before.
            // IMP-009 (decompose slice): the attachment-routing vision pick
            // and its vision service that used to be built inline here now
            // live in [buildVisionWiring] below — same pick, same fallbacks,
            // no behavior change.
            val visionWiring = buildVisionWiring(
                appCtx, effectiveConversationId, sessionHeaders, meterRaw,
                runSnapshot, devOptions, onEvent,
            )
            val visionExplicit = visionWiring.visionExplicit
            val visionService = visionWiring.visionService
            // P28: spawn_agent host. Children get a slim dispatcher (phone /
            // web / sandbox only, no memory/self/media ports, no child host
            // of their own) over the same model and screen/web ports, like
            // Shiina's child assembly. Records live in the one process-wide
            // file ledger (core FileChildRunStore over filesDir/children-v3.json,
            // ShiinaApp.childRuns parity — shared so concurrent parents never
            // rewrite each other's ledger).
            // One main-screen decision per run, latched: asking on every launch
            // loops (Set up navigated to Phone Setup and declined, the model
            // retried the launch, and the question came straight back). The
            // first answer governs the whole run; "Set up virtual screen" now
            // simply declines this launch in place — setup stays available any
            // time from Phone Control — instead of navigating away mid-task.
            var mainScreenLatch: Boolean? = null
            val askMainScreenFn: suspend (String) -> Boolean = { what ->
                val latched = mainScreenLatch
                if (latched != null) {
                    latched
                } else {
                    val agent = loop
                    if (agent == null) false
                    else {
                        val reason = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(context).error.value
                        val answer = agent.askUser(
                            com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.promptFor(what, reason),
                            com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.OPTIONS,
                        )
                        val allowed = com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.decide(answer) ==
                            com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.Decision.OPEN_MAIN
                        mainScreenLatch = allowed
                        allowed
                    }
                }
            }
            // Child-parity captures, computed before childHost (the create
            // lambda runs later, at spawn time, but Kotlin requires the
            // declarations in scope here): the same speed flags, persona
            // label, planner and fallback chain the main loop uses below.
            val childSpeedFlags = com.example.shiina.settings.FeatureFlags.speedFlags(context)
                .copy(lightSteps = routedLight != null)
            val childPersonaLabel = runCatching {
                val personaName = SettingsPrefs.load(appCtx).personaName.trim()
                if (!guest && personaName.isNotBlank() && personaName != "Default") {
                    Redactor.text(personaName)
                } else null
            }.getOrNull()
            // IMP-009 (decompose slice): the spawn_agent child host that
            // used to be built inline here now lives in [createChildHost]
            // below — same children, same parity captures, no behavior change.
            val childHost = createChildHost(
                spec = spec,
                effectiveConversationId = effectiveConversationId,
                appWorkspaceGate = appWorkspaceGate,
                workspaceSiblings = workspaceSiblings,
                ownWorkspaceWire = ownWorkspaceWire,
                devOptions = devOptions,
                runMuter = runMuter,
                runManualControl = runManualControl,
                visionService = visionService,
                askMainScreenFn = askMainScreenFn,
                effectiveModel = effectiveModel,
                basePrompt = basePrompt,
                autoConfirm = autoConfirm,
                memoryDb = memoryDb,
                promptHook = promptHook,
                childSpeedFlags = childSpeedFlags,
                childPersonaLabel = childPersonaLabel,
                routedLight = routedLight,
                lightModel = lightModel,
                lightFallbacks = lightFallbacks,
                fallbackModels = fallbackModels,
                decisionBuilt = decisionBuilt,
                routeStore = routeStore,
                knowledgeStore = knowledgeStore,
                sessionContextWindow = sessionContextWindow,
                visionExplicit = visionExplicit,
            )
            // P14: screens the user sent from their main screen, for
            // view_user_screen (tools) and UserScreenTurns (loop below).
            // Guest runs get none (owner screen content stays owner-only).
            val userScreens = if (guest) null else UserScreenCapture.filesFor(appCtx, effectiveConversationId)
            val vport = com.example.shiina.cap.phone.vdisplay.virtualScreenPort(context) as com.example.shiina.cap.phone.vdisplay.VirtualScreenPort
            vport.askMainScreen = askMainScreenFn
            runVport = vport
            val selfPort = AndroidSelfPort(context).apply { askMainScreen = askMainScreenFn }
            val phoneDataPort = AndroidPhoneDataPort(context).apply { askMainScreen = askMainScreenFn }
            // IMP-009 (decompose slice): the main dispatcher that used to
            // be built inline here now lives in [buildMainDispatcher]
            // below — same ports, same named args, no behavior change.
            val tools = buildMainDispatcher(
                spec = spec,
                effectiveConversationId = effectiveConversationId,
                vport = vport,
                runScreenPortRef = { runScreenPort = it },
                runMuter = runMuter,
                selfPort = selfPort,
                phoneDataPort = phoneDataPort,
                userScreens = userScreens,
                prep = prep,
                mediaPorts = mediaPorts,
                visionService = visionService,
                appWorkspaceGate = appWorkspaceGate,
                workspaceSiblings = workspaceSiblings,
                ownWorkspaceWire = ownWorkspaceWire,
                childHost = childHost,
            )
            tools.manualControl = runManualControl
            // P26: process-wide phone seats (companion pool, count from
            // ParallelCapability); the gate below takes this run's seat at
            // its first gated write and the teardown paths release it.
            // IMP-009 (decompose slice): the run-local prep (phone seats,
            // task stages, trace, speed flags, opening facts, goal images,
            // vision-primary chain, one-shot chains) and the AgentLoop
            // construction that used to be inlined here now live in
            // [buildAgentLoop] below - same values, same gate, no behavior
            // change. Publication (loop, loop flow, child host, run id)
            // stays here, verbatim.
            val loopWiring = buildAgentLoop(
                tools = tools,
                basePrompt = basePrompt,
                autoConfirm = autoConfirm,
                knowledgeStore = knowledgeStore,
                memory = memory,
                memoryDb = memoryDb,
                userScreens = userScreens,
                profileSnapshot = profileSnapshot,
                promptHook = promptHook,
                routedLight = routedLight,
                lightModel = lightModel,
                lightFallbacks = lightFallbacks,
                effectiveModel = effectiveModel,
                effectiveMainModelId = effectiveMainModelId,
                fallbackModels = fallbackModels,
                decisionBuilt = decisionBuilt,
                routeStore = routeStore,
                sessionContextWindow = sessionContextWindow,
                visionService = visionService,
                visionExplicit = visionExplicit,
                devOptions = devOptions,
                spec = spec,
                onTaskUnlocked = onTaskUnlocked,
                onEvent = onEvent,
                appCtx = appCtx,
                effectiveConversationId = effectiveConversationId,
            )
            val agent = loopWiring.agent
            val phoneSeats = loopWiring.phoneSeats
            val taskStages = loopWiring.taskStages
            val traceStore = loopWiring.traceStore
            val runTrace = loopWiring.runTrace
            val speedFlags = loopWiring.speedFlags
            loop = agent
            _loopFlow.value = agent
            // IMP-158: publish child host + run id so stop() cancels live children.
            this@ChatLoopRunner.childHost = childHost
            this@ChatLoopRunner.runId = spec.id
            // IMP-009 (decompose slice): handle publication, the event
            // subscription and the state collection that used to be
            // inlined here now live in [publishRunFeed] below - same
            // values, same order, no behavior change. The loop, child
            // host and run id publication above stays here, verbatim.
            val (runHandle, collectJob) = publishRunFeed(
                agent = agent,
                spec = spec,
                onRunId = onRunId,
                onEvent = onEvent,
                onActivity = onActivity,
                onState = onState,
                onStateCollected = { state -> runWakeLocks.onState(state) },
                phoneSeats = phoneSeats,
                taskStages = taskStages,
                goal = goal,
                devOptions = devOptions,
                effectiveConversationId = effectiveConversationId,
                runFrames = runFrames,
                accumulatedEvents = accumulatedEvents,
                toolNames = toolNames,
                capsuleThreadPublished = { capsuleThreadPublished },
            )
            // IMP-009 (decompose slice): the capsule Working publish and
            // the terminal await/learn/persist try-catch that used to be
            // inlined here now live in [awaitRunTerminal] below - same
            // values, same order, no behavior change.
            awaitRunTerminal(
                taskStages = taskStages,
                goal = goal,
                onCapsuleThreadPublished = { capsuleThreadPublished = true },
                runHandle = runHandle,
                collectJob = collectJob,
                runtime = runtime,
                memory = memory,
                utterances = utterances,
                spec = spec,
                effectiveModel = effectiveModel,
                tools = tools,
                agent = agent,
                accumulatedEvents = accumulatedEvents,
                personalSkills = personalSkills,
                skills = skills,
                routeStore = routeStore,
                speedFlags = speedFlags,
                devOptions = devOptions,
                runStartedAtMs = runStartedAtMs,
                runFrames = runFrames,
                toolNames = toolNames,
                effectiveConversationId = effectiveConversationId,
                mcpConnections = mcpConnections,
                phoneSeats = phoneSeats,
                onFinished = onFinished,
                runWakeLocks = runWakeLocks,
                runVport = runVport,
                runScreenPort = runScreenPort,
                runMuter = runMuter,
                muterWatchdog = muterWatchdog,
                runManualControl = runManualControl,
                traceStore = traceStore,
                runTrace = runTrace,
            )
        }
    }

    /**
     * Terminal teardown for one run: the former finally body of [start],
     * moved verbatim with the run locals passed in explicitly (agent,
     * wake locks, retained frames and events, virtual screen ports,
     * muter, manual control, trace archive, phone seats, spec). The whole
     * body runs under NonCancellable (IMP-145): this is the finally of
     * [awaitRunTerminal], reached with a cancelled job on the cancel path,
     * and the suspending steps (the task-end disposition's IO hop,
     * [ManualControl.close]'s mutex) would otherwise throw
     * CancellationException before running and strand the run's apps,
     * control ownership, or seat. Order unchanged from the former finally:
     * capsule NeedsYou clearing, wake-lock close, retained byte release,
     * task-end display disposition, muter-feed stop, watchdog cancel,
     * muted-app restoration, manual-control and trace close, and the final
     * idempotent seat release last.
     * IMP-009 (decompose slice); IMP-145 (whole-body NonCancellable).
     */
    private suspend fun teardownRun(
        agent: AgentLoop,
        runWakeLocks: com.example.shiina.keepalive.TaskWakeLocks.RunWakeLocks,
        runFrames: MutableMap<Int, ByteArray>,
        accumulatedEvents: MutableList<RunEvent>,
        runVport: com.example.shiina.cap.phone.vdisplay.VirtualScreenPort?,
        runScreenPort: PhoneScreenPort?,
        runMuter: com.example.shiina.keepalive.AppMuter,
        muterWatchdog: Job,
        runManualControl: ManualControl,
        traceStore: TraceStore?,
        runTrace: com.example.shiina.core.run.trace.RunTrace?,
        phoneSeats: PhoneSeats,
        spec: RunSpec,
    ) {
        // IMP-145: whole teardown under NonCancellable — the cancel path
        // reaches this finally with a cancelled job, and every suspending
        // step below (task-end disposition, manual-control close) must
        // still run to completion instead of throwing
        // CancellationException mid-unwind.
        withContext(kotlinx.coroutines.NonCancellable) {
        // IMP-137: this run is over (success, failure, cancellation, or
        // unhandled exception) — the capsule must never stay orange
        // NeedsYou for a dead run. The catch path already downgrades an
        // exception to Idle + error note; clear unconditionally here so
        // no stale NeedsYou survives any terminal path. (The collect
        // job is already cancelled above; nothing re-publishes.)
        CapsuleStateHolder.clearNeedsYou()
        runCatching { runWakeLocks.close() }
        // Persisted above (or not recorded): release this run's retained
        // pixels/events so finished tasks do not hold them for the
        // process lifetime. Detail/playback views read the files.
        synchronized(runFrames) { runFrames.clear() }
        accumulatedEvents.clear()
        // P32 task-end disposition: sort whatever this run left on
        // the agent display off it (the model's keep/close marks, or
        // the shell rules) BEFORE unmuting, so a finished task cannot
        // leave its app sitting on the agent screen to shadow the
        // next task's surface in the preview.
        // IMP-145: the whole disposition runs under NonCancellable (the
        // body-level wrap above) — a cancelled run must still sort/close
        // its apps. finishCurrentAtTaskEnd suspends on Dispatchers.IO, so
        // a cancelled job threw CancellationException before the block
        // ever ran and skipped AppsAfterTaskEnd.finish entirely,
        // stranding the agent display's apps.
        runCatching {
                val cfg = runVport
                if (cfg != null) {
                    val host = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(context)
                    val outcome = host.finishCurrentAtTaskEnd { shell, id ->
                        com.example.shiina.keepalive.AppsAfterTaskEnd.finish(
                            shell, id, cfg.afterTask,
                        )
                    }
                    if (outcome) {
                        com.example.shiina.keepalive.AppsAfterTaskEnd.lastLine
                            ?.let {
                                DiagLog.record("apps_after_task", it)
                                AgentScreenLog.record("task_end_finish", it)
                            }
                    } else {
                        AgentScreenLog.record("task_end_finish", "skipped (no display/helper); see finish_skipped above")
                    }
                    cfg.discardAfterTaskMarks()
                }
        }
        runCatching { runScreenPort?.stopMuterFeed() }
        // IMP-145: stop the runner watchdog too, before restoration, so no
        // tick can re-mute or release an app while restoreAll unwinds.
        runCatching { muterWatchdog.cancel() }
        // IMP-145: restoration must complete even when this run's
        // coroutine was cancelled — a cancelled shell call would
        // strand apps muted. Guaranteed by the body-level
        // NonCancellable wrap above (the shell also recovers on next
        // start).
        runCatching { runMuter.restoreAll() }
        runCatching { runManualControl.close() }
        // P238: close the trace archive on every terminal path
        // (success, failure, cancellation). No-op when untraced.
        runCatching { traceStore?.finish(runTrace) }
        // Seat guarantee: the terminal paths above already release,
        // but release once more here (idempotent) so no exit path —
        // an error in onFinished, a racing cancellation — can strand
        // the seat and leave the next session's task queued forever.
        // Last in the finally, after task-end disposition, so a woken
        // waiter cannot grab the display mid-disposition.
        phoneSeats.release(spec.id.value)
        }
    }
    /**
     * Attachment-routing vision pick and service for one run: whether the
     * Vision role is explicitly picked (different from Main) and the vision
     * service built from its group pool / pick with up to two proven
     * fallbacks, metering through [meterRaw]. Every failure degrades to
     * "no vision", never to a broken run. Extracted verbatim from [start];
     * [start] calls this once on its IO setup coroutine and keeps the values
     * it used to build inline. IMP-009 (decompose slice).
     */
    private class VisionWiring(
        val visionExplicit: Boolean,
        val visionService: com.example.shiina.core.screen.vision.VisionService?,
    )

    private fun buildVisionWiring(
        appCtx: Context,
        effectiveConversationId: String,
        sessionHeaders: Map<String, String>,
        meterRaw: (ChatModel, String, String) -> ChatModel,
        runSnapshot: com.example.shiina.settings.TaskModelSnapshot,
        devOptions: com.example.shiina.diagnostics.DevOptions,
        onEvent: (RunEvent) -> Unit,
    ): VisionWiring {
        val visionExplicit = runCatching {
            val roles = RoleChoices.effectiveRoles(appCtx, ThinkingChoice.effortsByRole(appCtx))
            val v = roles[ModelRole.Vision]
            val m = roles[ModelRole.Main]
            v != null && m != null &&
                (v.provider.name != m.provider.name || v.model != m.model)
        }.getOrDefault(false)
        // P4 vision: persisted vision pick (RoleChoices Vision role) built
        // like Shiina's snapshot.vision, plus its fallback chain.
        // Shiina's RunToolStage shares one service with children.
        val visionService = runCatching {
            // Role→group binding: a bound usable Vision group pools its
            // members as the vision service's chain head.
            val visionGroupPool = SettingsPrefs.getRoleGroup(context, com.example.shiina.core.model.ModelRole.Vision)?.let { gid ->
                ModelGroupStore.load(context).firstOrNull { it.id == gid }
                    ?.takeIf { ModelGroupStore.usable(it, com.example.shiina.core.model.ModelRole.Vision, ProviderStore.load(appCtx)) }
                    ?.let { group ->
                        ProviderModelFactory.buildGroupPool(
                            group,
                            ProviderStore.load(appCtx),
                            stickyKey = "${group.id}/$effectiveConversationId",
                            roleEffort = ThinkingChoice.effortFor(appCtx, com.example.shiina.core.model.ModelRole.Vision),
                            buildModel = { pick -> meterRaw(ProviderModelFactory.build(pick.provider, pick.model, pick.reasoningEffort, sessionHeaders), pick.provider.name, pick.model) },
                        )
                    }
            }
            val visionPick = RoleChoices.effectiveRoles(appCtx, ThinkingChoice.effortsByRole(appCtx))[ModelRole.Vision]
            val visionModel = visionGroupPool ?: visionPick?.let { pick ->
                meterRaw(ProviderModelFactory.build(pick.provider, pick.model, pick.reasoningEffort, sessionHeaders), pick.provider.name, pick.model)
            }
            visionModel?.let { vm ->
                // Only facts-proven vision models back up the Vision pick, at most two:
                // every saved model is not a vision backup, and each extra member can
                // burn a full read timeout before failing over. Consumed from the run
                // snapshot's proven vision fallbacks (same cap/filter at capture).
                val visionFallbacks = runSnapshot.visionFallbacks.mapNotNull { pick ->
                    runCatching {
                        meterRaw(ProviderModelFactory.build(pick.provider, pick.model, pick.reasoningEffort, sessionHeaders), pick.provider.name, pick.model)
                    }.getOrNull()
                }.take(2)
                com.example.shiina.core.screen.vision.VisionService(
                    vm, com.example.shiina.media.BitmapImageOps,
                    fallbacks = visionFallbacks,
                    onModelSwitch = { from, to, _ ->
                        val switchEvent = RunEvent.State(System.currentTimeMillis(), "vision_fallback", "${from.name} -> ${to.name}")
                        onEvent(switchEvent)
                        if (devOptions.recordChatDebug) ChatDebugRecorder.appendRunEvent(context, effectiveConversationId, switchEvent) // CHAT-DEBUG
                    },
                )
            }
        }.getOrNull()
        return VisionWiring(visionExplicit, visionService)
    }

    /**
     * The spawn_agent child host for one run: children get a slim dispatcher
     * (phone / web / sandbox only, no memory/self/media ports, no child host
     * of their own) over the same model and screen/web ports, with the
     * child-parity captures (speed flags, persona label) passed in already
     * computed and the same latched main-screen ask the main run uses.
     * Extracted verbatim from [start]; [start] calls this once on its IO
     * setup coroutine and keeps the host it used to build inline.
     * IMP-009 (decompose slice).
     */
    private fun createChildHost(
        spec: RunSpec,
        effectiveConversationId: String,
        appWorkspaceGate: com.example.shiina.files.AppWorkspaceGate?,
        workspaceSiblings: () -> List<String>,
        ownWorkspaceWire: () -> String,
        devOptions: com.example.shiina.diagnostics.DevOptions,
        runMuter: com.example.shiina.keepalive.AppMuter,
        runManualControl: ManualControl,
        visionService: com.example.shiina.core.screen.vision.VisionService?,
        askMainScreenFn: suspend (String) -> Boolean,
        effectiveModel: ChatModel,
        basePrompt: String,
        autoConfirm: (suspend (ConfirmationRequest) -> ConfirmChoice?)?,
        memoryDb: com.example.shiina.core.learn.memory.MemoryStoreDb?,
        promptHook: com.example.shiina.pluginsapp.PluginPromptHook?,
        childSpeedFlags: SpeedFlags,
        childPersonaLabel: String?,
        routedLight: ChatModel?,
        lightModel: ChatModel?,
        lightFallbacks: List<ChatModel>,
        fallbackModels: List<ChatModel>,
        decisionBuilt: com.example.shiina.core.model.decision.DecisionModel?,
        routeStore: com.example.shiina.core.learn.replay.RouteStore?,
        knowledgeStore: KnowledgeStore?,
        sessionContextWindow: Int?,
        visionExplicit: Boolean,
    ): ChildAgentRunner {
        return ChildAgentRunner(
            create = { childSpec, resources ->
                // IMP-135: parallel children get an isolated port that never
                // touches the one shared virtual display (its screen()
                // returns null, so every call delegates to the a11y
                // fallback) — SpawnAgent already excludes the phone verb
                // for them, and this keeps any stray phone call off the
                // shared display entirely.
                val childVport = com.example.shiina.cap.phone.vdisplay.virtualScreenPort(context) as com.example.shiina.cap.phone.vdisplay.VirtualScreenPort
                if (childSpec.parallelChild) childVport.isolated = true
                childVport.askMainScreen = askMainScreenFn
                // Polish (child runs parity): forward child screenshot
                // frames to the run-scoped pixel store under the child's
                // own run id, exactly like the main loop's media sink
                // (IMP-136). Without this, child frames never reached
                // SourcePixelStore and child source rows fell back to
                // transcript excerpts.
                val childMediaSink = object : com.example.shiina.core.run.record.RunSink {
                    override fun event(e: com.example.shiina.core.run.record.RunEvent) = Unit
                    override fun media(runId: String?, mediaId: Int, png: ByteArray) {
                        SourcePixelStore.put(runId ?: childSpec.id.value, mediaId, png)
                    }
                }
                // IMP-135: per-child trace (gated like the main run's
                // runTrace below) + virtual-port marks discarded when
                // the child exits, via the child's ResourceScope.
                val childTraceStore = if (devOptions.recordRunHistory) {
                    runCatching { TraceStore(OtlpExport.traceDirectory(context)) }.getOrNull()
                } else null
                val childTrace = childTraceStore?.let { store ->
                    runCatching { store.start(childSpec.id.value) }.getOrNull()
                }
                resources.onClose {
                    runCatching { childTraceStore?.finish(childTrace) }
                    // IMP-135: virtual-display cleanup for a child that
                    // operated the phone — sort its leftovers off the
                    // shared display before the seat is handed on.
                    // Finish BEFORE discard (same ordering as
                    // teardownRun): the finish reads the marks; a child
                    // on a parallel/isolated port never opened anything.
                    if (!childSpec.parallelChild) {
                        runCatching {
                            val host = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(context)
                            host.finishCurrentAtTaskEnd { shell, id ->
                                com.example.shiina.keepalive.AppsAfterTaskEnd.finish(shell, id, childVport.afterTask)
                            }
                        }
                    }
                    runCatching { childVport.discardAfterTaskMarks() }
                }
                val childTools = toolDispatcher(
                    PhoneScreenPort(childVport, context, muter = runMuter),
                    // P4: children share the main run's vision service (Shiina parity).
                    vision = visionService,
                    imageOps = com.example.shiina.media.BitmapImageOps,
                    deepLinks = true,
                    runSpec = childSpec,
                    conversationId = effectiveConversationId,
                    // Parallel children get no web port: BrowserStore has the
                    // one shared port and no per-child port to hand out.
                    web = if (childSpec.parallelChild) null else BrowserStore.of(context).webPort,
                    sandbox = sandbox,
                    workspace = ownWorkspaceWire,
                    workspaceGate = appWorkspaceGate,
                    workspaceSiblings = workspaceSiblings,
                )
                childTools.manualControl = runManualControl
                AgentLoop(
                    effectiveModel, childTools, basePrompt,
                    maxSteps = childSpec.stepBudget ?: AgentLoop.UNLIMITED_STEPS,
                    // IMP-190: child tasks enforce the same per-app rules.
                    safetyPolicies = SafetyPolicyStore.load(context.applicationContext),
                    confirmations = ConfirmationGate(),
                    // Auto mode: children of an owner's task share the
                    // run's decider (core only consults it on owner tasks).
                    autoConfirm = autoConfirm,
                    selfPackage = context.packageName,
                    reviewFinalAnswer = false,
                    storeDb = memoryDb,
                    // Child parity (Shiina RunToolStage + main-run mirror):
                    // same speed flags, plugin prompt hook, phone-seat
                    // gate, outward pacing and persona label as the main
                    // loop, plus the light router/routes/fallbacks so a
                    // child fails over and routes light steps exactly
                    // like its parent instead of a single bare model.
                    flags = childSpeedFlags,
                    promptTransform = promptHook?.let { hook ->
                        val transform: suspend (String) -> String = { prompt -> hook.transform(prompt) }
                        transform
                    },
                    gate = { setWaiting ->
                        val owner = spec.id.value
                        // sharedPhoneSeats is process-wide; resolve here
                        // (the main run's val is declared below childHost).
                        val seats = sharedPhoneSeats(context)
                        if (!seats.holds(owner)) {
                            seats.take(owner) {
                                setWaiting(TaskState.Held(GateReason.waitingSeat(seatWaitCopy(null), null)))
                            }
                        }
                        setWaiting(null)
                    },
                    outwardPacing = AppPaceStore
                        .plan(context, SettingsPrefs.getOperatingPace(context))
                        .outwardPacing(),
                    personaLabel = childPersonaLabel,
                    // Child planner/fallbacks mirror the main loop's
                    // attachment rule, computed from in-scope values:
                    // an explicit-vision attachment run puts Vision first
                    // (images ride every call), else Main + the direct
                    // fallback chain. Children never receive the parent's
                    // opening images (SpawnAgent builds a text-only spec),
                    // so the child has no goalImages of its own and the
                    // attachment rule never fires here — the router always
                    // applies.
                    router = routedLight?.let { ModelRouter(effectiveModel, it, fallbacks = lightFallbacks) },
                    routes = if (!guest && childSpeedFlags.replay && routeStore != null) {
                        RouteMatcher(lightModel ?: effectiveModel, routeStore, knowledgeStore, decisionBuilt) { detail ->
                            if (devOptions.verboseLoopLog) DiagLog.record("route_decision", detail)
                        }
                    } else null,
                    stagePlanner = lightModel ?: effectiveModel,
                    modelFallbacks = fallbackModels,
                    // P13: same ToolLabels table as the main loop.
                    stopLabel = com.example.shiina.ui.ToolLabels()::label,
                    // IMP-135: child spans go to the child's own trace
                    // archive (started above under childSpec.id), or to
                    // the trace core stashed on the spec when one is set.
                    trace = childSpec.childTrace ?: childTrace,
                    // IMP-188: children checkpoint beside the parent's, keyed
                    // by their own run id, so a killed long child run can be
                    // resumed as its own task instead of repeating steps.
                    // Guest children never checkpoint either.
                    checkpointDir = if (childSpec.guest) null else java.io.File(context.applicationContext.filesDir, "run-checkpoints"),
                    // IMP-187 verify: children share the parent cost cap AND
                    // the parent's price book. (Was { emptyMap() }, so child
                    // runs could never trip the cost cap at all.)
                    priceBook = { runCostPriceBook(context.applicationContext) },
                    sink = childMediaSink,
                    contextWindowOverride = sessionContextWindow,
                )
            },
            store = sharedChildRunStore(context),
            ownerAlive = {
                handle?.phase?.value?.let { it != RunPhase.Ended && it != RunPhase.Interrupted } == true
            },
            // IMP-135: the runner releases the parent's phone seat when the
            // last seat-capable child exits (and the child's own
            // ResourceScope onClose above does too — release is idempotent).
            phoneSeats = sharedPhoneSeats(context),
        )
    }

    /**
     * The main run's tool dispatcher: phone (wrapped screen port over this
     * run's virtual display), vision, brain (memory/profile/task-memory),
     * self/phone-data, browser + web search/fetch, sandbox + workspace gate,
     * channel owner, plugins, MCP, skills/schedules/run-records, spawn_agent
     * child host, persistent workers, self-config, media ports, mini-apps,
     * device files and the per-app/site pacing lambdas. The wrapped screen
     * port is published back through [runScreenPortRef] so [start]'s teardown
     * can stop its muter feed, exactly as the inline build did. Extracted
     * verbatim from [start]; [start] calls this once on its IO setup
     * coroutine and keeps the dispatcher it used to build inline.
     * IMP-009 (decompose slice).
     */
    private fun buildMainDispatcher(
        spec: RunSpec,
        effectiveConversationId: String,
        vport: com.example.shiina.cap.phone.vdisplay.VirtualScreenPort,
        runScreenPortRef: (PhoneScreenPort) -> Unit,
        runMuter: com.example.shiina.keepalive.AppMuter,
        selfPort: AndroidSelfPort,
        phoneDataPort: AndroidPhoneDataPort,
        userScreens: com.example.shiina.core.screen.user.UserScreenSource?,
        prep: ToolAssemblyPrep,
        mediaPorts: MediaPorts?,
        visionService: com.example.shiina.core.screen.vision.VisionService?,
        appWorkspaceGate: com.example.shiina.files.AppWorkspaceGate?,
        workspaceSiblings: () -> List<String>,
        ownWorkspaceWire: () -> String,
        childHost: ChildAgentRunner,
    ): com.example.shiina.core.tool.ToolDispatcher {
        val memory = prep.memory
        val memoryDb = prep.memoryDb
        val runtime = prep.runtime
        val utterances = prep.utterances
        val skills = prep.skills
        val personalSkills = prep.personalSkills
        val channelOwner = prep.channelOwner
        val pluginTools = prep.pluginTools
        val pluginRunner = prep.pluginRunner
        val mcpConnections = prep.mcpConnections
        val runRecords = prep.runRecords
        val miniAppPort = prep.miniAppPort
        val deviceFiles = prep.deviceFiles
        val folderImporter = prep.folderImporter
        return toolDispatcher(
            // P110–P112: wrapped port — inner AnyAppScreenPort implements
            // list/launch/open-link/share/systems/wheel/diagnose/event;
            // PhoneScreenPort adds honest single-display take/present and
            // other-user app copies. deepLinks=true opens phone_open_link.
            PhoneScreenPort(vport, context, muter = runMuter).also { it.startMuterFeed(); runScreenPortRef(it) },
            // P4 vision: the service is the persisted vision pick + its
            // fallback chain, or null when no vision model is configured.
            vision = visionService,
            imageOps = com.example.shiina.media.BitmapImageOps,
            // P108: deepLinks opens phone_open_link; the phone group itself
            // already opens via capabilities=null + the ScreenPort above.
            deepLinks = true,
            runSpec = spec,
            userScreens = userScreens,
            memory = memory,
            memoryDb = memoryDb,
            // P194: no owner profile/task-memory for guest runs (Shiina keys
            // both off the memory switch); the assembler drops their
            // tools for guest anyway, but the config must not carry them.
            profile = if (memory != null) runtime.profile() else null,
            utterances = utterances,
            conversationId = effectiveConversationId,
            taskMemory = if (guest) null else runtime.taskMemory(),
            // P116: self status + operate (open own pages via MainActivity contract).
            self = selfPort,
            selfOperate = selfPort,
            // P123–P127: direct phone-data reads/writes (honest permission failures).
            phoneData = phoneDataPort,
            // copy_media_to_workspace (P111-adjacent): needs this + sandbox;
            // offered only when both are live (core checks sandboxAvailable).
            mediaImporter = AndroidMediaImporter(context),
            // Built-in browser port (tabs live in the process-wide store).
            web = BrowserStore.of(context).webPort,
            // P113/P49: web_search runs only in Provider mode with a
            // configured provider (WebSearchStore builds the real core
            // client; Off/Built-in stay honestly absent - Shiina has no
            // built-in search backend). web_fetch always has a client:
            // Ollama-first when configured, else DirectFetch.
            webSearch = if (SettingsPrefs.getWebSearch(context) == "Provider") {
                WebSearchStore.buildWebSearch(context)
            } else null,
            webFetch = WebSearchStore.buildWebFetch(context),
            skills = skills,
            // Web-upload path gate: only this conversation's own workspace
            // dir, symlink-resolved (Shiina uploadCheck semantics).
            workspacePath = { path -> workspaceUploadCheck(context, effectiveConversationId, path) },
            // Shared sandbox port (also TerminalRoot's); null = no sandbox tools.
            sandbox = sandbox,
            workspace = ownWorkspaceWire,
            workspaceGate = appWorkspaceGate,
            workspaceSiblings = workspaceSiblings,
            // P120: channel_send_owner push to the bound owner channel.
            channelOwner = channelOwner,
            // P121: plugin_<id>_<name> tools via the in-process sh runner.
            pluginTools = pluginTools,
            pluginScriptRunner = pluginRunner,
            pluginArgsDir = java.io.File(context.cacheDir, "plugin-args"),
            // P122: mcp_<server>_<tool> (+ resource_read/prompt_get) tools.
            mcpServers = mcpConnections?.connections ?: emptyList(),
            // P115 general: personal skills (skill_save/skill_import),
            // scheduled plans (schedule_task/admin), run history
            // (history_read) — all over the real app stores above.
            personalSkills = personalSkills,
            skillFetch = SkillFetch(mediaHttp()),
            // GitHub chat sign-in (device code in chat, sealed save on approval).
            githubLogin = if (guest) null else AndroidGithubLoginPort(context.applicationContext),
            scheduleTrigger = { definition -> schedulePlanTrigger(context.applicationContext)(definition) },
            scheduleAdmin = AndroidScheduleAdmin(context.applicationContext),
            runRecords = runRecords,
            // P28: spawn_agent (children run through the host above).
            childHost = childHost,
            // Persistent workers (send_to_worker / create_worker): phone-owner main tasks only.
            workers = if (guest) null else workers,
            // P116 self-config: settings_list/settings_set over the real
            // preference stores (reversible settings only).
            selfConfig = AndroidSelfConfig(context.applicationContext),
            // P117 media: audio/image/video-gen ports only when the
            // matching model is configured; video read/save always.
            audio = mediaPorts?.audio,
            audioSaveEnabled = mediaPorts?.audio != null,
            audioAskBeforeSave = false,
            audioSpeakTool = mediaPorts?.audio != null,
            image = mediaPorts?.image,
            imageSaveEnabled = mediaPorts?.image != null,
            imageAskBeforeSave = false,
            imageMaxPerTask = 8,
            video = mediaPorts?.video,
            videoGeneration = mediaPorts?.videoGeneration,
            videoMaxPerTask = 1,
            videoDurationSec = 5,
            videoAspect = "16:9",
            videoResolution = "720p",
            transcribe = mediaPorts?.transcribe,
            // P118 mini-apps: list/query/run/save/import via the runtime port.
            miniapps = miniAppPort,
            // P119 device files + granted folders.
            deviceFiles = deviceFiles,
            folderFileImporter = folderImporter,
            // P104: per-app pace (global + overrides) for page/screen dwell.
            appPacing = {
                AppPaceStore
                    .plan(context, SettingsPrefs.getOperatingPace(context))
                    .appPacing()
            },
            appTempo = { pkg ->
                AppPaceStore
                    .plan(context, SettingsPrefs.getOperatingPace(context))
                    .of(pkg).tempo
            },
            appCapped = { pkg ->
                AppPaceStore
                    .plan(context, SettingsPrefs.getOperatingPace(context))
                    .capped(pkg)
            },
            // P134: per-site web pacing (stored per host; global default).
            webPacing = {
                when (com.example.shiina.browser.BrowserSitePrefs.getGlobalPace(context)) {
                    "Fast" -> com.example.shiina.core.cap.web.PagePacing.Off
                    "Careful" -> com.example.shiina.core.cap.web.PagePacing.human(
                        limits = com.example.shiina.core.cap.web.PagePacing.Limits.CAREFUL,
                    )
                    else -> com.example.shiina.core.cap.web.PagePacing.human()
                }
            },
            webPlacePace = { host ->
                when (com.example.shiina.browser.BrowserSitePrefs.paceFor(context, host)) {
                    "Fast" -> com.example.shiina.core.screen.uistate.PlacePace.NORMAL
                    "Careful" -> com.example.shiina.core.screen.uistate.PlacePace.CAREFUL
                    else -> com.example.shiina.core.screen.uistate.PlacePace.NORMAL
                }
            },
        )
    }

    /**
     * The run's [AgentLoop] plus the run-locals that stay live in [start] after
     * publication (phone seats released on every terminal path, task stages
     * read by the state collector and capsule publish, the trace archive
     * closed by [teardownRun], and the persisted speed flags consulted by
     * terminal route recording). Extracted verbatim from [start]; [start]
     * keeps publishing loop, loop flow, child host and run id itself.
     * IMP-009 (decompose slice).
     */
    private class AgentLoopWiring(
        val agent: AgentLoop,
        val phoneSeats: PhoneSeats,
        val taskStages: TaskStages?,
        val traceStore: TraceStore?,
        val runTrace: com.example.shiina.core.run.trace.RunTrace?,
        val speedFlags: SpeedFlags,
    )

    /**
     * IMP-187 verify: the one shared price book for cost caps. Built once
     * per runner (cached), so DeepSeek's hourly price cache actually
     * survives across checks — [Tariff.source] built a fresh cache per
     * fetch before, meaning every check refetched. Returns emptyMap when
     * no per-run cost cap is set (no fetch). Price fetching is best-effort:
     * failures yield null tables, and the cap stays fail-open.
     */
    @Volatile private var sharedPriceBook: PriceBook? = null

    private suspend fun runCostPriceBook(ctx: Context): Map<String, com.example.shiina.core.model.usage.PriceTable?> {
        if (SettingsPrefs.getRunCostBudget(ctx) == null) return emptyMap()
        val book = sharedPriceBook ?: PriceBook(ProviderModelFactory.httpClient()).also { sharedPriceBook = it }
        val ids = ProviderStore.load(ctx)
            .mapNotNull { p -> ProviderModelFactory.costTariffFor(p)?.let { it.id to it } }
            .distinctBy { it.first }
        return ids.associate { (id, _) -> id to runCatching { book.table(id) }.getOrNull() }
    }

    private fun buildAgentLoop(
        tools: com.example.shiina.core.tool.ToolDispatcher,
        basePrompt: String,
        autoConfirm: (suspend (ConfirmationRequest) -> ConfirmChoice?)?,
        knowledgeStore: KnowledgeStore?,
        memory: com.example.shiina.core.learn.memory.MemoryStore?,
        memoryDb: com.example.shiina.core.learn.memory.MemoryStoreDb?,
        userScreens: com.example.shiina.core.screen.user.UserScreenSource?,
        profileSnapshot: List<com.example.shiina.core.learn.memory.ProfileEntry>,
        promptHook: com.example.shiina.pluginsapp.PluginPromptHook?,
        routedLight: ChatModel?,
        lightModel: ChatModel?,
        lightFallbacks: List<ChatModel>,
        effectiveModel: ChatModel,
        effectiveMainModelId: String,
        fallbackModels: List<ChatModel>,
        decisionBuilt: com.example.shiina.core.model.decision.DecisionModel?,
        routeStore: com.example.shiina.core.learn.replay.RouteStore?,
        sessionContextWindow: Int?,
        visionService: com.example.shiina.core.screen.vision.VisionService?,
        visionExplicit: Boolean,
        devOptions: com.example.shiina.diagnostics.DevOptions,
        spec: RunSpec,
        onTaskUnlocked: () -> Unit,
        onEvent: (RunEvent) -> Unit,
        appCtx: Context,
        effectiveConversationId: String,
    ): AgentLoopWiring {
        val phoneSeats = sharedPhoneSeats(context)
        // P14: task stages for the capsule chip (Shiina chipStages); the
        // planner model below is the light pick, else the main model.
        var taskStages: TaskStages? = null
        taskStages = TaskStages {
            taskStages?.current?.let { stage ->
                // Core TaskChip owns the collapsed-chip copy (waiting /
                // held states outrank the stage); no chip applies (non-Ui
                // origin, idle/terminal state) keeps the stage text.
                val chip = loop?.state?.value?.let { TaskChip.chip(spec.provenance.origin, it, stage) }
                CapsuleStateHolder.publishChipLabel(chip ?: stage.compact)
                // IMP-168: keep the progress ring's fraction live as
                // stages advance (republish Working, preserving label).
                val working = CapsuleStateHolder.visualState.value as? CapsuleVisualState.Working
                if (working != null && stage.total > 0) {
                    CapsuleStateHolder.publishVisualState(
                        working.copy(progress = (stage.number - 1).toFloat() / stage.total.toFloat()),
                    )
                }
            }
        }
        // P238 trace producer: archives this run's spans to
        // traces/<runId>/root.pb via core TraceStore, gated on the same
        // recordRunHistory switch as the run-record write below (default
        // on). Core TraceDisk accepts the shiina-<uuid> run id, and
        // RunHandle.id == spec.id, so the archive is findable by the
        // record id the records screen already uses. Any failure to
        // start a trace leaves the run untraced, never broken.
        val traceStore = if (devOptions.recordRunHistory) {
            runCatching { TraceStore(OtlpExport.traceDirectory(context)) }.getOrNull()
        } else null
        val runTrace = traceStore?.let { store ->
            runCatching { store.start(spec.id.value) }.getOrNull()
        }
        // P10/P16/P17: persisted speed flags, read once here so the
        // replay gate below and terminal route recording share them.
        val speedFlags = com.example.shiina.settings.FeatureFlags.speedFlags(context)
            .copy(lightSteps = routedLight != null)
        // Opening facts on this IO setup (Shiina RunPrepStages parity):
        // - installedApps: launchable apps (package, display name) for
        //   AppCandidates — the same PackageManager read the phone
        //   port's listApps does; failure reads as no candidates.
        // - personaLabel: the SettingsPrefs persona name only (core
        //   records "name · revision"; Shiina prefs carry no revision and
        //   the persona text never enters the label). Guest turns carry
        //   no owner persona.
        // - one-shot chains (Shiina LearnKit): the outcome judge and the
        //   stop-summary writer share RetryingChatModel over this run's
        //   own main/light chains, light first.
        val installedAppsList = runCatching {
            val pm = appCtx.packageManager
            pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { it.packageName to it.loadLabel(pm).toString() }
                .sortedBy { it.second.lowercase() }
        }.getOrDefault(emptyList())
        val personaName = SettingsPrefs.load(appCtx).personaName.trim()
        val personaLabel = if (!guest && personaName.isNotBlank() && personaName != "Default") {
            Redactor.text(personaName)
        } else {
            null
        }
        // Attached images, on IO (never the caller's thread): a copy that
        // is already model-ready (JPEG, long edge <=1280 — what background
        // inbox prep produces) goes as-is; everything else takes the one
        // model-image path (JPEG, long edge 1280, quality 80). Unreadable
        // files become no image part and keep only their Attachment: line.
        val goalImages = goalImageFiles.filter { it.isFile }.mapNotNull { file ->
            runCatching {
                val bytes = file.readBytes()
                val isJpeg = bytes.size >= 3 &&
                    bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
                val size = if (isJpeg) runCatching { com.example.shiina.media.BitmapImageOps.size(bytes) }.getOrNull() else null
                if (size != null && maxOf(size.first, size.second) <= com.example.shiina.core.screen.vision.ModelImage.MAX_SIDE) {
                    com.example.shiina.core.model.Part.Image(
                        java.util.Base64.getEncoder().encodeToString(bytes),
                        "image/jpeg", size.first, size.second, null,
                    )
                } else {
                    com.example.shiina.core.screen.vision.ModelImage.part(
                        bytes, com.example.shiina.media.BitmapImageOps,
                    ) as? com.example.shiina.core.model.Part.Image
                }
            }.getOrNull()
        }
        // Attachment runs go to the Vision model first (when one is
        // explicitly picked and differs from Main), then Main, then the
        // usual fallbacks: the opening images ride EVERY model call of
        // the loop, so a text-only Main first would be refused the
        // images before ever seeing them. No attachments (or no explicit
        // Vision pick) keeps the plain Main-first chain untouched.
        val visionPrimary = visionService?.chain?.firstOrNull()
        val useVisionForAttachments = goalImages.isNotEmpty() && visionExplicit &&
            visionPrimary != null && visionPrimary.name != effectiveMainModelId
        val agentModel = if (useVisionForAttachments) visionPrimary!! else effectiveModel
        val agentFallbacks: List<com.example.shiina.core.model.ChatModel> =
            if (useVisionForAttachments) {
                val visionEvent = RunEvent.State(System.currentTimeMillis(), "attachment_vision_first", visionPrimary!!.name)
                onEvent(visionEvent)
                if (devOptions.recordChatDebug) ChatDebugRecorder.appendRunEvent(context, effectiveConversationId, visionEvent) // CHAT-DEBUG
                (listOf(effectiveModel) + visionService!!.chain.drop(1) +
                    fallbackModels.filter { ProviderModelFactory.visionProven(it) })
                    .distinctBy { it.name }
                    .filter { it !== visionPrimary }
            } else {
                fallbackModels
            }
        val oneShotMain = RetryingChatModel(listOf(agentModel) + agentFallbacks)
        val oneShotLight = lightModel?.let { RetryingChatModel(listOf(it) + lightFallbacks) }
        val agent = AgentLoop(
            agentModel,
            tools,
            basePrompt,
            maxSteps = AgentLoop.UNLIMITED_STEPS,
            // IMP-190: per-app/per-action safety rules from Settings.
            safetyPolicies = SafetyPolicyStore.load(context.applicationContext),
            // IMP-188: step checkpoints under filesDir/run-checkpoints so an
            // interrupted run offers "Resume from step N" on relaunch.
            // Guest runs carry no checkpoint store (they never resume).
            checkpointDir = if (guest) null else java.io.File(context.applicationContext.filesDir, "run-checkpoints"),
            // IMP-187: when a per-run cost cap is set, lazy price tables for
            // the tariffs that match official endpoints; no cap = no fetch.
            // IMP-187 verify: one shared PriceBook (see runCostPriceBook) so
            // DeepSeek's hourly-cached table survives across checks and
            // child runs instead of refetching on every call.
            priceBook = { runCostPriceBook(appCtx.applicationContext) },
            // consumes resumeFrom once and continues after the stored step).
            resumeFrom = resumeFrom,
            knowledge = knowledgeStore,
            screenMaps = null,
            verifier = null,
            confirmations = ConfirmationGate(),
            // Auto mode (Models › Decision model › Auto); null = Ask.
            autoConfirm = autoConfirm,
            confirmTimeoutMs = INPUT_TIMEOUT_MS,
            inputTimeoutMs = INPUT_TIMEOUT_MS,
            selfPackage = context.packageName,
            streamReplies = true,
            reviewFinalAnswer = false,
            memory = memory,
            storeDb = memoryDb,
            userScreens = userScreens,
            // Picked image attachments ride the opening words as real images.
            goalImages = goalImages,
            profileSnapshot = profileSnapshot,
            // P121: plugin prompt hooks rewrite the assembled system
            // prompt (stdin→stdout per enabled plugin; failures keep
            // the original). Null when no plugin declares a hook.
            promptTransform = promptHook?.let { hook ->
                val transform: suspend (String) -> String = { prompt -> hook.transform(prompt) }
                transform
            },
            // P104: per-app pace (global + stored overrides) gap between
            // consecutive outward actions on the same site/app.
            outwardPacing = AppPaceStore
                .plan(context, SettingsPrefs.getOperatingPace(context))
                .outwardPacing(),
            // P26: take this run's phone seat before its first gated
            // write; while waiting, publish the Held seat state (the
            // holder id/title is not resolved here, so the copy stays
            // generic and carries no jump ref). Released at teardown.
            // P32 unlock-drive gate (Shiina TaskGate LOCKED): while the
            // device is locked, park at Held(GateReason.locked()); an
            // unattended/authorized run first attempts the credential
            // unlock through core DeviceAccess gated by
            // TaskUnlockPolicy.authorization(origin), then waits for the
            // real keyguard state to clear. A performed unlock arms the
            // relock obligation via onTaskUnlocked.
            gate = { setWaiting ->
                val owner = spec.id.value
                if (!phoneSeats.holds(owner)) {
                    phoneSeats.take(owner) {
                        setWaiting(TaskState.Held(GateReason.waitingSeat(seatWaitCopy(null), null)))
                    }
                }
                val keyguard = context.getSystemService(android.content.Context.KEYGUARD_SERVICE)
                    as? android.app.KeyguardManager
                fun deviceLocked(): Boolean =
                    keyguard?.isKeyguardLocked == true && keyguard.isDeviceLocked
                if (deviceLocked()) {
                    setWaiting(TaskState.Held(GateReason.locked()))
                    val origin = spec.provenance.origin
                    val authorized = com.example.shiina.keepalive.TaskUnlockPolicy
                        .authorization(context, origin, peer = channelPeer, channelUnlock = channelUnlock)
                    if (authorized != null && attendance == com.example.shiina.core.run.Attendance.Unattended) {
                        val local = origin == com.example.shiina.core.run.RunOrigin.Ui ||
                            origin == com.example.shiina.core.run.RunOrigin.Trigger
                        val access = com.example.shiina.remoteapp.RemoteDeviceAccessFactory.create(context)
                        val result = if (local) access.unlockLocal(authorized) else access.unlock(authorized)
                        if (result.performedUnlock) onTaskUnlocked()
                    }
                    if (deviceLocked()) {
                        // M36: still locked (no credential, refused, or
                        // nobody present): suspend on the run-stream
                        // unlock signal instead of polling the keyguard
                        // every 500 ms. Each wake re-reads the live lock
                        // state; cancellation ends the wait.
                        com.example.shiina.keepalive.awaitUnlocked(
                            context = context,
                            isLocked = { deviceLocked() },
                        )
                    }
                }
                setWaiting(null)
            },
            // P10/P16: persisted speed flags (FeatureFlags, Shiina defaults
            // v2-v6 applied once). lightSteps additionally requires a real
            // distinct light pick above — without one it would idle.
            flags = speedFlags,
            // P17/P38 replay matching: only when the replay speed flag is
            // on and a route store exists; matcher model is the light
            // pick else the running model (Shiina RunAgentStage).
            // P194: no owner recorded routes replay into a guest run.
            routes = if (!guest && speedFlags.replay && routeStore != null) {
                RouteMatcher(lightModel ?: effectiveModel, routeStore, knowledgeStore, decisionBuilt) { detail ->
                    if (devOptions.verboseLoopLog) DiagLog.record("route_decision", detail)
                }
            } else null,
            // Light routing off for attachment runs: the light model may
            // not accept the opening images every call carries.
            router = if (useVisionForAttachments) null else routedLight?.let { ModelRouter(effectiveModel, it, fallbacks = lightFallbacks) },
            stagePlanner = if (useVisionForAttachments) agentModel else lightModel ?: effectiveModel,
            stages = taskStages,
            trace = runTrace,
            modelFallbacks = agentFallbacks,
            // Opening-fact seams (see the setup block above): installed
            // apps for candidate matching, the persona label, and the
            // post-run judge/stop writer over the one-shot chains.
            // P13: stop summaries label tools via Shiina's ToolLabels table
            // (app/ui/ToolLabels.kt), as core's default identity would
            // otherwise leak raw tool names into the wrap-up text.
            stopLabel = com.example.shiina.ui.ToolLabels()::label,
            installedApps = { installedAppsList },
            outcomeJudge = OutcomeJudge(oneShotLight ?: oneShotMain, oneShotMain),
            stopSummaryWriter = StopSummary(
                oneShotLight ?: oneShotMain, oneShotMain,
                language = SettingsPrefs.getLanguageTag(appCtx),
            ),
            // Shiina ConfirmationNotifier.appLabel: display name, else the
            // package name itself (root commands are worded by core).
            stopAppLabel = { pkg ->
                runCatching {
                    val pm = appCtx.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        .ifBlank { pkg }
                }.getOrDefault(pkg)
            },
            personaLabel = personaLabel,
            // Per-session manual context window (Auto when null).
            contextWindowOverride = sessionContextWindow,
            // IMP-182: publish asks to the originating channel when set.
            interaction = channelInteraction ?: com.example.shiina.core.run.LocalInteraction,
        )
        return AgentLoopWiring(agent, phoneSeats, taskStages, traceStore, runTrace, speedFlags)
    }

    /**
     * Tool-assembly prep for one run: memory/profile/utterances, skills and
     * knowledge catalogs, route store, media ports, granted folders/device
     * files, mini-app port, run-records adapter, channel owner, plugins and
     * MCP connects. Everything runs on the caller's IO dispatcher here;
     * every failure degrades to "capability absent", never to a broken run,
     * and guest runs withhold owner memory/skills/MCP exactly as the
     * inlined version did. Extracted verbatim from [start]; [start] calls
     * this once on its IO setup coroutine and keeps the values it used to
     * build inline. IMP-009 (decompose slice).
     */
    /** Prep values for one run, so [start] keeps the values it used to build inline. */
    private class ToolAssemblyPrep(
        val runtime: MemoryRuntime,
        val memory: com.example.shiina.core.learn.memory.MemoryStore?,
        val memoryDb: com.example.shiina.core.learn.memory.MemoryStoreDb?,
        val profileSnapshot: List<com.example.shiina.core.learn.memory.ProfileEntry>,
        val utterances: UserUtterances,
        val personalSkills: com.example.shiina.core.learn.skills.PersonalSkills?,
        val skills: GuideCatalog?,
        val knowledgeStore: KnowledgeStore?,
        val routeStore: com.example.shiina.core.learn.replay.RouteStore?,
        val mediaPorts: MediaPorts?,
        val deviceFiles: AndroidDeviceFiles?,
        val folderImporter: com.example.shiina.core.cap.sandbox.FolderFileImporter?,
        val miniAppPort: com.example.shiina.core.miniapp.MiniAppPort?,
        val runRecords: RunRecords,
        val channelOwner: com.example.shiina.channels.AndroidChannelOwnerPort?,
        val pluginTools: List<com.example.shiina.core.tool.PluginToolSpec>,
        val pluginRunner: com.example.shiina.pluginsapp.PluginScriptRunner,
        val promptHook: com.example.shiina.pluginsapp.PluginPromptHook?,
        val mcpConnections: com.example.shiina.mcpbridge.McpConnections.McpRunConnections?,
    )

    private suspend fun prepareToolAssembly(
        spec: RunSpec,
        priorTurns: List<Turn>,
        effectiveConversationId: String,
    ): ToolAssemblyPrep {
        val runtime = MemoryRuntime.of(context)
        // P194: a guest turn gets no owner memory/profile at all (Shiina:
        // useMemory off — no retrieval, no injection, no profile snapshot).
        val memory = if (guest) null else runtime.store()
        // P3 gate path: scoped writes need the DB (null for guest).
        val memoryDb = if (guest) null else runtime.storeDb()
        val profileSnapshot = if (guest) emptyList()
            else runCatching { runtime.profile().snapshot() }.getOrDefault(emptyList())
        val utterances = UserUtterances()
        priorTurns.forEach { utterances.addEarlier(it.userText) }
        // Bundled knowledge/skills catalog (disk read — on IO here).
        // P115: personal skills merge into the catalog (same store the
        // skill_save/skill_import tools write), with Shiina's legacy-name
        // rewrite for older skill bodies.
        // P194: guest runs see the bundled catalog only (Shiina RunPrepStages).
        val personalSkills = if (guest) null else runCatching { AndroidPersonalSkills(context) }.getOrNull()
        val bundledSkills = runCatching { GuideCatalog.loadBundled() }.getOrNull()
        val skills = when {
            bundledSkills == null -> null
            guest -> bundledSkills
            personalSkills != null -> runCatching {
                GuideCatalog.withPersonal(bundledSkills, personalSkills, legacyNames()::rewrite)
            }.getOrDefault(bundledSkills)
            else -> bundledSkills
        }
        // P149: knowledge store for prompt assembly (Shiina
        // RunPrepStages essence): bundled entries + the user's own
        // notes (personal/apps|sites/NOTES.md) + learned app notes
        // (legacy tool names rewritten). Any failure -> null, and
        // AgentLoop simply injects no knowledge lines.
        // P194: bundled knowledge only for guest runs — the owner's notes
        // and learned app notes never enter a guest prompt (Shiina).
        val knowledgeStore = if (guest) runCatching {
            KnowledgeStore(KnowledgeStore.loadBundled())
        }.getOrNull() else runCatching {
            val learned = AppKnowledgeFiles(context.filesDir).notes()
                .mapValues { it.value.copy(text = legacyNames().rewrite(it.value.text)) }
            KnowledgeStore(
                KnowledgeStore.loadBundled(),
                KnowledgeStore.loadNotes(java.io.File(context.filesDir, "personal")),
                learned,
            )
        }.getOrNull()
        // P17/P38: route store for replay matching (Shiina
        // RunAgentStage essence); the process-wide file store. The
        // decision model resolves below, after sessionHeaders are built
        // (provider-backed pick first, specialized setting second).
        val routeStore = runCatching { FileRouteStore.shared(context) }.getOrNull()
        // P115–P119 setup (all on IO; every failure degrades to
        // "capability absent", never to a broken run):
        // - media ports: built only for a configured model (Shiina parity:
        //   no image/voice/video choice → no capability at all).
        val mediaPorts = runCatching {
            buildMediaPorts(
                context = context.applicationContext,
                conversationId = effectiveConversationId,
                tree = sandbox?.tree,
                onAudio = onGeneratedAudio,
                onPhoto = onGeneratedPhoto,
                onVideo = onGeneratedVideo,
            )
        }.getOrNull()
        // - granted folders + device files (P119): SAF grants only;
        //   importer routes /folders paths into this workspace.
        val grantedFolders = runCatching { GrantedFolderFiles(context.applicationContext) }.getOrNull()
        val deviceFiles = grantedFolders?.let { folders ->
            runCatching { AndroidDeviceFiles(context.applicationContext, folders) }.getOrNull()
        }
        val folderImporter = grantedFolders?.let { AndroidDeviceFiles.folderImporter(context.applicationContext, it) }
        // - miniapps (P118): the process-wide runtime port; the runtime's
        //   host callbacks (askShiina/ai/script) stay honestly unwired
        //   inside MiniAppsRuntime until a host trigger store exists.
        val miniAppPort = runCatching {
            com.example.shiina.miniapps.MiniAppsRuntime.get(context.applicationContext).port
        }.getOrNull()
        // - run records (P115 history_read): adapter over the P238 stores.
        //   summary() prefers the persisted runs/<id>/run.json folded from
        //   the run's own events (RunEventsStore) and falls back to the
        //   records.json row; events() reads back the persisted
        //   runs/<id>/events.jsonl written at terminal below. Both are
        //   read-only disk reads, never invented rows.
        val runRecords = object : RunRecords {
            override suspend fun summary(runId: String): RunSummary? {
                RunEventsStore.loadSummary(context.applicationContext, runId)?.let { return it }
                val record = RunRecordStore.load(context.applicationContext)
                    .firstOrNull { it.id == runId } ?: return null
                return RunSummary(
                    id = record.id,
                    goal = "",
                    model = record.modelId.orEmpty(),
                    startedAtMs = record.startedAtMs,
                    endedAtMs = record.endedAtMs,
                    outcome = record.status,
                    steps = record.toolNames.size,
                )
            }

            override suspend fun events(runId: String): List<RunEvent> =
                withContext(Dispatchers.IO) {
                    RunEventsStore.loadEvents(context.applicationContext, runId)
                }
        }
        // P120–P122 wiring (setup reads + MCP connects happen here, on
        // IO, before the dispatcher is built; every failure degrades to
        // "capability absent", never to a broken run):
        // - channelOwner: only when a channel is bound (Shiina parity) —
        //   snapshot + mid-run recheck live in AndroidChannelOwnerPort.
        val channelOwner = runCatching {
            com.example.shiina.channels.AndroidChannelOwnerPort(context, spec.id.value)
                .takeIf { it.channels().isNotEmpty() }
        }.getOrNull()
        // - plugins: specs from enabled manifests + the shared sh runner
        //   (TaskTools registers plugin tools only when both are given).
        //   IMP-125: the runner passes only per-run declared env keys,
        //   never every sealed user variable.
        val pluginTools = runCatching {
            com.example.shiina.pluginsapp.PluginToolSpecs.load(context)
        }.getOrDefault(emptyList())
        val pluginRunner = com.example.shiina.pluginsapp.PluginScriptRunner()
        val promptHook = runCatching {
            com.example.shiina.pluginsapp.PluginToolSpecs.loadPromptHook(context)
        }.getOrNull()
        // - MCP: connect every enabled server once (≤15s each); failures
        //   are named in the log, the run proceeds without that server.
        //   P194: guest runs connect none (Shiina RunToolStage).
        val mcpConnections = if (guest) null else runCatching {
            com.example.shiina.mcpbridge.McpConnections.connectEnabled(context, effectiveConversationId)
        }.getOrNull()
        if (mcpConnections != null && mcpConnections.failures.isNotEmpty()) {
            DiagLog.record(
                "mcp_connect_failed",
                mcpConnections.failures.entries.joinToString("; ") { "${it.key}: ${it.value}" }.take(500),
            )
        }

        return ToolAssemblyPrep(
            runtime = runtime,
            memory = memory,
            memoryDb = memoryDb,
            profileSnapshot = profileSnapshot,
            utterances = utterances,
            personalSkills = personalSkills,
            skills = skills,
            knowledgeStore = knowledgeStore,
            routeStore = routeStore,
            mediaPorts = mediaPorts,
            deviceFiles = deviceFiles,
            folderImporter = folderImporter,
            miniAppPort = miniAppPort,
            runRecords = runRecords,
            channelOwner = channelOwner,
            pluginTools = pluginTools,
            pluginRunner = pluginRunner,
            promptHook = promptHook,
            mcpConnections = mcpConnections,
        )
    }

    /**
     * Model resolution for one run: session headers, the decision model
     * and Auto-confirm seam, the meterRaw wrapper, light role, main
     * precedence (concrete pick, usable Main group pool, signed-in
     * account, caller model + direct fallback chain), routed light and
     * the light waterfall. Extracted verbatim from [start]; [start]
     * calls this once on its IO setup coroutine and keeps the values it
     * used to build inline. IMP-009 (decompose slice).
     */
    /** Resolved model chain for one run, so [start] keeps the values it used to build inline. */
    private class ModelChainWiring(
        val effectiveModel: ChatModel,
        val lightModel: ChatModel?,
        val routedLight: ChatModel?,
        val lightFallbacks: List<ChatModel>,
        val fallbackModels: List<ChatModel>,
        val sessionContextWindow: Int?,
        val decisionBuilt: com.example.shiina.core.model.decision.DecisionModel?,
        val autoConfirm: (suspend (ConfirmationRequest) -> ConfirmChoice?)?,
        val meterRaw: (ChatModel, String, String) -> ChatModel,
        val sessionHeaders: Map<String, String>,
        val runSnapshot: com.example.shiina.settings.TaskModelSnapshot,
        /** The running main's model id (group = first member's id, account/caller = its own);
         *  used by start()'s attachment-vision-first check. */
        val effectiveMainModelId: String,
    )

    private fun resolveModelChain(
        model: ChatModel,
        goal: String,
        effectiveConversationId: String,
        appCtx: Context,
    ): ModelChainWiring {
        val sessionHeaders = ProviderModelFactory.headersFor(
            ProviderModelFactory.sessionFor(effectiveConversationId), sessionHeader = null,
        )
        // Decision model (Models › Decision model): the provider-backed
        // pick (SettingsPrefs.decisionModel, same provider picker as
        // main/vision/light) wins through the chat adapter; with none
        // picked, the specialized Google/SystemOne setting (All model
        // settings › Decision) applies. Null when neither is usable —
        // RouteMatcher then keeps the light/main extraction path and
        // Auto mode stays Ask, exactly as core documents.
        // Consumed from the run snapshot: [runSnapshot] is captured
        // just below and its `decision` setting is
        // the specialized fallback input; the runner builds it here
        // with the live HTTP client and carries the result on
        // RunModels.decision for RouteMatcher/Auto-confirm below.
        val runSnapshot = RoleChoices.taskSnapshot(appCtx)
        val decisionBuilt = runCatching {
            val app = context.applicationContext
            val providerPick = SettingsPrefs.getDecisionModel(app)
            val provider = providerPick?.let { id ->
                ProviderStore.load(app).firstOrNull { id in it.models }
            }
            if (provider != null && providerPick != null) {
                ChatDecisionModel(
                    ProviderModelFactory.build(provider, providerPick, null, sessionHeaders),
                )
            } else {
                null
            }
        }.getOrNull() ?: runCatching {
            DecisionModelStore.build(
                runSnapshot.decision ?: DecisionModelStore.load(context.applicationContext),
                ProviderModelFactory.httpClient(),
            )
        }.getOrNull()
        // Auto mode (Models › Decision model › Auto): the decision
        // model answers confirmations instead of the user; a null
        // verdict falls back to Ask for that step (see AutoConfirm).
        // Approvals stay ASK underneath — Auto is decision-decided,
        // never blanket autonomous, and payments never reach the
        // decider (core refuses them before the Auto seam).
        val autoConfirm: (suspend (ConfirmationRequest) -> ConfirmChoice?)? =
            if (SettingsPrefs.getApprovalMode(context.applicationContext) == "Auto" && decisionBuilt != null) {
                { req -> decideConfirmation(decisionBuilt, goal, req) }
            } else {
                null
            }
        // Raw pool/fallback/account/light/vision models bypass
        // ChatState's metered wrapper, so their real usage would never
        // reach the conversation meter. Wrap just those with a no-op
        // sink (cumulative counters unchanged); the meter itself records
        // main-loop input only. Declared here (before every build below).
        fun meterRaw(m: ChatModel, providerName: String, modelId: String): ChatModel {
            val tariff = if (SettingsPrefs.getRunCostBudget(appCtx) != null) {
                ProviderStore.load(appCtx).firstOrNull { it.name == providerName }?.let {
                    ProviderModelFactory.costTariffFor(it)
                }
            } else null
            val source = UsageSource(providerName, providerName, modelId, UsagePurpose.Main, tariff)
            // IMP-187: pool/fallback/light/vision usage also lands in the
            // monthly ledger (cumulative counters unchanged).
            val sink = UsageSink { _, usage ->
                runCatching {
                    com.example.shiina.notifications.ProactiveTriageHooks.sharedLedger(appCtx).record(source, usage)
                }
            }
            return if (conversationMeter == null && tariff == null) m else m.metered(source, sink)
        }
        // P4 light role: the persisted light pick (SettingsPrefs.lightModel,
        // RolePicker) resolved through the same provider store the main
        // model came from. Null = no separate light pick saved.
        // Consumed from the run snapshot (RunModels.fromSnapshot parity):
        // the light pick carries its per-role reasoning effort.
        // (model, provider name): the routed-light identity check below
        // compares the pair, not the bare model id (P4).
        val lightBuilt: Pair<com.example.shiina.core.model.ChatModel, String>? = runCatching {
            // Role→group binding: a bound usable Light group pools its
            // members (sticky per conversation) instead of the single pick.
            val lightGroupId = SettingsPrefs.getRoleGroup(context, com.example.shiina.core.model.ModelRole.Light)
            val lightGroupPool = lightGroupId?.let { gid ->
                ModelGroupStore.load(context).firstOrNull { it.id == gid }
                    ?.takeIf { ModelGroupStore.usable(it, com.example.shiina.core.model.ModelRole.Light, ProviderStore.load(appCtx)) }
                    ?.let { group ->
                        ProviderModelFactory.buildGroupPool(
                            group,
                            ProviderStore.load(appCtx),
                            stickyKey = "${group.id}/$effectiveConversationId",
                            roleEffort = ThinkingChoice.effortFor(appCtx, com.example.shiina.core.model.ModelRole.Light),
                            buildModel = { pick -> meterRaw(ProviderModelFactory.build(pick.provider, pick.model, pick.reasoningEffort, sessionHeaders), pick.provider.name, pick.model) },
                        )
                    }
            }
            if (lightGroupPool != null) {
                lightGroupPool to lightGroupId!!
            } else {
                val lightPick = runSnapshot.light
                if (lightPick != null) {
                    meterRaw(
                        ProviderModelFactory.build(lightPick.provider, lightPick.model, lightPick.reasoningEffort, sessionHeaders),
                        lightPick.provider.name, lightPick.model,
                    ) to lightPick.provider.name
                } else {
                    null
                }
            }
        }.getOrNull()
        val lightModel = lightBuilt?.first
        // P4/P39/P37 main resolution (precedence mirrors
        // ProviderModelFactory.resolve + currentModelAllowance): a
        // concrete per-chat override or persisted main pick that a saved
        // provider still lists wins — the caller's [model] already is
        // that pick, so it is kept untouched; else the first usable
        // Main group (tools-capable members, ModelGroupStore.usable)
        // supplies the main model as a core ModelPool built over all
        // its resolved members (ProviderModelFactory.buildGroupPool —
        // the pool owns strategy ordering, health cooldowns, sticky
        // pins and member failover, so the run carries no separate
        // group fallback chain); else a signed-in account model for
        // the wanted id (P37, never invented when signed out); else
        // the caller's model with the direct
        // ProviderStore.fallbackChain, exactly as before. Group/account
        // takeover only replaces [model] when it is the implicit build
        // (first saved model, kind default, or the stale wanted id),
        // never an explicitly supplied foreign model.
        val savedProviders = ProviderStore.load(appCtx)
        // Per-session manual context window for this chat (null = Auto);
        // clamped to 500k and applied to both loops built below.
        val sessionContextWindow = ChatContextChoice.load(appCtx, effectiveConversationId)
        val wantedMainId = ChatModelChoice.load(appCtx, effectiveConversationId)
            ?: ConversationSettingsStore.load(appCtx, effectiveConversationId).mainOverride
            ?: ProviderStore.loadMainModel(appCtx)
        val concreteMain = ProviderStore.modelFor(appCtx, wantedMainId)
        val mainGroup = runCatching {
            val groups = ModelGroupStore.load(appCtx)
            // Role→group binding: an explicitly bound usable Main group
            // wins; the implicit first-usable group remains the fallback
            // when nothing is bound (existing behavior preserved).
            val boundId = SettingsPrefs.getRoleGroup(appCtx, ModelRole.Main)
            groups.firstOrNull { it.id == boundId && ModelGroupStore.usable(it, ModelRole.Main, savedProviders) }
                ?: groups.firstOrNull { ModelGroupStore.usable(it, ModelRole.Main, savedProviders) }
        }.getOrNull()
        val groupPicks = runCatching {
            mainGroup?.let { RoleChoices.resolveGroup(it, savedProviders) }
        }.getOrNull().orEmpty()
        val callerModelIsImplicit = concreteMain == null && (
            model.name == ProviderStore.primaryModel(appCtx)?.second ||
                (wantedMainId != null && model.name == wantedMainId) ||
                (savedProviders.firstOrNull()?.let { first ->
                    model.name == ProviderModelFactory.defaultModelFor(
                        ProviderModelFactory.kindOf(first),
                    )
                } == true) ||
                (wantedMainId == null && savedProviders.isEmpty())
            )
        val accountPick = if (concreteMain == null && groupPicks.isEmpty() && callerModelIsImplicit) {
            listOf(PROVIDER_CHATGPT, PROVIDER_XAI, PROVIDER_OPENROUTER)
                .firstNotNullOfOrNull { providerId ->
                    if (AccountStore.loadByProvider(appCtx, providerId)?.signedIn == true) {
                        ProviderModelFactory.resolveAccount(appCtx, providerId, wantedMainId, headers = sessionHeaders)
                    } else {
                        null
                    }
                }
        } else {
            null
        }
        val groupFirst = groupPicks.firstOrNull()
        // P4 ModelPool consumption: the usable Main group runs as one
        // core GroupPool (a ChatModel) over all resolved members instead
        // of a flattened first-model + fallback chain. Slot-0 provider
        // id stays the first member's provider for budget grouping.
        val groupPoolBuilt: Pair<ChatModel, String>? =
            if (mainGroup != null && groupFirst != null && callerModelIsImplicit) {
                runCatching {
                    val pool = ProviderModelFactory.buildGroupPool(
                        mainGroup, groupPicks,
                        stickyKey = "${mainGroup.id}/$effectiveConversationId",
                        buildModel = { pick ->
                            meterRaw(
                                ProviderModelFactory.build(pick.provider, pick.model, pick.reasoningEffort, sessionHeaders),
                                pick.provider.name, pick.model,
                            )
                        },
                    ) ?: return@runCatching null
                    pool to groupFirst.provider.name
                }.getOrNull()
            } else {
                null
            }
        val effectiveModel = groupPoolBuilt?.first
            ?: accountPick?.let { pick -> meterRaw(pick.chatModel, pick.provider.name, pick.model) }
            ?: model
        val effectiveProviderName = groupPoolBuilt?.second ?: accountPick?.provider?.name
            ?: ProviderStore.providerForModel(appCtx, model.name)?.name
        // The running main's model id for same-config checks below: a
        // pool's name is the group name, so these compare against the
        // first member's id (or the account/caller model's), exactly as
        // the flattened chain compared against effectiveModel.name.
        val effectiveMainModelId = when {
            groupPoolBuilt != null -> groupFirst?.model ?: model.name
            accountPick != null -> accountPick.model
            else -> model.name
        }
        // Direct fallback chain (no-group path): every other saved
        // (provider, model) after the persisted primary
        // (ProviderStore.fallbackChain), built through the same factory.
        // AgentLoop failover walks the effective model + these; provider
        // ids stay parallel (primary first) for budget grouping. The
        // running model's own id is excluded so a chain never retries
        // itself first. Only facts-proven tool-capable models are fallback
        // material: a merely saved model id (code/NER/text-only) must not
        // inherit the payload just by being listed on the provider.
        // Explicit picks (main/vision/light) are unaffected — they are
        // chosen, this chain is not.
        fun directChain(excludeName: String): List<Pair<ChatModel, String>> = runCatching {
            ProviderStore.fallbackChain(appCtx, excludeModelId = excludeName)
                .filter { it.second != excludeName }
                .filter { (provider, modelId) -> ProviderModelFactory.toolsProven(provider, modelId) }
                .mapNotNull { (provider, modelId) ->
                    runCatching { meterRaw(ProviderModelFactory.build(provider, modelId, null, sessionHeaders), provider.name, modelId) to provider.name }.getOrNull()
                }
        }.getOrDefault(emptyList())
        val fallbackBuilt: List<Pair<ChatModel, String>> = when {
            // The group pool failovers across its own members; no
            // separate AgentLoop fallback chain for the group path.
            groupPoolBuilt != null -> emptyList()
            accountPick != null -> directChain(accountPick.model)
            else -> directChain(model.name)
        }
        // Shiina routes light steps separately only when light is a different
        // config from main (`routeLightSeparately`). Identity is the
        // resolved (provider, model) pair (P4): the same model id served
        // by two providers is two different configs.
        val routedLight = lightBuilt?.takeIf { (lm, lp) ->
            !(lp == effectiveProviderName && lm.name == effectiveMainModelId) && lm.capabilities.toolCalls
        }?.first
        // Light waterfall (Shiina lightFallbackChain): the light role's own
        // fallback chain, built exactly like the main direct chain
        // (ProviderStore.fallbackChain excluding the light model itself),
        // gated to tools-capable models and never the running main model.
        // Consumed from the run snapshot's proven light fallbacks when
        // present (built with the same factory/metering), else the direct
        // chain as before.
        val lightFallbacks = lightModel?.let { lm ->
            val fromSnapshot = runSnapshot.lightFallbacks.mapNotNull { pick ->
                runCatching {
                    meterRaw(ProviderModelFactory.build(pick.provider, pick.model, pick.reasoningEffort, sessionHeaders), pick.provider.name, pick.model)
                }.getOrNull()
            }.filter { it.name != lm.name && it.name != effectiveMainModelId && it.capabilities.toolCalls }
                .distinctBy { it.name }
            if (fromSnapshot.isNotEmpty()) fromSnapshot else directChain(lm.name)
                .distinctBy { it.second to it.first.name }
                .map { it.first }
                .filter { it.name != lm.name && it.name != effectiveMainModelId && it.capabilities.toolCalls }
        }.orEmpty()
        val fallbackModels = fallbackBuilt.map { it.first }

        return ModelChainWiring(
            effectiveModel = effectiveModel,
            lightModel = lightModel,
            routedLight = routedLight,
            lightFallbacks = lightFallbacks,
            fallbackModels = fallbackModels,
            sessionContextWindow = sessionContextWindow,
            decisionBuilt = decisionBuilt,
            autoConfirm = autoConfirm,
            meterRaw = ::meterRaw,
            sessionHeaders = sessionHeaders,
            runSnapshot = runSnapshot,
            effectiveMainModelId = effectiveMainModelId,
        )
    }

    /**
     * IMP-009 (decompose slice): the cross-workspace branch-gate wiring for
     * one run — this conversation's effective workspace (project-shared
     * `p:<id>` when in a project, else its own `c-<id>`), the friendly-name
     * resolver, and the sibling listing for discovery. Guests get no gate
     * (own workspace only), exactly as the inlined version in [start] did.
     * Extracted verbatim; [start] calls this once before launching.
     */
    /** Gate + its two sibling lambdas, so [start] keeps the values it used to build inline. */
    private class WorkspaceGateWiring(
        val gate: com.example.shiina.files.AppWorkspaceGate?,
        val ownWire: () -> String,
        val siblings: () -> List<String>,
    )

    private fun workspaceGateForRun(
        effectiveConversationId: String,
    ): WorkspaceGateWiring {
        val projectId = if (guest) null else runCatching {
            com.example.shiina.chat.ProjectStore.of(context).projectOf(effectiveConversationId)
        }.getOrNull()
        val ownWorkspaceWire: () -> String = { if (projectId != null) "p:$projectId" else effectiveConversationId }
        val workspaceResolver: (String) -> String? = { arg ->
            val a = arg.trim()
            when {
                a.isBlank() -> null
                a == effectiveConversationId -> a
                a.startsWith("p:") || a.startsWith("br:") -> a
                else -> {
                    val byTitle = runCatching {
                        com.example.shiina.chat.ConversationStore.of(context).list()
                            .firstOrNull { it.title.equals(a, ignoreCase = true) || a in it.title }
                            ?.id
                    }.getOrNull()
                    byTitle ?: a
                }
            }
        }
        val workspaceSiblings: () -> List<String> = {
            if (guest) emptyList() else runCatching {
                val root = com.example.shiina.files.SandboxWorkspaceDirs.workspacesRoot(context)
                val convs = com.example.shiina.chat.ConversationStore.of(context).list()
                val titles = convs.associate { it.id to it.title }
                root.listFiles()
                    ?.mapNotNull { f ->
                        if (f.name == com.example.shiina.files.SandboxWorkspaceDirs.BRANCHES_DIR) return@mapNotNull null
                        val wire = com.example.shiina.files.SandboxWorkspaceDirs.workspaceForDirName(f.name) ?: return@mapNotNull null
                        if (wire == effectiveConversationId) return@mapNotNull null
                        val label = titles[wire] ?: wire
                        "$wire ($label)"
                    }
                    .orEmpty()
                    .take(24)
            }.getOrDefault(emptyList())
        }
        val gate = if (guest) null else com.example.shiina.files.AppWorkspaceGate(
            context = context.applicationContext,
            visitor = effectiveConversationId,
            ownWire = ownWorkspaceWire,
            resolveName = workspaceResolver,
            present = { attendance != com.example.shiina.core.run.Attendance.Unattended },
        )
        return WorkspaceGateWiring(gate, ownWorkspaceWire, workspaceSiblings)
    }

    /**
     * Shiina's post-run memory learning (RunLearning.learn, memory part only —
     * Shiina has no skill drafting): after a succeeded UI run that did not
     * read the web, extract durable facts from what the user said and
     * publish RunNotes for the result card. Runs on the IO dispatcher the
     * run already launched on; failures never affect the run's outcome.
     */
    private suspend fun learnAftermath(
        runtime: MemoryRuntime,
        memory: com.example.shiina.core.learn.memory.MemoryStore,
        utterances: UserUtterances,
        spec: RunSpec,
        goal: String,
        end: TaskState,
        model: ChatModel,
        saved: List<com.example.shiina.core.learn.memory.Change>,
        usedMemory: List<String>,
    ) {
        if (end !is TaskState.Succeeded) return
        // Shiina's learnable gate (RunLearning): a Ui run that succeeded, with a
        // run id to hang the notes on. The phone capability may have read the
        // screen, so Shiina's readWeb/readNotices exclusions apply to memory
        // extraction only when the run actually read the web; web reads are
        // visible in toolNames, and memory is always on (Shiina's
        // MemorySwitches defaults, no user switch).
        val changes = saved.toMutableList()
        val said = utterances.all
        // P6: the background saver proposes into the pending inbox; it never
        // writes active memory directly (extractor direct-writes retired).
        // Tool-saved changes above still publish their result-card notes.
        runCatching {
            // IMP-137: the goal is the user's instruction — label it
            // "user", never "assistant"; the assistant's actual reply
            // (end.answer) carries the "assistant" role. The saver treats
            // roles as provenance for what may become durable memory.
            val tail = MemorySaver.buildRunTail(said, goal, end.answer)
            if (tail.isNotEmpty()) {
                MemorySaver(model).run(runtime.storeDb(), spec.threadId, tail)
            }
        }
        if (changes.isNotEmpty() || usedMemory.isNotEmpty()) {
            runtime.publish(
                RunNotes(
                    conversationId = spec.threadId,
                    runId = spec.id.value,
                    memoryNotes = MemoryExtractor.notes(changes),
                    usedMemory = usedMemory,
                )
            )
        }
    }

    /** Stop button: cancel through the inbox, and the loop directly as a belt-and-braces.
     * IMP-158: also cancel every live child of this run (ChildAgentRunner.cancelAll). */
    fun stop() {
        handle?.cancel()
        loop?.cancel()
        runId?.let { id -> childHost?.cancelAll(id) }
        // Capsule (P171): a stopped run is no longer working or waiting.
        CapsuleStateHolder.clearNeedsYou()
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
        CapsuleStateHolder.publishChipLabel("")
    }

    /**
     * Publishes the built run and wires its live feed: the run handle and
     * its flow, the previous event subscription close, the RunSink event
     * subscription (frames, accumulated events, capsule thread lines,
     * caller onEvent/onActivity) and the Main state collection (capsule
     * NeedsYou and chip state, phone-seat release on waiting states, the
     * collected hook, then the caller's onState). The capsule Working
     * publish that follows in [start] also flips the run-local
     * capsule-thread flag this sink reads, so that flag is passed as a
     * reader lambda; the state-collection job is returned so [start]
     * can cancel it on every terminal path exactly as inline. Values
     * and order are the inline original's. IMP-009 (decompose slice).
     */
    private suspend fun publishRunFeed(
        agent: AgentLoop,
        spec: RunSpec,
        onRunId: (String) -> Unit,
        onEvent: (RunEvent) -> Unit,
        onActivity: (RunEvent.Activity) -> Unit,
        onState: (TaskState) -> Unit,
        onStateCollected: (TaskState) -> Unit,
        phoneSeats: PhoneSeats,
        taskStages: TaskStages?,
        goal: String,
        devOptions: com.example.shiina.diagnostics.DevOptions,
        effectiveConversationId: String,
        runFrames: MutableMap<Int, ByteArray>,
        accumulatedEvents: MutableList<RunEvent>,
        toolNames: MutableList<String>,
        capsuleThreadPublished: () -> Boolean,
    ): Pair<RunHandle, Job> {
        val runScope = conversationMeter?.let { CoroutineScope(scope.coroutineContext + it) } ?: scope
        val runHandle = agent.start(runScope, spec)
        handle = runHandle
        _handleFlow.value = runHandle
        // IMP-158: cancel the run's children when the parent job is
        // cancelled, not only when the stop button goes through stop().
        childHost?.attachToParent(spec.id, runHandle.job)
        withContext(Dispatchers.Main.immediate) { onRunId(runHandle.id.value) }
        closePreviousSubscription()
        publishSubscription(agent.events.subscribe(object : RunSink {
            // P238+P62: frames arrive on the media channel just before
            // their Media event. Publish to the in-memory source store
            // the chat source rows read, and keep them (bounded) for
            // the persisted playback file at terminal. The delivered
            // array is a fresh capture encoding that is never mutated
            // afterwards, so it is kept as-is instead of copied.
            override fun media(runId: String?, mediaId: Int, png: ByteArray) {
                // IMP-136: publish ONLY under the run-scoped key. The
                // old dual put also wrote the legacy unscoped (null-run)
                // bucket, so a frame from one run leaked into another
                // run's source row / firstFor(null, ...) resolution.
                // Chat source rows resolve scoped by session run id;
                // run detail resolves by (runId, mediaId) — both hit
                // the scoped key. Unscoped puts remain only for the
                // genuinely run-less legacy callers of the store API.
                SourcePixelStore.put(runId ?: spec.id.value, mediaId, png)
                synchronized(runFrames) {
                    runFrames[mediaId] = png
                    while (runFrames.size > MAX_RUN_FRAMES) {
                        runFrames.remove(runFrames.keys.first())
                    }
                }
            }

            override fun event(e: RunEvent) {
                accumulatedEvents += e
                onEvent(e)
                // CHAT-DEBUG: ordered per-conversation transcript (run-start switch snapshot).
                if (devOptions.recordChatDebug) {
                    ChatDebugRecorder.appendRunEvent(context, effectiveConversationId, e)
                }
                // P234 verbose loop log: mirror every event (type + tool)
                // into DiagLog only when the dev switch is on.
                if (devOptions.verboseLoopLog) {
                    val tool = when (e) {
                        is RunEvent.Activity -> e.label
                        is RunEvent.ModelReply -> e.tool
                        is RunEvent.ToolResult -> e.tool
                        is RunEvent.TaskPlayback -> e.tool
                        is RunEvent.ActionTarget -> e.tool
                        is RunEvent.Approval -> e.tool
                        else -> null
                    }
                    DiagLog.record(
                        "run_event",
                        e.javaClass.simpleName + if (tool != null) " $tool" else "",
                    )
                }
                if (e is RunEvent.Activity) {
                    toolNames += e.label
                    // Capsule thread: one real line per tool activity.
                    if (capsuleThreadPublished()) {
                        CapsuleStateHolder.appendLine(
                            CapsuleLine("system", e.label.take(120)),
                        )
                        CapsuleStateHolder.publishChipLabel(e.label.take(80))
                    }
                }
                if (e is RunEvent.Activity) onActivity(e)
            }
        }))
        val collectJob = runScope.launch(Dispatchers.Main.immediate) {
            agent.state.collect { state ->
                // Capsule: Waiting* states are the run paused on the user
                // (core FrontDesk maps exactly these to NeedsYou), so the
                // capsule goes orange with the real prompt; any other
                // state clears that.
                when (state) {
                    is TaskState.WaitingInput -> {
                        // IMP-084: carry the question's choice options to the Capsule pills.
                        CapsuleStateHolder.publishNeedsYou(state.prompt.take(200), options = state.options.orEmpty())
                        // Paused on the user (a question is open, no write is
                        // in flight): free the phone seat so another
                        // session's task can use the one display meanwhile.
                        // The next gated write re-takes it via the gate.
                        // (WaitingConfirmation keeps its seat: a confirmed
                        // write is already past the gate.)
                        phoneSeats.release(spec.id.value)
                    }
                    is TaskState.WaitingConfirmation -> CapsuleStateHolder.publishNeedsYou(
                        "Confirm an action to continue.",
                        options = if (state.taskWide) listOf("Allow once", "Allow this task") else listOf("Allow", "Deny"),
                    )
                    is TaskState.WaitingTakeover -> {
                        CapsuleStateHolder.publishNeedsYou(state.message.take(200))
                        // Handed back to the user: same as WaitingInput —
                        // not operating the phone, so free the seat.
                        phoneSeats.release(spec.id.value)
                    }
                    is TaskState.Running -> {
                        CapsuleStateHolder.clearNeedsYou()
                        // Collapsed chip text is core TaskChip's (stage
                        // compact wins while running); the narration /
                        // reason / note line stays only when no chip
                        // applies (non-Ui origin, idle/terminal).
                        // IMP-105: a live sub-status (batch drain / retry /
                        // switch) outranks stage compact and narration so the
                        // chip never freezes on the outer tool name.
                        val chip = state.subStatus?.text?.takeIf { it.isNotBlank() }
                            ?: TaskChip.chip(spec.provenance.origin, state, taskStages?.current)
                        val label = chip ?: (state.narration ?: state.reason ?: state.note)
                        if (!label.isNullOrBlank()) CapsuleStateHolder.publishChipLabel(label.take(80))
                        // IMP-168: feed the live TaskState fraction to the
                        // progress ring. Replay/Task quantities give an
                        // honest determinate arc; a plain model step has
                        // no fraction (null = spin), never a guessed %.
                        // The stage ordinal republishes independently in
                        // the TaskStages callback above; whichever source
                        // most recently published a non-null fraction wins,
                        // and a null here only downgrades when no stage
                        // fraction exists yet (fresh Working state).
                        val fraction = CapsuleStateHolder.progressFraction(state)
                        val working = CapsuleStateHolder.visualState.value as? CapsuleVisualState.Working
                        if (working != null) {
                            val next = when {
                                fraction != null -> fraction
                                working.progress == null -> null
                                else -> working.progress
                            }
                            if (next != working.progress) {
                                CapsuleStateHolder.publishVisualState(working.copy(progress = next))
                            }
                        }
                    }
                    // IMP-137: Idle/Held (and any other non-waiting,
                    // non-running state) must NOT wipe a live NeedsYou:
                    // a Held transition (seat/lock wait) between two
                    // Waiting* asks used to clear the orange capsule
                    // even though the user still owes an answer. Only
                    // Running (the ask was answered) clears it above.
                    else -> Unit
                }
                onStateCollected(state)
                onState(state)
            }
        }
        return runHandle to collectJob
    }

    /**
     * Capsule Working publish and terminal await for one run: the former
     * tail of [start] after [publishRunFeed], moved verbatim with the run
     * locals passed in explicitly. Publishes the capsule Working state,
     * chip label and user thread line (flipping the run-local capsule
     * thread flag through [onCapsuleThreadPublished] exactly where the
     * inline assignment stood), then awaits the run handle and performs
     * terminal learning, route recording and run-history persistence on
     * the success path, the persisted-record plus rethrow path on
     * cancellation, and the NeedsYou plus Failed finish on any other
     * failure, closing with [teardownRun] in the finally. Values, order
     * and dispatcher are the inline original's.
     * IMP-009 (decompose slice).
     */
    private suspend fun awaitRunTerminal(
        taskStages: TaskStages?,
        goal: String,
        onCapsuleThreadPublished: () -> Unit,
        runHandle: RunHandle,
        collectJob: Job,
        runtime: MemoryRuntime,
        memory: com.example.shiina.core.learn.memory.MemoryStore?,
        utterances: UserUtterances,
        spec: RunSpec,
        effectiveModel: ChatModel,
        tools: com.example.shiina.core.tool.ToolDispatcher,
        agent: AgentLoop,
        accumulatedEvents: MutableList<RunEvent>,
        personalSkills: com.example.shiina.core.learn.skills.PersonalSkills?,
        skills: GuideCatalog?,
        routeStore: com.example.shiina.core.learn.replay.RouteStore?,
        speedFlags: SpeedFlags,
        devOptions: com.example.shiina.diagnostics.DevOptions,
        runStartedAtMs: Long,
        runFrames: MutableMap<Int, ByteArray>,
        toolNames: MutableList<String>,
        effectiveConversationId: String,
        mcpConnections: com.example.shiina.mcpbridge.McpConnections.McpRunConnections?,
        phoneSeats: PhoneSeats,
        onFinished: (TaskState) -> Unit,
        runWakeLocks: com.example.shiina.keepalive.TaskWakeLocks.RunWakeLocks,
        runVport: com.example.shiina.cap.phone.vdisplay.VirtualScreenPort?,
        runScreenPort: PhoneScreenPort?,
        runMuter: com.example.shiina.keepalive.AppMuter,
        muterWatchdog: Job,
        runManualControl: ManualControl,
        traceStore: TraceStore?,
        runTrace: com.example.shiina.core.run.trace.RunTrace?,
    ) {
        // Capsule (P171): announce this run to the floating capsule holder
        // and keep its thread current with the real goal + activity lines.
        // Publishing only — the capsule never reads ChatState back.
        // IMP-168: the stage ordinal (number/total) is the host's only
        // honest fraction for the progress ring; no stages = null
        // (indeterminate), never a guessed percentage.
        val stageFraction = taskStages?.current?.let { st ->
            if (st.total > 0) (st.number - 1).toFloat() / st.total.toFloat() else null
        }
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Working(goal.take(80), stageFraction))
        CapsuleStateHolder.publishChipLabel(goal.take(80))
        CapsuleStateHolder.appendLine(CapsuleLine("user", goal))
        onCapsuleThreadPublished()
        try {
            val terminal = runHandle.await()
            collectJob.cancel()
            closeSubscription()
            // P194: nothing is learned from a guest turn (memory is null
            // exactly for guest runs, so this also skips the publish).
            memory?.let { mem ->
                learnAftermath(runtime, mem, utterances, spec, goal, terminal, effectiveModel, tools.savedChanges, agent.usedMemoryIds)
            }
            // P146+P144 terminal learning (Shiina RunLearning subsets;
            // skill drafting/app-knowledge drafting stay unported in
            // learnAftermath's note). Runs on this IO dispatcher and
            // can never change the run's outcome.
            runCatching {
                // P194: guest turns learn nothing — no skill outcomes, no
                // task-memory summary, no recorded route (Shiina switches
                // every learning switch off for guest runs).
                if (guest) return@runCatching
                val eventsSnap = accumulatedEvents.toList()
                // P146: record the outcome on the one personal skill
                // actually followed (read-only uses and ambiguous
                // multi-skill runs record nothing, per Shiina #569).
                val outcome = RunOutcome.recorded(eventsSnap) ?: RunOutcome.Unknown
                val skillResult = SkillOutcomes.resultOf(terminal, outcome)
                val store = personalSkills
                val catalog = skills
                if (skillResult != null && store != null && catalog != null) {
                    val used = eventsSnap.filterIsInstance<RunEvent.SkillUsed>()
                    val followed = if (used.isEmpty()) {
                        emptySet()
                    } else {
                        SkillFollow.followed(eventsSnap, used, recordedTools(), catalog::skillPlaces)
                    }
                    if (followed.size == 1) {
                        val name = followed.single()
                        store.update(name) { s ->
                            if (s.status == SkillStatus.active || s.status == SkillStatus.trial) {
                                SkillOutcomes.record(s, skillResult, followed = true)
                            } else null
                        }
                    }
                }
                // P144: cross-session task-memory summary of this run
                // (TaskMemoryRecorder returns null for trivial runs).
                val summary = TaskMemoryRecorder.record(
                    goal,
                    eventsSnap,
                    System.currentTimeMillis(),
                    runHandle.id.value,
                )
                if (summary != null) runtime.taskMemory().add(summary)
                // P17 route recording (Shiina RunTeardown.saveRoute): a
                // succeeded run worth replaying (core RouteRecorder
                // decides — spoiled/interactive/protected runs return
                // null) is stored with its app versions for the next
                // run's matcher. Recording never changes the outcome.
                if (terminal is TaskState.Succeeded && speedFlags.replay && routeStore != null) {
                    val route = RouteRecorder.record(
                        goal, eventsSnap, System.currentTimeMillis(), recordedTools(),
                    )
                    if (route != null) {
                        val versions = route.packages.mapNotNull { p ->
                            runCatching {
                                context.packageManager.getPackageInfo(p, 0).versionName
                            }.getOrNull()?.let { p to it }
                        }.toMap()
                        routeStore.putReplacing(route.copy(appVersions = versions))
                    }
                }
            }
            if (devOptions.recordRunHistory) {
                val statusLabel = when (terminal) {
                    is TaskState.Succeeded -> RunRecordStatus.SUCCEEDED
                    is TaskState.Failed -> "failed_" + terminal.kind.name.lowercase(Locale.US)
                    TaskState.Cancelled -> RunRecordStatus.CANCELLED
                    else -> RunRecordStatus.FAILED
                }
                runCatching {
                    // P238: persisted per-run files (events.jsonl, run.json,
                    // frames, metrics row) first, so a records.json row never
                    // points at a run whose playback files are missing just
                    // because the process died between the two writes.
                    RunEventsStore.persist(
                        context = context.applicationContext,
                        runId = runHandle.id.value,
                        events = accumulatedEvents.toList(),
                        frames = synchronized(runFrames) { runFrames.toMap() },
                        goal = goal,
                        model = effectiveModel.name,
                        startedAtMs = runStartedAtMs,
                        outcome = statusLabel,
                    )
                    RunRecordStore.recordRun(
                        context = context.applicationContext,
                        id = runHandle.id.value,
                        conversationId = effectiveConversationId,
                        startedAtMs = runStartedAtMs,
                        status = statusLabel,
                        toolNames = toolNames.toList(),
                        modelId = effectiveModel.name.takeIf { it.isNotBlank() },
                    )
                }
            }
            CapsuleStateHolder.clearNeedsYou()
            CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
            CapsuleStateHolder.publishChipLabel("")
            if (terminal is TaskState.Succeeded) {
                CapsuleStateHolder.appendLine(CapsuleLine("shiina", terminal.answer.take(500)))
            }
            // P122: run is over — close the MCP endpoints opened for it.
            runCatching { mcpConnections?.close() }
            phoneSeats.release(spec.id.value)
            withContext(Dispatchers.Main.immediate) { onFinished(terminal) }
        } catch (e: CancellationException) {
            collectJob.cancel()
            closeSubscription()
            runCatching { mcpConnections?.close() }
            phoneSeats.release(spec.id.value)
            // P238: a cancelled job still leaves its persisted files +
            // record behind (Shiina closes its RunHandle on every path);
            // best-effort only — the cancellation itself always propagates.
            if (devOptions.recordRunHistory) {
                runCatching {
                    RunEventsStore.persist(
                        context = context.applicationContext,
                        runId = runHandle.id.value,
                        events = accumulatedEvents.toList(),
                        frames = synchronized(runFrames) { runFrames.toMap() },
                        goal = goal,
                        model = effectiveModel.name,
                        startedAtMs = runStartedAtMs,
                        outcome = RunRecordStatus.CANCELLED,
                    )
                    RunRecordStore.recordRun(
                        context = context.applicationContext,
                        id = runHandle.id.value,
                        conversationId = effectiveConversationId,
                        startedAtMs = runStartedAtMs,
                        status = RunRecordStatus.CANCELLED,
                        toolNames = toolNames.toList(),
                        modelId = effectiveModel.name.takeIf { it.isNotBlank() },
                    )
                }
            }
            CapsuleStateHolder.clearNeedsYou()
            CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
            throw e
        } catch (e: Throwable) {
            collectJob.cancel()
            closeSubscription()
            runCatching { mcpConnections?.close() }
            phoneSeats.release(spec.id.value)
            if (devOptions.recordRunHistory) {
                runCatching {
                    val statusLabel = "failed_" + FailKind.Model.name.lowercase(Locale.US)
                    RunEventsStore.persist(
                        context = context.applicationContext,
                        runId = runHandle.id.value,
                        events = accumulatedEvents.toList(),
                        frames = synchronized(runFrames) { runFrames.toMap() },
                        goal = goal,
                        model = effectiveModel.name,
                        startedAtMs = runStartedAtMs,
                        outcome = statusLabel,
                    )
                    RunRecordStore.recordRun(
                        context = context.applicationContext,
                        id = runHandle.id.value,
                        conversationId = effectiveConversationId,
                        startedAtMs = runStartedAtMs,
                        status = statusLabel,
                        toolNames = toolNames.toList(),
                        modelId = effectiveModel.name.takeIf { it.isNotBlank() },
                    )
                }
            }
            // IMP-137: an unhandled exception is not a user question —
            // never publish NeedsYou (it would stay orange forever with
            // nothing left to answer). Return the capsule to Idle with
            // the error as a note; teardownRun clears NeedsYou again.
            CapsuleStateHolder.clearNeedsYou()
            CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
            CapsuleStateHolder.publishNote(e.message ?: "Model request failed.")
            withContext(Dispatchers.Main.immediate) {
                onFinished(TaskState.Failed(e.message ?: "Model request failed.", FailKind.Model))
            }
        } finally {
            // IMP-009 (decompose slice): the terminal teardown that
            // used to be inlined in this finally now lives in
            // [teardownRun] below - same order, same args, no behavior change.
            teardownRun(
                agent = agent,
                runWakeLocks = runWakeLocks,
                runFrames = runFrames,
                accumulatedEvents = accumulatedEvents,
                runVport = runVport,
                runScreenPort = runScreenPort,
                runMuter = runMuter,
                muterWatchdog = muterWatchdog,
                runManualControl = runManualControl,
                traceStore = traceStore,
                runTrace = runTrace,
                phoneSeats = phoneSeats,
                spec = spec,
            )
        }
    }

    suspend fun send(input: RunInput): InputReceipt =
        handle?.send(input) ?: InputReceipt.Closed

    fun activeAskId(): String? = loop?.activeAsk?.askId

    fun currentState(): TaskState? = loop?.state?.value

    private fun closePreviousSubscription() {
        subscription?.close()
    }

    private fun publishSubscription(next: AutoCloseable) {
        subscription = next
    }

    private fun closeSubscription() {
        runCatching { subscription?.close() }
        subscription = null
    }

    companion object {
        /** Matches the Needs-you card copy ("no answer within 5 min"). */
        const val INPUT_TIMEOUT_MS = 5 * 60_000L

        /** P238: frames kept per run for the persisted playback file (oldest evicted). */
        const val MAX_RUN_FRAMES = 64

        @Volatile
        private var sharedSeats: PhoneSeats? = null

        @Volatile
        private var sharedChildStore: FileChildRunStore? = null

        /**
         * P28: the one process-wide child-run ledger (ShiinaApp.childRuns):
         * `filesDir/children-v3.json`. A per-run instance would re-read the
         * file each run and whole-file rewrites from concurrent parents
         * would drop each other's records.
         */
        private fun sharedChildRunStore(context: Context): FileChildRunStore {
            sharedChildStore?.let { return it }
            return synchronized(this) {
                sharedChildStore ?: FileChildRunStore(
                    java.io.File(context.applicationContext.filesDir, "children-v3.json"),
                ).also { sharedChildStore = it }
            }
        }

        /**
         * P26: the one process-wide phone-seat pool every runner shares
         * (Shiina keeps this in its task registry). The seat count is read
         * once from [ParallelCapability] for this device (SDK + low-RAM),
         * with Shiina's internal default max, which is not a user setting.
         */
        private fun sharedPhoneSeats(context: Context): PhoneSeats {
            sharedSeats?.let { return it }
            return synchronized(this) {
                sharedSeats ?: run {
                    val app = context.applicationContext
                    val lowRam = (app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                        ?.isLowRamDevice == true
                    val max = ParallelCapability.detect(
                        Build.VERSION.SDK_INT, lowRam, ParallelCapability.DEFAULT_MAX,
                    ).max
                    PhoneSeats { max }.also { sharedSeats = it }
                }
            }
        }

        /**
         * Web-upload gate (Shiina `uploadCheck`): the path must normalize
         * inside this conversation's workspace, resolve (symlinks followed,
         * canonical form still inside) to a real regular file there — Ok;
         * anything escaping the workspace (incl. the read-only skills tree)
         * is Outside, a missing file inside is NotFound.
         */
        fun workspaceUploadCheck(context: Context, conversationId: String, path: String): WorkspacePathCheck {
            val normalized = SandboxPaths.normalize(path) ?: return WorkspacePathCheck.Outside
            if (!SandboxPaths.isWritable(normalized)) return WorkspacePathCheck.Outside
            val root = SandboxWorkspaceDirs.dirFor(context, conversationId)
            val rel = normalized.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
            val host = SandboxPaths.resolveHost(root, rel) ?: return WorkspacePathCheck.Outside
            return if (host.isFile) WorkspacePathCheck.Ok else WorkspacePathCheck.NotFound
        }
    }
}

// ============================================================================
// P117 model routing (ChatLoopRunner-owned): build the media models from the
// persisted provider + the user's image/video model choices, mirroring
// Shiina's ProviderServices routing on Shiina's slimmer provider shape.
// No choice / unrecognized provider → null (capability stays absent).
// ============================================================================

internal data class MediaPorts(
    val audio: AndroidAudioPort?,
    val image: AndroidImagePort?,
    val video: AndroidVideoPort,
    val videoGeneration: AndroidVideoGenerationPort?,
    val transcribe: AndroidTranscribePort?,
)

/** Shared HTTP client for media models (image/video downloads need long reads). Derived from the shared base so each timeout variant shares one Dispatcher/ConnectionPool. */
internal fun mediaHttp(readTimeoutSec: Long): OkHttpClient =
    com.example.shiina.core.net.NetProxy.shared.base().newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .build()

internal fun mediaHttp(): OkHttpClient = mediaHttp(180)

internal fun buildMediaPorts(
    context: Context,
    conversationId: String,
    tree: com.example.shiina.core.workspace.SandboxTree?,
    onAudio: (GeneratedAudio) -> Unit,
    onPhoto: (GeneratedPhoto) -> Unit,
    onVideo: (GeneratedVideo) -> Unit,
): MediaPorts {
    val app = context.applicationContext
    val providers = ProviderStore.load(app)
    val prefs = SettingsPrefs.load(app)

    fun providerFor(model: String?): com.example.shiina.settings.StoredProvider? {
        val wanted = model?.takeIf { it.isNotBlank() } ?: return null
        return providers.firstOrNull { wanted in it.models }
    }

    // --- image: configured imageModel on a provider that can serve it ---
    val imagePort = providerFor(prefs.imageModel)?.let { provider ->
        val modelId = prefs.imageModel!!.trim()
        val kind = ProviderModelFactory.kindOf(provider)
        val caps = imageCapabilitiesFor(provider, modelId)
        if (caps == null) {
            null
        } else {
            val model = when (kind) {
                ProviderModelFactory.KIND_GEMINI -> GeminiImageModel(
                    baseUrl = provider.baseUrl, apiKey = provider.apiKey, model = modelId,
                    capabilities = caps, http = mediaHttp(180),
                )
                else -> when (val dialect = imageDialectFor(provider.baseUrl)) {
                    null -> OpenAiImagesModel(
                        baseUrl = provider.baseUrl, apiKey = provider.apiKey.ifBlank { null },
                        model = modelId, capabilities = caps, http = mediaHttp(180),
                    )
                    else -> VendorImageModel(
                        dialect = dialect, baseUrl = provider.baseUrl,
                        apiKey = provider.apiKey.ifBlank { null }, model = modelId,
                        capabilities = caps, http = mediaHttp(180),
                    )
                }
            }
            AndroidImagePort(app, conversationId, model, caps, onGenerated = onPhoto, tree = tree)
        }
    }

    // --- video generation: configured videoModel + recognized backend ---
    val videoGenPort = providerFor(prefs.videoModel)?.let { provider ->
        val modelId = prefs.videoModel!!.trim()
        val backend = VideoBackends.forBaseUrl(provider.baseUrl)
        val key = provider.apiKey.trim()
        if (backend == null || key.isEmpty() || key.any { it.code < 32 || it.code == 127 }) {
            null
        } else {
            val model = backend.create(
                VideoEndpoint(provider.baseUrl.trim(), key, modelId, mediaHttp(60)),
            )
            AndroidVideoGenerationPort(
                app, conversationId, model, mediaHttp(180),
                onGenerated = onVideo, tree = tree,
            )
        }
    }

    // --- audio (TTS, P45): the picked speech model when one is saved
    // (SettingsPrefs.ttsModel via MediaSettingsPorts.ttsPort), else the
    // main provider's first model, Gemini vs OpenAI-compatible ---
    val pickedTts = SettingsPrefs.getTtsModel(app)?.takeIf { it.isNotBlank() }?.let {
        runCatching { MediaSettingsPorts.ttsPort(app) }.getOrNull()
    }
    val audioPort = pickedTts?.let { tts ->
        AndroidAudioPort(app, conversationId, tts, TtsCapabilities(), onGenerated = onAudio, tree = tree)
    } ?: providers.firstOrNull()?.let { provider ->
        val modelId = ProviderStore.loadMainModel(app)
            ?.takeIf { it in provider.models }
            ?: provider.models.firstOrNull()
            ?: return@let null
        val kind = ProviderModelFactory.kindOf(provider)
        if (kind == ProviderModelFactory.KIND_ANTHROPIC) {
            null
        } else {
            val caps = TtsCapabilities()
            val ttsModel = if (kind == ProviderModelFactory.KIND_GEMINI) {
                GeminiTtsModel(
                    baseUrl = provider.baseUrl, apiKey = provider.apiKey, model = modelId,
                    capabilities = caps, http = mediaHttp(120),
                )
            } else {
                OpenAiSpeechModel(
                    baseUrl = provider.baseUrl, apiKey = provider.apiKey.ifBlank { null },
                    model = modelId, capabilities = caps, http = mediaHttp(120),
                )
            }
            AndroidAudioPort(app, conversationId, ttsModel, caps, onGenerated = onAudio, tree = tree)
        }
    }

    val videoPort = AndroidVideoPort(app, conversationId, tree)
    val transcribePort = AndroidTranscribePort(app, conversationId, mediaHttp(180), tree)

    return MediaPorts(
        audio = audioPort,
        image = imagePort,
        video = videoPort,
        videoGeneration = videoGenPort,
        transcribe = transcribePort,
    )
}

/**
 * Image capabilities for a provider+model, by vendor URL first (Shiina's
 * vendor table, reduced to URL recognition) then by preset dialect caps.
 * Anthropic-kind providers cannot generate images → null.
 */
internal fun imageCapabilitiesFor(
    provider: com.example.shiina.settings.StoredProvider,
    modelId: String,
): ImageCapabilities? {
    val kind = ProviderModelFactory.kindOf(provider)
    if (kind == ProviderModelFactory.KIND_ANTHROPIC) return null
    imageDialectFor(provider.baseUrl)?.let { return it.capabilities(modelId) }
    return ImageCapabilities(
        supportsEdit = true,
        maxReferences = 1,
        maxCount = 4,
        aspects = ImageAspect.entries.toSet(),
    )
}

/** Vendor-dialect recognition by official base URL (custom/relay URLs → null → OpenAI-compatible). */
internal fun imageDialectFor(baseUrl: String): ImageDialect? {
    val u = baseUrl.lowercase()
    return when {
        "dashscope" in u || "bailian" in u -> ImageDialect.DashScope
        "volces.com" in u || "ark.cn" in u || "ark" in u -> ImageDialect.Seedream
        "bigmodel.cn" in u || "zhipu" in u -> ImageDialect.Zhipu
        "siliconflow" in u -> ImageDialect.SiliconFlow
        "minimaxi.com" in u || "minimax" in u -> ImageDialect.MiniMax
        "x.ai" in u -> ImageDialect.Xai
        else -> null
    }
}
