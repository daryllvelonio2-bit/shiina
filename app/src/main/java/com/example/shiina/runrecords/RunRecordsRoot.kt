package com.example.shiina.runrecords

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.diagnostics.DevOptionsStore
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * P238 run records — NEW runrecords root (mount contract: the host calls
 * `RunRecordsRoot(onBack = ...)` from its settings nav).
 *
 * Reads ONLY [RunRecordStore.load] (`filesDir/runs/records.json`, written by
 * the host via `RunRecordStore.recordRun` — ChatLoopRunner, gated on
 * DevOptions.recordRunHistory). List rows show the stored
 * status, stored duration (ended−started) and stored tool names; tapping a
 * row opens [RunRecordDetail] built from the same stored fields — no prompt,
 * answer, or step data exists in the store, so none is shown or implied.
 * Empty store = [RunStatsSection]'s honest empty state, never invented runs.
 * The list also carries the metrics aggregate ([RunMetricsSection]) nested
 * under the same "Run statistics" umbrella via [RunStatisticsSection].
 *
 * PLAYBACK (P238): the detail screen's Playback row opens [RunPlaybackPage]
 * whenever a persisted timeline exists for the run — trace spans at
 * `traces/<id>/` (written per recorded run by core TraceStore via
 * ChatLoopRunner), read back through [RunPlaybackStore], plus
 * `runs/<id>/events.jsonl` per-step events and `runs/<id>/screens/` frames
 * (both written at terminal by [RunEventsStore.persist]). A run recorded
 * before that writer existed names its exact missing files instead. The
 * live per-step view remains the chat RunDetailPage/RunTimelineModel over
 * in-memory RunEvents. The list page also carries [RunMetricsSection]
 * (core RunMetrics aggregates over run-metrics.jsonl).
 * (OTLP export below this paragraph is wired via [OtlpSender].)
 */
@Composable
fun RunRecordsRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    // Checklist #88: reload on resume so runs finished while this screen
    // (or its detail/playback sub-pages) was in the stack appear on return
    // instead of the stale first-composition snapshot.
    var tick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        val lifecycle = lifecycleOwner.lifecycle
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // IMP-015: records load off Main (file read); empty until the IO read lands.
    val records by produceState(initialValue = emptyList(), context, tick) {
        value = withContext(Dispatchers.IO) { RunRecordStore.load(context) }
    }
    val stats = remember(records) { computeRunStats(records) }
    var selected by remember { mutableStateOf<RunRecord?>(null) }
    var showPlayback by remember { mutableStateOf(false) }

    val detail = selected
    if (detail != null && showPlayback) {
        RunPlaybackPage(record = detail, onBack = { showPlayback = false })
        return
    }
    if (detail != null) {
        RunRecordDetail(
            record = detail,
            onBack = { selected = null },
            onOpenPlayback = { showPlayback = true },
        )
        return
    }

    PlainPage(title = "Run records", onBack = onBack) {
        // Checklist #88 followup: one statistics umbrella (records counts +
        // metrics aggregate) instead of two stacked "Run statistics" blocks.
        RunStatisticsSection(stats)

        Spacer(Modifier.height(8.dp))
        GroupLabel(
            if (records.isEmpty()) "Stored runs" else "Stored runs (${records.size})",
        )
        if (records.isEmpty()) {
            GroupCard {
                ListRow(
                    title = "No stored runs",
                    subtitle = "recordRun has not been called yet, so runs/records.json holds nothing. This screen never creates records.",
                    first = true, chevron = false,
                )
            }
        } else {
            GroupCard {
                records.forEachIndexed { index, record ->
                    ListRow(
                        title = statusLabel(record.status),
                        subtitle = runRecordSubtitle(record),
                        first = index == 0,
                        value = formatRunDuration(record.durationMs),
                        valueTone = statusTone(record.status),
                        chevron = true,
                    ) { selected = record }
                }
            }
            FooterNote("Newest first, from runs/records.json. Duration is ended − started from the stored timestamps.")
        }
    }
}

/**
 * P238 run detail: every field comes from the stored [RunRecord] — id,
 * conversation, started/ended times, status, duration, tools, model (or
 * "not stored"). Fields the store never held (prompt, answer, steps) are
 * absent by construction, not hidden.
 */
@Composable
fun RunRecordDetail(record: RunRecord, onBack: () -> Unit, onOpenPlayback: () -> Unit = {}) {
    PlainPage(title = "Run details", onBack = onBack) {
        GroupLabel("Stored record")
        GroupCard {
            ListRow(
                title = "Status",
                subtitle = "Status as stored: ${record.status}",
                first = true, chevron = false,
                value = statusLabel(record.status),
                valueTone = statusTone(record.status),
            )
            ListRow("Duration", subtitle = "ended − started, from stored timestamps", chevron = false, value = formatRunDuration(record.durationMs))
            ListRow("Started", subtitle = formatRunTime(record.startedAtMs), chevron = false)
            ListRow("Ended", subtitle = formatRunTime(record.endedAtMs), chevron = false)
            ListRow(
                "Model",
                subtitle = record.modelId ?: "Not stored — the host recorded no model for this run.",
                chevron = false,
            )
        }

        Spacer(Modifier.height(8.dp))
        GroupLabel("Tools (${record.toolNames.size})")
        if (record.toolNames.isEmpty()) {
            GroupCard {
                ListRow(
                    title = "No tools stored",
                    subtitle = "The host recorded no tool names for this run.",
                    first = true, chevron = false,
                )
            }
        } else {
            GroupCard {
                record.toolNames.forEachIndexed { index, tool ->
                    ListRow(tool, first = index == 0, chevron = false)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        GroupLabel("Identifiers")
        GroupCard {
            ListRow(
                title = "Run id",
                subtitle = record.id.ifBlank { "—" },
                first = true, chevron = false,
            )
            ListRow(
                "Conversation",
                subtitle = record.conversationId.ifBlank { "—" },
                chevron = false,
            )
        }
        FooterNote("Only fields stored in runs/records.json are shown here. Prompts and answers were never stored in that summary, so they are not shown; stored trace spans are reachable from Playback below.")
        Spacer(Modifier.height(8.dp))
        GroupLabel("Exports")
        GroupCard {
            // Real disk state for THIS record: ChatLoopRunner starts core
            // TraceStore per recorded run, so an archive under traces/<id>
            // exists only for runs recorded with trace capture on (checked
            // live). OTLP export itself is wired (OtlpSender); the blocked
            // row remains only if OtlpExport.BLOCKED_REASONS grows again.
            val context = LocalContext.current
            // IMP-015: trace/events/frames existence are file checks — off Main.
            val recordFiles by produceState(
                initialValue = Triple(false, false, false),
                record.id,
            ) {
                value = withContext(Dispatchers.IO) {
                    Triple(
                        OtlpExport.traceArchiveExists(context, record.id),
                        RunPlaybackStore.eventsFile(context, record.id) != null,
                        RunEventsStore.hasFrames(context, record.id),
                    )
                }
            }
            val tracePresent = recordFiles.first
            if (OtlpExport.BLOCKED_REASONS.isEmpty()) {
                val endpointConfigured by produceState(initialValue = false, record.id) {
                    value = withContext(Dispatchers.IO) {
                        DevOptionsStore.load(context).tracesEndpoint.isNotBlank()
                    }
                }
                var sending by remember(record.id) { mutableStateOf(false) }
                var receipt by remember(record.id) { mutableStateOf<OtlpReceipt?>(null) }
                var failure by remember(record.id) { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()
                val subtitle = buildString {
                    append(
                        when {
                            !tracePresent -> "No trace archive on disk for this run (traces/${record.id}/root.pb missing), so there is nothing to send."
                            !endpointConfigured -> "No traces endpoint configured in Developer options, so sending reports not configured and sends nothing."
                            else -> "POSTs this run's trace archive (spans only, no prompt/response bodies) to the configured traces endpoint."
                        },
                    )
                    receipt?.let { append("\n${otlpReceiptText(it)}") }
                    failure?.let { append("\nSend failed: $it") }
                }
                ListRow(
                    title = "Send traces (OTLP)",
                    subtitle = subtitle,
                    first = true, chevron = false,
                    value = if (sending) "Sending…" else "Send",
                    valueTone = if (sending) ValueTone.Warn else ValueTone.Plain,
                    onClick = if (tracePresent && !sending) {
                        {
                            sending = true
                            receipt = null
                            failure = null
                            scope.launch {
                                try {
                                    receipt = OtlpSender.send(context, record.id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    failure = e.message ?: e.javaClass.simpleName
                                } finally {
                                    sending = false
                                }
                            }
                        }
                    } else null,
                )
            } else {
                ListRow(
                    title = OtlpExport.blockedLabel(),
                    subtitle = if (tracePresent) {
                        "Trace archive present on disk for this run id (traces/${record.id}), but export is still blocked: " +
                            OtlpExport.blockedReason()
                    } else {
                        OtlpExport.blockedReason()
                    },
                    first = true, chevron = false,
                    value = "Blocked", valueTone = ValueTone.Warn,
                )
            }
            // P238 playback: openable exactly when a persisted timeline exists
            // for this run (trace spans and/or an events.jsonl); otherwise the
            // row names the exact missing files and never navigates.
            val eventsPresent = recordFiles.second
            val framesPresent = recordFiles.third
            val playable = tracePresent || eventsPresent
            ListRow(
                "Playback",
                subtitle = if (playable) {
                    "Step through this run's stored timeline" +
                        (if (eventsPresent) " and recorded actions (runs/${record.id}/events.jsonl)." else " (traces/${record.id}/ spans).") +
                        if (framesPresent) " Saved frames from runs/${record.id}/screens/ are shown with their actions." else ""
                } else {
                    "No stored timeline for this run: traces/${record.id}/root.pb and " +
                        "runs/${record.id}/events.jsonl are both missing, so there is nothing to play back. " +
                        "The live run view is in chat (Run details)."
                },
                chevron = playable,
                onClick = if (playable) onOpenPlayback else null,
            )
        }
    }
}

/** Honest receipt copy for [OtlpSender] results: exactly what the receiver answered, never an assumed success. */
private fun otlpReceiptText(receipt: OtlpReceipt): String = when (receipt) {
    OtlpReceipt.Accepted -> "Receiver accepted the traces."
    OtlpReceipt.AcceptedWithWarning -> "Receiver accepted the traces with a warning (partial success)."
    is OtlpReceipt.Rejected -> "Receiver rejected ${receipt.spans} span(s)."
    is OtlpReceipt.HttpError -> "Receiver returned HTTP ${receipt.code}."
    OtlpReceipt.NotConfigured -> "Not configured: no traces endpoint set in Developer options — nothing was sent."
}

/** List subtitle from stored fields only: tools + stored model, when present. */
private fun runRecordSubtitle(record: RunRecord): String {
    val tools = when {
        record.toolNames.isEmpty() -> "No tools stored"
        record.toolNames.size == 1 -> record.toolNames.first()
        else -> "${record.toolNames.size} tools: ${record.toolNames.joinToString(", ")}"
    }
    val model = record.modelId?.let { " · model $it" } ?: ""
    return "$tools$model · ${formatRunTime(record.startedAtMs)}"
}

private fun statusTone(status: String): ValueTone {
    // Statuses are stored as "failed" or "failed_<kind>" (e.g. "failed_model",
    // see ChatLoopRunner) — match the prefix so every failure kind is Bad.
    if (status.startsWith(RunRecordStatus.FAILED)) return ValueTone.Bad
    return when (status) {
        RunRecordStatus.SUCCEEDED -> ValueTone.Ok
        RunRecordStatus.CANCELLED -> ValueTone.Warn
        else -> ValueTone.Plain
    }
}

private fun formatRunTime(ms: Long): String {
    if (ms <= 0L) return "unknown time"
    return SimpleDateFormat("MMM d, yyyy HH:mm:ss", Locale.getDefault()).format(Date(ms))
}
