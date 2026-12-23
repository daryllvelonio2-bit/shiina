package com.example.shiina.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class CompanionPage186Test {
    private fun req(path: String, method: String = "GET") = HttpRequest(
        method = method,
        path = path,
        headers = mapOf("authorization" to "Bearer t"),
        body = ByteArray(0),
        remote = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
    )

    private fun endpoints() = RemoteEndpoints(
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
        protocol = null,
    )

    @Test fun consolePageServedAtCompanionPath() {
        val resp = endpoints().handle(req("/companion"))
        assertEquals(200, resp.status)
        assertTrue(resp.headers["Content-Type"]?.contains("text/html") == true)
        val body = resp.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("Shiina companion"))
        assertTrue(body.contains("/api/v1/conversations"))
        assertTrue(body.contains("/api/v1" + "/running") || body.contains("'/running'"))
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
}
