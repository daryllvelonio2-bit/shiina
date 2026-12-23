package com.example.shiina.miniapps

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.shiina.core.miniapp.ActionKind
import com.example.shiina.core.miniapp.PageCaller
import com.example.shiina.core.miniapp.ActionResult
import com.example.shiina.core.miniapp.MiniAppEntry
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID

/**
 * P211: run one mini app. Mount contract (host wires exactly this):
 * `MiniAppRunRoot(appId = id, onBack = { pop() })` — [host] is optional;
 * when null the runtime's default host is used (ai/script reject honestly,
 * ask_shiina reports unwired). The WebView loads the current version's
 * `ui` entry from `filesDir/miniapps/<id>/versions/<n>/` over
 * `https://app.shiina.local/`; the bridge only calls core `MiniAppPort`
 * methods that exist (`run`/`query`/`undo`/`batchOf`/`file`).
 *
 * Menu: Change log, Versions, Data sources, Export, Delete — the sheets
 * live in MiniAppSheets.kt. Chat record/query/undo below go through the
 * same port (declared actions only); when chat is unwired by the host the
 * panel says so instead of faking a conversation.
 */
@Composable
fun MiniAppRunRoot(
    appId: String,
    onBack: () -> Unit,
    host: com.example.shiina.core.miniapp.MiniAppHost? = null,
) {
    val context = LocalContext.current
    val runtime = remember(appId, host) {
        MiniAppsRuntime.get(context).also { if (host != null) it.hostOverride = host }
    }
    val scope = rememberCoroutineScope()
    val dataVersion by runtime.changes.collectAsState()

    var entry by remember(appId) { mutableStateOf<MiniAppEntry?>(null) }
    var loadError by remember(appId) { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<MiniAppSheetKind?>(null) }
    var exportOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }
    var showChat by remember { mutableStateOf(false) }

    LaunchedEffect(appId, dataVersion[appId]) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val e = runtime.store.entry(appId) ?: return@runCatching null
                // Opening counts as use; the port also throttles touches on query/run.
                runCatching { runtime.store.update(appId) { it.copy(usedMs = runtime.store.clock()) } }
                e.copy(usedMs = System.currentTimeMillis())
            }.getOrElse { loadError = it.message ?: it.javaClass.simpleName; null }
        }
        entry = loaded
    }

    val current = entry
    val colors = LocalShiinaColors.current
    Column(Modifier.fillMaxSize().background(colors.bg)) {
        // Top bar: back, name, chat toggle, overflow menu.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = colors.ink)
            }
            Text(
                current?.name ?: "Mini app",
                style = ShiinaType.Title, color = colors.ink,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { showChat = !showChat }) {
                Icon(
                    ShiinaIcons.Chats, contentDescription = "Chat actions",
                    tint = if (showChat) colors.accent else colors.ink2,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(ShiinaIcons.MoreDots, contentDescription = "More", tint = colors.ink)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Change log") }, onClick = { menuOpen = false; sheet = MiniAppSheetKind.Log })
                    DropdownMenuItem(text = { Text("Versions") }, onClick = { menuOpen = false; sheet = MiniAppSheetKind.Versions })
                    DropdownMenuItem(text = { Text("Data sources") }, onClick = { menuOpen = false; sheet = MiniAppSheetKind.Feeds })
                    DropdownMenuItem(text = { Text("Export…") }, onClick = { menuOpen = false; exportOpen = true })
                    DropdownMenuItem(
                        text = { Text("Delete", color = colors.bad) },
                        onClick = { menuOpen = false; deleteOpen = true },
                    )
                }
            }
        }

        when {
            loadError != null -> Text(
                "Could not open this mini app: $loadError",
                style = ShiinaType.Body, color = colors.bad,
                modifier = Modifier.padding(16.dp),
            )
            current == null -> Text(
                "This mini app no longer exists.",
                style = ShiinaType.Body, color = colors.ink3,
                modifier = Modifier.padding(16.dp),
            )
            else -> {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    MiniAppPageView(appId = appId, entry = current, runtime = runtime)
                }
                if (showChat) {
                    MiniAppChatPanel(appId = appId, runtime = runtime)
                }
            }
        }
    }

    when (sheet) {
        MiniAppSheetKind.Log -> MiniAppLogSheet(appId) { sheet = null }
        MiniAppSheetKind.Versions -> MiniAppVersionsSheet(appId) { sheet = null }
        MiniAppSheetKind.Feeds -> MiniAppFeedsSheet(appId) { sheet = null }
        null -> Unit
    }

    if (exportOpen) {
        MiniAppExportDialog(appId = appId, onDismiss = { exportOpen = false }, onDone = { exportOpen = false })
    }

    if (deleteOpen) {
        AlertDialog(
            onDismissRequest = { deleteOpen = false },
            title = { Text("Delete ${current?.name ?: appId}?") },
            text = { Text("This removes the app, its versions and its data from this device. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteOpen = false
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { runtime.store.delete(appId) } }
                        onBack()
                    }
                }) { Text("Delete", color = colors.bad) }
            },
            dismissButton = { TextButton(onClick = { deleteOpen = false }) { Text("Cancel") } },
        )
    }
}

enum class MiniAppSheetKind { Log, Versions, Feeds }

@Composable
private fun MiniAppPageView(appId: String, entry: MiniAppEntry, runtime: MiniAppsRuntime) {
    val context = LocalContext.current
    val touch = remember(appId) { PageTouch() }
    val webScope = remember(appId) { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val filesRoot: File = runtime.store.uiDir(appId)
    val manifest = remember(appId, entry.version) {
        runCatching { runtime.store.manifest(appId, entry.version) }.getOrNull()
    }

    var picking by remember(appId) { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        picking?.complete(uri)
        picking = null
    }

    val ui = remember(appId, context) {
        object : MiniAppBridge.Ui {
            override suspend fun toast(text: String) {
                withContext(Dispatchers.Main) { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
            }

            override suspend fun shareText(text: String) {
                withContext(Dispatchers.Main) {
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(intent, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }

            override suspend fun shareFile(path: String) {
                val uri = fileUri(context, runtime, appId, path, asText = false)
                withContext(Dispatchers.Main) {
                    val intent = Intent(Intent.ACTION_SEND).setType("*/*")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(Intent.createChooser(intent, "Share file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }

            override suspend fun openFile(path: String, asText: Boolean) {
                val uri = fileUri(context, runtime, appId, path, asText = asText)
                val mime = if (asText) "text/plain" else "*/*"
                withContext(Dispatchers.Main) {
                    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }.onFailure {
                        Toast.makeText(context, "No app can open that file.", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            override suspend fun head(path: String): ByteArray = withContext(Dispatchers.IO) {
                val f = dataFile(runtime, appId, path)
                if (!f.isFile) ByteArray(0) else f.inputStream().use { it.readBytes().copyOf(MiniAppBridge.ACTIVE_SNIFF) }
            }

            override suspend fun pickFile(accept: String?): String? {
                val deferred = CompletableDeferred<Uri?>()
                picking = deferred
                withContext(Dispatchers.Main) {
                    // Stored under data/files/ below; SAF mime filter is best-effort.
                    picker.launch(accept?.takeIf { it.isNotBlank() } ?: "*/*")
                }
                val uri = deferred.await() ?: return null
                return withContext(Dispatchers.IO) {
                    val rel = "pick-${UUID.randomUUID()}.bin"
                    val dest = dataFile(runtime, appId, rel)
                    dest.parentFile?.mkdirs()
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    } ?: return@withContext null
                    rel
                }
            }

            override suspend fun read(path: String, maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
                val f = dataFile(runtime, appId, path)
                if (!f.isFile) ByteArray(0) else f.inputStream().use { it.readBytes().copyOf(maxBytes.coerceIn(1, 16 * 1024 * 1024)) }
            }

            override suspend fun write(path: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
                val f = dataFile(runtime, appId, path)
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
            }

            override suspend fun list(path: String): List<String> = withContext(Dispatchers.IO) {
                val root = runtime.store.filesDir(appId).canonicalFile
                val dir = if (path.isBlank()) root else dataFile(runtime, appId, path)
                if (!dir.isDirectory) return@withContext emptyList()
                dir.walkTopDown().maxDepth(4).filter { it.isFile }.take(500)
                    .map { it.toRelativeString(root).replace(File.separatorChar, '/') }.toList()
            }
        }
    }

    var webViewRef by remember(appId, entry.version) { mutableStateOf<WebView?>(null) }

    val bridge = remember(appId, entry.version) {
        MiniAppBridge(
            appId = appId,
            port = runtime.port,
            scope = webScope,
            post = { script ->
                // evaluateJavascript must run on the main thread; posts arrive from IO.
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    webViewRef?.evaluateJavascript(script, null)
                }
            },
            ui = ui,
            scriptsAvailable = { runtime.host.scriptsAvailable() },
            page = touch,
            // IMP-123: bridge calls only from the app's own origin.
            currentOrigin = { webViewRef?.url },
        )
    }

    DisposableEffect(appId, entry.version) {
        val watchJob = bridge.watch(runtime.changes)
        onDispose {
            watchJob.cancel()
            webScope.cancel("page closed")
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    // IMP-123: mini apps no longer auto-grant camera/mic/
                    // location. Deny by default; the OS permission still
                    // gates anything granted, and a future per-app grant
                    // store can allowlist specific resources here.
                    webChromeClient = object : WebChromeClient() {
                        override fun onPermissionRequest(request: PermissionRequest) {
                            request.deny()
                        }
                        override fun onGeolocationPermissionsShowPrompt(
                            origin: String?, callback: GeolocationPermissions.Callback?,
                        ) {
                            callback?.invoke(origin, false, false)
                        }
                    }
                    setOnTouchListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) touch.touched()
                        false
                    }
                    if (manifest != null) {
                        MiniAppWebSetup.install(
                            web = this,
                            appId = appId,
                            uiDir = filesRoot,
                            manifest = manifest,
                            bridge = bridge,
                            probeMode = false,
                            onRenderGone = { /* WebView is recreated on next composition/version change. */ },
                        )
                        loadUrl(MiniAppWebSetup.entryUrl(manifest))
                    }
                    webViewRef = this
                }
            },
            onRelease = { web ->
                web.stopLoading()
                web.loadUrl("about:blank")
                web.destroy()
                if (webViewRef === web) webViewRef = null
            },
        )
        if (manifest == null) {
            Text(
                "This mini app's page could not be read (its manifest is missing or damaged).",
                style = ShiinaType.Body, color = LocalShiinaColors.current.bad,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

private fun dataFile(runtime: MiniAppsRuntime, appId: String, rel: String): File {
    val root = runtime.store.filesDir(appId).canonicalFile
    val target = File(root, rel).canonicalFile
    require(target.path.startsWith(root.path + File.separator) || target.path == root.path) { "path escapes data/files" }
    return target
}

/** Copies a `data/files` entry to the export cache and returns a FileProvider URI (existing provider only). */
internal fun fileUri(context: Context, runtime: MiniAppsRuntime, appId: String, rel: String, asText: Boolean): Uri {
    val source = dataFile(runtime, appId, rel)
    require(source.isFile) { "no such file: $rel" }
    val name = (if (asText && !source.name.endsWith(".txt", true)) source.name + ".txt" else source.name)
    return MiniAppTransfer.writeExportFile(context, name) { out -> source.copyTo(out, overwrite = true) }
    // Note: asText renames to .txt so viewers show it as plain text, not runnable markup.
}

/**
 * P211 chat panel: record/query/undo through the core port with declared
 * actions from the real manifest. No chat engine is wired in Shiina yet, so
 * free-form "ask Shiina/it" is honestly unavailable — the panel only runs
 * actions the manifest declares, via `port.run` (source `user`), and shows
 * the port's rejection text when an action cannot run.
 */
@Composable
private fun MiniAppChatPanel(appId: String, runtime: MiniAppsRuntime) {
    val scope = rememberCoroutineScope()
    val manifest by produceState<com.example.shiina.core.miniapp.MiniAppManifest?>(null, appId) {
        value = withContext(Dispatchers.IO) { runCatching { runtime.store.manifest(appId) }.getOrNull() }
    }
    var result by remember(appId) { mutableStateOf<String?>(null) }
    var busyAction by remember(appId) { mutableStateOf<String?>(null) }
    val colors = LocalShiinaColors.current

    Column(
        Modifier.fillMaxWidth().heightIn(max = 320.dp)
            .background(colors.surface)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text("Chat actions", style = ShiinaType.Title, color = colors.ink)
        Text(
            "Runs this app's declared actions through the same core port the page bridge uses. " +
                "Free-form chat with Shiina is not wired for mini apps yet.",
            style = ShiinaType.Caption, color = colors.ink3,
        )
        val m = manifest
        if (m == null) {
            Text("Manifest unavailable.", style = ShiinaType.Caption, color = colors.bad)
        } else if (m.actions.isEmpty()) {
            Text("This app declares no actions.", style = ShiinaType.Caption, color = colors.ink3)
        } else {
            m.actions.entries.sortedBy { it.key }.forEach { (name, decl) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = ShiinaType.Body, color = colors.ink)
                        Text(
                            "${decl.kind.name}" + (decl.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()),
                            style = ShiinaType.Caption, color = colors.ink3,
                        )
                    }
                    TextButton(
                        enabled = busyAction == null,
                        onClick = {
                            busyAction = name
                            scope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    runCatching {
                                        when (decl.kind) {
                                            ActionKind.query, ActionKind.aggregate -> runtime.port.query(
                                                appId, name, null, JsonObject(emptyMap()), forModel = false,
                                            )
                                            else -> runtime.port.run(
                                                appId, name, JsonObject(emptyMap()), "user",
                                                allowAsk = true, page = PageCaller { true },
                                            )
                                        }
                                    }
                                }
                                busyAction = null
                                result = outcome.fold(
                                    onSuccess = { r -> describeResult(name, r) },
                                    onFailure = { e -> "$name failed: ${e.message ?: e.javaClass.simpleName}" },
                                )
                            }
                        },
                    ) { Text(if (busyAction == name) "Running…" else "Run") }
                }
            }
            Text(
                "Actions run with no parameters. If an action needs parameters, use a declared query from the page, or say so in chat once it is wired.",
                style = ShiinaType.Hint, color = colors.ink3,
            )
        }
        if (result != null) {
            Spacer(Modifier.height(6.dp))
            Text(result!!, style = ShiinaType.Caption, color = colors.ink)
        }
        TextButton(onClick = {
            scope.launch {
                val log = withContext(Dispatchers.IO) {
                    runCatching { runtime.store.engine(appId, runtime.zone).recent(5) }.getOrDefault(emptyList())
                }
                result = if (log.isEmpty()) "No recent changes to undo."
                else log.firstOrNull { it.action != "undo" && !it.action.startsWith("undo:") }
                    ?.let { "Latest undoable batch is #${it.batch} (${it.summary}). Open Change log to undo it." }
                    ?: "No undoable batch in the recent change log."
            }
        }) { Text("What can I undo?") }
    }
}

private fun describeResult(action: String, r: ActionResult): String = when (r) {
    is ActionResult.Wrote -> "$action done: ${r.op} batch #${r.batch}, ${r.rows.size} row(s)." +
        (r.note?.let { " $it" }.orEmpty())
    is ActionResult.Rows -> "$action returned ${r.rows.size} of ${r.total} row(s): " +
        r.rows.take(3).joinToString("; ") { row -> row.joinToString(", ") { cellText(it) } }
    is ActionResult.Rejected -> "$action was rejected (${r.code}): ${r.message}"
    is ActionResult.Deferred -> "$action needs the host (${r.decl.kind.name}) and was not carried out."
}

private fun cellText(e: kotlinx.serialization.json.JsonElement): String = when (e) {
    is JsonPrimitive -> e.content
    else -> e.toString()
}
