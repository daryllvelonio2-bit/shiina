package com.example.shiina.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.memory.SecretScan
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

/**
 * P234 diagnostics sheet — mounted by the host via
 * `Settings › [Feature.DIAGNOSTICS]`; this file edits no host code.
 *
 * Everything shown is real:
 * - Device/app rows come from the single [DiagnosticsFacts] set (the same
 *   rows in the copy payload and the bundle export).
 * - Log rows are the newest [RECENT_LIMIT] of each ring; counts always use
 *   the full stored sizes ([DiagLog.size], [AgentScreenLog.size]).
 * - Copy uses the real [ClipboardManager] (`setPrimaryClip`) and is always
 *   enabled (facts — incl. Key injection — + both rings, even when
 *   DiagLog is empty). Clear asks first (AlertDialog) and then clears
 *   both rings; its counts are the real stored sizes, refreshed from IO
 *   at the moment the dialog opens (clearCounts), never a capped list.
 * - OTLP endpoint export: wired (runrecords/OtlpSender); per-run Send
 *   traces is on the Run records detail screen.
 */
@Composable
fun DiagnosticsSheetRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current

    var tick by remember { mutableStateOf(0) }
    // IMP-005: bind() itself no longer reads files on this (Main) thread —
    // the stored merge runs on each log's writer thread. recent()/size()
    // below still complete that load inline if it has not landed yet, so
    // the sheet keeps showing the full stored rings, just off the
    // process-start path. `isLoaded` reads stay explicit for future gating.
    // IMP-028: log merges/facts read off Main.
    val entries by produceState(initialValue = emptyList(), context, tick) {
        value = withContext(Dispatchers.IO) {
            DiagLog.bind(context)
            DiagLog.recent(RECENT_LIMIT)
        }
    }
    val screenLines by produceState(initialValue = emptyList(), context, tick) {
        value = withContext(Dispatchers.IO) {
            AgentScreenLog.bind(context)
            AgentScreenLog.recent(SCREEN_RECENT_LIMIT)
        }
    }
    val facts by produceState(initialValue = emptyList(), context, tick) {
        value = withContext(Dispatchers.IO) { DiagnosticsFacts.lines(context) }
    }
    // IMP-028: stored counts may complete the log file load inline
    // (ensureLoadedLocked) — read them off Main with the other sheet data.
    val storedCounts by produceState(initialValue = 0 to 0, tick) {
        value = withContext(Dispatchers.IO) { DiagnosticsFacts.counts() }
    }
    val diagStored = storedCounts.first
    val screenStored = storedCounts.second
    var confirmClear by remember { mutableStateOf(false) }
    // IMP-063: real stored sizes captured on IO when the Clear dialog
    // opens (DiagLog.size()/AgentScreenLog.size() via DiagnosticsFacts.counts),
    // so the dialog text and its enablement never fall back to the capped
    // RECENT_LIMIT display lists or a stale pre-load count.
    var clearCounts by remember { mutableStateOf(0 to 0) }
    var copied by remember { mutableStateOf(false) }
    // IMP-195: bundle assembly (self-check run + zip write + FileProvider)
    // does disk/process work, so it runs on IO off the click handler;
    // `exporting` disables the button and flips its label while in flight.
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }

    PlainPage(title = "Diagnostics", onBack = onBack) {
        GroupLabel("Device")
        GroupCard {
            facts.forEachIndexed { index, (label, value) ->
                ListRow(title = label, subtitle = value, first = index == 0, chevron = false)
            }
        }

        RingSection(
            label = "Recent log",
            shown = entries.size,
            stored = diagStored,
            emptyTitle = "No diagnostics recorded yet",
            emptySubtitle = "The log stays empty until the app records something (crashes are recorded automatically — CrashGuard is installed by MainActivity).",
        ) {
            entries.forEachIndexed { index, entry ->
                ListRow(
                    title = entry.event,
                    subtitle = buildString {
                        append(formatDiagTime(entry.atMs))
                        if (entry.detail.isNotBlank()) {
                            append(" · ")
                            append(entry.detail.lineSequence().first())
                        }
                    },
                    first = index == 0, chevron = false,
                )
            }
        }

        RingSection(
            label = "Agent screen log",
            shown = screenLines.size,
            stored = screenStored,
            emptyTitle = "No agent-screen events yet",
            emptySubtitle = "Helper connections, display create/release, launches and preview picks are recorded here as they happen.",
            footer = "Newest ${screenLines.size} of $screenStored stored lines. Full log: diag/agent-screen.log (adb: run-as com.example.shiina cat files/diag/agent-screen.log).",
        ) {
            screenLines.forEachIndexed { index, line ->
                ListRow(title = line, first = index == 0, chevron = false)
            }
        }

        Spacer(Modifier.height(12.dp))
        ShiinaButton(
            text = if (copied) "Copied diagnostics" else "Copy diagnostics",
            // IMP-063: always enabled — the payload (device facts incl. Key
            // injection + DiagLog + AgentScreenLog) builds even when
            // DiagLog is empty; no enabled= gate on either ring's size.
            // IMP-028: payload build (facts file walk + full log export)
            // runs on IO; only setPrimaryClip returns to Main.
            onClick = {
                scope.launch {
                    copied = withContext(Dispatchers.IO) { copyDiagnosticsToClipboard(context) }
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        ShiinaButton(
            text = if (exporting) "Preparing diagnostics bundle…" else "Export redacted diagnostics .zip",
            // IMP-195: facts, self-check and last failed run are useful even
            // before any in-memory log lines exist; the bundle degrades with
            // honest placeholder entries instead of hiding the export.
            enabled = !exporting,
            large = false,
            onClick = {
                // IMP-195: redacted bundle (facts + logs + last failed run)
                // via the system share sheet. Assembly runs on IO (self-check
                // + zip); only startActivity returns to Main.
                exporting = true
                scope.launch {
                    val intent = withContext(Dispatchers.IO) { DiagnosticsBundle.shareIntent(context) }
                    exporting = false
                    intent?.let { share ->
                        runCatching {
                            context.startActivity(Intent.createChooser(share, "Export diagnostics bundle"))
                        }
                    }
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        ShiinaButton(
            text = "Clear log",
            enabled = diagStored > 0 || screenStored > 0,
            large = false,
            onClick = {
                // IMP-063: refresh the real stored sizes on IO before the
                // dialog reads them (mirrors the storedCounts produceState).
                scope.launch {
                    clearCounts = withContext(Dispatchers.IO) { DiagnosticsFacts.counts() }
                    confirmClear = true
                }
            },
        )
        Spacer(Modifier.height(4.dp))
        FooterNote("Copy puts the device facts (incl. Key injection), the full stored log (JSON, oldest first) and the agent-screen log on the clipboard. Export diagnostics bundle shares device facts, self-check, both logs, the rotated diag generation and the last failed run trace (all secrets, tokens and OTPs redacted). Clear deletes both in-memory rings and their files.")
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = c.surface,
            title = { Text("Clear diagnostics logs?", style = ShiinaType.Title, color = c.ink) },
            text = {
                Text(
                    "This deletes ${clearCounts.first} stored ${if (clearCounts.first == 1) "entry" else "entries"} from diag/diag.log.json and ${clearCounts.second} stored ${if (clearCounts.second == 1) "line" else "lines"} from diag/agent-screen.log. This cannot be undone.",
                    style = ShiinaType.Body, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    // IMP-028: clear() flushes to disk synchronously — IO.
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            DiagLog.clear()
                            AgentScreenLog.clear()
                        }
                        tick++
                    }
                }) { Text("Clear log", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = c.ink) }
            },
        )
    }
}

/** One ring section: "($shown shown)" label, empty card, rows, and the shared stored-count footer. */
@Composable
private fun RingSection(
    label: String,
    shown: Int,
    stored: Int,
    emptyTitle: String,
    emptySubtitle: String,
    footer: String? = null,
    content: @Composable () -> Unit,
) {
    GroupLabel(if (shown == 0) label else "$label ($shown shown)")
    if (shown == 0) {
        GroupCard {
            ListRow(title = emptyTitle, subtitle = emptySubtitle, first = true, chevron = false)
        }
    } else {
        GroupCard { content() }
        FooterNote(footer ?: "Showing the newest $shown of $stored stored entries.")
    }
}

/** How many log rows the sheet shows at once; the full ring is still copied/counted. */
private const val RECENT_LIMIT = 50

/** How many agent-screen lines the sheet shows at once; full log stays in diag/agent-screen.log. */
private const val SCREEN_RECENT_LIMIT = 50

/**
 * Copies the device facts, full diag log and full agent-screen log to the real
 * clipboard (redacted, like the bundle). Returns false when the clipboard
 * service is unavailable (the button label simply never flips).
 */
private fun copyDiagnosticsToClipboard(context: Context): Boolean {
    val payload = buildString {
        append("Shiina diagnostics\n")
        DiagnosticsFacts.headerLines(context).forEach { append("$it\n") }
        append("\n--- diag/diag.log.json (${DiagLog.size()} stored entries) ---\n")
        append(SecretScan.redact(DiagLog.exportText()))
        append("\n--- diag/agent-screen.log (${AgentScreenLog.size()} stored lines) ---\n")
        append(SecretScan.redact(AgentScreenLog.exportText()))
    }
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return false
    manager.setPrimaryClip(ClipData.newPlainText("Shiina diagnostics", payload))
    return true
}
