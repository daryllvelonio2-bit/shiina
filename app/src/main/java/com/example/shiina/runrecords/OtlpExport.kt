package com.example.shiina.runrecords

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * P238 — OTLP export: WIRED (2026-12-16), both former blockers closed.
 *
 * What exists in `:core` (verified by read):
 * - `core/run/trace/TraceStore.archive(id)` + `TraceArchive.save(output,
 *   includeBody)` — serializes spans to a full `ExportTraceServiceRequest`
 *   protobuf byte stream. This is the exact byte producer Shiina's
 *   `OtlpSender` POSTs as `application/x-protobuf`; no app-side wrapping
 *   is needed or done.
 * - `core/run/trace/RunTrace` — the RunSink that writes those spans.
 *
 * Producer (wired 2026-12-16): ChatLoopRunner starts core `TraceStore`
 * at [traceDirectory] per run (gated on DevOptions.recordRunHistory,
 * default on) with the run id (`RunHandle.id == spec.id`, accepted by
 * core TraceDisk's `[a-zA-Z0-9_-]{1,80}` rule), passes the `RunTrace`
 * into AgentLoop, and finishes it in a finally block. Archives therefore
 * exist at `traces/<runId>/root.pb` for recorded runs.
 *
 * The two pieces this object used to list as BLOCKED are now wired:
 * 1. PROTOBUF TYPES: `:app` depends on `libs.protobuf.lite` (Shiina's exact
 *    app dep; catalog entries already existed for `:core`, reused
 *    verbatim, plus `libs.otel.proto` as the schema artifact) so
 *    [OtlpSender] can name `ExportTraceServiceResponse` — the generated
 *    lite classes themselves ship in `:core`.
 * 2. ENDPOINT/HEADER SETTINGS: `DevOptions.tracesEndpoint` /
 *    `tracesHeaderName` / `tracesHeaderValue` in
 *    `diag/dev-options.json`, edited on the Developer options screen and
 *    validated by Shiina's rules (https-or-local endpoint, reserved-header
 *    rejection) in [OtlpSender]. Blank endpoint = not-configured, nothing
 *    is sent.
 *
 * Sender: [OtlpSender.send] POSTs with `includeBody = false` (Shiina's
 * hardcoded default — no prompt/response bodies leave the device) via
 * `NetProxy.shared.client(...)` and reports only parsed receipts.
 *
 * [BLOCKED_REASONS] is therefore empty today; [blockedReason]/
 * [blockedLabel] are kept working for consumers (they report the wired
 * state instead of missing pieces). Still honest limits, none of them
 * OTLP blockers: playback reads the trace archives written here
 * (RunPlaybackPage, via RunPlaybackStore) plus `runs/<id>/events.jsonl`
 * and saved frames under `runs/<id>/screens/` (both written at terminal
 * by RunEventsStore), and the
 * custom header value is persisted sealed in dev-options.json (P236:
 * `tracesHeaderValueSealed` via SecretEnvelope; Shiina keeps its value
 * dialog-only — see DevOptionsStore).
 */
object OtlpExport {

    /**
     * Exact missing pieces, in dependency order. Empty: dependency (1) and
     * endpoint settings (2) above are wired. Shown verbatim by any
     * consumer while non-empty.
     */
    val BLOCKED_REASONS: List<String> = emptyList()

    /** Joined blocked reasons, or "" when export is wired (no missing pieces). */
    fun blockedReason(): String = BLOCKED_REASONS.joinToString(" ")

    /**
     * True only when a trace archive root actually exists on disk for
     * [runId] — the same `root.pb` check core `TraceStore.archive(id)`
     * makes (`TraceArchive.root.isFile`), so this agrees with the sender.
     */
    fun traceArchiveExists(context: Context, runId: String): Boolean {
        if (!TRACE_ID.matches(runId)) return false
        val root = File(File(context.applicationContext.filesDir, TRACE_DIR), runId)
        return File(root, "root.pb").isFile
    }

    /**
     * The directory handed to `TraceStore(...)`. Mirrors core TraceDisk
     * layout (one subdir per run id, `root.pb` inside); the producer in
     * ChatLoopRunner creates archives here per recorded run.
     */
    fun traceDirectory(context: Context): File =
        File(context.applicationContext.filesDir, TRACE_DIR).apply { mkdirs() }

    val TRACE_DIR: String = "traces"

    /** Same run-id shape core TraceDisk enforces (`[a-zA-Z0-9_-]{1,80}`; Shiina run ids are `shiina-<uuid>`). */
    val TRACE_ID: Regex = Regex("""[a-zA-Z0-9_-]{1,80}""")

    /** Locale-stable state label: wired state today, blocked count only if a piece goes missing again. */
    fun blockedLabel(): String =
        if (BLOCKED_REASONS.isEmpty()) "OTLP export available"
        else String.format(Locale.US, "OTLP export blocked (%d missing pieces)", BLOCKED_REASONS.size)
}
