package com.example.shiina.remoteapp

import android.content.Context
import com.example.shiina.BuildConfig
import com.example.shiina.chat.ChatState
import com.example.shiina.companion.ChatRemoteTasks
import com.example.shiina.companion.ChatRunExportSource
import com.example.shiina.companion.CompanionPrefs
import com.example.shiina.core.miniapp.AppOrigin
import com.example.shiina.core.remote.HttpRequest
import com.example.shiina.core.remote.HttpResponse
import com.example.shiina.core.remote.RemoteActivity
import com.example.shiina.core.remote.RemoteEndpoints
import com.example.shiina.core.remote.RemoteHost
import com.example.shiina.core.remote.RemoteTaskLog
import com.example.shiina.core.remote.RemoteTasks
import com.example.shiina.core.remote.RelayClient
import com.example.shiina.core.remote.RelayPairing
import com.example.shiina.core.remote.RelayState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import com.example.shiina.miniapps.MiniAppTransfer
import com.example.shiina.miniapps.MiniAppsRuntime
import java.io.File

/** Outcome of [RemoteHostHolder.start]; every variant is reported, never faked. */
sealed interface RemoteHostStart {
    data class Started(val port: Int) : RemoteHostStart
    data class AlreadyRunning(val port: Int) : RemoteHostStart
    data class Refused(val message: String) : RemoteHostStart
    data class BindFailed(val message: String) : RemoteHostStart
}

/**
 * P203+P205-host — start/stop holder for core [RemoteHost] over the
 * app-side [ChatRemoteTasks] bridge (which owns the single task registry
 * this holder exposes and serves; there is no second bridge).
 *
 * Configuration, read at [start] time:
 * - Token: a supplier that re-reads [CompanionPrefs] per request, so
 *   rotating the token on the companion page revokes old clients without
 *   a server restart. [start] refuses while no token has been generated.
 * - Port: [CompanionPrefs] port.
 * - Interfaces: loopback-only by default. Only when the companion page's
 *   LAN preference is on does the host bind all interfaces, and core
 *   still accepts only private-address peers there.
 * - Tool surface ([RemoteEndpoints] built per start, over the same
 *   bridge): task tools + uploads/downloads (`mika_upload_file` /
 *   `mika_download_file`, via the bridge's fileAccess), run-record export
 *   (`mika_export_task`, [ChatRunExportSource] over persisted run files),
 *   device tools (`mika_device_state/wake/unlock`,
 *   [RemoteDeviceAccessFactory] — wake/unlock additionally gated by the
 *   phone-side switches in keepalive/RemoteUnlockStore), call tools
 *   (`mika_call_*`, [TelecomCallPort]), mini-app tools (`mika_miniapp_*`,
 *   the live [MiniAppsRuntime] port + [MiniAppTransfer] install path),
 *   and the remote-task log ([taskLog]; screen in
 *   mcpbridge/McpTaskLogRoot). History (`/history/ *`) and the web
 *   companion console stay unwired (null): core answers them with honest
 *   404s until a host implements RemoteHistory/RemoteCompanion over the
 *   conversation store.
 *
 * Threading: [start]/[stop] do file IO (prefs load, with a possible
 * keystore decrypt) and a socket bind — call them off the Main thread.
 * Request handling itself runs on core socket threads and marshals into
 * [ChatState] inside [ChatRemoteTasks]; [handle] is safe to call from a
 * relay thread and returns an honest 503 while the host is not running.
 *
 * Host mount (ShiinaApp is the only place holding a [ChatState]; it
 * already mounts this holder, auto-starts it, and hands it to
 * CompanionRoot/RelayRoot for Start/Stop). Remote tasks also need
 * `tasks.scope(owner)` to be used by the HTTP/MCP adapters — core
 * `RemoteHost`/`RemoteEndpoints` already do that internally per
 * authenticated request.
 */
class RemoteHostHolder(context: Context, chat: ChatState) {

    private val app = context.applicationContext
    private val lock = Any()
    private val bridge: ChatRemoteTasks = ChatRemoteTasks(app, chat)

    /** Remote-task record (who handed the phone which task, when); the log screen reads the same file. */
    val taskLog: RemoteTaskLog = RemoteTaskLog(File(File(app.filesDir, "mcp"), RemoteTaskLog.FILE))

    @Volatile
    private var hostRef: RemoteHost? = null

    // P203: the relay forwarding client lives as long as this holder (the
    // app composition), not as long as the Relay page: relay requests keep
    // forwarding — honest 503s from [handle] while the local host is
    // stopped — instead of dying with the page. Started/stopped via
    // [syncRelay] from ShiinaApp (saved config at mount) and RelayRoot
    // (Save/Pair). The scope is process-lifetime by design (the holder is
    // the root composition's one instance).
    private val relayScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val relayClient = RelayClient(relayScope, handle = { req -> handle(req) })

    /** Live relay connection state for the Relay page status card. */
    val relayState: StateFlow<RelayState> get() = relayClient.state

    /** Start forwarding for [pairing], or stop when it is null or blank. Idempotent. */
    fun syncRelay(pairing: RelayPairing?) {
        synchronized(lock) {
            val p = pairing?.takeIf { it.gateway.isNotBlank() && it.deviceToken.isNotBlank() }
            if (p == null) relayClient.stop() else runCatching { relayClient.start(p) }
        }
    }

    /** The one bridge registry the socket, MCP and relay handle all serve. */
    val tasks: RemoteTasks get() = bridge

    val running: Boolean get() = hostRef != null

    /** Bound port, or -1 while not running. */
    val boundPort: Int get() = hostRef?.boundPort ?: -1

    /** Recent-client activity for a status page; zeros while not running. */
    val activity: RemoteActivity get() = hostRef?.activity?.value ?: RemoteActivity()

    fun start(): RemoteHostStart = synchronized(lock) {
        hostRef?.let { return@synchronized RemoteHostStart.AlreadyRunning(it.boundPort) }
        val config = CompanionPrefs.load(app)
        if (config.token.isNullOrBlank()) {
            return@synchronized RemoteHostStart.Refused(
                "No companion token yet — generate one on the CLI + Skill companion page first.",
            )
        }
        // One endpoints stack per start over the single bridge: HTTP task
        // API, MCP tools (tasks/files/export/device/call/mini-app) and the
        // task log all scope per authenticated request inside core.
        val endpoints = RemoteEndpoints(
            tasks = bridge,
            serverVersion = "shiina-${BuildConfig.VERSION_NAME}",
            device = RemoteDeviceAccessFactory.create(app),
            history = null,
            records = ChatRunExportSource(app, bridge),
            calls = TelecomCallPort(app),
            companion = null,
            log = taskLog,
            miniapps = { MiniAppsRuntime.get(app).port },
            miniappInstall = { content -> MiniAppTransfer.install(app, content, AppOrigin.Imported) },
        )
        val host = RemoteHost(
            tasks = bridge,
            token = { runCatching { CompanionPrefs.load(app).token }.getOrNull() },
            port = config.port,
            allowAllInterfaces = config.lanEnabled,
            serverVersion = "shiina-${BuildConfig.VERSION_NAME}",
            loopbackToken = { null },
            endpoints = endpoints,
        )
        try {
            host.start()
        } catch (e: Exception) {
            return@synchronized RemoteHostStart.BindFailed(
                "Could not bind port ${config.port}: ${e.message ?: e::class.simpleName}",
            )
        }
        hostRef = host
        RemoteHostStart.Started(host.boundPort)
    }

    /** Idempotent: safe to call when not running. */
    fun stop() = synchronized(lock) {
        hostRef?.stop()
        hostRef = null
    }

    /**
     * Relay seam: forwards to the running host (token check included,
     * inside core `RemoteHost.handle`). While stopped this refuses with
     * 503 instead of pretending a request was served.
     */
    fun handle(req: HttpRequest): HttpResponse {
        val host = hostRef
            ?: return HttpResponse(503, "remote host not running".toByteArray(Charsets.UTF_8))
        return host.handle(req)
    }
}
