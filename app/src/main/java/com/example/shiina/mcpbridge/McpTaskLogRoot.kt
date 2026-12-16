package com.example.shiina.mcpbridge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.core.remote.RemoteTaskLog
import com.example.shiina.core.remote.RemoteTransport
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
 * P203 — remote-task log screen (Shiina McpTaskLogScreen equivalent): every
 * task a computer handed to this phone, newest first — when, by which
 * transport (USB / network / relay), from where, and the redacted goal
 * summary core recorded ([RemoteTaskLog] keeps the newest 100; goals are
 * redacted and truncated by core before storage, secrets never land
 * here). Read live from `filesDir/mcp/remote_task_log.json` on every
 * resume; Clear deletes that file (the log is a record for the user, it
 * does not gate any request).
 *
 * Host mount (ShiinaApp-owned routing — see the slice report snippet):
 * `Route.McpTaskLog -> McpTaskLogRoot(onBack = { pop() })`.
 */
@Composable
fun McpTaskLogRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val log = remember(context) {
        RemoteTaskLog(File(File(context.applicationContext.filesDir, "mcp"), RemoteTaskLog.FILE))
    }
    var tick by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val entries = remember(log, tick) { log.list() }

    PlainPage(title = "Computer tasks", onBack = onBack) {
        Text(
            "Tasks a computer started on this phone, newest first. Goals are shown " +
                "redacted and truncated as stored; this log only records, it never blocks a request.",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupLabel("Remote tasks")
        GroupCard {
            if (entries.isEmpty()) {
                Text(
                    "No computer tasks yet. Tasks started from the chat on this phone are not listed here.",
                    style = ShiinaType.Body, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                entries.forEachIndexed { index, entry ->
                    ListRow(
                        title = entry.summary.ifBlank { "(empty goal)" },
                        subtitle = buildList {
                            add(transportLabel(entry.transport))
                            if (entry.source.isNotBlank()) add(entry.source)
                            add("task ${entry.taskId}")
                        }.joinToString(" · "),
                        value = formatLogTime(entry.atMs),
                        first = index == 0,
                        chevron = false,
                    )
                }
            }
        }
        if (entries.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                if (confirmClear) {
                    Text(
                        "Clear the whole log? Past computer tasks will no longer be listed here.",
                        style = ShiinaType.Caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton(
                        "Clear log",
                        {
                            log.clear()
                            confirmClear = false
                            tick++
                        },
                        large = false,
                    )
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton("Keep log", { confirmClear = false }, large = false)
                } else {
                    ShiinaButton("Clear log…", { confirmClear = true }, large = false)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        FooterNote("Stored in filesDir/mcp/remote_task_log.json, newest 100 entries. Goals pass core redaction before storage.")
    }
}

private fun transportLabel(transport: RemoteTransport): String = when (transport) {
    RemoteTransport.Usb -> "USB"
    RemoteTransport.Network -> "Network"
    RemoteTransport.Relay -> "Relay"
}

private fun formatLogTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
