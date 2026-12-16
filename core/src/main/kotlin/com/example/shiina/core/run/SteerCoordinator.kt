package com.example.shiina.core.run

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Words the user inserts in the same conversation while a task runs: [Pending] just sent, not yet delivered to the task, [Received] the task's inbox has it (handled at the next step),
 * [Joined] [Joined] handed to the current task's model, [Next] the task finished and it becomes the next thing, [Cancelled] a remote steer unused at stop or task finish, [Withdrawn] withdrawn by the user.
 */
enum class SteerState { Pending, Received, Joined, Next, Cancelled, Withdrawn }

/** A steer not yet handed to the model (becomes the next item when the task finishes here; voided on stop). */
val SteerState.unconsumed: Boolean get() = this == SteerState.Pending || this == SteerState.Received

/**
 * [interrupted] [interrupted] is text the user already saw in the reply this steer withdrew; [finished] is a reply already fully spoken and shown before this steer reached the model.
 * Both are shown above the steer; null when there is none.
 */
data class SteerNote(
    val id: String, val text: String, val state: SteerState, val interrupted: String? = null, val finished: String? = null,
    val remote: Boolean = false,
)

/** Status words for remote steers (for the computer side): received/joined/not_applied. */
fun remoteSteerStatus(note: SteerNote, finished: Boolean = false): String = when (note.state) {
    SteerState.Pending, SteerState.Received -> if (finished) "not_applied" else "received"
    SteerState.Joined -> "joined"
    SteerState.Next, SteerState.Cancelled, SteerState.Withdrawn -> "not_applied"
}

/**
 * Order in run events of a steer reaching the model: `reply_interrupted` ([interrupted]) or `reply_finished_before_steer` ([finished]) arrives first,
 * immediately after, this batch's steers each get `steer_received`, and that text attaches only to the first of them ([joined]).
 */
class SteerJoin {
    @Volatile private var cut: String? = null
    @Volatile private var done: String? = null

    fun interrupted(text: String) { cut = text }

    fun finished(text: String) { done = text }

    /** [id] [id] has been handed to the model: mark [SteerState.Joined], attaching any just-recorded text (cleared once used). */
    fun joined(notes: List<SteerNote>, id: String): List<SteerNote> {
        val c = cut.also { cut = null }
        val d = done.also { done = null }
        return notes.map {
            if (it.id == id) it.copy(state = SteerState.Joined, interrupted = c ?: it.interrupted, finished = d ?: it.finished) else it
        }
    }
}

/**
 * Receiving, routing, and withdrawal of words inserted during a task (P27 pure core).
 * Shiina's version reads TaskRun/TaskService transient fields; here they are injected as lambdas
 * (`loopState`, `stopPressed`, `mcpExternalId`) and next-task deferral is a callback, so the
 * coordinator holds no host types. Progress answers come from real [RunInbox]/note state.
 */
class SteerCoordinator(
    private val inbox: RunInbox,
    private val deferNext: (text: String, messageId: String) -> Unit = { _, _ -> },
    private val stopPressed: () -> Boolean = { false },
    private val mcpExternalId: () -> String? = { null },
    private val loopState: () -> com.example.shiina.core.agent.TaskState? = { null },
) {
    /**
     * P31 host construction over a live run's handle: the coordinator works
     * on the handle's own inbox, so steers really reach the running loop
     * (a fresh inbox here would accept steers that go nowhere).
     */
    constructor(
        handle: RunHandle,
        deferNext: (text: String, messageId: String) -> Unit = { _, _ -> },
        stopPressed: () -> Boolean = { false },
        mcpExternalId: () -> String? = { null },
        loopState: () -> com.example.shiina.core.agent.TaskState? = { null },
    ) : this(handle.inbox, deferNext, stopPressed, mcpExternalId, loopState)

    private val lock = Any()
    private val _notes = MutableStateFlow<List<SteerNote>>(emptyList())
    val notes: StateFlow<List<SteerNote>> = _notes.asStateFlow()

    /** The reply the steer withdrew, waiting to attach to the first steer of this batch when it reaches the model. */
    private val steerJoin = SteerJoin()

    /**
     * New original words in the same conversation during a task go to the next model step; in the preparation phase they queue in the Inbox first.
     * [messageId] [messageId] is the UI's id for this sentence, by which the UI marks its routing.
     */
    fun steer(text: String, messageId: String = UUID.randomUUID().toString()) {
        synchronized(lock) {
            _notes.value = _notes.value + SteerNote(messageId, text, SteerState.Pending)
            // As soon as the inbox accepts it, tell the user at once: the model's current request is withdrawn and the next step will think with this sentence (marked joined when handed to the model)
            if (inbox.steer(messageId, text) == InputReceipt.Accepted) markSteers(setOf(messageId), SteerState.Received, from = SteerState.Pending)
            else {
                if (stopPressed()) markSteers(setOf(messageId), SteerState.Cancelled)
                else {
                    markSteers(setOf(messageId), SteerState.Next)
                    deferNext(text, messageId)
                }
            }
        }
    }

    /** A remote append belongs only to the current task; mutually exclusive with state publication, and the inbox atomically re-checks whether it has already ended/been cancelled. Returns the message id, null on refusal. */
    fun steerRemote(text: String): String? = synchronized(lock) delivery@{
        if (stopPressed() || mcpExternalId() == null) return@delivery null
        val s = loopState() ?: return@delivery null
        if (s !is com.example.shiina.core.agent.TaskState.Running) return@delivery null
        val id = UUID.randomUUID().toString()
        // Record the message first, then wake the model; a consumption event may follow immediately, so do not change Joined back to Received.
        _notes.value = _notes.value + SteerNote(id, text, SteerState.Received, remote = true)
        if (inbox.steerCurrent(id, text) != InputReceipt.Accepted) {
            _notes.value = _notes.value.filterNot { it.id == id }
            return@delivery null
        }
        id
    }

    /** Withdraw a phone-inserted sentence the model has not yet taken; already taken, already finished, or computer-appended (the inbox refuses) returns false with routing unchanged. */
    fun withdrawSteer(messageId: String): Boolean = synchronized(lock) {
        if (!inbox.withdrawSteer(messageId)) return@synchronized false
        markSteers(setOf(messageId), SteerState.Withdrawn)
        true
    }

    /** Phone steers may become the next task; remote steers apply only to the current task, and unconsumed ones are all voided, without changing source or permission. */
    fun handoffUnconsumed(cancelled: Boolean = stopPressed()) {
        val left = inbox.handoffUnconsumed()
        val (discard, next) = left.partition { cancelled || it.currentTaskOnly }
        synchronized(lock) {
            markSteers(discard.map { it.messageId }.toSet(), SteerState.Cancelled)
            markSteers(next.map { it.messageId }.toSet(), SteerState.Next)
        }
        next.forEach { deferNext(it.text, it.messageId) }
    }

    fun joinedSteers(): List<String> = joined().map { it.text }

    /** One-to-one with [joinedSteers]: the reply each steer interrupted; empty string when it interrupted none. */
    fun joinedInterrupted(): List<String> = joined().map { it.interrupted.orEmpty() }

    /** One-to-one with [joinedSteers]: the reply fully spoken before each steer reached the model; empty string when there was none. */
    fun joinedFinished(): List<String> = joined().map { it.finished.orEmpty() }

    private fun joined() = _notes.value.filter { it.state == SteerState.Joined }

    private fun joinSteer(id: String) {
        synchronized(lock) { _notes.value = steerJoin.joined(_notes.value, id) }
    }

    /** Change these [ids] to [to]; with [from] given, only those still in that state (received and joined may arrive out of order, never move backwards). */
    private fun markSteers(ids: Set<String>, to: SteerState, from: SteerState? = null) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            _notes.value = _notes.value.map { if (it.id in ids && (from == null || it.state == from)) it.copy(state = to) else it }
        }
    }

    // For the run's liveEvents delegation (steer-related events)
    fun onInterrupted(detail: String) { steerJoin.interrupted(detail) }
    fun onFinished(detail: String) { steerJoin.finished(detail) }
    fun onSteerReceived(detail: String) { joinSteer(detail) }
}
