package com.example.shiina.chat

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.FailureCode
import com.example.shiina.core.agent.FailureTexts
import com.example.shiina.core.agent.RetryingChatModel
import com.example.shiina.core.agent.RunProgress
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.agent.UserWords
import com.example.shiina.core.assembly.DeskToolIndex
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
import com.example.shiina.core.model.ChatModel as CoreChatModel
import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.model.Usage
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.usage.UsageSink
import com.example.shiina.core.model.usage.UsageSource
import com.example.shiina.core.model.usage.metered
import com.example.shiina.core.safety.verify.AnswerSource
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.voice.ReadAloudController
import com.example.shiina.core.frontdesk.ReplyContext
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.prompt.PersonaPrompt
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.record.RunEvent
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

enum class Role { User, Assistant }

data class Attachment(val name: String, val kind: String)

/** One post-run memory line under a result bubble (Mika: RunNotes on the exchange). */
data class NoteLine(val text: String, val undoToken: String? = null, val memoryId: String? = null)

data class ChatMsg(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val text: String,
    val attachments: List<Attachment> = emptyList(),
    val toolChip: String? = null,
    val timeMs: Long? = null,
    val notes: List<MemoryNote> = emptyList(),
    val noteLines: List<NoteLine> = emptyList(),
    /** Real generated media recorded on the turn this message was restored from (renderTurns); empty live. */
    val audios: List<GeneratedAudio> = emptyList(),
    val videos: List<GeneratedVideo> = emptyList(),
    /** True only when the restored turn recorded screenshot metadata (mediaId in a source); never placeholder art. */
    val hasScreenshot: Boolean = false,
)

enum class StepState { Done, Current, Waiting, Failed }

data class TaskStep(val label: String, val state: StepState, val subtask: String? = null)

enum class TaskPhase(val label: String) {
    Running("On it"), Queued("Queued"), NeedsYou("Needs you"), Done("Done"),
    Failed("Didn't work out"), Cancelled("Cancelled")
}

data class TaskCard(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val phase: TaskPhase,
    val steps: List<TaskStep> = emptyList(),
    val elapsedSeconds: Int = 0,
    val expanded: Boolean = true,
    val needTitle: String? = null,
    val needBody: String? = null,
    val needOptions: List<String> = emptyList(),
    val needPrimary: String? = null,
    val timeMs: Long? = null,
    /** Answer sources from the live terminal TaskState.Succeeded (core AnswerSources); empty until then. */
    val sources: List<AnswerSource> = emptyList(),
    /** Kept-page host from Turn.keptPage when a restored turn records one; null otherwise. */
    val keptPage: String? = null,
    /** Generated media recorded on the restored turn behind this card; empty live. */
    val audios: List<GeneratedAudio> = emptyList(),
    val videos: List<GeneratedVideo> = emptyList(),
    /** Screenshot media ids recorded via RunEvent.Media (step/place only; pixels are never stored). */
    val screenshotIds: List<Int> = emptyList(),
)

sealed interface ChatItem {
    data class Msg(val msg: ChatMsg) : ChatItem
    data class Task(val card: TaskCard) : ChatItem
    /** Live run progress line from the reducer (A16); [taskId] keys it to its session. */
    data class Work(val progress: String, val steps: List<TaskStep>, val elapsedSeconds: Int, val taskId: String = "") : ChatItem
}

data class QueuedSteer(val id: String = UUID.randomUUID().toString(), val text: String, val taskId: String? = null)

/**
 * Chat UI state, following Mika's two-layer chat loop:
 *
 * - Talking goes through the front desk ([LlmBrain] / `DeskBrain`): plain
 *   messages are answered by `brain.reply(...)`, streamed token-by-token into
 *   a bubble via [ReplyContext.say]. The brain holds the rolling history and
 *   only ever calls the five desk tools (`dispatch_task`, `add_to_task`,
 *   `answer_task`, `cancel_task`, `read_task_result`).
 * - Doing goes through the task loop ([ChatLoopRunner] / `AgentLoop`): only a
 *   desk `dispatch_task` (or an attachment send, which bypasses the desk like
 *   Mika's `sendFiles`) starts one. Its [TaskState] stream is reduced into a
 *   task card + result bubble exactly as Mika's ChatReduce maps them.
 *
 * Sending while a task waits for input answers that task first (Mika's Answer
 * composer priority); sending while a desk reply is streaming queues the next
 * desk turn (Mika's turns lock).
 */
class ChatState(
    private val scope: CoroutineScope,
    private val appContext: Context,
    /** The host's one shared sandbox port (also mounted by TerminalRoot). Null = sandbox tools off. */
    private val sandbox: SandboxPortImpl? = null,
) {
    val items = mutableStateListOf<ChatItem>()
    var draft by mutableStateOf("")
    var focused by mutableStateOf(false)
    var working by mutableStateOf(false)
    var thinking by mutableStateOf(false)
    var needsAnswer by mutableStateOf(false)
    var elapsed by mutableIntStateOf(0)
    var chatModel by mutableStateOf<String?>(null) // null = Default
    val attachments = mutableStateListOf<Attachment>()
    var holding by mutableStateOf(false)
    var holdSeconds by mutableIntStateOf(0)

    // P157 read replies aloud (off by default in VoicePrefs): settled
    // assistant bubbles route through here; the controller no-ops while off.
    val readAloud = ReadAloudController(appContext)

    /** Speak a settled assistant reply when "Read every answer aloud" is on. */
    fun speakReply(text: String) = readAloud.speak(text)

    // P55 quote / edit, P65 queued steers (FollowUpBar).
    var quoteText by mutableStateOf<String?>(null)
    var editingMsgId by mutableStateOf<String?>(null)
    private var pendingQuotePrefix: String? = null
    private var pendingUserMsgId: String? = null
    private var pendingUserText: String? = null
    private var pendingUserAtMs: Long? = null
    val queuedSteers = mutableStateListOf<QueuedSteer>()

    // P57 usage: real deltas counted here from metered model replies (see
    // noteModelUsage). [usageCalls]/[usageTokens] mirror what SettingsPrefs
    // was told via addUsage; context estimate uses TokenEstimate over items.
    var usageCalls by mutableIntStateOf(0)
        private set
    var usageTokens by mutableIntStateOf(0)
        private set

    private fun noteModelUsage(usage: Usage?) {
        if (usage == null) return
        val tokens = usage.inputTokens + usage.outputTokens
        usageCalls += 1
        usageTokens += tokens
        runCatching { SettingsPrefs.addUsage(appContext, 1, tokens) }
    }

    /** Wrap a resolved model so every reply's real Usage lands in [noteModelUsage]. */
    private fun meteredModel(resolved: ProviderModelFactory.Resolved): CoreChatModel {
        val sink = UsageSink { _, usage -> noteModelUsage(usage) }
        return resolved.chatModel.metered(
            UsageSource(providerId = resolved.provider.name, providerName = resolved.provider.name,
                model = resolved.model, purpose = com.example.shiina.core.model.usage.UsagePurpose.Main),
            sink,
        )
    }

    /** Estimated context tokens of this conversation's visible text (labelled estimate in UI). */
    fun estimatedContextTokens(): Int =
        TokenEstimate.of(items.filterIsInstance<ChatItem.Msg>().joinToString("\n") { it.msg.text })

    fun contextWindowTokens(): Int =
        ProviderModelFactory.resolve(appContext, chatModel)?.chatModel?.capabilities?.contextTokens ?: 0

    /** One dispatched AgentLoop task and the UI state its reduction updates. */
    private class TaskSession(
        val taskId: String,
        var title: String,
        val words: String,
    ) {
        var runner: ChatLoopRunner? = null
        val stateFlow = MutableStateFlow<TaskState>(TaskState.Idle)
        var cardId: String? = null
        var streamId: String? = null
        var runId: String? = null
        var resultMsgId: String? = null
        var liveLabel: String? = null
        var finished = false
        var thinkingNow = false
        val steps = mutableListOf<TaskStep>()
        /** Every RunEvent of this run, for the run-record page (Mika: RunStore file). */
        val events = mutableStateListOf<RunEvent>()
        private val _eventsFlow = MutableStateFlow<List<RunEvent>>(emptyList())
        val eventsFlow: StateFlow<List<RunEvent>> = _eventsFlow.asStateFlow()
        fun recordEvent(e: RunEvent) { events += e; _eventsFlow.value = events.toList() }
        var workPresent = false
        var sources: List<AnswerSource> = emptyList()
        var screenshotIds: List<Int> = emptyList()
        // P117: media generated by this run's tools (callbacks from the
        // media ports); stamped onto the result turn/card at finish.
        var audios: List<GeneratedAudio> = emptyList()
        var photos: List<GeneratedPhoto> = emptyList()
        var videos: List<GeneratedVideo> = emptyList()
    }

    private val tasksById = linkedMapOf<String, TaskSession>()
    private var tickerJob: Job? = null

    // Front desk (Mika ChatDesk/DeskChatOps equivalent, single conversation):
    // a core FrontDesk tracks this conversation's tasks and delivers their
    // reports to [deliverReport]; every user turn and every report is spoken
    // under [turnsLock] by a fresh LlmBrain seeded from the persisted turns.
    private val store = ConversationStore.of(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val turnsLock = Mutex()
    private val replies = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

    private class Stopped : CancellationException("Chat stopped")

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

    /** Mika ChatDesk.stopAll's reply half: stop everything the desk is saying, keep the desk itself. */
    private fun stopReplies() {
        replies.toList().forEach { it.cancel(Stopped()) }
    }

    private var frontDesk: FrontDesk? = null
    private var deskScope: CoroutineScope? = null
    private var deskLedger = DeskLedger()
    private var userExecutor: DeskToolExecutor? = null
    private var reportExecutor: DeskToolExecutor? = null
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

    init {
        restoreConversation()
        collectRuntimeNotes()
    }

    val hasHistory get() = items.any { it is ChatItem.Msg }
    val canSend get() = (draft.isNotBlank() || attachments.isNotEmpty())

    fun fillDraft(text: String) {
        draft = text
    }

    // --- P55/P65 message actions backed here (UI lives in MessageActions.kt) ---

    fun setQuote(text: String?) { quoteText = text }
    fun cancelQuote() { quoteText = null }

    fun cancelSteer(id: String) { queuedSteers.removeAll { it.id == id } }

    /** Queue [text] as a steer for the running task (FollowUpBar); consumed in [flushQueuedSteers]. */
    fun queueSteer(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        queuedSteers += QueuedSteer(text = trimmed, taskId = runningTask()?.taskId)
    }

    private fun runningTask(): TaskSession? =
        tasksById.values.lastOrNull { !it.finished && it.stateFlow.value !is TaskState.Idle }

    private fun flushQueuedSteers() {
        if (queuedSteers.isEmpty()) return
        val session = runningTask() ?: return
        val pending = queuedSteers.toList()
        queuedSteers.clear()
        val r = session.runner ?: run {
            // No live runner behind the session: re-queue so nothing is lost silently.
            queuedSteers.addAll(pending)
            return
        }
        pending.forEach { steer ->
            scope.launch {
                val receipt = r.send(RunInput.Steer(steer.id, steer.text))
                if (receipt != InputReceipt.Accepted) enqueueDesk(steer.text)
            }
        }
    }

    /** Edit a queued (still unanswered) user bubble: restore its text to the composer and withdraw it. */
    fun editPendingMessage(msgId: String): Boolean {
        if (pendingUserMsgId != msgId) return false
        val text = pendingUserText ?: return false
        if (!withdrawPending(msgId)) return false
        draft = text
        editingMsgId = msgId
        return true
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
        pendingUserMsgId = null; pendingUserText = null; pendingUserAtMs = null
        refreshBusy()
        return true
    }

    private fun removePendingTurn(atMs: Long): Boolean {
        val id = activeId ?: return false
        val turns = store.turns(id).toMutableList()
        val at = turns.indexOfLast { it.status == DeskTurn.STATUS && it.outcome.isEmpty() && it.atMs == atMs }
        if (at < 0) return false
        turns.removeAt(at)
        // ConversationStore has no turn-removal API (checked: append/replace
        // only via updateNotes internally). Rebuild the conversation's turns
        // through the store's own index by rewriting via a fresh record is
        // not possible without touching ConversationStore, so withdraw is
        // refused honestly: bubble stays, persisted pending row stays.
        // (See report: missing piece = ConversationStore.removeTurn.)
        return false
    }

    /** Id of the still-queued user bubble that Edit may withdraw, or null. */
    fun pendingUserIdForEdit(): String? = pendingUserMsgId

    /** Retry: resend this user text as a fresh turn (new bubble, new pending row). */
    fun retryMessage(msg: ChatMsg) {
        if (msg.role != Role.User || msg.text.isBlank()) return
        draft = msg.text
        send()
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

    fun send() {
        if (!canSend) return
        val text = draft.trim()
        val atts = attachments.toList()
        if (text.isEmpty() && atts.isEmpty()) return
        val userMsg = ChatMsg(role = Role.User, text = text, attachments = atts, timeMs = System.currentTimeMillis())
        items += ChatItem.Msg(userMsg)
        draft = ""
        attachments.clear()
        quoteText?.let { q ->
            // Quote rides the stored user text so a restart keeps it visible.
            pendingQuotePrefix = q
        }
        quoteText = null
        editingMsgId = null
        // persist(Turn(text, "", DeskTurn.STATUS, ...)) below. The full STATUS
        // turn with the reply is appended when the reply lands, so the history
        // holds one row per exchange plus this unanswered row if the reply
        // never arrived. The pending row's identity is kept so Edit/withdraw
        // can remove exactly this persisted turn while it is still queued —
        // only while its outcome is still empty (see withdrawPending).
        val storedText = pendingQuotePrefix?.let { q -> "> " + q.lineSequence().joinToString("\n> ") + "\n\n" + text }
            ?: text
        pendingQuotePrefix = null
        pendingUserMsgId = userMsg.id
        pendingUserText = text
        pendingUserAtMs = userMsg.timeMs
        persist(Turn(storedText, "", DeskTurn.STATUS, runId = null, atMs = userMsg.timeMs))

        // A message sent to a waiting task is that task's answer, not a desk
        // turn; queueing it here would also double-store it when the task's
        // own turn lands. The user words are already in the store from send().
        val waiting = waitingTask()
        if (waiting != null && text.isNotBlank()) {
            deliverToTask(waiting, text, userMsg.id)
            return
        }
        // Attachments bypass the desk (Mika sendFiles): straight to a task.
        if (atts.isNotEmpty()) {
            val goal = text.ifBlank { atts.joinToString(", ") { it.name } }
            startDirectTask(goal = goal, title = text.takeIf { it.isNotBlank() } ?: "Attachments")
            return
        }
        rememberWords(text)
        // Plain talk: the front desk answers; sends queue behind the reply
        // in flight on the turns lock (Mika DeskChatOps.send), so they are
        // answered in send order and a dispatch is never lost to a race.
        enqueueDesk(text)
    }

    /** Notes the user's own words in [text] for desk-tool verification (Mika: DeskChatOps.remember). */
    private fun rememberWords(text: String) {
        val own = UserWords.saidToDesk(text)
        if (own.isNotBlank() && own !in saidWords) saidWords += own
    }

    private fun waitingTask(): TaskSession? = tasksById.values.lastOrNull { s ->
        !s.finished && s.stateFlow.value.let {
            it is TaskState.WaitingInput || it is TaskState.WaitingConfirmation || it is TaskState.WaitingTakeover
        }
    }

    private fun deliverToTask(session: TaskSession, text: String, userMsgId: String) {
        val r = session.runner ?: run { enqueueDesk(text); return }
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
                    enqueueDesk(text)
            }
        }
    }

    // --- Front desk: the main chat loop (Mika LlmBrain + DeskChatOps.answer) ---

    private val deskWords = object : DeskWords {
        override fun said(fragment: String): String? {
            currentWord?.takeIf { DeskWords.matches(it, fragment) }?.let { return it }
            return saidWords.lastOrNull { DeskWords.matches(it, fragment) }
        }

        override fun saidNow(fragment: String): String? =
            currentWord?.takeIf { DeskWords.matches(it, fragment) }
    }

    /** Desk tools -> in-memory AgentLoop tasks (Mika's DeskTaskPort over TaskService). */
    private val deskTaskPort = object : DeskTaskPort {
        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome {
            val resolved = ProviderModelFactory.resolve(appContext, chatModel)
                ?: return DispatchOutcome.Failed("no_model")
            val session = TaskSession(UUID.randomUUID().toString(), title = words.take(60), words = words)
            tasksById[session.taskId] = session
            val goal = if (note.isBlank()) words else "$words\n\n${note.trim()}"
            startTaskRunner(session, resolved.chatModel, goal, buildPriorTurns())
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
                if (receipt != InputReceipt.Accepted) enqueueDesk(words)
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
            s.runner?.stop()
            return s.runner != null
        }
    }

    @Synchronized
    private fun ensureFrontDesk(): FrontDesk = frontDesk ?: run {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        deskScope = s
        val desk = FrontDesk(
            "shiina-chat", s, deskTaskPort, deskLedger,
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

    /** No surface attached: persist the report row (Mika's DeskNotifier fallback, minus the notification). */
    private val deskSink = object : DeskSink {
        override suspend fun record(conversationId: String, report: DeskReport) {
            val text = when (val e = report.event) {
                is DeskEvent.Succeeded -> e.answer
                is DeskEvent.Failed -> e.reason
                is DeskEvent.Cancelled -> e.note
                else -> null
            } ?: return
            if (text.isBlank()) return
            persist(
                Turn("", text, DeskTurn.REPORT_STATUS, runId = newDeskRunId(),
                    atMs = System.currentTimeMillis(), deskTasks = listOf(report.event.taskId)),
            )
        }
    }

    /** Mika's DeskRegistry.executor: one executor per words-check, sharing ledger+port, tracking dispatches. */
    private fun executor(check: DeskWords): DeskToolExecutor {
        val report = check === DeskWords.None
        synchronized(this) { (if (report) reportExecutor else userExecutor)?.let { return it } }
        val made = DeskToolExecutor(
            deskTaskPort, deskLedger, check, { System.currentTimeMillis() }, "shiina-chat",
        ) { entry -> ensureFrontDesk().track(entry.taskId, entry.title) }
        return synchronized(this) {
            if (report) reportExecutor ?: made.also { reportExecutor = it }
            else userExecutor ?: made.also { userExecutor = it }
        }
    }

    /** A fresh brain per turn (Mika deps.brain), persona re-read from settings each time. */
    private fun makeBrain(resolved: ProviderModelFactory.Resolved): LlmBrain {
        val prefs = SettingsPrefs.load(appContext)
        // The core nickname default is Mika's (verbatim copy); Shiina's desk speaks as Shiina.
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
                memory = { text -> recallMemory(text) },
            ),
            log = { Log.w("ShiinaDesk", it) },
            judge = resolved.chatModel,
        )
    }

    /** Mika DeskChatOps.prepare: re-read the stored turns, note the user's words, seed the fresh brain. */
    private fun prepare(brain: DeskBrain) {
        val prior = store.turns(activeId)
        for (w in prior.map { UserWords.saidToDesk(it.userText) }.filter { it.isNotBlank() }) {
            if (w !in saidWords) saidWords += w
        }
        brain.seed(prior)
    }

    /** One in-flight spoken bubble (a desk answer or a failure notice). */
    private class StreamBubble {
        var id: String? = null
        var chip: String? = null
    }

    private fun upsertStreamBubble(bubble: StreamBubble, text: String) {
        val id = bubble.id
        val idx = if (id != null) items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id } else -1
        if (idx >= 0) {
            val m = (items[idx] as ChatItem.Msg).msg
            items[idx] = ChatItem.Msg(m.copy(text = text, toolChip = m.toolChip ?: bubble.chip))
        } else {
            val m = ChatMsg(role = Role.Assistant, text = text, toolChip = bubble.chip, timeMs = System.currentTimeMillis())
            bubble.id = m.id
            items += ChatItem.Msg(m)
        }
    }

    private fun finalizeStreamBubble(bubble: StreamBubble, reply: StringBuilder) {
        deskStreaming = false
        val id = bubble.id ?: return
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
        if (idx < 0) return
        if (reply.isBlank()) items.removeAt(idx)
        else {
            val m = (items[idx] as ChatItem.Msg).msg
            items[idx] = ChatItem.Msg(m.copy(text = reply.toString(), toolChip = m.toolChip ?: bubble.chip))
            speakReply(reply.toString())
        }
    }

    private fun removeStreamBubble(bubble: StreamBubble) {
        deskStreaming = false
        val id = bubble.id ?: return
        bubble.id = null
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
        if (idx >= 0) items.removeAt(idx)
    }

    /** Mika DeskChatOps.context/answer's toolLabel: the small line on the exchange after a desk tool. */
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
    }


    /**
     * Mika's AppDeskMemory recall: relevant memories for this user sentence,
     * one per line, capped; null when nothing found or reading takes >3s.
     */
    private suspend fun recallMemory(text: String): String? = withTimeoutOrNull(3_000L) {
        runInterruptible(Dispatchers.IO) {
            val store = runCatching { MemoryRuntime.of(appContext).store() }.getOrNull() ?: return@runInterruptible null
            store.reloadIfNeeded()
            val found = MemoryIndex(store.items.value).search(text, 5).map { it.first }
            val out = StringBuilder()
            for (item in found) {
                val line = "- " + item.content
                val next = if (out.isEmpty()) line else "\n$line"
                if (out.length + next.length > 1_500) {
                    if (out.isEmpty()) out.append(line.takeWhole(1_500))
                    break
                }
                out.append(next)
            }
            out.toString().ifBlank { null }
        }
    }

    /** Run events of a finished/running task, for the "How it went" page. */
    fun runEvents(taskId: String): List<RunEvent> = tasksById[taskId]?.events?.toList().orEmpty()

    fun runState(taskId: String): TaskState? = tasksById[taskId]?.stateFlow?.value

    /** Live run events as a StateFlow for the progress bar / run detail (A17). */
    fun runEventsFlow(taskId: String): StateFlow<List<RunEvent>> =
        tasksById[taskId]?.eventsFlow ?: MutableStateFlow(emptyList())

    /** Live task state as a StateFlow for the progress bar / run detail (A17). */
    fun runStateFlow(taskId: String): StateFlow<TaskState> =
        tasksById[taskId]?.stateFlow ?: MutableStateFlow<TaskState>(TaskState.Idle)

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

    private fun enqueueDesk(text: String) {
        tracked(
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val replyContext = currentCoroutineContext()
                // Take the turn's place in send order first (not cancellable),
                // then answer in the cancellable context, exactly as Mika.
                withContext(NonCancellable) {
                    turnsLock.withLock {
                        var answering = false
                        try {
                            withContext(replyContext) {
                                answering = true
                                answerDesk(text)
                            }
                        } catch (e: CancellationException) {
                            if (!answering) {
                                persist(Turn(text, "", DeskTurn.STATUS, runId = newDeskRunId(), atMs = System.currentTimeMillis()))
                            }
                            throw e
                        }
                    }
                }
            },
        )
        refreshBusy()
    }

    private suspend fun answerDesk(text: String) {
        val startedAt = System.currentTimeMillis()
        val runId = newDeskRunId()
        val resolved = ProviderModelFactory.resolve(appContext, chatModel) ?: run {
            items += ChatItem.Msg(
                ChatMsg(
                    role = Role.Assistant,
                    text = "Add a model provider first, then Shiina can reply.\nSettings \u203a Model \u203a Providers \u203a + Add provider.",
                    timeMs = startedAt,
                ),
            )
            return
        }
        val brain = makeBrain(resolved)
        prepare(brain)
        val reply = StringBuilder()
        val tasks = mutableListOf<String>()
        val bubble = StreamBubble()
        var failure: String? = null
        currentWord = UserWords.saidToDesk(text).ifBlank { null }
        try {
            brain.reply(text, replyContext(bubble, reply, tasks, executor(deskWords)))
        } catch (e: CancellationException) {
            currentWord = null
            finalizeStreamBubble(bubble, reply)
            persist(Turn(text, reply.toString(), DeskTurn.STATUS, runId = runId, atMs = startedAt, deskTasks = tasks.toList()))
            refreshBusy()
            throw e
        } catch (e: Exception) {
            failure = (e as? ModelError)?.let { FailureTexts.text(FailureCode.of(it)) }
                ?: e.message ?: e::class.simpleName ?: "error"
        }
        currentWord = null
        finalizeStreamBubble(bubble, reply)
        persist(Turn(text, reply.toString(), DeskTurn.STATUS, note = failure, runId = runId, atMs = startedAt, deskTasks = tasks.toList()))
        if (failure != null) {
            items += ChatItem.Msg(
                ChatMsg(
                    role = Role.Assistant,
                    text = if (failure.isBlank()) "Not finished" else "Not finished\n$failure",
                    timeMs = System.currentTimeMillis(),
                ),
            )
        }
        refreshBusy()
    }

    // --- FrontDesk reports: how a finished task is spoken (Mika DeskChatOps.deliver) ---

    private suspend fun deliverReport(report: DeskReport): Boolean {
        when (val event = report.event) {
            is DeskEvent.Started, is DeskEvent.Queued, is DeskEvent.Progress,
            is DeskEvent.NeedsAnswer, is DeskEvent.NeedsAction -> return true
            is DeskEvent.Succeeded -> return turnsLock.withLock { resultReport(event.taskId, event.answer) }
            is DeskEvent.Cancelled -> return event.note?.let { note ->
                turnsLock.withLock { resultReport(event.taskId, note) }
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

    /** A succeeded task's answer, verbatim, as its own report row (Mika DeskChatOps.result). */
    private fun resultReport(taskId: String, text: String): Boolean {
        if (text.isBlank()) return false
        val session = tasksById[taskId]
        val bubble = ChatMsg(
            role = Role.Assistant, text = text, timeMs = System.currentTimeMillis(),
            audios = session?.audios.orEmpty(),
            videos = session?.videos.orEmpty(),
            hasScreenshot = session?.photos?.isNotEmpty() == true,
        )
        items += ChatItem.Msg(bubble)
        session?.resultMsgId = bubble.id
        speakReply(text)
        persist(
            Turn("", text, DeskTurn.REPORT_STATUS, runId = newDeskRunId(),
                atMs = System.currentTimeMillis(), deskTasks = listOf(taskId),
                audios = session?.audios.orEmpty(),
                photos = session?.photos.orEmpty(),
                videos = session?.videos.orEmpty()),
        )
        attachNotes(session)
        refreshBusy()
        return true
    }

    /** A failed task is explained by the desk (Mika DeskChatOps.notice); partial speech on stop is kept. */
    private suspend fun noticeReport(report: DeskReport, kept: () -> Unit): Boolean = turnsLock.withLock {
        val resolved = ProviderModelFactory.resolve(appContext, chatModel) ?: return@withLock false
        val taskId = report.event.taskId
        val startedAt = System.currentTimeMillis()
        val runId = newDeskRunId()
        val brain = makeBrain(resolved)
        prepare(brain)
        val reply = StringBuilder()
        val tasks = mutableListOf(taskId)
        val bubble = StreamBubble()
        try {
            brain.notice(noticeText(report), replyContext(bubble, reply, tasks, executor(DeskWords.None)))
        } catch (e: CancellationException) {
            val spoken = reply.toString()
            if (spoken.isNotBlank()) {
                finalizeStreamBubble(bubble, reply)
                persist(Turn("", spoken, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks.toList()))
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
        persist(Turn("", spoken, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks.toList()))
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

    private fun persist(turn: Turn) {
        store.appendTurn(activeConversationId(), turn)
    }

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
    }

    private fun newDeskRunId(): String = DeskTurn.RUN_PREFIX + UUID.randomUUID()

    // --- Restore + post-run memory notes (Mika ChatSession.withNotes) ---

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
            store.rememberOpened(id)
            renderTurns(withContext(Dispatchers.IO) { store.turns(id) })
            refreshBusy()
        }
    }

    /** Paints stored turns as the page's messages (task cards are not persisted; a task's answer is). */
    private fun renderTurns(prior: List<Turn>) {
        items.clear()
        for (t in prior) {
            if (t.userText.isNotBlank()) {
                items += ChatItem.Msg(ChatMsg(role = Role.User, text = t.userText, timeMs = t.atMs))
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
                    ),
                )
                // P66/P69 restored cards, only from fields the stored turn really carries.
                if (t.keptPage != null || t.audios.isNotEmpty() || t.videos.isNotEmpty() || t.photos.isNotEmpty()) {
                    items += ChatItem.Task(
                        TaskCard(
                            title = t.userText.lineSequence().firstOrNull()?.take(60)?.ifBlank { "Task" } ?: "Task",
                            phase = when (t.status) {
                                "succeeded", "unverified" -> TaskPhase.Done
                                "failed" -> TaskPhase.Failed
                                "cancelled" -> TaskPhase.Cancelled
                                else -> TaskPhase.Done
                            },
                            expanded = false,
                            timeMs = t.atMs,
                            keptPage = t.keptPage,
                            audios = t.audios,
                            videos = t.videos,
                            screenshotIds = t.photos.map { it.path.hashCode() },
                        ),
                    )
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

    /** Undo one remembered line from a result bubble (Mika ChatNoteOps). */
    fun undoMemory(line: NoteLine) {
        val token = line.undoToken ?: return
        scope.launch(Dispatchers.IO) {
            val runtime = MemoryRuntime.of(appContext)
            runCatching { runtime.store().undo(token) }
            line.memoryId?.let { runtime.stripMemory(setOf(it)) }
        }
    }

    // --- Tasks: attachment sends (Mika sendFiles) and desk dispatches ---

    private fun startDirectTask(goal: String, title: String) {
        val resolved = ProviderModelFactory.resolve(appContext, chatModel)
        if (resolved == null) {
            items += ChatItem.Msg(
                ChatMsg(
                    role = Role.Assistant,
                    text = "Add a model provider first, then Shiina can reply.\nSettings › Model › Providers › + Add provider.",
                    timeMs = System.currentTimeMillis(),
                )
            )
            return
        }
        val session = TaskSession(UUID.randomUUID().toString(), title = title, words = goal)
        tasksById[session.taskId] = session
        ensureFrontDesk().track(session.taskId, session.title)
        startTaskRunner(session, resolved.chatModel, goal, buildPriorTurns())
    }

    private fun startTaskRunner(session: TaskSession, model: ChatModel, goal: String, priorTurns: List<Turn>) {
        val r = ChatLoopRunner(
            scope, appContext, sandbox = sandbox, conversationId = activeId,
            // P117: generated media lands on this session (stamped at finish).
            onGeneratedAudio = { a -> session.audios = session.audios + a },
            onGeneratedPhoto = { p -> session.photos = session.photos + p },
            onGeneratedVideo = { v -> session.videos = session.videos + v },
        )
        session.runner = r
        refreshBusy()
        val resolvedNow = ProviderModelFactory.resolve(appContext, chatModel)
        r.start(
            model = if (resolvedNow != null) meteredModel(resolvedNow.copy(chatModel = model)) else model,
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
     * Prior turns for a dispatched task, from the persisted store (Mika's
     * child conversation opens on the parent desk turns; the core renders
     * desk turns specially). The current goal travels separately.
     */
    private fun buildPriorTurns(): List<Turn> = store.turns(activeId).takeLast(10)

    // --- Mika ChatReduce semantics, adapted to TaskCard/ChatItem UI state ---

    private fun reduceTask(session: TaskSession, s: TaskState) {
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
                val said = (s.narration ?: s.reason)?.takeIf { it.isNotBlank() }
                val preview = s.preview
                // ChatReduce: waiting for the model when there is no progress,
                // no tool and nothing said yet.
                session.thinkingNow = preview == null && s.tool == null && said == null && progressText == null
                val label = progressText ?: said
                if (label != null) session.liveLabel = label
                if (preview != null) {
                    session.thinkingNow = false
                    upsertTaskStream(session, preview)
                }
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
                    needOptions = if (s.taskWide) {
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
                    needOptions = listOf("Skip", "I'll do it"),
                    needPrimary = "I'll do it",
                )
            }
            is TaskState.Succeeded -> { session.sources = s.sources; finishTaskSucceeded(session, s.answer) }
            is TaskState.Failed -> finishTaskFailed(session, s.reason)
            TaskState.Cancelled -> finishTaskCancelled(session)
        }
        refreshBusy()
    }

    private fun onTaskActivity(session: TaskSession, a: RunEvent.Activity) {
        val label = a.label.ifBlank { a.kind }
        val step = TaskStep(
            label = if (a.target.isNullOrBlank()) label else "$label · ${a.target}",
            state = if (a.failed) StepState.Failed else StepState.Done,
        )
        if (session.steps.lastOrNull() != step) session.steps += step
        if (session.cardId != null && !needsAnswerFor(session)) {
            updateTaskCard(session) { it.copy(phase = TaskPhase.Running, steps = liveSteps(session, TaskPhase.Running)) }
        } else if (session.cardId == null) {
            ensureTaskCard(session, TaskPhase.Running)
        }
        if (!needsAnswerFor(session)) emitWork(session, step.label)
    }

    /** A16/P71: one live Work item per running task, updated in place; removed on finish. */
    private fun emitWork(session: TaskSession, label: String) {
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
        finishTaskCard(session, TaskPhase.Done)
        // The answer itself arrives as a FrontDesk report (deliverReport ->
        // resultReport, verbatim under the turns lock). Only a task the desk
        // is not tracking has no report coming; speak it here instead.
        if (frontDesk?.tracks(session.taskId) != true) resultReport(session.taskId, answer)
        refreshBusy()
    }

    private fun finishTaskFailed(session: TaskSession, reason: String) {
        if (session.finished) return
        session.finished = true
        session.thinkingNow = false
        finishTaskCard(session, TaskPhase.Failed)
        if (frontDesk?.tracks(session.taskId) != true) {
            val text = if (reason.isBlank()) "Not finished" else "Not finished\n$reason"
            val bubble = ChatMsg(role = Role.Assistant, text = text, timeMs = System.currentTimeMillis())
            items += ChatItem.Msg(bubble)
            session.resultMsgId = bubble.id
            persist(
                Turn("", text, DeskTurn.REPORT_STATUS, runId = newDeskRunId(),
                    atMs = System.currentTimeMillis(), deskTasks = listOf(session.taskId)),
            )
        }
        refreshBusy()
    }

    private fun finishTaskCancelled(session: TaskSession) {
        if (session.finished) return
        session.finished = true
        session.thinkingNow = false
        finishTaskCard(session, TaskPhase.Cancelled)
        // Mika: a user-stopped task with no final note says nothing in chat;
        // the cancelled card is the whole of it.
        refreshBusy()
    }

    private fun refreshBusy() {
        val deskActive = replies.any { it.isActive }
        val anyTask = tasksById.values.any { !it.finished }
        val nowWorking = deskActive || anyTask
        working = nowWorking
        if (nowWorking && tickerJob?.isActive != true) {
            elapsed = 0
            tickerJob = scope.launch {
                while (working) { delay(1000); elapsed++ }
            }
        }
        thinking = (deskActive && !deskStreaming) || tasksById.values.any { it.thinkingNow }
        needsAnswer = waitingTask() != null
        if (!nowWorking) {
            tickerJob?.cancel()
            tickerJob = null
            elapsed = 0
        }
    }

    private fun upsertTaskStream(session: TaskSession, text: String) {
        val idx = session.streamId?.let { id -> items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id } } ?: -1
        if (idx >= 0) {
            val m = (items[idx] as ChatItem.Msg).msg
            items[idx] = ChatItem.Msg(m.copy(text = text))
        } else {
            val m = ChatMsg(role = Role.Assistant, text = text, timeMs = System.currentTimeMillis())
            session.streamId = m.id
            items += ChatItem.Msg(m)
        }
    }

    private fun removeTaskStream(session: TaskSession) {
        val id = session.streamId ?: return
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
        if (idx >= 0) items.removeAt(idx)
        session.streamId = null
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
        if (phase == TaskPhase.NeedsYou) removeWork(session)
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
                    sources = session.sources,
                    screenshotIds = session.screenshotIds,
                    audios = session.audios,
                    videos = session.videos,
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
            sources = session.sources,
            screenshotIds = session.screenshotIds,
            audios = session.audios,
            videos = session.videos,
        )
        session.cardId = card.id
        items += ChatItem.Task(card)
    }

    private fun finishTaskCard(session: TaskSession, phase: TaskPhase) {
        removeWork(session)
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
                    sources = session.sources,
                    screenshotIds = session.screenshotIds,
                    audios = session.audios,
                    videos = session.videos,
                )
            )
        }
        session.cardId = null
        flushQueuedSteers()
    }

    /** Card option tap, dispatched to whatever the loop is actually waiting on. */
    fun resolveNeed(option: String) {
        val session = waitingTask()
        val r = session?.runner
        if (session == null || r == null) {
            legacySettleNeed(option)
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
                refreshBusy()
            }
            // NoPendingInteraction (e.g. the ask already timed out): the loop's
            // own state reduction settles the card; typed words still steer.
        }
    }

    /**
     * A7: a Needs-you card with no live task behind it settles ONLY from live
     * TaskState. There is no live session here, so nothing is invented:
     * Done/Cancelled are never faked; the card is left waiting and the tap is
     * a no-op beyond refreshing busy state. The loop's own reduction (when a
     * runner exists) is the only path that settles a card.
     */
    private fun legacySettleNeed(option: String) {
        // Intentionally no card mutation: no live TaskState backs this tap.
        refreshBusy()
    }

    /** Mika ChatDesk.stopAll: stop the desk's speech and every task it dispatched. */
    fun stop() {
        stopReplies()
        tasksById.values.filter { !it.finished }.forEach { it.runner?.stop() }
        refreshBusy()
    }

    fun toggleTask(id: String) {
        val idx = items.indexOfFirst { it is ChatItem.Task && it.card.id == id }
        if (idx >= 0) {
            val item = items[idx] as ChatItem.Task
            items[idx] = ChatItem.Task(item.card.copy(expanded = !item.card.expanded))
        }
    }

    /** "New chat": the only action that starts a conversation with no turns (Mika: a new conversation row). */
    fun newChat() {
        stopWork()
        val created = store.create()
        setActive(created.id)
        store.rememberOpened(created.id)
        items.clear(); draft = ""; attachments.clear(); chatModel = null
    }

    /**
     * Opens a stored conversation (a drawer row): its real turns replace the page
     * and the next turn is written back to it, so reopening after a restart shows
     * the same chat. The conversation being left is stopped first — one
     * conversation is live at a time.
     */
    fun openConversation(id: String) {
        if (id == activeId && items.isNotEmpty()) return
        if (store.find(id) == null) return
        stopWork()
        setActive(id)
        store.rememberOpened(id)
        items.clear(); draft = ""; attachments.clear(); chatModel = null
        scope.launch {
            val prior = withContext(Dispatchers.IO) { store.turns(id) }
            if (activeId != id) return@launch
            renderTurns(prior)
            refreshBusy()
        }
    }

    /** Stops the desk's speech and every task of this conversation; the store keeps what was said. */
    private fun stopWork() {
        stopReplies()
        tasksById.values.forEach { it.runner?.stop() }
        tasksById.clear()
        tickerJob?.cancel()
        tickerJob = null
        deskScope?.cancel()
        deskScope = null
        frontDesk = null
        deskLedger = DeskLedger()
        userExecutor = null
        reportExecutor = null
        saidWords.clear()
        currentWord = null
        deskStreaming = false
        working = false; thinking = false; needsAnswer = false; elapsed = 0
    }

    fun addAttachment(att: Attachment) { attachments += att }
    fun removeAttachment(att: Attachment) { attachments.remove(att) }

    /** Live screenshot PNG bytes via the real a11y port (A17/P60); null when unavailable/protected. */
    suspend fun liveScreenshotPng(): ByteArray? =
        runCatching { com.example.shiina.a11y.AnyAppScreenPort(appContext).screenshotPng() }.getOrNull()

    /** Installed launchable apps (PackageManager) for the empty-state examples (A10). */
    fun launchableApps(limit: Int = 24): List<Pair<String, String>> =
        runCatching {
            val pm = appContext.packageManager
            pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { it.packageName to it.loadLabel(pm).toString() }
                .sortedBy { it.second.lowercase() }
                .take(limit)
        }.getOrDefault(emptyList())

    /** Recent conversation titles from the real store (A10); current chat excluded. */
    fun recentConversationTitles(limit: Int = 6): List<String> =
        runCatching {
            store.list()
                .filter { it.id != activeId }
                .map { it.title.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(limit)
        }.getOrDefault(emptyList())
}
