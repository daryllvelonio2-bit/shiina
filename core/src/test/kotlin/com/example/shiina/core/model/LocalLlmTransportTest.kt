package com.example.shiina.core.model

import java.net.ConnectException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * IMP-189: the offline local LLM transport against a loopback MockWebServer.
 * Covers true streaming (SSE + Ollama NDJSON delivered chunk-by-chunk),
 * one-shot fallbacks, health/model listing, and that every chat failure is
 * a [ModelError] (so retry/failover engage) rather than a bare exception.
 */
class LocalLlmTransportTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun transport(
        baseUrl: String = server.url("/v1").toString(),
        client: OkHttpClient = OkHttpClient(),
    ) = LocalLlmTransport(client, baseUrl)

    private fun user(text: String) = listOf(Message(Role.User, listOf(Part.Text(text)), Author.User))

    private fun sse(vararg chunks: String): MockResponse {
        val body = chunks.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"
        return MockResponse()
            .setHeader("Content-Type", "text/event-stream")
            .setBody(body)
    }

    private fun delta(text: String) = """{"choices":[{"delta":{"content":"$text"}}]}"""

    @Test fun compatStreamDeliversChunksIncrementally() = runTest {
        server.enqueue(sse(delta("Hel"), delta("lo")))
        val seen = mutableListOf<String>()
        val text = transport().completeChat("sys", user("hi"), "llama3.1") { seen += it }
        assertEquals("Hello", text)
        assertEquals(listOf("Hel", "Hello"), seen)
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertTrue(req.body.readUtf8().contains("\"stream\":true"))
    }

    @Test fun compatOneShotJsonAccepted() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"one shot"}}]}"""),
        )
        val text = transport().completeChat("sys", user("hi"), "llama3.1")
        assertEquals("one shot", text)
    }

    @Test fun compatBufferedSseAccepted() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("data: ${delta("buf")}\n\ndata: ${delta("fered")}\n\ndata: [DONE]\n\n"),
        )
        val text = transport().completeChat("sys", user("hi"), "llama3.1")
        assertEquals("buffered", text)
    }

    @Test fun ollamaNativeNdjsonStreams() = runTest {
        // Native Ollama branch: selected only when the base URL names the
        // default loopback host, so bind the mock server there for this one
        // test. Real NDJSON lines (no SSE data: prefix) must arrive
        // chunk-by-chunk and the request must hit /api/chat.
        val nativeServer = MockWebServer()
        try {
            nativeServer.start(java.net.InetAddress.getLoopbackAddress(), 11434)
        } catch (e: Exception) {
            nativeServer.shutdown()
            fail("loopback port 11434 unavailable for the native NDJSON test: $e")
        }
        try {
            nativeServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/x-ndjson")
                    .setBody(
                        "{\"message\":{\"content\":\"Hel\"},\"done\":false}\n" +
                            "{\"message\":{\"content\":\"lo\"},\"done\":false}\n" +
                            "{\"message\":{\"content\":\"\"},\"done\":true}\n",
                    ),
            )
            val native = LocalLlmTransport(OkHttpClient(), "http://127.0.0.1:11434/v1")
            assertTrue(native.prefersOllamaNative)
            val seen = mutableListOf<String>()
            val text = native.completeChat("sys", user("hi"), "llama3.1") { seen += it }
            assertEquals("Hello", text)
            assertEquals(listOf("Hel", "Hello"), seen)
            val req = nativeServer.takeRequest()
            assertEquals("/api/chat", req.path)
            assertTrue(req.body.readUtf8().contains("\"stream\":true"))
        } finally {
            nativeServer.shutdown()
        }
    }

    @Test fun ollamaNativeTruncatedStreamIsStreamCut() = runTest {
        // One NDJSON chunk then EOF with no done:true frame: truncated.
        val nativeServer = MockWebServer()
        try {
            nativeServer.start(java.net.InetAddress.getLoopbackAddress(), 11434)
        } catch (e: Exception) {
            nativeServer.shutdown()
            fail("loopback port 11434 unavailable for the native truncated test: $e")
        }
        try {
            nativeServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/x-ndjson")
                    .setBody("{\"message\":{\"content\":\"partial\"},\"done\":false}\n"),
            )
            val native = LocalLlmTransport(OkHttpClient(), "http://127.0.0.1:11434/v1")
            try {
                native.completeChat("sys", user("hi"), "llama3.1")
                fail("truncated native stream must throw ModelError.StreamCut")
            } catch (e: ModelError.StreamCut) {
                // expected
            }
        } finally {
            nativeServer.shutdown()
        }
    }

    @Test fun ollamaNativeOneShotJsonAccepted() = runTest {
        val nativeServer = MockWebServer()
        try {
            nativeServer.start(java.net.InetAddress.getLoopbackAddress(), 11434)
        } catch (e: Exception) {
            nativeServer.shutdown()
            fail("loopback port 11434 unavailable for the native one-shot test: $e")
        }
        try {
            nativeServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"message\":{\"content\":\"one shot\"},\"done\":true}"),
            )
            val native = LocalLlmTransport(OkHttpClient(), "http://127.0.0.1:11434/v1")
            assertEquals("one shot", native.completeChat("sys", user("hi"), "llama3.1"))
        } finally {
            nativeServer.shutdown()
        }
    }

    @Test fun http404MapsToModelNotFound() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"message":"model 'nope' not found"}}"""),
        )
        try {
            transport().completeChat("sys", user("hi"), "nope")
            fail("404 must throw ModelError.ModelNotFound")
        } catch (e: ModelError.ModelNotFound) {
            assertEquals("nope", e.model)
        }
    }

    @Test fun http500MapsToServerError() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        try {
            transport().completeChat("sys", user("hi"), "llama3.1")
            fail("500 must throw ModelError.Server")
        } catch (e: ModelError.Server) {
            assertEquals(500, e.status)
        }
    }

    @Test fun unreachableMapsToNetworkError() = runTest {
        val dead = transport(baseUrl = "http://127.0.0.1:1/v1")
        try {
            dead.completeChat("sys", user("hi"), "llama3.1")
            fail("unreachable must throw ModelError.Network")
        } catch (e: ModelError.Network) {
            // refused subtype is expected on loopback; kind only matters
            // insofar as retry/failover treat Network as transient.
            assertTrue(e.kind == NetworkFailureKind.Refused || e.kind == NetworkFailureKind.Other)
        }
    }

    @Test fun emptyReplyIsBadResponse() = runTest {
        server.enqueue(sse(delta("")))
        try {
            transport().completeChat("sys", user("hi"), "llama3.1")
            fail("empty reply must throw ModelError.BadResponse")
        } catch (e: ModelError.BadResponse) {
            assertTrue(e.message.orEmpty().contains("no text"))
        }
    }

    @Test fun truncatedStreamIsStreamCut() = runTest {
        // One delta frame, then EOF with no [DONE].
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: ${delta("partial")}\n\n"),
        )
        try {
            transport().completeChat("sys", user("hi"), "llama3.1")
            fail("truncated stream must throw ModelError.StreamCut")
        } catch (e: ModelError.StreamCut) {
            // expected
        }
    }

    @Test fun blankModelIsBadResponseWithoutNetwork() = runTest {
        try {
            transport().completeChat("sys", user("hi"), "  ")
            fail("blank model must throw ModelError.BadResponse")
        } catch (e: ModelError.BadResponse) {
            assertTrue(e.message.orEmpty().contains("No local model"))
        }
    }

    @Test fun healthUpViaCompatModels() = runTest {
        server.enqueue(MockResponse().setBody("""{"object":"list","data":[{"id":"llama3.1"}]}"""))
        val h = transport(baseUrl = server.url("/").toString().trimEnd('/')).health()
        assertTrue(h is LocalLlmTransport.Health.Up)
    }

    @Test fun healthDownWhenNothingAnswers() = runTest {
        val dead = transport(baseUrl = "http://127.0.0.1:1/v1")
        val h = dead.health()
        assertTrue(h is LocalLlmTransport.Health.Down)
        assertTrue((h as LocalLlmTransport.Health.Down).detail.contains("No local LLM server answered"))
    }

    @Test fun listModelsReadsCompatListingDeduped() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"data":[{"id":"llama3.1"},{"id":"qwen2.5"},{"id":"llama3.1"}]}"""),
        )
        val models = transport(baseUrl = server.url("/").toString().trimEnd('/')).listModels()
        assertEquals(listOf("llama3.1", "qwen2.5"), models.map { it.id })
    }

    @Test fun listModelsEmptyWhenUnreachable() = runTest {
        val dead = transport(baseUrl = "http://127.0.0.1:1/v1")
        assertEquals(emptyList<String>(), dead.listModels().map { it.id })
    }

    @Test fun chunkParsersArePure() {
        val t = transport()
        assertEquals("Hel", t.ollamaChunkText("""{"message":{"content":"Hel"},"done":false}"""))
        assertEquals("", t.ollamaChunkText("not json"))
        assertEquals("lo", t.compatChunkText(delta("lo")))
        assertEquals("once", t.compatOneShotText("""{"choices":[{"message":{"content":"once"}}]}"""))
        assertEquals("", t.compatOneShotText("""{"choices":[]}"""))
    }

    @Test fun localChatModelStreamsAndMapsErrors() = runTest {
        server.enqueue(sse(delta("Hi"), delta(" there")))
        val model = LocalChatModel(
            transport = transport(),
            model = "llama3.1",
            capabilities = Capabilities(toolCalls = false, contextTokens = 128_000, reasoning = false, maxImages = 0),
        )
        val seen = mutableListOf<String>()
        val reply = model.completeStreaming("sys", user("hi"), emptyList()) { seen += it }
        assertEquals(listOf(Part.Text("Hi there")), reply.parts)
        assertEquals(listOf("Hi", "Hi there"), seen)
    }

    @Test fun chatClientHasGenerationPatienceAndProbeStaysShort() {
        val ok = OkHttpClient()
        val chat = LocalLlmTransport.chatClient(ok)
        val probe = LocalLlmTransport.probeClient(ok)
        assertEquals(120_000, chat.readTimeoutMillis)
        assertEquals(5_000, probe.readTimeoutMillis)
        assertTrue(LocalLlmTransport.isUnreachable(ModelError.Network(ConnectException("Connection refused"))))
    }
}
