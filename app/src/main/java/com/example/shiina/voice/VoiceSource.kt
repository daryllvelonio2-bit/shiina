package com.example.shiina.voice

import android.content.Context
import com.example.shiina.setup.VoiceInputController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * STT selection routing (Shiina parity with Mika `VoiceSource`): one seam
 * resolves the persisted speech-input choice to a session start/stop pair
 * for both the composer and the capsule.
 *
 * - `off` → no session (mic disabled surfaces show nothing).
 * - `system` (default) → the phone recognizer ([VoiceInputController]).
 * - `pack:<name>` → offline pack: record PCM via [VendorMicRecorder],
 *   transcribe on release through `transcribeEnabledPack`.
 * - `stt:<id>` → live vendor session ([vendorSttSession]).
 * Unknown/corrupt choices fall back to system — never a dead mic.
 */
object VoiceSource {
    sealed interface Session {
        fun start()
        fun stop()
        fun cancel()
    }

    private class SystemSession(private val controller: VoiceInputController) : Session {
        override fun start() { controller.start() }
        override fun stop() { controller.stop() }
        override fun cancel() { controller.cancel() }
    }

    private class UnavailableSession : Session {
        override fun start() {}
        override fun stop() {}
        override fun cancel() {}
    }

    private class PackSession(
        private val context: Context,
        private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        private val onFinal: (String) -> Unit,
        private val onError: (Throwable) -> Unit,
    ) : Session {
        private val recorder = VendorMicRecorder()
        @Volatile private var collecting = false
        private val buffer = mutableListOf<Short>()

        override fun start() {
            buffer.clear()
            if (!recorder.start()) {
                onError(IllegalStateException("Microphone unavailable"))
                return
            }
            collecting = true
            scope.launch {
                for (chunk in recorder.chunks) {
                    if (!collecting) break
                    synchronized(buffer) { chunk.forEach { buffer.add(it) } }
                }
            }
        }

        override fun stop() {
            collecting = false
            recorder.stop()
            val pcm = synchronized(buffer) { buffer.toShortArray() }
            scope.launch {
                runCatching { transcribeEnabledPack(context, pcm) }
                    .onSuccess(onFinal).onFailure(onError)
            }
        }

        override fun cancel() {
            collecting = false
            recorder.cancel()
            synchronized(buffer) { buffer.clear() }
        }
    }

    private class VendorSession(
        private val session: VendorAsrSession,
    ) : Session {
        override fun start() = session.start()
        override fun stop() = session.release()
        override fun cancel() = session.cancel()
    }

    /** Resolve the persisted choice to a session. [system] is the caller's
     *  existing phone-recognizer controller (composer/capsule share one). */
    fun session(
        context: Context,
        system: VoiceInputController,
        onFinal: (String) -> Unit = {},
        onError: (Throwable) -> Unit = {},
        onPartial: (String) -> Unit = {},
    ): Session {
        val choice = VoicePrefs.getSpeechInputChoice(context)
        return when {
            choice == VoicePrefs.SPEECH_INPUT_OFF -> UnavailableSession()
            VoicePrefs.speechInputPack(context) != null -> PackSession(context, onFinal = onFinal, onError = onError)
            VoicePrefs.speechInputService(context) != null ->
                VendorSession(
                    vendorSttSession(
                        VoicePrefs.speechInputService(context)!!,
                        VendorAsrCallbacks(
                            onPartial = { stable, tail -> onPartial(stable + tail) },
                            onFinal = onFinal,
                            onError = onError,
                        ),
                    ),
                )
            else -> SystemSession(system)
        }
    }
}
