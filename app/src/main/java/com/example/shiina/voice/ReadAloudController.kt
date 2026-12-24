package com.example.shiina.voice

import android.content.Context
import com.example.shiina.settings.TtsEngine
import com.example.shiina.settings.TtsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Read-replies-aloud gate (P157 over the existing [TtsEngine]; M19 added the
 * provider path).
 *
 * The host calls [speak] for every assistant reply (or only for replies it
 * chooses to read); nothing is spoken unless a voice is picked (the
 * `read_aloud_target` master switch is not `off`) *and* "Read every answer
 * aloud" (`auto_read_replies`, off by default) is on (IMP-058 split).
 * [stop] halts playback
 * immediately. Rate/pitch/voice persisted in [VoicePrefs] are applied via
 * [TtsEngine.setVoiceParams] before each utterance.
 *
 * Since M19 the persisted read-aloud target picks the voice:
 * - the phone's own engine ([VoicePrefs.READ_ALOUD_SYSTEM]) reads one cleaned
 *   utterance through [TtsEngine] — the platform engine has no request length
 *   cap, so nothing is truncated and no toggles exist for streaming or saving
 *   audio;
 * - a saved custom text-to-speech service is read by [ReadAloudPlayer], which
 *   segments the reply with [splitForSpeech] and synthesises the next segment
 *   while the current one plays, and can pause. Its progress and failures are
 *   published on [playback]/[progress]/[error].
 *
 * [read] is the page's own play button: it reads regardless of the master
 * switch, because the user asked for it explicitly on that page.
 */
class ReadAloudController(context: Context) {
    private val appContext: Context = context.applicationContext

    // Lazy: constructing this controller (chat state does so eagerly) must
    // not create the platform TTS engine while read-aloud is off.
    private val tts: TtsEngine by lazy { TtsEngine(appContext) }
    private var ttsCreated = false

    // Lazy as well; constructing the player allocates nothing until it plays.
    // One cached instance per controller (IMP-058): `playback`/`progress`
    // read through this lazy delegate, so every observer shares the same
    // player flows for the controller's life — including after `stop()`.
    private val player: ReadAloudPlayer by lazy { ReadAloudPlayer(appContext) }

    /**
     * The phone engine's own state (ready/speaking/error) straight from the
     * single [TtsEngine] this controller owns (IMP-058). The read-aloud page
     * used to construct a second private engine, so its `speaking`/`ready`
     * never reflected reads started here and Stop stayed disabled while
     * speaking. The engine is only created on first use (see [tts]); the
     * flow is read through the lazy engine on each access, so a page that
     * collects it before first use still observes the real engine's state
     * once created — a not-yet-created engine reports the default (not
     * ready, not speaking). Reading this property does create the engine
     * object (no platform engine starts until it speaks).
     */
    val engineState: StateFlow<TtsUiState> get() = tts.state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var reading: Job? = null

    private val _speaking = MutableStateFlow(false)
    /** True while the underlying engine reports it is speaking. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    /** Last failure on the provider path (the phone engine reports through its own state). */
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Provider-path playback state; stays [ReadAloudPlayback.Idle] while the phone engine is the target. */
    val playback: StateFlow<ReadAloudPlayback> get() = player.state

    /** Provider-path segment progress (1-based index out of total; 0/0 when idle). */
    val progress: StateFlow<ReadAloudProgress> get() = player.progress

    /**
     * Current persisted on/off state (IMP-058): the master switch only —
     * true when a read-aloud voice is picked, i.e. the target is not `off`.
     * Gates `speak`/`speakStreaming` together with [autoReadReplies] below;
     * `read` (the page's explicit play button) ignores both.
     */
    fun enabled(): Boolean = VoicePrefs.getReadAloudTarget(appContext) != VoicePrefs.READ_ALOUD_OFF

    /** "Read every answer aloud" (IMP-058): automatic settled-reply reads. Independent of the `off` master switch. */
    fun autoReadReplies(): Boolean = VoicePrefs.getAutoReadReplies(appContext)

    /** True when read-aloud currently reads through a saved provider service instead of the phone engine. */
    fun usesProvider(): Boolean = readAloudModel(appContext) != null

    /**
     * Speak [text] when read-aloud is on. Blank text is ignored; when the
     * preference is off this is a strict no-op (neither the engine nor a
     * provider request is created, so no side effect leaks). The reply is
     * never truncated by a length cap.
     */
    fun speak(text: String) {
        if (text.isBlank()) return
        if (!enabled() || !autoReadReplies()) return
        stop()
        val model = readAloudModel(appContext)
        if (model != null) {
            _error.value = null
            reading = scope.launch {
                val failure = player.speak(model, text, VoicePrefs.getVoiceName(appContext), VoicePrefs.getRate(appContext))
                fallBackToEngine(text, failure)
            }
            return
        }
        speakOnEngine(text)
    }

    /**
     * IMP-178: speak a settled reply in a voice call even when the
     * chat-wide "Read every answer aloud" preference is off. The call
     * screen asked explicitly; barge-in ([stop]) halts it at once. This
     * is the non-streaming twin of [speakStreaming] for hosts without a
     * streaming path — the call never waits for tokens when it already
     * has the settled reply, and never stays silent when the user is
     * in a spoken call.
     */
    fun speakCall(text: String) {
        if (text.isBlank()) return
        stop()
        val model = readAloudModel(appContext)
        if (model != null) {
            _error.value = null
            reading = scope.launch {
                val failure = player.speak(model, text, VoicePrefs.getVoiceName(appContext), VoicePrefs.getRate(appContext))
                fallBackToEngine(text, failure)
            }
            return
        }
        speakOnEngine(text)
    }

    /**
     * IMP-178: segmented streaming TTS for duplex calls. Deltas are cut
     * with [SentenceSplitter] as they arrive (the host streams LLM tokens
     * here), each finished segment is spoken immediately, and [finish]
     * flushes the tail. On the provider path segments queue through a
     * single look-ahead [ReadAloudPlayer] job (see [streamQueue]) so a
     * mid-reply segment never restarts or cuts the one already playing.
     * On the system path each segment is queued behind the previous one
     * (QUEUE_ADD via [TtsEngine.speakQueued]) instead of flushing, so
     * sentence-by-sentence latency stays low and nothing is cut off.
     * [stop] (barge-in) halts playback at once.
     *
     * Returns false when read-aloud is off (callers then just show text).
     */
    fun speakStreaming(delta: String): Boolean {
        if (!streamForced && (!enabled() || !autoReadReplies())) return false
        if (delta.isEmpty()) return true
        val splitter = synchronized(streamLock) {
            streamSplitter ?: SentenceSplitter().also { streamSplitter = it }
        }
        val pieces = splitter.push(delta)
        for (piece in pieces) speakSegment(piece)
        return true
    }

    /** Flush the streaming buffer's tail segment (IMP-178). */
    fun finishStreaming() {
        val tail = synchronized(streamLock) {
            val splitter = streamSplitter
            streamSplitter = null
            splitter?.flush()
        }
        if (!tail.isNullOrBlank()) speakSegment(tail)
    }

    /**
     * Drop streaming state without speaking the tail (barge-in cancel).
     * Queued pieces are discarded too, so a barge-in never leaves a
     * stopped sentence queued behind the user's next turn.
     */
    fun cancelStreaming() {
        synchronized(streamLock) {
            streamSplitter = null
            streamQueue.clear()
        }
    }

    /** True while a streaming (segmented) read is in progress. */
    fun isStreaming(): Boolean = synchronized(streamLock) {
        streamSplitter != null || streamQueue.isNotEmpty() || reading?.isActive == true
    }

    private val streamLock = Any()
    private var streamSplitter: SentenceSplitter? = null

    /** Provider-path streaming segments waiting behind the playing one (IMP-178). Guarded by [streamLock]. */
    private val streamQueue = mutableListOf<String>()
    private var streamJob: Job? = null

    /** Multiplexed streaming reads (duplex call) ignore the master switch: the call screen asked explicitly. */
    @Volatile var streamForced: Boolean = false

    private fun speakSegment(piece: String) {
        val model = readAloudModel(appContext)
        if (model != null) {
            // Provider path: append to the streaming queue behind the
            // playing segment. One long-lived job drains the queue with
            // player look-ahead — a new segment never cancels playback
            // of the sentence already speaking (IMP-178).
            synchronized(streamLock) {
                streamQueue += piece
                if (streamJob?.isActive != true) {
                    streamJob = scope.launch { drainStreaming(model) }
                }
            }
            return
        }
        // System path: queue behind the current utterance, never flush.
        val cleaned = SentenceSplitter.clean(piece)
        if (cleaned.isBlank()) return
        val engine = ensureEngine()
        engine.setVoiceParams(
            voiceName = VoicePrefs.getVoiceName(appContext),
            rate = VoicePrefs.getRate(appContext),
            pitch = VoicePrefs.getPitch(appContext),
        )
        engine.speakQueued(cleaned)
        _speaking.update { true }
    }

    /** Drains [streamQueue] segment-by-segment while pieces keep arriving (IMP-178). */
    private suspend fun drainStreaming(model: com.example.shiina.core.model.TtsModel) {
        _speaking.update { true }
        try {
            while (true) {
                // Atomic exit: clear [streamJob] in the same lock that
                // observes the empty queue, so a piece arriving right
                // after the drain ends always starts a fresh drain.
                val piece = synchronized(streamLock) {
                    if (streamQueue.isEmpty()) {
                        streamJob = null
                        null
                    } else {
                        streamQueue.removeAt(0)
                    }
                } ?: break
                // The player failure lands on its own state; keep draining the
                // queue so one bad segment does not strand the rest of the reply.
                // IMP-059: with fallback on, the failed segment is re-read on
                // the phone engine (failure stays published first).
                val failure = player.speak(
                    model,
                    piece,
                    VoicePrefs.getVoiceName(appContext),
                    VoicePrefs.getRate(appContext),
                )
                fallBackToEngine(piece, failure)
            }
        } finally {
            _speaking.update { false }
        }
    }

    /**
     * Read [text] right now, regardless of the master switch: the read-aloud
     * page's own play button. Suspends on the provider path until the last
     * segment finished (or the read failed/stopped); returns the failure
     * message, or null when it played or was queued.
     */
    suspend fun read(text: String): String? {
        if (text.isBlank()) return null
        stop()
        val model = readAloudModel(appContext)
        if (model == null) {
            val failure = speakOnEngine(text)
            if (failure != null) _error.value = failure
            return failure
        }
        _error.value = null
        val failure = player.speak(model, text, VoicePrefs.getVoiceName(appContext), VoicePrefs.getRate(appContext))
        // IMP-059: explicit page read — failure still returns to the caller,
        // and with fallback on the text is also re-read on the phone engine.
        fallBackToEngine(text, failure)
        return failure
    }

    /**
     * IMP-059: provider failure with the "Fall back for text to speech"
     * preference on ([VoicePrefs.getFallbackTts]) re-reads [text] on the
     * phone engine. The failure stays published on [error] first — the
     * fallback is additive, never a silent swallow. Returns true when the
     * fallback engine was asked to speak.
     */
    private fun fallBackToEngine(text: String, failure: String?): Boolean {
        if (failure == null) return false
        if (!VoicePrefs.getFallbackTts(appContext)) return false
        _error.value = failure
        speakOnEngine(text)
        return true
    }

    /** Engines installed on this phone (read from PackageManager; never creates the engine). */
    fun installedEngines(): List<String> = tts.installedEngines()

    /** Voices the ready phone engine exposes; empty before it has started. */
    fun voices(): List<android.speech.tts.Voice> = tts.voices()

    /** Forward a picked voice/rate/pitch to the phone engine (created on first use). */
    fun setVoiceParams(voiceName: String?, rate: Float, pitch: Float) {
        ttsCreated = true
        tts.setVoiceParams(voiceName, rate, pitch)
    }

    /** Pause a provider read; false when the phone engine is the target (it cannot pause) or nothing is playing. */
    fun pause(): Boolean = player.pause()

    /** Continue a paused provider read; false when there is nothing to continue. */
    fun resume(): Boolean = player.resume()

    /** Stop reading now, on either path. No-op (never creates the engine) if never spoken. */
    fun stop() {
        cancelStreaming()
        streamJob?.cancel()
        streamJob = null
        reading?.cancel()
        reading = null
        player.stop()
        if (ttsCreated) tts.stop()
        _speaking.update { false }
    }

    /** Release everything for good. Call when the owner goes away for good. */
    fun shutdown() {
        cancelStreaming()
        streamJob?.cancel()
        streamJob = null
        reading?.cancel()
        reading = null
        player.shutdown()
        if (ttsCreated) tts.shutdown()
        scope.cancel()
        _speaking.update { false }
    }

    /** True when the platform TTS reports ready (mirrors the engine state). */
    fun ready(): Boolean = if (ttsCreated) tts.state.value.ready else false

    /**
     * One cleaned utterance on the phone engine: markup is decoration, not
     * something a voice reads out. Returns the engine's own failure
     * (`TtsUiState.error` after the speak attempt), or null when the
     * utterance was handed to the engine — the engine may still be
     * initialising, in which case its state flow reports the outcome.
     */
    private fun speakOnEngine(text: String): String? {
        val cleaned = SentenceSplitter.clean(text)
        if (cleaned.isBlank()) return null
        val engine = ensureEngine()
        engine.setVoiceParams(
            voiceName = VoicePrefs.getVoiceName(appContext),
            rate = VoicePrefs.getRate(appContext),
            pitch = VoicePrefs.getPitch(appContext),
        )
        engine.speak(cleaned)
        // IMP-058: mirror the engine's real state instead of claiming
        // speech unconditionally — an uninitialised/refused engine must
        // not light up `_speaking` (and the page's Stop) for audio that
        // never started; the engine flow later flips `speaking` on start.
        _speaking.update { engine.state.value.speaking }
        return engine.state.value.error
    }

    /** The single phone engine, created (and marked) on first use. */
    private fun ensureEngine(): TtsEngine {
        ttsCreated = true
        return tts
    }
}
