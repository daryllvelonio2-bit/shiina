package com.example.shiina.core.frontdesk

import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The stage a task is in, from the front desk's perspective. */
enum class DeskTaskPhase { Running, Queued, NeedsYou, Done, Failed, Cancelled }

/** A running or needs-you task records at most this many recent progress lines. */
const val DESK_RECENT_LINES = 3

/** A task's full journey records at most this many steps (shown when the progress bar is expanded); older steps are dropped. */
const val DESK_STEPS_MAX = 60

/** One step a task took: [text] with details stripped and truncated; [atMs] is when this step was first seen. */
data class DeskStep(val text: String, val atMs: Long)

/**
 * What a task is currently waiting for the user to do: when [action] is null it asks a question ([prompt]; [options] non-empty means a few choices);
 * otherwise the user must act (confirm, take over, satisfy a precondition), and [prompt] is the task's note (possibly absent). [prompt] is verbatim, neither stripped nor truncated.
 */
data class DeskNeed(val prompt: String?, val options: List<String>? = null, val action: ActionKind? = null)

/**
 * A task as listed by the front desk: [line] is the current one-liner (details stripped); [position] is its queue position (from 1);
 * [recent] is the latest few distinct progress lines while running or needs-you (details stripped, newest last, at most [DESK_RECENT_LINES]).
 * [goal] is the verbatim request handed to the background; [startedAt] is when work began (null while queued); [steps] is every step taken so far
 * (at most [DESK_STEPS_MAX] steps, newest last); [need] is what it waits for you to do when needs-you; [updatedAt] is the most recent change time.
 */
data class DeskTaskView(
    val taskId: String,
    val title: String,
    val state: DeskTaskPhase,
    val line: String?,
    val position: Int?,
    val recent: List<String> = emptyList(),
    val goal: String? = null,
    val startedAt: Long? = null,
    val steps: List<DeskStep> = emptyList(),
    val need: DeskNeed? = null,
    val updatedAt: Long = 0L,
    /** The conversation holding the phone while waiting for a phone slot: tapping this row jumps there; null when not waiting for a slot. */
    val jumpTo: String? = null,
)

/**
 * A front desk resident in one conversation: subscribes by task id to the tasks it dispatched, queuing noteworthy changes (see [DeskEvents], [ReportPolicy])
 * in occurrence order, one by one, to the currently connected entry [DeskSurface]; to [DeskSink] when no entry is online.
 * The front desk itself never speaks and holds no model: each entry decides how to say things.
 *
 * Delivery rules: only one message at a time; the next is delivered only after the previous finishes (the entry finishes speaking). When an entry is interrupted mid-speech, the message goes to the next entry that connects instead,
 * or to the sink if no new entry appears; each message is delivered exactly once.
 */
class FrontDesk(
    private val conversationId: String,
    private val scope: CoroutineScope,
    private val tasks: DeskTaskPort,
    private val ledger: DeskLedger,
    private val policy: ReportPolicy,
    private val sink: DeskSink,
    /** Clock used to timestamp each step; tests substitute a fake. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val reports = Channel<DeskReport>(Channel.UNLIMITED)
    private val tracked = HashSet<String>()
    private val views = MutableStateFlow<List<DeskTaskView>>(emptyList())

    private val current = MutableStateFlow<DeskSurface?>(null)
    private val surface: DeskSurface? get() = current.value

    /** The currently connected entry; null after it disconnects. Other entries can connect when it frees up, without stealing an occupied one (e.g. an ongoing call). */
    val attached: StateFlow<DeskSurface?> = current.asStateFlow()

    /** Tasks dispatched by the front desk in this conversation and their stages, in dispatch order; finished tasks stay in the list, marked with their final state. */
    val active: StateFlow<List<DeskTaskView>> = views.asStateFlow()

    init {
        scope.launch { for (report in reports) deliver(report) }
    }

    /** Connect an entry (replacing the previous one); closing the returned handle disconnects, and later reports go to the sink. */
    fun attach(surface: DeskSurface): AutoCloseable {
        current.value = surface
        return AutoCloseable { current.compareAndSet(surface, null) }
    }

    /** Start following a just-dispatched task (the ledger was already recorded by the dispatcher); each task is followed once; unknown ids are ignored. */
    fun track(taskId: String, title: String) {
        follow(taskId, title, report = true)
    }

    /** Whether this task is followed by this front desk (handed to it after dispatch, or picked back up when the conversation reopened). */
    fun tracks(taskId: String): Boolean = synchronized(tracked) { taskId in tracked }

    /**
     * The user answered this task's question directly in the UI (tapped an option on the question card); tasks not followed by this front desk are not accepted.
     * Returns whether the task accepted it.
     */
    fun answer(taskId: String, words: String): Boolean = tracks(taskId) && tasks.answer(taskId, words)

    /** The user tapped stop for this task in the UI; tasks not followed by this front desk are not accepted. Returns whether it stopped. */
    fun cancel(taskId: String): Boolean = tracks(taskId) && tasks.cancel(taskId)

    /**
     * When a conversation reopens, pick back up previously dispatched tasks: restore the ledger, resubscribe to still-running ones, and report only later changes;
     * finished ones only get their final state marked, with no further reports.
     */
    fun restore(entries: List<DeskTaskEntry>) {
        for (entry in entries) {
            if (ledger.get(entry.taskId) == null) ledger.add(entry)
            follow(entry.taskId, entry.title, report = false)
        }
    }

    /** When [report] is false, the current state only marks the stage and is not reported as a change (on pickup these were already spoken long ago). */
    private fun follow(taskId: String, title: String, report: Boolean) {
        val states = tasks.state(taskId) ?: return
        synchronized(tracked) { if (!tracked.add(taskId)) return }
        val current = states.value
        updateView(taskId, title, current)
        // On pickup, already-finished tasks only get their final state marked; tasks that finish right after dispatch (fast failure) still report this one.
        if (!report && current is TaskState.Terminal) return
        scope.launch {
            var previous: TaskState? = if (report) null else current
            // Only say "started" if it actually queued: tasks that start at dispatch already told the user in the dispatch result; repeating it would be a duplicate.
            var queued = phaseOf(taskId, current) == DeskTaskPhase.Queued
            // On receiving the final state, unsubscribe; later state-stream changes are ignored.
            states.transformWhile { emit(it); it !is TaskState.Terminal }.collect { next ->
                val classified = DeskEvents.classify(taskId, previous, next)
                previous = next
                updateView(taskId, title, next)
                // Stopped / failed: wait for the task to write its handover note and bring it back to this chat together (the card's final state is already marked)
                val event = when (classified) {
                    is DeskEvent.Cancelled -> classified.copy(note = tasks.closingNote(taskId, TaskState.Cancelled)?.trim()?.ifBlank { null })
                    is DeskEvent.Failed -> classified.copy(progress = (next as? TaskState.Terminal)?.let { tasks.closingNote(taskId, it) }?.trim()?.ifBlank { null })
                    else -> classified
                }
                val wasQueued = queued
                if (phaseOf(taskId, next) == DeskTaskPhase.Queued) queued = true
                // Even an unspoken "started" still passes through the report rules, so the progress quiet period starts at start time and progress is not reported immediately after.
                val say = event != null && policy.shouldReport(event) && (event !is DeskEvent.Started || wasQueued)
                if (say) reports.trySend(DeskReport(event!!, title))
            }
        }
    }

    /** Just dispatched, not yet picked up by the task service (Idle): not in the start queue means starting, not queued (otherwise the card flashes "queued" and the front desk repeats that it is still queued). */
    private fun phaseOf(taskId: String, state: TaskState): DeskTaskPhase =
        if (state == TaskState.Idle && tasks.queuePosition(taskId) == null) DeskTaskPhase.Running else deskPhaseOf(state)

    private fun updateView(taskId: String, title: String, state: TaskState) {
        val now = clock()
        views.update { list ->
            val phase = phaseOf(taskId, state)
            val line = lineOf(state)
            val old = list.firstOrNull { it.taskId == taskId }
            val before = old?.recent.orEmpty()
            val moving = phase == DeskTaskPhase.Running || phase == DeskTaskPhase.NeedsYou
            val recent = if (line != null && moving) {
                // A repeated line is moved to the end instead of recorded twice.
                (before - line + line).takeLast(DESK_RECENT_LINES)
            } else {
                before
            }
            // Full journey: only counts as a new step when it differs from the previous step.
            val steps = old?.steps.orEmpty().let { s ->
                if (line != null && moving && s.lastOrNull()?.text != line) (s + DeskStep(line, now)).takeLast(DESK_STEPS_MAX) else s
            }
            val startedAt = old?.startedAt ?: now.takeIf { phase != DeskTaskPhase.Queued }
            val changed = old == null || old.state != phase || old.line != line
            val view = DeskTaskView(
                taskId, title, phase, line, null, recent,
                goal = old?.goal ?: ledger.get(taskId)?.words?.ifBlank { null },
                startedAt = startedAt, steps = steps, need = needOf(state),
                updatedAt = if (changed) now else old!!.updatedAt,
                jumpTo = (state as? TaskState.Held)?.reason?.takeIf { it.waitingSeat }?.ref,
            )
            val replaced = if (old != null) list.map { if (it.taskId == taskId) view else it } else list + view
            // A task starting shifts queued tasks forward, so queue positions are re-fetched wholesale each time.
            replaced.map { it.copy(position = if (it.state == DeskTaskPhase.Queued) tasks.queuePosition(it.taskId) else null) }
        }
    }

    /** What it waits for you to do when needs-you; null when not waiting on you. The note is verbatim (question cards show it in full; quoted options and names are kept). */
    private fun needOf(state: TaskState): DeskNeed? = when (state) {
        is TaskState.WaitingInput -> DeskNeed(state.prompt.trim().ifBlank { null }, state.options?.takeIf { it.isNotEmpty() })
        is TaskState.WaitingConfirmation -> DeskNeed(null, action = ActionKind.Confirm)
        is TaskState.WaitingTakeover -> DeskNeed(state.message.trim().ifBlank { null }, action = ActionKind.Takeover)
        is TaskState.Held -> if (state.reason.needsYou) DeskNeed(state.reason.why.trim().ifBlank { null }, action = ActionKind.Prerequisite) else null
        else -> null
    }

    private suspend fun deliver(report: DeskReport) {
        var interrupted: DeskSurface? = null
        while (true) {
            val target = surface?.takeIf { it !== interrupted }
            if (target == null) {
                record(report)
                return
            }
            try {
                if (!target.deliver(report)) record(report)
                return
            } catch (e: CancellationException) {
                // When the front desk itself is cancelled, exit as usual; otherwise the entry was interrupted by the user, so redeliver this message elsewhere.
                currentCoroutineContext().ensureActive()
                interrupted = target
            } catch (e: Exception) {
                record(report)
                return
            }
        }
    }

    private suspend fun record(report: DeskReport) {
        try {
            sink.record(conversationId, report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed fallback write drops only this message; it must not stop the delivery coroutine and lose all later reports.
        }
    }

    private fun lineOf(state: TaskState): String? = when (state) {
        is TaskState.Running -> deskLine(state.narration)
        // The wait-for-slot line must keep the "conversation title": it says which conversation to go to; stripping it would leave only "waiting for phone to free up"
        is TaskState.Held -> when {
            state.reason.queued -> null
            state.reason.waitingSeat -> state.reason.why.take(DESK_LINE_MAX_CHARS).ifBlank { null }
            else -> deskLine(state.reason.why)
        }
        is TaskState.WaitingInput -> deskLine(state.prompt)
        is TaskState.WaitingTakeover -> deskLine(state.message)
        is TaskState.Succeeded -> deskLine(state.answer)
        is TaskState.Failed -> deskLine(state.reason)
        else -> null
    }
}

/** Which kind a task is in now from the front desk's perspective (running, queued, needs-you, done, failed, cancelled); shared by the task board and phone front desk. */
fun deskPhaseOf(state: TaskState): DeskTaskPhase = when (state) {
    TaskState.Idle -> DeskTaskPhase.Queued
    is TaskState.Running -> DeskTaskPhase.Running
    is TaskState.Held -> when {
        state.reason.queued -> DeskTaskPhase.Queued
        state.reason.needsYou -> DeskTaskPhase.NeedsYou
        else -> DeskTaskPhase.Running
    }
    is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> DeskTaskPhase.NeedsYou
    is TaskState.Succeeded -> DeskTaskPhase.Done
    is TaskState.Failed -> DeskTaskPhase.Failed
    TaskState.Cancelled -> DeskTaskPhase.Cancelled
}
