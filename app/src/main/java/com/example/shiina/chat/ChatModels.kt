package com.example.shiina.chat

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.files.BranchStore
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.files.SandboxWorkspaceDirs
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.FailureCode
import com.example.shiina.core.agent.FailureTexts
import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.GateReason
import com.example.shiina.core.agent.RetryingChatModel
import com.example.shiina.core.agent.RunProgress
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.agent.UserWords
import com.example.shiina.core.agent.matchesResumeSend
import com.example.shiina.core.assembly.DeskToolIndex
import com.example.shiina.core.frontdesk.DeskAttribution
import com.example.shiina.core.frontdesk.DeskBrain
import com.example.shiina.core.frontdesk.DeskLedger
import com.example.shiina.core.frontdesk.DeskPersona
import com.example.shiina.core.frontdesk.DeskPrompt
import com.example.shiina.core.frontdesk.DeskTaskPort
import com.example.shiina.core.frontdesk.DeskToolExecutor
import com.example.shiina.core.frontdesk.DeskToolSet
import com.example.shiina.core.frontdesk.DeskTools
import com.example.shiina.core.frontdesk.DeskWords
import com.example.shiina.core.frontdesk.DispatchOutcome
import com.example.shiina.core.frontdesk.DeskEvent
import com.example.shiina.core.frontdesk.DeskReport
import com.example.shiina.core.frontdesk.DeskSink
import com.example.shiina.core.frontdesk.DeskSurface
import com.example.shiina.core.frontdesk.FrontDesk
import com.example.shiina.core.frontdesk.ReportPolicy
import com.example.shiina.core.frontdesk.LlmBrain
import com.example.shiina.core.frontdesk.DeskNeed
import com.example.shiina.core.frontdesk.DeskTaskPhase
import com.example.shiina.core.frontdesk.DeskTaskView
import com.example.shiina.core.frontdesk.deskBackground
import com.example.shiina.core.frontdesk.deskPhaseOf
import com.example.shiina.core.learn.memory.MemoryIndex
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryNote
import com.example.shiina.core.agent.GeneratedAudio
import com.example.shiina.core.agent.GeneratedPhoto
import com.example.shiina.core.agent.GeneratedVideo
import com.example.shiina.core.chat.ChatTitles
import com.example.shiina.core.chat.AttachmentNames
import com.example.shiina.core.model.ChatModel as CoreChatModel
import com.example.shiina.core.model.Part // CHAT-DEBUG
import com.example.shiina.core.model.Usage
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.usage.ConversationMeter
import com.example.shiina.core.model.usage.ConversationUsage
import com.example.shiina.core.model.usage.UsageSink
import com.example.shiina.core.model.usage.UsageSource
import com.example.shiina.core.model.usage.metered
import com.example.shiina.core.safety.verify.AnswerSource
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.voice.ReadAloudController
import com.example.shiina.voice.ReadAloudHolder
import com.example.shiina.voice.VoicePrefs
import com.example.shiina.core.frontdesk.ReplyContext
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.ModelError
import com.example.shiina.debug.ChatDebugRecorder // CHAT-DEBUG
import com.example.shiina.core.prompt.PersonaPrompt
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.WorkerPort
import com.example.shiina.core.run.FollowUpQueue
import com.example.shiina.core.run.FileFollowUpQueueStore
import com.example.shiina.core.run.QueuedFollowUp
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.run.RunHandle
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.task.ChatRunSpec
import com.example.shiina.task.TaskHostPort
import com.example.shiina.task.TaskService
import com.example.shiina.core.tool.HandBack
import com.example.shiina.core.tool.HandBackOutcome
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.SettingsPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList


// IMP-009 (decompose slice): the message/item model types
// (Role..QueuedSteer) moved verbatim to ChatItemModels.kt (same
// package); see that file.
/**
 * Chat UI state, Shiina's two-layer chat loop:
 *
 * - Talking goes through the front desk ([LlmBrain] / `DeskBrain`): plain
 *   messages are answered by `brain.reply(...)`, streamed token-by-token into
 *   a bubble via [ReplyContext.say]. The brain holds the rolling history and
 *   only ever calls the five desk tools (`dispatch_task`, `add_to_task`,
 *   `answer_task`, `cancel_task`, `read_task_result`).
 * - Doing goes through the task loop ([ChatLoopRunner] / `AgentLoop`): only a
 *   desk `dispatch_task` (or an attachment send, which bypasses the desk like
 *   Shiina's `sendFiles`) starts one. Its [TaskState] stream is reduced into a
 *   task card + result bubble exactly as Shiina's ChatReduce maps them.
 *
 * Sending while a task waits for input answers that task first (Shiina's Answer
 * composer priority); sending while a desk reply is streaming queues the next
 * desk turn (Shiina's turns lock).
 */
class ChatState(
    private val scope: CoroutineScope,
    private val appContext: Context,
    /** The host's one shared sandbox port (also mounted by TerminalRoot). Null = sandbox tools off. */
    private val sandbox: SandboxPortImpl? = null,
) {
    private companion object {
        /**
         * P68: longest side an attached image is downscaled to on send.
         * Matches ModelImage.MAX_SIDE (1280): the inbox copy is already the
         * exact size/quality the model receives, so the runner never needs
         * to decode + re-encode it a second time.
         */
        const val MAX_ATTACH_IMAGE_DIM = 1280

        /** P24: grace for the service to claim a chat spec before the direct-runner fallback runs. */
        const val SERVICE_CLAIM_GRACE_MS = 3_000L

        /** Deadline for one desk reply (all its rounds + follow-through check). Without it a hung provider call left the page on "Thinking" indefinitely. */
        const val DESK_TURN_TIMEOUT_MS = 180_000L

        /** P3 gate: no tap within 15 s → park the fact in Auto-saved later. */
        const val MEMORY_SAVE_CHOICE_TIMEOUT_MS = 15_000L

        /** Most recent stored turns seeded into a worker job's model context (stored record itself is never trimmed). */
        const val MAX_WORKER_SEED_TURNS = 12
    }

    val items = mutableStateListOf<ChatItem>()

    /**
     * The worker next-job queue: ONE dedicated durable queue for worker jobs
     * (file at tasks/worker-follow-ups.json), claimed only here — never by the
     * TaskService drain. Declared early + eager: the constructor init block
     * calls [promoteQueuedWorkerJobs], which touches it before later
     * property initializers would run.
     */
    private val workerQueueInstance: FollowUpQueue = FollowUpQueue(
        FileFollowUpQueueStore(java.io.File(appContext.filesDir, "tasks/worker-follow-ups.json"))
    )

    /** Waiting P3 save-gate decisions by card id; completed by [resolvePendingSave]. */
    private val pendingSaves = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<SaveDecision>>()
    var draft by mutableStateOf("")
    var focused by mutableStateOf(false)
    var working by mutableStateOf(false)
    /**
     * Conversations with live work right now, the open one included. Switching
     * conversations no longer stops their tasks, so the drawer rows and the
     * header dot read this to say which chats are still working in the
     * background instead of pretending only one exists.
     */
    var workingConversationIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var thinking by mutableStateOf(false)
    var needsAnswer by mutableStateOf(false)
    var elapsed by mutableIntStateOf(0)
    var chatModel by mutableStateOf<String?>(null) // null = Default
    /** P58 per-conversation thinking effort (null = follow global); applies to the next task only. */
    var thinkingEffort by mutableStateOf<String?>(null)
    /** Per-session manual context window for this chat (tokens); null = Auto. Persisted per conversation, applies from the next task. */
    var contextWindowOverride by mutableStateOf<Int?>(null)
    val attachments = mutableStateListOf<Attachment>()
    var holding by mutableStateOf(false)
    var holdSeconds by mutableIntStateOf(0)

    // P157 read replies aloud (off by default in VoicePrefs): settled
    // assistant bubbles route through here; the controller no-ops while off.
    // M34: the app-wide media holder's one controller, shared with the
    // voice call and the read-aloud page (never shut down by a screen).
    val readAloud: ReadAloudController = ReadAloudHolder.controller(appContext)

    /** Speak a settled assistant reply when "Read every answer aloud" is on. */
    fun speakReply(text: String) = readAloud.speak(text)

    // IMP-177: hands-free dictation state for the composer. Persisted in
    // VoicePrefs so Voice Call and the composer share the same switch.
    var handsFree by mutableStateOf(VoicePrefs.getHandsFree(appContext))

    /** Toggle and persist hands-free dictation (IMP-177). */
    fun updateHandsFree(enabled: Boolean) {
        handsFree = enabled
        VoicePrefs.setHandsFree(appContext, enabled)
    }

    /**
     * IMP-177 barge-in: speech started while the reply was being read aloud.
     * Stops TTS (and any queued streaming sentences) at once; returns true
     * when something was actually speaking/streaming so hosts can say so.
     */
    fun bargeIn(): Boolean {
        val wasSpeaking = readAloud.speaking.value || readAloud.isStreaming()
        readAloud.stop()
        return wasSpeaking
    }

    /** Append a settled hands-free transcript to the draft for editing. */
    fun appendDictation(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        draft = if (draft.isBlank()) clean else draft.trimEnd() + " " + clean
    }

    // P55 quote / edit, P65 queued steers (FollowUpBar).
    var quoteText by mutableStateOf<String?>(null)
    var editingMsgId by mutableStateOf<String?>(null)
    /** P61: DeskPill "Take over" sets this; ChatScreen shows the takeover shell. */
    var takeoverRequested by mutableStateOf(false)
    /** IMP-084: notification deep-link target card id; ChatScreen emphasis-scrolls to it. */
    var chatHighlightedTaskId by mutableStateOf<String?>(null)
    /** P60 PiP gate (Mika screenSeen): latches true once the tracked task's screen has actually opened. */
    var pipScreenSeen by mutableStateOf(false)
        private set
    /** P60 PiP close latch (Mika pipClosed): the user's collapse, held until the next tracked task. */
    var pipClosed by mutableStateOf(false)
    /**
     * Opt-in PiP pin: the task whose live screen the user pinned open; null =
     * nothing pinned and no PiP is shown (no auto-spawn, no capture loop).
     * Pinning only shows/hides the preview — it never starts, stops, or
     * steers work, and ignoring the offer changes nothing.
     */
    var pinnedTaskId by mutableStateOf<String?>(null)
        private set

    fun pinScreen(taskId: String) {
        pinnedTaskId = taskId
        pipClosed = false
    }

    fun unpinScreen() {
        pinnedTaskId = null
    }
    private var pipTaskId: String? = null
    private var pipFrameAtStart: ByteArray? = null
    private var pipPageAtStart: String? = null
    private var pendingQuotePrefix: String? = null
    /** P56: the quote attached to the pending bubble, restored to QuoteChip on edit. */
    private var pendingQuote: String? = null
    private var pendingUserMsgId: String? = null
    private var pendingUserText: String? = null
    private var pendingUserAtMs: Long? = null
    /** IMP-165: stored-turn index this send branches from (edit/regenerate), or -1. */
    private var pendingAltOriginTurnIndex = -1
    /** IMP-165: one-shot model override for a regenerate retry, or null. */
    private var pendingAltModel: String? = null
    val queuedSteers = mutableStateListOf<QueuedSteer>()

    // --- Persistent workers (docs/design-worker-sessions.md) ---

    /**
     * The one live job session per worker, by worker (conversation) id.
     * A worker has at most one live run: a send while busy steers/answers/
     * queues instead of starting a second (see [sendToWorker]). Finished
     * sessions stay until the next job replaces them, so the Workers page
     * can still name the last run.
     */
    private val workerSessions = mutableMapOf<String, TaskSession>()

    /** Bumped whenever a worker's live state changes, so Compose readers recompose. */
    var workerRevision by mutableIntStateOf(0)
        private set

    private fun bumpWorkerRevision() { workerRevision++ }

    // --- Session agents: a worker bound to the OPEN conversation answers it ---
    //
    // While [boundWorkerId] is set, sends in this conversation bypass the
    // desk and go to that worker (start/answer/steer/queue via
    // [sendToWorker]); its live card/steps paint inline here and its
    // finished answer mirrors into this chat (the worker conversation
    // stays the canonical transcript — see [persistWorkerResult]).
    // Unbinding only clears the binding; a running job keeps going.

    /** Bump when the open conversation's bound worker changes. */
    var sessionAgentRevision by mutableIntStateOf(0)
        private set

    /** Worker bound to the open conversation, by id; null = Shiina (desk) answers. */
    var boundWorkerId by mutableStateOf<String?>(null)
        private set

    /** The bound worker's registry row (name/description for the chip), or null. */
    var boundWorker by mutableStateOf<Worker?>(null)
        private set

    /** Re-read the open conversation's binding (after a switch, delete, or picker pick). */
    fun refreshBoundWorker() {
        val id = SessionAgents.workerFor(appContext, activeId)
        val row = id?.let { wid -> WorkerStore.load(appContext).firstOrNull { it.id == wid } }
        boundWorkerId = row?.id
        boundWorker = row
        sessionAgentRevision++
    }

    /** Bind [workerId] (null = back to Shiina) as the open conversation's agent. */
    fun setBoundWorker(workerId: String?) {
        val convId = activeId ?: return
        SessionAgents.set(appContext, convId, workerId)
        refreshBoundWorker()
    }

    /** True when [workerId]'s live job should paint into the open chat (it is this session's agent). */
    private fun isBoundHere(workerId: String?): Boolean =
        workerId != null && workerId == boundWorkerId && activeId != null && activeId != workerId

    /** Conversations (other than the worker's own) currently bound to [workerId]. */
    private fun boundChatsFor(workerId: String): List<String> =
        SessionAgents.load(appContext).filterValues { it == workerId }.keys.toList()

    /** Page-side store edits (description, allow-switch) live outside ChatState; bump so the pages recompose. */
    fun bumpWorkersForUi() = bumpWorkerRevision()

    /**
     * The worker port the background-task tools use (send_to_worker /
     * create_worker): the registry + this router, on the main UI task only.
     * Permission ("allow until I turn it off") is read from the registry by
     * the tool itself; this port only reports and flips it.
     */
    val workerPort: WorkerPort = object : WorkerPort {
        override fun list(): List<WorkerPort.Info> =
            WorkerStore.load(appContext).map { WorkerPort.Info(it.id, it.name, it.description, it.allowAuto) }

        override fun create(name: String, description: String): WorkerPort.Info =
            WorkerStore.create(appContext, name, description).let { WorkerPort.Info(it.id, it.name, it.description, it.allowAuto) }

        override fun setAllow(workerId: String, allow: Boolean) {
            WorkerStore.setAllowAuto(appContext, workerId, allow)
            bumpWorkerRevision()
        }

        override fun send(workerId: String, words: String): String = when (sendToWorker(workerId, words)) {
            WorkerSend.Started -> "started"
            WorkerSend.Answered -> "answered"
            WorkerSend.Steered -> "steered"
            WorkerSend.Queued -> "queued"
            WorkerSend.NoModel -> "no_model"
            WorkerSend.Blank -> "blank"
        }
    }

    // P57 usage: real deltas counted here from metered model replies (see
    // noteModelUsage). [usageCalls]/[usageTokens] mirror what SettingsPrefs
    // was told via addUsage. [conversationContextTokens] is separate: the
    // real provider-reported input of the latest main-loop call in the open
    // conversation (null until one succeeds), persisted per conversation.
    var usageCalls by mutableIntStateOf(0)
        private set
    var usageTokens by mutableIntStateOf(0)
        private set
    var conversationContextTokens by mutableStateOf<Int?>(null)
        private set

    private val conversationMetersLock = Any()
    private val conversationMeters = mutableMapOf<String, ConversationMeter>()

    /** The meter installed in this conversation's main-loop coroutines; one per conversation. */
    private fun conversationMeter(conversationId: String): ConversationMeter =
        synchronized(conversationMetersLock) {
            conversationMeters.getOrPut(conversationId) {
                ConversationMeter { change ->
                    var latest: Int? = null
                    var next = ConversationUsage()
                    synchronized(conversationMetersLock) {
                        val prev = conversationMeterTotals[conversationId] ?: ConversationUsage()
                        next = change(prev)
                        conversationMeterTotals[conversationId] = next
                        latest = next.latestMainInput?.toInt()
                    }
                    val used = latest
                    if (used != null) {
                        synchronized(conversationMetersLock) { conversationContextCache[conversationId] = used }
                        ChatConversationContext.save(appContext, conversationId, used)
                        if (conversationId == activeId) {
                            main.post { if (conversationId == activeId) conversationContextTokens = used }
                        }
                    }
                    next
                }
            }
        }

    private val conversationMeterTotals = mutableMapOf<String, ConversationUsage>()

    // IMP-021: in-memory per-conversation context-token cache, kept in
    // sync by the meter callback on save/load, so switching back does
    // not re-read SharedPreferences on the main thread each time.
    private val conversationContextCache = mutableMapOf<String, Int?>()

    private fun meterFor(conversationId: String?): ConversationMeter? =
        conversationId?.let { conversationMeter(it) }

    private fun loadConversationContext(conversationId: String?) {
        if (conversationId.isNullOrBlank()) {
            conversationContextTokens = null
            return
        }
        val cached = synchronized(conversationMetersLock) {
            if (conversationContextCache.containsKey(conversationId)) {
                conversationContextCache[conversationId]
            } else {
                ChatConversationContext.load(appContext, conversationId).also {
                    conversationContextCache[conversationId] = it
                }
            }
        }
        conversationContextTokens = cached
    }

    private fun noteModelUsage(usage: Usage?) {
        if (usage == null) return
        val tokens = usage.inputTokens + usage.outputTokens
        usageCalls += 1
        usageTokens += tokens
        runCatching { SettingsPrefs.addUsage(appContext, 1, tokens) }
    }

    /** Wrap a resolved model so every reply's real Usage lands in [noteModelUsage]. */
    private fun meteredModel(resolved: ProviderModelFactory.Resolved): CoreChatModel {
        val tariff = if (SettingsPrefs.getRunCostBudget(appContext) != null) {
            ProviderModelFactory.costTariffFor(resolved.provider)
        } else null
        val source = UsageSource(providerId = resolved.provider.name, providerName = resolved.provider.name,
            model = resolved.model, purpose = com.example.shiina.core.model.usage.UsagePurpose.Main, tariff = tariff)
        // IMP-187: also book main-chat usage into the monthly ledger, so the
        // monthly cap counts every purpose, not just proactive triage.
        val sink = UsageSink { _, usage ->
            noteModelUsage(usage)
            runCatching {
                com.example.shiina.notifications.ProactiveTriageHooks.sharedLedger(appContext).record(source, usage)
            }
        }
        return resolved.chatModel.metered(source, sink)
    }

    // --- P58 ThinkingLevel: per-conversation effort, next task only ---

    /** The model's effort, in preference order: this chat's choice, else the global. */
    fun effectiveEffort(): String? = thinkingEffort ?: ThinkingChoice.globalEffort(appContext)

    /**
     * Resolves the model for a NEW send with the current chat model + effort
     * applied, so a running task keeps the model/effort it started with (P58/P59).
     */
    private fun resolveForSend(conversationId: String? = activeId): ProviderModelFactory.Resolved? =
        // P4: bake the per-conversation session headers into the concrete
        // send model too (runner-built group/fallback/vision models already
        // carry them; this path previously sent with empty headers).
        // IMP-165: a pending regenerate model override wins for this one
        // send only; an unknown id falls back to the per-chat choice.
        ProviderModelFactory.resolve(
            appContext, pendingAltModel ?: chatModel, effectiveEffort(),
            ProviderModelFactory.headersFor(
                ProviderModelFactory.sessionFor(conversationId), sessionHeader = null,
            ),
        ) ?: ProviderModelFactory.resolve(
            appContext, chatModel, effectiveEffort(),
            ProviderModelFactory.headersFor(
                ProviderModelFactory.sessionFor(conversationId), sessionHeader = null,
            ),
        )

    /**
     * Consumes the next-task effort after a task starts: a per-conversation
     * choice applies once, then thinkingEffort resets to follow-global (P58).
     */
    private fun consumeNextTaskEffort() {
        thinkingEffort = null
        pendingAltModel = null
    }

    /**
     * Real conversation context: provider-reported total input tokens of the
     * latest main-loop call in the open conversation (null before the first
     * such call). This is what the model actually received — system prompt,
     * tools, injected memory/knowledge, history, tool results — not an
     * estimate over visible text.
     */
    fun realContextTokens(): Int? = conversationContextTokens

    /** Effective planning window for this chat: the manual per-session pick (clamped to 500k), else the resolved model's declared window. */
    fun effectiveContextWindowTokens(): Int =
        com.example.shiina.core.agent.SessionContextWindow.effective(contextWindowTokens(), contextWindowOverride)

    fun contextWindowTokens(): Int =
        ProviderModelFactory.resolve(appContext, chatModel)?.chatModel?.capabilities?.contextTokens ?: 0


    private val tasksById = linkedMapOf<String, TaskSession>()
    private var tickerJob: Job? = null

    // Front desk (Shiina ChatDesk/DeskChatOps equivalent, single conversation):
    // a core FrontDesk tracks this conversation's tasks and delivers their
    // reports to [deliverReport]; every user turn and every report is spoken
    // under [turnsLock] by a fresh LlmBrain seeded from the persisted turns.
    private val store = ConversationStore.of(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val turnsLock = Mutex()
    private val replies = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()


    private fun <T : Job> tracked(job: T): T = job.also {
        replies += job
        job.invokeOnCompletion {
            replies -= job
            // A turn refreshes the busy state from inside itself, while it is still
            // in this set; refresh once more now that it is really gone, or the
            // thinking spinner stays up after the reply has arrived.
            scope.launch { refreshBusy() }
        }
    }

    /** Shiina ChatDesk.stopAll's reply half: stop everything the desk is saying, keep the desk itself. */
    private fun stopReplies() {
        replies.toList().forEach { it.cancel(Stopped()) }
    }

    private var frontDesk: FrontDesk? = null
    private var deskScope: CoroutineScope? = null
    private var deskLedger = DeskLedger()
    // Per-conversation executors: a background (channel) turn must dispatch
    // its tasks into its OWN conversation, never the open one's.
    private val userExecutors = mutableMapOf<String, DeskToolExecutor>()
    private val reportExecutors = mutableMapOf<String, DeskToolExecutor>()


    /**
     * Channel-originated desk turns serving a non-open conversation. Kept
     * apart from [replies] so switching/opening conversations
     * ([detachConversationWork]) never cancels them; only [stopEverything]
     * (app quit) does.
     */
    private val backgroundJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<BackgroundJob>()

    /**
     * True while an attachment send's inbox prep (copy + shrink) runs on IO
     * (see [send]). One prep at a time: a second attachment send would race
     * the pending-bubble state the prep completes.
     */
    @Volatile private var attachmentPrepInFlight = false
    private val saidWords = CopyOnWriteArrayList<String>()
    @Volatile private var currentWord: String? = null
    @Volatile private var deskStreaming = false
    private var memoryItemsNow: List<MemoryItem> = emptyList()

    /**
     * The conversation the page shows and every new turn is written to.
     * [activeId] is the store-side id (read from the desk's own coroutines too);
     * [conversationId] is the same id as Compose state, for the drawer's
     * selection and the page's empty state.
     */
    @Volatile private var activeId: String? = null
    var conversationId by mutableStateOf<String?>(null)
        private set

    /**
     * IMP-164: bumped when the open conversation's message pins change
     * (or a different conversation becomes open), so ChatScreen and
     * MessageLongPress recompose from ChatPins.load instead of serving a
     * stale remembered snapshot.
     */
    var chatPinsRevision by mutableIntStateOf(0)
        private set

    /** IMP-164: toggles the bookmark pin for [messageId]; returns true when now pinned. */
    fun toggleMessagePin(
        context: android.content.Context,
        conversationId: String,
        messageId: String,
    ): Boolean {
        val nowPinned = ChatPins.toggle(context, conversationId, messageId)
        chatPinsRevision++
        return nowPinned
    }

    /**
     * Bumped every time the open conversation is left (detachConversationWork).
     * Desk turns capture the generation (and conversation id) at send time;
     * once it no longer matches, that desk work must not paint UI into the
     * open page or persist into the now-open conversation. Tasks are NOT
     * stopped by a switch: they keep running for their own conversation
     * (see isLiveHere) and their live card is rebuilt on return.
     */
    @Volatile private var turnGeneration = 0L

    // P194 guest conversations: group threads whose sender may only chat
    // (phone tasks off for them). The channel route marks a thread's
    // conversation here ([markGuestConversation], Main thread like
    // openConversation); sends in a marked conversation run chat-only
    // guest turns (RunSpec.guest via ChatLoopRunner, see startGuestTurn)
    // and never reach the desk/dispatch path. In-memory only: a group
    // thread is per-sender (groupPeer), so an owner turn never shares the
    // marked conversation. Concurrent sets like [replies]: writes are
    // Main-confined, but the desk port reads them off that thread.
    private val guestConversationIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val guestMemberIds = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** P194: mark [conversationId] a chat-only guest conversation. Main-thread confined, like [openConversation]. */
    fun markGuestConversation(conversationId: String, memberId: String? = null) {
        guestConversationIds += conversationId
        memberId?.takeIf { it.isNotBlank() }?.let { guestMemberIds[conversationId] = it }
    }

    /** P194: whether [conversationId] is a marked guest conversation. */
    fun isGuestConversation(conversationId: String?): Boolean =
        conversationId != null && conversationId in guestConversationIds

    /** P194: the group member id recorded for a guest conversation, or null. */
    fun guestMemberId(conversationId: String?): String? =
        conversationId?.let { guestMemberIds[it] }

    /**
     * P32 channel-peer registry: conversationId -> originating channel
     * peer, recorded by the channel route ([ChatChannelTaskRoute.newTask]
     * via [sendInBackground]) until a task dispatch stamps it onto its
     * runner. Mirrors the guest map above (Main-confined writes, read by
     * the desk port off that thread). In-memory only: process death drops
     * it, and the durable routes (TaskRun.channelPeer / outbox) keep
     * delivery working — only the unlock producer needs the live peer.
     */
    private val channelPeersByConversation =
        java.util.concurrent.ConcurrentHashMap<String, com.example.shiina.core.run.ChannelPeer>()

    /** P32: record the originating peer for [conversationId]. Main-thread confined. */
    fun recordChannelPeer(conversationId: String, peer: com.example.shiina.core.run.ChannelPeer) {
        channelPeersByConversation[conversationId] = peer
    }

    /** P32: the recorded originating peer for [conversationId], or null for local runs. */
    fun channelPeerFor(conversationId: String?): com.example.shiina.core.run.ChannelPeer? =
        conversationId?.let { channelPeersByConversation[it] }

    /**
     * IMP-182: asks producer for a channel-origin run of
     * [conversationId]. Non-null only when the conversation's recorded
     * peer is a bound channel this host has a runtime for and the
     * channel supports confirms (Telegram/Discord/Slack): the run's
     * AgentLoop then publishes its Input/Confirm/Takeover asks through
     * a core [com.example.shiina.core.run.ChannelInteraction] over that
     * channel's durable outbox, so a Confirm ask reaches the owner's
     * messaging app with the Allow/Refuse buttons instead of only an
     * in-app card. Group peers keep the remote=false shape (no
     * proactive ask; typed replies still route through the gateway).
     * Read fresh at dispatch (direct and service-claimed runners),
     * mirroring [channelPeerFor]; null keeps LocalInteraction exactly.
     */
    fun channelInteractionFor(
        conversationId: String?,
    ): com.example.shiina.core.run.Interaction? {
        val peer = channelPeerFor(conversationId) ?: return null
        if (peer.group != null) return null
        val runtime = com.example.shiina.channels.ShiinaChannels.runtimeFor(appContext, peer.channelId)
            ?: return null
        if (!runtime.channel.confirms) return null
        return com.example.shiina.core.run.ChannelInteraction(
            outbox = runtime.outbox(),
            channel = runtime.channel,
            peer = peer,
            remote = true,
            confirmText = null,
        )
    }

    /**
     * P32 channels-owned unlock producer (core `taskUnlockAuthorization`
     * `channelUnlock` shape): a channel may unlock only for its bound
     * owner in a private (owner-DM) chat — group peers never count, even
     * when group phone tasks are allowed, because unlock uses the stored
     * device credential (`TaskUnlockPolicy` local rule). The one M29
     * switch is honoured here too: with it off, no channel verdict is
     * offered. Unknown/unregistered channels get null = no unlock, and
     * the verdict itself is re-read at dispatch time by core.
     */
    private val channelUnlockProducer: (String) -> ((com.example.shiina.core.run.ChannelPeer) -> Boolean)? = { channelId ->
        val app = appContext.applicationContext
        if (!com.example.shiina.device.UnlockSwitch.enabled(app)) {
            null
        } else {
            val runtime = com.example.shiina.channels.ShiinaChannels.runtimeFor(app, channelId)
            runtime?.let { rt ->
                val check: (com.example.shiina.core.run.ChannelPeer) -> Boolean = { peer ->
                    peer.channelId == channelId &&
                        peer.group == null &&
                        rt.isOwnerSender(peer) &&
                        rt.allowsPhoneTasks(peer) &&
                        com.example.shiina.settings.PhoneOpsPrefs.hasUnlockCredential(app)
                }
                check
            }
        }
    }

    init {
        restoreConversation()
        collectRuntimeNotes()
        // Queued worker jobs survive process death (durable worker queue):
        // resume the earliest one per idle worker. Deferred to a launch so
        // every later property initializer (workerQueuedRam, workerSessions,
        // …) has run — calling it synchronously here crashes on the null
        // maps declared below the init block.
        scope.launch { promoteQueuedWorkerJobs() }
    }

    val hasHistory get() = items.any { it is ChatItem.Msg }
    val canSend get() = (draft.isNotBlank() || attachments.isNotEmpty())

    fun fillDraft(text: String) {
        draft = text
    }

    /** Machine-readable snapshot for external automation (`status` bridge command). */
    fun automationStatus(): String {
        val refs = conversationRefs()
        return buildString {
            append("conversation=").append(conversationId ?: "")
            append("\nworking=").append(working)
            append("\nthinking=").append(thinking)
            append("\nneedsAnswer=").append(needsAnswer)
            append("\ncanSend=").append(canSend)
            append("\ndraftChars=").append(draft.length)
            append("\nattachments=").append(attachments.size)
            append("\nitems=").append(items.size)
            append("\nconversations=").append(refs.size)
            append("\nworkingConversations=").append(workingConversationIds.joinToString(","))
        }
    }

    /**
     * P92 replace guard at state level: a fill from another page (saved
     * task, plan edit, browser ask, call follow-up) lands directly only
     * into an empty draft; a non-empty draft waits in [pendingReplaceDraft]
     * until the chat page's confirm dialog accepts it (cancel leaves the
     * draft untouched). Explicit send paths keep using [fillDraft] + send.
     */
    var pendingReplaceDraft by mutableStateOf<String?>(null)
        private set

    /**
     * IMP-085: a composer note raised off the chat page (an incoming share's
     * overflow/size refusal). ChatScreen owns the visible [composerNote]
     * locally, so the host parks the line here on Main and ChatScreen
     * consumes it once — same pattern as [pendingReplaceDraft].
     */
    var pendingComposerNote by mutableStateOf<String?>(null)
        private set

    fun requestComposerNote(text: String) { pendingComposerNote = text }

    fun consumeComposerNote(): String? =
        pendingComposerNote.also { pendingComposerNote = null }

    fun requestFillDraft(text: String) {
        if (draft.isEmpty()) fillDraft(text) else pendingReplaceDraft = text
    }

    fun confirmReplaceDraft() {
        pendingReplaceDraft?.let { fillDraft(it) }
        pendingReplaceDraft = null
    }

    fun cancelReplaceDraft() { pendingReplaceDraft = null }

    // --- P55/P65 message actions backed here (UI lives in MessageActions.kt) ---

    fun setQuote(text: String?) { quoteText = text }
    fun cancelQuote() { quoteText = null }

    fun cancelSteer(id: String) { queuedSteers.removeAll { it.id == id } }

    /** Queue [text] as a steer for the running task (FollowUpBar); sent to the runner now when one is live, else held for [flushQueuedSteers]. */
    fun queueSteer(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        queuedSteers += QueuedSteer(text = trimmed, taskId = runningTask()?.taskId)
        ChatDebugRecorder.recordSteer(appContext, activeId ?: "shiina-chat", trimmed) // CHAT-DEBUG
        flushQueuedSteers()
    }

    /** This session belongs to the open conversation (a null conversation id counts as the open one). */
    private fun TaskSession.inActiveConversation(): Boolean =
        conversationId == null || conversationId == activeId ||
            (workerId != null && isBoundHere(workerId))

    private fun runningTask(): TaskSession? =
        tasksById.values.lastOrNull { !it.finished && it.inActiveConversation() && it.stateFlow.value !is TaskState.Idle }

    private fun flushQueuedSteers() {
        if (queuedSteers.isEmpty()) return
        val pending = queuedSteers.toList()
        val session = runningTask()
        val r = session?.runner
        if (session == null || r == null) {
            // No live run: persist as next-task follow-ups on the service's
            // own queue (drained on ON_RESUME) instead of holding steers only
            // in memory, where process death would lose them. The service's
            // glue is the one queue instance; a second queue over the same
            // file would diverge. No service yet -> keep them in memory.
            val glue = TaskService.liveGlue
            if (glue != null) {
                queuedSteers.clear()
                pending.forEach { glue.defer(it.text, activeId ?: "shiina-chat", id = it.id) }
            }
            return
        }
        queuedSteers.clear()
        pending.forEach { steer ->
            scope.launch {
                val receipt = r.send(RunInput.Steer(steer.id, steer.text))
                if (receipt != InputReceipt.Accepted) enqueueDesk(steer.text)
            }
        }
    }

    /** Edit a queued (still unanswered) user bubble: restore its text and its quote to the composer and withdraw it. */
    fun editPendingMessage(msgId: String): Boolean {
        if (pendingUserMsgId != msgId) return false
        val text = pendingUserText ?: return false
        val quote = pendingQuote
        if (!withdrawPending(msgId)) return false
        draft = text
        quoteText = quote
        editingMsgId = msgId
        return true
    }

    /** Cancel an in-progress edit (EditMessageBanner): the bubble is already withdrawn and its text/quote stay in the composer. */
    fun cancelEdit() {
        editingMsgId = null
        // IMP-165: a cancelled queued-edit must not leave an armed branch
        // origin/model armed for the next plain send.
        pendingAltOriginTurnIndex = -1
        pendingAltModel = null
    }

    /**
     * IMP-165: disarms a regenerate/edit branch origin (and any one-shot
     * retry-model override) whose armed send never consumed it. Called
     * from [send] on every no-send exit (token-cap refuse, blank draft,
     * attachment-prep busy), so a later plain send never inherits a stale
     * origin and branches by accident.
     */
    private fun clearArmedBranchOrigin() {
        pendingAltOriginTurnIndex = -1
        pendingAltModel = null
    }

    /**
     * Withdraw a queued optimistic bubble: remove it and its persisted pending
     * STATUS turn (empty outcome, written at send()). Only while queued —
     * once a reply turn with the same text+time lands, this is a no-op.
     */
    fun withdrawPending(msgId: String): Boolean {
        if (pendingUserMsgId != msgId) return false
        val atMs = pendingUserAtMs ?: return false
        val idx = items.indexOfLast { it is ChatItem.Msg && it.msg.id == msgId }
        if (idx < 0) return false
        if (!removePendingTurn(atMs)) return false
        items.removeAt(idx)
        if (editingMsgId == msgId) editingMsgId = null
        pendingUserMsgId = null; pendingUserText = null; pendingUserAtMs = null; pendingQuote = null
        // IMP-165: withdrawing the pending bubble also withdraws any branch
        // armed for its re-send, so the next plain send never branches.
        pendingAltOriginTurnIndex = -1
        pendingAltModel = null
        refreshBusy()
        return true
    }

    private fun removePendingTurn(atMs: Long): Boolean {
        val id = activeId ?: return false
        return store.removeTurnAt(id) { it.status == DeskTurn.STATUS && it.outcome.isEmpty() && it.atMs == atMs }
    }

    /**
     * P68: attachment lines for this send, copied into the conversation
     * workspace inbox BEFORE the tray clears (send() clears it first).
     * Returns display lines only; a file that cannot be copied is named by
     * its failure line, never silently dropped. Copying is best-effort IO
     * on the caller thread (send runs on main; the copy is small files).
     */

    /**
     * [picked] pairs each attachment with its picker metadata, snapshotted
     * on the main thread by [send] (AttachmentMeta is main-confined); this
     * runs on IO and never touches it — the caller forgets the metas on
     * main once prep lands. [convId] is captured at send time, so a
     * conversation switch during prep cannot redirect the copies.
     */
    private fun attachmentLinesForSend(
        picked: List<Pair<Attachment, PickedFile?>>,
        convId: String,
    ): AttachmentSend {
        val context = appContext
        val out = mutableListOf<String>()
        val images = mutableListOf<java.io.File>()
        val sent = mutableListOf<Attachment>()
        for ((att, meta) in picked) {
            if (meta == null) {
                out += "Attachment:${att.name}(selected file not found)"
                sent += att
                continue
            }
            val dest = copyPickedToInbox(context, convId, meta)
            if (dest == null) {
                out += "Attachment:${att.name}(could not copy to workspace)"
                sent += att
                continue
            }
            out += com.example.shiina.core.agent.AttachmentLines.line(
                "/workspace/inbox/${dest.name}",
                com.example.shiina.core.agent.AttachmentLines.sizeLabel(dest.length()),
            )
            sent += att.copy(name = dest.name, kind = meta.mime, path = dest.absolutePath)
            if (meta.mime.startsWith("image/")) images += dest
        }
        return AttachmentSend(out, images, sent)
    }

    /** A free inbox file named [name] (collision-suffixed with _1, _2, …). */
    private fun inboxDest(dir: java.io.File, name: String): java.io.File {
        var dest = java.io.File(dir, name)
        var n = 1
        while (dest.exists()) {
            val stem = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            dest = java.io.File(dir, if (ext.isEmpty()) "${stem}_$n" else "${stem}_$n.$ext")
            n++
        }
        return dest
    }

    /**
     * Copies one picked file into `<workspace>/inbox/` under its real name
     * (collision-suffixed). P68: an image whose longest side exceeds
     * [MAX_ATTACH_IMAGE_DIM] is downscaled and re-encoded as JPEG on send;
     * anything that cannot be decoded that way falls back to a byte copy.
     */
    private fun copyPickedToInbox(context: Context, convId: String, picked: PickedFile): java.io.File? =
        runCatching {
            val dir = java.io.File(
                com.example.shiina.files.SandboxWorkspaceDirs.dirFor(context, convId), "inbox",
            ).apply { mkdirs() }
            val dest = inboxDest(dir, picked.name)
            if (picked.mime.startsWith("image/") && picked.mime != "image/gif") {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(picked.uri)?.use { input ->
                    android.graphics.BitmapFactory.decodeStream(input, null, bounds)
                }
                val outW = bounds.outWidth
                val outH = bounds.outHeight
                if (outW > 0 && outH > 0 && maxOf(outW, outH) > MAX_ATTACH_IMAGE_DIM) {
                    var sample = 1
                    while (sample < 64 && maxOf(outW, outH) / (sample * 2) >= MAX_ATTACH_IMAGE_DIM) sample *= 2
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    val bitmap = context.contentResolver.openInputStream(picked.uri)?.use { input ->
                        android.graphics.BitmapFactory.decodeStream(input, null, opts)
                    }
                    if (bitmap != null) {
                        val scale = MAX_ATTACH_IMAGE_DIM.toFloat() / maxOf(bitmap.width, bitmap.height).toFloat()
                        val scaled = if (scale < 1f) {
                            android.graphics.Bitmap.createScaledBitmap(
                                bitmap,
                                (bitmap.width * scale).toInt().coerceAtLeast(1),
                                (bitmap.height * scale).toInt().coerceAtLeast(1),
                                true,
                            )
                        } else bitmap
                        val jpgName = picked.name.substringBeforeLast('.', picked.name) + ".jpg"
                        val jpgDest = inboxDest(dir, jpgName)
                        val written = jpgDest.outputStream().use { out ->
                            // 80 = ModelImage.QUALITY: the copy is model-ready as-is.
                            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
                        }
                        if (written) return@runCatching jpgDest
                    }
                }
            }
            context.contentResolver.openInputStream(picked.uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            } ?: return null
            dest
        }.getOrNull()

    /** Id of the still-queued user bubble that Edit may withdraw, or null. */
    fun pendingUserIdForEdit(): String? = pendingUserMsgId

    /** Retry (message long-press "Retry"): resend this user text as a fresh turn (new bubble, new pending row). */
    fun retryMessage(msg: ChatMsg) {
        if (msg.role != Role.User || msg.text.isBlank()) return
        // IMP-094: carry the bubble's attachments so a retry of an
        // attachment turn re-sends the same files, not bare text.
        if (msg.attachments.isNotEmpty()) {
            attachments.clear()
            attachments.addAll(msg.attachments)
        }
        draft = msg.text
        send()
    }

    /** IMP-165: shown alternative position per stored-turn index, for the `< n/m >` switcher. */
    var altSelections by mutableStateOf<Map<Int, Int>>(emptyMap())
        private set
    /** IMP-165: sibling indices per stored-turn index (regenerations / edited re-sends). */
    var altBranches by mutableStateOf<Map<Int, List<Int>>>(emptyMap())
        private set

    /** Reloads the alternative-branch index of the open conversation after a mutation. */
    private fun refreshAltBranches() {
        val id = activeId ?: return
        altBranches = TurnAltStore.alternatives(appContext, id)
        altSelections = TurnAltStore.selections(appContext, id)
    }

    /** Switches the shown version of a stored turn group (the `<` / `>` tap). */
    fun switchAlternative(turnIndex: Int, position: Int) {
        val id = activeId ?: return
        val total = AltBranches.alternativesOf(store.turns(id), altBranches, turnIndex).size
        if (total <= 1) return
        val pos = AltBranches.clampPosition(position, total)
        TurnAltStore.setSelection(appContext, id, turnIndex, pos)
        altSelections = altSelections + (turnIndex to pos)
        scope.launch {
            val prior = withContext(Dispatchers.IO) { store.turns(id) }
            if (activeId != id) return@launch
            renderTurns(prior, id)
        }
    }

    /**
     * (origin, total, position) for the group behind stored turn [turnIndex],
     * or null when it has no siblings. A sibling turns resolves to its origin
     * so either bubble can draw the switcher. Pure reads of the loaded maps.
     */
    fun altGroupOf(turnIndex: Int): Triple<Int, Int, Int>? {
        if (altBranches.isEmpty()) return null
        val (origin, pos) = AltBranches.groupOf(altBranches, turnIndex) ?: return null
        val total = AltBranches.alternativesOf(emptyList(), altBranches, origin).size
        if (total <= 1) return null
        return Triple(origin, total, AltBranches.clampPosition(altSelections[origin] ?: pos, total))
    }

    /** Stored turns of the open conversation (for the IMP-165 alt switcher). */
    fun storedTurnsForAlt(): List<Turn> = store.turns(activeId)

    /**
     * IMP-165 — Edit any user message IN PLACE: its words + attachments go
     * back into the composer; sending re-runs the turn as a NEW sibling
     * branch under the same `< n/m >` switcher, so the original wording and
     * answer stay reachable. The stored original is never rewritten (the
     * old code mutated its words, which destroyed the 1/2 position). The
     * original bubble stays visible while editing (unlike the queued
     * withdraw path). Blocked while work runs, so a mid-flight edit cannot
     * branch off a half-landed turn.
     */
    fun editMessage(msg: ChatMsg): Boolean {
        if (msg.role != Role.User || working) return false
        if (pendingUserMsgId == msg.id) return editPendingMessage(msg.id)
        val text = retryTextOf(msg.text)
        if (text.isBlank()) return false
        draft = text
        // IMP-089/094: restore the turn's quote prefix and attachments so
        // editing an older message keeps its context and files (the old
        // code stripped both and cleared the quote).
        quoteText = com.example.shiina.core.agent.QuoteMessage.parse(msg.text).quote?.text?.takeIf { it.isNotBlank() }
        if (msg.attachments.isNotEmpty()) {
            attachments.clear()
            attachments.addAll(msg.attachments)
        }
        editingMsgId = msg.id
        return true
    }

    /**
     * IMP-165 — The stored twin of a re-sent edit: stamps the ORIGIN turn
     * only (its words and answer stay intact) with edit history, so its
     * pre-edit versions remain browsable on the turn itself. The new
     * wording rides the appended sibling turn [send] stores; nothing here
     * rewrites [Turn.userText], or position 1/2 would show edited words
     * under the old answer.
     */
    private fun stampEditedOrigin(msgId: String) {
        val id = activeId ?: return
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == msgId }
        if (idx < 0) return
        val storedAt = storedTurnIndexOf((items[idx] as ChatItem.Msg).msg)
        if (storedAt < 0) return
        val turn = store.turns(id).getOrNull(storedAt) ?: return
        if (turn.edited) return
        store.replaceTurn(id, storedAt, turn.copy(edited = true, editHistory = AltBranches.editHistoryOf(turn)))
    }

    /**
     * IMP-165 — Regenerate an assistant answer IN PLACE: re-sends the turn's
     * user words in this same conversation, appending the new answer as a
     * sibling branch under `< 1/2 >` (the old code copied the whole chat).
     * The branch-copy path stays available as "New chat · send again".
     * [model] optionally switches the model for this retry only (the
     * composer's per-chat choice is untouched); null keeps the current one.
     */
    fun regenerateMessage(msg: ChatMsg, model: String? = null): Boolean {
        if (msg.role != Role.Assistant || working) return false
        val sourceId = activeId ?: return false
        val at = storedTurnIndexOf(msg)
        if (at < 0) return false
        val source = store.find(sourceId) ?: return false
        val ask = source.turns.getOrNull(at)?.userText?.let { retryTextOf(it) }.orEmpty()
        if (ask.isBlank()) return false
        // Branch from the turn's own index so the new answer lands as its sibling.
        pendingAltOriginTurnIndex = at
        pendingAltModel = model?.takeIf { it.isNotBlank() }
        fillDraft(ask)
        send()
        return true
    }

    /**
     * IMP-188: checkpoints of interrupted runs under filesDir/run-checkpoints,
     * newest first. The chat card offers "Resume from step N" for one of
     * these; tapping it re-sends the goal with the checkpointed history
     * (the loop continues after step N instead of repeating 1..N-1). Pure
     * file listing — the resume itself goes through the normal send path.
     */
    fun availableCheckpoints(): List<com.example.shiina.core.agent.AgentCheckpoint> {
        val base = checkpointBaseDir()
        if (!base.isDirectory) return emptyList()
        return base.listFiles().orEmpty()
            .mapNotNull { dir -> com.example.shiina.core.agent.AgentCheckpointCodec.load(dir) }
            .filter { it.conversationId == activeId }
            .sortedByDescending { it.atMs }
    }

    /** IMP-188: where step checkpoints for this app live (filesDir/run-checkpoints). */
    private fun checkpointBaseDir() = java.io.File(appContext.filesDir, "run-checkpoints")

    /** IMP-188: the checkpoint the next send resumes from; consumed by startTaskRunner. */
    @Volatile private var pendingResumeCheckpoint: com.example.shiina.core.agent.AgentCheckpoint? = null

    /** IMP-188: bumped when checkpoints are dismissed/consumed so the resume card recomposes. */
    var checkpointRevision by mutableIntStateOf(0)
        private set

    /** IMP-188: how old the newest checkpoint in this conversation is (null when none). */
    fun checkpointAgeLabel(): String? =
        availableCheckpoints().firstOrNull()?.let {
            com.example.shiina.core.ChatLogic.formatClock(((System.currentTimeMillis() - it.atMs) / 1000L).toInt().coerceAtLeast(0)) + " ago"
        }

    /** IMP-188: resume [cp] by re-sending its goal; the loop seed is the stored history. */
    fun resumeCheckpoint(cp: com.example.shiina.core.agent.AgentCheckpoint): Boolean {
        if (working) return false
        if (cp.conversationId != activeId) return false
        // IMP-188: the checkpoint travels to the loop as resumeFrom, so the
        // resumed run continues after step N instead of replaying the goal
        // from scratch. Consumed exactly once: the runner/spec pair keeps it
        // only until the loop takes it, and a claimed-then-withdrawn spec
        // falls back to the direct runner with the same value.
        pendingResumeCheckpoint = cp
        fillDraft(cp.goal)
        send()
        return true
    }

    /** IMP-188: drop a checkpoint the user no longer wants (stale offer). */
    fun dismissCheckpoint(cp: com.example.shiina.core.agent.AgentCheckpoint) {
        if (pendingResumeCheckpoint?.runId == cp.runId) pendingResumeCheckpoint = null
        runCatching {
            com.example.shiina.core.agent.AgentCheckpointCodec.clear(
                com.example.shiina.core.agent.checkpointDir(checkpointBaseDir(), cp.runId),
            )
        }
        checkpointRevision++
    }

    /**
     * IMP-165 companion: the old regenerate behaviour — copy the chat from
     * before this answer into a new conversation and send its words there.
     * Kept for the "New chat · send again" menu entry.
     */
    fun branchCopyAndResend(msg: ChatMsg): Boolean {
        if (msg.role != Role.Assistant || working) return false
        val sourceId = activeId ?: return false
        val at = storedTurnIndexOf(msg)
        if (at < 0) return false
        val source = store.find(sourceId) ?: return false
        val before = source.turns.take(at)
        val ask = source.turns.getOrNull(at)?.userText?.let { retryTextOf(it) }.orEmpty()
        if (ask.isBlank()) return false
        val title = source.title.ifBlank { ChatTitles.NEW_TITLE }
        val copyTitle = if (title.endsWith(" (copy)")) title else "$title (copy)"
        val copy = store.create(title = copyTitle, atMs = before.lastOrNull()?.atMs ?: source.createdAtMs)
        for (turn in before) store.appendTurn(copy.id, turn)
        openConversation(copy.id)
        fillDraft(ask)
        send()
        return true
    }

    /**
     * IMP-165: after a (re)send completes, records the freshly appended turn
     * as a sibling of [originTurnIndex] when [originTurnIndex] >= 0, and
     * shows it. [newTurnIndex] is the index the new turn landed at.
     */
    fun recordSentAlternative(originTurnIndex: Int, newTurnIndex: Int) {
        if (originTurnIndex < 0 || newTurnIndex < 0) return
        val id = activeId ?: return
        TurnAltStore.recordAlternative(appContext, id, originTurnIndex, newTurnIndex)
        refreshAltBranches()
    }

    // --- P55 branch / re-ask (Shiina ChatBranchOps, adapted to this store) ---

    /** Index of the stored turn behind [msg] (by exact user text + time), or -1. */
    private fun storedTurnIndexOf(msg: ChatMsg): Int {
        val id = activeId ?: return -1
        val turns = store.turns(id)
        // A restored attachment turn's stored words carry the Attachment: lines
        // the bubble was stripped of, so its words match where the exact text cannot.
        return turns.indexOfLast {
            (it.userText == msg.text || com.example.shiina.core.agent.AttachmentLines.words(it.userText) == msg.text) &&
                (msg.timeMs == null || it.atMs == msg.timeMs)
        }
            .takeIf { it >= 0 } ?: turns.indexOfLast { it.outcome == msg.text && msg.role == Role.Assistant }
    }

    /**
     * "Branch from here": copies the stored turns up to and including the
     * turn behind [msg] into a new conversation, opens it and returns true.
     * Blocked while any task runs or the desk is speaking. The new row's
     * title gets the (copy) suffix; no workspace files are copied (chat
     * attachments ride no workspace path — see report).
     */
    fun branchFromMessage(msg: ChatMsg): Boolean {
        if (working) return false
        val sourceId = activeId ?: return false
        val at = storedTurnIndexOf(msg)
        if (at < 0) return false
        val source = store.find(sourceId) ?: return false
        val through = source.turns.take(at + 1)
        val title = source.title.ifBlank { ChatTitles.NEW_TITLE }
        val copyTitle = if (title.endsWith(" (copy)")) title else "$title (copy)"
        val copy = store.create(title = copyTitle, atMs = through.lastOrNull()?.atMs ?: source.createdAtMs)
        for (turn in through) store.appendTurn(copy.id, turn)
        // Open the branch (like branchRetryMessage): staying put made the
        // menu action look like it did nothing.
        openConversation(copy.id)
        return true
    }

    /**
     * "Re-ask from here": copies the turns before the user turn behind [msg]
     * into a new conversation, opens it, pre-fills its draft with that
     * turn's words (quote/attachment/screen lines stripped) and sends
     * nothing. Returns the prefilled text, or null when blocked/absent.
     */
    fun branchRetryMessage(msg: ChatMsg): String? {
        if (working || msg.role != Role.User) return null
        val sourceId = activeId ?: return null
        val at = storedTurnIndexOf(msg)
        if (at < 0) return null
        val source = store.find(sourceId) ?: return null
        val existing = source.turns.getOrNull(at) ?: return null
        val prefill = retryTextOf(existing.userText)
        if (prefill.isBlank()) return null
        val title = source.title.ifBlank { ChatTitles.NEW_TITLE }
        val copyTitle = if (title.endsWith(" (copy)")) title else "$title (copy)"
        val before = source.turns.take(at)
        val copy = store.create(title = copyTitle, atMs = before.lastOrNull()?.atMs ?: source.createdAtMs)
        for (turn in before) store.appendTurn(copy.id, turn)
        openConversation(copy.id)
        fillDraft(prefill)
        return prefill
    }

    /** The editable words of a stored user turn: quote prefix, attachment lines and screen lines stripped. */
    private fun retryTextOf(raw: String): String {
        val quoted = com.example.shiina.core.agent.QuoteMessage.parse(
            com.example.shiina.core.agent.AttachedPage.words(raw),
        )
        val attached = com.example.shiina.core.agent.AttachmentLines.parse(quoted.words)
        return com.example.shiina.core.screen.user.UserScreenMessage.parse(attached.words).words.trim()
    }

    /** P67: user screens attached to this turn's stored text, with stored-note metadata. */
    fun screensForTurn(rawUserText: String): List<MsgScreen> = parseScreenLines(rawUserText)

    /** This conversation's stored turn behind bubble [msgId] (for P67 rows), or null. */
    fun storedTurnForBubble(msg: ChatMsg): Turn? {
        val id = activeId ?: return null
        val turns = store.turns(id)
        val at = storedTurnIndexOf(msg)
        return turns.getOrNull(at)
    }

    /** Conversation-export markdown from the persisted turns (real turns only). */
    fun exportMarkdown(): String {
        val turns = store.turns(activeId)
        return buildString {
            append("# Shiina conversation\n\n")
            for (t in turns) {
                if (t.userText.isNotBlank()) append("## You\n\n").append(t.userText).append("\n\n")
                if (t.outcome.isNotBlank()) append("## Shiina\n\n").append(t.outcome).append("\n\n")
            }
        }
    }

    /**
     * Checklist #12 adapter: persisted [Turn]s → [com.example.shiina.exporting.ExportMessage]s
     * for the one-sheet export. Blank user/outcome parts are skipped (same rule as
     * [exportMarkdown]); `epochMs` is the stored `atMs` when present. Tool steps,
     * attachment/screenshot names and model stay empty — persisted turns carry none
     * of those reliably, so the builder simply omits them (never invented).
     * Redaction is the sheet's job via ExportRedactor, not done here.
     */
    fun exportMessages(): List<com.example.shiina.exporting.ExportMessage> {
        val turns = store.turns(activeId)
        val out = mutableListOf<com.example.shiina.exporting.ExportMessage>()
        for (t in turns) {
            if (t.userText.isNotBlank()) {
                out += com.example.shiina.exporting.ExportMessage(
                    role = "user", text = t.userText, epochMs = t.atMs,
                )
            }
            if (t.outcome.isNotBlank()) {
                out += com.example.shiina.exporting.ExportMessage(
                    role = "assistant", text = t.outcome, epochMs = t.atMs,
                )
            }
        }
        return out
    }

    fun send() {
        if (!canSend) return
        // IMP-187: monthly token cap — refuse new sends once this month's
        // ledger tokens reach the cap; the draft stays untouched.
        if (SettingsPrefs.getMonthlyTokenBudget(appContext) != null && runCatching {
                com.example.shiina.notifications.ProactiveTriageHooks.sharedLedger(appContext)
                    .monthlyExhausted(SettingsPrefs.getMonthlyTokenBudget(appContext))
            }.getOrDefault(false)) {
            runCatching {
                android.widget.Toast.makeText(
                    appContext,
                    "Monthly token budget reached. Raise or clear it in Settings > Models > Token usage.",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
            // IMP-165: this send consumed nothing; disarm any branch origin
            // so the next plain send never branches by accident.
            clearArmedBranchOrigin()
            return
        }
        // IMP-065: light confirmation tick. ChatState is not Compose-aware;
        // the vibrator service is enough and never throws on main-safe path.
        runCatching {
            val vib = appContext.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            vib?.vibrate(android.os.VibrationEffect.createOneShot(18L, 45))
        }
        showBranchCards(activeConversationId())
        val text = draft.trim()
        val atts = attachments.toList()
        if (text.isEmpty() && atts.isEmpty()) {
            // IMP-165: an armed regenerate origin with nothing to send
            // (e.g. draft cleared) must not survive into the next send.
            clearArmedBranchOrigin()
            return
        }
        // IMP-165: an in-place edit of a sent (not queued) bubble re-runs as
        // a NEW sibling branch; the origin turn keeps its words (stamped
        // only, see stampEditedOrigin) so `< 1/2 >` can switch back.
        val editingId = editingMsgId
        val editingOrigin = if (editingId != null && pendingUserMsgId != editingId) {
            val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == editingId }
            if (idx >= 0) storedTurnIndexOf((items[idx] as ChatItem.Msg).msg) else -1
        } else -1
        // A regenerate armed its origin before filling the draft; a plain
        // (or edited) send takes the edit origin, never an armed -1 overwrite.
        val originTurnIndex = if (editingOrigin >= 0) editingOrigin else pendingAltOriginTurnIndex
        if (editingOrigin >= 0 && editingId != null) stampEditedOrigin(editingId)
        // One attachment prep at a time (see attachmentPrepInFlight): the
        // draft/tray stay untouched, so the user can simply send again.
        if (atts.isNotEmpty() && attachmentPrepInFlight) {
            clearArmedBranchOrigin()
            return
        }
        val isAttachmentSend = atts.isNotEmpty()
        // Snapshot picker metadata on the main thread (AttachmentMeta is
        // main-confined); the background prep below reads these pairs on IO.
        val pickedSnapshot = if (isAttachmentSend) atts.map { it to AttachmentMeta.of(it) } else emptyList()
        // The bubble appears immediately, before any copy/shrink work: an
        // attachment send's bubble first carries the picked names, then its
        // attachments are swapped for the inbox copies (which draw as the
        // picture itself) when background prep lands.
        val userMsg = ChatMsg(role = Role.User, text = text, attachments = atts, timeMs = System.currentTimeMillis())
        items += ChatItem.Msg(userMsg)
        draft = ""
        attachments.clear()
        quoteText?.let { q ->
            // Quote rides the stored user text so a restart keeps it visible;
            // pendingQuote keeps it restorable when this bubble is edited (P56).
            pendingQuotePrefix = q
            pendingQuote = q
        }
        quoteText = null
        editingMsgId = null
        // persist(Turn(text, "", DeskTurn.STATUS, ...)) below. The full STATUS
        // turn with the reply is appended when the reply lands, so the history
        // holds one row per exchange plus this unanswered row if the reply
        // never arrived. The pending row's identity is kept so Edit/withdraw
        // can remove exactly this persisted turn while it is still queued —
        // only while its outcome is still empty (see withdrawPending).
        val quotedText = pendingQuotePrefix?.let { q -> "> " + q.lineSequence().joinToString("\n> ") + "\n\n" + text }
            ?: text
        pendingQuotePrefix = null
        pendingUserMsgId = userMsg.id
        pendingUserText = text
        pendingUserAtMs = userMsg.timeMs
        // Capture the owning conversation + generation now: async completions
        // persist to this id (never the then-open chat) if the user switches
        // mid-reply.
        val convId = activeConversationId()
        val generation = turnGeneration
        // IMP-165: consume the armed branch origin for this send
        // (edit/regenerate); [originTurnIndex] alone carries it from here
        // (route/completion take it as a parameter), so the next plain
        // send can never re-capture a stale origin and branch by accident.
        pendingAltOriginTurnIndex = -1
        ChatDebugRecorder.recordUser(appContext, convId, text, userMsg.timeMs ?: System.currentTimeMillis()) // CHAT-DEBUG
        if (!isAttachmentSend) {
            persist(Turn(quotedText, "", DeskTurn.STATUS, runId = null, atMs = userMsg.timeMs), convId)
            routeSentTurn(text, atts, userMsg.id, userMsg.timeMs, convId, generation, null, originTurnIndex)
            return
        }
        // Attachment send: the bubble above is already on screen. Copying and
        // shrinking the files runs on IO (never the main thread, so the UI
        // never waits on it); when prep lands, the bubble's attachments are
        // swapped for the inbox copies, the pending row is persisted with
        // its Attachment: lines exactly as the synchronous path stored
        // them, and routing continues. The prep job is deliberately not in
        // replies: switching conversations must not cancel it (its writes
        // are all addressed to the captured convId).
        attachmentPrepInFlight = true
        scope.launch {
            val prepared = runCatching {
                withContext(Dispatchers.IO) { attachmentLinesForSend(pickedSnapshot, convId) }
            }.getOrNull() ?: AttachmentSend(
                atts.map { "Attachment:${it.name}(could not copy to workspace)" },
                emptyList(),
                atts,
            )
            attachmentPrepInFlight = false
            pickedSnapshot.forEach { (att, _) -> AttachmentPicker.forget(att) }
            val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == userMsg.id }
            if (idx >= 0) {
                items[idx] = ChatItem.Msg((items[idx] as ChatItem.Msg).msg.copy(attachments = prepared.sent))
            }
            // Attachment lines are stored with the turn (AttachmentLines:
            // "stored in the conversation"), so a restored page can rebuild
            // the attachments — and draw their pictures — instead of losing
            // them at restart. The live bubble keeps the clean words.
            val storedText = if (prepared.lines.isEmpty()) quotedText
                else (listOf(quotedText).filter { it.isNotEmpty() } + prepared.lines).joinToString("\n")
            persist(Turn(storedText, "", DeskTurn.STATUS, runId = null, atMs = userMsg.timeMs), convId)
            routeSentTurn(text, atts, userMsg.id, userMsg.timeMs, convId, generation, prepared, originTurnIndex)
        }

    }

    /**
     * Routing tail of [send], shared by the synchronous text path and the
     * background attachment path (which calls this once inbox prep lands).
     * [convId]/[generation] are the values captured at send time, so a
     * conversation switch during prep cannot reroute the turn.
     */
    private fun routeSentTurn(
        text: String,
        atts: List<Attachment>,
        userMsgId: String,
        userMsgAtMs: Long?,
        convId: String,
        generation: Long,
        attachmentSend: AttachmentSend?,
        // IMP-165: the branch origin captured at send time (edit/regenerate).
        altOriginTurnIndex: Int = -1,
    ) {
        // A message sent to a waiting task is that task's answer, not a desk
        // turn; queueing it here would also double-store it when the task's
        // own turn lands. The user words are already in the store from send().
        val waiting = waitingTaskIn(convId)
        if (waiting != null && text.isNotBlank()) {
            deliverToTask(waiting, text, userMsgId, convId, generation, userMsgAtMs)
            return
        }
        // P194 guest conversations are chat-only: no desk dispatch and no
        // attachment tasks (a guest run offers no phone/sandbox tools).
        // A plain guest send runs as a direct guest turn instead of
        // enqueueDesk below; attachments are refused in the open.
        if (isGuestConversation(convId)) {
            if (atts.isNotEmpty()) {
                if (convId == activeId) {
                    items += ChatItem.Msg(
                        ChatMsg(
                            role = Role.Assistant,
                            text = "Attachments aren't read in a chat-only group turn — please send text instead.",
                            timeMs = System.currentTimeMillis(),
                        ),
                    )
                }
                refreshBusy()
                return
            }
            startGuestTurn(
                text, convId, pendingAtMs = userMsgAtMs,
                altOriginTurnIndex = altOriginTurnIndex,
                altPendingTurnIndex = if (altOriginTurnIndex >= 0) store.turns(convId).lastIndex else -1,
            )
            return
        }
        // Session agent: a worker bound to THIS conversation answers it.
        // The words are already stored as this chat's pending row; the
        // worker router turns them into start/answer/steer/queue, and
        // completion mirrors back into [convId] (see persistWorkerResult
        // callers + mirrorBoundWorkerResult) while the worker conversation
        // keeps the canonical task turn. Attachments fold into the goal
        // lines the same way direct tasks carry them.
        val boundWorker = SessionAgents.workerFor(appContext, convId)
        if (boundWorker != null && !isGuestConversation(convId) && convId != boundWorker) {
            val workerName = WorkerStore.load(appContext).firstOrNull { it.id == boundWorker }?.name
                ?: boundWorker
            val goal = if (atts.isEmpty()) text else {
                val attachmentLines = attachmentSend?.lines.orEmpty()
                val base = text.ifBlank { atts.joinToString(", ") { it.name } }
                if (attachmentLines.isEmpty()) base
                else com.example.shiina.core.agent.AttachmentLines.compose(base, attachmentLines.map { line ->
                    line.removePrefix("Attachment:").let { rest ->
                        val size = rest.substringAfterLast('(', "").removeSuffix(")")
                        rest.substringBeforeLast('(') to size
                    }
                })
            }
            if (goal.isNotBlank()) {
                when (val outcome = sendToWorker(boundWorker, goal)) {
                    WorkerSend.NoModel -> {
                        val notice = "Add a model provider first, then the worker can work.\nSettings › Model › Providers › + Add provider."
                        persistCompletion(convId, userMsgAtMs, Turn(goal, notice, DeskTurn.STATUS, runId = newDeskRunId(), atMs = userMsgAtMs), altOriginTurnIndex)
                        if (convId == activeId) {
                            items += ChatItem.Msg(ChatMsg(role = Role.Assistant, text = notice, timeMs = System.currentTimeMillis(), isError = true))
                        }
                    }
                    WorkerSend.Started, WorkerSend.Answered, WorkerSend.Steered, WorkerSend.Queued -> {
                        // The pending row in this chat is replaced by the
                        // worker's answer at finish (mirrorBoundWorkerResult);
                        // until then show the handoff so the send is never silent.
                        if (convId == activeId) {
                            val handoff = when (outcome) {
                                WorkerSend.Started -> "$workerName is on it."
                                WorkerSend.Answered -> "Sent to $workerName as its answer."
                                WorkerSend.Steered -> "Sent to $workerName while it works."
                                else -> "$workerName is busy — queued as its next job."
                            }
                            items += ChatItem.Msg(ChatMsg(role = Role.Assistant, text = handoff, timeMs = System.currentTimeMillis()))
                        }
                    }
                    WorkerSend.Blank -> Unit
                }
                refreshBusy()
                return
            }
        }
        // Attachments bypass the desk (Shiina sendFiles): straight to a task.
        // The goal carries the AttachmentLines the inbox copy produced (P68).
        if (atts.isNotEmpty()) {
            val attachmentLines = attachmentSend?.lines.orEmpty()
            val base = text.ifBlank { atts.joinToString(", ") { it.name } }
            val goal = if (attachmentLines.isEmpty()) base
                else com.example.shiina.core.agent.AttachmentLines.compose(base, attachmentLines.map { line ->
                    // attachmentLinesForSend already formatted "Attachment:path(size)"; re-split for compose().
                    line.removePrefix("Attachment:").let { rest ->
                        val size = rest.substringAfterLast('(', "").removeSuffix(")")
                        rest.substringBeforeLast('(') to size
                    }
                })
            startDirectTask(
                goal = goal, title = text.takeIf { it.isNotBlank() } ?: "Attachments",
                // The images themselves ride the run, so the model sees the picture, not just its name.
                goalImageFiles = attachmentSend?.imageFiles.orEmpty(),
                conversationId = convId,
                generation = generation,
                altOriginTurnIndex = altOriginTurnIndex,
                // IMP-165: the pending STATUS row just persisted by send()
                // is this branch's tail; the task finish merges into it.
                altPendingTurnIndex = if (altOriginTurnIndex >= 0) store.turns(convId).lastIndex else -1,
            )
            return
        }
        rememberWords(text)
        // Plain talk: the front desk answers; sends queue behind the reply
        // in flight on the turns lock (Shiina DeskChatOps.send), so they are
        // answered in send order and a dispatch is never lost to a race.
        enqueueDesk(text, convId, generation, pendingAtMs = userMsgAtMs, altOriginTurnIndex = altOriginTurnIndex)
    }

    /** Notes the user's own words in [text] for desk-tool verification (Shiina: DeskChatOps.remember). */
    private fun rememberWords(text: String) {
        val own = UserWords.saidToDesk(text)
        if (own.isNotBlank() && own !in saidWords) saidWords += own
    }

    private fun waitingTask(): TaskSession? = waitingTaskIn(activeId)

    /** The waiting task of [conversationId] (null = the open conversation), or null. */
    private fun waitingTaskIn(conversationId: String?): TaskSession? {
        val target = conversationId ?: activeId
        return tasksById.values.lastOrNull { s ->
            // A bound worker job waits in its own (worker) conversation but
            // answers this chat — routeSentTurn's bound branch owns it, and
            // deliverToTask would fall back to the desk on a refused steer.
            if (s.workerId != null && isBoundHere(s.workerId)) return@lastOrNull false
            !s.finished && s.effectiveConversation() == target && s.stateFlow.value.let {
                it is TaskState.WaitingInput || it is TaskState.WaitingConfirmation || it is TaskState.WaitingTakeover
            }
        }
    }

    /** The conversation a session writes to: its own, or the open one when it has none. */
    private fun TaskSession.effectiveConversation(): String? = conversationId ?: activeId

    private fun deliverToTask(
        session: TaskSession,
        text: String,
        userMsgId: String,
        conversationId: String? = null,
        generation: Long = turnGeneration,
        pendingAtMs: Long? = null,
        // IMP-165: a send into a waiting task never branches (its words ride
        // the running task), so the origin only matters on the desk fallback.
        altOriginTurnIndex: Int = -1,
    ) {
        // Session agent: a bound worker job never falls back to the desk —
        // its words go through the worker router (answer/steer/queue).
        if (session.workerId != null && isBoundHere(session.workerId)) {
            if (text.isNotBlank()) {
                sendToWorker(session.workerId, text)
                refreshBusy()
            }
            return
        }
        val r = session.runner ?: run { enqueueDesk(text, conversationId, generation, pendingAtMs, altOriginTurnIndex = altOriginTurnIndex); return }
        scope.launch {
            val st = session.stateFlow.value
            val receipt = if (st is TaskState.WaitingInput) {
                // The loop is asking a question: typed words are its answer.
                r.send(RunInput.Answer(text, r.activeAskId()))
            } else {
                // Otherwise an interjection: the inbox re-asks with this appended.
                r.send(RunInput.Steer(userMsgId, text))
            }
            when (receipt) {
                InputReceipt.Accepted -> { session.thinkingNow = false; refreshBusy() }
                // Loop already closed (finishing) or the question timed out:
                // the desk answers it instead.
                InputReceipt.NextTask, InputReceipt.Closed, InputReceipt.NoPendingInteraction ->
                    enqueueDesk(text, conversationId, generation, pendingAtMs, altOriginTurnIndex = altOriginTurnIndex)
            }
        }
    }

    /** The waiting task of one specific conversation (a channel thread's), open or not. */
    private fun waitingTask(conversationId: String): TaskSession? = tasksById.values.lastOrNull { s ->
        !s.finished && s.conversationId == conversationId && s.stateFlow.value.let {
            it is TaskState.WaitingInput || it is TaskState.WaitingConfirmation || it is TaskState.WaitingTakeover
        }
    }

    /** Like [tracked] but for [backgroundJobs]: conversation switches must not cancel these. */
    private fun <T : Job> trackedBg(job: T, conversationId: String): T = job.also {
        val holder = BackgroundJob(conversationId, it)
        backgroundJobs += holder
        it.invokeOnCompletion {
            backgroundJobs -= holder
            scope.launch { refreshBusy() }
        }
    }

    /**
     * A desk turn for a conversation that may not be open (channel-originated):
     * same turns-lock queue and [answerDesk] as [enqueueDesk], but never
     * skipped when the open conversation changes and never cancelled by
     * [detachConversationWork]. While its conversation is not the open one,
     * [answerDesk] paints nothing (every UI write is turnCurrent-gated) and
     * only its persisted completion lands in the owning conversation.
     */
    private fun enqueueDeskBackground(
        text: String, conversationId: String, pendingAtMs: Long? = null, remoteTaskId: String? = null,
    ) {
        val generation = turnGeneration
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val replyContext = currentCoroutineContext()
            withContext(NonCancellable) {
                turnsLock.withLock {
                    var answering = false
                    try {
                        withContext(replyContext) {
                            answering = true
                            answerDesk(text, conversationId, generation, pendingAtMs, remoteTaskId)
                        }
                    } catch (e: CancellationException) {
                        if (!answering && pendingAtMs == null) {
                            persist(Turn(text, "", DeskTurn.STATUS, runId = newDeskRunId(), atMs = System.currentTimeMillis()), conversationId)
                        }
                        throw e
                    }
                }
            }
        }
        trackedBg(job, conversationId)
        refreshBusy()
        // P6 debounced saver: every 3rd desk turn files proposals into the
        // pending inbox (never direct writes). One pass in flight at a time.
        noteSaverTurn(text, conversationId)
    }

    private val saverState = com.example.shiina.core.learn.memory.SaverState()

    private fun noteSaverTurn(text: String, conversationId: String) {
        if (isGuestConversation(conversationId)) return
        val due = saverState.noteTurn()
        if (!due && !saverState.idleDue(System.currentTimeMillis())) return
        val now = System.currentTimeMillis()
        if (!saverState.tryBegin(now)) return
        val job = scope.launch(Dispatchers.IO) {
            try {
                val resolved = resolveForSend(conversationId) ?: return@launch
                val turns = store.turns(conversationId).takeLast(12)
                val tail = turns.flatMap { t ->
                    listOfNotNull(
                        t.userText.takeIf { it.isNotBlank() }?.let { "user" to it },
                        t.outcome.takeIf { it.isNotBlank() }?.let { "assistant" to it },
                    )
                }
                if (tail.isNotEmpty()) {
                    com.example.shiina.core.learn.memory.MemorySaver(meteredModel(resolved))
                        .run(MemoryRuntime.of(appContext).storeDb(), conversationId, tail)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Saver failures never affect the conversation.
            } finally {
                saverState.end()
            }
        }
        trackedBg(job, conversationId)
    }

    /**
     * Send [rawText] into [conversationId] WITHOUT opening it (channel turns):
     * the open conversation, its draft and its in-flight desk work are all
     * left untouched. Mirrors [send]'s routing for a text-only turn: a
     * waiting task in that conversation gets the words as its answer/steer,
     * a guest conversation runs a guest turn, anything else takes a desk
     * turn; the pending row is persisted first exactly as [send] does, and
     * the user bubble is painted only when that conversation is the open
     * one. Main-thread confined, like [send]. False when the text is blank.
     */
    fun sendInBackground(rawText: String, conversationId: String): Boolean =
        sendInBackground(rawText, conversationId, remoteTaskId = null, channelPeer = null)

    /**
     * IMP-153: [sendInBackground] with the computer-dispatched task id stamped
     * on the persisted turns ([Turn.remoteTaskId]) so the remote bridge can
     * attribute this turn's desk outcome, dispatched task and generated
     * media to its Record after a chat switch. Null keeps legacy behaviour.
     * P32: [channelPeer] stamps the originating channel peer so a task
     * dispatched from this turn carries Channel provenance + the unlock
     * producer (owner-DM only); null keeps local behaviour.
     */
    fun sendInBackground(
        rawText: String, conversationId: String, remoteTaskId: String?,
        channelPeer: com.example.shiina.core.run.ChannelPeer? = null,
    ): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        if (channelPeer != null) recordChannelPeer(conversationId, channelPeer)
        showBranchCards(conversationId, appendLive = conversationId == activeId)
        val atMs = System.currentTimeMillis()
        if (conversationId == activeId) {
            items += ChatItem.Msg(ChatMsg(role = Role.User, text = text, timeMs = atMs))
        }
        persist(Turn(text, "", DeskTurn.STATUS, runId = null, atMs = atMs, remoteTaskId = remoteTaskId), conversationId)
        val waiting = waitingTask(conversationId)
        val runner = waiting?.runner
        if (waiting != null && runner != null) {
            scope.launch {
                val st = waiting.stateFlow.value
                val receipt = if (st is TaskState.WaitingInput) {
                    runner.send(RunInput.Answer(text, runner.activeAskId()))
                } else {
                    runner.send(RunInput.Steer(UUID.randomUUID().toString(), text))
                }
                when (receipt) {
                    InputReceipt.Accepted -> { waiting.thinkingNow = false; refreshBusy() }
                    InputReceipt.NextTask, InputReceipt.Closed, InputReceipt.NoPendingInteraction ->
                        enqueueDeskBackground(text, conversationId, atMs, remoteTaskId)
                }
            }
            refreshBusy()
            return true
        }
        if (isGuestConversation(conversationId)) {
            startGuestTurn(text, conversationId, atMs)
        } else {
            enqueueDeskBackground(text, conversationId, atMs, remoteTaskId)
        }
        refreshBusy()
        return true
    }

    // --- Front desk: the main chat loop (Shiina LlmBrain + DeskChatOps.answer) ---

    private val deskWords = object : DeskWords {
        override fun said(fragment: String): String? {
            currentWord?.takeIf { DeskWords.matches(it, fragment) }?.let { return it }
            return saidWords.lastOrNull { DeskWords.matches(it, fragment) }
        }

        override fun saidNow(fragment: String): String? =
            currentWord?.takeIf { DeskWords.matches(it, fragment) }
    }

    /** Desk tools -> in-memory AgentLoop tasks (Shiina's DeskTaskPort over TaskService). */
    private val deskTaskPort = object : DeskTaskPort {
        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome {
            // P194 defence in depth: a guest conversation never starts a
            // phone task from the desk — the refusal goes back to the
            // brain as a failed dispatch instead of running tools.
            if (isGuestConversation(parentConversation)) return DispatchOutcome.Failed("guest_chat_only")
            val resolved = resolveForSend(parentConversation)
                ?: return DispatchOutcome.Failed("no_model")
            val session = TaskSession(
                UUID.randomUUID().toString(), title = words.take(60), words = words,
                conversationId = parentConversation.takeIf { it.isNotBlank() } ?: activeId,
                generation = turnGeneration,
                attendance = if ((parentConversation.takeIf { it.isNotBlank() } ?: activeId) == activeId)
                    com.example.shiina.core.run.Attendance.Present
                else com.example.shiina.core.run.Attendance.Unattended,
            )
            tasksById[session.taskId] = session
            val goal = if (note.isBlank()) words else "$words\n\n${note.trim()}"
            // IMP-188: a pending resume joins only when this desk dispatch is
            // the resume send (same conversation, same goal — the desk words
            // may ride inside a quoted result or carry a note suffix, see
            // AgentCheckpoint.matchesResumeSend); any other desk dispatch is
            // a fresh task and leaves the pending checkpoint.
            val resume = pendingResumeCheckpoint?.takeIf { it.matchesResumeSend(session.conversationId, goal) }
            // IMP-188: consume the claimed resume so a later send in this
            // conversation cannot re-join the same checkpoint; a
            // non-matching dispatch leaves it pending.
            if (resume != null) pendingResumeCheckpoint = null
            startTaskRunner(session, resolved.chatModel, goal, buildPriorTurns(session.conversationId), resumeFrom = resume)
            // P58: the chat's thinking choice applied to this task only.
            consumeNextTaskEffort()
            return DispatchOutcome.Started(session.taskId)
        }

        override fun named(taskId: String, title: String) {
            val s = tasksById[taskId] ?: return
            s.title = title
            val idx = items.indexOfFirst { it is ChatItem.Task && it.card.id == s.cardId }
            if (idx >= 0) items[idx] = ChatItem.Task((items[idx] as ChatItem.Task).card.copy(title = title))
        }

        override fun state(taskId: String) = tasksById[taskId]?.stateFlow

        override fun queuePosition(taskId: String): Int? = null

        override fun steer(taskId: String, words: String): Boolean {
            val s = tasksById[taskId]?.takeIf { !it.finished } ?: return false
            val r = s.runner ?: return false
            scope.launch {
                val receipt = r.send(RunInput.Steer(UUID.randomUUID().toString(), words))
                if (receipt != InputReceipt.Accepted) enqueueDesk(words, s.conversationId, s.generation)
            }
            return true
        }

        override fun answer(taskId: String, words: String): Boolean {
            val s = tasksById[taskId]?.takeIf { !it.finished } ?: return false
            val r = s.runner ?: return false
            if (s.stateFlow.value !is TaskState.WaitingInput) return false
            scope.launch { r.send(RunInput.Answer(words, r.activeAskId())) }
            return true
        }

        override fun cancel(taskId: String): Boolean {
            val s = tasksById[taskId]?.takeIf { !it.finished } ?: return false
            s.stopRequested = true
            s.runner?.stop()
            return s.runner != null
        }
    }

    @Synchronized
    private fun ensureFrontDesk(): FrontDesk = frontDesk ?: run {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        deskScope = s
        val desk = FrontDesk(
            activeConversationId(), s, deskTaskPort, deskLedger,
            ReportPolicy({ System.currentTimeMillis() }), deskSink,
            { System.currentTimeMillis() },
        )
        desk.attach(deskSurface)
        frontDesk = desk
        desk
    }

    private val deskSurface = object : DeskSurface {
        override suspend fun deliver(report: DeskReport): Boolean = deliverReport(report)
    }

    /** No surface attached: persist the report row (Shiina's DeskNotifier fallback, minus the notification). */
    private val deskSink = object : DeskSink {
        override suspend fun record(conversationId: String, report: DeskReport) {
            val text = when (val e = report.event) {
                is DeskEvent.Succeeded -> e.answer
                is DeskEvent.Failed -> e.reason
                is DeskEvent.Cancelled -> e.note
                else -> null
            } ?: return
            if (text.isBlank()) return
            val systemType = when (report.event) {
                is DeskEvent.Succeeded -> "succeeded"
                is DeskEvent.Failed -> "failed"
                is DeskEvent.Cancelled -> "cancelled"
                else -> null
            }
            persist(
                Turn("", text, DeskTurn.REPORT_STATUS, runId = newDeskRunId(),
                    atMs = System.currentTimeMillis(), deskTasks = listOf(report.event.taskId),
                    outcomeSystemType = systemType),
                conversationId,
            )
        }
    }

    /**
     * Shiina's DeskRegistry.executor: one executor per words-check AND per
     * conversation, sharing ledger+port and tracking dispatches. The
     * conversation matters: it is the parentConversation a dispatched task
     * is created in, so a background channel turn must pass its own
     * conversation here rather than inheriting the open one's.
     */
    private fun executor(check: DeskWords, conversationId: String = activeConversationId()): DeskToolExecutor {
        val report = check === DeskWords.None
        val cache = if (report) reportExecutors else userExecutors
        synchronized(this) { cache[conversationId]?.let { return it } }
        val made = DeskToolExecutor(
            deskTaskPort, deskLedger, check, { System.currentTimeMillis() }, conversationId,
            onDispatched = { entry -> ensureFrontDesk().track(entry.taskId, entry.title) },
            onRemember = { detail ->
                // P3 talker gate (user turns only; report turns never save).
                if (report) null
                else askMemorySave(detail)?.let {
                    when (it) {
                        SaveDecision.Session -> "Save to this session"
                        SaveDecision.Global -> "Save globally"
                        SaveDecision.Deny -> "Deny"
                        SaveDecision.Parked -> "parked"
                    }
                }
            },
            // Single-writer fix: the talker persists directly after the tap.
            // Returns the stored record (or existing duplicate) so the desk
            // tool only reports saved_* after a real DB commit.
            // IMP-023: the lambdas are non-suspend, so the DB open/write runs
            // inline; runInterruptible(IO) (same idiom as recallMemory below)
            // keeps a first-open block off whatever thread invokes them.
            rememberWriter = { scope, detail, quote ->
                if (report) null else kotlinx.coroutines.runBlocking {
                    runInterruptible(Dispatchers.IO) {
                        runCatching {
                            val db = MemoryRuntime.of(appContext).storeDb()
                            val subject = "user"
                            val predicate = "preference"
                            val obj = detail.trim().take(240)
                            val scopes = listOf(
                                com.example.shiina.core.learn.memory.RecordScope.Global,
                                com.example.shiina.core.learn.memory.RecordScope.Session(conversationId),
                            )
                            // Already stored (talker/worker/saver/manual)? Return it —
                            // never a second row, never a second prompt.
                            db.findDuplicate(scopes, subject, predicate, obj)
                                ?.let { existing ->
                                    db.readRecord(existing.scope, existing.id)
                                        ?: com.example.shiina.core.learn.memory.MemoryRecord(
                                            id = existing.id, subject = existing.subject,
                                            predicate = existing.predicate, obj = existing.obj,
                                        )
                                }
                                ?: db.put(
                                    scope,
                                    com.example.shiina.core.learn.memory.MemoryRecord(
                                        id = "", subject = subject, predicate = predicate, obj = obj,
                                        category = "user_profile", sourceType = "user_said",
                                        quote = quote.trim(), conversationId = conversationId,
                                        body = detail.trim(),
                                    ),
                                )
                        }.also { result ->
                            result.exceptionOrNull()?.let {
                                DiagLog.warn("ShiinaMemory", "talker remember write failed", it)
                            }
                        }.getOrNull()
                    }
                }
            },
            onRememberDeny = { detail, _ ->
                if (!report) kotlinx.coroutines.runBlocking {
                    runInterruptible(Dispatchers.IO) {
                        runCatching {
                            MemoryRuntime.of(appContext).storeDb().deny(
                                com.example.shiina.core.learn.memory.RecordScope.Session(conversationId),
                                "user", "preference", detail.trim().take(240),
                            )
                        }
                    }
                }
            },
            // 15s timeout (no tap): save as ACTIVE memory in this
            // conversation's scope, tagged auto-parked. It recalls like
            // any active memory and is listed in Memory → Auto-saved,
            // where the user can move it to Global/Session, keep it
            // (untag), or deny it. IMP-103: gated by the Memory page's
            // auto-save switch — when OFF the timeout denies instead of
            // parking (read fresh each time, so a flip applies at once).
            rememberPark = { detail, quote ->
                if (report) null else kotlinx.coroutines.runBlocking {
                    runInterruptible(Dispatchers.IO) {
                        runCatching {
                            if (!com.example.shiina.memory.MemoryAutoSavePrefs.enabled(appContext)) {
                                return@runCatching null
                            }
                            val db = MemoryRuntime.of(appContext).storeDb()
                            val obj = detail.trim().take(240)
                            val scopes = listOf(
                                com.example.shiina.core.learn.memory.RecordScope.Global,
                                com.example.shiina.core.learn.memory.RecordScope.Session(conversationId),
                            )
                            // Denied or secret-shaped: never park (explicit deny wins).
                            if (db.isDeniedAny(scopes, "user", "preference", obj)) return@runCatching null
                            if (com.example.shiina.core.learn.memory.SecretScan.isSecret(detail) ||
                                com.example.shiina.core.learn.memory.SecretScan.isSecret(quote)
                            ) return@runCatching null
                            // Already stored or already parked? Return the existing
                            // row/value — never a second pending copy.
                            db.findDuplicate(scopes, "user", "preference", obj)
                                ?.let { existing ->
                                    db.readRecord(existing.scope, existing.id)
                                        ?: com.example.shiina.core.learn.memory.MemoryRecord(
                                            id = existing.id, subject = existing.subject,
                                            predicate = existing.predicate, obj = existing.obj,
                                        )
                                }
                                ?: db.put(
                                    com.example.shiina.core.learn.memory.RecordScope.Session(conversationId),
                                    com.example.shiina.core.learn.memory.MemoryRecord(
                                        id = java.util.UUID.randomUUID().toString(),
                                        subject = "user", predicate = "preference", obj = obj,
                                        category = "user_profile", sourceType = "auto_parked",
                                        quote = quote.trim(), conversationId = conversationId,
                                        body = detail.trim(), pending = false,
                                        tags = listOf("auto-parked"),
                                    ),
                                )
                        }.also { result ->
                            result.exceptionOrNull()?.let {
                                DiagLog.warn("ShiinaMemory", "talker remember park failed", it)
                            }
                        }.getOrNull()
                    }
                }
            },
        )
        return synchronized(this) { cache[conversationId] ?: made.also { cache[conversationId] = it } }
    }

    /** A fresh brain per turn (Shiina deps.brain), persona re-read from settings each time. */
    private fun makeBrain(resolved: ProviderModelFactory.Resolved, conversationId: String? = null): LlmBrain {
        val prefs = SettingsPrefs.load(appContext)
        // The core nickname default is Shiina's (verbatim copy); Shiina's desk speaks as Shiina.
        val assistant = PersonaPrompt.nickname(prefs.personaName.takeIf { it.isNotBlank() && it != "Default" })
            .takeIf { it != PersonaPrompt.DEFAULT_NICKNAME } ?: "Shiina"
        val persona = DeskPersona(
            assistant = assistant,
            layer = if (prefs.personaText.isBlank()) null
            else PersonaPrompt.layer(prefs.personaName, prefs.personaText, assistant = assistant),
        )
        return LlmBrain(
            com.example.shiina.core.agent.RetryingChatModel(listOf(meteredModel(resolved))),
            DeskPrompt.user(false, persona, DeskToolIndex.text),
            DeskTools.specs(DeskToolSet.User).map(LlmBrain::toolSpec),
            background = deskBackground(
                tasks = { ensureFrontDesk().active.value },
                memory = { text -> recallMemory(text, conversationId) },
            ),
            log = { DiagLog.warn("ShiinaDesk", it) },
            judge = resolved.chatModel,
        )
    }

    /** Shiina DeskChatOps.prepare: re-read the stored turns, note the user's words, seed the fresh brain. */
    private fun prepare(brain: DeskBrain, conversationId: String? = activeId) {
        // IMP-165: seed only the SHOWN alternative of each branched turn, so
        // the model never reads a hidden sibling (or both versions of an
        // edited ask) as context. The open chat reads its loaded maps; a
        // background conversation reads the persisted index directly.
        val prior = store.turns(conversationId)
        val shown = if (conversationId == activeId && conversationId != null) {
            AltBranches.shownTurns(prior, altBranches, altSelections)
        } else if (conversationId != null) {
            AltBranches.shownTurns(prior, TurnAltStore.alternatives(appContext, conversationId), TurnAltStore.selections(appContext, conversationId))
        } else prior
        for (w in shown.map { UserWords.saidToDesk(it.userText) }.filter { it.isNotBlank() }) {
            if (w !in saidWords) saidWords += w
        }
        brain.seed(shown)
    }

    /**
     * P3 talker gate: suspends until the user taps a pending-save card
     * choice (or the turn is cancelled). [detail] is shown on the card.
     * After [MEMORY_SAVE_CHOICE_TIMEOUT_MS] with no tap the fact is
     * **parked** ([SaveDecision.Parked]) for Auto-saved later — never
     * silently dropped and never treated as an explicit deny.
     */
    suspend fun askMemorySave(detail: String): SaveDecision? {
        val id = UUID.randomUUID().toString()
        val deferred = kotlinx.coroutines.CompletableDeferred<SaveDecision>()
        pendingSaves[id] = deferred
        val idx = items.size
        items += ChatItem.PendingSave(id, detail)
        return try {
            kotlinx.coroutines.withTimeoutOrNull(MEMORY_SAVE_CHOICE_TIMEOUT_MS) { deferred.await() }
                ?: SaveDecision.Parked
        } catch (e: kotlinx.coroutines.CancellationException) {
            pendingSaves.remove(id)
            val i = items.indexOfFirst { it is ChatItem.PendingSave && it.id == id }
            if (i >= 0) items.removeAt(i)
            throw e
        } finally {
            pendingSaves.remove(id)
            val i = items.indexOfFirst { it is ChatItem.PendingSave && it.id == id }
            if (i >= 0) {
                val p = (items[i] as ChatItem.PendingSave)
                items[i] = p.copy(decided = if (p.decided != null) p.decided else "No answer — parked in Auto-saved later")
            }
        }
    }

    /** Card tap: complete the waiting save with the tapped choice. */
    fun resolvePendingSave(id: String, choice: String) {
        val decision = when (choice) {
            "Save globally" -> SaveDecision.Global
            "Deny" -> SaveDecision.Deny
            else -> SaveDecision.Session
        }
        val i = items.indexOfFirst { it is ChatItem.PendingSave && it.id == id }
        if (i >= 0) {
            val p = (items[i] as ChatItem.PendingSave)
            // Honest card text: the write happens after this tap returns to
            // the executor; don't claim "Saved" until the DB commit lands.
            items[i] = p.copy(
                decided = when (decision) {
                    SaveDecision.Session -> "Saving to this session…"
                    SaveDecision.Global -> "Saving globally…"
                    SaveDecision.Deny -> "Denied — nothing saved"
                    SaveDecision.Parked -> "Parked in Auto-saved later"
                },
            )
        }
        pendingSaves.remove(id)?.complete(decision)
    }

    // --- Cross-workspace branch gate: owner notification cards ---

    private fun ownWireFor(conversationId: String): String {
        val pid = runCatching { ProjectStore.of(appContext).projectOf(conversationId) }.getOrNull()
        return if (pid != null) "p:$pid" else conversationId
    }

    /** Persisted marker turns are the durable record of a branch notice. */
    private fun branchCardsFrom(prior: List<Turn>): List<ChatItem.PendingBranch> =
        prior.filter { it.status == DeskTurn.BRANCH_STATUS && it.stdId() != null }
            .mapNotNull { t -> parseBranchMarker(t) }

    private fun Turn.stdId(): String? = runId?.takeIf { it.startsWith(DeskTurn.BRANCH_PREFIX) }?.removePrefix(DeskTurn.BRANCH_PREFIX)?.takeIf { it.isNotBlank() }

    private fun parseBranchMarker(t: Turn): ChatItem.PendingBranch? {
        val parts = t.userText.split("|")
        if (parts.size < 7) return null
        val id = t.stdId() ?: return null
        return ChatItem.PendingBranch(
            id = id,
            visitorConv = parts[0],
            targetWire = parts[1],
            visitorTitle = parts[2],
            added = parts[3].toIntOrNull() ?: 0,
            modified = parts[4].toIntOrNull() ?: 0,
            deleted = parts[5].toIntOrNull() ?: 0,
            conflicts = parts[6].toIntOrNull() ?: 0,
            decided = t.outcome.takeIf { it.isNotBlank() },
        )
    }

    /** Discover branches ahead of this conversation's workspace (owner + same-project peers). */
    private fun gatherBranchCards(conversationId: String): List<ChatItem.PendingBranch> {
        val wire = ownWireFor(conversationId)
        val decided = store.turns(conversationId)
            .filter { it.status == DeskTurn.BRANCH_STATUS }
            .mapNotNull { it.stdId() }.toSet()
        val cards = mutableListOf<ChatItem.PendingBranch>()
        for (visitor in BranchStore.branchesAhead(appContext, wire)) {
            val dir = BranchStore.branchDir(appContext, wire, visitor).takeIf { it.isDirectory } ?: continue
            val diff = BranchStore.diffBranch(dir) ?: continue
            if (diff.isEmpty) continue
            val title = runCatching { store.find(visitor)?.title }.getOrNull()?.takeIf { it.isNotBlank() } ?: visitor.take(8)
            val id = "$visitor:${diff.added.size}:${diff.modified.size}:${diff.deleted.size}:${diff.conflicts.size}"
            if (id in decided) continue
            cards += ChatItem.PendingBranch(
                id = id, targetWire = wire, visitorConv = visitor, visitorTitle = title,
                added = diff.added.size, modified = diff.modified.size, deleted = diff.deleted.size,
                conflicts = diff.conflicts.size,
            )
        }
        return cards
    }

    private fun markerTurn(c: ChatItem.PendingBranch, action: String?): Turn {
        val user = listOf(c.visitorConv, c.targetWire, c.visitorTitle, c.added, c.modified, c.deleted, c.conflicts).joinToString("|")
        return Turn(user, action ?: "", DeskTurn.BRANCH_STATUS, runId = DeskTurn.BRANCH_PREFIX + c.id, atMs = System.currentTimeMillis())
    }

    private fun showBranchCards(conversationId: String, appendLive: Boolean = true) {
        // Open/restore paints persisted cards in renderTurns(); gathering again
        // here would duplicate them (and re-persist a fresh seen marker).
        // Sends (appendLive on the open chat) still announce new branches.
        if (appendLive && conversationId == activeId && items.any { it is ChatItem.PendingBranch }) {
            // A card is already on screen: only announce if a NEW counts
            // snapshot appeared since it was painted (gather filters decided).
            val fresh = gatherBranchCards(conversationId)
            if (fresh.isEmpty()) return
        }
        val cards = gatherBranchCards(conversationId)
        if (cards.isEmpty()) return
        // Mark as seen so later sends/views do not re-announce the same counts.
        cards.forEach { c -> persist(markerTurn(c, null), conversationId) }
        if (appendLive && conversationId == activeId) items.addAll(cards)
    }

    /** Review (hold/move to top) / Merge / Discard for one owner branch card. */
    fun resolvePendingBranch(id: String, action: String) {
        val idx = items.indexOfFirst { it is ChatItem.PendingBranch && it.id == id }
        val card = (items.getOrNull(idx) as? ChatItem.PendingBranch) ?: return
        val convId = activeId ?: return
        fun settle(text: String) {
            val i = items.indexOfFirst { it is ChatItem.PendingBranch && it.id == id }
            if (i >= 0) items[i] = (items[i] as ChatItem.PendingBranch).copy(decided = text)
            persist(markerTurn(card, text), convId)
        }
        when (action) {
            "Review" -> {
                items.removeAt(idx)
                items.add(0, card)
                persist(markerTurn(card, "Reviewing"), convId)
            }
            "Merge" -> {
                settle("Merging…")
                scope.launch(Dispatchers.IO) {
                    val wire = ownWireFor(convId)
                    val out = runCatching {
                        BranchStore.mergeBranch(appContext, wire, SandboxWorkspaceDirs.dirFor(appContext, wire), card.visitorConv)
                    }.getOrNull()
                    val text = if (out == null) "Merge failed — branch kept"
                        else if (out.conflicts.isNotEmpty()) "Merged with ${out.conflicts.size} conflict(s) — kept for review"
                        else "Merged ${out.changedCount} file(s)"
                    withContext(Dispatchers.Main) { settle(text) }
                }
            }
            "Discard" -> {
                settle("Discarding…")
                scope.launch(Dispatchers.IO) {
                    runCatching { BranchStore.discardBranch(appContext, ownWireFor(convId), card.visitorConv) }
                    withContext(Dispatchers.Main) { settle("Discarded") }
                }
            }
            else -> settle(action)
        }
    }


    private fun upsertStreamBubble(bubble: StreamBubble, text: String) {
        if (bubble.done || !turnCurrent(bubble.conversationId, bubble.generation)) return
        val id = bubble.id
        val idx = if (id != null) items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id } else -1
        if (idx >= 0) {
            val m = (items[idx] as ChatItem.Msg).msg
            items[idx] = ChatItem.Msg(m.copy(text = text, toolChip = m.toolChip ?: bubble.chip, isError = m.isError || bubble.isError))
        } else {
            val m = ChatMsg(role = Role.Assistant, text = text, toolChip = bubble.chip, timeMs = System.currentTimeMillis(), isError = bubble.isError)
            bubble.id = m.id
            items += ChatItem.Msg(m)
        }
    }

    private fun finalizeStreamBubble(bubble: StreamBubble, reply: StringBuilder) {
        bubble.done = true
        if (!turnCurrent(bubble.conversationId, bubble.generation)) return
        deskStreaming = false
        val id = bubble.id ?: return
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
        if (idx < 0) return
        if (reply.isBlank()) items.removeAt(idx)
        else {
            val m = (items[idx] as ChatItem.Msg).msg
            items[idx] = ChatItem.Msg(m.copy(text = reply.toString(), toolChip = m.toolChip ?: bubble.chip, isError = m.isError || bubble.isError))
            speakReply(reply.toString())
        }
    }

    private fun removeStreamBubble(bubble: StreamBubble) {
        bubble.done = true
        if (!turnCurrent(bubble.conversationId, bubble.generation)) { bubble.id = null; return }
        deskStreaming = false
        val id = bubble.id ?: return
        bubble.id = null
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
        if (idx >= 0) items.removeAt(idx)
    }

    /** Shiina DeskChatOps.context/answer's toolLabel: the small line on the exchange after a desk tool. */
    private fun toolChip(name: String, taskId: String?): String? {
        val title = taskId?.let { tasksById[it]?.title }.orEmpty()
        return when (name) {
            DeskTools.ADD -> "Added to $title"
            DeskTools.ANSWER -> "Answered $title"
            DeskTools.CANCEL -> "Cancelled $title"
            else -> null
        }
    }

    private fun replyContext(
        bubble: StreamBubble,
        reply: StringBuilder,
        tasks: MutableList<String>,
        exec: DeskToolExecutor,
    ) = object : ReplyContext {
        override suspend fun say(delta: String) {
            reply.append(delta)
            if (!turnCurrent(bubble.conversationId, bubble.generation)) return
            deskStreaming = true
            upsertStreamBubble(bubble, reply.toString())
            refreshBusy()
        }

        override suspend fun callTool(name: String, arguments: JsonObject): JsonObject? {
            val result = exec.execute(name, arguments)
            val status = (result["status"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            val taskId = (result["task_id"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            if (name == DeskTools.DISPATCH && taskId != null && (status == "started" || status == "queued")) {
                tasks += taskId
            } else if (name != DeskTools.DISPATCH && status == "ok") {
                toolChip(name, taskId)?.let { label ->
                    bubble.chip = label
                    bubble.id?.let { id ->
                        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
                        if (idx >= 0) items[idx] = ChatItem.Msg((items[idx] as ChatItem.Msg).msg.copy(toolChip = label))
                    }
                }
            }
            return result
        }

        // CHAT-DEBUG: one transcript line per desk round (raw parts incl. thinking).
        override fun onReplyRound(parts: List<Part>, phase: String, round: Int) {
            ChatDebugRecorder.recordDeskRound(
                appContext,
                bubble.conversationId ?: activeId ?: "shiina-chat",
                round,
                phase,
                parts,
            )
        }
    }


    /**
     * P4 talker recall: scoped L0 identity + L1 essential story (global +
     * this conversation's session), fenced and capped by the layer builders.
     * Blank user text still gets L0/L1 (identity must always ride); small-talk
     * suppression in DeskBackground only affects the task board, not this.
     * Null when nothing found or reading takes >3s.
     */
    private suspend fun recallMemory(text: String, conversationId: String? = null): String? = withTimeoutOrNull(3_000L) {
        runInterruptible(Dispatchers.IO) {
            val db = runCatching { MemoryRuntime.of(appContext).storeDb() }.getOrNull() ?: return@runInterruptible null
            val scopes = listOfNotNull(
                com.example.shiina.core.learn.memory.RecordScope.Global,
                conversationId?.let { com.example.shiina.core.learn.memory.RecordScope.Session(it) },
            )
            val records = scopes.flatMap { db.forScope(it) }
            val l0 = com.example.shiina.core.learn.memory.MemoryContextLayers.layer0(db.identityBody())
            val (l1, _) = com.example.shiina.core.learn.memory.MemoryContextLayers.layer1WithIds(records)
            listOfNotNull(l0.takeIf { !db.identityBody().isBlank() }, l1.takeIf { records.isNotEmpty() })
                .joinToString("\n\n").takeIf { it.isNotBlank() }
        }
    }

    /** Run events of a finished/running task, snapshot consumer for the "How it went" page (A17). */
    fun runEvents(taskId: String): List<RunEvent> = tasksById[taskId]?.events?.toList().orEmpty()

    fun runState(taskId: String): TaskState? = tasksById[taskId]?.stateFlow?.value

    /** Live run events as a StateFlow for the progress bar / run detail (A17). */
    fun runEventsFlow(taskId: String): StateFlow<List<RunEvent>> =
        tasksById[taskId]?.eventsFlow ?: MutableStateFlow(emptyList())

    /** Live task state as a StateFlow for the progress bar / run detail (A17). */
    fun runStateFlow(taskId: String): StateFlow<TaskState> =
        tasksById[taskId]?.stateFlow ?: MutableStateFlow<TaskState>(TaskState.Idle)

    /**
     * P61: the live run's manual-control handle (ChatLoopRunner.manualControl,
     * assigned per run and shared with the dispatcher + children). Null when
     * no runner is live for [taskId] yet — callers must not invent a handle;
     * the takeover UI falls back to the honest steer/stop path then.
     */
    fun manualControlFor(taskId: String): ManualControl? =
        tasksById[taskId]?.runner?.manualControl

    /** P61: the currently running task's manual-control handle, or null. */
    fun runningManualControl(): ManualControl? = runningTask()?.runner?.manualControl

    /** P62: the runner-minted run id behind [taskId]'s sources, for persisted-frame resolution. */
    fun runIdFor(taskId: String): String? = tasksById[taskId]?.runId

    /** P203: persisted run id for [taskId] (ChatRunExportSource seam), or null before the runner mints one. */
    fun runIdForTask(taskId: String): String? = tasksById[taskId]?.runId

    /**
     * IMP-084: runner id for a (possibly restored) card id: live session
     * first, else the restored card's stamped [TaskCard.runId], else the
     * newest persisted record for this conversation whose events exist.
     */
    fun runnerRunIdForTask(taskId: String): String? {
        tasksById[taskId]?.runId?.let { return it }
        val card = items.filterIsInstance<ChatItem.Task>().firstOrNull { it.card.id == taskId }?.card
        card?.runId?.takeIf { it.isNotBlank() }?.let { return it }
        // Read-only: never activeConversationId() (it creates a conversation).
        val convId = activeId ?: conversationId ?: return null
        return runCatching {
            com.example.shiina.runrecords.RunRecordStore.load(appContext)
                .filter { it.conversationId == convId }
                .sortedByDescending { it.startedAtMs }
                .firstOrNull {
                    com.example.shiina.runrecords.RunEventsStore.eventsFile(appContext, it.id)?.isFile == true
                }?.id
        }.getOrNull()
    }

    /** IMP-084: session task id behind a persisted runner [runId] (notification deep link), or null. */
    fun taskIdForRunId(runId: String): String? =
        tasksById.values.firstOrNull { it.runId == runId }?.taskId

    /** Tasks of this conversation (this process's live sessions), for DeskTasksSheet. */
    fun tasksInChat(): List<TaskCard> =
        items.filterIsInstance<ChatItem.Task>().map { item ->
            val s = tasksById[item.card.id]
            if (s != null && !s.finished) item.card.copy(elapsedSeconds = elapsed) else item.card
        }

    /** The running task's card, for the composer DeskPill; null when none is running. */
    fun runningTaskCard(): TaskCard? {
        val s = runningTask() ?: return null
        return items.filterIsInstance<ChatItem.Task>().firstOrNull { it.card.id == s.cardId }?.card
            ?.copy(elapsedSeconds = elapsed)
    }

    /**
     * IMP-169: one queued item for the Queue sheet. [kind] is the lane in
     * plain words ("Capacity", "Next task", "Steer", "Worker job").
     * [lane] is the reorder scope the up/down/promote actions move within.
     * [position]/[laneSize] are the 1-based place inside that lane (for
     * capacity runs, the place in the capacity queue; for follow-ups and
     * worker jobs, the place in their conversation). Worker jobs carry
     * [workerId] + durable follow-up [id]; capacity-queued runs carry
     * their registry [runKey]; RAM-held steers carry their steer [id].
     */
    data class QueueEntry(
        val id: String,
        val conversationId: String,
        val title: String,
        val detail: String,
        val kind: String,
        val workerId: String? = null,
        val runKey: String? = null,
        val claimed: Boolean = false,
        val lane: String = "",
        val position: Int = 0,
        val laneSize: Int = 0,
        val paused: Boolean = false,
    )

    /**
     * IMP-169: every queued run across chats, in queue order, grouped by
     * the lane its actions move within: the TaskService capacity queue
     * first (the runs themselves), then pending durable follow-ups per
     * conversation (channel/scheduled provenance shows in [detail]),
     * then RAM-held steers for the open chat, then worker next jobs
     * (durable then RAM) per worker. [QueueEntry.position]/[QueueEntry.laneSize]
     * give the 1-based priority inside the lane. Claimed items are already
     * starting — shown last in their lane with [QueueEntry.claimed] so the
     * sheet never offers actions the core would refuse.
     */
    fun queueEntries(): List<QueueEntry> {
        val out = mutableListOf<QueueEntry>()
        // Lane 1: capacity-queued runs (global order, not per-chat).
        val capacity = TaskService.liveSnapshot()?.runs?.filter { it.queued }.orEmpty()
        capacity.forEachIndexed { index, run ->
            out += QueueEntry(
                id = run.runKey,
                conversationId = run.conversationId,
                title = run.goal.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Task" },
                detail = run.phase,
                kind = "Capacity",
                runKey = run.runKey,
                lane = "capacity",
                position = index + 1,
                laneSize = capacity.size,
                paused = run.paused,
            )
        }
        // Lane 2: durable follow-ups queued behind a live run (per-chat FIFO).
        // The TaskCenter's queue is the one queue (FollowUpHostGlue owns the
        // instance TaskService hands to the center); worker-owned items live
        // in this state's own worker queue file and are appended below.
        val followUps = TaskService.liveGlue?.queue ?: TaskService.liveCenter?.followUps
        // IMP-169: a follow-up whose run is already registered (capacity-
        // queued in lane 1, or running) keeps its ledger item until
        // markRunning removes it — list it once, in lane 1, not twice.
        // Same started-set takeReady() claims against.
        val startedFollowUpIds = TaskService.liveCenter?.store?.all()
            ?.mapNotNull { it.followUpId }?.toSet().orEmpty()
        val followItems = followUps?.changes?.value.orEmpty()
            .filter { !it.workerOwned && it.id !in startedFollowUpIds }
        followItems.groupBy { it.conversationId }.values.forEach { laneItems ->
            val ordered = laneItems.sortedBy { it.claimed }
            ordered.forEachIndexed { index, item ->
                out += QueueEntry(
                    id = item.id,
                    conversationId = item.conversationId,
                    title = item.text.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Task" },
                    detail = followDetail(item),
                    kind = "Next task",
                    claimed = item.claimed,
                    lane = "follow:${item.conversationId}",
                    position = index + 1,
                    laneSize = ordered.size,
                    paused = item.paused,
                )
            }
        }
        // Lane 3: steers held in memory for the next run (open chat only;
        // flushQueuedSteers persists them to lane 2 once a run or the
        // service queue is live, and the composer's steer rows own cancel).
        val steerConv = activeId ?: "shiina-chat"
        queuedSteers.forEachIndexed { index, steer ->
            out += QueueEntry(
                id = steer.id,
                conversationId = steerConv,
                title = steer.text.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Steer" },
                detail = steer.text,
                kind = "Steer",
                lane = "steer:$steerConv",
                position = index + 1,
                laneSize = queuedSteers.size,
            )
        }
        // Lane 4: worker next jobs, durable then RAM, per worker.
        workerQueue().changes.value.groupBy { it.conversationId }.values.forEach { laneItems ->
            val ordered = laneItems.sortedBy { it.claimed }
            ordered.forEachIndexed { index, item ->
                out += QueueEntry(
                    id = item.id,
                    conversationId = item.conversationId,
                    title = item.text.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Task" },
                    detail = item.text,
                    kind = "Worker job",
                    workerId = item.conversationId,
                    claimed = item.claimed,
                    lane = "worker:${item.conversationId}",
                    position = index + 1,
                    laneSize = ordered.size,
                    paused = item.paused,
                )
            }
        }
        // RAM worker jobs (persist-failed fallback) keep their order after
        // the durable ones for that worker, in the same lane numbering.
        workerQueuedRam.forEach { (workerId, jobs) ->
            // IMP-169 (verify): count every durable job for this worker, claimed
            // included — lane 4 numbers claimed jobs last in the same lane,
            // so pendingFor (unclaimed only) understated RAM positions/
            // laneSize and collided with the claimed job's position.
            val durableCount = workerQueue().changes.value.count { it.conversationId == workerId }
            jobs.forEachIndexed { index, text ->
                out += QueueEntry(
                    id = "ram:$workerId:$index",
                    conversationId = workerId,
                    title = text.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Task" },
                    detail = text,
                    kind = "Worker job",
                    workerId = workerId,
                    lane = "worker:$workerId",
                    position = durableCount + index + 1,
                    laneSize = durableCount + jobs.size,
                )
            }
        }
        return out
    }

    /** Plain-words source for one durable follow-up row (channel, scheduled trigger, or steer fallback). */
    private fun followDetail(item: com.example.shiina.core.run.QueuedFollowUp): String = when {
        item.channelPeer != null -> "Channel · ${item.text}"
        item.provenance.origin.name == "Trigger" -> "Scheduled · ${item.text}"
        item.source.name == "Fallback" -> "Steer for next task · ${item.text}"
        else -> item.text
    }

    /** IMP-169: cancel one queued entry by lane (capacity run, follow-up, steer held in RAM, or worker job). */
    fun cancelQueuedEntry(entry: QueueEntry): Boolean {
        val runKey = entry.runKey
        if (runKey != null) {
            return TaskService.cancel(appContext.applicationContext, runKey)
        }
        val workerId = entry.workerId
        if (workerId != null) {
            // Index spans durable-then-RAM, same as cancelQueuedWorkerJob.
            val durable = workerQueue().pendingFor(workerId)
            val durableIndex = durable.indexOfFirst { it.id == entry.id }
            if (durableIndex >= 0) {
                cancelQueuedWorkerJob(workerId, durableIndex)
                return true
            }
            if (entry.id.startsWith("ram:")) {
                val ramIndex = entry.id.substringAfterLast(':').toIntOrNull() ?: return false
                cancelQueuedWorkerJob(workerId, durable.size + ramIndex)
                return true
            }
            return false
        }
        if (entry.lane.startsWith("steer:")) {
            val before = queuedSteers.size
            cancelSteer(entry.id)
            return queuedSteers.size < before
        }
        val glue = TaskService.liveGlue
        val cancelled = glue?.cancel(entry.id)
        return if (cancelled != null) true else TaskService.liveCenter?.cancelFollowUp(entry.id) ?: false
    }

    /** IMP-169: move one queued entry one step inside its lane (delta -1 = earlier). */
    fun moveQueuedEntry(entry: QueueEntry, delta: Int): Boolean {
        val runKey = entry.runKey
        if (runKey != null) {
            return TaskService.moveQueued(appContext.applicationContext, runKey, delta)
        }
        val workerId = entry.workerId
        if (workerId != null) {
            if (entry.id.startsWith("ram:")) {
                val ram = workerQueuedRam[workerId] ?: return false
                val ramIndex = entry.id.substringAfterLast(':').toIntOrNull() ?: return false
                val target = ramIndex + delta
                if (ramIndex !in ram.indices || target !in ram.indices) return false
                val item = ram.removeAt(ramIndex)
                ram.add(target, item)
                bumpWorkerRevision()
                return true
            }
            val moved = workerQueue().move(entry.id, delta)
            if (moved) bumpWorkerRevision()
            return moved
        }
        if (entry.lane.startsWith("steer:")) return moveQueuedSteer(entry.id, delta)
        val queue = TaskService.liveGlue?.queue ?: TaskService.liveCenter?.followUps ?: return false
        return queue.move(entry.id, delta)
    }

    /** Move one RAM-held steer inside the open chat's steer order (delta -1 = earlier). */
    private fun moveQueuedSteer(id: String, delta: Int): Boolean {
        if (delta == 0) return false
        val index = queuedSteers.indexOfFirst { it.id == id }
        val target = index + delta
        if (index < 0 || target !in queuedSteers.indices) return false
        val steer = queuedSteers.removeAt(index)
        queuedSteers.add(target, steer)
        return true
    }

    /** IMP-169: promote one queued entry to the head of its lane. */
    fun promoteQueuedEntry(entry: QueueEntry): Boolean {
        val runKey = entry.runKey
        if (runKey != null) {
            return TaskService.promoteQueued(appContext.applicationContext, runKey)
        }
        val workerId = entry.workerId
        if (workerId != null) {
            if (entry.id.startsWith("ram:")) {
                val ram = workerQueuedRam[workerId] ?: return false
                val ramIndex = entry.id.substringAfterLast(':').toIntOrNull() ?: return false
                if (ramIndex !in ram.indices || ramIndex == 0) return false
                val item = ram.removeAt(ramIndex)
                ram.add(0, item)
                bumpWorkerRevision()
                return true
            }
            val promoted = workerQueue().promote(entry.id)
            if (promoted) bumpWorkerRevision()
            return promoted
        }
        if (entry.lane.startsWith("steer:")) {
            val index = queuedSteers.indexOfFirst { it.id == entry.id }
            if (index <= 0) return false
            val steer = queuedSteers.removeAt(index)
            queuedSteers.add(0, steer)
            return true
        }
        val queue = TaskService.liveGlue?.queue ?: TaskService.liveCenter?.followUps ?: return false
        return queue.promote(entry.id)
    }

    /**
     * IMP-169: hold or release one queued entry in place.
     * Capacity runs hold through the service center; follow-ups and
     * worker jobs flip their persisted per-item flag (a paused worker
     * head is skipped by the worker claim until resumed). Steers held
     * only in RAM cannot be held — cancel or reorder them instead.
     * Returns false when the entry is already claimed, already in the
     * requested state, or its lane has no hold.
     */
    fun setQueuedEntryPaused(entry: QueueEntry, paused: Boolean): Boolean {
        if (entry.claimed) return false
        val runKey = entry.runKey
        if (runKey != null) {
            return TaskService.pauseQueued(appContext.applicationContext, runKey, paused)
        }
        val workerId = entry.workerId
        if (workerId != null) {
            if (entry.id.startsWith("ram:")) return false
            val applied = if (paused) workerQueue().pauseItem(entry.id) else workerQueue().resumeItem(entry.id)
            if (applied) {
                bumpWorkerRevision()
                if (!paused) promoteNextWorkerJob(workerId)
            }
            return applied
        }
        if (entry.lane.startsWith("steer:")) return false
        val queue = TaskService.liveGlue?.queue ?: TaskService.liveCenter?.followUps ?: return false
        val applied = if (paused) queue.pauseItem(entry.id) else queue.resumeItem(entry.id)
        if (applied && !paused) {
            TaskService.drainFollowUps(appContext.applicationContext, entry.conversationId)
        }
        return applied
    }

    /** IMP-169: the worker queue's persisted global hold, for live sheet refresh. */
    fun workerQueuePaused() = workerQueue().pausedAll

    /** IMP-169: hold one queued entry in place; see [setQueuedEntryPaused]. */
    fun pauseQueuedEntry(entry: QueueEntry): Boolean = setQueuedEntryPaused(entry, paused = true)

    /** IMP-169: release one held queued entry; see [setQueuedEntryPaused]. */
    fun resumeQueuedEntry(entry: QueueEntry): Boolean = setQueuedEntryPaused(entry, paused = false)

    /** IMP-169: whether anything anywhere is currently held (capacity holds, per-item holds, or a queue-wide hold). */
    fun isQueuePaused(): Boolean {
        val center = TaskService.liveCenter
        val followUps = TaskService.liveGlue?.queue ?: center?.followUps
        return (center?.hasPausedQueued() ?: false) ||
            (followUps?.pausedAll?.value ?: false) ||
            followUps?.changes?.value?.any { it.paused && !it.claimed } == true ||
            workerQueue().pausedAll.value ||
            workerQueue().changes.value.any { it.paused && !it.claimed }
    }

    /**
     * IMP-169: pause the whole queue in place — hold every queued
     * capacity run, flip the follow-up queue's persisted global hold,
     * and hold the worker queue the same way. Nothing is cancelled,
     * nothing moves, and running work keeps going; [resumeAllQueued]
     * releases everything and drains what is now claimable.
     * Returns how many entries the hold covers.
     */
    fun pauseAllQueued(): Int {
        val count = queueEntries().count { !it.claimed }
        TaskService.pauseQueue(appContext.applicationContext, paused = true)
        workerQueue().pauseAll()
        bumpWorkerRevision()
        return count
    }

    /**
     * IMP-169: release the queue-wide holds and the per-item holds
     * pause-all set, then start what is claimable (capacity releases
     * begin through the service; follow-ups drain; worker heads start
     * through the worker router). Returns how many entries were covered.
     */
    fun resumeAllQueued(): Int {
        val count = queueEntries().count { !it.claimed }
        // Per-item holds first, so a resumed lane is not still blocked by one.
        val followUps = TaskService.liveGlue?.queue ?: TaskService.liveCenter?.followUps
        followUps?.changes?.value?.filter { it.paused && !it.claimed }?.forEach { followUps.resumeItem(it.id) }
        workerQueue().changes.value.filter { it.paused && !it.claimed }
            .forEach { workerQueue().resumeItem(it.id) }
        TaskService.pauseQueue(appContext.applicationContext, paused = false)
        workerQueue().resumeAll()
        bumpWorkerRevision()
        WorkerStore.load(appContext).forEach { promoteNextWorkerJob(it.id) }
        return count
    }

    /**
     * The most recent task card in this conversation, finished or not.
     * The agent-screen PiP falls back to this after a turn ends, so the
     * screen stays visible (and tappable into its run detail) while the
     * virtual display is up and idle instead of vanishing with the run.
     */
    fun lastTaskCard(): TaskCard? =
        items.filterIsInstance<ChatItem.Task>().lastOrNull()?.card
            ?.copy(elapsedSeconds = elapsed)

    private fun enqueueDesk(
        text: String,
        conversationId: String? = null,
        generation: Long = turnGeneration,
        pendingAtMs: Long? = null,
        // IMP-165: branch origin captured at send time (edit/regenerate).
        altOriginTurnIndex: Int = -1,
    ) {
        val convId = conversationId ?: activeConversationId()
        tracked(
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val replyContext = currentCoroutineContext()
                // Take the turn's place in send order first (not cancellable),
                // then answer in the cancellable context, exactly as Shiina.
                withContext(NonCancellable) {
                    turnsLock.withLock {
                        var answering = false
                        try {
                            withContext(replyContext) {
                                answering = true
                                if (generation == turnGeneration) {
                                    answerDesk(text, convId, generation, pendingAtMs, altOriginTurnIndex = altOriginTurnIndex)
                                } else {
                                    // Switched away while queued behind the lock: the
                                    // pending row send() stored is this turn's record;
                                    // never answer into the now-open conversation.
                                    DiagLog.warn("ShiinaDesk", "desk turn skipped: conversation switched while queued (conv=$convId)")
                                }
                            }
                        } catch (e: CancellationException) {
                            if (!answering && pendingAtMs == null) {
                                persist(Turn(text, "", DeskTurn.STATUS, runId = newDeskRunId(), atMs = System.currentTimeMillis()), convId)
                            }
                            throw e
                        }
                    }
                }
            },
        )
        refreshBusy()
    }

    private suspend fun answerDesk(
        text: String, conversationId: String, generation: Long, pendingAtMs: Long? = null,
        remoteTaskId: String? = null,
        // IMP-165: branch origin for this send (edit/regenerate), or -1.
        altOriginTurnIndex: Int = -1,
    ) {
        // P194 defence in depth: a guest conversation never reaches the
        // desk brain (owner-memory recall, dispatch_task). Sends divert
        // in send() already; this covers the steer-fallback enqueueDesk
        // paths, which run the same guest turn instead of the brain.
        if (isGuestConversation(conversationId)) {
            startGuestTurn(text, conversationId, pendingAtMs, altOriginTurnIndex, altPendingTurnIndex = if (altOriginTurnIndex >= 0 && pendingAtMs != null) store.turns(conversationId).lastIndex else -1)
            return
        }
        val startedAt = System.currentTimeMillis()
        val runId = newDeskRunId()
        val resolved = resolveForSend(conversationId) ?: run {
            val notice = "Add a model provider first, then Shiina can reply.\nSettings \u203a Model \u203a Providers \u203a + Add provider."
            if (turnCurrent(conversationId, generation)) {
                items += ChatItem.Msg(
                    ChatMsg(
                        role = Role.Assistant,
                        text = notice,
                        timeMs = startedAt,
                        isError = true,
                    ),
                )
            }
            // Persist even when not current (a background channel turn): the
            // settled-reply delivery reads the stored outcome, and with no
            // row written a background turn would never answer its channel.
            persistCompletion(
                conversationId, pendingAtMs,
                Turn(text, notice, DeskTurn.STATUS, runId = runId, atMs = startedAt, remoteTaskId = remoteTaskId),
                altOriginTurnIndex,
            )
            return
        }
        val brain = makeBrain(resolved, conversationId)
        prepare(brain, conversationId)
        val reply = StringBuilder()
        val tasks = mutableListOf<String>()
        val bubble = StreamBubble(conversationId, generation)
        var failure: String? = null
        currentWord = UserWords.saidToDesk(text).ifBlank { null }
        DiagLog.warn("ShiinaDesk", "desk turn start (conv=$conversationId)")
        try {
            val finished = withTimeoutOrNull(DESK_TURN_TIMEOUT_MS) {
                withContext(meterFor(conversationId) ?: EmptyCoroutineContext) {
                    brain.reply(text, replyContext(bubble, reply, tasks, executor(deskWords, conversationId)))
                }
                true
            }
            if (finished != true) {
                DiagLog.warn("ShiinaDesk", "desk turn timed out after ${DESK_TURN_TIMEOUT_MS}ms (conv=$conversationId)")
                failure = "No reply from the model in time. Check the provider or connection and try again."
            }
        } catch (e: CancellationException) {
            currentWord = null
            finalizeStreamBubble(bubble, reply)
            persistCompletion(conversationId, pendingAtMs, Turn(text, reply.toString(), DeskTurn.STATUS, runId = runId, atMs = startedAt, deskTasks = tasks.toList(), remoteTaskId = remoteTaskId), altOriginTurnIndex)
            refreshBusy()
            throw e
        } catch (e: Exception) {
            failure = (e as? ModelError)?.let { FailureTexts.text(FailureCode.of(it)) }
                ?: e.message ?: e::class.simpleName ?: "error"
        }
        currentWord = null
        finalizeStreamBubble(bubble, reply)
        // A blank reply with a failure leaves no stored outcome to deliver
        // (or to show on restore) unless the failure line itself is stored;
        // the live bubble below already shows exactly this text.
        val completionOutcome = if (failure != null && reply.isBlank()) {
            if (failure.isBlank()) "Not finished" else "Not finished\n$failure"
        } else {
            reply.toString()
        }
        persistCompletion(conversationId, pendingAtMs, Turn(text, completionOutcome, DeskTurn.STATUS, note = failure, runId = runId, atMs = startedAt, deskTasks = tasks.toList(), remoteTaskId = remoteTaskId), altOriginTurnIndex)
        if (failure != null && turnCurrent(conversationId, generation)) {
            items += ChatItem.Msg(
                ChatMsg(
                    role = Role.Assistant,
                    text = if (failure.isBlank()) "Not finished" else "Not finished\n$failure",
                    timeMs = System.currentTimeMillis(),
                    isError = true,
                ),
            )
        }
        refreshBusy()
    }

    // --- FrontDesk reports: how a finished task is spoken (Shiina DeskChatOps.deliver) ---

    private suspend fun deliverReport(report: DeskReport): Boolean {
        when (val event = report.event) {
            is DeskEvent.Started, is DeskEvent.Queued, is DeskEvent.Progress,
            is DeskEvent.NeedsAnswer, is DeskEvent.NeedsAction -> return true
            is DeskEvent.Succeeded -> {
                val s = tasksById[event.taskId]
                return turnsLock.withLock { resultReport(event.taskId, event.answer, s?.conversationId, s?.generation ?: turnGeneration, systemType = "succeeded") }
            }
            is DeskEvent.Cancelled -> return event.note?.let { note ->
                val s = tasksById[event.taskId]
                turnsLock.withLock { resultReport(event.taskId, note, s?.conversationId, s?.generation ?: turnGeneration, systemType = "cancelled") }
            } ?: true
            is DeskEvent.Failed -> Unit
        }
        return supervisorScope {
            var kept = false
            val job = tracked(async(start = CoroutineStart.LAZY) { noticeReport(report) { kept = true } })
            try {
                job.await()
            } catch (e: CancellationException) {
                if (kept || e is Stopped || e.cause is Stopped) true else throw e
            }
        }
    }

    /** A succeeded task's answer, verbatim, as its own report row (Shiina DeskChatOps.result). */
    private fun resultReport(taskId: String, text: String, conversationId: String? = null, generation: Long = turnGeneration, systemType: String? = null): Boolean {
        if (text.isBlank()) return false
        val session = tasksById[taskId]
        val convId = conversationId ?: session?.conversationId ?: activeConversationId()
        val live = session?.isLiveHere() ?: turnCurrent(convId, generation)
        val bubble = ChatMsg(
            role = Role.Assistant, text = text, timeMs = System.currentTimeMillis(),
            audios = session?.audios.orEmpty(),
            videos = session?.videos.orEmpty(),
            hasScreenshot = session?.photos?.isNotEmpty() == true,
            evidence = session?.let { evidenceSource(it.events.toList()) },
            evidenceTaskId = taskId,
        )
        if (live) {
            // Reuse the live preview bubble in place when there is one (same
            // position, message just becomes the final answer); otherwise append.
            if (session == null || !promoteTaskStream(session, bubble)) {
                items += ChatItem.Msg(bubble)
                session?.resultMsgId = bubble.id
            }
            speakReply(text)
        }
        persist(
            Turn("", text, DeskTurn.REPORT_STATUS, runId = newDeskRunId(),
                atMs = System.currentTimeMillis(), deskTasks = listOf(taskId),
                outcomeSystemType = systemType,
                keptPage = keptPageHost(),
                audios = session?.audios.orEmpty(),
                photos = session?.photos.orEmpty(),
                videos = session?.videos.orEmpty()),
            convId,
        )
        recordAltFromSession(session, convId)
        attachNotes(session)
        refreshBusy()
        return true
    }

    /** A failed task is explained by the desk (Shiina DeskChatOps.notice); partial speech on stop is kept. */
    private suspend fun noticeReport(report: DeskReport, kept: () -> Unit): Boolean = turnsLock.withLock {
        val taskId = report.event.taskId
        val session = tasksById[taskId]
        val convId = session?.conversationId ?: activeConversationId()
        val generation = session?.generation ?: turnGeneration
        val resolved = resolveForSend(convId) ?: return@withLock false
        val startedAt = System.currentTimeMillis()
        val runId = newDeskRunId()
        val brain = makeBrain(resolved, convId)
        prepare(brain, convId)
        val reply = StringBuilder()
        val tasks = mutableListOf(taskId)
        // IMP-051: this notice explains a failed task — stream it as an error bubble.
        val bubble = StreamBubble(convId, generation).apply { isError = true }
        try {
            val finished = withTimeoutOrNull(DESK_TURN_TIMEOUT_MS) {
                withContext(meterFor(convId) ?: EmptyCoroutineContext) {
                    brain.notice(noticeText(report), replyContext(bubble, reply, tasks, executor(DeskWords.None, convId)))
                }
                true
            }
            if (finished != true) DiagLog.warn("ShiinaDesk", "notice timed out after ${DESK_TURN_TIMEOUT_MS}ms (conv=$convId)")
        } catch (e: CancellationException) {
            val spoken = reply.toString()
            if (spoken.isNotBlank()) {
                finalizeStreamBubble(bubble, reply)
                // IMP-153: carry the session's generated media onto the
                // stored report turn (like resultReport) so a photo/audio/
                // video from a failed run stays downloadable after a chat
                // switch, not only while the live session exists.
                persist(Turn("", spoken, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks.toList(), outcomeSystemType = "failed", audios = session?.audios.orEmpty(), photos = session?.photos.orEmpty(), videos = session?.videos.orEmpty()), convId)
                // IMP-165: partial speech on stop is still this branch's finish.
                recordAltFromSession(session, convId)
                kept()
            } else {
                removeStreamBubble(bubble)
            }
            throw e
        } catch (e: Exception) {
            removeStreamBubble(bubble)
            throw e
        }
        val spoken = reply.toString()
        if (spoken.isBlank() && tasks.size == 1) {
            removeStreamBubble(bubble)
            return@withLock false
        }
        kept()
        finalizeStreamBubble(bubble, reply)
        tasksById[taskId]?.resultMsgId = bubble.id
        // IMP-153: carry the session's generated media onto the stored
        // report turn (like resultReport) so a photo/audio/video from a
        // failed run stays downloadable after a chat switch.
        persist(Turn("", spoken, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks.toList(), outcomeSystemType = "failed", audios = session?.audios.orEmpty(), photos = session?.photos.orEmpty(), videos = session?.videos.orEmpty()), convId)
        // IMP-165: a tracked task's failure notice is its finish too — record
        // the branch (merging into the pending row) like untracked finishes.
        recordAltFromSession(session, convId)
        refreshBusy()
        true
    }

    /** The one line handed to the desk for a failure report: task id, title, reason and confirmed progress. */
    private fun noticeText(report: DeskReport): String {
        val line = when (val e = report.event) {
            is DeskEvent.Failed -> buildString {
                append(e.reason)
                e.progress?.let { append("\n"); append(it) }
            }
            else -> report.title
        }
        return "task_id ${report.event.taskId} \u00b7 ${report.title}: $line"
    }

    private fun persist(turn: Turn, conversationId: String? = null) {
        store.appendTurn(conversationId ?: activeConversationId(), turn)
    }

    /**
     * Replaces the pending row send() stored for this turn (when still there)
     * with the completed turn, else appends. [altOriginTurnIndex] is the
     * IMP-165 branch origin captured at send time (edit/regenerate); the
     * freshly landed turn is recorded as its sibling in [conversationId]
     * itself, so the record survives a switch away mid-run.
     */
    private fun persistCompletion(
        conversationId: String, pendingAtMs: Long?, turn: Turn, altOriginTurnIndex: Int = -1,
    ) {
        val replaced = pendingAtMs != null &&
            store.removeTurnAt(conversationId) { it.status == DeskTurn.STATUS && it.outcome.isEmpty() && it.atMs == pendingAtMs }
        val landedIdx = if (replaced) {
            store.appendTurn(conversationId, turn)
            val idx = store.turns(conversationId).lastIndex
            if (idx >= 0) idx else -1
        } else {
            persist(turn, conversationId)
            store.turns(conversationId).lastIndex
        }
        if (altOriginTurnIndex >= 0 && landedIdx > altOriginTurnIndex && landedIdx >= 0) {
            TurnAltStore.recordAlternative(appContext, conversationId, altOriginTurnIndex, landedIdx)
            if (conversationId == activeId) refreshAltBranches()
        }
        // IMP-165: the one-shot regenerate model is consumed by this
        // completion (desk/guest paths; task paths consume at dispatch).
        if (altOriginTurnIndex >= 0) pendingAltModel = null
    }

    /**
     * True while [conversationId] is still the open conversation of the generation a turn was captured in.
     * Desk turns use this; tasks deliberately do not: a task keeps running
     * while its conversation is in the background, and is live again the
     * moment the user returns to that conversation.
     */
    private fun turnCurrent(conversationId: String?, generation: Long): Boolean =
        generation == turnGeneration && conversationId != null && conversationId == activeId

    private fun TaskSession.isLiveHere(): Boolean =
        conversationId != null && conversationId == activeId

    /** The conversation a turn belongs to: the open one, or the row a fresh install earns on its first message. */
    private fun activeConversationId(): String {
        activeId?.let { if (store.find(it) != null) return it }
        val created = store.create()
        setActive(created.id)
        store.rememberOpened(created.id)
        return created.id
    }

    private fun setActive(id: String?) {
        activeId = id
        if (Looper.myLooper() == Looper.getMainLooper()) conversationId = id else main.post { conversationId = id }
        if (Looper.myLooper() == Looper.getMainLooper()) chatPinsRevision++ else main.post { chatPinsRevision++ }
        refreshBoundWorker()
    }

    private fun newDeskRunId(): String = DeskTurn.RUN_PREFIX + UUID.randomUUID()

    // --- Restore + post-run memory notes (Shiina ChatSession.withNotes) ---

    /**
     * Starts on the conversation the app was last in, from its real stored turns
     * (a restart reopens the same chat). A fresh install has none, so the page
     * stays empty — nothing here invents history.
     */
    private fun restoreConversation() {
        scope.launch {
            val id = withContext(Dispatchers.IO) {
                val last = store.lastOpened()?.takeIf { store.find(it) != null }
                last ?: store.list().firstOrNull()?.id
            } ?: return@launch
            if (items.isNotEmpty() || activeId != null) return@launch
            setActive(id)
            loadConversationContext(id)
            refreshAltBranches()
            store.rememberOpened(id)
            renderTurns(withContext(Dispatchers.IO) { store.turns(id) }, id)
            showBranchCards(id)
            refreshBusy()
        }
    }

    /** Paints stored turns as the page's messages. Task cards are rebuilt from
     * report turns (terminal phase/title only; no live run backs a restored card). */
    private fun renderTurns(prior: List<Turn>, conversationId: String? = null) {
        items.clear()
        // IMP-165: paint only the shown alternative of each branched turn;
        // its siblings stay stored and reachable through the < n/m > switcher.
        val shownIndices: Set<Int> = run {
            val convId = conversationId ?: activeId ?: return@run prior.indices.toSet()
            val alts = TurnAltStore.alternatives(appContext, convId)
            if (alts.isEmpty()) return@run prior.indices.toSet()
            val sels = TurnAltStore.selections(appContext, convId)
            val hidden = mutableSetOf<Int>()
            for ((turnIdx, siblings) in alts) {
                val all = AltBranches.alternativesOf(prior, alts, turnIdx)
                val shown = all.getOrNull(AltBranches.clampPosition(sels[turnIdx] ?: 0, all.size)) ?: turnIdx
                hidden += all.filter { it != shown }
            }
            prior.indices.filterNot { it in hidden }.toSet()
        }
        // Report turns carry no user words; the dispatching desk turn's words
        // name the restored card ("Open Calculator", not a bare "Task").
        val dispatchWords = mutableMapOf<String, String>()
        for (t in prior) {
            if (t.userText.isNotBlank()) {
                for (id in t.deskTasks) dispatchWords[id] = t.userText
            }
        }
        // Legacy report turns (stored before outcomeSystemType existed) get
        // their phase from the run record that ended at the same moment.
        val recordPhaseByEnd = mutableMapOf<Long, TaskPhase>()
        // IMP-084: persisted runner ids by end time, so a restored card names
        // its runs/<runId>/events.jsonl (DeskCards gates "See process" on it).
        val recordRunIdByEnd = mutableMapOf<Long, String>()
        if (conversationId != null) {
            runCatching { com.example.shiina.runrecords.RunRecordStore.load(appContext) }
                .getOrDefault(emptyList())
                .filter { it.conversationId == conversationId }
                .forEach { r ->
                    recordPhaseByEnd[r.endedAtMs] = when {
                        r.status.contains("cancel") -> TaskPhase.Cancelled
                        r.status.contains("fail") -> TaskPhase.Failed
                        else -> TaskPhase.Done
                    }
                    recordRunIdByEnd[r.endedAtMs] = r.id
                }
        }
        val reportedTaskIds = prior.filter { it.status == DeskTurn.REPORT_STATUS }
            .flatMap { it.deskTasks }.toSet()
        val synthesizedTaskIds = mutableSetOf<String>()
        // A branch can be re-announced later at new counts, but only the
        // LAST marker turn per visitor is a live card; earlier markers for
        // the same visitor are history (seen/decision stamps).
        val lastBranchTurnByVisitor = prior.filter { it.status == DeskTurn.BRANCH_STATUS }
            .mapNotNull { t -> parseBranchMarker(t)?.let { t to it } }
            .groupBy { it.second.visitorConv }.mapValues { (_, list) -> list.last().first }
        for ((turnIndex, t) in prior.withIndex()) {
            if (turnIndex !in shownIndices) continue
            if (t.status == DeskTurn.BRANCH_STATUS) {
                if (lastBranchTurnByVisitor[parseBranchMarker(t)?.visitorConv] === t) {
                    parseBranchMarker(t)?.let { items += it }
                }
                continue
            }
            if (t.userText.isNotBlank()) {
                // P67: screen lines keep their ids; words stay visible as stored.
                // A turn a computer dispatched (Turn.remoteTaskId) is attributed to it,
                // so the restored page names who handed the words over.
                // Attachment: lines rebuild the sent attachments (their inbox
                // copies are the pictures); the bubble shows the words without them.
                val parsed = com.example.shiina.core.agent.AttachmentLines.parse(t.userText)
                val restoredAtts = parsed.files.map { (path, _) ->
                    val name = path.substringAfterLast('/')
                    Attachment(
                        name = name,
                        kind = AttachmentNames.mimeFromName(name) ?: AttachmentNames.UNKNOWN_MIME,
                        path = workspaceFile(path)?.absolutePath,
                    )
                }
                items += ChatItem.Msg(
                    ChatMsg(
                        role = Role.User,
                        text = if (restoredAtts.isEmpty()) t.userText else parsed.words,
                        timeMs = t.atMs,
                        attachments = restoredAtts,
                        screens = parseScreenLines(t.userText),
                        source = t.remoteTaskId?.let { DeskAttribution.recordedName(RunOrigin.Mcp) },
                    ),
                )
            }
            if (t.outcome.isNotBlank()) {
                items += ChatItem.Msg(
                    ChatMsg(
                        role = Role.Assistant, text = t.outcome, timeMs = t.atMs,
                        notes = t.memoryNotes,
                        noteLines = t.memoryNotes.map { noteLine(it) },
                        audios = t.audios,
                        videos = t.videos,
                        hasScreenshot = t.photos.isNotEmpty(),
                        // IMP-051: failed turns restore red (mirrors the live
                        // isError flag; `stored` lookup in AssistantTurn also
                        // covers turns persisted before this flag existed).
                        isError = t.outcomeSystemType == "failed" || t.status == "failed" ||
                            com.example.shiina.core.agent.DeskTurn.failure(t) != null ||
                            t.outcome.startsWith("Add a model provider first, then Shiina can reply."),
                    ),
                )
                // P66/P69 restored cards, only from fields the stored turn really
                // carries — plus plain report turns (a finished task's card must
                // come back on reopen even with no media attached). Worker job
                // turns (task status + deskTasks=[taskId]) restore the same way:
                // user bubble above, answer bubble here, collapsed card below.
                if (t.keptPage != null || t.audios.isNotEmpty() || t.videos.isNotEmpty() ||
                    t.photos.isNotEmpty() ||
                    (t.deskTasks.isNotEmpty() &&
                        (t.status == DeskTurn.REPORT_STATUS || t.status == "succeeded" ||
                            t.status == "failed" || t.status == "cancelled" || t.status == "unverified"))
                ) {
                    items += ChatItem.Task(
                        TaskCard(
                            title = (t.deskTasks.firstNotNullOfOrNull { dispatchWords[it] }
                                ?: t.userText).lineSequence().firstOrNull()?.take(60)?.ifBlank { "Task" } ?: "Task",
                            phase = when {
                                // Stored type wins; legacy report turns (stored
                                // before the type was recorded) fall back to the
                                // failure wording their outcome was persisted with.
                                t.outcomeSystemType == "failed" || t.status == "failed" ||
                                    (t.outcomeSystemType == null && t.status == DeskTurn.REPORT_STATUS &&
                                        (t.outcome.startsWith("Not finished") ||
                                            t.outcome.startsWith("Didn't work out") ||
                                            t.outcome.startsWith("I wasn't able") ||
                                            t.outcome.startsWith("I couldn't"))) -> TaskPhase.Failed
                                t.outcomeSystemType == "cancelled" || t.status == "cancelled" -> TaskPhase.Cancelled
                                else -> {
                                    val at = t.atMs
                                    if (at != null) {
                                        recordPhaseByEnd.entries
                                            .minByOrNull { kotlin.math.abs(it.key - at) }
                                            ?.takeIf { kotlin.math.abs(it.key - at) <= 15_000L }?.value
                                            ?: TaskPhase.Done
                                    } else {
                                        TaskPhase.Done
                                    }
                                }
                            },
                            expanded = false,
                            timeMs = t.atMs,
                            keptPage = t.keptPage,
                            audios = t.audios,
                            videos = t.videos,
                            screenshotIds = t.photos.map { it.path.hashCode() },
                            // IMP-084: the persisted runner id behind this
                            // restored card (nearest record end, same 15s
                            // tolerance as phase above); null when unknown.
                            runId = run {
                                val at = t.atMs
                                if (at != null) {
                                    recordRunIdByEnd.entries
                                        .minByOrNull { kotlin.math.abs(it.key - at) }
                                        ?.takeIf { kotlin.math.abs(it.key - at) <= 15_000L }?.value
                                } else null
                            },
                            liveRun = false,
                        ),
                    )
                }
            }
            // A dispatched task with no report turn and no live session was
            // interrupted (process death mid-run, or a blank failure notice):
            // restore an honest terminal card instead of vanishing silently.
            if (t.status == DeskTurn.STATUS) {
                for (id in t.deskTasks) {
                    val live = tasksById[id]
                    if (id !in reportedTaskIds && id !in synthesizedTaskIds &&
                        (live == null || live.finished)
                    ) {
                        synthesizedTaskIds += id
                        items += ChatItem.Task(
                            TaskCard(
                                title = (dispatchWords[id] ?: t.userText).lineSequence().firstOrNull()?.take(60)?.ifBlank { "Task" } ?: "Task",
                                phase = TaskPhase.Failed,
                                expanded = false,
                                timeMs = t.atMs,
                                runId = run {
                                    val at = t.atMs
                                    if (at != null) {
                                        recordRunIdByEnd.entries
                                            .minByOrNull { kotlin.math.abs(it.key - at) }
                                            ?.takeIf { kotlin.math.abs(it.key - at) <= 15_000L }?.value
                                    } else null
                                },
                                liveRun = false,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun collectRuntimeNotes() {
        val runtime = MemoryRuntime.of(appContext)
        scope.launch {
            runtime.items().collect { list ->
                memoryItemsNow = list
                tasksById.values.forEach { attachNotes(it) }
            }
        }
        scope.launch {
            runtime.notes.collect { map ->
                for ((runId, notes) in map) {
                    val session = tasksById.values.firstOrNull { it.runId == runId } ?: continue
                    attachNotes(session)
                    store.updateNotes(session.taskId, notes.memoryNotes)
                }
            }
        }
    }

    private fun noteLine(note: MemoryNote): NoteLine {
        val item = memoryItemsNow.firstOrNull { it.id == note.memoryId }
        return NoteLine(note.text(item), note.undoToken, note.memoryId)
    }

    private fun attachNotes(session: TaskSession?) {
        val s = session ?: return
        val runId = s.runId ?: return
        val notes = MemoryRuntime.of(appContext).notes.value[runId] ?: return
        val msgId = s.resultMsgId ?: return
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == msgId }
        if (idx < 0) return
        val m = (items[idx] as ChatItem.Msg).msg
        val lines = notes.memoryNotes.map { noteLine(it) }
        if (m.notes != notes.memoryNotes || m.noteLines != lines) {
            items[idx] = ChatItem.Msg(m.copy(notes = notes.memoryNotes, noteLines = lines))
        }
    }

    /** Undo one remembered line from a result bubble (Shiina ChatNoteOps). */
    fun undoMemory(line: NoteLine) {
        val token = line.undoToken ?: return
        scope.launch(Dispatchers.IO) {
            val runtime = MemoryRuntime.of(appContext)
            runCatching { runtime.store().undo(token) }
            line.memoryId?.let { runtime.stripMemory(setOf(it)) }
        }
    }

    // --- Tasks: attachment sends (Shiina sendFiles) and desk dispatches ---

    private fun startDirectTask(
        goal: String, title: String, goalImageFiles: List<java.io.File> = emptyList(),
        conversationId: String? = null, generation: Long = turnGeneration,
        // IMP-165: branch origin for this send (edit/regenerate), or -1.
        altOriginTurnIndex: Int = -1,
        // IMP-165: pending STATUS row index for task-branch merges, or -1.
        altPendingTurnIndex: Int = -1,
    ) {
        val convId = conversationId ?: activeId
        val resolved = resolveForSend(convId)
        if (resolved == null) {
            // IMP-165: no dispatch will consume the one-shot regenerate
            // model on this path; discard it so the next plain send never
            // inherits a stale retry override (the branch origin was
            // already consumed by send()).
            pendingAltModel = null
            // Painted only into its own conversation: an attachment send
            // whose prep finished after a switch must not paint here.
            if (convId == null || convId == activeId) {
                items += ChatItem.Msg(
                    ChatMsg(
                        role = Role.Assistant,
                        text = "Add a model provider first, then Shiina can reply.\nSettings › Model › Providers › + Add provider.",
                        timeMs = System.currentTimeMillis(),
                        isError = true,
                    )
                )
            }
            return
        }
        val session = TaskSession(
            UUID.randomUUID().toString(), title = title, words = goal,
            conversationId = convId, generation = generation,
            altOriginTurnIndex = altOriginTurnIndex,
            altPendingTurnIndex = altPendingTurnIndex,
        )
        tasksById[session.taskId] = session
        ensureFrontDesk().track(session.taskId, session.title)
        // IMP-188: a pending resume checkpoint joins this task when it is
        // the resume send's own conversation; every other send clears it.
        val resume = pendingResumeCheckpoint?.takeIf { it.conversationId == convId }
        // IMP-188: the claimed resume is consumed by this send (matching
        // conversation joins it, any other conversation drops it), so no
        // later send can re-join the same checkpoint.
        if (pendingResumeCheckpoint != null) pendingResumeCheckpoint = null
        startTaskRunner(
            session, resolved.chatModel, goal, buildPriorTurns(session.conversationId),
            goalImageFiles, resumeFrom = resume,
        )
        // P58: this task consumed the chat's thinking choice.
        consumeNextTaskEffort()
    }

    /**
     * P194: one chat-only guest turn for a marked guest conversation:
     * straight to the AgentLoop as a guest run (RunSpec.guest, fixed at
     * runner construction in [startTaskRunner]), deliberately NOT tracked
     * by the front desk — no desk brain may speak for it or dispatch a
     * phone task from it. Untracked, the finish paths speak the result
     * directly (as for attachment tasks).
     */
    private fun startGuestTurn(
        text: String, conversationId: String? = activeId, pendingAtMs: Long? = null,
        // IMP-165: branch origin for this send (edit/regenerate), or -1.
        altOriginTurnIndex: Int = -1,
        // IMP-165: pending STATUS row index for task-branch merges, or -1.
        altPendingTurnIndex: Int = -1,
    ) {
        val resolved = resolveForSend(conversationId)
        if (resolved == null) {
            val notice = "Add a model provider first, then Shiina can reply.\nSettings › Model › Providers › + Add provider."
            // Only the open conversation paints a bubble; a background guest
            // turn just persists its completion (below) for its own channel.
            if (conversationId == null || conversationId == activeId) {
                items += ChatItem.Msg(
                    ChatMsg(
                        role = Role.Assistant,
                        text = notice,
                        timeMs = System.currentTimeMillis(),
                        isError = true,
                    )
                )
            }
            if (pendingAtMs != null) {
                persistCompletion(
                    conversationId ?: activeConversationId(), pendingAtMs,
                    Turn(text, notice, DeskTurn.STATUS, runId = newDeskRunId(), atMs = System.currentTimeMillis()),
                    altOriginTurnIndex,
                )
            } else if (conversationId != null && conversationId != activeId) {
                persist(
                    Turn(text, notice, DeskTurn.STATUS, runId = newDeskRunId(), atMs = System.currentTimeMillis()),
                    conversationId,
                )
            }
            return
        }
        val session = TaskSession(
            UUID.randomUUID().toString(), title = text.take(60), words = text,
            conversationId = conversationId, generation = turnGeneration,
            attendance = if (conversationId == activeId)
                com.example.shiina.core.run.Attendance.Present
            else com.example.shiina.core.run.Attendance.Unattended,
            altOriginTurnIndex = altOriginTurnIndex,
            altPendingTurnIndex = altPendingTurnIndex,
        )
        tasksById[session.taskId] = session
        // IMP-188: guest turns never resume a checkpoint (they carry no
        // phone/sandbox tools and no checkpoint store); drop any stale one
        // so it cannot leak into a later owner task in this conversation.
        if (conversationId == activeId) pendingResumeCheckpoint = null
        startTaskRunner(session, resolved.chatModel, text, buildPriorTurns(session.conversationId))
        // P58: this turn consumed the chat's thinking choice.
        consumeNextTaskEffort()
    }

    /**
     * P24: every chat send goes through the foreground [TaskService] first
     * (foreground-service promotion covers chat-originated runs too, like
     * scheduled/channel work). The complete direct-run spec — metered,
     * effort-resolved model, exact prior turns, this session's media
     * callbacks, guest flag/member, this ChatState's sandbox — travels as
     * a [ChatRunSpec] claimable by the host port in ShiinaApplication, so
     * the service-created runner is built identically. When the service
     * refuses the start (background FGS restriction), or accepts the
     * intent but drops the goal (already running in this conversation /
     * duplicate — detected by [awaitServiceClaim]), the direct runner
     * below runs instead, unchanged.
     */
    private fun startTaskRunner(
        session: TaskSession, model: ChatModel, goal: String, priorTurns: List<Turn>,
        goalImageFiles: List<java.io.File> = emptyList(),
        // IMP-188: resume seed for this send, carried identically to the
        // service-claimed runner and the direct fallback.
        resumeFrom: com.example.shiina.core.agent.AgentCheckpoint? = null,
    ) {
        val resolvedNow = resolveForSend(session.conversationId)
        val metered = if (resolvedNow != null) meteredModel(resolvedNow.copy(chatModel = model)) else model
        val host = TaskService.hostPort
        // Null captured id falls back to "shiina-chat" inside the runner; use
        // the same effective id for the service intent and the spec key.
        val conversationId = session.conversationId ?: "shiina-chat"
        if (host == null) {
            startDirectRunner(session, metered, goal, priorTurns, goalImageFiles, resumeFrom)
            return
        }
        val spec = ChatRunSpec(
            conversationId = conversationId,
            goal = goal,
            meteredModel = metered,
            priorTurns = priorTurns,
            sandbox = sandbox,
            conversationMeter = meterFor(conversationId),
            // Persistent workers for the send/create tools (phone-owner main
            // tasks only; a guest conversation keeps none).
            workers = if (isGuestConversation(session.conversationId)) null else workerPort,
            goalImageFiles = goalImageFiles,
            // P194: a marked guest conversation's runs are guest runs
            // (fixed at runner construction, like Shiina's execute start).
            guest = isGuestConversation(session.conversationId),
            guestMemberId = session.conversationId?.let { guestMemberIds[it] },
            attendance = session.attendance,
            channelPeer = channelPeerFor(session.conversationId),
            // IMP-182: publish asks (with buttons) to the origin channel.
            channelInteraction = channelInteractionFor(session.conversationId),
            channelUnlock = channelUnlockProducer,
            onTaskUnlocked = { com.example.shiina.task.TaskService.onTaskUnlocked?.invoke() },
            // IMP-188: resume seed, claimed by the service-created runner.
            resumeFrom = resumeFrom,
            // P117: generated media lands on this session (stamped at finish).
            onGeneratedAudio = { a -> session.audios = session.audios + a },
            onGeneratedPhoto = { p -> session.photos = session.photos + p },
            onGeneratedVideo = { v -> session.videos = session.videos + v },
            onRunnerCreated = { runner -> bridgeServiceRunner(session, runner) },
        )
        host.registerChatRun(spec)
        val started = runCatching { TaskService.start(appContext, goal, conversationId) }.getOrDefault(false)
        if (!started) {
            host.withdrawChatRun(spec)
            startDirectRunner(session, metered, goal, priorTurns, goalImageFiles, resumeFrom)
            return
        }
        refreshBusy()
        scope.launch {
            awaitServiceClaim(session, spec, host, metered, goal, priorTurns, conversationId)
        }
    }

    /** The pre-P24 direct path, verbatim: same runner construction, same callbacks. */
    private fun startDirectRunner(
        session: TaskSession, metered: ChatModel, goal: String, priorTurns: List<Turn>,
        goalImageFiles: List<java.io.File> = emptyList(),
        // IMP-188: resume seed on the direct-fallback path.
        resumeFrom: com.example.shiina.core.agent.AgentCheckpoint? = null,
    ) {
        val r = ChatLoopRunner(
            scope, appContext, sandbox = sandbox, conversationId = session.conversationId,
            goalImageFiles = goalImageFiles,
            resumeFrom = resumeFrom,
            // P117: generated media lands on this session (stamped at finish).
            onGeneratedAudio = { a -> session.audios = session.audios + a },
            onGeneratedPhoto = { p -> session.photos = session.photos + p },
            onGeneratedVideo = { v -> session.videos = session.videos + v },
            // P194: a marked guest conversation's runs are guest runs
            // (fixed here, at construction, like Shiina's execute start).
            guest = isGuestConversation(session.conversationId),
            guestMemberId = session.conversationId?.let { guestMemberIds[it] },
            attendance = session.attendance,
            channelPeer = channelPeerFor(session.conversationId),
            // IMP-182: publish asks (with buttons) to the origin channel.
            channelInteraction = channelInteractionFor(session.conversationId),
            channelUnlock = channelUnlockProducer,
            onTaskUnlocked = { com.example.shiina.task.TaskService.onTaskUnlocked?.invoke() },
            conversationMeter = meterFor(session.conversationId),
            // Persistent workers for the send/create tools (phone-owner main tasks only).
            workers = if (isGuestConversation(session.conversationId)) null else workerPort,
        )
        session.runner = r
        refreshBusy()
        r.start(
            model = metered,
            goal = goal,
            priorTurns = priorTurns,
            onState = { session.stateFlow.value = it; reduceTask(session, it) },
            onActivity = { onTaskActivity(session, it) },
            onFinished = { session.stateFlow.value = it; reduceTask(session, it) },
            onEvent = { e ->
                session.recordEvent(e)
                if (e is RunEvent.Media) session.screenshotIds = session.screenshotIds + e.mediaId
            },
            onRunId = { session.runId = it; attachNotes(session) },
        )
    }

    /**
     * P24 watchdog for one service-dispatched send. [TaskService.start]
     * returning true only means the intent was dispatched: the service may
     * still drop it (AlreadyRunningInConversation / duplicate / no host
     * port at begin time), queue it behind capacity, or begin it (claim).
     * While the claim is outstanding, poll the live snapshot: a queued or
     * running run for this conversation+goal keeps the wait alive (a
     * queued run claims at promotion; its Held-queued state is published
     * here once, as the loop's own gate publishes it direct). When the
     * grace passes with no such run, withdraw the spec — a late begin can
     * no longer claim it — and run the direct fallback. A stop tapped
     * before the claim (session.runner still null) suppresses both the
     * bridge and the fallback; the claimed runner is stopped instead.
     */
    private suspend fun awaitServiceClaim(
        session: TaskSession,
        spec: ChatRunSpec,
        host: TaskHostPort,
        metered: ChatModel,
        goal: String,
        priorTurns: List<Turn>,
        conversationId: String,
    ) {
        val deadlineMs = System.currentTimeMillis() + SERVICE_CLAIM_GRACE_MS
        var queuedAnnounced = false
        while (true) {
            if (spec.claimed.isCompleted) return
            if (session.stopRequested || tasksById[session.taskId] !== session) {
                host.withdrawChatRun(spec)
                return
            }
            val mine = runCatching { TaskService.liveSnapshot() }.getOrNull()
                ?.runs?.firstOrNull { it.conversationId == conversationId && it.goal == goal }
            if (mine != null && mine.queued && !queuedAnnounced) {
                queuedAnnounced = true
                val held = TaskState.Held(GateReason.queued("Queued — waiting for a free slot"))
                session.stateFlow.value = held
                reduceTask(session, held)
            }
            if (mine == null && System.currentTimeMillis() > deadlineMs) break
            delay(200)
        }
        host.withdrawChatRun(spec)
        if (spec.claimed.isCompleted) return
        // IMP-134: re-check the claim immediately after withdrawing — a
        // service begin that landed between the deadline break and the
        // withdraw owns this goal; starting the direct fallback now would
        // run it twice. The tombstone in PendingChatRuns is the backstop
        // for a begin that arrives after this re-check.
        if (spec.claimed.isCompleted) return
        if (session.stopRequested || tasksById[session.taskId] !== session || session.finished) return
        startDirectRunner(session, metered, goal, priorTurns, spec.goalImageFiles, spec.resumeFrom)
    }

    /**
     * P24 — attach a session to its service-created runner. The service's
     * TaskRunControl wires runner.start callbacks to its notifications /
     * TaskCenter marks only (onActivity dropped, no onEvent), so the
     * session's callbacks are re-published from the runner's own loop,
     * exactly as the direct path received them:
     * - onState/onFinished: collect `loop.state` into session.stateFlow +
     *   reduceTask (which also feeds the FrontDesk's state subscription),
     *   and await the handle for the one terminal reduction (the finish
     *   handlers are finished-guarded, so the state-collect terminal and
     *   the await terminal cannot double-finish — same double delivery
     *   the direct path has);
     * - onActivity/onEvent: subscribe to the loop's event bus (the
     *   runner's own sink still records/persists frames and events; this
     *   subscription is the session's recording + activity steps + Media
     *   screenshot ids);
     * - onRunId: the handle id, once the runner publishes its handle.
     * Media callbacks and guest/sandbox need no bridge: they are runner
     * construction params the claimed spec already carried. The loop and
     * handle appear on the runner's IO setup coroutine (IMP-031: awaited
     * via the runner's loopFlow/handleFlow StateFlows with the same 30s
     * bound as the old 10ms poll; setup dying before either leaves the
     * session exactly as a catastrophic direct setup failure does).
     */
    private fun bridgeServiceRunner(session: TaskSession, runner: ChatLoopRunner) {
        if (session.stopRequested || tasksById[session.taskId] !== session) {
            runner.stop()
            return
        }
        session.runner = runner
        refreshBusy()
        scope.launch {
            // IMP-031: suspend on the runner's publication flows instead of
            // polling runner.loop/runner.handle every 10ms. The 30s bound
            // is the old poll's deadline, kept as a withTimeoutOrNull so a
            // setup coroutine that died before publishing still abandons
            // the bridge exactly as the timed-out poll did.
            val published = withTimeoutOrNull(30_000L) {
                runner.awaitLoop() to runner.awaitHandle()
            }
            val agent = published?.first
            val runHandle = published?.second
            if (agent == null || runHandle == null) return@launch
            if (session.stopRequested || tasksById[session.taskId] !== session) {
                runner.stop()
                return@launch
            }
            session.runId = runHandle.id.value
            attachNotes(session)
            val subscription = agent.events.subscribe(object : RunSink {
                override fun event(e: RunEvent) {
                    session.recordEvent(e)
                    if (e is RunEvent.Media) session.screenshotIds = session.screenshotIds + e.mediaId
                    if (e is RunEvent.Activity) onTaskActivity(session, e)
                }
            })
            val stateJob = launch {
                agent.state.collect { state ->
                    session.stateFlow.value = state
                    reduceTask(session, state)
                }
            }
            try {
                val terminal = runHandle.await()
                session.stateFlow.value = terminal
                reduceTask(session, terminal)
            } catch (e: CancellationException) {
                // ChatState scope cancelled: the direct path also never
                // fires onFinished on this path; propagate as-is.
                throw e
            } catch (t: Throwable) {
                // Handle completed exceptionally == runner.start's
                // catch-Throwable onFinished(Failed(Model)) in direct runs.
                val failed = TaskState.Failed(t.message ?: "Model request failed.", FailKind.Model)
                session.stateFlow.value = failed
                reduceTask(session, failed)
            } finally {
                subscription.close()
                stateJob.cancel()
            }
        }
    }

    /**
     * Prior turns for a dispatched task, from the persisted store (Shiina's
     * child conversation opens on the parent desk turns; the core renders
     * desk turns specially). The current goal travels separately.
     */
    private fun buildPriorTurns(conversationId: String? = activeId): List<Turn> {
        // IMP-165: tasks see only the shown alternative of each branched
        // turn (see prepare); the tail window is taken after the filter.
        val all = store.turns(conversationId)
        val shown = if (conversationId != null && conversationId == activeId) {
            AltBranches.shownTurns(all, altBranches, altSelections)
        } else if (conversationId != null) {
            AltBranches.shownTurns(all, TurnAltStore.alternatives(appContext, conversationId), TurnAltStore.selections(appContext, conversationId))
        } else all
        return shown.takeLast(10)
    }

    // --- Shiina ChatReduce semantics, adapted to TaskCard/ChatItem UI state ---

    private fun reduceTask(session: TaskSession, s: TaskState) {
        // Session agent: a bound worker's live job paints into the chat it
        // answers (its own conversationId is the worker's, never this page).
        // Mirror the same reduction the open-page path runs below.
        if (session.workerId != null && isBoundHere(session.workerId) && !session.isLiveHere()) {
            reduceBoundWorkerTask(session, s)
            return
        }
        if (!session.isLiveHere()) {
            // User switched away: keep terminal persistence to the owning
            // conversation, but never paint cards/bubbles into the open page.
            when (s) {
                is TaskState.Succeeded -> finishTaskSucceeded(session, s.answer)
                is TaskState.Failed -> finishTaskFailed(session, s.reason)
                TaskState.Cancelled -> finishTaskCancelled(session)
                else -> Unit
            }
            return
        }
        when (s) {
            TaskState.Idle -> Unit
            is TaskState.Running -> {
                val progressText = when (val p = s.progress) {
                    is RunProgress.Task -> p.display.takeIf { it.isNotBlank() }
                    is RunProgress.Replay -> "Step ${p.step}/${p.total}"
                    is RunProgress.Batch -> "Batch of ${p.steps} steps"
                    is RunProgress.WaitingForApp -> "Waiting for ${p.app}"
                    null -> null
                }
                // IMP-105: a live sub-status (spawn_agent batch drain, model
                // retry countdown, model switch) outranks the outer label so
                // the card never freezes on the tool name; streamed preview
                // still wins below (it is the model's own words).
                val subText = s.subStatus?.text?.takeIf { it.isNotBlank() }
                val said = (s.narration ?: s.reason)?.takeIf { it.isNotBlank() }
                val preview = s.preview
                // ChatReduce: waiting for the model when there is no progress,
                // no tool and nothing said yet. A sub-status is progress too.
                session.thinkingNow = preview == null && s.tool == null && said == null && progressText == null && subText == null
                val label = subText ?: progressText ?: said
                if (label != null) session.liveLabel = label
                val shownPreview = preview?.trim().takeUnless { it.isNullOrEmpty() }
                if (shownPreview != null) {
                    session.thinkingNow = false
                    upsertTaskStream(session, shownPreview)
                }
                // preview == null (waiting for the model) or a tool step with no
                // streamed text keeps whatever bubble is already up: it is the
                // same live line, text swapped in place on the next preview,
                // dropped only at finishTaskCard / promoted at the terminal.
                if (session.cardId != null) {
                    updateTaskCard(session) { it.copy(phase = TaskPhase.Running, steps = liveSteps(session, TaskPhase.Running)) }
                } else if (s.tool != null) {
                    ensureTaskCard(session, TaskPhase.Running)
                }
                // A16: live Work item from the reducer (never when awaiting input).
                if (!needsAnswerFor(session)) emitWork(session, label ?: s.tool ?: "Working")
            }
            is TaskState.Held -> when {
                s.reason.queued -> {
                    session.thinkingNow = false
                    if (s.reason.why.isNotBlank()) session.liveLabel = s.reason.why
                    ensureTaskCard(session, TaskPhase.Queued)
                }
                s.reason.needsYou -> {
                    session.thinkingNow = false
                    ensureTaskCard(
                        session, TaskPhase.NeedsYou,
                        needTitle = s.reason.why.ifBlank { "Needs you" },
                    )
                }
                else -> {
                    // Still working (e.g. waiting for a seat): keep the card running.
                    session.thinkingNow = false
                    if (s.reason.why.isNotBlank()) session.liveLabel = s.reason.why
                    if (session.cardId != null) {
                        updateTaskCard(session) { it.copy(phase = TaskPhase.Running, steps = liveSteps(session, TaskPhase.Running)) }
                    }
                }
            }
            is TaskState.WaitingInput -> {
                session.thinkingNow = false
                ensureTaskCard(
                    session, TaskPhase.NeedsYou,
                    needTitle = "Needs your answer",
                    needBody = s.prompt,
                    needOptions = s.options.orEmpty(),
                    needPrimary = s.options?.lastOrNull(),
                )
            }
            is TaskState.WaitingConfirmation -> {
                session.thinkingNow = false
                val req = s.request
                // P73: "Allow for this task" only when the gate allows a
                // task-wide grant (non-money). Money actions always go
                // through takeover, never a task-wide confirmation.
                val money = req.action == com.example.shiina.core.safety.gate.IrrevAction.pay
                val body = buildList {
                    add("${req.action.name} · ${req.content}")
                    if (req.target.isNotBlank()) add(req.target)
                    req.amount?.let { add(it) }
                    if (req.app.isNotBlank()) add(req.app)
                }.joinToString("\n")
                ensureTaskCard(
                    session, TaskPhase.NeedsYou,
                    needTitle = "Needs your confirmation",
                    needBody = body,
                    needOptions = if (s.taskWide && !money) {
                        listOf("Refuse", "Allow this once", "Allow for this task")
                    } else {
                        listOf("Refuse", "Allow this once")
                    },
                    needPrimary = "Allow this once",
                )
            }
            is TaskState.WaitingTakeover -> {
                session.thinkingNow = false
                val body = buildList {
                    add(s.message)
                    s.item?.let { add(it) }
                    s.amount?.let { add(it) }
                    s.address?.let { add(it) }
                }.joinToString("\n")
                ensureTaskCard(
                    session, TaskPhase.NeedsYou,
                    needTitle = "Needs you",
                    needBody = body,
                    // P73 copy: "I'll handle it" → "Done" (HandBack complete).
                    needOptions = listOf("Skip", "I'll handle it"),
                    needPrimary = "I'll handle it",
                )
            }
            is TaskState.Succeeded -> { session.sources = s.sources; finishTaskSucceeded(session, s.answer) }
            is TaskState.Failed -> finishTaskFailed(session, s.reason)
            TaskState.Cancelled -> finishTaskCancelled(session)
        }
        refreshBusy()
    }

    /**
     * Session-agent reduction: a bound worker's job painting into the chat
     * it answers. Mirrors the open-page branches above (card, preview,
     * needs-you) without desk/report machinery — finish lands via
     * [mirrorBoundWorkerResult] + the canonical worker turn.
     */
    private fun reduceBoundWorkerTask(session: TaskSession, s: TaskState) {
        when (s) {
            TaskState.Idle -> Unit
            is TaskState.Running -> {
                val progressText = when (val p = s.progress) {
                    is RunProgress.Task -> p.display.takeIf { it.isNotBlank() }
                    is RunProgress.Replay -> "Step ${p.step}/${p.total}"
                    is RunProgress.Batch -> "Batch of ${p.steps} steps"
                    is RunProgress.WaitingForApp -> "Waiting for ${p.app}"
                    null -> null
                }
                val subText = s.subStatus?.text?.takeIf { it.isNotBlank() }
                val said = (s.narration ?: s.reason)?.takeIf { it.isNotBlank() }
                val preview = s.preview
                session.thinkingNow = preview == null && s.tool == null && said == null && progressText == null && subText == null
                val label = subText ?: progressText ?: said
                if (label != null) session.liveLabel = label
                val shownPreview = preview?.trim().takeUnless { it.isNullOrEmpty() }
                if (shownPreview != null) {
                    session.thinkingNow = false
                    upsertTaskStream(session, shownPreview)
                }
                if (session.cardId != null) {
                    updateTaskCard(session) { it.copy(phase = TaskPhase.Running, steps = liveSteps(session, TaskPhase.Running)) }
                } else if (s.tool != null) {
                    ensureTaskCard(session, TaskPhase.Running)
                }
            }
            is TaskState.Held -> when {
                s.reason.queued -> {
                    session.thinkingNow = false
                    if (s.reason.why.isNotBlank()) session.liveLabel = s.reason.why
                    ensureTaskCard(session, TaskPhase.Queued)
                }
                s.reason.needsYou -> {
                    session.thinkingNow = false
                    ensureTaskCard(session, TaskPhase.NeedsYou, needTitle = s.reason.why.ifBlank { "Needs you" })
                }
                else -> {
                    session.thinkingNow = false
                    if (s.reason.why.isNotBlank()) session.liveLabel = s.reason.why
                    if (session.cardId != null) {
                        updateTaskCard(session) { it.copy(phase = TaskPhase.Running, steps = liveSteps(session, TaskPhase.Running)) }
                    }
                }
            }
            is TaskState.WaitingInput -> {
                session.thinkingNow = false
                ensureTaskCard(
                    session, TaskPhase.NeedsYou,
                    needTitle = "Needs your answer",
                    needBody = s.prompt,
                    needOptions = s.options.orEmpty(),
                    needPrimary = s.options?.lastOrNull(),
                )
            }
            is TaskState.WaitingConfirmation -> {
                session.thinkingNow = false
                val req = s.request
                val money = req.action == com.example.shiina.core.safety.gate.IrrevAction.pay
                val body = buildList {
                    add("${req.action.name} · ${req.content}")
                    if (req.target.isNotBlank()) add(req.target)
                    req.amount?.let { add(it) }
                    if (req.app.isNotBlank()) add(req.app)
                }.joinToString("\n")
                ensureTaskCard(
                    session, TaskPhase.NeedsYou,
                    needTitle = "Needs your confirmation",
                    needBody = body,
                    needOptions = if (s.taskWide && !money) {
                        listOf("Refuse", "Allow this once", "Allow for this task")
                    } else {
                        listOf("Refuse", "Allow this once")
                    },
                    needPrimary = "Allow this once",
                )
            }
            is TaskState.WaitingTakeover -> {
                session.thinkingNow = false
                val body = buildList {
                    add(s.message)
                    s.item?.let { add(it) }
                    s.amount?.let { add(it) }
                    s.address?.let { add(it) }
                }.joinToString("\n")
                ensureTaskCard(
                    session, TaskPhase.NeedsYou,
                    needTitle = "Needs you",
                    needBody = body,
                    needOptions = listOf("Skip", "I'll handle it"),
                    needPrimary = "I'll handle it",
                )
            }
            is TaskState.Succeeded -> { session.sources = s.sources; finishTaskSucceeded(session, s.answer) }
            is TaskState.Failed -> finishTaskFailed(session, s.reason)
            TaskState.Cancelled -> finishTaskCancelled(session)
        }
        refreshBusy()
    }

    /**
     * Mirror a finished bound-worker job into every chat bound to that
     * worker: replace the send's pending STATUS row there with the
     * completed turn and paint/promote the answer bubble when that chat is
     * open. The worker conversation keeps its own canonical task turn
     * ([persistWorkerResult]); this is the session-agent copy.
     */
    private fun mirrorBoundWorkerResult(session: TaskSession, outcome: String, status: String, systemType: String?) {
        val workerId = session.workerId ?: return
        boundChatsFor(workerId).forEach { chatId ->
            if (chatId == workerId) return@forEach
            val pending = store.turns(chatId).lastOrNull {
                it.status == DeskTurn.STATUS && it.outcome.isEmpty() && it.userText == session.words
            }
            val landed = Turn(
                userText = session.words,
                outcome = outcome,
                // Worker task status (succeeded/failed/cancelled): renderTurns
                // restores it as a task turn + collapsed card, like the
                // canonical worker turn — not a desk STATUS row.
                status = status,
                runId = session.runId,
                atMs = System.currentTimeMillis(),
                deskTasks = listOf(session.taskId),
                outcomeSystemType = systemType,
                keptPage = keptPageHost(),
                audios = session.audios,
                photos = session.photos,
                videos = session.videos,
                steers = session.steerWords.toList(),
            )
            if (pending != null && pending.atMs != null) {
                val replaced = store.removeTurnAt(chatId) {
                    it.status == DeskTurn.STATUS && it.outcome.isEmpty() && it.atMs == pending.atMs && it.userText == session.words
                }
                if (replaced) store.appendTurn(chatId, landed.copy(atMs = pending.atMs)) else store.appendTurn(chatId, landed)
            } else {
                store.appendTurn(chatId, landed)
            }
            if (chatId == activeId) {
                val bubble = ChatMsg(
                    role = Role.Assistant, text = outcome, timeMs = System.currentTimeMillis(),
                    audios = session.audios, videos = session.videos,
                    hasScreenshot = session.photos.isNotEmpty(),
                    evidence = evidenceSource(session.events.toList()),
                    evidenceTaskId = session.taskId,
                    isError = systemType == "failed",
                )
                if (!promoteTaskStream(session, bubble)) {
                    items += ChatItem.Msg(bubble)
                    session.resultMsgId = bubble.id
                }
                speakReply(outcome)
            }
        }
    }

    private fun onTaskActivity(session: TaskSession, a: RunEvent.Activity) {
        val label = a.label.ifBlank { a.kind }
        val step = TaskStep(
            label = if (a.target.isNullOrBlank()) label else "$label · ${a.target}",
            state = if (a.failed) StepState.Failed else StepState.Done,
        )
        // Record the step even while this conversation is in the background,
        // so the card rebuilt on return shows the whole run; only the UI
        // painting below is for the open page.
        if (session.steps.lastOrNull() != step) session.steps += step
        if (session.workerId != null && isBoundHere(session.workerId) && !session.isLiveHere()) {
            if (session.cardId != null && !needsAnswerFor(session)) {
                updateTaskCard(session) { it.copy(phase = TaskPhase.Running, steps = liveSteps(session, TaskPhase.Running)) }
            } else if (session.cardId == null) {
                ensureTaskCard(session, TaskPhase.Running)
            }
            return
        }
        if (!session.isLiveHere()) return
        if (session.cardId != null && !needsAnswerFor(session)) {
            updateTaskCard(session) { it.copy(phase = TaskPhase.Running, steps = liveSteps(session, TaskPhase.Running)) }
        } else if (session.cardId == null) {
            ensureTaskCard(session, TaskPhase.Running)
        }
        if (!needsAnswerFor(session)) emitWork(session, step.label)
    }

    /**
     * A16/P71: one live Work item per running task, updated in place; removed
     * on finish. Shown only before the task card exists: once the card is in
     * the list it is the single progress visualization, and emitting a Work
     * row under it duplicated the same label/elapsed.
     */
    private fun emitWork(session: TaskSession, label: String) {
        if (taskCardIndex(session) >= 0) { removeWork(session); return }
        val work = ChatItem.Work(label, session.steps.toList(), elapsed, session.taskId)
        val idx = items.indexOfLast { it is ChatItem.Work && it.taskId == session.taskId }
        if (idx >= 0) items[idx] = work else { items += work; session.workPresent = true }
    }

    private fun removeWork(session: TaskSession) {
        val idx = items.indexOfLast { it is ChatItem.Work && it.taskId == session.taskId }
        if (idx >= 0) items.removeAt(idx)
        session.workPresent = false
    }

    private fun needsAnswerFor(session: TaskSession): Boolean =
        session.stateFlow.value.let {
            it is TaskState.WaitingInput || it is TaskState.WaitingConfirmation || it is TaskState.WaitingTakeover
        }

    private fun finishTaskSucceeded(session: TaskSession, answer: String) {
        if (session.finished) return
        session.finished = true
        session.thinkingNow = false
        // P66: stamp the browser store's kept page host onto the card when a
        // page is still kept open (copy() in finishTaskCard preserves it).
        val kept = keptPageHost()
        if (kept != null) {
            val idx = taskCardIndex(session)
            if (idx >= 0) {
                val card = (items[idx] as ChatItem.Task).card
                items[idx] = ChatItem.Task(card.copy(keptPage = kept))
            }
        }
        finishTaskCard(session, TaskPhase.Done)
        // Persistent worker job: no front-desk report — the job's own task
        // turn in the worker conversation IS the record (and next job's seed).
        if (session.workerId != null) {
            persistWorkerResult(session, answer, "succeeded", "succeeded")
            mirrorBoundWorkerResult(session, answer, "succeeded", "succeeded")
            promoteNextWorkerJob(session.workerId)
            refreshBusy()
            return
        }
        // The answer itself arrives as a FrontDesk report (deliverReport ->
        // resultReport, verbatim under the turns lock), which promotes the live
        // bubble in place. Only a task the desk is not tracking has no report
        // coming; speak it here instead. If the front desk tracks it but never
        // reports (blank answer), drop the stale preview rather than leaving it.
        if (frontDesk?.tracks(session.taskId) != true) {
            resultReport(session.taskId, answer, session.conversationId, session.generation, systemType = "succeeded")
        } else if (answer.isBlank()) {
            removeTaskStream(session)
        }
        refreshBusy()
    }

    private fun finishTaskFailed(session: TaskSession, reason: String) {
        if (session.finished) return
        session.finished = true
        session.thinkingNow = false
        finishTaskCard(session, TaskPhase.Failed)
        // Persistent worker job: persist as its own task turn (see Succeeded).
        if (session.workerId != null) {
            val text = if (reason.isBlank()) "Not finished" else "Not finished\n$reason"
            persistWorkerResult(session, text, "failed", "failed")
            mirrorBoundWorkerResult(session, text, "failed", "failed")
            promoteNextWorkerJob(session.workerId)
            refreshBusy()
            return
        }
        if (frontDesk?.tracks(session.taskId) != true) {
            val text = if (reason.isBlank()) "Not finished" else "Not finished\n$reason"
            if (session.isLiveHere()) {
                // finishTaskCard(Failed) already dropped the live preview, so
                // this appends a fresh result bubble (previous behaviour).
                val bubble = ChatMsg(role = Role.Assistant, text = text, timeMs = System.currentTimeMillis(), isError = true)
                items += ChatItem.Msg(bubble)
                session.resultMsgId = bubble.id
            }
            // IMP-153: carry the session's generated media onto the stored
            // report turn (like resultReport) so a photo/audio/video from a
            // failed run stays downloadable after a chat switch.
            persist(
                Turn("", text, DeskTurn.REPORT_STATUS, runId = newDeskRunId(),
                    atMs = System.currentTimeMillis(), deskTasks = listOf(session.taskId),
                    outcomeSystemType = "failed", audios = session.audios, photos = session.photos, videos = session.videos),
                session.conversationId,
            )
            recordAltFromSession(session, session.conversationId)
        }
        refreshBusy()
    }

    /**
     * IMP-165: records a finished task branch at finish. A branched session
     * (origin >= 0) merges its freshly persisted REPORT turn into its
     * pending STATUS row (see [mergeReportIntoPending]), so the pair lands
     * as ONE stored turn — a sibling of the origin group, exactly like the
     * desk path's persistCompletion. Without a mergeable pending row the
     * report index itself becomes the sibling. Workers never branch.
     */
    private fun recordAltFromSession(session: TaskSession?, conversationId: String?) {
        val origin = session?.altOriginTurnIndex ?: -1
        val convId = conversationId ?: session?.conversationId ?: return
        if (origin < 0 || session?.workerId != null) return
        val landedUser = mergeReportIntoPending(session, convId)
        val landed = if (landedUser >= 0) landedUser else store.turns(convId).lastIndex
        if (landed > origin && landed >= 0) {
            TurnAltStore.recordAlternative(appContext, convId, origin, landed)
            if (convId == activeId) refreshAltBranches()
        }
    }

    /**
     * IMP-165: when a branched task's REPORT turn just landed as the store
     * tail and its send left a pending STATUS row, fold that report into
     * the pending row in place (user words + answer in one turn, task-id
     * preserved) and drop the tail report. Returns the pending index, or
     * -1 when there is nothing mergeable (plain sends, tracked desk tasks
     * whose pending row was already consumed, indices out of range).
     * Mirrors [persistCompletion]'s replace-the-pending-row semantics so
     * shownTurns hides the whole edited/regenerated pair as one unit.
     */
    private fun mergeReportIntoPending(session: TaskSession?, conversationId: String): Int {
        val pendingIdx = session?.altPendingTurnIndex ?: -1
        if (pendingIdx < 0) return -1
        val turns = store.turns(conversationId)
        val landedIdx = turns.lastIndex
        if (landedIdx <= pendingIdx) return -1
        val pending = turns.getOrNull(pendingIdx) ?: return -1
        val report = turns[landedIdx]
        if (pending.status != DeskTurn.STATUS || pending.outcome.isNotEmpty()) return -1
        if (report.status != DeskTurn.REPORT_STATUS) return -1
        val merged = pending.copy(
            outcome = report.outcome,
            status = report.status,
            note = report.note,
            runId = report.runId,
            deskTasks = report.deskTasks,
            outcomeSystemType = report.outcomeSystemType,
            keptPage = report.keptPage,
            audios = report.audios,
            photos = report.photos,
            videos = report.videos,
            memoryNotes = report.memoryNotes,
            usedMemory = report.usedMemory,
            skillNotes = report.skillNotes,
            miniapps = report.miniapps,
            atMs = pending.atMs ?: report.atMs,
        )
        if (!store.replaceTurn(conversationId, pendingIdx, merged)) return -1
        // Drop the now-redundant tail REPORT (it is the last turn just landed).
        store.removeTurnAt(conversationId) { it === report } ||
            store.removeTurnAt(conversationId) {
                it.status == DeskTurn.REPORT_STATUS && it.deskTasks == report.deskTasks &&
                    it.outcome == report.outcome && it.atMs == report.atMs
            }
        return pendingIdx
    }

    private fun finishTaskCancelled(session: TaskSession) {
        if (session.finished) return
        session.finished = true
        session.thinkingNow = false
        finishTaskCard(session, TaskPhase.Cancelled)
        // Persistent worker job: still recorded — the next job must know this
        // one was stopped partway (stop summary when the runner wrote one).
        if (session.workerId != null) {
            val account = session.runner?.loop?.stopSummaryText?.takeIf { it.isNotBlank() }
            persistWorkerResult(session, account ?: "Cancelled", "cancelled", "cancelled")
            mirrorBoundWorkerResult(session, account ?: "Cancelled", "cancelled", "cancelled")
            promoteNextWorkerJob(session.workerId)
            refreshBusy()
            return
        }
        // Shiina: a user-stopped task with no final note says nothing in chat;
        // the cancelled card is the whole of it.
        refreshBusy()
    }

    private fun refreshBusy() {
        val deskActive = replies.any { it.isActive }
        // Busy/thinking describe the OPEN conversation: a task still running
        // in a background conversation must not light this page's composer.
        val anyTask = tasksById.values.any { !it.finished && it.inActiveConversation() }
        val nowWorking = deskActive || anyTask
        working = nowWorking
        if (nowWorking && tickerJob?.isActive != true) {
            elapsed = 0
            tickerJob = scope.launch {
                while (working) { delay(1000); elapsed++; syncPipGate() }
            }
        }
        thinking = (deskActive && !deskStreaming) || tasksById.values.any { it.thinkingNow && it.inActiveConversation() }
        needsAnswer = waitingTask() != null
        workingConversationIds = tasksById.values
            .filter { !it.finished }
            .mapNotNull { it.conversationId }
            .toSet() + backgroundJobs
            .filter { it.job.isActive }
            .map { it.conversationId }
            .toSet()
        if (!nowWorking) {
            tickerJob?.cancel()
            tickerJob = null
            elapsed = 0
        }
        syncPipGate()
    }

    /**
     * Mika PipUi gate (ChatSession.gated): the pin offer (and, once pinned,
     * the PiP) appears only once the tracked task's screen has actually
     * opened — a live virtual-screen
     * frame, or a newly opened web page, arriving after the task started —
     * so chat and sandbox command tasks never launch it. [pipClosed] is the
     * user's collapse latch: it holds for this task (a needs-you transition
     * never reopens it) and resets when the next task is tracked. While no
     * task is tracked the latches are kept, so a flicker between steps of
     * one run cannot pop a collapsed PiP back open.
     */
    private fun syncPipGate() {
        val session = runningTask() ?: return
        val id = session.taskId
        val host = runCatching {
            com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(appContext)
        }.getOrNull()
        val page = runCatching {
            com.example.shiina.browser.BrowserStore.of(appContext).currentTab?.url?.value
        }.getOrNull()
        if (id != pipTaskId) {
            pipTaskId = id
            pipScreenSeen = false
            pipClosed = false
            pinnedTaskId = null
            pipFrameAtStart = host?.frames?.value
            pipPageAtStart = page
            return
        }
        if (pipScreenSeen) return
        val frame = host?.frames?.value
        val keptPage = runCatching {
            com.example.shiina.browser.BrowserStore.of(appContext).keptPage.value
        }.getOrNull()
        // A screen exists for this task when: the virtual display produced a
        // new frame, the browser moved to a new page, a web task kept its
        // page, or the task has already acted/observed on a screen. The last
        // two matter because frame/URL identity alone misses real cases: the
        // a11y main-screen path produces no virtual frames at all, and a
        // stable URL (e.g. a homepage) never "changes".
        val screenActivity = session.events.any {
            it is RunEvent.Activity && (it.kind == "act" || it.kind == "observe")
        }
        val frameChanged = frame != null && frame !== pipFrameAtStart
        val pageChanged = !page.isNullOrBlank() && page != pipPageAtStart
        if (frameChanged || pageChanged || keptPage != null || screenActivity) {
            pipScreenSeen = true
        }
    }

    private fun upsertTaskStream(session: TaskSession, text: String) {
        if (session.finished) return
        val idx = session.streamId?.let { id -> items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id } } ?: -1
        if (idx >= 0) {
            val m = (items[idx] as ChatItem.Msg).msg
            items[idx] = ChatItem.Msg(m.copy(text = text))
        } else {
            val m = ChatMsg(role = Role.Assistant, text = text, timeMs = System.currentTimeMillis())
            session.streamId = m.id
            session.streamLive = true
            // Put the live line before the task card (which is appended below), so its
            // place is stable across steps and matches restored order (answer, then card).
            val cardIdx = session.cardId?.let { cid -> items.indexOfFirst { it is ChatItem.Task && it.card.id == cid } } ?: -1
            if (cardIdx >= 0) items.add(cardIdx, ChatItem.Msg(m)) else items += ChatItem.Msg(m)
        }
    }

    private fun removeTaskStream(session: TaskSession) {
        val id = session.streamId ?: return
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
        if (idx >= 0) items.removeAt(idx)
        session.streamId = null
        session.streamLive = false
    }

    /** The live preview bubble's index, or -1. */
    private fun streamIndex(session: TaskSession): Int =
        session.streamId?.let { id -> items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id } } ?: -1

    /**
     * Terminal text replaces the live preview in place (same bubble/id/position,
     * with the result metadata), so the final answer never spawns a second box
     * below the card. Returns true when a live bubble was reused.
     */
    private fun promoteTaskStream(session: TaskSession, msg: ChatMsg): Boolean {
        if (!session.streamLive) return false
        val idx = streamIndex(session)
        if (idx < 0) return false
        items[idx] = ChatItem.Msg(msg.copy(id = (items[idx] as ChatItem.Msg).msg.id))
        session.streamLive = false
        session.resultMsgId = items[idx].let { (it as ChatItem.Msg).msg.id }
        return true
    }

    private fun liveSteps(session: TaskSession, phase: TaskPhase): List<TaskStep> {
        if (session.steps.isEmpty()) {
            val label = when (phase) {
                TaskPhase.NeedsYou -> "Waiting for you"
                TaskPhase.Queued -> session.liveLabel ?: "Queued"
                else -> session.liveLabel ?: "Working"
            }
            return listOf(TaskStep(label, StepState.Current))
        }
        return when (phase) {
            TaskPhase.NeedsYou -> session.steps.toList() + TaskStep("Waiting for you", StepState.Current)
            else -> session.steps.mapIndexed { idx, step ->
                if (idx == session.steps.lastIndex && step.state != StepState.Failed) {
                    step.copy(state = StepState.Current)
                } else step
            }
        }
    }

    private fun finalSteps(session: TaskSession, phase: TaskPhase): List<TaskStep> = session.steps.map { step ->
        when {
            phase == TaskPhase.Failed && step.state == StepState.Current -> step.copy(state = StepState.Failed)
            phase != TaskPhase.Failed && step.state != StepState.Failed -> step.copy(state = StepState.Done)
            else -> step
        }
    }

    private fun taskCardIndex(session: TaskSession): Int =
        items.indexOfFirst { it is ChatItem.Task && it.card.id == session.cardId }

    private fun updateTaskCard(session: TaskSession, transform: (TaskCard) -> TaskCard) {
        val idx = taskCardIndex(session)
        if (idx < 0) return
        val card = (items[idx] as ChatItem.Task).card
        items[idx] = ChatItem.Task(transform(card).copy(elapsedSeconds = elapsed))
    }

    private fun ensureTaskCard(
        session: TaskSession,
        phase: TaskPhase,
        needTitle: String? = null,
        needBody: String? = null,
        needOptions: List<String> = emptyList(),
        needPrimary: String? = null,
    ) {
        // The card supersedes the slim Work row in every phase.
        removeWork(session)
        val idx = taskCardIndex(session)
        if (idx >= 0) {
            val card = (items[idx] as ChatItem.Task).card
            items[idx] = ChatItem.Task(
                card.copy(
                    phase = phase,
                    steps = liveSteps(session, phase),
                    elapsedSeconds = elapsed,
                    needTitle = needTitle ?: card.needTitle,
                    needBody = needBody ?: card.needBody,
                    needOptions = needOptions.ifEmpty { card.needOptions },
                    needPrimary = needPrimary ?: card.needPrimary,
                    runId = session.runId,
                    sources = session.sources,
                    screenshotIds = session.screenshotIds,
                    audios = session.audios,
                    videos = session.videos,
                    origin = session.origin,
                )
            )
            return
        }
        val card = TaskCard(
            id = session.taskId,
            title = session.title.ifBlank { "Do the task" },
            phase = phase,
            steps = liveSteps(session, phase),
            elapsedSeconds = elapsed,
            needTitle = needTitle,
            needBody = needBody,
            needOptions = needOptions,
            needPrimary = needPrimary,
            timeMs = System.currentTimeMillis(),
            runId = session.runId,
            sources = session.sources,
            screenshotIds = session.screenshotIds,
            audios = session.audios,
            videos = session.videos,
            origin = session.origin,
        )
        session.cardId = card.id
        items += ChatItem.Task(card)
    }

    private fun finishTaskCard(session: TaskSession, phase: TaskPhase) {
        removeWork(session)
        // Drop the live preview bubble on cancelled/tracked-failed finishes
        // (no terminal text will reuse it: cancelled says nothing in chat,
        // a tracked failure is explained by the desk notice bubble). A Done
        // finish keeps it live until resultReport promotes it in place.
        if (session.streamLive && phase != TaskPhase.Done) removeTaskStream(session)
        val idx = taskCardIndex(session)
        if (idx >= 0) {
            val card = (items[idx] as ChatItem.Task).card
            items[idx] = ChatItem.Task(
                card.copy(
                    phase = phase,
                    expanded = false,
                    elapsedSeconds = elapsed,
                    steps = finalSteps(session, phase),
                    needTitle = null,
                    needBody = null,
                    needOptions = emptyList(),
                    needPrimary = null,
                    runId = session.runId,
                    sources = session.sources,
                    screenshotIds = session.screenshotIds,
                    audios = session.audios,
                    videos = session.videos,
                    origin = session.origin,
                )
            )
        }
        session.cardId = null
        flushQueuedSteers()
        // NOTE: no worker promotion here — the next queued job must be seeded
        // with this job's persisted result turn, which the finish paths write
        // right after this (see persistWorkerResult callers).
    }

    /** Card option tap, dispatched to whatever the loop is actually waiting on. */
    fun resolveNeed(option: String) {
        // Session agent: a bound worker's live card paints in this chat, so
        // its buttons answer the worker (waitingTaskIn excludes it — typed
        // sends route through routeSentTurn's bound branch instead).
        boundWorkerId?.let { wid ->
            val s = workerSession(wid)
            if (s != null && needsAnswerFor(s)) {
                resolveNeedFor(s, option)
                return
            }
        }
        resolveNeedFor(waitingTask(), option)
    }

    /**
     * Worker-page card option tap: the same dispatch as [resolveNeed], but
     * scoped to the worker's own live session (the open-conversation
     * [waitingTask] can never see a worker job).
     */
    fun workerResolveNeed(workerId: String, option: String) {
        resolveNeedFor(workerSession(workerId), option)
    }

    private fun resolveNeedFor(session: TaskSession?, option: String) {
        val r = session?.runner
        if (session == null || r == null) {
            // A7: no live task backs this tap, so no card is settled — the
            // loop's own reduction is the only path that settles a card.
            refreshBusy()
            return
        }
        scope.launch {
            val askId = r.activeAskId()
            val receipt = when (session.stateFlow.value) {
                is TaskState.WaitingInput -> r.send(RunInput.Answer(option, askId))
                is TaskState.WaitingConfirmation -> r.send(
                    RunInput.Confirm(
                        when {
                            option.contains("for this task", ignoreCase = true) -> ConfirmChoice.Task
                            option.startsWith("Allow") -> ConfirmChoice.Once
                            else -> ConfirmChoice.Deny
                        },
                        askId,
                    )
                )
                is TaskState.WaitingTakeover -> r.send(
                    RunInput.HandBack(
                        HandBack(if (option == "Skip") HandBackOutcome.skipped else HandBackOutcome.complete),
                        askId,
                    )
                )
                else -> InputReceipt.NoPendingInteraction
            }
            if (receipt == InputReceipt.Accepted) {
                session.thinkingNow = false
                if (session.workerId != null) session.steerWords += option
                bumpWorkerRevision()
                refreshBusy()
            }
            // NoPendingInteraction (e.g. the ask already timed out): the loop's
            // own reduction settles the card; typed words still steer.
        }
    }

    /**
     * The worker's live job as a card for its page (worker sessions never
     * paint into the open chat's [items], so the page builds the card from
     * the session's current state — same phase/need mapping reduceTask uses).
     */
    fun workerLiveCard(workerId: String): TaskCard? {
        val session = workerSession(workerId) ?: return null
        val phase = when (val st = session.stateFlow.value) {
            is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover ->
                TaskPhase.NeedsYou
            is TaskState.Held -> if (st.reason.queued) TaskPhase.Queued else TaskPhase.Running
            else -> TaskPhase.Running
        }
        val need = when (val st = session.stateFlow.value) {
            is TaskState.WaitingInput -> Triple(
                "Needs your answer", st.prompt,
                st.options.orEmpty(),
            )
            is TaskState.WaitingConfirmation -> {
                val req = st.request
                val money = req.action == com.example.shiina.core.safety.gate.IrrevAction.pay
                Triple(
                    "Needs your confirmation",
                    buildList {
                        add("${req.action.name} · ${req.content}")
                        if (req.target.isNotBlank()) add(req.target)
                        req.amount?.let { add(it) }
                        if (req.app.isNotBlank()) add(req.app)
                    }.joinToString("\n"),
                    if (st.taskWide && !money) listOf("Refuse", "Allow this once", "Allow for this task")
                    else listOf("Refuse", "Allow this once"),
                )
            }
            is TaskState.WaitingTakeover -> Triple(
                "Needs you",
                buildList {
                    add(st.message)
                    st.item?.let { add(it) }
                    st.amount?.let { add(it) }
                    st.address?.let { add(it) }
                }.joinToString("\n"),
                listOf("Skip", "I'll handle it"),
            )
            else -> Triple<String?, String?, List<String>>(null, null, emptyList())
        }
        return TaskCard(
            id = session.taskId,
            title = session.title.ifBlank { "Do the task" },
            phase = phase,
            steps = liveSteps(session, phase),
            elapsedSeconds = elapsed,
            needTitle = need.first,
            needBody = need.second,
            needOptions = need.third,
            needPrimary = need.third.lastOrNull(),
            runId = session.runId,
            sources = session.sources,
            screenshotIds = session.screenshotIds,
            audios = session.audios,
            videos = session.videos,
            origin = session.origin,
        )
    }

    /** Shiina ChatDesk.stopAll, scoped to the open conversation: stop its desk speech and its tasks (background conversations keep running). */
    fun stop() {
        runCatching {
            val vib = appContext.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            vib?.vibrate(android.os.VibrationEffect.createOneShot(30L, 70))
        }
        stopReplies()
        tasksById.values.filter { !it.finished && it.inActiveConversation() }.forEach { it.stopRequested = true; it.runner?.stop() }
        refreshBusy()
    }

    /**
     * Stop ONE task by id (its card's Stop, the DeskPill Stop): only that
     * session's runner is stopped — sibling tasks in this conversation, the
     * desk's own speech, and background conversations are untouched. A
     * service-created runner claimed after the stop is stopped on claim
     * (stopRequested is checked in bridgeServiceRunner/awaitServiceClaim).
     */
    fun stopTask(taskId: String) {
        runCatching {
            val vib = appContext.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            vib?.vibrate(android.os.VibrationEffect.createOneShot(30L, 70))
        }
        val s = tasksById[taskId] ?: return
        if (s.finished) return
        s.stopRequested = true
        s.runner?.stop()
        refreshBusy()
    }

    /**
     * Quit path: the app is closing, so every conversation's work stops, not
     * just the open one. Sessions stay listed so a cancelled card does not
     * vanish mid-teardown; their runners are already stopping.
     */
    fun stopEverything() {
        stopReplies()
        backgroundJobs.toList().forEach { it.job.cancel(Stopped()) }
        tasksById.values.filter { !it.finished }.forEach { it.stopRequested = true; it.runner?.stop() }
        refreshBusy()
    }

    // --- Persistent workers (docs/design-worker-sessions.md) ---

    /** What a send to a worker did: started a job, answered/steered the live one, or queued as the next job. */
    enum class WorkerSend { Started, Answered, Steered, Queued, NoModel, Blank }

    /**
     * Live status of one worker for the Workers page: idle (no live job),
     * running (with the current step label), needs-you (waiting on the
     * user), or queued jobs waiting behind the live one.
     */
    sealed interface WorkerStatus {
        data object Idle : WorkerStatus
        data class Running(val label: String) : WorkerStatus
        data object NeedsYou : WorkerStatus
        data class Queued(val count: Int) : WorkerStatus
    }

    /** True while [workerId] has a live job (the Workers page's only session probe — [TaskSession] stays private). */
    fun hasLiveWorkerJob(workerId: String): Boolean = workerSession(workerId) != null

    /** The worker's live job session, or null when it has none (never run, or finished and replaced). */
    private fun workerSession(workerId: String): TaskSession? =
        workerSessions[workerId]?.takeIf { !it.finished }

    /** Status line for [workerId] (see [WorkerStatus]); queued is reported only while a job is live. */
    fun workerStatus(workerId: String): WorkerStatus {
        val queued = queuedWorkerJobs(workerId).size
        val s = workerSession(workerId)
        return when {
            s == null -> if (queued > 0) WorkerStatus.Queued(queued) else WorkerStatus.Idle
            s.stateFlow.value.let {
                it is TaskState.WaitingInput || it is TaskState.WaitingConfirmation || it is TaskState.WaitingTakeover
            } -> WorkerStatus.NeedsYou
            else -> WorkerStatus.Running(s.liveLabel ?: s.steps.lastOrNull()?.label ?: "Working")
        }
    }

    /** Queued next jobs for [workerId], in order (worker-owned durable items, then any RAM fallback). */
    fun queuedWorkerJobs(workerId: String): List<String> =
        workerQueue().pendingFor(workerId).map { it.text } + workerQueuedRam[workerId].orEmpty()

    /**
     * Send [text] to worker [workerId]. All actions are possible, routed
     * by the live job's state:
     * - idle → start a new job, seeded with the worker's whole transcript;
     * - waiting for an answer → answer it;
     * - running/held (or waiting on a confirmation the typed words cannot
     *   settle) → steer it; a steer the finishing loop refuses queues;
     * - otherwise → queue as the next job (persistent follow-up queue).
     *
     * One live run per worker, always: a second simultaneous run against
     * one transcript is never started here.
     */
    fun sendToWorker(workerId: String, text: String): WorkerSend {
        val words = text.trim()
        if (words.isEmpty()) return WorkerSend.Blank
        val live = workerSession(workerId)
        if (live == null) {
            return if (startWorkerJob(workerId, words)) WorkerSend.Started else WorkerSend.NoModel
        }
        val r = live.runner
        if (r == null) {
            queueWorkerJob(workerId, words)
            return WorkerSend.Queued
        }
        val st = live.stateFlow.value
        scope.launch {
            val receipt = if (st is TaskState.WaitingInput) {
                r.send(RunInput.Answer(words, r.activeAskId()))
            } else {
                r.send(RunInput.Steer(UUID.randomUUID().toString(), words))
            }
            when (receipt) {
                InputReceipt.Accepted -> {
                    live.steerWords += words
                    bumpWorkerRevision()
                }
                InputReceipt.NextTask, InputReceipt.Closed -> {
                    // The run is finishing: the words become the next job.
                    queueWorkerJob(workerId, words)
                    promoteNextWorkerJob(workerId)
                }
                InputReceipt.NoPendingInteraction -> {
                    // Waiting on a confirmation/takeover typed words cannot
                    // settle: steer instead; if the loop refuses, queue.
                    val retry = r.send(RunInput.Steer(UUID.randomUUID().toString(), words))
                    if (retry == InputReceipt.Accepted) {
                        live.steerWords += words
                        bumpWorkerRevision()
                    } else {
                        queueWorkerJob(workerId, words)
                        promoteNextWorkerJob(workerId)
                    }
                }
            }
        }
        return if (st is TaskState.WaitingInput) WorkerSend.Answered else WorkerSend.Steered
    }

    /** Interrupt the worker's live job only (never its queued jobs, never other workers). */
    fun stopWorker(workerId: String) {
        workerSession(workerId)?.let { stopTask(it.taskId) }
    }

    /** Drop one queued next job by index (the Workers page chips; index spans durable then RAM). */
    fun cancelQueuedWorkerJob(workerId: String, index: Int) {
        val durable = workerQueue().pendingFor(workerId)
        if (index in durable.indices) {
            workerQueue().cancel(durable[index].id)
        } else {
            val ramIndex = index - durable.size
            val ram = workerQueuedRam[workerId]
            if (ram != null && ramIndex in ram.indices) ram.removeAt(ramIndex)
        }
        bumpWorkerRevision()
    }

    private fun workerQueue(): FollowUpQueue = workerQueueInstance

    /** RAM fallback, used only if the durable worker queue persist fails (rare). */
    private val workerQueuedRam = mutableMapOf<String, MutableList<String>>()

    /** Drop any queued next jobs for [workerId] (worker deleted) from the worker queue and RAM. */
    fun dropWorkerRamQueue(workerId: String) {
        workerQueue().dropConversation(workerId)
        workerQueuedRam.remove(workerId)
        bumpWorkerRevision()
    }

    /** Persist [words] as the worker's next job (worker-owned durable queue; RAM only if the write fails). */
    private fun queueWorkerJob(workerId: String, words: String) {
        val ok = workerQueue().add(
            QueuedFollowUp(
                id = UUID.randomUUID().toString(),
                conversationId = workerId,
                text = words,
                createdAt = System.currentTimeMillis(),
                source = com.example.shiina.core.run.QueuedSource.Explicit,
                workerOwned = true,
            )
        )
        if (!ok) {
            DiagLog.error("ShiinaWorkers", "worker queue persist failed for $workerId; holding in RAM")
            workerQueuedRam.getOrPut(workerId) { mutableListOf() } += words
        }
        bumpWorkerRevision()
    }

    /**
     * Start the worker's earliest queued job when it has no live run.
     * Called at every job finish (finishTaskCard) and after a refused
     * steer. Strict FIFO: exactly one job is claimed.
     */
    private fun promoteNextWorkerJob(workerId: String) {
        if (workerSession(workerId) != null) return
        val queue = workerQueue()
        val claimed = queue.claimNext(
            isFree = { it != workerId || workerSession(it) == null },
            onlyConversation = workerId,
            includeWorkerOwned = true,
        ).firstOrNull()
        if (claimed != null) {
            if (startWorkerJob(workerId, claimed.text)) {
                queue.remove(claimed.id)
                return
            }
            // No model: unclaim in place (add replaces by id, keeps position) and stop.
            queue.add(
                QueuedFollowUp(
                    id = claimed.id,
                    conversationId = workerId,
                    text = claimed.text,
                    createdAt = claimed.createdAt,
                    source = claimed.source,
                    workerOwned = true,
                )
            )
            bumpWorkerRevision()
            return
        }
        val ram = workerQueuedRam[workerId]
        if (!ram.isNullOrEmpty()) {
            val next = ram.removeAt(0)
            if (!startWorkerJob(workerId, next)) {
                ram.add(0, next)
            }
            bumpWorkerRevision()
        }
    }

    /**
     * Resume queued worker jobs (app foreground / process start): for every
     * registered worker with no live run, promote its earliest queued job.
     * Queued jobs queued while the app was backgrounded run here, in
     * registry order — never via the TaskService drain, which skips
     * worker-owned items.
     */
    fun promoteQueuedWorkerJobs() {
        WorkerStore.load(appContext).forEach { promoteNextWorkerJob(it.id) }
    }

    /**
     * Start one worker job now: a direct runner (no TaskService claim —
     * the router already owns the one-live-run rule), seeded with the
     * worker conversation's recent stored turns (capped — the full
     * transcript compounded input cost on every job). False when no model
     * is configured (nothing is persisted; the caller queues/retries).
     */
    private fun startWorkerJob(workerId: String, words: String): Boolean {
        val resolved = resolveForSend(workerId) ?: return false
        val session = TaskSession(
            UUID.randomUUID().toString(),
            title = words.lineSequence().firstOrNull()?.trim()?.take(60).orEmpty().ifBlank { "Task" },
            words = words,
            conversationId = workerId,
            generation = turnGeneration,
            workerId = workerId,
        )
        tasksById[session.taskId] = session
        workerSessions[workerId] = session
        val metered = meteredModel(resolved)
        // Cap seeding at the most recent turns: fullHistory renders every
        // seeded turn whole and unbounded, so an ever-growing worker
        // transcript re-sent on each job. The stored transcript itself is
        // untouched (the Workers page still shows it all); only the model
        // seed is windowed. Older jobs remain in the conversation record.
        val priorTurns = cappedPriorTurns(store.turns(workerId), MAX_WORKER_SEED_TURNS)
        val r = ChatLoopRunner(
            scope, appContext, sandbox = sandbox, conversationId = workerId,
            onGeneratedAudio = { a -> session.audios = session.audios + a },
            onGeneratedPhoto = { p -> session.photos = session.photos + p },
            onGeneratedVideo = { v -> session.videos = session.videos + v },
            conversationMeter = meterFor(workerId),
            attendance = com.example.shiina.core.run.Attendance.Unattended,
            fullHistory = true,
        )
        session.runner = r
        bumpWorkerRevision()
        refreshBusy()
        r.start(
            model = metered,
            goal = words,
            priorTurns = priorTurns,
            onState = { session.stateFlow.value = it; reduceTask(session, it); bumpWorkerRevision() },
            onActivity = { onTaskActivity(session, it) },
            onFinished = { session.stateFlow.value = it; reduceTask(session, it) },
            onEvent = { e ->
                session.recordEvent(e)
                if (e is RunEvent.Media) session.screenshotIds = session.screenshotIds + e.mediaId
            },
            onRunId = { session.runId = it; attachNotes(session) },
        )
        return true
    }

    /**
     * Persist a finished worker job as ONE task turn in the worker
     * conversation (the job's words + its outcome), so the next job is
     * seeded with it and the worker page renders it as a job card.
     * Called by the finish paths instead of the front-desk report path.
     */
    private fun persistWorkerResult(session: TaskSession, outcome: String, status: String, systemType: String?) {
        val workerId = session.workerId ?: return
        persist(
            Turn(
                userText = session.words,
                outcome = outcome,
                status = status,
                runId = session.runId,
                atMs = System.currentTimeMillis(),
                deskTasks = listOf(session.taskId),
                outcomeSystemType = systemType,
                keptPage = keptPageHost(),
                audios = session.audios,
                photos = session.photos,
                videos = session.videos,
                steers = session.steerWords.toList(),
            ),
            workerId,
        )
        bumpWorkerRevision()
    }

    /**
     * Window a worker conversation's stored turns to the most recent
     * [max] for model seeding (oldest first dropped). The stored record
     * is never trimmed — this only bounds what each job re-sends.
     */
    internal fun cappedPriorTurns(turns: List<Turn>, max: Int): List<Turn> =
        if (turns.size <= max) turns else turns.takeLast(max.coerceAtLeast(0))

    // --- P199 channel task parity: the ChatState side of ChannelTaskRoute ---
    // Channel threads are their own conversations, routed in the background
    // (sendInBackground) without opening them, so these helpers take the
    // conversation explicitly; the no-conversation forms keep operating on
    // the active conversation exactly like the composer does (remote-task
    // bridge). Ask ids come from the runner (single source).

    /** The Delivery.Ask the active conversation's task is waiting on, or null. */
    fun channelActiveAsk(): com.example.shiina.core.run.Delivery.Ask? =
        waitingTask()?.let(::askOf)

    /** The Delivery.Ask [conversationId]'s task is waiting on, open or not, or null. */
    fun channelActiveAsk(conversationId: String): com.example.shiina.core.run.Delivery.Ask? =
        waitingTask(conversationId)?.let(::askOf)

    // --- IMP-153 remote-bridge seams: per-conversation live work, open or not.
    // The remote bridge must never open/switch conversations to answer,
    // steer or cancel a task, so every read/write here is addressed by
    // conversation id (or restored from stored turns) instead of the open
    // page. Nothing below paints into [items] except the pinned card's own
    // reducer updates, which already gate on isLiveHere. ---

    /** Live task card for [taskId] (or the latest live task of the conversation). */
    fun remoteTaskCard(conversationId: String, taskId: String?): TaskCard? {
        val session = taskId?.let { tasksById[it] }
            ?.takeIf { it.conversationId == conversationId }
            ?: tasksById.values.lastOrNull {
                !it.finished && it.conversationId == conversationId && it.stateFlow.value !is TaskState.Idle
            }
            ?: return null
        return remoteCardOf(session)
    }

    /** The live task id to pin for a record: [pinned] when still live, else the conversation's latest live task. */
    fun remoteLatestTaskId(conversationId: String, pinned: String?): String? {
        pinned?.let { id ->
            val s = tasksById[id]
            if (s != null && !s.finished && s.conversationId == conversationId) return id
        }
        return tasksById.values.lastOrNull {
            !it.finished && it.conversationId == conversationId && it.stateFlow.value !is TaskState.Idle
        }?.taskId
    }

    /** Live (non-terminal) state of one task, or null when no live session backs it. */
    fun remoteTaskState(taskId: String): TaskState? {
        val s = tasksById[taskId] ?: return null
        return if (s.finished) null else s.stateFlow.value
    }

    /** All live + just-finished task states of a conversation, for the console's running list. */
    fun remoteTaskStates(conversationId: String): List<Pair<String, TaskState>> =
        tasksById.values
            .filter { it.conversationId == conversationId }
            .mapNotNull { s ->
                val st = s.stateFlow.value
                if (st is TaskState.Idle) null else s.taskId to st
            }

    /** Generated media accumulated on the live session behind [taskId]. */
    fun remoteSessionMedia(taskId: String): Triple<List<GeneratedAudio>, List<GeneratedPhoto>, List<GeneratedVideo>> {
        val s = tasksById[taskId] ?: return Triple(emptyList(), emptyList(), emptyList())
        return Triple(s.audios, s.photos, s.videos)
    }

    /** Screenshot media ids recorded on the live session behind [taskId]. */
    fun remoteScreenshotIds(taskId: String): List<Int> = tasksById[taskId]?.screenshotIds.orEmpty()

    /** Run id minted for [taskId] by its runner, when known. */
    fun remoteRunId(taskId: String): String? = tasksById[taskId]?.runId

    /**
     * Queue [text] as a steer for the live task of [conversationId] WITHOUT
     * opening it. True only when a live runner exists and received the
     * steer (receipt is still asynchronous). False while the runner is not
     * claimed yet — the steer is never held in the open chat's queue, where
     * [flushQueuedSteers] could deliver it to the wrong conversation.
     */
    fun remoteSteer(conversationId: String, text: String, steerId: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val session = tasksById.values.lastOrNull {
            !it.finished && it.conversationId == conversationId && it.stateFlow.value !is TaskState.Idle
        } ?: return false
        val r = session.runner ?: return false // runner not claimed yet: not accepted, never queued into the open chat
        scope.launch {
            val receipt = r.send(RunInput.Steer(steerId, clean))
            if (receipt == InputReceipt.Accepted) {
                session.thinkingNow = false
            }
            refreshBusy()
        }
        return true
    }

    /** True when [conversationId] has a live (non-terminal) task. */
    fun remoteHasRunningTask(conversationId: String): Boolean =
        tasksById.values.any {
            !it.finished && it.conversationId == conversationId && it.stateFlow.value !is TaskState.Idle
        }

    /** Build the live card for [session] without painting: live steps + accumulated media. */
    private fun remoteCardOf(session: TaskSession): TaskCard {
        val st = session.stateFlow.value
        val phase = when (st) {
            is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover ->
                TaskPhase.NeedsYou
            is TaskState.Held -> if (st.reason.queued) TaskPhase.Queued else TaskPhase.Running
            is TaskState.Succeeded -> TaskPhase.Done
            is TaskState.Failed -> TaskPhase.Failed
            TaskState.Cancelled -> TaskPhase.Cancelled
            else -> TaskPhase.Running
        }
        return TaskCard(
            id = session.taskId,
            title = session.title.ifBlank { "Do the task" },
            phase = phase,
            steps = liveSteps(session, phase),
            elapsedSeconds = elapsed,
            timeMs = System.currentTimeMillis(),
            runId = session.runId,
            sources = session.sources,
            screenshotIds = session.screenshotIds,
            audios = session.audios,
            videos = session.videos,
            origin = session.origin,
        )
    }

    private fun askOf(session: TaskSession): com.example.shiina.core.run.Delivery.Ask? {
        val askId = session.runner?.activeAskId() ?: return null
        return when (val st = session.stateFlow.value) {
            is TaskState.WaitingConfirmation -> com.example.shiina.core.run.Delivery.Ask(
                id = "ask:${session.taskId}:$askId",
                threadId = session.taskId,
                askId = askId,
                kind = com.example.shiina.core.run.Delivery.Ask.Kind.Confirm,
                text = buildString {
                    append("Confirm this ${st.request.action.name} action")
                    st.request.target.takeIf { it.isNotBlank() }?.let { append(" for $it") }
                    st.request.amount?.takeIf { it.isNotBlank() }?.let { append(" ($it)") }
                    // IMP-182: the buttons are the primary path; this typed
                    // fallback stays so a text-only client (or a button
                    // failure) can still approve with "1".
                    append("? Tap a button below, or reply 1 to allow once; anything else denies.")
                },
                // IMP-182: mirror the in-app needs-you card exactly: the
                // task-wide button exists only where the gate allows it
                // (non-money); the action name alone cannot tell money
                // apart, so never widen here beyond the state flag.
                taskWide = st.taskWide,
            )
            is TaskState.WaitingInput -> com.example.shiina.core.run.Delivery.Ask(
                id = "ask:${session.taskId}:$askId",
                threadId = session.taskId,
                askId = askId,
                kind = com.example.shiina.core.run.Delivery.Ask.Kind.Input,
                text = st.prompt,
            )
            is TaskState.WaitingTakeover -> com.example.shiina.core.run.Delivery.Ask(
                id = "ask:${session.taskId}:$askId",
                threadId = session.taskId,
                askId = askId,
                kind = com.example.shiina.core.run.Delivery.Ask.Kind.Takeover,
                text = st.reason,
            )
            else -> null
        }
    }

    /** Channel answer into the waiting ask. True only when the loop accepted it. */
    suspend fun channelAnswer(text: String, askId: String, conversationId: String? = null): Boolean {
        val session = (if (conversationId == null) waitingTask() else waitingTask(conversationId)) ?: return false
        val r = session.runner ?: return false
        if (r.activeAskId() != askId) return false
        return r.send(RunInput.Answer(text, askId)) == InputReceipt.Accepted
    }

    /** Channel confirm (reply-1 approvals land here via core ChannelGateway). */
    suspend fun channelConfirm(choice: com.example.shiina.core.action.ConfirmChoice, askId: String, conversationId: String? = null): Boolean {
        val session = (if (conversationId == null) waitingTask() else waitingTask(conversationId)) ?: return false
        val r = session.runner ?: return false
        if (r.activeAskId() != askId) return false
        return r.send(RunInput.Confirm(choice, askId)) == InputReceipt.Accepted
    }

    /** Channel stop for one run id (taskId from this state). */
    fun channelStop(runId: String) {
        tasksById[runId]?.let { it.stopRequested = true; it.runner?.stop() }
        refreshBusy()
    }

    /** Stop every running task of one (possibly non-open) conversation. */
    fun channelStopConversation(conversationId: String) {
        tasksById.values
            .filter { !it.finished && it.conversationId == conversationId }
            .forEach { it.stopRequested = true; it.runner?.stop() }
        refreshBusy()
    }

    /** Whether any task is still running in the active conversation. */
    fun channelHasRunningTask(): Boolean = runningTask() != null

    /** Whether any task is still running in [conversationId], open or not. */
    fun channelHasRunningTask(conversationId: String): Boolean =
        tasksById.values.any {
            !it.finished && it.conversationId == conversationId && it.stateFlow.value !is TaskState.Idle
        }

    /** True while [conversationId] has live work: a background desk job, an unfinished task, or (when open) a foreground desk reply. */
    fun isConversationWorking(conversationId: String): Boolean =
        backgroundJobs.any { it.conversationId == conversationId && it.job.isActive } ||
            tasksById.values.any { !it.finished && it.conversationId == conversationId } ||
            (conversationId == activeId && replies.any { it.isActive })

    /** Everything the channel delivery reads for one conversation, open or not: stored assistant outcomes, task cards by phase, terminal task answers, whether it is still working, and (IMP-182) the task result media a settled reply carries. */
    data class ChannelSnapshot(
        val assistants: List<Pair<String, String>>,
        val cards: List<Pair<String, String>>,
        val answers: Map<String, String>,
        val working: Boolean,
        /**
         * IMP-182: result media by delivery runKey (`msg:<id>` for a
         * stored outcome, `task:<taskId>` for a rescue answer, the card
         * id for a fixed-line fallback): screenshot workspace paths
         * (`screens/...`) + generated-photo paths (`/workspace/out/...`)
         * the settled reply should attach. Empty when that reply
         * carried no media. Read straight off the live sessions and
         * stored turns, so it works whether or not the conversation is
         * open; the route filters to real files before sending.
         */
        val mediaByRunKey: Map<String, Pair<List<String>, List<String>>> = emptyMap(),
    ) {
        /** Screenshot paths for one settled reply, empty when unknown/none. */
        fun screenshotPathsFor(runKey: String, conversationId: String): List<String> =
            mediaByRunKey[runKey]?.first.orEmpty()

        /** Generated-photo paths for one settled reply, empty when unknown/none. */
        fun photoPathsFor(runKey: String): List<String> =
            mediaByRunKey[runKey]?.second.orEmpty()
    }

    fun channelSnapshot(conversationId: String): ChannelSnapshot {
        val sessions = tasksById.values.filter { it.conversationId == conversationId }
        val turns = store.turns(conversationId)
        // Tasks whose result already landed as a stored report turn: their
        // answers ride [ChannelSnapshot.assistants], so they are left out of
        // [ChannelSnapshot.answers] (the not-yet-persisted rescue set).
        val persistedReports = turns
            .filter { it.status == DeskTurn.REPORT_STATUS }
            .flatMap { it.deskTasks }
            .toSet()
        // IMP-182: result media per settled reply. Stored derivation
        // (pure, keyed exactly like the assistants) carries the
        // turn's generated photos + their hash-id screenshot frames;
        // live-session media then merge on top (frames captured after
        // the store write, photos not yet persisted), so a persisted-
        // but-live reply still attaches the late frames.
        val mediaByRunKey = LinkedHashMap(channelMediaFromTurns(turns))
        fun sessionMedia(session: TaskSession): Pair<List<String>, List<String>> {
            val screenshots = session.screenshotIds.map { mediaId ->
                com.example.shiina.channels.screenshotWorkspacePath(session.runId, mediaId)
            }
            val photos = session.photos.map { it.path }
            return screenshots to photos
        }
        for (session in sessions) {
            val (shots, photos) = sessionMedia(session)
            if (shots.isEmpty() && photos.isEmpty()) continue
            // Rescue key: the route claims `task:<taskId>` for a
            // not-yet-persisted answer.
            mediaByRunKey["task:${session.taskId}"] = shots to photos
        }
        // Stored report turns for the rescue path: the desk tasks behind
        // an outcome name the session that produced it; carry its media
        // under the reply's msg key too, so a persisted-but-live reply
        // still attaches frames captured after the store write.
        for ((index, turn) in turns.withIndex()) {
            if (turn.outcome.isBlank() || turn.deskTasks.isEmpty()) continue
            val key = "msg:${turn.runId?.takeIf { it.isNotBlank() } ?: "turn-$index-${turn.atMs}"}"
            val extra = turn.deskTasks.firstNotNullOfOrNull { taskId ->
                sessions.firstOrNull { it.taskId == taskId }?.let { sessionMedia(it) }
            } ?: continue
            val existing = mediaByRunKey[key]
            mediaByRunKey[key] = (existing?.first.orEmpty() + extra.first) to
                (existing?.second.orEmpty() + extra.second)
        }
        return ChannelSnapshot(
            assistants = channelAssistantsFromTurns(turns),
            cards = sessions.map { session ->
                session.taskId to when (val st = session.stateFlow.value) {
                    is TaskState.Succeeded -> "Done"
                    is TaskState.Failed -> "Failed"
                    TaskState.Cancelled -> "Cancelled"
                    is TaskState.Held -> when {
                        st.reason.queued -> "Queued"
                        st.reason.needsYou -> "NeedsYou"
                        else -> "Running"
                    }
                    is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> "NeedsYou"
                    else -> "Running"
                }
            },
            answers = sessions
                .filter { it.taskId !in persistedReports }
                .mapNotNull { session ->
                    when (val st = session.stateFlow.value) {
                        is TaskState.Succeeded -> session.taskId to st.answer
                        is TaskState.Failed -> session.taskId to st.reason
                        else -> null
                    }
                }.toMap(),
            working = isConversationWorking(conversationId),
            mediaByRunKey = mediaByRunKey,
        )
    }

    fun toggleTask(id: String) {
        val idx = items.indexOfFirst { it is ChatItem.Task && it.card.id == id }
        if (idx >= 0) {
            val item = items[idx] as ChatItem.Task
            items[idx] = ChatItem.Task(item.card.copy(expanded = !item.card.expanded))
        }
    }

    /** "New chat": the only action that starts a conversation with no turns (Shiina: a new conversation row). A task running in the conversation being left keeps running for that conversation (see [detachConversationWork]). */
    fun newChat() {
        detachConversationWork()
        val created = store.create()
        setActive(created.id)
        store.rememberOpened(created.id)
        items.clear(); draft = ""; attachments.clear(); chatModel = null; pendingReplaceDraft = null; pendingComposerNote = null
        thinkingEffort = null; quoteText = null; editingMsgId = null; queuedSteers.clear()
        contextWindowOverride = null
        pendingQuote = null; pendingUserMsgId = null; pendingUserText = null; pendingUserAtMs = null
        takeoverRequested = false
        usageCalls = 0; usageTokens = 0
        loadConversationContext(created.id)
        // IMP-165: clear the left chat's branch maps (openConversation and
        // restoreConversation both reload them); a fresh chat must never
        // show another chat's < n/m > groups.
        refreshAltBranches()
    }

    /**
     * Opens a stored conversation (a drawer row): its real turns replace the page
     * and the next turn is written back to it, so reopening after a restart shows
     * the same chat. The conversation being left is detached, not stopped:
     * its running tasks keep going in the background and finish into their
     * own conversation; returning here rebuilds their live cards, so the run
     * is still active and answering when the user comes back.
     */
    /** Conversation id+title+recency snapshot for external-agent `open_chat` commands. */
    fun conversationRefs(): List<UiCommands.ChatRef> =
        store.list().map { UiCommands.ChatRef(it.id, it.title, it.updatedAtMs) }

    fun openConversation(id: String) {
        if (id == activeId && items.isNotEmpty()) return
        if (store.find(id) == null) return
        detachConversationWork()
        setActive(id)
        store.rememberOpened(id)
        items.clear(); draft = ""; attachments.clear(); chatModel = null; pendingReplaceDraft = null; pendingComposerNote = null
        thinkingEffort = null; quoteText = null; editingMsgId = null; queuedSteers.clear()
        contextWindowOverride = null
        pendingQuote = null; pendingUserMsgId = null; pendingUserText = null; pendingUserAtMs = null
        takeoverRequested = false
        usageCalls = 0; usageTokens = 0
        loadConversationContext(id)
        refreshAltBranches()
        scope.launch {
            val prior = withContext(Dispatchers.IO) { store.turns(id) }
            if (activeId != id) return@launch
            renderTurns(prior, id)
            showBranchCards(id)
            reattachLiveTasks(id)
            refreshBusy()
        }
    }

    /**
     * Rebuilds the live task cards of a conversation the user just returned
     * to: tasks that kept running in the background get their card back,
     * with every step recorded while away. Terminal states
     * are skipped - those already finished into the stored turns above.
     */
    private fun reattachLiveTasks(conversationId: String) {
        for (s in tasksById.values) {
            if (s.finished || s.conversationId != conversationId) continue
            val st = s.stateFlow.value
            if (st is TaskState.Idle) continue
            if (st is TaskState.Running && taskCardIndex(s) < 0) {
                ensureTaskCard(s, TaskPhase.Running)
            }
            reduceTask(s, st)
        }
        // Session agent: the bound worker's live job paints here too.
        boundWorkerId?.let { wid ->
            val s = workerSession(wid) ?: return
            val st = s.stateFlow.value
            if (st !is TaskState.Idle) reduceTask(s, st)
        }
    }

    /**
     * Leaves the open conversation without stopping its work: in-flight desk
     * replies for it are cancelled and the desk/front-desk is dropped (it is
     * rebuilt for the next conversation), but running tasks are untouched -
     * their runners live in the app/service scope, their steps keep being
     * recorded, and their result still persists to this conversation. The
     * store keeps what was said either way.
     */
    private fun detachConversationWork() {
        turnGeneration++
        stopReplies()
        tickerJob?.cancel()
        tickerJob = null
        deskScope?.cancel()
        deskScope = null
        frontDesk = null
        deskLedger = DeskLedger()
        userExecutors.clear()
        reportExecutors.clear()
        saidWords.clear()
        currentWord = null
        deskStreaming = false
        working = false; thinking = false; needsAnswer = false; elapsed = 0
        // IMP-165: an armed edit/regenerate origin or model override belongs
        // to the chat being left; a switch must never branch the next send.
        pendingAltOriginTurnIndex = -1
        pendingAltModel = null
    }

    fun addAttachment(att: Attachment) { attachments += att }
    fun removeAttachment(att: Attachment) { attachments.remove(att) }

    /**
     * P177/P178: attach a staged capture file (capsule region/full-screen
     * JPEG on disk) through the same AttachmentMeta path the pickers use,
     * so send copies it into the workspace inbox like any picked image.
     * Returns false (nothing attached) when the file is missing, the
     * 9-file cap is reached, or it exceeds the 200 MiB per-file cap.
     */
    fun attachImageFile(path: String): Boolean {
        val file = java.io.File(path)
        if (!file.isFile) return false
        if (attachments.size >= AttachmentNames.MAX_ATTACHMENTS) return false
        val size = file.length()
        if (size > 200L * 1024 * 1024) return false
        val mime = if (file.extension.equals("png", ignoreCase = true)) "image/png" else "image/jpeg"
        val picked = PickedFile(
            uri = android.net.Uri.fromFile(file),
            name = file.name,
            mime = mime,
            sizeBytes = size,
        )
        AttachmentPicker.attach(this, picked)
        return true
    }

    /**
     * Live agent-screen frame for the PiP/takeover preview, best source first:
     * the built-in browser's current page while the agent's last surface is a
     * kept browser page ([BrowserStore.keptPage] — set by a web task that kept
     * its page open), then Shiina's own virtual display while an app is
     * actually open on it ([VirtualDisplayHost] frames), then the browser's
     * current tab whenever it holds a real page, then the a11y main-screen
     * capture (Android 11+ only). Null when none of them has a frame.
     *
     * The kept-page browser wins over the virtual display: a web task may
     * finish while an unrelated app still sits on the virtual display (e.g.
     * the Settings page an earlier close-task left there), and the preview
     * must show the page the agent is showing the user, not that leftover.
     * The virtual branch is gated on an app being on the display, not just on
     * the display being up: an up-but-empty display's cached frame keeps
     * showing the last (closed) app, which would shadow a browser page the
     * agent opened after closing it — e.g. a web task finishing right after a
     * phone task. [VirtualDisplayHost.hasOpenApp] never stamps activity, so
     * polling it here cannot keep a finished task's app alive.
     */
    suspend fun liveScreenshotPng(): ByteArray? {
        val png = liveScreenshotRaw() ?: return null
        return previewBytes(png)
    }

    /**
     * Live previews are re-captured every couple of seconds and shown at PiP
     * size, so a full-screen PNG (slow to encode, 10 MB decoded, big GPU
     * texture) is waste: downscale to at most 900 px wide and re-encode as
     * JPEG off the main thread. Task screenshots never pass through here.
     */
    private suspend fun previewBytes(png: ByteArray): ByteArray =
        withContext(Dispatchers.Default) {
            runCatching {
                val bmp = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size)
                if (bmp == null) {
                    png
                } else {
                    try {
                        val maxW = 900
                        val scaled = if (bmp.width > maxW) {
                            android.graphics.Bitmap.createScaledBitmap(
                                bmp, maxW,
                                (bmp.height.toFloat() * maxW / bmp.width).toInt().coerceAtLeast(1),
                                true,
                            )
                        } else {
                            bmp
                        }
                        val out = java.io.ByteArrayOutputStream()
                        val ok = scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
                        if (scaled !== bmp) scaled.recycle()
                        if (ok) out.toByteArray() else png
                    } finally {
                        bmp.recycle()
                    }
                }
            }.getOrDefault(png)
        }

    private suspend fun liveScreenshotRaw(): ByteArray? {
        val atMs = System.currentTimeMillis()
        runCatching {
            val store = com.example.shiina.browser.BrowserStore.of(appContext)
            val kept = store.expireKeptPage()
            if (kept != null) {
                val tab = store.tabs.value.firstOrNull { it.id == kept.tabId }
                if (tab != null && tab.url.value.isNotBlank()) {
                    store.webPort.screenshotPng()?.let {
                        com.example.shiina.diagnostics.AgentScreenLog.record(
                            "preview_pick",
                            "source=kept_browser_page host=${kept.host} url=${tab.url.value}",
                        )
                        return it
                    }
                }
            }
        }
        runCatching {
            val host = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(appContext)
            val top = if (host.displayId.value > 0) host.peekTopPackage() else null
            if (host.displayId.value > 0 && top != null) {
                host.awaitFrame()?.let {
                    com.example.shiina.diagnostics.AgentScreenLog.record(
                        "preview_pick",
                        "source=virtual_display display=${host.displayId.value} top=$top",
                    )
                    return it
                }
            } else if (host.displayId.value > 0) {
                com.example.shiina.diagnostics.AgentScreenLog.record(
                    "preview_pick",
                    "source=virtual_empty display=${host.displayId.value} top=null (falling through)",
                )
            }
        }
        runCatching {
            val store = com.example.shiina.browser.BrowserStore.of(appContext)
            val tab = store.currentTab
            if (tab != null && tab.url.value.isNotBlank()) {
                store.webPort.screenshotPng()?.let {
                    com.example.shiina.diagnostics.AgentScreenLog.record(
                        "preview_pick",
                        "source=browser_tab url=${tab.url.value}",
                    )
                    return it
                }
            }
        }
        val a11y = runCatching { com.example.shiina.a11y.AnyAppScreenPort(appContext).screenshotPng() }.getOrNull()
        com.example.shiina.diagnostics.AgentScreenLog.record(
            "preview_pick",
            "source=${if (a11y != null) "a11y_main" else "none"} waitedMs=${System.currentTimeMillis() - atMs}",
        )
        return a11y
    }

    /** P60/P61: the live task waiting on the user, if any (for the PiP/takeover chrome). */
    fun awaitingTaskCard(): TaskCard? {
        val s = waitingTask() ?: return null
        return items.filterIsInstance<ChatItem.Task>().firstOrNull { it.card.id == s.cardId }?.card
    }

    /** P66: the kept web page of the just-finished task, when the browser store has one. */
    fun keptPageHost(): String? =
        runCatching { com.example.shiina.browser.BrowserStore.of(appContext).keptPage.value?.host }.getOrNull()

    /** Kept-page row tap: make the kept tab current (the host then opens the Browser route). */
    fun openKeptPage(): Boolean =
        runCatching { com.example.shiina.browser.BrowserStore.of(appContext).switchToKeptTab() }.getOrDefault(false)

    /** P67: workspace dir of the active conversation (screens stored under screens/<id>.json). */
    fun conversationWorkspaceDir(): java.io.File =
        com.example.shiina.files.SandboxWorkspaceDirs.dirFor(appContext, activeId ?: "shiina-chat")

    /** P67: stored-note metadata for one screen id (delegates to the ChatTurns lookup). */
    fun screenNoteFor(workspaceDir: java.io.File, id: String): MsgScreen? = screenNote(workspaceDir, id)

    /** P70: workspace-relative generated-photo path -> host file (null outside /workspace). */
    fun workspaceFile(workspacePath: String): java.io.File? {
        val rel = workspacePath.removePrefix("/workspace/").trimStart('/')
        if (rel.startsWith("/") || rel.contains("..")) return null
        return java.io.File(conversationWorkspaceDir(), rel)
    }
}

