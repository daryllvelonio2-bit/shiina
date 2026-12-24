package com.example.shiina.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.ToneGenerator
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Audio mode for a phone call (P165/P166). */
enum class CallAudioMode(val id: String, val label: String) {
    STANDARD("standard", "Standard"),
    REALTIME("realtime", "Realtime"),
}

/**
 * Standard-mode audio pipeline (P165) over real Android audio APIs — no fake
 * transport:
 *
 * - capture: [AudioRecord] PCM (16 kHz mono PCM16) written to a WAV file
 *   while recording, only when `RECORD_AUDIO` is granted; the live RMS level
 *   is published for meters. This is mic capture in-app — it does NOT tap the
 *   cellular call audio path (that needs the call's own audio routing and is
 *   BLOCKED; see the file report).
 * - DTMF: [ToneGenerator] tones for a dialled digit ('0'–'9', '*', '#').
 * - playback: [AudioTrack] plays a recorded WAV file back (used by the audio
 *   check screen, P169).
 * - realtime mode: exposed as an honest "transport not wired" state only —
 *   no WebSocket/WebRTC client exists in this build (no new deps allowed),
 *   so nothing here connects, streams or synthesises a realtime session.
 *
 * The STT → chat-model → TTS turn loop is host work: [State.lastCapturedFile]
 * is the real artefact a host STT step can consume; this class never invents
 * a transcript or a reply.
 */
class StandardAudioPipeline(context: Context) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class State(
        val mode: CallAudioMode = CallAudioMode.STANDARD,
        val recording: Boolean = false,
        val playing: Boolean = false,
        val rms: Float = 0f,
        val lastCapturedFile: File? = null,
        val error: String? = null,
    ) {
        /** Honest realtime status: configured != connected. */
        val realtimeStatus: String get() = when (mode) {
            CallAudioMode.STANDARD -> "Standard mode (local PCM file pipeline)."
            CallAudioMode.REALTIME -> "transport not wired"
        }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var recordJob: Job? = null
    private var playJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var toneGenerator: ToneGenerator? = null

    fun setMode(mode: CallAudioMode) = _state.update { it.copy(mode = mode, error = null) }

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** Directory holding captured call-audio WAVs (P169 playback reads from here). */
    fun captureDir(): File = File(appContext.filesDir, "call-audio").apply { mkdirs() }

    /**
     * Start capturing mic PCM to [file] (default: a timestamped WAV in
     * [captureDir]). Returns false with an honest error when permission is
     * missing or the recorder cannot initialise — never a silent no-op.
     */
    fun startCapture(file: File? = null): Boolean {
        if (_state.value.recording) return true
        if (!hasRecordPermission()) {
            _state.update { it.copy(error = "permission_missing: RECORD_AUDIO") }
            return false
        }
        val target = file ?: File(captureDir(), "capture-${System.currentTimeMillis()}.wav")
        val sampleRate = SAMPLE_RATE
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            _state.update { it.copy(error = "AudioRecord buffer unavailable ($minBuffer)") }
            return false
        }
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuffer * 2,
            )
        } catch (e: Exception) {
            _state.update { it.copy(error = "AudioRecord init failed: ${e.message ?: e.javaClass.simpleName}") }
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            _state.update { it.copy(error = "AudioRecord not initialised (state=${recorder.state})") }
            return false
        }
        audioRecord = recorder
        _state.update { it.copy(recording = true, error = null, lastCapturedFile = target) }
        recordJob = scope.launch {
            val out = FileOutputStream(target)
            try {
                writeWavHeader(out, sampleRate, 1, 16, 0)
                recorder.startRecording()
                val buffer = ShortArray(1024)
                val byteBuf = ByteArray(buffer.size * 2)
                while (isActive) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val s = buffer[i].toInt()
                            sumSq += (s * s).toDouble()
                            byteBuf[i * 2] = (s and 0xFF).toByte()
                            byteBuf[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                        }
                        val rms = kotlin.math.sqrt(sumSq / read).toFloat() / Short.MAX_VALUE
                        out.write(byteBuf, 0, read * 2)
                        _state.update { it.copy(rms = rms.coerceIn(0f, 1f)) }
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Capture failed: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                runCatching { out.flush(); out.close() }
                // Back-patch the data length now the total is known.
                runCatching { patchWavLengths(target, sampleRate) }
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                if (audioRecord === recorder) audioRecord = null
            }
        }
        return true
    }

    /**
     * Stop capturing; the WAV at [State.lastCapturedFile] is complete afterwards.
     * IMP-147: only [AudioRecord.stop] here (it unblocks the blocked `read`),
     * then cancel the job — the record loop's `finally` is the sole
     * stop/release owner, so this never releases under an in-flight read
     * (native AudioHAL use-after-release) and never double-releases.
     */
    fun stopCapture() {
        audioRecord?.let { runCatching { it.stop() } }
        recordJob?.cancel()
        recordJob = null
        _state.update { it.copy(recording = false, rms = 0f) }
    }

    /** Play a captured WAV file (P169). Honest error when the file is absent. */
    fun playFile(file: File) {
        if (!file.isFile || file.length() == 0L) {
            _state.update { it.copy(error = "No recording file to play: ${file.name}") }
            return
        }
        stopPlayback()
        if (file.length() <= 44L) {
            _state.update { it.copy(error = "Recording has no readable PCM data.") }
            return
        }
        playJob = scope.launch {
            val track = try {
                val minBuffer = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                )
                // Modern AudioAttributes/AudioFormat ctor; the legacy
                // AudioTrack(streamType, ...) ctor is deprecated in API 36.
                // Legacy stream type VOICE_CALL is preserved via setLegacyStreamType.
                val attrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setLegacyStreamType(android.media.AudioManager.STREAM_VOICE_CALL)
                    .build()
                val format = android.media.AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
                AudioTrack(
                    attrs, format,
                    maxOf(minBuffer, 4096), AudioTrack.MODE_STREAM, 0,
                )
            } catch (e: Exception) {
                _state.update { it.copy(error = "Playback init failed: ${e.message ?: e.javaClass.simpleName}") }
                return@launch
            }
            audioTrack = track
            _state.update { it.copy(playing = true, error = null) }
            try {
                track.play()
                val chunk = 4096
                val buf = ByteArray(chunk)
                FileInputStream(file).use { input ->
                    var toSkip = 44L
                    while (toSkip > 0) {
                        val skipped = input.skip(toSkip)
                        if (skipped <= 0) break
                        toSkip -= skipped
                    }
                    while (isActive) {
                        val read = input.read(buf)
                        if (read < 0) break
                        var offset = 0
                        while (offset < read && isActive) {
                            val n = track.write(buf, offset, read - offset)
                            if (n > 0) offset += n else break
                        }
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Playback failed: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
                if (audioTrack === track) audioTrack = null
                _state.update { it.copy(playing = false) }
            }
        }
    }

    fun stopPlayback() {
        playJob?.cancel()
        playJob = null
        audioTrack?.let { runCatching { it.stop() }; runCatching { it.release() } }
        audioTrack = null
        _state.update { it.copy(playing = false) }
    }

    /** DTMF tone for one dialled digit via [ToneGenerator] (P165). Unknown digits are a strict no-op. */
    fun playDtmf(digit: Char) {
        val tone = when (digit) {
            '1' -> ToneGenerator.TONE_DTMF_1
            '2' -> ToneGenerator.TONE_DTMF_2
            '3' -> ToneGenerator.TONE_DTMF_3
            '4' -> ToneGenerator.TONE_DTMF_4
            '5' -> ToneGenerator.TONE_DTMF_5
            '6' -> ToneGenerator.TONE_DTMF_6
            '7' -> ToneGenerator.TONE_DTMF_7
            '8' -> ToneGenerator.TONE_DTMF_8
            '9' -> ToneGenerator.TONE_DTMF_9
            '0' -> ToneGenerator.TONE_DTMF_0
            '*' -> ToneGenerator.TONE_DTMF_S
            '#' -> ToneGenerator.TONE_DTMF_P
            else -> return
        }
        val gen = toneGenerator ?: try {
            // STREAM_DTMF is the ToneGenerator stream type for DTMF tones.
            ToneGenerator(android.media.AudioManager.STREAM_DTMF, 80).also { toneGenerator = it }
        } catch (e: Exception) {
            _state.update { it.copy(error = "DTMF unavailable: ${e.message ?: e.javaClass.simpleName}") }
            return
        }
        runCatching { gen.startTone(tone, 150) }
            .onFailure { _state.update { s -> s.copy(error = "DTMF failed: ${it.message ?: it.javaClass.simpleName}") } }
    }

    fun release() {
        stopCapture()
        stopPlayback()
        toneGenerator?.let { runCatching { it.release() } }
        toneGenerator = null
        scope.cancel()
    }

    companion object {
        const val SAMPLE_RATE = 16000

        /** RMS of a PCM16 mono buffer in 0..1 (pure; used by meters and tests). */
        fun rmsOf(samples: ShortArray): Float {
            if (samples.isEmpty()) return 0f
            var sumSq = 0.0
            for (s in samples) { val v = s.toInt(); sumSq += (v * v).toDouble() }
            return (kotlin.math.sqrt(sumSq / samples.size) / Short.MAX_VALUE).toFloat().coerceIn(0f, 1f)
        }
    }
}

// ---------------------------------------------------------------------------
// Minimal WAV read/write (44-byte header, PCM16 mono) — no new deps.
// ---------------------------------------------------------------------------

private fun writeWavHeader(out: FileOutputStream, sampleRate: Int, channels: Int, bits: Int, dataLength: Int) {
    val header = ByteArray(44)
    val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    buf.put("RIFF".toByteArray(Charsets.US_ASCII))
    buf.putInt(36 + dataLength)
    buf.put("WAVE".toByteArray(Charsets.US_ASCII))
    buf.put("fmt ".toByteArray(Charsets.US_ASCII))
    buf.putInt(16) // fmt chunk size
    buf.putShort(1) // PCM
    buf.putShort(channels.toShort())
    buf.putInt(sampleRate)
    buf.putInt(sampleRate * channels * bits / 8) // byte rate
    buf.putShort((channels * bits / 8).toShort()) // block align
    buf.putShort(bits.toShort())
    buf.put("data".toByteArray(Charsets.US_ASCII))
    buf.putInt(dataLength)
    out.write(header)
}

private fun patchWavLengths(file: File, sampleRate: Int) {
    val dataLength = (file.length() - 44).coerceAtLeast(0)
    // File.randomAccess() does not exist in Kotlin stdlib/Java; use RandomAccessFile directly.
    RandomAccessFile(file, "rw").use { raf ->
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        raf.seek(4); buf.putInt(36 + dataLength.toInt()).rewind(); raf.write(buf.array())
        raf.seek(40); buf.putInt(dataLength.toInt()).rewind(); raf.write(buf.array())
    }
}
