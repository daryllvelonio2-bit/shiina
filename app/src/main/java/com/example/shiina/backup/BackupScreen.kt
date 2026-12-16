package com.example.shiina.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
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
import java.util.UUID

/**
 * P219/P220 backup screen (`BackupScreen(onBack)`), NEW file — mount
 * contract for the host (FeaturePages/ShiinaApp nav, NOT edited here):
 *
 * ```kotlin
 * import com.example.shiina.backup.BackupScreen
 * // in the nav host, wherever BACKUP page is routed:
 * BackupScreen(onBack = { /* pop */ })
 * ```
 * No Context param: it reads [LocalContext] itself (same convention as the
 * other roots). Optional SAF callbacks are NOT params — the launchers live
 * here so the host only mounts the composable:
 * - Export: `ActivityResultContracts.CreateDocument("application/zip")`
 *   writes BackupZipEngine bytes straight to the user-picked Uri.
 * - Export fallback (no SAF result / user cancels picker): "Share backup"
 *   row re-exports into cacheDir and shares via the existing FileProvider
 *   (`<package>.fileprovider`, res/xml/file_paths.xml already covers
 *   cache-path "." — no new xml needed).
 * - Import: `ActivityResultContracts.OpenDocument()` → copies the picked
 *   zip to cacheDir, then stages behind a confirm dialog; only "Restore"
 *   calls [BackupZipEngine.importBackup] with `confirmOverwrite = true`.
 *
 * Storage section: real recursive sizes from
 * [BackupZipEngine.storageBreakdown]; each clearable row's "Clear" opens a
 * confirm dialog, deletes only that dir's CONTENTS (dir kept,
 * [BackupZipEngine.clearSection]), and reports freed bytes.
 *
 * The pre-existing FeaturePages `BackupPage` + [BackupEngine] JSON-local
 * backups are untouched and still mounted by the host; this screen is the
 * portable-zip counterpart. Host decides whether to replace or coexist.
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalShiinaColors.current

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var sections by remember { mutableStateOf<List<BackupZipEngine.StorageSection>>(emptyList()) }
    var pendingImportZip by remember { mutableStateOf<File?>(null) }
    var pendingClear by remember { mutableStateOf<BackupZipEngine.StorageSection?>(null) }
    var lastExportCacheFile by remember { mutableStateOf<File?>(null) }

    fun refreshSections() {
        scope.launch(Dispatchers.IO) {
            val list = withContext(Dispatchers.IO) { BackupZipEngine.storageBreakdown(context) }
            withContext(Dispatchers.Main) { sections = list }
        }
    }
    LaunchedEffect(context) { refreshSections() }

    fun reportExport(outcome: BackupZipEngine.ExportOutcome) {
        val zip = outcome.zipFile
        message = when {
            zip != null -> buildString {
                append("Backup written: ${zip.name} (${humanBackupBytes(zip.length())}).\n")
                append("Included: ${outcome.included.size} file(s).")
                if (outcome.sealedIncluded.isNotEmpty()) {
                    append("\nSealed memory included (encrypted, opens only with this phone's key): ")
                    append(outcome.sealedIncluded.joinToString(", "))
                }
                if (outcome.excluded.isNotEmpty()) {
                    append("\nNot included:\n")
                    append(outcome.excluded.joinToString("\n") { "• ${it.first} — ${it.second}" })
                }
            }
            else -> "Export failed: ${outcome.error ?: "nothing was written"}." +
                outcome.excluded.joinToString(prefix = "\nNot included:\n", separator = "\n") { "• ${it.first} — ${it.second}" }
        }
    }

    // SAF CreateDocument: engine writes to cacheDir first, bytes stream to Uri.
    val createDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri == null) {
            message = "Export cancelled — nothing was written."
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch(Dispatchers.IO) {
            val outcome = withContext(Dispatchers.IO) {
                BackupZipEngine.exportBackup(context, context.cacheDir)
            }
            val zip = outcome.zipFile
            val copyError = if (zip != null) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        zip.inputStream().use { it.copyTo(out) }
                    } ?: error("no output stream for picked destination")
                }.exceptionOrNull()?.message
            } else null
            withContext(Dispatchers.Main) {
                busy = false
                if (copyError != null) {
                    message = "Export reached the picker but writing failed: $copyError"
                } else if (zip != null) {
                    lastExportCacheFile = zip
                    reportExport(outcome)
                } else {
                    reportExport(outcome)
                }
                refreshSections()
            }
        }
    }

    // SAF OpenDocument for import: copy to cacheDir, hold behind confirm.
    val openDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch(Dispatchers.IO) {
            val copied = runCatching {
                val dest = File(context.cacheDir, "import-${UUID.randomUUID().toString().take(8)}.zip")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                } ?: error("no input stream for picked file")
                dest
            }.getOrNull()
            withContext(Dispatchers.Main) {
                busy = false
                if (copied != null && copied.isFile && copied.length() > 0L) {
                    pendingImportZip = copied
                } else {
                    message = "Import failed: the picked file could not be copied."
                }
            }
        }
    }

    PlainPage(title = "Backup & restore", onBack = onBack) {
        GroupLabel("Portable backup (.zip)")
        GroupCard {
            ListRow(
                title = if (busy) "Working…" else "Export backup",
                subtitle = "Zip of conversations, projects, tasks, notifications and sealed memory. Pick where it goes.",
                first = true, chevron = false, enabled = !busy,
                onClick = {
                    if (!busy) {
                        val name = "shiina-backup-" +
                            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".zip"
                        runCatching { createDocLauncher.launch(name) }
                            .onFailure { message = "Export picker unavailable: ${it.message}" }
                    }
                },
            )
            ListRow(
                title = "Share backup",
                subtitle = "Same zip, written to cache and shared via the system chooser (FileProvider).",
                chevron = false, enabled = !busy,
                onClick = {
                    if (!busy) {
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val outcome = BackupZipEngine.exportBackup(context, context.cacheDir)
                            val zip = outcome.zipFile
                            val shared = zip != null && shareBackupFile(context, zip)
                            withContext(Dispatchers.Main) {
                                busy = false
                                if (zip != null) lastExportCacheFile = zip
                                message = when {
                                    shared -> "Backup shared: ${zip!!.name}."
                                    zip != null -> "Backup written to cache (${zip.name}) but the share chooser failed."
                                    else -> "Export failed: ${outcome.error ?: "nothing was written"}"
                                }
                                refreshSections()
                            }
                        }
                    }
                },
            )
            ListRow(
                title = "Import backup",
                subtitle = "Pick a Shiina .zip. Nothing is overwritten until you confirm; sha256 is verified first.",
                chevron = false, enabled = !busy,
                onClick = {
                    if (!busy) {
                        runCatching {
                            openDocLauncher.launch(
                                arrayOf("application/zip", "application/octet-stream", "*/*"),
                            )
                        }.onFailure { message = "Import picker unavailable: ${it.message}" }
                    }
                },
            )
        }
        if (message != null) {
            Text(
                message!!, style = ShiinaType.Caption, color = colors.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        if (lastExportCacheFile != null) {
            Text(
                "Last export in cache: ${lastExportCacheFile!!.name} (${humanBackupBytes(lastExportCacheFile!!.length())})",
                style = ShiinaType.Caption, color = colors.ink3,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        Spacer(Modifier.height(8.dp))
        GroupLabel("Storage on this phone")
        GroupCard {
            if (sections.isEmpty()) {
                ListRow("Measuring…", chevron = false, first = true)
            } else {
                sections.forEachIndexed { idx, s ->
                    val clearable = s.clearableRelativeDir != null || s.isCache
                    ListRow(
                        title = s.label,
                        subtitle = s.path,
                        value = humanBackupBytes(s.bytes),
                        chevron = false, first = idx == 0, enabled = !busy,
                        trailing = if (clearable && s.bytes > 0L) {
                            {
                                Text(
                                    "Clear", style = ShiinaType.Caption, color = colors.bad,
                                    modifier = Modifier.clickable(enabled = !busy) { pendingClear = s }.padding(6.dp),
                                )
                            }
                        } else {
                            {}
                        },
                    )
                }
            }
        }
        FooterNote(
            "Sealed memory travels encrypted — it opens only with this phone's keystore key. " +
                "Provider API keys and proxy-carrying settings are never put in the zip.",
        )
        // Keep the primary action reachable at page bottom too (plain-list convention).
        Spacer(Modifier.height(4.dp))
        ShiinaButton("Export backup", {
            if (!busy) {
                val name = "shiina-backup-" +
                    SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".zip"
                runCatching { createDocLauncher.launch(name) }
                    .onFailure { message = "Export picker unavailable: ${it.message}" }
            }
        }, large = false)
    }

    // Import confirm: the engine re-verifies manifest+sha256 before swapping.
    val importZip = pendingImportZip
    if (importZip != null) {
        AlertDialog(
            onDismissRequest = { pendingImportZip = null; importZip.delete() },
            title = { Text("Restore this backup?", style = ShiinaType.BodyStrong, color = colors.ink) },
            text = {
                Text(
                    "Restoring overwrites the live conversations, projects, tasks, notifications and settings " +
                        "snapshot in ${importZip.name} (${humanBackupBytes(importZip.length())}). " +
                        "The zip's manifest and sha256 are verified before anything changes. Continue?",
                    style = ShiinaType.Caption, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingImportZip = null
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        val report = BackupZipEngine.importBackup(context, importZip, confirmOverwrite = true)
                        importZip.delete()
                        withContext(Dispatchers.Main) {
                            busy = false
                            message = buildString {
                                if (!report.verified) {
                                    append("Restore refused: ${report.refusedReason ?: "verification failed"}. Nothing was changed.")
                                } else {
                                    append("Restored ${report.okCount} file(s), ${report.failCount} failed.")
                                    if (report.results.isNotEmpty()) {
                                        append("\n")
                                        append(report.results.joinToString("\n") { r ->
                                            if (r.ok) "• OK ${r.path}" else "• FAIL ${r.path} — ${r.detail}"
                                        })
                                    }
                                    if (report.skippedSealed.isNotEmpty()) {
                                        append("\nSkipped (not sealed): ${report.skippedSealed.joinToString(", ")}")
                                    }
                                    if (report.skippedKeys.isNotEmpty()) {
                                        append("\nDropped media service keys (could not be re-sealed here): ${report.skippedKeys.joinToString(", ")}")
                                    }
                                    append("\nRestart Shiina to reload restored data everywhere.")
                                }
                            }
                            refreshSections()
                        }
                    }
                }) { Text("Restore", color = colors.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportZip = null; importZip.delete() }) {
                    Text("Cancel", color = colors.ink)
                }
            },
        )
    }

    val clearTarget = pendingClear
    if (clearTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingClear = null },
            title = { Text("Clear ${clearTarget.label}?", style = ShiinaType.BodyStrong, color = colors.ink) },
            text = {
                Text(
                    "Deletes everything inside ${clearTarget.path} (${humanBackupBytes(clearTarget.bytes)}). " +
                        "The folder itself stays. This cannot be undone.",
                    style = ShiinaType.Caption, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingClear = null
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        val freed = BackupZipEngine.clearSection(context, clearTarget)
                        withContext(Dispatchers.Main) {
                            busy = false
                            message = "Cleared ${clearTarget.label} — freed ${humanBackupBytes(freed)}."
                            refreshSections()
                        }
                    }
                }) { Text("Clear", color = colors.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingClear = null }) {
                    Text("Cancel", color = colors.ink)
                }
            },
        )
    }
}

private fun humanBackupBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
    else -> "${bytes / (1024 * 1024 * 1024)} GB"
}

/**
 * Shares [file] (must live under a FileProvider root — cacheDir qualifies via
 * the existing `<cache-path path=".">`) with a read grant. False if no
 * provider URI could be minted; never fakes success.
 */
private fun shareBackupFile(context: Context, file: File): Boolean {
    val uri = runCatching {
        FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    }.getOrNull() ?: return false
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(intent, "Share backup").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
