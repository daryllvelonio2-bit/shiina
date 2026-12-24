package com.example.shiina.calls

import android.content.Context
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
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Host transcript callback for call history (P170). The store holds only
 * real timing/number fields; a transcript appears here only when the host
 * supplies one through this callback (e.g. from its STT pipeline) or a
 * host already wrote one into the record's stored transcript (which wins
 * — see [callTranscriptText]). Null — the default host state — shows the
 * honest no-source line; this screen never invents words a caller said.
 *
 * IMP-180: the in-call service seals transcript + summary onto the
 * record at call end via [LiveCallTranscription.finish] (live mic lines,
 * else the recorded WAV transcribed post-call), and this screen stays a
 * pure reader (stored sealed text wins, then this provider, then the
 * honest no-source line). The detail can also transcribe a stored
 * recording on demand, sealing both transcript and summary (LLM seam
 * when the saved provider answers, else the extractive excerpt). "Draft
 * follow-up" hands the record to Chat ([callFollowUpDraft] seeds the
 * exact text the host fills the draft with).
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
        append(if (record.direction.equals("incoming", ignoreCase = true)) "Incoming" else "Outgoing")
        append(" · ").append(callOutcomeText(record))
        append(" · ").append(formatCallDuration(record.durationSeconds))
    }

/**
 * The one header row shared by the history list and the detail page
 * (#42): contact/number title, date · direction · outcome · duration
 * subtitle, and the duration value. Both screens show it identically —
 * only the trailing chevron (list tap affordance) differs.
 */
@Composable
private fun CallHeaderRow(
    record: CallSummaryRecord,
    dateFmt: SimpleDateFormat,
    first: Boolean,
    chevron: Boolean,
    onClick: (() -> Unit)? = null,
) {
    ListRow(
        title = callDisplayNumber(record),
        subtitle = callSubtitle(record, dateFmt),
        first = first,
        showIcon = false,
        value = formatCallDuration(record.durationSeconds),
        chevron = chevron,
        onClick = onClick,
    )
}

/**
 * Outcome as recorded for one record, with an honest fallback for a
 * blank outcome — including never-connected calls, whose stored outcome
 * is "unknown" (see `CallSummaryRecorder` in ShiinaInCallService).
 */
internal fun callOutcomeText(record: CallSummaryRecord): String =
    when (record.outcome.trim().lowercase()) {
        "connected" -> "Connected"
        "missed" -> "Missed (not answered)"
        "declined" -> "Declined (not answered)"
        "failed" -> "Failed (did not connect)"
        "ended" -> "Ended"
        "unknown", "" -> if (record.durationSeconds > 0) "Unknown outcome" else "Did not connect"
        else -> record.outcome.trim()
    }

/**
 * Transcript text for one record. A stored transcript wins — the host
 * saved it sealed on the record at call end, so it is the authoritative
 * source and a later host-provider result cannot silently replace it.
 * A call that never connected (zero duration and no connected/ended
 * outcome) then attests plainly that no call was placed/answered, so
 * no words were spoken to transcribe — a provider result cannot
 * undercut that. Otherwise the host provider result is shown, and a
 * connected call with neither source shows the honest no-source line.
 * Nothing is fabricated.
 */
internal fun callTranscriptText(
    record: CallSummaryRecord,
    transcriptProvider: CallTranscriptProvider?,
): String {
    val storedTranscript = record.transcript.takeIf { it.isNotBlank() }
    if (storedTranscript != null) return storedTranscript
    val outcome = record.outcome.trim().lowercase()
    val neverConnected = record.durationSeconds <= 0 && outcome != "connected" && outcome != "ended"
    if (neverConnected) {
        return when (record.direction.lowercase()) {
            "incoming" -> "No transcript — this incoming call was never answered, so no call audio was captured to transcribe."
            "outgoing" -> "No transcript — this outgoing call was never connected, so no call audio was captured to transcribe."
            else -> "No transcript — this call never connected, so no call audio was captured to transcribe."
        }
    }
    val hostTranscript = transcriptProvider?.let {
        runCatching { it.transcriptFor(record) }.getOrNull()
    }?.takeIf { it.isNotBlank() }
    if (hostTranscript != null) return hostTranscript
    return "No transcript — no transcript source is connected for this call."
}

/**
 * Call history with summaries (P170, simplified #42): a compact list of
 * [CallSummaryRecord] rows (written at call end by the in-call service,
 * real start/end/duration), newest first. Tapping a row opens the one
 * call detail in this file: summary (when the host saved one, sealed at
 * rest), transcript (the record's own stored transcript wins, then
 * [transcriptProvider] — otherwise the honest no-source line for a
 * connected call, or a plain "never connected" attestation for a
 * zero-duration call), recording
 * playback when an audio file exists, "Draft a follow-up message", and
 * Delete record. Draft follow-up hands the host a callback with the
 * record + real fields; composing/sending that draft is host work
 * (messaging), this screen only starts the intent-shaped callback.
 * When no [onDraftFollowUp] is supplied the row is omitted. Delete-all
 * stays on the list behind its confirm.
 *
 * IMP-180: the detail labels where its transcript came from and can
 * transcribe a stored recording on demand (see below).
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
    val dateFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val selected = records.firstOrNull { it.id == selectedId }
    if (selected != null) {
        CallHistoryDetail(
            record = selected,
            dateFmt = dateFmt,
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
                records.asReversed().forEachIndexed { index, record ->
                    CallHeaderRow(
                        record = record,
                        dateFmt = dateFmt,
                        first = index == 0,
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
    dateFmt: SimpleDateFormat,
    transcriptProvider: CallTranscriptProvider?,
    onDraftFollowUp: ((CallSummaryRecord) -> Unit)?,
    onBack: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    var tick by remember(record.id) { mutableStateOf(0) }
    var transcribing by remember(record.id) { mutableStateOf(false) }
    var transcribeNote by remember(record.id) { mutableStateOf<String?>(null) }
    val live = remember(record.id, tick) {
        CallSummariesStore.load(appContext).firstOrNull { it.id == record.id } ?: record
    }
    val scope = rememberCoroutineScope()

    PlainPage(title = "Call details", onBack = onBack) {
        GroupLabel("Call")
        GroupCard {
            CallHeaderRow(record = live, dateFmt = dateFmt, first = true, chevron = false)
            if (live.summary.isNotBlank()) {
                Text(
                    live.summary,
                    style = ShiinaType.Caption,
                    color = c.ink2,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Text(
                callTranscriptText(live, transcriptProvider),
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            // IMP-180: say where the words above came from.
            val source = when {
                live.transcript.isNotBlank() -> "Transcript sealed on this record (from live call transcription)."
                runCatching { transcriptProvider?.transcriptFor(live) }.getOrNull().isNullOrBlank().not() ->
                    "Transcript from the connected live transcription source."
                live.durationSeconds > 0 -> "No transcript source produced words for this call yet."
                else -> "This call never connected, so there was nothing to transcribe."
            }
            Text(
                source,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (live.audioPath.isNotBlank()) {
            GroupLabel("Recording")
            GroupCard {
                ListRow(
                    title = "Play call recording",
                    subtitle = live.audioPath,
                    first = live.transcript.isBlank(),
                    showIcon = false,
                    chevron = false,
                    onClick = {
                        // IMP-180: honest failure — a missing file or a
                        // refused player says so here instead of silence.
                        val f = File(live.audioPath)
                        transcribeNote = if (!f.isFile) {
                            "Could not play — the recording file is no longer on this phone (${live.audioPath})."
                        } else if (playCallRecording(appContext, live.audioPath)) {
                            null
                        } else {
                            "Could not open a player for this recording. It is saved at ${live.audioPath} — check that a music player is installed."
                        }
                    },
                )
                if (live.transcript.isBlank()) {
                    ListRow(
                        title = if (transcribing) "Transcribing recording…" else "Transcribe recording",
                        subtitle = "Runs the recorded WAV through the enabled voice pack and seals the transcript (and summary when the host produced one). Nothing is sent.",
                        first = false,
                        showIcon = false,
                        chevron = false,
                        onClick = {
                            if (transcribing) return@ListRow
                            transcribing = true
                            scope.launch {
                                val transcription = LiveCallTranscription(appContext)
                                val lines = runCatching {
                                    withContext(Dispatchers.IO) {
                                        transcription.transcribeWav(File(live.audioPath))
                                    }
                                }.getOrDefault(emptyList())
                                transcribing = false
                                if (lines.isEmpty()) {
                                    transcribeNote = "Nothing was transcribed — no on-device voice pack is enabled, or the recording held no speech. Enable a pack in Voice packs, or connect a model, then try again."
                                } else {
                                    // IMP-180: seal transcript + summary. Summary
                                    // via the host LLM seam when the saved provider
                                    // answers, else the honest extractive excerpt;
                                    // it is never invented prose.
                                    val transcript = lines.joinToString("\n") {
                                        val who = when (it.speaker) {
                                            "caller" -> "Caller"
                                            "you" -> "You"
                                            else -> "Mic"
                                        }
                                        "$who: ${it.text}"
                                    }
                                    val summary = LlmCallSummarizer(appContext)
                                        .summarize(transcript, live)
                                        ?: extractiveCallSummary(transcript)
                                    val sealed = live.copy(
                                        transcript = transcript,
                                        summary = summary.ifBlank { live.summary },
                                    )
                                    CallSummariesStore.save(appContext, sealed)
                                    transcribeNote = "Transcribed ${lines.size} line(s) and sealed them on this record" +
                                        if (summary.isNotBlank()) " with a summary." else "."
                                    tick++
                                }
                                transcription.close()
                            }
                        },
                    )
                }
            }
            transcribeNote?.let { note ->
                Text(
                    note,
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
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
                    onClick = { onDraftFollowUp(live) },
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

/** Play one recorded call file when it still exists (IMP-143 FileProvider URI).
 *  Returns false honestly when no player/URI could be opened. */
private fun playCallRecording(context: Context, audioPath: String): Boolean {
    val f = File(audioPath)
    if (!f.isFile) return false
    val uri = runCatching {
        androidx.core.content.FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", f,
        )
    }.getOrNull() ?: return false
    return runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "audio/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        )
        true
    }.getOrDefault(false)
}
