package com.example.shiina.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/** On-device speech state published by [TtsEngine]; nothing here is synthesized. */
data class TtsUiState(
    val ready: Boolean = false,
    val speaking: Boolean = false,
    val engine: String? = null,
    val error: String? = null,
)

/**
 * IMP-178: utterances spoken before the engine finishes initialising, in
 * call order. Held segments are never overwritten by later ones; [drain]
 * hands them out once, in order, and [clear] (barge-in / stop / shutdown)
 * drops them all so stale speech never resumes after an interrupt.
 * Pure JVM logic so the ordering contract is unit-testable without the
 * platform engine.
 */
internal class TtsPendingQueue {
    private val held = ArrayDeque<String>()

    val size: Int get() = held.size

    fun offer(text: String) {
        held += text
    }

    /** All held utterances in call order; the queue is empty afterwards. */
    fun drain(): List<String> {
        val out = held.toList()
        held.clear()
        return out
    }

    fun clear() {
        held.clear()
    }
}

/**
 * Real text-to-speech over the Android [TextToSpeech] engine the user picked
 * in the Voice catalog (A39). The engine is created lazily on first [speak],
 * initialises asynchronously, and the init result lands in [state]: ready only
 * when the platform reports SUCCESS and this package actually owns an engine.
 * [speak] flushes (QUEUE_FLUSH), [stop] halts, [shutdown] releases — call it
 * when the owner goes away. No engine installed → honest error state, never a
 * fake "speaking" claim.
 */
class TtsEngine(context: Context) {
    private val appContext: Context = context.applicationContext

    private val _state = MutableStateFlow(TtsUiState())
    val state: StateFlow<TtsUiState> = _state.asStateFlow()

    private var tts: TextToSpeech? = null
    private var enginePackage: String? = null
    // IMP-178: utterances spoken before init completes, in call order.
    // A single slot dropped every segment but the last when a duplex call
    // streamed several sentences during engine start-up.
    private val pending = TtsPendingQueue()
    private var shutDown = false
    private var voiceName: String? = null
    private var speechRate: Float = 1f
    private var speechPitch: Float = 1f

    private fun applyPersisted() = applyVoiceParams(voiceName, speechRate, speechPitch)

    /** Remember voice/rate/pitch; applied now if ready, else on init. */
    fun setVoiceParams(voiceName: String?, rate: Float, pitch: Float) {
        this.voiceName = voiceName
        speechRate = rate.coerceIn(0.25f, 4f)
        speechPitch = pitch.coerceIn(0.25f, 4f)
        if (_state.value.ready) applyPersisted()
    }

    /** Packages that expose an activity for the TTS data-check intent, sorted. */
    fun installedEngines(): List<String> = DeviceExtras.ttsEngines(appContext)

    /** The persisted default engine ([SettingsPrefs.ttsEngine]), or null for the system default. */
    fun chosenEngine(): String? = SettingsPrefs.getTtsEngine(appContext)

    /**
     * Speak [text] with QUEUE_FLUSH on the chosen engine. Lazily initialises;
     * text given before init completes is spoken once init succeeds, and is
     * dropped (with the error published) when init fails instead.
     */
    fun speak(text: String) {
        if (text.isBlank() || shutDown) return
        if (installedEngines().isEmpty()) {
            _state.update { it.copy(error = "No text-to-speech engine is installed on this phone.") }
            return
        }
        val existing = tts
        if (existing != null && _state.value.ready) {
            speakNow(existing, text)
            return
        }
        pending.offer(text)
        if (existing == null) initEngine()
    }

    /**
     * IMP-178: queue [text] behind whatever is already speaking
     * (QUEUE_ADD) for segmented streaming TTS in duplex calls. Unlike
     * [speak] this never flushes the current sentence. Before init
     * completes the text is held as the pending utterance, queued on ready.
     */
    fun speakQueued(text: String) {
        if (text.isBlank() || shutDown) return
        if (installedEngines().isEmpty()) {
            _state.update { it.copy(error = "No text-to-speech engine is installed on this phone.") }
            return
        }
        val existing = tts
        if (existing != null && _state.value.ready) {
            val result = existing.speak(text, TextToSpeech.QUEUE_ADD, null, "shiina-q-${System.nanoTime()}")
            if (result == TextToSpeech.SUCCESS) {
                _state.update { it.copy(error = null, speaking = true) }
            } else {
                _state.update { it.copy(error = "Text-to-speech refused queued speech ($result).") }
            }
            return
        }
        // IMP-178: hold every queued segment in order — streamed sentences
        // arriving during start-up must all speak, in order, once ready.
        pending.offer(text)
        if (existing == null) initEngine()
    }

    private fun initEngine() {
        val chosen = chosenEngine()?.takeIf { installedEngines().contains(it) }
        val created = if (chosen != null) {
            TextToSpeech(appContext, ::onInit, chosen)
        } else {
            TextToSpeech(appContext, ::onInit)
        }
        tts = created
        enginePackage = runCatching { created.defaultEngine }.getOrNull() ?: chosen
        created.setOnUtteranceProgressListener(progress)
    }

    private fun onInit(status: Int) {
        val engine = tts ?: return
        if (status == TextToSpeech.SUCCESS) {
            _state.update { it.copy(ready = true, engine = enginePackage, error = null) }
            applyPersisted()
            // IMP-178: speak every held segment in order (first flushes,
            // the rest queue behind it) — a cold duplex call must not
            // lose its opening sentences to start-up latency.
            val held = pending.drain()
            held.firstOrNull()?.let { speakNow(engine, it) }
            held.drop(1).forEach { text ->
                runCatching { engine.speak(text, TextToSpeech.QUEUE_ADD, null, "shiina-q-${System.nanoTime()}") }
            }
        } else {
            pending.clear()
            _state.update {
                it.copy(
                    ready = false,
                    speaking = false,
                    error = "Text-to-speech engine failed to start ($status). Install or pick another engine in Voice catalog.",
                )
            }
        }
    }

    private fun speakNow(engine: TextToSpeech, text: String) {
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "shiina-${System.nanoTime()}")
        if (result == TextToSpeech.SUCCESS) {
            _state.update { it.copy(error = null) }
        } else {
            _state.update { it.copy(speaking = false, error = "Text-to-speech engine refused to speak ($result).") }
        }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = _state.update { it.copy(speaking = true) }
        override fun onDone(utteranceId: String?) = _state.update { it.copy(speaking = false) }
        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = _state.update {
            it.copy(speaking = false, error = "Text-to-speech engine reported an error.")
        }
        override fun onError(utteranceId: String?, errorCode: Int) = _state.update {
            it.copy(speaking = false, error = "Text-to-speech engine reported an error ($errorCode).")
        }
    }

    /** Voices the ready engine exposes (name/locale/quality); empty before init. */
    fun voices(): List<android.speech.tts.Voice> =
        runCatching { tts?.voices?.toList().orEmpty() }.getOrDefault(emptyList())

    /** Apply a picked [voice] name plus persisted rate/pitch to the ready engine. */
    fun applyVoiceParams(voiceName: String?, rate: Float, pitch: Float) {
        val engine = tts ?: return
        voiceName?.let { name -> voices().firstOrNull { it.name == name }?.let { engine.voice = it } }
        engine.setSpeechRate(rate.coerceIn(0.25f, 4f))
        engine.setPitch(pitch.coerceIn(0.25f, 4f))
    }

    /** Persisted per-voice params (rate/pitch/voice) for the ready engine. */
    fun applyPersistedParams(voiceName: String?, rate: Float, pitch: Float) = applyVoiceParams(voiceName, rate, pitch)

    /** Stop speaking now; the engine stays initialised for the next [speak]. IMP-178: also drops held segments so a barge-in before init never resumes stale speech. */
    fun stop() {
        pending.clear()
        runCatching { tts?.stop() }
        _state.update { it.copy(speaking = false) }
    }

    /** Release the engine for good. Safe to call more than once. */
    fun shutdown() {
        shutDown = true
        pending.clear()
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        _state.update { it.copy(ready = false, speaking = false) }
    }

    companion object {
        /**
         * Engines installed on this phone, read from PackageManager (real):
         * `TextToSpeech.Engine.ACTION_CHECK_TTS_DATA` activities. [Locale] is
         * accepted for callers that hold the language; the installed list does
         * not depend on it.
         */
        fun installedEngines(context: Context, @Suppress("UNUSED_PARAMETER") locale: Locale? = null): List<String> =
            DeviceExtras.ttsEngines(context.applicationContext)

        /** True when any engine resolves; does not create a [TextToSpeech] instance. */
        fun hasEngine(context: Context): Boolean = installedEngines(context).isNotEmpty()

        /** Intent to the system text-to-speech settings page, for the catalog's honest fallback. */
        fun settingsIntent(): Intent =
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** True when a system activity can answer [settingsIntent]. */
        fun canOpenSettings(context: Context): Boolean =
            runCatching {
                context.packageManager.queryIntentActivities(settingsIntent(), PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
            }.getOrDefault(false)
    }
}
