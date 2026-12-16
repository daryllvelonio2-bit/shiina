package com.example.shiina.core.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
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
    /** The primitive: a block that has shown nothing at all for the whole window is cut off, one that keeps ticking is waited for. */
    @Test fun aBlockThatNeverTicksIsCutOff() = runTest {
        val ticks = AtomicLong()
        val started = currentTime
        assertNull(untilAnswered(150_000L, { ticks.get() }) { CompletableDeferred<String>().await() })
        assertEquals(150_000L, currentTime - started)
    }

    @Test fun aBlockThatKeepsTickingIsWaitedFor() = runTest {
        val ticks = AtomicLong()
        val reply = untilAnswered(150_000L, { ticks.get() }) {
            repeat(10) {
                delay(100_000L)
                ticks.incrementAndGet()
            }
            "ok"
        }
        assertEquals("ok", reply)
        assertEquals(1_000_000L, currentTime)
    }

    /**
     * A reply arriving slower than the ceiling (twice a 1 s read timeout) but with bytes every 400 ms: it must run to the end.
     * The counter is therefore fed by the body reads themselves -- a ceiling reading a counter nobody ticks would cut this call at 2 s.
     */
    @Test fun aTricklingReplyIsNotCutByTheCeiling() = runBlocking {
        MockWebServer().use { server ->
            val answer = "good".repeat(30)
            val body = buildJsonObject {
                putJsonArray("choices") { add(buildJsonObject { put("finish_reason", "stop"); putJsonObject("message") { put("content", answer) } }) }
            }.toString()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body).throttleBody(24, 400, TimeUnit.MILLISECONDS))
            server.start()
            val http = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()
            val model = OpenAiCompatModel(server.url("/v1").toString().trimEnd('/'), "k", "m",
                Capabilities(true, false, 32000, false), http)
            val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
            val started = System.nanoTime()
            val reply = model.complete("s", user, emptyList())
            assertTrue("body should outlast the ceiling", System.nanoTime() - started > 2_000_000_000L)
            assertEquals(answer, (reply.parts.single() as Part.Text).text)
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