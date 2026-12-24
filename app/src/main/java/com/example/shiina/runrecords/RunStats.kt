package com.example.shiina.runrecords

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.core.run.record.RunMetrics
import com.example.shiina.core.run.record.RunMetricsStore
import com.example.shiina.core.run.record.RunStats as CoreRunStats
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.RadioRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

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
 * Checklist #88 followup — one statistics umbrella for the Run records list:
 * the records.json counts ([RunStatsSection]) followed by the metrics
 * aggregate ([RunMetricsSection]) in the same scroll. Both stores are read
 * exactly as before (records synchronously from the caller-loaded list,
 * metrics off IO via [RunMetricsSection]); only the duplicate standalone
 * "Run statistics (metrics)" umbrella title is gone — the metrics block now
 * reads as the "(metrics)" subsection of this one section. Empty-state copy
 * for each store is unchanged.
 */
@Composable
fun RunStatisticsSection(stats: RunStats) {
    RunStatsSection(stats)
    RunMetricsSection()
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

// ---------------------------------------------------------- metrics aggregate

/** Ranges offered by the aggregate (Shiina RunStatsScreen parity): recent N, or null = all stored. */
val RUN_METRICS_RANGES: List<Pair<String, Int?>> = listOf(
    "Last 10 runs" to 10,
    "Last 30 runs" to 30,
    "Last 100 runs" to 100,
    "All stored runs" to null,
)

/** One aggregate row (label to value) for the metrics section; pure. */
fun runMetricsStatRows(stats: CoreRunStats): List<Pair<String, String>> = listOf(
    "Counted runs" to stats.runs.toString(),
    "Success rate" to "${(stats.successRate * 100).roundToInt()}% (${stats.succeeded}/${stats.runs})",
    "Median total time" to formatRunDuration(stats.medianTotalMs),
    "Median first feedback" to (stats.medianFirstFeedbackMs?.let(::formatRunDuration) ?: "—"),
    "Avg model round trips" to String.format(Locale.US, "%.1f", stats.avgModelCalls),
    "Avg tokens per run" to String.format(Locale.US, "%,d", stats.avgTokens.roundToLong()),
)

/** Time-split rows: each part's share of summed total time. Pure. */
fun runMetricsSplitRows(stats: CoreRunStats): List<Pair<String, String>> = listOf(
    "Model" to percentOf(stats.modelMs, stats.totalMs),
    "Observe" to percentOf(stats.observeMs, stats.totalMs),
    "Act" to percentOf(stats.actMs, stats.totalMs),
    "Other" to percentOf(stats.otherMs, stats.totalMs),
)

private fun percentOf(part: Long, total: Long): String =
    if (total <= 0) "0%" else "${(part.toDouble() / total * 100).roundToInt()}%"

/**
 * P238 metrics aggregate (Shiina `RunStatsScreen` parity): reads the core
 * metrics store (`files/run-metrics.jsonl`, one row per finished run —
 * written by [RunEventsStore.persist]) off the main thread, offers the
 * same last-10/30/100/all ranges, aggregates with core
 * [CoreRunStats.of] (success rate, median total/first-feedback, average
 * round trips/tokens, time split), and exports the picked rows as JSON
 * (copy, or share via chooser). Empty store = honest empty state; the
 * records.json section above stays the source for the run list itself.
 */
@Composable
fun RunMetricsSection() {
    val context = LocalContext.current
    var rangeIndex by remember { mutableIntStateOf(1) }
    val all by produceState<List<RunMetrics>?>(null, context) {
        value = withContext(Dispatchers.IO) { RunEventsStore.metricsStore(context).all() }
    }
    val picked = remember(all, rangeIndex) {
        all?.let { list -> RUN_METRICS_RANGES[rangeIndex].second?.let { list.takeLast(it) } ?: list }
    }
    val stats = picked?.takeIf { it.isNotEmpty() }?.let(CoreRunStats::of)

    GroupLabel("(metrics)")
    GroupCard {
        RUN_METRICS_RANGES.forEachIndexed { index, (label, _) ->
            RadioRow(label, null, selected = rangeIndex == index, plain = true, first = index == 0) { rangeIndex = index }
        }
    }
    val loaded = all
    when {
        loaded == null -> GroupCard {
            ListRow("Reading run metrics…", first = true, chevron = false)
        }
        stats == null -> GroupCard {
            ListRow(
                "No run metrics yet",
                subtitle = "Finished runs record one metrics row each (run-metrics.jsonl) when run recording is on. Nothing is counted here live.",
                first = true, chevron = false,
            )
        }
        else -> {
            GroupCard {
                runMetricsStatRows(stats).forEachIndexed { index, (label, value) ->
                    ListRow(label, first = index == 0, chevron = false, value = value)
                }
            }
            GroupLabel("Where the time went")
            GroupCard {
                runMetricsSplitRows(stats).forEachIndexed { index, (label, value) ->
                    ListRow(label, first = index == 0, chevron = false, value = value)
                }
            }
            val rows = picked.orEmpty()
            GroupLabel("Export metrics")
            GroupCard {
                ListRow(
                    "Copy metrics JSON",
                    subtitle = "${rows.size} run(s) in the picked range, from run-metrics.jsonl. Kept rows: ${RunMetricsStore.DEFAULT_KEEP}.",
                    first = true, chevron = true,
                ) { copyToClipboard(context, "Run metrics", RunMetricsStore.export(rows)) }
                ListRow(
                    "Share metrics JSON",
                    subtitle = "Opens the system share sheet with the same JSON as above.",
                    chevron = true,
                ) {
                    runCatching {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, RunMetricsStore.export(rows))
                        context.startActivity(Intent.createChooser(send, "Run metrics"))
                    }
                }
            }
        }
    }
}
