package com.example.shiina.chat

import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunMetrics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Pure (no Android, no Compose) derivation for the "How it went" page.
 *
 * Shiina's `RunTimelineViewModel` (`steps`, `actionLabel`,
 * `timingLabel`, `duration`, `resultLabel`, outcome/verdict labelling),
 * `UsageCopy.tokens` (English K/M/B branch) and `RunMetricsCopy.duration`.
 * Shiina has no string resources for these, so the English Shiina strings are
 * inlined here; the integrator applies labels via [toolLabel] exactly as
 * Shiina applied its `ToolLabels`.
 *
 * Simplifications vs Shiina:
 * - No tags, screenshots, metrics/persona/stepLimit on the header: the
 *   simplified [TimelineHeader]/[TimelineStep] carry only what the page
 *   shows. Guard/confirmation/takeover/barrier/verifier tags that Shiina
 *   attached to a step are dropped (verifier still sets [TimelineHeader.verdict]).
 * - `said` is plain text (Shiina rendered it as Markdown in the UI).
 * - [buildTimeline]'s `resolveMemory` defaults to the identity, so
 *   [TimelineHeader.usedMemory] holds the recorded ids verbatim unless the
 *   caller passes a resolver (Shiina resolved ids to display text).
 * - If a run has no [RunEvent.TaskStarted], `RunMetrics.Builder.build()` is
 *   null (as in Shiina) and tokens fall back to summing `ModelReply` /
 *   last `ModelCalls` directly instead of Shiina's 0.
 * - A step whose action, activities and result are all blank falls back to
 *   its (clipped) `said` as the title, where Shiina left the title empty.
 * - Running is derived from a live [TaskState] (Shiina used an `alive` probe):
 *   a record with no end event and no live state is treated as finished,
 *   with its duration taken to the last recorded event.
 */

/** Outcome tone of a run; the page maps this to Shiina colours/icons. Copy of Shiina's `TileTone` cases used by the timeline. */
enum class TimelineOutcomeTone { Ok, Warn, Bad, Neutral }

data class TimelineHeader(
    val statusLabel: String,
    val running: Boolean,
    val goal: String,
    val criteria: List<String> = emptyList(),
    val confirmedIds: Set<Int>? = null,
    val durationLabel: String? = null,
    val tokensUsed: Long = 0,
    val modelCalls: Int = 0,
    val outcomeTone: TimelineOutcomeTone = TimelineOutcomeTone.Neutral,
    val usedMemory: List<String> = emptyList(),
    val verdict: String? = null,
)

data class TimelineStep(
    val step: Int,
    val title: String,
    val resultLabel: String? = null,
    val failed: Boolean = false,
    val timingLabel: String = "",
    val said: String = "",
    val activities: List<String> = emptyList(),
    /** The actual command/path/url this step ran and what it did; see [TimelineStepDetail]. */
    val detail: TimelineStepDetail? = null,
    /** Full human-readable tool output for the expanded row (shell stdout, file content, page text, status fields, error message…); null when the recorded result carried nothing readable. */
    val output: String? = null,
    /** Files/places this step changed, from the recorded result; empty when none were recorded. */
    val changes: List<String> = emptyList(),
    /** Every recorded argument worth showing expanded (the command, paths, edit old/new text…), as display lines. */
    val argumentLines: List<String> = emptyList(),
    /** Screenshot media ids captured at this step. */
    val mediaIds: List<Int> = emptyList(),
    /** Screen/page text observed at this step (clipped excerpts). */
    val observed: List<String> = emptyList(),
)

/** Recorded timings for one step. Copy of Shiina's timeline-local `StepTiming` (not Shiina core's breakdown `StepTiming`). */
data class TimelineStepTiming(
    val modelMs: Long? = null,
    val toolMs: Long? = null,
    val retryMs: Long = 0,
) {
    val totalMs: Long? get() = if (modelMs != null && toolMs != null) modelMs + toolMs else null
}

/**
 * What a step actually ran, for the process/step lists: the human action
 * ([verbLabel], e.g. "Run shell command") plus the real argument it acted
 * on — the actual command, file path, URL, package, search text, typed
 * text or question — never the raw tool name (`run_command` alone tells
 * the user nothing). [effectLabel] says what happened ("Worked" /
 * "No change" / the error words). Empty fields are omitted, never faked.
 */
data class TimelineStepDetail(
    val verbLabel: String,
    val argument: String? = null,
    val effectLabel: String? = null,
) {
    /** One line for a step row: "Run shell command · ls -l /workspace · Worked". */
    fun line(): String = listOfNotNull(
        verbLabel.takeIf { it.isNotBlank() },
        argument?.takeIf { it.isNotBlank() },
        effectLabel?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
}

fun buildTimeline(
    events: List<RunEvent>,
    taskState: TaskState? = null,
    nowMs: Long = 0L,
    resolveMemory: (List<String>) -> List<String> = { it },
    toolLabel: (String) -> String = { it },
): Pair<TimelineHeader, List<TimelineStep>> {
    val started = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()
    val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()
    val judged = events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.outcome
    val active = taskState is TaskState.Running || taskState is TaskState.Held ||
        taskState is TaskState.WaitingInput || taskState is TaskState.WaitingConfirmation ||
        taskState is TaskState.WaitingTakeover
    val running = ended == null && active
    val outcome = ended?.outcome ?: outcomeFromTaskState(taskState)

    val metrics = RunMetrics.Builder().apply { events.forEach(::add) }.build()
    val tokensUsed = metrics?.let { m ->
        if (m.allInputTokens != null || m.allOutputTokens != null) {
            (m.allInputTokens ?: 0) + (m.allOutputTokens ?: 0)
        } else m.tokens
    } ?: fallbackTokens(events)

    val criteriaEvents = events.filterIsInstance<RunEvent.Criteria>()
    val confirmed = criteriaEvents.lastOrNull { it.confirmedIds != null }

    val startMs = started?.atMs ?: events.firstOrNull()?.atMs
    val effectiveNow = if (nowMs > 0) nowMs else events.lastOrNull()?.atMs ?: 0L
    val endMs = ended?.atMs ?: if (running) effectiveNow else events.lastOrNull()?.atMs
    val durationText = if (startMs != null && endMs != null) durationLabel(endMs - startMs) else null

    val header = TimelineHeader(
        statusLabel = if (running) "Running" else outcomeLabel(outcome, judged),
        running = running,
        goal = started?.goal.orEmpty(),
        criteria = confirmed?.criteria ?: criteriaEvents.lastOrNull()?.criteria.orEmpty(),
        confirmedIds = confirmed?.confirmedIds,
        durationLabel = durationText,
        tokensUsed = tokensUsed,
        modelCalls = events.count { it is RunEvent.ModelReply },
        outcomeTone = outcomeTone(outcome, judged, running),
        usedMemory = resolveMemory(
            events.filterIsInstance<RunEvent.MemoryUsed>().lastOrNull()?.ids.orEmpty(),
        ),
        verdict = events.filterIsInstance<RunEvent.Verifier>().lastOrNull()?.let { verifierLabel(it.verdict) },
    )
    // A finished run's final text-only step has no tool result to label it;
    // its label comes from the run outcome (see buildSteps).
    val finalStepLabel = if (running) null else when (outcome) {
        "succeeded", "unverified" -> "Done"
        "failed", "error" -> "Error"
        "cancelled" -> "Cancelled"
        else -> null
    }
    return header to buildSteps(events, toolLabel, finalStepLabel)
}

/** What a step did, in plain words: tool name plus target/detail when there is one worth showing. Copy of Shiina's `actionLabel`. */
fun actionLabel(tool: String?, target: String?, detail: String?, appName: String? = null): String {
    val name = target?.takeIf { it.isNotBlank() } ?: appName?.takeIf { it.isNotBlank() }
    return when {
        tool != null && name != null -> "$tool · $name"
        tool != null && detail != null && !detail.startsWith("@") -> "$tool · $detail"
        tool != null -> tool
        else -> detail.orEmpty()
    }
}

/**
 * The real argument a step acted on, read from its recorded call
 * arguments ([argsJson] is already redacted in the record). This is what
 * makes a process row say the actual command (`ls -l`), file path, URL
 * or package instead of a blind tool name. Keys checked in order:
 * command first (a shell command is the whole point of the step), then
 * path/url/package/query/text and friends. Element refs (`@e40`) are
 * model-only and never shown.
 */
fun stepArgument(argsJson: String?): String? {
    val o = argsJson?.let(::parseObject) ?: return null
    return ARG_KEYS.firstNotNullOfOrNull { k ->
        (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("@") }
    }?.let(::clipStepArgument)
}

private val ARG_KEYS = listOf(
    "command", "path", "url", "package", "query", "pattern", "text", "value",
    "name", "title", "key", "direction", "answer", "reason", "source", "script",
)

/** A command/path can be long; keep the row readable and say it was cut. */
private fun clipStepArgument(s: String): String {
    val oneLine = s.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
    return if (oneLine.length <= STEP_ARG_MAX) oneLine else oneLine.take(STEP_ARG_MAX) + "…"
}

private const val STEP_ARG_MAX = 120

/** One-line clip for argument/output fragments shown expanded. */
private fun clipOneLine(s: String, max: Int): String {
    val oneLine = s.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
    return if (oneLine.length <= max) oneLine else oneLine.take(max) + "…"
}

/** Multi-line clip that keeps the text readable and says it was cut. */
private fun clipBlock(s: String, max: Int): String =
    if (s.length <= max) s else s.takeWhole(max) + "\n… (cut)"

private fun clipOutput(s: String): String = clipBlock(s, 6_000)
private fun clipObserved(s: String): String = clipBlock(s.trim(), 600)

private val ARG_LINE_KEYS = listOf(
    "command", "path", "url", "package", "query", "pattern", "script", "code",
    "text", "content", "value", "input", "name", "title", "answer", "key",
    "direction", "reason", "source",
)
private val OLD_TEXT_KEYS = setOf("oldText", "old_text", "old")
private val NEW_TEXT_KEYS = setOf("newText", "new_text", "new")
private val BLOCK_ARG_KEYS = setOf("command", "script", "code", "content", "input")

/**
 * Every recorded argument worth showing in the expanded row, as display
 * lines: the actual command, targets, typed text, and edits rendered as
 * Removed (- old) / Added (+ new) lines. Element refs (`@e40`) are
 * model-only and never shown.
 */
fun argumentLinesOf(argsJson: String?): List<String> {
    val o = argsJson?.let(::parseObject) ?: return emptyList()
    val ordered = (ARG_LINE_KEYS.filter { it in o } + OLD_TEXT_KEYS.filter { it in o } +
        NEW_TEXT_KEYS.filter { it in o } + o.keys.filter {
        it !in ARG_LINE_KEYS && it !in OLD_TEXT_KEYS && it !in NEW_TEXT_KEYS
    })
    val out = mutableListOf<String>()
    for (k in ordered) {
        val v = o[k] ?: continue
        val prim = v as? JsonPrimitive
        val text = prim?.contentOrNull?.trim().orEmpty()
        if (prim != null && (text.isBlank() || text.startsWith("@"))) continue
        when {
            k in OLD_TEXT_KEYS -> {
                out += "Removed:"
                text.lineSequence().forEach { out += "- ${clipOneLine(it, 300)}" }
            }
            k in NEW_TEXT_KEYS -> {
                out += "Added:"
                text.lineSequence().forEach { out += "+ ${clipOneLine(it, 300)}" }
            }
            k in BLOCK_ARG_KEYS -> {
                out += "$k:"
                out += clipBlock(text, 2_000)
            }
            prim != null -> out += "$k: ${clipOneLine(text, 500)}"
            else -> out += "$k: ${clipOneLine(v.toString(), 500)}"
        }
        if (out.size > 60) break
    }
    return out.map { clipBlock(it, 2_000) }
}

private val OUTPUT_KEYS = listOf("output", "stdout", "result", "text", "content", "message", "answer", "body", "errorMessage")
private val FLATTEN_EXCLUDE = setOf(
    "ok", "changed", "counts_as_failure", "executed", "durationMs", "waitMs",
    "screenshotId", "mediaId", "snapshotId", "ref", "id", "error", "approved",
    "reported", "subtype", "recoverable",
)

/**
 * The readable output of a recorded tool result: its output/message text
 * when there is one, otherwise its own (or its status/data object's)
 * fields as "key: value" lines — so `shiina_status`, shell stdout, file
 * reads and page text actually show instead of a bare "Done". Null when
 * the result carried nothing readable (e.g. `{"ok":true}`).
 */
fun outputTextOf(resultJson: String): String? {
    val o = parseObject(resultJson) ?: return null
    for (k in OUTPUT_KEYS) {
        val v = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()
        if (!v.isNullOrBlank()) return v
    }
    for (k in listOf("status", "data", "result")) {
        val nested = o[k] as? JsonObject ?: continue
        val lines = flattenLines(nested)
        if (lines.isNotEmpty()) return lines.joinToString("\n")
    }
    val lines = flattenLines(o)
    return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

private fun flattenLines(o: JsonObject, prefix: String = ""): List<String> {
    val out = mutableListOf<String>()
    for ((k, v) in o) {
        if (k in FLATTEN_EXCLUDE && prefix.isEmpty()) continue
        when (v) {
            is JsonPrimitive -> {
                val text = if (v is JsonNull) "" else v.content.trim()
                if (text.isNotBlank() && !text.startsWith("@")) {
                    out += "$prefix$k: ${clipOneLine(text, 300)}"
                }
            }
            is JsonObject -> out += flattenLines(v, "$prefix$k.")
            else -> Unit
        }
        if (out.size >= 16) break
    }
    return out
}

private val CHANGE_KEYS = listOf(
    "changedFiles", "filesChanged", "editedFiles", "createdFiles", "deletedFiles",
    "changedPaths", "files", "paths", "changes", "written",
)

/** Files/places a recorded result says it changed, as display lines. */
fun changesOf(resultJson: String): List<String> {
    val o = parseObject(resultJson) ?: return emptyList()
    val out = mutableListOf<String>()
    fun addFrom(v: JsonElement) {
        when (v) {
            is JsonArray -> v.forEach(::addFrom)
            is JsonPrimitive -> v.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?.let { out += clipOneLine(it, 200) }
            is JsonObject -> {
                val p = listOf("path", "file", "name").firstNotNullOfOrNull { key ->
                    (v[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                }
                if (p != null) {
                    val verb = listOf("action", "status", "op", "change").firstNotNullOfOrNull { key ->
                        (v[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                    }
                    out += clipOneLine(if (verb != null) "$p ($verb)" else p, 220)
                }
            }
            else -> Unit
        }
    }
    for (k in CHANGE_KEYS) o[k]?.let(::addFrom)
    (o["changed"] as? JsonArray)?.let(::addFrom)
    // write_file / edit_file results name the one file they wrote as a scalar
    // path beside bytesWritten/replacements (reads carry a path too, so the
    // write-only fields gate this); failed writes never reach here.
    val wroteOk = (o["ok"] as? JsonPrimitive)?.contentOrNull != "false"
    if (wroteOk && (o["bytesWritten"] != null || o["replacements"] != null)) {
        listOf("path", "file").firstNotNullOfOrNull { k ->
            (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        }?.let { out += clipOneLine(it, 200) }
    }
    return out.distinct().take(20)
}

/** "about X · model Y · action Z [· incl. retries W]" — copy of Shiina's `timingLabel`. */
fun timingLabel(modelMs: Long?, toolMs: Long?, retryMs: Long = 0): String {
    if (modelMs == null && toolMs == null) return "Time not recorded"
    return buildList {
        val total = if (modelMs != null && toolMs != null) modelMs + toolMs else null
        total?.let { add("about ${shortDuration(it)}") }
        modelMs?.let { add("model ${shortDuration(it)}") }
        toolMs?.let { add("action ${shortDuration(it)}") }
        if (retryMs > 0) add("incl. retries ${shortDuration(retryMs)}")
    }.joinToString(" · ")
}

fun timingLabel(timing: TimelineStepTiming): String =
    timingLabel(timing.modelMs, timing.toolMs, timing.retryMs)

/** Copy of Shiina `UsageCopy.tokens` (non-Chinese branch): below 10,000 plain, else K/M/B with 3 significant figures, e.g. "21.3K". */
fun tokensLabel(n: Long): String {
    val value = n.coerceAtLeast(0)
    if (value < 10_000) return value.toString()
    return formatMetricTokens(value)
}

/** Copy of Shiina `RunMetricsCopy.duration`: tenths of a second under a minute, then "M min S s", then "H h M min". */
fun durationLabel(ms: Long): String {
    val t = ms.coerceAtLeast(0)
    if (t < 59_950) {
        val tenths = Math.round(t / 100.0)
        return if (tenths % 10 == 0L) "${tenths / 10} s"
        else String.format(Locale.ROOT, "%.1f", tenths / 10.0) + " s"
    }
    val s = Math.round(t / 1000.0)
    if (s < 3600) return "${s / 60} min ${s % 60} s"
    return "${s / 3600} h ${(s % 3600) / 60} min"
}

private fun shortDuration(ms: Long): String = when {
    ms < 1_000 -> "$ms ms"
    ms < 60_000 -> String.format(Locale.ROOT, "%.1f", ms / 1_000.0) + " s"
    else -> durationLabel(ms)
}

private fun formatMetricTokens(n: Long): String {
    for ((unit, size) in TOKEN_UNITS) {
        val v = round3(BigDecimal.valueOf(n).divide(size))
        if (v < BigDecimal.valueOf(1_000) || unit == "B") return "${v.stripTrailingZeros().toPlainString()}$unit"
    }
    return n.toString()
}

private val TOKEN_UNITS = listOf(
    "K" to BigDecimal.valueOf(1_000),
    "M" to BigDecimal.valueOf(1_000_000),
    "B" to BigDecimal.valueOf(1_000_000_000),
)

private fun round3(v: BigDecimal): BigDecimal = v.setScale(
    when {
        v < BigDecimal.TEN -> 2
        v < BigDecimal(100) -> 1
        else -> 0
    },
    RoundingMode.HALF_UP,
)

private fun fallbackTokens(events: List<RunEvent>): Long {
    events.filterIsInstance<RunEvent.ModelCalls>().lastOrNull()?.let {
        return it.inputTokens + it.outputTokens
    }
    return events.filterIsInstance<RunEvent.ModelReply>()
        .sumOf { (it.inputTokens ?: 0).toLong() + (it.outputTokens ?: 0).toLong() }
}

private fun outcomeFromTaskState(s: TaskState?): String? = when (s) {
    is TaskState.Succeeded -> if (s.reviewed && !s.verified) "unverified" else "succeeded"
    is TaskState.Failed -> "failed"
    TaskState.Cancelled -> "cancelled"
    else -> null
}

/** Copy of Shiina's outcome tone: done green, failed red, partly/not-possible amber, everything else grey. */
private fun outcomeTone(outcome: String?, judged: String?, running: Boolean): TimelineOutcomeTone = when {
    running -> TimelineOutcomeTone.Neutral
    outcome == "failed" || outcome == "error" -> TimelineOutcomeTone.Bad
    judged == "partial" || judged == "not_possible" -> TimelineOutcomeTone.Warn
    outcome == "succeeded" -> TimelineOutcomeTone.Ok
    else -> TimelineOutcomeTone.Neutral
}

private fun outcomeLabel(outcome: String?, judged: String?) = when {
    outcome != "succeeded" && outcome != "unverified" -> outcomeLabel(outcome)
    judged == "partial" -> "Only partly done"
    judged == "not_possible" -> "Didn’t get it done"
    else -> outcomeLabel(outcome)
}

private fun outcomeLabel(outcome: String?) = when (outcome) {
    "succeeded" -> "Done"
    "unverified" -> "Done, couldn’t verify"
    "failed" -> "Not finished"
    "cancelled" -> "Cancelled"
    "error" -> "Error"
    null -> "Didn’t end"
    else -> outcome
}

private fun verifierLabel(verdict: String) = when (verdict) {
    "pass" -> "Check passed"
    "fail" -> "Check failed"
    else -> "Couldn’t verify"
}

// --- step grouping, Shiina's RunTimelineViewModel.steps ---

private data class ActivityRow(
    val kind: String,
    val label: String,
    val target: String?,
    val effect: String?,
    val count: Int = 1,
    val obsIds: List<Int> = emptyList(),
)

private class StepRow(
    var said: String = "",
    var tool: String? = null,
    var detail: String? = null,
    /** Raw tool name as recorded (`run_command`), kept so the detail line can be built after labels resolve. */
    var rawTool: String? = null,
    /** The actual argument (command/path/url/…) from the recorded call. */
    var argument: String? = null,
    var resultLabel: String? = null,
    var targetName: String? = null,
    val activities: MutableList<ActivityRow> = mutableListOf(),
    var activityFailed: Boolean = false,
    val outputs: MutableList<String> = mutableListOf(),
    val changes: MutableList<String> = mutableListOf(),
    val argumentLines: MutableList<String> = mutableListOf(),
    val mediaIds: MutableList<Int> = mutableListOf(),
    val observedTexts: MutableList<String> = mutableListOf(),
)

private fun buildSteps(
    events: List<RunEvent>,
    toolLabel: (String) -> String,
    finalStepLabel: String? = null,
): List<TimelineStep> {
    val rows = LinkedHashMap<Int, StepRow>()
    val modelTimes = mutableMapOf<Int, Long>()
    val retryTimes = mutableMapOf<Int, Long>()
    val toolTimes = mutableMapOf<Int, MutableList<RunEvent.ToolResult>>()
    fun at(step: Int) = rows.getOrPut(step) { StepRow() }
    for (e in events) when (e) {
        // Reassigned light-model replies did not act: no step row, but their time/calls still count.
        is RunEvent.ModelReply -> {
            val elapsed = e.latencyMs.coerceAtLeast(0) + e.retryWaitMs.coerceAtLeast(0)
            if (elapsed > 0) modelTimes[e.step] = modelTimes.getOrDefault(e.step, 0L) + elapsed
            if (e.retryWaitMs > 0) retryTimes[e.step] = retryTimes.getOrDefault(e.step, 0L) + e.retryWaitMs
            if (e.acted) {
                val row = at(e.step)
                row.said = listOf(row.said, e.text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                row.tool = e.tool?.let(toolLabel) ?: row.tool
                row.rawTool = e.tool ?: row.rawTool
                row.detail = e.argsJson?.let(::detailOf) ?: row.detail
                // The actual command/path/url this step ran — shown on the
                // row so it never reads as a blind tool name.
                stepArgument(e.argsJson)?.let { if (row.argument == null) row.argument = it }
                row.argumentLines.addAll(argumentLinesOf(e.argsJson))
            }
        }
        is RunEvent.ToolResult -> {
            toolTimes.getOrPut(e.step) { mutableListOf() } += e
            val row = at(e.step)
            row.resultLabel = resultText(e.resultJson, e.changed)
            outputTextOf(e.resultJson)?.let { row.outputs.add(it) }
            row.changes.addAll(changesOf(e.resultJson))
        }
        is RunEvent.Media -> at(e.step).mediaIds.add(e.mediaId)
        is RunEvent.Observed -> {
            val row = at(e.step)
            val text = e.text.trim()
            if (text.isNotBlank() && row.observedTexts.size < 3) {
                row.observedTexts.add(clipObserved(text))
            }
        }
        is RunEvent.ActionTarget -> {
            val row = at(e.step)
            val name = e.target?.name?.trim()?.takeIf { it.isNotEmpty() }
            if (name != null && row.targetName == null) row.targetName = name
        }
        is RunEvent.Activity -> {
            val row = at(e.step)
            if (e.failed) row.activityFailed = true
            // Through MCP the row says the connector name, never the raw MCP tool name.
            val mcp = e.mcpConnector?.let { "Called $it via MCP" }
            val next = ActivityRow(
                if (mcp != null) "mcp" else e.kind,
                mcp ?: toolLabel(e.label),
                e.target,
                e.effect,
                obsIds = e.obsIds,
            )
            val last = row.activities.lastOrNull()
            if (next.kind == "observe" && last?.kind == "observe" && last.target == e.target) {
                row.activities[row.activities.lastIndex] = last.copy(
                    count = last.count + 1,
                    obsIds = (last.obsIds + e.obsIds).distinct(),
                )
            } else {
                row.activities += next
            }
        }
        // Verifier/Confirmation/Takeover/Barrier attached tags in Shiina; the simplified step has no tags field.
        else -> Unit
    }
    val lastStep = rows.keys.lastOrNull()
    return rows.entries.map { (step, row) ->
        val results = toolTimes[step].orEmpty()
        // do_steps / composite tools also record sub-actions; the outer durationMs already includes them.
        val outer = results.filter { it.source == "model" && it.durationMs > 0 }
        val measured = (outer.ifEmpty { results.filter { it.durationMs > 0 } }).sumOf { it.durationMs }
        val timing = TimelineStepTiming(
            modelMs = modelTimes[step],
            toolMs = measured.takeIf { it > 0 },
            retryMs = retryTimes[step] ?: 0L,
        )
        val timingText = timingLabel(timing)
        val mcpLabels = row.activities.filter { it.kind == "mcp" }.map { it.label }.distinct()
        val action = if (mcpLabels.isNotEmpty()) {
            mcpLabels.joinToString(" · ")
        } else {
            actionLabel(row.tool, row.targetName, row.detail).ifEmpty {
                row.activities.firstOrNull()
                    ?.let { listOfNotNull(it.label, it.target).joinToString(" · ") }
                    .orEmpty()
            }
        }
        val title = action.ifBlank { row.resultLabel.orEmpty() }.ifBlank { clipSaid(row.said) }
        // Human verb + the real argument + what happened. The verb is the
        // resolved label (never the raw `run_command`); when no tool was
        // recorded the observed target stands in.
        val verbLabel = row.tool ?: row.activities.firstOrNull()?.label
        val activityEffect = row.activities.firstNotNullOfOrNull { effectLabel(it.effect).takeIf(String::isNotBlank) }
        val effect = row.resultLabel ?: activityEffect
        // Every row carries a result on a finished run: a step with no tool
        // result falls back to its recorded activity effect, and the final
        // text-only step (the answer itself, no tool) to the run outcome.
        val stepResultLabel = row.resultLabel ?: activityEffect
            ?: if (step == lastStep && row.rawTool == null && row.said.isNotBlank()) finalStepLabel else null
        val stepDetail = if (!verbLabel.isNullOrBlank() || !row.argument.isNullOrBlank() || !effect.isNullOrBlank()) {
            TimelineStepDetail(
                verbLabel = verbLabel.orEmpty(),
                argument = row.argument,
                effectLabel = effect,
            )
        } else null
        TimelineStep(
            step = step,
            title = title,
            resultLabel = stepResultLabel,
            failed = row.activityFailed || stepResultLabel?.startsWith("Error") == true,
            timingLabel = timingText,
            said = row.said,
            activities = row.activities.map(::formatActivity),
            detail = stepDetail,
            output = row.outputs.takeIf { it.isNotEmpty() }?.joinToString("\n\n")?.let(::clipOutput),
            changes = row.changes.distinct(),
            argumentLines = row.argumentLines.distinct(),
            mediaIds = row.mediaIds.distinct(),
            observed = row.observedTexts.toList(),
        )
    }
}

private fun formatActivity(a: ActivityRow): String {
    val action = if (a.count > 1) "Viewed ${a.count} times" else a.label
    val effect = effectLabel(a.effect)
    return listOfNotNull(
        action,
        a.target?.takeIf(String::isNotBlank),
        effect.takeIf(String::isNotBlank),
    ).joinToString(" · ")
}

/** Copy of Shiina `ChatCopy.effectLabel` (English). */
private fun effectLabel(effect: String?): String = when (effect) {
    "changed", "done", "place_changed" -> "Worked"
    "small_change" -> "Changed a little"
    "unchanged", "no_effect" -> "No change"
    "completed" -> "Done"
    null, "" -> ""
    else -> declinedLabel(effect) ?: "Failed"
}

/** Copy of Shiina `ChatCopy.declinedLabel` (English); Shiina replaces Shiina's name with its own. */
private fun declinedLabel(code: String?): String? = when (code) {
    "quote_not_from_user", "content_not_from_user" -> "Not written: not your own words"
    "inference_not_requested" -> "Not written: this message did not ask Shiina to remember"
    "sensitive" -> "Not written: sensitive information"
    "edit_not_requested" -> "Not changed: you did not ask for it"
    else -> null
}

private const val SAID_MAX = 80

private fun clipSaid(s: String) = if (s.length <= SAID_MAX) s else s.takeWhole(SAID_MAX) + "…"

private val DETAIL_KEYS = listOf("command", "path", "url", "text", "package", "query", "key", "direction", "ref", "answer", "reason")

private fun detailOf(argsJson: String): String? {
    val o = parseObject(argsJson) ?: return null
    return DETAIL_KEYS.firstNotNullOfOrNull { k ->
        (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }?.let(::clipSaid)
}

private fun parseObject(s: String): JsonObject? = try {
    Json.parseToJsonElement(s) as? JsonObject
} catch (e: Exception) {
    null
}

// Results may be truncated into invalid JSON: recognised only by the top-level key spelling.
private val NOT_OK = Regex(""""ok"\s*:\s*false""")
private val NOT_COUNTED = Regex(""""counts_as_failure"\s*:\s*false""")
private val ERROR = Regex(""""error"\s*:\s*"([a-z_]+)"""")

/** Copy of Shiina's `resultLabel` (English). */
private fun resultText(json: String, changed: Boolean?): String = when {
    NOT_OK.containsMatchIn(json) -> {
        val code = ERROR.find(json)?.groupValues?.get(1)
        // Declined-by-rule results that say they do not count as failure are not errors.
        declinedLabel(code)?.takeIf { NOT_COUNTED.containsMatchIn(json) }
            ?: ERROR_LABELS[code]?.let { "Error: $it" }
            ?: "Error"
    }
    changed == true -> "Worked"
    changed == false -> "No change"
    else -> "Done"
}

private val ERROR_LABELS = mapOf(
    "ref_expired" to "Screen changed; needs a fresh look",
    "no_app_open" to "No app open yet",
    "invalid_arguments" to "Invalid arguments",
    "operation_failed" to "Action failed",
    "unknown_tool" to "No such tool",
    "protected_content" to "Screen is protected and can’t be seen",
    "confirmation_required" to "Needs your OK first",
    "confirmation_mismatch" to "Doesn’t match what you approved",
    "confirmation_declined" to "You didn’t approve",
    "action_not_applied" to "Text didn’t go in",
    "verification_failed" to "Check failed",
    "parallel_tool_call_skipped" to "Only one action at a time",
    "screenshot_unavailable" to "Couldn’t take a screenshot",
    "display_capture_unavailable" to "Couldn’t take a screenshot",
    "vision_unavailable" to "Couldn’t read the image",
    "payment_requires_takeover" to "Payment is up to you",
    "finish_missing_evidence" to "Result has no evidence",
    "double_click_unsupported" to "Double-tap not supported",
    "app_blocked" to "App is disabled",
    "app_access_unverified" to "Couldn’t identify the app",
    "app_access_protected" to "Protected app can’t be automated",
)
