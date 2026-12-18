package com.example.shiina.debug

import android.content.Context
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.diagnostics.DevOptionsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CHAT-DEBUG — opt-in per-conversation debug transcript.
 *
 * When the developer-options `recordChatDebug` switch is on, every line below is
 * appended (one JSON object per line) to `filesDir/diag/chat-debug/<conversationId>.jsonl`
 * in send order: your messages/steers, each front-desk round (text, thinking, tool
 * calls/results), and each working-agent [RunEvent] (encoded via [RunEvent.encode],
 * so thinking/tool steps/final answer ride along). All user/model text passes through
 * [Redactor.text] and is clipped; `Part.Thinking.opaque` signatures are never stored,
 * and image parts are counted, not dumped.
 *
 * The in-app live viewer is [ChatDebugViewerRoot] (same `debug/` folder), opened
 * from Developer options; it polls the transcript file while open, so the chat
 * loop keeps running in the background and new lines appear without reopening.
 *
 * CLEANUP: delete this whole `debug/` folder (recorder + viewer + their tests)
 * and revert every `CHAT-DEBUG` marked hook (grep the tree): RunEvent.ModelReply.thinking
 * + thinkingText/clipThinking, the three emit sites, DeskBrain.ReplyContext.onReplyRound
 * + its two call sites, DevOptions.recordChatDebug + its switch row + viewer entry,
 * and the ChatLoopRunner/ChatModels hooks.
 */
object ChatDebugRecorder {

    const val DIR_NAME = "diag/chat-debug"
    const val MAX_TEXT_CHARS = 20_000

    /** In-memory tail kept for live consumers (the viewer polls the file; this is the instant push). */
    const val MAX_LIVE_LINES = 1_000

    private val lock = Any()
    private val unsafeChars = Regex("[^A-Za-z0-9._-]")

    private val _liveLines = MutableStateFlow<List<String>>(emptyList())

    /** Every line appended this process run, oldest first, capped at [MAX_LIVE_LINES]. */
    val liveLines: StateFlow<List<String>> = _liveLines.asStateFlow()

    fun dirFor(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    fun fileFor(context: Context, conversationId: String?): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, sanitizeFileStem(conversationId) + ".jsonl")
    }

    /** Filename stem for [conversationId]; blank/unsafe ids can never escape the debug dir. */
    fun sanitizeFileStem(conversationId: String?): String {
        val cleaned = conversationId.orEmpty().replace(unsafeChars, "_").trim('.', '_')
        return cleaned.ifBlank { "shiina-chat" }
    }

    fun isEnabled(context: Context): Boolean =
        runCatching { DevOptionsStore.load(context).recordChatDebug }.getOrDefault(false)

    // --- Pure line builders (JVM-testable, no Context) ---

    fun userLine(conversationId: String, text: String, atMs: Long, kind: String = "user"): String =
        buildJsonObject {
            put("atMs", atMs)
            put("kind", kind)
            put("conversationId", conversationId)
            put("agent", "user")
            put("text", clip(Redactor.text(text)))
        }.toString()

    fun runEventLine(conversationId: String, eventJson: String, atMs: Long): String {
        val event = runCatching { Json.parseToJsonElement(eventJson) }
            .getOrDefault(JsonPrimitive(eventJson))
        return buildJsonObject {
            put("atMs", atMs)
            put("kind", "run_event")
            put("conversationId", conversationId)
            put("agent", "worker")
            put("event", event)
        }.toString()
    }

    fun deskRoundLine(
        conversationId: String,
        atMs: Long,
        round: Int,
        phase: String,
        parts: List<Part>,
    ): String = buildJsonObject {
        put("atMs", atMs)
        put("kind", "desk_round")
        put("conversationId", conversationId)
        put("agent", "desk")
        put("round", round)
        put("phase", phase)
        put("text", clip(Redactor.text(parts.filterIsInstance<Part.Text>().joinToString("") { it.text })))
        RunEvent.thinkingText(parts)?.let { put("thinking", it) }
        put("imageCount", parts.count { it is Part.Image })
        put("toolCalls", JsonArray(parts.filterIsInstance<Part.ToolCall>().map { call ->
            buildJsonObject {
                put("id", call.id)
                put("name", call.name)
                put("argsJson", clip(Redactor.text(call.argsJson)))
            }
        }))
        put("toolResults", JsonArray(parts.filterIsInstance<Part.ToolResult>().map { result ->
            buildJsonObject {
                put("callId", result.callId)
                put("isError", result.isError)
                put("content", clip(Redactor.text(result.content)))
            }
        }))
    }.toString()

    fun clip(s: String): String =
        if (s.length <= MAX_TEXT_CHARS) s
        else s.takeWhole(MAX_TEXT_CHARS) + "...(truncated, original length ${s.length} chars)"

    /** One synchronized append; also pushes the line to [liveLines] for the in-app live viewer. */
    fun appendLine(file: File, line: String) {
        synchronized(lock) {
            file.parentFile?.mkdirs()
            file.appendText(line + "\n")
            _liveLines.value = (_liveLines.value + line).takeLast(MAX_LIVE_LINES)
        }
    }

    // --- Viewer reads (filesDir/diag/chat-debug/*.jsonl) ---

    /** All transcript files in [dir], most recently written first. */
    fun listTranscriptFiles(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.extension == "jsonl" }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    /** The last [maxLines] non-blank lines of [file]; empty when the file is missing. */
    fun readTranscriptLines(file: File, maxLines: Int = 400): List<String> {
        if (!file.isFile) return emptyList()
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        return lines.filter { it.isNotBlank() }.takeLast(maxLines.coerceAtLeast(1))
    }

    /** `HH:mm:ss` for [atMs], or "" for a missing/zero stamp. */
    fun clockLabel(atMs: Long): String =
        if (atMs <= 0L) ""
        else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(atMs))

    /**
     * One transcript line as readable multi-line text for the live viewer:
     * user/steer text, desk thinking+text+tools, worker event type/step and its
     * text/thinking/tool/result fields. Unparseable lines fall back to a clipped
     * raw prefix, never an exception.
     */
    fun prettyLine(line: String): String {
        val obj = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull()
            ?: return abbrev(line, 500)
        val atMs = (obj["atMs"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        val clock = clockLabel(atMs)
        val head = when (obj.str("kind")) {
            "user" -> "YOU"
            "steer" -> "STEER"
            "desk_round" -> "DESK"
            "run_event" -> "WORKER"
            else -> (obj.str("agent") ?: "line").uppercase(Locale.ROOT)
        }
        val out = StringBuilder(head)
        if (clock.isNotBlank()) out.append(" ").append(clock)
        return when (obj.str("kind")) {
            "user", "steer" -> out.append("\n").append(abbrev(obj.str("text") ?: "", 2_000)).toString()
            "desk_round" -> {
                out.append(" round=").append(obj["round"]?.jsonPrimitive?.content ?: "?")
                    .append(" phase=").append(obj.str("phase") ?: "?")
                obj.str("thinking")?.takeIf { it.isNotBlank() }
                    ?.let { out.append("\nthinking: ").append(abbrev(it, 2_000)) }
                obj.str("text")?.takeIf { it.isNotBlank() }
                    ?.let { out.append("\ntext: ").append(abbrev(it, 2_000)) }
                (obj["toolCalls"] as? JsonArray)?.forEach { call ->
                    val c = call as? JsonObject ?: return@forEach
                    out.append("\ntool: ").append(c.str("name") ?: "?")
                        .append(" ").append(abbrev(c.str("argsJson") ?: "", 500))
                }
                (obj["toolResults"] as? JsonArray)?.forEach { res ->
                    val r = res as? JsonObject ?: return@forEach
                    out.append("\nresult[").append(r.str("callId") ?: "?").append("]: ")
                        .append(abbrev(r.str("content") ?: "", 1_000))
                }
                out.toString()
            }
            "run_event" -> {
                val e = obj["event"] as? JsonObject
                val type = e?.str("type") ?: "event"
                out.append(" ").append(type)
                e?.str("step")?.let { out.append(" step=").append(it) }
                if (e != null) {
                    listOf(
                        "text" to "text: ", "thinking" to "thinking: ", "goal" to "goal: ",
                        "label" to "label: ", "detail" to "detail: ", "name" to "name: ",
                        "answerOrReason" to "answer: ", "resultJson" to "result: ",
                    ).forEach { (field, label) ->
                        e.str(field)?.takeIf { it.isNotBlank() }
                            ?.let { out.append("\n").append(label).append(abbrev(it, 1_500)) }
                    }
                    val tool = e.str("tool")?.takeIf { it.isNotBlank() }
                    val args = e.str("argsJson")?.takeIf { it.isNotBlank() }
                    if (tool != null || args != null) {
                        out.append("\ntool: ").append(tool ?: "?")
                        if (args != null) out.append(" ").append(abbrev(args, 1_000))
                    }
                    val model = e.str("model")?.takeIf { it.isNotBlank() }
                    if (model != null) out.append("\nmodel: ").append(model)
                }
                out.toString()
            }
            else -> out.append("\n").append(abbrev(line, 500)).toString()
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.let { if (it.isString) it.content else it.content.takeIf { v -> v != "null" } }

    private fun abbrev(s: String, max: Int): String =
        if (s.length <= max) s else s.takeWhole(max) + "...(truncated)"

    // --- Gated recorders: no-ops (after one options read) while the switch is off ---

    fun recordUser(
        context: Context,
        conversationId: String,
        text: String,
        atMs: Long = System.currentTimeMillis(),
    ) {
        if (!isEnabled(context)) return
        runCatching { appendLine(fileFor(context, conversationId), userLine(conversationId, text, atMs)) }
    }

    fun recordSteer(
        context: Context,
        conversationId: String,
        text: String,
        atMs: Long = System.currentTimeMillis(),
    ) {
        if (!isEnabled(context)) return
        runCatching {
            appendLine(fileFor(context, conversationId), userLine(conversationId, text, atMs, kind = "steer"))
        }
    }

    fun recordDeskRound(
        context: Context,
        conversationId: String,
        round: Int,
        phase: String,
        parts: List<Part>,
        atMs: Long = System.currentTimeMillis(),
    ) {
        if (!isEnabled(context)) return
        runCatching {
            appendLine(
                fileFor(context, conversationId),
                deskRoundLine(conversationId, atMs, round, phase, parts),
            )
        }
    }

    /**
     * Caller-gated (ChatLoopRunner checks the run-start dev options once): appends one
     * working-agent event without re-reading the options file per event.
     */
    fun appendRunEvent(context: Context, conversationId: String, event: RunEvent) {
        runCatching {
            appendLine(
                fileFor(context, conversationId),
                runEventLine(conversationId, RunEvent.encode(event), event.atMs),
            )
        }
    }
}
