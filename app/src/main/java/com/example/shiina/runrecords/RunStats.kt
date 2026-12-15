package com.example.shiina.runrecords

import androidx.compose.runtime.Composable
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow

/**
 * P238 aggregates, computed ONLY from stored [RunRecord]s passed in (which the
 * caller loads from [RunRecordStore]). No counting of live runs, no estimates:
 * an empty list yields the empty-state section and nothing else.
 */
data class RunStats(
    val total: Int,
    /** Status label -> count, in first-seen order of the input list. */
    val byStatus: Map<String, Int>,
    /** Mean of [RunRecord.durationMs] over every stored record; 0 when there are none. */
    val averageDurationMs: Long,
    /** Mean duration over succeeded records only; null when no succeeded record exists. */
    val averageSucceededDurationMs: Long?,
)

/** Pure aggregation over [records] (typically [RunRecordStore.load] output, newest first). */
fun computeRunStats(records: List<RunRecord>): RunStats {
    if (records.isEmpty()) return RunStats(total = 0, byStatus = emptyMap(), averageDurationMs = 0L, averageSucceededDurationMs = null)
    val byStatus = LinkedHashMap<String, Int>()
    for (r in records) byStatus[r.status] = (byStatus[r.status] ?: 0) + 1
    val succeeded = records.filter { it.status == RunRecordStatus.SUCCEEDED }
    return RunStats(
        total = records.size,
        byStatus = byStatus,
        averageDurationMs = records.sumOf { it.durationMs } / records.size,
        averageSucceededDurationMs = if (succeeded.isEmpty()) null else succeeded.sumOf { it.durationMs } / succeeded.size,
    )
}

/** "1.2 s" / "2 min 05 s" / "840 ms" — pure formatting of a stored duration. */
fun formatRunDuration(ms: Long): String {
    val total = ms.coerceAtLeast(0L)
    return when {
        total < 1_000L -> "$total ms"
        total < 60_000L -> "${total / 1_000}.${(total % 1_000) / 100} s"
        else -> {
            val minutes = total / 60_000L
            val seconds = (total % 60_000L) / 1_000L
            "$minutes min ${seconds.toString().padStart(2, '0')} s"
        }
    }
}

/**
 * P238 stats section: total, counts by status, average duration — every number
 * derived from the [stats] computed over the stored records. Empty store =
 * honest empty state ("No run records yet…"), never invented runs.
 */
@Composable
fun RunStatsSection(stats: RunStats) {
    GroupLabel("Run statistics")
    if (stats.total == 0) {
        GroupCard {
            ListRow(
                title = "No run records yet",
                subtitle = "Runs appear here after the host records them via RunRecordStore.recordRun (runs/records.json). Nothing is recorded on this screen.",
                first = true, chevron = false,
            )
        }
        return
    }
    GroupCard {
        ListRow(
            title = "Stored runs",
            subtitle = "Average duration ${formatRunDuration(stats.averageDurationMs)}" +
                (stats.averageSucceededDurationMs?.let { " · succeeded average ${formatRunDuration(it)}" } ?: ""),
            first = true, chevron = false,
            value = stats.total.toString(),
        )
        for ((status, count) in stats.byStatus) {
            ListRow(
                title = statusLabel(status),
                subtitle = "Status \"$status\" as stored",
                first = false, chevron = false,
                value = count.toString(),
            )
        }
    }
}

internal fun statusLabel(status: String): String = when (status) {
    RunRecordStatus.SUCCEEDED -> "Succeeded"
    RunRecordStatus.FAILED -> "Failed"
    RunRecordStatus.CANCELLED -> "Cancelled"
    else -> status.replaceFirstChar { it.titlecase() }
}
