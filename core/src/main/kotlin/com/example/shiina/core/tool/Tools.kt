package com.example.shiina.core.tool

import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.safety.gate.IrrevAction
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** The signal a terminating/interrupting tool gives the agent loop. A normal completion does not go through a tool: a reply with no tool call is the answer to the user. */
sealed interface Outcome {
    data class Failure(val message: String, val subtype: String = "interaction_failed", val recoverable: Boolean = false) : Outcome
    /** For payments [item]/[amount]/[address] are listed separately on the takeover card, and the card itself is the payment confirmation. */
    data class Takeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : Outcome
    data class Input(val prompt: String, val options: List<String>? = null) : Outcome
    /**
     * A step that needs the user's agreement; [foregroundApp] is the foreground package name read when it was declared, null when unreadable.
     * [taskWide]: the card additionally offers "allow all of this kind for this task" (see [com.example.shiina.core.action.Risk.taskWide]).
     * [payment]: a spending step the model declared (asked only on the phone); when false it is a step a tool declared needs asking (dialing, reset/clear), which can also be asked in channels.
     */
    data class Confirm(val request: ConfirmationRequest, val foregroundApp: String?, val taskWide: Boolean = false, val payment: Boolean = true) : Outcome
}

/**
 * [changed]: whether the port verified that the screen changed across the action; null when not verified.
 * [frame]: the screen frame for the run record only (not sent to the model); [image] is used when it is not empty.
 * [images]: the images sent to the model with the result (several when recalling past screen frames); [image] is the first of them.
 * [record]: fields that go into the run record only and are not sent to the model (for example the port id behind a stable id).
 * [screenElements]: the full element list of the screen a write result carries (which only sends the diff) at this moment; the stuck guard compares screens with it.
 * [imageIds]: the frame ids matching [images] one to one (only for screen frames; read image files are null, missing ones count as null).
 * [observations]: what this call read (given by the capability, see [Observation]); after the dispatcher records them into the evidence ledger they are replaced by those ledger entries (with ids).
 * [place]: where the task is after this call (given by the capability side from the result); null when not said (the previous one is kept).
 * [waitMs]: the time the capability deliberately paused for pacing during this call (the wait added when a web page was turned before it had been seen enough); the run record counts it as waiting.
 * [followUpTools]: actions made useful by this result; expose their tools for the next model turn.
 * [committed]: this call itself settled a change in the user's data (saving a small app, recording or undoing a batch, saving or changing a memory, creating or changing a scheduled task, changing Shiina's own settings); the tool declares it itself on a successful result.
 *   Running well is not the same as changing something: exit code 0, a successful tap, or dispatching a subtask do not count. The agent loop judges "just changed it and then says it failed" by this (see end_not_done in AgentLoop).
 */
class ToolExecution(
    val content: JsonObject,
    image: ByteArray? = null,
    val changed: Boolean? = null,
    val outcome: Outcome? = null,
    val frame: ByteArray? = null,
    val images: List<ByteArray> = listOfNotNull(image),
    val record: JsonObject = JsonObject(emptyMap()),
    val screenElements: JsonArray? = null,
    val imageIds: List<Int?> = emptyList(),
    val observations: List<Observation> = emptyList(),
    val place: Place? = null,
    val waitMs: Long = 0,
    val followUpTools: List<Verb> = emptyList(),
    val playback: com.example.shiina.core.run.record.PlaybackCapture? = null,
    val committed: Boolean = false,
) {
    val image: ByteArray? get() = images.firstOrNull()

    /** Replace some of these, leave the rest (including observations read) as they are. */
    fun with(
        content: JsonObject = this.content, changed: Boolean? = this.changed, frame: ByteArray? = this.frame, images: List<ByteArray> = this.images,
        record: JsonObject = this.record, screenElements: JsonArray? = this.screenElements, imageIds: List<Int?> = this.imageIds,
        observations: List<Observation> = this.observations, place: Place? = this.place, waitMs: Long = this.waitMs,
        followUpTools: List<Verb> = this.followUpTools,
        playback: com.example.shiina.core.run.record.PlaybackCapture? = this.playback,
        committed: Boolean = this.committed,
    ) = ToolExecution(content, changed = changed, outcome = outcome, frame = frame, images = images, record = record,
        screenElements = screenElements, imageIds = imageIds, observations = observations, place = place, waitMs = waitMs, followUpTools = followUpTools,
        playback = playback, committed = committed)

    /** This call settled a change (see [committed]). */
    fun committing(): ToolExecution = with(committed = true)

    /** Additionally read [more]. */
    fun observing(vararg more: Observation?): ToolExecution = more.filterNotNull().let { if (it.isEmpty()) this else with(observations = observations + it) }
}

/** Android package name: segments separated by dots, the first starting with a letter. Shared by launch_app, confirmation declarations and app deep links. */
val PACKAGE_NAME_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

/** Recall keeps the most recent screen reads; at most this many frames per recall. */
internal const val RECALL_KEEP = 20
internal const val RECALL_MAX_IDS = 5

val FAILURE_SUBTYPES = listOf("blocked", "login_incomplete", "captcha_incomplete", "route_failed", "device_unavailable", "interaction_failed")
/** request_confirmation's target/content are shortened to this length (written by the model, the UI shows them as they are). */
const val CONFIRM_FIELD_MAX = 200
/** The actions request_confirmation accepts; payments go through hand_to_user. */
val CONFIRM_ACTIONS = IrrevAction.entries.filter { it != IrrevAction.pay }.map { it.name }
val BARRIER_KINDS = listOf("popup", "login", "captcha", "access_blocked", "payment")
val TAKEOVER_REASONS = listOf("captcha", "login", "access_blocked", "payment", "decision", "other")
/** The takeover reason wordings common in skill documents and pre-rename reasons; they are swapped to the reasons above here, so imported documents and saved skills need no edit. */
val TAKEOVER_REASON_ALIASES = mapOf("password_required" to "login", "2fa" to "login", "manual_review" to "other", "risk_control" to "access_blocked")

/** How a takeover ended. aborted is the user cancelling the whole task. */
enum class HandBackOutcome { complete, skipped, timeout, aborted }

/**
 * The result of a takeover, given to the model as the tool result of hand_to_user.
 * [userFinished]: the user says they finished it themselves; [durationMs] how long the user held it; [inputCount] the number of actions the user made in that app;
 * [stoppedAt] the page of that app at hand-back. Null when unknown.
 */
data class HandBack(
    val outcome: HandBackOutcome, val userFinished: Boolean = false,
    val durationMs: Long? = null, val inputCount: Int? = null, val stoppedAt: String? = null,
    /** For a web takeover, the address the user stopped at when handing back; null for an app takeover. */
    val url: String? = null,
    /** The note the user wrote when handing back (the user's own words, usable as the source of a memory). */
    val note: String? = null,
    /** The reason given to the model when the target app failed to come back after the user handed control back. */
    val appReturnFailure: String? = null,
)


