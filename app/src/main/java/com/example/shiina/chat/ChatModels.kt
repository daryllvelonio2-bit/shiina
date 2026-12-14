package com.example.shiina.chat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.agent.RunProgress
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.HandBack
import com.example.shiina.core.tool.HandBackOutcome
import com.example.shiina.settings.ProviderModelFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

enum class Role { User, Assistant }

data class Attachment(val name: String, val kind: String)

data class ChatMsg(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val text: String,
    val attachments: List<Attachment> = emptyList(),
    val toolChip: String? = null,
    val timeMs: Long? = null,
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
)

sealed interface ChatItem {
    data class Msg(val msg: ChatMsg) : ChatItem
    data class Task(val card: TaskCard) : ChatItem
    data class Work(val progress: String, val steps: List<TaskStep>, val elapsedSeconds: Int) : ChatItem
}

/**
 * Chat UI state driving the real core loop (see [ChatLoopRunner]).
 * [reduceState] is the Shiina adaptation of Mika's ChatReduce semantics:
 * Running preview -> streaming bubble, narration/progress -> current step,
 * WaitingInput/WaitingConfirmation/WaitingTakeover -> Needs-you card,
 * Succeeded/Failed/Cancelled -> finished card + assistant message.
 */
class ChatState(private val scope: CoroutineScope, private val appContext: Context) {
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

    private var runner: ChatLoopRunner? = null
    private var runJob: Job? = null
    private var tickerJob: Job? = null
    private var streamMsgId: String? = null
    private var activeCardId: String? = null
    private var runFinished = true
    private var liveLabel: String? = null
    private val activitySteps = mutableListOf<TaskStep>()
    private val pendingFollowUps = mutableListOf<String>()

    val hasHistory get() = items.any { it is ChatItem.Msg }
    val canSend get() = (draft.isNotBlank() || attachments.isNotEmpty())

    fun fillDraft(text: String) {
        draft = text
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
        val goal = text.ifBlank { atts.joinToString(", ") { it.name } }
        if (working) {
            // Typing while busy: steer the running loop through its inbox
            // (or answer it, if it is waiting on a question). See steerOrAnswer.
            // Attachment-only follow-ups have no text to steer with: queue them.
            if (text.isNotBlank()) steerOrAnswer(text, userMsg.id) else pendingFollowUps += goal
            return
        }
        startRun(goal)
    }

    private fun startRun(goal: String) {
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
        working = true
        thinking = true
        needsAnswer = false
        elapsed = 0
        runFinished = false
        streamMsgId = null
        activeCardId = null
        liveLabel = null
        activitySteps.clear()
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (working) { delay(1000); elapsed++ }
        }
        val r = ChatLoopRunner(scope, appContext)
        runner = r
        runJob = r.start(
            model = resolved.chatModel,
            goal = goal,
            priorTurns = buildPriorTurns(),
            onState = { reduceState(it) },
            onActivity = { onActivity(it) },
            onFinished = { onRunFinished(it) },
        )
    }

    /** Completed user/assistant pairs before the current goal, for the model. */
    private fun buildPriorTurns(): List<Turn> {
        val out = mutableListOf<Turn>()
        var pendingUser: String? = null
        for (item in items) {
            val m = (item as? ChatItem.Msg)?.msg ?: continue
            if (m.id == streamMsgId) continue
            when (m.role) {
                Role.User -> pendingUser = m.text.ifBlank { m.attachments.joinToString(", ") { it.name } }
                Role.Assistant -> {
                    val u = pendingUser
                    if (u != null && m.text.isNotBlank()) {
                        out += Turn(u, m.text, "succeeded")
                        pendingUser = null
                    }
                }
            }
        }
        return out.takeLast(10)
    }

    private fun steerOrAnswer(text: String, userMsgId: String) {
        val r = runner
        if (r == null) {
            pendingFollowUps += text
            return
        }
        scope.launch {
            val st = r.currentState()
            val receipt = if (st is TaskState.WaitingInput) {
                // The loop is asking a question: typed words are its answer.
                r.send(RunInput.Answer(text, r.activeAskId()))
            } else {
                // Otherwise: an interjection. The inbox cancels the in-flight
                // model request and re-asks with this text appended.
                r.send(RunInput.Steer(userMsgId, text))
            }
            when (receipt) {
                InputReceipt.Accepted -> if (st is TaskState.WaitingInput) needsAnswer = false
                // Loop already closed (finishing) or the question timed out:
                // queue the words as the next run's goal.
                InputReceipt.NextTask, InputReceipt.Closed, InputReceipt.NoPendingInteraction ->
                    pendingFollowUps += text
            }
        }
    }

    // --- Mika ChatReduce semantics, adapted to TaskCard/ChatItem UI state ---

    private fun reduceState(s: TaskState) {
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
                thinking = preview == null && s.tool == null && said == null && progressText == null
                val label = progressText ?: said
                if (label != null) liveLabel = label
                if (preview != null) {
                    thinking = false
                    upsertStream(preview)
                }
                if (activeCardId != null) {
                    updateActiveCard { it.copy(phase = TaskPhase.Running, steps = liveSteps(TaskPhase.Running)) }
                } else if (s.tool != null) {
                    ensureCard(TaskPhase.Running)
                }
            }
            is TaskState.Held -> when {
                s.reason.queued -> {
                    thinking = false
                    if (s.reason.why.isNotBlank()) liveLabel = s.reason.why
                    ensureCard(TaskPhase.Queued)
                }
                s.reason.needsYou -> {
                    thinking = false
                    needsAnswer = true
                    ensureCard(
                        TaskPhase.NeedsYou,
                        needTitle = s.reason.why.ifBlank { "Needs you" },
                    )
                }
                else -> {
                    // Still working (e.g. waiting for a seat): keep the card running.
                    thinking = false
                    if (s.reason.why.isNotBlank()) liveLabel = s.reason.why
                    if (activeCardId != null) {
                        updateActiveCard { it.copy(phase = TaskPhase.Running, steps = liveSteps(TaskPhase.Running)) }
                    }
                }
            }
            is TaskState.WaitingInput -> {
                thinking = false
                needsAnswer = true
                ensureCard(
                    TaskPhase.NeedsYou,
                    needTitle = "Needs your answer",
                    needBody = s.prompt,
                    needOptions = s.options.orEmpty(),
                    needPrimary = s.options?.lastOrNull(),
                )
            }
            is TaskState.WaitingConfirmation -> {
                thinking = false
                needsAnswer = true
                val req = s.request
                val body = buildList {
                    add("${req.action.name} · ${req.content}")
                    if (req.target.isNotBlank()) add(req.target)
                    req.amount?.let { add(it) }
                    if (req.app.isNotBlank()) add(req.app)
                }.joinToString("\n")
                ensureCard(
                    TaskPhase.NeedsYou,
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
                thinking = false
                needsAnswer = true
                val body = buildList {
                    add(s.message)
                    s.item?.let { add(it) }
                    s.amount?.let { add(it) }
                    s.address?.let { add(it) }
                }.joinToString("\n")
                ensureCard(
                    TaskPhase.NeedsYou,
                    needTitle = "Needs you",
                    needBody = body,
                    needOptions = listOf("Skip", "I'll do it"),
                    needPrimary = "I'll do it",
                )
            }
            is TaskState.Succeeded -> finishSucceeded(s.answer)
            is TaskState.Failed -> finishFailed(s.reason)
            TaskState.Cancelled -> finishCancelled()
        }
    }

    private fun onActivity(a: RunEvent.Activity) {
        val label = a.label.ifBlank { a.kind }
        val step = TaskStep(
            label = if (a.target.isNullOrBlank()) label else "$label · ${a.target}",
            state = if (a.failed) StepState.Failed else StepState.Done,
        )
        if (activitySteps.lastOrNull() != step) activitySteps += step
        if (activeCardId != null && !needsAnswer) {
            updateActiveCard { it.copy(phase = TaskPhase.Running, steps = liveSteps(TaskPhase.Running)) }
        } else if (activeCardId == null) {
            ensureCard(TaskPhase.Running)
        }
    }

    private fun onRunFinished(terminal: TaskState) {
        reduceState(terminal)
        if (!runFinished) return
        val next = pendingFollowUps.removeFirstOrNull() ?: return
        startRun(next)
    }

    private fun finishSucceeded(answer: String) {
        if (runFinished) return
        runFinished = true
        val text = answer.trim()
        val streamId = streamMsgId
        val streamIdx = if (streamId != null) {
            items.indexOfFirst { it is ChatItem.Msg && it.msg.id == streamId }
        } else -1
        if (streamIdx >= 0) {
            val m = (items[streamIdx] as ChatItem.Msg).msg
            if (text.isNotEmpty()) items[streamIdx] = ChatItem.Msg(m.copy(text = text))
            streamMsgId = null
        } else {
            items += ChatItem.Msg(
                ChatMsg(role = Role.Assistant, text = text.ifBlank { "Done." }, timeMs = System.currentTimeMillis())
            )
        }
        finishCard(TaskPhase.Done)
        endRunUi()
    }

    private fun finishFailed(reason: String) {
        if (runFinished) return
        runFinished = true
        removeStream()
        finishCard(TaskPhase.Failed)
        items += ChatItem.Msg(
            ChatMsg(
                role = Role.Assistant,
                text = if (reason.isBlank()) "Not finished" else "Not finished\n$reason",
                timeMs = System.currentTimeMillis(),
            )
        )
        endRunUi()
    }

    private fun finishCancelled() {
        if (runFinished) return
        runFinished = true
        removeStream()
        finishCard(TaskPhase.Cancelled)
        if (working) {
            items += ChatItem.Msg(
                ChatMsg(
                    role = Role.Assistant,
                    text = "Stopped. You can start over whenever you're ready.",
                    timeMs = System.currentTimeMillis(),
                )
            )
        }
        endRunUi()
    }

    private fun endRunUi() {
        tickerJob?.cancel()
        thinking = false
        working = false
        needsAnswer = false
    }

    private fun upsertStream(text: String) {
        val id = streamMsgId
        val idx = if (id != null) items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id } else -1
        if (idx >= 0) {
            val m = (items[idx] as ChatItem.Msg).msg
            items[idx] = ChatItem.Msg(m.copy(text = text))
        } else {
            val m = ChatMsg(role = Role.Assistant, text = text, timeMs = System.currentTimeMillis())
            streamMsgId = m.id
            items += ChatItem.Msg(m)
        }
    }

    private fun removeStream() {
        val id = streamMsgId ?: return
        val idx = items.indexOfFirst { it is ChatItem.Msg && it.msg.id == id }
        if (idx >= 0) items.removeAt(idx)
        streamMsgId = null
    }

    private fun liveSteps(phase: TaskPhase): List<TaskStep> {
        if (activitySteps.isEmpty()) {
            val label = when (phase) {
                TaskPhase.NeedsYou -> "Waiting for you"
                TaskPhase.Queued -> liveLabel ?: "Queued"
                else -> liveLabel ?: "Working"
            }
            return listOf(TaskStep(label, StepState.Current))
        }
        return when (phase) {
            TaskPhase.NeedsYou -> activitySteps.toList() + TaskStep("Waiting for you", StepState.Current)
            else -> activitySteps.mapIndexed { idx, step ->
                if (idx == activitySteps.lastIndex && step.state != StepState.Failed) {
                    step.copy(state = StepState.Current)
                } else step
            }
        }
    }

    private fun finalSteps(phase: TaskPhase): List<TaskStep> = activitySteps.map { step ->
        when {
            phase == TaskPhase.Failed && step.state == StepState.Current -> step.copy(state = StepState.Failed)
            phase != TaskPhase.Failed && step.state != StepState.Failed -> step.copy(state = StepState.Done)
            else -> step
        }
    }

    private fun cardIndex(): Int =
        items.indexOfFirst { it is ChatItem.Task && it.card.id == activeCardId }

    private fun updateActiveCard(transform: (TaskCard) -> TaskCard) {
        val idx = cardIndex()
        if (idx < 0) return
        val card = (items[idx] as ChatItem.Task).card
        items[idx] = ChatItem.Task(transform(card).copy(elapsedSeconds = elapsed))
    }

    private fun ensureCard(
        phase: TaskPhase,
        needTitle: String? = null,
        needBody: String? = null,
        needOptions: List<String> = emptyList(),
        needPrimary: String? = null,
    ) {
        val idx = cardIndex()
        if (idx >= 0) {
            val card = (items[idx] as ChatItem.Task).card
            items[idx] = ChatItem.Task(
                card.copy(
                    phase = phase,
                    steps = liveSteps(phase),
                    elapsedSeconds = elapsed,
                    needTitle = needTitle ?: card.needTitle,
                    needBody = needBody ?: card.needBody,
                    needOptions = needOptions.ifEmpty { card.needOptions },
                    needPrimary = needPrimary ?: card.needPrimary,
                )
            )
            return
        }
        val card = TaskCard(
            title = "Do the task",
            phase = phase,
            steps = liveSteps(phase),
            elapsedSeconds = elapsed,
            needTitle = needTitle,
            needBody = needBody,
            needOptions = needOptions,
            needPrimary = needPrimary,
            timeMs = System.currentTimeMillis(),
        )
        activeCardId = card.id
        items += ChatItem.Task(card)
    }

    private fun finishCard(phase: TaskPhase) {
        val idx = cardIndex()
        if (idx >= 0) {
            val card = (items[idx] as ChatItem.Task).card
            items[idx] = ChatItem.Task(
                card.copy(
                    phase = phase,
                    expanded = false,
                    elapsedSeconds = elapsed,
                    steps = finalSteps(phase),
                    needTitle = null,
                    needBody = null,
                    needOptions = emptyList(),
                    needPrimary = null,
                )
            )
        }
        activeCardId = null
    }

    /** Card option tap, dispatched to whatever the loop is actually waiting on. */
    fun resolveNeed(option: String) {
        val r = runner
        if (r == null) {
            legacyResolveNeed(option)
            return
        }
        scope.launch {
            val askId = r.activeAskId()
            val receipt = when (r.currentState()) {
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
            if (receipt == InputReceipt.Accepted) needsAnswer = false
            // NoPendingInteraction (e.g. the ask already timed out): the loop's
            // own state reduction settles the card; typed words still steer.
        }
    }

    /** Pre-loop fallback, only used if a card somehow exists without a runner. */
    private fun legacyResolveNeed(option: String) {
        needsAnswer = false
        if (option == "Refuse") {
            finishCancelled()
        } else {
            runFinished = true
            finishCard(TaskPhase.Done)
            items += ChatItem.Msg(
                ChatMsg(role = Role.Assistant, text = "Done — Shiina finished the task and your result is ready below.", timeMs = System.currentTimeMillis())
            )
            endRunUi()
        }
    }

    fun stop() {
        if (!working) return
        val r = runner
        if (r != null) {
            // Reducer sees TaskState.Cancelled and finishes the UI.
            r.stop()
        } else {
            finishCancelled()
        }
    }

    fun toggleTask(id: String) {
        val idx = items.indexOfFirst { it is ChatItem.Task && it.card.id == id }
        if (idx >= 0) {
            val item = items[idx] as ChatItem.Task
            items[idx] = ChatItem.Task(item.card.copy(expanded = !item.card.expanded))
        }
    }

    fun newChat() {
        runner?.stop()
        runJob?.cancel()
        tickerJob?.cancel()
        runner = null
        runJob = null
        streamMsgId = null
        activeCardId = null
        runFinished = true
        liveLabel = null
        activitySteps.clear()
        pendingFollowUps.clear()
        items.clear(); draft = ""; attachments.clear()
        working = false; thinking = false; needsAnswer = false; elapsed = 0; chatModel = null
    }

    /** Mock conversation for the seeded demo chat (drawer s1): user ask, bulleted answer, failed task row. */
    fun seedConversation() {
        if (items.isNotEmpty()) return
        val now = System.currentTimeMillis()
        items += ChatItem.Msg(
            ChatMsg(role = Role.User, text = "Play anime on Anilab2", timeMs = now - 64_000)
        )
        items += ChatItem.Msg(
            ChatMsg(
                role = Role.Assistant,
                text = "I couldn't get playback going in Anilab2:\n" +
                    "• The app opened, but the episode didn't start playing\n" +
                    "• The web version loaded, but the player stayed blank\n" +
                    "• Your network looks fine, so this is on the site side\n\n" +
                    "Want me to try a different source or episode?",
                timeMs = now - 58_000,
            )
        )
        items += ChatItem.Task(
            TaskCard(
                title = "Play anime",
                phase = TaskPhase.Failed,
                steps = listOf(
                    TaskStep("Opened Anilab2", StepState.Done),
                    TaskStep("Start playback", StepState.Failed),
                ),
                elapsedSeconds = 24,
                expanded = false,
                timeMs = now - 59_000,
            )
        )
    }

    fun addAttachment(att: Attachment) { attachments += att }
    fun removeAttachment(att: Attachment) { attachments.remove(att) }
}
