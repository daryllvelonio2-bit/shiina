package com.example.shiina.remoteapp

import android.content.Context
import com.example.shiina.BuildConfig
import com.example.shiina.chat.ChatState
import com.example.shiina.companion.ChatRemoteTasks
import com.example.shiina.companion.ChatRunExportSource
import com.example.shiina.companion.CompanionPrefs
import com.example.shiina.core.mcp.McpEndpoint
import com.example.shiina.core.miniapp.AppOrigin
import com.example.shiina.core.remote.ConnectInstructions
import com.example.shiina.core.remote.HttpRequest
import com.example.shiina.core.remote.HttpResponse
import com.example.shiina.core.remote.PhoneTools
import com.example.shiina.core.remote.RemoteAccess
import com.example.shiina.core.remote.RemoteActivity
import com.example.shiina.core.remote.RemoteCapabilities
import com.example.shiina.core.remote.RemoteEndpoints
import com.example.shiina.core.remote.RemoteHost
import com.example.shiina.core.remote.RemoteOAuth
import com.example.shiina.core.remote.RemoteStage
import com.example.shiina.core.remote.RemoteTaskLog
import com.example.shiina.core.remote.RemoteTasks
import com.example.shiina.core.remote.RelayClient
import com.example.shiina.core.remote.RelayPairing
import com.example.shiina.core.remote.RelayState
import com.example.shiina.core.remote.TailscaleNode
import com.example.shiina.core.remote.TokenClients
import com.example.shiina.core.remote.TokenKind
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.mcpbridge.RelayStore
import com.example.shiina.miniapps.MiniAppTransfer
import com.example.shiina.miniapps.MiniAppsRuntime
import com.example.shiina.settings.KeystoreKeyCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** Outcome of [RemoteHostHolder.start]; every variant is reported, never faked. */
sealed interface RemoteHostStart {
    data class Started(val port: Int) : RemoteHostStart
    data class AlreadyRunning(val port: Int) : RemoteHostStart
    data class Refused(val message: String) : RemoteHostStart
    data class BindFailed(val message: String) : RemoteHostStart
}

/**
 * P203+P205-host — start/stop holder for core [RemoteHost] over the app-side [ChatRemoteTasks]
 * bridge (which owns the single task registry this holder exposes and serves; there is no second
 * bridge).
 *
 * Configuration, read at [start] time:
 * - Token: a supplier that re-reads [CompanionPrefs] per request, so rotating the token on the companion
 *   page revokes old clients without a server restart. [start] refuses while no token has been generated.
 * - Port: [CompanionPrefs] port.
 * - Interfaces: loopback-only by default. Only when the companion page's LAN preference is on does the
 *   host bind all interfaces, and core still accepts only private-address peers there.
 * - Protocol: MCP on [McpEndpoint.path], served by the same endpoints stack as the HTTP task API.
 * - Per-AI tokens ([tokenClients]) and the web AIs' OAuth grants ([oauth]) both authenticate through
 *   the same front door as the shared token.
 * - History + companion console (IMP-153): the endpoints below always carry
 *   [com.example.shiina.companion.PhoneHistory] and
 *   [com.example.shiina.companion.RemoteConversationReader] — `/history/…`
 *   answers 200 (or the honest 403 while the phone-side switch is off),
 *   never the null-history 404. The bare [ChatRemoteTasks.host] factory
 *   wires the same two seams.
 *
 * Threading: [start]/[stop] do file IO (prefs load, with a possible keystore decrypt) and a socket bind —
 * call them off the Main thread. Request handling itself runs on core socket threads and marshals into
 * [ChatState] inside [ChatRemoteTasks]; [handle] is safe to call from a relay or Tailscale thread and
 * returns an honest 503 while the host is not running.
 *
 * Host mount (ShiinaApp is the only place holding a [ChatState]; it already mounts this holder,
 * auto-starts it, and hands it to CompanionRoot/RelayRoot/ConnectAiRoot for Start/Stop).
 */
class RemoteHostHolder(context: Context, chat: ChatState) {

    private val app = context.applicationContext
    private val lock = Any()
    private val bridge: ChatRemoteTasks = ChatRemoteTasks(app, chat)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Remote-task record (who handed the phone which task, when); the log screen reads the same file. */
    val taskLog: RemoteTaskLog = RemoteTaskLog(File(File(app.filesDir, "mcp"), RemoteTaskLog.FILE))

    /**
     * AIs that connected with a token (name, which path, when last used), listed on the connection page so
     * each one can be removed on its own. Tokens copied out for an AI are recorded here as digests only;
     * names are not secrets and are stored as they are.
     */
    val tokenClients = TokenClients(
        load = { tokenClientsFile().takeIf { it.isFile }?.readText() },
        save = { text -> AtomicFiles.write(tokenClientsFile(), text.toByteArray(Charsets.UTF_8), durable = false) },
    )

    private val oauthStore = RemoteOAuthStore(File(app.filesDir, "mcp"), KeystoreKeyCipher())

    /** Web AIs' authorization: the 6-digit code and the list of authorized clients live here; the public address is the address of the authorization service. */
    val oauth = RemoteOAuth(
        issuer = { publicBase() },
        resourcePath = McpEndpoint.path,
        load = { runCatching { oauthStore.load() }.getOrNull() },
        save = { text -> oauthStore.save(text) },
    )

    /** Which remote path is used, and whether the built-in Tailscale node is on. */
    val tailscaleSettings = TailscaleSettingsStore(File(app.filesDir, "settings"))

    @Volatile
    private var hostRef: RemoteHost? = null

    // The relay forwarding client lives as long as this holder (the app composition), not as long as a
    // page: relay requests keep forwarding — honest 503s from [handle] while the local host is stopped —
    // instead of dying with the page. Started/stopped via [syncRelay] from ShiinaApp (saved config at
    // mount) and RelayRoot (Save/Pair). The scope is process-lifetime by design (the holder is the root
    // composition's one instance).
    private val relayAccess = RemoteAccess(token = { CompanionPrefs.load(app).token }, oauth = oauth, protocol = McpEndpoint, grants = tokenClients::grantFor)
    private val relayClient = RelayClient(scope, handle = { req -> oauth.handle(req) ?: relayAccess.handle(req) { handle(it) } })

    /** Live relay connection state for the Relay page status card. */
    val relayState: StateFlow<RelayState> get() = relayClient.state

    /** Start forwarding for [pairing], or stop when it is null or blank. Idempotent. */
    fun syncRelay(pairing: RelayPairing?) {
        synchronized(lock) {
            val p = pairing?.takeIf { it.gateway.isNotBlank() && it.deviceToken.isNotBlank() }
            if (p == null) relayClient.stop() else runCatching { relayClient.start(p) }
        }
    }

    // "Via Tailscale": the child process exists only in builds that shipped libshiinats.so (arm64). It
    // reaches the same authentication door as the gateway path: OAuth first, then the token.
    private val tailscaleAccess = RemoteAccess(token = { CompanionPrefs.load(app).token }, oauth = oauth, protocol = McpEndpoint, grants = tokenClients::grantFor)

    /** The built-in Tailscale node, or null when this build has no such program. */
    val tailscale: TailscaleNode? = File(app.applicationInfo.nativeLibraryDir, TailscaleNode.BINARY).takeIf { it.isFile }?.let { bin ->
        TailscaleNode(bin, File(app.noBackupFilesDir, "tailscale"), scope, { req ->
            oauth.handle(req) ?: tailscaleAccess.handle(req) { handle(it) }
        })
    }
    private val tailscaleNetwork = TailscaleNetwork(app) { tailscale?.networkChanged(it) }

    /** The remote path in use: the chosen one, or a paired gateway, or Tailscale when this build has it. */
    val remoteMode: String get() = when {
        tailscale == null -> TailscaleSettingsStore.GATEWAY
        else -> tailscaleSettings.config.value.mode ?: if (RelayStore.load(app).pairToken.isNullOrBlank()) TailscaleSettingsStore.TAILSCALE else TailscaleSettingsStore.GATEWAY
    }

    private val tailscaleOn get() = remoteMode == TailscaleSettingsStore.TAILSCALE && tailscale != null && tailscaleSettings.config.value.on

    /** The public address web AIs connect to (no trailing slash), or null while there is none. */
    fun publicBase(): String? = if (remoteMode == TailscaleSettingsStore.TAILSCALE)
        (tailscale?.state?.value as? TailscaleNode.State.Ready)?.url
    else RelayStore.load(app).gatewayUrl.trim().takeIf { it.isNotBlank() }?.removeSuffix("/")

    /** The public MCP address (what another AI is given), or null while remote access is not ready. */
    fun publicMcp(): String? = publicBase()?.let { "$it${McpEndpoint.path}" }

    fun setRemoteMode(mode: String) {
        tailscaleSettings.setMode(mode)
        applyRemote()
    }

    /** Turn the built-in Tailscale path on or off; the local server must be listening for its requests to be served. */
    fun setTailscaleEnabled(on: Boolean): RemoteHostStart? {
        val node = tailscale ?: return null
        tailscaleSettings.setEnabled(on)
        val started = if (on) ensureStarted() else null
        applyRemote()
        return started
    }

    /** Sign out of Tailscale: this phone is deregistered from the user's tailnet, remote access goes off, and grants given to that address are revoked. */
    fun logoutTailscale() {
        tailscaleNetwork.stop()
        tailscale?.logout()
        tailscaleSettings.setEnabled(false)
        applyRemote()
        oauth.revokeAll()
    }

    private fun applyRemote() {
        val node = tailscale
        if (tailscaleOn && node != null) {
            tailscaleNetwork.start()
            node.start(tailscaleNetwork.current())
        } else {
            tailscaleNetwork.stop()
            node?.stop()
        }
    }

    /** The "at a distance" row on the connection page. */
    fun remoteStage(): RemoteStage = RemoteStage.of(
        tailscale = tailscale?.state?.value,
        relayPaired = !RelayStore.load(app).pairToken.isNullOrBlank(),
        relay = relayClient.state.value,
        tailscaleOn = tailscaleOn,
        relayOn = remoteMode == TailscaleSettingsStore.GATEWAY && relayClient.state.value != RelayState.Off,
    )

    /** What this build really serves, for the connection page's capability rows. */
    fun capabilities() = RemoteCapabilities.rows(
        phone = displayPhoneTools(),
        desk = false,
        files = true,
        records = true,
        companion = true,
        history = true,
    )

    /** The one bridge registry the socket, MCP and relay handle all serve. */
    val tasks: RemoteTasks get() = bridge

    val running: Boolean get() = hostRef != null

    /** Bound port, or -1 while not running. */
    val boundPort: Int get() = hostRef?.boundPort ?: -1

    /** Recent-client activity for a status page; zeros while not running. */
    val activity: RemoteActivity get() = hostRef?.activity?.value ?: RemoteActivity()

    /** Start the local server if it is not running; the result is reported, never faked. */
    fun ensureStarted(): RemoteHostStart = if (running) RemoteHostStart.AlreadyRunning(boundPort) else start()

    fun start(): RemoteHostStart = synchronized(lock) {
        hostRef?.let { return@synchronized RemoteHostStart.AlreadyRunning(it.boundPort) }
        val config = CompanionPrefs.load(app)
        if (config.token.isNullOrBlank()) {
            return@synchronized RemoteHostStart.Refused(
                "No companion token yet — generate one on the CLI + Skill companion page first.",
            )
        }
        // One endpoints stack per start over the single bridge: HTTP task API, MCP ([McpEndpoint], the wide
        // task tools until a front-desk bridge is mounted) and the task log all scope per authenticated request.
        val endpoints = RemoteEndpoints(
            tasks = bridge,
            serverVersion = "shiina-${BuildConfig.VERSION_NAME}",
            device = RemoteDeviceAccessFactory.create(app),
            history = com.example.shiina.companion.PhoneHistory(
                app,
                com.example.shiina.chat.ConversationStore.of(app),
                traces = com.example.shiina.core.run.trace.TraceStore(
                    com.example.shiina.runrecords.OtlpExport.traceDirectory(app)
                ),
                enabledPref = { CompanionPrefs.load(app).historyEnabled },
            ),
            records = ChatRunExportSource(app, bridge),
            calls = TelecomCallPort(app),
            companion = com.example.shiina.companion.RemoteConversationReader(
                com.example.shiina.chat.ConversationStore.of(app),
                // IMP-153: the console's running list comes from this bridge's
                // live records (per conversation, open or not) — never empty
                // while a remote task runs in the background.
                runningNow = { bridge.remoteRunning() },
            ),
            log = taskLog,
            miniapps = { MiniAppsRuntime.get(app).port },
            miniappInstall = { content -> MiniAppTransfer.install(app, content, AppOrigin.Imported) },
            protocol = McpEndpoint,
            tokenClients = tokenClients,
        )
        val host = RemoteHost(
            tasks = bridge,
            token = { runCatching { CompanionPrefs.load(app).token }.getOrNull() },
            port = config.port,
            allowAllInterfaces = config.lanEnabled,
            // IMP-154: CGNAT (100.64/10) reaches the cleartext LAN listener only under the
            // explicit Tailscale opt-in; the built-in Tailscale node itself never transits this
            // socket (it forwards in-process via handle() below), so the opt-in only ever widens
            // the socket peer check, and only when the user turned it on.
            allowCgnat = config.allowCgnat && tailscaleOn,
            serverVersion = "shiina-${BuildConfig.VERSION_NAME}",
            loopbackToken = { null },
            endpoints = endpoints,
            protocol = McpEndpoint,
            grants = tokenClients::grantFor,
            // IMP-149: accept OAuth access tokens at this door too, so
            // Relay/Tailscale calls already proved upstream are not 401'd
            // by a second, oauth-less check.
            oauth = oauth,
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
     * Relay/Tailscale seam: forwards to the running host (token check included, inside core
     * `RemoteHost.handle`). While stopped this refuses with 503 instead of pretending a request was served.
     */
    fun handle(req: HttpRequest): HttpResponse {
        val host = hostRef
            ?: return HttpResponse(503, "remote host not running".toByteArray(Charsets.UTF_8))
        return host.handle(req)
    }

    /** Record a token that was just copied out for another AI, so it works from then on. */
    fun issueToken(token: String, source: String) = tokenClients.issue(token, source)

    /** A fresh token to copy out (it only counts once it was copied, through [issueToken]). */
    fun newToken(): String = tokenClients.newToken()

    /** The paragraph that hands an AI everything it needs, including the token, in one copy. */
    fun connectMessage(token: String): String = ConnectInstructions.message(publicMcp(), token)

    /** The MCP config fragment for a computer's client; null while neither remote nor a local address is known. */
    fun clientConfig(url: String, token: String): String = ConnectInstructions.config(url, token)

    /**
     * Remove one AI that connected with a token: its own token stops working at once. For one that used the
     * old shared token the shared token is rotated, which disconnects everyone using it (the page says so
     * first). Web AIs' grants are removed through [oauth].
     */
    fun removeTokenClient(id: String) {
        val c = tokenClients.clients.value.firstOrNull { it.id == id } ?: return
        when (c.kind) {
            TokenKind.Shared -> { CompanionPrefs.rotateToken(app); tokenClients.clearShared() }
            TokenKind.Own -> tokenClients.remove(id)
            TokenKind.Usb -> Unit
        }
    }

    private fun tokenClientsFile(): File = File(File(app.filesDir, "mcp"), TOKEN_CLIENTS_FILE)

    /** The same phone capabilities the running endpoint stack serves, for the capability rows before a start. */
    private fun displayPhoneTools(): PhoneTools = PhoneTools(
        RemoteDeviceAccessFactory.create(app),
        TelecomCallPort(app),
        runCatching { MiniAppsRuntime.get(app).port }.getOrNull(),
        { content -> MiniAppTransfer.install(app, content, AppOrigin.Imported) },
    )

    companion object {
        private const val TOKEN_CLIENTS_FILE = "token-clients.json"

        /** The remote mode value that means "use the phone's own Tailscale node". */
        const val TAILSCALE_MODE = TailscaleSettingsStore.TAILSCALE

        /** Kept for callers that only need the protocol path. */
        val protocolPath: String get() = McpEndpoint.path
    }
}
