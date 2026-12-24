package com.example.shiina.miniapps

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.asImageBitmap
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
import com.example.shiina.ui.components.SelectChip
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
 * imported dirs under it). Checklist #24: one "Add mini app" sheet holds all
 * four creation paths — Blank / From device / From URL / Market — behind a
 * mode switch. Drafts (blank name, URL, market repo) are hoisted in the
 * sheet, so switching mode keeps what was typed. Every path still validates
 * before install (blank through `MiniAppSaver`+probe; device/URL through
 * `MiniAppTransfer.preview` + ManifestCheck + capped reads; market through
 * size/SHA-256-checked sync then the same install preview). Market = user-
 * saved repos only, honest empty state when none are saved — no catalog.
 * Export folds its include-data warning into the same dialog (inline
 * row-count warning, no second confirm); Delete keeps its confirm.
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
    // IMP-022: enabled state comes from the cached StateFlow (parsed once on
    // IO below), so row recompositions never touch ui-prefs.json.
    val enabledMap by MiniAppEnabledStore.enabledFlow.collectAsState()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { MiniAppEnabledStore.ensureLoaded(context) }
    }
    var resumes by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumes++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var search by remember { mutableStateOf("") }
    // One Add sheet (checklist #24) replaces the four separate creation
    // entries; the initial mode keeps each former entry reachable.
    var addFor by remember { mutableStateOf<MiniAppAddMode?>(null) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var exportFor by remember { mutableStateOf<String?>(null) }
    // IMP-174: per-app permissions sheet, opened from the row actions.
    var permissionsFor by remember { mutableStateOf<String?>(null) }
    var enabledOnly by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    // IMP-055: ⋯ row menu, exposed app id (null = closed). Wired to the
    // row's existing actions instead of a decorative glyph.
    var menuFor by remember { mutableStateOf<String?>(null) }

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

    // Device import lives inside the Add sheet (its From device mode owns
    // the picker, so the sheet stays on top after the picker closes).

    PlainPage(title = "Mini apps", onBack = onBack) {
        MiniAppTextField("Search mini apps", search) { search = it }
        GroupCard {
            ListRow(
                title = "Add mini app", subtitle = "Blank, from this device, from a URL, or from a market repository",
                icon = ShiinaIcons.Plus, first = true, chevron = true,
                onClick = { addFor = MiniAppAddMode.Blank },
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
                (!enabledOnly || (enabledMap[e.id] ?: true))
        }
        // IMP-174: visual card grid with icon.png previews; tapping a card
        // still opens the app (the row stack below keeps management). The
        // grid is noise while the list is still loading.
        if (!filtered.isEmpty()) {
            GroupLabel("Your apps")
            LazyVerticalGrid(
                // IMP-174: fixed 2-column visual card grid (spec), not
                // Adaptive: Adaptive can collapse to 1 or grow past 2
                // columns by width, which is not the approved layout.
                columns = GridCells.Fixed(2),
                // Bounded height so the lazy grid sits inside PlainPage's
                // scroll column without a nested-scroll fight.
                modifier = Modifier.fillMaxWidth().height(300.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
            ) {
                items(filtered, key = { "grid-" + it.id }) { entry ->
                    // IMP-174: icon.png is a version-dir sibling of app.json
                    // (the store keeps it there; uiDir is that same version
                    // dir). The store lookup + file stat + bitmap decode all
                    // run off the main thread via produceState (IO), never
                    // inside remember() on the composition thread (uiDir
                    // reads the index). Null (missing/unreadable) falls back
                    // to the Grid glyph — never a fake initial.
                    val iconBitmap by produceState<android.graphics.Bitmap?>(
                        null, entry.id, entry.version, changes, resumes,
                    ) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                val f = MiniAppsRuntime.get(context).store.uiDir(entry.id).resolve("icon.png")
                                if (f.isFile) {
                                    android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                                } else null
                            }.getOrNull()
                        }
                    }
                    MiniAppGridCard(
                        name = entry.name,
                        version = entry.version,
                        iconBitmap = iconBitmap,
                        onClick = {
                            if (onOpenRun != null) onOpenRun(entry.id)
                            else message = "Run screen is not wired by the host yet (MiniAppsRoot(onOpenRun = null))."
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        GroupLabel("Your mini apps")
        GroupCard {
            if (list == null) {
                Text("Loading…", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
                    modifier = Modifier.padding(16.dp))
            } else if (filtered.isEmpty()) {
                Text(
                    if (list.isEmpty()) "No mini apps yet. Add one above — blank, from this device, from a URL, or from a market." else "No mini apps match your search.",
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
                        value = if (enabledMap[e.id] ?: true) "On" else "Off",
                        chevron = true,
                        onClick = {
                            if (onOpenRun != null) onOpenRun(e.id)
                            else message = "Run screen is not wired by the host yet (MiniAppsRoot(onOpenRun = null))."
                        },
                        trailing = {
                            // IMP-055: ⋯ opens a menu with this row's existing
                            // actions (Open, Enable/Disable, Export, Permissions,
                            // Delete) instead of a dead text glyph.
                            Box {
                                Box(
                                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                                        .clickable { menuFor = e.id },
                                    contentAlignment = androidx.compose.ui.Alignment.Center,
                                ) {
                                    Icon(
                                        ShiinaIcons.MoreDots,
                                        contentDescription = "More actions for ${e.name}",
                                        tint = LocalShiinaColors.current.ink3,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                val menuOn = enabledMap[e.id] ?: true
                                DropdownMenu(
                                    expanded = menuFor == e.id,
                                    onDismissRequest = { menuFor = null },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Open") },
                                        onClick = {
                                            val run = onOpenRun
                                            menuFor = null
                                            if (run != null) run(e.id)
                                            else message = "Run screen is not wired by the host yet (MiniAppsRoot(onOpenRun = null))."
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (menuOn) "Disable" else "Enable") },
                                        onClick = {
                                            val checked = !menuOn
                                            menuFor = null
                                            scope.launch(Dispatchers.IO) {
                                                MiniAppEnabledStore.setEnabled(context, e.id, checked)
                                            }
                                            message = if (checked) "${e.name} enabled in this list." else "${e.name} hidden from the enabled filter (still installed)."
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Export") },
                                        onClick = { menuFor = null; exportFor = e.id },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Permissions") },
                                        onClick = { menuFor = null; permissionsFor = e.id },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = LocalShiinaColors.current.bad) },
                                        onClick = { menuFor = null; confirmDelete = e.id },
                                    )
                                }
                            }
                        },
                    )
                    Row(Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp, bottom = 8.dp)) {
                        TextButton(onClick = { exportFor = e.id }) { Text("Export", style = ShiinaType.Caption) }
                        // IMP-174: manage this app's web permissions.
                        TextButton(onClick = { permissionsFor = e.id }) { Text("Permissions", style = ShiinaType.Caption) }
                        TextButton(onClick = { confirmDelete = e.id }) {
                            Text("Delete", style = ShiinaType.Caption, color = LocalShiinaColors.current.bad)
                        }
                        Spacer(Modifier.weight(1f))
                        val on = enabledMap[e.id] ?: true
                        ShiinaSwitch(
                            checked = on,
                            onCheckedChange = { checked ->
                                // IMP-022: the StateFlow publish updates this
                                // row (and the enabled filter) immediately;
                                // the file write runs on IO.
                                scope.launch(Dispatchers.IO) {
                                    MiniAppEnabledStore.setEnabled(context, e.id, checked)
                                }
                                message = if (checked) "${e.name} enabled in this list." else "${e.name} hidden from the enabled filter (still installed)."
                            },
                        )
                    }
                }
            }
        }
        FooterNote("Enabled state below is a list preference saved on this device; deleting removes the app's files and data for good.")
    }

    addFor?.let { initial ->
        MiniAppAddSheet(
            initialMode = initial,
            onDismiss = { addFor = null },
            onMessage = { addFor = null; message = it },
        )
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
                        // IMP-174: forget this app's per-app grants too, so a
                        // deleted app leaves no residue in permissions.json.
                        withContext(Dispatchers.IO) {
                            runCatching { runtime.store.delete(id) }
                            runCatching { MiniAppPermissionStore.forget(context, id) }
                        }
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

    // IMP-174 per-app permissions sheet (Location/Camera/Mic/Network).
    permissionsFor?.let { id ->
        val name = apps.orEmpty().firstOrNull { it.id == id }?.name ?: id
        MiniAppPermissionsSheet(
            appId = id,
            appName = name,
            onDismiss = { permissionsFor = null },
        )
    }
}

private fun originLabel(origin: AppOrigin): String = when (origin) {
    AppOrigin.Own -> "Created here"
    AppOrigin.Imported -> "Imported"
    AppOrigin.Directory -> "From directory"
}

/** IMP-174 grid card: decoded icon.png when present, else the shared Grid icon. */
@Composable
private fun MiniAppGridCard(
    name: String,
    version: Int,
    iconBitmap: android.graphics.Bitmap?,
    onClick: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(c.fill)
            .clickable(onClick = onClick).padding(12.dp),
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
    ) {
        if (iconBitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = iconBitmap.asImageBitmap(),
                contentDescription = "$name icon",
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)),
            )
        } else {
            // Honest fallback: the shared grid glyph, not an initial letter.
            androidx.compose.material3.Icon(
                ShiinaIcons.Grid,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(56.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(name, style = ShiinaType.Label, color = c.ink, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text("v$version", style = ShiinaType.Caption, color = c.ink3)
    }
}

/** IMP-174 templates section inside the Add sheet (its own mode). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MiniAppTemplatesSection(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf<String?>(null) }
    Column {
        Text(
            "Start from a starter template: a working page plus its data table, saved through the normal store. You can change everything afterwards in chat.",
            style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
        )
        Spacer(Modifier.height(8.dp))
        MiniAppTextField("Name (defaults to the template name)", name) { name = it }
        Spacer(Modifier.height(8.dp))
        MiniAppTemplates.ALL.forEach { template ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = creating == null) {
                        val chosen = name.trim().ifBlank { template.label }
                        creating = template.id
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                MiniAppTemplates.installFromTemplate(context, template, chosen)
                            }
                            creating = null
                            onMessage(result)
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(template.label, style = ShiinaType.Body, color = LocalShiinaColors.current.ink)
                    Text(template.description, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3)
                }
                Text(
                    if (creating == template.id) "Creating…" else "Use",
                    style = ShiinaType.Label, color = LocalShiinaColors.current.ink2,
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** IMP-174 per-app permission manager sheet (toggles persist immediately). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MiniAppPermissionsSheet(appId: String, appName: String, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // IMP-174: load once off the main thread; the cached map then serves
    // every read (this sheet, the bridge, WebChromeClient prompts) from
    // memory. Defaults (network on, senses off) until the load lands.
    var perms by remember(appId) { mutableStateOf(MiniAppPermissionStore.permissionsFor(context, appId)) }
    androidx.compose.runtime.LaunchedEffect(appId) {
        withContext(kotlinx.coroutines.Dispatchers.IO) { MiniAppPermissionStore.ensureLoaded(context) }
        perms = MiniAppPermissionStore.permissionsFor(context, appId)
    }
    // OS state read once per open (the sheet is modal): a sense whose OS
    // permission is missing stays toggleable here, but the run screen
    // denies it until the OS grants it — stated plainly below.
    val osMic = remember(appId) { osGranted(context, android.Manifest.permission.RECORD_AUDIO) }
    val osLocation = remember(appId) {
        osGrantedAll(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            requireAll = false,
        )
    }
    // CAMERA is not declared in AndroidManifest.xml (permissions2 shows it
    // as Not declared), so the OS can never grant it today: the toggle is
    // kept for the stored preference, the prompt is always denied.
    val osCamera = remember(appId) { osGranted(context, android.Manifest.permission.CAMERA) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalShiinaColors.current.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp).imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text("Permissions — $appName", style = ShiinaType.Title, color = LocalShiinaColors.current.ink)
            Spacer(Modifier.height(8.dp))
            Text(
                "Web permissions for this app only. Network is on by default; Location, Camera and Microphone are off until you allow them here. Turning one off takes effect the next time the app opens. A sense also needs its OS permission (checkSelfPermission) — without it the prompt is denied even when allowed here.",
                style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
            )
            Spacer(Modifier.height(12.dp))
            MiniAppPermission.entries.forEach { permission ->
                val granted = perms.allows(permission)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (permission) {
                                MiniAppPermission.NETWORK -> "Network (fetch / links)"
                                MiniAppPermission.CAMERA -> "Camera"
                                MiniAppPermission.MICROPHONE -> "Microphone"
                                MiniAppPermission.LOCATION -> "Location"
                            },
                            style = ShiinaType.Body, color = LocalShiinaColors.current.ink,
                        )
                        Text(
                            when (permission) {
                                MiniAppPermission.NETWORK -> "Pages may fetch and open links."
                                MiniAppPermission.CAMERA ->
                                    if (osCamera) "Pages may ask for the camera."
                                    else "Camera is not declared in the manifest, so prompts are denied until it is."
                                MiniAppPermission.MICROPHONE ->
                                    if (osMic) "Pages may ask for the microphone."
                                    else "Microphone OS permission is off; prompts are denied until it is granted."
                                MiniAppPermission.LOCATION ->
                                    if (osLocation) "Pages may use navigator.geolocation."
                                    else "Location OS permission is off; prompts are denied until it is granted."
                            },
                            style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                        )
                    }
                    ShiinaSwitch(
                        checked = granted,
                        onCheckedChange = { checked ->
                            // IMP-174: publish optimistically, persist off
                            // the main thread (runs load+write under the
                            // store lock; ensureLoaded makes the first
                            // read below a memory hit, not file IO).
                            perms = perms.with(permission, checked)
                            scope.launch(Dispatchers.IO) {
                                MiniAppPermissionStore.ensureLoaded(context)
                                MiniAppPermissionStore.setPermission(context, appId, permission, checked)
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            ShiinaButton(text = "Done", onClick = onDismiss, large = false)
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** List enable preference persisted beside the store (not core state). */
object MiniAppEnabledStore {
    private fun file(context: android.content.Context) =
        java.io.File(java.io.File(context.filesDir, MiniAppsRuntime.ROOT), "ui-prefs.json")

    // IMP-022: the parsed map lives in a StateFlow so list recompositions
    // read memory only. ui-prefs.json is parsed once by [ensureLoaded]
    // (the list screen calls it on Dispatchers.IO); [setEnabled] publishes
    // the new map before persisting, so a toggle updates instantly. An
    // absent id (or a missing/corrupt file) means enabled, as before.
    private val _enabled = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val enabledFlow: kotlinx.coroutines.flow.StateFlow<Map<String, Boolean>> = _enabled

    @Volatile
    private var loaded = false
    private val lock = Any()

    /** Parse ui-prefs.json into [enabledFlow] once. Blocking file I/O — call on Dispatchers.IO. */
    fun ensureLoaded(context: android.content.Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val parsed = runCatching {
                val f = file(context)
                if (!f.isFile) emptyMap()
                else {
                    val obj = (kotlinx.serialization.json.Json.parseToJsonElement(f.readText())
                        as? kotlinx.serialization.json.JsonObject)
                    obj?.mapValues { (_, v) ->
                        (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBoolean() ?: true
                    } ?: emptyMap()
                }
            }.getOrDefault(emptyMap())
            _enabled.value = parsed
            loaded = true
        }
    }

    fun isEnabled(context: android.content.Context, id: String): Boolean {
        if (!loaded) ensureLoaded(context)
        return _enabled.value[id] ?: true
    }

    /** Publish the new map, then persist it. Blocking file write — call on Dispatchers.IO. */
    fun setEnabled(context: android.content.Context, id: String, enabled: Boolean) {
        if (!loaded) ensureLoaded(context)
        // Serialized so rapid toggles publish and persist in order. A failed
        // write leaves the published map correct in memory; only the
        // restart-survival of that one choice is lost.
        synchronized(lock) {
            val updated = _enabled.value + (id to enabled)
            _enabled.value = updated
            runCatching {
                val f = file(context)
                f.parentFile?.mkdirs()
                val obj = kotlinx.serialization.json.buildJsonObject {
                    updated.forEach { (k, v) -> put(k, kotlinx.serialization.json.JsonPrimitive(v)) }
                }
                f.writeText(obj.toString())
            }
        }
    }
}

@Composable
internal fun MiniAppTextField(label: String, value: String, onChange: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                .clip(RoundedCornerShape(10.dp)).background(c.fill)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        )
    }
}

/** Which creation path the one Add sheet shows (checklist #24, SavedTasks #13 mode-switch pattern). IMP-174 adds Templates. */
enum class MiniAppAddMode { Blank, Device, Url, Market, Templates }

/**
 * The one Add sheet (checklist #24): the former New-mini-app dialog,
 * device-import row, URL-import dialog and market screen are now the four
 * modes of this sheet. All drafts (blank name, URL, market repo/saved repos)
 * are hoisted here, so switching mode never loses typed text. Every path
 * keeps its exact validation: blank goes through `runtime.createBlank`
 * (saver + probe); Device/URL go through `importFromUri`/`importFromUrl`
 * (`MiniAppTransfer.preview` + ManifestCheck + 5 MB capped reads, before
 * install) and report the issues inline; Market sync only downloads and
 * checksums, installing via the same preview path. Results are handed back
 * via [onMessage] and shown on the underlying list.
 *
 * Entry points keep their initial modes: [MiniAppAddSheet] with
 * [MiniAppAddMode.Blank]/[MiniAppAddMode.Device]/[MiniAppAddMode.Url] for the
 * former rows, and [MiniAppMarketScreen] as a thin alias opening on Market.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MiniAppAddSheet(
    initialMode: MiniAppAddMode,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val runtime = remember { MiniAppsRuntime.get(context) }
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(initialMode) }
    // Drafts hoisted in the sheet: mode switches never clear typed text.
    var blankName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var urlMessage by remember { mutableStateOf<String?>(null) }
    var repos by remember { mutableStateOf(MiniAppMarket.savedRepos(context)) }
    var newRepo by remember { mutableStateOf("") }
    var syncingRepo by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<Pair<String, MarketApp>>>(emptyList()) }
    var marketMessage by remember { mutableStateOf<String?>(null) }

    // Device mode owns the picker so the sheet stays the top surface.
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            onMessage(importFromUri(context, uri))
        }
    }

    fun createBlank() {
        val name = blankName.trim().ifBlank { "New mini app" }
        scope.launch {
            busy = true
            val outcome = withContext(Dispatchers.IO) { runtime.createBlank(name) }
            busy = false
            onMessage(
                when (outcome) {
                    is SaveOutcome.Saved -> "Created ${outcome.entry.name}."
                    is SaveOutcome.Invalid -> "Could not create: ${outcome.issues.joinToString("; ")}"
                    is SaveOutcome.ProbeFailed -> "Blank page failed its probe: ${outcome.errors.joinToString("; ")}"
                    else -> "Could not create this mini app."
                },
            )
        }
    }

    fun importUrl() {
        val target = url.trim()
        scope.launch {
            busy = true
            urlMessage = null
            val result = importFromUrl(context, target)
            busy = false
            // Keep the sheet open on failure so the validation issues stay
            // visible; a successful install returns to the list.
            if (result.startsWith("Installed ")) onMessage(result) else urlMessage = result
        }
    }

    fun installMarket(repo: String, app: MarketApp) {
        scope.launch {
            busy = true
            marketMessage = null
            val result = withContext(Dispatchers.IO) {
                runCatching { MiniAppMarket.download(repo, app) }
            }
            busy = false
            val outcome = result.fold(
                onSuccess = { bytes -> installBytes(context, bytes, AppOrigin.Directory) },
                onFailure = { e -> "Download failed (size/checksum/HTTP): ${e.message ?: e.javaClass.simpleName}" },
            )
            // Same rule as From URL: success returns to the list; failures
            // (checksum, validation issues) stay visible in the sheet.
            if (outcome.startsWith("Installed ")) onMessage(outcome) else marketMessage = outcome
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalShiinaColors.current.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp).imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text("Add mini app", style = ShiinaType.Title, color = LocalShiinaColors.current.ink)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                MiniAppAddMode.entries.forEachIndexed { i, m ->
                    if (i > 0) Spacer(Modifier.width(8.dp))
                    SelectChip(
                        text = when (m) {
                            MiniAppAddMode.Blank -> "Blank"
                            MiniAppAddMode.Device -> "From device"
                            MiniAppAddMode.Url -> "From URL"
                            MiniAppAddMode.Market -> "Market"
                            MiniAppAddMode.Templates -> "Templates"
                        },
                        selected = mode == m,
                        onClick = { mode = m },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            when (mode) {
                MiniAppAddMode.Blank -> Column {
                    Text(
                        "Creates a blank page (app.json + index.html) saved through the real mini-app store. You can describe changes in chat afterwards.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    MiniAppTextField("Name", blankName) { blankName = it }
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton(
                        text = if (busy) "Creating…" else "Create",
                        onClick = { createBlank() },
                        enabled = !busy,
                        large = false,
                    )
                }
                MiniAppAddMode.Device -> Column {
                    Text(
                        "Pick a .shiinaapp / zip package from this device. It is validated before anything installs.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton(
                        text = if (busy) "Importing…" else "Choose package",
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                        enabled = !busy,
                        large = false,
                    )
                }
                MiniAppAddMode.Url -> Column {
                    Text(
                        "Downloads a .shiinaapp/zip (max 5 MB), validates it, and only then installs it.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    MiniAppTextField("Package URL", url) { url = it }
                    if (urlMessage != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(urlMessage!!, style = ShiinaType.Caption, color = LocalShiinaColors.current.bad)
                    }
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton(
                        text = if (busy) "Fetching…" else "Fetch and validate",
                        onClick = { importUrl() },
                        enabled = !busy && url.isNotBlank(),
                        large = false,
                    )
                }
                MiniAppAddMode.Templates -> MiniAppTemplatesSection(
                    onMessage = { onMessage(it) },
                )
                MiniAppAddMode.Market -> MiniAppMarketSection(
                    repos = repos,
                    onRepos = { repos = it },
                    newRepo = newRepo,
                    onNewRepo = { newRepo = it },
                    syncingRepo = syncingRepo,
                    onSyncingRepo = { syncingRepo = it },
                    entries = entries,
                    onEntries = { entries = it },
                    message = marketMessage,
                    onMessage = { marketMessage = it },
                    busy = busy,
                    onInstall = { repo, app -> installMarket(repo, app) },
                )
            }
            Spacer(Modifier.height(20.dp))
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    }
}

/**
 * Market body extracted from the former full page so both the Add sheet's
 * Market mode and the [MiniAppMarketScreen] alias render identical repos,
 * sync, entries and honest empty state. No catalog copy is invented: with
 * no saved repos the section says so plainly.
 */
@Composable
private fun MiniAppMarketSection(
    repos: List<String>,
    onRepos: (List<String>) -> Unit,
    newRepo: String,
    onNewRepo: (String) -> Unit,
    syncingRepo: String?,
    onSyncingRepo: (String?) -> Unit,
    entries: List<Pair<String, MarketApp>>,
    onEntries: (List<Pair<String, MarketApp>>) -> Unit,
    message: String?,
    onMessage: (String?) -> Unit,
    busy: Boolean,
    onInstall: (String, MarketApp) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Text(
        "Add a GitHub repository (owner/repo) that publishes miniapps/index.json and .shiinaapp files on its main branch. " +
            "Sync only downloads and checksums packages; installing always goes through validation first.",
        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
    )
    MiniAppTextField("Repository (owner/repo)", newRepo, onNewRepo)
    ShiinaButton(
        text = "Save repository",
        onClick = {
            val repo = newRepo.trim()
            val next = (repos + repo).distinct()
            onRepos(next)
            MiniAppMarket.saveRepos(context, next)
            onNewRepo("")
            onMessage("Saved $repo.")
        },
        enabled = MiniAppMarket.validRepo(newRepo),
        large = false,
    )
    if (message != null) FooterNote(message)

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
                        onSyncingRepo(repo)
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { MiniAppMarket.list(repo) }
                            }
                            onSyncingRepo(null)
                            result.onSuccess { apps ->
                                onEntries(apps.map { repo to it })
                                onMessage(if (apps.isEmpty()) "$repo synced: no apps listed." else "$repo synced: ${apps.size} app(s).")
                            }.onFailure { e ->
                                onMessage("Sync of $repo failed: ${e.message ?: e.javaClass.simpleName}")
                            }
                        }
                    },
                    trailing = {
                        TextButton(onClick = {
                            val next = repos - repo
                            onRepos(next)
                            MiniAppMarket.saveRepos(context, next)
                            onEntries(entries.filter { it.first != repo })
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
                    enabled = !busy,
                    onClick = { onInstall(repo, app) },
                )
            }
        }
        FooterNote("Tapping an entry downloads it, checks size and SHA-256, then validates and installs it like any import.")
    }
}

/**
 * Compatibility alias (checklist #24): callers that used to open the full
 * market page now get the one Add sheet opened on its Market mode. There is
 * no separate market screen anymore; repos/sync behaviour is unchanged.
 */
@Composable
fun MiniAppMarketScreen(onDismiss: () -> Unit) {
    MiniAppAddSheet(
        initialMode = MiniAppAddMode.Market,
        onDismiss = onDismiss,
        onMessage = { onDismiss() },
    )
}

/**
 * Export with include-data toggle (default off). Checklist #24: the
 * include-data choice lives in this one dialog — turning it on shows the
 * warning inline with the real row count; there is no second confirm dialog.
 * The file is shared via the existing FileProvider. Defined here so the
 * manager owns export; the run screen's menu reuses the same dialog.
 */
@Composable
fun MiniAppExportDialog(appId: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeData by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // Real row count for the inline include-data warning. Loaded once here
    // (not on toggle) so the warning is already accurate when it appears.
    val dataRows by produceState<Int?>(null, appId) {
        value = withContext(Dispatchers.IO) { runCatching { MiniAppTransfer.dataRows(context, appId) }.getOrNull() }
    }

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
                        "Warning: the package will contain this app's database" +
                            (dataRows?.let { " ($it row(s) across its tables)" } ?: "") +
                            ". Anyone with the file can read that data.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.warn,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { doExport(includeData) },
                enabled = !busy,
            ) { Text(if (busy) "Exporting…" else "Export") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
