package com.example.shiina.core.remote

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * IMP-034: MiniHttpServer threading bounds.
 * - serve() must not starve ConnectionWatch.awaitGone() (dedicated watch pool).
 * - Threads named remote-worker-*/remote-watch-* stay bounded under load.
 * - Restart on the same instance works (pools are recreated per start).
 */
class MiniHttpServer034Test {

    private fun freePortServer(handler: (HttpRequest) -> HttpResponse, maxConnections: Int = 4): MiniHttpServer {
        val s = MiniHttpServer(
            InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
            handler,
            maxConnections = maxConnections,
        )
        s.start()
        return s
    }

    private fun get(port: Int, path: String = "/x"): Pair<Int, String> {
        Socket().use { sock ->
            sock.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5_000)
            sock.soTimeout = 10_000
            sock.getOutputStream().write(
                "GET $path HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1),
            )
            sock.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
            val statusLine = reader.readLine() ?: throw AssertionError("no response")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
            val body = StringBuilder()
            reader.forEachLine { body.append(it).append('\n') }
            return code to body.toString()
        }
    }

    @Test
    fun servesRequestsAndRestartOnSameInstanceWorks() {
        val server = freePortServer({ req -> HttpResponse.json(200, "{\"path\":\"${req.path}\"}") })
        try {
            val (code, body) = get(server.port, "/hello")
            assertEquals(200, code)
            assertTrue(body.contains("/hello"))
        } finally {
            server.stop()
        }
        // Same instance restarted: pools must be recreated, not the shut-down ones.
        server.start()
        try {
            val (code, _) = get(server.port, "/again")
            assertEquals(200, code)
        } finally {
            server.stop()
        }
    }

    @Test
    fun watchFiresWhenClientClosesEvenWithAllServeThreadsBusy() = runBlocking {
        val entered = CountDownLatch(1)
        val server = freePortServer({ req ->
            if (req.path == "/hold") {
                entered.countDown()
                // Block the handler until the watcher reports the client gone
                // (or a generous deadline), exactly like McpDeskTools.held().
                val w = req.watch
                if (w != null) {
                    runBlocking {
                        withTimeoutOrNull(8_000) { w.awaitGone() }
                    }
                }
                HttpResponse.json(200, "{\"done\":true}")
            } else {
                HttpResponse.json(200, "{\"ok\":true}")
            }
        }, maxConnections = 2)
        try {
            val client = Socket()
            client.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5_000)
            client.soTimeout = 10_000
            client.getOutputStream().write(
                "GET /hold HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1),
            )
            client.getOutputStream().flush()
            assertTrue("handler never entered", entered.await(5, TimeUnit.SECONDS))
            // Give the watch a moment to start ticking, then close: the handler
            // (parked in awaitGone) must be released by the watch pool thread,
            // even though both serve threads would be busy if it shared them.
            Thread.sleep(300)
            client.close()
            // The response may never reach the closed socket; completion is
            // proven by a fresh request still being served promptly.
            val deadline = System.currentTimeMillis() + 8_000
            var served = false
            while (System.currentTimeMillis() < deadline && !served) {
                served = runCatching { get(server.port, "/ping").first == 200 }.getOrDefault(false)
                if (!served) Thread.sleep(100)
            }
            assertTrue("server did not serve a fresh request after watched client closed", served)
        } finally {
            server.stop()
        }
        Unit
    }

    @Test
    fun rapidRequestsStayBounded() {
        val hits = AtomicInteger(0)
        val server = freePortServer({ hits.incrementAndGet(); HttpResponse.json(200, "{}") }, maxConnections = 4)
        try {
            repeat(50) { i ->
                val (code, _) = get(server.port, "/r$i")
                assertEquals(200, code)
            }
            assertEquals(50, hits.get())
            // Thread names created by MiniHttpServer must stay within the two
            // fixed pools (+ accept loop); thread-per-connection would show 50+.
            val remoteThreads = Thread.getAllStackTraces().keys.filter {
                it.name.startsWith("remote-worker-") || it.name.startsWith("remote-watch-") || it.name == "remote-accept"
            }
            assertTrue(
                "unbounded remote threads: ${remoteThreads.map { it.name }}",
                remoteThreads.size <= 4 + MiniHttpServer.WATCH_THREADS + 1,
            )
        } finally {
            server.stop()
        }
    }

    @Test
    fun excessConnectionsAreRefusedNotUnbounded() {
        val release = CountDownLatch(1)
        val server = freePortServer({ req ->
            if (req.path == "/block") {
                release.await(10, TimeUnit.SECONDS)
                HttpResponse.json(200, "{}")
            } else {
                HttpResponse.json(200, "{\"ok\":true}")
            }
        }, maxConnections = 2)
        val holders = mutableListOf<Socket>()
        try {
            repeat(2) {
                val s = Socket()
                s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5_000)
                s.soTimeout = 10_000
                s.getOutputStream().write(
                    "GET /block HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1),
                )
                s.getOutputStream().flush()
                holders += s
            }
            Thread.sleep(400)
            // Third connection over the cap: refused with 503 (or closed), never a new thread storm.
            val third = Socket()
            third.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5_000)
            third.soTimeout = 5_000
            third.getOutputStream().write(
                "GET /block HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1),
            )
            third.getOutputStream().flush()
            val line = BufferedReader(InputStreamReader(third.getInputStream(), Charsets.ISO_8859_1)).readLine()
            assertTrue("expected 503 for over-cap connection, got: $line", line?.contains("503") == true)
            third.close()
        } finally {
            release.countDown()
            holders.forEach { runCatching { it.close() } }
            server.stop()
        }
    }
}
