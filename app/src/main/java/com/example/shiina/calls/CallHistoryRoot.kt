package com.example.shiina.calls

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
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
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Host transcript callback for call history (P170). The store holds only
 * real timing/number fields; a transcript appears here only when the host
 * supplies one through this callback (e.g. from its STT pipeline). Null —
 * the default host state — shows the honest "no transcript source" line;
 * this screen never invents words a caller said.
 */
fun interface CallTranscriptProvider {
    fun transcriptFor(record: CallSummaryRecord): String?
}

/** Real duration text for a record, e.g. "2m 05s" (P170). Zero = "not connected / 0s". */
fun formatCallDuration(durationSeconds: Long): String {
    val s = durationSeconds.coerceAtLeast(0)
    val m = s / 60
    val rem = s % 60
    return if (m > 0) "${m}m ${"%02d".format(rem)}s" else "${rem}s"
}

private fun callDisplayNumber(record: CallSummaryRecord): String =
    record.contactName.takeIf { it.isNotBlank() }
        ?: record.number.takeIf { it.isNotBlank() }
        ?: "Unknown number"

private fun callSubtitle(record: CallSummaryRecord, dateFmt: SimpleDateFormat): String =
    buildString {
        append(dateFmt.format(Date(record.startedAtMillis)))
        append(" · ")
        append(if (record.direction == "incoming") "Incoming" else "Outgoing")
        if (record.outcome.isNotBlank()) append(" · ").append(record.outcome)
        append(" · ").append(formatCallDuration(record.durationSeconds))
    }

/**
 * Transcript text for one record: the host provider's result wins over
 * the record's own stored transcript (exactly as before), and a
 * missing/blank result shows the honest no-source line — never a
 * fabrication.
 */
private fun callTranscriptText(
    record: CallSummaryRecord,
    transcriptProvider: CallTranscriptProvider?,
): String {
    val storedTranscript = record.transcript.takeIf { it.isNotBlank() }
    val hostTranscript = transcriptProvider?.let {
        runCatching { it.transcriptFor(record) }.getOrNull()
    }
    val transcript = hostTranscript ?: storedTranscript
    return transcript?.takeIf { it.isNotBlank() }
        ?: "No transcript — no transcript source is connected for this call."
}

/**
 * Call history with summaries (P170, simplified #42): a compact list of
 * [CallSummaryRecord] rows (written at call end by the in-call service,
 * real start/end/duration), newest first. Tapping a row opens the one
 * call detail in this file: summary (when the host saved one, sealed at
 * rest), transcript (only from [transcriptProvider] or the record's own
 * stored transcript — otherwise the honest no-source line), recording
 * playback when an audio file exists, "Draft a follow-up message", and
 * Delete record. Draft follow-up hands the host a callback with the
 * record + real fields; composing/sending that draft is host work
 * (messaging), this screen only starts the intent-shaped callback.
 * When no [onDraftFollowUp] is supplied the row is omitted. Delete-all
 * stays on the list behind its confirm.
 */
@Composable
fun CallHistoryRoot(
    onBack: () -> Unit,
    transcriptProvider: CallTranscriptProvider? = null,
    onDraftFollowUp: ((CallSummaryRecord) -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    var tick by remember { mutableStateOf(0) }
    var confirmingClear by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<String?>(null) }

    val records = remember(tick) { CallSummariesStore.load(appContext) }
    val selected = records.firstOrNull { it.id == selectedId }
    if (selected != null) {
        CallHistoryDetail(
            record = selected,
            transcriptProvider = transcriptProvider,
            onDraftFollowUp = onDraftFollowUp,
            onBack = { selectedId = null },
            onDelete = {
                CallSummariesStore.delete(appContext, selected.id)
                tick++
                selectedId = null
            },
        )
        return
    }

    PlainPage(title = "Call history", onBack = onBack) {
        GroupLabel("Calls")
        if (records.isEmpty()) {
            GroupCard {
                Text(
                    "No calls recorded yet. Finished calls appear here with their real duration once Shiina handles a call as the default phone app.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            GroupCard {
                val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
                records.asReversed().forEachIndexed { index, record ->
                    ListRow(
                        title = callDisplayNumber(record),
                        subtitle = callSubtitle(record, dateFmt),
                        first = index == 0,
                        showIcon = false,
                        value = formatCallDuration(record.durationSeconds),
                        chevron = true,
                        onClick = { selectedId = record.id },
                    )
                }
            }
            if (confirmingClear) {
                GroupCard(note = "This permanently deletes every call summary stored on this phone.") {
                    Text(
                        "Delete all call history?",
                        style = ShiinaType.Body,
                        color = c.ink,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        ShiinaButton(
                            text = "Delete all history",
                            onClick = {
                                CallSummariesStore.clear(appContext)
                                tick++
                                confirmingClear = false
                            },
                            large = false,
                        )
                        Spacer(Modifier.height(8.dp))
                        ShiinaButton(
                            text = "Cancel",
                            onClick = { confirmingClear = false },
                            large = false,
                        )
                    }
                }
            } else {
                ShiinaButton(
                    text = "Delete all history",
                    onClick = { confirmingClear = true },
                    large = false,
                )
            }
        }
        FooterNote("Durations and times are recorded by Telecom at call end. Summaries and transcripts are shown only when a host actually produced them.")
        Spacer(Modifier.height(8.dp))
    }
}

/** One call's detail (#42): summary/transcript, playback, follow-up, delete. */
@Composable
private fun CallHistoryDetail(
    record: CallSummaryRecord,
    transcriptProvider: CallTranscriptProvider?,
    onDraftFollowUp: ((CallSummaryRecord) -> Unit)?,
    onBack: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext

    PlainPage(title = "Call details", onBack = onBack) {
        val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
        GroupLabel("Call")
        GroupCard {
            ListRow(
                title = callDisplayNumber(record),
                subtitle = callSubtitle(record, dateFmt),
                first = true,
                showIcon = false,
                value = formatCallDuration(record.durationSeconds),
                chevron = false,
            )
            if (record.summary.isNotBlank()) {
                Text(
                    record.summary,
                    style = ShiinaType.Caption,
                    color = c.ink2,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Text(
                callTranscriptText(record, transcriptProvider),
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (record.audioPath.isNotBlank()) {
            GroupLabel("Recording")
            GroupCard {
                ListRow(
                    title = "Play call recording",
                    subtitle = record.audioPath,
                    first = true,
                    showIcon = false,
                    chevron = false,
                    onClick = {
                        val f = File(record.audioPath)
                        if (f.isFile) {
                            // IMP-143: FileProvider URI — Uri.fromFile
                            // throws FileUriExposedException on API 24+.
                            val uri = runCatching {
                                androidx.core.content.FileProvider.getUriForFile(
                                    appContext, appContext.packageName + ".fileprovider", f,
                                )
                            }.getOrNull()
                            if (uri != null) {
                                runCatching {
                                    appContext.startActivity(
                                        Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, "audio/*")
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
        GroupLabel("Actions")
        GroupCard {
            if (onDraftFollowUp != null) {
                ListRow(
                    title = "Draft follow-up message",
                    subtitle = "Hands this call to the host to compose a message — nothing is sent from here.",
                    first = true,
                    showIcon = false,
                    chevron = false,
                    onClick = { onDraftFollowUp(record) },
                )
            }
            ListRow(
                title = "Delete record",
                first = onDraftFollowUp == null,
                showIcon = false,
                danger = true,
                chevron = false,
                onClick = onDelete,
            )
        }
        FooterNote("Durations and times are recorded by Telecom at call end. Summaries and transcripts are shown only when a host actually produced them.")
        Spacer(Modifier.height(8.dp))
    }
}
