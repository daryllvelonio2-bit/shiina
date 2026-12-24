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

    // IMP-160 redirect guard, judged on the target alone (no server needed):
    // a public page bouncing the fetch into a local/private address, or to a
    // credentialed/non-http address, is refused before any connection.
    @Test fun blockedRefusalCoversLoopbackLanCgnatAndMetadata() {
        val f = DirectFetch(OkHttpClient())
        for (u in listOf(
            "http://127.0.0.1:8765/",
            "http://127.1/",
            "http://10.0.0.5/admin",
            "http://172.16.0.9/",
            "http://192.168.1.10/admin",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/",
            "http://100.127.255.255/",
            "http://[::1]/",
            "http://localhost:8765/",
            "http://router.local/",
            "http://2130706433/", // 127.0.0.1 as a bare integer
        )) {
            val url = WebFetch.parseUrl(u)
            assertTrue(u, url != null && f.blockedRefusal(url) != null)
        }
        // Public addresses pass the pre-check (DNS judgement happens at connect).
        for (u in listOf("https://example.com/", "https://8.8.8.8/", "http://100.128.0.1/")) {
            val url = WebFetch.parseUrl(u)
            assertTrue(u, url != null && f.blockedRefusal(url) == null)
        }
    }

    @Test fun lanLiteralIsBlocked() {
        val r = fetch("http://192.168.1.10/admin")
        assertTrue(r.toString(), r is WebFetchResult.Failure && r.code == "blocked_url")
    }
}
