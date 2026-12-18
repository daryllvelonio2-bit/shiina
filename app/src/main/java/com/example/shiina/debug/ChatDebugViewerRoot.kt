package com.example.shiina.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.diagnostics.DevOptionsStore
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CHAT-DEBUG — in-app live viewer for [ChatDebugRecorder] transcripts.
 *
 * Opened from Developer options ("View live chat debug"). While this page is
 * open it re-reads `diag/chat-debug/<conversation>.jsonl` every ~0.8s (live
 * follow on), so a chat loop running in the background — your messages, the
 * front-desk rounds incl. thinking, and every working-agent step — appears
 * here newest-first without reopening the page or pulling the file. Nothing
 * here starts or stops a run; turning recording off/on is the switch in
 * Developer options (worker events use the switch as of run start).
 *
 * CLEANUP: delete this whole `debug/` folder and the CHAT-DEBUG hooks.
 */
@Composable
fun ChatDebugViewerRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current

    var recording by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var selectedName by remember { mutableStateOf<String?>(null) }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var live by remember { mutableStateOf(true) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }

    suspend fun refresh() {
        val loaded = withContext(Dispatchers.IO) {
            val dir = ChatDebugRecorder.dirFor(context)
            val all = ChatDebugRecorder.listTranscriptFiles(dir)
            val selected = all.firstOrNull { it.name == selectedName } ?: all.firstOrNull()
            Triple(
                DevOptionsStore.load(context).recordChatDebug,
                all,
                selected?.let { ChatDebugRecorder.readTranscriptLines(it) } ?: emptyList(),
            )
        }
        recording = loaded.first
        files = loaded.second
        lines = loaded.third
    }

    // Recorder push: a new appended line restarts the effect for an immediate reload;
    // the 0.8s poll in the loop covers the capped-tail case.
    val livePush by ChatDebugRecorder.liveLines.collectAsState()

    LaunchedEffect(live, selectedName, refreshTick, livePush.size) {
        if (!live) {
            refresh()
            return@LaunchedEffect
        }
        while (isActive) {
            refresh()
            delay(800)
        }
    }

    val selected = files.firstOrNull { it.name == selectedName } ?: files.firstOrNull()
    val shown = remember(lines) { lines.asReversed().take(MAX_SHOWN_LINES) }

    PlainPage(title = "Chat debug (live)", onBack = onBack) {
        GroupLabel("Status")
        GroupCard {
            ListRow(
                title = "Recording",
                subtitle = if (recording) {
                    "On — your messages, desk rounds (incl. thinking) and worker steps land in diag/chat-debug/."
                } else {
                    "Off — turn on “Record chat debug transcript” in Developer options, then send a message (worker events use the switch at run start)."
                },
                value = if (recording) "On" else "Off",
                first = true,
                chevron = false,
            )
            ListRow(
                title = "Live follow",
                subtitle = "Re-reads the transcript while this page is open; newest first.",
                chevron = false,
                trailing = { ShiinaSwitch(checked = live, onCheckedChange = { live = it }) },
            )
            selected?.let { file ->
                ListRow(
                    title = "Viewing",
                    subtitle = "diag/chat-debug/${file.name} · ${lines.size} lines loaded · updated ${formatClock(file.lastModified())}",
                    chevron = false,
                )
            }
        }

        GroupLabel("Conversation transcript")
        if (files.isEmpty()) {
            GroupCard {
                ListRow(
                    title = "No transcript yet",
                    subtitle = if (recording) {
                        "Recording is on; send a message in chat and its lines will appear here."
                    } else {
                        "Nothing recorded yet. Enable recording above, then send a message."
                    },
                    first = true,
                    chevron = false,
                )
            }
        } else {
            GroupCard {
                files.forEachIndexed { index, file ->
                    ListRow(
                        title = file.nameWithoutExtension,
                        subtitle = "${formatClock(file.lastModified())} · ${formatBytes(file.length())}",
                        value = if (file.name == selected?.name) "Viewing" else null,
                        first = index == 0,
                        chevron = false,
                    ) { selectedName = file.name }
                }
            }
        }

        GroupLabel(if (shown.isEmpty()) "Live transcript" else "Live transcript (${shown.size} shown, newest first)")
        if (shown.isEmpty()) {
            GroupCard {
                ListRow(
                    title = "No lines yet",
                    subtitle = "Your sent messages, desk thinking/replies, tool calls/results and worker steps will show here newest-first as they happen.",
                    first = true,
                    chevron = false,
                )
            }
        } else {
            GroupCard {
                SelectionContainer {
                    Text(
                        text = shown.joinToString("\n\n") { ChatDebugRecorder.prettyLine(it) },
                        style = ShiinaType.Caption,
                        color = c.ink2,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                text = if (copied) "Copied shown lines" else "Copy shown transcript (raw JSONL)",
                large = false,
                onClick = {
                    copied = copyShownToClipboard(context, lines)
                    refreshTick++
                },
            )
            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                text = "Refresh now",
                large = false,
                onClick = { refreshTick++ },
            )
        }
        Spacer(Modifier.height(4.dp))
        FooterNote("Thinking shows only when the provider returns readable thinking text; opaque/redacted blocks and image bytes are never stored. The chat loop keeps running while this page is open.")
    }
}

private const val MAX_SHOWN_LINES = 200

private fun copyShownToClipboard(context: Context, lines: List<String>): Boolean {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return false
    manager.setPrimaryClip(ClipData.newPlainText("Shiina chat debug", lines.joinToString("\n")))
    return true
}

private fun formatClock(ms: Long): String =
    if (ms <= 0L) "unknown time"
    else SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(ms))

private fun formatBytes(bytes: Long): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_024 * 1_024 -> "${bytes / 1_024} KB"
    else -> "${(bytes / 1024.0 / 1024.0).let { "%.1f".format(Locale.US, it) }} MB"
}
