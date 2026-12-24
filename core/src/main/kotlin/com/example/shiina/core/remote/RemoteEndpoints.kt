package com.example.shiina.core.remote

import com.example.shiina.core.device.DeviceAccess
import com.example.shiina.core.mcp.McpEndpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * HTTP and MCP each build their task service from the same authenticated owner on every request, so no
 * protocol path can work around task, file or export permissions. The read-only web console
 * ([RemoteCompanion]) sits beside the task API and passes through the same front door.
 */
class RemoteEndpoints(
    private val tasks: RemoteTasks,
    private val serverVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val device: DeviceAccess? = null,
    private val history: RemoteHistory? = null,
    private val records: RunExportSource? = null,
    private val calls: com.example.shiina.core.calls.PhoneCallPort? = null,
    private val companion: RemoteCompanion? = null,
    /** Remote task record: one line per task a computer started (which path, from where, what to do). */
    private val log: RemoteTaskLog? = null,
    /** Mini apps (design doc §13): read per request; while the master switch is off this is null and no shiina_miniapp_* tool exists. */
    private val miniapps: () -> com.example.shiina.core.miniapp.MiniAppPort? = { null },
    /** Installs a .shiinaapp (the same path as the import page); null means no shiina_miniapp_import. */
    private val miniappInstall: (suspend (com.example.shiina.core.miniapp.PackageContent) -> com.example.shiina.core.miniapp.InstallResult)? = null,
    /** The protocol entry beside the task API; null when this build serves nothing but the task API. */
    private val protocol: ProtocolEndpoint? = McpEndpoint,
    /** Utterances another AI hands over, into the conversation front desk; when null, MCP serves the wide task tools instead. */
    private val desk: ExternalDesk? = null,
    /** AIs that connected with a token are recorded here (listed on the connection page); null means not recorded. */
    private val tokenClients: TokenClients? = null,
) {
    private val companionApi = companion?.let(::CompanionApi)
    private val clients = LinkedHashMap<String, Long>()
    /** The name each client ([HttpRequest.connection]) last reported: the old protocol reports it only in the handshake, later requests are recognized by it. */
    private val names = LinkedHashMap<String, String>()
    private val mutable = MutableStateFlow(RemoteActivity())
    val activity = mutable.asStateFlow()

    fun handle(req: HttpRequest, deviceAccess: Boolean = true, historyAccess: Boolean = true): HttpResponse {
        // Relay adapters do not carry the phone's bearer token. They still get one isolated task namespace,
        // never the internal unscoped view and never local history.
        val owner = req.accessOwner ?: "relay"
        val scopedTasks = tasks.scope(owner).let { scoped ->
            log?.let { RemoteTaskLog.origin(req).let { (via, from) -> LoggedRemoteTasks(scoped, it, via, from) } } ?: scoped
        }
        val service = RemoteTaskService(scopedTasks, records = records?.scope(owner))
        // Screen wake/unlock, calls and mini apps: the same tools for MCP and the HTTP API
        val phone = PhoneTools(device.takeIf { deviceAccess }, calls.takeIf { deviceAccess }, miniapps(), miniappInstall)
        if (protocol != null && req.path == protocol.path) return protocol.handle(req, service, phone, desk, serverVersion) { seen(req, it) }
        // IMP-186: the browser console page. Reachable only through the same
        // authenticated front door (RemoteAccess ran first), so the token
        // check above still gates the page; the JSON it calls re-checks it.
        if (companion != null && CompanionPage.owns(req.path)) {
            if (req.method != "GET") return RemoteTaskApi.error(405, "method_not_allowed", "Method not allowed", mapOf("Allow" to "GET"))
            seen(req, req.header("x-shiina-client")?.take(64))
            return HttpResponse(200, CompanionPage.html().toByteArray(Charsets.UTF_8), mapOf("Content-Type" to CompanionPage.CONTENT_TYPE))
        }
        // IMP-186: top-level history alias (`/history`, `/history/*`). The canonical route is under the API
        // root; [RemoteTaskApi] maps this prefix onto it so the phone-side switch, bounds and redaction stay
        // in one handler. Only reached when historyAccess allows it (see the API construction below).
        if (req.path == "/history" || req.path.startsWith("/history/")) {
            seen(req, req.header("x-shiina-client")?.take(64))
            val api = RemoteTaskApi(service, serverVersion, device.takeIf { deviceAccess }, history.takeIf { historyAccess }, companion = companion != null, phone = phone)
            return api.handle(req)
        }
        if (req.path == RemoteTaskApi.ROOT || req.path.startsWith("${RemoteTaskApi.ROOT}/")) {
            seen(req, req.header("x-shiina-client")?.take(64))
            if (companionApi != null && CompanionApi.owns(req.path)) return companionApi.handle(req)
            val api = RemoteTaskApi(service, serverVersion, device.takeIf { deviceAccess }, history.takeIf { historyAccess }, companion = companion != null, phone = phone)
            return api.handle(req)
        }
        return RemoteTaskApi.error(404, "not_found", "No such endpoint")
    }

    /**
     * Recent connections are counted per origin: a local listener counts the peer address, and a request
     * forwarded by the gateway counts the caller the gateway saw ([HttpRequest.source], "relay|..."), the same
     * origin the remote task log uses, so different callers count as different clients instead of piling up
     * on one fake address.
     */
    private fun seen(req: HttpRequest, name: String?) {
        val now = clock()
        val known = synchronized(this) {
            val conn = req.connection
            if (name != null) { names.remove(conn); names[conn] = name; if (names.size > 256) names.keys.firstOrNull()?.let(names::remove) }
            val known = name ?: names[conn]
            val key = "$conn|${known.orEmpty()}"
            clients.remove(key); clients[key] = now
            clients.entries.removeAll { now - it.value > RemoteHost.RECENT_MS }
            mutable.value = RemoteActivity(clients.size, now)
            known
        }
        // Callers that came with a token (web AIs' OAuth grants are recorded separately) go into the
        // connected-AIs list: own tokens by token, the shared and USB tokens by name, and a caller whose
        // name is not known yet (the phone restarted and it has not shaken hands since) is skipped this time.
        if (req.accessClient == null && req.accessOwner != null)
            // An own token already says which AI it is: only the name this request itself reported counts, so a
            // name guessed for the same source cannot overwrite it.
            tokenClients?.seen(if (req.accessGrant != null) name else known, RemoteTaskLog.origin(req).first, req.accessGrant,
                usb = req.accessOwner == RemoteOwnership.USB)
    }
}