package com.example.shiina.runrecords

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunMetrics
import com.example.shiina.core.run.record.RunMetricsStore
import com.example.shiina.core.run.record.RunSummary
import com.example.shiina.core.workspace.AtomicFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/**
 * P238 — persisted per-run files, the writer half of the layout Shiina's
 * `record/RunStore.kt` writes (adapted, not copied wholesale):
 *
 * ```
 * filesDir/runs/
 *   records.json                 (RunRecordStore — summaries for the list)
 *   <runId>/run.json             (RunSummary folded from the run's events)
 *   <runId>/events.jsonl         (one RunEvent.encode line per event)
 *   <runId>/screens/%04d.jpg     (saved frames, JPEG ≤720px wide)
 * filesDir/run-metrics.jsonl     (core RunMetricsStore — one RunMetrics/run)
 * filesDir/traces/<runId>/       (core TraceStore — spans; see OtlpExport)
 * ```
 *
 * Differences from Shiina, deliberate: run ids are Shiina's `shiina-<uuid>`
 * (the same ids `RunRecordStore.recordRun` and the trace store use, so all
 * three stores join on one id), writes happen once at run terminal from
 * ChatLoopRunner's accumulated events instead of on a writer thread (the
 * runner already collects every event in memory), and pruning keeps the
 * newest [MAX_RUN_DIRS] run directories to match
 * [RunRecordStore.MAX_RECORDS] instead of Shiina's keep-days/byte quota
 * (trace archives keep their own core TraceDisk quota).
 *
 * Everything here is best-effort by contract: [persist] never throws into
 * the run (each file write is guarded), mirroring Shiina's "disk errors only
 * log, never affect the task". Reads return empty/null for missing,
 * corrupt, or unsafe (`../`) ids — the id shape is core TraceDisk's
 * (`[a-zA-Z0-9_-]{1,80}`, see [OtlpExport.TRACE_ID]) so a stored id can
 * never escape the runs directory. Screenshot bytes arriving via
 * `RunSink.media` are re-encoded to JPEG here (Shiina's 720px/q70 rule);
 * if decoding fails the raw PNG bytes are stored under the same `.jpg`
 * name — `BitmapFactory` sniffs content, so playback decodes either.
 */
object RunEventsStore {

    const val RUN_JSON = "run.json"
    const val EVENTS_FILE = RunPlaybackStore.EVENTS_FILE
    const val SCREENS_DIR = "screens"

    /** Newest run directories kept on disk; matches [RunRecordStore.MAX_RECORDS]. */
    const val MAX_RUN_DIRS = 200

    /** The single [RunMetricsStore] this module hands out (see [metricsStore]); never constructed per page or per run. */
    @Volatile
    private var sharedMetricsStore: RunMetricsStore? = null

    // ------------------------------------------------------------ paths

    fun runsDir(context: Context): File =
        File(context.applicationContext.filesDir, RunRecordStore.DIR_NAME).apply { mkdirs() }

    /** `runs/<runId>/`, or null for an id core TraceDisk would reject. */
    fun runDir(context: Context, runId: String): File? =
        if (!OtlpExport.TRACE_ID.matches(runId)) null else File(runsDir(context), runId)

    fun eventsFile(context: Context, runId: String): File? =
        runDir(context, runId)?.let { File(it, EVENTS_FILE) }

    fun summaryFile(context: Context, runId: String): File? =
        runDir(context, runId)?.let { File(it, RUN_JSON) }

    /** `runs/<runId>/screens/%04d.jpg` when that frame was saved, else null. */
    fun screenFile(context: Context, runId: String, mediaId: Int): File? {
        val f = runDir(context, runId)?.let { File(it, screenPath(mediaId)) } ?: return null
        return f.takeIf { it.isFile }
    }

    /** True when at least one frame file exists under `runs/<runId>/screens/`. */
    fun hasFrames(context: Context, runId: String): Boolean {
        val dir = runDir(context, runId)?.let { File(it, SCREENS_DIR) } ?: return false
        return dir.listFiles()?.any { it.isFile } == true
    }

    /** Shiina's frame path shape (`screens/%04d.jpg`). Pure. */
    fun screenPath(mediaId: Int): String = "$SCREENS_DIR/%04d.jpg".format(Locale.US, mediaId)

    // --------------------------------------------------------- pure logic

    /** One `RunEvent.encode` line per event, trailing newline per line. Pure. */
    fun encodeEvents(events: List<RunEvent>): String = buildString {
        events.forEach { append(RunEvent.encode(it)); append('\n') }
    }

    /**
     * Folds [events] into the stored summary: the fallback fields (goal
     * already redacted by the caller, model, start, terminal outcome) seed
     * the summary, then every event applies [RunSummary.with] exactly as
     * Shiina's writer thread does — so a `TaskEnded` in the stream wins over
     * the fallback outcome, and token/step counters come only from events.
     * Pure.
     */
    fun foldSummary(
        runId: String,
        goal: String,
        model: String,
        startedAtMs: Long,
        outcome: String? = null,
        events: List<RunEvent>,
    ): RunSummary {
        var summary = RunSummary(
            id = runId,
            goal = goal,
            model = model,
            startedAtMs = startedAtMs,
            endedAtMs = events.lastOrNull()?.atMs,
            outcome = outcome,
        )
        events.forEach { summary = summary.with(it) }
        return summary
    }

    /**
     * Run-directory names (oldest first) to delete so at most [keep] newest
     * remain; [currentRunId] is never evicted. Pure.
     */
    fun evictableRunDirs(namesOldestFirst: List<String>, keep: Int, currentRunId: String): List<String> {
        val kept = namesOldestFirst.takeLast(keep.coerceAtLeast(0)).toSet() + currentRunId
        return namesOldestFirst.filter { it !in kept }
    }

    // -------------------------------------------------------------- write

    /**
     * Persists one finished run: `events.jsonl`, `run.json`, saved frames
     * (re-encoded JPEG), and one `RunMetrics` row in `run-metrics.jsonl`
     * (only when the events carry a `TaskStarted` — `RunMetrics.of` is
     * null without one, so prep-only runs record no metrics row).
     * [goal] is redacted here before it can reach `run.json`; event
     * payloads were already redacted/clipped by the core sink pipeline.
     * Never throws; call on an IO thread (ChatLoopRunner's run scope).
     */
    fun persist(
        context: Context,
        runId: String,
        events: List<RunEvent>,
        frames: Map<Int, ByteArray> = emptyMap(),
        goal: String = "",
        model: String = "",
        startedAtMs: Long = 0L,
        outcome: String? = null,
    ) {
        if (!OtlpExport.TRACE_ID.matches(runId)) return
        val appContext = context.applicationContext
        val dir = File(runsDir(appContext), runId).apply { mkdirs() }
        runCatching {
            AtomicFiles.write(File(dir, EVENTS_FILE), encodeEvents(events), durable = false)
        }
        val effectiveGoal = goal.ifBlank {
            events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty()
        }
        val summary = foldSummary(
            runId = runId,
            goal = Redactor.text(effectiveGoal),
            model = model,
            startedAtMs = startedAtMs,
            outcome = outcome,
            events = events,
        )
        runCatching {
            val text = RunEvent.json.encodeToString(RunSummary.serializer(), summary)
            AtomicFiles.write(File(dir, RUN_JSON), text, durable = false)
        }
        frames.forEach { (mediaId, png) ->
            runCatching {
                val file = File(dir, screenPath(mediaId))
                file.parentFile?.mkdirs()
                AtomicFiles.write(file, toJpeg(png) ?: png, durable = false)
            }
        }
        runCatching {
            RunMetrics.of(events, runId)?.let { metricsStore(appContext).append(it) }
        }
        prune(appContext, runId)
    }

    /** Deletes oldest `runs/<id>/` directories past [MAX_RUN_DIRS] (never [currentRunId]). */
    private fun prune(context: Context, currentRunId: String) {
        runCatching {
            val root = runsDir(context)
            val dirs = root.listFiles().orEmpty()
                .filter { it.isDirectory && OtlpExport.TRACE_ID.matches(it.name) }
                .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            evictableRunDirs(dirs.map { it.name }, MAX_RUN_DIRS, currentRunId)
                .forEach { runCatching { File(root, it).deleteRecursively() } }
        }
    }

    // --------------------------------------------------------------- read

    /** Decoded per-step events for [runId] (either known events.jsonl location), newest rules in [RunPlaybackStore]. */
    fun loadEvents(context: Context, runId: String): List<RunEvent> {
        val file = RunPlaybackStore.eventsFile(context, runId) ?: return emptyList()
        return runCatching { RunPlaybackStore.parseEvents(file.readText()) }.getOrDefault(emptyList())
    }

    /** The stored `run.json` summary for [runId], or null when absent/corrupt/unsafe. */
    fun loadSummary(context: Context, runId: String): RunSummary? {
        val file = summaryFile(context, runId) ?: return null
        if (!file.isFile) return null
        return runCatching {
            RunEvent.json.decodeFromString(RunSummary.serializer(), file.readText())
        }.getOrNull()
    }

    /**
     * The one metrics store for the whole process (`filesDir/run-metrics.jsonl`, core-owned format).
     * M35: the instance is owned by the app root ([ShiinaApplication.runMetricsStore]); this
     * accessor only delegates to it, so a page reading while a run finishes and the run's own
     * append serialize on the same instance lock instead of interleaving mid-file. A context
     * whose application is not [ShiinaApplication] (tests, tools) falls back to a module-held
     * instance over the same file rather than constructing per call.
     */
    fun metricsStore(context: Context): RunMetricsStore {
        (context.applicationContext as? com.example.shiina.ShiinaApplication)
            ?.let { return it.runMetricsStore }
        return sharedMetricsStore ?: synchronized(this) {
            sharedMetricsStore ?: RunMetricsStore(
                File(context.applicationContext.filesDir, RunMetricsStore.FILE_NAME),
            ).also { sharedMetricsStore = it }
        }
    }

    // ------------------------------------------------------------ framing

    /** Downscales to width ≤720 and JPEG-encodes (quality 70); null when [png] does not decode. */
    private fun toJpeg(png: ByteArray): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_FRAME_WIDTH) sample *= 2
        val src = BitmapFactory.decodeByteArray(png, 0, png.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scaled = if (src.width <= MAX_FRAME_WIDTH) src
        else Bitmap.createScaledBitmap(src, MAX_FRAME_WIDTH, (src.height.toLong() * MAX_FRAME_WIDTH / src.width).toInt().coerceAtLeast(1), true)
        try {
            ByteArrayOutputStream().use { out ->
                out.also { scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                out.toByteArray()
            }
        } finally {
            if (scaled !== src) scaled.recycle()
            src.recycle()
        }
    }.getOrNull()

    private const val MAX_FRAME_WIDTH = 720
    private const val JPEG_QUALITY = 70
}
