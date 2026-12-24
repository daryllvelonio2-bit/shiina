package com.example.shiina.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * IMP-177: streaming Silero-VAD seam for hands-free dictation and barge-in.
 *
 * The sherpa-onnx AAR (app/libs/sherpa-onnx-2.0.3-static.aar) does bundle the
 * `com.k2fsa.sherpa.onnx.Vad` / `SileroVadModelConfig` classes, but no
 * silero_vad.onnx model file ships in-repo (verified: no *silero*.onnx under
 * app/src/main/assets or the repo tree; the licenses/assets tree has none).
 * A `Vad` constructed without a real model file fails or garbles, so this
 * seam is honest:
 *
 * - [SherpaSileroVad] wraps the real sherpa `Vad` when a Silero model file
 *   exists (detected by filename in the pack dir / app files), and reports
 *   [VadAvailability.Unavailable] with a plain reason otherwise. It never
 *   pretends speech was detected when the model is absent.
 * - [SileroVadDetector] is the pure app-side state machine used by both the
 *   real sherpa VAD and the RMS fallback: it turns per-window speech
 *   probabilities (or levels) into start/end-of-speech events with
 *   hangover, minimum speech/silence durations, and a max-utterance cap.
 *   Pure JVM logic, unit-tested without Android or native libs.
 * - [RmsVadDetector] is the transparent fallback when Silero is unavailable:
 *   energy-level based, same event contract, labelled as RMS (not Silero)
 *   everywhere it surfaces. Hands-free still works end-to-end on the
 *   fallback; only the detector differs.
 *
 * Consumers: `setup/VoiceInput.kt` (chat/capsule dictation),
 * `voice/VendorAsrSession.kt` (vendor streaming), and `voice/VoiceCall.kt`
 * (hands-free turns + barge-in over TTS). The mic capture itself stays with
 * the existing owners (VendorMicRecorder / StandardAudioPipeline /
 * SpeechRecognizer); this file only turns audio windows into events.
 */

/** Why streaming VAD is or is not available right now. */
sealed interface VadAvailability {
    /** A real Silero model file was found and the sherpa [com.k2fsa.sherpa.onnx.Vad] can be built from it. */
    data class Silero(val modelFile: File) : VadAvailability

    /** No usable Silero model; [reason] is shown to the user verbatim-ish. The RMS fallback still runs. */
    data class Unavailable(val reason: String) : VadAvailability
}

/** Events emitted by a streaming VAD detector, in order. */
sealed interface VadEvent {
    /** Speech started (after the minimum-speech hangover inside the detector). */
    data object SpeechStart : VadEvent

    /** Speech ended: the utterance is complete and ready to transcribe/send. */
    data class SpeechEnd(val samples: Int) : VadEvent

    /** Per-window speech probability 0..1 (Silero) or normalized RMS level (fallback). */
    data class Level(val value: Float) : VadEvent
}

/**
 * Pure speech start/end state machine (IMP-177).
 *
 * Feed it one fixed window at a time (~30-50 ms of 16 kHz audio) with a
 * speech probability ([feedProbability]) or an RMS level ([feedLevel], mapped
 * through [levelThreshold]). It applies:
 * - a speech-probability threshold to enter speech,
 * - a lower hysteresis threshold to stay in speech,
 * - minimum speech duration before [VadEvent.SpeechStart] fires,
 * - minimum silence duration before [VadEvent.SpeechEnd] fires,
 * - a maximum utterance length that forces an end (long dictation turns).
 *
 * No Android, no native calls: safe on the JVM and in unit tests. All
 * durations are in windows; convert with [VadConfig.windowMs] x window index.
 */
class SileroVadDetector(
    private val config: VadConfig = VadConfig(),
) {
    data class VadConfig(
        /** Probability at/above which a window counts as speech. */
        val threshold: Float = 0.5f,
        /** Probability below which speech is considered over (hysteresis). */
        val releaseThreshold: Float = 0.35f,
        /** RMS fallback: level at/above which a window counts as speech. */
        val levelThreshold: Float = 0.08f,
        /** Window length in ms (512 samples at 16 kHz = 32 ms, Silero default). */
        val windowMs: Int = 32,
        val minSpeechWindows: Int = 10,
        val minSilenceWindows: Int = 24,
        val maxUtteranceWindows: Int = 750,
    ) {
        init {
            require(threshold in 0f..1f) { "threshold must be 0..1" }
            require(releaseThreshold in 0f..threshold) { "releaseThreshold must be <= threshold" }
            require(levelThreshold in 0f..1f) { "levelThreshold must be 0..1" }
            require(windowMs > 0 && minSpeechWindows > 0 && minSilenceWindows > 0 && maxUtteranceWindows > 0)
        }
    }

    /** True between SpeechStart and SpeechEnd. */
    var inSpeech: Boolean = false
        private set

    /** True while candidate speech is being counted toward [VadConfig.minSpeechWindows]. */
    var pendingSpeech: Boolean = false
        private set

    private var speechRun = 0
    private var silenceRun = 0
    private var utteranceWindows = 0

    /** Feed one window's speech probability (0..1). Returns events for this window (usually empty). */
    fun feedProbability(probability: Float): List<VadEvent> {
        val p = probability.coerceIn(0f, 1f)
        val events = mutableListOf<VadEvent>(VadEvent.Level(p))
        val speaking = if (inSpeech) p >= config.releaseThreshold else p >= config.threshold
        advance(speaking, utteranceWindows, events)
        return events
    }

    /** Feed one window's RMS level (0..1, RMS fallback path). */
    fun feedLevel(level: Float): List<VadEvent> {
        val v = level.coerceIn(0f, 1f)
        val speaking = v >= config.levelThreshold
        val events = mutableListOf<VadEvent>(VadEvent.Level(v))
        advance(speaking, utteranceWindows, events)
        return events
    }

    private fun advance(speaking: Boolean, @Suppress("UNUSED_PARAMETER") unused: Int, events: MutableList<VadEvent>) {
        if (speaking) {
            silenceRun = 0
            if (!inSpeech) {
                speechRun++
                pendingSpeech = speechRun > 0
                if (speechRun >= config.minSpeechWindows) {
                    inSpeech = true
                    pendingSpeech = false
                    speechRun = 0
                    utteranceWindows = 0
                    events += VadEvent.SpeechStart
                }
            } else {
                utteranceWindows++
                if (utteranceWindows >= config.maxUtteranceWindows) {
                    events += VadEvent.SpeechEnd(utteranceWindows * config.windowMs * 16)
                    reset()
                }
            }
        } else {
            speechRun = 0
            pendingSpeech = false
            if (inSpeech) {
                silenceRun++
                utteranceWindows++
                if (silenceRun >= config.minSilenceWindows) {
                    events += VadEvent.SpeechEnd(utteranceWindows * config.windowMs * 16)
                    reset()
                }
            }
        }
    }

    fun reset() {
        inSpeech = false
        pendingSpeech = false
        speechRun = 0
        silenceRun = 0
        utteranceWindows = 0
    }
}

/**
 * RMS-energy detector with the exact [SileroVadDetector] event contract.
 * This is the honest fallback used when no Silero model is present: the UI
 * labels it "energy detection", never "Silero". Kept as its own tiny class
 * so call sites read clearly about which detector they are running.
 */
class RmsVadDetector(config: SileroVadDetector.VadConfig = SileroVadDetector.VadConfig()) {
    private val delegate = SileroVadDetector(config)
    val inSpeech: Boolean get() = delegate.inSpeech
    val pendingSpeech: Boolean get() = delegate.pendingSpeech
    fun feedLevel(level: Float): List<VadEvent> = delegate.feedLevel(level)
    fun feedProbability(probability: Float): List<VadEvent> = delegate.feedProbability(probability)
    fun reset() = delegate.reset()
}

/**
 * Model-file discovery for the sherpa Silero VAD (IMP-177).
 *
 * Pure filename work on [java.io.File] lists, so it is JVM-testable and
 * honest: it only claims Silero when a plausible silero model file exists.
 * Accepted names (case-insensitive, .onnx required): `silero_vad.onnx`,
 * `silero-vad.onnx`, or any `*silero*vad*.onnx` / `*vad*silero*.onnx`.
 * The TenVad model is deliberately not treated as Silero.
 */
object SileroVadLocator {
    fun isSileroModelName(name: String): Boolean {
        val n = name.lowercase()
        if (!n.endsWith(".onnx")) return false
        if ("silero" !in n) return false
        return "vad" in n
    }

    /** First matching model file directly inside [dir] (sorted by lowercase name), or null. */
    fun findIn(dir: File?): File? {
        if (dir == null || !dir.isDirectory) return null
        return dir.listFiles().orEmpty()
            .filter { it.isFile && it.length() > 0L && isSileroModelName(it.name) }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.name }))
            .firstOrNull()
    }

    /** Search [dirs] in order; first hit wins. */
    fun findInAny(dirs: List<File?>): File? = dirs.firstNotNullOfOrNull { findIn(it) }

    /**
     * Where a Silero model would live for this app: `filesDir/voice-vad/`
     * first (user/pack supplied), then `filesDir/voice-packs/<any pack>/`
     * (a pack that bundles a silero model). Assets are not shaken here
     * because no silero model ships in-repo; if one is ever added to
     * assets, extract it to voice-vad/ first.
     */
    fun candidateDirs(context: Context): List<File?> {
        val app = context.applicationContext
        val base = File(app.filesDir, "voice-vad")
        val packs = File(app.filesDir, "voice-packs")
        val packDirs = packs.listFiles().orEmpty().filter { it.isDirectory }
            .sortedBy { it.name.lowercase() }
        return listOf(base) + packDirs
    }

    fun availability(context: Context): VadAvailability {
        val found = findInAny(candidateDirs(context))
        return if (found != null) {
            VadAvailability.Silero(found)
        } else {
            VadAvailability.Unavailable(
                "No Silero VAD model on this phone yet (looked for *silero*vad*.onnx in files/voice-vad/ and voice packs). " +
                    "Hands-free speech detection is using energy-level detection instead — same hands-free behavior, less precise.",
            )
        }
    }
}

/**
 * Real sherpa-onnx Silero VAD over one model file (IMP-177).
 *
 * Construct only on a background dispatcher with a file that
 * [SileroVadLocator] accepted; the native `Vad` is built with
 * `assetManager = null` exactly like [SherpaOfflineStt]. [feed] accepts
 * 16 kHz mono PCM16 windows (any length; sherpa buffers internally),
 * returns the detector events for that window, and keeps the samples of
 * the current utterance so [lastUtterancePcm] can hand them to STT.
 * Closed exactly once via [close]; feeding after close throws.
 *
 * When no model exists this class must not be constructed — callers use
 * [RmsVadDetector] instead (see [VadAvailability.Unavailable]).
 */
class SherpaSileroVad(
    modelFile: File,
    private val config: SileroVadDetector.VadConfig = SileroVadDetector.VadConfig(),
) : AutoCloseable {
    private val lock = Any()
    private val detector = SileroVadDetector(config)
    private val utterance = mutableListOf<Short>()
    private var closed = false

    @Volatile
    var lastUtterancePcm: ShortArray = ShortArray(0)
        private set

    @Volatile
    var inSpeech: Boolean = false
        private set

    private val vad: com.k2fsa.sherpa.onnx.Vad

    init {
        require(modelFile.isFile && modelFile.length() > 0L) {
            "Silero VAD model missing or empty: ${modelFile.path}"
        }
        val silero = com.k2fsa.sherpa.onnx.SileroVadModelConfig(
            model = modelFile.path,
            threshold = config.threshold,
            minSilenceDuration = config.minSilenceWindows * config.windowMs / 1000f,
            minSpeechDuration = config.minSpeechWindows * config.windowMs / 1000f,
            windowSize = WINDOW_SAMPLES,
            maxSpeechDuration = config.maxUtteranceWindows * config.windowMs / 1000f,
        )
        val vadConfig = com.k2fsa.sherpa.onnx.VadModelConfig(
            sileroVadModelConfig = silero,
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
        )
        vad = com.k2fsa.sherpa.onnx.Vad(assetManager = null, config = vadConfig)
    }

    /**
     * Feed one PCM16 window. Returns VAD events (level always included).
     * Speech samples accumulate between SpeechStart and SpeechEnd; the
     * finished utterance lands in [lastUtterancePcm] at SpeechEnd.
     */
    fun feed(pcm: ShortArray): List<VadEvent> = synchronized(lock) {
        check(!closed) { "vad released" }
        if (pcm.isEmpty()) return emptyList()
        val floats = SherpaOfflineStt.toFloat(pcm)
        vad.acceptWaveform(floats)
        val probability = runCatching { vad.compute(floats) }.getOrDefault(0f)
        val events = detector.feedProbability(probability)
        // The sherpa Vad also segments on its own; drain completed segments
        // so a long utterance held inside sherpa is not stranded.
        while (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            if (segment.samples.isNotEmpty() && !detector.inSpeech) {
                lastUtterancePcm = SherpaSileroVad.toPcm16(segment.samples)
            }
        }
        for (event in events) {
            when (event) {
                is VadEvent.SpeechStart -> {
                    utterance.clear()
                    utterance.addAll(pcm.toList())
                    inSpeech = true
                }
                is VadEvent.SpeechEnd -> {
                    utterance.addAll(pcm.toList())
                    lastUtterancePcm = utterance.toShortArray()
                    utterance.clear()
                    inSpeech = false
                }
                is VadEvent.Level -> if (detector.inSpeech || detector.pendingSpeech) {
                    if (utterance.isNotEmpty() || inSpeech) utterance.addAll(pcm.toList())
                }
            }
        }
        events
    }

    /** Energy-fallback feed for callers that already have RMS levels (no native call). */
    fun feedLevel(level: Float): List<VadEvent> {
        synchronized(lock) { check(!closed) { "vad released" } }
        return detector.feedLevel(level)
    }

    override fun close() {
        synchronized(lock) {
            if (!closed) {
                closed = true
                runCatching { vad.release() }
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW_SAMPLES = 512

        /** Float samples in [-1, 1) to PCM16 (inverse of [SherpaOfflineStt.toFloat]). M22: delegates to core [com.example.shiina.core.model.Pcm16.fromFloats]. */
        fun toPcm16(samples: FloatArray): ShortArray = com.example.shiina.core.model.Pcm16.fromFloats(samples)
    }
}

/**
 * Live microphone VAD loop (IMP-177): owns one [AudioRecord] (16 kHz mono,
 * [MediaRecorder.AudioSource.VOICE_COMMUNICATION] like the call pipeline),
 * feeds fixed windows into the supplied detector (Silero or RMS), and
 * publishes events plus the running utterance PCM.
 *
 * This is a capture source only — it never transcribes or speaks. Callers
 * hand [utterancePcm] at SpeechEnd to their STT (offline pack via
 * [SherpaOfflineStt.transcribe], or a vendor session) and use SpeechStart
 * for barge-in (stop TTS). Permission is the caller's surface: without
 * RECORD_AUDIO [start] returns false honestly instead of recording zeros.
 */
class StreamingVadCapture(
    private val onEvent: (VadEvent) -> Unit = {},
) {
    /** Live state for UI (listening / in speech / last level). */
    data class State(
        val running: Boolean = false,
        val inSpeech: Boolean = false,
        val level: Float = 0f,
        val silero: Boolean = false,
        val note: String? = null,
        /** IMP-177: incremented at every SpeechEnd so hosts can claim each utterance once. */
        val utteranceSeq: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** IMP-180 (verify): snapshot + clear of the utterance still open
     *  mid-speech (no SpeechEnd yet), for hosts flushing the tail when
     *  capture stops. Empty when nothing is open / already delivered. */
    fun takeOpenUtterance(): ShortArray = synchronized(lock) {
        if (utterance.isEmpty()) ShortArray(0) else utterance.toShortArray().also { utterance.clear() }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var record: AudioRecord? = null
    private var sherpaVad: SherpaSileroVad? = null
    private var rmsDetector: RmsVadDetector? = null
    private val utterance = mutableListOf<Short>()
    private val lock = Any()

    @Volatile
    var utterancePcm: ShortArray = ShortArray(0)
        private set

    /**
     * Start capturing. [sileroModel] non-null and present -> real sherpa
     * Silero; otherwise the RMS fallback (state.note says so honestly).
     * Returns false when the mic cannot initialise (permission/hardware).
     */
    fun start(context: Context, sileroModel: File? = null, config: SileroVadDetector.VadConfig = SileroVadDetector.VadConfig()): Boolean {
        if (job?.isActive == true) return true
        val app = context.applicationContext
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            _state.update {
                it.copy(
                    running = false,
                    note = "Microphone permission missing — allow RECORD_AUDIO to use hands-free voice.",
                )
            }
            return false
        }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            _state.update { it.copy(running = false, note = "Microphone buffer unavailable on this device.") }
            return false
        }
        val rec = try {
            @Suppress("MissingPermission") // caller checks RECORD_AUDIO before start
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, SherpaSileroVad.WINDOW_SAMPLES * 2 * 4),
            )
        } catch (_: SecurityException) {
            _state.update { it.copy(running = false, note = "Microphone permission missing — allow RECORD_AUDIO to use hands-free voice.") }
            return false
        } catch (_: IllegalArgumentException) {
            _state.update { it.copy(running = false, note = "Microphone unavailable on this device.") }
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            _state.update { it.copy(running = false, note = "Microphone could not be initialised.") }
            return false
        }
        val useSilero = sileroModel != null && sileroModel.isFile && sileroModel.length() > 0L
        val vad = if (useSilero) {
            runCatching { SherpaSileroVad(sileroModel!!, config) }.getOrNull()
        } else null
        sherpaVad = vad
        rmsDetector = if (vad == null) RmsVadDetector(config) else null
        synchronized(lock) { utterance.clear() }
        utterancePcm = ShortArray(0)
        record = rec
        _state.update {
            it.copy(
                running = true,
                inSpeech = false,
                level = 0f,
                silero = vad != null,
                note = if (vad != null) null else "Energy-level speech detection — no Silero model on this phone yet.",
            )
        }
        job = scope.launch { readLoop(rec, config) }
        return true
    }

    private suspend fun readLoop(rec: AudioRecord, config: SileroVadDetector.VadConfig) {
        val window = ShortArray(SherpaSileroVad.WINDOW_SAMPLES)
        // Pre-roll: keep the candidate-speech windows that led up to the
        // detector's delayed SpeechStart (minSpeechWindows) so the utterance
        // handed to STT starts at the real speech onset.
        val preSpeech = ArrayDeque<ShortArray>()
        val maxPreRoll = (config.minSpeechWindows + 1).coerceIn(1, 64)
        var localInSpeech = false
        try {
            rec.startRecording()
            while (currentCoroutineContext().isActive) {
                val n = try { rec.read(window, 0, window.size) } catch (_: RuntimeException) { -1 }
                if (n <= 0) break
                // Snapshot: AudioRecord reuses the read buffer next window.
                val pcm = if (n == window.size) window.copyOf() else window.copyOf(n)
                val level = rmsLevel(pcm)
                val inSpeechAtStart = localInSpeech
                if (!inSpeechAtStart) {
                    preSpeech.addLast(pcm)
                    while (preSpeech.size > maxPreRoll) preSpeech.removeFirst()
                } else {
                    synchronized(lock) { utterance.addAll(pcm.toList()) }
                }
                val events: List<VadEvent> = sherpaVad?.feed(pcm) ?: rmsDetector?.feedLevel(level).orEmpty()
                for (event in events) {
                    when (event) {
                        is VadEvent.Level -> _state.update {
                            it.copy(level = event.value, inSpeech = localInSpeech)
                        }
                        is VadEvent.SpeechStart -> {
                            synchronized(lock) {
                                utterance.clear()
                                for (w in preSpeech) utterance.addAll(w.toList())
                            }
                            preSpeech.clear()
                            localInSpeech = true
                            _state.update { it.copy(inSpeech = true) }
                        }
                        is VadEvent.SpeechEnd -> {
                            synchronized(lock) {
                                val captured = utterance.toShortArray()
                                val fromSherpa = sherpaVad?.lastUtterancePcm?.takeIf { it.isNotEmpty() }
                                utterancePcm = captured.takeIf { it.isNotEmpty() } ?: fromSherpa ?: ShortArray(0)
                                utterance.clear()
                            }
                            localInSpeech = false
                            _state.update { it.copy(inSpeech = false, utteranceSeq = it.utteranceSeq + 1) }
                        }
                    }
                    onEvent(event)
                }
            }
        } catch (_: RuntimeException) {
            // Read failed (device switched): loop ends, state reset below.
        } finally {
            runCatching { rec.stop() }
            runCatching { rec.release() }
            synchronized(lock) { if (record === rec) record = null }
            _state.update { it.copy(running = false, inSpeech = false, level = 0f) }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        sherpaVad?.close()
        sherpaVad = null
        rmsDetector = null
        record?.let { runCatching { it.stop() }; runCatching { it.release() } }
        record = null
        synchronized(lock) { utterance.clear() }
        _state.update { it.copy(running = false, inSpeech = false, level = 0f) }
    }

    fun close() {
        stop()
        scope.cancel()
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        /** RMS level 0..1 of a PCM16 window (same math as the call pipeline meters). */
        fun rmsLevel(pcm: ShortArray): Float {
            if (pcm.isEmpty()) return 0f
            var sumSq = 0.0
            for (s in pcm) { val v = s.toInt(); sumSq += (v * v).toDouble() }
            return (kotlin.math.sqrt(sumSq / pcm.size) / Short.MAX_VALUE).toFloat().coerceIn(0f, 1f)
        }

        /** Alias used by tests/callers (IMP-177). */
        fun rmsOf(pcm: ShortArray): Float = rmsLevel(pcm)
    }
}
