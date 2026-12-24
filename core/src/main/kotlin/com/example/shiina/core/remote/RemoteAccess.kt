package com.example.shiina.core.remote

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest

/**
 * Front door for computer connections: every request passes through here first and only then reaches the protocol layer. The order is fixed:
 * anything outside this phone's own web console is rejected when it looks like a foreign browser page — requests carrying an Origin header
 * are 403 unless they are the same-origin companion console itself (the static [CompanionPage.PATH] page load, which needs no token,
 * or the console's own same-origin API calls below) — too many auth failures from one address gets 429 first; a wrong access token gets 401. Routing and error serialisation are left to the entry adapter.
 * Tokens are compared in constant time; failures are counted per request source ([HttpRequest.source]), and [clock] is replaceable so tests can move time.
 * Even a correct token is not let through during cooldown: letting it through would tell the guesser "that guess was right", and the cooldown could not stop token guessing.
 * Requests forwarded through the gateway are counted per caller as the gateway sees it, so one anonymous caller guessing wrong only cools itself down.
 * [token] is accepted from any connection; [loopbackToken] (the one used by computer connections over USB) is accepted only from loopback connections.
 * When [oauth] is given, access tokens it issues are accepted too (a web AI connecting through the gateway), owned the same way as [token]; the 401 carries a hint of where to authorise.
 * When [grants] is given, the tokens handed to each AI when copying the connection instructions or configuring are accepted too, owned the same way as [token], with the request carrying which AI it belongs to.
 */
class RemoteAccess(
    private val token: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFailures: Int = 5,
    private val windowMs: Long = 60_000,
    private val lockMs: Long = 60_000,
    private val loopbackToken: () -> String? = { null },
    private val oauth: RemoteOAuth? = null,
    /** Protocol entry beside the task API behind this door: a refusal on its path is answered in its format. */
    private val protocol: ProtocolEndpoint? = null,
    /** Tokens issued to each AI: matching one gives that AI's id, otherwise null. */
    private val grants: ((String) -> String?)? = null,
) {
    sealed interface Verdict {
        data class Pass(val owner: String, val client: RemoteOAuth.ClientRef? = null, val grant: String? = null) : Verdict
        data class Reject(val status: Int, val message: String, val headers: Map<String, String> = emptyMap()) : Verdict
    }

    private class Failures(var count: Int, var since: Long, var lockedUntil: Long)
    private val failures = HashMap<String, Failures>()

    fun check(req: HttpRequest): Verdict {
        // Browser requests always carry Origin; MCP clients on a computer do not. A foreign web page must not be
        // able to reach this port (DNS rebinding protection). IMP-186: the phone's own companion console is the one
        // browser surface allowed in — its page load (no Origin; a browser navigation cannot send a bearer token,
        // and the page is static HTML with no phone data) and its same-origin API calls (Origin equal to the
        // request's own Host) pass this check. Everything else with an Origin header is rejected here, before any
        // token comparison. The static page load is the single token exemption below (see isPageLoad); every data
        // route, history included, still needs the bearer token.
        if (isPageLoad(req)) return Verdict.Pass(RemoteOwnership.NETWORK)
        val origin = req.header("origin")
        if (origin != null && !browserAllowed(req, origin)) return Verdict.Reject(403, "Browser requests are not allowed")
        val who = req.source
        val now = clock()
        synchronized(failures) {
            val f = failures[who]
            if (f != null && f.lockedUntil > now) {
                val wait = ((f.lockedUntil - now + 999) / 1000).coerceAtLeast(1)
                return Verdict.Reject(429, "Too many failed attempts", mapOf("Retry-After" to wait.toString()))
            }
        }
        val given = presented(req)
        val loopback = if (req.remote.isLoopbackAddress) loopbackToken() else null
        // Compare both, so matching the first does not shorten the work.
        val networkMatch = given != null && matches(given, token())
        val usbMatch = given != null && matches(given, loopback)
        val grant = if (given != null && !networkMatch && !usbMatch) grants?.invoke(given) else null
        val client = if (given != null && !networkMatch && !usbMatch && grant == null) oauth?.clientFor(given) else null
        val oauthMatch = client != null
        if (given == null || !(networkMatch || usbMatch || grant != null || oauthMatch)) {
            fail(who, now)
            return Verdict.Reject(401, "Missing or wrong access token", mapOf("WWW-Authenticate" to (oauth?.challenge() ?: "Bearer")))
        }
        synchronized(failures) { failures.remove(who) }

        // Ownership follows the token slot, not the token value: after a token change old tasks still belong to this slot ([RemoteOwnership]).
        return Verdict.Pass(if (networkMatch || oauthMatch || grant != null) RemoteOwnership.NETWORK else RemoteOwnership.USB, client, grant)
    }

    /** Local listening and remote forwarding share authentication and protocol errors; only after passing do requests reach the task layer. */
    fun handle(req: HttpRequest, next: (HttpRequest) -> HttpResponse): HttpResponse = when (val verdict = check(req)) {
        is Verdict.Reject -> if (protocol != null && req.path == protocol.path)
            protocol.rejected(verdict.status, verdict.message, verdict.headers)
        else RemoteTaskApi.error(verdict.status, "access_denied", verdict.message, verdict.headers)
        is Verdict.Pass -> next(req.ownedBy(verdict.owner, verdict.client, verdict.grant))
    }

    private fun presented(req: HttpRequest) = req.header("authorization")?.let { h ->
        if (h.length > 7 && h.substring(0, 7).equals("Bearer ", ignoreCase = true)) h.substring(7).trim() else null
    }

    private fun matches(given: String, expected: String?) = !expected.isNullOrEmpty() && same(given, expected)

    /**
     * IMP-186: whether a browser Origin may reach this port at all. Only the phone's own web console qualifies:
     * the page load (GET [CompanionPage.PATH], which navigations reach without an Origin header anyway) and the
     * console's same-origin API calls (the conversation/history/task JSON under [RemoteTaskApi.ROOT] and the
     * top-level history alias), where the Origin's host:port equals the request's own Host header. A foreign
     * page (DNS rebinding, a malicious site on the LAN) has a different Origin host and stays 403, token or not.
     * Non-browser clients (no Origin) are unaffected.
     */
    private fun browserAllowed(req: HttpRequest, origin: String): Boolean {
        if (isCompanionPagePath(req.path)) return req.method == "GET" && originSameAsHost(origin, req)
        if (!isCompanionApiPath(req.path)) return false
        return originSameAsHost(origin, req)
    }

    private fun isCompanionPagePath(path: String): Boolean = CompanionPage.owns(path)

    /**
     * IMP-186: the one token exemption — loading the static console page itself. A browser navigation cannot
     * attach a bearer token, so without this the page could never be reached to paste one into. The exemption
     * is narrow by construction: GET only, on the page path only, no Origin (a navigation, not a fetch/XHR),
     * and the page carries no phone data — every JSON/files route it then calls still presents the token and
     * passes the normal check below. Data routes are never exempted.
     */
    private fun isPageLoad(req: HttpRequest): Boolean =
        req.method == "GET" && isCompanionPagePath(req.path) && req.header("origin") == null

    private fun isCompanionApiPath(path: String): Boolean =
        path == RemoteTaskApi.ROOT || path.startsWith("${RemoteTaskApi.ROOT}/") ||
            path == "/history" || path.startsWith("/history/") ||
            path == "/api/v1/history" || path.startsWith("/api/v1/history/")

    /** True when [origin] (scheme://host[:port]) names exactly the authority in the request's Host header. */
    private fun originSameAsHost(origin: String, req: HttpRequest): Boolean {
        val host = req.header("host")?.trim()?.lowercase() ?: return false
        if (host.isEmpty()) return false
        val authority = origin.trim().lowercase().substringAfter("://", "").substringBefore('/')
        return authority.isNotEmpty() && authority == host
    }

    private fun fail(who: String, now: Long) = synchronized(failures) {
        val f = failures.getOrPut(who) { Failures(0, now, 0) }
        if (now - f.since > windowMs) { f.count = 0; f.since = now }
        f.count++
        if (f.count >= maxFailures) { f.lockedUntil = now + lockMs; f.count = 0; f.since = now }
        // Keep only the most recent addresses so the table cannot grow without bound
        if (failures.size > 256) failures.entries.minByOrNull { it.value.since }?.let { failures.remove(it.key) }
    }

    companion object {
        /** Constant-time comparison: digest both sides to equal length, then compare byte by byte, so the time does not vary with how many leading characters matched. */
        fun same(a: String, b: String): Boolean {
            val d = MessageDigest.getInstance("SHA-256")
            val x = d.digest(a.toByteArray(Charsets.UTF_8))
            val y = d.digest(b.toByteArray(Charsets.UTF_8))
            return MessageDigest.isEqual(x, y)
        }

        /**
         * Whether [a] is carrier-grade NAT space (100.64.0.0/10, RFC 6598): shared address space
         * ISPs use for customers behind CGNAT. It is NOT RFC 1918 private space, so it must never
         * auto-qualify a cleartext LAN HTTP peer — another subscriber (or the carrier) can sit in
         * the same range. Tailscale assigns its nodes 100.64/10 addresses too, which is why this is
         * split out: only the explicit Tailscale opt-in ([acceptAddress] with `allowCgnat`) may let
         * a CGNAT peer through, and only on that opt-in path.
         */
        fun isCgnat(a: InetAddress): Boolean {
            val v4 = ipv4Bytes(a) ?: return false
            val o0 = v4[0].toInt() and 0xff
            val o1 = v4[1].toInt() and 0xff
            return o0 == 100 && o1 in 64..127
        }

        /** The effective IPv4 bytes of [a] (incl. the IPv4-mapped IPv6 form), or null for native IPv6. */
        private fun ipv4Bytes(a: InetAddress): ByteArray? = when (a) {
            is Inet4Address -> a.address
            is Inet6Address -> a.address.let { b ->
                // An IPv4-mapped IPv6 form (::ffff:a.b.c.d) is treated as IPv4
                if ((0 until 10).all { b[it] == 0.toByte() } && b[10] == 0xff.toByte() && b[11] == 0xff.toByte()) b.copyOfRange(12, 16) else null
            }
            else -> null
        }

        /**
         * Whether to accept a connection from this address on the cleartext listener: loopback,
         * LAN private ranges (10/8, 172.16/12, 192.168/16), IPv4 link-local, and IPv6 unique local
         * (fc00::/7) and link-local (fe80::/10). Public addresses (for example on mobile data) are
         * never accepted. CGNAT (100.64/10) is accepted ONLY when [allowCgnat] is set — the explicit
         * Tailscale opt-in (see [isCgnat]); by default it is blocked (IMP-154).
         */
        /**
         * The one acceptance rule for the cleartext listener (IMP-154): BOTH ends must be private,
         * and a CGNAT (100.64/10) address counts as private only under the explicit Tailscale opt-in
         * ([allowCgnat]) — without it, carrier-shared space is blocked on cleartext LAN HTTP.
         */
        fun acceptAddress(local: InetAddress, remote: InetAddress, allowCgnat: Boolean = false): Boolean =
            privateAddress(local, allowCgnat) && privateAddress(remote, allowCgnat)

        /**
         * The cleartext warning shown whenever the LAN listener is on (IMP-154): LAN HTTP is
         * unencrypted, so anyone on the same network (or able to sniff it) can read requests —
         * tokens included — in transit. CGNAT peers are blocked unless the Tailscale opt-in is on.
         */
        const val LAN_CLEARTEXT_WARNING: String =
            "LAN HTTP is unencrypted: anyone on this network can read requests (tokens included) in transit. " +
                "Prefer loopback/USB, or the authenticated Tailscale/relay path. " +
                "Carrier CGNAT (100.64.0.0/10) peers are blocked unless the Tailscale opt-in is on."

        fun privateAddress(a: InetAddress, allowCgnat: Boolean = false): Boolean {
            if (allowCgnat && isCgnat(a)) return true
            val v4 = ipv4Bytes(a)
            if (v4 != null) {
                val o0 = v4[0].toInt() and 0xff
                val o1 = v4[1].toInt() and 0xff
                return o0 == 127 || o0 == 10 || (o0 == 172 && o1 in 16..31) || (o0 == 192 && o1 == 168) ||
                    (o0 == 169 && o1 == 254)
            }
            if (a.isLoopbackAddress) return true
            val b0 = a.address[0].toInt() and 0xff
            val b1 = a.address[1].toInt() and 0xff
            return (b0 and 0xfe) == 0xfc || (b0 == 0xfe && (b1 and 0xc0) == 0x80)
        }
    }
}
