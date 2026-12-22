package com.example.shiina.calls

import android.content.Intent
import android.net.Uri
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

/**
 * Call history with summaries (P170): every row is a [CallSummaryRecord]
 * written at call end by the in-call service (real start/end/duration).
 * Summary text is shown when the host saved one (sealed at rest); the
 * transcript comes only from [transcriptProvider] (or the record's own
 * stored transcript when a host wrote it there) — otherwise the row says
 * "No transcript — no transcript source is connected", never a fabrication.
 *
 * "Draft a follow-up message" hands the host a callback with the record +
 * real fields; composing/sending that draft is host work (messaging), this
 * screen only starts the intent-shaped callback. When no
 * [onDraftFollowUp] is supplied the row is omitted.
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

    PlainPage(title = "Call history", onBack = onBack) {
        val records = remember(tick) { CallSummariesStore.load(appContext) }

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
                    val displayNumber = record.contactName.takeIf { it.isNotBlank() }
                        ?: record.number.takeIf { it.isNotBlank() }
                        ?: "Unknown number"
                    ListRow(
                        title = displayNumber,
                        subtitle = buildString {
                            append(dateFmt.format(Date(record.startedAtMillis)))
                            append(" · ")
                            append(if (record.direction == "incoming") "Incoming" else "Outgoing")
                            if (record.outcome.isNotBlank()) append(" · ").append(record.outcome)
                            append(" · ").append(formatCallDuration(record.durationSeconds))
                        },
                        first = index == 0,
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
                    val storedTranscript = record.transcript.takeIf { it.isNotBlank() }
                    val hostTranscript = transcriptProvider?.let {
                        runCatching { it.transcriptFor(record) }.getOrNull()
                    }
                    val transcript = hostTranscript ?: storedTranscript
                    Text(
                        transcript?.takeIf { it.isNotBlank() }
                            ?: "No transcript — no transcript source is connected for this call.",
                        style = ShiinaType.Caption,
                        color = c.ink3,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    if (record.audioPath.isNotBlank()) {
                        ListRow(
                            title = "Play call recording",
                            subtitle = record.audioPath,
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
                    if (onDraftFollowUp != null) {
                        ListRow(
                            title = "Draft follow-up message",
                            subtitle = "Hands this call to the host to compose a message — nothing is sent from here.",
                            showIcon = false,
                            chevron = false,
                            onClick = { onDraftFollowUp(record) },
                        )
                    }
                    ListRow(
                        title = "Delete record",
                        showIcon = false,
                        danger = true,
                        chevron = false,
                        onClick = {
                            CallSummariesStore.delete(appContext, record.id)
                            tick++
                        },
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
