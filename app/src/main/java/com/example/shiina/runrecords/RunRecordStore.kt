package com.example.shiina.runrecords

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * P238 — one stored chat-run record: exactly the fields the host writes via
 * [RunRecordStore.recordRun] and exactly the fields the run-records screen
 * reads back. Nothing is inferred at read time; if the host never called
 * `recordRun`, the store is empty and the screen says so.
 *
 * [status] is the host-supplied terminal label (the suggested set is
 * [RunRecordStatus]); [durationMs] is derived from the stored timestamps
 * (`endedAtMs - startedAtMs`, clamped at 0) — never stored separately, so the
 * displayed duration can never disagree with the stored times.
 */
data class RunRecord(
    val id: String,
    val conversationId: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val status: String,
    val toolNames: List<String>,
    val modelId: String? = null,
) {
    val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)
}

/**
 * Suggested terminal labels for [RunRecord.status]. The store accepts any
 * non-blank string (forward-compatible with host-side renames), but hosts
 * should use these so [RunStatsSection] counts stay meaningful.
 *
 * Mapping hint for the host (ChatLoopRunner terminal `TaskState`), computed
 * by the host at the `recordRun` call site — this file imports no core types:
 * `TaskState.Succeeded -> SUCCEEDED`, `TaskState.Failed -> FAILED`
 * (optionally `failed_<kind>`, e.g. `failed_model` from `FailKind.name`),
 * `TaskState.Cancelled -> CANCELLED`.
 */
object RunRecordStatus {
    const val SUCCEEDED = "succeeded"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

/**
 * P238 run-record store: persisted `filesDir/runs/records.json` (org.json
 * array, oldest first), same document pattern as `calls/CallStores.kt`.
 *
 * Written ONLY via [recordRun] — the API the host (ChatLoopRunner) calls
 * once per finished run. Host wiring is LIVE (wave 11J grep): ChatLoopRunner
 * records on the await-terminal path, on the throwable path, and on the
 * cancellation path, all gated on DevOptions.recordRunHistory. Per-step
 * events and saved frames live beside this file under `runs/<id>/`
 * ([RunEventsStore]: events.jsonl, run.json, screens/), spans under
 * `traces/<id>/` (see OtlpExport.kt), and the `RunRecords.events()` adapter
 * in ChatLoopRunner reads those persisted files back. No other function
 * here fabricates, seeds, or backfills records.
 */
object RunRecordStore {

    const val DIR_NAME = "runs"
    const val FILE_NAME = "records.json"

    /** Newest-first cap kept on disk; older records drop off past this. */
    const val MAX_RECORDS = 200

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    /**
     * Records one finished run and persists it. This is the single write API
     * for P238.
     *
     * @param id run id (ChatLoopRunner's `RunHandle.id.value`); generated when blank.
     * @param conversationId owning conversation/thread id.
     * @param startedAtMs run start (epoch ms); the host captures it at run start.
     * @param endedAtMs run end (epoch ms); defaults to now.
     * @param status terminal label — see [RunRecordStatus].
     * @param toolNames tool names used during the run (distinct, host-ordered);
     *   blank names are dropped here so stored rows never hold empty tools.
     * @param modelId model identifier when the host knows it (`ChatModel.name`
     *   is explicitly "only for recording"); null when unknown — never invented.
     * @return the record as stored.
     */
    @Synchronized
    fun recordRun(
        context: Context,
        id: String = "",
        conversationId: String,
        startedAtMs: Long,
        endedAtMs: Long = System.currentTimeMillis(),
        status: String,
        toolNames: List<String> = emptyList(),
        modelId: String? = null,
    ): RunRecord {
        val record = RunRecord(
            id = id.trim().ifBlank { UUID.randomUUID().toString() },
            conversationId = conversationId,
            startedAtMs = startedAtMs,
            endedAtMs = endedAtMs,
            status = status.trim().ifBlank { RunRecordStatus.FAILED },
            toolNames = toolNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            modelId = modelId?.trim()?.takeIf { it.isNotEmpty() },
        )
        // IMP-132: recordRun appends to the OLDEST-first view (cap keeps
        // the newest MAX_RECORDS via takeLast) and load() reverses only
        // for readers. (Was: append to the already-reversed load() +
        // takeLast, which flipped history every write and evicted the
        // newest records past the cap.)
        val next = (loadOldestFirst(context) + record).takeLast(MAX_RECORDS)
        write(context, next)
        return record
    }

    /** All stored records, oldest first (disk order). [load] is the reversed view. */
    @Synchronized
    fun loadOldestFirst(context: Context): List<RunRecord> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val entry = runCatching { fromJson(arr.getJSONObject(i)) }.getOrNull()
                    if (entry != null) add(entry)
                }
            }
        }.getOrDefault(emptyList())
    }

    /** All stored records, newest first. Empty when the host has recorded nothing (or the file is missing/corrupt). */
    @Synchronized
    fun load(context: Context): List<RunRecord> = loadOldestFirst(context).takeLast(MAX_RECORDS).reversed()

    /** Stored-record count (loads newest-first; used only for copy/count labels). */
    fun size(context: Context): Int = load(context).size

    // ------------------------------------------------------------ (de)serializing

    /** [records] must be newest-LAST (append order, as built by [recordRun]); disk order is that same oldest-first order, and [load] reverses it. */
    private fun write(context: Context, records: List<RunRecord>) {
        val arr = JSONArray()
        for (r in records) arr.put(toJson(r))
        runCatching {
            val f = file(context)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    fun toJson(record: RunRecord): JSONObject {
        val o = JSONObject()
            .put("id", record.id)
            .put("conversationId", record.conversationId)
            .put("startedAtMs", record.startedAtMs)
            .put("endedAtMs", record.endedAtMs)
            .put("status", record.status)
            .put("toolNames", JSONArray(record.toolNames))
        record.modelId?.let { o.put("modelId", it) }
        return o
    }

    /** Pure parse: missing fields default to blank/0/empty; `modelId` stays null unless stored. */
    fun fromJson(o: JSONObject): RunRecord {
        val tools = o.optJSONArray("toolNames")
        val toolNames = buildList {
            if (tools != null) {
                for (i in 0 until tools.length()) {
                    val name = tools.optString(i).trim()
                    if (name.isNotEmpty()) add(name)
                }
            }
        }
        return RunRecord(
            id = o.optString("id"),
            conversationId = o.optString("conversationId"),
            startedAtMs = o.optLong("startedAtMs", 0L),
            endedAtMs = o.optLong("endedAtMs", 0L),
            status = o.optString("status").ifBlank { RunRecordStatus.FAILED },
            toolNames = toolNames,
            modelId = if (o.has("modelId")) o.optString("modelId").trim().takeIf { it.isNotEmpty() } else null,
        )
    }
}
