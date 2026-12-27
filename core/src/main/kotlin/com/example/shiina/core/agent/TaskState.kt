package com.example.shiina.core.agent

import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.verify.AnswerSource

/** Numbered in the order of the first-turn checklist (from 1); only goals the model has confirmed with evidence. */
data class GoalChecklist(val items: List<String>, val confirmed: Set<Int>, val stale: Boolean)

/** Progress when a no-model replay does several steps at once; the task card and notifications say what is being done from this. */
sealed interface RunProgress {
    /** Following a remembered route, currently doing step [step]/[total]. */
    data class Replay(val step: Int, val total: Int) : RunProgress
    /** One execution of the [steps] steps the model gave (do_steps). */
    data class Batch(val steps: Int) : RunProgress
    /** Task quantity/boundary progress reported by the main model along with its work; [name] and [boundary] are already written in the user's language. */
    data class Task(val name: String, val done: Int?, val total: Int?, val boundary: String?, val goals: GoalChecklist? = null) : RunProgress {
        val display: String get() = listOfNotNull(
            name.ifBlank { null },
            done?.let { d -> total?.let { "$d/$it" } ?: d.toString() },
            boundary?.ifBlank { null },
        ).joinToString(" · ")
    }
    /**
     * Another task is using [app] (its name on screen); this step waits for it to free up (the model asked to wait when opening the app).
     * Just waiting for another task; the user need do nothing: on screen this still counts as working, not as "needs you".
     */
    data class WaitingForApp(val app: String) : RunProgress
}

/**
 * Lightweight sub-status while a long-running step keeps [TaskState.Running] live
 * instead of freezing on the outer tool name (IMP-105). Pure data + formatting;
 * producers (spawn_agent batches, ModelCaller retries/failovers) emit values,
 * the loop tags them onto Running, and app UI prefers [text] over the outer label.
 */
sealed interface SubStatus {
    /** The visible line, e.g. "2/4 subtasks done" or "Retrying (1/3) in 2s…". */
    val text: String

    /** A downstream batch is draining: [done] of [total] children finished ("failed-but-finished" counts as done). */
    data class SubtasksDone(val done: Int, val total: Int) : SubStatus {
        override val text: String get() = SubStatusText.subtasks(done, total)
    }

    /**
     * Same-model retry: retry number [attempt] (1-based: the first retry is 1) of [maxAttempts]
     * (total retries allowed = policy.maxRetries), waiting [waitMs] before the next send
     * (0 = sending now). [waitText] is the pre-formatted wait shape; see [SubStatusText.fmtWait].
     */
    data class Retrying(
        val attempt: Int, val maxAttempts: Int, val waitMs: Long,
        val waitText: String? = null,
    ) : SubStatus {
        override val text: String get() = SubStatusText.retrying(attempt, maxAttempts, waitText ?: SubStatusText.fmtWait(waitMs))
    }

    /** Failover: the current model gave up and the next in the chain/group is being asked ("toModel" / "fromModel" may be null when unknown). */
    data class SwitchingModel(val fromModel: String?, val toModel: String?) : SubStatus {
        override val text: String
            get() = if (toModel.isNullOrBlank()) "Switching model…" else "Switching to $toModel…"
    }

    /**
     * Free-form status text emitted by producers that have no shape of
     * their own (trimmed on the way in; blank trims to empty, never a fake
     * label).
     */
    data class Raw(val rawText: String) : SubStatus {
        override val text: String get() = rawText.trim()
    }
}

/** Pure formatting for [SubStatus] (IMP-105). Kept separate so producers and tests share one wording. */
object SubStatusText {
    /**
     * Wait shape for a pending retry: seconds rounded UP so a sub-second wait still reads
     * "in 1s…" while pending (0 settles to "now"); over a minute reads "1m 5s".
     */
    fun fmtWait(waitMs: Long): String {
        val secs = (waitMs + 999) / 1000
        if (secs <= 0) return "now"
        val mins = secs / 60
        val rem = secs % 60
        return if (mins > 0) "${mins}m ${rem}s" else "${rem}s"
    }

    /**
     * "Retrying (1/3) in 2s…" — attempt is 1-based (the first retry is 1), [waitText] is
     * [fmtWait]'s shape for the pending wait ("now" drops the "in …" tail).
     * maxAttempts <= 0 renders without the count.
     */
    fun retrying(attempt: Int, maxAttempts: Int, waitText: String): String {
        val count = if (maxAttempts > 0) " ($attempt/$maxAttempts)" else ""
        return if (waitText == "now") "Retrying$count…" else "Retrying$count in $waitText…"
    }

    /** Subtasks progress line; total <= 0 (unknown) renders the done count alone. */
    fun subtasks(done: Int, total: Int): String =
        if (total > 0) "$done/$total subtasks done" else "$done subtask(s) done"
}

sealed interface TaskState {
    /** The finished kinds: answered, failed, cancelled. */
    sealed interface Terminal : TaskState
    /** Not started running yet. */
    data object Idle : TaskState
    /**
     * [note] is the model's most recent sentence, or, with no sentence, the most recent tool called.
     * [tool] is the tool this step will call; empty means this step is still waiting for the model's reply (then [note] is still the previous step's).
     * [progress] non-empty means this step does several steps in a row without the model (route replay, batch execution).
     * [reason] is the intent the model wrote for this call (the reason argument); null when it wrote none.
     * [narration] is what the model wrote with this call (a progress note, not an answer); the UI's "what it is doing" prefers it, then [reason].
     * [preview] is visible text already streamed from the current model request, not yet confirmed as a final answer or tool progress.
     * [mcpConnector] is the external MCP connector being called right now (its name from config); non-empty only while that call runs.
     * [subStatus] is a lightweight live sub-status (IMP-105): spawn_agent batch progress ("2/4 subtasks done"),
     * a model retry countdown ("Retrying (1/3) in 2s…"), or a model switch — set only while that work runs,
     * null otherwise; the UI prefers it over the outer tool/narration label but never over [preview] streaming.
     */
    data class Running(
        val step: Int, val note: String, val tool: String? = null, val progress: RunProgress? = null, val reason: String? = null,
        val narration: String? = null,
        val preview: String? = null,
        val mcpConnector: String? = null,
        val subStatus: SubStatus? = null,
    ) : TaskState
    /** A capability prerequisite is currently unmet; wait here (see [GateReason]); resume Running once satisfied or the user taps continue. */
    data class Held(val reason: GateReason) : TaskState
    /** At payment, [item]/[amount]/[address] are listed separately on the takeover card; hand the outcome back with [AgentLoop.resumeAfterTakeover]. */
    data class WaitingTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : TaskState
    data class WaitingInput(val prompt: String, val options: List<String>? = null) : TaskState
    /**
     * Wait for the user to approve a money-spending or tool-declared ask-once operation; answer with [AgentLoop.answerConfirmation], waiting for an answer, cancellation or timeout (timeout counts as decline).
     * With [taskWide] the card also offers "allow this kind for the whole task" (see [com.example.shiina.core.action.Risk.taskWide]); otherwise only this once.
     */
    data class WaitingConfirmation(val request: ConfirmationRequest, val taskWide: Boolean = false) : TaskState
    /**
     * A model reply without a tool call is the [answer] itself (shown to the user as-is). Checking has three outcomes:
     * [reviewed] false means nothing was checked (chat, no checkable values in the answer, no checker model asked), so [verified] is also false and the UI marks nothing;
     * checked and everything matched: [verified] true; checked but could not be verified: [verified] false, [note] the reason.
     * [unconfirmed] is what still did not match after one bounce-back (the answer is still delivered, these parts marked unconfirmed).
     * [sources] are the reads the code found in the evidence ledger supporting the answer (the model does not write its basis).
     * Learning (experience routes, personal skills, app knowledge) looks at judged outcomes, not the checking here; see [LearnGate].
     */
    data class Succeeded(
        val answer: String, val verified: Boolean = true, val note: String? = null,
        val sources: List<AnswerSource> = emptyList(), val unconfirmed: List<String> = emptyList(),
        val reviewed: Boolean = true,
    ) : Terminal {
        /** Checked but could not be verified (marked on screen, recorded as unverified in evaluation). */
        val doubtful: Boolean get() = reviewed && !verified
    }
    /** [kind] is given by the code producing the failure itself, never guessed from [reason] text. */
    data class Failed(val reason: String, val kind: FailKind, val code: FailureCode? = null) : Terminal
    data object Cancelled : Terminal
}

/**
 * Why it stopped to wait: defined by the capability giving this prerequisite (the core does not know the specifics). [code] is the name of the state event in the run record,
 * [why] is the explanation shown to the user (may be empty), [resumable] true means the user can tap "Continue", otherwise it continues automatically once satisfied.
 * [needsYou] true means the user must do something on the phone for it to continue (counts as "needs you" on screen, not just waiting for a condition).
 * [ref] is the conversation to jump to when this reason is tapped (currently only waiting-for-a-seat uses it: which conversation is using the phone); none means no jump.
 */
data class GateReason(val code: String, val why: String = "", val resumable: Boolean = false, val needsYou: Boolean = false, val ref: String? = null) {
    /** Not started yet, queued to start (parallel full, or this conversation already has a task): starts automatically in turn; tapping Continue cannot jump the queue. */
    val queued: Boolean get() = code == QUEUED

    /** Already started, waiting for another task to finish with the phone (phone seats full): still counts as working, not queued, no action needed from you; continues automatically in turn. */
    val waitingSeat: Boolean get() = code == WAITING_SEAT

    /** Locked or screen off: continues automatically after unlocking (recorded as waiting_unlock in the run record). */
    val waitingUnlock: Boolean get() = code == WAITING_UNLOCK

    companion object {
        const val QUEUED = "queued"
        const val WAITING_SEAT = "waiting_seat"
        const val WAITING_UNLOCK = "waiting_unlock"
        const val WAITING_USER = "waiting_user"
        const val PAUSED = "paused"

        /** Queued to start; [why] is the line shown to the user (such as how many tasks are ahead). */
        fun queued(why: String) = GateReason(QUEUED, why)

        /** Waiting for a phone seat; [why] says who it is waiting for, [ref] that conversation. */
        fun waitingSeat(why: String, ref: String?) = GateReason(WAITING_SEAT, why, ref = ref)

        /** Locked or screen off: continues automatically after unlocking (recorded as waiting_unlock in the run record). */
        fun locked() = GateReason(WAITING_UNLOCK)

        /** Paused; continues only after the user taps Continue (recorded as paused in the run record, with the reason). */
        fun paused(why: String) = GateReason(PAUSED, why, resumable = true)

        /** Waiting for the user to do something on the phone (such as choosing in a system dialog); continues automatically afterwards (recorded as waiting_user in the run record). */
        fun userStep(why: String) = GateReason(WAITING_USER, why, needsYou = true)
    }
}

/** Source of a task failure. */
enum class FailKind {
    /** Agent called end_not_done, honestly saying it cannot be done. */
    GaveUp,
    /** Model call errored, returned abnormally, or stopped without giving a result. */
    Model,
    /** Operation guard triggered, safe stop. */
    Guard,
    StepLimit,
    /** Per-task or per-provider token budget exhausted; no closing request is sent. */
    TokenLimit,
    /** Scheduled task ran past the longest runtime in settings, stopped; like an exhausted budget, says nothing about whether the approach works. */
    TimeLimit,
    /** Runtime environment unmet or errored (phone operation helper, accessibility, no model configured, virtual display disconnected, etc.). */
    Environment,
    /**
     * Accepted, but the task service or process doing it died midway (stopped by the system, process killed).
     * Scoring counts this like a runtime error, not the Agent's fault; learning and skill trials do not treat it as cannot-do (only [GaveUp] and [StepLimit] count).
     */
    Interrupted,
}

