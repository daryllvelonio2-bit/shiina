package com.example.shiina.voice

import android.content.Context
import com.example.shiina.settings.TtsEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Read-replies-aloud gate (P157) over the existing [TtsEngine].
 *
 * The host calls [speak] for every assistant reply (or only for replies it
 * chooses to read); nothing is spoken unless the persisted preference
 * ("Read every answer aloud", off by default) is on. [stop] halts playback
 * immediately. Rate/pitch/voice persisted in [VoicePrefs] are applied via
 * [TtsEngine.setVoiceParams] before each utterance.
 */
class ReadAloudController(context: Context) {
    private val appContext: Context = context.applicationContext

    // Lazy: constructing this controller (chat state does so eagerly) must
    // not create the platform TTS engine while read-aloud is off.
    private val tts: TtsEngine by lazy { TtsEngine(appContext) }
    private var ttsCreated = false

    private val _speaking = MutableStateFlow(false)
    /** True while the underlying engine reports it is speaking. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** Current persisted on/off state. */
    fun enabled(): Boolean = VoicePrefs.getReadAloud(appContext)

    /**
     * Speak [text] when read-aloud is on. Blank text is ignored; when the
     * preference is off this is a strict no-op (the engine is not even
     * created, so no engine-init side effect leaks).
     */
    fun speak(text: String) {
        if (text.isBlank()) return
        if (!enabled()) return
        ttsCreated = true
        tts.setVoiceParams(
            voiceName = com.example.shiina.voice.VoicePrefs.getVoiceName(appContext),
            rate = VoicePrefs.getRate(appContext),
            pitch = VoicePrefs.getPitch(appContext),
        )
        tts.speak(text)
        _speaking.update { true }
    }

    /** Stop speaking now. No-op (never creates the engine) if never spoken. */
    fun stop() {
        if (!ttsCreated) { _speaking.update { false }; return }
        tts.stop()
        _speaking.update { false }
    }

    /** Release the underlying engine. Call when the owner goes away for good. */
    fun shutdown() {
        if (ttsCreated) tts.shutdown()
        _speaking.update { false }
    }

    /** True when the platform TTS reports ready (mirrors the engine state). */
    fun ready(): Boolean = if (ttsCreated) tts.state.value.ready else false
}
