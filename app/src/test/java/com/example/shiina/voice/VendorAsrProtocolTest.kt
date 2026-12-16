package com.example.shiina.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Pcm16
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream

/**
 * JVM tests for the pure halves of the P153 vendor STT stack in `voice/`:
 * the wire protocols ([DoubaoProtocol] gzip packet framing, [FunAsrProtocol],
 * [BailianProtocol]), the config routing in [VendorAsrRouting]
 * (kind / language / URL normalisation), and the session plumbing
 * ([LiveVendorStream] over a fake socket, [VendorAsrSession] over a fake
 * recorder + fake stream). No sockets, no microphone, no Android: the
 * network transports ([LiveAsrTransport], [DoubaoTransport],
 * [VendorMicRecorder]) stay harness-only, so a green run here proves the
 * protocol bytes and callback contract, not a live vendor round-trip.
 */
class VendorAsrProtocolTest {

    // ------------------------------------------------------------ Doubao v3

    @Test
    fun doubaoInitialAndAudioPacketsCarryV3HeaderBytes() {
        val initial = DoubaoProtocol.initial()
        assertEquals(0x11, initial[0].toInt() and 0xFF)
        assertEquals(0x10, initial[1].toInt() and 0xFF)
        assertEquals(0x11, initial[2].toInt() and 0xFF) // JSON serialization + gzip

        val pcm = ShortArray(4) { it.toShort() }
        assertEquals(0x20, DoubaoProtocol.audio(pcm, last = false)[1].toInt() and 0xFF)
        assertEquals(0x22, DoubaoProtocol.audio(pcm, last = true)[1].toInt() and 0xFF)
    }

    @Test
    fun doubaoResponseParsesGzippedFullResultPacket() {
        val payload = DoubaoProtocol.response(doubaoResultPacket("""{"result":{"text":"hello world"},"is_last_package":true}"""))
        assertEquals("hello world", payload.text)
        assertTrue(payload.last)
    }

    @Test
    fun doubaoErrorPacketSurfacesServiceCodeOnly() {
        val packet = ByteBuffer.allocate(14).order(ByteOrder.BIG_ENDIAN)
            .put(0x11.toByte()).put(0xF0.toByte()).put(0x10.toByte()).put(0)
            .putInt(45000001).putInt(2).put("{}".toByteArray(Charsets.UTF_8)).array()
        try {
            DoubaoProtocol.response(packet)
            fail("expected ServiceError")
        } catch (e: DoubaoProtocol.ServiceError) {
            assertEquals(45000001L, e.code)
        }
    }

    private fun doubaoResultPacket(json: String): ByteArray {
        val zip = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        return ByteBuffer.allocate(8 + zip.size).order(ByteOrder.BIG_ENDIAN)
            .put(0x11.toByte()).put(0x92.toByte()).put(0x11.toByte()).put(0)
            .putInt(zip.size).put(zip).array()
    }

    // --------------------------------------------------------------- Fun-ASR

    @Test
    fun funAsrOpeningDependsOnLanguage() {
        assertEquals(listOf("START"), FunAsrProtocol(AsrLanguage.Auto).opening())
        assertEquals(
            listOf("LANGUAGE:${AsrLanguage.English.funAsrName}", "START"),
            FunAsrProtocol(AsrLanguage.English).opening(),
        )
        assertEquals(listOf("STOP"), FunAsrProtocol().closing())
    }

    @Test
    fun funAsrReadMapsStartedSentencesPartialFinalAndStopped() {
        val protocol = FunAsrProtocol()
        assertEquals(LiveAsrUpdate.Started, protocol.read("""{"event":"started"}"""))
        assertEquals(
            LiveAsrUpdate.Text("Hello", "wor"),
            protocol.read("""{"sentences":[{"text":"Hello"}],"partial":"wor","is_final":false}"""),
        )
        assertEquals(
            LiveAsrUpdate.Text("Hello world", ""),
            protocol.read("""{"sentences":[{"text":"Hello world"}],"is_final":true}"""),
        )
        assertEquals(LiveAsrUpdate.Ended("Hello world"), protocol.read("""{"event":"stopped"}"""))
    }

    @Test
    fun funAsrNormalizeDefaultsPortAndSchemeAndRejectsUserinfo() {
        assertEquals("ws://192.168.1.5:10095", FunAsrProtocol.normalize("192.168.1.5"))
        assertEquals("wss://example.com/asr", FunAsrProtocol.normalize("https://example.com/asr"))
        assertNull(FunAsrProtocol.normalize(""))
        assertNull(FunAsrProtocol.normalize("ws://user@example.com"))
    }

    // --------------------------------------------------------------- Bailian

    @Test
    fun bailianOpeningClosingCarryRunAndFinishTaskWithModel() {
        val protocol = BailianProtocol("fun-asr-realtime")
        assertTrue(protocol.opening().single().contains("run-task"))
        assertTrue(protocol.opening().single().contains("fun-asr-realtime"))
        assertTrue(protocol.closing().single().contains("finish-task"))
        assertEquals(50L, protocol.packetGapMs)
    }

    @Test
    fun bailianReadTracksOpenThenEndedSentenceAndFinish() {
        val protocol = BailianProtocol("fun-asr-realtime")
        assertEquals(
            LiveAsrUpdate.Started,
            protocol.read("""{"header":{"event":"task-started"}}"""),
        )
        assertEquals(
            LiveAsrUpdate.Text("", "Hello"),
            protocol.read(bailianSentence("""{"sentence_id":1,"text":"Hello","sentence_end":false}""")),
        )
        assertEquals(
            LiveAsrUpdate.Text("Hello world", ""),
            protocol.read(bailianSentence("""{"sentence_id":1,"text":"Hello world","sentence_end":true}""")),
        )
        assertEquals(
            LiveAsrUpdate.Ended("Hello world"),
            protocol.read("""{"header":{"event":"task-finished"}}"""),
        )
    }

    @Test
    fun bailianAuthFailureIsFlaggedAuthWithoutServerText() {
        val protocol = BailianProtocol("fun-asr-realtime")
        try {
            protocol.read("""{"header":{"event":"task-failed","error_code":"InvalidApiKey"}}""")
            fail("expected LiveAsrError")
        } catch (e: LiveAsrError) {
            assertEquals("InvalidApiKey", e.code)
            assertTrue(e.auth)
        }
    }

    private fun bailianSentence(sentenceJson: String): String =
        """{"header":{"event":"result-generated"},"payload":{"output":{"sentence":$sentenceJson}}}"""

    // --------------------------------------------------------------- Routing

    @Test
    fun routingKindOfReadsEndpointModelAndName() {
        assertEquals(
            VendorAsrKind.Bailian,
            VendorAsrRouting.kindOf(VoicePrefs.VendorSttConfig(endpoint = "wss://dashscope.aliyuncs.com/api-ws/v1/inference")),
        )
        assertEquals(
            VendorAsrKind.Bailian,
            VendorAsrRouting.kindOf(VoicePrefs.VendorSttConfig(model = "fun-asr-realtime")),
        )
        assertEquals(
            VendorAsrKind.Doubao,
            VendorAsrRouting.kindOf(VoicePrefs.VendorSttConfig(endpoint = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async")),
        )
        assertEquals(
            VendorAsrKind.Doubao,
            VendorAsrRouting.kindOf(VoicePrefs.VendorSttConfig(model = DoubaoProtocol.DURATION)),
        )
        assertEquals(
            VendorAsrKind.Doubao,
            VendorAsrRouting.kindOf(VoicePrefs.VendorSttConfig(name = "My Doubao SR")),
        )
        assertEquals(
            VendorAsrKind.FunAsr,
            VendorAsrRouting.kindOf(VoicePrefs.VendorSttConfig(name = "Local", endpoint = "ws://192.168.1.5:10095")),
        )
    }

    @Test
    fun routingLanguageOfMapsPersistedTags() {
        assertEquals(AsrLanguage.English, VendorAsrRouting.languageOf("en-US"))
        assertEquals(AsrLanguage.Chinese, VendorAsrRouting.languageOf("zh-CN"))
        assertEquals(AsrLanguage.Cantonese, VendorAsrRouting.languageOf("yue-HK"))
        assertEquals(AsrLanguage.Japanese, VendorAsrRouting.languageOf("ja-JP"))
        assertEquals(AsrLanguage.Auto, VendorAsrRouting.languageOf("fr-FR"))
        assertEquals(AsrLanguage.Auto, VendorAsrRouting.languageOf(""))
    }

    @Test
    fun routingUrlsNormalisePerVendor() {
        assertEquals(
            "wss://dashscope.aliyuncs.com/api-ws/v1/inference",
            VendorAsrRouting.bailianUrl(VoicePrefs.VendorSttConfig()),
        )
        assertEquals(
            "wss://dashscope.aliyuncs.com/api-ws/v1/inference",
            VendorAsrRouting.bailianUrl(
                VoicePrefs.VendorSttConfig(endpoint = "https://dashscope.aliyuncs.com/api-ws/v1/inference"),
            ),
        )
        assertEquals(
            "ws://192.168.1.5:10095",
            VendorAsrRouting.liveUrl(VoicePrefs.VendorSttConfig(endpoint = "192.168.1.5")),
        )
        assertEquals(DoubaoProtocol.DURATION, VendorAsrRouting.doubaoResource(VoicePrefs.VendorSttConfig()))
        assertEquals(
            DoubaoProtocol.ENDPOINT,
            VendorAsrRouting.doubaoEndpoint(VoicePrefs.VendorSttConfig(endpoint = "https://example.com")),
        )
    }

    // ----------------------------------------------------- Stream + session

    @Test
    fun liveVendorStreamForwardsPartialsAndReturnsServerFinal() = runBlocking {
        val socket = FakeLiveSocket()
        socket.channel.trySend("""{"header":{"event":"task-started"}}""")
        socket.channel.trySend(bailianSentence("""{"sentence_id":1,"text":"Hello","sentence_end":false}"""))
        socket.channel.trySend(bailianSentence("""{"sentence_id":1,"text":"Hello world","sentence_end":true}"""))
        socket.channel.trySend("""{"header":{"event":"task-finished"}}""")

        val stream = LiveVendorStream(BailianProtocol("fun-asr-realtime"), connector = { socket })
        stream.connect()
        stream.open()
        assertTrue(socket.sentTexts.single().contains("run-task"))
        assertNull(stream.awaitStart { _, _ -> })

        val partials = mutableListOf<Pair<String, String>>()
        val final = stream.awaitFinal { stable, tail -> partials += stable to tail }
        assertEquals("Hello world", final)
        assertTrue(partials.contains("" to "Hello"))
        stream.close()
    }

    @Test
    fun vendorSessionDeliversSettledFinalOnce() = runBlocking {
        val recorder = FakeRecorder()
        val stream = FakeStream()
        val job = Job()
        val finalLatch = CompletableDeferred<String>()
        val session = VendorAsrSession(
            recorder = recorder,
            stream = stream,
            callbacks = VendorAsrCallbacks(
                onPartial = { _, _ -> },
                onFinal = { finalText ->
                    if (!finalLatch.isCompleted) finalLatch.complete(finalText)
                },
                onError = { e ->
                    if (!finalLatch.isCompleted) finalLatch.completeExceptionally(e)
                },
            ),
            scope = CoroutineScope(SupervisorJob(job) + Dispatchers.Unconfined),
        )
        try {
            session.start()
            assertEquals("settled text", withTimeout(5_000) { finalLatch.await() })
            assertTrue(stream.connected)
            assertTrue(stream.opened)
        } finally {
            session.cancel()
            job.cancel()
        }
    }

    @Test
    fun joinAsrSpacesOnlyBetweenLatinWords() {
        assertEquals("Hello world", joinAsr(listOf("Hello", "world")))
        assertEquals("x", joinAsr(listOf("", "x")))
        assertEquals("", joinAsr(listOf("", "")))
    }

    @Test
    fun pcm16RoundTripsSamples() {
        val samples = shortArrayOf(0, 1, -1, 12345, -32768, 32767)
        assertTrue(samples.contentEquals(Pcm16.toSamples(Pcm16.toBytes(samples))))
    }

    // ------------------------------------------------------------ Test doubles

    private class FakeLiveSocket : LiveAsrSocket {
        val channel = Channel<String>(16)
        override val incoming: ReceiveChannel<String> = channel
        val sentTexts = mutableListOf<String>()
        override fun sendText(text: String) { sentTexts += text }
        override fun sendAudio(pcm: ByteArray) = Unit
        override fun close() { channel.close() }
    }

    private class FakeRecorder : StreamingPcmRecorder {
        private val channel = Channel<ShortArray>(16)
        override val chunks: ReceiveChannel<ShortArray> = channel
        private val levels = MutableStateFlow(0f)
        override val level: StateFlow<Float> = levels
        override fun start(): Boolean = true
        override fun stop() { channel.close() }
        override fun cancel() { channel.cancel() }
    }

    private class FakeStream : VendorAsrStream {
        override val packetSamples = 1600
        override val packetGapMs = 0L
        override val invalidResponse = "Invalid ASR response"
        var connected = false
        var opened = false
        override fun serviceError(e: Exception): ModelError? = null
        override suspend fun connect() { connected = true }
        override fun open() { opened = true }
        override suspend fun awaitStart(partial: (String, String) -> Unit): String? = null
        override suspend fun awaitFinal(partial: (String, String) -> Unit): String {
            partial("", "settled text")
            return "settled text"
        }
        override fun sendAudio(pcm: ShortArray, count: Int, last: Boolean) = Unit
        override fun close() = Unit
    }
}
