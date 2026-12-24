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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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
 * Menu: Activity (checklist #25 — one sheet holding declared actions,
 * change log, versions and data sources as sections) and Delete. Export
 * lives in the Activity sheet foot; both keep their existing dialogs.
 * Declared actions in the sheet go through the same port (source `user`);
 * when chat is unwired the section says so instead of faking chat.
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
    var activityOpen by remember { mutableStateOf(false) }
    var exportOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }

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
    Column(Modifier.fillMaxSize().background(colors.bg).statusBarsPadding()) {
        // Top bar: back, name, overflow menu (Activity sheet + Delete).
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
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(ShiinaIcons.MoreDots, contentDescription = "More", tint = colors.ink)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Activity") }, onClick = { menuOpen = false; activityOpen = true })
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
            }
        }
    }

    if (activityOpen) {
        MiniAppActivitySheet(
            appId = appId,
            onDismiss = { activityOpen = false },
            onExport = { activityOpen = false; exportOpen = true },
            onDelete = { activityOpen = false; deleteOpen = true },
        )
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
                        // IMP-174: forget this app's per-app grants too.
                        withContext(Dispatchers.IO) {
                            runCatching { runtime.store.delete(appId) }
                            runCatching { MiniAppPermissionStore.forget(context, appId) }
                        }
                        onBack()
                    }
                }) { Text("Delete", color = colors.bad) }
            },
            dismissButton = { TextButton(onClick = { deleteOpen = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun MiniAppPageView(appId: String, entry: MiniAppEntry, runtime: MiniAppsRuntime) {
    val context = LocalContext.current
    // IMP-174: warm the in-memory permission cache off the main thread so
    // the bridge network gate and WebChromeClient prompts below are
    // memory reads, never file IO on the main thread.
    LaunchedEffect(appId) {
        withContext(Dispatchers.IO) {
            MiniAppPermissionStore.ensureLoaded(context.applicationContext)
        }
    }
    val touch = remember(appId) { PageTouch() }
    // IMP-124: scope keyed on (appId, version) so a rollback cancels the old
    // scope AND the bridge below is remembered fresh for the new version.
    val webScope = remember(appId, entry.version) { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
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
                if (!f.isFile) ByteArray(0) else f.inputStream().use { input ->
                    val buf = ByteArray(MiniAppBridge.ACTIVE_SNIFF)
                    var off = 0
                    while (off < buf.size) {
                        val n = input.read(buf, off, buf.size - off)
                        if (n <= 0) break
                        off += n
                    }
                    if (off == buf.size) buf else buf.copyOf(off)
                }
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
                if (!f.isFile) ByteArray(0) else f.inputStream().use { input ->
                    // IMP-022: read at most `cap` bytes, but grow the buffer
                    // from the file's own size — a small file never pays a
                    // full-cap (up to 16 MB) preallocation.
                    val cap = maxBytes.coerceIn(1, 16 * 1024 * 1024)
                    val out = java.io.ByteArrayOutputStream(minOf(f.length().coerceAtLeast(1L), cap.toLong()).toInt())
                    val chunk = ByteArray(8192)
                    var remaining = cap
                    while (remaining > 0) {
                        val n = input.read(chunk, 0, minOf(chunk.size, remaining))
                        if (n <= 0) break
                        out.write(chunk, 0, n)
                        remaining -= n
                    }
                    out.toByteArray()
                }
            }

            override suspend fun write(path: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
                val f = dataFile(runtime, appId, path)
                // IMP-123 disk quota: refuse writes past the per-app cap so a
                // runaway app cannot fill the internal storage.
                val root = runtime.store.filesDir(appId)
                val used = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                require(used + bytes.size <= MAX_APP_DATA_BYTES) { "mini app data quota exceeded" }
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
            // IMP-174: stored per-app grants gate bridge fetch.
            networkAllowed = { MiniAppPermissionStore.permissionsFor(context, appId).network },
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
        // IMP-124: key on (appId, version) so a rollback disposes the old
        // WebView (bound to the cancelled scope) and the factory builds the
        // rolled-back HTML instead of leaving the old page mounted.
        key(appId, entry.version) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    // IMP-174: per-app grants decide here (default: deny
                    // camera/mic/location, allow network). Grants are read
                    // fresh on every prompt, and a sense is only granted
                    // when the OS permission is also held: without
                    // ACCESS_FINE/COARSE_LOCATION, CAMERA (undeclared in
                    // the manifest, so always denied), or RECORD_AUDIO
                    // the prompt is denied even if the app is allowed.
                    webChromeClient = object : WebChromeClient() {
                        override fun onPermissionRequest(request: PermissionRequest) {
                            // IMP-123 (this pass): only the app's own origin may
                            // be granted camera/mic; anything else is denied
                            // outright. There is no in-page prompt UI to reuse
                            // here — the user prompt is the per-app permission
                            // sheet (MiniAppsScreen); without a stored grant
                            // (and the OS permission) the prompt is denied and
                            // the page sees the denial (honest status, no grant).
                            if (!MiniAppBridge.isBridgeOrigin(request.origin?.toString())) {
                                request.deny()
                                return
                            }
                            val fresh = MiniAppPermissionStore.permissionsFor(context, appId)
                            val effective = fresh.copy(
                                camera = fresh.camera && osGranted(context, android.Manifest.permission.CAMERA),
                                microphone = fresh.microphone && osGranted(context, android.Manifest.permission.RECORD_AUDIO),
                            )
                            val granted = grantsForResources(effective, request.resources)
                            if (granted.isNotEmpty() &&
                                granted.size == request.resources?.size) {
                                request.grant(granted)
                            } else {
                                request.deny()
                            }
                        }
                        override fun onGeolocationPermissionsShowPrompt(
                            origin: String?, callback: GeolocationPermissions.Callback?,
                        ) {
                            // IMP-123 (this pass): own origin only, and
                            // retain=false so a stored grant is re-checked on
                            // every prompt (previously Retain=true cached an
                            // allow in the WebView until restart, surviving
                            // an in-session revocation in the sheet).
                            if (!MiniAppBridge.isBridgeOrigin(origin)) {
                                callback?.invoke(origin, false, false)
                                return
                            }
                            val fresh = MiniAppPermissionStore.permissionsFor(context, appId)
                            val allowed = fresh.location && osGrantedAll(
                                context,
                                android.Manifest.permission.ACCESS_FINE_LOCATION,
                                android.Manifest.permission.ACCESS_COARSE_LOCATION,
                                requireAll = false,
                            )
                            callback?.invoke(origin, allowed, false)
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
                            // IMP-174: external subresources (CDN/fetch/ws)
                            // follow the same stored Network grant as
                            // bridge http/download; read fresh (memory
                            // cache) on every request.
                            externalNetworkAllowed = {
                                MiniAppPermissionStore.permissionsFor(context, appId).network
                            },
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
}

/** IMP-174: true when the OS currently grants [permission] to this app. */
internal fun osGranted(context: Context, permission: String): Boolean =
    androidx.core.content.ContextCompat.checkSelfPermission(context, permission) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

/**
 * IMP-174: location needs either fine or coarse ([requireAll] = false);
 * any-of is the geolocation rule, all-of covers if that ever changes.
 */
internal fun osGrantedAll(context: Context, vararg permissions: String, requireAll: Boolean = true): Boolean {
    if (permissions.isEmpty()) return true
    val results = permissions.map { osGranted(context, it) }
    return if (requireAll) results.all { it } else results.any { it }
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

/** IMP-123: per-mini-app on-disk quota for `data/files/` writes (50 MB). */
internal const val MAX_APP_DATA_BYTES: Long = 50L * 1024 * 1024
