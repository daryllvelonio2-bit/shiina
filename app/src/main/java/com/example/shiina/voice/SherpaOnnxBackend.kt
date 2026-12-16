package com.example.shiina.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Offline sherpa-onnx recognizer over one Shiina voice-pack directory
 * (`filesDir/voice-packs/<name>/`, managed by [VoicePacksStore]).
 *
 * Ported from Mika `voice/ondevice/SherpaOnnxBackend.kt` (SenseVoice/Whisper
 * branches only; Mika's Dolphin branch is intentionally not ported), adapted
 * to Shiina packs, which carry no catalog roles: the model files are found by
 * filename inside the pack directory flat (top level only, regular files).
 *
 * Detection ([detectShape], deterministic — files sorted by lowercase name,
 * first match wins; matching is case-insensitive):
 * - Tokens file: `tokens.txt`, else `tokens`, else the first `*tokens*.txt`
 *   (or extension-less `*tokens*`).
 * - Whisper: an `*encoder*.onnx` + a `*decoder*.onnx` + a tokens file.
 *   A complete encoder/decoder pair is checked first and wins over the
 *   SenseVoice shape below.
 * - SenseVoice: `model.onnx`, else `model.int8.onnx`, else the first
 *   non-encoder/decoder `*.onnx` whose name contains `sensevoice`,
 *   `sense-voice` or `sense_voice` — plus a tokens file.
 * - Anything else is [Shape.Unsupported] with a reason naming the found
 *   files and the missing pieces; construction fails fast with an
 *   [IllegalStateException] carrying that reason.
 *
 * Honest limits of filename detection: SenseVoice, Paraformer, Dolphin and
 * offline Zipformer packs share the `model.onnx`/`model.int8.onnx` + tokens
 * filename shape, so such a pack would be classified SenseVoice here and the
 * native decode would fail or garble. Callers must not present those packs
 * as SenseVoice; they need their own config branches. In particular none of
 * Shiina's current single-file catalog downloads (`model.onnx` for
 * zipformer/paraformer, `tiny.en-encoder.onnx` for whisper-tiny) is a
 * complete pack as downloaded — [detectShape] refuses each of them.
 *
 * Construct on a background dispatcher (native model load is slow), call
 * [transcribe] from anywhere (it hops to [Dispatchers.Default] and is
 * synchronized against [close]), and [close] when done. The sherpa runtime
 * is the bundled `app/libs/sherpa-onnx-2.0.3-static.aar` (arm64-v8a only).
 */
class SherpaOfflineStt(packDir: File, threads: Int = 2) : AutoCloseable {

    /** Files found in a pack directory, by role. Returned by [detectShape]. */
    sealed interface Shape {
        /** SenseVoice: [tokens] + a single [model] onnx file. */
        data class SenseVoice(val tokens: File, val model: File) : Shape

        /** Whisper: [encoder] + [decoder] onnx pair + [tokens]. */
        data class Whisper(val encoder: File, val decoder: File, val tokens: File) : Shape

        /** Neither supported shape matches; [reason] names what was found/missing. */
        data class Unsupported(val reason: String) : Shape
    }

    private val shape: Shape
    private val config: OfflineRecognizerConfig
    private val recognizer: OfflineRecognizer
    private val lock = Any()
    private var closed = false
    private var senseVoiceLanguage: String

    init {
        val detected = detectShape(packDir)
        if (detected is Shape.Unsupported) {
            throw IllegalStateException("Unsupported sherpa voice pack '${packDir.path}': ${detected.reason}")
        }
        require(threads >= 1) { "threads must be >= 1 (was $threads)" }
        val packFiles = when (detected) {
            is Shape.SenseVoice -> listOf(detected.tokens, detected.model)
            is Shape.Whisper -> listOf(detected.encoder, detected.decoder, detected.tokens)
            is Shape.Unsupported -> throw IllegalStateException(
                "Unsupported sherpa voice pack '${packDir.path}': ${detected.reason}",
            )
        }
        val empty = packFiles.filter { it.length() == 0L }
        if (empty.isNotEmpty()) {
            throw IllegalStateException(
                "voice pack '${packDir.path}' has empty file(s): ${empty.joinToString(", ") { it.name }} — re-download or re-import the pack",
            )
        }
        shape = detected
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = FEATURE_DIM),
            modelConfig = modelConfig(detected, threads),
        )
        // Native side returns a null pointer (require -> IllegalArgumentException) when
        // the files are unreadable/corrupt; let that propagate (Mika parity).
        recognizer = OfflineRecognizer(assetManager = null, config = config)
        senseVoiceLanguage = config.modelConfig.senseVoice.language
    }

    /**
     * Transcribe 16 kHz mono PCM16. [language] is "" for auto-detection
     * (SenseVoice/Whisper both treat empty as auto, Mika parity).
     */
    suspend fun transcribe(pcm: ShortArray, language: String = ""): String =
        withContext(Dispatchers.Default) { synchronized(lock) { decode(pcm, language) } }

    private fun decode(pcm: ShortArray, language: String): String {
        if (closed) throw IllegalStateException("recognizer released")
        // SenseVoice's language lives only in the recognizer config (read at decode
        // time); changing it requires setConfig. Empty string is auto.
        if (shape is Shape.SenseVoice && language != senseVoiceLanguage) {
            recognizer.setConfig(
                config.copy(modelConfig = config.modelConfig.copy(senseVoice = config.modelConfig.senseVoice.copy(language = language))),
            )
            senseVoiceLanguage = language
        }
        val stream = recognizer.createStream()
        try {
            if (shape is Shape.Whisper) {
                // Whisper takes its language per stream; empty is auto. The default
                // cap of 6 tokens/second of audio truncates fast speech; Mika parity
                // raises it to 25.
                stream.setOption("language", language)
                stream.setOption("max_tokens_per_second", "25")
            }
            stream.acceptWaveform(toFloat(pcm), SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /** Release the native recognizer exactly once; decode and release are mutually exclusive. */
    override fun close() {
        synchronized(lock) {
            if (!closed) {
                closed = true
                recognizer.release()
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FEATURE_DIM = 80

        /**
         * Classify the files directly inside [dir] as SenseVoice/Whisper (see the
         * class KDoc for the exact rules), or [Shape.Unsupported] with a reason
         * naming the found files and the missing pieces. Pure filesystem work:
         * safe to call on the JVM without the sherpa native library.
         */
        fun detectShape(dir: File): Shape {
            if (!dir.isDirectory) {
                return Shape.Unsupported(
                    "voice pack directory ${dir.path} does not exist or is not a directory; " +
                        "missing SenseVoice files (model.onnx or model.int8.onnx + tokens.txt) and " +
                        "Whisper files (*-encoder*.onnx + *-decoder*.onnx + tokens)",
                )
            }
            // Deterministic: top-level regular files only, sorted by (lowercase name, name).
            val files = dir.listFiles().orEmpty()
                .filter { it.isFile }
                .sortedWith(compareBy({ it.name.lowercase() }, { it.name }))
            val tokens = pickTokens(files)
            val encoder = files.firstOrNull { it.isOnnxNamed("encoder") }
            val decoder = files.firstOrNull { it.isOnnxNamed("decoder") }
            val senseVoiceModel = pickSenseVoiceModel(files)

            // A complete encoder+decoder pair is unambiguously Whisper and wins
            // over the generic model+tokens (SenseVoice) shape.
            if (encoder != null && decoder != null && tokens != null) {
                return Shape.Whisper(encoder = encoder, decoder = decoder, tokens = tokens)
            }
            if (tokens != null && senseVoiceModel != null) {
                return Shape.SenseVoice(tokens = tokens, model = senseVoiceModel)
            }
            return Shape.Unsupported(unsupportedReason(dir, files, tokens, encoder, decoder, senseVoiceModel))
        }

        /** PCM16 samples scaled to float [-1, 1) for `acceptWaveform` (Mika parity). */
        fun toFloat(pcm: ShortArray): FloatArray = FloatArray(pcm.size) { pcm[it] / 32768f }

        /** Build the sherpa model config for a detected (supported) shape; language starts auto. */
        private fun modelConfig(shape: Shape, threads: Int): OfflineModelConfig {
            val tokens = when (shape) {
                is Shape.SenseVoice -> shape.tokens
                is Shape.Whisper -> shape.tokens
                is Shape.Unsupported -> throw IllegalStateException(shape.reason)
            }
            val m = OfflineModelConfig(tokens = tokens.path, numThreads = threads)
            when (shape) {
                is Shape.SenseVoice -> m.senseVoice = OfflineSenseVoiceModelConfig(model = shape.model.path, language = "")
                is Shape.Whisper -> m.whisper = OfflineWhisperModelConfig(
                    encoder = shape.encoder.path,
                    decoder = shape.decoder.path,
                    language = "",
                    task = "transcribe",
                )
                is Shape.Unsupported -> throw IllegalStateException(shape.reason)
            }
            return m
        }

        private fun pickTokens(files: List<File>): File? =
            files.firstOrNull { it.name.equals("tokens.txt", ignoreCase = true) }
                ?: files.firstOrNull { it.name.equals("tokens", ignoreCase = true) }
                ?: files.firstOrNull {
                    val n = it.name.lowercase()
                    "tokens" in n && (n.endsWith(".txt") || '.' !in n)
                }

        private fun pickSenseVoiceModel(files: List<File>): File? =
            files.firstOrNull { it.name.equals("model.onnx", ignoreCase = true) }
                ?: files.firstOrNull { it.name.equals("model.int8.onnx", ignoreCase = true) }
                ?: files.firstOrNull {
                    val n = it.name.lowercase()
                    n.endsWith(".onnx") && "encoder" !in n && "decoder" !in n &&
                        ("sensevoice" in n || "sense-voice" in n || "sense_voice" in n)
                }

        private fun File.isOnnxNamed(marker: String): Boolean {
            val n = name.lowercase()
            return n.endsWith(".onnx") && marker in n
        }

        private fun unsupportedReason(
            dir: File,
            files: List<File>,
            tokens: File?,
            encoder: File?,
            decoder: File?,
            senseVoiceModel: File?,
        ): String {
            val missing = buildList {
                if (tokens == null) add("tokens file (tokens.txt)")
                if (senseVoiceModel == null) add("SenseVoice model (model.onnx or model.int8.onnx)")
                if (encoder == null) add("Whisper encoder (*-encoder*.onnx)")
                if (decoder == null) add("Whisper decoder (*-decoder*.onnx)")
            }
            val found = if (files.isEmpty()) "no files" else files.joinToString(", ") { it.name }
            return "voice pack ${dir.path} ($found) matches neither supported shape; missing: ${missing.joinToString(", ")}"
        }
    }
}
