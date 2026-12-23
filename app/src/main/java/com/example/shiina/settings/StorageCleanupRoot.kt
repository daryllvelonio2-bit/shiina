package com.example.shiina.settings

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
    var tick by remember { mutableStateOf(0) }
    var categories by remember { mutableStateOf<List<StorageBreakdown.Category>>(emptyList()) }
    var pendingClear by remember { mutableStateOf<StorageBreakdown.Category?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { StorageBreakdown.categories(context, prefs) }
            categories = list
            tick++
        }
    }
    LaunchedEffect(context, tick) { refresh() }

    PlainPage(title = "Storage & cleanup", onBack = onBack) {
        GroupLabel("Categories")
        GroupCard(note = "Sizes are measured on this phone. Quotas only warn — cleanup is always manual and asks first.") {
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
                        first = idx == 0, chevron = cat.key in setOf("runs", "source-pixels", "browser-cache"),
                    ) {
                        if (cat.key in setOf("runs", "source-pixels", "browser-cache")) {
                            pendingClear = cat
                        }
                    }
                }
            }
        }
        FooterNote("Tap a regenerable category (run frames, source pixels, cache) to clear its contents. Sandbox and voice packs are never cleared from here — they are your files and downloads.")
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
            text = { Text("Deletes the contents of ${cat.dir?.path ?: "this category"} (${StorageBreakdown.humanBytes(cat.bytes)}). The folder itself is kept. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingClear = null
                    scope.launch {
                        val freed = withContext(Dispatchers.IO) {
                            val dir = cat.dir ?: return@withContext 0L
                            // Local import alias avoided: measured delete via engine dirBytes.
                            val before = com.example.shiina.backup.BackupZipEngine.dirBytes(dir)
                            dir.listFiles()?.forEach { it.deleteRecursively() }
                            val after = com.example.shiina.backup.BackupZipEngine.dirBytes(dir)
                            (before - after).coerceAtLeast(0L)
                        }
                        note = "Freed ${StorageBreakdown.humanBytes(freed)} from ${cat.label}."
                        refresh()
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { pendingClear = null }) { Text("Cancel") } },
        )
    }
}
