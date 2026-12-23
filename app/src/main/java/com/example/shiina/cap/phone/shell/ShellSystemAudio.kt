package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Records the sound the phone is playing (system audio), as shell. First tries AudioPlaybackCapture (needs a MediaProjection: shell asks the
 * media_projection service itself, no prompt), sound still comes out of the speaker normally; falls back to REMOTE_SUBMIX when unavailable (the speaker may be silent while recording).
 * Output WAV (44.1 kHz, stereo, 16-bit) is written to a pipe and closed when the duration elapses. Audio from apps that disallow capture (allowAudioPlaybackCapture=false) cannot be recorded.
 */
@SuppressLint("PrivateApi", "MissingPermission")
internal class ShellSystemAudio(private val context: Context) {
    /** Returns [pipe read end, info]: info's source is playback_capture or submix. Throws if it cannot be opened. */
    fun open(seconds: Int): Pair<ParcelFileDescriptor, Bundle> {
        val secs = seconds.coerceIn(1, MAX_SECONDS)
        var source = "playback_capture"
        val record = runCatching { playbackCapture() }.getOrElse { e ->
            DiagLog.warn(TAG, "playback capture unavailable, trying submix", e)
            source = "submix"
            submix()
        }
        check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord did not initialize." }
        val pipe = ParcelFileDescriptor.createPipe()
        thread(name = "shiina-system-audio", isDaemon = true) {
            val total = secs * RATE * FRAME
            try {
                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).buffered()).use { out ->
                    out.write(header(total))
                    record.startRecording()
                    val buf = ByteArray(RATE / 10 * FRAME)
                    var left = total
                    while (left > 0) {
                        val n = record.read(buf, 0, minOf(buf.size, left))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        left -= n
                    }
                    // Did not record fully (read error): pad with silence; the length written in the header still matches.
                    while (left > 0) { val n = minOf(buf.size, left); buf.fill(0, 0, n); out.write(buf, 0, n); left -= n }
                }
            } catch (t: Throwable) {
                DiagLog.warn(TAG, "system audio capture stopped", t)
            } finally {
                runCatching { record.stop() }
                record.release()
                projection?.let { runCatching { it.stop() } }
                projection = null
            }
        }
        return pipe[0] to Bundle().apply { putString("source", source); putInt("seconds", secs) }
    }

    private var projection: MediaProjection? = null

    private fun format() = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()

    private fun bufferSize() = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT), RATE / 5 * FRAME)

    private fun playbackCapture(): AudioRecord {
        val sm = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "media_projection") as IBinder
        val mgr = Class.forName("android.media.projection.IMediaProjectionManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, sm)
        val create = mgr.javaClass.methods.first { it.name == "createProjection" }
        // (uid, package, type=TYPE_SCREEN_CAPTURE 0, permanentGrant=false); some versions add a displayId parameter.
        val args: Array<Any?> = when (create.parameterTypes.size) {
            4 -> arrayOf(android.os.Process.myUid(), ShellContext.SHELL_PACKAGE, 0, false)
            5 -> arrayOf(android.os.Process.myUid(), ShellContext.SHELL_PACKAGE, 0, false, 0)
            else -> error("Unknown createProjection signature")
        }
        val impl = create.invoke(mgr, *args)
        val implClass = Class.forName("android.media.projection.IMediaProjection")
        val ctor = MediaProjection::class.java.declaredConstructors.first { c ->
            c.parameterTypes.size >= 2 && c.parameterTypes[0] == Context::class.java && c.parameterTypes[1] == implClass
        }.apply { isAccessible = true }
        val p = (if (ctor.parameterTypes.size == 2) ctor.newInstance(context, impl) else ctor.newInstance(context, impl, null)) as MediaProjection
        projection = p
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        return AudioRecord.Builder().apply {
            if (Build.VERSION.SDK_INT >= 31) setContext(context)
            setAudioFormat(format()); setBufferSizeInBytes(bufferSize()); setAudioPlaybackCaptureConfig(config)
        }.build()
    }

    private fun submix(): AudioRecord = AudioRecord.Builder().apply {
        if (Build.VERSION.SDK_INT >= 31) setContext(context)
        setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX); setAudioFormat(format()); setBufferSizeInBytes(bufferSize())
    }.build()

    private fun header(dataBytes: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVE".toByteArray())
        put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(2); putInt(RATE); putInt(RATE * FRAME); putShort(FRAME.toShort()); putShort(16)
        put("data".toByteArray()); putInt(dataBytes)
    }.array()

    companion object {
        private const val TAG = "ShiinaSystemAudio"
        const val RATE = 44_100
        const val FRAME = 4
        const val MAX_SECONDS = 600
    }
}
