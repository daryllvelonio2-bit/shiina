package com.example.shiina.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionService

/**
 * Placeholder [RecognitionService] (P235, Shiina shape verbatim).
 *
 * Android only lists an app as a selectable default assistant when it also
 * registers a recognition service, so Shiina registers this one — and, like
 * Shiina's, it intentionally serves no recognition for other apps: every
 * listening request is answered immediately with `ERROR_CLIENT`, no audio is
 * recorded, no transcript is invented, and support checks report the error
 * rather than a fake yes.
 *
 * Shiina's own voice input never routes through this service:
 * `setup/VoiceInputController` speaks to the system `SpeechRecognizer` and,
 * when Shiina itself is the system-default recognizer, names a non-Shiina
 * service instead (see its `createRecognizer`). Vendor STT in `voice/` is
 * likewise in-app only. The manifest full name is load-bearing (system
 * settings store it) — do not rename.
 */
class ShiinaRecognitionService : RecognitionService() {

    /** The honest unsupported line shown wherever this stub is surfaced. */
    companion object {
        const val UNSUPPORTED_MESSAGE =
            "No speech recognition engine is wired in Shiina yet — this service cannot transcribe audio."

        /** True when a host has registered a real recognizer behind this stub; false in this build. */
        @Volatile
        var engineWired: Boolean = false
            private set

        /** Host hook: flip to true only when a real engine is actually answering. */
        fun markEngineWired(wired: Boolean) {
            engineWired = wired
        }

        /** Error code reported to callers: the recognizer was asked but cannot serve (no engine). */
        const val ERROR_NOT_WIRED = android.speech.SpeechRecognizer.ERROR_CLIENT
    }

    override fun onStartListening(recognizerIntent: Intent, callback: Callback) {
        // No engine is wired in this build (see class note): fail honestly
        // instead of recording audio we cannot transcribe. The callback
        // throws RemoteException by contract; runCatching keeps a dead
        // caller from crashing the service.
        runCatching { callback.error(ERROR_NOT_WIRED) }
    }

    override fun onCancel(callback: Callback) {
        // Nothing was started (see above); cancelling is a no-op by contract.
    }

    override fun onStopListening(callback: Callback) = Unit

    override fun onCheckRecognitionSupport(
        recognizerIntent: Intent,
        supportCallback: SupportCallback,
    ) {
        // No engine: report the error honestly. onSupportResult would claim
        // support for languages this stub cannot actually recognize.
        runCatching { supportCallback.onError(ERROR_NOT_WIRED) }
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    // Bundle is referenced so a future engine reads recognizerIntent extras
    // through one place; kept unused-but-documented rather than deleted.
    @Suppress("unused")
    private fun describeRequest(args: Bundle?): String = args?.keySet()?.joinToString().orEmpty()
}
