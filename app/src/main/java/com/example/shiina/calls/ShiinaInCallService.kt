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

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            CallStateHolder.onCallStateChanged(call)
            maybeAutoAnswer(call)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            CallStateHolder.onCallStateChanged(call)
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
        CallSummaryRecorder.recordFinished(this, call, CallStateHolder.current.value)
        CallStateHolder.onCallRemoved(call)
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
        // IMP-180: contact-group inputs are resolved live (real Contacts
        // reads; unknown stays null/false and the policy then simply does
        // not admit by group). The lookup runs on the main handler thread
        // — bounded, single query — Telecom callbacks must stay prompt;
        // a slow contacts provider returning late only means this ring
        // was not group-admitted, never a wrong answer.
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
            // No contact lookup is wired in this wave; BLOCKED pieces name it.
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
     * Bounded contacts-group lookup for the ringing caller (IMP-180).
     * Runs the suspending [ContactGroups.lookup] inline with a short
     * budget on the service thread; timeout/absence yields null (group
     * rules simply do not admit this ring) — never a block.
     */
    private fun runBlockingLookup(number: String?): ContactGroups.Lookup? {
        if (AnswerPolicyStore.getGroupRules(this).isEmpty()) return null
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
 * duration. Summary/transcript stay empty — those come only from a host
 * callback (see CallHistoryRoot), never from here.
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
        val record = CallSummaryRecord(
            // Call.getId() is new/deprecated path; Details.creationTimeMillis is the stable key on all APIs.
            callId = snapshotBeforeRemoval?.phoneCallId
                ?: details?.creationTimeMillis?.takeIf { it > 0 }?.toString()
                ?: "call-$startedAt",
            number = details?.handle?.schemeSpecificPart ?: snapshotBeforeRemoval?.number.orEmpty(),
            direction = direction,
            startedAtMillis = startedAt,
            endedAtMillis = endedAt,
            durationSeconds = durationSeconds,
            outcome = outcome,
        )
        // De-dupe: a re-delivered removal for the same telecom call must not
        // double-write history.
        val existing = CallSummariesStore.load(context)
        if (existing.any { it.callId == record.callId }) return
        CallSummariesStore.append(context, record)
    }
}

/** Intent action [ShiinaInCallService] uses to raise the in-call UI (IMP-179). */
const val ACTION_SHOW_ACTIVE_CALL = "com.example.shiina.action.SHOW_ACTIVE_CALL"
