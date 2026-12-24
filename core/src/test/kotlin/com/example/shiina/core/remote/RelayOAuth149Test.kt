package com.example.shiina.core.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/**
 * IMP-149: the Relay gate must let the OAuth 2.1 flow through (discovery, registration,
 * authorize, token) instead of closing the socket with 1008, and a host built with an
 * [RemoteOAuth] must serve those paths and accept its tokens exactly once — never a
 * second oauth-less 401 (double-auth). The gate checks are pure: [relayPath] /
 * [validHeaders] / the response-header filter run without a live socket.
 */
class RelayOAuth149Test {

    private val loop = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val any = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))

    private fun req(
        method: String = "GET",
        path: String = "/mcp",
        headers: Map<String, String> = emptyMap(),
        body: String = "",
        query: String = "",
        remote: InetAddress = loop,
    ) = HttpRequest(method, path, headers, body.toByteArray(Charsets.UTF_8), remote, query)

    private fun tasks() = object : RemoteTasks {
        override fun start(goal: String, conversation: String?, requestId: String?, attachments: List<String>) =
            StartOutcome.Refused("test")
        override fun get(id: String): RemoteTask? = null
        override fun list(limit: Int) = emptyList<RemoteTask>()
        override fun answer(id: String, text: String) = false
        override fun steer(id: String, text: String): String? = null
        override fun cancel(id: String) = false
    }

    private fun oauth(issuer: String? = "https://relay.example") = RemoteOAuth(
        issuer = { issuer },
        resourcePath = "/mcp",
    )

    private fun host(oauth: RemoteOAuth?, token: String? = "t") = RemoteHost(
        tasks = tasks(),
        token = { token },
        port = 0,
        allowAllInterfaces = false,
        serverVersion = "test",
        endpoints = RemoteEndpoints(tasks = tasks(), serverVersion = "test", protocol = null),
        oauth = oauth,
    )

    // ---- Relay gate: paths and methods ----

    @Test fun relayAcceptsOAuthDiscoveryAndFlowPaths() {
        // IMP-149: every OAuth path the improvement names transits the relay.
        assertTrue(RelayClient.relayPathForTest("/.well-known/oauth-authorization-server"))
        assertTrue(RelayClient.relayPathForTest("/.well-known/oauth-protected-resource"))
        assertTrue(RelayClient.relayPathForTest("/.well-known/oauth-protected-resource/mcp"))
        assertTrue(RelayClient.relayPathForTest("/oauth/register"))
        assertTrue(RelayClient.relayPathForTest("/oauth/authorize"))
        assertTrue(RelayClient.relayPathForTest("/oauth/token"))
        // Existing relay surface stays allowed.
        assertTrue(RelayClient.relayPathForTest("/mcp"))
        assertTrue(RelayClient.relayPathForTest("/api/v1"))
        assertTrue(RelayClient.relayPathForTest("/api/v1/tasks"))
        assertTrue(RelayClient.relayPathForTest("/history/conversations"))
        // Everything else stays closed (the 1008 stays for genuinely bad frames).
        assertFalse(RelayClient.relayPathForTest("/admin"))
        assertFalse(RelayClient.relayPathForTest("/"))
        assertFalse(RelayClient.relayPathForTest("/oauthx/token"))
        assertFalse(RelayClient.relayPathForTest("/api/v2/tasks"))
    }

    @Test fun relayGateRejectsBadMethodButAcceptsPut() {
        // IMP-149: PUT joins GET/POST/DELETE in the relay method set.
        assertTrue(RelayClient.methodForTest("GET"))
        assertTrue(RelayClient.methodForTest("POST"))
        assertTrue(RelayClient.methodForTest("PUT"))
        assertTrue(RelayClient.methodForTest("DELETE"))
        assertFalse(RelayClient.methodForTest("PATCH"))
        assertFalse(RelayClient.methodForTest("OPTIONS"))
        assertFalse(RelayClient.methodForTest("HEAD"))
    }

    @Test fun relayRequestHeadersCarryFormAndUserAgentButNotHost() {
        // IMP-149: the authorize/token form posts (content-type) and the
        // user-agent the connection identity is keyed on must survive the relay.
        assertTrue(RelayClient.validHeadersForTest(mapOf("content-type" to "application/x-www-form-urlencoded")))
        assertTrue(RelayClient.validHeadersForTest(mapOf("user-agent" to "Claude/1.0")))
        assertTrue(RelayClient.validHeadersForTest(mapOf("authorization" to "Bearer x")))
        assertTrue(RelayClient.validHeadersForTest(mapOf("origin" to "https://claude.ai")))
        // Arbitrary headers still rejected, and CRLF injection still rejected.
        assertFalse(RelayClient.validHeadersForTest(mapOf("x-evil" to "1")))
        // IMP-186 (verify): Host must transit the relay or the browser
        // same-origin check (Origin host == Host) 403s every console fetch.
        assertTrue(RelayClient.validHeadersForTest(mapOf("host" to "phone.local")))
        assertFalse(RelayClient.validHeadersForTest(mapOf("content-type" to "text/plain\r\nInjected: 1")))
        // A headerless request (plain discovery GET) carries none and passes.
        assertTrue(RelayClient.validHeadersForTest(emptyMap()))
    }

    @Test fun relayResponseHeadersCarryLocationForConsentRedirect() {
        // IMP-149: the 302 consent redirect must survive the relay frame.
        assertTrue(RelayClient.responseHeadersForTest().contains("location"))
        assertTrue(RelayClient.responseHeadersForTest().contains("www-authenticate"))
        assertTrue(RelayClient.responseHeadersForTest().contains("content-type"))
        assertFalse(RelayClient.responseHeadersForTest().contains("set-cookie"))
    }

    // ---- Host dispatch: oauth served before the token gate ----

    @Test fun oauthDiscoveryServedWithoutBearerWhenHostHasOAuth() {
        val o = oauth()
        val h = host(o)
        val resp = h.handle(req(path = "/.well-known/oauth-authorization-server"))
        assertEquals(200, resp.status)
        val body = resp.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("https://relay.example/oauth/authorize"))
        assertTrue(body.contains("https://relay.example/oauth/token"))
        assertTrue(body.contains("https://relay.example/oauth/register"))
        val resource = h.handle(req(path = "/.well-known/oauth-protected-resource/mcp"))
        assertEquals(200, resource.status)
        assertTrue(resource.body.toString(Charsets.UTF_8).contains("https://relay.example/mcp"))
    }

    @Test fun oauthPathsNotServedWhenHostHasNoOAuth() {
        val h = host(null)
        // No oauth door: discovery is not a token route either, so it 401s (no bearer) ...
        assertEquals(401, h.handle(req(path = "/.well-known/oauth-authorization-server")).status)
        // ... and even with the shared bearer it falls through to endpoints: 404, never 200.
        assertEquals(404, h.handle(req(path = "/.well-known/oauth-authorization-server",
            headers = mapOf("authorization" to "Bearer t"))).status)
    }

    @Test fun tokenGateStillAppliesToDataPathsOnOAuthHost() {
        val o = oauth()
        val h = host(o)
        // No bearer: 401 with the OAuth hint, not a silent pass.
        val denied = h.handle(req(path = "/api/v1", remote = any))
        assertEquals(401, denied.status)
        assertTrue(denied.headers.values.any { "oauth" in it.lowercase() || "resource_metadata" in it })
        // Shared bearer still works, exactly once through the same door.
        assertEquals(200, h.handle(req(path = "/api/v1", headers = mapOf("authorization" to "Bearer t"), remote = any)).status)
    }

    // ---- Double-auth: an OAuth token is accepted once, by the same door ----

    private fun registerAndApprove(o: RemoteOAuth): String {
        // Dynamic registration: POST /oauth/register (form/JSON body, no bearer).
        val regBody = """{"redirect_uris":["https://claude.ai/callback"],"client_name":"Claude"}"""
        val reg = o.handle(req("POST", "/oauth/register",
            mapOf("content-type" to "application/json"), regBody))
        assertEquals(201, reg?.status)
        val clientId = Regex(""""client_id"\s*:\s*"([^"]+)"""").find(reg!!.body.toString(Charsets.UTF_8))!!.groupValues[1]

        // PKCE: verifier -> S256 challenge, then the consent form with the phone code.
        val verifier = "test-verifier-0123456789-abcdefghijklmnopqrstuv"
        val challenge = RemoteOAuth.s256(verifier)
        val authorizeQuery = "client_id=$clientId&redirect_uri=https%3A%2F%2Fclaude.ai%2Fcallback" +
            "&response_type=code&code_challenge=$challenge&code_challenge_method=S256&state=xyz"
        val code = o.code.value
        val form = "client_id=$clientId&redirect_uri=https%3A%2F%2Fclaude.ai%2Fcallback&response_type=code" +
            "&code_challenge=$challenge&code_challenge_method=S256&state=xyz&action=allow&code=$code"
        val granted = o.handle(req("POST", "/oauth/authorize",
            mapOf("content-type" to "application/x-www-form-urlencoded"), form))
        assertEquals(302, granted?.status)
        val location = granted!!.headers.entries.first { it.key.equals("Location", true) }.value
        val authCode = Regex("""[?&]code=([^&]+)""").find(location)!!.groupValues[1]

        // Token exchange: form-encoded, PKCE verifier proves possession.
        val tokenForm = "grant_type=authorization_code&code=${java.net.URLEncoder.encode(authCode, "UTF-8")}" +
            "&redirect_uri=https%3A%2F%2Fclaude.ai%2Fcallback&client_id=$clientId&code_verifier=$verifier"
        val tokens = o.handle(req("POST", "/oauth/token",
            mapOf("content-type" to "application/x-www-form-urlencoded"), tokenForm))
        assertEquals(200, tokens?.status)
        return Regex(""""access_token"\s*:\s*"([^"]+)"""").find(tokens!!.body.toString(Charsets.UTF_8))!!.groupValues[1]
    }

    @Test fun oauthTokenAcceptedAtHostDoorWithoutSecond401() {
        val o = oauth()
        val access = registerAndApprove(o)

        val hostWith = host(o)
        // The discovery document names the authorize/token endpoints the web AI will call.
        val meta = hostWith.handle(req(path = "/.well-known/oauth-authorization-server"))
        assertTrue(meta.body.toString(Charsets.UTF_8).contains("/oauth/token"))

        // Bearer = the OAuth access token, through the relay-shaped source a gateway
        // would present: accepted at this door (no double-auth 401), wrong token 401s.
        val ok = hostWith.handle(req(path = "/api/v1",
            headers = mapOf("authorization" to "Bearer $access", "user-agent" to "Claude/1.0"),
            remote = any))
        assertEquals(200, ok.status)
        val bad = hostWith.handle(req(path = "/api/v1",
            headers = mapOf("authorization" to "Bearer wrong-token"), remote = any))
        assertEquals(401, bad.status)

        // A host built WITHOUT oauth still 401s the same token: the double-auth the
        // improvement removes was exactly this oauth-less second door.
        val hostWithout = host(null)
        val denied = hostWithout.handle(req(path = "/api/v1",
            headers = mapOf("authorization" to "Bearer $access"), remote = any))
        assertEquals(401, denied.status)
    }

    @Test fun relayFrameForDiscoveryReachesHostHandler() {
        // The relay gate and the host agree: a discovery frame the gate admits is
        // answered 200 by a host with oauth, in the shape replied over the socket.
        val o = oauth()
        val h = host(o)
        assertTrue(RelayClient.relayPathForTest("/.well-known/oauth-authorization-server"))
        assertTrue(RelayClient.validHeadersForTest(mapOf("user-agent" to "Claude/1.0", "accept" to "application/json")))
        val resp = h.handle(req(path = "/.well-known/oauth-authorization-server",
            headers = mapOf("user-agent" to "Claude/1.0", "accept" to "application/json"), remote = any))
        assertEquals(200, resp.status)
        // Response header filter keeps what the gateway needs to carry it back.
        assertTrue(RelayClient.responseHeadersForTest().contains("content-type"))
    }

    @Test fun relayClientConstructionKeepsHandleSeam() {
        // Construction only: the socket loop itself needs a live gateway, out of unit scope.
        val client = RelayClient(CoroutineScope(Job()), handle = { HttpResponse.json(200, "{}") })
        assertEquals(RelayState.Off, client.state.value)
        client.stop()
    }
}
