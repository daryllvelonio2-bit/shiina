package com.example.shiina.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.example.shiina.core.model.OpenAiSpeechModel
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.TtsModel
import com.example.shiina.core.model.TtsRequest
import com.example.shiina.core.model.TtsResponse
import com.example.shiina.core.net.NetProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** What read-aloud is doing right now. */
sealed interface ReadAloudPlayback {
    data object Idle : ReadAloudPlayback
    data object Loading : ReadAloudPlayback
    data object Playing : ReadAloudPlayback
    data object Paused : ReadAloudPlayback
    data class Error(val message: String) : ReadAloudPlayback
}

/** Which of [total] segments is being read (1-based), for the page's progress line. */
data class ReadAloudProgress(val index: Int, val total: Int)

/** The segments of [text] read aloud one after another: the first one is short so sound starts quickly, and every segment stays inside one provider request. Markdown decoration handling stays with the model, exactly like the upstream whole-reply path. */
internal fun readAloudSegments(text: String): List<String> =
    splitForSpeech(text).map { it.trim() }.filter { it.isNotBlank() }

/**
 * Runs one segment at a time with a segment of look-ahead: while segment n is
 * being played, segment n+1 is already being synthesised, so playback never
 * waits for synthesis in between. Pure control flow — no Android, no player —
 * so the interleaving is JVM-testable.
 */
internal suspend fun <T> synthesizeWithLookahead(
    count: Int,
    synthesize: suspend (Int) -> T,
    playSegment: suspend (Int, T) -> Unit,
) = coroutineScope {
    var next: Deferred<Result<T>>? = null
    for (index in 0 until count) {
        val prefetched = next
        val audio = if (prefetched != null) prefetched.await().getOrThrow() else synthesize(index)
        // A failed prefetch is remembered and reported once the previous segment finished playing.
        next = if (index < count - 1) async { runCatching { synthesize(index + 1) } } else null
        playSegment(index, audio)
    }
}

/**
 * Reads a whole reply out loud through a speech [TtsModel], segment by segment
 * (M19, ported from the upstream voice player's segmented path): there is no
 * length cap, the next segment is synthesised while the current one plays, and
 * one segment is playing at a time. The player owns the only [MediaPlayer]
 * instance and a generation token, so a replaced request, a stop and a stale
 * callback can never publish state for an older read.
 *
 * Unlike the phone's own speech engine this path can pause: [pause]/[resume]
 * hold the audio track, while synthesis of the look-ahead segment keeps
 * running in the background.
 */
class ReadAloudPlayer(private val context: Context) {
    private val _state = MutableStateFlow<ReadAloudPlayback>(ReadAloudPlayback.Idle)
    val state: StateFlow<ReadAloudPlayback> = _state.asStateFlow()

    private val _progress = MutableStateFlow(ReadAloudProgress(0, 0))
    val progress: StateFlow<ReadAloudProgress> = _progress.asStateFlow()

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var player: MediaPlayer? = null
    private var file: File? = null
    private var generation = 0L
    private var pending: Job? = null

    private fun owns(token: Long): Boolean = token == generation

    /**
     * Reads [text] through [model]; suspends until the last segment finished,
     * [stop] was called, or synthesis/playback failed. Returns the failure
     * message (also published as [ReadAloudPlayback.Error]) or null on success.
     * Blank text is a no-op; there is no length cap, the text is cut into
     * segments and nothing is dropped.
     */
    suspend fun speak(model: TtsModel, text: String, voice: String?, speed: Float?): String? {
        val pieces = readAloudSegments(text)
        if (pieces.isEmpty()) return null
        return withContext(Dispatchers.Main.immediate) {
            val token = begin(currentCoroutineContext().job)
            var failure: String? = null
            try {
                synthesizeWithLookahead(
                    count = pieces.size,
                    synthesize = { index ->
                        model.synthesize(TtsRequest(pieces[index], voice?.trim()?.takeIf { it.isNotEmpty() }, speed))
                    },
                    playSegment = { index, response ->
                        if (!owns(token)) throw CancellationException("read-aloud was replaced")
                        _progress.value = ReadAloudProgress(index + 1, pieces.size)
                        val done = CompletableDeferred<Unit>()
                        startSegment(token, response, done)
                        done.await()
                        if (owns(token)) releaseMedia(ReadAloudPlayback.Loading)
                    },
                )
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
                failure
            } finally {
                // The failure (or the clean end) is the last state this read publishes;
                // a replaced/stopped read has already released its own state.
                if (owns(token)) {
                    val reported = failure
                    releaseMedia(if (reported != null) ReadAloudPlayback.Error(reported) else ReadAloudPlayback.Idle)
                }
            }
        }
    }

    /** Holds the audio where it is; false when nothing of this player is playing (the phone engine cannot pause at all). */
    fun pause(): Boolean {
        val active = player ?: return false
        if (_state.value !is ReadAloudPlayback.Playing) return false
        val started = runCatching { active.pause() }.isSuccess
        if (started) _state.value = ReadAloudPlayback.Paused
        return started
    }

    /** Continues a paused segment; false when nothing is paused. */
    fun resume(): Boolean {
        val active = player ?: return false
        if (_state.value !is ReadAloudPlayback.Paused) return false
        val started = runCatching { active.start() }.isSuccess
        if (started) _state.value = ReadAloudPlayback.Playing
        return started
    }

    /** Stop now: the running read is invalidated, its audio released, and the look-ahead discarded. */
    fun stop() {
        generation += 1
        pending?.cancel()
        pending = null
        _progress.value = ReadAloudProgress(0, 0)
        releaseMedia(ReadAloudPlayback.Idle)
    }

    /** Release everything for good; same as [stop] on this player. */
    fun shutdown() = stop()

    private fun begin(job: Job): Long {
        generation += 1
        pending?.cancel()
        _progress.value = ReadAloudProgress(0, 0)
        releaseMedia(ReadAloudPlayback.Loading)
        pending = job
        return generation
    }

    private suspend fun startSegment(token: Long, response: TtsResponse, done: CompletableDeferred<Unit>) {
        val dir = File(context.cacheDir, "read-aloud")
        val segment = File(dir, "segment-${System.nanoTime()}.${extensionOf(response.mime)}")
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            segment.writeBytes(response.bytes)
        }
        // A newer read replaced this one while the file was being written: keep no player, no state, no file.
        if (!owns(token)) {
            segment.delete()
            throw CancellationException("read-aloud was replaced")
        }
        file = segment
        val mp = MediaPlayer()
        try {
            mp.apply {
                setAudioAttributes(attributes)
                setDataSource(segment.absolutePath)
                setOnPreparedListener { prepared ->
                    if (!owns(token) || player !== prepared) return@setOnPreparedListener
                    _state.value = ReadAloudPlayback.Playing
                    prepared.start()
                }
                setOnCompletionListener { completed ->
                    if (owns(token) && player === completed) {
                        _state.value = ReadAloudPlayback.Loading
                        done.complete(Unit)
                    }
                }
                setOnErrorListener { failed, what, extra ->
                    if (owns(token) && player === failed) {
                        _state.value = ReadAloudPlayback.Error("player error $what/$extra")
                        done.complete(Unit)
                    }
                    true
                }
            }
        } catch (e: Throwable) {
            mp.release()
            throw e
        }
        player = mp
        mp.prepareAsync()
    }

    /** Drops the player, the segment file and the state; a generation that is already invalid is ignored by the caller. */
    private fun releaseMedia(state: ReadAloudPlayback) {
        val old = player
        player = null
        runCatching { old?.release() }
        file?.delete()
        file = null
        _state.value = state
    }

    private fun extensionOf(mime: String): String = when (mime.substringAfter('/', "").lowercase()) {
        "mpeg", "mp3" -> "mp3"
        "ogg", "opus" -> "ogg"
        "aac" -> "aac"
        "flac" -> "flac"
        else -> "wav"
    }
}

/**
 * The speech model behind the persisted read-aloud target (M19): a saved custom
 * text-to-speech service, spoken over the OpenAI-speech-compatible
 * `/audio/speech` shape. Null when the phone's own engine is the target, or
 * when the saved service has no endpoint/model to synthesize with.
 */
internal fun readAloudModel(context: Context): TtsModel? {
    val service = VoicePrefs.readAloudService(context) ?: return null
    if (service.endpoint.isBlank() || service.model.isBlank()) return null
    return OpenAiSpeechModel(
        baseUrl = service.endpoint,
        apiKey = service.apiKey.ifBlank { null },
        model = service.model,
        capabilities = TtsCapabilities(),
        http = readAloudHttp,
    )
}

/** One client for read-aloud synthesis: requests are short, sequential and never streamed by this path. */
private val readAloudHttp: OkHttpClient by lazy {
    NetProxy.shared.base().newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
}
