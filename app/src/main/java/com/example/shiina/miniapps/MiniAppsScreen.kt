package com.example.shiina.miniapps

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.shiina.core.miniapp.AppOrigin
import com.example.shiina.core.miniapp.SaveOutcome
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P212/P213: mini apps manager. Mount contract (host wires exactly this):
 * `MiniAppsRoot(onBack = { pop() }, onOpenRun = { id -> push(run route, id) })`.
 * Without [onOpenRun] the list still works; tapping an app shows a note that
 * the host has not wired the run route yet.
 *
 * Backed by core `MiniAppStore` at `filesDir/miniapps/index.json` (+ real
 * imported dirs under it). New = blank scaffold through `MiniAppSaver`;
 * Import = local `.shiinaapp`/zip (SAF) or URL zip, validated before install;
 * Market = user-saved repos only, honest empty state when none are saved.
 */
@Composable
fun MiniAppsRoot(
    onBack: () -> Unit,
    onOpenRun: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val runtime = remember { MiniAppsRuntime.get(context) }
    val scope = rememberCoroutineScope()
    val changes by runtime.changes.collectAsState()
    var resumes by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumes++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var search by remember { mutableStateOf("") }
    var showNew by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var showMarket by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var exportFor by remember { mutableStateOf<String?>(null) }
    var enabledOnly by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val apps by produceState<List<com.example.shiina.core.miniapp.MiniAppEntry>?>(null, changes, resumes) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                runtime.store.list().sortedWith(
                    compareByDescending<com.example.shiina.core.miniapp.MiniAppEntry> { it.usedMs }
                        .thenByDescending { it.createdMs },
                )
            }.getOrDefault(emptyList())
        }
    }

    // Local import picker: .shiinaapp is a zip; accept any file and validate by content.
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            message = importFromUri(context, uri)
        }
    }

    PlainPage(title = "Mini apps", onBack = onBack) {
        MiniAppTextField("Search mini apps", search) { search = it }
        GroupCard {
            ListRow(
                title = "New mini app", subtitle = "Blank page you can fill from chat later",
                icon = ShiinaIcons.Plus, first = true, chevron = false,
                onClick = { showNew = true },
            )
            ListRow(
                title = "Import package", subtitle = ".shiinaapp / zip from this device",
                icon = ShiinaIcons.FolderPlus, chevron = false,
                onClick = { importLauncher.launch(arrayOf("*/*")) },
            )
            ListRow(
                title = "Import from URL", subtitle = "Direct .shiinaapp / zip link",
                icon = ShiinaIcons.Link, chevron = false,
                onClick = { showImport = true },
            )
            ListRow(
                title = "Market repositories", subtitle = "Repositories you save yourself",
                icon = ShiinaIcons.Globe, chevron = true,
                onClick = { showMarket = true },
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Enabled filter", style = ShiinaType.Body, color = LocalShiinaColors.current.ink)
                    Text(
                        "Apps are always installed once imported; this only filters the list.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                }
                ShiinaSwitch(checked = enabledOnly, onCheckedChange = { enabledOnly = it })
            }
        }

        if (message != null) {
            FooterNote(message!!)
        }

        val list = apps
        val filtered = list.orEmpty().filter { e ->
            (search.isBlank() || e.name.contains(search, true) || e.id.contains(search, true)) &&
                (!enabledOnly || MiniAppEnabledStore.isEnabled(context, e.id))
        }
        GroupLabel("Your mini apps")
        GroupCard {
            if (list == null) {
                Text("Loading…", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
                    modifier = Modifier.padding(16.dp))
            } else if (filtered.isEmpty()) {
                Text(
                    if (list.isEmpty()) "No mini apps yet. Create one or import a package above." else "No mini apps match your search.",
                    style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                filtered.forEachIndexed { i, e ->
                    ListRow(
                        title = e.name,
                        subtitle = "${e.id} · v${e.version} · ${originLabel(e.origin)}",
                        icon = ShiinaIcons.Grid,
                        first = i == 0,
                        value = if (MiniAppEnabledStore.isEnabled(context, e.id)) "On" else "Off",
                        chevron = true,
                        onClick = {
                            if (onOpenRun != null) onOpenRun(e.id)
                            else message = "Run screen is not wired by the host yet (MiniAppsRoot(onOpenRun = null))."
                        },
                        trailing = {
                            Text("⋯", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3)
                        },
                    )
                    Row(Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp, bottom = 8.dp)) {
                        TextButton(onClick = { exportFor = e.id }) { Text("Export", style = ShiinaType.Caption) }
                        TextButton(onClick = { confirmDelete = e.id }) {
                            Text("Delete", style = ShiinaType.Caption, color = LocalShiinaColors.current.bad)
                        }
                        Spacer(Modifier.weight(1f))
                        val on = MiniAppEnabledStore.isEnabled(context, e.id)
                        ShiinaSwitch(
                            checked = on,
                            onCheckedChange = { checked ->
                                MiniAppEnabledStore.setEnabled(context, e.id, checked)
                                message = if (checked) "${e.name} enabled in this list." else "${e.name} hidden from the enabled filter (still installed)."
                            },
                        )
                    }
                }
            }
        }
        FooterNote("Enabled state below is a list preference saved on this device; deleting removes the app's files and data for good.")
    }

    if (showNew) {
        NewMiniAppDialog(
            onDismiss = { showNew = false },
            onCreate = { name ->
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) { runtime.createBlank(name) }
                    showNew = false
                    message = when (outcome) {
                        is SaveOutcome.Saved -> "Created ${outcome.entry.name}."
                        is SaveOutcome.Invalid -> "Could not create: ${outcome.issues.joinToString("; ")}"
                        is SaveOutcome.ProbeFailed -> "Blank page failed its probe: ${outcome.errors.joinToString("; ")}"
                        else -> "Could not create this mini app."
                    }
                }
            },
        )
    }

    if (showImport) {
        ImportUrlDialog(
            onDismiss = { showImport = false },
            onImport = { url ->
                scope.launch {
                    showImport = false
                    message = importFromUrl(context, url)
                }
            },
        )
    }

    if (showMarket) {
        MiniAppMarketScreen(onDismiss = { showMarket = false })
    }

    confirmDelete?.let { id ->
        val name = apps.orEmpty().firstOrNull { it.id == id }?.name ?: id
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete $name?") },
            text = { Text("This removes the app, its versions and its data from this device. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { runtime.store.delete(id) } }
                        message = "Deleted $name."
                    }
                }) { Text("Delete", color = LocalShiinaColors.current.bad) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    exportFor?.let { id ->
        MiniAppExportDialog(
            appId = id,
            onDismiss = { exportFor = null },
            onDone = { msg ->
                exportFor = null
                message = msg
            },
        )
    }
}

private fun originLabel(origin: AppOrigin): String = when (origin) {
    AppOrigin.Own -> "Created here"
    AppOrigin.Imported -> "Imported"
    AppOrigin.Directory -> "From directory"
}

/** List enable preference persisted beside the store (not core state). */
object MiniAppEnabledStore {
    private fun file(context: android.content.Context) =
        java.io.File(java.io.File(context.filesDir, MiniAppsRuntime.ROOT), "ui-prefs.json")

    private fun load(context: android.content.Context): MutableMap<String, Boolean> = runCatching {
        val f = file(context)
        if (!f.isFile) return mutableMapOf()
        val obj = (kotlinx.serialization.json.Json.parseToJsonElement(f.readText()) as? kotlinx.serialization.json.JsonObject)
            ?: return mutableMapOf()
        obj.mapValues { (_, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBoolean() ?: true }
            .toMutableMap()
    }.getOrDefault(mutableMapOf())

    fun isEnabled(context: android.content.Context, id: String): Boolean = load(context)[id] ?: true

    fun setEnabled(context: android.content.Context, id: String, enabled: Boolean) {
        val map = load(context)
        map[id] = enabled
        val f = file(context)
        f.parentFile?.mkdirs()
        val obj = kotlinx.serialization.json.buildJsonObject {
            map.forEach { (k, v) -> put(k, kotlinx.serialization.json.JsonPrimitive(v)) }
        }
        f.writeText(obj.toString())
    }
}

@Composable
internal fun MiniAppTextField(label: String, value: String, onChange: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                .clip(RoundedCornerShape(10.dp)).background(c.fill)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun NewMiniAppDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New mini app") },
        text = {
            Column {
                Text("Creates a blank page (app.json + index.html) saved through the real mini-app store. You can describe changes in chat afterwards.")
                Spacer(Modifier.height(8.dp))
                MiniAppTextField("Name", name) { name = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name.trim().ifBlank { "New mini app" }) }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ImportUrlDialog(onDismiss: () -> Unit, onImport: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import from URL") },
        text = {
            Column {
                Text("Downloads a .shiinaapp/zip (max 5 MB), validates it, and only then installs it.")
                Spacer(Modifier.height(8.dp))
                MiniAppTextField("Package URL", url) { url = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onImport(url.trim()) }, enabled = url.isNotBlank()) { Text("Fetch and validate") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Export with include-data toggle (default off). With-data asks first and
 * warns with the real row count; the file is shared via the existing
 * FileProvider. Defined here so the manager owns export; the run screen's
 * menu reuses the same dialog.
 */
@Composable
fun MiniAppExportDialog(appId: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeData by remember { mutableStateOf(false) }
    var confirmData by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun doExport(withData: Boolean) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = MiniAppTransfer.export(context, appId, withData)
                    shareExport(context, uri)
                }
            }
            busy = false
            result.onSuccess { shared ->
                onDone(
                    if (shared) "Exported and opened the share sheet."
                    else "Exported package created, but no app could open the share sheet.",
                )
            }.onFailure { e -> onDone("Export failed: ${e.message ?: e.javaClass.simpleName}") }
        }
    }

    if (confirmData) {
        val rows by produceState<Int?>(null, appId) {
            value = withContext(Dispatchers.IO) { runCatching { MiniAppTransfer.dataRows(context, appId) }.getOrNull() }
        }
        AlertDialog(
            onDismissRequest = { confirmData = false },
            title = { Text("Include this app's data?") },
            text = {
                Text(
                    "The package will contain this app's database" +
                        (rows?.let { " ($it row(s) across its tables)" } ?: "") +
                        ". Anyone with the file can read that data. Continue?",
                )
            },
            confirmButton = { TextButton(onClick = { confirmData = false; doExport(true) }) { Text("Include data") } },
            dismissButton = { TextButton(onClick = { confirmData = false }) { Text("Cancel") } },
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Export mini app") },
            text = {
                Column {
                    Text("Exports a .shiinaapp package without this app's data by default (notification app bindings are cleared).")
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Text("Include data", style = ShiinaType.Body, modifier = Modifier.weight(1f))
                        ShiinaSwitch(checked = includeData, onCheckedChange = { includeData = it })
                    }
                    if (includeData) {
                        Text(
                            "Warning: the package will carry the app's database rows.",
                            style = ShiinaType.Caption, color = LocalShiinaColors.current.warn,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { if (includeData) confirmData = true else doExport(false) },
                    enabled = !busy,
                ) { Text(if (busy) "Exporting…" else "Export") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }
}

/** Shares an exported file URI. Returns false when no handler opens. */
internal fun shareExport(context: android.content.Context, uri: Uri): Boolean {
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "application/octet-stream"
        putExtra(android.content.Intent.EXTRA_STREAM, uri)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        context.startActivity(android.content.Intent.createChooser(intent, "Share mini app").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

private suspend fun importFromUri(context: Context, uri: Uri): String {
    val bytes = MiniAppTransfer.readLocalBytes(context, uri)
        .getOrElse { return "Could not read that file: ${it.message ?: it.javaClass.simpleName}" }
    return installBytes(context, bytes, AppOrigin.Imported)
}

private suspend fun importFromUrl(context: Context, url: String): String {
    val bytes = MiniAppTransfer.readUrlBytes(url)
        .getOrElse { return "Download failed: ${it.message ?: it.javaClass.simpleName}" }
    return installBytes(context, bytes, AppOrigin.Imported)
}

private suspend fun installBytes(context: Context, bytes: ByteArray, origin: AppOrigin): String {
    val preview = MiniAppTransfer.preview(context, bytes)
        .getOrElse { return "Not a valid mini-app package: ${it.message ?: it.javaClass.simpleName}" }
    if (preview.issues.isNotEmpty()) {
        return "Package rejected before install:\n" + preview.issues.joinToString("\n")
    }
    val result = MiniAppTransfer.install(context, preview.content, origin)
    return when (val outcome = result.outcome) {
        is SaveOutcome.Saved -> buildString {
            append("Installed ${outcome.entry.name}.")
            result.dataRows?.let { append(" Copied $it data row(s).") }
            result.dataError?.let { append(" Bundled data was not copied (${it.name}); the app was installed empty.") }
        }
        is SaveOutcome.Invalid -> "Not installed:\n" + outcome.issues.joinToString("\n")
        is SaveOutcome.ProbeFailed -> "Not installed; the page failed its probe:\n" + outcome.errors.joinToString("\n")
        is SaveOutcome.NeedsConfirm -> "Not installed (needs confirmation; not applicable to a fresh import)."
        is SaveOutcome.Conflict -> "Not installed (version conflict at v${outcome.current})."
    }
}

/**
 * P212 market: repos the user saved (persisted), sync = validated fetch of
 * `miniapps/index.json` + per-package size/SHA-256 checks, install only via
 * the import preview. Empty state when no repos are saved — no catalog.
 */
@Composable
fun MiniAppMarketScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var repos by remember { mutableStateOf(MiniAppMarket.savedRepos(context)) }
    var newRepo by remember { mutableStateOf("") }
    var syncingRepo by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<Pair<String, MarketApp>>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }

    PlainPage(title = "Mini app market", onBack = onDismiss) {
        Text(
            "Add a GitHub repository (owner/repo) that publishes miniapps/index.json and .shiinaapp files on its main branch. " +
                "Sync only downloads and checksums packages; installing always goes through validation first.",
            style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        MiniAppTextField("Repository (owner/repo)", newRepo) { newRepo = it }
        ShiinaButton(
            text = "Save repository",
            onClick = {
                val repo = newRepo.trim()
                repos = (repos + repo).distinct()
                MiniAppMarket.saveRepos(context, repos)
                newRepo = ""
                message = "Saved $repo."
            },
            enabled = MiniAppMarket.validRepo(newRepo),
            large = false,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (message != null) FooterNote(message!!)

        GroupLabel("Saved repositories")
        GroupCard {
            if (repos.isEmpty()) {
                Text(
                    "No repositories saved yet. There is no built-in catalog — add a repo above to sync it.",
                    style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                repos.forEachIndexed { i, repo ->
                    ListRow(
                        title = repo,
                        subtitle = if (syncingRepo == repo) "Syncing…" else "Tap Sync to fetch its index",
                        icon = ShiinaIcons.Globe, first = i == 0, chevron = false,
                        onClick = {
                            syncingRepo = repo
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { MiniAppMarket.list(repo) }
                                }
                                syncingRepo = null
                                result.onSuccess { apps ->
                                    entries = apps.map { repo to it }
                                    message = if (apps.isEmpty()) "$repo synced: no apps listed." else "$repo synced: ${apps.size} app(s)."
                                }.onFailure { e ->
                                    message = "Sync of $repo failed: ${e.message ?: e.javaClass.simpleName}"
                                }
                            }
                        },
                        trailing = {
                            TextButton(onClick = {
                                repos = repos - repo
                                MiniAppMarket.saveRepos(context, repos)
                                entries = entries.filter { it.first != repo }
                            }) { Text("Remove", style = ShiinaType.Caption, color = LocalShiinaColors.current.bad) }
                        },
                    )
                }
            }
        }

        if (entries.isNotEmpty()) {
            GroupLabel("Directory entries")
            GroupCard {
                entries.forEachIndexed { i, (repo, app) ->
                    ListRow(
                        title = app.title,
                        subtitle = "${app.name} · ${app.bytes} bytes" + app.description.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                        icon = ShiinaIcons.Grid, first = i == 0, chevron = false,
                        onClick = {
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { MiniAppMarket.download(repo, app) }
                                }
                                message = result.fold(
                                    onSuccess = { bytes -> installBytes(context, bytes, AppOrigin.Directory) },
                                    onFailure = { e -> "Download failed (size/checksum/HTTP): ${e.message ?: e.javaClass.simpleName}" },
                                )
                            }
                        },
                    )
                }
            }
            FooterNote("Tapping an entry downloads it, checks size and SHA-256, then validates and installs it like any import.")
        }
    }
}
