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
import org.json.JSONObject

/**
 * P206–P210 + P207: plugin registry over real directories in filesDir/plugins/.
 *
 * Execution (P121/P207, wired in chat/ChatLoopRunner.kt): enabled plugins'
 * tool specs come from PluginTools' PluginToolSpecs.load, the in-process
 * `sh` runner is PluginTools' PluginScriptRunner (passed as
 * `pluginScriptRunner=` into tool assembly), and an enabled plugin's
 * `promptTransform` script rewrites the system prompt via PluginPromptHook.
 * This page itself never runs a script, so it has no Run/Test button.
 *
 * Disclosure (P207): enabling a plugin whose manifest declares runnable
 * tools or a promptTransform — and importing such a plugin, which would
 * otherwise be enabled by default — first shows what will run as Shiina.
 * Confirming enables it (persisted in ui-prefs.json via PluginPrefs);
 * declining/dismissing leaves it paused. Shiina's PluginDisclosure is a
 * post-install notice only (plugin already enabled, Done button, nothing
 * persisted); Shiina's dialog additionally gates the enable. Skills
 * (settings/SkillsRegistry) are a different system and are not shown here.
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
    var pendingDisclosure by remember { mutableStateOf<PluginEntry?>(null) }
    var pendingDelete by remember { mutableStateOf<PluginEntry?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }

    val treeLauncher = rememberOpenDocumentTreeLauncher { uri ->
        importing = true
        scope.launch {
            val imported = withContext(Dispatchers.IO) { PluginStore.importTree(context, uri) }
            importing = false
            if (imported != null) {
                // IMP-125: imported plugins stay disabled atomically on
                // import (PluginStore already does this; repeat here before
                // any resumeTick rescan shows the plugin, so no enabled
                // window exists even if a scan races the disclosure).
                withContext(Dispatchers.IO) {
                    PluginPrefs.setEnabled(context, imported.dirName, false)
                }
                if (pluginDisclosureOf(imported) != null) {
                    pendingDisclosure = imported
                }
            }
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
            if (imported != null) {
                // IMP-125: imported plugins stay disabled atomically on
                // import (PluginStore already does this; repeat here before
                // any resumeTick rescan shows the plugin, so no enabled
                // window exists even if a scan races the disclosure).
                withContext(Dispatchers.IO) {
                    PluginPrefs.setEnabled(context, imported.dirName, false)
                }
                if (pluginDisclosureOf(imported) != null) {
                    pendingDisclosure = imported
                }
            }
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
                subtitle = "Copies a folder into filesDir/plugins/. Nothing runs until you enable the plugin.",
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
                                if (checked && pluginDisclosureOf(p) != null) {
                                    // P207: show what will run as Shiina first;
                                    // accepting enables, declining leaves it paused.
                                    pendingDisclosure = p
                                } else {
                                    PluginPrefs.setEnabled(context, p.dirName, checked)
                                    resumeTick++
                                }
                            },
                        )
                    }
                }
            }
        }

        FooterNote(
            "Plugins are stored as files under filesDir/plugins/. Enabled plugins' tools run during agent tasks via the in-process sh runner (PluginScriptRunner), and a promptTransform script can rewrite the system prompt; enabling a plugin with scripts shows a disclosure first. There is no Run/Test button on this page. Skills live on the Skills page — they are not plugins.",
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
                        "Scripts are not executed from this page. When enabled (after the disclosure), this plugin's tools run during agent tasks and its prompt hook can rewrite the system prompt.",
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

    // P207 PluginDisclosure: Shiina shows this after install (plugin already
    // enabled, Done only). Here it gates enabling instead: confirming
    // persists enabled=true, declining/dismissing leaves the plugin paused
    // (import holds it paused in ui-prefs.json until accepted).
    val disclosureTarget = pendingDisclosure
    val disclosure = disclosureTarget?.let { pluginDisclosureOf(it) }
    if (disclosureTarget != null && disclosure != null) {
        AlertDialog(
            onDismissRequest = { pendingDisclosure = null },
            title = { Text("What this plugin can do", style = ShiinaType.BodyStrong, color = c.ink) },
            text = {
                Text(
                    (if (disclosure.tools.isNotEmpty()) {
                        disclosure.tools.joinToString("\n") { "• ${it.first} (${it.second})" } + "\n\n"
                    } else "") +
                        (if (disclosure.rewritesPrompt) "• Rewrites the system prompt\n\n" else "") +
                        "Its scripts run as Shiina: they can read your conversations, memory and model keys, and change Shiina's data and settings. Only enable it if you trust it.",
                    style = ShiinaType.Caption, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDisclosure = null
                    PluginPrefs.setEnabled(context, disclosureTarget.dirName, true)
                    resumeTick++
                }) { Text("Enable plugin", color = c.ink) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDisclosure = null }) { Text("Keep paused", color = c.ink) }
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

/** P207: what a plugin will run — runnable tool names with risk, plus prompt rewriting. */
private data class PluginDisclosure(
    val tools: List<Pair<String, String>>,
    val rewritesPrompt: Boolean,
)

/**
 * Mirrors Shiina `PluginManifest.disclosure()` (tools name → risk, plus
 * `promptTransform != null`), restricted to tools that will actually run:
 * PluginToolSpecs.load skips entries without a name or script, so those are
 * not listed. Risk strings are normalized the same way (unknown = read).
 * Returns null when the plugin carries nothing executable, so text-only
 * plugins enable without a dialog, as in Shiina.
 */
private fun pluginDisclosureOf(entry: PluginEntry): PluginDisclosure? {
    val raw = entry.manifestRaw?.takeIf { it.isNotBlank() } ?: return null
    val manifest = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    val tools = mutableListOf<Pair<String, String>>()
    val declared = manifest.optJSONArray("tools")
    if (declared != null) {
        for (i in 0 until declared.length()) {
            val tool = declared.optJSONObject(i) ?: continue
            val name = tool.optString("name").trim()
            val script = tool.optString("script").trim()
            if (name.isBlank() || script.isBlank()) continue
            val risk = when (tool.optString("risk").trim().lowercase()) {
                "write" -> "write"
                "external" -> "external"
                else -> "read"
            }
            tools += name to risk
        }
    }
    val rewritesPrompt = manifest.optString("promptTransform").trim().isNotBlank()
    if (tools.isEmpty() && !rewritesPrompt) return null
    return PluginDisclosure(tools = tools, rewritesPrompt = rewritesPrompt)
}
