package com.example.shiina.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionService

/**
 * Honest [RecognitionService] stub (P235).
 *
 * Shiina registers this so the system has a recognizer to point at, but this
 * build ships NO speech-to-text engine behind it: every listening request is
 * answered immediately with an error via the callback — no audio is recorded,
 * no transcript is invented, and support checks report not-supported rather
 * than a fake yes (the support callback is answered with `onError`).
 *
 * BLOCKED (named, not faked): a real recognizer needs an engine — either the
 * platform on-device recognizer through the host's VoiceInputController path
 * (in-app only, not a RecognitionService bridge), or a configured vendor STT
 * endpoint (VoicePrefs vendor configs) with a streaming client. Wiring
 * either into this service is host work outside this wave; until then this
 * stub's error is the truthful answer and callers (including our own voice
 * UI) must not route through it expecting text.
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

    override fun onStopListening(callback: Callback) {
        runCatching { callback.error(ERROR_NOT_WIRED) }
    }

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
