package com.example.shiina.core.remote

import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Which path the computer used to hand a task to the phone. */
enum class RemoteTransport { Usb, Network, Relay }

/** One entry in the remote task log: when, via which path, from where, and what to do; [taskId] is used to find this run's record. */
@Serializable
data class RemoteTaskLogEntry(
    val atMs: Long,
    val transport: RemoteTransport,
    /** LAN/private networking: the peer IP; via gateway: the caller as seen by the gateway (may be empty); USB: empty. */
    val source: String,
    val summary: String,
    val taskId: String,
)

/**
 * Remote task log (#241, #315): whenever the computer opens a task on the phone, record one entry, keeping only the most recent [max]. It is a record for humans to read only and blocks no request.
 * Goal text goes through [Redactor] and is then truncated, and like run records it keeps no key-like strings.
 */
class RemoteTaskLog(private val file: File, private val max: Int = MAX, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = ShiinaJson.lenientKeys
    private val serializer = ListSerializer(RemoteTaskLogEntry.serializer())

    /** Newest first. */
    @Synchronized fun list(): List<RemoteTaskLogEntry> = read().asReversed()

    /** The same task (the computer resending with the same request_id) is recorded only the first time. */
    @Synchronized fun record(transport: RemoteTransport, source: String, goal: String, taskId: String) {
        val all = read()
        if (all.any { it.taskId == taskId }) return
        val entry = RemoteTaskLogEntry(clock(), transport, source, summary(goal), taskId)
        write((all + entry).takeLast(max))
    }

    @Synchronized fun clear() { file.delete() }

    private fun read(): List<RemoteTaskLogEntry> =
        if (!file.exists()) emptyList() else runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())

    private fun write(entries: List<RemoteTaskLogEntry>) {
        file.parentFile?.mkdirs()
        AtomicFiles.write(file, json.encodeToString(serializer, entries), durable = false,
            move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.DeleteAndRetry)
    }

    companion object {
        const val MAX = 100
        const val SUMMARY_CHARS = 200
        const val FILE = "remote_task_log.json"

        fun summary(goal: String): String {
            val clean = Redactor.text(goal).replace(Regex("\\s+"), " ").trim()
            return if (clean.length <= SUMMARY_CHARS) clean else clean.takeWhole(SUMMARY_CHARS) + "…"
        }

        /** Recognise the path by request: via gateway has no real peer address (0.0.0.0), USB ownership is the loopback token, and the rest is LAN/private networking. */
        fun origin(req: HttpRequest): Pair<RemoteTransport, String> = when {
            req.remote.isAnyLocalAddress -> RemoteTransport.Relay to req.source.removePrefix("relay|")
            req.accessOwner == RemoteOwnership.USB -> RemoteTransport.Usb to ""
            else -> RemoteTransport.Network to (req.remote.hostAddress ?: "")
        }
    }
}

/** Records only when opening a task succeeds; everything else is passed through unchanged to [delegate]. */
internal class LoggedRemoteTasks(
    private val delegate: RemoteTasks,
    private val log: RemoteTaskLog,
    private val transport: RemoteTransport,
    private val source: String,
) : RemoteTasks by delegate {
    override fun start(goal: String, conversation: String?, requestId: String?, attachments: List<String>): StartOutcome {
        val outcome = delegate.start(goal, conversation, requestId, attachments)
        if (outcome is StartOutcome.Started) runCatching { log.record(transport, source, goal, outcome.task.id) }
        return outcome
    }
}
