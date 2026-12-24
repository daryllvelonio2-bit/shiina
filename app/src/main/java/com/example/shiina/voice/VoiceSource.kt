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
 *
 * IMP-059: with the "Fall back for speech to text" preference on
 * ([VoicePrefs.getFallbackStt]), a vendor/pack session that errors settles
 * once through the phone recognizer; the error is still reported first.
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

    /**
     * IMP-059 fallback: a vendor/pack session that errors before producing
     * a final transcript retries once through the phone recognizer
     * ([SystemSession]) when the fallback preference is on. The error is
     * still reported to the caller first — the retry is additive, never a
     * silent swallow — and only a started (non-cancelled) session retries.
     */
    private class FallbackVendorSession(
        private val inner: Session,
        private val system: Session,
        private val fallBack: () -> Boolean,
        private val onError: (Throwable) -> Unit,
    ) : Session {
        @Volatile private var started = false
        @Volatile private var settled = false
        override fun start() {
            started = true
            inner.start()
        }
        override fun stop() = inner.stop()
        override fun cancel() {
            started = false
            settled = true
            inner.cancel()
        }
        fun onFailure(error: Throwable) {
            if (!started || settled) return
            settled = true
            onError(error)
            if (fallBack()) system.start()
        }
        fun onSuccess() {
            settled = true
        }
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
            VoicePrefs.speechInputPack(context) != null -> {
                // IMP-059: pack failure -> phone recognizer (fallback pref on).
                var packSession: FallbackVendorSession? = null
                val pack = PackSession(
                    context,
                    onFinal = { text -> packSession?.onSuccess(); onFinal(text) },
                    onError = { error -> packSession?.onFailure(error) },
                )
                FallbackVendorSession(pack, SystemSession(system), { VoicePrefs.getFallbackStt(context) }, onError)
                    .also { packSession = it }
            }
            VoicePrefs.speechInputService(context) != null -> {
                // IMP-059: vendor failure -> phone recognizer (fallback pref on).
                var vendorSession: FallbackVendorSession? = null
                val vendor = VendorSession(
                    vendorSttSession(
                        VoicePrefs.speechInputService(context)!!,
                        VendorAsrCallbacks(
                            onPartial = { stable, tail -> onPartial(stable + tail) },
                            onFinal = { text -> vendorSession?.onSuccess(); onFinal(text) },
                            onError = { error -> vendorSession?.onFailure(error) },
                        ),
                    ),
                )
                FallbackVendorSession(vendor, SystemSession(system), { VoicePrefs.getFallbackStt(context) }, onError)
                    .also { vendorSession = it }
            }
            else -> SystemSession(system)
        }
    }
}
