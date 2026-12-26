package com.example.shiina.core.agent

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.action.Refusals
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.DeclareResult
import com.example.shiina.core.safety.gate.TargetAppRestoreFailed
import com.example.shiina.core.general.RequestConfirmation
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.HandBack
import com.example.shiina.core.tool.HandBackOutcome
import com.example.shiina.core.tool.Outcome
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.run.Interaction
import com.example.shiina.core.run.LocalInteraction
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Wait for the user: answer a follow-up question, hand back a takeover, answer a confirmation. During the wait the outward state shows waiting, then the caller-supplied [running] takes over again;
 * the user's decision (or a timeout, skip) becomes this call's tool result. The UI hands the user's answer in through methods such as [answerInput].
 */
internal class UserExchange(
    private val tools: ToolDispatcher,
    private val confirmations: ConfirmationGate?,
    /** Time limit for waiting on a confirmation answer; on expiry counts as decline; null means wait indefinitely. */
    private val confirmTimeoutMs: Long?,
    private val inputTimeoutMs: Long,
    /** What the user said this time (for memory_save quote checking); null when not collecting. */
    private val utterances: () -> UserUtterances?,
    private val setState: (TaskState) -> Unit,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
    /** Auto-mode decider (see AgentLoop.autoConfirm); null = always ask the user. */
    private val autoConfirm: (suspend (com.example.shiina.core.safety.gate.ConfirmationRequest) -> ConfirmChoice?)? = null,
) {
    private var threadId = "local"
    private var provenance = RunProvenance()
    private var interaction: Interaction = LocalInteraction
    @Volatile var activeAsk: Delivery.Ask? = null
        private set
    @Volatile private var takeoverReply: CompletableDeferred<HandBack>? = null
    // Nullable element: cancelInput completes this with null (no_answer)
    // instead of cancelling it, so await() returns null rather than
    // throwing CancellationException into the calling loop.
    @Volatile private var inputReply: CompletableDeferred<String?>? = null
    @Volatile private var confirmationReply: CompletableDeferred<ConfirmChoice>? = null
    /** Answer converted to the form given to the model (with the user's screen, replaced by an explanation, see [UserScreenTurns.asText]); unchanged by default. */
    var answerText: suspend (String) -> String = { it }

    fun begin(thread: String, run: RunProvenance, channel: Interaction = LocalInteraction) {
        threadId = thread
        provenance = run
        interaction = channel
        activeAsk = null
    }

    private fun ask(kind: Delivery.Ask.Kind, text: String): Delivery.Ask =
        Delivery.Ask(UUID.randomUUID().toString(), threadId, UUID.randomUUID().toString(), kind, text)

    private suspend fun announce(ask: Delivery.Ask): DeliveryState {
        activeAsk = ask
        return interaction.publish(ask)
    }

    private fun resolve(ask: Delivery.Ask) {
        if (activeAsk?.askId == ask.askId) activeAsk = null
        interaction.resolved(ask.askId)
    }

    private fun matches(id: String?): Boolean = id == null || activeAsk?.askId == id

    fun resumeAfterTakeover(result: HandBack, askId: String? = null): Boolean =
        if (matches(askId)) takeoverReply?.complete(result) ?: false else false

    /** Return false when there is no question being waited on (already timed out, already answered). */
    fun answerInput(text: String, askId: String? = null): Boolean =
        if (matches(askId)) inputReply?.complete(text) ?: false else false

    /** A channel's new instruction replaces the old question: end this wait, do not let the old task occupy the session indefinitely.
     * IMP-158: completes the pending wait with null (no_answer) — never
     * cancelling the deferred, so no CancellationException is thrown into
     * the loop awaiting it; the loop sees the same null as a timeout. */
    fun cancelInput(askId: String): Boolean {
        val ask = activeAsk
        if (ask?.askId != askId || ask.kind != Delivery.Ask.Kind.Input) return false
        val pending = inputReply ?: return false
        return pending.complete(null)
    }

    fun answerConfirmation(choice: ConfirmChoice, askId: String? = null): Boolean =
        if (matches(askId)) confirmationReply?.complete(choice) ?: false else false

    /** Task ended: wait for no more answers. */
    fun clear() {
        takeoverReply = null
        inputReply = null
        confirmationReply = null
        activeAsk = null
    }

    /** Wait for the user to answer a follow-up question, at most [inputTimeoutMs] (or [timeoutMs] when given); timeout returns null. The user's answer may be a verification code or similar, and is not recorded. */
    suspend fun awaitAnswer(prompt: String, options: List<String>?, timeoutMs: Long? = null): String? {
        if (provenance.attendance == Attendance.Unattended) return null
        val pending = CompletableDeferred<String?>().also { inputReply = it }
        val ask = ask(Delivery.Ask.Kind.Input, prompt)
        activeAsk = ask
        setState(TaskState.WaitingInput(prompt, options))
        emit(RunEvent.State(now(), "waiting_input", detail(prompt)))
        return try {
            if (announce(ask) == DeliveryState.Failed) null
            else withTimeoutOrNull(timeoutMs ?: inputTimeoutMs) { pending.await() }
        } finally {
            inputReply = null
            resolve(ask)
        }.also { if (it == null) emit(RunEvent.State(now(), "no_answer", detail(prompt))) else utterances()?.add(UserWords.said(com.example.shiina.core.screen.user.UserScreenMessage.parse(it).words, tools)) }?.let { answerText(it) }
    }

    suspend fun input(o: Outcome.Input, running: TaskState): ToolExecution {
        val answer = awaitAnswer(o.prompt, o.options)
        // Facts the user gave in the task are also a basis for checking
        answer?.let { tools.noteUserAnswer(o.prompt, it) }
        setState(running)
        return ToolExecution(buildJsonObject {
            if (answer != null) { put("ok", true); put("answer", answer) }
            else { put("ok", false); put("error", "no_answer"); put("message", INPUT_TIMEOUT_MESSAGE); put("recoverable", true); put("counts_as_failure", false) }
        })
    }

    /** Wait for the user to hand back; cancel-task (aborted) returns null. The wait does not time out, so the task scene is not lost while the user is still needed. */
    suspend fun takeover(o: Outcome.Takeover, running: TaskState): ToolExecution? {
        if (provenance.attendance == Attendance.Unattended || provenance.origin == RunOrigin.Child) return null
        val pending = CompletableDeferred<HandBack>().also { takeoverReply = it }
        val ask = ask(Delivery.Ask.Kind.Takeover, o.message)
        activeAsk = ask
        setState(TaskState.WaitingTakeover(o.reason, o.message, o.item, o.amount, o.address))
        emit(RunEvent.State(now(), "waiting_takeover", detail(o.message)))
        val since = now()
        val back = try {
            if (announce(ask) == DeliveryState.Failed) return null
            pending.await()
        } finally { takeoverReply = null; resolve(ask) } ?: return null
        back.note?.let { utterances()?.add(it) }
        tools.noteTakeover(o.reason, back)
        val outcome = if (back.userFinished && back.outcome == HandBackOutcome.complete) "user_finished" else back.outcome.name
        emit(RunEvent.Takeover(now(), o.reason, outcome, back.durationMs ?: (now() - since), back.inputCount))
        if (back.outcome == HandBackOutcome.aborted) return null
        setState(running)
        return ToolExecution(buildJsonObject {
            put("outcome", back.outcome.name)
            if (back.outcome == HandBackOutcome.complete) {
                put("ok", back.appReturnFailure == null)
                put("durationMs", back.durationMs ?: (now() - since))
                back.inputCount?.let { put("inputCount", it) }
                back.stoppedAt?.let { put("stoppedAt", it) }
                back.url?.let { put("url", it) }
                put("note", HANDBACK_NOTE)
                if (back.userFinished) { put("userFinished", true); put("instruction", USER_FINISHED_PROMPT) }
                back.note?.takeIf { it.isNotBlank() }?.let { put("userNote", it) }
            } else {
                put("ok", false)
                put("reason", if (back.outcome == HandBackOutcome.skipped) "takeover_skipped" else "takeover_timeout")
                put("counts_as_failure", false)
                put("note", NO_HANDBACK_NOTE)
            }
            back.appReturnFailure?.let {
                put("error", TargetAppRestoreFailed.CODE)
                put("message", it)
                put("recoverable", true)
                put("counts_as_failure", false)
            }
        })
    }

    /** When the declaration matches the foreground, wait for the user to answer (decline on timeout, cancellable); the tool result is the user's decision. */
    suspend fun confirm(o: Outcome.Confirm, step: Int, running: TaskState): ToolExecution {
        val g = confirmations ?: return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "unknown_tool"); put("tool", RequestConfirmation.name)
            put("message", Feedback["confirmation_unavailable"]); put("recoverable", true)
        })
        val r = o.request
        fun event(decision: String?) = RunEvent.Confirmation(now(), r.action.name, detail(r.target), detail(r.content), r.amount?.let(::detail), decision)
        fun error(code: String, message: String, recoverable: Boolean) = ToolExecution(buildJsonObject {
            put("ok", false); put("error", code); put("message", message)
            put("recoverable", recoverable); put("counts_as_failure", false)
        })
        when (g.declare(r, o.foregroundApp, o.taskWide)) {
            DeclareResult.Mismatch -> {
                emit(event("mismatch"))
                return ToolExecution(buildJsonObject {
                    put("ok", false); put("error", "confirmation_mismatch")
                    put("message", Feedback.format("confirm_app_mismatch", "app" to r.app, "foreground" to (o.foregroundApp ?: "unknown")))
                    put("recoverable", true)
                })
            }
            DeclareResult.Declined -> {
                emit(event("declined_before"))
                return error("confirmation_declined", CONFIRMATION_DECLINED, recoverable = false)
            }
            DeclareResult.Unsupported -> return error("payment_requires_takeover", Refusals.PAYMENT_TAKEOVER, recoverable = true)
            DeclareResult.Pending -> Unit
        }
        // Payment is approved only on the phone, with someone present: tasks started from a channel, a schedule or MCP are not asked
        if (o.payment && (provenance.origin != RunOrigin.Ui || provenance.attendance == Attendance.Unattended)) {
            g.decide(ConfirmChoice.Deny, step)
            emit(event("declined_remote"))
            return error("confirmation_declined", CONFIRMATION_DECLINED, recoverable = false)
        }
        // Auto mode: the decision model answers instead of the user — never
        // for pay actions (already refused by declare() above into
        // takeover; the guard here is belt-and-braces), and only on the
        // owner's own tasks (the same precondition the Ask path below
        // requires to be reachable at all). Note o.payment is NOT the
        // guard: the request_confirmation tool sets it for every ask,
        // money-spending or not. A null verdict (no model, low
        // confidence, failure) falls back to Ask for this step, so the
        // task pauses on the confirmation card as before.
        if (r.action != com.example.shiina.core.safety.gate.IrrevAction.pay && provenance.ownerTask && autoConfirm != null) {
            val decided = try {
                autoConfirm.invoke(r)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (decided != null) {
                g.decide(decided, step)
                emit(event(if (decided.approved) "auto_approved" else "auto_declined"))
                return if (decided.approved) ToolExecution(buildJsonObject { put("ok", true); put("approved", true); put("message", CONFIRMATION_APPROVED) })
                else error("confirmation_declined", CONFIRMATION_DECLINED, recoverable = false)
            }
        }
        // What a tool declares must be asked about (dialing, reset/clearing): ask on the phone; a task in the owner's private chat is asked in that private chat; scheduled tasks ask the owner's bound channel.
        // When nobody can be reached (scheduled task with no bound channel, group chat, computer, sub-task), do not do it, and tell the model this step awaits the owner's approval
        val reachable = provenance.ownerTask &&
            if (provenance.origin == RunOrigin.Ui) provenance.attendance != Attendance.Unattended else interaction.remote
        if (!reachable) {
            g.decide(ConfirmChoice.Deny, step)
            emit(event("unreachable"))
            return ToolExecution(Refusals.unavailable())
        }
        val pending = CompletableDeferred<ConfirmChoice>().also { confirmationReply = it }
        // IMP-182: the published ask must carry the same taskWide offer as
        // the in-app card (WaitingConfirmation below, from o.taskWide), or
        // channel adapters can never render the task-wide button (their
        // buttons key off Delivery.Ask.taskWide) even though the gate would
        // honour a Task choice. Payment asks never reach here with
        // taskWide (declare() refuses pay; Risk.taskWide is non-money only).
        val ask = ask(Delivery.Ask.Kind.Confirm, listOfNotNull(r.target.takeIf { it.isNotBlank() && it !in r.content }, r.content, r.amount)
            .joinToString(" ")).copy(taskWide = o.taskWide)
        activeAsk = ask
        setState(TaskState.WaitingConfirmation(r, o.taskWide))
        emit(event(null))
        // With no answer (nobody by the phone) count as decline, never auto-approve
        val timeout = if (provenance.attendance == Attendance.Reachable || interaction.remote) confirmTimeoutMs ?: 15 * 60_000L else confirmTimeoutMs
        val answer = try {
            if (announce(ask) == DeliveryState.Failed) null
            else if (timeout == null) pending.await() else withTimeoutOrNull(timeout) { pending.await() }
        } finally { confirmationReply = null; resolve(ask) }
        val choice = answer ?: ConfirmChoice.Deny
        g.decide(choice, step)
        setState(running)
        emit(event(when {
            answer == null -> "timed_out"
            choice == ConfirmChoice.Task && o.taskWide -> "approved_for_task"
            choice.approved -> "approved"
            else -> "declined"
        }))
        return if (choice.approved) ToolExecution(buildJsonObject { put("ok", true); put("approved", true); put("message", CONFIRMATION_APPROVED) })
        else error("confirmation_declined", CONFIRMATION_DECLINED, recoverable = false)
    }

    private fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    companion object {
        val INPUT_TIMEOUT_MESSAGE: String get() = Feedback["no_answer_message"]
        val HANDBACK_NOTE: String get() = Feedback["handback_note"]
        val NO_HANDBACK_NOTE: String get() = Feedback["no_handback_note"]
        val USER_FINISHED_PROMPT: String get() = Feedback["user_finished_prompt"]
        val CONFIRMATION_DECLINED: String get() = Feedback["confirmation_declined"]
        val CONFIRMATION_APPROVED: String get() = Feedback["confirmation_approved"]
    }
}
