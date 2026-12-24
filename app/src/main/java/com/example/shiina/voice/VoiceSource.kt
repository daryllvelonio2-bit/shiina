package com.example.shiina.voice

import android.content.Context
import com.example.shiina.setup.VoiceInputController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * STT selection routing — the unified `SpeechInputRouter` (IMP-090): one
 * seam resolves the persisted speech-input choice
 * ([VoicePrefs.getSpeechInputChoice]) to a session start/stop pair shared
 * by Chat (hold-to-talk + hands-free), the Capsule, and Voice Call.
 *
 * - `off` → no session ([UnavailableSession]): hosts must show the mic
 *   disabled/off instead of starting anything.
 * - `system` (default) → the phone recognizer ([VoiceInputController]).
 * - `pack:<name>` → the selected offline pack ([SherpaOfflineStt] via
 *   `SherpaModelCache`): record PCM via [VendorMicRecorder], transcribe
 *   on release. The pack named by the choice wins; the legacy enabled-pack
 *   marker is only a fallback when the choice names no pack.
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
        /** Pack folder named by the speech-input choice (`pack:<name>`), if any. */
        private val packName: String? = null,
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
                runCatching { transcribePack(context, pcm, packName) }
                    .fold(
                        onSuccess = { text ->
                            if (text.isBlank()) {
                                onError(IllegalStateException("No speech heard. Hold the mic and talk."))
                            } else {
                                onFinal(text.trim())
                            }
                        },
                        onFailure = onError,
                    )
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

    /**
     * IMP-090: true when the persisted speech-input choice is Off — hosts
     * disable the mic (and never start a session) instead of silently
     * recording nothing. Read fresh from prefs on every call so flipping
     * the choice in Speech input applies without recreating the host.
     */
    fun isMicDisabled(context: Context): Boolean =
        VoicePrefs.getSpeechInputChoice(context) == VoicePrefs.SPEECH_INPUT_OFF

    /**
     * IMP-090: the pure dispatch decision behind [session] — which backend
     * a persisted choice resolves to. Kept Android-free (choice string in,
     * backend enum out) so the routing table is unit-testable on the JVM:
     * `off` → [Backend.OFF], `pack:<name>` → [Backend.PACK], `stt:<id>` →
     * [Backend.VENDOR], anything else (incl. blank/corrupt) → [Backend.SYSTEM].
     */
    enum class Backend { OFF, SYSTEM, PACK, VENDOR }

    fun backendFor(choice: String): Backend = when {
        choice == VoicePrefs.SPEECH_INPUT_OFF -> Backend.OFF
        choice.startsWith(VoicePrefs.SPEECH_INPUT_PACK_PREFIX) &&
            choice.removePrefix(VoicePrefs.SPEECH_INPUT_PACK_PREFIX).isNotBlank() -> Backend.PACK
        choice.startsWith(VoicePrefs.SPEECH_INPUT_SERVICE_PREFIX) &&
            choice.removePrefix(VoicePrefs.SPEECH_INPUT_SERVICE_PREFIX).isNotBlank() -> Backend.VENDOR
        else -> Backend.SYSTEM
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
                    VoicePrefs.speechInputPack(context),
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

/**
 * IMP-090: transcribe [pcm] with the speech-input pack selected by the
 * user. The pack named by the persisted `pack:<name>` choice wins; when
 * the choice names none (or that pack is gone), fall back to the legacy
 * enabled-pack marker — the same enable marker Speech input keeps in
 * step when a pack is picked. Always the warm-cached
 * [SherpaModelCache] recognizer, never a per-utterance reload.
 */
internal suspend fun transcribePack(context: Context, pcm: ShortArray, packName: String?): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val name = packName?.takeIf { it.isNotBlank() }
            ?: VoicePacksStore.enabledPackName(context)
            ?: error("No on-device voice pack is selected - pick one in Speech input first.")
        val packDir = java.io.File(VoicePacksStore.root(context), name)
        SherpaModelCache.get(packDir).transcribe(pcm)
    }

/** IMP-090: the unified speech-input router is [VoiceSource] (see its KDoc). */
typealias SpeechInputRouter = VoiceSource
