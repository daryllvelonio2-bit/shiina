package com.example.shiina.chat

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.UserManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.shiina.MainActivity
import com.example.shiina.a11y.AnyAppAccessibilityService
import com.example.shiina.browser.BrowserStore
import com.example.shiina.core.agent.GeneratedAudio
import com.example.shiina.core.agent.GeneratedPhoto
import com.example.shiina.core.agent.GeneratedVideo
import com.example.shiina.device.SystemPackages
import com.example.shiina.core.cap.audio.AudioPort
import com.example.shiina.core.cap.devicefiles.DeviceDirectoryHint
import com.example.shiina.core.cap.devicefiles.DeviceFilePage
import com.example.shiina.core.cap.devicefiles.DeviceFilesPort
import com.example.shiina.core.cap.image.ImagePort
import com.example.shiina.core.cap.sandbox.FolderEntry
import com.example.shiina.core.cap.sandbox.FolderFileImporter
import com.example.shiina.core.cap.sandbox.FolderFiles
import com.example.shiina.core.cap.sandbox.FolderPage
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.core.cap.transcribe.TranscribeError
import com.example.shiina.core.cap.transcribe.TranscribePort
import com.example.shiina.core.cap.transcribe.Transcript
import com.example.shiina.core.cap.video.SavedVideo
import com.example.shiina.core.cap.video.VideoError
import com.example.shiina.core.cap.video.VideoFrame
import com.example.shiina.core.cap.video.VideoGenerationPort
import com.example.shiina.core.cap.video.VideoGenerationRequest
import com.example.shiina.core.cap.video.VideoInfo
import com.example.shiina.core.cap.video.VideoPort
import com.example.shiina.core.cap.video.VideoTake
import com.example.shiina.core.model.GeneratedImage
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageError
import com.example.shiina.core.model.ImageModel
import com.example.shiina.core.model.ImageReference
import com.example.shiina.core.model.ImageRequest
import com.example.shiina.core.model.ImageResponse
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelHttp
import com.example.shiina.core.model.SavedAudio
import com.example.shiina.core.model.StoredAudio
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.TtsError
import com.example.shiina.core.model.TtsModel
import com.example.shiina.core.model.TtsRequest
import com.example.shiina.core.model.TtsResponse
import com.example.shiina.core.model.VideoCapabilities
import com.example.shiina.core.model.VideoJobStage
import com.example.shiina.core.model.VideoModel
import com.example.shiina.core.model.VideoModelError
import com.example.shiina.core.model.VideoRequest
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.AppCopies
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.self.SelfConfig
import com.example.shiina.core.self.SelfPort
import com.example.shiina.core.self.SelfResult
import com.example.shiina.core.self.SelfScreen
import com.example.shiina.core.self.SelfSite
import com.example.shiina.core.self.SelfStatus
import com.example.shiina.core.workspace.DeviceFileEntry
import com.example.shiina.core.workspace.DeviceFileImport
import com.example.shiina.core.workspace.DeviceFileSearchQuery
import com.example.shiina.core.workspace.DeviceFileSearchResult
import com.example.shiina.core.workspace.SandboxError
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.core.workspace.WorkspaceFileGate
import com.example.shiina.files.SandboxWorkspaceDirs
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.TtsEngine
import com.example.shiina.core.trigger.rescheduledTo
import com.example.shiina.core.trigger.reopenedIfRanAndMoved
import com.example.shiina.ui.theme.ShiinaAccent
import com.example.shiina.ui.theme.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import kotlin.math.max

/**
 * App-side host for the phone/self/general tool ports (P112 self, P115
 * general, P116 self-config contract).
 *
 * This file owns: [AndroidSelfPort] (core `SelfPort`), the clipboard +
 * notification helpers the general/self tools need, and the callback
 * registry ShiinaApp will later use to open its own pages.
 *
 * CONTRACT for ShiinaApp (later wave — do not break):
 * - Register a handler with [SelfScreenRegistry.register] mapping each
 *   [SelfScreen] wire name ("chat","settings","memory","plans","browser",
 *   "models","usage","about") to a `(Context, note) -> Boolean` that
 *   navigates the foreground UI and returns true when it actually opened.
 * - Until then [AndroidSelfPort.openScreen] sends an Intent to
 *   [MainActivity] with extras `shiina.self_screen=<wire>` +
 *   `shiina.self_note=<note>` and reports `requested=true, detached` —
 *   the host consumes those extras (or its registry) in a later wave.
 *   If MainActivity cannot be resolved, it returns `not_supported` honestly.
 * - [AndroidSelfPort.openFile] likewise sends MainActivity an Intent with
 *   `shiina.self_file=<path>`; without a registered file viewer handler it
 *   reports `not_supported` after the intent attempt (never fake-opened).
 */
object SelfScreenRegistry {
    private val handlers = mutableMapOf<String, (Context, String?) -> Boolean>()

    /** Register (or replace) the foreground handler for a screen wire name. */
    @Synchronized
    fun register(wire: String, handler: (Context, String?) -> Boolean) {
        handlers[wire] = handler
    }

    /** Remove a handler (e.g. when the composable leaves composition). */
    @Synchronized
    fun unregister(wire: String) {
        handlers.remove(wire)
    }

    @Synchronized
    fun handler(wire: String): ((Context, String?) -> Boolean)? = handlers[wire]

    @Synchronized
    fun count(): Int = handlers.size
}

/**
 * Android [SelfPort]: clipboard put, notification post (with
 * POST_NOTIFICATIONS check), ACTION_VIEW for links, MainActivity intents
 * for own pages. Browser/site methods honestly return `not_supported`
 * (Shiina has no user-browser surface this wave).
 */
class AndroidSelfPort(private val context: Context) : SelfPort {

    private val appContext = context.applicationContext

    override suspend fun status(): SelfStatus {
        val pm = appContext.packageManager
        val version = runCatching {
            val info = pm.getPackageInfo(appContext.packageName, 0)
            @Suppress("DEPRECATION") info.versionName?.toString().orEmpty()
        }.getOrDefault("")
        val notificationsAllowed = NotificationManagerCompat.from(appContext).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED)
        return SelfStatus(
            appVersion = version,
            appBuild = runCatching {
                val field = Class.forName("${appContext.packageName}.BuildConfig")
                    .getField("GIT_HASH")
                field.get(null)?.toString().orEmpty()
            }.getOrDefault(""),
            sdk = Build.VERSION.SDK_INT,
            foreground = false, // no process-foreground probe this wave; do not fake
            accessibility = if (AnyAppAccessibilityService.isEnabled()) "on" else "off",
            builtinShell = "none",
            notificationsAllowed = notificationsAllowed,
            batteryUnrestricted = null,
            // Shiina probes the WebView provider via androidx.webkit (not in
            // Shiina's catalog); the platform equivalent is an ACTION_VIEW
            // resolve for https plus a live store tab. Report available only
            // when both hold, never fake it.
            browserAvailable = runCatching {
                val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                appContext.packageManager.resolveActivity(view, 0) != null &&
                    BrowserStore.of(appContext).tabs.value.isNotEmpty()
            }.getOrDefault(false),
            // No configured search provider in Shiina yet (no provider store),
            // so web_search is honestly not configured; web_fetch uses
            // DirectFetch via ChatLoopRunner and needs no provider.
            webSearchConfigured = false,
            userPageHost = BrowserStore.of(appContext).currentTab?.let { tab ->
                runCatching { Uri.parse(tab.url.value).host }.getOrNull()
            },
            userPageTitle = BrowserStore.of(appContext).currentTab?.title?.value,
            keptPages = if (BrowserStore.of(appContext).keptPage.value != null) 1 else 0,
            sandbox = sandboxStatusName(appContext),
            // P122: names of the MCP servers the user enabled (config only —
            // live connection state is per-run in McpConnections, not faked).
            mcpServers = runCatching {
                com.example.shiina.mcpbridge.McpServerStore.load(appContext)
                    .filter { it.enabled }
                    .map { it.name.ifBlank { it.id } }
            }.getOrDefault(emptyList()),
        )
    }

    override suspend fun openScreen(screen: SelfScreen, note: String?): SelfResult {
        // Foreground registry first (ShiinaApp registers in a later wave).
        SelfScreenRegistry.handler(screen.wire)?.let { handler ->
            val opened = runCatching { handler(appContext, note) }.getOrDefault(false)
            return if (opened) {
                SelfResult(ok = true, opened = true, foreground = true)
            } else {
                SelfResult(ok = false, reason = "open_failed")
            }
        }
        // Fallback contract: MainActivity intent with self_screen extra.
        val intent = Intent(appContext, MainActivity::class.java).apply {
            putExtra(EXTRA_SELF_SCREEN, screen.wire)
            note?.let { putExtra(EXTRA_SELF_NOTE, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val resolved = runCatching { appContext.packageManager.resolveActivity(intent, 0) }.getOrNull()
            ?: return SelfResult(ok = false, reason = "not_supported")
        return runCatching {
            appContext.startActivity(intent)
            // We handed the request to the UI; it may ignore the extra until
            // it consumes it. Report requested, not opened.
            SelfResult(ok = true, requested = true, foreground = false)
        }.getOrElse { SelfResult(ok = false, reason = "open_failed") }
    }

    override suspend fun openFile(path: String, name: String?): SelfResult {
        // No in-app file viewer this wave: send the documented contract intent
        // to MainActivity; if nobody consumes it, say so honestly.
        val intent = Intent(appContext, MainActivity::class.java).apply {
            putExtra(EXTRA_SELF_FILE, path)
            name?.let { putExtra(EXTRA_SELF_FILE_NAME, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val resolved = runCatching { appContext.packageManager.resolveActivity(intent, 0) }.getOrNull()
            ?: return SelfResult(ok = false, reason = "not_supported")
        return runCatching {
            appContext.startActivity(intent)
            SelfResult(ok = true, requested = true, foreground = false)
        }.getOrElse { SelfResult(ok = false, reason = "open_failed") }
    }

    override suspend fun notify(title: String, body: String, screen: SelfScreen?): SelfResult {
        if (!AndroidSelfPort.canPostNotifications(appContext)) {
            return SelfResult(ok = false, reason = "permission_missing")
        }
        return runCatching {
            AndroidSelfPort.postNotification(appContext, title, body, screen)
            SelfResult(ok = true, notified = true, foreground = false)
        }.getOrElse { SelfResult(ok = false, reason = "notify_failed") }
    }

    override suspend fun copy(text: String): Boolean = putClipboard(appContext, text)

    /**
     * Late-bound confirmation callback wired by the run host. Called whenever
     * opening a browser URL/search would have to fall back to the user's main
     * screen because the virtual display is unavailable. Null = refuse.
     */
    @Volatile
    var askMainScreen: (suspend (what: String) -> Boolean)? = null

    override suspend fun openInBrowser(url: String, show: Boolean, reason: String?): SelfResult {
        // No user-browser surface this wave. When showing, open through
        // Shiina's virtual screen when it is up — a plain ACTION_VIEW would
        // pop the user's browser onto their main screen; if unavailable, ask
        // first instead of falling back blindly.
        if (!show) return SelfResult(ok = false, reason = "not_supported")
        val host = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(appContext)
        if (host.ensureDisplay() != null) {
            return when (host.openView(Intent.ACTION_VIEW, url, null)) {
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_OK,
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_OK_COLD_IGNORED ->
                    SelfResult(ok = true, opened = true)
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_UNRESOLVED ->
                    SelfResult(ok = false, reason = "not_supported")
                else -> SelfResult(ok = false, reason = "open_failed")
            }
        }
        if (!com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.confirm("Opening $url in browser", askMainScreen)) {
            return SelfResult(ok = false, reason = com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.DECLINED_CODE)
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = runCatching { appContext.packageManager.resolveActivity(intent, 0) }.getOrNull()
            ?: return SelfResult(ok = false, reason = "not_supported")
        return runCatching {
            appContext.startActivity(intent)
            SelfResult(ok = true, opened = true)
        }.getOrElse { SelfResult(ok = false, reason = "open_failed") }
    }

    override suspend fun searchInBrowser(query: String, show: Boolean): SelfResult {
        if (!show) return SelfResult(ok = false, reason = "not_supported")
        val uri = "https://www.google.com/search?q=" + Uri.encode(query)
        val host = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(appContext)
        if (host.ensureDisplay() != null) {
            return when (host.openView(Intent.ACTION_VIEW, uri, null)) {
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_OK,
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_OK_COLD_IGNORED ->
                    SelfResult(ok = true, opened = true)
                com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.START_UNRESOLVED ->
                    SelfResult(ok = false, reason = "not_supported")
                else -> SelfResult(ok = false, reason = "open_failed")
            }
        }
        if (!com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.confirm("Searching \"$query\" in browser", askMainScreen)) {
            return SelfResult(ok = false, reason = com.example.shiina.cap.phone.vdisplay.MainScreenLaunchGate.DECLINED_CODE)
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = runCatching { appContext.packageManager.resolveActivity(intent, 0) }.getOrNull()
            ?: return SelfResult(ok = false, reason = "not_supported")
        return runCatching {
            appContext.startActivity(intent)
            SelfResult(ok = true, opened = true)
        }.getOrElse { SelfResult(ok = false, reason = "open_failed") }
    }

    override suspend fun sites(): List<SelfSite> = emptyList()

    override suspend fun loginSite(host: String): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    override suspend fun confirmLogin(): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    companion object {
        const val EXTRA_SELF_SCREEN = "shiina.self_screen"
        const val EXTRA_SELF_NOTE = "shiina.self_note"
        const val EXTRA_SELF_FILE = "shiina.self_file"
        const val EXTRA_SELF_FILE_NAME = "shiina.self_file_name"

        const val CHANNEL_ID = "shiina_self"
        const val SELF_SUMMARY_BASE = 28_000

        /** Core sandbox status name for `self_status` (Shiina sandboxName parity). */
        fun sandboxStatusName(context: Context): String {
            val status = runCatching {
                com.example.shiina.files.SandboxPortImpl(context.applicationContext).status()
            }.getOrNull() ?: return "unsupported"
            return when (status) {
                is SandboxStatus.Ready -> if (status.network) "ready (network)" else "ready"
                is SandboxStatus.Installing -> "installing"
                is SandboxStatus.Broken -> "broken"
                SandboxStatus.NotInstalled -> "not_installed"
                is SandboxStatus.Unsupported -> "unsupported"
            }
        }

        fun canPostNotifications(context: Context): Boolean {
            val ctx = context.applicationContext
            val managerEnabled = NotificationManagerCompat.from(ctx).areNotificationsEnabled()
            if (!managerEnabled) return false
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }

        /** Write [text] to the clipboard. Returns false when unavailable (background read limits do not apply to writes). */
        fun putClipboard(context: Context, text: String): Boolean {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            return runCatching {
                cm.setPrimaryClip(ClipData.newPlainText("Shiina", text))
                true
            }.getOrDefault(false)
        }

        fun postNotification(context: Context, title: String, body: String, screen: SelfScreen?): Boolean {
            val ctx = context.applicationContext
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
            // IMP-191 silence-when-foreground: Shiina is on screen and the
            // target screen is already showing (null screen or the wire
            // the user is on cannot be read here, so only the null/general
            // case with the app foregrounded is silenced by the caller via
            // AppForeground; a targeted screen always posts).
            if (screen == null && com.example.shiina.notifications.AppForeground.appInForeground) {
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(CHANNEL_ID, "Shiina", NotificationManager.IMPORTANCE_DEFAULT)
                channel.group = "com.example.shiina.TASKS" // IMP-191 verify: unified task group
                nm.createNotificationChannel(channel)
            }
            val contentIntent = Intent(ctx, MainActivity::class.java).apply {
                screen?.let { putExtra(EXTRA_SELF_SCREEN, it.wire) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pending = PendingIntent.getActivity(
                ctx, screen?.wire.hashCode(),
                contentIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(ctx.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(pending)
                // IMP-191 verify: self notifications join the ONE unified
                // task group (GROUP_KEY) under its summary row; the old
                // TASKS.self.<screen> groups fragmented into husks with
                // no visible summary once collapsed.
                .setGroup("com.example.shiina.TASKS") // IMP-191 verify: unified task group
                .setAutoCancel(true)
                .build()
            return runCatching {
                val mgr = NotificationManagerCompat.from(ctx)
                mgr.notify(screen?.wire.hashCode() ?: 1001, notification)
                // IMP-191 verify: keep a summary posted in the unified
                // group so children collapse under it.
                val summary = NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(ctx.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info)
                    .setContentTitle("Shiina")
                    .setStyle(NotificationCompat.InboxStyle())
                    .setGroup("com.example.shiina.TASKS") // IMP-191 verify: unified task group
                    .setGroupSummary(true)
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build()
                mgr.notify(SELF_SUMMARY_BASE + ((screen?.wire ?: "general").hashCode() and 0x3FF), summary)
                true
            }.getOrDefault(false)
        }
    }
}

/** Clipboard / notification helpers shared by general + self tools (P115). */
object PhoneToolsHost {
    fun putClipboard(context: Context, text: String): Boolean = AndroidSelfPort.putClipboard(context, text)
    fun canPostNotifications(context: Context): Boolean = AndroidSelfPort.canPostNotifications(context)
    fun postNotification(context: Context, title: String, body: String, screen: SelfScreen? = null): Boolean =
        AndroidSelfPort.postNotification(context, title, body, screen)

    /**
     * P127 honesty surface for the phone-data auto-grant fallback: the real
     * runtime-permission state (never a claim of a grant this process did
     * not make) plus the DeviceAccess special-access verdicts, so a caller
     * deciding "grant or operate the app" reads one place. No helper/shell
     * exists in Shiina, so one-go helper grants are honestly unavailable;
     * missing permissions fall back to operating the app UI.
     */
    fun permissionStates(context: Context, permissions: List<String>): Map<String, Boolean> {
        val ctx = context.applicationContext
        return permissions.associateWith { perm ->
            ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun specialAccessStates(context: Context): Map<String, Boolean> {
        val ctx = context.applicationContext
        return mapOf(
            "notifications" to DeviceAccess.notificationsGranted(ctx),
            "accessibility" to DeviceAccess.accessibilityEnabled(ctx),
            "overlay" to DeviceAccess.overlayGranted(ctx),
            "batteryUnrestricted" to DeviceAccess.ignoringBatteryOptimizations(ctx),
            "notificationAccess" to DeviceAccess.notificationAccessEnabled(ctx),
            "defaultAssistant" to DeviceAccess.defaultAssistantHeld(ctx),
        )
    }
}

// ============================================================================
// P115–P119 app-side ports (wave 9C).
//
// Shared workspace plumbing for the media/device ports: every read/write goes
// through core's WorkspaceFileGate on the real per-conversation workspace dir
// (SandboxWorkspaceDirs.dirFor), under the sandbox tree's shared lease when
// the host supplied a SandboxPortImpl — the same gate Shiina's Android*Port
// classes use, with paths translated 1:1 (Shiina SandboxDirs → Shiina's
// SandboxWorkspaceDirs, Shiina WorkspaceKey → the conversation id string).
// ============================================================================

/** `/workspace/...` → relative path inside the workspace; null when outside/unsafe. */
internal fun workspaceRel(path: String): String? {
    val prefix = SandboxPaths.WORKSPACE + "/"
    val p = path.trim()
    if (!p.startsWith(prefix)) return null
    val rel = p.removePrefix(prefix)
    if (rel.isEmpty()) return null
    if (rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
    return rel
}

/** Display-name hint → safe file name (no separators/control chars), extension kept or added by caller. */
internal fun workspaceSafeName(raw: String): String {
    val safe = raw.trim().replace(Regex("[^A-Za-z0-9._ \\-]"), "_").trim(' ', '.', '-')
        .let { it.ifBlank { "file" } }.take(80)
    return safe
}

internal fun workspaceBaseName(hint: String?, fallbackText: String, mime: String, extOf: (String) -> String): String {
    val raw = hint?.takeIf { it.isNotBlank() } ?: fallbackText.lineSequence().firstOrNull().orEmpty().take(24)
    val safe = workspaceSafeName(raw)
    return if (safe.substringAfterLast('.', "").isEmpty()) "$safe.${extOf(mime)}" else safe
}

internal class WorkspaceIo(
    private val context: Context,
    private val conversationId: String,
    private val tree: com.example.shiina.core.workspace.SandboxTree? = null,
) {
    private val appContext: Context = context.applicationContext
    val gate: WorkspaceFileGate get() = com.example.shiina.files.AndroidFdSys.gate
    val root: File get() = SandboxWorkspaceDirs.dirFor(appContext, conversationId)

    suspend fun <T> shared(block: suspend () -> T): T =
        if (tree != null) tree.shared { block() } else withContext(Dispatchers.IO) { block() }

    suspend fun readBytes(path: String): ByteArray = shared {
        withContext(Dispatchers.IO) {
            gate.openRead(root, path).use { g -> g.read(0, g.size.toInt()) }
        }
    }
}

// ----------------------------------------------------------------------------
// P116 self-config: settings_list / settings_set over Shiina's real stores.
// Whitelist mirrors Shiina's SelfConfigImpl (reversible preferences only — never
// model/key, never destructive, never network/proxy). Shiina has no
// operating-pace enum beyond the persisted label and no capsule-mode enum
// (only the floating-capsule switch), so the offered keys map onto what
// actually persists here.
// ----------------------------------------------------------------------------

class AndroidSelfConfig(private val context: Context) : SelfConfig {
    private val appContext = context.applicationContext

    override fun options(): List<SelfConfig.Option> = listOf(
        SelfConfig.Option(KEY_PACE, "Operating pace",
            SettingsPrefs.getOperatingPace(appContext).lowercase(), listOf("standard", "careful", "slow")),
        SelfConfig.Option(KEY_THEME, "Appearance",
            com.example.shiina.ui.theme.ThemeStore.loadMode(appContext).name.lowercase(),
            listOf("system", "light", "dark", "custom")),
        SelfConfig.Option(KEY_ACCENT, "Accent color",
            com.example.shiina.ui.theme.ThemeStore.loadAccent(appContext).name.lowercase(),
            ShiinaAccent.entries.map { it.name.lowercase() }),
        SelfConfig.Option(KEY_CAPSULE, "Floating capsule",
            // #82: read the canonical capsule prefs, not the settings
            // document mirror (getFloatingCapsule delegates to the same
            // store; spelling it out keeps this narration honest about
            // which store the capsule actually runs from).
            if (com.example.shiina.capsule.CapsuleShortcutsPrefs.isCapsuleEnabled(appContext)) "on" else "off", listOf("off", "on")),
        SelfConfig.Option(KEY_HEADER, "Default header",
            if (SettingsPrefs.getDefaultHeader(appContext)) "on" else "off", listOf("off", "on")),
    )

    override fun set(key: String, value: String): String? {
        val v = value.trim().lowercase()
        return when (key) {
            KEY_PACE -> {
                if (v !in listOf("standard", "careful", "slow")) return "operating pace is one of standard, careful, slow"
                SettingsPrefs.setOperatingPace(appContext, v)
                null
            }
            KEY_THEME -> {
                val mode = ThemeMode.entries.firstOrNull { it.name.equals(v, true) }
                    ?: return "appearance is one of system, light, dark, custom, gradient"
                com.example.shiina.ui.theme.ThemeStore.saveMode(appContext, mode)
                null
            }
            KEY_ACCENT -> {
                val accent = ShiinaAccent.entries.firstOrNull { it.name.equals(v, true) }
                    ?: return "accent color is one of ${ShiinaAccent.entries.joinToString(", ") { it.name.lowercase() }}"
                com.example.shiina.ui.theme.ThemeStore.saveAccent(appContext, accent)
                null
            }
            KEY_CAPSULE -> {
                when (v) {
                    "on", "true", "1" -> { SettingsPrefs.setFloatingCapsule(appContext, true); com.example.shiina.capsule.CapsuleStateHolder.fireSetEnabled(true) }
                    "off", "false", "0" -> { SettingsPrefs.setFloatingCapsule(appContext, false); com.example.shiina.capsule.CapsuleStateHolder.fireSetEnabled(false) }
                    else -> return "capsule is one of off, on"
                }
                null
            }
            KEY_HEADER -> {
                when (v) {
                    "on", "true", "1" -> SettingsPrefs.setDefaultHeader(appContext, true)
                    "off", "false", "0" -> SettingsPrefs.setDefaultHeader(appContext, false)
                    else -> return "default header is one of off, on"
                }
                null
            }
            else -> "there is no such setting"
        }
    }

    private companion object {
        const val KEY_PACE = "operating_pace"
        const val KEY_THEME = "appearance"
        const val KEY_ACCENT = "accent_color"
        const val KEY_CAPSULE = "capsule"
        const val KEY_HEADER = "default_header"
    }
}

// ----------------------------------------------------------------------------
// P117 audio: TTS model → workspace out/audio → Music library; speak via the
// on-device TtsEngine. Constructed only when a TTS model is configured.
// ----------------------------------------------------------------------------

class AndroidAudioPort(
    private val context: Context,
    conversationId: String,
    private val model: TtsModel,
    override val capabilities: TtsCapabilities,
    private val onGenerated: (GeneratedAudio) -> Unit = {},
    private val onSaved: (SavedAudio) -> Unit = {},
    private val tree: com.example.shiina.core.workspace.SandboxTree? = null,
) : AudioPort {
    private val io = WorkspaceIo(context, conversationId, tree)
    override val modelName: String get() = model.name

    override suspend fun synthesize(request: TtsRequest): TtsResponse = model.synthesize(request)

    override suspend fun speak(request: TtsRequest) {
        // On-device utterance of the synthesized text (Shiina plays the bytes;
        // Shiina's TtsEngine speaks text and owns the chosen engine/voice).
        val engine = TtsEngine(ioAppContext(context))
        try {
            engine.speak(request.text)
            if (engine.state.value.error != null) throw TtsError.Unsupported(engine.state.value.error.orEmpty())
        } finally {
            runCatching { engine.shutdown() }
        }
    }

    override suspend fun store(response: TtsResponse, nameHint: String?, text: String): StoredAudio {
        val name = workspaceBaseName(nameHint, text, response.mime) { mime ->
            when (mime.substringAfter('/', "").lowercase()) {
                "mpeg", "mp3" -> "mp3"; "ogg", "opus" -> "ogg"; "aac" -> "aac"; "flac" -> "flac"; else -> "wav"
            }
        }
        return io.shared {
            withContext(Dispatchers.IO) {
                val (actual, g) = io.gate.createNumbered(io.root, DIRECTORY, name)
                try {
                    g.write(response.bytes)
                    val path = "${SandboxPaths.WORKSPACE}/$DIRECTORY/$actual"
                    onGenerated(GeneratedAudio(path, response.durationMs, text, System.currentTimeMillis()))
                    StoredAudio(path, response.bytes.size, response.mime, response.durationMs)
                } finally {
                    g.close()
                }
            }
        }
    }

    override suspend fun saveToMusic(path: String, name: String?): SavedAudio {
        val rel = workspaceRel(path)
            ?: throw TtsError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return io.shared {
            withContext(Dispatchers.IO) {
                val bytes = io.gate.openRead(io.root, rel).use { g ->
                    if (g.size > MAX_AUDIO_BYTES) throw TtsError.TooLarge(g.size)
                    g.read(0, g.size.toInt())
                }
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.', "").lowercase())
                    ?.takeIf { it.startsWith("audio/") } ?: "audio/wav"
                val saved = MediaExporters.saveAudio(context, bytes, mime, name ?: path.substringAfterLast('/'))
                onSaved(saved)
                saved
            }
        }
    }

    private fun ioAppContext(c: Context): Context = c.applicationContext

    private companion object {
        const val DIRECTORY = "out/audio"
        const val MAX_AUDIO_BYTES = 20L * 1024 * 1024
    }
}

// ----------------------------------------------------------------------------
// P117 image: ImageModel → workspace out/images → gallery.
// ----------------------------------------------------------------------------

class AndroidImagePort(
    private val context: Context,
    conversationId: String,
    private val model: ImageModel,
    override val capabilities: ImageCapabilities,
    private val onGenerated: (GeneratedPhoto) -> Unit = {},
    private val onSaved: (com.example.shiina.core.cap.image.SavedImage) -> Unit = {},
    private val tree: com.example.shiina.core.workspace.SandboxTree? = null,
) : ImagePort {
    private val io = WorkspaceIo(context, conversationId, tree)
    override val modelName: String get() = model.name

    override suspend fun generate(request: ImageRequest): ImageResponse = model.generate(request)

    override suspend fun readReference(path: String): ImageReference {
        val rel = workspaceRel(path)
            ?: throw ImageError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return io.shared {
            withContext(Dispatchers.IO) {
                io.gate.openRead(io.root, rel).use { g ->
                    if (g.size > MAX_REFERENCE_BYTES) throw ImageError.TooLarge(g.size)
                    val bytes = g.read(0, g.size.toInt())
                    val mime = imageMimeOf(bytes) ?: throw ImageError.BadImage("$path is not a PNG, JPEG or WebP image")
                    ImageReference(bytes, mime)
                }
            }
        }
    }

    override suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String): com.example.shiina.core.cap.image.StoredImage {
        val name = workspaceBaseName(nameHint, prompt, image.mime) { mime ->
            when (mime.substringAfter('/', "").lowercase()) {
                "jpeg", "jpg" -> "jpg"; "webp" -> "webp"; "gif" -> "gif"; else -> "png"
            }
        }
        return io.shared {
            withContext(Dispatchers.IO) {
                val (actual, g) = io.gate.createNumbered(io.root, DIRECTORY, name)
                try {
                    g.write(image.bytes)
                    val path = "${SandboxPaths.WORKSPACE}/$DIRECTORY/$actual"
                    onGenerated(GeneratedPhoto(path, image.width, image.height, prompt, System.currentTimeMillis()))
                    com.example.shiina.core.cap.image.StoredImage(path, image.bytes.size, image.width, image.height)
                } finally {
                    g.close()
                }
            }
        }
    }

    override suspend fun saveToGallery(path: String, name: String?): com.example.shiina.core.cap.image.SavedImage {
        val rel = workspaceRel(path)
            ?: throw ImageError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return io.shared {
            withContext(Dispatchers.IO) {
                val bytes = io.gate.openRead(io.root, rel).use { g ->
                    if (g.size > MAX_GALLERY_BYTES) throw ImageError.TooLarge(g.size)
                    g.read(0, g.size.toInt())
                }
                val mime = imageMimeOf(bytes) ?: throw ImageError.BadImage("$path is not a PNG, JPEG or WebP image")
                val saved = MediaExporters.saveImage(context, bytes, mime, name ?: path.substringAfterLast('/'))
                onSaved(saved)
                saved
            }
        }
    }

    private fun imageMimeOf(bytes: ByteArray): String? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return opts.outMimeType?.takeIf { it.startsWith("image/") && (opts.outWidth > 0 || opts.outHeight > 0) }
    }

    private companion object {
        const val DIRECTORY = "out/images"
        const val MAX_REFERENCE_BYTES = 10L * 1024 * 1024
        const val MAX_GALLERY_BYTES = 20L * 1024 * 1024
    }
}

// ----------------------------------------------------------------------------
// P117 video (read/save): workspace video metadata/frames via
// MediaMetadataRetriever on the gate-verified handle; save to Movies.
// ----------------------------------------------------------------------------

class AndroidVideoPort(
    private val context: Context,
    conversationId: String,
    private val tree: com.example.shiina.core.workspace.SandboxTree? = null,
) : VideoPort {
    private val io = WorkspaceIo(context, conversationId, tree)

    override suspend fun info(path: String): VideoInfo = probe(path) { g, r ->
        val m = VideoProbe.meta(r)
        VideoInfo(path, m.durationMs, m.width, m.height, mimeOf(path.substringAfterLast('.', "")), g.size, m.hasAudio)
    }

    override suspend fun frames(path: String, count: Int): List<VideoFrame> {
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        return probe(path) { _, r ->
            val duration = VideoProbe.meta(r).durationMs ?: 0L
            VideoProbe.sampleTimes(duration, count).mapNotNull { atMs ->
                job?.ensureActive()
                VideoProbe.frameJpeg(r, atMs, FRAME_SIDE)?.let { VideoFrame(atMs, it) }
            }
        }
    }

    override suspend fun saveToMovies(path: String, name: String?): SavedVideo {
        val rel = workspaceRel(path)
            ?: throw VideoError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return io.shared {
            withContext(Dispatchers.IO) {
                io.gate.openRead(io.root, rel).use { g ->
                    if (g.size > MAX_BYTES) throw VideoError.TooLarge(g.size)
                    val mime = mimeOf(path.substringAfterLast('.', ""))
                    MediaExporters.saveVideoStream(context, g.input(), mime, name ?: path.substringAfterLast('/'))
                }
            }
        }
    }

    private suspend fun <T> probe(path: String, block: (com.example.shiina.core.workspace.GatedFile, MediaMetadataRetriever) -> T): T {
        val rel = workspaceRel(path)
            ?: throw VideoError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return io.shared {
            withContext(Dispatchers.IO) {
                io.gate.openRead(io.root, rel).use { g ->
                    try {
                        VideoProbe.open(g) { r -> block(g, r) }
                    } catch (e: VideoError) {
                        throw e
                    } catch (e: Exception) {
                        throw VideoError.BadVideo(e.message ?: "cannot decode this video")
                    }
                }
            }
        }
    }

    private fun mimeOf(ext: String): String = when (ext.lowercase()) {
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "m4v" -> "video/x-m4v"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())?.takeIf { it.startsWith("video/") } ?: "video/mp4"
    }

    companion object {
        const val MAX_BYTES = 1024L * 1024 * 1024
        private const val FRAME_SIDE = 1280
    }
}

// ----------------------------------------------------------------------------
// P117 video generation: VideoModel → download → gate store into out/video,
// poster frame via VideoProbe. Built only for a recognized video backend.
// ----------------------------------------------------------------------------

class AndroidVideoGenerationPort(
    private val context: Context,
    conversationId: String,
    private val model: VideoModel,
    private val http: OkHttpClient,
    private val onGenerated: (GeneratedVideo) -> Unit = {},
    private val tree: com.example.shiina.core.workspace.SandboxTree? = null,
) : VideoGenerationPort {
    private val io = WorkspaceIo(context, conversationId, tree)
    override val modelName: String get() = model.name
    override val capabilities: VideoCapabilities get() = model.capabilities

    override suspend fun generate(request: VideoGenerationRequest, onStage: suspend (VideoJobStage) -> Unit): VideoTake {
        val first = request.firstFramePath?.let { firstFrame(it) }
        val output = model.generate(
            VideoRequest(request.prompt, request.durationSec, request.aspect, request.resolution, first?.first, first?.second),
        ) { stage -> onStage(stage) }
        val cache = withContext(Dispatchers.IO) {
            File(context.cacheDir, CACHE_DIR).apply { mkdirs() }.let { File(it, "gen-${System.nanoTime()}.mp4") }
        }
        try {
            val bytes = output.bytes
            if (bytes != null) withContext(Dispatchers.IO) { cache.writeBytes(bytes) }
            else download(output.url ?: throw VideoModelError.BadResponse("no video bytes or url"), cache)
            val info = withContext(Dispatchers.IO) { probe(cache) }
            val path = store(cache, baseName(request.prompt))
            onGenerated(GeneratedVideo(path, info.durationMs, info.width, info.height, request.prompt, System.currentTimeMillis()))
            return VideoTake(path, info.durationMs, info.width, info.height, info.poster)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { cache.delete() }
        }
    }

    private suspend fun firstFrame(path: String): Pair<ByteArray, String> {
        val rel = workspaceRel(path) ?: throw VideoError.Unsupported("first frame must be under ${SandboxPaths.WORKSPACE}")
        val bytes = io.shared {
            withContext(Dispatchers.IO) {
                io.gate.openRead(io.root, rel).use { g ->
                    if (g.size > FIRST_FRAME_READ_MAX) throw VideoError.TooLarge(g.size)
                    g.read(0, g.size.toInt())
                }
            }
        }
        return withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) throw VideoError.Unsupported("first frame is not an image Shiina can read")
            val mime = opts.outMimeType?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            val rawOk = bytes.size <= FIRST_FRAME_RAW_MAX && max(opts.outWidth, opts.outHeight) <= FIRST_FRAME_SIDE
            if (rawOk) bytes to mime else {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw VideoError.Unsupported("first frame is not an image Shiina can read")
                try {
                    val side = max(bmp.width, bmp.height)
                    val scaled = if (side <= FIRST_FRAME_SIDE) bmp else {
                        val f = FIRST_FRAME_SIDE.toFloat() / side
                        Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * f).toInt()), max(1, (bmp.height * f).toInt()), true)
                    }
                    try {
                        val out = java.io.ByteArrayOutputStream()
                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)) throw VideoError.Unsupported("first frame could not be encoded")
                        out.toByteArray() to "image/jpeg"
                    } finally {
                        if (scaled !== bmp) scaled.recycle()
                    }
                } finally {
                    bmp.recycle()
                }
            }
        }
    }

    private suspend fun download(url: String, target: File) = kotlinx.coroutines.coroutineScope {
        val call = http.newCall(Request.Builder().url(url).get().build())
        val cancelOnStop = launch { try { kotlinx.coroutines.awaitCancellation() } finally { call.cancel() } }
        try {
            withContext(Dispatchers.IO) {
                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) throw ModelError.Server(resp.code, "video download failed")
                        val body = resp.body ?: throw VideoModelError.BadResponse("empty download")
                        if (body.contentLength() > MAX_BYTES) throw VideoError.TooLarge(body.contentLength())
                        body.byteStream().use { input ->
                            target.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > MAX_BYTES) throw VideoError.TooLarge(total)
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    ensureActive()
                    throw ModelError.Network(e)
                }
            }
        } finally {
            cancelOnStop.cancel()
        }
    }

    private suspend fun store(cache: File, name: String): String = io.shared {
        withContext(Dispatchers.IO) {
            val (actual, g) = io.gate.createNumbered(io.root, DIRECTORY, name)
            g.use {
                try {
                    cache.inputStream().use { input ->
                        g.output().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                } catch (e: Throwable) {
                    runCatching { g.delete() }
                    throw e
                }
                "${SandboxPaths.WORKSPACE}/$DIRECTORY/$actual"
            }
        }
    }

    private class Probe(val durationMs: Long?, val width: Int, val height: Int, val poster: ByteArray?)
    private fun probe(file: File): Probe {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val m = VideoProbe.meta(retriever)
            return Probe(m.durationMs, m.width, m.height, VideoProbe.frameJpeg(retriever, 0, POSTER_SIDE))
        } catch (e: Exception) {
            return Probe(null, 0, 0, null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun baseName(prompt: String): String {
        val safe = workspaceSafeName(prompt.lineSequence().firstOrNull().orEmpty().take(24)).ifBlank { "video" }
        return if (safe.substringAfterLast('.', "").isEmpty()) "$safe.mp4" else safe
    }

    companion object {
        const val CACHE_DIR = "video-gen"
        private const val DIRECTORY = "out/video"
        private const val MAX_BYTES = 1024L * 1024 * 1024
        private const val FIRST_FRAME_READ_MAX = 20L * 1024 * 1024
        private const val FIRST_FRAME_RAW_MAX = 4 * 1024 * 1024
        private const val FIRST_FRAME_SIDE = 2048
        private const val POSTER_SIDE = 640
    }
}

/** MediaMetadataRetriever over a gate-verified handle (no copy, no full read). */
internal object VideoProbe {
    class Meta(val durationMs: Long?, val width: Int, val height: Int, val hasAudio: Boolean)

    fun <T> open(g: com.example.shiina.core.workspace.GatedFile, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(GatedSource(g))
            return block(retriever)
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun meta(r: MediaMetadataRetriever): Meta {
        val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        val width = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val (w, h) = if (rotation == 90 || rotation == 270) height to width else width to height
        val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        return Meta(duration, w, h, hasAudio)
    }

    fun frameJpeg(r: MediaMetadataRetriever, atMs: Long, maxSide: Int): ByteArray? {
        val bitmap = r.getFrameAtTime(atMs.coerceAtLeast(0) * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        return try {
            val scaled = scaled(bitmap, maxSide)
            try {
                val out = java.io.ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                out.toByteArray()
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    fun sampleTimes(durationMs: Long, count: Int): List<Long> =
        if (count <= 1) listOf(durationMs.coerceAtLeast(0) / 2)
        else List(count) { i -> durationMs.coerceAtLeast(0) * i / (count - 1) }

    private fun scaled(bitmap: Bitmap, maxSide: Int): Bitmap {
        val side = max(bitmap.width, bitmap.height)
        if (side <= maxSide) return bitmap
        val f = maxSide.toDouble() / side
        return Bitmap.createScaledBitmap(bitmap, max(1, (bitmap.width * f).toInt()), max(1, (bitmap.height * f).toInt()), true)
    }

    private class GatedSource(private val g: com.example.shiina.core.workspace.GatedFile) : MediaDataSource() {
        override fun getSize(): Long = g.size
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position >= g.size) return -1
            val n = g.channel().read(ByteBuffer.wrap(buffer, offset, size), position)
            return if (n <= 0) -1 else n
        }
        override fun close() = Unit
    }
}

// ----------------------------------------------------------------------------
// P117 transcribe: workspace audio (gate read) → configured STT provider.
// Shiina has exactly one persisted STT choice shape: VoicePrefs vendor/custom
// services, each an OpenAI-compatible endpoint ({endpoint}/audio/transcriptions)
// or a Gemini inline endpoint. The port resolves it fresh on every call and
// throws TranscribeError.Unsupported when nothing usable is configured — the
// capability then reports transcribe_unavailable honestly.
// ----------------------------------------------------------------------------

class AndroidTranscribePort(
    private val context: Context,
    conversationId: String,
    private val http: OkHttpClient,
    private val tree: com.example.shiina.core.workspace.SandboxTree? = null,
) : TranscribePort {
    private val appContext = context.applicationContext
    private val io = WorkspaceIo(context, conversationId, tree)

    override suspend fun transcribe(path: String, language: String?): Transcript {
        val choice = resolveChoice()
            ?: throw TranscribeError.Unsupported("no transcription model is configured; choose one in Settings › Voice")
        val bytes = readAudio(path)
        val mime = mimeOf(path.substringAfterLast('.', ""))
        val text = transcribeWith(choice, bytes, path.substringAfterLast('/'), mime, language ?: choice.language)
        return Transcript(text, language ?: choice.language)
    }

    private data class Choice(val endpoint: String, val model: String, val apiKey: String?, val language: String?, val gemini: Boolean)

    /** First enabled vendor STT config, else first enabled custom STT service. Null = none configured. */
    private fun resolveChoice(): Choice? {
        val vendor = com.example.shiina.voice.VoicePrefs.loadVendorStt(appContext)
            .firstOrNull { it.endpoint.isNotBlank() && it.model.isNotBlank() }
        if (vendor != null) {
            return Choice(vendor.endpoint, vendor.model, vendor.apiKey.ifBlank { null }, vendor.language.ifBlank { null }, isGeminiEndpoint(vendor.endpoint))
        }
        val custom = com.example.shiina.voice.VoicePrefs.loadCustomServices(appContext)
            .firstOrNull { it.enabled && it.kind == com.example.shiina.voice.VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT && it.endpoint.isNotBlank() && it.model.isNotBlank() }
            ?: return null
        return Choice(custom.endpoint, custom.model, custom.apiKey.ifBlank { null }, null, isGeminiEndpoint(custom.endpoint))
    }

    private fun isGeminiEndpoint(endpoint: String): Boolean =
        endpoint.contains("generativelanguage", ignoreCase = true)

    private suspend fun readAudio(path: String): ByteArray {
        val rel = workspaceRel(path) ?: throw TranscribeError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return io.shared {
            withContext(Dispatchers.IO) {
                io.gate.openRead(io.root, rel).use { g ->
                    if (g.size > MAX_AUDIO_BYTES) throw TranscribeError.TooLarge(g.size)
                    g.read(0, g.size.toInt())
                }
            }
        }
    }

    private suspend fun transcribeWith(choice: Choice, bytes: ByteArray, filename: String, mime: String, language: String?): String {
        val base = choice.endpoint.trim().trimEnd('/')
        val request = if (choice.gemini) {
            val payload = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject {
                                putJsonObject("inline_data") {
                                    put("mime_type", mime)
                                    put("data", Base64.getEncoder().encodeToString(bytes))
                                }
                            })
                            add(buildJsonObject { put("text", INSTRUCTION) })
                        })
                    })
                })
            }
            val url = "${base.removeSuffix("/v1beta")}/v1beta/models/${choice.model}:generateContent"
            requestBuilder(url, choice).post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        } else {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", filename, bytes.toRequestBody(mime.toMediaType()))
                .addFormDataPart("model", choice.model)
                .apply { if (!language.isNullOrBlank()) addFormDataPart(languageField(choice.model), language) }
                .build()
            requestBuilder("$base/audio/transcriptions", choice).post(body).build()
        }
        val reply = ModelHttp.send(http, request)
        if (!reply.ok) {
            throw if (choice.gemini) ModelHttp.geminiError(reply.status, reply.retryAfter, reply.body, choice.model)
            else ModelHttp.openAiError(reply.status, reply.retryAfter, reply.body, choice.model)
        }
        return parse(reply.body, choice.gemini)
    }

    private fun requestBuilder(url: String, choice: Choice): Request.Builder = Request.Builder().url(url).apply {
        choice.apiKey?.takeIf { it.isNotEmpty() }?.let { key ->
            if (choice.gemini) header("x-goog-api-key", key) else header("Authorization", "Bearer $key")
        }
    }

    private fun parse(body: String, gemini: Boolean): String {
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw ModelError.BadResponse("not json: ${body.take(120)}")
        val text: String? = if (gemini) {
            val cand = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
            val parts = (cand?.get("content") as? JsonObject)?.get("parts") as? JsonArray
            parts.orEmpty().mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }.joinToString("")
                .takeIf { cand != null }
        } else {
            (root["text"] as? JsonPrimitive)?.contentOrNull
        }
        return (text ?: throw ModelError.BadResponse("no text field: ${body.take(120)}")).trim()
    }

    private fun languageField(model: String): String =
        if (model.startsWith("gpt-transcribe")) "languages[]" else "language"

    private fun mimeOf(ext: String): String {
        val e = ext.lowercase()
        return when (e) {
            "m4a", "mp4" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "amr" -> "audio/amr"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "webm" -> "audio/webm"
            "wav" -> "audio/wav"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(e)?.takeIf { it.startsWith("audio/") } ?: "audio/wav"
        }
    }

    private companion object {
        const val MAX_AUDIO_BYTES = 25L * 1024 * 1024
        const val INSTRUCTION = "Transcribe this recording word for word. Output only the transcript text."
    }
}

// ----------------------------------------------------------------------------
// MediaStore exporters (Music/Shiina, Pictures/Shiina, Movies/Shiina) — the
// Shiina-named counterparts of Shiina's exporters; no storage permission needed
// for own inserts on minSdk 29 (RELATIVE_PATH + IS_PENDING).
// ----------------------------------------------------------------------------

internal object MediaExporters {
    suspend fun saveAudio(context: Context, bytes: ByteArray, mime: String, name: String): SavedAudio =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val display = if (name.substringAfterLast('.', "").isEmpty()) "$name.${extensionOf(mime, "wav")}" else name
            val uri = insert(resolver, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "Music/Shiina", display, mime)
            try {
                writeBytes(resolver, uri, bytes)
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            val actual = displayName(resolver, uri) ?: display
            SavedAudio("Music/Shiina/$actual", uri.toString(), bytes.size.toLong())
        }

    suspend fun saveImage(context: Context, bytes: ByteArray, mime: String, name: String): com.example.shiina.core.cap.image.SavedImage =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val display = if (name.substringAfterLast('.', "").isEmpty()) "$name.${extensionOf(mime, "png")}" else name
            val uri = insert(resolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/Shiina", display, mime)
            try {
                writeBytes(resolver, uri, bytes)
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            val actual = displayName(resolver, uri) ?: display
            com.example.shiina.core.cap.image.SavedImage("Pictures/Shiina/$actual", uri.toString(), bytes.size.toLong())
        }

    suspend fun saveVideoStream(context: Context, input: InputStream, mime: String, name: String): SavedVideo =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val display = if (name.substringAfterLast('.', "").isEmpty()) "$name.${extensionOf(mime, "mp4")}" else name
            val uri = insert(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Shiina", display, mime)
            var size = 0L
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        size += n
                        out.write(buf, 0, n)
                    }
                } ?: throw IllegalStateException("MediaStore openOutputStream failed")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            val actual = displayName(resolver, uri) ?: display
            SavedVideo("Movies/Shiina/$actual", uri.toString(), size)
        }

    private fun insert(resolver: android.content.ContentResolver, collection: Uri, dir: String, display: String, mime: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, display)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IllegalStateException("MediaStore insert failed")
        return uri
    }

    private suspend fun writeBytes(resolver: android.content.ContentResolver, uri: Uri, bytes: ByteArray) {
        resolver.openOutputStream(uri)?.use { out ->
            val buf = ByteArray(64 * 1024)
            var off = 0
            while (off < bytes.size) {
                currentCoroutineContext().ensureActive()
                val n = minOf(buf.size, bytes.size - off)
                out.write(bytes, off, n)
                off += n
            }
        } ?: throw IllegalStateException("MediaStore openOutputStream failed")
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    }

    private fun displayName(resolver: android.content.ContentResolver, uri: Uri): String? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun extensionOf(mime: String, fallback: String): String =
        when (mime.substringAfter('/', "").lowercase()) {
            "mpeg", "mp3" -> "mp3"
            "jpeg", "jpg" -> "jpg"
            "webp" -> "webp"
            "gif" -> "gif"
            "ogg", "opus" -> "ogg"
            "aac" -> "aac"
            "flac" -> "flac"
            "webm" -> "webm"
            "quicktime" -> "mov"
            "x-matroska" -> "mkv"
            "3gpp" -> "3gp"
            else -> fallback
        }
}

// ----------------------------------------------------------------------------
// P119 granted folders (SAF): FolderFiles over persisted tree grants — the
// Shiina counterpart of Shiina's GrantedFolderFiles. SAF grants are the
// authority; display locations are never used for access. Tree-doc ids and
// root paths (`/folders/<hash>`) mirror Shiina so ids stay stable.
// ----------------------------------------------------------------------------

class GrantedFolderFiles(private val context: Context) : FolderFiles {
    private val appContext = context.applicationContext
    private val resolver get() = appContext.contentResolver

    data class Grant(
        val uri: Uri, val path: String, val name: String, val writable: Boolean,
        val available: Boolean, val canCreate: Boolean, val displayLocation: String?,
    )

    private data class Doc(val id: String, val name: String, val mime: String, val flags: Int, val size: Long?, val modified: Long?) {
        val directory get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
        val writable get() = flags and (if (directory) DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE else DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0
    }

    fun grants(): List<Grant> = synchronized(LOCK) {
        permissions().map { permission ->
            val uri = permission.uri
            val doc = try { metadata(documentOf(uri, DocumentsContract.getTreeDocumentId(uri))) } catch (_: Exception) { null }
            val available = doc?.directory == true
            Grant(
                uri, rootPath(uri), doc?.name ?: uri.lastPathSegment.orEmpty(), permission.isWritePermission, available,
                available && permission.isWritePermission && doc?.writable == true,
                doc?.takeIf { it.directory }?.let { grantedFolderLocation(uri.authority, it.id) },
            )
        }
    }

    fun authorize(uri: Uri, flags: Int) = guarded {
        if (!DocumentsContract.isTreeUri(uri)) fail("invalid_folder", "Choose a folder using the system picker.")
        val modes = flags and ACCESS_FLAGS
        if (modes and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) fail("folder_access_denied", "The provider did not grant read access.")
        if (!metadata(documentOf(uri, DocumentsContract.getTreeDocumentId(uri))).directory) fail("invalid_folder", "Choose a folder.")
        resolver.takePersistableUriPermission(uri, modes)
        if (modes and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0 && permissions().any { it.uri == uri && it.isWritePermission }) {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    fun revoke(uri: Uri) = synchronized(LOCK) {
        val permission = permissions().firstOrNull { it.uri == uri } ?: return@synchronized
        val flags = (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        resolver.releasePersistableUriPermission(uri, flags)
    }

    override fun list(path: String?): FolderPage = guarded {
        if (path == null || path == "/folders") {
            return@guarded FolderPage(grants().map {
                FolderEntry(it.path, it.name, true, it.canCreate, displayLocation = it.displayLocation)
            })
        }
        val (tree, parts) = resolveGrant(path)
        val parent = descend(tree, parts)
        if (!parent.directory) fail("not_a_directory", "The selected path is not a folder.")
        val canWrite = permissions().any { it.uri == tree && it.isWritePermission }
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent.id)
        resolver.query(uri, COLUMNS, null, null, null)?.use { cursor ->
            val entries = buildList { while (size <= LIST_LIMIT && cursor.moveToNext()) add(rowOf(cursor)) }
            val counts = entries.groupingBy { it.name }.eachCount()
            val listed = entries.take(LIST_LIMIT).mapNotNull { doc ->
                val child = childPath(path, doc.name) ?: return@mapNotNull null
                if (counts[doc.name] != 1) return@mapNotNull null
                FolderEntry(child, doc.name, doc.directory, canWrite && doc.writable, doc.size)
            }
            FolderPage(listed, cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || entries.size > listed.size)
        } ?: throw IOException("Cannot list folder")
    }

    override fun read(path: String): ByteArray = guarded {
        val (tree, parts) = resolveGrant(path)
        val doc = descend(tree, parts)
        readText(documentOf(tree, doc.id), doc)
    }

    /** Open under the live grant lock; the importer owns the stream and may copy binary files. */
    fun openForImport(path: String): InputStream = guarded {
        val (tree, parts) = resolveGrant(path)
        val doc = descend(tree, parts)
        if (doc.directory) fail("not_a_file", "Choose a file inside the granted folder.")
        if (doc.flags and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT != 0) {
            fail("virtual_document", "This document has no original byte stream. Export it as a file first.")
        }
        resolver.openInputStream(documentOf(tree, doc.id)) ?: throw IOException("Cannot open document")
    }

    override suspend fun search(query: DeviceFileSearchQuery): DeviceFileSearchResult = withContext(Dispatchers.IO) {
        val after = query.modifiedAfter
        val before = query.modifiedBefore
        if (query.maxDepth !in 0..10 || query.maxEntries !in 1..5000 || query.timeoutMs !in 1..5000 ||
            (after != null && after < 0) || (before != null && before < 0) ||
            (after != null && before != null && after > before)) {
            fail("invalid", "Invalid search limits or modification time range.")
        }
        val signal = android.os.CancellationSignal()
        val deadline = android.os.SystemClock.elapsedRealtime() + query.timeoutMs
        val timer = CoroutineScope(Dispatchers.Default).launch { kotlinx.coroutines.delay(query.timeoutMs.toLong()); signal.cancel() }
        try {
            kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { signal.cancel() }
                continuation.resumeWith(runCatching { guarded { searchInFolders(query, signal, deadline) } })
            }
        } finally {
            timer.cancel()
        }
    }

    private data class SearchDirectory(val id: String, val path: String, val level: Int)

    private fun searchInFolders(query: DeviceFileSearchQuery, signal: android.os.CancellationSignal, deadline: Long): DeviceFileSearchResult {
        val entries = mutableListOf<DeviceFileEntry>()
        val from = query.modifiedAfter ?: Long.MIN_VALUE
        val until = query.modifiedBefore ?: Long.MAX_VALUE
        var visited = 0
        var reason: String? = null
        fun result(limit: String? = reason) = DeviceFileSearchResult(entries, visited, limit != null, limit)
        fun checkTime() {
            if (android.os.SystemClock.elapsedRealtime() >= deadline) throw android.os.OperationCanceledException()
            signal.throwIfCanceled()
        }
        try {
            checkTime()
            val (tree, parts) = resolveGrant(query.path)
            val base = descend(tree, parts, signal)
            if (!base.directory) fail("not_a_directory", "Choose a directory to search.")
            val pending = ArrayDeque<SearchDirectory>()
            pending.add(SearchDirectory(base.id, query.path, 0))
            val discovered = mutableSetOf(base.id)
            while (pending.isNotEmpty()) {
                checkTime()
                val dir = pending.removeFirst()
                val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir.id)
                resolver.query(uri, COLUMNS, null, null, null, signal)?.use { cursor ->
                    if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) reason = "provider_loading"
                    val siblingNames = mutableSetOf<String>()
                    while (cursor.moveToNext()) {
                        checkTime()
                        if (visited >= query.maxEntries) return result("max_entries")
                        visited++
                        val child = rowOf(cursor)
                        val path = childPath(dir.path, child.name)
                        if (path == null) {
                            reason = "invalid_entry_name"
                            continue
                        }
                        if (!siblingNames.add(child.name)) {
                            entries.removeAll { it.path == path }
                            pending.removeAll { it.path == path }
                            reason = "ambiguous_file"
                            continue
                        }
                        if (matchesNameAndType(child, query)) {
                            if (child.modified == null && (query.modifiedAfter != null || query.modifiedBefore != null)) {
                                reason = "modified_time_unavailable"
                            } else if (child.modified == null || child.modified in from..until) {
                                entries += DeviceFileEntry(child.name, path, child.directory, child.size, child.modified)
                                if (entries.size >= 100) return result("max_results")
                            }
                        }
                        if (child.directory && discovered.add(child.id)) {
                            if (dir.level < query.maxDepth) pending.addLast(SearchDirectory(child.id, path, dir.level + 1))
                            else if (reason == null) reason = "max_depth"
                        }
                    }
                } ?: throw IOException("Cannot search folder")
            }
            checkTime()
        } catch (_: android.os.OperationCanceledException) {
            return result("timeout")
        }
        return result()
    }

    private fun childPath(parent: String, name: String): String? {
        if ('/' in name) return null
        val path = "$parent/$name"
        try { FolderFiles.parts(path) } catch (_: SandboxError) { return null }
        return path
    }

    private fun matchesNameAndType(doc: Doc, query: DeviceFileSearchQuery): Boolean {
        if (doc.directory && !query.includeDirectories) return false
        if (query.name?.let { !doc.name.contains(it, ignoreCase = true) } == true) return false
        val extension = query.extension
        if (!extension.isNullOrEmpty() && !doc.name.endsWith("." + extension.trimStart('.'), ignoreCase = true)) return false
        return true
    }

    override fun write(path: String, content: ByteArray, expectedHash: String?, append: Boolean): ByteArray = guarded {
        checkText(content)
        val (tree, parts) = resolveGrant(path, write = true)
        if (parts.isEmpty()) fail("not_a_file", "Choose a file inside the granted folder.")
        val parent = descend(tree, parts.dropLast(1))
        if (!parent.directory) fail("not_a_directory", "The parent must be an existing folder.")
        val name = parts.last()
        val existing = findIn(tree, parent.id, name)
        val old = existing?.let {
            if (!it.writable || it.directory) fail("folder_access_denied", "This file cannot be changed.")
            readText(documentOf(tree, it.id), it)
        }
        if (old != null && (expectedHash == null || FolderFiles.hash(old) != expectedHash)) {
            fail("file_changed", "Read the current file and use its sha256 before updating it. Nothing was written.")
        }
        if (old == null && expectedHash != null) {
            fail("file_changed", "The previously read file no longer exists. Nothing was written.")
        }
        val bytes = if (append && old != null) old + content else content
        checkText(bytes)
        if (existing == null && !parent.writable) fail("folder_access_denied", "This folder cannot create files.")
        resolveGrant(path, write = true)
        val uri = existing?.let { documentOf(tree, it.id) }
            ?: DocumentsContract.createDocument(resolver, documentOf(tree, parent.id),
                if (name.endsWith(".md", true)) "text/markdown" else "text/plain", name)
            ?: fail("folder_write_failed", "The file could not be created.")
        try {
            if (metadata(uri).name != name) fail("folder_name_changed", "The provider changed the requested file name.")
            writeBytesTo(uri, bytes)
            if (!readText(uri, metadata(uri)).contentEquals(bytes)) throw IOException("Read-back mismatch")
        } catch (error: Exception) {
            val restored = try {
                if (old == null) DocumentsContract.deleteDocument(resolver, uri)
                else { writeBytesTo(uri, old); readText(uri, metadata(uri)).contentEquals(old) }
            } catch (_: Exception) { false }
            fail(
                "folder_write_failed",
                if (restored) "Saving failed; the previous contents were preserved."
                else "Saving failed and the file may have changed. Read it before trying again.",
            )
        }
        bytes
    }

    private fun writeBytesTo(uri: Uri, bytes: ByteArray) {
        val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
        stream.use { it.write(bytes); it.flush() }
    }

    private fun readText(uri: Uri, doc: Doc): ByteArray {
        if (doc.directory) fail("not_a_file", "List this folder instead of reading it as a file.")
        if ((doc.size ?: 0) > FolderFiles.MAX_BYTES) fail("file_too_large", "Granted-folder text files are limited to 1 MiB.")
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > FolderFiles.MAX_BYTES) fail("file_too_large", "Granted-folder text files are limited to 1 MiB.")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: throw IOException("No input stream")
        checkText(bytes)
        return bytes
    }

    private fun checkText(bytes: ByteArray) {
        if (bytes.size > FolderFiles.MAX_BYTES) fail("file_too_large", "Granted-folder text files are limited to 1 MiB.")
        if (bytes.any { it == 0.toByte() }) fail("not_text", "Only UTF-8 text files are supported in granted folders.")
        try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
        } catch (_: java.nio.charset.CharacterCodingException) {
            fail("not_text", "Only UTF-8 text files are supported in granted folders.")
        }
    }

    private fun resolveGrant(path: String, write: Boolean = false): Pair<Uri, List<String>> {
        val parts = FolderFiles.parts(path)
        val permission = permissions().firstOrNull { rootPath(it.uri) == "/folders/${parts.first()}" }
            ?: fail("folder_access_denied", "Folder access was removed. Ask the user to choose the folder again in Shiina settings.")
        if (!permission.isReadPermission || (write && !permission.isWritePermission)) {
            fail("folder_access_denied", "The folder is not authorized for this operation.")
        }
        return permission.uri to parts.drop(1)
    }

    private fun descend(tree: Uri, parts: List<String>, signal: android.os.CancellationSignal? = null): Doc {
        var doc = metadata(documentOf(tree, DocumentsContract.getTreeDocumentId(tree)), signal)
        for (part in parts) {
            if (!doc.directory) fail("not_a_directory", "A path segment is not a folder.")
            doc = findIn(tree, doc.id, part, signal) ?: fail("file_not_found", "The file or folder does not exist.")
        }
        return doc
    }

    private fun findIn(tree: Uri, parent: String, name: String, signal: android.os.CancellationSignal? = null): Doc? {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val args = Bundle().apply { putString(DocumentsContract.QUERY_ARG_DISPLAY_NAME, name) }
        val cursor = resolver.query(uri, COLUMNS, args, signal) ?: throw IOException("Cannot list folder")
        cursor.use {
            var match: Doc? = null
            var visited = 0
            while (cursor.moveToNext()) {
                signal?.throwIfCanceled()
                if (++visited > LOOKUP_LIMIT) fail("folder_too_large", "This folder has too many entries; choose a smaller subfolder.")
                val child = rowOf(cursor)
                if (child.name != name) continue
                if (match != null) fail("ambiguous_file", "Several files have this name; rename them in the file manager first.")
                match = child
            }
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) fail("provider_loading", "The folder is still loading. Try again.")
            return match
        }
    }

    private fun metadata(uri: Uri, signal: android.os.CancellationSignal? = null): Doc =
        resolver.query(uri, COLUMNS, null, null, null, signal)?.use {
            if (!it.moveToFirst()) throw IOException("Missing document")
            rowOf(it)
        } ?: throw IOException("Cannot read metadata")

    private fun rowOf(cursor: Cursor) = Doc(
        cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)),
        cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)),
        cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)),
        cursor.getInt(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_FLAGS)),
        cursor.optionalLong(DocumentsContract.Document.COLUMN_SIZE),
        cursor.optionalLong(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
    )

    private fun Cursor.optionalLong(column: String): Long? {
        val index = getColumnIndex(column)
        return if (index < 0 || isNull(index)) null else getLong(index).takeIf { it >= 0 }
    }

    private fun permissions() = resolver.persistedUriPermissions.filter { DocumentsContract.isTreeUri(it.uri) && it.isReadPermission }

    private fun documentOf(tree: Uri, id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun rootPath(uri: Uri) = "/folders/" + FolderFiles.hash(uri.toString().toByteArray()).take(24)

    private fun grantedFolderLocation(authority: String?, documentId: String): String? {
        val location = when (authority) {
            "com.android.externalstorage.documents" -> {
                val split = documentId.indexOf(':')
                if (split < 1) return null
                val root = volumeRoot(documentId.substring(0, split)) ?: return null
                val relative = documentId.substring(split + 1)
                if (relative.isEmpty()) root else "$root/$relative"
            }
            "com.android.providers.downloads.documents" -> {
                if (!documentId.startsWith("raw:/")) return null
                documentId.removePrefix("raw:")
            }
            else -> return null
        }
        if (!location.startsWith('/') || location.any { it.isISOControl() || it == '\\' }) return null
        return location.takeUnless { it.drop(1).split('/').any { part -> part.isEmpty() || part == "." || part == ".." } }
    }

    private fun volumeRoot(id: String): String? {
        if (id == "primary") return Environment.getExternalStorageDirectory().absolutePath
        if (Build.VERSION.SDK_INT < 30) return null
        return try {
            appContext.getSystemService(android.os.storage.StorageManager::class.java)?.storageVolumes
                ?.firstOrNull { it.uuid?.equals(id, ignoreCase = true) == true }?.directory?.absolutePath
        } catch (_: SecurityException) { null }
    }

    private fun <T> guarded(block: () -> T): T = synchronized(LOCK) {
        try { block() }
        catch (e: SandboxError) { throw e }
        catch (_: SecurityException) { fail("folder_access_denied", "The folder permission was removed or the provider denied access.") }
        catch (_: IOException) { fail("folder_io", "The folder could not be accessed. Check that it is still available.") }
    }

    private fun fail(code: String, message: String): Nothing = throw SandboxError(code, message, true)

    companion object {
        private val LOCK = Any()
        private const val LIST_LIMIT = 200
        private const val LOOKUP_LIMIT = 2000
        private const val ACCESS_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
    }
}

// ----------------------------------------------------------------------------
// P119 device files: granted-folder roots + directory hints persisted here
// (SharedPreferences JSON, same shape as Shiina's DeviceDirectoryStore but
// keyed to the SAF display locations). There is no phone helper/shell in
// Shiina, so every non-/folders path that is not a granted display location
// fails `helper_unavailable` honestly instead of inventing a read.
// ----------------------------------------------------------------------------

class AndroidDeviceFiles(
    private val context: Context,
    private val folders: GrantedFolderFiles? = null,
) : DeviceFilesPort {
    private val appContext = context.applicationContext

    // -- directory hints (persisted; model may only annotate existing grants) --

    private data class HintRow(val path: String, val name: String, val description: String, val source: String)

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadHints(): List<HintRow> {
        val raw = prefs().getString(KEY_HINTS, null) ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val path = o.optString("path")
                    if (path.isBlank()) continue
                    add(HintRow(path, o.optString("name").ifBlank { File(path).name }, o.optString("description"), o.optString("source").ifBlank { "user" }))
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHints(rows: List<HintRow>) {
        val arr = org.json.JSONArray()
        rows.forEach { r ->
            arr.put(org.json.JSONObject().put("path", r.path).put("name", r.name).put("description", r.description).put("source", r.source))
        }
        prefs().edit().putString(KEY_HINTS, arr.toString()).apply()
    }

    /** Seed/refresh hint rows from the live grants (display locations are hints only, never access). */
    private fun currentHints(): List<HintRow> {
        val grantedPaths = folders?.grants()?.mapNotNull { it.displayLocation }?.toSet().orEmpty()
        val stored = loadHints().filter { it.path in grantedPaths }
        val missing = grantedPaths.filter { loc -> stored.none { it.path == loc } }
            .map { loc -> HintRow(loc, File(loc).name, "", "user") }
        val merged = stored + missing
        if (merged.size != stored.size) saveHints(merged)
        return merged
    }

    override suspend fun listDirectoryHints(): List<DeviceDirectoryHint> = withContext(Dispatchers.IO) {
        currentHints().map { row ->
            val viaFolders = folderPathForDisplay(row.path) != null
            DeviceDirectoryHint(row.path, row.name, row.description, row.source, if (viaFolders) "ok" else "helper_unavailable")
        }
    }

    override suspend fun updateDirectoryDescription(path: String, description: String): DeviceDirectoryHint = withContext(Dispatchers.IO) {
        if (description.length > 1000) throw SandboxError("invalid", "Invalid directory description.", true)
        val rows = currentHints()
        val index = rows.indexOfFirst { it.path == path }
        if (index < 0) throw SandboxError("not_found", "Directory hint not found.", true)
        val updated = rows[index].copy(description = description.trim(), source = "shiina")
        saveHints(rows.toMutableList().apply { this[index] = updated })
        val viaFolders = folderPathForDisplay(updated.path) != null
        DeviceDirectoryHint(updated.path, updated.name, updated.description, updated.source, if (viaFolders) "ok" else "helper_unavailable")
    }

    /** Display location → `/folders/…` identifier via the innermost containing grant. */
    private fun folderPathForDisplay(path: String): String? {
        val grants = folders?.grants().orEmpty().filter { it.available && it.displayLocation != null }
        val target = canonicalDisplay(path)
        return grants.sortedByDescending { it.displayLocation!!.length }.firstNotNullOfOrNull { grant ->
            val location = canonicalDisplay(grant.displayLocation!!)
            when {
                target == location -> grant.path
                target.startsWith("$location/") -> grant.path + target.removePrefix(location)
                else -> null
            }
        }
    }

    private fun canonicalDisplay(path: String): String {
        val userId = android.os.Process.myUid() / 100000
        val p = path.trimEnd('/')
        return if (p == "/sdcard" || p.startsWith("/sdcard/")) "/storage/emulated/$userId" + p.removePrefix("/sdcard") else p
    }

    private fun viaFolders(path: String): String? = when {
        FolderFiles.owns(path) -> path
        else -> folderPathForDisplay(path)
    }

    override suspend fun list(path: String?, cursor: String?, limit: Int): DeviceFilePage = withContext(Dispatchers.IO) {
        if (path == null) {
            val roots = currentHints().map { DeviceFileEntry(it.name, it.path, true) }
            val granted = folders?.grants().orEmpty()
                .filter { it.available && it.displayLocation != null }
                .filter { grant -> roots.none { it.path == grant.displayLocation } }
                .map { DeviceFileEntry(it.name, it.path, true) }
            return@withContext DeviceFilePage(roots + granted)
        }
        val folderPath = viaFolders(path) ?: throw SandboxError("helper_unavailable", "No phone helper is connected, and this path is not inside a folder you granted Shiina.", true)
        val base = path.trimEnd('/')
        DeviceFilePage(folders!!.list(folderPath).entries.map {
            DeviceFileEntry(it.name, "$base/${it.name}", it.directory, if (it.directory) null else it.size)
        })
    }

    override suspend fun search(query: DeviceFileSearchQuery): DeviceFileSearchResult = withContext(Dispatchers.IO) {
        val folderPath = viaFolders(query.path) ?: throw SandboxError("helper_unavailable", "No phone helper is connected, and this path is not inside a folder you granted Shiina.", true)
        val base = query.path.trimEnd('/')
        val result = folders!!.search(query.copy(path = folderPath))
        result.copy(entries = result.entries.map { it.copy(path = base + it.path.removePrefix(folderPath)) })
    }

    override suspend fun importFile(path: String, workspace: String): DeviceFileImport {
        val folderPath = withContext(Dispatchers.IO) { viaFolders(path) }
            ?: throw SandboxError("helper_unavailable", "No phone helper is connected, and this path is not inside a folder you granted Shiina.", true)
        return importFromFolder(folders!!, folderPath, workspace)
    }

    /** Streams a granted-folder file into the workspace inbox under the gate; partial files are removed. */
    private suspend fun importFromFolder(folders: GrantedFolderFiles, folderPath: String, workspace: String): DeviceFileImport =
        withContext(Dispatchers.IO) {
            val root = SandboxWorkspaceDirs.dirFor(appContext, workspace)
            val gate = com.example.shiina.files.AndroidFdSys.gate
            val display = folderPath.substringAfterLast('/').ifBlank { "file" }
            val safe = workspaceSafeName(display)
            val (actual, g) = gate.createNumbered(root, "inbox", safe)
            try {
                folders.openForImport(folderPath).use { input ->
                    g.output().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_IMPORT_BYTES) throw SandboxError("too_large", "File is larger than the import limit.", true)
                            out.write(buf, 0, n)
                        }
                    }
                }
                DeviceFileImport("${SandboxPaths.WORKSPACE}/inbox/$actual", g.currentSize())
            } catch (e: Throwable) {
                runCatching { g.delete() }
                throw e
            } finally {
                g.close()
            }
        }

    companion object {
        private const val PREFS = "shiina_device_directories"
        private const val KEY_HINTS = "hints_json"
        const val MAX_IMPORT_BYTES = 200L * 1024 * 1024

        /** `folderFileImporter` for the dispatcher: /folders paths → workspace inbox. */
        fun folderImporter(context: Context, folders: GrantedFolderFiles): FolderFileImporter =
            FolderFileImporter { path, workspace -> AndroidDeviceFiles(context, folders).importFile(path, workspace) }
    }
}

// ----------------------------------------------------------------------------
// P115 general: schedule trigger/admin over the real PlanStore + scheduler.
// Shiina's TriggerRuntime also claims windows and executes due plans; Shiina's
// PlanScheduler only records due ids + rearms (execution is a separate host
// contract — see PlanScheduler KDoc), so `runNow` here records the due entry
// honestly instead of claiming a run started.
// ----------------------------------------------------------------------------

class AndroidScheduleAdmin(private val context: Context) : com.example.shiina.core.trigger.ScheduleAdmin {
    private val appContext = context.applicationContext

    override fun list(threadId: String): List<com.example.shiina.core.trigger.TriggerDefinition> =
        com.example.shiina.tasks.PlanStore.loadPlans(appContext).map { it.definition }

    private fun owned(id: String): Boolean = list("").any { it.id == id }

    override fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean {
        if (!owned(id)) return false
        // IMP-150: locked under TriggerRuntime.lock so a due fire cannot
        // interleave a stale read-modify-write with this edit.
        return synchronized(com.example.shiina.keepalive.TriggerRuntime.lock) {
            com.example.shiina.tasks.PlanStore.setEnabled(appContext, id, enabled)
        }.also {
            if (it) com.example.shiina.keepalive.TriggerRuntime.rearm(appContext)
        }
    }

    override fun remove(threadId: String, id: String): Boolean {
        if (!owned(id)) return false
        // IMP-150: locked under TriggerRuntime.lock.
        synchronized(com.example.shiina.keepalive.TriggerRuntime.lock) {
            com.example.shiina.tasks.PlanStore.remove(appContext, id)
        }
        com.example.shiina.keepalive.TriggerRuntime.rearm(appContext)
        return true
    }

    override fun reschedule(threadId: String, id: String, atMs: Long): Boolean {
        // IMP-150: read-modify-write locked under TriggerRuntime.lock.
        synchronized(com.example.shiina.keepalive.TriggerRuntime.lock) {
            val plan = com.example.shiina.tasks.PlanStore.get(appContext, id) ?: return false
            val windows = com.example.shiina.tasks.PlanStore.loadSnapshot(appContext).windows
            com.example.shiina.tasks.PlanStore.upsert(appContext, plan.definition.rescheduledTo(atMs, windows))
        }
        com.example.shiina.keepalive.TriggerRuntime.rearm(appContext)
        return true
    }

    override fun runNow(threadId: String, id: String): Boolean {
        val plan = com.example.shiina.tasks.PlanStore.get(appContext, id) ?: return false
        // No plan executor is wired in this build (PlanScheduler records due
        // ids for the host runner): record the due entry and say run queued.
        com.example.shiina.tasks.DueLedger.record(
            appContext, id, plan.nextRunMs, "run_now", System.currentTimeMillis(),
        )
        return true
    }

    override fun edit(
        threadId: String, id: String,
        change: (com.example.shiina.core.trigger.TriggerDefinition) -> com.example.shiina.core.trigger.TriggerDefinition,
    ): com.example.shiina.core.trigger.EditedSchedule? {
        // IMP-150: read-modify-write locked under TriggerRuntime.lock.
        val plan = synchronized(com.example.shiina.keepalive.TriggerRuntime.lock) {
            val current = com.example.shiina.tasks.PlanStore.get(appContext, id)?.definition ?: return null
            val windows = com.example.shiina.tasks.PlanStore.loadSnapshot(appContext).windows
            val edited = change(current).reopenedIfRanAndMoved(current, windows)
            if (edited.id != id) return null
            com.example.shiina.tasks.PlanStore.upsert(appContext, edited)
            edited
        }
        com.example.shiina.keepalive.TriggerRuntime.rearm(appContext)
        return com.example.shiina.core.trigger.EditedSchedule(
            plan,
            com.example.shiina.core.trigger.Scheduled(
                onTime = com.example.shiina.tasks.PlanReadiness.canScheduleExactly(appContext),
            ),
        )
    }
}

/** `scheduleTrigger` for the dispatcher: persist + rearm; exactness reported from the real alarm state. */
fun schedulePlanTrigger(context: Context): (com.example.shiina.core.trigger.TriggerDefinition) -> com.example.shiina.core.trigger.Scheduled =
    { definition ->
        // IMP-150: locked under TriggerRuntime.lock; single TriggerRuntime arm.
        synchronized(com.example.shiina.keepalive.TriggerRuntime.lock) {
            com.example.shiina.tasks.PlanStore.upsert(context.applicationContext, definition)
        }
        com.example.shiina.keepalive.TriggerRuntime.rearm(context.applicationContext)
        com.example.shiina.core.trigger.Scheduled(
            onTime = com.example.shiina.tasks.PlanReadiness.canScheduleExactly(context.applicationContext),
        )
    }

// ----------------------------------------------------------------------------
// P115 general: personal skills store (filesDir/skills/personal|pending).
// Shiina parity layout (PersonalSkillFiles): SKILL.md + meta.json per skill,
// archive/journal/revisions kept so drafts/revisions behave the same. Written
// fresh here against Shiina's filesDir (no shared code with Shiina's file).
// ----------------------------------------------------------------------------

class AndroidPersonalSkills(context: Context) : com.example.shiina.core.learn.skills.PersonalSkills {
    private val root = File(context.applicationContext.filesDir, "skills")
    private val personalDir = File(root, "personal")
    private val pendingDir = File(root, "pending")
    private val archiveDir = File(root, "archive")
    private val journal = File(root, "changes.jsonl")
    private val restoreDir = File(root, "restore-staging")

    init {
        restoreDir.listFiles().orEmpty()
            .filter { it.isDirectory && com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(it.name) }
            .forEach { finishRestore(it) }
    }

    @Synchronized override fun list(): List<com.example.shiina.core.learn.skills.PersonalSkill> = readAll(personalDir)

    @Synchronized override fun get(name: String): com.example.shiina.core.learn.skills.PersonalSkill? =
        if (com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(name)) readOne(File(personalDir, name), name) else null

    @Synchronized override fun put(s: com.example.shiina.core.learn.skills.PersonalSkill) {
        require(com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(s.name)) { "invalid skill name: ${s.name}" }
        archive(s.name, "put")
        writeOne(File(personalDir, s.name), s)
    }

    @Synchronized override fun update(
        name: String,
        transform: (com.example.shiina.core.learn.skills.PersonalSkill) -> com.example.shiina.core.learn.skills.PersonalSkill?,
    ): com.example.shiina.core.learn.skills.PersonalSkill? {
        val current = get(name) ?: return null
        val next = transform(current) ?: return null
        require(next.name == name) { "update must keep the name" }
        val sameContent = next.copy(outcomes = current.outcomes, status = current.status) == current
        if (!sameContent) archive(name, "update")
        writeOne(File(personalDir, name), next)
        return next
    }

    @Synchronized override fun remove(name: String) {
        if (com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(name)) {
            archive(name, "remove")
            File(personalDir, name).deleteRecursively()
        }
    }

    @Synchronized override fun pending(): List<com.example.shiina.core.learn.skills.PersonalSkill> = drafts().values.toList()

    @Synchronized override fun drafts(): Map<String, com.example.shiina.core.learn.skills.PersonalSkill> =
        pendingDir.listFiles { f -> f.isDirectory && ID.matches(f.name) }.orEmpty().sortedBy { it.name }
            .mapNotNull { d -> readOne(d, null)?.let { d.name to it.copy(status = com.example.shiina.core.learn.skills.SkillStatus.pending) } }
            .toMap()

    @Synchronized override fun putPending(id: String, s: com.example.shiina.core.learn.skills.PersonalSkill) {
        require(ID.matches(id)) { "invalid draft id: $id" }
        require(com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(s.name)) { "invalid skill name: ${s.name}" }
        writeOne(File(pendingDir, id), s.copy(status = com.example.shiina.core.learn.skills.SkillStatus.pending))
    }

    @Synchronized override fun approve(id: String, editedMarkdown: String?): com.example.shiina.core.learn.skills.PersonalSkill? {
        if (!ID.matches(id)) return null
        val draftDir = File(pendingDir, id)
        val draft = readOne(draftDir, null) ?: return null
        val name = draft.replacesDraftOf?.takeIf { com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(it) } ?: draft.name
        if (draft.replacesDraftOf != null && draft.baseHash != null &&
            get(name)?.markdown?.let { com.example.shiina.core.learn.skills.PersonalSkills.fingerprint(it) } != draft.baseHash) {
            return null
        }
        val text = editedMarkdown ?: draft.markdown
        val markdown = if (draft.standardImport) text else com.example.shiina.core.learn.skills.PersonalSkills.withName(text, name)
        val skill = draft.copy(
            name = name, markdown = markdown, status = com.example.shiina.core.learn.skills.SkillStatus.trial,
            replacesDraftOf = null, baseHash = null,
            origin = draft.origin?.let { o -> if (editedMarkdown != null && editedMarkdown != draft.markdown) o.copy(edited = true) else o },
        )
        val attachments = filesOf(draftDir)
        archive(name, "approve")
        val target = File(personalDir, name)
        if (attachments.isNotEmpty() || draft.standardImport) target.deleteRecursively()
        writeOne(target, skill)
        writeFiles(target, attachments)
        draftDir.deleteRecursively()
        return skill
    }

    @Synchronized override fun reject(id: String) {
        if (ID.matches(id)) {
            val d = File(pendingDir, id)
            if (d.exists()) {
                val revision = java.util.UUID.randomUUID().toString()
                d.copyRecursively(File(archiveDir, revision), overwrite = true)
                logLine(revision, "reject", id, false)
                d.deleteRecursively()
            }
        }
    }

    @Synchronized override fun revisions(name: String): List<com.example.shiina.core.learn.skills.SkillRevision> {
        if (!com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(name)) return emptyList()
        return journal.takeIf { it.exists() }?.useLines { lines -> lines.mapNotNull { line ->
            val row = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            if ((row["name"] as? JsonPrimitive)?.contentOrNull != name || row["hadPrevious"] != JsonPrimitive(true)) return@mapNotNull null
            com.example.shiina.core.learn.skills.SkillRevision(
                (row["revision"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                (row["operation"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (row["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
            )
        }.filter { ID.matches(it.id) && File(archiveDir, it.id).isDirectory }.toList() }?.asReversed() ?: emptyList()
    }

    @Synchronized override fun restore(revision: String): Boolean = try {
        restoreRevision(revision)
    } catch (_: IOException) {
        false
    }

    private fun restoreRevision(revision: String): Boolean {
        if (!ID.matches(revision)) return false
        val row = journal.takeIf { it.exists() }?.useLines { lines -> lines.mapNotNull {
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }.getOrNull()
        }.firstOrNull { (it["revision"] as? JsonPrimitive)?.contentOrNull == revision } } ?: return false
        if (row["hadPrevious"] != JsonPrimitive(true)) return false
        val name = (row["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(it) } ?: return false
        val before = File(archiveDir, revision)
        if (!before.isDirectory || readOne(before, name) == null) return false
        val target = File(personalDir, name)
        val stage = File(restoreDir, name)
        if (!finishRestore(stage)) return false
        try {
            val next = File(stage, "next")
            if (!before.copyRecursively(next)) return false
            val existed = target.exists()
            val undo = java.util.UUID.randomUUID().toString()
            if (existed && !target.copyRecursively(File(archiveDir, undo))) return false
            logLine(undo, "restore", name, existed, protect = revision)
            personalDir.mkdirs()
            if (existed && !target.renameTo(File(stage, "previous"))) return false
            if (!next.renameTo(target)) return false
            return true
        } finally {
            finishRestore(stage)
        }
    }

    private fun finishRestore(stage: File): Boolean {
        val previous = File(stage, "previous")
        val target = File(personalDir, stage.name)
        if (previous.exists() && !target.exists() && !previous.renameTo(target)) return false
        return stage.deleteRecursively()
    }

    @Synchronized override fun files(name: String): List<String> =
        if (com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(name)) filesOf(File(personalDir, name)).keys.sorted() else emptyList()

    @Synchronized override fun readFile(name: String, rel: String): ByteArray? {
        if (!com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(name) ||
            !com.example.shiina.core.learn.skills.SkillTree.safe(rel) || rel == SKILL_FILE || rel == META) {
            return null
        }
        return File(File(personalDir, name), rel).takeIf { it.isFile }?.readBytes()
    }

    @Synchronized override fun draftFiles(id: String): Map<String, ByteArray> =
        if (ID.matches(id)) filesOf(File(pendingDir, id)) else emptyMap()

    @Synchronized override fun putImported(
        s: com.example.shiina.core.learn.skills.PersonalSkill,
        files: Map<String, ByteArray>,
        pendingId: String?,
    ) {
        require(com.example.shiina.core.learn.skills.PersonalSkills.NAME.matches(s.name)) { "invalid skill name: ${s.name}" }
        val d = if (pendingId == null) {
            archive(s.name, "import")
            File(personalDir, s.name)
        } else {
            require(ID.matches(pendingId)) { "invalid draft id: $pendingId" }
            File(pendingDir, pendingId)
        }
        d.deleteRecursively()
        writeOne(d, if (pendingId == null) s else s.copy(status = com.example.shiina.core.learn.skills.SkillStatus.pending))
        writeFiles(d, files)
    }

    private fun filesOf(d: File): Map<String, ByteArray> {
        if (!d.isDirectory) return emptyMap()
        val base = d.toPath()
        return d.walkTopDown().filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .map { base.relativize(it.toPath()).joinToString("/") to it }
            .filter { (rel, _) -> rel != SKILL_FILE && rel != META }
            .associate { (rel, f) -> rel to f.readBytes() }
    }

    private fun writeFiles(d: File, files: Map<String, ByteArray>) {
        for ((rel, bytes) in files) {
            if (!com.example.shiina.core.learn.skills.SkillTree.safe(rel) || rel == SKILL_FILE || rel == META) continue
            val f = File(d, rel)
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
    }

    private fun archive(name: String, operation: String) {
        val previous = File(personalDir, name)
        val revision = java.util.UUID.randomUUID().toString()
        val existed = previous.isDirectory
        if (existed) previous.copyRecursively(File(archiveDir, revision), overwrite = true)
        logLine(revision, operation, name, existed)
    }

    private fun logLine(revision: String, operation: String, name: String, existed: Boolean, protect: String? = null) {
        journal.parentFile.mkdirs()
        journal.appendText(buildJsonObject {
            put("revision", revision); put("at", System.currentTimeMillis()); put("operation", operation)
            put("name", name); put("hadPrevious", existed)
        }.toString() + "\n")
        pruneJournal(protect)
    }

    private fun pruneJournal(protect: String?) {
        runCatching {
            var total = 0
            val rows = journal.takeIf { it.exists() }?.useLines { lines -> lines.mapIndexedNotNull { i, line ->
                total = i + 1
                val row = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(line) as? JsonObject }.getOrNull()
                    ?: return@mapIndexedNotNull null
                if (!File(archiveDir, (row["revision"] as? JsonPrimitive)?.contentOrNull.orEmpty()).isDirectory) return@mapIndexedNotNull null
                ArchiveRow(
                    i, line, (row["revision"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    (row["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    row["hadPrevious"] == JsonPrimitive(true),
                )
            }.toList() } ?: return
            if (rows.isEmpty()) return
            val restorable = rows.filter { it.restorable }
            val keep = LinkedHashSet<String>()
            restorable.groupBy { it.name }.forEach { (_, list) -> keep += list.last().revision }
            protect?.let { keep += it }
            val candidates = (restorable.groupBy { it.name }.flatMap { (_, list) -> list.takeLast(KEEP_PER_SKILL) } +
                rows.filterNot { it.restorable }.takeLast(KEEP_REJECTED)).sortedByDescending { it.at }
            for (r in candidates) if (r.revision in keep || keep.size < MAX_ARCHIVES) keep += r.revision
            val doomed = archiveDir.listFiles().orEmpty().filter { it.isDirectory && it.name !in keep }
            val live = rows.filter { it.revision in keep }
            if (doomed.isEmpty() && live.size == total) return
            if (!com.example.shiina.core.workspace.AtomicFiles.write(
                    journal, live.joinToString("\n", postfix = if (live.isEmpty()) "" else "\n") { it.raw }, durable = false,
                )) {
                return
            }
            doomed.forEach { runCatching { it.deleteRecursively() } }
        }
    }

    private class ArchiveRow(val at: Int, val raw: String, val revision: String, val name: String, val restorable: Boolean)

    private fun readAll(rootDir: File): List<com.example.shiina.core.learn.skills.PersonalSkill> =
        rootDir.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.mapNotNull { readOne(it, null) }

    private fun readOne(d: File, expectedName: String?): com.example.shiina.core.learn.skills.PersonalSkill? {
        if (!d.isDirectory) return null
        val meta = try {
            File(d, META).takeIf { it.exists() }?.readText()?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }
        } catch (e: kotlinx.serialization.SerializationException) {
            null
        }
        fun str(k: String) = (meta?.get(k) as? JsonPrimitive)?.contentOrNull
        val md = File(d, SKILL_FILE).takeIf { it.exists() }?.readText() ?: ""
        return com.example.shiina.core.learn.skills.PersonalSkill(
            name = expectedName ?: str("name") ?: d.name,
            markdown = md,
            status = str("status")?.let { s -> com.example.shiina.core.learn.skills.SkillStatus.entries.find { it.name == s } }
                ?: com.example.shiina.core.learn.skills.SkillStatus.active,
            learnedFrom = str("learnedFrom"),
            replacesDraftOf = str("replacesDraftOf"),
            createdAt = (meta?.get("createdAt") as? JsonPrimitive)?.longOrNull ?: 0L,
            outcomes = (meta?.get("outcomes") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            baseHash = str("baseHash"),
            source = str("source"),
            origin = meta?.get("origin")?.toString()?.let(com.example.shiina.core.learn.skills.SkillOrigin::decode),
        )
    }

    private fun writeOne(d: File, s: com.example.shiina.core.learn.skills.PersonalSkill) {
        d.mkdirs()
        val meta = buildJsonObject {
            put("name", s.name)
            put("status", s.status.name)
            s.learnedFrom?.let { put("learnedFrom", it) }
            s.replacesDraftOf?.let { put("replacesDraftOf", it) }
            put("createdAt", s.createdAt)
            put("outcomes", badNames(s.outcomes))
            s.baseHash?.let { put("baseHash", it) }
            s.source?.let { put("source", it) }
            s.origin?.let { put("origin", JsonPrimitive(it.encode())) }
        }
        com.example.shiina.core.workspace.AtomicFiles.write(File(d, SKILL_FILE), s.markdown, durable = false)
        com.example.shiina.core.workspace.AtomicFiles.write(File(d, META), meta.toString(), durable = false)
    }

    private fun badNames(outcomes: List<String>): JsonArray = buildJsonArray { outcomes.forEach { add(JsonPrimitive(it)) } }

    companion object {
        private const val SKILL_FILE = "SKILL.md"
        private const val META = "meta.json"
        val ID = Regex("[A-Za-z0-9_-]+")
        const val KEEP_PER_SKILL = 5
        const val KEEP_REJECTED = 3
        const val MAX_ARCHIVES = 50
    }
}

/**
 * App-side [ScreenPort] for the phone tools (P110–P112), wrapping
 * `AnyAppScreenPort` (owned by the a11y wave, not editable here).
 *
 * Everything the inner port implements passes through unchanged:
 * list/launch app (+ copy listing below), open link, share text/audio/
 * image/video, system actions (alarm/timer/show-alarms/calendar),
 * bulk calendar insert, set-wheel, diagnose, gesture, event/wait,
 * dialog support (via snapshot/peek), query/extract/collect/run/do_each
 * (core-side over snapshot), app_after_task (inner `afterTask` marks).
 *
 * Filled in here, honestly, for this wave:
 * - `takeUserApp` / `presentToUser`: Shiina drives the one real display
 *   (no virtual display, no shell helper), so the user's app is already
 *   the app on screen. Take succeeds only when the foreground app is a
 *   real third-party app — reporting its package — and otherwise fails
 *   `no_user_app` (home screen / Shiina / system UI). Present succeeds
 *   only when the foreground app was opened by this port during the run
 *   (tracked below) — i.e. there is something of ours to hand back — and
 *   otherwise fails `nothing_to_present`. Neither pretends a task moved
 *   between displays. A later wave with a virtual display + shell helper
 *   replaces these with real task moves; the error codes already match
 *   core/Shiina (`no_user_app`, `nothing_to_present`).
 * - `appCopies()`: copies in other usable users (clones / work profiles),
 *   judged by core's [AppCopies] rules from real `UserManager` reads.
 *   `openAppCopy` stays the inner port's honest `unsupported` (no way to
 *   launch into another user from a plain app) — so copies are listed
 *   but opening one fails `unsupported`, never a fake foreground claim.
 * - `appAccess`: stays the default ALLOW until an Application-access
 *   store exists; no blocked list is invented here.
 */
class PhoneScreenPort(
    private val inner: ScreenPort,
    private val context: Context,
    // P32: the run's app muter (null = no mute feed, e.g. tests/hosts
    // outside a run); restored by the runner at run end.
    private val muter: com.example.shiina.keepalive.AppMuter? = null,
) : ScreenPort by inner {

    private val appContext = context.applicationContext

    // P32 periodic mute verification (Shiina PhoneRuntime PLAYBACK_CHECK_MS):
    // while this port serves a run with a muter, one check pass every 3 s on
    // the main display (-1 = unknown display, check() reads system state).
    // Started lazily on the first snapshot feed; stopped by the runner before
    // restoreAll so no pass races the unmute.
    private val muterScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )
    @Volatile private var muterFeedStarted = false

    fun startMuterFeed() {
        if (muter == null || muterFeedStarted) return
        muterFeedStarted = true
        muterScope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(PLAYBACK_CHECK_MS)
                if (!isActive) break
                runCatching { muter.check(-1) }
            }
        }
    }

    fun stopMuterFeed() {
        muterScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    /** P104: fresh block/allow state on every read (never frozen at task start). */
    override val appAccess: com.example.shiina.core.device.access.AppAccessPolicy
        get() = com.example.shiina.settings.AppAccessStore.policy(appContext)

    /** Packages this port opened during the run; presentToUser hands these back. */
    @Volatile private var openedByUs: MutableSet<String> = mutableSetOf()

    /**
     * Installed launchable packages, fetched at most once per [LIST_TTL_MS]
     * and shared across runs of this port instance (each run builds a fresh
     * port, so the cache lives for the run plus the TTL window). Guards
     * [openApp] against hallucinated package names: the audit found the
     * model inventing e.g. `com.janelle.shiinacoder`, which the helper
     * answered with the generic display error and the model then retried
     * as if the screen were broken (24 launch failures, guard `too_many_
     * failures` firing in 19 of 19 runs). An unlisted package now fails
     * fast as `app_not_found` with "call phone_list_apps first", which the
     * error feedback turns into one list call instead of a retry loop.
     * A null fetch (PackageManager hiccup) never blocks a launch.
     */
    @Volatile private var listedPackages: Set<String>? = null
    @Volatile private var listedAtMs: Long = 0L

    private suspend fun installedPackages(): Set<String>? {
        val now = System.currentTimeMillis()
        val cached = listedPackages
        if (cached != null && now - listedAtMs < LIST_TTL_MS) return cached
        val fresh = runCatching { inner.listApps().map { it.first }.toSet() }.getOrNull() ?: return cached
        listedPackages = fresh
        listedAtMs = now
        return fresh
    }

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
        // Hallucination guard: a package that was never listed as installed
        // cannot be opened; say so before touching the display or the muter.
        val installed = installedPackages()
        if (installed != null && packageName !in installed) {
            return ActionResult.Failed(
                "app_not_found",
                "$packageName is not installed on this phone (it was not in the installed-apps list). " +
                    "Call phone_list_apps and use the exact package name of the app you mean; do not retry this name.",
            )
        }
        // P32: the muter feed — early-mute before the app can make sound,
        // confirm on a real open, restore the early mute on a failed open.
        muter?.beforeOpen(packageName, null)
        val result = inner.openApp(packageName, cold)
        if (result is ActionResult.Ok) {
            openedByUs += packageName
            muter?.opened(packageName, null)
        } else {
            muter?.notOpened(packageName, null)
        }
        return result
    }

    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult {
        val result = inner.openLink(action, uri, packageName)
        if (result is ActionResult.Ok && packageName != null) openedByUs += packageName
        return result
    }

    override suspend fun shareText(packageName: String, text: String): ActionResult {
        val result = inner.shareText(packageName, text)
        if (result is ActionResult.Ok) openedByUs += packageName
        return result
    }

    override suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult {
        val result = inner.shareAudio(packageName, path, text)
        if (result is ActionResult.Ok) openedByUs += packageName
        return result
    }

    override suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult {
        val result = inner.shareImage(packageName, path, text)
        if (result is ActionResult.Ok) openedByUs += packageName
        return result
    }

    override suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult {
        val result = inner.shareVideo(packageName, path, text)
        if (result is ActionResult.Ok) openedByUs += packageName
        return result
    }

    override suspend fun takeUserApp(): ActionResult {
        if (!AnyAppAccessibilityService.isEnabled()) {
            return ActionResult.Failed("unsupported", "Accessibility service is off, so Shiina cannot tell which app is on the user's screen.")
        }
        val snap = runCatching { inner.snapshot() }.getOrNull()
            ?: return ActionResult.Failed("no_user_app", "The user's screen could not be read right now. Ask which app they mean, then open it with phone_launch_app.")
        val pkg = snap.packageName
        val unreadable = snap.unreadableApp
        if (pkg.isNullOrBlank() && unreadable.isNullOrBlank()) {
            return ActionResult.Failed("no_user_app", "The user's screen shows no app right now (home screen or nothing readable). Ask which app they mean, then open it with phone_launch_app.")
        }
        val shown = pkg ?: unreadable!!
        if (shown == appContext.packageName || shown == SystemPackages.FRAMEWORK || shown == SystemPackages.SYSTEM_UI || shown in homePackages()) {
            return ActionResult.Failed("no_user_app", "The user's screen shows no app right now (home screen, Shiina itself, or system UI). Ask which app they mean, then open it with phone_launch_app.")
        }
        // Single real display: the user's app is already on Shiina's screen.
        // Report it (with the core wording) instead of pretending a move.
        return ActionResult.Ok(
            changed = false,
            hint = "The app on the user's screen is $shown, and Shiina works on that same screen, so it is already in front of you on the page the user had open. Keep working there; when done, ask the user whether to leave it open, and call phone_present_to_user to hand it back.",
        )
    }

    override suspend fun presentToUser(): ActionResult {
        val ours = openedByUs.toSet()
        if (ours.isEmpty()) {
            return ActionResult.Failed("nothing_to_present", "No app was opened by Shiina in this run, so there is nothing to hand back to the user's screen.")
        }
        val snap = runCatching { inner.snapshot() }.getOrNull()
        val front = snap?.packageName
        if (front == null || front !in ours) {
            return ActionResult.Failed("nothing_to_present", "The app Shiina opened (${ours.joinToString()}) is not in front right now, so there is nothing to hand back. Open it with phone_launch_app or phone_take_user_app first.")
        }
        openedByUs = mutableSetOf()
        return ActionResult.Ok(
            changed = false,
            hint = "$front stays open in front on the user's screen. Further screen actions need phone_launch_app or phone_take_user_app again.",
        )
    }

    override suspend fun appCopies(): List<com.example.shiina.core.screen.uistate.AppCopy> =
        withContext(Dispatchers.IO) {
            val currentId = handleIdentifier(android.os.Process.myUserHandle()) ?: -1
            val um = appContext.getSystemService(Context.USER_SERVICE) as? UserManager ?: return@withContext emptyList()
            val users = readUsers(um, currentId)
            if (users.isEmpty()) return@withContext emptyList()
            val usable = AppCopies.usable(currentId, users)
            if (usable.isEmpty()) return@withContext emptyList()
            val apps = runCatching { inner.listApps() }.getOrDefault(emptyList())
            val packages = usable.associateWith { userId ->
                runCatching {
                    val pm = appContext.packageManager
                    val infos = runCatching {
                        val uh = android.os.UserHandle::class.java
                            .getMethod("of", Int::class.javaPrimitiveType)
                            .invoke(null, userId) as android.os.UserHandle
                        val m = pm.javaClass.getMethod(
                            "getInstalledApplicationsAsUser",
                            Int::class.javaPrimitiveType,
                            android.os.UserHandle::class.java,
                        )
                        @Suppress("UNCHECKED_CAST")
                        (m.invoke(pm, android.content.pm.PackageManager.GET_META_DATA, uh) as? List<android.content.pm.ApplicationInfo>)
                            ?: emptyList()
                    }.getOrDefault(emptyList())
                    infos.map { it.packageName }.toSet()
                }.getOrDefault(emptySet())
            }
            val profiles = users.filter { it.id in usable }.map {
                com.example.shiina.core.screen.uistate.UserProfile(it.id, it.name.orEmpty(), it.running)
            }
            AppCopies.copies(apps, profiles, packages)
        }

    override suspend fun otherProfiles(): Map<String, List<String>> =
        appCopies().groupBy({ it.packageName }, { it.userName })

    private fun homePackages(): Set<String> = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        appContext.packageManager.queryIntentActivities(intent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()
    }.getOrDefault(emptySet()) + SystemPackages.FRAMEWORK

    private fun readUsers(um: UserManager, currentId: Int): List<AppCopies.User> {
        val handles: List<android.os.UserHandle> = runCatching {
            val m = UserManager::class.java.getMethod("getUserProfiles")
            @Suppress("UNCHECKED_CAST")
            (m.invoke(um) as? List<android.os.UserHandle>) ?: emptyList()
        }.getOrDefault(emptyList())
        if (handles.isEmpty() || currentId < 0) return emptyList()
        return handles.mapNotNull { handle ->
            runCatching {
                val id = handleIdentifier(handle) ?: return@runCatching null
                val name = runCatching {
                    val m = UserManager::class.java.getMethod("getUserName", android.os.UserHandle::class.java)
                    m.invoke(um, handle) as? String
                }.getOrNull().orEmpty()
                val info = runCatching {
                    val m = UserManager::class.java.getMethod("getUserInfo", Int::class.javaPrimitiveType)
                    m.invoke(um, id)
                }.getOrNull()
                val flags = runCatching {
                    info?.javaClass?.getField("flags")?.getInt(info) ?: 0
                }.getOrDefault(0)
                val type = runCatching {
                    info?.javaClass?.getField("userType")?.get(info) as? String
                }.getOrNull()
                val group = runCatching {
                    info?.javaClass?.getField("profileGroupId")?.getInt(info) ?: AppCopies.NO_PROFILE_GROUP
                }.getOrDefault(AppCopies.NO_PROFILE_GROUP)
                val running = runCatching {
                    val m = UserManager::class.java.getMethod("isUserRunning", android.os.UserHandle::class.java)
                    m.invoke(um, handle) as? Boolean ?: false
                }.getOrDefault(false)
                val unlocked = runCatching {
                    val m = UserManager::class.java.getMethod("isUserUnlocked", android.os.UserHandle::class.java)
                    m.invoke(um, handle) as? Boolean ?: running
                }.getOrDefault(running)
                val quiet = runCatching {
                    val m = UserManager::class.java.getMethod("isQuietModeEnabled", android.os.UserHandle::class.java)
                    m.invoke(um, handle) as? Boolean ?: false
                }.getOrDefault(false)
                AppCopies.User(
                    id = id,
                    flags = flags,
                    type = type,
                    profileGroupId = group,
                    running = running,
                    unlocked = unlocked,
                    quiet = quiet,
                    // mediaShared / hidden / flagNames / parentId need hidden-API
                    // reads (UserProperties, dumpsys); left null so core's
                    // verdict falls back to type/flags — never claims a copy
                    // it cannot prove. Private/hidden users stay excluded by
                    // type + flags + name checks in core.
                    mediaShared = null,
                    hidden = null,
                    flagNames = null,
                    parentId = null,
                    name = name,
                )
            }.getOrNull()
        }
    }

    private fun handleIdentifier(handle: android.os.UserHandle): Int? = runCatching {
        val m = android.os.UserHandle::class.java.getMethod("getIdentifier")
        m.invoke(handle) as? Int
    }.getOrNull()

    companion object {
        /** How long the installed-apps list stays reusable for the hallucination guard. */
        const val LIST_TTL_MS = 5 * 60_000L
        /** Shiina PhoneRuntime PLAYBACK_CHECK_MS: mute verification cadence. */
        const val PLAYBACK_CHECK_MS = 3_000L
    }
}
