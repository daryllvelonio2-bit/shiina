package com.example.shiina.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Live state of the (single) current phone call, fed by [ShiinaInCallService]
 * callbacks (P161). The host UI and the core `PhoneCallPort` adapter both read
 * this holder; nothing writes a call state the Telecom framework did not
 * report — when there is no call, [current] is null and [checklist] says why
 * calls cannot be handled yet.
 */
/**
 * IMP-141: elapsed ms since [Call.Details.getConnectTimeMillis] — that value
 * is an epoch instant, never a duration. Null when Telecom reports none;
 * clamped at 0 so a clock skew can never yield a negative duration.
 */
internal fun elapsedSinceConnectMillis(connectTimeMillis: Long?, nowMillis: Long): Long? =
    connectTimeMillis?.takeIf { it > 0 }?.let { (nowMillis - it).coerceAtLeast(0L) }

/**
 * IMP-179 verify: pure literal emergency-number fallback (911/112/999 on
 * the digit-only form), matching [dialNumberBlocker]'s emergency line.
 * The region-aware check (`TelephonyManager.isEmergencyNumber`, via
 * `TelecomCallPort.isEmergencyNumber`) stays the caller's first gate
 * where a Context is available (auto-answer); this holder-side check
 * needs no Context because `toLive` has none.
 */
internal fun isLiteralEmergencyNumber(number: String?): Boolean {
    val digits = number.orEmpty().filter { it.isDigit() }
    return digits == "911" || digits == "112" || digits == "999"
}

/**
 * IMP-141: pure per-call registry behind [CallStateHolder]'s multi-call
 * tracking. Every live call keeps its OWN [LiveCall] entry keyed by
 * telecomId (Details.creationTimeMillis), so a second call (call-waiting)
 * cannot overwrite the first one's number/duration, and removing the
 * primary promotes the next call with its own snapshot intact. Pure
 * Kotlin — JVM-unit-tested without Android.
 */
internal class LiveCallRegistry {
    private val byId = LinkedHashMap<String, CallStateHolder.LiveCall>()

    @Synchronized fun get(id: String?): CallStateHolder.LiveCall? =
        if (id == null) null else byId[id]

    @Synchronized fun put(id: String, live: CallStateHolder.LiveCall) {
        byId[id] = live
    }

    @Synchronized fun remove(id: String): CallStateHolder.LiveCall? = byId.remove(id)

    @Synchronized fun removeByValue(predicate: (CallStateHolder.LiveCall) -> Boolean) {
        val it = byId.values.iterator()
        while (it.hasNext()) if (predicate(it.next())) it.remove()
    }

    @Synchronized fun update(
        id: String,
        transform: (CallStateHolder.LiveCall) -> CallStateHolder.LiveCall,
    ): CallStateHolder.LiveCall? {
        val cur = byId[id] ?: return null
        val next = transform(cur)
        byId[id] = next
        return next
    }

    @Synchronized fun primaryId(): String? = byId.keys.firstOrNull()

    @Synchronized fun primary(): CallStateHolder.LiveCall? = byId.values.firstOrNull()

    @Synchronized fun entries(): List<CallStateHolder.LiveCall> = byId.values.toList()

    @Synchronized fun size(): Int = byId.size

    @Synchronized fun clear() = byId.clear()
}

object CallStateHolder {

    /** One live call as reported by Telecom. */
    data class LiveCall(
        val telecomId: String,
        val phoneCallId: String = UUID.randomUUID().toString().take(12),
        val number: String? = null,
        val direction: String = "unknown", // incoming | outgoing | unknown
        val state: Int = Call.STATE_NEW,
        val startedAtMillis: Long = System.currentTimeMillis(),
        val connectedAtMillis: Long? = null,
        val connectDurationMillis: Long? = null,
        /** IMP-141 audio controls: current route (CallAudioState.ROUTE_*)
         *  and mute, mirrored from Telecom; -1/0 when unknown. */
        val audioRoute: Int = -1,
        val audioMuted: Boolean = false,
        val supportedAudioRoutes: Int = 0,
        /** IMP-179: true while Telecom reports this call on hold. */
        val onHold: Boolean = false,
        /** IMP-179: conference children present (swap/conference possible). */
        val hasConferenceChildren: Boolean = false,
        /**
         * IMP-179 (rework): Telecom capability mask and caller identity,
         * copied verbatim from `Call.Details` in `toLive` so the screen
         * can gate Hold / Swap / Merge on what Telecom actually
         * supports instead of offering them blindly. `callCapabilities`
         * is 0 while unknown (older Telecom stacks / first frame), which
         * [supportsHold] etc. treat as "not proven supported".
         */
        val callCapabilities: Int = 0,
        /** Telecom contact display name (null when Telecom has none). */
        val contactDisplayName: String? = null,
        /** Telecom caller display name (null when Telecom has none). */
        val callerDisplayName: String? = null,
        /** IMP-179: raw `VideoProfile` state; non-zero means a video call. */
        val videoState: Int = 0,
        /**
         * IMP-179 verify: true when Telecom network-identifies this call
         * as an emergency call (`PROPERTY_NETWORK_IDENTIFIED_EMERGENCY_CALL`
         * in `Call.Details.getCallProperties()`), or when the remote
         * number is a literal emergency number (911/112/999 — the same
         * pure fallback [dialNumberBlocker] uses; the region-aware check
         * for auto-answer lives in the service). Informational on the
         * active-call screen: Answer/Hangup stay available — emergency
         * calls must still be answerable by the user.
         */
        val isEmergencyCall: Boolean = false,
    ) {
        val isRinging: Boolean get() = state == Call.STATE_RINGING
        val isActive: Boolean get() = state == Call.STATE_ACTIVE
        val isEnded: Boolean get() = state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING
        /** True when Telecom advertises hold support for this call. */
        val supportsHold: Boolean get() = (callCapabilities and Call.Details.CAPABILITY_SUPPORT_HOLD) != 0
        /** True when Telecom advertises conference merge for this call. */
        val supportsMergeConference: Boolean
            get() = (callCapabilities and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0
        /** True when Telecom advertises conference swap for this call. */
        val supportsSwapConference: Boolean
            get() = (callCapabilities and Call.Details.CAPABILITY_SWAP_CONFERENCE) != 0
        /** True for a video call as Telecom reports it (`VideoProfile.isVideo`). */
        val isVideoCall: Boolean get() = videoState != android.telecom.VideoProfile.STATE_AUDIO_ONLY
    }

    /**
     * Honest readiness checklist (P162). Every line is computed from a real
     * check at read time — never a stored claim.
     */
    data class Checklist(
        val isDefaultDialer: Boolean,
        val hasAnswerPhoneCalls: Boolean,
        val hasReadPhoneState: Boolean,
        val hasRecordAudio: Boolean,
        val hasCallPhone: Boolean,
        val inCallServiceBound: Boolean,
        val simCount: Int,
        val simError: String? = null,
    ) {
        /** First unmet requirement, in the order the user must fix them; null = ready. */
        val firstBlocker: String? get() = when {
            !isDefaultDialer -> "not default dialer"
            !hasAnswerPhoneCalls -> "permission_missing: ANSWER_PHONE_CALLS"
            !hasReadPhoneState -> "permission_missing: READ_PHONE_STATE"
            !hasCallPhone -> "permission_missing: CALL_PHONE"
            !hasRecordAudio -> "permission_missing: RECORD_AUDIO"
            !inCallServiceBound -> "in-call service not bound (set as default phone app, then reopen)"
            else -> null
        }
        val ready: Boolean get() = firstBlocker == null
    }

    private val _current = MutableStateFlow<LiveCall?>(null)
    /** The current call, or null when Telecom reports none. */
    val current: StateFlow<LiveCall?> = _current.asStateFlow()

    private val _bound = MutableStateFlow(false)
    /** True between onBind/onUnbind of [ShiinaInCallService]. */
    val serviceBound: StateFlow<Boolean> = _bound.asStateFlow()

    // Telecom Call objects are held only here (and only while live) so the
    // port adapter can answer/hangup the exact call. Cleared on removal.
    // IMP-141 multi-call: every live call keeps its OWN LiveCall entry in
    // [liveRegistry] (pure map; see LiveCallRegistry below), keyed by its
    // creation-time telecomId, alongside its Telecom handle. _current stays
    // the PRIMARY (first-seen) call for the existing single-call readers,
    // but a second call (call-waiting, a conference leg) no longer
    // overwrites the first one's LiveCall (number/duration) or Telecom
    // handle, and removing the primary promotes the next call with its own
    // snapshot intact instead of materializing from null.
    private val liveRegistry = LiveCallRegistry()
    private val liveCallsById = LinkedHashMap<String, Call>()
    private var liveTelecomCall: Call? = null

    /** IMP-141: every live call's own snapshot, primary first. */
    fun allLiveCalls(): List<LiveCall> = liveRegistry.entries()

    /** IMP-141: all currently-live calls (primary first), newest state each. */
    fun allLive(): List<Call> = synchronized(liveCallsById) { liveCallsById.values.toList() }

    /** IMP-141: Telecom call by creation-time id, or null when not live. */
    fun telecomCall(id: String): Call? = synchronized(liveCallsById) { liveCallsById[id] }

    private fun keyOf(call: Call, previous: LiveCall?): String =
        call.details?.creationTimeMillis?.takeIf { it > 0 }?.toString() ?: previous?.telecomId ?: "call-${System.identityHashCode(call)}"


    internal fun onServiceBound() = _bound.update { true }
    internal fun onServiceUnbound() {
        _bound.update { false }
        synchronized(liveCallsById) { liveCallsById.clear() }
        liveRegistry.clear()
        liveTelecomCall = null
        _current.update { null }
    }

    private fun publishPrimary() {
        val key = synchronized(liveCallsById) { liveCallsById.keys.firstOrNull() } ?: return
        val live = liveRegistry.get(key) ?: return
        _current.update { live }
        liveTelecomCall = synchronized(liveCallsById) { liveCallsById[key] }
    }

    internal fun onCallAdded(call: Call) {
        // IMP-141: key by THIS call's own snapshot — never the current
        // primary's. A call without creationTimeMillis falls back to a
        // stable identity key, so the second call keeps its own entry.
        val self = liveRegistry.get(call.details?.creationTimeMillis?.takeIf { it > 0 }?.toString())
        val key = keyOf(call, self)
        synchronized(liveCallsById) { liveCallsById[key] = call }
        val live = call.toLive(self)
        liveRegistry.put(live.telecomId, live)
        if (liveRegistry.primaryId() == live.telecomId) {
            _current.update { live }
            liveTelecomCall = call
        }
    }

    internal fun onCallStateChanged(call: Call) {
        // IMP-141: refresh THIS call's own snapshot (number/duration/
        // connect time preserved per call in the registry — never the
        // primary's); only the primary's snapshot is mirrored to _current.
        val self = liveRegistry.get(call.details?.creationTimeMillis?.takeIf { it > 0 }?.toString())
        val key = keyOf(call, self)
        synchronized(liveCallsById) { liveCallsById[key] = call }
        val live = call.toLive(self)
        liveRegistry.put(live.telecomId, live)
        if (live.telecomId == liveRegistry.primaryId()) publishPrimary()
    }

    /** IMP-141: audio route/mute mirrored from Telecom's audio-state callback. */
    internal fun onAudioStateChanged(audioState: android.telecom.CallAudioState) {
        // Service-level audio state applies to the CURRENT (primary)
        // call; keep it in that call's own registry entry so it survives
        // a later promotion too.
        val key = liveRegistry.primaryId() ?: return
        liveRegistry.update(key) { cur ->
            cur.copy(
                audioRoute = audioState.route,
                audioMuted = audioState.isMuted,
                supportedAudioRoutes = audioState.supportedRouteMask,
            )
        } ?: return
        publishPrimary()
    }

    /** IMP-141: the removed call's own last snapshot — what call-history
     *  recording must use for THAT call, never the (possibly other)
     *  primary's state. Null when the call is unknown/already removed. */
    internal fun snapshotFor(call: Call): LiveCall? =
        liveRegistry.get(
            call.details?.creationTimeMillis?.takeIf { it > 0 }?.toString()
        )

    /** IMP-141 audio callback registered by [ShiinaInCallService] while
     *  bound: routes the request to the framework's audio switch. */
    @Volatile var audioRouteRequest: ((Int) -> Boolean)? = null

    /** Switch the live call's audio route (speaker/bluetooth/earpiece/wired).
     *  False when no call is live or no service is bound to apply it. */
    fun setAudioRoute(route: Int): Boolean {
        if (liveTelecomCall == null) return false
        val live = _current.value ?: return false
        // IMP-179: refuse routes Telecom does not offer for this call
        // (mask 0 means "unknown yet" — let the first real mask decide).
        if (live.supportedAudioRoutes != 0 && (live.supportedAudioRoutes and route) == 0) return false
        return audioRouteRequest?.invoke(route) == true
    }

    /** Mute/unmute the live call's microphone via the bound service
     *  (InCallService.setMuted is the public API; Call has no mute). */
    @Volatile var muteRequest: ((Boolean) -> Boolean)? = null

    fun setMuted(muted: Boolean): Boolean {
        if (liveTelecomCall == null) return false
        return muteRequest?.invoke(muted) == true
    }

    internal fun onCallRemoved(call: Call) {
        val removedKey = call.details?.creationTimeMillis?.takeIf { it > 0 }?.toString()
            ?: snapshotFor(call)?.telecomId
        synchronized(liveCallsById) {
            if (removedKey != null) liveCallsById.remove(removedKey)
            else liveCallsById.values.remove(call)
        }
        // IMP-141 multi-call: drop ONLY the removed call's own entry;
        // the next still-live call (call-waiting remainder / conference
        // leg) is promoted with its OWN snapshot (number, own connect
        // duration, audio route/mute preserved) instead of blanking or
        // being replaced by the removed call's state.
        val wasPrimary = removedKey != null && liveRegistry.primaryId() == removedKey
        if (removedKey != null) liveRegistry.remove(removedKey)
        else liveRegistry.removeByValue { it.telecomId == snapshotFor(call)?.telecomId }
        if (wasPrimary) {
            val next = liveRegistry.primary()
            if (next != null) {
                _current.update { next }
                liveTelecomCall = synchronized(liveCallsById) { liveCallsById[next.telecomId] }
            } else {
                _current.update { null }
                liveTelecomCall = null
            }
        } else if (liveTelecomCall == call) {
            // Non-primary removed: keep controls pointed at the primary.
            liveTelecomCall = synchronized(liveCallsById) { liveCallsById[liveRegistry.primaryId()] }
        }
    }

    /** The exact Telecom call behind [current], for answer/hangup by the adapter. */
    fun telecomCall(): Call? = liveTelecomCall

    private fun Call.toLive(previous: LiveCall?): LiveCall {
        val now = System.currentTimeMillis()
        val d = details
        val liveState = d?.state ?: previous?.state ?: Call.STATE_NEW
        val connectedAt = if (liveState == Call.STATE_ACTIVE) {
            previous?.connectedAtMillis ?: now
        } else previous?.connectedAtMillis
        val number = d?.handle?.schemeSpecificPart
        val direction = when (d?.callDirection) {
            Call.Details.DIRECTION_INCOMING -> "incoming"
            Call.Details.DIRECTION_OUTGOING -> "outgoing"
            else -> previous?.direction ?: "unknown"
        }
        return LiveCall(
            // Call.getId()/Call.state are deprecated (API 31+/current): use Details.
            // Details.getId() only exists API 35+; creationTimeMillis is available on every API.
            telecomId = d?.creationTimeMillis?.takeIf { it > 0 }?.toString()
                ?: previous?.telecomId ?: "call-$now",
            phoneCallId = previous?.phoneCallId ?: UUID.randomUUID().toString().take(12),
            number = number ?: previous?.number,
            direction = direction,
            state = liveState,
            startedAtMillis = previous?.startedAtMillis ?: d?.creationTimeMillis?.takeIf { it > 0 } ?: now,
            connectedAtMillis = connectedAt,
            // IMP-141 epoch-vs-duration: Details.connectTimeMillis is an
            // epoch INSTANT (when it connected), not an elapsed duration.
            // Store elapsed ms (now - connectTime); never the epoch value.
            connectDurationMillis =
                elapsedSinceConnectMillis(d?.connectTimeMillis ?: connectedAt, now)
                    ?: previous?.connectDurationMillis,
            audioRoute = previous?.audioRoute ?: -1,
            audioMuted = previous?.audioMuted ?: false,
            supportedAudioRoutes = previous?.supportedAudioRoutes ?: 0,
            onHold = liveState == Call.STATE_HOLDING,
            hasConferenceChildren = runCatching { children.isNotEmpty() }.getOrDefault(false),
            // IMP-179 rework: capability mask, Telecom-supplied names and
            // video state copied verbatim so the screen gates controls on
            // real support. Each read is runCatching-guarded: a Telecom
            // stack that throws here must not drop the mirrored call.
            callCapabilities = runCatching { d?.callCapabilities ?: previous?.callCapabilities ?: 0 }.getOrDefault(0),
            contactDisplayName = runCatching { d?.contactDisplayName?.takeIf { it.isNotBlank() } }.getOrNull()
                ?: previous?.contactDisplayName,
            callerDisplayName = runCatching { d?.callerDisplayName?.takeIf { it.isNotBlank() } }.getOrNull()
                ?: previous?.callerDisplayName,
            videoState = runCatching { d?.videoState ?: previous?.videoState ?: 0 }.getOrDefault(0),
            // IMP-179 verify: emergency identification copied from Telecom
            // properties (network-identified), falling back to the literal
            // emergency-number check on the handle number. Guarded like
            // the fields above so an older Telecom stack cannot drop the
            // mirrored call.
            isEmergencyCall = runCatching {
                val props = d?.callProperties ?: 0
                (props and Call.Details.PROPERTY_NETWORK_IDENTIFIED_EMERGENCY_CALL) != 0 ||
                    isLiteralEmergencyNumber(number) ||
                    // Preserve a prior identification while Telecom has not
                    // yet reported any properties mask (props == 0).
                    (previous?.isEmergencyCall == true && props == 0)
            }.getOrDefault(previous?.isEmergencyCall ?: false),
        )
    }

    // ------------------------------------------------------------ IMP-179 active-call controls

    /**
     * Answer the live ringing call (audio only). False when there is no
     * live call, it is not ringing, or Telecom refuses — never a guess.
     */
    fun answer(): Boolean {
        val call = liveTelecomCall ?: return false
        val live = _current.value ?: return false
        if (live.state != Call.STATE_RINGING) return false
        return runCatching {
            call.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY)
            true
        }.getOrDefault(false)
    }

    /** Decline/hang up the live call (`Call.disconnect()` covers ringing decline too). */
    fun hangup(): Boolean {
        val call = liveTelecomCall ?: return false
        return runCatching { call.disconnect(); true }.getOrDefault(false)
    }

    /** Put the active call on hold (`Call.hold()`); capability-gated (IMP-179). */
    fun hold(): Boolean {
        val call = liveTelecomCall ?: return false
        val live = _current.value ?: return false
        if (!live.supportsHold || live.state != Call.STATE_ACTIVE) return false
        return runCatching { call.hold(); true }.getOrDefault(false)
    }

    /** Take the held call off hold (`Call.unhold()`); capability-gated (IMP-179). */
    fun unhold(): Boolean {
        val call = liveTelecomCall ?: return false
        val live = _current.value ?: return false
        if (!live.supportsHold || live.state != Call.STATE_HOLDING) return false
        return runCatching { call.unhold(); true }.getOrDefault(false)
    }

    /** Swap conference participants (`Call.swapConference()`); capability-gated (IMP-179). */
    fun swap(): Boolean {
        val call = liveTelecomCall ?: return false
        val live = _current.value ?: return false
        if (!live.supportsSwapConference || !live.hasConferenceChildren) return false
        return runCatching { call.swapConference(); true }.getOrDefault(false)
    }

    /** Merge the live call into its conference (`Call.mergeConference()`); capability-gated (IMP-179). */
    fun merge(): Boolean {
        val call = liveTelecomCall ?: return false
        val live = _current.value ?: return false
        if (!live.supportsMergeConference) return false
        return runCatching { call.mergeConference(); true }.getOrDefault(false)
    }

    /**
     * Toggle the loudspeaker route (IMP-179): speaker on when off,
     * earpiece when on, refused when Telecom does not offer the target
     * route. Returns true only when the route request was accepted.
     */
    fun toggleSpeaker(): Boolean {
        val on = _current.value?.audioRoute == CallAudioState.ROUTE_SPEAKER
        val target = if (on) CallAudioState.ROUTE_EARPIECE else CallAudioState.ROUTE_SPEAKER
        return setAudioRoute(target)
    }

    /** DTMF tone for one dialled key via Telecom (`Call.playDtmfTone`). Unknown keys are a no-op (false). */
    fun playDtmf(digit: Char): Boolean {
        if (digit !in DTMF_KEYS) return false
        val call = liveTelecomCall ?: return false
        return runCatching { call.playDtmfTone(digit); true }.getOrDefault(false)
    }

    const val DTMF_KEYS = "1234567890*#"

    /** Connected duration for the live timer: now - connectedAt, or 0 when never connected. */
    fun elapsedSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        val connectedAt = _current.value?.connectedAtMillis ?: return 0L
        return ((nowMs - connectedAt) / 1000).coerceAtLeast(0)
    }

    /** "mm:ss" (or "h:mm:ss") label for [elapsedSeconds]; pure, testable. */
    fun formatElapsed(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val rem = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, rem) else "%02d:%02d".format(m, rem)
    }

    /** Connected seconds for [call] at [nowMs]; 0 until Telecom reports a connect time. */
    fun connectedDurationSeconds(call: LiveCall, nowMs: Long = System.currentTimeMillis()): Long {
        val connectedAt = call.connectedAtMillis ?: return 0
        return ((nowMs - connectedAt) / 1000).coerceAtLeast(0)
    }

    /** Telecom state name for the active-call screen (IMP-179). */
    fun stateLabel(state: Int): String = when (state) {
        Call.STATE_RINGING -> "Ringing"
        Call.STATE_ACTIVE -> "Active"
        Call.STATE_HOLDING -> "On hold"
        Call.STATE_DIALING -> "Dialing"
        Call.STATE_CONNECTING -> "Connecting"
        Call.STATE_DISCONNECTED -> "Ended"
        Call.STATE_DISCONNECTING -> "Ending"
        Call.STATE_NEW -> "New"
        Call.STATE_SELECT_PHONE_ACCOUNT -> "Choosing line"
        Call.STATE_SIMULATED_RINGING -> "Ringing"
        Call.STATE_PULLING_CALL -> "Pulling call"
        Call.STATE_AUDIO_PROCESSING -> "Audio processing"
        else -> "State $state"
    }

    /** Wall-clock label for a connected duration, e.g. "1:05" (IMP-179). */
    fun durationLabel(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val rem = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, rem) else "%02d:%02d".format(m, rem)
    }

    // ------------------------------------------------------------ real checks

    fun isDefaultDialer(context: Context): Boolean {
        val tm = context.getSystemService(TelecomManager::class.java) ?: return false
        return tm.defaultDialerPackage == context.packageName
    }

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Real SIM subscription count; -1 with [Checklist.simError] when the read is not allowed/possible. */
    fun simCount(context: Context): Pair<Int, String?> {
        if (!hasPermission(context, Manifest.permission.READ_PHONE_STATE)) {
            return -1 to "permission_missing: READ_PHONE_STATE"
        }
        val sm = context.getSystemService(SubscriptionManager::class.java)
            ?: return -1 to "SubscriptionManager unavailable"
        return runCatching {
            @Suppress("MissingPermission")
            val count = sm.activeSubscriptionInfoCount
            count to null
        }.getOrElse { e -> -1 to (e.message ?: e.javaClass.simpleName) }
    }

    /** Live checklist, recomputed from real Telecom/permission state on every call. */
    fun checklist(context: Context): Checklist {
        val (sims, simError) = simCount(context)
        return Checklist(
            isDefaultDialer = isDefaultDialer(context),
            hasAnswerPhoneCalls = hasPermission(context, Manifest.permission.ANSWER_PHONE_CALLS),
            hasReadPhoneState = hasPermission(context, Manifest.permission.READ_PHONE_STATE),
            hasRecordAudio = hasPermission(context, Manifest.permission.RECORD_AUDIO),
            hasCallPhone = hasPermission(context, Manifest.permission.CALL_PHONE),
            inCallServiceBound = _bound.value,
            simCount = sims,
            simError = simError,
        )
    }
}
