package com.example.shiina.voice

import android.content.Context
import com.example.shiina.settings.TtsEngine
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
 * chooses to read); nothing is spoken unless the persisted preference
 * ("Read every answer aloud", off by default) is on. [stop] halts playback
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
    private val player: ReadAloudPlayer by lazy { ReadAloudPlayer(appContext) }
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

    /** Current persisted on/off state. */
    fun enabled(): Boolean = VoicePrefs.getReadAloud(appContext)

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
        if (!enabled()) return
        stop()
        val model = readAloudModel(appContext)
        if (model != null) {
            _error.value = null
            reading = scope.launch {
                player.speak(model, text, VoicePrefs.getVoiceName(appContext), VoicePrefs.getRate(appContext))
                    ?.let { _error.value = it }
            }
            return
        }
        speakOnEngine(text)
    }

    /**
     * IMP-178: segmented streaming TTS for duplex calls. Deltas are cut
     * with [SentenceSplitter] as they arrive (the host streams LLM tokens
     * here), each finished segment is spoken immediately, and [finish]
     * flushes the tail. On the provider path segments queue through
     * [ReadAloudPlayer] look-ahead; on the system path each segment is
     * queued behind the previous one (QUEUE_ADD via [TtsEngine.speakQueued])
     * instead of flushing, so sentence-by-sentence latency stays low and
     * nothing is cut off. [stop] (barge-in) halts playback at once.
     *
     * Returns false when read-aloud is off (callers then just show text).
     */
    fun speakStreaming(delta: String): Boolean {
        if (!enabled() && !streamForced) return false
        if (delta.isEmpty()) return true
        val splitter = streamSplitter ?: SentenceSplitter().also { streamSplitter = it }
        val pieces = splitter.push(delta)
        for (piece in pieces) speakSegment(piece)
        return true
    }

    /** Flush the streaming buffer's tail segment (IMP-178). */
    fun finishStreaming() {
        val splitter = streamSplitter ?: return
        streamSplitter = null
        splitter.flush()?.let { speakSegment(it) }
    }

    /** Drop streaming state without speaking the tail (barge-in cancel). */
    fun cancelStreaming() {
        streamSplitter = null
    }

    /** True while a streaming (segmented) read is in progress. */
    fun isStreaming(): Boolean = streamSplitter != null || reading?.isActive == true

    private var streamSplitter: SentenceSplitter? = null

    /** Multiplexed streaming reads (duplex call) ignore the master switch: the call screen asked explicitly. */
    @Volatile var streamForced: Boolean = false

    private fun speakSegment(piece: String) {
        val model = readAloudModel(appContext)
        if (model != null) {
            streamPieces += piece
            // Provider path: synthesize+play the accumulated queue via the
            // player's look-ahead on each segment batch. Restarting the
            // player per segment keeps latency low without a new player API.
            _error.value = null
            reading?.cancel()
            val batch = streamPieces.toList()
            streamPieces.clear()
            reading = scope.launch {
                player.speak(model, batch.joinToString(" "), VoicePrefs.getVoiceName(appContext), VoicePrefs.getRate(appContext))
                    ?.let { _error.value = it }
            }
            return
        }
        // System path: queue behind the current utterance, never flush.
        val cleaned = SentenceSplitter.clean(piece)
        if (cleaned.isBlank()) return
        ttsCreated = true
        tts.setVoiceParams(
            voiceName = VoicePrefs.getVoiceName(appContext),
            rate = VoicePrefs.getRate(appContext),
            pitch = VoicePrefs.getPitch(appContext),
        )
        tts.speakQueued(cleaned)
        _speaking.update { true }
    }

    private val streamPieces = mutableListOf<String>()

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
            speakOnEngine(text)
            return null
        }
        _error.value = null
        val failure = player.speak(model, text, VoicePrefs.getVoiceName(appContext), VoicePrefs.getRate(appContext))
        if (failure != null) _error.value = failure
        return failure
    }

    /** Pause a provider read; false when the phone engine is the target (it cannot pause) or nothing is playing. */
    fun pause(): Boolean = player.pause()

    /** Continue a paused provider read; false when there is nothing to continue. */
    fun resume(): Boolean = player.resume()

    /** Stop reading now, on either path. No-op (never creates the engine) if never spoken. */
    fun stop() {
        reading?.cancel()
        reading = null
        player.stop()
        if (ttsCreated) tts.stop()
        _speaking.update { false }
    }

    /** Release everything for good. Call when the owner goes away for good. */
    fun shutdown() {
        reading?.cancel()
        reading = null
        player.shutdown()
        if (ttsCreated) tts.shutdown()
        scope.cancel()
        _speaking.update { false }
    }

    /** True when the platform TTS reports ready (mirrors the engine state). */
    fun ready(): Boolean = if (ttsCreated) tts.state.value.ready else false

    /** One cleaned utterance on the phone engine: markup is decoration, not something a voice reads out. */
    private fun speakOnEngine(text: String) {
        val cleaned = SentenceSplitter.clean(text)
        if (cleaned.isBlank()) return
        ttsCreated = true
        tts.setVoiceParams(
            voiceName = VoicePrefs.getVoiceName(appContext),
            rate = VoicePrefs.getRate(appContext),
            pitch = VoicePrefs.getPitch(appContext),
        )
        tts.speak(cleaned)
        _speaking.update { true }
    }
}
