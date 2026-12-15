package com.example.shiina.runrecords

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P238 run records — NEW runrecords root (mount contract: the host calls
 * `RunRecordsRoot(onBack = ...)` from its settings nav).
 *
 * Reads ONLY [RunRecordStore.load] (`filesDir/runs/records.json`, written only
 * by the host via `RunRecordStore.recordRun`). List rows show the stored
 * status, stored duration (ended−started) and stored tool names; tapping a
 * row opens [RunRecordDetail] built from the same stored fields — no prompt,
 * answer, or step data exists in the store, so none is shown or implied.
 * Empty store = [RunStatsSection]'s honest empty state, never invented runs.
 */
@Composable
fun RunRecordsRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val records = remember(context) { RunRecordStore.load(context) }
    val stats = remember(records) { computeRunStats(records) }
    var selected by remember { mutableStateOf<RunRecord?>(null) }

    val detail = selected
    if (detail != null) {
        RunRecordDetail(record = detail, onBack = { selected = null })
        return
    }

    PlainPage(title = "Run records", onBack = onBack) {
        RunStatsSection(stats)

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
fun RunRecordDetail(record: RunRecord, onBack: () -> Unit) {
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
        FooterNote("Only fields stored in runs/records.json are shown. Prompts, answers, and steps were never stored, so they are not shown here.")
    }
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

private fun statusTone(status: String): ValueTone = when (status) {
    RunRecordStatus.SUCCEEDED -> ValueTone.Ok
    RunRecordStatus.FAILED -> ValueTone.Bad
    RunRecordStatus.CANCELLED -> ValueTone.Warn
    else -> ValueTone.Plain
}

private fun formatRunTime(ms: Long): String {
    if (ms <= 0L) return "unknown time"
    return SimpleDateFormat("MMM d, yyyy HH:mm:ss", Locale.getDefault()).format(Date(ms))
}
