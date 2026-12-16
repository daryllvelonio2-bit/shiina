package com.example.shiina.core.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * A provider (or the path to it) can accept a request and then answer nothing at all. The socket read timeout is meant to end that, but it is one
 * socket read's deadline and does not survive every transport: observed live, an HTTP/2 connection reader parked in `Http2Reader.nextFrame` over a
 * dead mobile path raised nothing for many minutes and left the turn behind an endless "Thinking" bubble. The ceiling in [HttpSupport] ends such a
 * call as a network timeout -- retry and failover territory, an error the turn can show -- while a reply whose bytes keep arriving, however slowly,
 * is never cut.
 */
class HttpSilenceTest {
    /**
     * The primitive, in wall-clock time: the watchdog timer is real-time (Dispatchers.Default), so these run under runBlocking with
     * short windows -- a block that has shown nothing at all for the whole window is cut off, one that keeps ticking is waited for.
     */
    @Test fun aBlockThatNeverTicksIsCutOff() = runBlocking {
        val ticks = AtomicLong()
        val started = System.nanoTime()
        assertNull(untilAnswered(300L, { ticks.get() }) { CompletableDeferred<String>().await() })
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue("cut off after the window, took ${elapsedMs} ms", elapsedMs in 300..10_000)
    }

    @Test fun aBlockThatKeepsTickingIsWaitedFor() = runBlocking {
        val ticks = AtomicLong()
        val started = System.nanoTime()
        val reply = untilAnswered(250L, { ticks.get() }) {
            repeat(5) {
                delay(100L)
                ticks.incrementAndGet()
            }
            "ok"
        }
        assertEquals("ok", reply)
        assertTrue("waited past several windows while ticking", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 400)
    }

    /**
     * A reply arriving slower than the ceiling (twice a 1 s read timeout) but with flushed bytes every 300 ms: it must run to the
     * end. The counter is therefore fed by the body reads themselves -- a ceiling reading a counter nobody ticks would cut this
     * call at 2 s. A raw socket server, not MockWebServer's throttleBody: throttling there buffers instead of flushing per chunk,
     * so the client's 1 s read timeout fired between buffered flushes and the test could never pass as written.
     */
    @Test fun aTricklingReplyIsNotCutByTheCeiling() = runBlocking {
        val answer = "good".repeat(30)
        val body = buildJsonObject {
            putJsonArray("choices") { add(buildJsonObject { put("finish_reason", "stop"); putJsonObject("message") { put("content", answer) } }) }
        }.toString().toByteArray(Charsets.UTF_8)
        val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        try {
            Thread {
                runCatching {
                    listener.accept().use { conn ->
                        val input = conn.inputStream
                        fun readLine(): String {
                            val buf = java.io.ByteArrayOutputStream()
                            while (true) {
                                val c = input.read()
                                if (c == -1 || c == '\n'.code) break
                                buf.write(c)
                            }
                            return String(buf.toByteArray(), Charsets.ISO_8859_1).removeSuffix("\r")
                        }
                        readLine()
                        var contentLength = 0
                        while (true) {
                            val line = readLine()
                            if (line.isEmpty()) break
                            val header = line.split(':', limit = 2)
                            if (header.size == 2 && header[0].equals("Content-Length", ignoreCase = true)) {
                                contentLength = header[1].trim().toInt()
                            }
                        }
                        repeat(contentLength) { input.read() }
                        val out = conn.outputStream
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                        var offset = 0
                        while (offset < body.size) {
                            val n = minOf(20, body.size - offset)
                            out.write(body, offset, n)
                            out.flush()
                            offset += n
                            Thread.sleep(300)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val http = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()
            val base = "http://${listener.inetAddress.hostAddress}:${listener.localPort}/v1"
            val model = OpenAiCompatModel(base, "k", "m", Capabilities(true, false, 32000, false), http)
            val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
            val started = System.nanoTime()
            val reply = model.complete("s", user, emptyList())
            assertTrue("body should outlast the ceiling", System.nanoTime() - started > 2_000_000_000L)
            assertEquals(answer, (reply.parts.single() as Part.Text).text)
        } finally {
            listener.close()
        }
    }

    /** A server that never answers ends the call as a network timeout (the socket read timeout or the ceiling), never as a call that never ends. */
    @Test fun aServerThatNeverAnswersEndsAsANetworkTimeout() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val http = OkHttpClient.Builder().readTimeout(400, TimeUnit.MILLISECONDS).build()
            val model = OpenAiCompatModel(server.url("/v1").toString().trimEnd('/'), "k", "m",
                Capabilities(true, false, 32000, false), http)
            val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
            val started = System.nanoTime()
            val error = runCatching { model.complete("s", user, emptyList()) }.exceptionOrNull()
            assertTrue("expected a network timeout, got $error", error is ModelError.Network)
            assertTrue("ended within the read timeout", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 10_000)
        }
    }
}