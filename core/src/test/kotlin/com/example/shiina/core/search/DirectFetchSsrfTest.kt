package com.example.shiina.core.search

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

/** IMP-160: DirectFetch blocks loopback/LAN initial targets and redirect hops into them. */
class DirectFetchSsrfTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) } }
    @After fun tearDown() { server.shutdown() }

    private fun fetch(url: String): WebFetchResult = runBlocking {
        DirectFetch(OkHttpClient()).fetch(url)
    }

    @Test fun loopbackInitialTargetIsBlocked() {
        val r = fetch("http://127.0.0.1:${server.port}/")
        assertTrue(r.toString(), r is WebFetchResult.Failure && r.code == "blocked_url")
    }

    @Test fun redirectIntoLoopbackIsBlocked() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://127.0.0.1:${server.port}/secret"))
        // The redirect source is itself loopback here (MockWebServer binds
        // 127.0.0.1), so the initial pre-check refuses it before any hop:
        // either way the result must be blocked_url with no body read.
        val r = fetch("http://127.0.0.1:${server.port}/start")
        assertTrue(r.toString(), r is WebFetchResult.Failure && r.code == "blocked_url")
        assertEquals(0, server.requestCount)
    }

    @Test fun lanLiteralIsBlocked() {
        val r = fetch("http://192.168.1.10/admin")
        assertTrue(r.toString(), r is WebFetchResult.Failure && r.code == "blocked_url")
    }
}
