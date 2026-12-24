package com.example.shiina.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.files.formatBytes
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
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
 * Backup hub (checklist #90/#91) — the ONE Backup page. Both former pages
 * mount here now: the settings `Backup & data` row and the former
 * `Portable backup` (`BACKUP_ZIP`) feature key, which survives as an alias
 * so deep links keep resolving; only the mount changed.
 *
 * One scroll, top to bottom:
 * 1. RestoreGate pending banner (a completed zip restore still waits on
 *    the host follow-up — re-enter keys sealed to the old keystore, then
 *    clear) — visible from either entry point, cleared in place.
 * 2. [PortableBackupSection]: the portable-zip engine — Export (SAF
 *    CreateDocument), Share (cache + FileProvider chooser), Import (SAF
 *    OpenDocument → staged → confirm dialog → [BackupZipEngine.importBackup]
 *    with `confirmOverwrite = true`; sha256 verified inside the engine
 *    before anything changes).
 * 3. [LocalBackupsSection]: the local JSON engine — Create backup, the
 *    list (Restore / Delete per entry).
 * 4. [BackupStorageSection]: on-phone storage sizes with per-section
 *    Clear behind its own confirm — its own section, not mixed with the
 *    backup jobs, and it does not merge the two engines' storage.
 *
 * Both restore paths go through the one [RestoreOverwriteDialog]: same
 * title, same red Restore action, same overwrite-first body copy. The
 * portable path additionally states the sha256 gate, and the engine
 * refuses (`confirmOverwrite = false`, manifest/sha256 mismatch) before
 * touching live data — see `BackupZipEngine.importBackup`.
 *
 * Formats are untouched and byte-compatible: local backups stay one JSON
 * document per backup in `filesDir/backups/` ([BackupEngine]); portable
 * backups stay the `.zip` + manifest/sha256 ([BackupZipEngine]). Sealed
 * memory travels encrypted in both (ciphertext copied verbatim, opens
 * only with this phone's keystore key); provider API keys and
 * proxy-carrying settings are never put in the zip. No new persistence
 * keys, files, or formats.
 *
 * [BackupScreen] is retained as an alias mounting this hub for any
 * caller still referencing the portable-zip screen directly.
 */
@Composable
fun BackupHubRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current

    var restorePending by remember(context) { mutableStateOf(RestoreGate.needsRestore(context)) }
    var restoreTick by remember { mutableStateOf(0) }

    // Re-read the gate on every resume: a zip restore (or its clear)
    // happens here, in the engine, or at boot — the banner must tell the
    // truth whichever way the flag last changed.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                restorePending = RestoreGate.needsRestore(context)
                restoreTick++
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    PlainPage(title = "Backup & data", onBack = onBack) {
        if (restorePending) {
            GroupLabel("Restored backup needs attention")
            GroupCard {
                ListRow(
                    "Portable backup restored",
                    subtitle = "A zip restore finished and is waiting for you to confirm the follow-up (re-enter provider keys sealed to the old keystore, then clear).",
                    chevron = false, first = true,
                    trailing = {
                        Text(
                            "Clear", style = ShiinaType.Caption, color = c.accent,
                            modifier = Modifier.clickable {
                                RestoreGate.clearPending(context)
                                restorePending = false
                                restoreTick++
                            }.padding(6.dp),
                        )
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        @Suppress("UNUSED_EXPRESSION") restoreTick

        PortableBackupSection(
            onRestored = {
                restorePending = RestoreGate.needsRestore(context)
                restoreTick++
            },
        )

        Spacer(Modifier.height(12.dp))
        EncryptedBackupSection(
            onRestored = {
                restorePending = RestoreGate.needsRestore(context)
                restoreTick++
            },
        )

        Spacer(Modifier.height(12.dp))
        LocalBackupsSection()

        Spacer(Modifier.height(12.dp))
        BackupStorageSection()

        FooterNote(
            "Sealed memory travels encrypted — it opens only with this phone's keystore key. " +
                "Provider API keys and proxy-carrying settings are never put in the zip. " +
                "Nothing is overwritten until you confirm a restore.",
        )
    }
}

/**
 * Portable-zip section ([BackupZipEngine]): Export / Share / Import.
 * Export writes `ActivityResultContracts.CreateDocument("application/zip")`
 * bytes straight to the user-picked Uri (the engine writes to cacheDir
 * first); Share re-exports into cacheDir and shares via the existing
 * FileProvider (`<package>.fileprovider`, res/xml/file_paths.xml already
 * covers cache-path "." — no new xml). Import copies the picked zip to
 * cacheDir and stages it behind the shared restore-confirm dialog; only
 * the dialog's Restore calls [BackupZipEngine.importBackup] with
 * `confirmOverwrite = true`, and the engine re-verifies manifest+sha256
 * before swapping anything.
 *
 * Emits into the hub's scroll column; the hub owns the [PlainPage].
 */
@Composable
fun PortableBackupSection(onRestored: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalShiinaColors.current

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingImportZip by remember { mutableStateOf<File?>(null) }
    var lastExportCacheFile by remember { mutableStateOf<File?>(null) }

    fun reportExport(
        outcome: BackupZipEngine.ExportOutcome,
        exportedName: String? = outcome.zipFile?.name,
        exportedBytes: Long = outcome.zipFile?.length() ?: 0L,
    ) {
        val zip = outcome.zipFile
        message = when {
            zip != null -> buildString {
                append("Backup written: ${exportedName ?: zip.name} (${humanBackupBytes(exportedBytes)}).\n")
                append("Included: ${outcome.included.size} file(s).")
                if (outcome.sealedIncluded.isNotEmpty()) {
                    append("\nSealed memory included (encrypted, opens only with this phone's key): ")
                    append(outcome.sealedIncluded.joinToString(", "))
                }
                if (outcome.included.contains(com.example.shiina.backup.BackupZipEngine.MEDIA_KEYS_ENTRY)) {
                    append("\nWarning: media service keys are included in PLAINTEXT in this unencrypted zip — anyone with the file can read them. Use an encrypted backup to protect them.")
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
            // IMP-057: the cacheDir zip is only a staging temp for the SAF copy.
            // Delete it in finally on both success and failure so no export ZIP
            // leaks in cacheDir; on failure the user retries, and the engine
            // already deletes half-written zips on its own failures.
            val exportedName = zip?.name
            val exportedBytes = zip?.length() ?: 0L
            val copyError = try {
                if (zip != null) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            zip.inputStream().use { it.copyTo(out) }
                        } ?: error("no output stream for picked destination")
                    }.exceptionOrNull()?.message
                } else null
            } finally {
                zip?.delete()
            }
            withContext(Dispatchers.Main) {
                busy = false
                if (copyError != null) {
                    message = "Export reached the picker but writing failed: $copyError"
                } else if (zip != null) {
                    reportExport(outcome, exportedName, exportedBytes)
                } else {
                    reportExport(outcome)
                }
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

    GroupLabel("Portable file (.zip)")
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
                        // IMP-057: NOT deleted here, unlike the SAF paths — shareBackupFile
                        // hands a FileProvider URI to another app via the system chooser,
                        // which reads the cache file asynchronously after this returns.
                        // Deleting now would break the share; it stays tracked below as
                        // lastExportCacheFile and is overwritten on the next export.
                        val shared = zip != null && shareBackupFile(context, zip)
                        withContext(Dispatchers.Main) {
                            busy = false
                            if (zip != null) lastExportCacheFile = zip
                            message = when {
                                shared -> "Backup shared: ${zip!!.name}."
                                zip != null -> "Backup written to cache (${zip.name}) but the share chooser failed."
                                else -> "Export failed: ${outcome.error ?: "nothing was written"}"
                            }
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

    // Import confirm: the one shared restore-confirm pattern. The engine
    // re-verifies manifest+sha256 before swapping; a refused zip changes
    // nothing (verified=false) and says so.
    val importZip = pendingImportZip
    if (importZip != null) {
        RestoreOverwriteDialog(
            title = "Restore this backup?",
            body = "Restoring overwrites the live conversations, projects, tasks, notifications and settings " +
                "snapshot in ${importZip.name} (${humanBackupBytes(importZip.length())}). " +
                "The zip's manifest and sha256 are verified before anything changes. Continue?",
            onDismiss = { pendingImportZip = null; importZip.delete() },
            onConfirm = {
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
                        if (report.verified) onRestored()
                    }
                }
            },
        )
    }
}

/**
 * IMP-175 encrypted section: Export encrypted (.shiinabak, passphrase) /
 * Import encrypted (passphrase → decrypt → the SAME confirm + zip engine
 * as the plain path; a wrong passphrase refuses before anything changes)
 * plus the scheduled auto-backup toggle (Daily/Weekly; the passphrase is
 * stored sealed and only used by the host drain on app start).
 */
@Composable
fun EncryptedBackupSection(onRestored: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalShiinaColors.current

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var askExportPass by remember { mutableStateOf(false) }
    var exportPass by remember { mutableStateOf("") }
    var exportPass2 by remember { mutableStateOf("") }
    var pendingImport by remember { mutableStateOf<File?>(null) }
    var importPass by remember { mutableStateOf("") }
    // IMP-175: after a correct passphrase the decrypted zip waits behind the
    // SAME RestoreOverwriteDialog as the plain path — confirming the
    // passphrase is not, by itself, permission to overwrite live data.
    var pendingZipImport by remember { mutableStateOf<File?>(null) }
    var schedule by remember(context) { mutableStateOf(EncryptedBackupScheduler.load(context)) }
    var schedulePass by remember { mutableStateOf("") }

    fun reportOutcome(
        outcome: BackupZipEngine.ExportOutcome,
        what: String,
        exportedName: String? = outcome.zipFile?.name,
        exportedBytes: Long = outcome.zipFile?.length() ?: 0L,
    ) {
        val f = outcome.zipFile
        message = when {
            f != null -> buildString {
                append("$what written: ${exportedName ?: f.name} (${humanBackupBytes(exportedBytes)}).")
                append("\nIncluded: ${outcome.included.size} file(s).")
                if (outcome.sealedIncluded.isNotEmpty()) {
                    append("\nSealed memory included (encrypted, opens only with this phone's key): ")
                    append(outcome.sealedIncluded.joinToString(", "))
                }
                if (outcome.portableSealedIncluded.isNotEmpty()) {
                    append("\nCross-device sealed data included (opened here, carried re-sealed under the passphrase in this backup; a new phone re-seals it under its own key): ")
                    append(outcome.portableSealedIncluded.joinToString(", "))
                }
                if (outcome.included.contains(com.example.shiina.backup.BackupZipEngine.MEDIA_KEYS_ENTRY)) {
                    append("\nWarning: media service keys are included in PLAINTEXT in this unencrypted zip — anyone with the file can read them. Use an encrypted backup to protect them.")
                }
                if (outcome.excluded.isNotEmpty()) {
                    append("\nNot included:\n")
                    append(outcome.excluded.joinToString("\n") { "• ${it.first} — ${it.second}" })
                }
            }
            else -> "$what failed: ${outcome.error ?: "nothing was written"}." +
                outcome.excluded.joinToString(prefix = "\nNot included:\n", separator = "\n") { "• ${it.first} — ${it.second}" }
        }
    }

    // SAF CreateDocument for the encrypted export (engine output is .shiinabak).
    val createEncLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        if (uri == null) {
            message = "Export cancelled — nothing was written."
            return@rememberLauncherForActivityResult
        }
        val pass = exportPass.toCharArray()
        busy = true
        scope.launch(Dispatchers.IO) {
            val outcome = EncryptedBackup.exportEncrypted(context, context.cacheDir, pass)
            pass.fill('\u0000')
            val f = outcome.zipFile
            // IMP-057: same staging-temp cleanup as the plain SAF export.
            val exportedName = f?.name
            val exportedBytes = f?.length() ?: 0L
            val copyError = try {
                if (f != null) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            f.inputStream().use { it.copyTo(out) }
                        } ?: error("no output stream for picked destination")
                    }.exceptionOrNull()?.message
                } else null
            } finally {
                f?.delete()
            }
            withContext(Dispatchers.Main) {
                busy = false
                exportPass = ""; exportPass2 = ""; askExportPass = false
                if (copyError != null) {
                    message = "Export reached the picker but writing failed: $copyError"
                } else {
                    reportOutcome(outcome, "Encrypted backup", exportedName, exportedBytes)
                }
            }
        }
    }

    // SAF OpenDocument for the encrypted import: copy picked bytes to cache,
    // hold behind the passphrase + confirm dialogs.
    val openEncLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch(Dispatchers.IO) {
            val copied = runCatching {
                val dest = File(context.cacheDir, "import-enc-${UUID.randomUUID().toString().take(8)}.shiinabak")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                } ?: error("no input stream for picked file")
                dest
            }.getOrNull()
            withContext(Dispatchers.Main) {
                busy = false
                if (copied != null && copied.isFile && copied.length() > 0L) {
                    pendingImport = copied
                } else {
                    message = "Import failed: the picked file could not be copied."
                }
            }
        }
    }

    GroupLabel("Encrypted backup (.shiinabak)")
    GroupCard {
        ListRow(
            title = if (busy) "Working…" else "Export encrypted backup",
            subtitle = "Same portable zip, wrapped with your passphrase (PBKDF2 + AES-GCM). Pick where the .shiinabak goes.",
            first = true, chevron = false, enabled = !busy,
            onClick = { if (!busy) askExportPass = true },
        )
        ListRow(
            title = "Import encrypted backup",
            subtitle = "Pick a .shiinabak, enter its passphrase, confirm the restore. A wrong passphrase changes nothing.",
            chevron = false, enabled = !busy,
            onClick = {
                if (!busy) {
                    runCatching {
                        openEncLauncher.launch(arrayOf("*/*"))
                    }.onFailure { message = "Import picker unavailable: ${it.message}" }
                }
            },
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Scheduled auto-backup", style = ShiinaType.Body, color = colors.ink)
                Text(
                    "Produces an encrypted backup on this phone at the chosen interval (saved under Backups on this phone). The passphrase is sealed on-device and only used when the app opens after it is due.",
                    style = ShiinaType.Caption, color = colors.ink3,
                )
                if (schedule.lastFileName != null || schedule.lastRunAtMs > 0) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Last: ${schedule.lastFileName ?: "—"}" +
                            if (schedule.lastRunAtMs > 0) " · " +
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(schedule.lastRunAtMs)) else "",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                }
            }
            ShiinaSwitch(
                checked = schedule.enabled,
                onCheckedChange = { on ->
                    val armed = EncryptedBackupScheduler.save(
                        context, on, schedule.intervalMs,
                        if (on && schedulePass.isBlank()) null else schedulePass.toCharArray(),
                    )
                    schedule = EncryptedBackupScheduler.load(context)
                    schedulePass = ""
                    message = when {
                        on && armed != null -> "Scheduled auto-backup on; next run " +
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(armed)) + "."
                        on -> "Scheduled auto-backup on (no passphrase stored yet — set one below, or the drain will skip)."
                        else -> "Scheduled auto-backup off."
                    }
                },
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            SelectChip("Daily", schedule.intervalMs == EncryptedBackupScheduler.INTERVAL_DAY_MS) {
                EncryptedBackupScheduler.save(context, schedule.enabled, EncryptedBackupScheduler.INTERVAL_DAY_MS, schedulePass.ifBlank { null }?.toCharArray())
                schedule = EncryptedBackupScheduler.load(context)
                schedulePass = ""
            }
            Spacer(Modifier.width(8.dp))
            SelectChip("Weekly", schedule.intervalMs == EncryptedBackupScheduler.INTERVAL_WEEK_MS) {
                EncryptedBackupScheduler.save(context, schedule.enabled, EncryptedBackupScheduler.INTERVAL_WEEK_MS, schedulePass.ifBlank { null }?.toCharArray())
                schedule = EncryptedBackupScheduler.load(context)
                schedulePass = ""
            }
        }
        BackupPasswordField("Auto-backup passphrase (sealed on this device)", schedulePass) { schedulePass = it }
        Text(
            "Leave blank to keep the stored one. Setting a new one replaces it.",
            style = ShiinaType.Caption, color = colors.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        )
        Spacer(Modifier.height(6.dp))
    }
    if (message != null) {
        Text(
            message!!, style = ShiinaType.Caption, color = colors.ink2,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }

    if (askExportPass) {
        AlertDialog(
            onDismissRequest = { askExportPass = false; exportPass = ""; exportPass2 = "" },
            title = { Text("Passphrase for this backup") },
            text = {
                Column {
                    Text(
                        "You will need exactly this passphrase to restore on any phone. There is no recovery if it is lost.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    BackupPasswordField("Passphrase", exportPass) { exportPass = it }
                    BackupPasswordField("Repeat passphrase", exportPass2) { exportPass2 = it }
                    if (exportPass.isNotEmpty() && exportPass != exportPass2) {
                        Text("Passphrases do not match.", style = ShiinaType.Caption, color = colors.bad)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = exportPass.length >= 8 && exportPass == exportPass2,
                    onClick = {
                        val name = "shiina-backup-" +
                            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + EncryptedBackup.EXTENSION
                        runCatching { createEncLauncher.launch(name) }
                            .onFailure { message = "Export picker unavailable: ${it.message}" }
                    },
                ) { Text("Export", color = colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { askExportPass = false; exportPass = ""; exportPass2 = "" }) { Text("Cancel") }
            },
        )
    }

    val encFile = pendingImport
    if (encFile != null) {
        AlertDialog(
            onDismissRequest = { pendingImport = null; importPass = ""; encFile.delete() },
            title = { Text("Passphrase for ${encFile.name}") },
            text = {
                Column {
                    Text(
                        "Enter the passphrase this backup was exported with. A wrong passphrase is refused cleanly — nothing is restored.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    BackupPasswordField("Passphrase", importPass) { importPass = it }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = importPass.isNotEmpty(),
                    onClick = {
                        val pass = importPass.toCharArray()
                        importPass = ""
                        pendingImport = null
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val bytes = encFile.readBytes()
                            val (zipFile, reason) = EncryptedBackup.decryptToZipFile(bytes, pass, context.cacheDir)
                            pass.fill('\u0000')
                            encFile.delete()
                            if (zipFile == null) {
                                withContext(Dispatchers.Main) {
                                    busy = false
                                    message = "Restore refused: ${reason ?: "wrong passphrase"}. Nothing was changed."
                                }
                                return@launch
                            }
                            // Correct passphrase only proves possession; the
                            // SAME overwrite-confirm dialog as the plain path
                            // gates the actual restore (IMP-175 gap fix).
                            withContext(Dispatchers.Main) {
                                busy = false
                                pendingZipImport = zipFile
                            }
                        }
                    },
                ) { Text("Restore", color = colors.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingImport = null; importPass = ""; encFile.delete() }) { Text("Cancel") }
            },
        )
    }

    // Decrypted-zip confirm: same RestoreOverwriteDialog and same engine
    // call as the plain import, plus requiresEncryptedEnvelope so the
    // (decrypted-only) portable-sealed entries may re-seal here.
    val zipToRestore = pendingZipImport
    if (zipToRestore != null) {
        RestoreOverwriteDialog(
            title = "Restore this encrypted backup?",
            body = "Restoring overwrites the live conversations, projects, tasks, notifications and settings " +
                "snapshot in ${zipToRestore.name} (${humanBackupBytes(zipToRestore.length())}). " +
                "The zip's manifest and sha256 are verified before anything changes, and sealed memory " +
                "is re-sealed with this phone's own key. Continue?",
            onDismiss = { pendingZipImport = null; zipToRestore.delete() },
            onConfirm = {
                pendingZipImport = null
                busy = true
                scope.launch(Dispatchers.IO) {
                    val report = BackupZipEngine.importBackup(
                        context, zipToRestore, confirmOverwrite = true,
                        requiresEncryptedEnvelope = true,
                    )
                    zipToRestore.delete()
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
                        if (report.verified) onRestored()
                    }
                }
            },
        )
    }
}

/** Password field matching the hub's text fields (BasicTextField + fill). */
@Composable
private fun BackupPasswordField(label: String, value: String, onChange: (String) -> Unit) {
    val colors = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(label, style = ShiinaType.Caption, color = colors.ink3)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            textStyle = ShiinaType.Body.copy(color = colors.ink),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.fillMaxWidth().clip(
                androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
            ).background(colors.fill).padding(horizontal = 10.dp, vertical = 10.dp),
        )
    }
}

/**
 * On-this-phone section ([BackupEngine]): the local JSON backups in
 * `filesDir/backups/` — Create backup, then per entry Restore (through
 * the shared [RestoreOverwriteDialog]) and Delete (its own confirm).
 *
 * Emits into the hub's scroll column; the hub owns the [PlainPage].
 */
@Composable
fun LocalBackupsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalShiinaColors.current

    var backups by remember(context) { mutableStateOf<List<BackupInfo>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingRestore by remember { mutableStateOf<BackupInfo?>(null) }
    var pendingDelete by remember { mutableStateOf<BackupInfo?>(null) }

    fun refresh() {
        scope.launch(Dispatchers.IO) {
            val list = withContext(Dispatchers.IO) { BackupEngine.list(context) }
            withContext(Dispatchers.Main) { backups = list }
        }
    }
    LaunchedEffect(context) { refresh() }

    GroupLabel("On this phone")
    GroupCard {
        if (backups.isEmpty()) {
            ListRow("No backups yet", subtitle = "Create one below; it stores conversations, settings and sealed memory on this device.", chevron = false, first = true)
        } else {
            backups.forEachIndexed { idx, b ->
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(b.createdAtMs))
                ListRow(
                    b.name,
                    subtitle = "$stamp · ${b.conversationCount} conversations · ${humanBackupBytes(b.sizeBytes)}" +
                        if (b.hasEncryptedMemory) " · sealed memory included" else "",
                    value = if (busy) "…" else null,
                    chevron = false, first = idx == 0,
                    trailing = {
                        Row {
                            Text(
                                "Restore", style = ShiinaType.Caption, color = colors.accent,
                                modifier = Modifier.clickable(enabled = !busy) { pendingRestore = b }.padding(6.dp),
                            )
                            Text(
                                "Delete", style = ShiinaType.Caption, color = colors.bad,
                                modifier = Modifier.clickable(enabled = !busy) { pendingDelete = b }.padding(6.dp),
                            )
                        }
                    },
                )
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    ShiinaButton("Create backup", {
        if (!busy) {
            busy = true
            scope.launch(Dispatchers.IO) {
                val info = withContext(Dispatchers.IO) { BackupEngine.export(context) }
                withContext(Dispatchers.Main) {
                    busy = false
                    message = if (info != null) "Backup saved: ${info.name}" else "Backup failed; nothing was written."
                    refresh()
                }
            }
        }
    }, large = false)
    if (message != null) {
        Spacer(Modifier.height(8.dp))
        Text(message!!, style = ShiinaType.Caption, color = colors.ink2, modifier = Modifier.padding(horizontal = 16.dp))
    }
    FooterNote("Backups stay in app storage (filesDir/backups). Sealed memory travels encrypted — it opens only with this phone's keystore key.")

    val restoreTarget = pendingRestore
    if (restoreTarget != null) {
        RestoreOverwriteDialog(
            title = restoreTarget.name,
            body = "Restoring replaces the current conversations and settings with this backup (${restoreTarget.conversationCount} conversations). Sealed memory files in the backup are written back encrypted. Continue?",
            onDismiss = { pendingRestore = null },
            onConfirm = {
                pendingRestore = null
                busy = true
                scope.launch(Dispatchers.IO) {
                    val ok = withContext(Dispatchers.IO) { BackupEngine.import(context, restoreTarget.name) }
                    withContext(Dispatchers.Main) {
                        busy = false
                        message = if (ok) "Restored ${restoreTarget.name}." else "Restore failed; the backup file was not readable."
                        refresh()
                    }
                }
            },
        )
    }
    val deleteTarget = pendingDelete
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(deleteTarget.name, style = ShiinaType.BodyStrong, color = colors.ink) },
            text = {
                Text(
                    "Delete this backup file from this phone? This cannot be undone.",
                    style = ShiinaType.Caption, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch(Dispatchers.IO) {
                        withContext(Dispatchers.IO) { BackupEngine.delete(context, deleteTarget.name) }
                        withContext(Dispatchers.Main) { refresh() }
                    }
                }) { Text("Delete", color = colors.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = colors.ink)
                }
            },
        )
    }
}

/**
 * Storage section: real recursive sizes from
 * [BackupZipEngine.storageBreakdown] over this phone's files; each
 * clearable row's "Clear" opens a confirm dialog, deletes only that
 * dir's CONTENTS (dir kept, [BackupZipEngine.clearSection]), and reports
 * freed bytes. Kept as its own section — storage clearing is not a
 * backup job, and clearing never merges or moves either engine's files.
 *
 * Emits into the hub's scroll column; the hub owns the [PlainPage].
 */
@Composable
fun BackupStorageSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalShiinaColors.current

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var sections by remember { mutableStateOf<List<BackupZipEngine.StorageSection>>(emptyList()) }
    var pendingClear by remember { mutableStateOf<BackupZipEngine.StorageSection?>(null) }

    fun refreshSections() {
        scope.launch(Dispatchers.IO) {
            val list = withContext(Dispatchers.IO) { BackupZipEngine.storageBreakdown(context) }
            withContext(Dispatchers.Main) { sections = list }
        }
    }
    LaunchedEffect(context) { refreshSections() }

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
    if (message != null) {
        Text(
            message!!, style = ShiinaType.Caption, color = colors.ink2,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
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

/**
 * The one restore-confirm pattern for both backup engines (checklist
 * #90): same dialog, same red Restore action, same overwrite-first body
 * copy shape. The portable path puts the manifest/sha256 gate in its
 * [body]; the engine still refuses unverified zips before swapping, so
 * the dialog is the human gate and the engine is the machine gate.
 */
@Composable
private fun RestoreOverwriteDialog(
    title: String,
    body: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalShiinaColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = ShiinaType.BodyStrong, color = colors.ink) },
        text = {
            Text(body, style = ShiinaType.Caption, color = colors.ink2)
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Restore", color = colors.bad) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.ink)
            }
        },
    )
}

/**
 * Retained alias (checklist #90/#91): the former portable-zip screen.
 * Mounts the one Backup hub so the old name, the `BACKUP_ZIP` feature
 * key, and any direct caller land on the same page as `Backup & data`.
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    BackupHubRoot(onBack)
}

// IMP-057: delegate to the shared FileViewerScreen formatter so MB/GB keep
// decimals ("%.1f MB" / "%.2f GB") instead of truncating via integer division.
private fun humanBackupBytes(bytes: Long): String = formatBytes(bytes)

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
