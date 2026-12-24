package com.example.shiina.core.remote

import com.example.shiina.core.device.DeviceAccess
import com.example.shiina.core.mcp.McpEndpoint
import java.net.InetAddress
import java.net.InetSocketAddress

/** The bit of activity shown on the settings page: how many clients connected recently and when the last request was. */
data class RemoteActivity(val recentClients: Int = 0, val lastRequestAtMs: Long? = null)

/**
 * Combined entry point for computer connections: it shares the HTTP listener and authentication, and the plain task API and MCP both feed the same [RemoteTaskService].
 * It listens only on [port]; with [allowAllInterfaces] false it binds loopback 127.0.0.1 only (computer connections over USB, tests), and with true it binds every interface,
 * but then accepts only connections where both ends are private addresses (LAN, private networking), dropping public ones at once.
 * CGNAT (100.64.0.0/10, shared carrier space) is blocked on this cleartext listener by default;
 * [allowCgnat] is the explicit Tailscale opt-in that also lets CGNAT peers through (IMP-154).
 * [token] is accepted from any connection; [loopbackToken] only from loopback (a computer arriving through `adb forward` is loopback).
 */
class RemoteHost(
    tasks: RemoteTasks,
    private val token: () -> String?,
    private val port: Int,
    private val allowAllInterfaces: Boolean,
    /** IMP-154: explicit Tailscale opt-in — also accept CGNAT (100.64/10) peers on the cleartext listener. Off by default (CGNAT blocked). */
    private val allowCgnat: Boolean = false,
    serverVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onError: (Throwable) -> Unit = {},
    loopbackToken: () -> String? = { null },
    device: DeviceAccess? = null,
    history: RemoteHistory? = null,
    records: RunExportSource? = null,
    /** The protocol entry beside the task API (core/mcp's McpEndpoint); null when this build only serves the task API. When [endpoints] is passed, it must carry the same one. */
    protocol: ProtocolEndpoint? = McpEndpoint,
    private val endpoints: RemoteEndpoints = RemoteEndpoints(tasks, serverVersion, clock, device, history, records, protocol = protocol),
    /** The per-AI tokens ([TokenClients.grantFor]); when null only [token] and [loopbackToken] are accepted. */
    grants: ((String) -> String?)? = null,
    /**
     * IMP-149: the OAuth service whose tokens gate web AIs. When set, [handle] serves the
     * OAuth paths through it directly (discovery/registration/authorize/token need no
     * bearer) and [RemoteAccess] accepts its access tokens, so a request already verified
     * upstream (Relay/Tailscale) is not re-authenticated with oauth=null and 401'd
     * (double-auth). Null means this host has no OAuth door and every path takes the
     * token gate.
     */
    private val oauth: RemoteOAuth? = null,
) {
    private val access = RemoteAccess(token, clock, loopbackToken = loopbackToken, oauth = oauth, protocol = protocol, grants = grants)
    val activity get() = endpoints.activity
    private var server: MiniHttpServer? = null

    val boundPort: Int get() = server?.port ?: -1

    /**
     * IMP-149: dispatch. OAuth paths are served by [oauth] itself, before any token gate
     * (discovery/registration/authorize/token need no bearer). Everything else goes through
     * [RemoteAccess] exactly once — the same instance that accepted an OAuth access token on
     * the Relay/Tailscale path — so a pre-authenticated request is never re-checked against
     * an oauth-less door and 401'd (double-auth). Hosts built without an [oauth] fall
     * straight through to the token gate and then [endpoints].
     */
    fun handle(req: HttpRequest): HttpResponse {
        oauth?.handle(req)?.let { return it }
        return access.handle(req, endpoints::handle)
    }

    /** Start listening; a failed bind (port in use, and so on) throws. */
    fun start() {
        val s = MiniHttpServer(bindAddress(allowAllInterfaces, port), ::handle, accept = { local, remote ->
            RemoteAccess.acceptAddress(local, remote, allowCgnat)
        }, onError = onError)
        s.start()
        server = s
    }

    fun stop() {
        server?.stop()
        server = null
    }

    companion object {
        const val RECENT_MS = 10 * 60_000L

        /**
         * The listen address: every interface, or only IPv4 loopback 127.0.0.1. Loopback is pinned to IPv4 because on Android `InetAddress.getLoopbackAddress()` can give ::1,
         * while `adb forward` connects to 127.0.0.1.
         */
        fun bindAddress(allowAllInterfaces: Boolean, port: Int): InetSocketAddress =
            if (allowAllInterfaces) InetSocketAddress(port) else InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)
    }
}
