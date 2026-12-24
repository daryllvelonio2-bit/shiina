package com.example.shiina.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.voice.SherpaModelCache
import com.example.shiina.voice.StreamingVadCapture
import com.example.shiina.voice.VadEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * IMP-180: live call transcription + post-call summary.
 *
 * Honest bounds (Telecom cellular audio is not tappable from the app
 * process without the system's call-audio route, and this build has no
 * PSTN interception): this pipeline transcribes the captured call
 * audio the host actually recorded — the mic-side capture from
 * [StandardAudioPipeline] (VOICE_COMMUNICATION source WAV) and the
 * VAD utterance PCM — through the selected STT (offline pack via
 * [SherpaOfflineStt], system recognizer via host text, or a vendor
 * session the host feeds). It never claims the remote party's side of
 * a cellular call was transcribed when only mic audio exists; the
 * transcript lines are labelled by source so history never overclaims.
 *
 * Flow: [start] opens capture (reusing [StreamingVadCapture] for VAD
 * segmentation) -> each SpeechEnd utterance is transcribed off the
 * main thread -> lines accumulate in [state] -> [finish] seals the
 * transcript onto the [CallSummaryRecord] (summary + transcript fields,
 * sealed at rest by [CallSummariesStore]) and returns a follow-up
 * draft seed for Chat. Summaries are produced only by the host callback
 * [summarizer]; without one, [finish] seals the transcript alone and
 * leaves the summary empty (honest), never inventing prose.
 *
 * One instance per call (owned by [LiveTranscriptionHost] in the
 * in-call service). [start] may open the mic only while the call is
 * active, and [appendLine] accepts host-fed STT (system recognizer,
 * vendor session) in parallel — the host hook is [onVadEvent].
 */

/** One transcribed line with its source, so history never overclaims whose words they are. */
data class TranscriptLine(
    val atMs: Long,
    val speaker: String, // "caller" | "you" | "mic" (this device's mic capture)
    val text: String,
)

/**
 * Host LLM summarizer (IMP-180): one-shot completion through the
 * saved main provider/model ([ProviderModelFactory.resolve] +
 * `ChatModel.complete`). Returns null honestly when no provider is
 * saved or the call fails — the caller then falls back to the
 * deterministic [extractiveCallSummary] excerpt, never invented prose.
 * Never throws to the caller.
 */
class LlmCallSummarizer(context: Context) : CallSummaryProvider {
    private val appContext: Context = context.applicationContext

    override suspend fun summarize(transcript: String, record: CallSummaryRecord): String? {
        val clean = transcript.trim()
        if (clean.isBlank()) return null
        return runCatching {
            val resolved = ProviderModelFactory.resolve(appContext, null) ?: return null
            val prompt = buildString {
                append("Summarize this phone call in 2-4 short sentences. ")
                append("Only use what the transcript says; do not add facts.\n\n")
                append("Call: ")
                append(record.contactName.takeIf { it.isNotBlank() } ?: record.number.ifBlank { "unknown number" })
                append(", ")
                append(if (record.direction.equals("incoming", true)) "incoming" else "outgoing")
                append(", ${formatCallDuration(record.durationSeconds)}, ")
                append(record.outcome.ifBlank { "unknown outcome" })
                append(".\n\nTranscript:\n")
                append(clean.take(8000))
            }
            val messages = listOf(Message(Role.User, listOf(Part.Text(prompt)), Author.User))
            val reply = resolved.chatModel.complete(
                "You summarize phone calls accurately and briefly.",
                messages,
                emptyList(),
            )
            reply.parts.filterIsInstance<Part.Text>()
                .joinToString("\n") { it.text }
                .trim()
                .takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}

/** Host seam: turn a sealed transcript into a short summary, or null (no summary). */
fun interface CallSummaryProvider {
    suspend fun summarize(transcript: String, record: CallSummaryRecord): String?
}

/** Host seam: draft follow-up text for a finished call (null = no draft). */
fun interface FollowUpProvider {
    fun draftFor(record: CallSummaryRecord, transcript: String): String?
}

/**
 * IMP-180: pure utterance segmentation over per-window speech
 * decisions (no Android, no STT, no detector state). [speechOf]
 * answers per window (in window order); a run of speech windows is
 * one utterance. An utterance still open at end-of-stream is flushed
 * instead of dropped — the recorded file ended
 * mid-speech, so no SpeechEnd ever fired for the final sentence.
 */
fun segmentUtterances(
    windows: List<ShortArray>,
    speechOf: (windowIndex: Int, level: Float) -> Boolean,
    levelOf: (ShortArray) -> Float,
): List<ShortArray> {
    val out = mutableListOf<ShortArray>()
    val utterance = mutableListOf<Short>()
    var inSpeech = false
    for ((index, chunk) in windows.withIndex()) {
        if (speechOf(index, levelOf(chunk))) {
            if (!inSpeech) {
                inSpeech = true
                utterance.clear()
            }
            utterance.addAll(chunk.toList())
        } else if (inSpeech) {
            out += utterance.toShortArray()
            utterance.clear()
            inSpeech = false
        }
    }
    if (inSpeech && utterance.isNotEmpty()) out += utterance.toShortArray()
    return out
}

class LiveCallTranscription(
    context: Context,
    private val summarizer: CallSummaryProvider? = null,
    private val followUp: FollowUpProvider? = null,
    /** Host VAD hook: raw VAD events (SpeechStart/SpeechEnd) forwarded as captured. */
    private val onVadEvent: ((VadEvent) -> Unit)? = null,
) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vadCapture: StreamingVadCapture? = null
    // (LiveCallTranscription tail-flush drains via
    // StreamingVadCapture.takeOpenUtterance, which is lock-guarded.)

    data class State(
        val running: Boolean = false,
        val lines: List<TranscriptLine> = emptyList(),
        val inSpeech: Boolean = false,
        val note: String? = null,
    ) {
        /** Sealed transcript text (speaker-labelled lines). */
        fun transcriptText(): String = lines.joinToString("\n") { line ->
            val who = when (line.speaker) {
                "caller" -> "Caller"
                "you" -> "You"
                else -> "Mic"
            }
            "$who: ${line.text}"
        }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null
    private var startedAtMs: Long = 0L
    private var busy: Int = 0
    private val pending = ArrayDeque<CompletableDeferred<Unit>>()
    private val busyLock = Any()

    /** Run [block] as one claimed transcription unit (serialized): marks
     *  busy until it completes so [finish] can await the in-flight unit
     *  instead of cancelling it mid-STT. */
    private suspend fun claim(block: suspend () -> Unit) {
        val done = CompletableDeferred<Unit>()
        synchronized(busyLock) {
            busy++
            pending.addLast(done)
        }
        try {
            block()
        } finally {
            synchronized(busyLock) {
                busy--
                pending.remove(done)
                done.complete(Unit)
            }
        }
    }

    /**
     * Start live transcription over mic/VAD capture. [onLine] receives
     * each settled line as it lands (live caption use). Returns false
     * honestly when the microphone cannot start (permission/hardware) —
     * partial features stay off rather than faking a transcript.
     *
     * Single collector: [StreamingVadCapture.state] carries an
     * `utteranceSeq` bumped at each SpeechEnd, so each utterance is
     * claimed exactly once here (no double-collection race); in-speech
     * mirrors onto state on the same flow.
     */
    fun start(onLine: (TranscriptLine) -> Unit = {}): Boolean {
        if (_state.value.running) return true
        val availability = com.example.shiina.voice.SileroVadLocator.availability(appContext)
        val model = (availability as? com.example.shiina.voice.VadAvailability.Silero)?.modelFile
        val capture = StreamingVadCapture(onEvent = { event -> onVadEvent?.invoke(event) })
        vadCapture = capture
        val started = capture.start(appContext, sileroModel = model)
        if (!started) {
            _state.update {
                it.copy(
                    running = false,
                    note = capture.state.value.note
                        ?: "Live transcription unavailable — microphone could not start.",
                )
            }
            vadCapture = null
            return false
        }
        startedAtMs = System.currentTimeMillis()
        var claimedSeq = capture.state.value.utteranceSeq
        _state.update { it.copy(running = true, note = null) }
        job = scope.launch {
            capture.state.collect { vad ->
                _state.update { it.copy(inSpeech = vad.inSpeech) }
                // Claim each utterance exactly once (utteranceSeq is
                // bumped by the capture at every SpeechEnd). The STT
                // runs as one serialized unit so finish() can await
                // the in-flight utterance instead of cancelling it.
                if (vad.utteranceSeq != claimedSeq) {
                    claimedSeq = vad.utteranceSeq
                    val pcm = capture.utterancePcm
                    // IMP-180 (verify): drain the buffer when claiming a
                    // settled utterance, so finish()'s tail-flush can
                    // never re-transcribe it as a duplicate line.
                    if (pcm.isNotEmpty()) { capture.takeOpenUtterance()
                        claim {
                            val text = transcribePcm(pcm)
                            if (!text.isNullOrBlank()) {
                                val line = TranscriptLine(System.currentTimeMillis(), "mic", text.trim())
                                _state.update { it.copy(lines = it.lines + line) }
                                onLine(line)
                            }
                        }
                    }
                }
            }
        }
        return true
    }

    /**
     * IMP-180 (verify): transcribe the utterance still open when capture
     * stops. A call ending mid-speech never fires SpeechEnd, so without
     * this the final sentence is dropped from the live transcript (the
     * WAV path already keeps it via [segmentUtterances]). Best-effort:
     * only from the CURRENT buffer, only while running; a normal
     * SpeechEnd already claimed it (buffer cleared at SpeechEnd), so
     * this never duplicates a settled line.
     */
    internal fun flushTailCapture(): ShortArray? {
        val capture = vadCapture ?: return null
        if (!_state.value.running) return null
        return capture.takeOpenUtterance().takeIf { it.isNotEmpty() }
    }

    /** Append a host-transcribed line (vendor STT partials/finals, system recognizer). */
    fun appendLine(speaker: String, text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val line = TranscriptLine(System.currentTimeMillis(), speaker, clean)
        _state.update { it.copy(lines = it.lines + line) }
        onHostLine?.invoke(line)
    }

    /** Host line callback set by [LiveTranscriptionHost] wiring (live captions). */
    @Volatile var onHostLine: ((TranscriptLine) -> Unit)? = null

    /**
     * Transcribe one captured utterance with the selected offline pack
     * (warm-cached recognizer via [SherpaModelCache], same seam dictation
     * uses — never reload per utterance). Returns null honestly when
     * no pack is enabled / transcription fails (callers then rely on
     * host-supplied text; nothing invented).
     */
    suspend fun transcribePcm(pcm: ShortArray): String? = withContext(Dispatchers.IO) {
        runCatching {
            val packName = com.example.shiina.voice.VoicePacksStore.enabledPackName(appContext) ?: return@runCatching null
            val packDir = File(com.example.shiina.voice.VoicePacksStore.root(appContext), packName)
            SherpaModelCache.get(packDir).transcribe(pcm).trim().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Transcribe a recorded WAV capture (StandardAudioPipeline output):
     * reads PCM16 mono (44-byte header written by that pipeline),
     * segments it with the streaming VAD state machine, and transcribes
     * each utterance. Returns the lines (also appended to state).
     */
    suspend fun transcribeWav(file: File): List<TranscriptLine> {
        if (!file.isFile || file.length() <= 44L) return emptyList()
        val bytes = withContext(Dispatchers.IO) { file.readBytes() }
        if (bytes.size <= 44) return emptyList()
        val pcmBytes = bytes.copyOfRange(44, bytes.size)
        val samples = ShortArray(pcmBytes.size / 2) { i ->
            val v = (pcmBytes[i * 2].toInt() and 0xFF) or (pcmBytes[i * 2 + 1].toInt() shl 8)
            (if (v >= 32768) v - 65536 else v).toShort()
        }
        return transcribePcmSegmented(samples)
    }

    /** VAD-segment + transcribe raw PCM16; appends lines to state.
     *  IMP-180: an utterance still open at end-of-stream is flushed
     *  (not dropped) — see [segmentUtterances]. The old loop lost it:
     *  it only transcribed on SpeechEnd, which a file ending
     *  mid-speech never fires, silently dropping the final sentence.
     *  It also appended every Level window while in speech, so each
     *  chunk was added twice per window (Level, then SpeechEnd). */
    suspend fun transcribePcmSegmented(pcm: ShortArray): List<TranscriptLine> {
        val detector = com.example.shiina.voice.SileroVadDetector()
        val window = 512
        val windows = mutableListOf<ShortArray>()
        var i = 0
        while (i < pcm.size) {
            val end = minOf(i + window, pcm.size)
            windows += pcm.copyOfRange(i, end)
            i = end
        }
        // The detector is the speech oracle; segmentUtterances owns the
        // accumulate/flush bookkeeping (incl. the end-of-stream tail).
        // speechOf feeds each window exactly once, in order. A window
        // counts as speech when the detector was in speech before its
        // feed (the window that fires SpeechEnd still belongs to the
        // utterance, as Level-first ordering in SileroVadDetector
        // implies) or is in speech after it (the window that fires
        // SpeechStart). Reading only post-feed inSpeech would drop
        // that trailing SpeechEnd window; reading only pre-feed state
        // would drop the SpeechStart window.
        val segments = segmentUtterances(
            windows = windows,
            speechOf = { index, _ ->
                val wasInSpeech = detector.inSpeech
                detector.feedLevel(
                    com.example.shiina.voice.StreamingVadCapture.rmsLevel(windows[index]),
                )
                wasInSpeech || detector.inSpeech
            },
            levelOf = { chunk -> com.example.shiina.voice.StreamingVadCapture.rmsLevel(chunk) },
        )
        val out = mutableListOf<TranscriptLine>()
        for (segment in segments) {
            val text = transcribePcm(segment)
            if (!text.isNullOrBlank()) {
                val line = TranscriptLine(System.currentTimeMillis(), "mic", text.trim())
                out += line
                _state.update { it.copy(lines = it.lines + line) }
            }
        }
        return out
    }

    /**
     * Seal the run onto [record]: transcript (speaker-labelled) always,
     * summary only when [summarizer] produces one. Persists through
     * [CallSummariesStore.save] (sealed at rest) and returns the saved
     * record so history/follow-up read exactly what was stored.
     *
     * When no live line ever landed, [record]'s own transcript (already
     * sealed by a recorder, if any) wins over an empty state so this
     * never blanks a stored transcript. The last utterance's STT may
     * still be in flight after [stop] — awaited briefly (2 s) so
     * `finish` returns the complete sealed transcript, not a truncated
     * one, without hanging the call-end path.
     */
    suspend fun finish(record: CallSummaryRecord): CallSummaryRecord {
        // Await the in-flight utterance BEFORE cancelling the collector,
        // so the last line is not lost; bounded (2 s) so seal never hangs.
        withTimeoutOrNull(2_000L) {
            while (true) {
                val done = synchronized(busyLock) {
                    if (busy == 0) null else pending.firstOrNull()
                } ?: break
                done.await()
            }
        }
        // IMP-180 (verify): flush the still-open tail utterance (call
        // ended mid-speech -> no SpeechEnd fired) BEFORE stop() cancels.
        flushTailCapture()?.let { tail ->
            claim {
                val text = transcribePcm(tail)
                if (!text.isNullOrBlank()) {
                    val line = TranscriptLine(System.currentTimeMillis(), "mic", text.trim())
                    _state.update { it.copy(lines = it.lines + line) }
                }
            }
        }
        // Re-await: the tail claim above is the last unit; finish() must
        // not seal before it lands (claim runs under the busy lock that
        // the await loop above already drained once).
        withTimeoutOrNull(2_000L) {
            while (true) {
                val done = synchronized(busyLock) {
                    if (busy == 0) null else pending.firstOrNull()
                } ?: break
                done.await()
            }
        }
        stop()
        val liveTranscript = _state.value.transcriptText()
        val transcript = liveTranscript.ifBlank { record.transcript }
        val summary = summarizer?.let {
            runCatching { it.summarize(transcript, record) }.getOrNull()
        }?.trim().orEmpty()
        val sealed = record.copy(
            transcript = transcript,
            summary = summary.ifBlank { record.summary },
        )
        withContext(Dispatchers.IO) { CallSummariesStore.save(appContext, sealed) }
        return sealed
    }

    /**
     * Post-call seal from a recorded WAV: transcribe [wavFile] (the
     * captured mic WAV the host recorded during the call), append the
     * lines, then [finish] — so history gets the transcript (and a
     * summary when the host summarizer produces one) even when the
     * live mic pipeline produced nothing. A missing/unreadable WAV
     * seals the record's existing text unchanged (honest no-op).
     */
    suspend fun finishWithWav(record: CallSummaryRecord, wavFile: File): CallSummaryRecord {
        runCatching { transcribeWav(wavFile) }
        return finish(record)
    }

    /** Follow-up draft seed for Chat (host provider, else [callFollowUpDraft]). */
    fun followUpDraft(record: CallSummaryRecord): String {
        val transcript = record.transcript.ifBlank { _state.value.transcriptText() }
        followUp?.draftFor(record, transcript)?.takeIf { it.isNotBlank() }?.let { return it }
        return callFollowUpDraft(record, transcript)
    }

    fun stop() {
        job?.cancel()
        job = null
        vadCapture?.stop()
        vadCapture = null
        _state.update { it.copy(running = false, inSpeech = false) }
    }

    fun close() {
        stop()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
}

/**
 * Shared follow-up draft text for a finished call (IMP-180): pure
 * record-to-text over real fields (who/when/duration/outcome, plus the
 * sealed summary/transcript when present) so history, the in-call
 * service and tests all seed Chat identically. Names the contact when
 * known, else the number; never invents words the caller never said.
 */
fun callFollowUpDraft(record: CallSummaryRecord, transcript: String = record.transcript): String {
    val who = record.contactName.takeIf { it.isNotBlank() }
        ?: record.number.takeIf { it.isNotBlank() }
        ?: "this contact"
    val whenLine = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(record.startedAtMillis))
    val duration = formatCallDuration(record.durationSeconds)
    val outcome = record.outcome.ifBlank { "unknown outcome" }
    val summaryBit = record.summary.takeIf { it.isNotBlank() }?.let { "\nSummary: $it" }.orEmpty()
    val transcriptBit = transcript.takeIf { it.isNotBlank() }?.let { "\nTranscript:\n$it" }.orEmpty()
    return "Draft a follow-up message for the call with $who on $whenLine " +
        "($duration, $outcome).$summaryBit$transcriptBit"
}

/**
 * Deterministic extractive summary (IMP-180 fallback): the first
 * non-blank lines of the transcript, labelled as an excerpt — used
 * only when no host LLM summarizer is wired, so the sealed summary is
 * honestly an excerpt, never invented prose. Pure and JVM-testable.
 */
fun extractiveCallSummary(transcript: String, maxLines: Int = 3): String {
    val lines = transcript.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    if (lines.isEmpty()) return ""
    val taken = lines.take(maxLines.coerceAtLeast(1))
    val head = taken.joinToString(" ")
    val more = if (lines.size > taken.size) " …" else ""
    return "Excerpt: $head$more"
}

/**
 * One shared numbers-match rule (IMP-180): same subscriber identity when
 * the digit-normalised forms are exactly equal, or both are at least 9
 * digits and share the last-9 tail — the same suffix identity the answer
 * policy, Contacts lookups and caller-ID use. Shorter forms (7-8 digits)
 * match only when exactly equal, so a bare local number can never claim
 * a longer international one by last-7 coincidence. Pure, JVM-testable.
 */
fun numbersMatch(a: String?, b: String?): Boolean {
    val x = normalizeNumber(a).removePrefix("+")
    val y = normalizeNumber(b).removePrefix("+")
    if (x.length < 7 || y.length < 7) return false
    if (x == y) return true
    if (x.length < 9 || y.length < 9) return false
    return x.endsWith(y.takeLast(9)) && y.endsWith(x.takeLast(9))
}

/**
 * Process-wide live-transcription host (IMP-180): the in-call service
 * owns one [LiveCallTranscription] per active call here, and the
 * active-call screen reads [current].state to show live captions. A
 * single call at a time (the holder's primary); a second concurrent
 * call reuses the same instance rather than fighting over the mic.
 *
 * The host instance is created with the in-call service's summarizer
 * (see ShiinaInCallService) so the sealed summary is produced by the
 * host LLM seam when available, else the deterministic
 * [extractiveCallSummary] fallback applied at seal time here.
 */
object LiveTranscriptionHost {
    @Volatile
    private var activeInstance: LiveCallTranscription? = null

    @Volatile
    private var attachedNow: Boolean = false

    private val _current = MutableStateFlow<LiveCallTranscription?>(null)
    /** Reactive view of the live instance (null when detached) for Compose. */
    val currentFlow: StateFlow<LiveCallTranscription?> = _current.asStateFlow()

    /** The live instance, or null when no call is being transcribed. */
    fun current(): LiveCallTranscription? = _current.value

    /** True while a transcription is attached (started or attempted). */
    fun isAttached(): Boolean = attachedNow

    /**
     * Attach for [callId]/[number]: creates (lazily) the instance and
     * opens the mic capture. Returns false when the mic cannot start
     * (permission/hardware) — callers stay honest, no fake captions.
     * [summarizer]/[followUp] are the host seams captured once at
     * creation (the in-call service supplies its Chat-backed ones).
     */
    fun startFor(
        context: Context,
        callId: String,
        number: String?,
        summarizer: CallSummaryProvider? = null,
        followUp: FollowUpProvider? = null,
        onVadEvent: ((VadEvent) -> Unit)? = null,
    ): Boolean {
        val existing = activeInstance
        if (existing != null) {
            attachedNow = true
            _current.update { existing }
            return existing.start()
        }
        val created = LiveCallTranscription(
            context.applicationContext,
            summarizer = summarizer,
            followUp = followUp,
            onVadEvent = onVadEvent,
        )
        activeInstance = created
        _current.update { created }
        val started = created.start()
        attachedNow = true
        return started
    }

    /** Detach and seal [record]: stops capture, then seals transcript
     *  (+ summary via the host summarizer, else the extractive excerpt
     *  fallback when the transcript is non-blank). [context] persists
     *  the excerpt fallback (the instance itself is context-free here). */
    suspend fun finishFor(context: Context, record: CallSummaryRecord): CallSummaryRecord {
        val instance = activeInstance ?: return record
        var sealed = instance.finish(record)
        if (sealed.transcript.isNotBlank() && sealed.summary.isBlank()) {
            val excerpt = extractiveCallSummary(sealed.transcript)
            if (excerpt.isNotBlank()) {
                sealed = sealed.copy(summary = excerpt)
                withContext(Dispatchers.IO) {
                    CallSummariesStore.save(context.applicationContext, sealed)
                }
            }
        }
        activeInstance = null
        attachedNow = false
        _current.update { null }
        return sealed
    }

    /** Stop without sealing (call never connected / superseded). */
    fun stop() {
        activeInstance?.stop()
        activeInstance = null
        attachedNow = false
        _current.update { null }
    }
}

/**
 * Contacts-group lookup for the answer policy (IMP-180): whether
 * [number] is in Contacts and whether it is a Favorite (STARRED).
 * Real reads only — without READ_CONTACTS both answers are null
 * (unknown), and the policy treats unknown as neither admitted-by-group
 * nor blocked. Runs a bounded query; never throws to the caller.
 * Number identity uses the shared [numbersMatch] rule.
 */
object ContactGroups {
    data class Lookup(val inContacts: Boolean?, val isFavorite: Boolean)

    suspend fun lookup(context: Context, number: String?): Lookup {
        val digits = normalizeNumber(number).removePrefix("+")
        if (digits.length < 7 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
        ) {
            return Lookup(null, false)
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                var inContacts = false
                var favorite = false
                val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.STARRED,
                )
                context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val starIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)
                    while (cursor.moveToNext()) {
                        val stored = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                        if (numbersMatch(number, stored)) {
                            inContacts = true
                            if (starIdx >= 0 && cursor.getInt(starIdx) != 0) favorite = true
                            // IMP-180 (verify): do NOT break — a second row
                            // for the same number may carry the starred
                            // contact; breaking at the first match made
                            // Favorites unreliable.
                        }
                    }
                }
                Lookup(inContacts, favorite)
            }.getOrDefault(Lookup(null, false))
        }
    }
}
