package com.example.shiina.core.model

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * While waiting for upstream, the server periodically sends SSE comments or empty `data:` events as keep-alives: bytes keep arriving, so the socket read timeout never fires.
 * A stream with only keep-alives and no data must end as a network timeout after twice the read timeout; a healthy stream with keep-alives between data is unaffected.
 */
class HttpSupportStreamStallTest {
    private val servers = mutableListOf<KeepAliveSseServer>()

    @After fun tearDown() { servers.forEach(Closeable::close) }

    private fun server(script: KeepAliveSseServer.Sink.() -> Unit) = KeepAliveSseServer(script).also(servers::add)

    private fun http(readTimeoutMs: Long = READ_TIMEOUT_MS) =
        OkHttpClient.Builder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build()

    /** One protocol: the adapter, a complete reply (the first few pieces carry text, the rest reach the terminal state; each piece is its `data:` line) and the text read out at the end. */
    private class Protocol(
        val name: String,
        val build: (KeepAliveSseServer, OkHttpClient) -> StreamingChatModel,
        val head: List<List<String>>,
        val tail: List<List<String>>,
        val text: String,
    )

    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 32_000, reasoning = false)
    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))

    private val protocols = listOf(
        Protocol("Chat Completions", { s, http -> OpenAiCompatModel("${s.baseUrl}/v1", "k", "m", caps, http) },
            listOf(listOf("""{"choices":[{"delta":{"content":"complete"}}]}""")),
            listOf(
                listOf("""{"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":9,"completion_tokens":2}}"""),
                listOf("[DONE]"),
            ), "complete"),
        Protocol("Messages", { s, http -> AnthropicModel(s.baseUrl, "k", "m", caps, http) },
            listOf(
                listOf("""{"type":"message_start","message":{"usage":{"input_tokens":10,"output_tokens":0}}}"""),
                listOf("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"""),
                listOf("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"complete"}}"""),
            ),
            listOf(
                listOf("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}"""),
                listOf("""{"type":"message_stop"}"""),
            ), "complete"),
        Protocol("Responses", { s, http -> ResponsesModel(s.baseUrl, BearerToken.fixed("k"), "m", caps, http) },
            listOf(listOf("""{"type":"response.output_text.delta","delta":"complete"}""")),
            listOf(
                listOf("""{"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":12,"output_tokens":4,"input_tokens_details":{"cached_tokens":8}}}}"""),
            ), "complete"),
        Protocol("generateContent", { s, http -> GeminiModel(s.baseUrl, "k", "m", caps, http) },
            listOf(listOf("""{"candidates":[{"content":{"parts":[{"text":"Hel"}]}}],"usageMetadata":{"promptTokenCount":11,"candidatesTokenCount":1}}""")),
            listOf(
                listOf("""{"candidates":[{"content":{"parts":[{"text":"lo"}]},"finishReason":"STOP"}]}"""),
                listOf("""{"usageMetadata":{"promptTokenCount":11,"candidatesTokenCount":4}}"""),
            ), "Hello"),
    )

    private fun KeepAliveSseServer.Sink.events(list: List<List<String>>): Boolean =
        list.fold(true) { ok, lines -> ok && event(*lines.toTypedArray()) }

    /** The read loop throws on OkHttp's callback thread and coroutine resumption copies it again (stack recovery), with the original exception hanging on cause, so walk the chain to find it. */
    private fun isReadTimeout(error: Throwable?): Boolean =
        generateSequence(error) { it.cause }.any { it is SocketTimeoutException }

    private fun chain(error: Throwable?): String =
        generateSequence(error) { it.cause }.joinToString(" <- ") { "${it::class.java.name}: ${it.message}" }

    /** Start one server per protocol, all running at once. */
    private suspend fun each(
        script: (KeepAliveSseServer.Sink, Protocol) -> Unit,
        check: suspend (Protocol, KeepAliveSseServer, Long) -> Unit,
    ) {
        coroutineScope {
            protocols.map { p ->
                async {
                    val server = server { script(this, p) }
                    val began = System.nanoTime()
                    check(p, server, began)
                }
            }.awaitAll()
        }
    }

    /** Streams with only keep-alives (from the start, or after some output): end as a network timeout after twice the read timeout, closed by the client. [keepAlive] sends one keep-alive. */
    private suspend fun assertOnlyKeepAliveTimesOut(keepAlive: KeepAliveSseServer.Sink.() -> Boolean) {
        val stalls = listOf(
            "keep-alive only from the start" to { s: KeepAliveSseServer.Sink, _: Protocol -> while (keepAlive(s)) s.pause(50) },
            "only keep-alives after some output" to { s: KeepAliveSseServer.Sink, p: Protocol -> s.events(p.head); while (keepAlive(s)) s.pause(50) },
        )
        for ((scenario, script) in stalls) {
            each(script) { p, server, began ->
                val failure = try {
                    withTimeout(OUTER_TIMEOUT_MS) { p.build(server, http()).completeStreaming("s", user, emptyList()) {} }
                    null
                } catch (e: ModelError.Network) {
                    e
                }
                val label = "${p.name}·$scenario"
                assertNotNull("$label: a keep-alive-only stream must end as a network timeout", failure)
                assertTrue("$label: must be reported as a read timeout, actually ${chain(failure)}", isReadTimeout(failure))
                val elapsedMs = (System.nanoTime() - began) / 1_000_000
                assertTrue("$label: keep-alive lines must wait a full read timeout (total ${2 * READ_TIMEOUT_MS} ms), actually ${elapsedMs} ms", elapsedMs >= 2 * READ_TIMEOUT_MS)
                server.awaitClientClosed()
            }
        }
    }

    /** A stream with only keep-alive comments. */
    @Test fun keepAliveOnlyStreamTimesOutAtTwiceTheReadTimeout() = runBlocking {
        assertOnlyKeepAliveTimesOut { comment() }
    }

    /**
     * A stream with only empty `data:` events (the framing layer does not hand out such events): they carry no content and must not let the stall watchdog think data is still arriving,
     * otherwise a gateway keeps sending keep-alives while upstream is stuck and the reply hangs indefinitely.
     */
    @Test fun blankDataKeepAliveOnlyStreamTimesOutAtTwiceTheReadTimeout() = runBlocking {
        assertOnlyKeepAliveTimesOut { blankEvent() && blankEvent(spaced = true) }
    }

    /** Keep-alives between data, spaced within the read timeout: reads through as usual. */
    private suspend fun assertHealthyWithKeepAliveBetween(keepAlive: KeepAliveSseServer.Sink.() -> Unit) {
        each({ s, p ->
            (p.head + p.tail).forEach { lines ->
                if (!s.event(*lines.toTypedArray())) return@each
                repeat(4) { s.pause(150); s.keepAlive() }
            }
        }) { p, server, _ ->
            val reply = withTimeout(OUTER_TIMEOUT_MS) { p.build(server, http()).completeStreaming("s", user, emptyList()) {} }
            assertEquals(p.name, listOf(Part.Text(p.text)), reply.parts)
            assertEquals(p.name, StopReason.EndTurn, reply.stopReason)
            server.awaitClientClosed()
        }
    }

    /** Keep-alive comments between data: reads through as usual. */
    @Test fun commentsBetweenDataLinesDoNotTimeOutAHealthyStream() = runBlocking {
        assertHealthyWithKeepAliveBetween { comment() }
    }

    /** Empty `data:` events between data: reads through as usual; blank events are not handed out and do not trigger a stall. */
    @Test fun blankDataKeepAliveBetweenDataLinesDoesNotTimeOutAHealthyStream() = runBlocking {
        assertHealthyWithKeepAliveBetween { blankEvent() }
    }

    /** A client with a 0 read timeout (no timeout): keep-alives of any length impose no limit, as before. */
    @Test fun zeroReadTimeoutKeepsWaiting() = runBlocking {
        val p = protocols[0]
        val server = server {
            repeat(30) { comment(); pause(50) }
            events(p.head + p.tail)
        }
        val reply = withTimeout(OUTER_TIMEOUT_MS) {
            p.build(server, http(readTimeoutMs = 0)).completeStreaming("s", user, emptyList()) {}
        }
        assertEquals(listOf(Part.Text(p.text)), reply.parts)
        server.awaitClientClosed()
    }

    /** Control: a completely silent server still ends by socket read timeout; this path is unchanged. */
    @Test fun silentStreamStillTimesOutByTheSocketReadTimeout() = runBlocking {
        val p = protocols[0]
        val server = server { }
        val failure = try {
            withTimeout(OUTER_TIMEOUT_MS) { p.build(server, http()).completeStreaming("s", user, emptyList()) {} }
            null
        } catch (e: ModelError.Network) {
            e
        }
        assertNotNull("a silent stream must end as a network timeout", failure)
        assertTrue("must be reported as a read timeout, actually ${chain(failure)}", isReadTimeout(failure))
    }

    private companion object {
        const val READ_TIMEOUT_MS = 1_000L
        const val OUTER_TIMEOUT_MS = 10_000L
    }
}
