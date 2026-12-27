package com.example.shiina.calls

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.InCallService
import android.telecom.VideoProfile
import androidx.core.content.ContextCompat
import com.example.shiina.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * In-call service (P161): receives Telecom call callbacks while Shiina is the
 * default phone app and mirrors them into [CallStateHolder]. It does three
 * real things and nothing else:
 *
 * 1. tracks added/changed/removed calls (state, number, direction, timing);
 * 2. auto-answers a ringing call only when the pure [shouldAutoAnswer]
 *    predicate — fed by the saved [AnswerPolicyStore] — says yes, after the
 *    saved wait; the answer itself is `Call.answer()` with the video-state
 *    Telecom requires;
 * 3. hands a finished Telecom call to [CallSummaryRecorder] so P170 history
 *    gets a real duration — it never invents outcome/transcript text.
 *
 * IMP-180: while a call is ACTIVE the service also (a) starts the
 * [StandardAudioPipeline] mic capture into `filesDir/call-audio/` (only
 * with RECORD_AUDIO granted — the pipeline refuses honestly without it)
 * and (b) attaches [LiveTranscriptionHost], whose live mic/VAD lines are
 * shown on the active-call screen. On removal the recorder takes the
 * sealed transcript: lines captured live (host-STT/vendor via
 * `appendLine`) win; otherwise the recorded WAV is transcribed
 * post-call (`transcribeWav` over the pipeline output) and sealed with
 * the record's `audioPath`; a short LLM summary (host seam
 * [LlmCallSummarizer]) is sealed when the saved provider answers, else
 * the deterministic [extractiveCallSummary] excerpt. The remote party's
 * cellular audio is never tapped — transcript lines are labelled "Mic"
 * (this device's microphone), so history never overclaims whose words
 * they are. When the mic cannot start the call still records history
 * with the honest no-source line; nothing is faked.
 *
 * Without the default-dialer role this service never binds, [CallStateHolder]
 * stays empty, and the settings checklist reports "not default dialer"
 * honestly instead of pretending calls are being handled.
 *
 * Manifest registration (default-dialer InCallService +
 * `BIND_INCALL_SERVICE` permission) landed in `AndroidManifest.xml`;
 * answering also needs the runtime `ANSWER_PHONE_CALLS` grant. Audio
 * route/mute (IMP-141) are mirrored into [CallStateHolder] from
 * onAudioStateChanged and applied via setAudioRoute/setMuted here.
 *
 * IMP-179: on every added call the service also brings [MainActivity]
 * forward (`FLAG_ACTIVITY_NEW_TASK | CLEAR_TOP | SINGLE_TOP`) so the
 * full-screen in-call UI is what the user sees — including when the
 * device is locked: the activity itself opts into show-when-locked and
 * turn-screen-on while a call is live (see `MainActivity`), which is
 * the framework-supported path. No wake lock is taken here.
 */
class ShiinaInCallService : InCallService() {

    private val handler = Handler(Looper.getMainLooper())
    private val pendingAnswers = mutableMapOf<String, Runnable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var audioPipeline: StandardAudioPipeline? = null
    private var capturedWav: java.io.File? = null
    private var transcriptionAttached: Boolean = false
    // IMP-141 multi-call: which call owns the current capture. Removing a
    // non-owner call must not stop the owner's capture.
    private var captureOwnerKey: String? = null

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            CallStateHolder.onCallStateChanged(call)
            maybeStartCapture(call)
            maybeAutoAnswer(call)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            CallStateHolder.onCallStateChanged(call)
            maybeStartCapture(call)
            maybeAutoAnswer(call)
        }

        // No onDisconnectCauseChanged in android.telecom.Call.Callback (that
        // type is Connection.DisconnectCause on the Connection side). Disconnect
        // arrives via onStateChanged/onDetailsChanged; duration/outcome are read
        // from the final Details at removal time in CallSummaryRecorder.
    }

    override fun onBind(intent: android.content.Intent?): android.os.IBinder? {
        CallStateHolder.onServiceBound()
        CallStateHolder.audioRouteRequest = { route ->
            runCatching { setAudioRoute(route); true }.getOrDefault(false)
        }
        CallStateHolder.muteRequest = { muted ->
            runCatching { setMuted(muted); true }.getOrDefault(false)
        }
        return super.onBind(intent)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cancelPendingAnswers()
        CallStateHolder.audioRouteRequest = null
        CallStateHolder.muteRequest = null
        CallStateHolder.onServiceUnbound()
        return super.onUnbind(intent)
    }

    override fun onCallAudioStateChanged(audioState: android.telecom.CallAudioState) {
        super.onCallAudioStateChanged(audioState)
        CallStateHolder.onAudioStateChanged(audioState)
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        call.registerCallback(callback)
        CallStateHolder.onCallAdded(call)
        maybeStartCapture(call)
        // IMP-179: bring the in-call UI forward. MainActivity opts into
        // show-when-locked / turn-screen-on while a call is live; here we
        // only raise it. Failure to start an activity (background-start
        // limits on some OEMs) must never break call handling, hence
        // runCatching — the user can still open Shiina manually.
        bringCallUiForward()
        maybeAutoAnswer(call)
    }

    /**
     * Raise [MainActivity] (single task, via onNewIntent) so the
     * full-screen in-call UI the root mounts while a call is live is
     * what the user lands on. `CLEAR_TOP` keeps the existing instance;
     * `SINGLE_TOP` routes a second arrival to `onNewIntent`.
     */
    private fun bringCallUiForward() {
        runCatching {
            val intent = Intent(this, MainActivity::class.java).apply {
                action = ACTION_SHOW_ACTIVE_CALL
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(intent)
        }
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        pendingAnswers.remove(callKey(call))?.let { handler.removeCallbacks(it) }
        call.unregisterCallback(callback)
        // IMP-141 multi-call: history for THIS call uses its OWN last
        // snapshot — never CallStateHolder.current (which, after
        // promotion, is the OTHER call) — so call 1 keeps its own
        // number/duration when a second call is waiting/ends first.
        val snapshot = CallStateHolder.snapshotFor(call)
            ?: CallStateHolder.current.value.takeIf { it?.telecomId == callKey(call) }
        // IMP-180: stop capture first so the WAV is complete, then seal
        // transcript/summary onto the history record (async: STT + LLM
        // are IO work; Telecom removal must stay prompt). IMP-141: only
        // stop when the removed call OWNS the capture — removing a
        // call-waiting second call must not kill the surviving call's
        // recording/transcription.
        val wav = if (captureOwnerKey == null || captureOwnerKey == callKey(call)) capturedWav else null
        val wasAttached = if (captureOwnerKey == null || captureOwnerKey == callKey(call)) transcriptionAttached else false
        if (captureOwnerKey == null || captureOwnerKey == callKey(call)) {
            capturedWav = null
            transcriptionAttached = false
            captureOwnerKey = null
            audioPipeline?.stopCapture()
            audioPipeline?.release()
            audioPipeline = null
        }
        scope.launch {
            runCatching {
                CallSummaryRecorder.recordFinished(this@ShiinaInCallService, call, snapshot)
                val record = CallSummariesStore.load(this@ShiinaInCallService)
                    .lastOrNull { it.callId == snapshot?.phoneCallId } ?: return@runCatching
                if (wasAttached) {
                    val instance = LiveTranscriptionHost.current()
                    if (instance != null && instance.state.value.lines.isNotEmpty()) {
                        // Live lines win; also seal the recorded WAV path so
                        // the recording stays playable from history.
                        val withAudio = if (wav != null && wav.isFile) {
                            record.copy(audioPath = wav.absolutePath)
                        } else record
                        LiveTranscriptionHost.finishFor(this@ShiinaInCallService, withAudio)
                    } else if (wav != null && wav.isFile) {
                        val post = LiveCallTranscription(
                            this@ShiinaInCallService,
                            summarizer = LlmCallSummarizer(this@ShiinaInCallService),
                        )
                        val lines = runCatching { post.transcribeWav(wav) }.getOrDefault(emptyList())
                        if (lines.isNotEmpty()) {
                            val transcript = lines.joinToString("\n") {
                                val who = when (it.speaker) {
                                    "caller" -> "Caller"
                                    "you" -> "You"
                                    else -> "Mic"
                                }
                                "$who: ${it.text}"
                            }
                            val summary = LlmCallSummarizer(this@ShiinaInCallService)
                                .summarize(transcript, record)
                                ?: extractiveCallSummary(transcript)
                            CallSummariesStore.save(
                                this@ShiinaInCallService,
                                record.copy(
                                    transcript = transcript,
                                    summary = summary,
                                    audioPath = wav.absolutePath,
                                ),
                            )
                        } else {
                            CallSummariesStore.save(
                                this@ShiinaInCallService,
                                record.copy(audioPath = wav.absolutePath),
                            )
                        }
                        post.close()
                    }
                    // IMP-180: no live lines and no readable WAV — nothing
                    // to seal beyond the base record; (was a second
                    // unreachable `wav != null` branch duplicating the
                    // inner else above).
                } else if (wav != null && wav.isFile) {
                    CallSummariesStore.save(
                        this@ShiinaInCallService,
                        record.copy(audioPath = wav.absolutePath),
                    )
                }
            }
        }
        // IMP-141: the survivor may become ACTIVE next; restart capture
        // for it once the owner has ended (no-op while a call is on
        // hold/ringing — maybeStartCapture gates on STATE_ACTIVE).
        CallStateHolder.onCallRemoved(call)
        val survivor = CallStateHolder.telecomCall()
        if (survivor != null && survivor !== call) maybeStartCapture(survivor)
    }

    /**
     * IMP-180: once Telecom reports the call ACTIVE, start the mic
     * capture ([StandardAudioPipeline] WAV — only with RECORD_AUDIO;
     * the pipeline refuses honestly without it) and attach live
     * transcription ([LiveTranscriptionHost]) for on-screen captions.
     * Idempotent per call; a mic that cannot start simply means no
     * captions/recording — history still records the call itself.
     */
    private fun maybeStartCapture(call: Call) {
        if (callState(call) != Call.STATE_ACTIVE) return
        if (transcriptionAttached) return
        // IMP-141: single mic capture owned by one call at a time; the
        // owner key is recorded so removing another call never stops it,
        // and once the owner ends the survivor can start its own capture.
        val key = callKey(call)
        if (captureOwnerKey != null && captureOwnerKey != key) return
        val number = call.details?.handle?.schemeSpecificPart
        val pipeline = audioPipeline ?: StandardAudioPipeline(this).also { audioPipeline = it }
        val wavFile = java.io.File(pipeline.captureDir(), "call-$key-${System.currentTimeMillis()}.wav")
        val recording = runCatching { pipeline.startCapture(wavFile) }.getOrDefault(false)
        capturedWav = if (recording) wavFile else null
        val started = LiveTranscriptionHost.startFor(
            this,
            callId = key,
            number = number,
            summarizer = LlmCallSummarizer(this),
        )
        transcriptionAttached = started || recording
        if (transcriptionAttached) captureOwnerKey = key
    }

    /** Stable per-call key without deprecated Call.state/Call.id: Details.creationTimeMillis. */
    private fun callKey(call: Call): String =
        call.details?.creationTimeMillis?.takeIf { it > 0 }?.toString() ?: "call-${System.identityHashCode(call)}"

    /** Current state via Details (Call.getState() is deprecated since API 31). */
    private fun callState(call: Call): Int = call.details?.state ?: Call.STATE_NEW

    /**
     * Auto-answer gate (P163): every input is read fresh from the saved
     * policy/store at ring time. Withheld number (no handle) → never, which
     * is also what [shouldAutoAnswer] enforces. Missing runtime grant →
     * never (Telecom would throw); the checklist surfaces the gap instead.
     */
    private fun maybeAutoAnswer(call: Call) {
        if (callState(call) != Call.STATE_RINGING) return
        val key = callKey(call)
        if (pendingAnswers.containsKey(key)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val callerNumber = call.details?.handle?.schemeSpecificPart
        // IMP-179 verify: never auto-answer an emergency call — a PSAP
        // callback (network-identified emergency property, or a literal
        // emergency number) always rings for the user like a withheld
        // number. Manual Answer on the active-call screen still works.
        val emergencyProps = runCatching { call.details?.callProperties ?: 0 }.getOrDefault(0)
        if ((emergencyProps and Call.Details.PROPERTY_NETWORK_IDENTIFIED_EMERGENCY_CALL) != 0 ||
            (!callerNumber.isNullOrBlank() &&
                com.example.shiina.remoteapp.TelecomCallPort.isEmergencyNumber(this, callerNumber))
        ) return
        // IMP-180: contact-group inputs are resolved live (real Contacts
        // reads; unknown stays null/false and the policy then simply does
        // not admit by group). IMP-142: the lookup also runs when no group
        // rules are set, so under "Unknown numbers" a saved Contact is
        // never auto-answered (inContacts == true) — previously saved
        // contacts were picked up because Contacts were never queried.
        // The lookup is bounded (300 ms) — Telecom callbacks must stay
        // prompt; a slow contacts provider returning late only means this
        // ring fell back to the pre-IMP-142 behaviour, never a wrong
        // answer. Number identity uses the shared numbersMatch rule.
        val groupRules = AnswerPolicyStore.getGroupRules(this)
        val groupLookup = runBlockingLookup(callerNumber)
        val allowed = shouldAutoAnswer(
            enabled = AnswerPolicyStore.getEnabled(this),
            who = AnswerPolicyStore.getWho(this),
            callerNumber = callerNumber,
            alwaysMine = AnswerPolicyStore.getAlwaysMine(this),
            listedRules = AnswerPolicyStore.getListedRules(this),
            groupRules = groupRules,
            inContacts = groupLookup?.inContacts,
            isFavorite = groupLookup?.isFavorite ?: false,
        )
        if (!allowed) return
        val waitMs = AnswerPolicyStore.getWaitSeconds(this) * 1000L
        val answer = Runnable {
            pendingAnswers.remove(key)
            if (callState(call) == Call.STATE_RINGING) {
                runCatching { call.answer(VideoProfile.STATE_AUDIO_ONLY) }
            }
        }
        pendingAnswers[key] = answer
        if (waitMs > 0) handler.postDelayed(answer, waitMs) else handler.post(answer)
    }

    private fun cancelPendingAnswers() {
        pendingAnswers.values.forEach { handler.removeCallbacks(it) }
        pendingAnswers.clear()
    }

    /**
     * Bounded contacts lookup for the ringing caller (IMP-180/142).
     * Runs the suspending [ContactGroups.lookup] inline with a short
     * budget on the service thread; timeout/absence yields null (the
     * policy then keeps its plain not-listed/group behaviour, never a
     * wrong answer). IMP-142: also runs with no group rules set, so
     * "Unknown numbers" can exclude saved Contacts; only skipped when
     * the caller's number is blank/short — the contact identity check
     * below would be meaningless for it anyway.
     */
    private fun runBlockingLookup(number: String?): ContactGroups.Lookup? {
        if (normalizeNumber(number).removePrefix("+").length < 7) return null
        return runCatching {
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(300L) { ContactGroups.lookup(this@ShiinaInCallService, number) }
            }
        }.getOrNull()
    }
}

/**
 * Writes the P170 record for a finished Telecom call. Called from
 * [ShiinaInCallService.onCallRemoved] only, with the final Telecom details:
 * number, direction, connect/disconnect timestamps and the real connected
 * duration. Summary/transcript stay empty here — IMP-180 seals them
 * afterwards from the live/post-call transcription (see
 * [LiveTranscriptionHost] in the service's removal path), never invented.
 */
internal object CallSummaryRecorder {
    fun recordFinished(
        context: android.content.Context,
        call: Call,
        snapshotBeforeRemoval: CallStateHolder.LiveCall?,
    ) {
        val details = call.details
        val endedAt = System.currentTimeMillis()
        val connectedAt = details?.connectTimeMillis?.takeIf { it > 0 }
            ?: snapshotBeforeRemoval?.connectedAtMillis
        val startedAt = snapshotBeforeRemoval?.startedAtMillis ?: connectedAt ?: endedAt
        val durationSeconds = when {
            details?.connectTimeMillis != null && details.connectTimeMillis > 0 ->
                ((endedAt - details.connectTimeMillis) / 1000).coerceAtLeast(0)
            connectedAt != null -> ((endedAt - connectedAt) / 1000).coerceAtLeast(0)
            else -> 0
        }
        val outcome = when {
            durationSeconds > 0 || connectedAt != null -> "connected"
            details?.state == Call.STATE_DISCONNECTED || details?.state == Call.STATE_DISCONNECTING -> "ended"
            else -> "unknown"
        }
        val direction = snapshotBeforeRemoval?.direction ?: when (details?.callDirection) {
            Call.Details.DIRECTION_INCOMING -> "incoming"
            Call.Details.DIRECTION_OUTGOING -> "outgoing"
            else -> "unknown"
        }
        // IMP-180: contact display name from Telecom details when present
        // (history header prefers it over the raw number); never guessed.
        val contactName = runCatching {
            details?.contactDisplayName?.takeIf { it.isNotBlank() }
                ?: details?.callerDisplayName?.takeIf { it.isNotBlank() }
                ?: snapshotBeforeRemoval?.contactDisplayName
                ?: snapshotBeforeRemoval?.callerDisplayName
        }.getOrNull().orEmpty()
        val record = CallSummaryRecord(
            // Call.getId() is new/deprecated path; Details.creationTimeMillis is the stable key on all APIs.
            callId = snapshotBeforeRemoval?.phoneCallId
                ?: details?.creationTimeMillis?.takeIf { it > 0 }?.toString()
                ?: "call-$startedAt",
            number = details?.handle?.schemeSpecificPart ?: snapshotBeforeRemoval?.number.orEmpty(),
            contactName = contactName,
            direction = direction,
            startedAtMillis = startedAt,
            endedAtMillis = endedAt,
            durationSeconds = durationSeconds,
            outcome = outcome,
        )
        // De-dupe: a re-delivered removal for the same telecom call must not
        // double-write history.
        val existing = CallSummariesStore.load(context)
        val already = existing.firstOrNull { it.callId == record.callId }
        if (already != null) {
            // IMP-180: a re-delivered removal must still seal its (newer)
            // transcript/summary onto the existing row instead of dropping
            // it — update contactName when Telecom now provides one.
            val merged = already.copy(
                contactName = contactName.ifBlank { already.contactName },
            )
            if (merged != already) CallSummariesStore.save(context, merged)
            return
        }
        CallSummariesStore.append(context, record)
    }
}

/** Intent action [ShiinaInCallService] uses to raise the in-call UI (IMP-179). */
const val ACTION_SHOW_ACTIVE_CALL = "com.example.shiina.action.SHOW_ACTIVE_CALL"
