package com.example.shiina.core.remote

import com.example.shiina.core.agent.TaskState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.security.MessageDigest

/** A task handed over by the computer: an empty [state] means it has been given to the task service but not yet registered (it will be very soon). */
data class RemoteTask(
    val id: String,
    val conversation: String,
    val goal: String,
    val createdAtMs: Long,
    val state: TaskState?,
    val steers: List<RemoteSteer> = emptyList(),
    val runId: String? = null,
    val files: List<TaskFile> = emptyList(),
    /** Ownership: which token slot ([RemoteOwnership.NETWORK] or [RemoteOwnership.USB]), not the token itself; never appears in responses. */
    val owner: String? = null,
)

data class RemoteTaskPage(val tasks: List<RemoteTask>, val nextBefore: String? = null)

/** Reports only messages appended by the computer; joined means entering the current task context, not successful execution. */
data class RemoteSteer(val messageId: String, val state: String)

sealed interface StartOutcome {
    data class Started(val task: RemoteTask) : StartOutcome
    data class Refused(val message: String) : StartOutcome
}

/**
 * Task ownership is recognised by "which token slot", not by token value: the token shared by LAN/private networking and the remote gateway is [NETWORK],
 * and the loopback token via USB is [USB]. Changing the token only revokes the old token's access; it does not hide tasks this phone already handed to the computer (they return 404 after a change),
 * and the two token slots each manage their own tasks. The old version recorded ownership by token digest ([of]), and each token slot migrates the current token's digest at startup.
 */
object RemoteOwnership {
    const val UNSCOPED = "unscoped"
    /** USB token slot: a fresh token on every boot, while tasks are kept. */
    const val USB = "usb"
    /** Network token slot: the access token shared by LAN, private networking and the remote gateway; changing the token keeps tasks. */
    const val NETWORK = "network"
    /** Old ownership value (the token's SHA-256 digest), used only for migration. */
    fun of(token: String): String = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/**
 * The App-side entry/exit for tasks from a computer connection. [scope] is the sole ownership entry for each authenticated request; both HTTP and MCP must use it,
 * so that only the same computer-access token can read, modify, upload, download or export tasks it created.
 */
interface RemoteTasks {
    val fileAccess: RemoteTaskFiles? get() = null
    fun scope(owner: String): RemoteTasks = this
    fun start(goal: String, conversation: String?, requestId: String? = null, attachments: List<String> = emptyList()): StartOutcome
    fun get(id: String): RemoteTask?
    /** Newest first. Kept for existing MCP and direct service calls. */
    fun list(limit: Int): List<RemoteTask>
    /** Stable cursor pages; old implementations without cursor support can still work from the original list. */
    fun page(limit: Int, before: String? = null): RemoteTaskPage = RemoteTaskPage(list(limit))
    /** Call only when the task is waiting to answer a follow-up; returns true when handed to the task. */
    fun answer(id: String, text: String): Boolean
    /** Atomically confirm a message enters the current task's inbox; it cannot be turned into a new task. Returns the message ID, or null if rejected. */
    fun steer(id: String, text: String): String?
    fun cancel(id: String): Boolean
}

/** Task status as told to the computer; reads only the task's own status and records nothing separately. */
object RemoteStatus {
    const val STARTING = "starting"
    const val RUNNING = "running"
    const val QUEUED = "queued"
    const val PAUSED = "paused"
    const val WAITING_FOR_ANSWER = "waiting_for_answer"
    const val WAITING_ON_PHONE = "waiting_on_phone"
    const val DONE = "done"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"

    const val ON_PHONE_NOTE = "This step needs the user on the phone and cannot be answered remotely. " +
        "Shiina has shown its usual notification there; keep waiting or cancel the task."

    fun of(state: TaskState?): String = when (state) {
        null, TaskState.Idle -> STARTING
        is TaskState.Running -> RUNNING
        is TaskState.Held -> when {
            state.reason.needsYou -> WAITING_ON_PHONE
            state.reason.queued -> QUEUED
            // Waiting for the phone seat: already started, still working
            state.reason.waitingSeat -> RUNNING
            else -> PAUSED
        }
        is TaskState.WaitingInput -> WAITING_FOR_ANSWER
        is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> WAITING_ON_PHONE
        is TaskState.Succeeded -> DONE
        is TaskState.Failed -> FAILED
        TaskState.Cancelled -> CANCELLED
    }

    fun finished(status: String) = status == DONE || status == FAILED || status == CANCELLED

    /**
     * A status string as a client should read it. A status this version does not know ([status] is null,
     * empty, or a name added by a newer phone build) counts as still in progress rather than as a failure:
     * the client keeps waiting and follows the task instead of giving up on a conversation it cannot name.
     * The rule lives here so every companion client shares it and a new status name cannot break one.
     */
    fun ofWire(status: String?): String = when {
        status == null -> RUNNING
        status in KNOWN -> status
        else -> RUNNING
    }

    /** Every status name this build emits, so a client can tell a known name from one added later. */
    val KNOWN: Set<String> = setOf(STARTING, RUNNING, QUEUED, PAUSED, WAITING_FOR_ANSWER, WAITING_ON_PHONE, DONE, FAILED, CANCELLED)

    /** What a task looks like right now: status, most recent progress note, what it is waiting for, and the result. */
    fun describe(t: RemoteTask): JsonObject = buildJsonObject {
        val s = t.state
        val status = of(s)
        put("task_id", t.id)
        put("status", status)
        put("conversation", t.conversation)
        put("goal", t.goal)
        put("started_at_ms", t.createdAtMs)
        t.runId?.let { put("run_id", it) }
        when (s) {
            is TaskState.Running -> {
                put("step", s.step)
                (s.narration ?: s.reason ?: s.note).takeIf { it.isNotBlank() }?.let { put("progress", it) }
            }
            is TaskState.Held -> {
                put("waiting_for", s.reason.code)
                s.reason.why.takeIf { it.isNotBlank() }?.let { put("progress", it) }
                if (s.reason.needsYou) put("note", ON_PHONE_NOTE)
            }
            is TaskState.WaitingInput -> {
                put("question", s.prompt)
                s.options?.takeIf { it.isNotEmpty() }?.let { o -> putJsonArray("options") { o.forEach { add(it) } } }
                put("note", "Shiina is asking a question. Answer this question remotely or on the phone.")
            }
            is TaskState.WaitingConfirmation -> {
                put("waiting_for", "confirmation")
                put("app", s.request.app)
                put("note", ON_PHONE_NOTE)
            }
            is TaskState.WaitingTakeover -> {
                put("waiting_for", "hand_to_user")
                put("reason", s.reason)
                put("message", s.message)
                put("note", ON_PHONE_NOTE)
            }
            is TaskState.Succeeded -> {
                put("answer", s.answer)
                if (s.reviewed) put("verified", s.verified)
                s.note?.let { put("verification_note", it) }
                if (s.unconfirmed.isNotEmpty()) putJsonArray("unconfirmed") { s.unconfirmed.forEach { add(it) } }
            }
            is TaskState.Failed -> {
                put("reason", s.reason)
                put("failure_kind", s.kind.name.lowercase())
            }
            null, TaskState.Idle, TaskState.Cancelled -> Unit
        }
        if (t.files.isNotEmpty()) putJsonArray("files") {
            t.files.forEach { file -> add(buildJsonObject {
                put("id", file.id); put("name", file.name); put("size", file.size)
                file.sha256?.let { put("sha256", it) }
            }) }
        }
        put("answerable", s is TaskState.WaitingInput)
        if (t.steers.isNotEmpty()) putJsonArray("steers") {
            t.steers.forEach { add(buildJsonObject { put("message_id", it.messageId); put("state", it.state) }) }
        }
    }
}
