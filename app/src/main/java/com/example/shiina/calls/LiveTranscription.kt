package com.example.shiina.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.example.shiina.voice.SherpaOfflineStt
import com.example.shiina.voice.StreamingVadCapture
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
import java.io.File

/**
 * IMP-180: live call transcription + post-call summary.
 *
 * Honest bounds ( Telecom cellular audio is not tappable from the app
 * process without the system's call-audio route, and this build has no
 * PSTN interception): this pipeline transcribes the *captured* call
 * audio the host actually recorded — the mic-side capture from
 * [StandardAudioPipeline] (VOICE_COMMUNICATION source WAV) and any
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
 * [summarize]; without one, [finish] seals the transcript alone and
 * leaves the summary empty (honest), never inventing prose.
 */

/** One transcribed line with its source, so history never overclaims whose words they are. */
data class TranscriptLine(
    val atMs: Long,
    val speaker: String, // "caller" | "you" | "mic" (this device's mic capture)
    val text: String,
)

/** Host seam: turn a sealed transcript into a short summary, or null (no summary). */
fun interface CallSummaryProvider {
    suspend fun summarize(transcript: String, record: CallSummaryRecord): String?
}

/** Host seam: draft follow-up text for a finished call (null = no draft). */
fun interface FollowUpProvider {
    fun draftFor(record: CallSummaryRecord, transcript: String): String?
}

class LiveCallTranscription(
    context: Context,
    private val summarizer: CallSummaryProvider? = null,
    private val followUp: FollowUpProvider? = null,
) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vadCapture = StreamingVadCapture()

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

    /**
     * Start live transcription over mic/VAD capture. [onLine] receives
     * each settled line as it lands (live caption use). Returns false
     * honestly when the microphone cannot start (permission/hardware) —
     * partial features stay off rather than faking a transcript.
     */
    fun start(onLine: (TranscriptLine) -> Unit = {}): Boolean {
        if (_state.value.running) return true
        startedAtMs = System.currentTimeMillis()
        val availability = com.example.shiina.voice.SileroVadLocator.availability(appContext)
        val model = (availability as? com.example.shiina.voice.VadAvailability.Silero)?.modelFile
        val started = vadCapture.start(appContext, sileroModel = model)
        if (!started) {
            _state.update {
                it.copy(
                    running = false,
                    note = vadCapture.state.value.note
                        ?: "Live transcription unavailable — microphone could not start.",
                )
            }
            return false
        }
        _state.update { it.copy(running = true, note = null) }
        job = scope.launch {
            vadCapture.state.collect { vad ->
                _state.update { it.copy(inSpeech = vad.inSpeech) }
            }
        }
        // Utterances arrive via the capture's PCM at SpeechEnd; poll the
        // sealed utterance after each end-of-speech edge.
        var wasInSpeech = false
        scope.launch {
            vadCapture.state.collect { vad ->
                if (wasInSpeech && !vad.inSpeech) {
                    val pcm = vadCapture.utterancePcm
                    if (pcm.isNotEmpty()) {
                        val text = transcribePcm(pcm)
                        if (!text.isNullOrBlank()) {
                            val line = TranscriptLine(System.currentTimeMillis(), "mic", text.trim())
                            _state.update { it.copy(lines = it.lines + line) }
                            onLine(line)
                        }
                    }
                }
                wasInSpeech = vad.inSpeech
            }
        }
        return true
    }

    /** Append a host-transcribed line (vendor STT partials/finals, system recognizer). */
    fun appendLine(speaker: String, text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val line = TranscriptLine(System.currentTimeMillis(), speaker, clean)
        _state.update { it.copy(lines = it.lines + line) }
    }

    /**
     * Transcribe one captured utterance with the selected offline pack.
     * Returns null honestly when no pack is enabled / transcription
     * fails (callers then rely on host-supplied text; nothing invented).
     */
    suspend fun transcribePcm(pcm: ShortArray): String? = withContext(Dispatchers.IO) {
        runCatching {
            val packName = com.example.shiina.voice.VoicePacksStore.enabledPackName(appContext) ?: return@runCatching null
            val packDir = File(com.example.shiina.voice.VoicePacksStore.root(appContext), packName)
            SherpaOfflineStt(packDir).use { stt ->
                stt.transcribe(pcm).trim().takeIf { it.isNotBlank() }
            }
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
            (pcmBytes[i * 2].toInt() and 0xFF) or (pcmBytes[i * 2 + 1].toInt() shl 8)
                .let { if (it >= 32768) it - 65536 else it }.toShort()
        }
        return transcribePcmSegmented(samples)
    }

    /** VAD-segment + transcribe raw PCM16; appends lines to state. */
    suspend fun transcribePcmSegmented(pcm: ShortArray): List<TranscriptLine> {
        val detector = com.example.shiina.voice.SileroVadDetector()
        val window = 512
        val utterance = mutableListOf<Short>()
        val out = mutableListOf<TranscriptLine>()
        var inSpeech = false
        var i = 0
        while (i < pcm.size) {
            val end = minOf(i + window, pcm.size)
            val chunk = pcm.copyOfRange(i, end)
            val events = detector.feedLevel(com.example.shiina.voice.StreamingVadCapture.rmsLevel(chunk))
            for (event in events) {
                when (event) {
                    is com.example.shiina.voice.VadEvent.SpeechStart -> {
                        inSpeech = true
                        utterance.clear()
                    }
                    is com.example.shiina.voice.VadEvent.SpeechEnd -> {
                        utterance.addAll(chunk.toList())
                        val text = transcribePcm(utterance.toShortArray())
                        if (!text.isNullOrBlank()) {
                            val line = TranscriptLine(System.currentTimeMillis(), "mic", text.trim())
                            out += line
                            _state.update { it.copy(lines = it.lines + line) }
                        }
                        utterance.clear()
                        inSpeech = false
                    }
                    is com.example.shiina.voice.VadEvent.Level -> if (inSpeech) utterance.addAll(chunk.toList())
                }
            }
            i = end
        }
        return out
    }

    /**
     * Seal the run onto [record]: transcript (speaker-labelled) always,
     * summary only when [summarizer] produces one. Persists through
     * [CallSummariesStore.save] (sealed at rest) and returns the saved
     * record so history/follow-up read exactly what was stored.
     */
    suspend fun finish(record: CallSummaryRecord): CallSummaryRecord {
        stop()
        val transcript = _state.value.transcriptText()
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

    /** Follow-up draft seed for Chat (host provider, else a plain template from real fields). */
    fun followUpDraft(record: CallSummaryRecord): String {
        val transcript = record.transcript.ifBlank { _state.value.transcriptText() }
        followUp?.draftFor(record, transcript)?.takeIf { it.isNotBlank() }?.let { return it }
        val who = record.contactName.takeIf { it.isNotBlank() } ?: record.number.takeIf { it.isNotBlank() } ?: "this contact"
        val whenLine = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(record.startedAtMillis))
        val duration = formatCallDuration(record.durationSeconds)
        val summaryBit = record.summary.takeIf { it.isNotBlank() }?.let { "\nSummary: $it" }.orEmpty()
        return "Draft a follow-up message for the call with $who on $whenLine ($duration, ${record.outcome.ifBlank { "unknown outcome" }}).$summaryBit"
    }

    fun stop() {
        job?.cancel()
        job = null
        vadCapture.stop()
        _state.update { it.copy(running = false, inSpeech = false) }
    }

    fun close() {
        stop()
        vadCapture.close()
    }
}

/**
 * Contacts-group lookup for the answer policy (IMP-180): whether
 * [number] is in Contacts and whether it is a Favorite (STARRED).
 * Real reads only — without READ_CONTACTS both answers are null
 * (unknown), and the policy treats unknown as neither admitted-by-group
 * nor blocked. Runs a bounded query; never throws to the caller.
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
                        val normalized = normalizeNumber(stored).removePrefix("+")
                        if (normalized.length >= 7 && digits.endsWith(normalized.takeLast(9))) {
                            inContacts = true
                            if (starIdx >= 0 && cursor.getInt(starIdx) != 0) favorite = true
                            break
                        }
                    }
                }
                Lookup(inContacts, favorite)
            }.getOrDefault(Lookup(null, false))
        }
    }
}
