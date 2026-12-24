package com.example.shiina.core.agent

import com.example.shiina.core.ShiinaJson
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Role
import kotlinx.serialization.Serializable
import java.io.File

/**
 * IMP-188: a durable checkpoint of an interrupted long run. Written by
 * the loop after each completed tool round (see AgentLoop loop) into
 * the run-record directory; on relaunch the UI offers "Resume from
 * step N", which re-enters the loop with [history] already built so
 * steps 1..N-1 are not repeated. Pure data + JSON codec, no Android.
 *
 * [history] is serialized with the same lenient codec as teach
 * sessions (images included — a checkpoint must be resumable even
 * with screenshots in context; callers keep files small by capping
 * steps, see MAX_CHECKPOINT_STEPS).
 */
@Serializable
data class AgentCheckpoint(
    val runId: String,
    val conversationId: String,
    val goal: String,
    val step: Int,
    val history: List<Message>,
    val atMs: Long,
    /** Redacted one-line summary of where the run stopped, for the resume prompt. */
    val note: String = "",
) {
    init { require(runId.isNotBlank() && conversationId.isNotBlank() && goal.isNotBlank()) }

    /** The resume prompt shown to the user. */
    fun resumeLabel(): String = "Resume from step $step"

    companion object {
        const val MAX_CHECKPOINT_STEPS = 200
        const val FILE = "checkpoint.json"
    }
}

object AgentCheckpointCodec {
    private val json = ShiinaJson.lenientKeysEncodeDefaults

    fun encode(cp: AgentCheckpoint): String = json.encodeToString(AgentCheckpoint.serializer(), cp)

    fun decode(text: String): AgentCheckpoint =
        json.decodeFromString(AgentCheckpoint.serializer(), text)

    /** Write [cp] under [dir] (created if needed); returns the file, or null when writing failed. */
    fun save(dir: File, cp: AgentCheckpoint): File? = runCatching {
        dir.mkdirs()
        val f = File(dir, AgentCheckpoint.FILE)
        val tmp = File(dir, AgentCheckpoint.FILE + ".tmp")
        tmp.writeText(encode(cp))
        if (!tmp.renameTo(f)) { f.writeText(encode(cp)); tmp.delete() }
        f
    }.getOrNull()

    /** Read the checkpoint under [dir], or null when absent/corrupt (never throws). */
    fun load(dir: File): AgentCheckpoint? {
        val f = File(dir, AgentCheckpoint.FILE)
        if (!f.isFile) return null
        return runCatching { decode(f.readText()) }.getOrNull()
    }

    /** Remove the checkpoint under [dir] (called on any terminal end). */
    fun clear(dir: File) {
        runCatching { File(dir, AgentCheckpoint.FILE).delete() }
        runCatching { File(dir, AgentCheckpoint.FILE + ".tmp").delete() }
    }
}

/** Where checkpoints live for one run; app/test code supplies the directory. */
fun checkpointDir(base: File, runId: String): File =
    File(base, "run-$runId")

/** Small constructor helper so callers do not repeat the message shape. */
fun agentCheckpoint(
    runId: String,
    conversationId: String,
    goal: String,
    step: Int,
    history: List<Message>,
    atMs: Long,
    note: String = "",
): AgentCheckpoint = AgentCheckpoint(runId, conversationId, goal, step, history.toList(), atMs, note)

/** IMP-188: does [cp] belong to the send now starting? The desk brain
 * dispatches the user's words, which may ride inside a quoted earlier
 * result ([QuoteMessage]) and/or the words plus a `note` suffix, so any
 * of those textual shapes counts — but a different conversation never does. */
fun AgentCheckpoint.matchesResumeSend(conversationId: String?, goal: String): Boolean {
    if (conversationId == null || conversationId != this.conversationId) return false
    fun matches(text: String): Boolean =
        text == this.goal || text.startsWith("${this.goal}\n")
    // saidToDesk joins a quoted-own-message with the typed remainder by a
    // single newline ("goal\nmore"), while a plain note suffix uses a
    // blank line — accept both shapes (IMP-188).
    return matches(goal) || matches(UserWords.saidToDesk(goal))
}

/** Seed history for a resumed run: the stored history plus a system note saying this is a resume. */
fun resumedHistory(cp: AgentCheckpoint): List<Message> =
    cp.history + Message(
        Role.User,
        listOf(com.example.shiina.core.model.Part.Text(
            "Resumed from step ${cp.step} after an interruption. Continue from the next step; do not repeat completed steps.",
        )),
        Author.Shiina,
    )
