package com.example.shiina.core.run

import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/** Default number of ended records kept in a file ledger (shared by the run and child-task ledgers). P24/P28 (core; the host picks the file). */
const val LEDGER_MAX_ENDED = 500

/**
 * Keep all unfinished records and the most recent [maxEnded] ended records. A ledger that only grows would rewrite an ever-larger file on every state change;
 * ended records are kept newest-first by [records] insertion order, dropping old ones; [justSaved] is kept wherever it sits, so disk and memory do not diverge.
 */
internal fun <K, V> retainRecent(
    records: Map<K, V>,
    maxEnded: Int,
    justSaved: Collection<K>,
    isEnded: (V) -> Boolean,
): LinkedHashMap<K, V> {
    val ended = records.filterValues(isEnded).keys
    val excess = ended.size - maxEnded
    if (excess <= 0) return LinkedHashMap(records)
    val keep = justSaved.toHashSet()
    val dropped = ended.asSequence().filter { it !in keep }.take(excess).toHashSet()
    return LinkedHashMap<K, V>().apply {
        records.forEach { (id, value) -> if (id !in dropped) put(id, value) }
    }
}

/**
 * App The run ledger in the app's private directory (pure JVM): atomically replaced after each phase change, so an abnormal restart never mistakes half-written JSON for a record.
 * Write to disk first, then update memory; when a write fails, memory still matches disk; when unreadable, keep the original file as a `.corrupt-<timestamp>` scene and treat it as an empty ledger.
 * Terminal (Ended/Interrupted) records keep only the most recent [maxEnded]; unfinished ones are always kept - recovery cleanup still depends on what they claimed.
 * P24 (core; P24 (core; the host picks the file and feeds it to TaskCenter(store = ...)).
 */
class FileRunStateStore(
    private val file: File,
    /** Maximum terminal records kept; unfinished records are always kept. */
    private val maxEnded: Int = LEDGER_MAX_ENDED,
) : RunStore {
    private val records = linkedMapOf<RunId, StoredRun>()

    init {
        require(maxEnded >= 0) { "maxEnded must not be negative" }
        if (file.isFile) runCatching {
            Json.parseToJsonElement(file.readText()).jsonArray.forEach { item ->
                val o = item.jsonObject
                val id = RunId(o.getValue("id").jsonPrimitive.content)
                records[id] = StoredRun(
                    id, o.getValue("threadId").jsonPrimitive.content, o.getValue("goal").jsonPrimitive.content,
                    phase(o.getValue("phase").jsonPrimitive.content, o),
                    o["reply"]?.jsonPrimitive?.contentOrNull, o["deliveryId"]?.jsonPrimitive?.contentOrNull,
                    o["roundInProgress"]?.jsonPrimitive?.content == "true",
                    o["triggerWindowKey"]?.jsonPrimitive?.contentOrNull,
                    // A boolean is not a string: use content, not contentOrNull (which returns null for a boolean primitive and would lose false)
                    o["runSucceeded"]?.jsonPrimitive?.content?.toBooleanStrictOrNull(),
                    channelPeer(o),
                    o["channelMessageId"]?.jsonPrimitive?.contentOrNull,
                    o["userText"]?.jsonPrimitive?.contentOrNull,
                    o["followUpId"]?.jsonPrimitive?.contentOrNull,
                    o["recordId"]?.jsonPrimitive?.contentOrNull,
                    // The old format has no generation: read as 0, consistent with a conversation that was never deleted (numbers likewise use content, not contentOrNull)
                    o["epoch"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                )
            }
        }.onFailure {
            AtomicFiles.quarantine(file, AtomicFiles.Quarantine.CopyCorrupt)
            records.clear()
        }
    }

    @Synchronized override fun save(record: StoredRun) {
        // Write to disk first, then update memory: when a write fails, memory still matches disk
        // A newly registered scheduled run replaces, in the same write to disk, the same-slot record that never started (see RunStore.save)
        val next = LinkedHashMap(records).apply { putTakingOver(record) }
        // Unfinished records must not be lost; terminal ones keep only the most recent, so the ledger does not grow without bound as it is used
        val retained = retainRecent(next, maxEnded, listOf(record.id)) { it.phase.isTerminal() }
        file.parentFile?.mkdirs()
        val json = JsonArray(retained.values.map { r -> buildJsonObject {
            put("id", r.id.value); put("threadId", r.threadId); put("goal", r.goal)
            put("phase", code(r.phase))
            when (val p = r.phase) {
                is RunPhase.WaitingUser -> put("askId", p.askId)
                is RunPhase.Parked -> put("askId", p.askId)
                is RunPhase.Paused -> put("reason", p.reason)
                else -> Unit
            }
            put("reply", r.reply)
            put("deliveryId", r.deliveryId)
            put("roundInProgress", r.roundInProgress)
            put("triggerWindowKey", r.triggerWindowKey)
            put("runSucceeded", r.runSucceeded)
            r.channelPeer?.let { peer -> put("channelPeer", buildJsonObject {
                put("channelId", peer.channelId); put("peerId", peer.peerId); put("threadId", peer.threadId)
                peer.group?.let { put("group", it) }
                peer.replyReference?.let { put("replyReference", it) }
            }) }
            put("channelMessageId", r.channelMessageId)
            put("userText", r.userText)
            put("followUpId", r.followUpId)
            put("recordId", r.recordId)
            put("epoch", r.epoch)
        } }).toString()
        check(AtomicFiles.write(file, json, durable = true, move = AtomicFiles.Move.Rename)) { "run store rename failed" }
        // Disk already holds the trimmed ledger; memory follows it, so get/all never return records that are not on disk
        records.clear()
        records.putAll(retained)
    }

    @Synchronized override fun get(id: RunId): StoredRun? = records[id]
    @Synchronized override fun all(): List<StoredRun> = records.values.toList()

    private fun channelPeer(o: JsonObject): ChannelPeer? {
        val peer = o["channelPeer"] as? JsonObject ?: return null
        return runCatching {
            ChannelPeer(peer.getValue("channelId").jsonPrimitive.content,
                peer.getValue("peerId").jsonPrimitive.content, peer.getValue("threadId").jsonPrimitive.content,
                peer["group"]?.jsonPrimitive?.contentOrNull, peer["replyReference"]?.jsonPrimitive?.contentOrNull)
        }.getOrNull()
    }

    private fun code(phase: RunPhase): String = when (phase) {
        RunPhase.Queued -> "queued"
        RunPhase.Preparing -> "preparing"
        RunPhase.Running -> "running"
        is RunPhase.WaitingUser -> "waiting_user"
        is RunPhase.Parked -> "parked"
        is RunPhase.Paused -> "paused"
        RunPhase.Finishing -> "finishing"
        RunPhase.Aftercare -> "aftercare"
        RunPhase.Ended -> "ended"
        RunPhase.Interrupted -> "interrupted"
    }

    private fun phase(code: String, o: JsonObject): RunPhase {
        val askId = o["askId"]?.jsonPrimitive?.contentOrNull
        return when (code) {
            "queued" -> RunPhase.Queued
            "preparing" -> RunPhase.Preparing
            "running" -> RunPhase.Running
            "waiting_user" -> RunPhase.WaitingUser(askId)
            "parked" -> RunPhase.Parked(askId.orEmpty())
            "paused" -> RunPhase.Paused(o["reason"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "finishing" -> RunPhase.Finishing
            "aftercare" -> RunPhase.Aftercare
            "ended" -> RunPhase.Ended
            else -> RunPhase.Interrupted
        }
    }
}

private fun RunPhase.isTerminal(): Boolean = this == RunPhase.Ended || this == RunPhase.Interrupted
