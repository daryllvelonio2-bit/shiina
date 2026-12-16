package com.example.shiina.runrecords

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.core.run.record.PlaybackMark
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.trace.TraceRow
import com.example.shiina.core.run.trace.TraceStore
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P238 run playback — one recorded screen action from a persisted
 * `RunEvent.TaskPlayback` (core `run/record/RunEvent.kt`): the executed tool,
 * whether it succeeded, the before/after screenshot media ids (pixels ride
 * in `runs/<id>/screens/` when the writer received them — see
 * [RunPlaybackPage]), and the tap/swipe [mark] in the tool's 0–999
 * coordinate space when one was recorded.
 */
data class PlaybackStep(
    val atMs: Long,
    val step: Int,
    val tool: String,
    val callId: String,
    val beforeId: Int?,
    val afterId: Int?,
    val mark: PlaybackMark?,
    val succeeded: Boolean,
)

/**
 * Everything readable from disk for one run in playback: the persisted trace
 * spans (`traces/<id>/root.pb` + `spans/ *.pb`, written by core TraceStore via
 * ChatLoopRunner), the decoded per-step events when an `events.jsonl` exists
 * for the run, and the [PlaybackStep]s / screenshot media ids derived from
 * those events. Empty fields mean the corresponding file does not exist (or
 * held nothing readable) — never invented rows.
 */
data class RunPlaybackData(
    val traceRows: List<TraceRow>,
    val events: List<RunEvent>,
    val playbacks: List<PlaybackStep>,
    val mediaIds: List<Int>,
    /** True when an `events.jsonl` file exists for the run (even if it decoded to no events). */
    val eventsFilePresent: Boolean,
    /**
     * Saved frames decoded from `runs/<id>/screens/%04d.jpg` (subsampled for
     * display), keyed by media id. Empty when the run saved no frames —
     * the page then shows ids/marks only and says so.
     */
    val frames: Map<Int, Bitmap> = emptyMap(),
) {
    val hasTimeline: Boolean get() = traceRows.isNotEmpty() || events.isNotEmpty()
}

/**
 * P238 persisted playback reader. Two on-disk sources, both read-only:
 *
 * 1. Trace spans at `traces/<runId>/` — the layout core TraceDisk/TraceArchive
 *    writes and ChatLoopRunner's trace producer fills per recorded run
 *    (`root.pb` + `spans/<id>.pb`). [load] reads them back through a read-side
 *    core [TraceStore] (`archive(runId).rows()`), the same seam [OtlpSender]
 *    uses. Available today for every run recorded with trace capture on.
 * 2. Per-step events at `runs/<runId>/events.jsonl` (one core
 *    `RunEvent.encode` JSON per line; the `files/runs/<id>/` layout core
 *    `RunRecordExport` names), falling back to `traces/<runId>/events.jsonl`
 *    next to the spans. Written at run terminal by [RunEventsStore.persist]
 *    from ChatLoopRunner (gated on DevOptions.recordRunHistory, like the
 *    record/trace writes); a run recorded before that writer existed, or
 *    with recording off, legitimately has no file and the page says so.
 *
 * Screenshot frames are persisted beside the events: ChatLoopRunner's
 * `RunSink.media` keeps this run's frames and [RunEventsStore.persist]
 * re-encodes them to `runs/<runId>/screens/%04d.jpg` (≤720px JPEG), which
 * [load] decodes (subsampled) into [RunPlaybackData.frames] for the page.
 * A frame the writer never received shows as its id only, never a guess.
 */
object RunPlaybackStore {

    const val EVENTS_FILE = "events.jsonl"

    /**
     * The persisted `events.jsonl` for [runId], or null when neither known
     * location holds one. Run ids are validated with core TraceDisk's shape
     * ([OtlpExport.TRACE_ID]) before any path is built, so a stored id can
     * never escape the runs/traces directories.
     */
    fun eventsFile(context: Context, runId: String): File? {
        if (!OtlpExport.TRACE_ID.matches(runId)) return null
        val filesDir = context.applicationContext.filesDir
        val candidates = listOf(
            File(File(filesDir, RunRecordStore.DIR_NAME), "$runId/$EVENTS_FILE"),
            File(File(filesDir, OtlpExport.TRACE_DIR), "$runId/$EVENTS_FILE"),
        )
        return candidates.firstOrNull { it.isFile }
    }

    /** True when any persisted timeline exists for [runId] (trace archive or events file). Cheap file checks only. */
    fun hasPersistedTimeline(context: Context, runId: String): Boolean =
        OtlpExport.traceArchiveExists(context, runId) || eventsFile(context, runId) != null

    /** Pure parse of an `events.jsonl` body: blank and unreadable lines are skipped, never fatal. */
    fun parseEvents(text: String): List<RunEvent> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { line -> runCatching { RunEvent.decode(line) }.getOrNull() }
        .toList()

    /** Pure derivation: the recorded screen actions of [events], in step order. */
    fun playbackSteps(events: List<RunEvent>): List<PlaybackStep> =
        events.filterIsInstance<RunEvent.TaskPlayback>()
            .sortedWith(compareBy(RunEvent.TaskPlayback::step, RunEvent.TaskPlayback::atMs))
            .map { e ->
                PlaybackStep(
                    atMs = e.atMs,
                    step = e.step,
                    tool = e.tool,
                    callId = e.callId,
                    beforeId = e.beforeId,
                    afterId = e.afterId,
                    mark = e.mark,
                    succeeded = e.succeeded,
                )
            }

    /** Pure derivation: distinct screenshot media ids recorded by [events], in first-seen order. */
    fun mediaIdsOf(events: List<RunEvent>): List<Int> =
        events.filterIsInstance<RunEvent.Media>().map { it.mediaId }.distinct()

    /**
     * Loads the persisted playback data for [runId]. File I/O and span
     * parsing — call off the main thread (the page does, via `produceState`).
     * A missing/corrupt trace archive or events file yields empty fields,
     * with [RunPlaybackData.eventsFilePresent] recording which case applied.
     */
    fun load(context: Context, runId: String): RunPlaybackData {
        val appContext = context.applicationContext
        val eventsPath = eventsFile(appContext, runId)
        val events = eventsPath?.let { file ->
            runCatching { parseEvents(file.readText()) }.getOrDefault(emptyList())
        }.orEmpty()
        val rows = runCatching {
            TraceStore(OtlpExport.traceDirectory(appContext)).archive(runId)?.rows()
        }.getOrNull().orEmpty()
        val steps = playbackSteps(events)
        val frameIds = (mediaIdsOf(events) +
            steps.flatMap { listOfNotNull(it.beforeId, it.afterId) }).distinct()
        val frames = frameIds.mapNotNull { mediaId ->
            RunEventsStore.screenFile(appContext, runId, mediaId)
                ?.let { file -> decodeFrame(file)?.let { mediaId to it } }
        }.toMap()
        return RunPlaybackData(
            traceRows = rows,
            events = events,
            playbacks = steps,
            mediaIds = mediaIdsOf(events),
            eventsFilePresent = eventsPath != null,
            frames = frames,
        )
    }

    /** Decodes a saved frame subsampled to ≤[FRAME_MAX_WIDTH]px wide; null when unreadable. Size-only bounds pass first. */
    private fun decodeFrame(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= FRAME_MAX_WIDTH) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    private const val FRAME_MAX_WIDTH = 480
}

/** Copy for one recorded [PlaybackStep.mark]: kind and 0–999 coords exactly as stored. */
internal fun playbackMarkLabel(mark: PlaybackMark?): String {
    if (mark == null) return "No recorded tap/swipe mark"
    val approx = if (mark.approximate) " · approximate" else ""
    return when (mark.kind) {
        "tap" -> "Tap mark (${mark.x}, ${mark.y})$approx"
        "swipe" -> "Swipe mark (${mark.x}, ${mark.y}) → (${mark.endX}, ${mark.endY})$approx"
        else -> "${mark.kind} mark (${mark.x}, ${mark.y})$approx"
    }
}

/**
 * P238 run playback page: steps through the run's persisted trace timeline
 * (one row per span: chat model calls and tool executions, in stored order)
 * and lists the recorded screen actions from `events.jsonl` when that file
 * exists. Previous/Next and tapping any timeline row move the step cursor;
 * the detail card shows exactly the stored span fields (step, attempt,
 * status, duration, token counts, tool call id, context change). Request/
 * response bodies are not rendered here.
 *
 * When neither source exists for the run, the page names the exact missing
 * files instead of showing an empty player. Recorded actions show their
 * saved frame thumbnail (after-frame, else before-frame) when
 * `runs/<id>/screens/` holds it, and their recorded marks/ids otherwise.
 */
@Composable
fun RunPlaybackPage(record: RunRecord, onBack: () -> Unit) {
    val context = LocalContext.current
    val data by produceState<RunPlaybackData?>(null, record.id) {
        value = withContext(Dispatchers.IO) { RunPlaybackStore.load(context, record.id) }
    }
    var selected by remember(record.id) { mutableStateOf(0) }

    PlainPage(title = "Run playback", onBack = onBack) {
        val loaded = data
        when {
            loaded == null -> {
                GroupLabel("Playback")
                GroupCard {
                    ListRow("Reading stored timeline…", first = true, chevron = false)
                }
            }
            !loaded.hasTimeline -> {
                GroupLabel("Playback")
                GroupCard {
                    ListRow(
                        title = "No stored timeline",
                        subtitle = if (loaded.eventsFilePresent) {
                            "events.jsonl for this run held no readable events, and no trace archive " +
                                "(traces/${record.id}/root.pb) exists for it either."
                        } else {
                            "Neither traces/${record.id}/root.pb nor runs/${record.id}/events.jsonl exists " +
                                "for this run (recorded before per-run files were written, with run " +
                                "recording off, or since pruned), so there is nothing to play back."
                        },
                        first = true, chevron = false,
                    )
                }
            }
            else -> {
                val rows = loaded.traceRows
                if (rows.isNotEmpty()) {
                    val sel = selected.coerceIn(0, rows.lastIndex)
                    val row = rows[sel]
                    GroupLabel("Trace timeline (${rows.size})")
                    GroupCard {
                        ListRow(
                            title = row.name,
                            subtitle = listOfNotNull(
                                row.step?.let { "Step $it" },
                                row.attempt?.let { "attempt $it" },
                                "status ${row.status}",
                            ).joinToString(" · "),
                            first = true, chevron = false,
                            value = formatRunDuration(row.durationMs),
                        )
                        ListRow(
                            "Tokens",
                            subtitle = listOfNotNull(
                                row.input?.let { "input $it" },
                                row.cached?.let { "cached $it" },
                                row.output?.let { "output $it" },
                            ).joinToString(" · ").ifBlank { "Not stored for this span" },
                            chevron = false,
                            value = row.uncached?.let { "uncached $it" },
                        )
                        ListRow(
                            "Tool call",
                            subtitle = row.toolCallId ?: "Not stored for this span",
                            chevron = false,
                        )
                        val contextChange = listOfNotNull(
                            row.difference?.let { "first changed: $it" },
                            row.contextChange?.let { "change: $it" },
                        ).joinToString(" · ")
                        if (contextChange.isNotBlank()) {
                            ListRow("Context", subtitle = contextChange, chevron = false)
                        }
                        ListRow(
                            "Request captured",
                            subtitle = "Request/response bodies stay in the trace archive and are not shown here.",
                            chevron = false,
                            value = if (row.captured) "Yes" else "No",
                        )
                        ListRow(
                            "Previous step",
                            first = false, chevron = false,
                            enabled = sel > 0,
                            value = "${sel + 1} of ${rows.size}",
                            onClick = if (sel > 0) ({ selected = sel - 1 }) else null,
                        )
                        ListRow(
                            "Next step",
                            chevron = false,
                            enabled = sel < rows.lastIndex,
                            onClick = if (sel < rows.lastIndex) ({ selected = sel + 1 }) else null,
                        )
                    }
                    GroupCard {
                        rows.forEachIndexed { index, span ->
                            ListRow(
                                title = span.name,
                                subtitle = listOfNotNull(
                                    span.step?.let { "Step $it" },
                                    "status ${span.status}",
                                    formatRunDuration(span.durationMs),
                                    if (index == sel) "showing" else null,
                                ).joinToString(" · "),
                                first = index == 0, chevron = false,
                                value = span.step?.toString(),
                                onClick = { selected = index },
                            )
                        }
                    }
                }

                if (loaded.events.isNotEmpty()) {
                    val goal = loaded.events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal
                    val ended = loaded.events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()
                    GroupLabel("Stored events (${loaded.events.size})")
                    GroupCard {
                        if (goal != null) {
                            ListRow("Goal", subtitle = goal, first = true, chevron = false)
                        }
                        ListRow(
                            "Outcome",
                            subtitle = ended?.let { "${it.outcome} · ${it.answerOrReason}" }
                                ?: "No end event stored",
                            first = goal == null, chevron = false,
                        )
                        if (loaded.mediaIds.isNotEmpty()) {
                            ListRow(
                                "Screenshots recorded",
                                subtitle = "${loaded.mediaIds.size} (ids ${loaded.mediaIds.joinToString(", ")}). " +
                                    if (loaded.frames.isEmpty()) {
                                        "No frame files were saved for this run, so only ids can be shown."
                                    } else {
                                        "${loaded.frames.size} frame file(s) saved under runs/${record.id}/screens/ and shown with their actions below."
                                    },
                                chevron = false,
                            )
                        }
                    }
                }

                if (loaded.playbacks.isNotEmpty()) {
                    GroupLabel("Recorded actions (${loaded.playbacks.size})")
                    GroupCard {
                        loaded.playbacks.forEachIndexed { index, step ->
                            val shots = listOfNotNull(
                                step.beforeId?.let { "before screenshot $it" },
                                step.afterId?.let { "after screenshot $it" },
                            ).joinToString(" · ").ifBlank { "no screenshot stored for this action" }
                            val detail = "${playbackMarkLabel(step.mark)} · " +
                                (if (step.succeeded) "succeeded" else "failed") + " · $shots"
                            val frameId = step.afterId ?: step.beforeId
                            val frame = frameId?.let { loaded.frames[it] }
                            if (frame != null) {
                                // Saved frame thumbnail (after-frame preferred):
                                // decoded from runs/<id>/screens/, never invented.
                                val c = LocalShiinaColors.current
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Image(
                                        bitmap = frame.asImageBitmap(),
                                        contentDescription = "Step ${step.step} screenshot $frameId",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(46.dp, 72.dp).clip(RoundedCornerShape(8.dp)),
                                    )
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text("Step ${step.step} · ${step.tool}", style = ShiinaType.Body, color = c.ink)
                                        Text(detail, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 2.dp))
                                    }
                                }
                            } else {
                                ListRow(
                                    title = "Step ${step.step} · ${step.tool}",
                                    subtitle = detail,
                                    first = index == 0, chevron = false,
                                )
                            }
                        }
                    }
                } else if (loaded.events.isNotEmpty()) {
                    GroupCard {
                        ListRow(
                            "Recorded actions",
                            subtitle = "No task_playback actions are stored in this run's events; the timeline above is span-level only.",
                            first = true, chevron = false,
                        )
                    }
                }
            }
        }
        FooterNote(
            "Played back from what is actually on disk for this run: trace spans in " +
                "traces/${record.id}/, runs/${record.id}/events.jsonl decoded with core RunEvent, and " +
                "saved frames in runs/${record.id}/screens/ when present. Nothing is re-run and no frames are invented.",
        )
    }
}
