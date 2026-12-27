package com.example.shiina.settings

import androidx.compose.foundation.clickable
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
import com.example.shiina.backup.BackupZipEngine
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * IMP-199: per-category quota display + manual cleanup. Sizes are measured
 * live ([BackupZipEngine.dirBytes]); cleanup asks first, deletes only the
 * chosen category's contents, and reports measured freed bytes. Voice
 * packs and sandbox are shown for quota only — never listed for eviction.
 */
@Composable
fun StorageCleanupRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { StorageQuotaPrefs(context) }
    val colors = LocalShiinaColors.current
    var categories by remember { mutableStateOf<List<StorageBreakdown.Category>>(emptyList()) }
    var pendingClear by remember { mutableStateOf<StorageBreakdown.Category?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { StorageBreakdown.categories(context, prefs) }
            categories = list
        }
    }
    LaunchedEffect(context) { refresh() }

    PlainPage(title = "Storage & cache", onBack = onBack) {
        GroupLabel("Storage & cache")
        GroupCard(note = "Sizes are measured on this phone. Quotas only warn — cleanup is always manual, asks first, and frees space immediately.") {
            if (categories.isEmpty()) {
                ListRow("Measuring…", chevron = false, first = true)
            } else {
                categories.forEachIndexed { idx, cat ->
                    val value = StorageBreakdown.humanBytes(cat.bytes)
                    val tone = if (cat.overQuota) ValueTone.Bad else ValueTone.Plain
                    ListRow(
                        title = cat.label,
                        subtitle = "${cat.pct}% of ${cat.quotaMb} MB quota",
                        value = value, valueTone = tone,
                        first = idx == 0, chevron = false,
                        trailing = if (cat.clearable && cat.bytes > 0L) {
                            {
                                Text(
                                    "Clear", style = ShiinaType.Caption, color = colors.bad,
                                    modifier = Modifier.clickable(enabled = !busy) { pendingClear = cat }.padding(6.dp),
                                )
                            }
                        } else {
                            {}
                        },
                    )
                }
            }
        }
        FooterNote("Tap Clear on a regenerable category (run recordings, source pixels, browser cache, cached APKs) to delete its contents; the folder itself is kept. Sandbox rootfs and voice packs are never cleared from here — they are your files and downloads.")
        if (note != null) {
            FooterNote(note!!)
        }
        GroupLabel("Full breakdown")
        // Existing complete breakdown (every filesDir subdir + cacheDir).
        com.example.shiina.backup.BackupStorageSection()
    }

    val cat = pendingClear
    if (cat != null) {
        AlertDialog(
            onDismissRequest = { pendingClear = null },
            title = { Text("Clear ${cat.label}?") },
            text = {
                Text(
                    when (cat.key) {
                        "cached-apks" -> "Deletes the cached update APKs in ${cat.dir?.path ?: "this category"} (${StorageBreakdown.humanBytes(cat.bytes)}) except the ready update. This cannot be undone."
                        "browser-cache" -> "Deletes the contents of ${cat.dir?.path ?: "this category"} except cacheDir/updates/ (${StorageBreakdown.humanBytes(cat.bytes)}). The folder itself is kept. This cannot be undone."
                        else -> "Deletes the contents of ${cat.dir?.path ?: "this category"} (${StorageBreakdown.humanBytes(cat.bytes)}). The folder itself is kept. This cannot be undone."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingClear = null
                    busy = true
                    scope.launch {
                        val freed = withContext(Dispatchers.IO) {
                            val app = context.applicationContext
                            if (cat.key == "cached-apks") {
                                // IMP-176 engine: deletes every cached APK/.tmp
                                // except the ready update's file, syncs the
                                // ready record, and returns measured freed.
                                com.example.shiina.update.Updater.clearCachedApks(app)
                            } else {
                                val root = if (cat.key == "browser-cache") app.cacheDir else app.filesDir
                                val spare = if (cat.key == "browser-cache") java.io.File(app.cacheDir, "updates") else null
                                StorageBreakdown.clearContents(cat.dir, root, spare)
                            }
                        }
                        busy = false
                        note = "Freed ${StorageBreakdown.humanBytes(freed)} from ${cat.label}."
                        refresh()
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { pendingClear = null }) { Text("Cancel") } },
        )
    }
}
