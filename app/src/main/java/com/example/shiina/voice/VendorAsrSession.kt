package com.example.shiina.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Pcm16
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout

/**
 * Voice-local live vendor STT session (P153): config -> protocol ->
 * transport -> partials -> final callback contract.
 *
 * This replaces Shiina's `StreamingAsrSession`/`LiveSpeech`/`DoubaoSpeech`
 * session layer (`voice/StreamingAsr.kt` lines 106-258, `voice/LiveAsr.kt`
 * `LiveSpeech`/`LiveAsrStream`, `voice/DoubaoSpeech.kt` `DoubaoSpeech`/
 * `DoubaoStream`) without porting `SpeechSession`/`SpeechServiceTarget`/
 * `SpeechEngineSpec` (`voice/SpeechSession.kt`, `voice/SpeechServiceMic.kt`,
 * `voice/SpeechResolver.kt` — none exist in Shiina): events go to
 * [VendorAsrCallbacks] instead of a `SpeechEvent` flow. The stream adapters
 * below are those Shiina classes with the session/event plumbing swapped for
 * callbacks; the protocols, transports and socket are the already-ported
 * [DoubaoProtocol]/[FunAsrProtocol]/[BailianProtocol] (via [LiveAsrProtocol]
 * /[LiveAsrTransport]) and [DoubaoTransport] over [streamingAsrHttp].
 *
 * The microphone source is [VendorMicRecorder] (16 kHz mono PCM16
 * `AudioRecord`, Shiina `voice/PcmRecorder.kt` streaming mode;
 * Shiina's `setup/VoiceInputController` is SpeechRecognizer-only and has no
 * PCM-chunk API, which is why the recorder lives here). RECORD_AUDIO
 * permission is the caller's surface: when it is missing, `AudioRecord`
 * initialisation fails and the session reports
 * `IOException("Microphone unavailable")` through [VendorAsrCallbacks.onError].
 *
 * Blocked-host (outside `voice/`): a chat/capsule hold-to-talk host that
 * calls [vendorSttSession] and routes partials/finals into the composer
 * (`chat/ **`, `setup/VoiceInputController`) is not wired here — this file
 * owns only the config->protocol->transport->partials->final chain and its
 * callback contract, plus the SpeechModels/VoiceServices test/listen rows
 * that consume it.
 */

/** Final/partial/error callback contract for one live vendor STT session. */
class VendorAsrCallbacks(
    val onPartial: (stable: String, tail: String) -> Unit,
    val onFinal: (text: String) -> Unit,
    val onError: (error: Throwable) -> Unit,
    val onLevel: (level: Float) -> Unit = {},
)

/** A bounded PCM chunk source for a streaming session: full chunks or fail, never silent drops. */
internal interface StreamingPcmRecorder {
    val chunks: ReceiveChannel<ShortArray>
    val level: StateFlow<Float>
    fun start(): Boolean
    fun stop()
    fun cancel()
}

/**
 * 16 kHz mono PCM16 microphone source (streaming, unbounded). Adapted from
 * Shiina `voice/PcmRecorder.kt` (`streaming = true, unbounded = true`):
 * [stop] closes [chunks] after the buffered audio drains, which is the
 * session's "release" signal; [cancel] discards everything. Permission is
 * checked by the caller before [start].
 */
internal class VendorMicRecorder : StreamingPcmRecorder {
    private val audio = Channel<ShortArray>(100)
    override val chunks: ReceiveChannel<ShortArray> = audio
    private val _level = MutableStateFlow(0f)
    override val level: StateFlow<Float> = _level

    private val lock = Any()
    private var scope: CoroutineScope? = null
    private var record: AudioRecord? = null
    private var job: Job? = null
    // IMP-147: bumped on every start(); a read loop only closes `audio`
    // in its finally while its generation is still current. Without this,
    // a rapid stop()->start() let the old loop's finally close the shared
    // channel under the new recording (dead chunks, stranded PCM).
    private var generation = 0L

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked by the caller before start()
    override fun start(): Boolean {
        synchronized(lock) {
            if (record != null) return false
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) return false
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, CHUNK_SAMPLES * 2 * 4),
                )
            } catch (_: SecurityException) {
                return false
            } catch (_: IllegalArgumentException) {
                return false
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return false
            }
            try {
                rec.startRecording()
            } catch (_: IllegalStateException) {
                rec.release()
                return false
            }
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                rec.release()
                return false
            }
            _level.value = 0f
            record = rec
            val gen = ++generation
            val runScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = runScope
            job = runScope.launch { readLoop(rec, runScope, gen) }
            return true
        }
    }

    private fun readLoop(rec: AudioRecord, scope: CoroutineScope, gen: Long) {
        // IMP-147: sole release owner. `stop()`/`cancel()` only detach +
        // `AudioRecord.stop()` to unblock the read below; the release +
        // channel close happen solely here in `finally`, never under an
        // in-flight native read. (The detached check used to `return`
        // from inside `synchronized`, skipping both — now it breaks.)
        // The close is generation-guarded: a stop()->start() restart must
        // not let this (old) loop close the channel the new loop sends on.
        try {
            val buf = ShortArray(CHUNK_SAMPLES)
            while (scope.isActive) {
                val n = try { rec.read(buf, 0, buf.size) } catch (_: RuntimeException) { -1 }
                if (n <= 0) break
                // Pcm16.level is RMS/32768; Shiina normalises by 8000, i.e. about x4.
                val lvl = (Pcm16.level(buf, n) * 4f).coerceIn(0f, 1f)
                val full = synchronized(lock) {
                    if (record !== rec) true // detached by stop()/cancel(): exit, finally releases
                    else {
                        _level.value = lvl
                        if (audio.trySend(buf.copyOf(n)).isFailure) {
                            audio.close(IOException("Audio stream buffer exceeded"))
                            true
                        } else false
                    }
                }
                if (full) break
            }
        } finally {
            synchronized(lock) {
                if (record === rec) record = null
                _level.value = 0f
            }
            release(rec)
            synchronized(lock) { if (generation == gen) audio.close() }
        }
    }

    /**
     * Stop capturing; buffered chunks remain receivable until [chunks]
     * drains. Idempotent. IMP-147: only [AudioRecord.stop] here — it
     * unblocks the blocked `read`, the loop then exits and its epilogue
     * is the sole `release`/close owner. Releasing (or cancelling the
     * scope) from this thread raced the in-flight native read (AudioHAL
     * use-after-release) and could strand buffered chunks.
     */
    override fun stop() {
        val rec = synchronized(lock) { record.also { record = null } }
        rec?.let { runCatching { it.stop() } }
    }

    /**
     * Discard this recording session. Idempotent. IMP-147: same single
     * owner as [stop] — detach under the lock, cancel the channel so the
     * consumer drains nothing, then [AudioRecord.stop] to unblock the
     * read; the loop's epilogue releases and the scope is cancelled
     * after. Never release under an in-flight read.
     */
    override fun cancel() {
        val (rec, j, s) = synchronized(lock) {
            val r = record
            record = null
            _level.value = 0f
            audio.cancel()
            Triple(r, job.also { job = null }, scope.also { scope = null })
        }
        rec?.let { runCatching { it.stop() } }
        j?.cancel()
        s?.cancel()
    }

    private fun release(rec: AudioRecord) {
        try { rec.stop() } catch (_: IllegalStateException) {}
        rec.release()
    }

    private companion object {
        const val RATE = 16_000
        const val CHUNK_SAMPLES = 800 // 50 ms at 16 kHz
    }
}

/** One vendor protocol in a session (Shiina `AsrStream`, `voice/StreamingAsr.kt` lines 106-147). */
internal interface VendorAsrStream {
    val packetSamples: Int
    val packetGapMs: Long
    val sendsEmptyLast: Boolean get() = false
    val totalTimeoutMs: Long? get() = null
    val invalidResponse: String
    fun serviceError(e: Exception): ModelError?
    suspend fun connect()
    fun open()
    /** Returns non-null when the server already gave a final result; audio is not sent then. */
    suspend fun awaitStart(partial: (stable: String, tail: String) -> Unit): String?
    suspend fun awaitFinal(partial: (stable: String, tail: String) -> Unit): String
    fun sendAudio(pcm: ShortArray, count: Int, last: Boolean)
    fun endAudio() {}
    fun close()
}

/** [LiveAsrProtocol] (Fun-ASR / Bailian) on the shared session (Shiina `LiveAsrStream`, `voice/LiveAsr.kt`). */
internal class LiveVendorStream(
    private val protocol: LiveAsrProtocol,
    private val connector: suspend () -> LiveAsrSocket,
    override val packetSamples: Int = PACKET_SAMPLES,
) : VendorAsrStream {
    private var socket: LiveAsrSocket? = null
    private var text = LiveAsrUpdate.Text("", "")
    override val packetGapMs get() = protocol.packetGapMs
    override val invalidResponse = "Invalid ASR response"

    override fun serviceError(e: Exception): ModelError? =
        (e as? LiveAsrError)?.let { if (it.auth) ModelError.Auth() else ModelError.BadResponse("ASR error ${it.code}") }

    override suspend fun connect() { socket = connector() }
    override fun open() { protocol.opening().forEach(socket!!::sendText) }

    override suspend fun awaitStart(partial: (String, String) -> Unit): String? {
        while (true) {
            when (val u = protocol.read(socket!!.incoming.receive())) {
                LiveAsrUpdate.Started -> return null
                is LiveAsrUpdate.Text -> text = u
                is LiveAsrUpdate.Ended -> throw IOException("ASR ended before start")
                LiveAsrUpdate.None -> Unit
            }
        }
    }

    override suspend fun awaitFinal(partial: (String, String) -> Unit): String {
        for (message in socket!!.incoming) {
            when (val u = protocol.read(message)) {
                is LiveAsrUpdate.Text -> if (u != text) {
                    text = u
                    if (u.stable.isNotEmpty() || u.tail.isNotEmpty()) partial(u.stable, u.tail)
                }
                is LiveAsrUpdate.Ended -> return (u.text ?: joinAsr(listOf(text.stable, text.tail))).trim()
                LiveAsrUpdate.Started, LiveAsrUpdate.None -> Unit
            }
        }
        throw IOException("ASR closed before final result")
    }

    override fun sendAudio(pcm: ShortArray, count: Int, last: Boolean) = socket!!.sendAudio(Pcm16.toBytes(pcm, count))
    override fun endAudio() { protocol.closing().forEach(socket!!::sendText) }
    override fun close() { socket?.close() }

    companion object {
        const val PACKET_SAMPLES = 1600 // 100 ms at 16 kHz mono
    }
}

/** Doubao v3 binary protocol on the shared session (Shiina `DoubaoStream`, `voice/DoubaoSpeech.kt` lines 66-107). */
internal class DoubaoVendorStream(private val connector: suspend () -> DoubaoSocket) : VendorAsrStream {
    private var socket: DoubaoSocket? = null
    private var text = ""
    override val packetSamples = DoubaoProtocol.CHUNK_SAMPLES
    override val packetGapMs = 200L
    override val sendsEmptyLast = true
    override val totalTimeoutMs = 75_000L
    override val invalidResponse = "Invalid Doubao ASR response"

    override fun serviceError(e: Exception): ModelError? =
        (e as? DoubaoProtocol.ServiceError)?.let { ModelError.BadResponse("Doubao ASR code ${it.code}") }

    override suspend fun connect() { socket = connector() }
    override fun open() = socket!!.send(DoubaoProtocol.initial())

    override suspend fun awaitStart(partial: (String, String) -> Unit): String? {
        val first = DoubaoProtocol.response(socket!!.incoming.receive())
        text = first.text.orEmpty()
        if (first.last) return text
        if (first.text != null) partial("", text)
        return null
    }

    override suspend fun awaitFinal(partial: (String, String) -> Unit): String {
        for (bytes in socket!!.incoming) {
            val response = DoubaoProtocol.response(bytes)
            response.text?.let {
                // result_type=full is a replacement snapshot, never an append delta.
                text = it
                if (!response.last) partial("", it)
            }
            if (response.last) return text
        }
        throw IOException("ASR closed before final result")
    }

    override fun sendAudio(pcm: ShortArray, count: Int, last: Boolean) =
        socket!!.send(DoubaoProtocol.audio(if (count == pcm.size) pcm else pcm.copyOf(count), last))

    override fun close() { socket?.close() }
}

/**
 * One hold-to-talk vendor session (Shiina `StreamingAsrSession`,
 * `voice/StreamingAsr.kt` lines 154-258, with [VendorAsrCallbacks] in place
 * of `SpeechSession` events): capture/upload and receive run concurrently;
 * [release] stops capture, drains the remaining audio, sends the protocol
 * closing messages and waits for the server final — only that settled text
 * reaches [VendorAsrCallbacks.onFinal]. Disconnect/timeout is an error,
 * never a partial promoted to final.
 */
class VendorAsrSession internal constructor(
    private val recorder: StreamingPcmRecorder,
    private val stream: VendorAsrStream,
    private val callbacks: VendorAsrCallbacks,
    scope: CoroutineScope? = null,
    private val connectTimeoutMs: Long = 10_000,
    private val finalTimeoutMs: Long = 10_000,
) {
    private val ownsScope = scope == null
    private val sessionScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null
    private var levels: Job? = null
    private var stopping: Job? = null
    private val started = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)

    /** Begin capture + connection. Idempotent; exactly one of onFinal/onError fires per start. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        if (!recorder.start()) {
            fail(IOException("Microphone unavailable"))
            if (ownsScope) sessionScope.cancel()
            return
        }
        levels = sessionScope.launch {
            recorder.level.collect { lvl -> if (!cancelled.get()) callbacks.onLevel(lvl) }
        }
        work = sessionScope.launch { runSession() }
    }

    /** Stop talking: finish the utterance and wait for the server final. Idempotent. */
    fun release() {
        if (!released.compareAndSet(false, true) || finished.get() || cancelled.get()) return
        stopping = sessionScope.launch { recorder.stop() }
    }

    /** Discard: no final is delivered after this. Idempotent. */
    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        work?.cancel()
        levels?.cancel()
        stopping?.cancel()
        recorder.cancel()
        stream.close()
        if (ownsScope) sessionScope.cancel()
    }

    private fun partial(stable: String, tail: String) {
        if (!finished.get() && !cancelled.get()) callbacks.onPartial(stable, tail)
    }

    private fun finishFinal(text: String) {
        if (!finished.compareAndSet(false, true) || cancelled.get()) return
        callbacks.onFinal(text)
    }

    private fun fail(e: Throwable) {
        if (!finished.compareAndSet(false, true) || cancelled.get()) return
        callbacks.onError(e)
    }

    private suspend fun runSession() {
        try {
            val total = stream.totalTimeoutMs
            if (total == null) converse() else withTimeout(total) { converse() }
        } catch (e: TimeoutCancellationException) {
            fail(IOException("ASR timed out"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(stream.serviceError(e) ?: e)
        } finally {
            stream.close()
            levels?.cancel()
            recorder.cancel()
            if (ownsScope) sessionScope.cancel()
        }
    }

    private suspend fun converse() {
        withTimeout(connectTimeoutMs) { stream.connect() }
        stream.open()
        // Audio is not sent before the server confirms; capture queues meanwhile.
        val early = withTimeout(connectTimeoutMs) { stream.awaitStart(::partial) }
        if (early != null) {
            finishFinal(early)
            return
        }
        coroutineScope {
            val result = async { stream.awaitFinal(::partial) }
            val audioEnded = CompletableDeferred<Unit>()
            val sender = launch {
                val buffer = ShortArray(stream.packetSamples)
                var size = 0
                var next = 0L
                suspend fun send(count: Int, last: Boolean) {
                    val wait = next - System.nanoTime()
                    if (wait > 0) delay((wait + 999_999) / 1_000_000)
                    stream.sendAudio(buffer, count, last)
                    next = System.nanoTime() + stream.packetGapMs * 1_000_000
                }
                for (chunk in recorder.chunks) {
                    var offset = 0
                    while (offset < chunk.size) {
                        val count = minOf(buffer.size - size, chunk.size - offset)
                        chunk.copyInto(buffer, size, offset, offset + count)
                        size += count; offset += count
                        if (size == buffer.size) { send(size, last = false); size = 0 }
                    }
                }
                if (size > 0 || stream.sendsEmptyLast) send(size, last = true)
                stream.endAudio()
                audioEnded.complete(Unit)
            }
            try {
                val finalText = select<String> {
                    result.onAwait { it }
                    audioEnded.onAwait { withTimeout(finalTimeoutMs) { result.await() } }
                }
                finishFinal(finalText)
            } finally { sender.cancelAndJoin() }
        }
    }
}

internal enum class VendorAsrKind { Doubao, FunAsr, Bailian }

/**
 * Config -> protocol/transport routing for [VoicePrefs.VendorSttConfig]
 * (P153). A stored [VoicePrefs.VendorSttConfig.kind] wins when set;
 * otherwise the kind is read off the endpoint/model/name the user saved:
 * DashScope/Bailian models or endpoints -> Bailian, Volcengine/Doubao
 * endpoints, resource ids or names -> Doubao (binary v3), anything else ->
 * self-hosted Fun-ASR (ws endpoint, [FunAsrProtocol.normalize]).
 */
internal object VendorAsrRouting {

    fun kindOf(config: VoicePrefs.VendorSttConfig): VendorAsrKind {
        when {
            config.kind.contains("bailian", ignoreCase = true) ||
                config.kind.contains("dashscope", ignoreCase = true) -> return VendorAsrKind.Bailian
            config.kind.contains("doubao", ignoreCase = true) ||
                config.kind.contains("volc", ignoreCase = true) -> return VendorAsrKind.Doubao
            config.kind.contains("fun", ignoreCase = true) -> return VendorAsrKind.FunAsr
        }
        val endpoint = config.endpoint.lowercase()
        val model = config.model.trim().lowercase()
        val name = config.name.lowercase()
        if (endpoint.contains("dashscope") || endpoint.contains("maas.aliyuncs") ||
            config.model.trim() in BailianProtocol.MODELS || model.startsWith("paraformer-realtime") ||
            model.startsWith("qwen-audio") || model.startsWith("fun-asr-realtime")
        ) return VendorAsrKind.Bailian
        if (endpoint.contains("openspeech.bytedance") || endpoint.contains("sauc") ||
            config.model.trim() in DoubaoProtocol.resources || name.contains("doubao") || name.contains("volc")
        ) return VendorAsrKind.Doubao
        return VendorAsrKind.FunAsr
    }

    /** Persisted language tags (`en-US`, `zh-CN`, …) onto the ASR language enum. */
    fun languageOf(tag: String): AsrLanguage {
        val t = tag.trim().lowercase()
        return when {
            t.startsWith("yue") -> AsrLanguage.Cantonese
            t.startsWith("zh") -> AsrLanguage.Chinese
            t.startsWith("en") -> AsrLanguage.English
            t.startsWith("ja") -> AsrLanguage.Japanese
            t.startsWith("ko") -> AsrLanguage.Korean
            else -> AsrLanguage.Auto
        }
    }

    fun liveProtocol(config: VoicePrefs.VendorSttConfig): LiveAsrProtocol = when (kindOf(config)) {
        VendorAsrKind.FunAsr -> FunAsrProtocol(languageOf(config.language))
        VendorAsrKind.Bailian -> BailianProtocol(bailianModel(config), languageOf(config.language))
        VendorAsrKind.Doubao -> throw IllegalArgumentException("Doubao uses the binary v3 protocol, not LiveAsrProtocol")
    }

    fun liveUrl(config: VoicePrefs.VendorSttConfig): String = when (kindOf(config)) {
        VendorAsrKind.FunAsr -> FunAsrProtocol.normalize(config.endpoint)
            ?: throw IOException("Fun-ASR endpoint is not a valid ws(s) address")
        VendorAsrKind.Bailian -> bailianUrl(config)
        VendorAsrKind.Doubao -> throw IllegalArgumentException("Doubao uses the binary v3 protocol, not a text socket")
    }

    fun liveHeaders(config: VoicePrefs.VendorSttConfig): Map<String, String> =
        if (config.apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${config.apiKey}")

    fun bailianModel(config: VoicePrefs.VendorSttConfig): String =
        config.model.trim().takeIf { BailianProtocol.validModel(it) } ?: BailianProtocol.DEFAULT_MODEL

    /** Bailian endpoint as saved (DashScope generic or MaaS), normalised to ws/wss; blank -> Beijing generic. */
    fun bailianUrl(config: VoicePrefs.VendorSttConfig): String {
        val raw = config.endpoint.trim()
        if (raw.isEmpty()) return BailianRegion.Beijing.endpoint("")
        return when {
            raw.startsWith("wss://") || raw.startsWith("ws://") -> raw
            raw.startsWith("https://") -> "wss://" + raw.removePrefix("https://")
            raw.startsWith("http://") -> "ws://" + raw.removePrefix("http://")
            else -> "wss://$raw"
        }
    }

    /** Shiina configs carry one key field, so Doubao goes in by API key only (`appId`/`accessKey` stay blank). */
    fun doubaoCredentials(config: VoicePrefs.VendorSttConfig): DoubaoCredentials =
        DoubaoCredentials(apiKey = config.apiKey)

    fun doubaoResource(config: VoicePrefs.VendorSttConfig): String =
        config.model.trim().takeIf { it in DoubaoProtocol.resources } ?: DoubaoProtocol.DURATION

    fun doubaoEndpoint(config: VoicePrefs.VendorSttConfig): String =
        config.endpoint.trim().takeIf { it.startsWith("wss://") } ?: DoubaoProtocol.ENDPOINT

    /**
     * Save/Test-time probe with no audio (P153): Fun-ASR/Bailian run the real
     * opening via [probeLiveAsr]; Doubao connects and waits for the first
     * response to its initial packet. Throws on any failure.
     */
    suspend fun probe(config: VoicePrefs.VendorSttConfig, timeoutMs: Long = 8_000) {
        when (kindOf(config)) {
            VendorAsrKind.Doubao -> withTimeout(timeoutMs) {
                val socket = DoubaoTransport(endpoint = doubaoEndpoint(config))
                    .connect(doubaoCredentials(config), doubaoResource(config))
                try {
                    socket.send(DoubaoProtocol.initial())
                    DoubaoProtocol.response(socket.incoming.receive())
                } finally {
                    socket.close()
                }
            }
            VendorAsrKind.FunAsr, VendorAsrKind.Bailian ->
                probeLiveAsr(liveProtocol(config), { LiveAsrTransport().connect(liveUrl(config), liveHeaders(config)) }, timeoutMs)
        }
    }

    fun stream(config: VoicePrefs.VendorSttConfig): VendorAsrStream = when (kindOf(config)) {
        VendorAsrKind.Doubao -> DoubaoVendorStream {
            DoubaoTransport(endpoint = doubaoEndpoint(config)).connect(doubaoCredentials(config), doubaoResource(config))
        }
        VendorAsrKind.FunAsr -> LiveVendorStream(FunAsrProtocol(languageOf(config.language)), connector = {
            LiveAsrTransport().connect(liveUrl(config), liveHeaders(config))
        })
        VendorAsrKind.Bailian -> LiveVendorStream(BailianProtocol(bailianModel(config), languageOf(config.language)), connector = {
            LiveAsrTransport().connect(liveUrl(config), liveHeaders(config))
        })
    }
}

/**
 * IMP-177: pure hands-free turn gate for the vendor path — the decision
 * half of [HandsFreeVendorSession], with no Android, no mic, and no
 * socket, so the start/end/barge-in policy is JVM-testable.
 *
 * One gateway owns one turn at a time. [onSpeechStart] may fire
 * [onBargeIn] (the host stops TTS) and then opens the turn; [onSpeechEnd]
 * closes it and returns true when the host should release the vendor
 * session so the server final settles the turn. A SpeechEnd with no
 * open turn is ignored (never a spurious release), and a SpeechStart
 * while a turn is already open just re-fires barge-in — it never opens
 * a second turn. [reset] (turn settled / session cancelled) rearms the
 * gate for the next utterance.
 */
class HandsFreeGateway(
    private val handsFreeEnabled: () -> Boolean,
    private val bargeInEnabled: () -> Boolean,
    private val isSpeakingOrStreaming: () -> Boolean,
    private val onBargeIn: () -> Unit,
) {
    @Volatile var turnOpen: Boolean = false
        private set

    /**
     * Speech started. Returns true when a turn was opened by this call
     * (the host should (re)start the vendor session); false when a turn
     * was already open or hands-free is off. Barge-in fires on every
     * SpeechStart while playback is live, even mid-turn, so the host
     * hears the interruption immediately.
     */
    fun onSpeechStart(): Boolean {
        if (!handsFreeEnabled()) return false
        if (bargeInEnabled() && isSpeakingOrStreaming()) onBargeIn()
        if (turnOpen) return false
        turnOpen = true
        return true
    }

    /**
     * Speech ended. Returns true when an open turn closed by this call
     * (the host should release the vendor session for its final);
     * false when no turn was open.
     */
    fun onSpeechEnd(): Boolean {
        if (!turnOpen) return false
        turnOpen = false
        return true
    }

    /** Rearm after the turn settled (or the session was cancelled). */
    fun reset() { turnOpen = false }
}

/**
 * IMP-177: VAD-gated vendor session wrapper. The underlying
 * [VendorAsrSession] is one-shot (start -> release -> final), so this
 * wrapper drives it turn by turn from [StreamingVadCapture]-style
 * [VadEvent]s through the pure [HandsFreeGateway] gate:
 * SpeechStart opens a turn (starting a fresh session — the voice pack
 * keeps its cache warm, so a per-utterance vendor session is cheap to
 * open) and barges in over live TTS; SpeechEnd releases so the server
 * final settles the turn; the final/error callbacks reset the gate so
 * the next utterance opens a new turn. [sessionFactory] is invoked per
 * turn; a cancelled gateway never starts a session.
 *
 * Two mic owners: this wrapper owns its own [StreamingVadCapture] and
 * the vendor recorders it creates here — hosts must not run a separate
 * routed session alongside it. Hold-to-talk hosts keep calling the
 * plain [vendorSttSession] and its start/release directly — this seam
 * is additive only. Kept vendor-only on purpose: the system recognizer
 * path already endpoints and barges-in via `VoiceInputController`
 * (`onSpeechStart`), and the pack path endpoints via the same capture.
 */
class HandsFreeVendorSession(
    private val sessionFactory: () -> VendorAsrSession,
    private val vad: StreamingVadCapture,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    handsFreeEnabled: () -> Boolean = { true },
    bargeInEnabled: () -> Boolean = { true },
    isSpeakingOrStreaming: () -> Boolean = { false },
    onBargeIn: () -> Unit = {},
) {
    private val gateway = HandsFreeGateway(handsFreeEnabled, bargeInEnabled, isSpeakingOrStreaming, onBargeIn)
    @Volatile private var running = false
    @Volatile private var session: VendorAsrSession? = null

    /** Begin hands-free turns. Idempotent; the VAD capture itself is the host's to start/stop. */
    fun startHandsFree() {
        if (running) return
        running = true
    }

    /** Feed one VAD event (from [StreamingVadCapture]'s callback). */
    fun onVadEvent(event: VadEvent) {
        if (!running) return
        when (event) {
            is VadEvent.SpeechStart -> if (gateway.onSpeechStart()) {
                session?.cancel()
                session = sessionFactory().also { it.start() }
            }
            is VadEvent.SpeechEnd -> if (gateway.onSpeechEnd()) session?.release()
            is VadEvent.Level -> Unit
        }
    }

    /**
     * The settled turn landed (final, error, or host-side cancel):
     * rearm the gate so the next SpeechStart opens a fresh turn.
     * Hosts call this from the vendor callbacks they themselves wired.
     */
    fun onTurnSettled() {
        gateway.reset()
        session = null
    }

    /** True while a hands-free turn is open (between SpeechStart and its SpeechEnd). */
    val turnOpen: Boolean get() = gateway.turnOpen

    fun stopHandsFree() {
        running = false
        gateway.reset()
        session?.cancel()
        session = null
    }

    fun cancel() {
        running = false
        gateway.reset()
        session?.cancel()
        session = null
        vad.stop()
    }
}

/**
 * Create a live vendor STT session for [config] (P153). The caller owns
 * RECORD_AUDIO permission, calls [VendorAsrSession.start] on press,
 * [VendorAsrSession.release] on release, and [VendorAsrSession.cancel] to
 * discard; partials/final/error arrive on [callbacks].
 */
fun vendorSttSession(
    config: VoicePrefs.VendorSttConfig,
    callbacks: VendorAsrCallbacks,
): VendorAsrSession = VendorAsrSession(VendorMicRecorder(), VendorAsrRouting.stream(config), callbacks)
