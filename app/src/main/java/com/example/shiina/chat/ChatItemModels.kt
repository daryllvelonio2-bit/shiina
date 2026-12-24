package com.example.shiina.chat

import com.example.shiina.core.agent.GeneratedAudio
import com.example.shiina.core.agent.GeneratedVideo
import com.example.shiina.core.learn.memory.MemoryNote
import com.example.shiina.core.safety.verify.AnswerSource
import java.util.UUID

// IMP-009 (decompose slice): the message/item model types below
// (Role..QueuedSteer) extracted verbatim from ChatModels.kt (same
// package, no caller change) so the ChatState body file stops
// carrying its header model block. AltBranches/TurnAltStore live
// in ChatAltBranches.kt.

enum class Role { User, Assistant }

/**
 * One picked file in the composer tray or on a sent bubble. [kind] is its real
 * mime type; [path] is the host path of its workspace-inbox copy after send
 * (null while still pending in the tray, where [AttachmentMeta] holds the
 * picked URI). The sent bubble draws an image attachment from [path] as the
 * picture itself; without one it falls back to the file-name card.
 */
data class Attachment(val name: String, val kind: String, val path: String? = null)

/** One post-run memory line under a result bubble (Shiina: RunNotes on the exchange). */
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
    /** P67 ScreenMessage rows parsed from this turn's stored text ([[screen:id]] lines), kept with their metadata. */
    val screens: List<MsgScreen> = emptyList(),
    /** P70 ChatEvidence of the turn behind this bubble (from its RunEvent.Sources, when known). */
    val evidence: EvidenceSource? = null,
    /** Task id behind [evidence], for the capsule's run-detail tap; null on restored turns. */
    val evidenceTaskId: String? = null,
    /**
     * The initiator recorded for this turn when the page is painted from stored
     * turns (a computer-dispatched task carries [Turn.remoteTaskId]); null for a
     * turn started on the phone. Live turns name their initiator through the task
     * card's origin instead (see [TaskCard.origin]).
     */
    val source: String? = null,
    /** IMP-051: true for a failed turn's bubble (no model / model error / failed task) — red styling + Retry. */
    val isError: Boolean = false,
)

/** One [[screen:id]] line of a user turn, with the metadata its stored-note JSON carries (P67). */
data class MsgScreen(val id: String, val app: String? = null, val takenAtMs: Long? = null, val note: String? = null)

/**
 * P70 evidence of a turn: the place its sources came from, the screenshot
 * ids, and one line per source. Built from RunEvent.Sources (see
 * [evidenceSource] in ChatTurns.kt); null when a turn has none.
 */
data class EvidenceSource(
    val place: String?,
    val screenshots: List<Int>,
    val items: List<String> = emptyList(),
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
    /** Answer sources from the live terminal TaskState.Succeeded (core AnswerSources); empty until then.
     *  Read only as the pin-screen pill's "a screen existed" signal (ChatScreen). The visible
     *  Sources list itself is built from the run's RunEvent.Sources on the run page (#11). */
    val sources: List<AnswerSource> = emptyList(),
    /** Kept-page host from Turn.keptPage when a restored turn records one; null otherwise. */
    val keptPage: String? = null,
    /** Generated media recorded on the restored turn behind this card; empty live. */
    val audios: List<GeneratedAudio> = emptyList(),
    val videos: List<GeneratedVideo> = emptyList(),
    /** Screenshot media ids recorded via RunEvent.Media (step/place only; pixels are never stored). */
    val screenshotIds: List<Int> = emptyList(),
    /** P62: the runner-minted run id, so source screenshots can resolve persisted frames by mediaId after the in-memory pixel store is gone. */
    val runId: String? = null,
    /** False for cards restored from stored turns: no live run in this process backs them, so no process/how-it-went navigation is offered. */
    val liveRun: Boolean = true,
    /**
     * Who handed this task over (the run record's `RunEvent.TaskStarted.origin`,
     * see [com.example.shiina.core.frontdesk.DeskAttribution]): "mcp" for a
     * computer, "channel" for a message, "trigger" for a schedule. Null when it
     * was started on the phone, which is every task this page dispatches itself.
     */
    val origin: String? = null,
)

sealed interface ChatItem {
    data class Msg(val msg: ChatMsg) : ChatItem
    data class Task(val card: TaskCard) : ChatItem
    /** Live run progress line from the reducer (A16); [taskId] keys it to its session. */
    data class Work(val progress: String, val steps: List<TaskStep>, val elapsedSeconds: Int, val taskId: String = "") : ChatItem
    /** A talker-requested memory save awaiting the user's scope choice (P3 gate). */
    data class PendingSave(val id: String, val detail: String, val decided: String? = null) : ChatItem
    /** A branch ahead of this conversation's workspace (cross-workspace gate): review / merge / discard. */
    data class PendingBranch(
        val id: String,
        val targetWire: String,
        val visitorConv: String,
        val visitorTitle: String,
        val added: Int,
        val modified: Int,
        val deleted: Int,
        val conflicts: Int = 0,
        val decided: String? = null,
    ) : ChatItem
}

// IMP-009 (decompose slice): AltBranches + TurnAltStore moved verbatim
// to ChatAltBranches.kt (same package); see that file.

/**
 * What the user chose for one pending memory save (P3 gate). [Parked] =
 * no answer within 15 s → the fact is parked as a pending row in
 * Memory → Auto-saved later, never silently dropped or denied.
 */
enum class SaveDecision { Session, Global, Deny, Parked }

data class QueuedSteer(val id: String = UUID.randomUUID().toString(), val text: String, val taskId: String? = null)
