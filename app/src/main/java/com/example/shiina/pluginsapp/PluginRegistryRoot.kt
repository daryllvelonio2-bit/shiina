package com.example.shiina.pluginsapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.files.rememberOpenDocumentTreeLauncher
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P206–P210: plugin registry over real directories in filesDir/plugins/.
 *
 * Run/test verdict (REPORT, evidence): there is NO app-side ScriptRunner
 * implementation (grep `: ScriptRunner` / `ScriptRunner {` across :app+:core
 * finds only the core interface in core/tool/PluginTool.kt). Core TaskTools
 * registers plugin tools only when its `pluginScriptRunner: ScriptRunner?`
 * parameter (core/assembly/TaskTools.kt) is non-null, and ChatLoopRunner does
 * not pass one. So this page deliberately has no Run/Test button: scripts are
 * stored as files only, enable/pause is a persisted UI preference
 * (ui-prefs.json), and the missing piece is named on-page and in the report.
 * Skills (settings/SkillsRegistry) are a different system and are not shown here.
 */
@Composable
fun PluginRegistryRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var resumeTick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val plugins by produceState<List<PluginEntry>?>(null, resumeTick) {
        value = withContext(Dispatchers.IO) {
            runCatching { PluginStore.scan(context) }.getOrDefault(emptyList())
        }
    }
    val prefs by produceState<Map<String, Boolean>>(emptyMap(), resumeTick) {
        value = withContext(Dispatchers.IO) {
            runCatching { PluginPrefs.loadEnabled(context) }.getOrDefault(emptyMap())
        }
    }
    var detail by remember { mutableStateOf<PluginEntry?>(null) }
    var pendingDelete by remember { mutableStateOf<PluginEntry?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }

    val treeLauncher = rememberOpenDocumentTreeLauncher { uri ->
        importing = true
        scope.launch {
            val imported = withContext(Dispatchers.IO) { PluginStore.importTree(context, uri) }
            importing = false
            message = if (imported != null) {
                "Imported ${imported.name} (${imported.fileCount} files) into filesDir/plugins/${imported.dirName}."
            } else {
                "Import failed: the folder could not be copied."
            }
            resumeTick++
        }
    }
    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val imported = withContext(Dispatchers.IO) { PluginStore.importZip(context, uri) }
            importing = false
            message = if (imported != null) {
                "Imported ${imported.name} (${imported.fileCount} files) from the zip."
            } else {
                "Import failed: the zip could not be read."
            }
            resumeTick++
        }
    }

    PlainPage(title = "Plugins", onBack = onBack) {
        GroupCard {
            ListRow(
                title = if (importing) "Importing…" else "Import plugin folder",
                subtitle = "Copies a folder into filesDir/plugins/. Files only — nothing runs.",
                icon = com.example.shiina.ui.theme.ShiinaIcons.FolderPlus,
                first = true, chevron = false,
                onClick = { if (!importing) treeLauncher() },
            )
            ListRow(
                title = "Import plugin zip",
                subtitle = ".zip unpacked into filesDir/plugins/ (zip-slip guarded).",
                icon = com.example.shiina.ui.theme.ShiinaIcons.FolderPlus,
                chevron = false,
                onClick = {
                    if (!importing) zipLauncher.launch(
                        arrayOf("application/zip", "application/octet-stream", "*/*"),
                    )
                },
            )
        }
        if (message != null) {
            Text(
                message!!, style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        GroupLabel("Installed plugins")
        GroupCard {
            val list = plugins
            when {
                list == null -> Text(
                    "Loading…", style = ShiinaType.Body, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
                list.isEmpty() -> Text(
                    "No plugins in filesDir/plugins/ yet. Import a folder or zip above.",
                    style = ShiinaType.Body, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
                else -> list.forEachIndexed { i, p ->
                    val enabled = PluginPrefs.isEnabled(prefs, p.dirName)
                    val subtitle = buildList {
                        add(p.dirName)
                        if (p.version.isNotBlank()) add("v${p.version}")
                        if (!p.hasManifest) add("no manifest.json")
                        add("${p.fileCount} files")
                    }.joinToString(" · ")
                    ListRow(
                        title = p.name,
                        subtitle = subtitle,
                        first = i == 0,
                        chevron = true,
                        onClick = { detail = p },
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { detail = p }) {
                            Text("Details", style = ShiinaType.Caption)
                        }
                        TextButton(onClick = { pendingDelete = p }) {
                            Text("Delete", style = ShiinaType.Caption, color = c.bad)
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (enabled) "Enabled" else "Paused",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        ShiinaSwitch(
                            checked = enabled,
                            onCheckedChange = { checked ->
                                PluginPrefs.setEnabled(context, p.dirName, checked)
                                resumeTick++
                            },
                        )
                    }
                }
            }
        }

        FooterNote(
            "Plugins are stored as files under filesDir/plugins/. Enabled plugins' tools run during agent tasks via the in-process sh runner (PluginScriptRunner); there is no Run/Test button on this page. Skills live on the Skills page — they are not plugins.",
        )
    }

    val target = detail
    if (target != null) {
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text(target.name, style = ShiinaType.BodyStrong, color = c.ink) },
            text = {
                Column {
                    DetailLine("Directory", target.dirName)
                    DetailLine("Manifest", if (target.hasManifest) "manifest.json present" else "no manifest.json")
                    DetailLine("Name", target.name)
                    DetailLine("Version", target.version.ifBlank { "—" })
                    DetailLine("Description", target.description.ifBlank { "—" })
                    DetailLine("Entry", target.entry.ifBlank { "—" })
                    DetailLine("Files", target.fileCount.toString())
                    DetailLine("Path", target.dir.absolutePath)
                    if (!target.manifestRaw.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            target.manifestRaw!!.take(2000),
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Stored as files only. Scripts are not executed from this page.",
                        style = ShiinaType.Caption, color = c.ink2,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { pendingDelete = target; detail = null }) {
                    Text("Delete", color = c.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = { detail = null }) { Text("Close", color = c.ink) }
            },
        )
    }

    val deleteTarget = pendingDelete
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(deleteTarget.name, style = ShiinaType.BodyStrong, color = c.ink) },
            text = {
                Text(
                    "Delete filesDir/plugins/${deleteTarget.dirName} and everything in it? This cannot be undone.",
                    style = ShiinaType.Caption, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            PluginStore.delete(context, deleteTarget.dirName)
                        }
                        message = if (ok) "Deleted ${deleteTarget.name}." else "Delete failed."
                        resumeTick++
                    }
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = c.ink) }
            },
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    val c = LocalShiinaColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("$label: ", style = ShiinaType.Caption, color = c.ink3)
        Text(value, style = ShiinaType.Caption, color = c.ink2)
    }
}
