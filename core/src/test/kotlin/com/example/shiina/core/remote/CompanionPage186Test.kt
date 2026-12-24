package com.example.shiina.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.InetAddress

class CompanionPage186Test {
    // IMP-186: console page, its same-origin browser admission, and the
    // history sync routes (canonical API root + top-level alias) behind
    // the same token front door.
    private fun req(path: String, method: String = "GET", origin: String? = null, host: String? = null, query: String = ""): HttpRequest {
        val headers = mutableMapOf("authorization" to "Bearer t")
        origin?.let { headers["origin"] = it }
        host?.let { headers["host"] = it }
        return HttpRequest(
            method = method,
            path = path,
            headers = headers,
            body = ByteArray(0),
            remote = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
            query = query,
        )
    }

    private fun history(enabled: Boolean = true) = object : RemoteHistory {
        override val enabled: Boolean = enabled
        override fun conversations(offset: Int, limit: Int) = buildJsonObject {
            putJsonArray("conversations") { add(buildJsonObject { put("id", "c1") }) }
            put("next_offset", JsonNull)
        }
        override fun turns(conversation: String, offset: Int, limit: Int): JsonObject? =
            if (conversation == "c1") buildJsonObject { put("conversation", conversation); put("total", 1) } else null
        override fun run(conversation: String, runId: String, offset: Int, limit: Int): JsonObject? = null
        override fun body(conversation: String, runId: String, spanId: String, offset: Int, limit: Int): JsonObject? = null
    }

    private fun endpoints(history: RemoteHistory? = null) = RemoteEndpoints(
        tasks = object : RemoteTasks {
            override fun start(goal: String, conversation: String?, requestId: String?, attachments: List<String>) =
                StartOutcome.Refused("test")
            override fun get(id: String): RemoteTask? = null
            override fun list(limit: Int) = emptyList<RemoteTask>()
            override fun answer(id: String, text: String) = false
            override fun steer(id: String, text: String): String? = null
            override fun cancel(id: String) = false
        },
        serverVersion = "test",
        companion = object : RemoteCompanion {
            override fun conversations(limit: Int): List<RemoteConversation> = emptyList()
            override fun conversation(id: String, from: Int, limit: Int): RemoteConversationPage? = null
            override fun running(): List<RemoteRunning> = emptyList()
        },
        history = history,
        protocol = null,
    )

    @Test fun consolePageServedAtCompanionPath() {
        val resp = endpoints().handle(req("/companion"))
        assertEquals(200, resp.status)
        assertTrue(resp.headers["Content-Type"]?.contains("text/html") == true)
        val body = resp.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("Shiina companion"))
        assertTrue(body.contains("Shiina companion"))
    }

    @Test fun consolePagePathRejectsNonGet() {
        assertEquals(405, endpoints().handle(req("/companion", "POST")).status)
        assertEquals(404, endpoints().handle(req("/nope")).status)
    }

    @Test fun pagePaths() {
        assertTrue(CompanionPage.owns("/companion"))
        assertTrue(CompanionPage.owns("/companion/"))
        assertTrue(!CompanionPage.owns("/companionx"))
    }

    @Test fun pageIsAuthSafeAndSyncCapable() {
        val body = CompanionPage.html()
        // Token stays in page memory only: typed field, never saved, never in a URL.
        assertTrue(body.contains("type=\"password\""))
        assertTrue(!body.contains("localStorage"))
        assertTrue(!body.contains("sessionStorage"))
        assertTrue(!body.contains("document.cookie"))
        // Rendered via textContent, never innerHTML on server text.
        assertTrue(!body.contains("innerHTML"))
        // History sync + running + file download are wired to the real routes.
        assertTrue(body.contains("/running"))
        assertTrue(body.contains("/conversations"))
        assertTrue(body.contains("/history/conversations"))
        assertTrue(body.contains("/tasks/"))
        assertTrue(body.contains("/files/"))
        assertTrue(body.contains("Authorization"))
    }

    @Test fun historyAliasServesListAndTurns() {
        val ep = endpoints(history())
        assertEquals(200, ep.handle(req("/history")).status)
        assertEquals(200, ep.handle(req("/history/conversations")).status)
        assertEquals(200, ep.handle(req("/history/conversations/c1")).status)
        assertEquals(404, ep.handle(req("/history/conversations/nope")).status)
        assertEquals(200, ep.handle(req("/api/v1/history/conversations")).status)
        assertEquals(404, ep.handle(req("/api/v1/history/conversations/nope")).status)
    }

    @Test fun historyHonorsPhoneSwitchOnBothRoots() {
        val off = endpoints(history(enabled = false))
        assertEquals(403, off.handle(req("/history/conversations")).status)
        assertEquals(403, off.handle(req("/api/v1/history/conversations")).status)
    }

    @Test fun browserOriginGate() {
        val access = RemoteAccess(token = { "t" })
        val loop = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        fun check(path: String, method: String = "GET", origin: String? = null, host: String? = null) =
            access.check(HttpRequest(method, path, buildMap {
                put("authorization", "Bearer t")
                origin?.let { put("origin", it) }
                host?.let { put("host", it) }
            }, ByteArray(0), loop))
        // No Origin (CLI/curl): unchanged.
        assertTrue(check("/companion") is RemoteAccess.Verdict.Pass)
        // Same-origin console page + its API calls: admitted (token still required, checked below).
        assertTrue(check("/companion", origin = "http://phone.local:8765", host = "phone.local:8765") is RemoteAccess.Verdict.Pass)
        assertTrue(check("/api/v1/conversations", origin = "http://phone.local:8765", host = "phone.local:8765") is RemoteAccess.Verdict.Pass)
        assertTrue(check("/history/conversations", origin = "http://phone.local:8765", host = "phone.local:8765") is RemoteAccess.Verdict.Pass)
        // Foreign origin (DNS rebinding / malicious page): 403 even with the right token.
        assertTrue(check("/companion", origin = "https://evil.example", host = "phone.local:8765") is RemoteAccess.Verdict.Reject)
        assertTrue(check("/api/v1/tasks", origin = "https://evil.example", host = "phone.local:8765") is RemoteAccess.Verdict.Reject)
        assertTrue(check("/api/v1/history/conversations", origin = "https://evil.example", host = "phone.local:8765") is RemoteAccess.Verdict.Reject)
        // Page path with a non-GET browser method: still 403 here (405 comes later, after auth).
        assertTrue(check("/companion", method = "POST", origin = "http://phone.local:8765", host = "phone.local:8765") is RemoteAccess.Verdict.Reject)
        // No Origin host mismatch on API calls stays rejected (no Host, no browser admission).
        assertTrue(check("/api/v1/conversations", origin = "http://phone.local:8765") is RemoteAccess.Verdict.Reject)
    }

    @Test fun pageLoadNeedsNoTokenButDataDoes() {
        // IMP-186: a browser navigation to the static page carries no
        // bearer token and no Origin, so the page load itself is admitted
        // (it holds no phone data); every data route still 401s without one.
        val access = RemoteAccess(token = { "t" })
        val loop = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        fun raw(path: String, headers: Map<String, String> = emptyMap()) =
            access.check(HttpRequest("GET", path, headers, ByteArray(0), loop))
        assertTrue(raw("/companion") is RemoteAccess.Verdict.Pass)
        assertTrue(raw("/companion/") is RemoteAccess.Verdict.Pass)
        assertEquals(401, (raw("/api/v1/conversations") as RemoteAccess.Verdict.Reject).status)
        assertEquals(401, (raw("/history/conversations") as RemoteAccess.Verdict.Reject).status)
        assertEquals(401, (raw("/api/v1/history/conversations") as RemoteAccess.Verdict.Reject).status)
        // A fetch/XHR-shaped page request (Origin present) is not a navigation: still token-gated.
        assertEquals(401, (raw("/companion", mapOf("origin" to "http://phone.local:8765", "host" to "phone.local:8765")) as RemoteAccess.Verdict.Reject).status)
    }
}
