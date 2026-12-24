package com.example.shiina.core.agent

import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.action.ActionRecorder
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.RunInbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import com.example.shiina.core.agent.AgentLoop.Companion.VERIFYING_NOTE
import com.example.shiina.core.agent.AgentLoop.Companion.UNCONFIRMED_NOTE

// Agent loop: finishing, interruption, steering, and the closing turn
/**
 * A reply without calls is already in history and shown, and now a steer arrives: continue with the steer (return true).
 * Keep that reply on screen: the live text on the UI is cleared at the next step, so emit `reply_finished_before_steer` to hang it above the steer.
 * No steer: return false and change nothing.
 */
internal suspend fun AgentLoop.keepFinished(history: MutableList<Message>, inbox: RunInbox?): Boolean {
    val steers = inbox?.takeSteers().orEmpty()
    if (steers.isEmpty()) return false
    val current = _state.value as? TaskState.Running
    val shown = current?.preview?.trim()
    if (current?.preview != null) _state.value = current.copy(preview = null)
    // Do not truncate: this is a complete answer, and the UI must show it in full just as without a steer (its length is already bounded by the model output limit)
    if (!shown.isNullOrEmpty()) emit(RunEvent.State(now(), "reply_finished_before_steer", Redactor.text(shown)))
    appendSteers(history, steers)
    return true
}

/** A steer only cancels the model request currently being waited on (this step is not written to history; the next step re-asks with the steer); once a tool call enters the execution entry it finishes by itself. */
internal suspend fun AgentLoop.routedOrRedirect(
    inbox: RunInbox?, history: List<Message>, specs: List<ToolSpec>, track: StepTrack, step: Int, restarted: (Long) -> Unit,
    onText: ((String) -> Unit)?,
): Pair<ModelReply, ChatModel>? {
    if (inbox == null) return caller.routed(history, specs, track, step, restarted, onText)
    return coroutineScope {
        val pending = async { caller.routed(history, specs, track, step, restarted, onText) }
        select<Pair<ModelReply, ChatModel>?> {
            pending.onAwait { it }
            inbox.redirects.onReceive {
                pending.cancelAndJoin()
                null
            }
        }
    }
}

/**
 * A steer withdrew step [step]'s request: the text the user already saw (the UI preview) is recorded in history as a text-only reply,
 * followed by the steer, so what the model sees next matches what the user saw. Nothing is recorded when no text was seen or there is no steer.
 * Thinking content and half tool calls were never in the preview. The on-screen text is cleared here and hung above the steer by the `reply_interrupted` event instead.
 */
internal suspend fun AgentLoop.keepInterrupted(history: MutableList<Message>, inbox: RunInbox?, step: Int) {
    val steers = inbox?.takeSteers().orEmpty()
    interruptedStep = step
    val current = _state.value as? TaskState.Running
    val partial = current?.takeIf { it.step == step }?.preview?.trim()
    if (current?.preview != null) _state.value = current.copy(preview = null)
    if (!partial.isNullOrEmpty() && steers.isNotEmpty()) {
        history += Message(Role.Assistant, listOf(Part.Text(partial)), Author.Shiina)
        emit(RunEvent.State(now(), "reply_interrupted", RunEvent.clip(Redactor.text(partial))))
    }
    appendSteers(history, steers)
}

/**
 * The operation the user agreed to but that is not yet used, or an answered follow-up ([answered] is that question, null if something else was done afterwards): follow-through still owed before delivering the answer;
 * null when there is neither.
 */
internal fun AgentLoop.owedFollowUp(answered: String?): String? {
    confirmations?.granted?.let { r ->
        val what = listOfNotNull(r.action.name, r.target.takeIf(String::isNotBlank), r.content.takeIf(String::isNotBlank)?.let { "\"$it\"" }).joinToString(" ")
        return Feedback.format("followup_approved", "action" to what)
    }
    return answered?.let { Feedback.format("followup_answered", "prompt" to it.take(200)) }
}

/**
 * Step [step]'s reply called no tools, so its text [reply] is the final answer: review by risk ([AnswerReview]); code finds sources.
 * Review failed: when it can be sent back ([history] non-null and this task has not sent one back yet), remind the model once and return null to continue;
 * otherwise deliver anyway with the mismatched parts marked unconfirmed. [facts] is the task situation the review looks at (see [ReviewFacts]).
 */
internal suspend fun AgentLoop.conclude(task: String, reply: String, step: Int, facts: ReviewFacts, history: MutableList<Message>?): TaskState? {
    // The body was written alongside the previous call and only "as above" remains in the answer: stitch it back and deliver together (see [AnswerCarry])
    val answer = AnswerCarry.merge(carriedBody, reply)
    if (!reviewFinalAnswer) {
        val sources = review.sourcesOnly(task, answer, media)
        if (sources.isNotEmpty()) emit(RunEvent.Sources(now(), sources))
        return TaskState.Succeeded(answer, verified = false, sources = sources, reviewed = false)
    }
    val r = review.review(task, answer, step, facts, earlierGoals, media) {
        _state.value = TaskState.Running(step, VERIFYING_NOTE, reason = VERIFYING_NOTE,
            preview = (_state.value as? TaskState.Running)?.preview)
    }
    val missing = r.unconfirmed
    if (missing.isNotEmpty() && history != null && !gapsNudged) {
        gapsNudged = true
        TurnPolicy.unconfirmed(r.gaps, r.objections).let { history += ctx.notice(it.source, it.text) }
        return null
    }
    if (missing.isNotEmpty()) emit(RunEvent.Unconfirmed(now(), step, missing.map(::detail)))
    if (r.sources.isNotEmpty()) emit(RunEvent.Sources(now(), r.sources))
    return if (missing.isEmpty()) TaskState.Succeeded(answer, r.verified, r.note, r.sources, reviewed = r.reviewed)
    else TaskState.Succeeded(answer, verified = false, note = UNCONFIRMED_NOTE + missing.joinToString(", "), sources = r.sources, unconfirmed = missing)
}

/**
 * After steps run out, one final turn whose only tool is end_not_done: if done, answer in text (still reviewed, but no send-back; mismatches marked unconfirmed),
 * if not done, honestly say what was checked. A turn that gives nothing (or is truncated) still counts as steps exhausted.
 */
internal suspend fun AgentLoop.finalTurn(
    task: String, history: MutableList<Message>, specs: List<ToolSpec>, step: Int, labels: Map<String, String>, place: Place?, recorder: ActionRecorder,
    facts: ReviewFacts, inbox: RunInbox?, progress: TaskProgressTracker, closeout: Closeout = Closeout.StepLimit,
): TaskState {
    fun acceptProgress(parsed: CompletionPlanBlock.Extracted) = progress.acceptParsed(parsed, step)
    TurnPolicy.closeout(closeout, progress.state(step)).let { history += ctx.notice(it.source, it.text) }
    repeat(3) { attempt ->
        appendSteers(history, inbox)
        appendRuntimeState(history, place, labels, step, progress.pending(step))
        _state.value = TaskState.Running(step, "", progress = progress.state(step),
            subStatus = (_state.value as? TaskState.Running)?.takeIf { it.step == step }?.subStatus)
        val asked = now()
        val (reply, used) = try {
            caller.askRouted(history, TurnPolicy.finalTools(specs, tools::verb), step, onText = previewFor(step))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError.TaskBudgetExceeded) {
            return StopRules.modelFailed(e)
        } catch (e: ModelError.MonthlyBudgetExceeded) {
            return StopRules.modelFailed(e)
        } catch (e: ModelError.TaskCostBudgetExceeded) {
            return StopRules.modelFailed(e)
        } catch (e: Exception) {
            return StopRules.closeoutFailed(closeout, maxSteps)
        }
        val rawText = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
        val parsed = CompletionPlanBlock.extract(rawText)
        parsed.stage?.let { stages?.reported(it) }
        acceptProgress(parsed)
        val text = parsed.text
        history += Message(Role.Assistant, cleanReplyParts(reply.parts, text), Author.Shiina)
            .also { caller.noteReply(it, used, reply.usage) }
        val calls = ReplyCalls(reply.parts, ::acceptProgress)
        val call = calls.actions.firstOrNull { tools.verb(it.name) in TurnPolicy.FINAL_VERBS }
        val retryWaitMs = caller.lastRetryWaitMs
        val repliedAtMs = now()
        val latencyMs = repliedAtMs - asked - retryWaitMs
        emit(RunEvent.ModelReply(
            now(), step, RunEvent.clip(Redactor.text(text)), call?.name, call?.let { Redactor.args(tools.verb(it.name), it.argsJson, secretField = false) },
            reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs, retryWaitMs = retryWaitMs,
            model = used.name, role = if (caller.recordRoles) caller.roleOf(used) else null,
            group = caller.groupOf(used), repliedAtMs = repliedAtMs,
            thinking = RunEvent.thinkingText(reply.parts), // CHAT-DEBUG
        ))
        // The closing model may also receive a steer while generating. Re-answer at most twice; the rest goes to the next task.
        if (attempt < 2 && inbox?.hasSteers() == true) {
            if (!calls.isEmpty) history += calls.results()
            if (keepFinished(history, inbox)) return@repeat
        }
        if (call == null) {
            if (calls.action == null && !calls.isEmpty && text.isEmpty()) {
                history += calls.results()
                return@repeat
            }
            if (calls.action != null || text.isEmpty() || reply.stopReason == StopReason.MaxTokens) return StopRules.closeoutFailed(closeout, maxSteps)
            return conclude(task, text, step, facts, history = null)!!
        }
        val started = now()
        // Only giving up remains; nothing on the phone changes
        val exec = tools.executeRead(call)
        recorder.result(step, call.name, tools.verb(call.name), exec.content, exec.record, null, null, now() - started, "model", call.id)
        return StopRules.afterFinalTurn(exec.outcome, maxSteps)
    }
    return StopRules.closeoutFailed(closeout, maxSteps)
}
