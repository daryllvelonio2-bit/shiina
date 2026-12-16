package com.example.shiina.core.remote

import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSummary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The computer pulls a run record. Format version [FORMAT]: the header spells out task_id -> conversation_id -> run_id,
 * `run` is run.json redacted once more, and `events` are events redacted once more.
 * No screenshot file bodies; media in events keeps only IDs and step numbers. In-progress (not yet finalised) is marked [partial].
 */
object RunRecordExport {
    const val FORMAT = 1

    /** The same naming as the directory names under phone `files/runs/<id>/`. */
    val RUN_ID = Regex("""\d{8}-\d{6}-[a-z0-9]{6}""")

    /** Parameters, tool results and verification details are JSON embedded in strings; run them once more through the web-data redaction path. */
    private val JSON_TEXT = setOf("argsJson", "resultJson", "detailJson")

    data class Payload(val json: JsonObject, val jsonl: String)

    fun of(record: RunExportRecord): Payload {
        val events = record.events.map { event ->
            if (event is RunEvent.Media) buildJsonObject {
                put("type", "media"); put("atMs", event.atMs); put("mediaId", event.mediaId); put("step", event.step)
            } else redact(RunEvent.json.parseToJsonElement(RunEvent.encode(event)))
        }
        val summary = record.summary?.let { redact(RunEvent.json.parseToJsonElement(RunEvent.json.encodeToString(RunSummary.serializer(), it))) }
        val partial = record.summary?.endedAtMs == null && record.events.none { it is RunEvent.TaskEnded }
        val header = buildJsonObject {
            put("exportFormat", FORMAT)
            put("partial", partial)
            put("includesScreenshots", false)
            putNullable("task_id", record.taskId)
            putNullable("conversation_id", record.conversationId)
            putNullable("run_id", record.runId)
            put("run", summary ?: JsonNull)
        }
        val json = JsonObject(header + ("events" to JsonArray(events)))
        val jsonl = buildString {
            append(header.toString())
            append('\n')
            events.forEach {
                append(it.toString())
                append('\n')
            }
        }
        return Payload(json, jsonl)
    }

    /** Every string goes through [Redactor.text] again; nested JSON text goes through [Redactor.pageData] again (including Key, JWT and credential fields). */
    fun redact(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (key, value) ->
            if (key in JSON_TEXT && value is JsonPrimitive && value.isString) JsonPrimitive(Redactor.pageData(value.content))
            else redact(value)
        })
        is JsonArray -> JsonArray(element.map(::redact))
        is JsonPrimitive -> if (element.isString) JsonPrimitive(Redactor.text(element.content)) else element
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putNullable(key: String, value: String?) {
        if (value == null) put(key, JsonNull) else put(key, value)
    }
}

/**
 * Gets an exportable record by task ID or run-record ID. Runs started on the phone are not listed here.
 * Implementations only read records already on disk and do not attach screenshot bytes.
 */
interface RunExportSource {
    fun scope(owner: String): RunExportSource = this
    fun load(id: String): RunExportLookup
}

sealed interface RunExportLookup {
    /** Neither this computer task nor any exportable run record exists. */
    data object Missing : RunExportLookup

    /** The task still remembers its run ID, but the record file is gone. */
    data class Gone(val taskId: String, val runId: String) : RunExportLookup

    data class Found(val record: RunExportRecord) : RunExportLookup
}

/**
 * [runId] and [summary] are either both present or both absent: the task has been handed out, the run record has not started yet, both are empty, and the export is marked partial.
 */
data class RunExportRecord(
    val taskId: String?,
    val conversationId: String?,
    val runId: String?,
    val summary: RunSummary?,
    val events: List<RunEvent>,
) {
    init { require((runId == null) == (summary == null)) }
}
