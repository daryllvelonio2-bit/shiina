package com.example.shiina.setup

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * Live voice-input state for hold-to-talk (P151/A20, P154).
 *
 * [amplitude] is the real RMS level from the recognizer (0f..1f), [partialText]
 * the live partial transcript, [finalText] the settled final transcript, [error]
 * the recognizer's honest error message/code when recognition failed, and
 * [onDevice] true only when the device really reported on-device recognition
 * (API 33+). Nothing here is synthesized: when the recognizer produces no words
 * the text stays empty and the error is shown instead.
 */
data class VoiceUiState(
    val listening: Boolean = false,
    val partialText: String = "",
    val finalText: String = "",
    val amplitude: Float = 0f,
    val error: String? = null,
    val onDevice: Boolean = false,
    /** True once a check showed this device offers no on-device recognizer. */
    val onDeviceAvailable: Boolean? = null,
)

/**
 * Real speech-to-text over [android.speech.SpeechRecognizer] (P151/A20).
 *
 * This controller is the System backend of the unified speech-input
 * router (IMP-090): Chat, Capsule, and Voice Call reach it only through
 * `VoiceSource.session(...)`, which dispatches on
 * `VoicePrefs.getSpeechInputChoice` — Off (no session), System (this
 * controller), `pack:<name>` (offline Sherpa pack), or `stt:<id>`
 * (vendor session). Direct [start] calls bypass that choice, so hosts
 * must not call this controller directly for user dictation.
 *
 * One recognizer is created lazily on first use and reused; [start] begins a
 * listening session, [stop] ends it keeping the last final transcript in
 * [state] so the caller decides what to do with it (put it in the draft, or
 * send it). Errors surface in [VoiceUiState.error] verbatim-ish (code + text);
 * the controller never invents transcript text.
 *
 * Reusable from any Compose host (the chat composer's hold-to-talk and a
 * future ChatScreen mic): create with a Context, collect [state], call
 * [start]/[stop], and drive the RECORD_AUDIO permission through
 * [needsPermission]/[hasPermission] or the host's own launcher.
 *
 * The "on-device · offline" label is honest: [VoiceUiState.onDevice] is set
 * from `SpeechRecognizer.isOnDeviceRecognitionAvailable` (API 33+) and the
 * network-required extra; on older devices it stays false and the UI must not
 * claim offline recognition.
 */
class VoiceInputController(private val context: Context) {

    private val appContext: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(VoiceUiState(onDeviceAvailable = onDeviceAvailable()))
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    /**
     * IMP-177: invoked when the platform recognizer reports the beginning of
     * speech (onBeginningOfSpeech). Hosts use it for barge-in while a
     * hands-free system-recognizer session is listening over TTS.
     */
    @Volatile
    var onSpeechStart: (() -> Unit)? = null

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun needsPermission(): Boolean = !hasPermission()

    /**
     * Whether this device reports an on-device recognizer (API 33+:
     * `SpeechRecognizer.isOnDeviceRecognitionAvailable`). Null below API 33,
     * where the API does not exist: the UI must then not claim "offline".
     */
    fun onDeviceAvailable(): Boolean? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrNull()
        } else {
            null
        }

    /** True when the platform recognizer service resolves at all. */
    fun isAvailable(): Boolean = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)

    /**
     * The recognizer to talk to. When Shiina itself is the system-default
     * recognition service (the user picked Shiina as the default assistant,
     * which also swaps the default recognizer to our placeholder
     * `ShiinaRecognitionService`, Shiina-parity), the default would answer
     * every request with `ERROR_CLIENT` — so name the first other exported
     * recognition service instead (Shiina `SystemSpeech` skip-default rule).
     * No other service registered: fall back to the default and let its
     * honest error surface in [VoiceUiState.error].
     */
    private fun createRecognizer(): SpeechRecognizer {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val defaultIsSelf = runCatching {
                Settings.Secure.getString(appContext.contentResolver, "voice_recognition_service")
                    ?.let(ComponentName::unflattenFromString)?.packageName == appContext.packageName
            }.getOrDefault(false)
            if (defaultIsSelf) {
                val other = runCatching {
                    appContext.packageManager.queryIntentServices(
                        Intent(RecognitionService.SERVICE_INTERFACE), 0,
                    ).firstOrNull {
                        it.serviceInfo.packageName != appContext.packageName && it.serviceInfo.exported
                    }
                }.getOrNull()
                if (other != null) {
                    return SpeechRecognizer.createSpeechRecognizer(
                        appContext,
                        ComponentName(other.serviceInfo.packageName, other.serviceInfo.name),
                    )
                }
            }
        }
        return SpeechRecognizer.createSpeechRecognizer(appContext)
    }

    /**
     * Begin listening. No-op when already listening, when RECORD_AUDIO is not
     * granted (the honest denied state is published instead of silently
     * recording nothing), or when no recognizer service exists.
     *
     * Must be called on the main thread (SpeechRecognizer requires it); calls
     * from elsewhere are posted to the main handler.
     */
    fun start(locale: Locale = Locale.getDefault()) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { start(locale) }
            return
        }
        if (listening) return
        if (needsPermission()) {
            _state.update { it.copy(listening = false, error = "Microphone permission is off — allow it to talk.") }
            return
        }
        if (!isAvailable()) {
            _state.update { it.copy(listening = false, error = "No speech recognizer on this device.") }
            return
        }
        val rec = recognizer ?: createRecognizer().also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        val onDevice = onDeviceAvailable() == true
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Ask for on-device recognition when the device offers it; when it
            // does not, leave the default (network) path and label honestly.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && onDevice) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }
        listening = true
        _state.value = VoiceUiState(
            listening = true,
            onDevice = onDevice,
            onDeviceAvailable = onDeviceAvailable(),
        )
        runCatching { rec.startListening(intent) }.onFailure { e ->
            listening = false
            _state.update { it.copy(listening = false, error = "Could not start listening: ${e.message ?: e.javaClass.simpleName}") }
        }
    }

    /**
     * Stop the current session. The final transcript (possibly empty) stays in
     * [VoiceUiState.finalText]; [VoiceUiState.partialText] is cleared. The
     * caller reads [state] and decides: draft it, send it, or drop it (cancel).
     */
    fun stop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { stop() }
            return
        }
        val rec = recognizer ?: return
        if (!listening) return
        listening = false
        runCatching { rec.stopListening() }
        _state.update { s -> s.copy(listening = false, partialText = "", amplitude = 0f) }
    }

    /**
     * IMP-090: publish a routed-session error (pack/vendor backend) into
     * [state] so hosts that only watch the system controller's flow still
     * show the failure instead of spinning silently. Does not touch any
     * live recognizer session.
     */
    fun publishRouterError(message: String) {
        _state.update { it.copy(listening = false, amplitude = 0f, partialText = "", error = message) }
    }

    /** Cancel and discard: recognizer cancelled, transcript cleared. */
    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { cancel() }
            return
        }
        listening = false
        runCatching { recognizer?.cancel() }
        _state.value = VoiceUiState(onDeviceAvailable = onDeviceAvailable())
    }

    /** Release the recognizer. Call when the owner (screen/activity) goes away for good. */
    fun destroy() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { destroy() }
            return
        }
        listening = false
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    // ------------------------------------------------------------ hands-free VAD (IMP-177)

    /**
     * Wire hands-free dictation into this controller's session lifecycle:
     * SpeechStart from the streaming VAD publishes barge-in
     * ([onBargeIn]) and SpeechEnd publishes the endpointed utterance
     * ([onUtteranceEnd], with the capture's PCM). The recognizer itself
     * stays push-to-talk owned by the caller; this seam only publishes
     * VAD state so hosts (chat composer, capsule, voice call) share one
     * hands-free contract.
     *
     * Barge-in wiring (IMP-177): [onBargeIn] fires on EVERY SpeechStart
     * while the capture runs — it is the host's job to gate it on live
     * playback (the shared `shouldBargeIn` pure gate: hands-free on,
     * barge-in pref on, TTS speaking/streaming) before stopping TTS.
     * This controller's [onSpeechStart] hook is the system-recognizer
     * twin of the same event; hosts set exactly one of the two per path
     * (VAD capture for pack/vendor, [onSpeechStart] for system) so a
     * barge-in never double-fires.
     */
    fun attachHandsFree(
        config: com.example.shiina.voice.SileroVadDetector.VadConfig =
            com.example.shiina.voice.SileroVadDetector.VadConfig(),
        onBargeIn: () -> Unit = {},
        onUtteranceEnd: (ShortArray) -> Unit = {},
    ): com.example.shiina.voice.StreamingVadCapture {
        lateinit var capture: com.example.shiina.voice.StreamingVadCapture
        capture = com.example.shiina.voice.StreamingVadCapture { event ->
            when (event) {
                is com.example.shiina.voice.VadEvent.SpeechStart -> onBargeIn()
                is com.example.shiina.voice.VadEvent.SpeechEnd -> onUtteranceEnd(capture.utterancePcm)
                is com.example.shiina.voice.VadEvent.Level -> Unit
            }
        }
        // Availability is reported honestly: Silero only with a real model file.
        val availability = com.example.shiina.voice.SileroVadLocator.availability(appContext)
        val model = (availability as? com.example.shiina.voice.VadAvailability.Silero)?.modelFile
        if (hasPermission()) capture.start(appContext, sileroModel = model, config = config)
        return capture
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() {
            onSpeechStart?.invoke()
        }
        override fun onRmsChanged(rmsdB: Float) {
            // Real recognizer RMS (roughly -2..10 dB). Map to 0..1 honestly:
            // silence stays near the floor, loud speech near the top. No fake bars.
            val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _state.update { it.copy(amplitude = level) }
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            _state.update { it.copy(amplitude = 0f) }
        }
        override fun onError(error: Int) {
            listening = false
            val text = errorText(error)
            _state.update { s ->
                s.copy(
                    listening = false,
                    amplitude = 0f,
                    partialText = "",
                    error = text,
                )
            }
        }
        override fun onResults(results: Bundle?) {
            listening = false
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            _state.update { s ->
                s.copy(
                    listening = false,
                    amplitude = 0f,
                    partialText = "",
                    finalText = text,
                    error = if (text.isBlank()) s.error else null,
                )
            }
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (text.isNotEmpty()) _state.update { it.copy(partialText = text) }
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        /** Real recognizer error codes, in the platform's own words. */
        fun errorText(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timed out while recognizing speech."
            SpeechRecognizer.ERROR_NETWORK -> "No network connection for speech recognition."
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
            SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error."
            SpeechRecognizer.ERROR_CLIENT -> "Speech recognition client error."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard. Hold the mic and talk."
            SpeechRecognizer.ERROR_NO_MATCH -> "I didn't catch that. Try again."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The recognizer is busy. Try again."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is missing."
            else -> "Speech recognition isn't available ($error)."
        }
    }
}
