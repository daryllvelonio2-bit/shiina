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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.BuildConfig
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.shell.KeyInjection
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.settings.AppFacts
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P234 diagnostics sheet — NEW diagnostics root (mount contract: the host
 * calls `DiagnosticsSheetRoot(onBack = ...)` from its settings nav; this file
 * edits no host code).
 *
 * Everything shown is real:
 * - Device/app rows come from the public [AppFacts] object
 *   (`settings/AppFacts.kt`: `appVersion`, `osFacts`, `deviceFacts`,
 *   `internalStorage`, `appDataUsage` + their pure label formatters).
 * - Log rows are [DiagLog.recent] entries; mtimes here are read from the rows'
 *   own `atMs`. Empty log = honest empty state, never invented lines.
 * - Copy uses the real [ClipboardManager] (`setPrimaryClip`), same as
 *   `exporting/ExportShare.kt:60-64`. Clear asks first (AlertDialog) and then
 *   calls [DiagLog.clear].
 * - OTLP endpoint export: wired (runrecords/OtlpSender posts the core
 *   TraceArchive bytes; ChatLoopRunner records traces per run into
 *   traces/<runId>). Endpoint/header settings live in Developer options
 *   (DevOptions tracesEndpoint/tracesHeader*); the per-run Send traces
 *   action is on the Run records detail screen.
 */
@Composable
fun DiagnosticsSheetRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current

    // DiagLog is a plain object (not Compose state): bind once so persisted
    // entries load, then snapshot recent() into state so clear/copy refresh.
    var tick by remember { mutableStateOf(0) }
    val entries = remember(context, tick) {
        DiagLog.bind(context)
        DiagLog.recent(RECENT_LIMIT)
    }
    var confirmClear by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    val version = remember(context) {
        AppFacts.appVersion(context, AppFacts.fallbackVersion(BuildConfig.VERSION_NAME, 1L))
    }
    val os = remember { AppFacts.osFacts() }
    // M33: the device name comes from the one identity read (device/DeviceProfiles.identity), not a second Build read.
    val deviceLabel = remember { DeviceProfiles.identity.modelName }
    val storage = remember(context) { AppFacts.internalStorage(context) }
    val appData = remember(context) { AppFacts.appDataUsage(context) }

    PlainPage(title = "Diagnostics", onBack = onBack) {
        GroupLabel("Device")
        GroupCard {
            ListRow(
                title = "Device",
                subtitle = deviceLabel.ifBlank { "Unknown device" },
                first = true, chevron = false,
            )
            ListRow("Android", subtitle = AppFacts.osLabel(os), chevron = false)
            ListRow(
                "App",
                subtitle = "Shiina ${AppFacts.versionLabel(version)} (${context.packageName})",
                chevron = false,
            )
            ListRow(
                "Storage",
                subtitle = "${AppFacts.storageLabel(storage)} · app data ${AppFacts.appDataLabel(appData)}",
                chevron = false,
            )
            // M30 — the helper's key-injection permission, real reason with the vendor switch named.
            val keyInject = remember { keyInjectionState(context) }
            ListRow("Key injection", subtitle = KeyInjection.diagnostics(keyInject), chevron = false)
        }

        GroupLabel(if (entries.isEmpty()) "Recent log" else "Recent log (${entries.size} shown)")
        if (entries.isEmpty()) {
            GroupCard {
                ListRow(
                    title = "No diagnostics recorded yet",
                    subtitle = "The log stays empty until the app records something (crashes are recorded automatically — CrashGuard is installed by MainActivity).",
                    first = true, chevron = false,
                )
            }
        } else {
            GroupCard {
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
            FooterNote("Showing the newest ${entries.size} of ${DiagLog.size()} stored entries.")
        }

        // Agent-screen debug log: helper/display/preview events, newest
        // last. Same lines as diag/agent-screen.log (pullable over adb).
        val screenLines = remember(context, tick) {
            AgentScreenLog.bind(context)
            AgentScreenLog.recent(SCREEN_RECENT_LIMIT)
        }
        GroupLabel(
            if (screenLines.isEmpty()) "Agent screen log"
            else "Agent screen log (${screenLines.size} shown)"
        )
        if (screenLines.isEmpty()) {
            GroupCard {
                ListRow(
                    title = "No agent-screen events yet",
                    subtitle = "Helper connections, display create/release, launches and preview picks are recorded here as they happen.",
                    first = true, chevron = false,
                )
            }
        } else {
            GroupCard {
                screenLines.forEachIndexed { index, line ->
                    ListRow(
                        title = line,
                        first = index == 0, chevron = false,
                    )
                }
            }
            FooterNote(
                "Newest ${screenLines.size} of ${AgentScreenLog.size()} stored lines. " +
                    "Full log: diag/agent-screen.log (adb: run-as com.example.shiina cat files/diag/agent-screen.log)."
            )
        }

        Spacer(Modifier.height(12.dp))
        ShiinaButton(
            text = if (copied) "Copied diagnostics" else "Copy diagnostics",
            enabled = entries.isNotEmpty(),
            onClick = {
                copied = copyDiagnosticsToClipboard(context)
            },
        )
        Spacer(Modifier.height(8.dp))
        ShiinaButton(
            text = "Export diagnostics bundle",
            enabled = entries.isNotEmpty() || screenLines.isNotEmpty(),
            large = false,
            onClick = {
                // IMP-195: redacted bundle (facts + logs + last failed run)
                // via the system share sheet.
                DiagnosticsBundle.shareIntent(context)?.let { intent ->
                    runCatching {
                        context.startActivity(
                            Intent.createChooser(intent, "Export diagnostics bundle"),
                        )
                    }
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        ShiinaButton(
            text = "Clear log",
            enabled = entries.isNotEmpty(),
            large = false,
            onClick = {
                confirmClear = true
            },
        )
        Spacer(Modifier.height(4.dp))
        FooterNote("Copy puts the full stored log (JSON, oldest first) on the clipboard. Clear deletes the in-memory ring and diag/diag.log.json.")
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = c.surface,
            title = { Text("Clear diagnostics log?", style = ShiinaType.Title, color = c.ink) },
            text = {
                Text(
                    "This deletes ${entries.size} stored ${if (entries.size == 1) "entry" else "entries"} from diag/diag.log.json. This cannot be undone.",
                    style = ShiinaType.Body, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    DiagLog.clear()
                    confirmClear = false
                    tick++
                }) { Text("Clear log", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = c.ink) }
            },
        )
    }
}

/** How many log rows the sheet shows at once; the full ring is still copied/counted. */
private const val RECENT_LIMIT = 50

/** How many agent-screen lines the sheet shows at once; full log stays in diag/agent-screen.log. */
private const val SCREEN_RECENT_LIMIT = 50

/**
 * Copies the full stored log to the real clipboard. Returns false when the
 * clipboard service is unavailable (the button label simply never flips).
 */
private fun copyDiagnosticsToClipboard(context: Context): Boolean {
    val payload = buildString {
        // Device/app facts from AppFacts, same rows the sheet shows.
        val version = AppFacts.appVersion(context, AppFacts.fallbackVersion(BuildConfig.VERSION_NAME, 1L))
        append("Shiina diagnostics\n")
        append("App: ${AppFacts.versionLabel(version)} (${context.packageName})\n")
        append("Device: ${DeviceProfiles.identity.modelName}\n")
        append("Android: ${AppFacts.osLabel(AppFacts.osFacts())}\n")
        append("Storage: ${AppFacts.storageLabel(AppFacts.internalStorage(context))}\n")
        append("App data: ${AppFacts.appDataLabel(AppFacts.appDataUsage(context))}\n")
        append("\n--- diag/diag.log.json (${DiagLog.size()} stored entries) ---\n")
        append(DiagLog.exportText())
    }
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return false
    manager.setPrimaryClip(ClipData.newPlainText("Shiina diagnostics", payload))
    return true
}

/** Local-time label for one stored entry, e.g. "Dec 15, 14:03:22". Pure formatting of [atMs]. */
/** M30 — the connected phone-control helper's key-injection state; null when the helper cannot be asked. */
private fun keyInjectionState(context: android.content.Context): Int? =
    runCatching { PhoneServices.of(context)?.hub?.shell?.value?.keyInjectState() }.getOrNull()

private fun formatDiagTime(atMs: Long): String {
    if (atMs <= 0L) return "unknown time"
    return SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(atMs))
}
